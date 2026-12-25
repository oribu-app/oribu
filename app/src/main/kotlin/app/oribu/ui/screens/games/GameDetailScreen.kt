package app.oribu.ui.screens.games

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.oribu.R
import app.oribu.data.db.DB
import app.oribu.model.GameConsole
import app.oribu.model.GamePlaythrough
import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.label
import app.oribu.service.ApiServices
import app.oribu.service.IgdbTimeToBeat
import app.oribu.service.ItadDeal
import app.oribu.service.ItadPricePoint
import app.oribu.service.MediaCacheService
import app.oribu.service.SteamGridDbService
import app.oribu.ui.components.AnotacoesSection
import app.oribu.ui.components.CoverImage
import app.oribu.ui.locale.formatDate
import app.oribu.ui.navigation.COVER_PICKER_RESTORE
import app.oribu.ui.navigation.navigateToAnotacoes
import app.oribu.ui.navigation.navigateToCoverPicker
import app.oribu.ui.navigation.rememberAnotacoesResult
import app.oribu.ui.navigation.rememberCoverPickerResult
import app.oribu.ui.theme.AppThemeController
import app.oribu.ui.theme.ColorJogo
import app.oribu.ui.theme.ColorSteamLight
import app.oribu.ui.theme.CoverThemedSurface
import app.oribu.ui.theme.readableAccent
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

class GameDetailViewModel : ViewModel() {
    var mediaItem by mutableStateOf<MediaItem?>(null)
    var cache by mutableStateOf<Map<String, Any?>?>(null)
    var loadingCache by mutableStateOf(true)
    var itadDeals by mutableStateOf<List<ItadDeal>>(emptyList())
    var priceHistory by mutableStateOf<List<ItadPricePoint>>(emptyList())
    private var initialized = false
    private var pricedAppId: Int? = null

    fun init(initial: MediaItem) {
        if (initialized) return
        initialized = true
        mediaItem = initial
        viewModelScope.launch {
            cache = MediaCacheService.load(initial)
            loadPrices(initial)
            loadingCache = false
            // Only now: a refresh that needs no network could finish before the load above.
            MediaCacheService.doubleCheck(initial) {
                // The refresh may have changed the item: the next edit must start from it.
                initial.id?.let { DB.repo.getById(it) }?.let { mediaItem = it }
                val updated = MediaCacheService.load(initial)
                cache = updated
                loadPrices(initial)
            }
        }
    }

    private fun loadPrices(item: MediaItem) {
        val itad = ApiServices.itad ?: return
        val steamAppId = item.steamAppId ?: MediaCacheService.steamAppId(cache) ?: return
        if (steamAppId == pricedAppId) return
        pricedAppId = steamAppId
        viewModelScope.launch(Dispatchers.IO) {
            val uuid = itad.lookupGameUuid(steamAppId) ?: return@launch
            itadDeals = itad.getPrices(uuid)
            priceHistory = itad.getPriceHistory(uuid)
        }
    }

    fun setStatus(newStatus: MediaStatus) {
        val current = mediaItem ?: return
        val now = java.util.Date()
        val isCompletion = newStatus in listOf(MediaStatus.FINISHED, MediaStatus.COMPLETED, MediaStatus.PLATINUM)
        val updated =
            current.copy(
                status = newStatus,
                // completionDate genérico segue usado por GamesScreen para ordenar Histórico/Platinado.
                completionDate = if (isCompletion) now else current.completionDate,
                historyCompletionDate =
                    if (newStatus == MediaStatus.FINISHED &&
                        current.historyCompletionDate == null
                    ) {
                        now
                    } else {
                        current.historyCompletionDate
                    },
                extrasCompletionDate =
                    if (newStatus == MediaStatus.COMPLETED &&
                        current.extrasCompletionDate == null
                    ) {
                        now
                    } else {
                        current.extrasCompletionDate
                    },
                platinumCompletionDate =
                    if (newStatus == MediaStatus.PLATINUM &&
                        current.platinumCompletionDate == null
                    ) {
                        now
                    } else {
                        current.platinumCompletionDate
                    },
            )
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun setConsole(console: GameConsole) {
        val current = mediaItem ?: return
        val updated = current.copy(console = console)
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun toggleFavorite() {
        val current = mediaItem ?: return
        val updated = current.copy(favorite = !current.favorite)
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun setNotes(text: String) {
        val current = mediaItem ?: return
        val updated = current.copy(personalNotes = text.ifBlank { null })
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    /** Applies a cover picked from SteamGridDB — the item's cover then wins over IGDB's cached one. */
    fun setCover(url: String) {
        val current = mediaItem ?: return
        val updated = current.copy(coverUrl = url)
        mediaItem = updated
        cache = cache?.plus("coverUrl" to url)
        viewModelScope.launch { DB.repo.update(updated) }
    }

    /** Drops the custom cover and re-fetches the original one from IGDB/game_cache. */
    fun restoreOriginalCover() {
        val current = mediaItem ?: return
        val cleared = current.copy(coverUrl = null)
        mediaItem = cleared
        viewModelScope.launch {
            DB.repo.update(cleared)
            MediaCacheService.fetchAndPersist(cleared)
            cache = MediaCacheService.load(cleared)
            val original = (cache?.get("coverUrl") as? String) ?: return@launch
            val restored = cleared.copy(coverUrl = original)
            mediaItem = restored
            DB.repo.update(restored)
        }
    }

    fun savePlaythrough(playthrough: GamePlaythrough) {
        val id = mediaItem?.id ?: return
        viewModelScope.launch { DB.repo.savePlaythrough(id, playthrough) }
    }

    fun deletePlaythrough(id: Int) {
        viewModelScope.launch { DB.repo.deletePlaythrough(id) }
    }

    fun refreshCache() {
        val current = mediaItem ?: return
        viewModelScope.launch {
            MediaCacheService.fetchAndPersist(current)
            cache = MediaCacheService.load(current)
        }
    }

    fun delete(onDone: () -> Unit) {
        val current = mediaItem ?: return
        viewModelScope.launch {
            current.id?.let {
                DB.repo.delete(it)
            }
            onDone()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun GameDetailScreen(
    navController: NavController,
    initialItem: MediaItem,
    vm: GameDetailViewModel = viewModel(),
) {
    LaunchedEffect(Unit) { vm.init(initialItem) }

    val anotacoesResult = rememberAnotacoesResult(navController)
    LaunchedEffect(anotacoesResult) { anotacoesResult?.let { vm.setNotes(it) } }

    val coverPickerResult = rememberCoverPickerResult(navController)
    LaunchedEffect(coverPickerResult) {
        when (coverPickerResult) {
            null -> {}

            COVER_PICKER_RESTORE -> {
                vm.restoreOriginalCover()
            }

            else -> {
                vm.setCover(coverPickerResult)
            }
        }
    }

    val mediaItem = vm.mediaItem ?: initialItem
    val cache = vm.cache
    val timeToBeat = MediaCacheService.timeToBeat(cache)
    val console = mediaItem.console
    val platformColor = console?.color ?: ColorJogo
    // Steam's own colour is too dark to be read on a dark background, even lightened.
    val darkTheme = AppThemeController.darkMode
    val accentColor = readableAccent(if (darkTheme && console?.isSteam == true) ColorSteamLight else platformColor, darkTheme)

    var showDelete by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showStatusMenu by remember { mutableStateOf(false) }
    var showCompletedMenu by remember { mutableStateOf(false) }
    var showConsoleMenu by remember { mutableStateOf(false) }
    var openScreenshot by remember { mutableStateOf<Int?>(null) }
    var showAddPlaythrough by remember { mutableStateOf(false) }
    var showAllAchievements by remember { mutableStateOf(false) }
    var editingPlaythrough by remember { mutableStateOf<GamePlaythrough?>(null) }

    val playthroughs by remember(mediaItem.id) {
        mediaItem.id?.let { DB.repo.watchPlaythroughs(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val artworkUrl = cache?.get("artworkUrl") as? String
    val coverUrl =
        mediaItem.coverUrl?.takeIf { SteamGridDbService.isSteamGridDbUrl(it) }
            ?: cache?.get("coverUrl") as? String
            ?: mediaItem.coverUrl
    val synopsis = cache?.get("synopsis") as? String
    val storyline = cache?.get("storyline") as? String
    val wikipediaUrl = cache?.get("wikipediaUrl") as? String
    val themes = cache?.get("themes") as? String
    val gameModes = cache?.get("gameModes") as? String
    val screenshots = (cache?.get("screenshots") as? List<*>)?.filterIsInstance<String>().orEmpty()
    val videos = (cache?.get("videos") as? List<*>)?.filterIsInstance<Map<String, Any?>>().orEmpty()
    val genre = cache?.get("genre") as? String ?: mediaItem.genre
    val developer = cache?.get("developer") as? String ?: mediaItem.developer
    val publisher = cache?.get("publisher") as? String
    val platforms = (cache?.get("platforms") as? List<*>)?.filterIsInstance<String>()
    val releaseDateMs = (cache?.get("releaseDate") as? Double)?.toLong()
    val dlcs = (cache?.get("dlcs") as? List<*>)?.filterIsInstance<Map<String, Any?>>()
    val achievements = (cache?.get("achievements") as? List<*>)?.filterIsInstance<Map<String, Any?>>()
    val expansions = (cache?.get("expansions") as? List<*>)?.filterIsInstance<Map<String, Any?>>()
    val recommendations = (cache?.get("recommendations") as? List<*>)?.filterIsInstance<Map<String, Any?>>()

    val currentPlatformLabel = consoleDisplayName(console)
    // Enquanto o cache não traz a lista completa da API (ex.: jogo recém-adicionado),
    // ainda mostramos ao menos a plataforma já rastreada — essencial pra exclusivos.
    val platformsDisplay = platforms?.takeIf { it.isNotEmpty() } ?: currentPlatformLabel?.let { listOf(it) }
    val bgUrl = artworkUrl ?: coverUrl

    val registroLabel =
        when (mediaItem.status) {
            MediaStatus.PLAYING -> mediaItem.status.label
            MediaStatus.REPLAYING -> mediaItem.status.label
            MediaStatus.QUEUED -> stringResource(R.string.games_tab_backlog)
            MediaStatus.FINISHED -> stringResource(R.string.game_detail_status_completed_story)
            MediaStatus.COMPLETED -> stringResource(R.string.game_detail_status_completed_extras)
            MediaStatus.PLATINUM -> stringResource(R.string.game_detail_status_completed_100)
            MediaStatus.DROPPED -> mediaItem.status.label
            MediaStatus.WAITING_RELEASE -> stringResource(R.string.games_tab_upcoming)
            else -> mediaItem.status.label
        }

    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val coverWidth = (screenWidth * 0.58f).coerceIn(160.dp, 230.dp)
    val coverHeight = coverWidth / 0.714f

    CoverThemedSurface(coverUrl) {
        Scaffold { _ ->
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    // ── Header ────────────────────────────────────────────────────
                    item {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(coverHeight + 160.dp), // cover + top status bar space + title
                        ) {
                            // Blurred background
                            AsyncImage(
                                model = bgUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().blur(28.dp),
                            )
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))

                            // Centered cover + title (below status bar area)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.Center)
                                    .padding(top = 56.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                // Cover with shadow
                                Box(
                                    Modifier
                                        .shadow(30.dp, RoundedCornerShape(8.dp))
                                        .clip(RoundedCornerShape(8.dp)),
                                ) {
                                    AsyncImage(
                                        model = coverUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.width(coverWidth).height(coverHeight),
                                    )
                                }
                                Spacer(Modifier.height(28.dp))
                                // Title
                                Text(
                                    mediaItem.title,
                                    color = Color.White,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 28.dp),
                                    lineHeight = 26.sp,
                                )
                            }

                            // Bottom gradient fade
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(60.dp)
                                    .align(Alignment.BottomCenter)
                                    .background(
                                        androidx.compose.ui.graphics.Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)),
                                        ),
                                    ),
                            )
                        }
                    }

                    // ── Status button row (centered) ──────────────────────────────
                    item {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 20.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Status button — IntrinsicWidth style, centered
                            // Aguardando Lançamento é um status fixo: some sozinho quando o jogo sai.
                            val statusFixed = mediaItem.status == MediaStatus.WAITING_RELEASE
                            Box {
                                Surface(
                                    color = platformColor,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier =
                                        Modifier
                                            .widthIn(min = 150.dp, max = 260.dp)
                                            .let { if (statusFixed) it else it.clickable { showStatusMenu = true } },
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 20.dp, vertical = 13.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            if (statusFixed) Icons.Default.Schedule else Icons.Default.UnfoldMore,
                                            null,
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            registroLabel,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                        )
                                    }
                                }
                                DropdownMenu(expanded = showStatusMenu, onDismissRequest = { showStatusMenu = false }) {
                                    GameStatusMenuItem(
                                        Icons.Default.PlayArrow,
                                        MediaStatus.PLAYING.label,
                                        mediaItem.status == MediaStatus.PLAYING,
                                        accentColor,
                                    ) {
                                        vm.setStatus(MediaStatus.PLAYING)
                                        showStatusMenu =
                                            false
                                    }
                                    GameStatusMenuItem(
                                        Icons.Default.Replay,
                                        MediaStatus.REPLAYING.label,
                                        mediaItem.status == MediaStatus.REPLAYING,
                                        accentColor,
                                    ) {
                                        vm.setStatus(MediaStatus.REPLAYING)
                                        showStatusMenu =
                                            false
                                    }
                                    GameStatusMenuItem(
                                        Icons.Default.Queue,
                                        stringResource(R.string.games_tab_backlog),
                                        mediaItem.status == MediaStatus.QUEUED,
                                        accentColor,
                                    ) {
                                        vm.setStatus(MediaStatus.QUEUED)
                                        showStatusMenu =
                                            false
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.game_detail_completed_menu)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.CheckCircle,
                                                null,
                                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                            )
                                        },
                                        trailingIcon = {
                                            if (mediaItem.status in
                                                listOf(MediaStatus.FINISHED, MediaStatus.COMPLETED, MediaStatus.PLATINUM)
                                            ) {
                                                Icon(Icons.Default.Check, null, tint = accentColor, modifier = Modifier.size(16.dp))
                                            } else {
                                                Icon(
                                                    Icons.Default.ChevronRight,
                                                    null,
                                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        },
                                        onClick = {
                                            showStatusMenu = false
                                            showCompletedMenu = true
                                        },
                                    )
                                    GameStatusMenuItem(
                                        Icons.Default.Close,
                                        MediaStatus.DROPPED.label,
                                        mediaItem.status == MediaStatus.DROPPED,
                                        accentColor,
                                    ) {
                                        vm.setStatus(MediaStatus.DROPPED)
                                        showStatusMenu =
                                            false
                                    }
                                }
                            }
                            // "Completed" submenu — Story / Extras / 100%
                            Box {
                                DropdownMenu(expanded = showCompletedMenu, onDismissRequest = { showCompletedMenu = false }) {
                                    GameStatusMenuItem(
                                        Icons.Default.MenuBook,
                                        stringResource(R.string.game_detail_completed_story),
                                        mediaItem.status == MediaStatus.FINISHED,
                                        accentColor,
                                    ) {
                                        vm.setStatus(MediaStatus.FINISHED)
                                        showCompletedMenu =
                                            false
                                    }
                                    GameStatusMenuItem(
                                        Icons.Default.AutoAwesome,
                                        "Extras",
                                        mediaItem.status == MediaStatus.COMPLETED,
                                        accentColor,
                                    ) {
                                        vm.setStatus(MediaStatus.COMPLETED)
                                        showCompletedMenu =
                                            false
                                    }
                                    GameStatusMenuItem(
                                        Icons.Default.EmojiEvents,
                                        "100%",
                                        mediaItem.status == MediaStatus.PLATINUM,
                                        accentColor,
                                    ) {
                                        vm.setStatus(MediaStatus.PLATINUM)
                                        showCompletedMenu =
                                            false
                                    }
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            // "..." button — 48x48 square with border
                            Box {
                                IconButton(onClick = { showMoreMenu = true }) {
                                    Icon(Icons.Default.MoreHoriz, null)
                                }
                                DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                                    DropdownMenuItem(text = {
                                        Text(
                                            stringResource(R.string.action_refresh),
                                        )
                                    }, leadingIcon = { Icon(Icons.Default.Refresh, null) }, onClick = {
                                        vm.refreshCache()
                                        showMoreMenu =
                                            false
                                    })
                                    DropdownMenuItem(text = {
                                        Text(
                                            stringResource(R.string.label_notes),
                                        )
                                    }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Notes, null) }, onClick = {
                                        navController.navigateToAnotacoes(mediaItem)
                                        showMoreMenu =
                                            false
                                    })
                                    DropdownMenuItem(text = {
                                        Text(stringResource(R.string.cover_picker_title))
                                    }, leadingIcon = { Icon(Icons.Default.Image, null) }, onClick = {
                                        navController.navigateToCoverPicker(mediaItem)
                                        showMoreMenu = false
                                    })
                                    if ((platforms?.size ?: 0) > 1) {
                                        DropdownMenuItem(text = {
                                            Text(
                                                stringResource(R.string.game_detail_change_platform),
                                            )
                                        }, leadingIcon = { Icon(Icons.Default.Devices, null) }, onClick = {
                                            showConsoleMenu =
                                                true
                                            ; showMoreMenu = false
                                        })
                                    }
                                    DropdownMenuItem(text = {
                                        Text(
                                            stringResource(
                                                if (mediaItem.favorite) R.string.action_remove_favorite else R.string.action_favorite,
                                            ),
                                        )
                                    }, leadingIcon = {
                                        Icon(
                                            if (mediaItem.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                            null,
                                        )
                                    }, onClick = {
                                        vm.toggleFavorite()
                                        showMoreMenu =
                                            false
                                    })
                                    HorizontalDivider()
                                    DropdownMenuItem(text = {
                                        Text(stringResource(R.string.game_detail_remove_game), color = MaterialTheme.colorScheme.error)
                                    }, leadingIcon = {
                                        Icon(
                                            Icons.Default.Delete,
                                            null,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }, onClick = {
                                        showDelete =
                                            true
                                        ; showMoreMenu = false
                                    })
                                }
                            }
                        }
                    }

                    val contentPad = Modifier.padding(horizontal = 16.dp)

                    // ── Sinopse ───────────────────────────────────────────────────
                    if (synopsis != null) {
                        item {
                            Column(contentPad) {
                                ExpandableSection(stringResource(R.string.label_synopsis), synopsis, accentColor) {
                                    if (wikipediaUrl != null) {
                                        val uriHandler = LocalUriHandler.current
                                        Text(
                                            stringResource(R.string.game_detail_wikipedia_credit),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                            modifier =
                                                Modifier
                                                    .clickable { runCatching { uriHandler.openUri(wikipediaUrl) } }
                                                    .padding(vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (storyline != null) {
                        item {
                            Column(contentPad) {
                                ExpandableSection(stringResource(R.string.game_detail_storyline), storyline, accentColor)
                            }
                        }
                    }

                    // ── Informações ───────────────────────────────────────────────
                    if (listOfNotNull(genre, themes, gameModes, developer, publisher).isNotEmpty()) {
                        item {
                            Column(contentPad) {
                                GameSectionTitle(stringResource(R.string.label_information))
                                Spacer(Modifier.height(10.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (genre != null) GameInfoTile(stringResource(R.string.label_genre), genre)
                                    if (themes != null) GameInfoTile(stringResource(R.string.game_detail_themes), themes)
                                    if (gameModes != null) GameInfoTile(stringResource(R.string.game_detail_modes), gameModes)
                                    if (developer != null) GameInfoTile(stringResource(R.string.label_developer), developer)
                                    if (publisher != null) GameInfoTile(stringResource(R.string.label_publisher), publisher)
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    // ── Imagens e vídeos ──────────────────────────────────────────
                    if (screenshots.isNotEmpty()) {
                        item {
                            Column(contentPad) {
                                GameSectionTitle(stringResource(R.string.game_detail_screenshots))
                                Spacer(Modifier.height(12.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    itemsIndexed(screenshots) { index, url ->
                                        AsyncImage(
                                            model = url,
                                            contentDescription =
                                                stringResource(R.string.game_detail_screenshot_position, index + 1, screenshots.size),
                                            contentScale = ContentScale.Crop,
                                            modifier =
                                                Modifier
                                                    .width(220.dp)
                                                    .aspectRatio(16f / 9f)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                                    .clickable { openScreenshot = index },
                                        )
                                    }
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }
                    if (videos.isNotEmpty()) {
                        item {
                            val uriHandler = LocalUriHandler.current
                            Column(contentPad) {
                                Row(verticalAlignment = Alignment.Bottom) {
                                    GameSectionTitle(stringResource(R.string.game_detail_videos))
                                    Spacer(Modifier.width(6.dp))
                                    Text("YouTube", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
                                }
                                Spacer(Modifier.height(6.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(videos) { video ->
                                        AssistChip(
                                            onClick = {
                                                runCatching { uriHandler.openUri("https://www.youtube.com/watch?v=${video["youtubeId"]}") }
                                            },
                                            label = { Text(video["name"] as? String ?: "YouTube") },
                                            leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                                        )
                                    }
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    // ── Disponível em ─────────────────────────────────────────────
                    if (!platformsDisplay.isNullOrEmpty()) {
                        item {
                            Column(contentPad) {
                                GameSectionTitle(stringResource(R.string.game_detail_available_on))
                                Spacer(Modifier.height(10.dp))
                                androidx.compose.foundation.layout.FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    platformsDisplay.forEach { platform ->
                                        val highlighted = platform == currentPlatformLabel
                                        PlatformTag(platform, highlighted, accentColor)
                                    }
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    // ── DLCs e Expansões ────────────────────────────────────────────
                    if (!dlcs.isNullOrEmpty() || !expansions.isNullOrEmpty()) {
                        item {
                            Column(contentPad) {
                                GameSectionTitle(stringResource(R.string.game_detail_dlcs_expansions))
                                Spacer(Modifier.height(12.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items((expansions.orEmpty() + dlcs.orEmpty())) { g ->
                                        GameRelatedTile(
                                            title = g["title"] as? String ?: "",
                                            coverUrl = g["coverUrl"] as? String,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    // ── Datas ─────────────────────────────────────────────────────
                    item {
                        Column(contentPad) {
                            GameSectionTitle(stringResource(R.string.label_dates))
                            Spacer(Modifier.height(10.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                GameInfoTile(stringResource(R.string.label_added), formatDate(mediaItem.addedDate.time))
                                if (mediaItem.historyCompletionDate != null) {
                                    GameInfoTile(
                                        stringResource(R.string.game_detail_completed_story_date),
                                        formatDate(mediaItem.historyCompletionDate.time),
                                    )
                                }
                                if (mediaItem.extrasCompletionDate != null) {
                                    GameInfoTile(
                                        stringResource(R.string.game_detail_completed_extras_date),
                                        formatDate(mediaItem.extrasCompletionDate.time),
                                    )
                                }
                                if (mediaItem.platinumCompletionDate != null) {
                                    GameInfoTile(
                                        stringResource(R.string.game_detail_completed_100_date),
                                        formatDate(mediaItem.platinumCompletionDate.time),
                                    )
                                }
                                if (releaseDateMs != null) {
                                    GameInfoTile(
                                        stringResource(R.string.label_release_date),
                                        formatDate(releaseDateMs),
                                    )
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }

                    // ── Jogatinas ─────────────────────────────────────────────────
                    item {
                        Column(contentPad) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                GameSectionTitle(stringResource(R.string.game_detail_playthroughs))
                                IconButton(
                                    onClick = {
                                        editingPlaythrough = null
                                        showAddPlaythrough = true
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Add,
                                        contentDescription = stringResource(R.string.game_detail_new_playthrough),
                                        tint = accentColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            if (playthroughs.isEmpty()) {
                                Text(
                                    stringResource(R.string.game_detail_no_playthroughs),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    playthroughs.forEach { pt ->
                                        PlaythroughTile(
                                            playthrough = pt,
                                            color = accentColor,
                                            onClick = {
                                                editingPlaythrough = pt
                                                showAddPlaythrough = true
                                            },
                                            onDelete = { vm.deletePlaythrough(pt.id) },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }

                    item {
                        AnotacoesSection(mediaItem.personalNotes) { navController.navigateToAnotacoes(mediaItem) }
                    }

                    // ── Duração estimada (IGDB) ───────────────────────────────────
                    if (timeToBeat != null) {
                        item {
                            Column(contentPad) {
                                Row(verticalAlignment = Alignment.Bottom) {
                                    GameSectionTitle(stringResource(R.string.game_detail_estimated_duration))
                                    Spacer(Modifier.width(6.dp))
                                    Text("IGDB", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
                                }
                                Spacer(Modifier.height(10.dp))
                                TimeToBeatCard(timeToBeat, accentColor)
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    // ── Preços (IsThereAnyDeal) ────────────────────────────────────
                    if (vm.itadDeals.isNotEmpty()) {
                        item {
                            Column(contentPad) {
                                Row(verticalAlignment = Alignment.Bottom) {
                                    GameSectionTitle(stringResource(R.string.label_prices))
                                    Spacer(Modifier.width(6.dp))
                                    Text("IsThereAnyDeal", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
                                }
                                Spacer(Modifier.height(10.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    vm.itadDeals.sortedBy { it.price }.forEach { deal -> PriceDealTile(deal, accentColor) }
                                }
                                if (vm.priceHistory.size >= 2) {
                                    Spacer(Modifier.height(16.dp))
                                    Text(
                                        stringResource(R.string.game_detail_lowest_price_over_time),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    val runningMinPoints =
                                        remember(vm.priceHistory) {
                                            var min = Double.MAX_VALUE
                                            vm.priceHistory.map { p ->
                                                min = minOf(min, p.price)
                                                app.oribu.ui.components
                                                    .LinePoint(p.timestampMs.toFloat(), min.toFloat())
                                            }
                                        }
                                    app.oribu.ui.components.LineChartCanvas(
                                        points = runningMinPoints,
                                        lineColor = accentColor,
                                        modifier = Modifier.fillMaxWidth().height(80.dp),
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(
                                            formatDate(vm.priceHistory.first().timestampMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                                        )
                                        Text(
                                            stringResource(
                                                R.string.game_detail_lowest_price,
                                                "R$ %.2f".format(runningMinPoints.last().y),
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accentColor,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    // ── Conquistas / Troféus ──────────────────────────────────────
                    val showAchievements =
                        mediaItem.achievementsUnlocked != null ||
                            mediaItem.totalAchievements != null ||
                            mediaItem.hasTrophies ||
                            !achievements.isNullOrEmpty()
                    if (showAchievements) {
                        item {
                            Column(contentPad) {
                                GameSectionTitle(
                                    stringResource(
                                        if (console?.isPlayStation ==
                                            true
                                        ) {
                                            R.string.label_trophies
                                        } else {
                                            R.string.label_achievements
                                        },
                                    ),
                                )
                                Spacer(Modifier.height(10.dp))
                                AchievementsCard(
                                    item = mediaItem,
                                    // Synced counts (Steam/RetroAchievements) only live in the cache —
                                    // manual values on the item still take priority.
                                    unlocked = mediaItem.achievementsUnlocked ?: (cache?.get("achievementsUnlocked") as? Number)?.toInt(),
                                    total = mediaItem.totalAchievements ?: (cache?.get("totalAchievements") as? Number)?.toInt(),
                                    isPS = console?.isPlayStation == true,
                                    color = accentColor,
                                )
                                if (!achievements.isNullOrEmpty()) {
                                    Spacer(Modifier.height(12.dp))
                                    val sorted =
                                        remember(achievements) {
                                            achievements.sortedByDescending { it["achieved"] as? Boolean == true }
                                        }
                                    val visible = if (showAllAchievements) sorted else sorted.take(5)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        visible.forEach { a ->
                                            AchievementRow(
                                                name = a["name"] as? String ?: "",
                                                description = a["description"] as? String,
                                                iconUrl = a["icon"] as? String,
                                                achieved = a["achieved"] as? Boolean == true,
                                                color = accentColor,
                                            )
                                        }
                                    }
                                    if (sorted.size > 5) {
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            if (showAllAchievements) {
                                                stringResource(R.string.action_see_less)
                                            } else {
                                                stringResource(R.string.game_detail_view_all_achievements, sorted.size)
                                            },
                                            color = accentColor,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.clickable { showAllAchievements = !showAllAchievements },
                                        )
                                    }
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    // ── Recomendações ────────────────────────────────────────────────
                    if (!recommendations.isNullOrEmpty()) {
                        item {
                            Column(contentPad) {
                                GameSectionTitle(stringResource(R.string.label_recommendations))
                                Spacer(Modifier.height(12.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(recommendations) { g ->
                                        GameRelatedTile(
                                            title = g["title"] as? String ?: "",
                                            coverUrl = g["coverUrl"] as? String,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }

                    item { Spacer(Modifier.height(80.dp)) }
                }

                // Floating back button — circular, black-54 background
                IconButton(
                    onClick = { navController.popBackStack() },
                    modifier = Modifier.statusBarsPadding().padding(4.dp),
                ) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .background(Color.Black.copy(alpha = 0.54f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    openScreenshot?.let { index -> ScreenshotViewer(screenshots, index) { openScreenshot = null } }

    // ── Console selection sheet ────────────────────────────────────────────────
    if (showConsoleMenu) {
        // PC and Steam are the same platform for library purposes (no support for Epic
        // Games or other separate stores) — presented as a single "PC" option, which
        // uses the STEAM console internally to keep achievement tracking working.
        val othersLabel = stringResource(R.string.label_others)
        val groups =
            listOf(
                "PC" to listOf(GameConsole.STEAM),
                "PlayStation" to
                    listOf(
                        GameConsole.PS5,
                        GameConsole.PS4,
                        GameConsole.PS3,
                        GameConsole.PS2,
                        GameConsole.PS1,
                        GameConsole.PSP,
                        GameConsole.PS_VITA,
                    ),
                "Xbox" to listOf(GameConsole.XSX, GameConsole.X_ONE, GameConsole.X360, GameConsole.XBOX),
                "Nintendo" to
                    listOf(
                        GameConsole.NS2,
                        GameConsole.NS,
                        GameConsole.WII_U,
                        GameConsole.WII,
                        GameConsole.GCN,
                        GameConsole.N64,
                        GameConsole.SNES,
                        GameConsole.NES,
                        GameConsole.N3DS,
                        GameConsole.DS,
                        GameConsole.GBA,
                    ),
                othersLabel to listOf(GameConsole.MOBILE, GameConsole.OUTRO),
            )
        ModalBottomSheet(onDismissRequest = { showConsoleMenu = false }) {
            Text(
                stringResource(R.string.game_detail_change_platform),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            LazyColumn(Modifier.fillMaxWidth()) {
                groups.forEach { (groupLabel, consoles) ->
                    item {
                        Text(
                            groupLabel.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                    items(consoles.size) { idx ->
                        val c = consoles[idx]
                        val isSelected = c == console || (c == GameConsole.STEAM && console == GameConsole.PC)
                        ListItem(
                            headlineContent = { Text(c.label) },
                            leadingContent = {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        vm.setConsole(c)
                                        showConsoleMenu = false
                                    },
                                    colors = RadioButtonDefaults.colors(selectedColor = accentColor),
                                )
                            },
                            modifier =
                                Modifier.clickable {
                                    vm.setConsole(c)
                                    showConsoleMenu = false
                                },
                        )
                    }
                }
                item { Spacer(Modifier.height(32.dp)) }
            }
        }
    }

    if (showAddPlaythrough) {
        AddPlaythroughDialog(
            initial = editingPlaythrough,
            color = accentColor,
            onDismiss = { showAddPlaythrough = false },
            onSave = {
                vm.savePlaythrough(it)
                showAddPlaythrough = false
            },
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.game_detail_remove_game)) },
            text = { Text(stringResource(R.string.game_detail_remove_confirm, mediaItem.title)) },
            confirmButton = {
                Button(onClick = {
                    vm.delete {
                        navController.popBackStack()
                    }
                }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.action_remove))
                }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

// ── Sub-composables ────────────────────────────────────────────────────────────

@Composable
private fun GameSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.3.sp,
    )
}

@Composable
private fun ExpandableSection(
    title: String,
    text: String,
    color: Color,
    footer: @Composable () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    GameSectionTitle(title)
    Spacer(Modifier.height(10.dp))
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
        maxLines = if (expanded) Int.MAX_VALUE else 4,
        overflow = TextOverflow.Ellipsis,
        lineHeight = 22.sp,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        stringResource(if (expanded) R.string.action_see_less else R.string.action_see_more),
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clickable { expanded = !expanded },
    )
    footer()
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun ScreenshotViewer(
    urls: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialIndex) { urls.size }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                AsyncImage(
                    model = urls[page].replace("t_screenshot_big", "t_1080p"),
                    contentDescription = stringResource(R.string.game_detail_screenshot_position, page + 1, urls.size),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            IconButton(onDismiss, Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.action_close), tint = Color.White)
            }
            Text(
                "${pager.currentPage + 1}/${urls.size}",
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp),
            )
        }
    }
}

@Composable
private fun GameInfoTile(
    label: String,
    value: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                modifier = Modifier.width(110.dp),
            )
            Text(
                value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PlatformTag(
    label: String,
    highlighted: Boolean,
    color: Color,
) {
    Box(
        Modifier
            .background(
                if (highlighted) {
                    color.copy(alpha = 0.18f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                },
            ).then(
                if (highlighted) Modifier.padding(0.dp) else Modifier,
            ),
    ) {
        Surface(
            color = Color.Transparent,
            border =
                BorderStroke(
                    width = if (highlighted) 1.5.dp else 1.dp,
                    color = if (highlighted) color.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                ),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium,
                color = if (highlighted) color else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun PlaythroughTile(
    playthrough: GamePlaythrough,
    color: Color,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    val percent = playthrough.progressPercent ?: 0

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    playthrough.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    IconButton(onClick = { showMenu = true }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.MoreHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_edit)) },
                            leadingIcon = { Icon(Icons.Default.Edit, null) },
                            onClick = {
                                showMenu = false
                                onClick()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.game_detail_delete_playthrough),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = {
                                showMenu = false
                                onDelete()
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            PlaythroughProgressBar(percent, color)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.CalendarMonth,
                        null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    val range =
                        listOfNotNull(
                            playthrough.startDate?.let { formatDate(it.time) },
                            playthrough.endDate?.let { formatDate(it.time) },
                        ).joinToString(" → ")
                    Text(
                        range.ifEmpty { stringResource(R.string.game_detail_playthrough_not_started) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    )
                }
                playthrough.hoursPlayed?.let {
                    Text("${it}h", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = color)
                }
            }
            if (!playthrough.notes.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    playthrough.notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
private fun PlaythroughProgressBar(
    percent: Int,
    color: Color,
) {
    val clamped = percent.coerceIn(0, 100)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(26.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(color.copy(alpha = 0.2f)),
    ) {
        val fillWidth = maxWidth * (clamped / 100f)
        Box(
            Modifier
                .width(fillWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(13.dp))
                .background(color),
        )
        Text(
            "$clamped%",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color =
                when {
                    fillWidth <= 36.dp -> MaterialTheme.colorScheme.onSurface
                    color.luminance() > 0.4f -> Color.Black
                    else -> Color.White
                },
            modifier =
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = if (fillWidth > 36.dp) 10.dp else fillWidth + 8.dp),
        )
    }
}

@Composable
private fun AddPlaythroughDialog(
    initial: GamePlaythrough?,
    color: Color,
    onDismiss: () -> Unit,
    onSave: (GamePlaythrough) -> Unit,
) {
    val fmt = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()) }
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var startStr by remember { mutableStateOf(initial?.startDate?.let { fmt.format(it) } ?: "") }
    var endStr by remember { mutableStateOf(initial?.endDate?.let { fmt.format(it) } ?: "") }
    var hoursStr by remember { mutableStateOf(initial?.hoursPlayed?.toString() ?: "") }
    var notes by remember { mutableStateOf(initial?.notes ?: "") }
    var progress by remember { mutableStateOf((initial?.progressPercent ?: 0).toFloat()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.game_detail_playthrough_new_title else R.string.game_detail_playthrough_edit_title,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    placeholder = { Text(stringResource(R.string.game_detail_playthrough_title_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column {
                    Text(
                        stringResource(R.string.game_detail_playthrough_progress, progress.toInt()),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Slider(
                        value = progress,
                        onValueChange = { progress = it },
                        valueRange = 0f..100f,
                        steps = 19,
                        colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startStr,
                        onValueChange = { startStr = it },
                        label = { Text(stringResource(R.string.game_detail_playthrough_start_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = endStr,
                        onValueChange = { endStr = it },
                        label = { Text(stringResource(R.string.game_detail_playthrough_end_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = hoursStr,
                    onValueChange = { hoursStr = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.game_detail_playthrough_hours_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    placeholder = { Text(stringResource(R.string.label_notes_optional)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = {
                    onSave(
                        GamePlaythrough(
                            id = initial?.id ?: 0,
                            title = title.trim(),
                            startDate = runCatching { startStr.takeIf { it.isNotBlank() }?.let { fmt.parse(it) } }.getOrNull(),
                            endDate = runCatching { endStr.takeIf { it.isNotBlank() }?.let { fmt.parse(it) } }.getOrNull(),
                            hoursPlayed = hoursStr.toIntOrNull(),
                            notes = notes.trim().ifBlank { null },
                            progressPercent = progress.toInt(),
                        ),
                    )
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun GameRelatedTile(
    title: String,
    coverUrl: String?,
) {
    Column(Modifier.width(90.dp)) {
        CoverImage(
            url = coverUrl,
            modifier = Modifier.width(90.dp).height(130.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.height(5.dp))
        Text(
            title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PriceDealTile(
    deal: ItadDeal,
    color: Color,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable {
                    if (deal.url.isNotBlank()) {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(deal.url)),
                            )
                        }
                    }
                },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(deal.store, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (deal.discount > 0) {
                Surface(color = color.copy(alpha = 0.15f), shape = RoundedCornerShape(6.dp)) {
                    Text(
                        "-${deal.discount}%",
                        color = color,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
            }
            Text("R$ %.2f".format(deal.price), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@Composable
private fun TimeToBeatCard(
    time: IgdbTimeToBeat,
    color: Color,
) {
    fun fmtHrs(s: Int?): String {
        if (s == null || s <= 0) return "—"
        return "%.1f h".format(s / 3600.0).replace(".", ",")
    }
    val storyColor = color
    val extraColor = color.copy(alpha = 0.65f)
    val completeColor = color.copy(alpha = 0.35f)

    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp)),
        ) {
            Box(Modifier.weight(1f).fillMaxHeight().background(storyColor))
            Box(Modifier.weight(1f).fillMaxHeight().background(extraColor))
            Box(Modifier.weight(1f).fillMaxHeight().background(completeColor))
        }
        Spacer(Modifier.height(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TimeToBeatRow(storyColor, "Story", fmtHrs(time.hastily))
            TimeToBeatRow(extraColor, "Extra", fmtHrs(time.normally))
            TimeToBeatRow(completeColor, "Complete", fmtHrs(time.completely))
        }
    }
}

@Composable
private fun TimeToBeatRow(
    dotColor: Color,
    label: String,
    value: String,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(dotColor))
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun AchievementsCard(
    item: MediaItem,
    unlocked: Int?,
    total: Int?,
    isPS: Boolean,
    color: Color,
) {
    val pct = if (unlocked != null && total != null && total > 0) unlocked.toFloat() / total else null

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.1f)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            if (pct != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        stringResource(if (isPS) R.string.game_detail_trophies_unlocked else R.string.game_detail_achievements_unlocked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    )
                    Text("$unlocked / $total", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = color)
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { pct },
                    modifier = Modifier.fillMaxWidth(),
                    color = color,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.game_detail_percent_completed, (pct * 100).toInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                )
                if (item.hasTrophies) Spacer(Modifier.height(16.dp))
            }
            if (item.hasTrophies) {
                Row {
                    if (item.platinumTrophy == true) {
                        TrophyBadge("✓", stringResource(R.string.game_detail_trophy_platinum), Color(0xFF90A4AE))
                    }
                    if (item.goldTrophies != null) {
                        TrophyBadge("${item.goldTrophies}", stringResource(R.string.game_detail_trophy_gold), Color(0xFFFFD700))
                    }
                    if (item.silverTrophies != null) {
                        TrophyBadge("${item.silverTrophies}", stringResource(R.string.game_detail_trophy_silver), Color(0xFFB0BEC5))
                    }
                    if (item.bronzeTrophies != null) TrophyBadge("${item.bronzeTrophies}", "Bronze", Color(0xFFCD7F32))
                }
            }
            if (pct == null && !item.hasTrophies) {
                Row {
                    Icon(
                        if (isPS) Icons.Default.EmojiEvents else Icons.Default.MilitaryTech,
                        null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(if (isPS) R.string.game_detail_no_trophies else R.string.game_detail_no_achievements),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                    )
                }
            }
        }
    }
}

@Composable
private fun AchievementRow(
    name: String,
    description: String?,
    iconUrl: String?,
    achieved: Boolean,
    color: Color,
) {
    Row(
        Modifier.fillMaxWidth().alpha(if (achieved) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center,
        ) {
            if (iconUrl != null) {
                AsyncImage(model = iconUrl, contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(
                    Icons.Default.EmojiEvents,
                    null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (!description.isNullOrBlank()) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (achieved) {
            Icon(Icons.Default.CheckCircle, null, tint = color, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun TrophyBadge(
    value: String,
    label: String,
    color: Color,
) {
    Column(Modifier.padding(end = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = color)
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
    }
}

@Composable
private fun GameStatusMenuItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    color: Color,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)) },
        trailingIcon = { if (selected) Icon(Icons.Default.Check, null, tint = color, modifier = Modifier.size(16.dp)) },
        onClick = onClick,
    )
}

private fun consoleDisplayName(console: GameConsole?): String? =
    when (console) {
        GameConsole.STEAM, GameConsole.PC -> "PC"
        GameConsole.PS1 -> "PS1"
        GameConsole.PS2 -> "PS2"
        GameConsole.PS3 -> "PS3"
        GameConsole.PS4 -> "PS4"
        GameConsole.PS5 -> "PS5"
        GameConsole.PSP -> "PSP"
        GameConsole.PS_VITA -> "PS Vita"
        GameConsole.XBOX -> "Xbox"
        GameConsole.X360 -> "Xbox 360"
        GameConsole.X_ONE -> "Xbox One"
        GameConsole.XSX -> "Series X/S"
        GameConsole.NS -> "Switch"
        GameConsole.NS2 -> "Switch 2"
        GameConsole.WII -> "Wii"
        GameConsole.WII_U -> "Wii U"
        GameConsole.NES -> "NES"
        GameConsole.SNES -> "SNES"
        GameConsole.N64 -> "N64"
        GameConsole.GCN -> "GameCube"
        GameConsole.GBA -> "GBA"
        GameConsole.DS -> "DS"
        GameConsole.N3DS -> "3DS"
        else -> null
    }
