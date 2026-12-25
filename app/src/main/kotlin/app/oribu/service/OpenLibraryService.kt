package app.oribu.service

import app.oribu.model.ApiSearchResult
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.Request
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

class OpenLibraryService {
    private val gson = Gson()
    private val base = "https://openlibrary.org"

    private fun get(url: String): Map<String, Any?> {
        val req = Request.Builder().url(url).build()
        val resp = ApiHttp.text("Open Library", req)
        val type = object : TypeToken<Map<String, Any?>>() {}.type
        return gson.fromJson(resp, type) ?: emptyMap()
    }

    private fun getIfExists(url: String): Map<String, Any?>? =
        try {
            get(url)
        } catch (e: ApiException) {
            if (e.reason == ApiErrorReason.NOT_FOUND) null else throw e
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

        val authorNames =
            (work["authors"] as? List<*>)
                ?.filterIsInstance<Map<*, *>>()
                ?.mapNotNull { entry -> (entry["author"] as? Map<*, *>)?.get("key") as? String }
                ?.mapNotNull { authorKey ->
                    getIfExists("$base$authorKey.json")?.get("name") as? String
                }

        val editions = getIfExists("$base/works/$id/editions.json")
        val firstEdition = (editions?.get("entries") as? List<*>)?.filterIsInstance<Map<*, *>>()?.firstOrNull()
        val publisher = (firstEdition?.get("publishers") as? List<*>)?.filterIsInstance<String>()?.firstOrNull()
        val pages = (firstEdition?.get("number_of_pages") as? Double)?.toInt()
        val publishDate = firstEdition?.get("publish_date") as? String
        val releaseDate =
            publishDate?.let {
                runCatching { SimpleDateFormat("yyyy", Locale.US).parse(it.takeLast(4)) }.getOrNull()
            }

        return buildMap {
            put("synopsis", description)
            put("author", authorNames?.firstOrNull())
            put("publisher", publisher)
            put("genre", subjects?.firstOrNull())
            put("pages", pages)
            put("releaseDate", releaseDate?.time)
        }
    }

    private fun mapBook(doc: Map<String, Any?>): ApiSearchResult? {
        val title = doc["title"] as? String ?: return null
        val coverId = (doc["cover_i"] as? Double)?.toInt()
        val coverUrl = coverId?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" }
        val year = (doc["first_publish_year"] as? Double)?.toInt()
        val date = year?.let { runCatching { SimpleDateFormat("yyyy", Locale.US).parse("$it") }.getOrNull() }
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
