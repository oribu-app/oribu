package app.oribu.service

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import app.oribu.data.db.DB
import app.oribu.data.db.entity.GameCacheEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.zip.GZIPInputStream

/**
 * Imports the bundled game catalog (Wikidata facts, plus IGDB ids) into the local game_cache table.
 *
 * Catalog format per entry: [title, release_date, igdb_platform_ids, igdb_id]. The date may be
 * only a year or a year and a month. A game with no IGDB id has 0 there and may go on with
 * [..., steam_app_id, genres, developer, publisher], 0 or empty when unknown.
 */
object GameDatasetImporter {
    private const val TAG = "GameDatasetImporter"
    private const val ASSET_PATH = "data/oribu_games.bin"

    suspend fun importIfNeeded(context: Context) =
        withContext(Dispatchers.IO) {
            if (DB.games.hasCurrentCatalog()) return@withContext

            val start = System.currentTimeMillis()
            val games = parse(readAsset(context))
            // One transaction: an import cut short would otherwise look complete on the next start.
            DB.database.withTransaction {
                DB.games.deleteOldCatalog()
                games.chunked(1000).forEach { DB.games.saveAll(it) }
            }
            Log.d(TAG, "Imported ${games.size} games in ${System.currentTimeMillis() - start}ms")
        }

    private fun readAsset(context: Context): String =
        GZIPInputStream(context.assets.open(ASSET_PATH)).bufferedReader().use { it.readText() }

    private fun parse(json: String): List<GameCacheEntity> {
        val entries = JSONArray(json)
        return List(entries.length()) { i ->
            val entry = entries.getJSONArray(i)
            val platforms = entry.getJSONArray(2)
            val hasFacts = entry.length() > 4
            GameCacheEntity(
                name = entry.getString(0),
                igdbId = entry.getInt(3).takeIf { it > 0 },
                releaseDate = entry.getString(1).ifEmpty { null },
                platforms = List(platforms.length()) { platforms.getInt(it) }.joinToString("|").ifEmpty { null },
                steamAppId = if (hasFacts) entry.getInt(4).takeIf { it > 0 } else null,
                genres = if (hasFacts) entry.getJSONArray(5).takeIf { it.length() > 0 }?.toString() else null,
                developer = if (hasFacts) entry.getString(6).ifEmpty { null } else null,
                publisher = if (hasFacts) entry.getString(7).ifEmpty { null } else null,
            )
        }
    }
}
