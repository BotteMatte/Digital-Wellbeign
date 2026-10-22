package com.example.digitalwellbeign.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Rappresenta un interesse estratto dai dump locali dei social network (es. Instagram o TikTok).
 * La combinazione di (category, topic) è indicizzata come unica per evitare duplicati in caso di re-importazione.
 */
@Entity(
    tableName = "user_interests",
    indices = [
        Index(value = ["category", "topic"], unique = true)
    ]
)
data class UserInterestEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val category: String,
    val topic: String,
    val extractedAt: Long
)
