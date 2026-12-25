package app.oribu.service

import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProgressServiceTest {
    private fun season(
        number: Double,
        episodes: Double,
        airDate: Double? = 1.0,
    ) = mapOf("number" to number, "episodes" to episodes, "airDate" to airDate)

    private val details = mapOf("seasons" to listOf(season(1.0, 3.0), season(2.0, 10.0), season(3.0, 8.0, airDate = 900.0)))

    private fun next(
        vararg watched: Pair<Int, Int>,
        cache: Map<String, Any?> = details,
    ) = ProgressService.nextEpisode(cache, watched.toList(), nowMs = 100)

    @Test
    fun `the next episode comes after the last watched, in the next season if needed`() {
        assertEquals(NextStep(1, 1), next())
        assertEquals(NextStep(1, 3), next(1 to 2))
        assertEquals(NextStep(2, 1), next(1 to 1, 1 to 3))
        assertNull(next(2 to 10))
        assertNull(next(cache = emptyMap()))
    }

    @Test
    fun `an episode that hasn't aired isn't next`() {
        val airing = details + ("nextEpisode" to mapOf("season" to 2.0, "number" to 4.0, "airDateMs" to 500.0))
        assertEquals(NextStep(2, 3), next(2 to 2, cache = airing))
        assertNull(next(2 to 3, cache = airing))
    }

    @Test
    fun `chapters and anime episodes stop at the last one out`() {
        fun item(
            type: MediaType,
            progress: Int?,
        ) = MediaItem(type = type, title = "", status = MediaStatus.READING, currentProgress = progress)
        val manga = mapOf("chapters" to 12.0)
        assertEquals(NextStep(null, 1), ProgressService.nextNumber(item(MediaType.MANGA, null), null, 100))
        assertEquals(NextStep(null, 12), ProgressService.nextNumber(item(MediaType.MANGA, 11), manga, 100))
        assertNull(ProgressService.nextNumber(item(MediaType.MANGA, 12), manga, 100))
        val anime = mapOf("episodes" to 24.0, "nextEpisode" to 6.0, "nextEpisodeAiringAtMs" to 500.0)
        assertEquals(NextStep(null, 5), ProgressService.nextNumber(item(MediaType.ANIME, 4), anime, 100))
        assertNull(ProgressService.nextNumber(item(MediaType.ANIME, 5), anime, 100))
    }
}
