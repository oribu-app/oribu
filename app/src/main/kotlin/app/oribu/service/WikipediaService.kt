package app.oribu.service

import app.oribu.BuildConfig
import com.google.gson.Gson
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.Locale

/** Article introductions. The text is CC BY-SA: whoever shows it also shows [WikipediaSummary.url]. */
class WikipediaService {
    private val client = ApiHttp.client
    private val gson = Gson()

    /** [articles] is what the bundled catalog has, such as "pt:Title|en:Title". */
    fun getSummary(articles: String): WikipediaSummary? {
        val (language, title) = pickArticle(articles, Locale.getDefault().language) ?: return null
        val url =
            "https://$language.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1&explaintext=1&format=json&formatversion=2"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("redirects", "1")
                .addQueryParameter("titles", title)
                .build()
        // Wikimedia blocks clients that don't say who they are and how to reach them.
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", "Oribu/${BuildConfig.VERSION_NAME} (${AppUpdateChecker.repoUrl})")
                .build()
        val body =
            client.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("Wikipedia: ${it.code}")
                it.body?.string().orEmpty()
            }
        return parse(body)?.let { WikipediaSummary(it, articleUrl(language, title).toString()) }
    }

    internal fun pickArticle(
        articles: String,
        language: String,
    ): Pair<String, String>? {
        val byLanguage = articles.split("|").filter { ":" in it }.associate { it.substringBefore(":") to it.substringAfter(":") }
        val chosen = language.takeIf { it in byLanguage } ?: "en".takeIf { it in byLanguage } ?: byLanguage.keys.firstOrNull()
        return chosen?.let { it to byLanguage.getValue(it) }
    }

    internal fun articleUrl(
        language: String,
        title: String,
    ): HttpUrl =
        "https://$language.wikipedia.org/wiki"
            .toHttpUrl()
            .newBuilder()
            .addPathSegment(title.replace(' ', '_'))
            .build()

    /** Null when the article no longer exists or has no introduction; an error answer throws. */
    internal fun parse(json: String): String? {
        val response = gson.fromJson(json, Map::class.java)
        if (response == null || "error" in response) throw IOException("Wikipedia: unexpected answer")
        val pages = (response["query"] as? Map<*, *>)?.get("pages") as? List<*>
        return ((pages?.firstOrNull() as? Map<*, *>)?.get("extract") as? String)?.trim()?.ifEmpty { null }
    }
}

data class WikipediaSummary(
    val text: String,
    val url: String,
)
