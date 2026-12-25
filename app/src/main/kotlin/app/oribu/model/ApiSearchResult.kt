package app.oribu.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class ApiSearchResult(
    val externalId: String,
    val title: String,
    val coverUrl: String? = null,
    val artworkUrl: String? = null,
    val synopsis: String? = null,
    val releaseDate: Date? = null,
    val genre: String? = null,
    val developer: String? = null,
    val publisher: String? = null,
    val platforms: List<String>? = null,
    val apiSource: String = "",
    val popularity: Int = 0,
    val seasons: Int? = null,
    val chapters: Int? = null,
    val episodes: Int? = null,
    val volumes: Int? = null,
    val authors: List<String>? = null,
    val pages: Int? = null,
    val isbn: String? = null,
    val steamAppId: Int? = null,
    val gameExtras: GameExtras? = null,
) {
    /** A game added from the bundled catalog keeps its catalog id even after IGDB identifies it. */
    fun isInLibrary(existingIds: Set<String>): Boolean =
        externalId in existingIds || (apiSource == "igdb" && bundledGameId(title) in existingIds)

    companion object {
        private const val BUNDLED_PREFIX = "wikidata:"

        fun bundledGameId(title: String) = "$BUNDLED_PREFIX$title"

        fun bundledGameTitle(id: String?): String? = id?.takeIf { it.startsWith(BUNDLED_PREFIX) }?.removePrefix(BUNDLED_PREFIX)
    }
}

/** What only the game details screen shows. */
data class GameExtras(
    val storyline: String?,
    val themes: List<String>,
    val gameModes: List<String>,
    val screenshots: List<String>,
    val videos: List<GameVideo>,
)

data class GameVideo(
    val youtubeId: String,
    val name: String?,
)

/** Titles for a results grid: the year is added only to tell apart results that share a title. */
fun List<ApiSearchResult>.distinctTitles(): List<String> {
    // Release dates are midnight UTC: in local time, January 1st may fall in the previous year.
    val year = SimpleDateFormat("yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    val count = groupingBy { it.title.lowercase() }.eachCount()
    return map { result ->
        val date = result.releaseDate?.takeIf { count.getValue(result.title.lowercase()) > 1 }
        if (date == null) result.title else "${result.title} (${year.format(date)})"
    }
}
