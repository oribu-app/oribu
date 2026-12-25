package app.oribu.data.db.dao

import androidx.room.*
import app.oribu.data.db.entity.ActivityEntity
import app.oribu.data.db.entity.MediaItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaItemDao {
    @Query("SELECT * FROM media_items")
    suspend fun getAll(): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE tipo = :type")
    suspend fun getByType(type: String): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE tipo IN (:types)")
    suspend fun getByTypes(types: List<String>): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE id = :id")
    suspend fun getById(id: Int): MediaItemEntity?

    @Query("SELECT * FROM media_items WHERE tipo = :type")
    fun watchByType(type: String): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE tipo IN (:types)")
    fun watchByTypes(types: List<String>): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items")
    fun watchAll(): Flow<List<MediaItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: MediaItemEntity): Long

    @Insert
    suspend fun insertAll(entities: List<MediaItemEntity>)

    @Update
    suspend fun update(entity: MediaItemEntity)

    /** Changes the row as it is now and logs the activity, in one transaction. Null from [change] leaves it alone. */
    @Transaction
    suspend fun modify(
        id: Int,
        change: (MediaItemEntity) -> MediaItemEntity?,
    ): MediaItemEntity? {
        val before = getById(id) ?: return null
        val after = change(before) ?: return null
        update(after)
        ActivityEntity.between(before, after)?.let { insertActivity(it) }
        return after
    }

    @Insert
    suspend fun insertActivity(entity: ActivityEntity)

    @Query("UPDATE media_items SET data_atividade_ms = :nowMs WHERE id = :id")
    suspend fun markActivity(
        id: Int,
        nowMs: Long,
    )

    @Query("DELETE FROM media_items WHERE id = :id")
    suspend fun deleteItem(id: Int)

    /** Also removes what hangs off the item: left behind, a restored backup could give it to another one. */
    @Transaction
    suspend fun delete(id: Int) {
        deleteItem(id)
        deleteAttached()
    }

    @Query("DELETE FROM media_items")
    suspend fun deleteAllItems()

    @Transaction
    suspend fun deleteAll() {
        deleteAllItems()
        deleteAttached()
    }

    @Transaction
    suspend fun deleteAttached() {
        deleteLooseCache()
        deleteLooseEpisodes()
        deleteLooseReviews()
        deleteLooseQuotes()
        deleteLoosePlaythroughs()
        deleteLooseListEntries()
        deleteLooseActivity()
    }

    @Query("DELETE FROM media_details_cache WHERE media_item_id NOT IN (SELECT id FROM media_items)")
    suspend fun deleteLooseCache()

    @Query("DELETE FROM serie_episodios_assistidos WHERE media_item_id NOT IN (SELECT id FROM media_items)")
    suspend fun deleteLooseEpisodes()

    @Query("DELETE FROM manga_reviews WHERE media_item_id NOT IN (SELECT id FROM media_items)")
    suspend fun deleteLooseReviews()

    @Query("DELETE FROM book_quotes WHERE media_item_id NOT IN (SELECT id FROM media_items)")
    suspend fun deleteLooseQuotes()

    @Query("DELETE FROM game_playthroughs WHERE media_item_id NOT IN (SELECT id FROM media_items)")
    suspend fun deleteLoosePlaythroughs()

    @Query("DELETE FROM historico_atividade WHERE media_item_id NOT IN (SELECT id FROM media_items)")
    suspend fun deleteLooseActivity()

    @Query("DELETE FROM filme_lista_itens WHERE media_item_id NOT IN (SELECT id FROM media_items)")
    suspend fun deleteLooseListEntries()
}
