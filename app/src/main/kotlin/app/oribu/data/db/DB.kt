package app.oribu.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.oribu.data.repository.MediaCacheRepository
import app.oribu.data.repository.MediaRepository

object DB {
    private lateinit var db: AppDatabase

    fun init(context: Context) {
        db =
            Room
                .databaseBuilder(context, AppDatabase::class.java, "media_tracker.db")
                .openHelperFactory(DowngradableOpenHelperFactory(FrameworkSQLiteOpenHelperFactory()))
                .addMigrations(
                    AppDatabase.MIGRATION_1_2,
                    AppDatabase.MIGRATION_2_3,
                    AppDatabase.MIGRATION_3_4,
                    AppDatabase.MIGRATION_4_5,
                    AppDatabase.MIGRATION_5_6,
                    AppDatabase.MIGRATION_6_7,
                    AppDatabase.MIGRATION_7_8,
                    AppDatabase.MIGRATION_8_9,
                    AppDatabase.MIGRATION_9_10,
                    AppDatabase.MIGRATION_10_11,
                    AppDatabase.MIGRATION_11_12,
                    AppDatabase.MIGRATION_12_13,
                    AppDatabase.MIGRATION_13_14,
                    AppDatabase.MIGRATION_14_15,
                    AppDatabase.MIGRATION_15_16,
                    AppDatabase.MIGRATION_16_17,
                    AppDatabase.MIGRATION_17_18,
                ).build()
    }

    val database get() = db
    val repo get() =
        MediaRepository(
            db.mediaItemDao(),
            db.movieListDao(),
            db.seriesEpisodeDao(),
            db.mangaReviewDao(),
            db.bookQuoteDao(),
            db.gamePlaythroughDao(),
        )
    val cache get() = MediaCacheRepository(db.mediaDetailsCacheDao())
    val games get() = db.gameCacheDao()
}
