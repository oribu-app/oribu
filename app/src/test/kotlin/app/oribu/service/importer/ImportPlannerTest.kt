package app.oribu.service.importer

import app.oribu.model.ApiSearchResult
import app.oribu.model.GameConsole
import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import app.oribu.model.TypedResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImportPlannerTest {
    private val anime =
        ImportEntry(ImportIdType.MAL_ANIME, "1", MediaType.ANIME, "Bebop", MediaStatus.WATCHED, rating = 4.5, progress = 26)
    private val bebop = ApiSearchResult("100", "Cowboy Bebop", episodes = 26, apiSource = "anilist")
    private val found = Lookup.Found(TypedResult(MediaType.ANIME, bebop))

    private fun plan(
        entry: ImportEntry,
        lookup: Lookup,
        vararg library: MediaItem,
    ) = ImportPlanner.plan(ParsedImport(ImportSource.MYANIMELIST, listOf(entry), emptyList()), mapOf(entry to lookup), library.toList())

    @Test
    fun `importing the same file again changes nothing`() {
        val added = plan(anime, found).additions.single()
        assertEquals("Cowboy Bebop", added.title)
        assertEquals(26, added.totalProgress)

        val again = plan(anime, found, added.copy(id = 7))
        assertEquals(emptyList<MediaItem>(), again.additions)
        assertEquals(emptyList<ImportUpdate>(), again.updates)
        assertEquals(1, again.unchanged)
    }

    @Test
    fun `the user's own data is kept`() {
        val local =
            MediaItem(
                id = 7,
                type = MediaType.ANIME,
                title = "x",
                status = MediaStatus.REWATCHING,
                rating = 2.0,
                currentProgress = 5,
                externalId = "100",
                apiSource = "anilist",
            )
        assertEquals(local.copy(currentProgress = 26), ImportPlanner.merge(local, anime))
        assertNull(ImportPlanner.merge(local.copy(currentProgress = 30), anime))
    }

    @Test
    fun `an IMDb rating doesn't finish a series being watched`() {
        val rated = ImportEntry(ImportIdType.IMDB, "tt0903747", MediaType.SERIES, "x", MediaStatus.HISTORY, rating = 4.5)
        val local = MediaItem(id = 7, type = MediaType.SERIES, title = "x", status = MediaStatus.WATCHING)
        assertEquals(local.copy(rating = 4.5), ImportPlanner.merge(local, rated))
    }

    @Test
    fun `doubts go to the user`() {
        val manual = MediaItem(id = 7, type = MediaType.ANIME, title = "cowboy bebop", status = MediaStatus.QUEUED)
        assertEquals(ImportIssue.POSSIBLE_DUPLICATE, plan(anime, found, manual).pending.single().issue)
        assertEquals(ImportIssue.NOT_FOUND, plan(anime, Lookup.NotFound).pending.single().issue)
        assertEquals(ImportIssue.LOOKUP_FAILED, plan(anime, Lookup.Failed).pending.single().issue)
    }

    @Test
    fun `time played on Steam doesn't go to another platform`() {
        val steam = ImportEntry(ImportIdType.STEAM, "504230", MediaType.GAME, "Celeste", MediaStatus.QUEUED, playedMinutes = 90)
        val celeste = Lookup.Found(TypedResult(MediaType.GAME, ApiSearchResult("26226", "Celeste", apiSource = "igdb")))
        val onSwitch =
            MediaItem(
                id = 7,
                type = MediaType.GAME,
                title = "Celeste",
                status = MediaStatus.FINISHED,
                console = GameConsole.NS,
                externalId = "26226",
                apiSource = "igdb",
            )
        assertEquals(ImportIssue.POSSIBLE_DUPLICATE, plan(steam, celeste, onSwitch).pending.single().issue)
        assertEquals(1, plan(steam, celeste, onSwitch.copy(console = GameConsole.STEAM)).updates.size)
    }
}
