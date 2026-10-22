package com.example.digitalwellbeign.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Rappresenta una sessione di utilizzo di una determinata applicazione monitorata (es. social network).
 * Predisposta per misurare la durata e il tipo di interazione (scrolling passivo vs attivo).
 */
@Entity(tableName = "session_metrics")
data class SessionMetricEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val packageName: String,
    val startTime: Long,
    val endTime: Long? = null,
    val isPassiveScrolling: Boolean = false
)
