package app.oribu.service

import app.oribu.data.db.entity.ActivityEntity
import app.oribu.data.db.entity.SeriesEpisodeEntity
import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date

class YearSummaryTest {
    private fun ms(date: String) =
        LocalDate
            .parse(date)
            .atTime(12, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun item(
        id: Int,
        type: MediaType,
        status: MediaStatus,
        completed: String? = null,
    ) = MediaItem(id = id, type = type, title = "$id", status = status, completionDate = completed?.let { Date(ms(it)) })

    private fun activity(
        id: Int,
        date: String,
        from: MediaStatus,
        to: MediaStatus,
        progress: Pair<Int?, Int?> = null to null,
    ) = ActivityEntity(
        mediaItemId = id,
        happenedAtMs = ms(date),
        statusBefore = from.dbValue,
        status = to.dbValue,
        progressBefore = progress.first,
        progress = progress.second,
    )

    private fun summary(
        items: List<MediaItem>,
        episodes: List<SeriesEpisodeEntity> = emptyList(),
        activity: List<ActivityEntity> = emptyList(),
    ) = YearSummary.of(2026, items, episodes, activity, ZoneOffset.UTC)

    @Test
    fun `the completion date wins over the day the status changed`() {
        val books =
            listOf(
                item(1, MediaType.BOOK, MediaStatus.READ, "2026-03-10"),
                item(2, MediaType.BOOK, MediaStatus.READ, "2019-01-01"),
            )
        val log = listOf(activity(2, "2026-05-01", MediaStatus.READING, MediaStatus.READ))
        val result = summary(books, activity = log)
        assertEquals(listOf("1"), result.finished.map { it.item.title })
        assertEquals(1, result.finishedByMonth[2])
    }

    @Test
    fun `a reread counts in its own year`() {
        val book = item(1, MediaType.BOOK, MediaStatus.READ, "2019-01-01")
        val log = listOf(activity(1, "2026-05-01", MediaStatus.REREADING, MediaStatus.READ))
        assertEquals(mapOf(MediaType.BOOK to 1), summary(listOf(book), activity = log).finishedByType)
    }

    @Test
    fun `a series finishes with its last episode`() {
        val done = item(1, MediaType.SERIES, MediaStatus.HISTORY)
        val watching = item(2, MediaType.SERIES, MediaStatus.WATCHING)

        fun episode(
            id: Int,
            number: Int,
            date: String,
        ) = SeriesEpisodeEntity(mediaItemId = id, season = 1, episode = number, watchedAtMs = ms(date))
        val episodes = listOf(episode(1, 1, "2025-12-30"), episode(1, 2, "2026-01-02"), episode(2, 1, "2026-02-01"))
        val result = summary(listOf(done, watching), episodes)
        assertEquals(listOf("1"), result.finished.map { it.item.title })
        assertEquals(2, result.episodesWatched)
    }

    @Test
    fun `progress adds up by type and never goes down`() {
        val items = listOf(item(1, MediaType.MANGA, MediaStatus.READING), item(2, MediaType.BOOK, MediaStatus.READING))
        val reading = MediaStatus.READING
        val log =
            listOf(
                activity(1, "2025-12-31", reading, reading, null to 10),
                activity(1, "2026-01-01", reading, reading, 10 to 15),
                activity(1, "2026-01-02", reading, reading, 15 to 12),
                activity(2, "2026-01-03", reading, reading, null to 40),
            )
        val result = summary(items, activity = log)
        assertEquals(5, result.chaptersRead)
        assertEquals(40, result.pagesRead)
    }
}
