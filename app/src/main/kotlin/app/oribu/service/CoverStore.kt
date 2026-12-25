package app.oribu.service

import android.content.Context
import android.graphics.BitmapFactory
import app.oribu.data.db.DB
import app.oribu.model.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Keeps the library's covers on the device: the system may clear the image cache at any time. */
object CoverStore {
    private const val MAX_BYTES = 5L * 1024 * 1024

    // A refresh of the whole library would otherwise start dozens of downloads at once.
    private val scope = CoroutineScope(Dispatchers.IO.limitedParallelism(2))

    // Covers can be downloaded again, so they stay out of the device's backup.
    private lateinit var dir: File

    fun init(context: Context) {
        dir = File(context.noBackupFilesDir, "covers")
    }

    fun saved(url: String): File? = File(dir, fileName(url)).takeIf { it.isFile }

    /** Doesn't make the caller wait: it may be a screen about to show the item. [sync] picks up what this misses. */
    fun saveCoversOf(item: MediaItem) {
        scope.launch {
            runCatching { coverUrls(item).forEach { url -> runCatching { save(url) } } }
        }
    }

    /** Downloads what's missing and deletes the covers nothing uses anymore. */
    suspend fun sync() =
        withContext(Dispatchers.IO) {
            val urls = buildSet { DB.repo.getAll().forEach { addAll(coverUrls(it)) } }
            urls.forEach { url ->
                ensureActive()
                runCatching { save(url) }
            }
            unused(dir.listFiles().orEmpty().toList(), urls, System.currentTimeMillis()).forEach { it.delete() }
        }

    /** The lists show the item's cover, and the detail screens the one from the last refresh. */
    private suspend fun coverUrls(item: MediaItem): Set<String> {
        val details = item.id?.let { DB.cache.load(it) }
        return listOf(item.coverUrl, details?.get("coverUrl"), details?.get("posterUrl")).filterIsInstance<String>().toSet()
    }

    private fun save(url: String) {
        if (saved(url) != null) return
        val bytes = download(url) ?: return
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return
        dir.mkdirs()
        val temp = File.createTempFile("cover", null, dir)
        try {
            temp.writeBytes(bytes)
            temp.renameTo(File(dir, fileName(url)))
        } finally {
            temp.delete()
        }
    }

    private fun download(url: String): ByteArray? =
        ApiHttp.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val source = response.body?.source()
            if (!response.isSuccessful || source == null || source.request(MAX_BYTES + 1)) null else source.readByteArray()
        }

    /** A recent file may belong to an item added after [urls] was read. */
    internal fun unused(
        files: List<File>,
        urls: Set<String>,
        nowMs: Long,
    ): List<File> {
        val used = urls.map { fileName(it) }.toSet()
        return files.filter { it.name !in used && nowMs - it.lastModified() > TimeUnit.DAYS.toMillis(1) }
    }

    internal fun fileName(url: String): String =
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
}
