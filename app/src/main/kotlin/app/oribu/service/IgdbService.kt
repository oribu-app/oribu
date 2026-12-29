package app.oribu.service

import android.content.Context
import app.oribu.model.ApiSearchResult
import app.oribu.model.GameExtras
import app.oribu.model.GameVideo
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

class IgdbService(
    private val clientId: String,
    @Volatile private var accessToken: String,
    private val renewToken: () -> String? = { null },
) {
    private val client = ApiHttp.client
    private val gson = Gson()
    private val base = "https://api.igdb.com/v4"
    private val coverSize = "cover_big"
    private val steamSource = 1.0

    private val excludedPlatforms = setOf(34, 39, 55, 163, 165, 387, 390, 509, 510, 479)
    private val mainPlatforms =
        setOf(6, 3, 14, 48, 167, 9, 8, 38, 46, 49, 169, 12, 11, 130, 137, 390, 508, 41, 5, 20, 37, 21, 4, 19, 18, 24, 33, 22)

    // Maps IGDB full platform names to short friendly names (acts as display whitelist).
    // Mac e Linux são tratados como PC: sem suporte a lojas separadas (ex.: Epic Games) e sem
    // GameConsole dedicado para eles, contam como uma única plataforma "PC/Steam" no app.
    private val platformDisplayNames =
        mapOf(
            "PC (Microsoft Windows)" to "PC",
            "Mac" to "PC",
            "Linux" to "PC",
            "PlayStation" to "PS1",
            "PlayStation 2" to "PS2",
            "PlayStation 3" to "PS3",
            "PlayStation 4" to "PS4",
            "PlayStation 5" to "PS5",
            "PlayStation Portable" to "PSP",
            "PlayStation Vita" to "PS Vita",
            "Xbox" to "Xbox",
            "Xbox 360" to "Xbox 360",
            "Xbox One" to "Xbox One",
            "Xbox Series X|S" to "Series X/S",
            "Nintendo Switch" to "Switch",
            "Nintendo Switch 2" to "Switch 2",
            "Wii" to "Wii",
            "Wii U" to "Wii U",
            "Nintendo DS" to "DS",
            "Nintendo 3DS" to "3DS",
            "Nintendo GameCube" to "GameCube",
            "Nintendo 64" to "N64",
            "Super Nintendo Entertainment System" to "SNES",
            "Nintendo Entertainment System" to "NES",
            "Game Boy Advance" to "GBA",
            "Game Boy Color" to "GBC",
            "Game Boy" to "Game Boy",
        )
    private val officialCategories = setOf(0, 1, 2, 3, 4, 6, 7, 8, 9, 10, 11, 13, 14)
    private val invalidTitlePattern =
        Regex(
            """\b(fan[\s\-]?game|fangame|fan[\s\-]?made|unofficial|rom\s?hack|romhack|demo|tech\s+demo|open\s+beta|closed\s+beta|beta|trial|preview|network\s+test|kaizo|online\s+mode)\b|\d+\.\d+\.\d+""",
            RegexOption.IGNORE_CASE,
        )

    private val abbreviations =
        mapOf(
            "gta" to "grand theft auto",
            "gow" to "god of war",
            "cod" to "call of duty",
            "tlou" to "the last of us",
            "botw" to "breath of the wild",
            "totk" to "tears of the kingdom",
            "rdr" to "red dead redemption",
            "nfs" to "need for speed",
            "mgs" to "metal gear solid",
            "dmc" to "devil may cry",
            "ds" to "dark souls",
            "mk" to "mortal kombat",
            "bf" to "battlefield",
            "ff" to "final fantasy",
            "mhw" to "monster hunter world",
            "mhr" to "monster hunter rise",
            "smb" to "super mario bros",
        )

    private val baseFields =
        "name, cover.url, first_release_date, genres.name, category, " +
            "involved_companies.company.name, involved_companies.developer, involved_companies.publisher, " +
            "platforms.name, platforms.id, aggregated_rating_count, aggregated_rating, rating_count, rating, follows, hypes"

    private val detailFields =
        "name, cover.url, first_release_date, genres.name, " +
            "summary, involved_companies.company.name, involved_companies.developer, " +
            "involved_companies.publisher, platforms.name, platforms.id, artworks.url, " +
            "external_games.uid, external_games.external_game_source, storyline, themes.name, " +
            "game_modes.name, screenshots.url, videos.name, videos.video_id"

    private val relatedFields =
        "dlcs.name, dlcs.cover.url, expansions.name, expansions.cover.url, similar_games.name, similar_games.cover.url"

    private fun send(
        endpoint: String,
        body: String,
        token: String,
    ): Response =
        client
            .newCall(
                Request
                    .Builder()
                    .url("$base/$endpoint")
                    .addHeader("Client-ID", clientId)
                    .addHeader("Authorization", "Bearer $token")
                    .post(body.toRequestBody("text/plain".toMediaType()))
                    .build(),
            ).execute()

    /** False when there's no new token to try. */
    @Synchronized
    private fun renewAccessToken(rejected: String): Boolean {
        if (accessToken != rejected) return true
        accessToken = renewToken() ?: return false
        return true
    }

    private fun post(
        endpoint: String,
        body: String,
    ): List<Map<String, Any?>> {
        val token = accessToken
        var response = send(endpoint, body, token)
        if (response.code == 401 && renewAccessToken(token)) {
            response.close()
            response = send(endpoint, body, accessToken)
        }
        val code = response.code
        val resp = response.use { it.body?.string() ?: "[]" }
        when (code) {
            401 -> throw ApiException("IGDB", ApiErrorReason.UNAUTHORIZED)
            429 -> throw ApiException("IGDB", ApiErrorReason.RATE_LIMITED)
            !in 200..299 -> throw ApiException("IGDB", ApiErrorReason.HTTP_ERROR, code)
        }
        return try {
            val type = object : TypeToken<List<Map<String, Any?>>>() {}.type
            gson.fromJson(resp, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun expand(q: String): String =
        q
            .lowercase()
            .split(Regex("\\s+"))
            .joinToString(" ") { abbreviations[it] ?: it }

    fun searchGames(query: String): List<ApiSearchResult> {
        if (query.isBlank()) return emptyList()
        val q = expand(query.trim().replace("\"", ""))
        val now = System.currentTimeMillis() / 1000
        val filter = "(rating_count > 5 | aggregated_rating_count > 0 | hypes > 5)"
        val plats = "(6,3,14,48,167,9,8,38,46,49,169,12,11,5,130,390,41,18,19,20,21,22,23,24,25,26,33,36,37,45,47,56,58,67,68,78,92)"

        val wildcardReleased =
            "fields $baseFields; where name ~ *\"$q\"* & cover != null & " +
                "first_release_date != null & first_release_date <= $now & $filter & platforms = $plats & " +
                "version_parent = null; sort first_release_date desc; limit 500;"
        val wildcardUpcoming =
            "fields $baseFields; where name ~ *\"$q\"* & cover != null & hypes > 5 & " +
                "(first_release_date > $now | first_release_date = null); sort hypes desc; limit 100;"
        val ftsBody = "fields $baseFields; search \"$q\"; where cover != null & $filter; limit 500;"

        val released = post("games", wildcardReleased)
        val upcoming = post("games", wildcardUpcoming)
        val fts = post("games", ftsBody)

        return filterAndRank(upcoming + released + fts)
    }

    fun searchByName(name: String): ApiSearchResult? {
        val q = name.replace("\"", "").trim()
        // aggregated_rating_count/parent_game sozinhos excluem jogos ainda não lançados
        // (que naturalmente não têm avaliação) — hypes/follows cobre esses casos, já que
        // a IGDB rastreia antecipação de lançamentos futuros por esses dois campos.
        // Only the whole name: part of it brings the data of another game.
        val body =
            "fields name, cover.url, first_release_date, genres.name, summary, " +
                "involved_companies.company.name, involved_companies.developer, " +
                "involved_companies.publisher, platforms.name, platforms.id; " +
                "where name ~ \"$q\" & (aggregated_rating_count > 0 | parent_game != null | hypes > 0 | follows > 0); " +
                "sort first_release_date desc; limit 1;"
        return post("games", body).firstOrNull()?.let(::mapGame)
    }

    fun getGameDetails(igdbId: Int): ApiSearchResult {
        val game =
            post("games", "where id = $igdbId; fields $detailFields; limit 1;").firstOrNull()
                ?: throw ApiException("IGDB", ApiErrorReason.NOT_FOUND)
        return details(game)
    }

    /** Everything about up to 500 games in two requests; the ones IGDB doesn't have are left out. */
    fun getGames(igdbIds: Collection<Int>): Map<Int, IgdbGame> {
        if (igdbIds.isEmpty()) return emptyMap()
        val ids = igdbIds.joinToString(",")
        val games = post("games", "where id = ($ids); fields $detailFields, $relatedFields; limit 500;")
        val times =
            runCatching {
                post("game_time_to_beats", "where game_id = ($ids); fields game_id, hastily, normally, completely; limit 500;")
                    .associateBy { it["game_id"] }
            }
        return games
            .mapNotNull { game ->
                val id = game["id"] as? Double ?: return@mapNotNull null
                id.toInt() to IgdbGame(details(game), relatedGames(game), times.map { byGame -> byGame[id]?.let(::timeToBeat) })
            }.toMap()
    }

    private fun details(game: Map<String, Any?>): ApiSearchResult =
        mapGame(game)?.copy(gameExtras = gameExtras(game))
            ?: ApiSearchResult(externalId = (game["id"] as? Double)?.toInt().toString(), title = "")

    private fun timeToBeat(r: Map<String, Any?>) =
        IgdbTimeToBeat(
            hastily = (r["hastily"] as? Double)?.toInt(),
            normally = (r["normally"] as? Double)?.toInt(),
            completely = (r["completely"] as? Double)?.toInt(),
        )

    /** Leaves out the app ids IGDB links to more than one game. */
    fun findBySteamIds(appIds: List<String>): Map<String, ApiSearchResult> {
        val uids = appIds.joinToString(",") { "\"$it\"" }
        val gameFields = baseFields.split(", ").joinToString(", ") { "game.$it" }
        val body = "fields uid, $gameFields; where external_game_source = 1 & uid = ($uids); limit 500;"
        return post("external_games", body)
            .groupBy { it["uid"] as? String ?: "" }
            .mapNotNull { (uid, links) ->
                links
                    .mapNotNull { link -> (link["game"] as? Map<*, *>)?.mapKeys { it.key.toString() }?.let(::mapGame) }
                    .distinctBy { it.externalId }
                    .singleOrNull()
                    ?.let { uid to it }
            }.toMap()
    }

    /** DLCs, expansões e jogos similares (recomendações). */
    private fun relatedGames(r: Map<String, Any?>): IgdbRelatedGames {
        fun mapEntries(key: String): List<IgdbRelatedGame> =
            (r[key] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.mapNotNull { g ->
                val name = g["name"] as? String ?: return@mapNotNull null
                val id = (g["id"] as? Double)?.toInt() ?: return@mapNotNull null
                val rawCover = (g["cover"] as? Map<*, *>)?.get("url") as? String
                val cover =
                    rawCover?.let {
                        val url = if (it.startsWith("//")) "https:$it" else it
                        url.replace(Regex("t_(thumb|cover_small|cover_med|screenshot_med|screenshot_big)"), "t_$coverSize")
                    }
                IgdbRelatedGame(igdbId = id, title = name, coverUrl = cover)
            } ?: emptyList()

        return IgdbRelatedGames(
            dlcs = mapEntries("dlcs"),
            expansions = mapEntries("expansions"),
            recommendations = mapEntries("similar_games"),
        )
    }

    fun getDetails(name: String): Map<String, Any?>? {
        val q = name.replace("\"", "")
        val body =
            "fields name, cover.url, first_release_date, summary, storyline, genres.name, " +
                "platforms.name; where name = \"$q\" & cover != null; limit 5;"
        val results = post("games", body)
        if (results.isEmpty()) return null
        val r = results.first()
        val cover = r["cover"] as? Map<*, *>
        val coverUrl =
            (cover?.get("url") as? String)
                ?.let { if (it.startsWith("//")) "https:$it" else it }
                ?.replace(Regex("t_(thumb|cover_small|cover_med|screenshot_med|screenshot_big)"), "t_cover_big")
        val genres = (r["genres"] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.map { it["name"] as? String ?: "" } ?: emptyList()
        val platforms =
            (r["platforms"] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.map { it["name"] as? String ?: "" } ?: emptyList()
        val releaseDate =
            (r["first_release_date"] as? Double)?.toLong()?.let { igdbDay(it).toString() }
        return mapOf(
            "igdbId" to (r["id"] as? Double)?.toInt(),
            "coverUrl" to coverUrl,
            "summary" to r["summary"],
            "storyline" to r["storyline"],
            "genres" to gson.toJson(genres),
            "platforms" to gson.toJson(platforms),
            "releaseDate" to releaseDate,
        )
    }

    // ── Score and filters ─────────────────────────────────────────────────────

    private fun scoreGame(r: Map<String, Any?>): Int {
        val platforms =
            (r["platforms"] as? List<*>)
                ?.filterIsInstance<Map<String, Any?>>()
                ?.map { (it["id"] as? Double)?.toInt() ?: 0 } ?: emptyList()
        val hasMainPlatform = platforms.any { it in mainPlatforms }
        val category = (r["category"] as? Double)?.toInt() ?: 0
        val totalVotes = ((r["rating_count"] as? Double)?.toInt() ?: 0) + ((r["aggregated_rating_count"] as? Double)?.toInt() ?: 0)
        val hypes = (r["hypes"] as? Double)?.toInt() ?: 0
        val hasCompany = (r["involved_companies"] as? List<*>)?.isNotEmpty() == true
        if (category == 5 || category == 12) return -1
        if (totalVotes == 0 && hypes == 0 && !hasCompany) return -1
        return if (hasMainPlatform) 2 else 1
    }

    internal fun filterAndRank(raw: List<Map<String, Any?>>): List<ApiSearchResult> {
        val withScore =
            raw
                .filter { !invalidTitlePattern.containsMatchIn(it["name"] as? String ?: "") }
                .map { Pair(scoreGame(it), it) }

        // Different games may share a name; only the ones ranked below their namesakes are dropped.
        val results =
            withScore
                .distinctBy { it.second["id"] }
                .groupBy { (it.second["name"] as? String ?: "").lowercase().trim() }
                .values
                .flatMap { sameName ->
                    val best = sameName.maxOf { it.first }
                    sameName.filter { it.first == best }
                }.mapNotNull { (score, game) -> mapGame(game)?.let { score to it } }
        return results
            .sortedWith(
                Comparator { (scoreA, a), (scoreB, b) ->
                    if (scoreA != scoreB) return@Comparator scoreB - scoreA
                    val aDate = a.releaseDate
                    val bDate = b.releaseDate
                    val isMain = scoreA >= 2
                    when {
                        aDate == null && bDate == null -> 0
                        aDate == null -> if (isMain) -1 else 1
                        bDate == null -> if (isMain) 1 else -1
                        else -> bDate.compareTo(aDate)
                    }
                },
            ).map { it.second }
    }

    internal fun steamAppId(game: Map<String, Any?>): Int? =
        (game["external_games"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.filter { it["external_game_source"] == steamSource }
            // Demos and extra editions are listed too, and they come out after the game itself.
            ?.mapNotNull { (it["uid"] as? String)?.toIntOrNull() }
            ?.minOrNull()

    internal fun gameExtras(game: Map<String, Any?>): GameExtras {
        fun entries(key: String) = (game[key] as? List<*>)?.filterIsInstance<Map<String, Any?>>().orEmpty()

        fun names(key: String) = entries(key).mapNotNull { it["name"] as? String }

        return GameExtras(
            storyline = (game["storyline"] as? String)?.takeIf { it.isNotBlank() && it != game["summary"] },
            // "4X (explore, expand, exploit, and exterminate)" would break the comma-separated list.
            themes = names("themes").map { it.substringBefore(" (") },
            gameModes = names("game_modes"),
            screenshots =
                entries("screenshots").mapNotNull { it["url"] as? String }.map { url ->
                    (if (url.startsWith("//")) "https:$url" else url).replace("t_thumb", "t_screenshot_big")
                },
            videos =
                entries("videos").mapNotNull { video ->
                    (video["video_id"] as? String)?.let { GameVideo(it, video["name"] as? String) }
                },
        )
    }

    private fun mapGame(r: Map<String, Any?>): ApiSearchResult? {
        val title = r["name"] as? String ?: return null
        if (invalidTitlePattern.containsMatchIn(title)) return null

        val coverUrl = (r["cover"] as? Map<*, *>)?.get("url") as? String
        val cover =
            coverUrl?.let {
                val url = if (it.startsWith("//")) "https:$it" else it
                url.replace(Regex("t_(thumb|cover_small|cover_med|screenshot_med|screenshot_big)"), "t_$coverSize")
            }

        val ts = r["first_release_date"] as? Double
        val releaseDate = ts?.let { igdbDate(it.toLong()) }

        val genres = (r["genres"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
        val genre = genres.mapNotNull { it["name"] as? String }.joinToString(", ").ifEmpty { null }

        val companies = (r["involved_companies"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
        var dev: String? = null
        var pub: String? = null
        for (c in companies) {
            if (dev == null && c["developer"] == true) dev = (c["company"] as? Map<*, *>)?.get("name") as? String
            if (pub == null && c["publisher"] == true) pub = (c["company"] as? Map<*, *>)?.get("name") as? String
            if (dev != null && pub != null) break
        }

        val rawPlatforms = (r["platforms"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
        val platforms =
            rawPlatforms
                .mapNotNull { platformDisplayNames[it["name"] as? String ?: ""] }
                .distinct()

        val artworkUrl =
            (r["artworks"] as? List<*>)
                ?.filterIsInstance<Map<String, Any?>>()
                ?.firstOrNull()
                ?.get("url")
                ?.let {
                    val url = if ((it as String).startsWith("//")) "https:$it" else it
                    url.replace(Regex("t_(thumb|cover_small|cover_big|cover_med|screenshot_med)"), "t_screenshot_big")
                }

        val ratingCount = (r["rating_count"] as? Double)?.toInt() ?: 0
        val aggregatedCount = (r["aggregated_rating_count"] as? Double)?.toInt() ?: 0

        return ApiSearchResult(
            externalId = (r["id"] as? Double)?.toInt()?.toString() ?: "",
            title = title,
            coverUrl = cover,
            artworkUrl = artworkUrl,
            synopsis = r["summary"] as? String,
            releaseDate = releaseDate,
            genre = genre,
            developer = dev,
            publisher = pub,
            platforms = if (platforms.isNotEmpty()) platforms else null,
            apiSource = "igdb",
            popularity = aggregatedCount + ratingCount,
            steamAppId = steamAppId(r),
        )
    }
}

/** [timeToBeat] is a failure when IGDB didn't answer, and null when it has no times for the game. */
data class IgdbGame(
    val details: ApiSearchResult,
    val related: IgdbRelatedGames,
    val timeToBeat: Result<IgdbTimeToBeat?>,
)

data class IgdbRelatedGame(
    val igdbId: Int,
    val title: String,
    val coverUrl: String?,
)

data class IgdbRelatedGames(
    val dlcs: List<IgdbRelatedGame>,
    val expansions: List<IgdbRelatedGame>,
    val recommendations: List<IgdbRelatedGame>,
)

/** Average seconds to finish a game: only its story, with some extras, or everything. */
data class IgdbTimeToBeat(
    val hastily: Int? = null,
    val normally: Int? = null,
    val completely: Int? = null,
) {
    val hasData get() = hastily != null || normally != null || completely != null
}

object IgdbAuthService {
    private const val TOKEN_URL = "https://id.twitch.tv/oauth2/token"
    private val client = ApiHttp.client

    private fun tokenFile(context: Context) = File(context.filesDir, "igdb_token.json")

    fun loadCachedToken(
        context: Context,
        clientId: String? = null,
    ): IgdbToken? {
        return try {
            val file = tokenFile(context)
            if (!file.exists()) return null
            val type = object : TypeToken<Map<String, Any?>>() {}.type
            val json: Map<String, Any?> = Gson().fromJson(file.readText(), type) ?: return null
            if (clientId != null && json["client_id"] != null && json["client_id"] != clientId) {
                file.delete()
                return null
            }
            val token =
                IgdbToken(
                    accessToken = json["access_token"] as? String ?: return null,
                    expiresIn = (json["expires_in"] as? Double)?.toInt() ?: return null,
                    obtainedAt = Date((json["obtained_at"] as? Double)?.toLong() ?: return null),
                )
            if (token.isExpired) {
                file.delete()
                null
            } else {
                token
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getAccessToken(
        context: Context,
        clientId: String,
        clientSecret: String,
    ): IgdbToken {
        val body = "client_id=$clientId&client_secret=$clientSecret&grant_type=client_credentials"
        val req =
            Request
                .Builder()
                .url(TOKEN_URL)
                .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()
        val resp = client.newCall(req).execute()
        ApiHttp.errorReason(resp.code)?.let { throw ApiException("IGDB", it, resp.code) }
        val type = object : TypeToken<Map<String, Any?>>() {}.type
        val json: Map<String, Any?> = Gson().fromJson(resp.body?.string() ?: "{}", type)
        val token =
            IgdbToken(
                accessToken = json["access_token"] as? String ?: throw Exception("Missing access_token"),
                expiresIn = (json["expires_in"] as? Double)?.toInt() ?: 3600,
                obtainedAt = Date(),
            )
        saveToken(context, token, clientId)
        return token
    }

    private fun saveToken(
        context: Context,
        token: IgdbToken,
        clientId: String,
    ) {
        try {
            tokenFile(context).writeText(
                Gson().toJson(
                    mapOf(
                        "access_token" to token.accessToken,
                        "expires_in" to token.expiresIn,
                        "obtained_at" to token.obtainedAt.time,
                        "client_id" to clientId,
                    ),
                ),
            )
        } catch (_: Exception) {
        }
    }
}

data class IgdbToken(
    val accessToken: String,
    val expiresIn: Int,
    val obtainedAt: Date,
) {
    val isExpired get() = Date().after(Date(obtainedAt.time + (expiresIn - 300) * 1000L))
}

/** IGDB gives a day as its midnight in UTC, which west of it is still the day before. */
internal fun igdbDay(seconds: Long): LocalDate = LocalDate.ofEpochDay(Math.floorDiv(seconds, 86_400L))

internal fun igdbDate(
    seconds: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): Date = Date.from(igdbDay(seconds).atStartOfDay(zone).toInstant())
