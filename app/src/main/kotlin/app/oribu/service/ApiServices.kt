package app.oribu.service

import android.content.Context
import androidx.annotation.StringRes
import app.oribu.R
import app.oribu.data.ApiKeyPreferences
import app.oribu.model.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ApiServices {
    private var _tmdb: TmdbService? = null
    private var _igdb: IgdbService? = null
    private var _anilist: AniListService? = null
    private var _mangadex: MangaDexService? = null
    private var _mangabaka: MangaBakaService? = null
    private var _googleBooks: GoogleBooksService? = null
    private var _openLibrary: OpenLibraryService? = null
    private var _hardcover: HardcoverService? = null
    private var _mangaSearch: MangaSearchService? = null
    private var _kitsu: KitsuService? = null
    private var _animeSearch: AnimeSearchService? = null
    private var _bookSearch: BookSearchService? = null
    private var _steam: SteamService? = null
    private var _psn: PsnService? = null
    val steamStore by lazy { SteamStoreService() }
    val wikipedia by lazy { WikipediaService() }
    private var _itad: ItadService? = null
    private var _steamGridDb: SteamGridDbService? = null
    private var _retroAchievements: RetroAchievementsService? = null
    private var _gameSearch: GameSearchService? = null
    private var _gameCache: GameCacheService? = null
    private var _aniListUsername: String? = null
    private var initialized = false

    // Set when igdb_client_id/secret ARE present but auth failed (wrong credentials, revoked
    // app, network error) — distinct from "not configured" so the UI doesn't tell a user who
    // filled in real keys that they filled in nothing.
    private var _igdbAuthFailed = false
    private var _igdbBuiltInKeyRejected = false

    // ── Initialization ────────────────────────────────────────────────────────

    suspend fun init(context: Context) {
        if (initialized) return
        refresh(context, effectiveSecrets(context))
        initialized = true
    }

    /**
     * Recarrega todos os serviços a partir das chaves atuais (secrets.json + overrides do
     * usuário). Chamado depois que uma chave é salva em Configurações → Integrações ou no
     * passo de onboarding, para a integração passar a valer sem precisar reiniciar o app.
     */
    suspend fun reload(context: Context) {
        refresh(context, effectiveSecrets(context))
    }

    private suspend fun effectiveSecrets(context: Context): Secrets = Secrets.load(context).merge(ApiKeyPreferences.awaitOverrides())

    private suspend fun refresh(
        context: Context,
        secrets: Secrets,
    ) {
        withContext(Dispatchers.IO) {
            // TMDB
            _tmdb =
                if (secrets.tmdbConfigurado) {
                    runCatching { TmdbService(secrets.tmdbBearerToken!!) }.getOrNull()
                } else {
                    null
                }

            // IGDB
            if (secrets.igdbConfigurado) {
                runCatching {
                    val appContext = context.applicationContext
                    val clientId = secrets.igdbClientId!!
                    val clientSecret = secrets.igdbClientSecret!!
                    val token =
                        IgdbAuthService.loadCachedToken(appContext, clientId)
                            ?: IgdbAuthService.getAccessToken(appContext, clientId, clientSecret)
                    _igdb =
                        IgdbService(clientId, token.accessToken) {
                            runCatching { IgdbAuthService.getAccessToken(appContext, clientId, clientSecret).accessToken }.getOrNull()
                        }
                }.fold(
                    onSuccess = {
                        _igdbAuthFailed = false
                        _igdbBuiltInKeyRejected = false
                    },
                    onFailure = {
                        _igdb = null
                        _igdbAuthFailed = true
                        _igdbBuiltInKeyRejected = isBuiltInKeyRejected(it, secrets, Secrets.load(context))
                    },
                )
            } else {
                _igdb = null
                _igdbAuthFailed = false
                _igdbBuiltInKeyRejected = false
            }

            // Manga
            runCatching {
                _anilist = AniListService()
                _mangadex = MangaDexService()
                _mangabaka = MangaBakaService()
                _mangaSearch = MangaSearchService(_anilist!!, _mangadex!!, _mangabaka!!)
                _kitsu = KitsuService()
                _animeSearch = AnimeSearchService(_anilist!!, _kitsu!!)
            }
            _aniListUsername = secrets.anilistUsername

            // Books
            _hardcover =
                if (secrets.hardcoverConfigurado) {
                    runCatching { HardcoverService(apiToken = secrets.hardcoverApiToken!!) }.getOrNull()
                } else {
                    null
                }
            runCatching {
                _openLibrary = OpenLibraryService()
                _googleBooks = GoogleBooksService(apiKey = secrets.googleBooksApiKey)
                _bookSearch = BookSearchService(_googleBooks!!, _openLibrary!!, _hardcover)
            }

            // Steam
            _steam =
                if (secrets.steamConfigurado) {
                    runCatching { SteamService(apiKey = secrets.steamApiKey!!, steamId = secrets.steamId!!) }.getOrNull()
                } else {
                    null
                }

            // GameCacheService + GameSearch
            runCatching {
                _gameCache =
                    GameCacheService(
                        dao = app.oribu.data.db.DB.games,
                        igdb = _igdb,
                    )
                _gameSearch =
                    GameSearchService(
                        igdb = _igdb,
                        gameCache = app.oribu.data.db.DB.games,
                        gameCacheSvc = _gameCache!!,
                    )
            }

            // ITAD
            _itad =
                if (secrets.itadConfigurado) {
                    runCatching { ItadService(apiKey = secrets.itadApiKey!!) }.getOrNull()
                } else {
                    null
                }

            // SteamGridDB
            _steamGridDb =
                if (secrets.steamGridDbConfigurado) {
                    runCatching { SteamGridDbService(apiKey = secrets.steamGridDbApiKey!!) }.getOrNull()
                } else {
                    null
                }

            // RetroAchievements
            _retroAchievements =
                if (secrets.retroAchievementsConfigurado) {
                    runCatching {
                        RetroAchievementsService(
                            username = secrets.retroAchievementsUsername!!,
                            apiKey = secrets.retroAchievementsApiKey!!,
                        )
                    }.getOrNull()
                } else {
                    null
                }
        }
    }

    // ── Runtime OAuth2 token updates ──────────────────────────────────────────

    fun setAniListToken(accessToken: String) {
        _anilist = AniListService(accessToken = accessToken)
        _mangaSearch = MangaSearchService(_anilist!!, _mangadex!!, _mangabaka!!)
        _animeSearch = AnimeSearchService(_anilist!!, _kitsu!!)
    }

    fun setPsnToken(accessToken: String) {
        _psn = PsnService(accessToken)
    }

    fun clearPsnToken() {
        _psn = null
    }

    // ── Getters ───────────────────────────────────────────────────────────────

    val tmdb get() = _tmdb ?: error("TMDB not configured")
    val igdb get() = _igdb ?: error("IGDB not configured")
    val anilist get() = _anilist!!
    val mangadex get() = _mangadex!!
    val mangabaka get() = _mangabaka!!
    val googleBooks get() = _googleBooks!!
    val openLibrary get() = _openLibrary!!
    val hardcover get() = _hardcover ?: error("Hardcover not configured")
    val mangaSearch get() = _mangaSearch!!
    val kitsu get() = _kitsu!!
    val animeSearch get() = _animeSearch!!
    val bookSearch get() = _bookSearch!!
    val gameSearch get() = _gameSearch!!
    val gameCache get() = _gameCache
    val steam get() = _steam ?: error("Steam not configured")
    val psn get() = _psn
    val itad get() = _itad
    val steamGridDb get() = _steamGridDb ?: error("SteamGridDB not configured")
    val retroAchievements get() = _retroAchievements ?: error("RetroAchievements not configured")
    val aniListUsername get() = _aniListUsername

    val tmdbAvailable get() = _tmdb != null
    val igdbAvailable get() = _igdb != null
    val igdbAuthFailed get() = _igdbAuthFailed
    val igdbBuiltInKeyRejected get() = _igdbBuiltInKeyRejected
    val steamAvailable get() = _steam != null
    val psnAvailable get() = _psn != null
    val itadAvailable get() = _itad != null
    val steamGridDbAvailable get() = _steamGridDb != null
    val retroAchievementsAvailable get() = _retroAchievements != null
    val hardcoverAvailable get() = _hardcover != null
    val gameSearchAvailable get() = _gameSearch != null

    /** Twitch answers 400 to an unknown client id and 403 to a wrong secret. */
    internal fun isBuiltInKeyRejected(
        error: Throwable,
        used: Secrets,
        bundled: Secrets,
    ): Boolean =
        error is ApiException &&
            error.httpCode in setOf(400, 401, 403) &&
            used.igdbClientId == bundled.igdbClientId &&
            used.igdbClientSecret == bundled.igdbClientSecret

    // ── Config validation ─────────────────────────────────────────────────────

    fun serviceUnavailableReason(type: MediaType): ServiceUnavailableReason? =
        when (type) {
            MediaType.MOVIE, MediaType.SERIES -> {
                if (!tmdbAvailable) ServiceUnavailableReason.TMDB_NOT_CONFIGURED else null
            }

            MediaType.GAME -> {
                when {
                    igdbBuiltInKeyRejected -> ServiceUnavailableReason.IGDB_BUILT_IN_KEY_REJECTED
                    igdbAuthFailed -> ServiceUnavailableReason.IGDB_AUTH_FAILED
                    !igdbAvailable -> ServiceUnavailableReason.IGDB_NOT_CONFIGURED
                    else -> null
                }
            }

            MediaType.MANGA, MediaType.WEBTOON, MediaType.ANIME, MediaType.BOOK -> {
                null
            }
        }
}

enum class ServiceUnavailableReason(
    @StringRes val messageRes: Int,
) {
    TMDB_NOT_CONFIGURED(R.string.service_tmdb_not_configured),
    IGDB_NOT_CONFIGURED(R.string.service_igdb_not_configured),
    IGDB_AUTH_FAILED(R.string.service_igdb_auth_failed),
    IGDB_BUILT_IN_KEY_REJECTED(R.string.service_igdb_built_in_key_rejected),
}
