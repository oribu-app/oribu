package app.oribu.service.importer

import android.content.Context
import android.net.Uri
import app.oribu.data.db.DB
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import app.oribu.service.ApiServices
import app.oribu.service.SteamGame
import app.oribu.service.sync.SyncService
import app.oribu.worker.CacheUpdateWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Brings lists from other services into the library, in two steps: a preview that writes nothing,
 * and [apply]. Importing the same file twice changes nothing the second time.
 */
object ImportService {
    suspend fun previewFile(
        context: Context,
        uri: Uri,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ImportPlan =
        withContext(Dispatchers.IO) {
            val text =
                context.contentResolver.openInputStream(uri)?.use { ImportFile.readText(it) }
                    ?: throw ImportException(ImportErrorReason.EMPTY)
            preview(ImportParser.parse(text), onProgress)
        }

    /** Steam answers a private profile with an empty library. */
    suspend fun previewSteam(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): ImportPlan =
        withContext(Dispatchers.IO) {
            val rows = ApiServices.steam.getLibrary().map { ImportParser.Row.Read(steamEntry(it)) }
            preview(ImportParser.finish(ImportSource.STEAM, rows), onProgress)
        }

    internal fun steamEntry(game: SteamGame) =
        ImportEntry(
            idType = ImportIdType.STEAM,
            id = game.appId.takeIf { it > 0 }?.toString(),
            type = MediaType.GAME,
            title = game.name,
            // Steam doesn't know what was finished, so anything not played lately waits in the queue.
            status = if (game.recentMinutes > 0) MediaStatus.PLAYING else MediaStatus.QUEUED,
            playedMinutes = game.playedMinutes.takeIf { it > 0 },
        )

    private suspend fun preview(
        parsed: ParsedImport,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ImportPlan = ImportPlanner.plan(parsed, ImportResolver.resolve(parsed.entries, onProgress), DB.repo.getAll())

    /** Details and covers come afterwards, in the background, so that closing the app loses nothing. */
    suspend fun apply(
        context: Context,
        plan: ImportPlan,
    ): ImportResult =
        withContext(Dispatchers.IO) {
            val backupTaken = SyncService.backupBeforeWriting(context)
            // The library may have changed since the preview.
            val library = DB.repo.getAll()
            val additions = plan.additions.filter { new -> library.none { ImportPlanner.isSameWork(it, new) } }
            DB.repo.saveAll(additions)
            val updated = plan.updates.count { update -> DB.repo.modify(update.itemId) { ImportPlanner.merge(it, update.entry) } != null }
            if (additions.isNotEmpty()) CacheUpdateWorker.runNow(context)
            ImportResult(added = additions.size, updated = updated, backupTaken = backupTaken)
        }
}
