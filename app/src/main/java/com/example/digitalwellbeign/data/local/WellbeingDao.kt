package com.example.digitalwellbeign.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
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
     * Restituisce tutti gli interessi ordinati prioritariamente per categoria di rilevanza
     * (es. Hashtag, Ricerche, Profili cercati, Link visitati, Brand affini prima di Luoghi di Interesse)
     * e secondariamente in ordine alfabetico per topic.
     * Esclude account seguiti, follower e richieste di follow.
     */
    @Query("""
        SELECT * FROM user_interests 
        WHERE category NOT IN ('Account Seguito')
          AND LOWER(category) NOT LIKE '%follow%'
        ORDER BY 
            CASE category
                WHEN 'Interesse (Hashtag)' THEN 1
                WHEN 'Ricerca' THEN 2
                WHEN 'Profilo Cercato' THEN 3
                WHEN 'Link Visitato' THEN 4
                WHEN 'Brand Affine' THEN 5
                WHEN 'Brand Visualizzato' THEN 6
                WHEN 'Post Salvato' THEN 7
                WHEN 'your_topics' THEN 8
                WHEN 'ads_interests' THEN 9
                WHEN 'Luogo di Interesse' THEN 99
                ELSE 50
            END ASC,
            topic ASC
    """)
    fun getAllInterests(): Flow<List<UserInterestEntity>>

    @Query("""
        SELECT COUNT(*) FROM user_interests 
        WHERE category NOT IN ('Account Seguito')
          AND LOWER(category) NOT LIKE '%follow%'
    """)
    suspend fun getInterestsCount(): Int

    @Query("""
        DELETE FROM user_interests 
        WHERE category = 'Account Seguito' 
           OR LOWER(category) LIKE '%follow%'
    """)
    suspend fun deleteFollowRelatedInterests(): Int

    @Query("DELETE FROM user_interests")
    suspend fun clearAllInterests()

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
}
