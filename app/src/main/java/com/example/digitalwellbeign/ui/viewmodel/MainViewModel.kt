package com.example.digitalwellbeign.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.digitalwellbeign.data.local.SessionMetricEntity
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import com.example.digitalwellbeign.data.telemetry.ActiveSessionTracker
import com.example.digitalwellbeign.data.telemetry.UsageMonitorService
import com.example.digitalwellbeign.data.telemetry.UsageStatsHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Stati UI per il processo di importazione dell'archivio GDPR (.zip).
 */
sealed interface ImportUiState {
    data object Idle : ImportUiState
    data object Loading : ImportUiState
    data class Success(val importedCount: Int) : ImportUiState
    data class Error(val message: String) : ImportUiState
}

/**
 * ViewModel principale responsabile della gestione dello stato della dashboard,
 * dell'interazione con il WellbeingRepository e del controllo del modulo di telemetria.
 */
class MainViewModel(
    private val repository: WellbeingRepository,
    private val usageStatsHelper: UsageStatsHelper? = null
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
     * scavalcando il lancio automatico di Instagram (es. click su notifica o pulsante debug).
     */
    val forceDashboardMode: StateFlow<Boolean> = _forceDashboardMode.asStateFlow()

    /**
     * Imposta la modalità forzata Dashboard (Debug / Impostazioni).
     */
    fun setForceDashboardMode(force: Boolean) {
        _forceDashboardMode.value = force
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
    val scrollThresholdForIntervention: StateFlow<Int> = ActiveSessionTracker.scrollThresholdForIntervention
    val shouldTriggerWellbeingIntervention: StateFlow<Boolean> = ActiveSessionTracker.shouldTriggerWellbeingIntervention
    val lastCapturedSnippets: StateFlow<List<String>> = ActiveSessionTracker.lastCapturedSnippets

    fun setScrollThreshold(count: Int) {
        ActiveSessionTracker.setScrollThreshold(count)
    }

    fun consumeInterventionTrigger() {
        ActiveSessionTracker.consumeInterventionTrigger()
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

    init {
        refreshPermissions()
    }

    /**
     * Verifica e aggiorna lo stato dei permessi di utilizzo e di accessibilità.
     */
    fun refreshPermissions() {
        _hasUsagePermission.value = usageStatsHelper?.hasUsageStatsPermission() ?: false
        _isAccessibilityEnabled.value = usageStatsHelper?.isAccessibilityServiceEnabled() ?: false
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
     * Avvia in una coroutine l'importazione dell'archivio GDPR (.zip) dall'[uri] fornito.
     * Aggiorna lo stato in [ImportUiState.Loading], e poi in [ImportUiState.Success] o [ImportUiState.Error].
     */
    fun importGdprZip(uri: Uri) {
        viewModelScope.launch {
            _importState.value = ImportUiState.Loading
            try {
                val count = repository.importInterestsFromZip(uri)
                _importState.value = ImportUiState.Success(importedCount = count)
            } catch (e: Exception) {
                _importState.value = ImportUiState.Error(
                    message = e.localizedMessage ?: "Errore durante l'importazione dell'archivio ZIP"
                )
            }
        }
    }

    /**
     * Ripristina lo stato di importazione a [ImportUiState.Idle].
     */
    fun resetImportState() {
        _importState.value = ImportUiState.Idle
    }

    /**
     * Inserisce 3 interessi mock nel database Room locale per testare persistenza e reattività del Flow.
     */
    fun insertMockInterests() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val mockList = listOf(
                UserInterestEntity(category = "ads_interests", topic = "Mountain Bike", extractedAt = now),
                UserInterestEntity(category = "your_topics", topic = "Fotografia", extractedAt = now),
                UserInterestEntity(category = "ads_interests", topic = "Tecnologia", extractedAt = now)
            )
            repository.insertInterests(mockList)
        }
    }

    /**
     * Svuota la tabella degli interessi nel database Room locale.
     */
    fun clearInterests() {
        viewModelScope.launch {
            repository.clearAllInterests()
        }
    }

    /**
     * Factory personalizzata per iniettare l'istanza del WellbeingRepository e dell'UsageStatsHelper nel MainViewModel.
     */
    class Factory(
        private val repository: WellbeingRepository,
        private val usageStatsHelper: UsageStatsHelper? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(repository, usageStatsHelper) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}

