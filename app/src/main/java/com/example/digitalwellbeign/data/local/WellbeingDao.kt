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
     * Restituisce tutti gli interessi compattati ordinati prioritariamente secondo la gerarchia di importanza:
     * 1° Link Visitato (aziende e siti visitati attivamente dall'utente)
     * 2° Interesse (Hashtag) (hashtag e topic tematici)
     * 3° Brand & Inserzionisti (aziende che hanno già fatto pubblicità sul profilo)
     * 99° Luogo di Interesse (zona geografica dell'utente per future raccomandazioni di attività locali)
     * All'interno di ciascuna categoria ordina per rilevanza/punteggio decrescente (extractedAt DESC) e poi alfabeticamente.
     * Esclude Ricerche, Post Salvati, Account seguiti, Profili cercati, Preferiti, Post non di interesse, Storie nascoste e Suggerimenti.
     */
    @Query("""
        SELECT * FROM user_interests 
        WHERE category NOT IN ('Account Seguito', 'Profilo Cercato', 'Ricerca', 'Post Salvato')
          AND LOWER(category) NOT LIKE '%follow%'
          AND LOWER(category) NOT LIKE '%search%'
          AND LOWER(category) NOT LIKE '%saved%'
          AND LOWER(category) NOT LIKE '%favorit%'
          AND LOWER(category) NOT LIKE '%not_interest%'
          AND LOWER(category) NOT LIKE '%hide_stor%'
          AND LOWER(category) NOT LIKE '%suggest%'
        ORDER BY 
            CASE category
                WHEN 'Link Visitato' THEN 1
                WHEN 'Interesse (Hashtag)' THEN 2
                WHEN 'Brand & Inserzionisti' THEN 3
                WHEN 'Brand Affine' THEN 4
                WHEN 'Brand Visualizzato' THEN 5
                WHEN 'your_topics' THEN 6
                WHEN 'ads_interests' THEN 7
                WHEN 'Luogo di Interesse' THEN 99
                ELSE 50
            END ASC,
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

    @Query("""
        SELECT COUNT(*) FROM user_interests 
        WHERE category NOT IN ('Account Seguito', 'Profilo Cercato', 'Ricerca', 'Post Salvato')
          AND LOWER(category) NOT LIKE '%follow%'
          AND LOWER(category) NOT LIKE '%search%'
          AND LOWER(category) NOT LIKE '%saved%'
          AND LOWER(category) NOT LIKE '%favorit%'
          AND LOWER(category) NOT LIKE '%not_interest%'
          AND LOWER(category) NOT LIKE '%hide_stor%'
          AND LOWER(category) NOT LIKE '%suggest%'
    """)
    suspend fun getInterestsCount(): Int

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
