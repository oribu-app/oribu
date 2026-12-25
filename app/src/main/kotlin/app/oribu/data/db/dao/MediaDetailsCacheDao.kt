package app.oribu.data.db.dao

import androidx.room.*
import app.oribu.data.db.entity.LastCheck
import app.oribu.data.db.entity.MediaDetailsCacheEntity

@Dao
interface MediaDetailsCacheDao {
    @Query("SELECT * FROM media_details_cache WHERE media_item_id = :mediaItemId")
    suspend fun getById(mediaItemId: Int): MediaDetailsCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: MediaDetailsCacheEntity)

    @Query("DELETE FROM media_details_cache WHERE media_item_id = :mediaItemId")
    suspend fun delete(mediaItemId: Int)

    @Query("SELECT * FROM media_details_cache")
    suspend fun getAll(): List<MediaDetailsCacheEntity>

    @Query("SELECT media_item_id, ultima_verificacao_ms FROM media_details_cache")
    suspend fun getLastChecks(): List<LastCheck>

    @Query("UPDATE media_details_cache SET ultima_verificacao_ms = :nowMs WHERE media_item_id = :mediaItemId")
    suspend fun markChecked(
        mediaItemId: Int,
        nowMs: Long,
    )

    @Query("DELETE FROM media_details_cache")
    suspend fun deleteAll()
}
