package app.oribu.service

import app.oribu.data.db.DB
import app.oribu.model.MediaItem
import app.oribu.model.MediaType
import java.util.Date

/** The next episode or chapter of an item. Only series have a [season]. */
data class NextStep(
    val season: Int?,
    val number: Int,
)

/** Moves series, anime and manga one step forward without opening them. */
object ProgressService {
    /** Null when there's nothing left to watch or read, or the next episode hasn't aired yet. */
    suspend fun nextStep(item: MediaItem): NextStep? {
        val id = item.id ?: return null
        val now = System.currentTimeMillis()
        return when (item.type) {
            MediaType.SERIES -> {
                nextEpisode(DB.cache.load(id), DB.repo.episodesBySeries(id).map { it.season to it.episode }, now)
            }

            MediaType.ANIME, MediaType.MANGA, MediaType.WEBTOON -> {
                nextNumber(item, DB.cache.load(id), now)
            }

            else -> {
                null
            }
        }
    }

    /** Marks the next step as done and returns it, or null when nothing changed. The status stays for the user to decide. */
    suspend fun advance(id: Int): NextStep? {
        val item = DB.repo.getById(id) ?: return null
        val step = nextStep(item) ?: return null
        if (step.season != null) {
            DB.repo.markEpisode(
                mediaItemId = id,
                season = step.season,
                episode = step.number,
                episodeName = episodeName(DB.cache.load(id), step),
                seriesName = item.title,
                coverUrl = item.coverUrl,
            )
            return step
        }
        // A second tap may have read the same step before the first one was saved.
        val changed =
            DB.repo.modify(id) { current ->
                current
                    .copy(currentProgress = step.number, lastActivityDate = Date())
                    .takeIf { (current.currentProgress ?: 0) == step.number - 1 }
            }
        return step.takeIf { changed != null }
    }

    /** The first one after the last watched: those skipped before it were left out on purpose. */
    internal fun nextEpisode(
        details: Map<String, Any?>?,
        watched: List<Pair<Int, Int>>,
        nowMs: Long,
    ): NextStep? {
        val last = watched.maxWithOrNull(compareBy({ it.first }, { it.second }))
        val seasons = (details?.get("seasons") as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        val next =
            seasons
                .filter { ((it["airDate"] as? Number)?.toLong() ?: 0) <= nowMs }
                .mapNotNull { season ->
                    val number = (season["number"] as? Number)?.toInt() ?: return@mapNotNull null
                    val episodes = (season["episodes"] as? Number)?.toInt() ?: 0
                    val episode = if (last != null && number == last.first) last.second + 1 else 1
                    NextStep(number, episode).takeIf { episode <= episodes && number >= (last?.first ?: 0) }
                }.minByOrNull { it.season ?: 0 } ?: return null
        val upcoming = NextEpisode.fromCache(details)?.takeIf { it.airDateMs > nowMs } ?: return next
        val aired = compareValuesBy(next, NextStep(upcoming.season, upcoming.number), { it.season }, { it.number }) < 0
        return next.takeIf { aired }
    }

    internal fun nextNumber(
        item: MediaItem,
        details: Map<String, Any?>?,
        nowMs: Long,
    ): NextStep? {
        val number = (item.currentProgress ?: 0) + 1
        val isAnime = item.type == MediaType.ANIME
        val total = (details?.get(if (isAnime) "episodes" else "chapters") as? Number)?.toInt() ?: item.totalProgress
        if (total != null && total > 0 && number > total) return null
        val upcoming = NextEpisode.fromCache(details)?.takeIf { isAnime && it.airDateMs > nowMs }
        if (upcoming != null && number >= upcoming.number) return null
        return NextStep(season = null, number = number)
    }

    private fun episodeName(
        details: Map<String, Any?>?,
        step: NextStep,
    ): String? {
        val season = (details?.get("episodeDetails") as? Map<*, *>)?.get(step.season.toString()) as? Map<*, *>
        return (season?.get(step.number.toString()) as? Map<*, *>)?.get("name") as? String
    }
}
