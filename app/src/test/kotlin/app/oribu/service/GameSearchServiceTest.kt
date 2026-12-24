package app.oribu.service

import app.oribu.model.ApiSearchResult
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Date

class GameSearchServiceTest {
    private val now = Date(1_000_000_000_000)

    private fun game(
        title: String,
        source: String,
        cover: String? = null,
        year: Int = 0,
    ) = ApiSearchResult(
        externalId = "$source:$title",
        title = title,
        coverUrl = cover,
        releaseDate = Date(now.time + year * 31_536_000_000),
        apiSource = source,
    )

    private fun merge(
        dataset: List<ApiSearchResult>,
        igdb: List<ApiSearchResult>,
    ) = GameSearchService().mergeResults(dataset, igdb, "doom", now).map { it.externalId }

    @Test
    fun `catalog games without a cover fill in after igdb ones and never repeat a name`() {
        val dataset = listOf(game("Doom", "wikidata", year = -1), game("Doom RPG", "wikidata", year = -2))
        val igdb = listOf(game("DOOM", "igdb", "cover", -9))
        assertEquals(listOf("igdb:DOOM", "wikidata:Doom RPG"), merge(dataset, igdb))
    }

    @Test
    fun `catalog games are the results when igdb returns nothing`() {
        assertEquals(listOf("wikidata:Doom"), merge(listOf(game("Doom", "wikidata")), emptyList()))
    }

    @Test
    fun `a covered name only repeats for a future release`() {
        val dataset = listOf(game("Doom", "cached", "cover", -5))
        assertEquals(listOf("cached:Doom"), merge(dataset, listOf(game("Doom", "igdb", "cover", -1))))
        assertEquals(listOf("igdb:Doom", "cached:Doom"), merge(dataset, listOf(game("Doom", "igdb", "cover", 1))))
    }
}
