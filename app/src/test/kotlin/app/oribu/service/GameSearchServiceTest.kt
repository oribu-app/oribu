package app.oribu.service

import app.oribu.model.ApiSearchResult
import app.oribu.model.distinctTitles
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
    fun `games that share a name are all kept and the same game never repeats`() {
        val old = game("Doom", "igdb", "cover", -9).copy(externalId = "1")
        val new = game("Doom", "igdb", "cover", -1).copy(externalId = "2")
        assertEquals(listOf("2", "1"), merge(listOf(old), listOf(new)))
        assertEquals(listOf("2", "1"), merge(listOf(old), listOf(old, new)))
    }

    @Test
    fun `igdb search keeps namesakes apart from entries ranked below them`() {
        fun raw(
            id: Double,
            votes: Double,
        ) = mapOf("id" to id, "name" to "Doom", "rating_count" to votes, "platforms" to listOf(mapOf("id" to 6.0)))
        val results = IgdbService("", "").filterAndRank(listOf(raw(1.0, 9.0), raw(2.0, 9.0), raw(1.0, 9.0), raw(3.0, 0.0)))
        assertEquals(listOf("1", "2"), results.map { it.externalId })
    }

    @Test
    fun `only repeated titles get the year`() {
        val newYear1994 = Date(757_382_400_000)
        val results = listOf(game("Doom", "a").copy(releaseDate = newYear1994), game("DOOM", "b"), game("Doom II", "c"))
        assertEquals(listOf("Doom (1994)", "DOOM (2001)", "Doom II"), results.distinctTitles())
    }
}
