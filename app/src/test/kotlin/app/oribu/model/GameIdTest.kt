package app.oribu.model

import app.oribu.data.db.entity.MediaItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameIdTest {
    private fun game(
        externalId: String,
        apiSource: String?,
    ) = MediaItem(
        type = MediaType.GAME,
        title = "Doom",
        status = MediaStatus.QUEUED,
        console = GameConsole.STEAM,
        externalId = externalId,
        apiSource = apiSource,
    )

    private fun idReadBack(saved: String) = MediaItemEntity.fromDomain(game(saved, "igdb")).toDomain().externalId

    @Test
    fun `ids saved as decimals are read as integers and other ids are kept`() {
        assertEquals("1234", idReadBack("1234.0"))
        assertEquals("1230", idReadBack("1230"))
        assertEquals("wikidata:Game 2.0", idReadBack("wikidata:Game 2.0"))
    }

    @Test
    fun `an igdb id is never used as a steam app id`() {
        assertNull(game("1234", "igdb").steamAppId)
        assertEquals(1234, game("1234", null).steamAppId)
    }

    @Test
    fun `a game added from the bundled catalog is still found after igdb identifies it`() {
        val result = ApiSearchResult(externalId = "1234", title = "Doom", apiSource = "igdb")
        assertTrue(result.isInLibrary(setOf("1234")))
        assertTrue(result.isInLibrary(setOf("wikidata:Doom")))
        assertFalse(result.isInLibrary(setOf("wikidata:Doom II")))
    }

    @Test
    fun `the title of a catalog game is read back from its id`() {
        assertEquals("wikidata: the game", ApiSearchResult.bundledGameTitle(ApiSearchResult.bundledGameId("wikidata: the game")))
        assertNull(ApiSearchResult.bundledGameTitle("1942"))
        assertNull(ApiSearchResult.bundledGameTitle(null))
    }
}
