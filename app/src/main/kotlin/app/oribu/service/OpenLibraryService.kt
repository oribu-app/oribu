package app.oribu.service

import app.oribu.model.ApiSearchResult
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.Request
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class OpenLibraryService {
    private val gson = Gson()
    private val base = "https://openlibrary.org"

    private fun get(url: String): Map<String, Any?> {
        val req =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", ApiHttp.userAgent)
                .build()
        val resp = ApiHttp.text("Open Library", req)
        val type = object : TypeToken<Map<String, Any?>>() {}.type
        return gson.fromJson(resp, type) ?: emptyMap()
    }

    fun searchBooks(query: String): List<ApiSearchResult> {
        if (query.isBlank()) return emptyList()
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val url =
            "$base/search.json?q=$q&limit=10&fields=key,title,author_name,cover_i," +
                "first_publish_year,subject,number_of_pages_median,isbn"
        return (get(url)["docs"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.mapNotNull { mapBook(it) } ?: emptyList()
    }

    /** By ISBN-13, in a single request. */
    fun findByIsbns(isbns: List<String>): Map<String, ApiSearchResult> {
        val q = URLEncoder.encode("isbn:(${isbns.joinToString(" OR ")})", "UTF-8")
        val url =
            "$base/search.json?q=$q&limit=100&fields=key,title,author_name,cover_i," +
                "first_publish_year,subject,number_of_pages_median,isbn"
        val docs = (get(url)["docs"] as? List<*>)?.filterIsInstance<Map<String, Any?>>().orEmpty()
        return isbns
            .mapNotNull { isbn ->
                docs
                    .firstOrNull { doc -> (doc["isbn"] as? List<*>)?.contains(isbn) == true }
                    ?.let { mapBook(it) }
                    ?.let { isbn to it }
            }.toMap()
    }

    fun getDetails(workKey: String): Map<String, Any?>? {
        var id = workKey.removePrefix("/works/")
        var work = get("$base/works/$id.json")
        // Works merged into another one answer with where it went.
        (work["location"] as? String)?.let { location ->
            id = location.removePrefix("/works/")
            work = get("$base/works/$id.json")
        }

        val description =
            when (val d = work["description"]) {
                is String -> d
                is Map<*, *> -> d["value"] as? String
                else -> null
            }
        val subjects = (work["subjects"] as? List<*>)?.filterIsInstance<String>()

        // Of the work itself: its editions come in every language, and even of only one of its volumes.
        val summary =
            (get("$base/search.json?q=key:/works/$id&fields=author_name,first_publish_year,number_of_pages_median")["docs"] as? List<*>)
                ?.filterIsInstance<Map<*, *>>()
                ?.firstOrNull()
        val authors = (summary?.get("author_name") as? List<*>)?.filterIsInstance<String>()

        return buildMap {
            put("synopsis", description)
            put("author", authors?.joinToString(", ")?.ifEmpty { null })
            put("genre", subjects?.firstOrNull())
            put("pages", (summary?.get("number_of_pages_median") as? Double)?.toInt())
            put("releaseDate", yearDate(summary?.get("first_publish_year"))?.time)
        }
    }

    private fun yearDate(year: Any?): Date? =
        (year as? Double)?.toInt()?.let { runCatching { SimpleDateFormat("yyyy", Locale.US).parse("$it") }.getOrNull() }

    private fun mapBook(doc: Map<String, Any?>): ApiSearchResult? {
        val title = doc["title"] as? String ?: return null
        val coverId = (doc["cover_i"] as? Double)?.toInt()
        val coverUrl = coverId?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" }
        val date = yearDate(doc["first_publish_year"])
        val authors = (doc["author_name"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
        val genres = (doc["subject"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
        val isbns = (doc["isbn"] as? List<*>)?.filterIsInstance<String>()
        val isbn = isbns?.firstOrNull { it.length == 13 } ?: isbns?.firstOrNull()
        return ApiSearchResult(
            externalId = (doc["key"] as? String)?.removePrefix("/works/") ?: "",
            title = title,
            coverUrl = coverUrl,
            releaseDate = date,
            genre = genres.firstOrNull(),
            authors = authors.ifEmpty { null },
            pages = (doc["number_of_pages_median"] as? Double)?.toInt(),
            isbn = isbn,
            apiSource = "open_library",
        )
    }
}
