package com.example.digitalwellbeign.ui.viewmodel

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.digitalwellbeign.data.local.BatchValidationResult
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.GeminiKeyStore
import com.example.digitalwellbeign.data.local.ManualInterestValidator
import com.example.digitalwellbeign.data.local.OnboardingPreferences
import com.example.digitalwellbeign.data.local.SessionMetricEntity
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.parser.GdprImportResult
import com.example.digitalwellbeign.data.parser.InterestCompactor
import com.example.digitalwellbeign.data.parser.ZipAutoDetector
import com.example.digitalwellbeign.data.remote.PhrasePrefetchWorker
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import com.example.digitalwellbeign.data.telemetry.ActiveSessionTracker
import com.example.digitalwellbeign.data.telemetry.InterventionPhase
import com.example.digitalwellbeign.data.telemetry.UsageMonitorService
import com.example.digitalwellbeign.data.telemetry.UsageStatsHelper
import com.example.digitalwellbeign.data.telemetry.ZipReminderWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Stati UI per il processo di importazione dell'archivio GDPR (.zip).
 */
sealed interface ImportUiState {
    data object Idle : ImportUiState
    data object Loading : ImportUiState
    data class Success(val importedCount: Int) : ImportUiState
    data class ArchiveTooLarge(val sizeBytes: Long?, val limitBytes: Long) : ImportUiState
    data class Error(val message: String) : ImportUiState
}

data class PhrasePoolCounts(
    val day: Int = 0,
    val night: Int = 0,
    val any: Int = 0
) {
    val total: Int get() = day + night + any
}

data class InterventionStats(
    val exitCount: Int = 0,
    val continueCount: Int = 0,
    val externalDismissCount: Int = 0
)

data class PhraseGenerationStatus(
    val workState: WorkInfo.State? = null,
    val resultStatus: String? = null,
    val rawError: String? = null,
    val runAttemptCount: Int = 0
) {
    val isBusy: Boolean
        get() = workState == WorkInfo.State.ENQUEUED || workState == WorkInfo.State.RUNNING

    val isRetrying: Boolean
        get() = workState == WorkInfo.State.ENQUEUED && runAttemptCount > 0

    val hasFailed: Boolean
        get() = workState == WorkInfo.State.FAILED &&
            (resultStatus == null || resultStatus == PhrasePrefetchWorker.STATUS_ERROR)

    fun userFacingErrorMessage(): String {
        val raw = rawError.orEmpty()
        return when {
            raw.contains("HTTP 503", ignoreCase = true) || raw.contains("UNAVAILABLE", ignoreCase = true) ->
                "Modelli Gemini temporaneamente sovraccarichi (HTTP 503). Riprova tra qualche minuto."
            raw.contains("HTTP 401", ignoreCase = true) || raw.contains("HTTP 403", ignoreCase = true) ->
                "Chiave API Gemini non valida o priva di permessi (HTTP 401/403)."
            raw.contains("HTTP 429", ignoreCase = true) ->
                "Quota o limite richieste API superato (HTTP 429). Riprova più tardi."
            raw.contains("HTTP 404", ignoreCase = true) ->
                "Modello Gemini non trovato o non disponibile (HTTP 404)."
            raw.contains("Timeout", ignoreCase = true) || raw.contains("IO error", ignoreCase = true) ->
                "Errore di rete o timeout durante la connessione a Gemini."
            raw.contains("Malformed", ignoreCase = true) || raw.contains("Too few valid phrases", ignoreCase = true) ->
                "Risposta Gemini non valida o incompleta."
            raw.isNotBlank() ->
                "Errore durante la generazione delle frasi (${raw.take(100)})."
            else ->
                "Impossibile generare nuove frasi tramite Gemini."
        }
    }
}

/**
 * ViewModel principale responsabile della gestione dello stato della dashboard,
 * dell'interazione con il WellbeingRepository, dello stato di onboarding e del controllo del modulo di telemetria.
 */
class MainViewModel(
    private val repository: WellbeingRepository,
    private val usageStatsHelper: UsageStatsHelper? = null,
    private val onboardingPrefs: OnboardingPreferences? = null,
    private val appContext: Context? = null
) : ViewModel() {

    /**
     * StateFlow contenente l'elenco aggiornato in tempo reale degli interessi dell'utente.
     */
    val interests: StateFlow<List<UserInterestEntity>> = repository.allInterests
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val _importState = MutableStateFlow<ImportUiState>(ImportUiState.Idle)
    /**
     * Stato reattivo dell'operazione di importazione dell'archivio ZIP.
     */
    val importState: StateFlow<ImportUiState> = _importState.asStateFlow()

    // --- Gestione Stato Asincrono Esportazione GDPR (Fase 1 Asincrona) ---

    val exportRequestStatus: StateFlow<ExportRequestStatus> =
        (onboardingPrefs?.exportStatusFlow ?: flowOf(ExportRequestStatus.NOT_REQUESTED))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = onboardingPrefs?.exportRequestStatus ?: ExportRequestStatus.NOT_REQUESTED
            )

    private val _requestTimestamp = MutableStateFlow(
        onboardingPrefs?.requestTimestamp ?: 0L
    )
    val requestTimestamp: StateFlow<Long> = _requestTimestamp.asStateFlow()

    private val _downloadTreeUri = MutableStateFlow(
        onboardingPrefs?.downloadTreeUri
    )
    val downloadTreeUri: StateFlow<String?> = _downloadTreeUri.asStateFlow()

    private val _autoScanMessage = MutableStateFlow<String?>(null)
    val autoScanMessage: StateFlow<String?> = _autoScanMessage.asStateFlow()

    private val _isImportBusy = MutableStateFlow(false)
    /**
     * Indica se una scansione SAF o importazione ZIP (manuale o silenziosa) è attualmente in corso.
     */
    val isImportBusy: StateFlow<Boolean> = _isImportBusy.asStateFlow()

    private val profileWriteMutex = Mutex()
    private var activeImportJob: Job? = null
    private var activeImportIsSilent: Boolean = false

    // --- Fase 3 & 4: Telemetria, Scraper e Gatekeeper Proxy ---

    private val _hasUsagePermission = MutableStateFlow(false)
    /**
     * Indica se l'utente ha concesso l'accesso ai dati di utilizzo (UsageStatsManager).
     */
    val hasUsagePermission: StateFlow<Boolean> = _hasUsagePermission.asStateFlow()

    private val _isAccessibilityEnabled = MutableStateFlow(false)
    /**
     * Indica se l'utente ha abilitato il servizio di accessibilità (InstagramScraperService).
     */
    val isAccessibilityEnabled: StateFlow<Boolean> = _isAccessibilityEnabled.asStateFlow()

    private val _hasNotificationPermission = MutableStateFlow(true)
    /**
     * Indica se l'app ha il permesso POST_NOTIFICATIONS (sempre true sotto Android 13).
     */
    val hasNotificationPermission: StateFlow<Boolean> = _hasNotificationPermission.asStateFlow()

    /**
     * Stato di configurazione completa (Setup Complete):
     * true SOLO SE sono soddisfatte tutte e 3 le condizioni:
     * a) Il database Room contiene almeno 1 interesse (interests.isNotEmpty()).
     * b) hasUsagePermission è true.
     * c) isAccessibilityEnabled è true.
     */
    val isSetupComplete: StateFlow<Boolean> = combine(
        interests,
        _hasUsagePermission,
        _isAccessibilityEnabled
    ) { list, usageOk, a11yOk ->
        list.isNotEmpty() && usageOk && a11yOk
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = false
    )

    private val _forceDashboardMode = MutableStateFlow(false)
    /**
     * Se true, forza la visualizzazione della Dashboard di Debug/Controllo
     * scavalcando il lancio automatico di Instagram (es. pulsante debug).
     */
    val forceDashboardMode: StateFlow<Boolean> = _forceDashboardMode.asStateFlow()

    /**
     * Imposta la modalità forzata Dashboard (Debug / Impostazioni).
     */
    fun setForceDashboardMode(force: Boolean) {
        _forceDashboardMode.value = force
    }

    private val _suppressProxyLaunch = MutableStateFlow(false)
    /**
     * Se true (es. tap su notifica promemoria ZIP o monitoraggio), apre la Dashboard
     * al posto di ProxyLaunchScreen solo quando il setup è già completo.
     */
    val suppressProxyLaunch: StateFlow<Boolean> = _suppressProxyLaunch.asStateFlow()

    fun setSuppressProxyLaunch(suppress: Boolean) {
        _suppressProxyLaunch.value = suppress
    }

    /**
     * Stato di esecuzione del Foreground Service di monitoraggio.
     */
    val isServiceRunning: StateFlow<Boolean> = ActiveSessionTracker.isServiceRunning

    /**
     * Package dell'applicazione attualmente aperta in primo piano se monitorata, null altrimenti.
     */
    val activePackage: StateFlow<String?> = ActiveSessionTracker.activePackage

    /**
     * Secondi trascorsi dall'avvio della sessione social attualmente in corso.
     */
    val activeSessionDurationSec: StateFlow<Long> = ActiveSessionTracker.activeSessionDurationSec

    // --- Metriche Live ActiveSessionTracker (Fase 4 - Scraper) ---

    val scrollCountInSession: StateFlow<Int> = ActiveSessionTracker.scrollCountInSession
    val activeClickCountInSession: StateFlow<Int> = ActiveSessionTracker.activeClickCountInSession
    val averageDwellTimeMs: StateFlow<Long> = ActiveSessionTracker.averageDwellTimeMs
    val isPassiveScrolling: StateFlow<Boolean> = ActiveSessionTracker.isPassiveScrolling
    val weightedScrollScore: StateFlow<Double> = ActiveSessionTracker.weightedScrollScore
    val preAlertThreshold: StateFlow<Int> = ActiveSessionTracker.preAlertThreshold
    val interventionThreshold: StateFlow<Int> = ActiveSessionTracker.interventionThreshold
    val interventionPhase: StateFlow<InterventionPhase> = ActiveSessionTracker.interventionPhase
    val lastCapturedSnippets: StateFlow<List<String>> = ActiveSessionTracker.lastCapturedSnippets

    fun setThresholds(preAlert: Int, intervention: Int) {
        onboardingPrefs?.setThresholds(preAlert, intervention)
        ActiveSessionTracker.setThresholds(preAlert, intervention)
    }

    fun launchInstagram(): Boolean {
        return usageStatsHelper?.launchOriginalInstagram() ?: false
    }

    fun isInstagramInstalled(): Boolean {
        return usageStatsHelper?.isInstagramInstalled() ?: false
    }

    /**
     * Flusso reattivo con tutte le sessioni registrate nel database Room.
     */
    val sessions: StateFlow<List<SessionMetricEntity>> = repository.getAllSessions()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    // --- Mind-Wandering AI (BYOK) & Telemetria Esiti ---

    private val geminiKeyStore: GeminiKeyStore? = appContext?.let { GeminiKeyStore(it) }

    private val _hasUserByokKey = MutableStateFlow(geminiKeyStore?.hasUserByokKey() ?: false)
    val hasUserByokKey: StateFlow<Boolean> = _hasUserByokKey.asStateFlow()

    private val _isGeminiConfigured = MutableStateFlow(geminiKeyStore?.isConfigured() ?: false)
    val isGeminiConfigured: StateFlow<Boolean> = _isGeminiConfigured.asStateFlow()

    val phrasePoolCounts: StateFlow<PhrasePoolCounts> = repository.cachedPhrases
        .map { list ->
            PhrasePoolCounts(
                day = list.count { it.timeSlot == "DAY" },
                night = list.count { it.timeSlot == "NIGHT" },
                any = list.count { it.timeSlot == "ANY" }
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = PhrasePoolCounts()
        )

    val interventionStats: StateFlow<InterventionStats> = repository.outcomeCounts
        .map { rows ->
            val byOutcome = rows.associate { it.outcome to it.count }
            InterventionStats(
                exitCount = byOutcome["EXIT"] ?: 0,
                continueCount = byOutcome["CONTINUE"] ?: 0,
                externalDismissCount = byOutcome["DISMISSED_EXTERNAL"] ?: 0
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = InterventionStats()
        )

    val phraseGenerationStatus: StateFlow<PhraseGenerationStatus> = (
        appContext?.let { ctx ->
            WorkManager.getInstance(ctx.applicationContext)
                .getWorkInfosForUniqueWorkFlow(PhrasePrefetchWorker.UNIQUE_WORK_NAME)
                .map { infos ->
                    val info = infos.firstOrNull()
                    if (info == null) {
                        PhraseGenerationStatus()
                    } else {
                        PhraseGenerationStatus(
                            workState = info.state,
                            resultStatus = info.outputData.getString(PhrasePrefetchWorker.KEY_STATUS),
                            rawError = info.outputData.getString(PhrasePrefetchWorker.KEY_ERROR),
                            runAttemptCount = info.runAttemptCount
                        )
                    }
                }
        } ?: flowOf(PhraseGenerationStatus())
        ).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = PhraseGenerationStatus()
        )

    val phraseWorkState: StateFlow<WorkInfo.State?> = phraseGenerationStatus
        .map { it.workState }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    fun saveGeminiApiKey(key: String) {
        val store = geminiKeyStore ?: return
        store.saveUserApiKey(key)
        _hasUserByokKey.value = store.hasUserByokKey()
        _isGeminiConfigured.value = store.isConfigured()
        if (store.isConfigured()) {
            triggerPhraseRefresh()
        }
    }

    fun clearGeminiApiKey() {
        val store = geminiKeyStore ?: return
        store.clearUserApiKey()
        _hasUserByokKey.value = store.hasUserByokKey()
        _isGeminiConfigured.value = store.isConfigured()
        appContext?.let { PhrasePrefetchWorker.cancelPending(it) }
    }

    fun triggerPhraseRefresh() {
        runCatching { android.util.Log.i(com.example.digitalwellbeign.data.remote.GeminiPhraseClient.LOG_TAG, "triggerPhraseRefresh() called (isGeminiConfigured=${_isGeminiConfigured.value})") }
        appContext?.let { PhrasePrefetchWorker.enqueueRefresh(it) }
    }

    init {
        onboardingPrefs?.let { prefs ->
            ActiveSessionTracker.setThresholds(prefs.preAlertThreshold, prefs.interventionThreshold)
        }
        refreshPermissions()
        reconcileInitialState()
    }

    /**
     * Riconciliazione one-shot non-escalating all'avvio sulla prima emissione reale di Room:
     * se Room è vuoto ma le preferenze indicano COMPLETED, riporta a NOT_REQUESTED.
     * Non promuove mai WAITING_EMAIL -> COMPLETED (gli interessi manuali restano in WAITING_EMAIL).
     */
    private fun reconcileInitialState() {
        viewModelScope.launch {
            val persisted = repository.allInterests.first()
            profileWriteMutex.withLock {
                if (persisted.isEmpty() && onboardingPrefs?.exportRequestStatus == ExportRequestStatus.COMPLETED) {
                    onboardingPrefs.resetStatus()
                }
            }
        }
    }

    /**
     * Verifica e aggiorna lo stato dei permessi di utilizzo e di accessibilità.
     */
    fun refreshPermissions() {
        _hasUsagePermission.value = usageStatsHelper?.hasUsageStatsPermission() ?: false
        _isAccessibilityEnabled.value = usageStatsHelper?.isAccessibilityServiceEnabled() ?: false
        _hasNotificationPermission.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext?.let { ctx ->
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } ?: true
        } else {
            true
        }
    }

    /**
     * Avvia la richiesta di export dati GDPR a Meta:
     * - Salva requestTimestamp
     * - Imposta stato a WAITING_EMAIL
     * - Schedula i promemoria WorkManager a 3h e 24h
     */
    fun startExportRequest(context: Context) {
        val now = System.currentTimeMillis()
        onboardingPrefs?.markRequestWaiting(now)
        _requestTimestamp.value = now
        ZipReminderWorker.scheduleReminders(context)
    }

    /**
     * Memorizza in modo persistente l'Uri della cartella selezionata dall'utente (es. Download).
     */
    fun setDownloadTreeUri(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
            // Ignora se i permessi sono già stati concessi o gestiti
        }
        val uriString = uri.toString()
        onboardingPrefs?.downloadTreeUri = uriString
        _downloadTreeUri.value = uriString
    }

    private data class AutoScanCandidate(
        val uri: Uri,
        val name: String,
        val signature: String
    )

    /**
     * Esegue la scansione automatica della cartella Download (o dell'albero autorizzato da downloadTreeUri)
     * alla ricerca dell'archivio instagram*.zip più recente.
     */
    fun scanAndAutoImportZip(context: Context, isSilent: Boolean = false) {
        val treeUriString = _downloadTreeUri.value
        if (treeUriString.isNullOrBlank()) {
            if (!isSilent) {
                _autoScanMessage.value = "Cartella Download non ancora configurata per l'auto-scan."
            }
            return
        }
        if (isSilent && (profileWriteMutex.isLocked || _isImportBusy.value)) {
            return
        }

        val previousSilentJob = if (!isSilent && activeImportIsSilent) activeImportJob else null
        _isImportBusy.value = true

        val job = viewModelScope.launch {
            try {
                previousSilentJob?.cancelAndJoin()
                val detector = ZipAutoDetector(context)
                val reqTimestamp = _requestTimestamp.value
                val candidate = withContext(Dispatchers.IO) {
                    val targetFile = detector.findLatestInstagramZip(Uri.parse(treeUriString), reqTimestamp)
                        ?: return@withContext null
                    val fileUri = targetFile.uri
                    val fileName = targetFile.name ?: "instagram.zip"
                    val sig = "$fileUri|${targetFile.lastModified()}|${targetFile.length()}"
                    AutoScanCandidate(uri = fileUri, name = fileName, signature = sig)
                }

                if (candidate != null) {
                    if (isSilent && candidate.signature == onboardingPrefs?.lastRejectedAutoScanSignature) {
                        return@launch
                    }
                    if (!isSilent) {
                        _autoScanMessage.value = "Trovato archivio: ${candidate.name}. Importazione in corso..."
                    }
                    executeGdprImport(
                        uri = candidate.uri,
                        isSilentAutoScan = isSilent,
                        autoScanSignature = candidate.signature
                    )
                } else {
                    if (!isSilent) {
                        _autoScanMessage.value = "Nessun nuovo archivio instagram-*.zip trovato in Download"
                    }
                }
            } finally {
                _isImportBusy.value = false
            }
        }
        activeImportJob = job
        activeImportIsSilent = isSilent
    }

    /**
     * Se l'utente è in stato WAITING_EMAIL e la cartella Download è configurata,
     * tenta una scansione silenziosa (chiamata tipicamente in onResume).
     */
    fun checkAndPerformSilentAutoScan(context: Context) {
        if (exportRequestStatus.value == ExportRequestStatus.WAITING_EMAIL && !_downloadTreeUri.value.isNullOrBlank()) {
            scanAndAutoImportZip(context, isSilent = true)
        }
    }

    /**
     * Resetta il messaggio informativo dell'auto-scan.
     */
    fun clearAutoScanMessage() {
        _autoScanMessage.value = null
    }

    /**
     * Mostra immediatamente la notifica promemoria per test debug.
     */
    fun triggerReminderDebug(context: Context) {
        ZipReminderWorker.showReminderNotification(context)
    }

    /**
     * Avvia il Foreground Service di monitoraggio in tempo reale.
     */
    fun startMonitoringService(context: Context) {
        UsageMonitorService.start(context)
    }

    /**
     * Avvia il Foreground Service di monitoraggio in tempo reale mantenendo l'utente
     * all'interno della Dashboard (imposta [forceDashboardMode] = true) per osservare
     * i contatori, lo stato dello scraper e le metriche senza alcun reindirizzamento.
     */
    fun startProxyMonitoring(context: Context) {
        _forceDashboardMode.value = true
        UsageMonitorService.start(context)
    }

    /**
     * Avvia il Foreground Service di monitoraggio (se non attivo), lancia immediatamente
     * l'applicazione originale di Instagram e chiude l'Activity tramite [onFinishActivity].
     */
    fun launchInstagramAndExit(context: Context, onFinishActivity: () -> Unit) {
        if (!ActiveSessionTracker.isServiceRunning.value) {
            UsageMonitorService.start(context)
        }
        usageStatsHelper?.launchOriginalInstagram()
        onFinishActivity()
    }

    /**
     * Interrompe il Foreground Service di monitoraggio.
     */
    fun stopMonitoringService(context: Context) {
        UsageMonitorService.stop(context)
    }

    /**
     * Cancella lo storico delle sessioni salvate nel database.
     */
    fun clearSessions() {
        viewModelScope.launch {
            repository.clearAllSessions()
        }
    }

    /**
     * Avvia in una coroutine l'importazione dell'archivio GDPR (.zip) dall'[uri] fornito con
     * coordinamento single-flight preemptible: le selezioni manuali annullano un eventuale auto-scan
     * silenzioso in corso, mentre gli auto-scan silenziosi cedono se un'importazione è già attiva.
     */
    fun importGdprZip(
        uri: Uri,
        isSilentAutoScan: Boolean = false,
        autoScanSignature: String? = null
    ) {
        if (isSilentAutoScan && (profileWriteMutex.isLocked || _isImportBusy.value)) {
            return
        }

        val previousSilentJob = if (!isSilentAutoScan && activeImportIsSilent) activeImportJob else null
        _isImportBusy.value = true

        val job = viewModelScope.launch {
            try {
                previousSilentJob?.cancelAndJoin()
                executeGdprImport(
                    uri = uri,
                    isSilentAutoScan = isSilentAutoScan,
                    autoScanSignature = autoScanSignature
                )
            } finally {
                _isImportBusy.value = false
            }
        }
        activeImportJob = job
        activeImportIsSilent = isSilentAutoScan
    }

    private suspend fun executeGdprImport(
        uri: Uri,
        isSilentAutoScan: Boolean,
        autoScanSignature: String?
    ) {
        profileWriteMutex.withLock {
            activeImportIsSilent = isSilentAutoScan
            if (!isSilentAutoScan) {
                _importState.value = ImportUiState.Loading
            }
            try {
                appContext?.let { PhrasePrefetchWorker.cancelPending(it) }
                when (val result = repository.importInterestsFromZip(uri)) {
                    is GdprImportResult.Success -> {
                        val visibleCount = result.interests.count {
                            it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
                        }
                        if (visibleCount > 0) {
                            withContext(NonCancellable) {
                                _importState.value = ImportUiState.Success(importedCount = visibleCount)
                                _autoScanMessage.value = null
                                onboardingPrefs?.markCompleted()
                                appContext?.let {
                                    ZipReminderWorker.cancelReminders(it)
                                    PhrasePrefetchWorker.enqueueRefresh(it)
                                }
                            }
                        } else if (isSilentAutoScan) {
                            if (autoScanSignature != null) {
                                onboardingPrefs?.lastRejectedAutoScanSignature = autoScanSignature
                            }
                            _autoScanMessage.value = null
                            _importState.value = ImportUiState.Idle
                        } else {
                            _autoScanMessage.value = null
                            _importState.value = ImportUiState.Error(
                                "Nessun interesse estratto dall'archivio selezionato."
                            )
                        }
                    }
                    is GdprImportResult.ArchiveTooLarge -> {
                        _autoScanMessage.value = null
                        if (isSilentAutoScan) {
                            if (autoScanSignature != null) {
                                onboardingPrefs?.lastRejectedAutoScanSignature = autoScanSignature
                            }
                            _importState.value = ImportUiState.Idle
                        } else {
                            _importState.value = ImportUiState.ArchiveTooLarge(
                                sizeBytes = result.sizeBytes,
                                limitBytes = result.limitBytes
                            )
                        }
                    }
                    is GdprImportResult.UnsupportedOrEmptyArchive -> {
                        _autoScanMessage.value = null
                        if (isSilentAutoScan) {
                            if (autoScanSignature != null) {
                                onboardingPrefs?.lastRejectedAutoScanSignature = autoScanSignature
                            }
                            _importState.value = ImportUiState.Idle
                        } else {
                            val msg = if (result.hasHtmlEntries) {
                                "L'archivio sembra essere in formato HTML. Richiedi un nuovo export da Instagram selezionando il formato JSON."
                            } else {
                                "Nessun dato di attività Instagram trovato nell'archivio selezionato."
                            }
                            _importState.value = ImportUiState.Error(msg)
                        }
                    }
                    is GdprImportResult.CorruptArchive -> {
                        _autoScanMessage.value = null
                        if (isSilentAutoScan) {
                            if (autoScanSignature != null) {
                                onboardingPrefs?.lastRejectedAutoScanSignature = autoScanSignature
                            }
                            _importState.value = ImportUiState.Idle
                        } else {
                            _importState.value = ImportUiState.Error(
                                "Archivio ZIP danneggiato o non valido. Riprova a scaricarlo da Instagram."
                            )
                        }
                    }
                    is GdprImportResult.InsufficientStorage -> {
                        _autoScanMessage.value = null
                        _importState.value = if (isSilentAutoScan) {
                            ImportUiState.Idle
                        } else {
                            ImportUiState.Error(
                                "Spazio di archiviazione insufficiente sul dispositivo per elaborare l'archivio."
                            )
                        }
                    }
                    is GdprImportResult.ReadError -> {
                        _autoScanMessage.value = null
                        _importState.value = if (isSilentAutoScan) {
                            ImportUiState.Idle
                        } else {
                            ImportUiState.Error(
                                "Impossibile leggere l'archivio selezionato. Riprova."
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _autoScanMessage.value = null
                _importState.value = if (isSilentAutoScan) {
                    ImportUiState.Idle
                } else {
                    ImportUiState.Error(
                        message = e.localizedMessage ?: "Errore durante l'importazione dell'archivio ZIP"
                    )
                }
            } finally {
                activeImportIsSilent = false
            }
        }
    }

    /**
     * Valida in modo sincrono e salva atomicamente i macro-interessi (2–10 in WAITING_EMAIL, 2–15 in COMPLETED),
     * preservando eventuali Luogo di Interesse, svuotando la cache frasi e accodando una sola rigenerazione completa.
     */
    fun saveMacroInterests(topics: List<String>): BatchValidationResult {
        val currentStatus = exportRequestStatus.value
        if (currentStatus == ExportRequestStatus.NOT_REQUESTED) {
            return BatchValidationResult.TooFew(ManualInterestValidator.MIN_INTERESTS)
        }
        val maxCount = if (currentStatus == ExportRequestStatus.COMPLETED) {
            InterestCompactor.MAX_MACRO_INTERESTS
        } else {
            ManualInterestValidator.MAX_MANUAL_INTERESTS
        }
        val validation = ManualInterestValidator.validateBatch(
            topics = topics,
            minCount = ManualInterestValidator.MIN_INTERESTS,
            maxCount = maxCount
        )
        if (validation !is BatchValidationResult.Valid) {
            return validation
        }

        val normalizedTopics = validation.normalizedTopics
        viewModelScope.launch {
            profileWriteMutex.withLock {
                // Evita di sovrascrivere un profilo appena importato se uno ZIP è stato completato nel frattempo
                if (currentStatus == ExportRequestStatus.WAITING_EMAIL &&
                    exportRequestStatus.value == ExportRequestStatus.COMPLETED
                ) {
                    return@withLock
                }
                appContext?.let { PhrasePrefetchWorker.cancelPending(it) }
                val now = System.currentTimeMillis()
                val entities = normalizedTopics.mapIndexed { index, topic ->
                    UserInterestEntity(
                        category = InterestCompactor.CATEGORY_MACRO_INTEREST,
                        topic = topic,
                        extractedAt = now - index
                    )
                }
                repository.replaceMacroInterestsAndClearPhrases(entities)
                appContext?.let { PhrasePrefetchWorker.enqueueRefresh(it) }
            }
        }
        return validation
    }

    /**
     * Ripristina lo stato di importazione a [ImportUiState.Idle].
     */
    fun resetImportState() {
        _importState.value = ImportUiState.Idle
    }

    /**
     * Inserisce interessi mock compattati nel database Room locale (solo BuildConfig.DEBUG).
     */
    fun insertMockInterests() {
        viewModelScope.launch {
            profileWriteMutex.withLock {
                appContext?.let { PhrasePrefetchWorker.cancelPending(it) }
                val now = System.currentTimeMillis()
                val mockList = listOf(
                    UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Ciclismo", extractedAt = now),
                    UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Fotografia", extractedAt = now - 1L),
                    UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Cucina", extractedAt = now - 2L),
                    UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "MTB", extractedAt = now - 3L),
                    UserInterestEntity(category = InterestCompactor.CATEGORY_LOCATION, topic = "Bologna", extractedAt = now - 4L)
                )
                withContext(NonCancellable) {
                    repository.replaceAllInterestsAndClearPhrases(mockList)
                    onboardingPrefs?.markCompleted()
                    appContext?.let {
                        ZipReminderWorker.cancelReminders(it)
                        PhrasePrefetchWorker.enqueueRefresh(it)
                    }
                }
            }
        }
    }

    /**
     * Svuota atomicamente la tabella degli interessi e la cache frasi nel database Room locale,
     * annulla eventuali import/worker/promemoria in coda e resetta lo stato a NOT_REQUESTED.
     */
    fun clearInterests() {
        val runningImport = activeImportJob
        viewModelScope.launch {
            runningImport?.cancelAndJoin()
            profileWriteMutex.withLock {
                appContext?.let {
                    PhrasePrefetchWorker.cancelPending(it)
                    ZipReminderWorker.cancelReminders(it)
                }
                withContext(NonCancellable) {
                    repository.clearAllInterestsAndCachedPhrases()
                    onboardingPrefs?.resetStatus()
                }
            }
        }
    }

    /**
     * Factory personalizzata per iniettare l'istanza del WellbeingRepository, dell'UsageStatsHelper
     * e dell'OnboardingPreferences nel MainViewModel.
     */
    class Factory(
        private val repository: WellbeingRepository,
        private val usageStatsHelper: UsageStatsHelper? = null,
        private val onboardingPrefs: OnboardingPreferences? = null,
        private val appContext: Context? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(repository, usageStatsHelper, onboardingPrefs, appContext) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
