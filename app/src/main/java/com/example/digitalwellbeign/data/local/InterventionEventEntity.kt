package com.example.digitalwellbeign.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Log append-only degli esiti degli interventi di Fase 2 (EXIT, CONTINUE, DISMISSED_EXTERNAL).
 * Nessuna foreign key verso `mind_wandering_phrases` o `user_interests` per preservare lo storico
 * anche durante rotazioni, sostituzioni o azzeramenti della cache.
 */
@Entity(tableName = "intervention_events")
data class InterventionEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val timestamp: Long,
    val sessionId: Long?,
    val outcome: String,
    val phraseId: Long?,
    val phraseSource: String,
    val timeSlot: String,
    val weightedScrollScore: Double,
    val timeToDecisionMs: Long
)
