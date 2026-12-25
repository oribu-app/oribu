package app.oribu.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One step the user took on an item: its status, progress and played time before and after it.
 * Episodes watched are in their own table.
 */
@Entity(tableName = "historico_atividade")
data class ActivityEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    @ColumnInfo(name = "media_item_id") val mediaItemId: Int,
    @ColumnInfo(name = "ocorrido_em_ms") val happenedAtMs: Long,
    @ColumnInfo(name = "status_anterior") val statusBefore: String,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "progresso_anterior") val progressBefore: Int? = null,
    @ColumnInfo(name = "progresso") val progress: Int? = null,
    @ColumnInfo(name = "minutos_anterior") val playedMinutesBefore: Int? = null,
    @ColumnInfo(name = "minutos") val playedMinutes: Int? = null,
) {
    companion object {
        /** Null when the change isn't an activity: those also move [MediaItemEntity.lastActivityMs]. */
        fun between(
            before: MediaItemEntity,
            after: MediaItemEntity,
        ): ActivityEntity? =
            after.lastActivityMs?.takeIf { it != before.lastActivityMs }?.let { happenedAtMs ->
                ActivityEntity(
                    mediaItemId = after.id,
                    happenedAtMs = happenedAtMs,
                    statusBefore = before.status,
                    status = after.status,
                    progressBefore = before.currentProgress,
                    progress = after.currentProgress,
                    playedMinutesBefore = before.playedMinutes,
                    playedMinutes = after.playedMinutes,
                )
            }
    }
}
