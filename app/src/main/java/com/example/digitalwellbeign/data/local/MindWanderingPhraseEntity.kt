package com.example.digitalwellbeign.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Frase positiva di mind-wandering pre-generata in locale per la modale di Fase 2 (INTERVENTION).
 * Il supporto all'idratazione locale `{place}` è derivato direttamente da `text.contains("{place}")`.
 */
@Entity(
    tableName = "mind_wandering_phrases",
    indices = [Index(value = ["text"], unique = true)]
)
data class MindWanderingPhraseEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val text: String,
    val timeSlot: String,
    val sourceTopic: String,
    val lastShownAt: Long = 0L,
    val shownCount: Int = 0,
    val createdAt: Long
)
