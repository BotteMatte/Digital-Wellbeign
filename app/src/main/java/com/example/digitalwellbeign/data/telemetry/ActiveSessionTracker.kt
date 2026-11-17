package com.example.digitalwellbeign.data.telemetry

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Singleton che traccia lo stato in tempo reale della sessione social attiva,
 * lo stato di esecuzione del servizio [UsageMonitorService] e le metriche di interazione
 * raccolte da [InstagramScraperService] (scroll, click, dwell time, doomscrolling e snippet catturati).
 */
object ActiveSessionTracker {

    // --- Servizio e Sessione (Fase 3) ---
    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _activePackage = MutableStateFlow<String?>(null)
    val activePackage: StateFlow<String?> = _activePackage.asStateFlow()

    private val _activeSessionId = MutableStateFlow<Long?>(null)
    val activeSessionId: StateFlow<Long?> = _activeSessionId.asStateFlow()

    private val _activeSessionDurationSec = MutableStateFlow(0L)
    val activeSessionDurationSec: StateFlow<Long> = _activeSessionDurationSec.asStateFlow()

    // --- Metriche Live di Interazione e Doomscrolling (Fase 4 - Scraper) ---
    private val _scrollCountInSession = MutableStateFlow(0)
    val scrollCountInSession: StateFlow<Int> = _scrollCountInSession.asStateFlow()

    private val _activeClickCountInSession = MutableStateFlow(0)
    val activeClickCountInSession: StateFlow<Int> = _activeClickCountInSession.asStateFlow()

    private val _averageDwellTimeMs = MutableStateFlow(0L)
    val averageDwellTimeMs: StateFlow<Long> = _averageDwellTimeMs.asStateFlow()

    private val _isPassiveScrolling = MutableStateFlow(false)
    val isPassiveScrolling: StateFlow<Boolean> = _isPassiveScrolling.asStateFlow()

    private val _hasEverBeenPassiveInSession = MutableStateFlow(false)
    val hasEverBeenPassiveInSession: StateFlow<Boolean> = _hasEverBeenPassiveInSession.asStateFlow()

    // --- Soglia e Trigger di Intervento Digital Wellbeing ---
    private val _scrollThresholdForIntervention = MutableStateFlow(15)
    val scrollThresholdForIntervention: StateFlow<Int> = _scrollThresholdForIntervention.asStateFlow()

    private val _shouldTriggerWellbeingIntervention = MutableStateFlow(false)
    val shouldTriggerWellbeingIntervention: StateFlow<Boolean> = _shouldTriggerWellbeingIntervention.asStateFlow()

    private val _lastCapturedSnippets = MutableStateFlow<List<String>>(emptyList())
    val lastCapturedSnippets: StateFlow<List<String>> = _lastCapturedSnippets.asStateFlow()

    // Finestra temporale e costanti per la classificazione del doomscrolling passivo
    private const val PASSIVE_WINDOW_MS = 60_000L
    private const val MIN_SCROLLS_FOR_PASSIVE = 8
    private const val MAX_ACTIVE_INTERACTIONS_FOR_PASSIVE = 1
    private const val MAX_AVERAGE_DWELL_MS_FOR_PASSIVE = 4500L
    private const val MAX_SNIPPETS_COUNT = 10

    private val recentScrollTimestamps = mutableListOf<Long>()
    private val dwellTimesHistory = mutableListOf<Long>()

    /**
     * Aggiorna lo stato di esecuzione del servizio in foreground.
     */
    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }

    /**
     * Avvia il tracking di una nuova sessione social attiva, resettando i contatori della sessione precedente.
     */
    fun startSession(sessionId: Long, packageName: String) {
        _activeSessionId.value = sessionId
        _activePackage.value = packageName
        _activeSessionDurationSec.value = 0L
        resetMetrics()
    }

    /**
     * Aggiorna la durata in secondi della sessione corrente.
     */
    fun updateDuration(durationSec: Long) {
        _activeSessionDurationSec.value = durationSec
    }

    /**
     * Imposta una soglia personalizzata del numero di scroll per l'intervento di Digital Wellbeing.
     */
    fun setScrollThreshold(count: Int) {
        _scrollThresholdForIntervention.value = count
    }

    /**
     * Consuma e resetta il trigger di intervento (es. dopo aver mostrato l'overlay di pausa o reindirizzato).
     */
    fun consumeInterventionTrigger() {
        _shouldTriggerWellbeingIntervention.value = false
    }

    /**
     * Registra un evento di scroll (TYPE_VIEW_SCROLLED), aggiorna il dwell time e rivaluta
     * se la sessione corrente rientra nei criteri di doomscrolling passivo e se supera la soglia di scroll.
     */
    fun recordScroll(now: Long = System.currentTimeMillis(), dwellMs: Long = 0L) {
        _scrollCountInSession.value += 1

        val isInstagramActive = _activePackage.value == "com.instagram.android"
        if (isInstagramActive && _scrollCountInSession.value >= _scrollThresholdForIntervention.value) {
            _shouldTriggerWellbeingIntervention.value = true
        }

        recentScrollTimestamps.add(now)
        val windowStart = now - PASSIVE_WINDOW_MS
        recentScrollTimestamps.removeAll { it < windowStart }

        if (dwellMs > 0L) {
            dwellTimesHistory.add(dwellMs)
            if (dwellTimesHistory.size > 25) {
                dwellTimesHistory.removeAt(0)
            }
            val avg = dwellTimesHistory.average().toLong()
            _averageDwellTimeMs.value = avg
        }

        evaluatePassiveScrolling(now)
    }

    /**
     * Registra un'interazione attiva (click, reazione o digitazione testo)
     * e rivaluta lo stato di doomscrolling.
     */
    fun recordActiveInteraction(now: Long = System.currentTimeMillis()) {
        _activeClickCountInSession.value += 1
        evaluatePassiveScrolling(now)
    }

    /**
     * Calcola se la sessione rientra nel comportamento di doomscrolling passivo:
     * almeno 8 scroll nell'ultimo minuto, pochissime interazioni attive e dwell time medio rapido.
     */
    private fun evaluatePassiveScrolling(now: Long) {
        val windowStart = now - PASSIVE_WINDOW_MS
        recentScrollTimestamps.removeAll { it < windowStart }

        val scrollsInWindow = recentScrollTimestamps.size
        val activeClicks = _activeClickCountInSession.value
        val avgDwell = _averageDwellTimeMs.value

        val isPassive = scrollsInWindow >= MIN_SCROLLS_FOR_PASSIVE &&
                activeClicks <= MAX_ACTIVE_INTERACTIONS_FOR_PASSIVE &&
                (avgDwell == 0L || avgDwell <= MAX_AVERAGE_DWELL_MS_FOR_PASSIVE)

        _isPassiveScrolling.value = isPassive
        if (isPassive) {
            _hasEverBeenPassiveInSession.value = true
        }
    }

    /**
     * Aggiunge nuovi snippet di testo campionati dallo schermo (mantenendo gli ultimi 10 più recenti).
     */
    fun addCapturedSnippets(snippets: List<String>) {
        if (snippets.isEmpty()) return
        val current = _lastCapturedSnippets.value
        val combined = (snippets + current)
            .distinct()
            .take(MAX_SNIPPETS_COUNT)
        _lastCapturedSnippets.value = combined
    }

    /**
     * Svuota la lista degli snippet memorizzati.
     */
    fun clearSnippets() {
        _lastCapturedSnippets.value = emptyList()
    }

    /**
     * Resetta le metriche di interazione.
     */
    fun resetMetrics() {
        _scrollCountInSession.value = 0
        _activeClickCountInSession.value = 0
        _averageDwellTimeMs.value = 0L
        _isPassiveScrolling.value = false
        _hasEverBeenPassiveInSession.value = false
        _shouldTriggerWellbeingIntervention.value = false
        recentScrollTimestamps.clear()
        dwellTimesHistory.clear()
    }

    /**
     * Chiude la sessione attiva quando l'utente esce dall'app monitorata.
     * Mantiene in memoria le metriche dell'ultima sessione effettuata (scroll, click, dwell time medio,
     * stato di doomscrolling e snippet catturati) così che rimangano visibili sulla dashboard
     * e non si azzerino all'uscita dal social network.
     */
    fun endSession() {
        _activeSessionId.value = null
        _activePackage.value = null
        _activeSessionDurationSec.value = 0L
    }
}
