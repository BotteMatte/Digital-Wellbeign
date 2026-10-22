package com.example.digitalwellbeign.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Database Room principale dell'applicazione per la persistenza su disco locale.
 * Garantisce la conformità GDPR mantenendo tutti i dati esclusivamente on-device.
 */
@Database(
    entities = [
        UserInterestEntity::class,
        SessionMetricEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun wellbeingDao(): WellbeingDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "wellbeing_database"
                ).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
