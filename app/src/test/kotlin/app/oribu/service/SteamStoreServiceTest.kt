package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SteamStoreServiceTest {
    private val store = SteamStoreService()

    @Test
    fun `a store page is read`() {
        val json =
            """{"10":{"success":true,"data":{"short_description":"A game.","header_image":"https://example.com/header.jpg",
            "developers":["One","Two"],"publishers":["Three"],"genres":[{"id":"1","description":"Action"},{"id":"23","description":"Indie"}],
            "screenshots":[{"id":0,"path_full":"https://example.com/a.jpg"}]}}}"""
        val expected =
            SteamStoreGame(
                "A game.",
                "https://example.com/header.jpg",
                "One, Two",
                "Three",
                "Action, Indie",
                listOf("https://example.com/a.jpg"),
            )
        assertEquals(expected, store.parse(json, 10))
    }

    @Test
    fun `a game the store no longer has is not an error`() {
        assertNull(store.parse("""{"10":{"success":false}}""", 10))
        assertNull(store.parse("null", 10))
    }
}
