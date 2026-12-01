package com.example.digitalwellbeign.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object per l'accesso e la manipolazione locale dei dati di benessere digitale.
 */
@Dao
interface WellbeingDao {

    // --- User Interests ---

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertInterests(interests: List<UserInterestEntity>)

    /**
     * Restituisce tutti gli interessi compattati ordinati per rilevanza (`extractedAt DESC`),
     * mantenendo i luoghi (`Luogo di Interesse`) in fondo alla classifica.
     */
    @Query("""
        SELECT * FROM user_interests 
        WHERE category != 'Luogo Secondario'
        ORDER BY 
            CASE WHEN category = 'Luogo di Interesse' THEN 1 ELSE 0 END ASC,
            extractedAt DESC,
            topic ASC
    """)
    fun getAllInterests(): Flow<List<UserInterestEntity>>

    /**
     * Restituisce esclusivamente i luoghi e le città di interesse dell'utente ordinati per rilevanza
     * (con la posizione base del profilo al primo posto), pronti per consigliare attività vicine alla zona dell'utente.
     */
    @Query("""
        SELECT * FROM user_interests 
        WHERE category = 'Luogo di Interesse'
        ORDER BY extractedAt DESC, topic ASC
    """)
    fun getLocationsOfInterest(): Flow<List<UserInterestEntity>>

    @Query("SELECT COUNT(*) FROM user_interests")
    suspend fun getInterestsCount(): Int

    @Query("""
        SELECT * FROM user_interests
        WHERE category NOT IN ('Luogo di Interesse', 'Luogo Secondario')
        ORDER BY extractedAt DESC, topic ASC
        LIMIT :limit
    """)
    suspend fun getTopMacroInterestsOnce(limit: Int = 15): List<UserInterestEntity>

    @Query("SELECT COUNT(*) FROM user_interests WHERE category = 'Luogo di Interesse'")
    suspend fun getLocationCount(): Int

    @Query("""
        DELETE FROM user_interests 
        WHERE category IN ('Account Seguito', 'Profilo Cercato', 'Ricerca', 'Post Salvato') 
           OR LOWER(category) LIKE '%follow%'
           OR LOWER(category) LIKE '%search%'
           OR LOWER(category) LIKE '%saved%'
           OR LOWER(category) LIKE '%favorit%'
           OR LOWER(category) LIKE '%not_interest%'
           OR LOWER(category) LIKE '%hide_stor%'
           OR LOWER(category) LIKE '%suggest%'
    """)
    suspend fun deleteUnwantedInterests(): Int

    @Query("""
        DELETE FROM user_interests 
        WHERE category = 'Account Seguito' 
           OR LOWER(category) LIKE '%follow%'
    """)
    suspend fun deleteFollowRelatedInterests(): Int

    @Query("DELETE FROM user_interests")
    suspend fun clearAllInterests()

    @Query("DELETE FROM user_interests WHERE category NOT IN ('Luogo di Interesse', 'Luogo Secondario')")
    suspend fun clearMacroInterests()

    /**
     * Sostituisce atomicamente tutti gli interessi memorizzati in una singola transazione Room.
     */
    @Transaction
    suspend fun replaceAllInterests(interests: List<UserInterestEntity>) {
        clearAllInterests()
        insertInterests(interests)
    }

    /**
     * Sostituisce atomicamente tutti gli interessi e svuota la cache frasi in una singola transazione Room.
     */
    @Transaction
    suspend fun replaceAllInterestsAndClearPhrases(interests: List<UserInterestEntity>) {
        clearAllInterests()
        clearCachedPhrases()
        insertInterests(interests)
    }

    /**
     * Sostituisce atomicamente i soli macro-interessi (preservando Luogo di Interesse e Luogo Secondario)
     * e svuota la cache frasi in una singola transazione Room.
     */
    @Transaction
    suspend fun replaceMacroInterestsAndClearPhrases(macroInterests: List<UserInterestEntity>) {
        clearMacroInterests()
        clearCachedPhrases()
        insertInterests(macroInterests)
    }

    // --- Session Metrics ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: SessionMetricEntity): Long

    @Query("UPDATE session_metrics SET endTime = :endTime, isPassiveScrolling = :isPassive WHERE id = :sessionId")
    suspend fun closeSession(sessionId: Long, endTime: Long, isPassive: Boolean = false)

    @Query("SELECT * FROM session_metrics ORDER BY startTime DESC")
    fun getAllSessions(): Flow<List<SessionMetricEntity>>

    @Query("DELETE FROM session_metrics")
    suspend fun clearAllSessions()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSessionMetric(metric: SessionMetricEntity): Long

    @Update
    suspend fun updateSessionMetric(metric: SessionMetricEntity)

    @Query("SELECT * FROM session_metrics ORDER BY startTime DESC")
    fun getAllSessionMetrics(): Flow<List<SessionMetricEntity>>

    @Query("SELECT * FROM session_metrics WHERE packageName = :packageName ORDER BY startTime DESC")
    fun getSessionMetricsForPackage(packageName: String): Flow<List<SessionMetricEntity>>

    // --- Mind-Wandering Phrases Cache ---

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPhrases(phrases: List<MindWanderingPhraseEntity>)

    @Query("SELECT * FROM mind_wandering_phrases ORDER BY lastShownAt ASC, shownCount ASC, id ASC")
    fun getAllCachedPhrases(): Flow<List<MindWanderingPhraseEntity>>

    @Query("UPDATE mind_wandering_phrases SET lastShownAt = :shownAt, shownCount = shownCount + 1 WHERE id = :phraseId")
    suspend fun markPhraseShown(phraseId: Long, shownAt: Long)

    @Query("DELETE FROM mind_wandering_phrases")
    suspend fun clearCachedPhrases()

    @Transaction
    suspend fun clearAllInterestsAndCachedPhrases() {
        clearAllInterests()
        clearCachedPhrases()
    }

    @Transaction
    suspend fun replaceCachedPhrasesIfProfileMatches(
        phrases: List<MindWanderingPhraseEntity>,
        expectedMacroTopics: List<String>,
        expectedHasLocation: Boolean
    ): Boolean {
        val currentMacroTopics = getTopMacroInterestsOnce(limit = 15).map { it.topic }
        val currentHasLocation = getLocationCount() > 0
        if (currentMacroTopics.isEmpty() ||
            currentMacroTopics != expectedMacroTopics ||
            currentHasLocation != expectedHasLocation
        ) {
            return false
        }
        clearCachedPhrases()
        insertPhrases(phrases)
        return true
    }

    // --- Intervention Outcome Telemetry ---

    data class OutcomeCountRow(
        val outcome: String,
        val count: Int
    )

    @Insert
    suspend fun insertInterventionEvent(event: InterventionEventEntity): Long

    @Query("SELECT outcome, COUNT(*) AS count FROM intervention_events GROUP BY outcome")
    fun getOutcomeCounts(): Flow<List<OutcomeCountRow>>
}
