package com.example.digitalwellbeign.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Database Room principale dell'applicazione per la persistenza su disco locale.
 * Conserva interessi GDPR, metriche di sessione, cache locale delle frasi di positive
 * mind-wandering e telemetria degli esiti di intervento.
 */
@Database(
    entities = [
        UserInterestEntity::class,
        SessionMetricEntity::class,
        MindWanderingPhraseEntity::class,
        InterventionEventEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun wellbeingDao(): WellbeingDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mind_wandering_phrases` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `text` TEXT NOT NULL,
                        `timeSlot` TEXT NOT NULL,
                        `sourceTopic` TEXT NOT NULL,
                        `lastShownAt` INTEGER NOT NULL,
                        `shownCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_mind_wandering_phrases_text`
                    ON `mind_wandering_phrases` (`text`)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `intervention_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `sessionId` INTEGER,
                        `outcome` TEXT NOT NULL,
                        `phraseId` INTEGER,
                        `phraseSource` TEXT NOT NULL,
                        `timeSlot` TEXT NOT NULL,
                        `weightedScrollScore` REAL NOT NULL,
                        `timeToDecisionMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "wellbeing_database"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
