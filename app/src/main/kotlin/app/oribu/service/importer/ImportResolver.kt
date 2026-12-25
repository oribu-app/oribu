package app.oribu.service.importer

import app.oribu.data.db.DB
import app.oribu.model.ApiSearchResult
import app.oribu.model.MediaType
import app.oribu.model.TypedResult
import app.oribu.service.ApiServices
import app.oribu.service.GameSearchService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface Lookup {
    data class Found(
        val match: TypedResult,
    ) : Lookup

    data object NotFound : Lookup

    data object Failed : Lookup
}

/** Finds each entry in Oribu's own sources, by id and several at a time where the source allows it. */
internal object ImportResolver {
    suspend fun resolve(
        entries: List<ImportEntry>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Map<ImportEntry, Lookup> {
        val found = mutableMapOf<ImportEntry, Lookup>()
        entries.groupBy { it.idType }.forEach { (idType, group) ->
            group.chunked(batchSize(idType)).forEach { batch ->
                currentCoroutineContext().ensureActive()
                val matches =
                    try {
                        find(idType, batch.mapNotNull { it.id })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                batch.forEach { entry ->
                    found[entry] =
                        when {
                            matches == null -> Lookup.Failed
                            else -> matches[entry.id] ?: Lookup.NotFound
                        }
                }
                onProgress(found.size, entries.size)
            }
        }
        return found
    }

    private fun batchSize(idType: ImportIdType): Int =
        when (idType) {
            ImportIdType.MAL_ANIME, ImportIdType.MAL_MANGA -> 50
            ImportIdType.ISBN -> 20
            ImportIdType.STEAM -> 200
            ImportIdType.IMDB -> 1
        }

    private suspend fun find(
        idType: ImportIdType,
        ids: List<String>,
    ): Map<String, Lookup> =
        when (idType) {
            ImportIdType.MAL_ANIME -> ApiServices.anilist.findByMalIds(ids, "ANIME").mapValues { Lookup.Found(it.value) }
            ImportIdType.MAL_MANGA -> ApiServices.anilist.findByMalIds(ids, "MANGA").mapValues { Lookup.Found(it.value) }
            ImportIdType.IMDB -> ids.mapNotNull { id -> ApiServices.tmdb.findByImdbId(id)?.let { id to Lookup.Found(it) } }.toMap()
            ImportIdType.ISBN -> findBooks(ids)
            ImportIdType.STEAM -> findSteamGames(ids)
        }

    /** Open Library first: it looks up many at once, and Google Books' daily quota is shared by everyone. */
    private fun findBooks(isbns: List<String>): Map<String, Lookup> {
        fun found(book: ApiSearchResult) = Lookup.Found(TypedResult(MediaType.BOOK, book))
        val books = ApiServices.openLibrary.findByIsbns(isbns).mapValues { found(it.value) }
        val missing =
            (isbns - books.keys).associateWith { isbn ->
                runCatching { ApiServices.googleBooks.findByIsbn(isbn) }
                    .fold(onSuccess = { book -> book?.let(::found) ?: Lookup.NotFound }, onFailure = { Lookup.Failed })
            }
        return books + missing
    }

    /** The bundled catalog has games IGDB doesn't, and also answers when IGDB isn't available. */
    private suspend fun findSteamGames(appIds: List<String>): Map<String, Lookup> {
        val games = if (ApiServices.igdbAvailable) ApiServices.igdb.findBySteamIds(appIds).toMutableMap() else mutableMapOf()
        val missing = (appIds - games.keys).mapNotNull { it.toIntOrNull() }
        DB.games.getBySteamAppIds(missing).forEach { game ->
            games.putIfAbsent(game.steamAppId.toString(), GameSearchService.entityToResult(game))
        }
        return games.mapValues { Lookup.Found(TypedResult(MediaType.GAME, it.value)) }
    }
}
