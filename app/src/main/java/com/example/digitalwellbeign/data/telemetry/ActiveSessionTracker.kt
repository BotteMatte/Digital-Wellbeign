package com.example.digitalwellbeign.data.telemetry

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Fasi del ciclo di intervento visivo su Instagram guidate dal punteggio pesato degli scroll.
 */
enum class InterventionPhase {
    NONE,
    PRE_ALERT,
    INTERVENTION
}

/**
 * Singleton thread-safe che traccia lo stato in tempo reale della sessione social attiva,
 * lo stato di esecuzione del servizio [UsageMonitorService], le metriche grezze di interazione
 * raccolte da [InstagramScraperService] e la macchina a stati a due fasi pesata sul dwell time.
 */
object ActiveSessionTracker {

    const val INSTAGRAM_PACKAGE = "com.instagram.android"

    const val DEFAULT_PRE_ALERT_THRESHOLD = 12
    const val DEFAULT_INTERVENTION_THRESHOLD = 20
    const val MIN_THRESHOLD_GAP = 3
    const val MIN_PRE_ALERT = 1
    const val MAX_PRE_ALERT = 47
    const val MIN_INTERVENTION = 4
    const val MAX_INTERVENTION = 50

    const val FAST_DWELL_MS = 4_500L
    const val PAUSE_DWELL_MS = 15_000L

    private val stateLock = Any()

    // --- Servizio e Sessione (Fase 3) ---
    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isMonitoringPaused = MutableStateFlow(false)
    val isMonitoringPaused: StateFlow<Boolean> = _isMonitoringPaused.asStateFlow()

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

    // --- Macchina a Stati Dwell-Weighted a Due Fasi ---
    private val _weightedScrollScore = MutableStateFlow(0.0)
    val weightedScrollScore: StateFlow<Double> = _weightedScrollScore.asStateFlow()

    private val _preAlertThreshold = MutableStateFlow(DEFAULT_PRE_ALERT_THRESHOLD)
    val preAlertThreshold: StateFlow<Int> = _preAlertThreshold.asStateFlow()

    private val _interventionThreshold = MutableStateFlow(DEFAULT_INTERVENTION_THRESHOLD)
    val interventionThreshold: StateFlow<Int> = _interventionThreshold.asStateFlow()

    private val _interventionPhase = MutableStateFlow(InterventionPhase.NONE)
    val interventionPhase: StateFlow<InterventionPhase> = _interventionPhase.asStateFlow()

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
     * Normalizza le soglie garantendo [MIN_PRE_ALERT]..[MAX_PRE_ALERT],
     * [MIN_INTERVENTION]..[MAX_INTERVENTION] e l'invariante `preAlert <= intervention - MIN_THRESHOLD_GAP`.
     */
    fun normalizeThresholds(preAlert: Int, intervention: Int): Pair<Int, Int> {
        var pre = preAlert.coerceIn(MIN_PRE_ALERT, MAX_PRE_ALERT)
        var inter = intervention.coerceIn(MIN_INTERVENTION, MAX_INTERVENTION)
        if (inter - pre < MIN_THRESHOLD_GAP) {
            inter = (pre + MIN_THRESHOLD_GAP).coerceAtMost(MAX_INTERVENTION)
            pre = (inter - MIN_THRESHOLD_GAP).coerceAtLeast(MIN_PRE_ALERT)
        }
        return pre to inter
    }

    /**
     * Regola la soglia di pre-allerta mantenendo l'invariante `preAlert <= intervention - MIN_THRESHOLD_GAP`.
     * Se la nuova pre-allerta si avvicina a meno di [MIN_THRESHOLD_GAP] dall'intervento, spinge verso l'alto `intervention`.
     */
    fun adjustPreAlertThreshold(currentPre: Int, currentInter: Int, newPre: Int): Pair<Int, Int> {
        val pre = newPre.coerceIn(MIN_PRE_ALERT, MAX_PRE_ALERT)
        var inter = currentInter.coerceIn(MIN_INTERVENTION, MAX_INTERVENTION)
        if (inter - pre < MIN_THRESHOLD_GAP) {
            inter = (pre + MIN_THRESHOLD_GAP).coerceAtMost(MAX_INTERVENTION)
        }
        return pre to inter
    }

    /**
     * Regola la soglia di intervento mantenendo l'invariante `preAlert <= intervention - MIN_THRESHOLD_GAP`.
     * Se il nuovo intervento si avvicina a meno di [MIN_THRESHOLD_GAP] dalla pre-allerta, spinge verso il basso `preAlert`.
     */
    fun adjustInterventionThreshold(currentPre: Int, currentInter: Int, newInter: Int): Pair<Int, Int> {
        val inter = newInter.coerceIn(MIN_INTERVENTION, MAX_INTERVENTION)
        var pre = currentPre.coerceIn(MIN_PRE_ALERT, MAX_PRE_ALERT)
        if (inter - pre < MIN_THRESHOLD_GAP) {
            pre = (inter - MIN_THRESHOLD_GAP).coerceAtLeast(MIN_PRE_ALERT)
        }
        return pre to inter
    }

    /**
     * Calcola il peso dello scroll in base al tempo trascorso sul contenuto precedente:
     * - `<= 4500ms` (incluso `0ms`): peso `1.0`
     * - `>= 15000ms`: peso `0.0`
     * - Decadimento lineare nell'intervallo `(4500ms, 15000ms)`.
     */
    fun computeScrollWeight(dwellMs: Long): Double = when {
        dwellMs <= FAST_DWELL_MS -> 1.0
        dwellMs >= PAUSE_DWELL_MS -> 0.0
        else -> (PAUSE_DWELL_MS - dwellMs).toDouble() / (PAUSE_DWELL_MS - FAST_DWELL_MS).toDouble()
    }

    /**
     * Aggiorna lo stato di esecuzione del servizio in foreground.
     * Quando il servizio viene arrestato, azzera anche lo stato di pausa.
     */
    fun setServiceRunning(running: Boolean) {
        synchronized(stateLock) {
            _isServiceRunning.value = running
            if (!running) {
                _isMonitoringPaused.value = false
            }
        }
    }

    /**
     * Imposta esplicitamente lo stato di pausa del monitoraggio (polling, scraping e overlay).
     */
    fun setMonitoringPaused(paused: Boolean) {
        synchronized(stateLock) {
            _isMonitoringPaused.value = paused
        }
    }

    /**
     * Inverte lo stato di pausa del monitoraggio e restituisce il nuovo valore.
     */
    fun toggleMonitoringPaused(): Boolean {
        synchronized(stateLock) {
            val newPaused = !_isMonitoringPaused.value
            _isMonitoringPaused.value = newPaused
            return newPaused
        }
    }

    /**
     * Inizializza una sessione Instagram pendente durante la finestra 0–3s precedente
     * al poll di [UsageMonitorService], azzerando una sola volta le metriche della sessione chiusa.
     */
    fun primeInstagramSessionIfNeeded() {
        synchronized(stateLock) {
            if (_activePackage.value == null && _isServiceRunning.value) {
                _activePackage.value = INSTAGRAM_PACKAGE
                resetMetricsLocked()
            }
        }
    }

    /**
     * Avvia il tracking di una nuova sessione social attiva.
     * Se la sessione è già stata preparata per [packageName] con `activeSessionId == null`,
     * associa [sessionId] senza azzerare gli scroll iniziali già registrati.
     */
    fun startSession(sessionId: Long, packageName: String) {
        synchronized(stateLock) {
            if (_activePackage.value == packageName && _activeSessionId.value == null) {
                _activeSessionId.value = sessionId
            } else {
                _activeSessionId.value = sessionId
                _activePackage.value = packageName
                _activeSessionDurationSec.value = 0L
                resetMetricsLocked()
            }
        }
    }

    /**
     * Aggiorna la durata in secondi della sessione corrente.
     */
    fun updateDuration(durationSec: Long) {
        synchronized(stateLock) {
            _activeSessionDurationSec.value = durationSec
        }
    }

    /**
     * Aggiorna le soglie di pre-allerta e intervento applicando il clamping canonico.
     * Rivaluta la fase attiva solo se Instagram è attualmente in primo piano.
     */
    fun setThresholds(preAlert: Int, intervention: Int) {
        synchronized(stateLock) {
            val (normalizedPre, normalizedInter) = normalizeThresholds(preAlert, intervention)
            _preAlertThreshold.value = normalizedPre
            _interventionThreshold.value = normalizedInter
            if (_activePackage.value == INSTAGRAM_PACKAGE) {
                evaluateInterventionPhaseLocked()
            }
        }
    }

    /**
     * Azzera il ciclo di intervento pesato (`weightedScrollScore = 0.0`, `interventionPhase = NONE`)
     * preservando i contatori grezzi della sessione corrente.
     */
    fun resetInterventionCycle() {
        synchronized(stateLock) {
            _weightedScrollScore.value = 0.0
            _interventionPhase.value = InterventionPhase.NONE
        }
    }

    /**
     * Registra un evento di scroll (`TYPE_VIEW_SCROLLED`), aggiorna sempre le metriche grezze
     * e, se Instagram è attivo e non è già in fase [InterventionPhase.INTERVENTION],
     * accumula il peso calcolato da [computeScrollWeight] e aggiorna [interventionPhase].
     */
    fun recordScroll(
        now: Long = System.currentTimeMillis(),
        dwellMs: Long = 0L,
        sourcePackage: String? = null
    ) {
        synchronized(stateLock) {
            _scrollCountInSession.value += 1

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

            evaluatePassiveScrollingLocked(now)

            val isInstagramActive =
                _activePackage.value == INSTAGRAM_PACKAGE || sourcePackage == INSTAGRAM_PACKAGE
            if (isInstagramActive && _interventionPhase.value != InterventionPhase.INTERVENTION) {
                _weightedScrollScore.value += computeScrollWeight(dwellMs)
                evaluateInterventionPhaseLocked()
            }
        }
    }

    /**
     * Registra un'interazione attiva (click, reazione o digitazione testo)
     * e rivaluta lo stato di doomscrolling.
     */
    fun recordActiveInteraction(now: Long = System.currentTimeMillis()) {
        synchronized(stateLock) {
            _activeClickCountInSession.value += 1
            evaluatePassiveScrollingLocked(now)
        }
    }

    private fun evaluateInterventionPhaseLocked() {
        val score = _weightedScrollScore.value
        val interThreshold = _interventionThreshold.value.toDouble()
        val preThreshold = _preAlertThreshold.value.toDouble()
        _interventionPhase.value = when {
            score >= interThreshold -> InterventionPhase.INTERVENTION
            score >= preThreshold -> InterventionPhase.PRE_ALERT
            else -> InterventionPhase.NONE
        }
    }

    /**
     * Calcola se la sessione rientra nel comportamento di doomscrolling passivo:
     * almeno 8 scroll nell'ultimo minuto, pochissime interazioni attive e dwell time medio rapido.
     */
    private fun evaluatePassiveScrollingLocked(now: Long) {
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
        synchronized(stateLock) {
            val current = _lastCapturedSnippets.value
            val combined = (snippets + current)
                .distinct()
                .take(MAX_SNIPPETS_COUNT)
            _lastCapturedSnippets.value = combined
        }
    }

    /**
     * Svuota la lista degli snippet memorizzati.
     */
    fun clearSnippets() {
        synchronized(stateLock) {
            _lastCapturedSnippets.value = emptyList()
        }
    }

    /**
     * Resetta tutte le metriche di interazione e lo stato del ciclo pesato.
     */
    fun resetMetrics() {
        synchronized(stateLock) {
            resetMetricsLocked()
        }
    }

    private fun resetMetricsLocked() {
        _scrollCountInSession.value = 0
        _activeClickCountInSession.value = 0
        _averageDwellTimeMs.value = 0L
        _isPassiveScrolling.value = false
        _hasEverBeenPassiveInSession.value = false
        _weightedScrollScore.value = 0.0
        _interventionPhase.value = InterventionPhase.NONE
        recentScrollTimestamps.clear()
        dwellTimesHistory.clear()
    }

    /**
     * Chiude la sessione attiva quando l'utente esce dall'app monitorata.
     * Reimposta [interventionPhase] a [InterventionPhase.NONE] preservando in memoria
     * `weightedScrollScore` e le metriche grezze dell'ultima sessione per la Dashboard.
     */
    fun endSession() {
        synchronized(stateLock) {
            _activeSessionId.value = null
            _activePackage.value = null
            _activeSessionDurationSec.value = 0L
            _interventionPhase.value = InterventionPhase.NONE
        }
    }
}
