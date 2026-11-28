package com.example.digitalwellbeign.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    @Test
    fun migrate1To2PreservesExistingDataAndCreatesNewTables() {
        val dbName = "migration-test-db"
        helper.createDatabase(dbName, 1).apply {
            execSQL(
                "INSERT INTO user_interests (category, topic, extractedAt) VALUES ('Sport', 'Ciclismo', 1000)"
            )
            execSQL(
                "INSERT INTO session_metrics (packageName, startTime, endTime, isPassiveScrolling) VALUES ('com.instagram.android', 1000, 2000, 1)"
            )
            close()
        }

        val migratedDb = helper.runMigrationsAndValidate(dbName, 2, true, AppDatabase.MIGRATION_1_2)

        migratedDb.query("SELECT topic FROM user_interests").use { cursor ->
            assertEquals(1, cursor.count)
            cursor.moveToFirst()
            assertEquals("Ciclismo", cursor.getString(0))
        }

        migratedDb.query("SELECT packageName FROM session_metrics").use { cursor ->
            assertEquals(1, cursor.count)
            cursor.moveToFirst()
            assertEquals("com.instagram.android", cursor.getString(0))
        }

        migratedDb.execSQL(
            """
            INSERT INTO mind_wandering_phrases (text, timeSlot, sourceTopic, lastShownAt, shownCount, createdAt)
            VALUES ('Fai un giro in bici oggi?', 'DAY', 'Ciclismo', 0, 0, 5000)
            """.trimIndent()
        )
        migratedDb.execSQL(
            """
            INSERT INTO intervention_events (timestamp, sessionId, outcome, phraseId, phraseSource, timeSlot, weightedScrollScore, timeToDecisionMs)
            VALUES (6000, 1, 'EXIT', 1, 'GEMINI', 'DAY', 20.0, 1500)
            """.trimIndent()
        )
        migratedDb.close()
    }
}
