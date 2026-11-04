package com.example.digitalwellbeign.data.telemetry

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Singleton che traccia lo stato in tempo reale della sessione social attiva
 * e lo stato di esecuzione del servizio [UsageMonitorService].
 * Espone flussi [StateFlow] per consentire alla UI di osservare i cambiamenti in modo reattivo.
 */
object ActiveSessionTracker {

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _activePackage = MutableStateFlow<String?>(null)
    val activePackage: StateFlow<String?> = _activePackage.asStateFlow()

    private val _activeSessionId = MutableStateFlow<Long?>(null)
    val activeSessionId: StateFlow<Long?> = _activeSessionId.asStateFlow()

    private val _activeSessionDurationSec = MutableStateFlow(0L)
    val activeSessionDurationSec: StateFlow<Long> = _activeSessionDurationSec.asStateFlow()

    /**
     * Aggiorna lo stato di esecuzione del servizio in foreground.
     */
    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }

    /**
     * Avvia il tracking di una nuova sessione social attiva.
     */
    fun startSession(sessionId: Long, packageName: String) {
        _activeSessionId.value = sessionId
        _activePackage.value = packageName
        _activeSessionDurationSec.value = 0L
    }

    /**
     * Aggiorna la durata in secondi della sessione corrente.
     */
    fun updateDuration(durationSec: Long) {
        _activeSessionDurationSec.value = durationSec
    }

    /**
     * Resetta lo stato quando l'utente esce dall'app monitorata o quando il servizio si interrompe.
     */
    fun endSession() {
        _activeSessionId.value = null
        _activePackage.value = null
        _activeSessionDurationSec.value = 0L
    }
}
