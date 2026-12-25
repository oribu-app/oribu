package app.oribu.service

import app.oribu.data.db.DB
import app.oribu.data.db.entity.ActivityEntity
import app.oribu.data.db.entity.SeriesEpisodeEntity
import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class FinishedItem(
    val item: MediaItem,
    val date: LocalDate,
)

/** What the user did in a year, for goals and the year in review. An item finished again counts again. */
data class YearSummary(
    val finished: List<FinishedItem>,
    val episodesWatched: Int,
    val chaptersRead: Int,
    val pagesRead: Int,
    val playedMinutes: Int,
) {
    val finishedByType: Map<MediaType, Int> get() = finished.groupingBy { it.item.type }.eachCount()

    /** From January to December. */
    val finishedByMonth: List<Int> get() = (1..12).map { month -> finished.count { it.date.monthValue == month } }

    companion object {
        private val finishedStatuses =
            setOf(
                MediaStatus.COMPLETED,
                MediaStatus.FINISHED,
                MediaStatus.PLATINUM,
                MediaStatus.WATCHED,
                MediaStatus.CONCLUDED,
                MediaStatus.HISTORY,
                MediaStatus.READ,
            )
        private val repeatStatuses = setOf(MediaStatus.REPLAYING, MediaStatus.REWATCHING, MediaStatus.REREADING)

        suspend fun load(year: Int): YearSummary = of(year, DB.repo.getAll(), DB.repo.getAllEpisodes(), DB.repo.getAllActivity())

        internal fun of(
            year: Int,
            items: List<MediaItem>,
            episodes: List<SeriesEpisodeEntity>,
            activity: List<ActivityEntity>,
            zone: ZoneId = ZoneId.systemDefault(),
        ): YearSummary {
            fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

            val activityOf = activity.groupBy { it.mediaItemId }
            val lastWatchedMs = episodes.groupBy { it.mediaItemId }.mapValues { (_, seen) -> seen.maxOf { it.watchedAtMs } }
            val finished =
                items.flatMap { item ->
                    finishedAtMs(item, activityOf[item.id].orEmpty(), lastWatchedMs[item.id])
                        .map { FinishedItem(item, day(it)) }
                        .filter { it.date.year == year }
                }
            val typeOf = items.associate { it.id to it.type }
            val inYear = activity.filter { day(it.happenedAtMs).year == year }

            fun progress(vararg types: MediaType) =
                inYear.filter { typeOf[it.mediaItemId] in types }.sumOf { gain(it.progressBefore, it.progress) }
            return YearSummary(
                finished = finished.sortedBy { it.date },
                episodesWatched = episodes.count { day(it.watchedAtMs).year == year } + progress(MediaType.ANIME),
                chaptersRead = progress(MediaType.MANGA, MediaType.WEBTOON),
                pagesRead = progress(MediaType.BOOK),
                playedMinutes = inYear.sumOf { gain(it.playedMinutesBefore, it.playedMinutes) },
            )
        }

        /**
         * The completion date is the user's word on it. Series have none, and move to History by
         * themselves: they finish with the last episode watched.
         */
        private fun finishedAtMs(
            item: MediaItem,
            activity: List<ActivityEntity>,
            lastWatchedMs: Long?,
        ): List<Long> {
            val completions =
                activity.filter {
                    MediaStatus.fromDb(it.status) in finishedStatuses && MediaStatus.fromDb(it.statusBefore) !in finishedStatuses
                }
            val (repeats, firsts) = completions.partition { MediaStatus.fromDb(it.statusBefore) in repeatStatuses }
            val first =
                item.completionDate?.time
                    ?: lastWatchedMs.takeIf { item.status in finishedStatuses }
                    ?: firsts.maxOfOrNull { it.happenedAtMs }
            // Finishing again also moves the completion date of some types.
            return (listOfNotNull(first) + repeats.map { it.happenedAtMs }).distinctBy { it / DAY_MS }
        }

        private const val DAY_MS = 24 * 60 * 60 * 1000L

        private fun gain(
            before: Int?,
            after: Int?,
        ): Int = ((after ?: 0) - (before ?: 0)).coerceAtLeast(0)
    }
}
