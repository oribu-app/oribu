package app.oribu.service

import app.oribu.model.GameExtras
import app.oribu.model.GameVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameExtrasTest {
    private val igdb = IgdbService("", "")

    @Test
    fun `extras are read from the igdb response`() {
        val game =
            mapOf(
                "storyline" to "A knight explores a ruined kingdom.",
                "themes" to listOf(mapOf("name" to "4X (explore, expand, exploit, and exterminate)"), mapOf("name" to "Fantasy")),
                "game_modes" to listOf(mapOf("name" to "Single player")),
                "screenshots" to listOf(mapOf("url" to "//images.example.com/t_thumb/a.jpg")),
                "videos" to listOf(mapOf("name" to "Trailer", "video_id" to "abc"), mapOf("name" to "Removed")),
            )
        val expected =
            GameExtras(
                storyline = "A knight explores a ruined kingdom.",
                themes = listOf("4X", "Fantasy"),
                gameModes = listOf("Single player"),
                screenshots = listOf("https://images.example.com/t_screenshot_big/a.jpg"),
                videos = listOf(GameVideo("abc", "Trailer")),
            )
        assertEquals(expected, igdb.gameExtras(game))
    }

    @Test
    fun `a storyline that repeats the summary is dropped`() {
        assertNull(igdb.gameExtras(mapOf("storyline" to "Same", "summary" to "Same")).storyline)
        assertEquals(GameExtras(null, emptyList(), emptyList(), emptyList(), emptyList()), igdb.gameExtras(emptyMap()))
    }
}
