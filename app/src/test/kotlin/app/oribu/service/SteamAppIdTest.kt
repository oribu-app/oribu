package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class SteamAppIdTest {
    private val igdb = IgdbService("", "")

    private fun external(
        source: Double,
        uid: String,
    ) = mapOf("external_game_source" to source, "uid" to uid)

    @Test
    fun `the steam app id is the lowest one among the steam entries`() {
        val game = mapOf("external_games" to listOf(external(5.0, "100"), external(1.0, "430910"), external(1.0, "379720")))
        assertEquals(379720, igdb.steamAppId(game))
    }

    @Test
    fun `a game that is not on steam has no app id`() {
        assertNull(igdb.steamAppId(mapOf("external_games" to listOf(external(5.0, "100")))))
        assertNull(igdb.steamAppId(emptyMap()))
    }

    @Test
    fun `isthereanydeal prices are read from the v3 response`() {
        val json =
            """[{"id":"018d937f","deals":[{"shop":{"id":61,"name":"Steam"},"price":{"amount":9.99,"currency":"BRL"},
            "regular":{"amount":39.99,"currency":"BRL"},"cut":75,"url":"https://example.com/deal"}]}]"""
        val expected = ItadDeal("Steam", 9.99, 39.99, 75, "https://example.com/deal")
        assertEquals(listOf(expected), ItadService("").parsePrices(json))
        assertEquals(emptyList<ItadDeal>(), ItadService("").parsePrices("[]"))
    }

    @Test
    fun `the price history start has no fraction of a second`() {
        assertEquals("2024-12-25T21:23:10Z", ItadService("").sinceParam(Instant.parse("2026-12-25T21:23:10.123456Z"), 730))
    }
}
