package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local offline SQLite database backed by AndroidX Room.
 * Stores user playlists, liked songs, recent voice command logs, custom voice routines,
 * and learned phrase aliases.
 */
@Database(
    entities = [
        LikedSongEntity::class,
        PlaylistEntity::class,
        PlaylistSongCrossRef::class,
        CommandLogEntity::class,
        CustomCommandEntity::class,
        LearnedPhraseEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class JarvisDatabase : RoomDatabase() {

    abstract fun musicDao(): MusicDao
    abstract fun customCommandDao(): CustomCommandDao
    abstract fun learnedPhraseDao(): LearnedPhraseDao

    companion object {
        @Volatile
        private var INSTANCE: JarvisDatabase? = null

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `learned_phrases` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `spokenPhrase` TEXT NOT NULL,
                        `canonicalCommand` TEXT NOT NULL,
                        `actionLabel` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_learned_phrases_spokenPhrase` ON `learned_phrases` (`spokenPhrase`)"
                )
            }
        }

        fun getInstance(context: Context): JarvisDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    JarvisDatabase::class.java,
                    "jarvis_offline.db"
                )
                    .addMigrations(MIGRATION_2_3)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
