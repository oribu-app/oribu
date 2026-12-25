package app.oribu.service

import android.util.Log
import app.oribu.R
import app.oribu.data.db.DB
import app.oribu.data.db.entity.GameCacheEntity
import app.oribu.model.ApiSearchResult
import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import app.oribu.service.sync.TrackingIntegration
import app.oribu.service.sync.TrackingPreferences
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object MediaCacheService {
    private val scope = CoroutineScope(Dispatchers.IO)

    // Shorter than a day, so that a daily run starting a bit early doesn't skip the item.
    private val ACTIVE_REFRESH_MS = TimeUnit.HOURS.toMillis(20)
    private val SETTLED_REFRESH_MS = TimeUnit.DAYS.toMillis(7)

    // IGDB takes 500 ids at once, but each game brings some 10 KB.
    private const val IGDB_BATCH = 50

    private val settledStatuses =
        setOf(
            MediaStatus.COMPLETED,
            MediaStatus.FINISHED,
            MediaStatus.PLATINUM,
            MediaStatus.WATCHED,
            MediaStatus.CONCLUDED,
            MediaStatus.HISTORY,
            MediaStatus.READ,
            MediaStatus.DROPPED,
        )

    suspend fun load(item: MediaItem): Map<String, Any?>? {
        val id = item.id ?: return null
        return DB.cache.load(id)
    }

    /** Steam app id of a game, found through IGDB on its last refresh. */
    fun steamAppId(cache: Map<String, Any?>?): Int? = (cache?.get("steamAppId") as? Number)?.toInt()

    fun doubleCheck(
        item: MediaItem,
        onUpdated: (suspend () -> Unit)? = null,
    ) {
        if (item.externalId == null) return
        scope.launch {
            runCatching { fetchAndStore(item) }
            onUpdated?.invoke()
        }
    }

    /**
     * [forceSync]: integrations to run for this item even if their "update automatically" switch
     * is off — used by Settings → Tracking → "Sync now". [igdbGames]: games already fetched, by IGDB id.
     * Returns whether the item was refreshed.
     */
    suspend fun fetchAndPersist(
        item: MediaItem,
        forceSync: Set<TrackingIntegration> = emptySet(),
        igdbGames: Map<Int, IgdbGame> = emptyMap(),
    ) = withContext(Dispatchers.IO) {
        runCatching { fetchAndStore(item, forceSync, igdbGames) }.getOrDefault(false)
    }

    private fun shouldSync(
        integration: TrackingIntegration,
        forced: Set<TrackingIntegration>,
    ) = integration in forced || TrackingPreferences.isAutoSync(integration)

    private suspend fun fetchAndStore(
        item: MediaItem,
        forceSync: Set<TrackingIntegration> = emptySet(),
        igdbGames: Map<Int, IgdbGame> = emptyMap(),
    ): Boolean {
        val id = item.id ?: return false
        Log.d("MediaCache", "fetchAndStore: item=${item.title} id=$id type=${item.type}")
        val fetched =
            fetchFromApi(item, forceSync, igdbGames) ?: run {
                Log.w("MediaCache", "fetchAndStore: fetchFromApi returned null for ${item.title}")
                return false
            }

        val current = DB.cache.load(id)
        val newData = keepSkippedSyncData(fetched, current)
        // Removed from the library during the fetch.
        if (DB.repo.getById(id) == null) return false
        if (hasCacheChanged(current, newData)) {
            Log.d("MediaCache", "fetchAndStore: saving cache for ${item.title}")
            DB.cache.save(id, newData)
        } else {
            Log.d("MediaCache", "fetchAndStore: cache unchanged for ${item.title}")
            DB.cache.markChecked(id)
        }

        syncAnimationFlag(item, id, newData)
        fillGameCover(item, id, newData)

        when (item.type) {
            MediaType.SERIES -> checkSeriesStatus(id, newData, NextEpisode.fromCache(current))
            MediaType.MANGA, MediaType.WEBTOON -> checkMangaSerializationStatus(id, newData)
            else -> checkReleaseStatus(id, newData)
        }

        if (item.type in listOf(MediaType.MANGA, MediaType.WEBTOON, MediaType.ANIME) &&
            shouldSync(TrackingIntegration.ANILIST, forceSync)
        ) {
            syncAniListProgress(item, id)
        }
        notifyNewEpisode(id, NextEpisode.fromCache(current), NextEpisode.fromCache(newData))
        DB.repo.getById(id)?.let { CoverStore.saveCoversOf(it) }
        return true
    }

    /**
     * With an integration's automatic sync off, the fetch skips it — keep what it synced last time
     * instead of wiping it from the cache on every refresh.
     */
    private fun keepSkippedSyncData(
        fetched: Map<String, Any?>,
        current: Map<String, Any?>?,
    ): Map<String, Any?> {
        if (current == null || fetched.containsKey("achievements")) return fetched
        val kept = SYNCED_ACHIEVEMENT_KEYS.mapNotNull { key -> current[key]?.let { key to it } }
        return if (kept.isEmpty()) fetched else fetched + kept
    }

    /** Persists MediaItem.isAnimation from the TMDB details (movies/series only). */
    private suspend fun syncAnimationFlag(
        item: MediaItem,
        id: Int,
        data: Map<String, Any?>,
    ) {
        if (item.type != MediaType.MOVIE && item.type != MediaType.SERIES) return
        val isAnimation = data["isAnimation"] as? Boolean ?: return
        DB.repo.modify(id) { current -> current.copy(isAnimation = isAnimation).takeIf { it != current } }
    }

    /** The library grid only reads the item, and the bundled catalog has no covers. */
    private suspend fun fillGameCover(
        item: MediaItem,
        id: Int,
        data: Map<String, Any?>,
    ) {
        if (item.type != MediaType.GAME) return
        val coverUrl = data["coverUrl"] as? String ?: return
        DB.repo.modify(id) { current -> if (current.coverUrl.isNullOrBlank()) current.copy(coverUrl = coverUrl) else null }
    }

    // ── Hiatus tracking (manga/webtoons) ────────────────────────────────────────
    // AniList/MangaDex report publication status as a fixed English label via
    // 'serializationStatus' (not translated — it doubles as a state-transition key here,
    // not just display text). Going on hiatus moves the item to On Hold; coming out of it
    // moves it to Read (if cancelled) or Reading (if publication resumed) — notifying either way.
    private suspend fun checkMangaSerializationStatus(
        id: Int,
        data: Map<String, Any?>,
    ) {
        val status = data["serializationStatus"] as? String ?: return
        val updated =
            DB.repo.modify(id) { current ->
                determineMangaStatusTransition(current.status, status)?.let { newStatus ->
                    val finishedNow = if (newStatus == MediaStatus.READ) java.util.Date() else null
                    current.copy(status = newStatus, completionDate = current.completionDate ?: finishedNow)
                }
            } ?: return
        val message =
            when (updated.status) {
                MediaStatus.ON_HOLD -> R.string.manga_notification_hiatus
                MediaStatus.READ -> R.string.manga_notification_cancelled
                else -> R.string.manga_notification_resumed
            }
        NotificationHelper.notifyStatusChange(id, updated.title, message)
    }

    internal fun determineMangaStatusTransition(
        currentStatus: MediaStatus,
        serializationStatus: String,
    ): MediaStatus? =
        when {
            serializationStatus == "Hiatus" -> {
                MediaStatus.ON_HOLD.takeIf { currentStatus !in listOf(MediaStatus.ON_HOLD, MediaStatus.READ, MediaStatus.DROPPED) }
            }

            currentStatus != MediaStatus.ON_HOLD -> {
                null
            }

            serializationStatus == "Cancelled" -> {
                MediaStatus.READ
            }

            serializationStatus == "Ongoing" -> {
                MediaStatus.READING
            }

            else -> {
                null
            }
        }

    // ── AniList progress sync ─────────────────────────────────────────────────
    // O usuário lê no Yokai, que atualiza o progresso na conta AniList em tempo
    // real. Se um username público estiver configurado, refletimos esse progresso
    // aqui — mas só avançamos (nunca regredimos edição manual mais recente).
    private suspend fun syncAniListProgress(
        item: MediaItem,
        id: Int,
    ) {
        val username = ApiServices.aniListUsername ?: return
        if (item.apiSource != "anilist") return
        val mediaId = item.externalId?.toIntOrNull() ?: return
        val progress =
            withContext(Dispatchers.IO) {
                val listType = if (item.type == MediaType.ANIME) "ANIME" else "MANGA"
                runCatching { ApiServices.anilist.getUserProgress(username, mediaId, listType) }.getOrNull()
            } ?: return
        DB.repo.modify(id) { current ->
            computeMergedProgress(current.currentProgress, progress)?.let {
                current.copy(currentProgress = it, lastActivityDate = java.util.Date())
            }
        }
    }

    // ── Release status check (games, filmes, mangás, livros) ───────────────────
    // Enquanto o status ficar em WAITING_RELEASE, a tela de detalhe mostra "Em Breve"/
    // "Aguardando Lançamento" indefinidamente, mesmo após o lançamento já ter ocorrido,
    // pois nada mais reavalia esse status. Assim que a data de lançamento (vinda da API)
    // já tiver passado, movemos o item para a fila (QUEUED).
    private suspend fun checkReleaseStatus(
        id: Int,
        data: Map<String, Any?>,
    ) {
        val releaseMs = (data["releaseDate"] as? Long) ?: (data["releaseDate"] as? Double)?.toLong() ?: return
        val changed =
            DB.repo.modify(id) { current -> withRelease(current, releaseMs, System.currentTimeMillis()) } ?: return
        if (changed.status == MediaStatus.QUEUED) NotificationHelper.notifyRelease(id, changed.title)
    }

    /** An item still waited for follows its release date, which may be moved, and is queued once it's out. */
    internal fun withRelease(
        item: MediaItem,
        releaseMs: Long,
        nowMs: Long,
    ): MediaItem? {
        if (item.status != MediaStatus.WAITING_RELEASE) return null
        val status = if (releaseMs <= nowMs) MediaStatus.QUEUED else item.status
        return item.copy(status = status, releaseDate = java.util.Date(releaseMs)).takeIf { it != item }
    }

    private suspend fun fetchFromApi(
        item: MediaItem,
        forceSync: Set<TrackingIntegration>,
        igdbGames: Map<Int, IgdbGame>,
    ): Map<String, Any?>? {
        val externalId = item.externalId ?: return null
        return when (item.type) {
            MediaType.MOVIE -> fetchMovie(externalId)
            MediaType.SERIES -> fetchSeries(externalId)
            MediaType.GAME -> fetchGame(item, forceSync, igdbGames)
            MediaType.MANGA, MediaType.WEBTOON -> fetchManga(item)
            MediaType.ANIME -> fetchAnime(item)
            MediaType.BOOK -> fetchBook(item)
        }
    }

    // ── Fetchers by type ──────────────────────────────────────────────────────

    private suspend fun fetchMovie(externalId: String): Map<String, Any?>? {
        Log.d("MediaCache", "fetchMovie: externalId=$externalId tmdbAvailable=${ApiServices.tmdbAvailable}")
        if (!ApiServices.tmdbAvailable) return null
        val tmdbId = externalId.toIntOrNull() ?: externalId.toDoubleOrNull()?.toInt() ?: return null
        val d =
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.tmdb.getMovieDetails(tmdbId) }
                    .onFailure { Log.e("MediaCache", "fetchMovie error", it) }
                    .getOrNull()
            } ?: return null
        Log.d("MediaCache", "fetchMovie: got data title=${d.title} cast=${d.cast.size} genres=${d.genres}")

        return buildMap {
            put("title", d.title)
            put("isAnimation", d.isAnimation)
            put("synopsis", d.synopsis)
            put("posterUrl", d.posterUrl)
            put("backdropUrl", d.backdropUrl)
            put("runtimeMinutes", d.runtimeMinutes)
            put("releaseDate", d.releaseDate?.time)
            put("genres", d.genres)
            put("tmdbStatus", d.tmdbStatus)
            put("cast", d.cast.map { mapOf("name" to it.name, "character" to it.character, "photoUrl" to it.photoUrl) })
            put("crew", d.crew.map { mapOf("name" to it.name, "role" to it.role, "photoUrl" to it.photoUrl) })
            put("providers", d.uniqueProviders.map { mapOf("name" to it.name, "logoUrl" to it.logoUrl) })
            put("related", d.related.map { mapOf("id" to it.id, "title" to it.title, "posterUrl" to it.posterUrl) })
        }
    }

    private suspend fun fetchSeries(externalId: String): Map<String, Any?>? {
        if (!ApiServices.tmdbAvailable) return null
        val tmdbId = externalId.toIntOrNull() ?: externalId.toDoubleOrNull()?.toInt() ?: return null
        val d =
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.tmdb.getSeriesDetails(tmdbId) }.getOrNull()
            } ?: return null

        return buildMap {
            put("title", d.title)
            put("isAnimation", d.isAnimation)
            put("synopsis", d.synopsis)
            put("posterUrl", d.posterUrl)
            put("backdropUrl", d.backdropUrl)
            put("totalEpisodes", d.totalEpisodes)
            put("firstAirDate", d.firstAirDate?.time)
            put("lastAirDate", d.lastAirDate?.time)
            put("nextEpisode", d.nextEpisode?.toCache())
            put("genres", d.genres)
            put("tmdbStatus", d.tmdbStatus)
            put("network", d.network)
            put("cast", d.cast.map { mapOf("name" to it.name, "character" to it.character, "photoUrl" to it.photoUrl) })
            put("crew", d.crew.map { mapOf("name" to it.name, "role" to it.role, "photoUrl" to it.photoUrl) })
            put("providers", d.uniqueProviders.map { mapOf("name" to it.name, "logoUrl" to it.logoUrl) })
            put(
                "seasons",
                d.seasons.map {
                    mapOf(
                        "number" to it.number,
                        "name" to it.name,
                        "episodes" to it.episodes,
                        "posterUrl" to it.posterUrl,
                        "airDate" to it.airDate?.time,
                    )
                },
            )
            put("related", d.related.map { mapOf("id" to it.id, "title" to it.title, "posterUrl" to it.posterUrl) })
        }
    }

    private suspend fun catalogGame(item: MediaItem) = ApiSearchResult.bundledGameTitle(item.externalId)?.let { DB.games.getByName(it) }

    /** Old items may still have a Giant Bomb id, which on IGDB belongs to another game. */
    private fun igdbIdOf(
        item: MediaItem,
        catalog: GameCacheEntity?,
    ): Int? = (item.externalId?.toIntOrNull() ?: catalog?.igdbId)?.takeIf { item.apiSource != "giant_bomb" }

    /** Empty on errors: each game is then asked for on its own. */
    private suspend fun fetchIgdbGames(items: List<MediaItem>): Map<Int, IgdbGame> {
        if (!ApiServices.igdbAvailable) return emptyMap()
        val ids = items.filter { it.type == MediaType.GAME }.mapNotNull { igdbIdOf(it, catalogGame(it)) }.distinct()
        return runCatching { ApiServices.igdb.getGames(ids) }.getOrDefault(emptyMap())
    }

    private suspend fun fetchGame(
        item: MediaItem,
        forceSync: Set<TrackingIntegration>,
        igdbGames: Map<Int, IgdbGame>,
    ): Map<String, Any?>? {
        if (!ApiServices.igdbAvailable && ApiServices.gameCache == null) return null

        val result = mutableMapOf<String, Any?>()

        // 1. Get IGDB details by ID (works for apiSource="igdb" and legacy items)
        val catalog = catalogGame(item)
        val igdbId = igdbIdOf(item, catalog)
        val saved = item.id?.let { DB.cache.load(it) }
        // Without IGDB, what's left to look up is the name, which may bring another game.
        val keepSaved = igdbId != null && saved != null && !ApiServices.igdbAvailable
        if (keepSaved) result.putAll(saved.orEmpty())
        val igdbGame =
            if (ApiServices.igdbAvailable && igdbId != null) {
                igdbGames[igdbId]
                    ?: withContext(Dispatchers.IO) {
                        runCatching { ApiServices.igdb.getGames(listOf(igdbId))[igdbId] }.getOrNull()
                    }
                    ?: return null
            } else {
                null
            }
        val igdbResult = igdbGame?.details

        if (igdbResult != null) {
            result["title"] = igdbResult.title
            result["synopsis"] = igdbResult.synopsis
            result["coverUrl"] = igdbResult.coverUrl ?: item.coverUrl
            result["artworkUrl"] = igdbResult.artworkUrl
            result["genre"] = igdbResult.genre
            result["developer"] = igdbResult.developer
            result["publisher"] = igdbResult.publisher
            result["platforms"] = igdbResult.platforms
            result["releaseDate"] = igdbResult.releaseDate?.time
            result["apiSource"] = igdbResult.apiSource
            igdbResult.gameExtras?.let { extras ->
                result["storyline"] = extras.storyline
                result["themes"] = extras.themes.joinToString(", ").ifEmpty { null }
                result["gameModes"] = extras.gameModes.joinToString(", ").ifEmpty { null }
                result["screenshots"] = extras.screenshots
                result["videos"] = extras.videos.map { mapOf("youtubeId" to it.youtubeId, "name" to it.name) }
            }
        }

        // The catalog already looked for this game on IGDB: a lookup by name would find another one.
        val missingFromIgdb = catalog != null && igdbId == null
        if (missingFromIgdb) {
            val store =
                catalog.steamAppId?.let { appId ->
                    withContext(Dispatchers.IO) {
                        runCatching { ApiServices.steamStore.getGame(appId) }
                    }.getOrElse { return null }
                }
            val article =
                catalog.wikipedia?.takeIf { store?.synopsis == null }?.let { articles ->
                    withContext(Dispatchers.IO) {
                        runCatching { ApiServices.wikipedia.getSummary(articles) }
                    }.getOrElse { return null }
                }
            result["title"] = item.title
            result["synopsis"] = store?.synopsis ?: article?.text
            result["wikipediaUrl"] = article?.url
            result["coverUrl"] = store?.coverUrl ?: item.coverUrl
            result["artworkUrl"] = store?.screenshots?.firstOrNull()
            result["screenshots"] = store?.screenshots
            result["genre"] = store?.genre ?: catalog.genres?.let { Gson().fromJson(it, Array<String>::class.java).joinToString(", ") }
            result["developer"] = store?.developer ?: catalog.developer
            result["publisher"] = store?.publisher ?: catalog.publisher
            result["platforms"] = GameSearchService.platformNames(catalog.platforms)
            result["releaseDate"] = item.releaseDate?.time
        }

        // 2. Enrich with GameCacheService (full IGDB metadata by name)
        // This is the equivalent of Flutter's enriquecerComIgdb(titulo)
        // Only without a result by id: a name may belong to several games.
        val gameCacheSvc = ApiServices.gameCache
        if (igdbResult == null && !missingFromIgdb && !keepSaved && gameCacheSvc != null) {
            val gc =
                withContext(Dispatchers.IO) {
                    gameCacheSvc.enrichWithIgdb(item.title)
                }
            if (gc != null) {
                // deck is stored for internal use; summary (IGDB) is shown as synopsis
                if (!gc.deck.isNullOrBlank()) result["deck"] = gc.deck
                if (!gc.summary.isNullOrBlank()) result["synopsis"] = gc.summary
                if (!gc.coverUrl.isNullOrBlank() && result["coverUrl"] == null) result["coverUrl"] = gc.coverUrl
                if (gc.releaseDate != null && result["releaseDate"] == null) {
                    result["releaseDate"] =
                        runCatching {
                            java.text
                                .SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                                .parse(gc.releaseDate!!)
                                ?.time
                        }.getOrNull()
                }
                // Platforms and genres from game_cache (JSON arrays)
                if (result["platforms"] == null && gc.platforms != null) {
                    runCatching {
                        val list =
                            com.google.gson
                                .Gson()
                                .fromJson(gc.platforms, List::class.java)
                                ?.map { it.toString() }
                        if (!list.isNullOrEmpty()) result["platforms"] = list
                    }
                }
                if (result["genre"] == null && gc.genres != null) {
                    runCatching {
                        val list =
                            com.google.gson
                                .Gson()
                                .fromJson(gc.genres, List::class.java)
                                ?.map { it.toString() }
                        result["genre"] = list?.joinToString(", ")
                    }
                }
            }
        }

        // 3. Publisher isn't persisted in game_cache — if still missing, resolve it directly by name
        if (igdbResult == null && !missingFromIgdb && ApiServices.igdbAvailable) {
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.igdb.searchByName(item.title) }.getOrNull()
            }?.let { byName ->
                result["publisher"] = byName.publisher
                if (result["genre"] == null) result["genre"] = byName.genre
            }
        }

        // 3a. A cover the user picked from SteamGridDB always wins over IGDB's; with no cover at
        // all from IGDB/game_cache, fall back to SteamGridDB community art
        if (SteamGridDbService.isSteamGridDbUrl(item.coverUrl)) {
            result["coverUrl"] = item.coverUrl
        } else if (result["coverUrl"] == null && item.coverUrl.isNullOrBlank() && ApiServices.steamGridDbAvailable) {
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.steamGridDb.findCoverByTitle(igdbResult?.title ?: item.title) }.getOrNull()
            }?.let { result["coverUrl"] = it }
        }

        for (key in listOf("genre", "themes", "gameModes")) {
            (result[key] as? String)?.let { result[key] = translateGameTerms(it) }
        }

        // A sinopse da IGDB costuma trazer frases de anúncio ("launching in spring 2026")
        // que nunca são atualizadas pela própria API após o lançamento. Se já sabemos que a
        // data de lançamento já passou, removemos essas frases para não exibir texto obsoleto.
        val releaseMs = (result["releaseDate"] as? Long) ?: (result["releaseDate"] as? Double)?.toLong()
        if (releaseMs != null && releaseMs <= System.currentTimeMillis() && result["wikipediaUrl"] == null) {
            (result["synopsis"] as? String)?.let { result["synopsis"] = stripStaleReleaseMentions(it) }
        }

        if (result.isEmpty()) return null

        // 3b. DLCs, expansões e recomendações (jogos similares)
        if (igdbGame != null) {
            fun toMaps(list: List<app.oribu.service.IgdbRelatedGame>) =
                list.map { mapOf("igdbId" to it.igdbId, "title" to it.title, "coverUrl" to it.coverUrl) }
            val related = igdbGame.related
            if (related.dlcs.isNotEmpty()) result["dlcs"] = toMaps(related.dlcs)
            if (related.expansions.isNotEmpty()) result["expansions"] = toMaps(related.expansions)
            if (related.recommendations.isNotEmpty()) result["recommendations"] = toMaps(related.recommendations)

            igdbGame.timeToBeat
                .onSuccess { time ->
                    time?.takeIf { it.hasData }?.let {
                        result["timeToBeat"] = mapOf("hastily" to it.hastily, "normally" to it.normally, "completely" to it.completely)
                    }
                }.onFailure { saved?.get("timeToBeat")?.let { result["timeToBeat"] = it } }
        }

        // 4. Steam achievements
        val steamAppId = item.steamAppId ?: (igdbResult?.steamAppId ?: catalog?.steamAppId)?.takeIf { item.console?.isSteam == true }
        if (steamAppId != null) result["steamAppId"] = steamAppId
        if (ApiServices.steamAvailable && steamAppId != null && shouldSync(TrackingIntegration.STEAM, forceSync)) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val achievements = ApiServices.steam.getAchievements(steamAppId.toString())
                    // Also empty on errors, such as a private profile: keep what was synced before.
                    if (achievements.isNotEmpty()) {
                        result["achievements"] =
                            achievements.map {
                                mapOf(
                                    "name" to it.name,
                                    "description" to it.description,
                                    "achieved" to it.achieved,
                                    "icon" to it.iconUrl,
                                )
                            }
                        result["totalAchievements"] = achievements.size
                        result["achievementsUnlocked"] = achievements.count { it.achieved }
                    }
                }
            }
        }

        // 5. RetroAchievements (retro consoles only — Steam games are covered above)
        if ((result["achievements"] as? List<*>).isNullOrEmpty() &&
            ApiServices.retroAchievementsAvailable &&
            RetroAchievementsService.supports(item.console) &&
            shouldSync(TrackingIntegration.RETROACHIEVEMENTS, forceSync)
        ) {
            withContext(Dispatchers.IO) {
                runCatching {
                    ApiServices.retroAchievements.findProgress(igdbResult?.title ?: item.title, item.console)
                }.getOrNull()
            }?.takeIf { it.total > 0 }?.let { progress ->
                result["achievements"] =
                    progress.achievements.map {
                        mapOf(
                            "name" to it.name,
                            "description" to it.description,
                            "achieved" to it.achieved,
                            "icon" to it.badgeUrl,
                        )
                    }
                result["totalAchievements"] = progress.total
                result["achievementsUnlocked"] = progress.unlocked
            }
        }

        Log.d(
            "MediaCacheService",
            "fetchGame '${item.title}' synopsis=${(result["synopsis"] as? String)?.take(
                50,
            )} platforms=${result["platforms"]} deck=${(result["deck"] as? String)?.take(40)}",
        )
        return result
    }

    private suspend fun fetchManga(item: MediaItem): Map<String, Any?>? {
        val externalId = item.externalId ?: return null
        return when (item.apiSource) {
            "mangadex" -> {
                fetchMangaFromMangaDex(item, externalId)
            }

            "mangabaka" -> {
                withContext(Dispatchers.IO) {
                    runCatching { ApiServices.mangabaka.getDetailsById(externalId) }.getOrNull()
                }
            }

            else -> {
                fetchMangaFromAniList(item, externalId)
            }
        }
    }

    /** Null when MangaDex has no chapters; the last known one when it doesn't answer. */
    private suspend fun latestChapter(
        item: MediaItem,
        mangaDexId: String,
    ): Int? =
        withContext(Dispatchers.IO) {
            runCatching { ApiServices.mangadex.getLatestChapterNumber(mangaDexId)?.toInt() }
                .getOrElse { (item.id?.let { id -> DB.cache.load(id) }?.get("chapters") as? Double)?.toInt() }
        }

    private suspend fun fetchMangaFromMangaDex(
        item: MediaItem,
        externalId: String,
    ): Map<String, Any?>? {
        val raw =
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.mangadex.getDetailsById(externalId) }.getOrNull()
            } ?: return null
        return raw.toMutableMap().apply { put("chapters", latestChapter(item, externalId)) }
    }

    private suspend fun fetchAnime(item: MediaItem): Map<String, Any?>? {
        val externalId = item.externalId ?: return null
        if (item.apiSource == "kitsu") {
            return withContext(Dispatchers.IO) {
                runCatching { ApiServices.kitsu.getAnimeDetailsById(externalId) }.getOrNull()
            }
        }
        val id = externalId.toIntOrNull() ?: externalId.toDoubleOrNull()?.toInt() ?: return null
        val raw =
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.anilist.getAnimeDetailsById(id) }.getOrNull()
            } ?: return null
        return raw.toMutableMap().apply {
            remove("status")
            put("serializationStatus", aniListSerializationStatus(raw["status"] as? String))
            put("format", animeFormat(raw["format"] as? String))
            put("genres", translateAniListGenres(raw["genres"]))
        }
    }

    /** Fixed English labels shared by every manga/anime source — they double as state keys. */
    private fun aniListSerializationStatus(status: String?): String? =
        when (status) {
            "RELEASING" -> "Ongoing"
            "FINISHED" -> "Finished"
            "NOT_YET_RELEASED" -> "Coming Soon"
            "CANCELLED" -> "Cancelled"
            "HIATUS" -> "Hiatus"
            else -> status
        }

    private fun animeFormat(format: String?): String? =
        when (format) {
            "TV" -> "TV"
            "TV_SHORT" -> "TV Short"
            "MOVIE" -> "Movie"
            "SPECIAL" -> "Special"
            "OVA" -> "OVA"
            "ONA" -> "ONA"
            "MUSIC" -> "Music"
            else -> format
        }

    private fun translateAniListGenres(genres: Any?): List<String>? {
        val genreMap =
            mapOf(
                "Action" to "Ação",
                "Adventure" to "Aventura",
                "Comedy" to "Comédia",
                "Drama" to "Drama",
                "Fantasy" to "Fantasia",
                "Horror" to "Terror",
                "Mystery" to "Mistério",
                "Psychological" to "Psicológico",
                "Romance" to "Romance",
                "Sci-Fi" to "Ficção Científica",
                "Slice of Life" to "Slice of Life",
                "Sports" to "Esportes",
                "Supernatural" to "Sobrenatural",
                "Thriller" to "Thriller",
                "Ecchi" to "Ecchi",
                "Mecha" to "Mecha",
                "Music" to "Música",
                "Mahou Shoujo" to "Mahou Shoujo",
                "Hentai" to "Hentai",
            )
        return (genres as? List<*>)
            ?.filterIsInstance<String>()
            ?.map {
                if (java.util.Locale
                        .getDefault()
                        .language == "pt"
                ) {
                    genreMap[it] ?: it
                } else {
                    it
                }
            }
    }

    private suspend fun fetchMangaFromAniList(
        item: MediaItem,
        externalId: String,
    ): Map<String, Any?>? {
        val id = externalId.toIntOrNull() ?: externalId.toDoubleOrNull()?.toInt() ?: return null
        val raw =
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.anilist.getDetailsById(id) }.getOrNull()
            } ?: return null

        val serializationStatus = aniListSerializationStatus(raw["status"] as? String)

        val mangaFormat =
            when (raw["format"] as? String) {
                "MANGA" -> "Manga"
                "MANHWA" -> "Manhwa"
                "MANHUA" -> "Manhua"
                "ONE_SHOT" -> "One-shot"
                "NOVEL" -> "Novel"
                "OEL" -> "OEL"
                else -> raw["format"] as? String
            }

        val genresPt = translateAniListGenres(raw["genres"])

        val result =
            raw.toMutableMap().apply {
                remove("status")
                remove("format")
                put("serializationStatus", serializationStatus)
                put("format", mangaFormat)
                put("genres", genresPt)
            }

        // AniList só informa 'chapters' quando a série já terminou — para séries em
        // andamento, buscamos o capítulo mais recente conhecido no MangaDex (via título)
        // pra não deixar o total de capítulos vazio.
        if (result["chapters"] == null) {
            val cachedMangaDexId = item.id?.let { runCatching { DB.cache.load(it) }.getOrNull()?.get("mangaDexId") as? String }
            val mangaDexId =
                cachedMangaDexId ?: withContext(Dispatchers.IO) {
                    // O título em inglês/romaji do AniList nem sempre bate com o título
                    // cadastrado no MangaDex (que costuma preferir o romaji ou um sinônimo).
                    // Tenta cada candidato até achar uma correspondência.
                    val candidates =
                        listOfNotNull(
                            result["title"] as? String,
                            result["titleRomaji"] as? String,
                            item.title,
                        ).plus((result["synonyms"] as? List<*>)?.filterIsInstance<String>() ?: emptyList())
                            .distinct()
                    candidates.firstNotNullOfOrNull { candidate ->
                        runCatching {
                            ApiServices.mangadex
                                .search(candidate)
                                .firstOrNull()
                                ?.externalId
                        }.getOrNull()
                    }
                }
            if (mangaDexId != null) {
                result["mangaDexId"] = mangaDexId
                result["chapters"] = latestChapter(item, mangaDexId)
            }
        }

        return result
    }

    private suspend fun fetchBook(item: MediaItem): Map<String, Any?>? {
        val externalId = item.externalId ?: return null

        if (item.apiSource == "open_library") {
            return withContext(Dispatchers.IO) {
                runCatching { ApiServices.openLibrary.getDetails(externalId) }.getOrNull()
            }
        }

        if (item.apiSource == "hardcover") {
            if (!ApiServices.hardcoverAvailable) return null
            return withContext(Dispatchers.IO) {
                runCatching { ApiServices.hardcover.getDetails(externalId) }.getOrNull()
            }
        }

        val raw =
            withContext(Dispatchers.IO) {
                runCatching { ApiServices.googleBooks.getDetails(externalId) }.getOrNull()
            } ?: return null

        // Extract fields from volumeInfo so the detail screen can read them directly
        val info = raw["volumeInfo"] as? Map<*, *> ?: return null
        val imgLinks = info["imageLinks"] as? Map<*, *>
        val coverUrl =
            (
                imgLinks?.get("thumbnail") as? String
                    ?: imgLinks?.get("smallThumbnail") as? String
            )?.replace("http://", "https://")
                ?.replace("&zoom=1", "&zoom=2")
        val categories = (info["categories"] as? List<*>)?.filterIsInstance<String>()
        val genre = categories?.firstOrNull()?.let { translateBookGenre(it) }

        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val fmt2 = java.text.SimpleDateFormat("yyyy", java.util.Locale.US)
        val rawDate = info["publishedDate"] as? String
        val releaseDate =
            rawDate?.let {
                runCatching { fmt.parse(it) }.getOrNull() ?: runCatching { fmt2.parse(it) }.getOrNull()
            }

        return buildMap {
            put("volumeInfo", info) // keep for backward compat
            put("title", info["title"])
            put("synopsis", info["description"])
            put("coverUrl", coverUrl)
            put("author", (info["authors"] as? List<*>)?.filterIsInstance<String>()?.firstOrNull())
            put("publisher", info["publisher"])
            put("genre", genre)
            put("pages", (info["pageCount"] as? Double)?.toInt())
            put("releaseDate", releaseDate?.time)
        }
    }

    private fun translateBookGenre(genre: String): String {
        if (java.util.Locale
                .getDefault()
                .language != "pt"
        ) {
            return genre
        }
        val map =
            mapOf(
                "Fiction" to "Ficção",
                "Nonfiction" to "Não-ficção",
                "Non-fiction" to "Não-ficção",
                "Science Fiction" to "Ficção Científica",
                "Fantasy" to "Fantasia",
                "Mystery" to "Mistério",
                "Thriller" to "Thriller",
                "Horror" to "Terror",
                "Romance" to "Romance",
                "Historical Fiction" to "Ficção Histórica",
                "Biography" to "Biografia",
                "Autobiography" to "Autobiografia",
                "Self-help" to "Autoajuda",
                "Psychology" to "Psicologia",
                "Philosophy" to "Filosofia",
                "History" to "História",
                "Science" to "Ciência",
                "Technology" to "Tecnologia",
                "Business" to "Negócios",
                "Economics" to "Economia",
                "Politics" to "Política",
                "Religion" to "Religião",
                "Poetry" to "Poesia",
                "Drama" to "Drama",
                "Comics" to "Quadrinhos",
                "Graphic Novels" to "Novel Gráfica",
                "Children" to "Infantil",
                "Young Adult" to "Jovem Adulto",
                "Adventure" to "Aventura",
                "Action" to "Ação",
                "Crime" to "Crime",
                "Suspense" to "Suspense",
                "Cooking" to "Culinária",
                "Travel" to "Viagem",
                "Art" to "Arte",
                "Music" to "Música",
                "Sports" to "Esportes",
                "Health" to "Saúde",
            )
        if (genre.contains("/")) {
            return genre.split("/").joinToString(" / ") { translateBookGenre(it.trim()) }
        }
        return map.entries.firstOrNull { genre.contains(it.key, ignoreCase = true) }?.value ?: genre
    }

    private val staleReleaseMentionPattern =
        Regex(
            """(launching\s+on|launching\s+in|coming\s+to|comes\s+to|available\s+on|will\s+be\s+released|""" +
                """(spring|summer|fall|winter|autumn)\s+\d{4}|launches?\s+in|releases?\s+(on|in)|release\s+date)""",
            RegexOption.IGNORE_CASE,
        )

    private fun stripStaleReleaseMentions(text: String): String {
        val sentences = text.split(Regex("""(?<=[.!?])\s+"""))
        val cleaned = sentences.filterNot { staleReleaseMentionPattern.containsMatchIn(it) }
        return cleaned.joinToString(" ").trim().ifEmpty { text }
    }

    private fun translateGameTerms(terms: String): String {
        if (java.util.Locale
                .getDefault()
                .language != "pt"
        ) {
            return terms
        }
        val map =
            mapOf(
                "Platform" to "Plataforma",
                "Fighting" to "Luta",
                "Shooter" to "Tiro",
                "Music" to "Música",
                "Puzzle" to "Puzzle",
                "Racing" to "Corrida",
                "Real Time Strategy (RTS)" to "Estratégia em Tempo Real",
                "General" to "Geral",
                "Adventure" to "Aventura",
                "Indie" to "Indie",
                "Arcade" to "Arcade",
                "Visual Novel" to "Visual Novel",
                "Card & Board Game" to "Cartas e Tabuleiro",
                "MOBA" to "MOBA",
                "Point-and-click" to "Point-and-click",
                "Simulator" to "Simulação",
                "Sport" to "Esporte",
                "Strategy" to "Estratégia",
                "Turn-based strategy (TBS)" to "Estratégia por Turnos",
                "Tactical" to "Tático",
                "Quiz/Trivia" to "Quiz",
                "Hack and slash/Beat 'em up" to "Hack and Slash",
                "Pinball" to "Pinball",
                "Role-playing (RPG)" to "RPG",
                "Action" to "Ação",
                "Fantasy" to "Fantasia",
                "Science fiction" to "Ficção científica",
                "Horror" to "Terror",
                "Thriller" to "Suspense",
                "Survival" to "Sobrevivência",
                "Historical" to "Histórico",
                "Stealth" to "Furtividade",
                "Comedy" to "Comédia",
                "Business" to "Negócios",
                "Non-fiction" to "Não ficção",
                "Educational" to "Educativo",
                "Kids" to "Infantil",
                "Open world" to "Mundo aberto",
                "Warfare" to "Guerra",
                "Party" to "Festa",
                "Erotic" to "Erótico",
                "Mystery" to "Mistério",
                "Single player" to "Um jogador",
                "Multiplayer" to "Multijogador",
                "Co-operative" to "Cooperativo",
                "Split screen" to "Tela dividida",
                "Massively Multiplayer Online (MMO)" to "MMO",
            )
        return terms.split(", ").joinToString(", ") { map[it.trim()] ?: it.trim() }
    }

    // ── Daily update of all items ─────────────────────────────────────────────

    /**
     * Refreshes the items that are due, or all of them with [everything]. The oldest go first: the
     * system stops long background work, and the next run then picks up where this one was.
     * Returns how many items couldn't be refreshed.
     */
    suspend fun updateAll(
        everything: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            refresh(itemsToRefresh(DB.repo.getAll(), DB.cache.lastChecks(), now, everything), onProgress = onProgress)
        }

    /** Refreshes [items] in order, asking for the games in batches. Returns how many couldn't be refreshed. */
    suspend fun refresh(
        items: List<MediaItem>,
        forceSync: Set<TrackingIntegration> = emptySet(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int =
        withContext(Dispatchers.IO) {
            var failed = 0
            var done = 0
            items.chunked(IGDB_BATCH).forEach { batch ->
                val igdbGames = fetchIgdbGames(batch)
                batch.forEach { item ->
                    ensureActive()
                    if (!fetchAndPersist(item, forceSync, igdbGames)) failed++
                    onProgress(++done, items.size)
                }
            }
            failed
        }

    internal fun itemsToRefresh(
        items: List<MediaItem>,
        lastChecks: Map<Int, Long>,
        nowMs: Long,
        everything: Boolean,
    ): List<MediaItem> =
        items
            .filter { item ->
                val checkedMs = lastChecks[item.id]
                val interval = if (item.status in settledStatuses) SETTLED_REFRESH_MS else ACTIVE_REFRESH_MS
                item.externalId != null && (everything || checkedMs == null || nowMs - checkedMs >= interval)
            }.sortedBy { lastChecks[it.id] ?: 0L }

    // ── Series status check ───────────────────────────────────────────────────

    private suspend fun checkSeriesStatus(
        id: Int,
        data: Map<String, Any?>,
        expected: NextEpisode?,
    ) {
        val tmdbStatus = data["tmdbStatus"] as? String ?: return
        val allWatched = allEpisodesWatched(data, DB.repo.episodesBySeries(id).map { it.season to it.episode })
        val next = NextEpisode.fromCache(data)
        val aired = hasAired(expected, next, System.currentTimeMillis())
        var released = false
        val changed =
            DB.repo.modify(id) { current ->
                released = aired && current.status in waitingStatuses
                withSeriesStatus(current, tmdbStatus, allWatched, next, aired)
            }
        if (changed != null && released) NotificationHelper.notifyRelease(id, changed.title)
    }

    private suspend fun notifyNewEpisode(
        id: Int,
        expected: NextEpisode?,
        next: NextEpisode?,
    ) {
        if (expected == null || !hasAired(expected, next, System.currentTimeMillis())) return
        val item = DB.repo.getById(id) ?: return
        val isAnime = item.type == MediaType.ANIME
        val watched =
            if (isAnime) {
                (1..(item.currentProgress ?: 0)).map { 1 to it }
            } else {
                DB.repo.episodesBySeries(id).map { it.season to it.episode }
            }
        if (!isWaitingFor(expected, item.status, watched)) return
        NotificationHelper.notifyNewEpisode(id, item.title, expected.season.takeUnless { isAnime }, expected.number)
    }

    /** Someone still seasons behind isn't waiting for it, and someone who never marks episodes may be. */
    internal fun isWaitingFor(
        episode: NextEpisode,
        status: MediaStatus,
        watched: List<Pair<Int, Int>>,
    ): Boolean {
        if (status != MediaStatus.WATCHING && status != MediaStatus.REWATCHING) return false
        if (episode.season to episode.number in watched) return false
        val lastSeason = watched.maxOfOrNull { it.first } ?: return true
        return lastSeason == episode.season || (episode.number == 1 && lastSeason == episode.season - 1)
    }

    private val waitingStatuses = setOf(MediaStatus.WAITING_RELEASE, MediaStatus.WAITING_EPISODES)

    /** [expected] is the next episode as of the last refresh. A postponed one is still the next. */
    internal fun hasAired(
        expected: NextEpisode?,
        next: NextEpisode?,
        nowMs: Long,
    ): Boolean =
        expected != null &&
            expected.airDateMs <= nowMs &&
            (next == null || next.season != expected.season || next.number != expected.number)

    /** A series waited for follows the date of its next episode, and is queued once that one airs. */
    internal fun withSeriesStatus(
        item: MediaItem,
        tmdbStatus: String,
        allWatched: Boolean?,
        next: NextEpisode?,
        aired: Boolean,
    ): MediaItem? {
        if (aired && item.status in waitingStatuses) return item.copy(status = MediaStatus.QUEUED)
        val status = determineSeriesStatusTransition(item.status, tmdbStatus, allWatched) ?: item.status
        val releaseDate = if (status in waitingStatuses) next?.let { java.util.Date(it.airDateMs) } else item.releaseDate
        return item.copy(status = status, releaseDate = releaseDate).takeIf { it != item }
    }

    /** Null when no episode was marked: the user may have watched them all without marking. */
    internal fun allEpisodesWatched(
        data: Map<String, Any?>,
        watched: List<Pair<Int, Int>>,
    ): Boolean? {
        if (watched.isEmpty()) return null
        val seasons = (data["seasons"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        if (seasons.isEmpty()) return null
        val watchedBySeason = watched.distinct().groupingBy { it.first }.eachCount()
        return seasons.all { season ->
            val number = (season["number"] as? Number)?.toInt()
            val episodes = (season["episodes"] as? Number)?.toInt() ?: 0
            (watchedBySeason[number] ?: 0) >= episodes
        }
    }

    /**
     * Status a series should move to, or null to keep the current one. The end of the series is not
     * the end of the user's watch: Watching only moves to History once every episode is marked, and
     * a rewatch never moves, since its episodes were already marked the first time.
     */
    internal fun determineSeriesStatusTransition(
        currentStatus: MediaStatus,
        tmdbStatus: String,
        allWatched: Boolean?,
    ): MediaStatus? =
        when {
            tmdbStatus in listOf("Ended", "Canceled", "Cancelled") -> {
                val finished =
                    when (currentStatus) {
                        MediaStatus.WATCHING -> allWatched == true
                        MediaStatus.WAITING_EPISODES, MediaStatus.WAITING_RELEASE -> allWatched != false
                        else -> false
                    }
                MediaStatus.HISTORY.takeIf { finished }
            }

            tmdbStatus == "Returning Series" && currentStatus == MediaStatus.HISTORY -> {
                MediaStatus.WAITING_RELEASE
            }

            else -> {
                null
            }
        }

    /** Compara o cache local com os dados recém-buscados. Função pura, extraída para teste. */
    private val SYNCED_ACHIEVEMENT_KEYS = listOf("achievements", "totalAchievements", "achievementsUnlocked")

    fun timeToBeat(cache: Map<String, Any?>?): IgdbTimeToBeat? {
        val saved = cache?.get("timeToBeat") as? Map<*, *> ?: return null

        fun seconds(key: String) = (saved[key] as? Number)?.toInt()?.takeIf { it > 0 }
        return IgdbTimeToBeat(seconds("hastily"), seconds("normally"), seconds("completely")).takeIf { it.hasData }
    }

    internal fun hasCacheChanged(
        current: Map<String, Any?>?,
        newData: Map<String, Any?>,
    ): Boolean = current != newData

    /**
     * Decide o novo progresso de leitura a partir do progresso remoto do AniList, nunca
     * regredindo uma edição manual mais recente. Retorna null quando nenhuma atualização é
     * necessária (progresso remoto <= local).
     */
    internal fun computeMergedProgress(
        localProgress: Int?,
        remoteProgress: Int,
    ): Int? =
        app.oribu.service.sync.SyncMerge
            .mergeProgress(localProgress, remoteProgress)
}
