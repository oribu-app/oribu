package app.oribu.data.db.dao

import androidx.room.*
import app.oribu.data.db.entity.GameCacheEntity

@Dao
interface GameCacheDao {
    @Query(
        """
        SELECT * FROM game_cache WHERE lower(name) LIKE '%' || lower(:query) || '%'
        ORDER BY lower(name) = lower(:query) DESC, release_date DESC LIMIT 100
    """,
    )
    suspend fun search(query: String): List<GameCacheEntity>

    @Query("SELECT * FROM game_cache WHERE lower(name) = lower(:name) LIMIT 1")
    suspend fun getByName(name: String): GameCacheEntity?

    @Query("SELECT * FROM game_cache WHERE igdb_id = :igdbId LIMIT 1")
    suspend fun getByIgdbId(igdbId: Int): GameCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: GameCacheEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun saveAll(entities: List<GameCacheEntity>)

    @Query("SELECT COUNT(*) FROM game_cache")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM game_cache WHERE gb_id IS NOT NULL")
    suspend fun countFromOldCatalog(): Int

    @Query("DELETE FROM game_cache WHERE gb_id IS NOT NULL")
    suspend fun deleteOldCatalog()

    @Query(
        """
        SELECT * FROM game_cache WHERE
        (igdb_id IS NOT NULL AND capa_ok = 0 AND updated_at < :sevenDaysAgo) OR
        (igdb_id IS NOT NULL AND capa_ok = 1 AND updated_at < :thirtyDaysAgo)
        LIMIT 50
    """,
    )
    suspend fun pendingUpdate(
        thirtyDaysAgo: Long,
        sevenDaysAgo: Long,
    ): List<GameCacheEntity>
}
