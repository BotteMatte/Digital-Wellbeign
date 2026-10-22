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

    @Query("SELECT * FROM user_interests ORDER BY topic ASC")
    fun getAllInterests(): Flow<List<UserInterestEntity>>

    @Query("DELETE FROM user_interests")
    suspend fun clearAllInterests()

    // --- Session Metrics ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSessionMetric(metric: SessionMetricEntity): Long

    @Update
    suspend fun updateSessionMetric(metric: SessionMetricEntity)

    @Query("SELECT * FROM session_metrics ORDER BY startTime DESC")
    fun getAllSessionMetrics(): Flow<List<SessionMetricEntity>>

    @Query("SELECT * FROM session_metrics WHERE packageName = :packageName ORDER BY startTime DESC")
    fun getSessionMetricsForPackage(packageName: String): Flow<List<SessionMetricEntity>>
}
