package app.oribu.service

import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

/**
 * Testes das regras de negócio puras extraídas de [MediaCacheService], que originalmente
 * viviam embutidas em funções `suspend` dependentes dos singletons `DB`/`ApiServices`.
 * Não requerem Android/Robolectric — rodam como testes JVM puros.
 */
class MediaCacheServiceLogicTest {
    private val day = 24 * 60 * 60 * 1000L

    private fun item(
        id: Int,
        status: MediaStatus,
        externalId: String? = "1",
    ) = MediaItem(id = id, type = MediaType.GAME, title = "", status = status, externalId = externalId)

    @Test
    fun `refresh starts with the oldest and skips what was checked recently`() {
        val items =
            listOf(
                item(1, MediaStatus.PLAYING),
                item(2, MediaStatus.PLAYING),
                item(3, MediaStatus.PLAYING),
                item(4, MediaStatus.FINISHED),
                item(5, MediaStatus.FINISHED),
                item(6, MediaStatus.PLAYING, externalId = null),
            )
        val now = 100 * day
        val lastChecks = mapOf(1 to now - day, 2 to now - 1000, 4 to now - 2 * day, 5 to now - 8 * day)

        fun ids(everything: Boolean) = MediaCacheService.itemsToRefresh(items, lastChecks, now, everything).map { it.id }

        assertEquals(listOf(3, 5, 1), ids(everything = false))
        assertEquals(listOf(3, 5, 4, 1, 2), ids(everything = true))
    }

    @Test
    fun `completion times are read back from the cache`() {
        val cache = mapOf("timeToBeat" to mapOf("hastily" to 38296.0, "completely" to 0.0))
        assertEquals(IgdbTimeToBeat(hastily = 38296), MediaCacheService.timeToBeat(cache))
        assertNull(MediaCacheService.timeToBeat(mapOf("timeToBeat" to emptyMap<String, Any?>())))
        assertNull(MediaCacheService.timeToBeat(null))
    }

    @Test
    fun `manga on hiatus is paused and only a paused one moves on`() {
        assertEquals(MediaStatus.ON_HOLD, MediaCacheService.determineMangaStatusTransition(MediaStatus.READING, "Hiatus"))
        assertNull(MediaCacheService.determineMangaStatusTransition(MediaStatus.READ, "Hiatus"))
        assertEquals(MediaStatus.READING, MediaCacheService.determineMangaStatusTransition(MediaStatus.ON_HOLD, "Ongoing"))
        assertEquals(MediaStatus.READ, MediaCacheService.determineMangaStatusTransition(MediaStatus.ON_HOLD, "Cancelled"))
        assertNull(MediaCacheService.determineMangaStatusTransition(MediaStatus.READING, "Ongoing"))
    }

    // ── determineSeriesStatusTransition ─────────────────────────────────────────

    private val twoSeasons =
        mapOf("seasons" to listOf(mapOf("number" to 1, "episodes" to 2), mapOf("number" to 2, "episodes" to 1)))

    @Test
    fun `ended series moves to history only after every episode is watched`() {
        listOf("Ended", "Canceled", "Cancelled").forEach { ended ->
            assertEquals(MediaStatus.HISTORY, MediaCacheService.determineSeriesStatusTransition(MediaStatus.WATCHING, ended, true))
            assertNull(MediaCacheService.determineSeriesStatusTransition(MediaStatus.WATCHING, ended, false))
            assertNull(MediaCacheService.determineSeriesStatusTransition(MediaStatus.WATCHING, ended, null))
        }
    }

    @Test
    fun `waiting for a series that ended moves to history unless episodes are left`() {
        val waiting = MediaStatus.WAITING_RELEASE
        assertEquals(MediaStatus.HISTORY, MediaCacheService.determineSeriesStatusTransition(waiting, "Ended", null))
        assertEquals(MediaStatus.HISTORY, MediaCacheService.determineSeriesStatusTransition(waiting, "Ended", true))
        assertNull(MediaCacheService.determineSeriesStatusTransition(waiting, "Ended", false))
    }

    @Test
    fun `ended series keeps every other status`() {
        listOf(MediaStatus.REWATCHING, MediaStatus.QUEUED, MediaStatus.DROPPED, MediaStatus.HISTORY).forEach { status ->
            assertNull(MediaCacheService.determineSeriesStatusTransition(status, "Ended", true))
        }
    }

    @Test
    fun `all episodes watched compares each season`() {
        assertEquals(true, MediaCacheService.allEpisodesWatched(twoSeasons, listOf(1 to 1, 1 to 2, 2 to 1)))
        assertEquals(false, MediaCacheService.allEpisodesWatched(twoSeasons, listOf(1 to 1, 1 to 2)))
        assertEquals(false, MediaCacheService.allEpisodesWatched(twoSeasons, listOf(0 to 1, 1 to 1, 1 to 2)))
        assertNull(MediaCacheService.allEpisodesWatched(twoSeasons, emptyList()))
        assertNull(MediaCacheService.allEpisodesWatched(emptyMap(), listOf(1 to 1)))
    }

    @Test
    fun `returning series from history moves to waiting release`() {
        val result = MediaCacheService.determineSeriesStatusTransition(MediaStatus.HISTORY, "Returning Series", null)
        assertEquals(MediaStatus.WAITING_RELEASE, result)
    }

    @Test
    fun `returning series from watching stays unchanged`() {
        val result = MediaCacheService.determineSeriesStatusTransition(MediaStatus.WATCHING, "Returning Series", null)
        assertNull(result)
    }

    @Test
    fun `a returning series waits for its next episode and is queued once it airs`() {
        val expected = NextEpisode(season = 2, number = 1, airDateMs = 1_000)
        val following = NextEpisode(season = 2, number = 2, airDateMs = 5_000)
        assertFalse(MediaCacheService.hasAired(null, following, 2_000))
        assertFalse(MediaCacheService.hasAired(expected, expected, 500))
        assertFalse(MediaCacheService.hasAired(expected, expected.copy(airDateMs = 9_000), 2_000))
        assertTrue(MediaCacheService.hasAired(expected, following, 2_000))
        assertTrue(MediaCacheService.hasAired(expected, null, 2_000))

        val watched = MediaItem(type = MediaType.SERIES, title = "Série", status = MediaStatus.HISTORY, addedDate = Date(0))
        val waiting = MediaCacheService.withSeriesStatus(watched, "Returning Series", null, expected, aired = false)!!
        assertEquals(MediaStatus.WAITING_RELEASE, waiting.status)
        assertEquals(Date(1_000), waiting.releaseDate)
        assertNull(MediaCacheService.withSeriesStatus(waiting, "Returning Series", null, expected, aired = false))
        val queued = MediaCacheService.withSeriesStatus(waiting, "Ended", null, null, aired = true)
        assertEquals(MediaStatus.QUEUED, queued?.status)
    }

    @Test
    fun `a new episode is only news to who is waiting for it`() {
        val premiere = NextEpisode(season = 3, number = 1, airDateMs = 0)
        val later = NextEpisode(season = 3, number = 4, airDateMs = 0)
        assertTrue(MediaCacheService.isWaitingFor(later, MediaStatus.WATCHING, emptyList()))
        assertTrue(MediaCacheService.isWaitingFor(later, MediaStatus.WATCHING, listOf(3 to 1)))
        assertTrue(MediaCacheService.isWaitingFor(premiere, MediaStatus.WATCHING, listOf(2 to 8)))
        assertFalse(MediaCacheService.isWaitingFor(later, MediaStatus.WATCHING, listOf(2 to 8)))
        assertFalse(MediaCacheService.isWaitingFor(later, MediaStatus.WATCHING, listOf(3 to 4)))
        assertFalse(MediaCacheService.isWaitingFor(later, MediaStatus.HISTORY, emptyList()))
    }

    @Test
    fun `the next episode is read back from the cache of a series and of an anime`() {
        val saved = mapOf("season" to 2.0, "number" to 5.0, "airDateMs" to 9.0)
        assertEquals(NextEpisode(2, 5, 9), NextEpisode.fromCache(mapOf("nextEpisode" to saved)))
        assertEquals(NextEpisode(1, 5, 9), NextEpisode.fromCache(mapOf("nextEpisode" to 5.0, "nextEpisodeAiringAtMs" to 9.0)))
        assertNull(NextEpisode.fromCache(mapOf("nextEpisode" to null)))
    }

    @Test
    fun `unknown tmdb status never triggers a transition`() {
        val result = MediaCacheService.determineSeriesStatusTransition(MediaStatus.WATCHING, "In Production", null)
        assertNull(result)
    }

    // ── Release dates ─────────────────────────────────────────────────────────

    @Test
    fun `an IGDB release day is the same day in every time zone`() {
        listOf("America/Sao_Paulo", "UTC", "Asia/Tokyo").map { ZoneId.of(it) }.forEach { zone ->
            val day = igdbDate(1_431_993_600, zone).toInstant().atZone(zone).toLocalDate()
            assertEquals(LocalDate.of(2015, 5, 19), day)
        }
    }

    @Test
    fun `an item waited for follows its release date and is queued once released`() {
        val waiting =
            MediaItem(
                id = 1,
                type = MediaType.GAME,
                title = "Game",
                status = MediaStatus.WAITING_RELEASE,
                addedDate = Date(0),
                releaseDate = Date(100),
            )
        assertNull(MediaCacheService.withRelease(waiting, releaseMs = 100, nowMs = 50))
        assertEquals(waiting.copy(releaseDate = Date(200)), MediaCacheService.withRelease(waiting, releaseMs = 200, nowMs = 150))
        assertEquals(waiting.copy(status = MediaStatus.QUEUED), MediaCacheService.withRelease(waiting, releaseMs = 100, nowMs = 100))
        assertNull(MediaCacheService.withRelease(waiting.copy(status = MediaStatus.PLAYING), releaseMs = 200, nowMs = 150))
    }

    // ── hasCacheChanged ──────────────────────────────────────────────────────────

    @Test
    fun `identical maps are not considered changed`() {
        val current = mapOf("title" to "Foo", "episodes" to 12)
        val newData = mapOf("title" to "Foo", "episodes" to 12)
        assertEquals(false, MediaCacheService.hasCacheChanged(current, newData))
    }

    @Test
    fun `maps with same entries in different order are not considered changed`() {
        val current = mapOf("title" to "Foo", "episodes" to 12)
        val newData = mapOf("episodes" to 12, "title" to "Foo")
        assertEquals(false, MediaCacheService.hasCacheChanged(current, newData))
    }

    @Test
    fun `differing values are considered changed`() {
        val current = mapOf("title" to "Foo", "episodes" to 12)
        val newData = mapOf("title" to "Foo", "episodes" to 13)
        assertEquals(true, MediaCacheService.hasCacheChanged(current, newData))
    }

    @Test
    fun `null current cache is considered changed`() {
        val newData = mapOf("title" to "Foo")
        assertEquals(true, MediaCacheService.hasCacheChanged(null, newData))
    }

    // ── computeMergedProgress ────────────────────────────────────────────────────

    @Test
    fun `remote progress ahead of local advances progress`() {
        val result = MediaCacheService.computeMergedProgress(localProgress = 10, remoteProgress = 15)
        assertEquals(15, result)
    }

    @Test
    fun `remote progress equal to local does not update`() {
        val result = MediaCacheService.computeMergedProgress(localProgress = 10, remoteProgress = 10)
        assertNull(result)
    }

    @Test
    fun `remote progress behind local never regresses a manual edit`() {
        val result = MediaCacheService.computeMergedProgress(localProgress = 20, remoteProgress = 10)
        assertNull(result)
    }

    @Test
    fun `null local progress is treated as zero`() {
        val result = MediaCacheService.computeMergedProgress(localProgress = null, remoteProgress = 1)
        assertEquals(1, result)
    }

    @Test
    fun `null local progress with zero remote does not update`() {
        val result = MediaCacheService.computeMergedProgress(localProgress = null, remoteProgress = 0)
        assertNull(result)
    }
}
