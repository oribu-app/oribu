package app.oribu.service.importer

import app.oribu.model.ApiSearchResult
import app.oribu.model.GameConsole
import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import app.oribu.model.TypedResult
import app.oribu.service.sync.SyncMerge
import java.util.Date

/** Decides what an import does to the library. It only adds: nothing is removed or moved back. */
internal object ImportPlanner {
    private val finishedStatuses = setOf(MediaStatus.WATCHED, MediaStatus.HISTORY, MediaStatus.READ)

    fun plan(
        parsed: ParsedImport,
        lookups: Map<ImportEntry, Lookup>,
        library: List<MediaItem>,
        now: Date = Date(),
    ): ImportPlan {
        val additions = mutableListOf<MediaItem>()
        val updates = mutableListOf<ImportUpdate>()
        val pending = parsed.pending.toMutableList()
        val touched = mutableSetOf<Int>()
        var unchanged = 0
        parsed.entries.forEach { entry ->
            val item =
                when (val lookup = lookups[entry]) {
                    is Lookup.Found -> {
                        newItem(entry, lookup.match, now)
                    }

                    Lookup.NotFound -> {
                        pending += PendingEntry(entry.title, ImportIssue.NOT_FOUND)
                        return@forEach
                    }

                    Lookup.Failed, null -> {
                        pending += PendingEntry(entry.title, ImportIssue.LOOKUP_FAILED)
                        return@forEach
                    }
                }
            val existing = library.firstOrNull { isSameWork(it, item) || isSameSteamGame(it, entry) }
            val existingId = existing?.id
            when {
                // Two editions of a book, for instance, are the same work.
                additions.any { isSameWork(it, item) } || (existingId != null && !touched.add(existingId)) -> {
                    pending += PendingEntry(entry.title, ImportIssue.REPEATED_IN_FILE)
                }

                existing != null && existingId != null -> {
                    if (merge(existing, entry) == null) {
                        unchanged++
                    } else {
                        updates += ImportUpdate(existingId, entry)
                    }
                }

                library.any { isPossibleDuplicate(it, item, entry) } -> {
                    pending += PendingEntry(entry.title, ImportIssue.POSSIBLE_DUPLICATE)
                }

                else -> {
                    additions += item
                }
            }
        }
        return ImportPlan(parsed.source, additions, updates, unchanged, pending)
    }

    /** What the entry adds to an item already in the library, or null when it adds nothing. */
    fun merge(
        local: MediaItem,
        entry: ImportEntry,
    ): MediaItem? {
        // IMDb only tells that a series was rated, which many do while still watching it.
        val ratedOnly = entry.idType == ImportIdType.IMDB && entry.type == MediaType.SERIES
        val status = SyncMerge.mergeStatus(local.status, entry.status).takeUnless { ratedOnly } ?: local.status
        val completionDate = if (status in finishedStatuses) SyncMerge.mergeDate(local.completionDate, entry.completionDate) else null
        return local
            .copy(
                status = status,
                rating = SyncMerge.mergeRating(local.rating, entry.rating) ?: local.rating,
                currentProgress = entry.progress?.let { SyncMerge.mergeProgress(local.currentProgress, it) } ?: local.currentProgress,
                playedMinutes = entry.playedMinutes?.let { SyncMerge.mergeProgress(local.playedMinutes, it) } ?: local.playedMinutes,
                readingStartDate = SyncMerge.mergeDate(local.readingStartDate, entry.startDate) ?: local.readingStartDate,
                completionDate = completionDate ?: local.completionDate,
                bookReviewText = local.bookReviewText?.ifBlank { null } ?: entry.review,
                personalNotes = local.personalNotes?.ifBlank { null } ?: entry.notes,
            ).takeIf { it != local }
    }

    fun isSameWork(
        a: MediaItem,
        b: MediaItem,
    ): Boolean =
        sameKind(a.type, b.type) &&
            a.externalId != null &&
            a.externalId == b.externalId &&
            (a.apiSource == b.apiSource || a.apiSource == null) &&
            // The time played on one platform says nothing about the others.
            a.console?.isSteam == b.console?.isSteam

    private fun isSameSteamGame(
        item: MediaItem,
        entry: ImportEntry,
    ): Boolean =
        entry.idType == ImportIdType.STEAM &&
            item.type == MediaType.GAME &&
            item.console?.isSteam == true &&
            (item.steamAppId?.toString() == entry.id || item.externalId == ApiSearchResult.bundledGameId(entry.title))

    /** Two works of one source may share a title; the same title in two sources needs the user to tell. */
    private fun isPossibleDuplicate(
        item: MediaItem,
        new: MediaItem,
        entry: ImportEntry,
    ): Boolean {
        if (!sameKind(item.type, new.type)) return false
        if (item.externalId != null && item.apiSource == new.apiSource) return item.externalId == new.externalId
        return item.title.trim().lowercase() in setOf(new.title.trim().lowercase(), entry.title.trim().lowercase())
    }

    private fun sameKind(
        a: MediaType,
        b: MediaType,
    ): Boolean = kind(a) == kind(b)

    private fun kind(type: MediaType): MediaType = if (type == MediaType.WEBTOON) MediaType.MANGA else type

    private fun newItem(
        entry: ImportEntry,
        match: TypedResult,
        now: Date,
    ): MediaItem {
        val result = match.result
        return MediaItem(
            type = match.type,
            // Open Library names a work in its original language, not in the edition's.
            title = if (match.type == MediaType.BOOK) entry.title else result.title,
            status = entry.status,
            rating = entry.rating,
            personalNotes = entry.notes,
            bookReviewText = entry.review,
            coverUrl = result.coverUrl,
            completionDate = entry.completionDate.takeIf { entry.status in finishedStatuses },
            addedDate = entry.addedDate ?: now,
            console = GameConsole.STEAM.takeIf { entry.idType == ImportIdType.STEAM },
            currentProgress = entry.progress,
            totalProgress = result.episodes ?: result.chapters ?: result.pages,
            playedMinutes = entry.playedMinutes,
            releaseDate = result.releaseDate,
            genre = result.genre,
            developer = result.developer,
            externalId = result.externalId,
            apiSource = result.apiSource,
            readingStartDate = entry.startDate,
            lastActivityDate = entry.completionDate ?: entry.startDate,
        )
    }
}
