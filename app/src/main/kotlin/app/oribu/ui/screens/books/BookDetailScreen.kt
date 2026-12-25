package app.oribu.ui.screens.books

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.oribu.R
import app.oribu.data.db.DB
import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.label
import app.oribu.service.MediaCacheService
import app.oribu.ui.components.AnotacoesSection
import app.oribu.ui.components.HalfStarRatingDisplay
import app.oribu.ui.components.HalfStarRatingPicker
import app.oribu.ui.components.bookRatingPhrase
import app.oribu.ui.locale.formatDate
import app.oribu.ui.navigation.Routes
import app.oribu.ui.navigation.navigateToAnotacoes
import app.oribu.ui.navigation.rememberAnotacoesResult
import app.oribu.ui.theme.ColorLivro
import app.oribu.ui.theme.CoverThemedSurface
import app.oribu.util.htmlToPlainText
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun commentEntries(notes: String?): List<String> = notes?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

class BookDetailViewModel : ViewModel() {
    var mediaItem by mutableStateOf<MediaItem?>(null)
    var cache by mutableStateOf<Map<String, Any?>?>(null)
    var loadingCache by mutableStateOf(true)
    private var initialized = false

    fun init(initial: MediaItem) {
        if (initialized) return
        initialized = true
        mediaItem = initial
        viewModelScope.launch {
            cache = MediaCacheService.load(initial)
            loadingCache = false
        }
        MediaCacheService.doubleCheck(initial) {
            // The refresh may have changed the item: the next edit must start from it.
            initial.id?.let { DB.repo.getById(it) }?.let { mediaItem = it }
            val updated = MediaCacheService.load(initial)
            if (updated != null) cache = updated
        }
    }

    // Mudar para Lido sempre fixa o progresso no total (leitura concluída) e, se a
    // transição vier de uma releitura, grava data_releitura em vez de mexer na data
    // de conclusão original — mesma regra da versão Flutter de referência.
    private fun markRead(
        current: MediaItem,
        totalPages: Int?,
    ): MediaItem =
        if (current.status == MediaStatus.REREADING) {
            current.copy(
                status = MediaStatus.READ,
                currentProgress = totalPages ?: current.currentProgress,
                rereadingDate = Date(),
            )
        } else {
            current.copy(
                status = MediaStatus.READ,
                currentProgress = totalPages ?: current.currentProgress,
                completionDate = current.completionDate ?: Date(),
            )
        }

    fun setStatus(
        newStatus: MediaStatus,
        totalPages: Int?,
    ) {
        val current = mediaItem ?: return
        val updated =
            when (newStatus) {
                MediaStatus.READ -> markRead(current, totalPages)
                MediaStatus.READING, MediaStatus.QUEUED -> current.copy(status = newStatus, completionDate = null)
                else -> current.copy(status = newStatus)
            }
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun setProgress(
        page: Int,
        comment: String?,
        totalPages: Int?,
    ) {
        val current = mediaItem ?: return
        val clampedPage = totalPages?.let { page.coerceIn(0, it) } ?: page.coerceAtLeast(0)
        val newNotes =
            if (!comment.isNullOrBlank()) {
                val now = Date()
                val prefix = SimpleDateFormat("dd/MM", Locale.getDefault()).format(now)
                val entry = "$prefix (p.$clampedPage): $comment"
                if (!current.notes.isNullOrBlank()) "${current.notes}\n$entry" else entry
            } else {
                current.notes
            }

        val withProgress = current.copy(currentProgress = clampedPage, notes = newNotes)
        val updated = if (totalPages != null && clampedPage >= totalPages) markRead(withProgress, totalPages) else withProgress
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun saveNotes(newNotes: String?) {
        val current = mediaItem ?: return
        val updated = current.copy(notes = newNotes?.takeIf { it.isNotBlank() })
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun setStartDate(date: Date) {
        val current = mediaItem ?: return
        val updated = current.copy(readingStartDate = date)
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun setCompletionDate(date: Date) {
        val current = mediaItem ?: return
        val updated = current.copy(completionDate = date)
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun toggleFavorite() {
        val current = mediaItem ?: return
        val updated = current.copy(favorite = !current.favorite)
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun setPersonalNotes(text: String) {
        val current = mediaItem ?: return
        val updated = current.copy(personalNotes = text.ifBlank { null })
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun saveRating(rating: Double?) {
        val current = mediaItem ?: return
        val updated = current.copy(rating = rating)
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun saveReview(reviewText: String?) {
        val current = mediaItem ?: return
        val updated = current.copy(bookReviewText = reviewText?.takeIf { it.isNotBlank() })
        mediaItem = updated
        viewModelScope.launch { DB.repo.update(updated) }
    }

    fun deleteQuote(id: Int) {
        viewModelScope.launch { DB.repo.deleteBookQuote(id) }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    navController: NavController,
    initialItem: MediaItem,
    vm: BookDetailViewModel = viewModel(),
) {
    LaunchedEffect(Unit) { vm.init(initialItem) }

    val anotacoesResult = rememberAnotacoesResult(navController)
    LaunchedEffect(anotacoesResult) { anotacoesResult?.let { vm.setPersonalNotes(it) } }

    val mediaItem = vm.mediaItem ?: initialItem
    val cache = vm.cache
    val quotes by remember(mediaItem.id) {
        mediaItem.id?.let { DB.repo.watchBookQuotes(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    var showDelete by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var editingRating by remember { mutableStateOf(false) }
    var pendingRating by remember { mutableStateOf(0.0) }
    var editingReview by remember { mutableStateOf(false) }
    var pendingReviewText by remember { mutableStateOf("") }
    var showStatusMenu by remember { mutableStateOf(false) }
    var synopsisExpanded by remember { mutableStateOf(false) }
    var showPageDialog by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var pageInput by remember { mutableStateOf("") }
    var commentInput by remember { mutableStateOf("") }
    var showStartDatePicker by remember { mutableStateOf(false) }
    var showEndDatePicker by remember { mutableStateOf(false) }

    // Book cache — prefer extracted fields, fall back to volumeInfo for legacy entries
    val volumeInfo = cache?.get("volumeInfo") as? Map<*, *>
    val releaseDateMs =
        (cache?.get("releaseDate") as? Double)?.toLong()
            ?: (volumeInfo?.get("publishedDate") as? String)?.let {
                runCatching {
                    java.text
                        .SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                        .parse(it)
                        ?.time
                }.getOrNull()
                    ?: runCatching {
                        java.text
                            .SimpleDateFormat("yyyy", java.util.Locale.US)
                            .parse(it)
                            ?.time
                    }.getOrNull()
            }
    val synopsis =
        (
            (cache?.get("synopsis") as? String)
                ?: volumeInfo?.get("description") as? String
        )?.let(::htmlToPlainText)?.takeIf { it.isNotBlank() }
    val authors =
        (cache?.get("author") as? String)?.let { listOf(it) }
            ?: (volumeInfo?.get("authors") as? List<*>)?.filterIsInstance<String>()
    val publisher =
        cache?.get("publisher") as? String
            ?: volumeInfo?.get("publisher") as? String
    val pages =
        (cache?.get("pages") as? Double)?.toInt()
            ?: (volumeInfo?.get("pageCount") as? Double)?.toInt()
            ?: mediaItem.totalProgress
    val genre = cache?.get("genre") as? String ?: mediaItem.genre
    val coverFromCache =
        cache?.get("coverUrl") as? String
            ?: (volumeInfo?.get("imageLinks") as? Map<*, *>)?.let {
                (it["thumbnail"] as? String ?: it["smallThumbnail"] as? String)
                    ?.replace("http://", "https://")
                    ?.replace("zoom=1", "zoom=3")
            }
    val coverUrl = coverFromCache ?: mediaItem.coverUrl

    val commentLines = commentEntries(mediaItem.notes)

    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val coverWidth = (screenWidth * 0.58f).coerceIn(160.dp, 230.dp)
    val coverHeight = coverWidth / 0.667f

    CoverThemedSurface(coverUrl) {
        Scaffold { _ ->
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    // ── Header: blurred bg + centered cover + title ───────────────────
                    item {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(coverHeight + 160.dp),
                        ) {
                            AsyncImage(
                                model = coverUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .blur(28.dp),
                            )
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
                            Column(
                                Modifier
                                    .align(Alignment.Center)
                                    .padding(horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier
                                        .shadow(30.dp, RoundedCornerShape(8.dp))
                                        .clip(RoundedCornerShape(8.dp)),
                                ) {
                                    AsyncImage(
                                        model = coverUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.width(coverWidth).height(coverHeight),
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    mediaItem.title,
                                    color = Color.White,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    lineHeight = 25.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!authors.isNullOrEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        authors.joinToString(", "),
                                        color = Color.White.copy(alpha = 0.7f),
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // ── Status button + "..." button (centered) ───────────────────────
                    item {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 20.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box {
                                Button(
                                    onClick = { showStatusMenu = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = ColorLivro),
                                    shape = RoundedCornerShape(4.dp),
                                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.24f)),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    Icon(Icons.Default.UnfoldMore, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(mediaItem.status.label, fontSize = 13.sp)
                                }
                                DropdownMenu(expanded = showStatusMenu, onDismissRequest = { showStatusMenu = false }) {
                                    MediaStatus.forBook().forEach { s ->
                                        val selected = s == mediaItem.status
                                        DropdownMenuItem(
                                            text = { Text(s.label) },
                                            trailingIcon = {
                                                if (selected) {
                                                    Icon(
                                                        Icons.Default.Check,
                                                        null,
                                                        tint = ColorLivro,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            },
                                            onClick = {
                                                vm.setStatus(s, pages)
                                                showStatusMenu = false
                                            },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(12.dp))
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
                                            stringResource(R.string.manga_detail_edit_progress),
                                        )
                                    }, leadingIcon = { Icon(Icons.Default.Bookmark, null) }, onClick = {
                                        pageInput =
                                            (mediaItem.currentProgress ?: 0).toString()
                                        ; commentInput = ""
                                        showPageDialog = true
                                        showMoreMenu = false
                                    })
                                    DropdownMenuItem(text = {
                                        Text(
                                            stringResource(R.string.manga_detail_edit_start_date),
                                        )
                                    }, leadingIcon = { Icon(Icons.Default.CalendarMonth, null) }, onClick = {
                                        showStartDatePicker =
                                            true
                                        ; showMoreMenu = false
                                    })
                                    DropdownMenuItem(text = {
                                        Text(
                                            stringResource(R.string.book_detail_edit_end_date),
                                        )
                                    }, leadingIcon = { Icon(Icons.Default.EventAvailable, null) }, onClick = {
                                        showEndDatePicker =
                                            true
                                        ; showMoreMenu = false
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
                                        Text(stringResource(R.string.book_detail_remove_book), color = MaterialTheme.colorScheme.error)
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

                    // Synopsis
                    if (synopsis != null) {
                        item {
                            Column(Modifier.padding(16.dp)) {
                                Text(
                                    stringResource(R.string.label_synopsis),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    synopsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = if (synopsisExpanded) Int.MAX_VALUE else 4,
                                )
                                TextButton(onClick = { synopsisExpanded = !synopsisExpanded }) {
                                    Text(stringResource(if (synopsisExpanded) R.string.action_see_less else R.string.action_see_more))
                                }
                            }
                        }
                    }

                    // Informações
                    item {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Text(
                                stringResource(R.string.label_information),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(10.dp))
                            Card(shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (!authors.isNullOrEmpty()) {
                                        BookInfoRow(
                                            stringResource(R.string.book_detail_author),
                                            authors.joinToString(", "),
                                        )
                                    }
                                    if (publisher != null) BookInfoRow(stringResource(R.string.label_publisher), publisher)
                                    if (genre != null) BookInfoRow(stringResource(R.string.label_genre), genre)
                                    if (pages != null) BookInfoRow(stringResource(R.string.book_detail_pages), "$pages")
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }

                    // Progresso
                    item {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.book_detail_reading_history),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                IconButton(
                                    onClick = {
                                        pageInput = (mediaItem.currentProgress ?: 0).toString()
                                        commentInput = ""
                                        showPageDialog = true
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.action_edit),
                                        tint = ColorLivro,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Card(shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val displayedPage =
                                        (mediaItem.currentProgress ?: 0).let { p ->
                                            if (pages != null) p.coerceIn(0, pages) else p
                                        }
                                    if (pages != null && pages > 0) {
                                        LinearProgressIndicator(
                                            progress = { (displayedPage.toFloat() / pages.toFloat()).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                            color = ColorLivro,
                                            trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                                            strokeCap = StrokeCap.Butt,
                                        )
                                    }
                                    val pctSuffix =
                                        if (pages != null && pages > 0) {
                                            val pct = (displayedPage.toFloat() / pages.toFloat() * 100).toInt().coerceIn(0, 100)
                                            " ($pct%)"
                                        } else {
                                            ""
                                        }
                                    val pageLabel =
                                        if (pages != null) {
                                            stringResource(R.string.book_detail_page_of_total, displayedPage, pages)
                                        } else {
                                            stringResource(R.string.book_detail_page_current, displayedPage)
                                        }
                                    Text(
                                        pageLabel + pctSuffix,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                    )
                                    if (commentLines.isNotEmpty()) {
                                        Spacer(Modifier.height(4.dp))
                                        commentLines.take(2).forEach { line ->
                                            Text(
                                                line,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                                fontStyle = FontStyle.Italic,
                                            )
                                        }
                                        if (commentLines.size > 2) {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                stringResource(R.string.book_detail_view_full_history),
                                                color = ColorLivro,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.clickable { showHistorySheet = true },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }

                    // ── Nota ─────────────────────────────────────────────────────────
                    item {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.manga_detail_rating),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (!editingRating) {
                                    IconButton(
                                        onClick = {
                                            pendingRating = mediaItem.rating ?: 0.0
                                            editingRating = true
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Edit,
                                            contentDescription = stringResource(R.string.action_edit),
                                            tint = ColorLivro,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Card(shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (editingRating) {
                                        HalfStarRatingPicker(rating = pendingRating, onRatingChange = { pendingRating = it })
                                        if (pendingRating > 0) {
                                            Text(
                                                bookRatingPhrase(pendingRating) ?: "",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = ColorLivro,
                                            )
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            OutlinedButton(
                                                onClick = { editingRating = false },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(12.dp),
                                            ) { Text(stringResource(R.string.action_cancel)) }
                                            Button(
                                                onClick = {
                                                    vm.saveRating(if (pendingRating > 0) pendingRating else null)
                                                    editingRating = false
                                                },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(12.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = ColorLivro),
                                            ) { Text(stringResource(R.string.action_save)) }
                                        }
                                    } else if (mediaItem.rating != null) {
                                        HalfStarRatingDisplay(rating = mediaItem.rating)
                                        Text(
                                            bookRatingPhrase(mediaItem.rating) ?: "",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                        )
                                    } else {
                                        Text(
                                            stringResource(R.string.manga_detail_no_rating),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }

                    // ── Resenha ──────────────────────────────────────────────────────
                    item {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.manga_detail_review),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (!editingReview) {
                                    IconButton(
                                        onClick = {
                                            pendingReviewText = mediaItem.bookReviewText ?: ""
                                            editingReview = true
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Edit,
                                            contentDescription = stringResource(R.string.action_edit),
                                            tint = ColorLivro,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Card(shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (editingReview) {
                                        OutlinedTextField(
                                            value = pendingReviewText,
                                            onValueChange = { pendingReviewText = it },
                                            placeholder = {
                                                Text(
                                                    stringResource(R.string.manga_detail_review_text_placeholder),
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            },
                                            minLines = 3,
                                            maxLines = 6,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            OutlinedButton(
                                                onClick = { editingReview = false },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(12.dp),
                                            ) { Text(stringResource(R.string.action_cancel)) }
                                            Button(
                                                onClick = {
                                                    vm.saveReview(pendingReviewText)
                                                    editingReview = false
                                                },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(12.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = ColorLivro),
                                            ) { Text(stringResource(R.string.action_save)) }
                                        }
                                    } else if (!mediaItem.bookReviewText.isNullOrBlank()) {
                                        Text(
                                            mediaItem.bookReviewText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                            fontStyle = FontStyle.Italic,
                                        )
                                    } else {
                                        Text(
                                            stringResource(R.string.manga_detail_no_review),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }

                    // Datas
                    item {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Text(
                                stringResource(R.string.label_dates),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(10.dp))
                            Card(shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (mediaItem.readingStartDate != null) {
                                        BookInfoRow(
                                            stringResource(R.string.book_detail_start),
                                            formatDate(mediaItem.readingStartDate.time),
                                        )
                                    }
                                    if (mediaItem.completionDate != null) {
                                        BookInfoRow(
                                            stringResource(R.string.book_detail_completed),
                                            formatDate(mediaItem.completionDate.time),
                                        )
                                    }
                                    if (mediaItem.rereadingDate != null) {
                                        BookInfoRow(
                                            stringResource(R.string.book_detail_reread),
                                            formatDate(mediaItem.rereadingDate.time),
                                        )
                                    }
                                    BookInfoRow(stringResource(R.string.label_added), formatDate(mediaItem.addedDate.time))
                                    if (releaseDateMs != null) {
                                        BookInfoRow(
                                            stringResource(R.string.book_detail_edition_publication),
                                            formatDate(releaseDateMs),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }

                    // ── Citações ─────────────────────────────────────────────────────
                    item {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.book_detail_quotes),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                IconButton(
                                    onClick = {
                                        navController.currentBackStackEntry?.savedStateHandle?.set("quoteBook", mediaItem)
                                        navController.navigate(Routes.BOOKS_ADD_QUOTE)
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Add,
                                        contentDescription = stringResource(R.string.book_detail_add_quote),
                                        tint = ColorLivro,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            if (quotes.isEmpty()) {
                                Card(shape = RoundedCornerShape(12.dp)) {
                                    Text(
                                        stringResource(R.string.book_detail_no_quotes),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                        modifier = Modifier.padding(16.dp),
                                    )
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    quotes.forEach { quote ->
                                        Card(shape = RoundedCornerShape(12.dp)) {
                                            Row(
                                                Modifier.padding(16.dp),
                                                verticalAlignment = Alignment.Top,
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        "“${quote.quote}”",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontStyle = FontStyle.Italic,
                                                    )
                                                    if (!quote.comment.isNullOrBlank()) {
                                                        Spacer(Modifier.height(6.dp))
                                                        Text(
                                                            quote.comment,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                                        )
                                                    }
                                                }
                                                IconButton(onClick = { vm.deleteQuote(quote.id) }, modifier = Modifier.size(24.dp)) {
                                                    Icon(
                                                        Icons.Default.Close,
                                                        contentDescription = stringResource(R.string.action_remove),
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }

                    item {
                        AnotacoesSection(mediaItem.personalNotes) { navController.navigateToAnotacoes(mediaItem) }
                    }

                    item { Spacer(Modifier.height(80.dp)) }
                }
                // ── Floating nav: back ────────────────────────────────────────────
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
            } // end Box
        }
    }

    if (showPageDialog) {
        val pageNum = pageInput.toIntOrNull()
        val error =
            when {
                pageInput.isBlank() -> null
                pageNum == null -> stringResource(R.string.manga_detail_error_invalid_number)
                pageNum < 0 -> stringResource(R.string.manga_detail_error_negative)
                pages != null && pageNum > pages -> stringResource(R.string.book_detail_error_max_pages, pages)
                else -> null
            }
        val canSave = error == null && pageInput.isNotBlank()
        AlertDialog(
            onDismissRequest = { showPageDialog = false },
            title = { Text(stringResource(R.string.book_detail_current_page_title)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = pageInput,
                        onValueChange = { pageInput = it },
                        label = { Text(stringResource(R.string.book_detail_page_field_label)) },
                        isError = error != null,
                        supportingText = error?.let { { Text(it) } },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = commentInput,
                        onValueChange = { commentInput = it },
                        placeholder = {
                            Text(stringResource(R.string.add_quote_comment_placeholder), style = MaterialTheme.typography.bodySmall)
                        },
                        minLines = 2,
                        maxLines = 4,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        pageNum?.let { vm.setProgress(it, commentInput, pages) }
                        showPageDialog = false
                    },
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showPageDialog = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    if (showHistorySheet) {
        BookHistorySheet(
            entries = commentLines,
            onSave = { newEntries -> vm.saveNotes(newEntries.takeIf { it.isNotEmpty() }?.joinToString("\n")) },
            onDismiss = { showHistorySheet = false },
        )
    }

    if (showStartDatePicker) {
        BookDatePickerDialog(
            initial = mediaItem.readingStartDate?.time,
            onConfirm = {
                vm.setStartDate(java.util.Date(it))
                showStartDatePicker = false
            },
            onDismiss = { showStartDatePicker = false },
        )
    }

    if (showEndDatePicker) {
        BookDatePickerDialog(
            initial = mediaItem.completionDate?.time,
            onConfirm = {
                vm.setCompletionDate(java.util.Date(it))
                showEndDatePicker = false
            },
            onDismiss = { showEndDatePicker = false },
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.book_detail_remove_book)) },
            text = { Text(stringResource(R.string.book_detail_remove_confirm, mediaItem.title)) },
            confirmButton = {
                Button(
                    onClick = { vm.delete { navController.popBackStack() } },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.action_remove)) }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookHistorySheet(
    entries: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var list by remember { mutableStateOf(entries) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var editingText by remember { mutableStateOf("") }
    var deletingIndex by remember { mutableStateOf<Int?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Text(
                stringResource(R.string.book_detail_reading_history),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(12.dp))
            if (list.isEmpty()) {
                Text(
                    stringResource(R.string.book_detail_no_notes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                )
            } else {
                list.forEachIndexed { index, entry ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            entry,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                            fontStyle = FontStyle.Italic,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                editingIndex = index
                                editingText = entry
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Edit, null, modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { deletingIndex = index },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp), tint = Color.Red.copy(alpha = 0.7f))
                        }
                    }
                    if (index != list.lastIndex) HorizontalDivider()
                }
            }
        }
    }

    editingIndex?.let { index ->
        AlertDialog(
            onDismissRequest = { editingIndex = null },
            title = { Text(stringResource(R.string.book_detail_edit_note_title)) },
            text = {
                OutlinedTextField(
                    value = editingText,
                    onValueChange = { editingText = it },
                    minLines = 2,
                    maxLines = 4,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (editingText.isNotBlank()) {
                        list = list.toMutableList().also { it[index] = editingText }
                        onSave(list)
                    }
                    editingIndex = null
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { editingIndex = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    deletingIndex?.let { index ->
        AlertDialog(
            onDismissRequest = { deletingIndex = null },
            title = { Text(stringResource(R.string.book_detail_remove_note_title)) },
            text = { Text(stringResource(R.string.book_detail_remove_note_confirm)) },
            confirmButton = {
                Button(
                    onClick = {
                        list = list.toMutableList().also { it.removeAt(index) }
                        onSave(list)
                        deletingIndex = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.action_remove)) }
            },
            dismissButton = { TextButton(onClick = { deletingIndex = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookDatePickerDialog(
    initial: Long?,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { state.selectedDateMillis?.let { onConfirm(it) } ?: onDismiss() }) {
                Text(stringResource(R.string.action_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        DatePicker(state = state)
    }
}

@Composable
private fun BookInfoRow(
    label: String,
    value: String,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}
