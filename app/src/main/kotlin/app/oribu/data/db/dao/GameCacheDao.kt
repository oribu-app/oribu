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

    @Query("SELECT * FROM game_cache WHERE steam_app_id IN (:appIds)")
    suspend fun getBySteamAppIds(appIds: List<Int>): List<GameCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: GameCacheEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun saveAll(entities: List<GameCacheEntity>)

    /**
     * Rows of a bundled catalog have no updated_at until IGDB completes them. The first catalog had
     * gb_id instead, and only the ones since version 18 have wikipedia. Completed rows without an
     * igdb_id may hold the data of another game with a similar name.
     */
    @Query("SELECT EXISTS(SELECT 1 FROM game_cache WHERE updated_at IS NULL AND wikipedia IS NOT NULL)")
    suspend fun hasCurrentCatalog(): Boolean

    @Query("DELETE FROM game_cache WHERE gb_id IS NOT NULL OR updated_at IS NULL OR igdb_id IS NULL")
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
