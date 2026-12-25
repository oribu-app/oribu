package app.oribu.service.sync

import android.content.Context
import app.oribu.data.backup.BackupErrorReason
import app.oribu.data.backup.BackupException
import app.oribu.data.backup.BackupKind
import app.oribu.data.backup.BackupService
import app.oribu.data.db.DB
import app.oribu.service.MediaCacheService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SyncResult(
    val itemsSynced: Int,
    /** False when no backup folder is set — the sync still ran, but without a safety snapshot. */
    val backupTaken: Boolean,
)

/**
 * Manual "Sync now" for one integration. Takes a pre-sync backup first (when a backup folder is
 * set), then refreshes every library item the integration covers, forcing it on even if its
 * automatic sync is off. Merging follows [SyncMerge]: nothing local is ever moved back.
 */
object SyncService {
    /** False when no backup folder is set. Any other failure must stop what comes next. */
    suspend fun backupBeforeWriting(context: Context): Boolean =
        try {
            BackupService.backupToFolder(context, BackupKind.PRE_SYNC)
            true
        } catch (e: BackupException) {
            if (e.reason != BackupErrorReason.NO_FOLDER) throw e
            false
        }

    suspend fun syncNow(
        context: Context,
        integration: TrackingIntegration,
    ): SyncResult =
        withContext(Dispatchers.IO) {
            val backupTaken = backupBeforeWriting(context)
            val items = DB.repo.getAll().filter { integration.covers(it) }
            val synced = items.count { MediaCacheService.fetchAndPersist(it, forceSync = setOf(integration)) }
            if (synced > 0) TrackingPreferences.markSynced(integration, System.currentTimeMillis())
            SyncResult(itemsSynced = synced, backupTaken = backupTaken)
        }
}
