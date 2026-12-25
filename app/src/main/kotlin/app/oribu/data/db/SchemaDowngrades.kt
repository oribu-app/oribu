package app.oribu.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.google.gson.Gson

/**
 * Lets an older app open a database a newer one already upgraded. The migration back can't be a
 * Room `Migration`: Room runs the ones compiled into the app being opened, and an older app never
 * knows the versions that came after it. So each version stores its undo script in the database
 * itself, and the older app runs what it finds there.
 */
object SchemaDowngrades {
    /** Last version released before undo scripts existed: it can't be downgraded from. */
    const val BASELINE = 16

    /**
     * Statements that turn each version back into the previous one. Every version after [BASELINE]
     * needs an entry, and a released entry is as immutable as its migration.
     */
    val scripts: Map<Int, List<String>> =
        mapOf(
            17 to
                listOf(
                    "ALTER TABLE game_cache DROP COLUMN steam_app_id",
                    "ALTER TABLE game_cache DROP COLUMN developer",
                    "ALTER TABLE game_cache DROP COLUMN publisher",
                ),
            18 to
                listOf(
                    "ALTER TABLE game_cache DROP COLUMN wikipedia",
                    "ALTER TABLE media_items DROP COLUMN data_atividade_ms",
                    "DROP TABLE historico_atividade",
                ),
        )
}

class DowngradableOpenHelperFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory,
    private val scripts: Map<Int, List<String>> = SchemaDowngrades.scripts,
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        delegate.create(
            SupportSQLiteOpenHelper.Configuration
                .builder(configuration.context)
                .name(configuration.name)
                .callback(DowngradableCallback(configuration.callback, scripts))
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
                .build(),
        )
}

private class DowngradableCallback(
    private val room: SupportSQLiteOpenHelper.Callback,
    private val scripts: Map<Int, List<String>>,
) : SupportSQLiteOpenHelper.Callback(room.version) {
    private val gson = Gson()

    override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

    override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

    override fun onCorruption(db: SupportSQLiteDatabase) = room.onCorruption(db)

    override fun onCreate(db: SupportSQLiteDatabase) {
        room.onCreate(db)
        saveScripts(db)
    }

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) {
        room.onUpgrade(db, oldVersion, newVersion)
        saveScripts(db)
    }

    override fun onDowngrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) {
        val saved = savedScripts(db)
        val steps = (oldVersion downTo newVersion + 1).map { saved[it] }
        if (steps.any { it == null }) {
            // Room refuses it with an error and the transaction leaves the data untouched.
            room.onDowngrade(db, oldVersion, newVersion)
            return
        }
        steps.filterNotNull().flatten().forEach(db::execSQL)
        db.execSQL("DELETE FROM $TABLE WHERE version > $newVersion")
        // Holds the newer schema's hash. Without it, Room validates the real tables and rebuilds it.
        db.execSQL("DROP TABLE IF EXISTS room_master_table")
    }

    private fun saveScripts(db: SupportSQLiteDatabase) {
        if (scripts.isEmpty()) return
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE (version INTEGER PRIMARY KEY NOT NULL, statements TEXT NOT NULL)")
        scripts.forEach { (version, statements) ->
            db.execSQL("INSERT OR REPLACE INTO $TABLE VALUES (?, ?)", arrayOf(version, gson.toJson(statements)))
        }
    }

    private fun savedScripts(db: SupportSQLiteDatabase): Map<Int, List<String>> {
        val exists = db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '$TABLE'").use { it.moveToFirst() }
        if (!exists) return emptyMap()
        return db.query("SELECT version, statements FROM $TABLE").use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    put(cursor.getInt(0), gson.fromJson(cursor.getString(1), Array<String>::class.java).toList())
                }
            }
        }
    }

    private companion object {
        const val TABLE = "schema_downgrades"
    }
}
