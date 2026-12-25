package app.oribu.service

import app.oribu.model.ApiSearchResult
import app.oribu.model.MediaType
import app.oribu.model.TypedResult
import app.oribu.ui.locale.isPortugueseLocale
import app.oribu.ui.locale.tmdbLocale
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.Request
import java.util.Date

class TmdbService(
    credential: String,
) {
    private val client = ApiHttp.client
    private val gson = Gson()
    private val base = "https://api.themoviedb.org/3"

    // TMDB's settings page shows both the long v4 "API Read Access Token" and the short v3
    // "API Key" — accept either, plus stray whitespace/newlines or a pasted "Bearer " prefix
    // (a trailing newline alone makes OkHttp reject the Authorization header).
    private val token = normalizeCredential(credential)
    private val isV3ApiKey = isV3ApiKey(token)

    // Resolved per request (not cached at construction) so a language change while the app is
    // running is picked up immediately — this service is a process-scoped singleton in
    // ApiServices and isn't recreated when the user flips Settings > General > Language.
    private val lang get() = tmdbLocale().first
    private val region get() = tmdbLocale().second

    private fun get(url: String): Map<String, Any?> {
        val builder = Request.Builder().addHeader("Content-Type", "application/json")
        val req =
            if (isV3ApiKey) {
                val separator = if ('?' in url) '&' else '?'
                builder.url("$url${separator}api_key=$token").build()
            } else {
                builder.url(url).addHeader("Authorization", "Bearer $token").build()
            }
        val response = client.newCall(req).execute()
        val code = response.code
        val body = response.use { it.body?.string() ?: "{}" }
        when (code) {
            401 -> throw ApiException("TMDB", ApiErrorReason.UNAUTHORIZED)
            429 -> throw ApiException("TMDB", ApiErrorReason.RATE_LIMITED)
            !in 200..299 -> throw ApiException("TMDB", ApiErrorReason.HTTP_ERROR, code)
        }
        val type = object : TypeToken<Map<String, Any?>>() {}.type
        return gson.fromJson(body, type) ?: emptyMap()
    }

    /** Chamada mínima que só é bem-sucedida com um bearer token válido (usada em "Testar conexão"). */
    fun testConnection() {
        get("$base/authentication")
    }

    // ── Movies ────────────────────────────────────────────────────────────────

    fun searchMovies(query: String): List<ApiSearchResult> {
        if (query.isBlank()) return emptyList()
        val url = "$base/search/movie?query=${enc(query)}&language=$lang&page=1&region=$region"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapMovie(it) } ?: emptyList()
    }

    fun searchMoviesByPerson(name: String): List<ApiSearchResult> {
        val personId = getPersonId(name) ?: return emptyList()
        val url = "$base/discover/movie?language=$lang&region=$region&with_people=$personId&sort_by=release_date.desc"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapMovie(it) } ?: emptyList()
    }

    fun searchMoviesByStudio(name: String): List<ApiSearchResult> {
        val companyId = getCompanyId(name) ?: return emptyList()
        val url = "$base/discover/movie?language=$lang&region=$region&with_companies=$companyId&sort_by=release_date.desc"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapMovie(it) } ?: emptyList()
    }

    fun searchMoviesByStreaming(name: String): List<ApiSearchResult> {
        val networkId = streamingProviderId(name) ?: return emptyList()
        val url =
            "$base/discover/movie?language=$lang&region=$region&with_watch_providers=$networkId" +
                "&watch_region=$region&sort_by=release_date.desc"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapMovie(it) } ?: emptyList()
    }

    // ── Series ─────────────────────────────────────────────────────────────────

    fun searchSeries(query: String): List<ApiSearchResult> {
        if (query.isBlank()) return emptyList()
        val url = "$base/search/tv?query=${enc(query)}&language=$lang&page=1"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapSeries(it) } ?: emptyList()
    }

    fun searchSeriesByPerson(name: String): List<ApiSearchResult> {
        val personId = getPersonId(name) ?: return emptyList()
        val url = "$base/discover/tv?language=$lang&with_people=$personId&sort_by=first_air_date.desc"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapSeries(it) } ?: emptyList()
    }

    fun searchSeriesByStudio(name: String): List<ApiSearchResult> {
        val companyId = getCompanyId(name) ?: return emptyList()
        val url = "$base/discover/tv?language=$lang&with_companies=$companyId&sort_by=first_air_date.desc"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapSeries(it) } ?: emptyList()
    }

    fun searchSeriesByStreaming(name: String): List<ApiSearchResult> {
        val networkId = streamingProviderId(name) ?: return emptyList()
        val url = "$base/discover/tv?language=$lang&with_watch_providers=$networkId&watch_region=$region&sort_by=first_air_date.desc"
        return (get(url)["results"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { mapSeries(it) } ?: emptyList()
    }

    // ── Details ───────────────────────────────────────────────────────────────

    fun findByImdbId(imdbId: String): TypedResult? {
        val found = get("$base/find/${enc(imdbId)}?external_source=imdb_id&language=$lang")

        fun first(key: String) = (found[key] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.firstOrNull()
        return first("movie_results")?.let { TypedResult(MediaType.MOVIE, mapMovie(it)) }
            ?: first("tv_results")?.let { TypedResult(MediaType.SERIES, mapSeries(it)) }
    }

    fun getMovieDetails(tmdbId: Int): TmdbMovieDetails {
        val url = "$base/movie/$tmdbId?language=$lang&append_to_response=credits,watch/providers,recommendations,translations"
        return TmdbMovieDetails.fromJson(get(url))
    }

    fun getSeriesDetails(tmdbId: Int): TmdbSeriesDetails {
        val url = "$base/tv/$tmdbId?language=$lang&append_to_response=credits,watch/providers,recommendations,translations"
        return TmdbSeriesDetails.fromJson(get(url))
    }

    fun getSeasonEpisodes(
        seriesId: Int,
        season: Int,
    ): List<TmdbEpisode> {
        val url = "$base/tv/$seriesId/season/$season?language=$lang"
        return (get(url)["episodes"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { TmdbEpisode.fromJson(it) } ?: emptyList()
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun getPersonId(name: String): String? {
        val url = "$base/search/person?query=${enc(name)}&language=$lang"
        val results = get(url)["results"] as? List<*> ?: return null
        val first = results.filterIsInstance<Map<String, Any?>>().firstOrNull() ?: return null
        return first["id"]?.toString()
    }

    private fun getCompanyId(name: String): String? {
        val url = "$base/search/company?query=${enc(name)}"
        val results = get(url)["results"] as? List<*> ?: return null
        val first = results.filterIsInstance<Map<String, Any?>>().firstOrNull() ?: return null
        return first["id"]?.toString()
    }

    private fun streamingProviderId(name: String): Int? =
        mapOf(
            "netflix" to 8,
            "prime video" to 119,
            "disney+" to 337,
            "max" to 1899,
            "hbo max" to 1899,
            "apple tv+" to 350,
            "globoplay" to 307,
            "paramount+" to 531,
            "crunchyroll" to 283,
            "mubi" to 11,
            "telecine" to 227,
            "star+" to 619,
        )[name.lowercase()]

    // ── Mappers ───────────────────────────────────────────────────────────────

    private fun mapMovie(r: Map<String, Any?>) =
        ApiSearchResult(
            externalId = (r["id"] as? Double)?.toInt()?.toString() ?: r["id"]?.toString() ?: "",
            title = r["title"] as? String ?: r["original_title"] as? String ?: "",
            coverUrl = (r["poster_path"] as? String)?.let { "https://image.tmdb.org/t/p/w500$it" },
            synopsis = r["overview"] as? String,
            releaseDate = parseDate(r["release_date"] as? String),
            apiSource = "tmdb",
        )

    private fun mapSeries(r: Map<String, Any?>) =
        ApiSearchResult(
            externalId = (r["id"] as? Double)?.toInt()?.toString() ?: r["id"]?.toString() ?: "",
            title = r["name"] as? String ?: r["original_name"] as? String ?: "",
            coverUrl = (r["poster_path"] as? String)?.let { "https://image.tmdb.org/t/p/w500$it" },
            synopsis = r["overview"] as? String,
            releaseDate = parseDate(r["first_air_date"] as? String),
            seasons = (r["number_of_seasons"] as? Double)?.toInt(),
            apiSource = "tmdb",
        )

    private fun parseDate(raw: String?): Date? {
        if (raw.isNullOrEmpty()) return null
        return try {
            java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(raw)
        } catch (_: Exception) {
            null
        }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    companion object {
        internal fun normalizeCredential(raw: String): String = raw.trim().removePrefix("Bearer ").trim()

        /** v3 API keys are 32 hex chars; v4 read access tokens are JWTs (dot-separated). */
        internal fun isV3ApiKey(token: String): Boolean = token.matches(Regex("^[0-9a-fA-F]{32}$"))
    }
}

// ─── TMDB Models ─────────────────────────────────────────────────────────────

data class TmdbPerson(
    val id: Int,
    val name: String,
    val character: String? = null,
    val role: String? = null,
    val photoUrl: String? = null,
) {
    companion object {
        fun cast(j: Map<String, Any?>) =
            TmdbPerson(
                id = (j["id"] as? Double)?.toInt() ?: 0,
                name = j["name"] as? String ?: "",
                character = j["character"] as? String,
                photoUrl = (j["profile_path"] as? String)?.let { "https://image.tmdb.org/t/p/w185$it" },
            )

        fun crew(j: Map<String, Any?>) =
            TmdbPerson(
                id = (j["id"] as? Double)?.toInt() ?: 0,
                name = j["name"] as? String ?: "",
                role = translateRole(j["job"] as? String ?: ""),
                photoUrl = (j["profile_path"] as? String)?.let { "https://image.tmdb.org/t/p/w185$it" },
            )

        // TMDB's `job`/`department` vocabulary is fixed English regardless of the `language`
        // query param — translate it ourselves to match the app's language setting.
        private fun translateRole(job: String): String {
            if (!isPortugueseLocale()) return job
            return mapOf(
                "Director" to "Direção",
                "Screenplay" to "Roteiro",
                "Writer" to "Roteiro",
                "Producer" to "Produção",
                "Executive Producer" to "Produção Executiva",
                "Director of Photography" to "Fotografia",
                "Original Music Composer" to "Trilha Sonora",
                "Editor" to "Edição",
                "Creator" to "Criação",
                "Showrunner" to "Showrunner",
            )[job] ?: job
        }

        // Ordem de prioridade dos cargos principais na Equipe Técnica.
        val jobPriority =
            listOf(
                "Director",
                "Screenplay",
                "Writer",
                "Creator",
                "Showrunner",
                "Director of Photography",
                "Original Music Composer",
                "Producer",
                "Executive Producer",
                "Editor",
            )
    }
}

data class TmdbProvider(
    val name: String,
    val logoUrl: String?,
) {
    val baseName: String get() {
        val lower = name.lowercase()
        return listOf(
            "netflix",
            "prime video",
            "amazon prime",
            "disney+",
            "max",
            "apple tv+",
            "globoplay",
            "paramount+",
            "crunchyroll",
            "mubi",
            "telecine",
            "star+",
        ).firstOrNull { lower.startsWith(it) || lower.contains(it) }
            ?.replaceFirstChar { it.uppercase() } ?: name
    }

    companion object {
        fun fromJson(j: Map<String, Any?>) =
            TmdbProvider(
                name = j["provider_name"] as? String ?: "",
                logoUrl = (j["logo_path"] as? String)?.let { "https://image.tmdb.org/t/p/w92$it" },
            )
    }
}

data class TmdbSeason(
    val number: Int,
    val name: String,
    val episodes: Int,
    val airDate: Date? = null,
    val posterUrl: String? = null,
    val synopsis: String? = null,
) {
    companion object {
        fun fromJson(j: Map<String, Any?>): TmdbSeason {
            val date =
                try {
                    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(j["air_date"] as? String ?: "")
                } catch (
                    _: Exception,
                ) {
                    null
                }
            return TmdbSeason(
                number = (j["season_number"] as? Double)?.toInt() ?: 0,
                name = j["name"] as? String ?: "Season ${j["season_number"]}",
                episodes = (j["episode_count"] as? Double)?.toInt() ?: 0,
                airDate = date,
                posterUrl = (j["poster_path"] as? String)?.let { "https://image.tmdb.org/t/p/w500$it" },
                synopsis = j["overview"] as? String,
            )
        }
    }
}

data class TmdbRelatedMovie(
    val id: Int,
    val title: String,
    val posterUrl: String? = null,
    val year: Int? = null,
) {
    companion object {
        fun fromJson(j: Map<String, Any?>) =
            TmdbRelatedMovie(
                id = (j["id"] as? Double)?.toInt() ?: 0,
                title = j["title"] as? String ?: j["original_title"] as? String ?: "",
                posterUrl = (j["poster_path"] as? String)?.let { "https://image.tmdb.org/t/p/w500$it" },
                year = (j["release_date"] as? String)?.take(4)?.toIntOrNull(),
            )
    }
}

data class TmdbRelatedSeries(
    val id: Int,
    val title: String,
    val posterUrl: String? = null,
    val year: Int? = null,
) {
    companion object {
        fun fromJson(j: Map<String, Any?>) =
            TmdbRelatedSeries(
                id = (j["id"] as? Double)?.toInt() ?: 0,
                title = j["name"] as? String ?: j["original_name"] as? String ?: "",
                posterUrl = (j["poster_path"] as? String)?.let { "https://image.tmdb.org/t/p/w500$it" },
                year = (j["first_air_date"] as? String)?.take(4)?.toIntOrNull(),
            )
    }
}

data class TmdbEpisode(
    val number: Int,
    val name: String,
    val airDate: Date? = null,
    val stillUrl: String? = null,
    val synopsis: String? = null,
) {
    companion object {
        fun fromJson(j: Map<String, Any?>): TmdbEpisode {
            val date =
                try {
                    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(j["air_date"] as? String ?: "")
                } catch (
                    _: Exception,
                ) {
                    null
                }
            return TmdbEpisode(
                number = (j["episode_number"] as? Double)?.toInt() ?: 0,
                name = j["name"] as? String ?: "",
                airDate = date,
                stillUrl = (j["still_path"] as? String)?.let { "https://image.tmdb.org/t/p/w300$it" },
                synopsis = j["overview"] as? String,
            )
        }
    }
}

data class NextEpisode(
    val season: Int,
    val number: Int,
    val airDateMs: Long,
) {
    fun toCache() = mapOf("season" to season, "number" to number, "airDateMs" to airDateMs)

    companion object {
        fun fromTmdb(j: Map<*, *>?): NextEpisode? {
            val airDate = j?.get("air_date") as? String ?: return null
            val date = runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(airDate) }.getOrNull()
            return of(j["season_number"], j["episode_number"], date?.time)
        }

        fun fromCache(data: Map<String, Any?>?): NextEpisode? {
            val saved = data?.get("nextEpisode")
            // Anime has no seasons.
            if (saved !is Map<*, *>) return of(1, saved, data?.get("nextEpisodeAiringAtMs"))
            return of(saved["season"], saved["number"], saved["airDateMs"])
        }

        private fun of(
            season: Any?,
            number: Any?,
            airDateMs: Any?,
        ): NextEpisode? {
            if (season !is Number || number !is Number || airDateMs !is Number) return null
            return NextEpisode(season.toInt(), number.toInt(), airDateMs.toLong())
        }
    }
}

data class TmdbMovieDetails(
    val id: Int,
    val title: String,
    val synopsis: String? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val releaseDate: Date? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val isAnimation: Boolean = false,
    val tmdbStatus: String? = null,
    val cast: List<TmdbPerson> = emptyList(),
    val crew: List<TmdbPerson> = emptyList(),
    val providers: List<TmdbProvider> = emptyList(),
    val related: List<TmdbRelatedMovie> = emptyList(),
) {
    val posterUrl get() = posterPath?.let { "https://image.tmdb.org/t/p/w500$it" }
    val backdropUrl get() = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }

    val runtimeLabel get(): String {
        val min = runtimeMinutes ?: return ""
        val h = min / 60
        val m = min % 60
        return when {
            h == 0 -> "${m}min"
            m == 0 -> "${h}h"
            else -> "${h}h${m}min"
        }
    }

    val uniqueProviders get(): List<TmdbProvider> {
        val seen = mutableSetOf<String>()
        return providers.filter { seen.add(it.baseName) }
    }

    companion object {
        fun fromJson(j: Map<String, Any?>): TmdbMovieDetails {
            val credits = j["credits"] as? Map<*, *>
            val castRaw = (credits?.get("cast") as? List<*>)?.take(15)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
            val crewJobs =
                setOf(
                    "Director",
                    "Screenplay",
                    "Writer",
                    "Producer",
                    "Executive Producer",
                    "Director of Photography",
                    "Original Music Composer",
                )
            val crewRaw =
                (credits?.get("crew") as? List<*>)
                    ?.filterIsInstance<Map<String, Any?>>()
                    ?.filter { it["job"] in crewJobs }
                    ?.sortedBy { TmdbPerson.jobPriority.indexOf(it["job"] as? String ?: "").let { i -> if (i < 0) Int.MAX_VALUE else i } }
                    ?: emptyList()
            val watchRegion =
                (((j["watch/providers"] as? Map<*, *>)?.get("results") as? Map<*, *>)?.get(tmdbLocale().second) as? Map<*, *>)
                    ?.get("flatrate") as? List<*>
                    ?: emptyList<Any>()
            val recs =
                (((j["recommendations"] as? Map<*, *>)?.get("results")) as? List<*>)?.take(10)?.filterIsInstance<Map<String, Any?>>()
                    ?: emptyList()
            val date =
                try {
                    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(j["release_date"] as? String ?: "")
                } catch (
                    _: Exception,
                ) {
                    null
                }
            return TmdbMovieDetails(
                id = (j["id"] as? Double)?.toInt() ?: 0,
                title = j["title"] as? String ?: j["original_title"] as? String ?: "",
                synopsis = overviewOf(j),
                posterPath = j["poster_path"] as? String,
                backdropPath = j["backdrop_path"] as? String,
                releaseDate = date,
                runtimeMinutes = (j["runtime"] as? Double)?.toInt(),
                genres =
                    (j["genres"] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.map { it["name"] as? String ?: "" } ?: emptyList(),
                isAnimation = isWesternAnimation(j),
                tmdbStatus = j["status"] as? String,
                cast = castRaw.map { TmdbPerson.cast(it) },
                crew = crewRaw.map { TmdbPerson.crew(it) },
                providers = watchRegion.filterIsInstance<Map<String, Any?>>().map { TmdbProvider.fromJson(it) },
                related = recs.map { TmdbRelatedMovie.fromJson(it) },
            )
        }
    }
}

data class TmdbSeriesDetails(
    val id: Int,
    val title: String,
    val synopsis: String? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val firstAirDate: Date? = null,
    val lastAirDate: Date? = null,
    val nextEpisode: NextEpisode? = null,
    val totalEpisodes: Int? = null,
    val genres: List<String> = emptyList(),
    val isAnimation: Boolean = false,
    val tmdbStatus: String? = null,
    val network: String? = null,
    val seasons: List<TmdbSeason> = emptyList(),
    val cast: List<TmdbPerson> = emptyList(),
    val crew: List<TmdbPerson> = emptyList(),
    val providers: List<TmdbProvider> = emptyList(),
    val related: List<TmdbRelatedSeries> = emptyList(),
) {
    val posterUrl get() = posterPath?.let { "https://image.tmdb.org/t/p/w500$it" }
    val backdropUrl get() = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }

    val yearLabel get(): String {
        val start =
            firstAirDate?.let {
                java.util.Calendar
                    .getInstance()
                    .also { c -> c.time = it }
                    .get(java.util.Calendar.YEAR)
            } ?: return ""
        if (tmdbStatus == "Returning Series") return "$start – present"
        val end =
            lastAirDate?.let {
                java.util.Calendar
                    .getInstance()
                    .also { c -> c.time = it }
                    .get(java.util.Calendar.YEAR)
            }
        return if (end != null && end != start) "$start – $end" else "$start"
    }

    val uniqueProviders get(): List<TmdbProvider> {
        val seen = mutableSetOf<String>()
        return providers.filter { seen.add(it.baseName) }
    }

    companion object {
        fun fromJson(j: Map<String, Any?>): TmdbSeriesDetails {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            val credits = j["credits"] as? Map<*, *>
            val castRaw = (credits?.get("cast") as? List<*>)?.take(15)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
            val crewJobs = setOf("Executive Producer", "Showrunner", "Director of Photography")
            val crewRaw =
                (credits?.get("crew") as? List<*>)
                    ?.filterIsInstance<Map<String, Any?>>()
                    ?.filter { it["job"] in crewJobs }
                    ?.sortedBy { TmdbPerson.jobPriority.indexOf(it["job"] as? String ?: "").let { i -> if (i < 0) Int.MAX_VALUE else i } }
                    ?: emptyList()
            val creators =
                (j["created_by"] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.map {
                    TmdbPerson(
                        id = (it["id"] as? Double)?.toInt() ?: 0,
                        name = it["name"] as? String ?: "",
                        role = if (isPortugueseLocale()) "Criação" else "Creator",
                        photoUrl = (it["profile_path"] as? String)?.let { p -> "https://image.tmdb.org/t/p/w185$p" },
                    )
                } ?: emptyList()
            val watchRegion =
                (((j["watch/providers"] as? Map<*, *>)?.get("results") as? Map<*, *>)?.get(tmdbLocale().second) as? Map<*, *>)
                    ?.get("flatrate") as? List<*>
                    ?: emptyList<Any>()
            val recs =
                ((j["recommendations"] as? Map<*, *>)?.get("results") as? List<*>)?.take(10)?.filterIsInstance<Map<String, Any?>>()
                    ?: emptyList()
            val first =
                try {
                    fmt.parse(j["first_air_date"] as? String ?: "")
                } catch (_: Exception) {
                    null
                }
            val last =
                try {
                    fmt.parse(j["last_air_date"] as? String ?: "")
                } catch (_: Exception) {
                    null
                }
            val seasons =
                (j["seasons"] as? List<*>)
                    ?.filterIsInstance<Map<String, Any?>>()
                    ?.map { TmdbSeason.fromJson(it) }
                    ?.filter { it.number > 0 } ?: emptyList()
            val network = (j["networks"] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.firstOrNull()?.get("name") as? String
            return TmdbSeriesDetails(
                id = (j["id"] as? Double)?.toInt() ?: 0,
                title = j["name"] as? String ?: j["original_name"] as? String ?: "",
                synopsis = overviewOf(j),
                posterPath = j["poster_path"] as? String,
                backdropPath = j["backdrop_path"] as? String,
                firstAirDate = first,
                lastAirDate = last,
                nextEpisode = NextEpisode.fromTmdb(j["next_episode_to_air"] as? Map<*, *>),
                totalEpisodes = (j["number_of_episodes"] as? Double)?.toInt(),
                genres =
                    (j["genres"] as? List<*>)?.filterIsInstance<Map<String, Any?>>()?.map { it["name"] as? String ?: "" } ?: emptyList(),
                isAnimation = isWesternAnimation(j),
                tmdbStatus = j["status"] as? String,
                network = network,
                seasons = seasons,
                cast = castRaw.map { TmdbPerson.cast(it) },
                crew = creators + crewRaw.map { TmdbPerson.crew(it) },
                providers = watchRegion.filterIsInstance<Map<String, Any?>>().map { TmdbProvider.fromJson(it) },
                related = recs.map { TmdbRelatedSeries.fromJson(it) },
            )
        }
    }
}

/** In English when TMDB has no synopsis in the app's language. */
internal fun overviewOf(j: Map<String, Any?>): String? {
    (j["overview"] as? String)?.takeIf { it.isNotBlank() }?.let { return it }
    val translations = (j["translations"] as? Map<*, *>)?.get("translations") as? List<*>
    val english = translations?.filterIsInstance<Map<*, *>>()?.firstOrNull { it["iso_639_1"] == "en" }
    return ((english?.get("data") as? Map<*, *>)?.get("overview") as? String)?.takeIf { it.isNotBlank() }
}

/**
 * TMDB's Animation genre (id 16 — ids don't change with the request language, names do) on a
 * title whose original language isn't Japanese: Western animation. Japanese animation is anime,
 * tracked as its own media type from AniList instead.
 */
internal fun isWesternAnimation(j: Map<String, Any?>): Boolean {
    val genreIds =
        (j["genres"] as? List<*>)
            ?.filterIsInstance<Map<*, *>>()
            ?.mapNotNull { (it["id"] as? Double)?.toInt() }
            .orEmpty()
    return TMDB_ANIMATION_GENRE_ID in genreIds && j["original_language"] != "ja"
}

private const val TMDB_ANIMATION_GENRE_ID = 16
