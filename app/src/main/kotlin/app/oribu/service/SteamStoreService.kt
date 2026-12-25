package app.oribu.service

import androidx.core.text.HtmlCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale

/** Public store pages: unlike [SteamService], it needs no key or account. */
class SteamStoreService {
    private val client = OkHttpClient()
    private val gson = Gson()

    fun getGame(appId: Int): SteamStoreGame? {
        val language = if (Locale.getDefault().language == "pt") "brazilian" else "english"
        val request = Request.Builder().url("https://store.steampowered.com/api/appdetails?appids=$appId&l=$language").build()
        val body =
            client.newCall(request).execute().use {
                // A refusal (too many requests) must not look like a game the store doesn't have.
                if (!it.isSuccessful) throw IOException("Steam store: ${it.code}")
                it.body?.string().orEmpty()
            }
        val game = parse(body, appId) ?: return null
        // Not every game has the upright cover, and the store doesn't tell which ones do.
        val upright = "https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/$appId/library_600x900.jpg"
        return game.copy(
            // The store escapes its texts.
            synopsis = game.synopsis?.let { HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim() },
            coverUrl = if (exists(upright)) upright else game.coverUrl,
        )
    }

    private fun exists(url: String): Boolean =
        client
            .newCall(
                Request
                    .Builder()
                    .url(url)
                    .head()
                    .build(),
            ).execute()
            .use { it.isSuccessful }

    internal fun parse(
        json: String,
        appId: Int,
    ): SteamStoreGame? {
        val type = object : TypeToken<Map<String, Map<String, Any?>?>?>() {}.type
        val response: Map<String, Map<String, Any?>?> = gson.fromJson(json, type) ?: return null
        val game = response["$appId"]?.get("data") as? Map<*, *> ?: return null

        fun entries(key: String) = (game[key] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()

        fun names(key: String) = (game[key] as? List<*>)?.filterIsInstance<String>()?.joinToString(", ")?.ifEmpty { null }

        return SteamStoreGame(
            synopsis = (game["short_description"] as? String)?.ifBlank { null },
            coverUrl = game["header_image"] as? String,
            developer = names("developers"),
            publisher = names("publishers"),
            genre = entries("genres").mapNotNull { it["description"] as? String }.joinToString(", ").ifEmpty { null },
            screenshots = entries("screenshots").mapNotNull { it["path_full"] as? String },
        )
    }
}

data class SteamStoreGame(
    val synopsis: String?,
    val coverUrl: String?,
    val developer: String?,
    val publisher: String?,
    val genre: String?,
    val screenshots: List<String>,
)
