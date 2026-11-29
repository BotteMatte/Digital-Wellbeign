package com.example.digitalwellbeign.data.telemetry

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import com.example.digitalwellbeign.MainActivity
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.InterventionEventEntity
import com.example.digitalwellbeign.data.local.MindWanderingPhraseEntity
import com.example.digitalwellbeign.data.local.OnboardingPreferences
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.parser.InterestCompactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Servizio di accessibilità per lo scraping dinamico dei contenuti su Instagram,
 * la guardia di onboarding e la proiezione reattiva dell'overlay a due fasi
 * (vignettatura progressiva di pre-allerta + modale bloccante di intervento).
 */
class InstagramScraperService : AccessibilityService() {

    companion object {
        const val INSTAGRAM_PACKAGE = "com.instagram.android"

        private const val MIN_SCROLL_DEBOUNCE_MS = 400L
        private const val SAMPLING_THROTTLE_MS = 2500L
        private const val MAX_DEPTH = 12
        private const val GUARD_DEBOUNCE_MS = 3000L

        /**
         * Label UI e controlli standard di Instagram da scartare per estrarre solo topic/post reali.
         */
        private val STANDARD_UI_LABELS = setOf(
            "mi piace", "like", "likes", "non mi piace", "dislike",
            "commenta", "comment", "comments", "commenti",
            "condividi", "share", "invia", "send",
            "salva", "save", "salvato", "saved",
            "home", "reels", "reel", "cerca", "search",
            "esplora", "explore", "direct", "messaggi", "messages",
            "profilo", "profile", "post", "audio", "suono", "musica",
            "storia", "storie", "story", "stories",
            "segui", "follow", "segui già", "following", "seguiti", "follower", "followers",
            "chiudi", "close", "indietro", "back", "altro", "more", "opzioni", "options",
            "visualizzazioni", "views", "riproduzioni", "plays",
            "invia messaggio", "invia un messaggio", "elimina", "modifica"
        )

        private val PURE_NUMBER_REGEX = Regex("""^[\d\s.,kKmM]+$""")

        private val TIMESTAMP_REGEX = Regex(
            """^(?:\d+\s*(?:s|sec|m|min|h|ore?|d|g|gg|giorn[io]|sett|w|weeks?|mesi|months?|anni|years?|ago|fa)|\d+:\d+(?::\d+)?)$""",
            RegexOption.IGNORE_CASE
        )
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())

    private var overlayController: InstagramOverlayController? = null
    private var onboardingPrefs: OnboardingPreferences? = null
    private val phraseSelector = PhraseSelector()

    private var interestsObserverJob: Job? = null
    private var phrasesObserverJob: Job? = null
    private var stateObserverJob: Job? = null

    private var isScreenOffReceiverRegistered: Boolean = false
    private var isPackageFilterWide: Boolean = false

    @Volatile
    private var cachedMacroInterests: List<UserInterestEntity> = emptyList()

    @Volatile
    private var cachedLocations: List<UserInterestEntity> = emptyList()

    @Volatile
    private var cachedPhrases: List<MindWanderingPhraseEntity> = emptyList()

    @Volatile
    private var pinnedIntervention: PinnedInterventionState? = null

    private data class PinnedInterventionState(
        val phrase: SelectedPhrase,
        val shownAtElapsedMs: Long,
        val capturedSessionId: Long?,
        val capturedScore: Double,
        val outcomeLogged: AtomicBoolean = AtomicBoolean(false)
    )

    @Volatile
    private var isInstagramWindowFocused: Boolean = false

    private var lastScrollDebounceTimestamp: Long = 0L
    private var contentVisibleSinceTimestamp: Long = 0L
    private var lastSamplingTimestamp: Long = 0L
    private var lastGuardCheckTimestamp: Long = 0L
    private var hasVerifiedInterests: Boolean = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                isInstagramWindowFocused = false
                contentVisibleSinceTimestamp = 0L
                reconcileOverlay()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()

        val prefs = OnboardingPreferences(applicationContext)
        onboardingPrefs = prefs
        ActiveSessionTracker.setThresholds(prefs.preAlertThreshold, prefs.interventionThreshold)

        if (overlayController == null) {
            overlayController = InstagramOverlayController(this)
        }

        registerScreenOffReceiver()
        setPackageFilterWide(false)
        startStateObservers()
    }

    private fun registerScreenOffReceiver() {
        if (isScreenOffReceiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isScreenOffReceiverRegistered = true
        } catch (_: RuntimeException) {
            isScreenOffReceiverRegistered = false
        }
    }

    private fun unregisterScreenOffReceiver() {
        if (!isScreenOffReceiverRegistered) return
        isScreenOffReceiverRegistered = false
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver già deregistrato
        }
    }

    private fun startStateObservers() {
        interestsObserverJob?.cancel()
        interestsObserverJob = serviceScope.launch {
            try {
                AppDatabase.getDatabase(applicationContext)
                    .wellbeingDao()
                    .getAllInterests()
                    .collect { list ->
                        val locs = list.filter { it.category == InterestCompactor.CATEGORY_LOCATION }
                        val macros = list.filter {
                            it.category != InterestCompactor.CATEGORY_LOCATION &&
                                it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
                        }
                        cachedMacroInterests = macros
                        cachedLocations = locs
                        if (list.isNotEmpty()) {
                            hasVerifiedInterests = true
                        }
                    }
            } catch (_: Exception) {
                // Ignora errori di lettura DB durante il teardown
            }
        }

        phrasesObserverJob?.cancel()
        phrasesObserverJob = serviceScope.launch {
            try {
                AppDatabase.getDatabase(applicationContext)
                    .wellbeingDao()
                    .getAllCachedPhrases()
                    .collect { phrases ->
                        cachedPhrases = phrases
                    }
            } catch (_: Exception) {
                // Ignora errori di lettura DB durante il teardown
            }
        }

        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            combine(
                combine(
                    ActiveSessionTracker.isServiceRunning,
                    ActiveSessionTracker.isMonitoringPaused
                ) { running, paused -> running && !paused },
                ActiveSessionTracker.interventionPhase,
                ActiveSessionTracker.weightedScrollScore,
                ActiveSessionTracker.preAlertThreshold,
                ActiveSessionTracker.interventionThreshold
            ) { monitoringActive, phase, score, pre, inter ->
                OverlaySnapshot(monitoringActive, phase, score, pre, inter)
            }.collect {
                reconcileOverlay()
            }
        }
    }

    private data class OverlaySnapshot(
        val isServiceRunning: Boolean,
        val phase: InterventionPhase,
        val score: Double,
        val preAlert: Int,
        val intervention: Int
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val eventPkg = event.packageName?.toString() ?: return
        val now = System.currentTimeMillis()

        // 1. Gestione cambio finestra: ignora solo il nostro overlay non-Activity,
        //    altrimenti aggiorna focus Instagram e riconcilia subito l'overlay.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (eventPkg == packageName && event.className?.toString() != MainActivity::class.java.name) {
                return
            }

            val focusedOnInstagram = eventPkg == INSTAGRAM_PACKAGE && !isKeyguardLocked()
            isInstagramWindowFocused = focusedOnInstagram
            if (focusedOnInstagram) {
                if (contentVisibleSinceTimestamp == 0L) {
                    contentVisibleSinceTimestamp = now
                }
            } else {
                contentVisibleSinceTimestamp = 0L
            }
            reconcileOverlay()
        }

        // 2. Filtro incondizionato: nessun evento non-Instagram deve raggiungere guardia o scraper
        if (eventPkg != INSTAGRAM_PACKAGE) return

        // 3. Guardia su apertura diretta di Instagram
        checkDirectInstagramAccessGuard(now)

        // 4. Opera in sinergia con UsageMonitorService (rispetta anche lo stato di pausa)
        if (!ActiveSessionTracker.isServiceRunning.value || ActiveSessionTracker.isMonitoringPaused.value) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (now - lastScrollDebounceTimestamp >= MIN_SCROLL_DEBOUNCE_MS) {
                    ActiveSessionTracker.primeInstagramSessionIfNeeded()
                    val dwellMs = if (contentVisibleSinceTimestamp > 0L) {
                        (now - contentVisibleSinceTimestamp).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    lastScrollDebounceTimestamp = now
                    contentVisibleSinceTimestamp = now

                    if (!isInstagramWindowFocused && !isKeyguardLocked()) {
                        isInstagramWindowFocused = true
                    }

                    ActiveSessionTracker.recordScroll(now, dwellMs, INSTAGRAM_PACKAGE)
                    reconcileOverlay()
                }
                triggerThrottledSampling(now)
            }

            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                ActiveSessionTracker.recordActiveInteraction(now)
                triggerThrottledSampling(now)
            }

            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                triggerThrottledSampling(now)
            }
        }
    }

    /**
     * Proietta lo stato corrente `(focus && schermo attivo && servizio attivo, fase, punteggio, soglie)`
     * sul [InstagramOverlayController] e aggiorna dinamicamente lo scope `packageNames` del servizio.
     */
    private fun reconcileOverlay() {
        mainHandler.post {
            val controller = overlayController ?: return@post
            val canShowOverlay = isInstagramWindowFocused &&
                isScreenInteractive() &&
                !isKeyguardLocked() &&
                ActiveSessionTracker.isServiceRunning.value &&
                !ActiveSessionTracker.isMonitoringPaused.value

            val phase = ActiveSessionTracker.interventionPhase.value
            val score = ActiveSessionTracker.weightedScrollScore.value
            val pre = ActiveSessionTracker.preAlertThreshold.value
            val inter = ActiveSessionTracker.interventionThreshold.value

            if (phase != InterventionPhase.INTERVENTION) {
                commitExternalDismissIfPinned()
            }

            if (!canShowOverlay) {
                controller.dismissAll()
                setPackageFilterWide(false)
                return@post
            }

            when (phase) {
                InterventionPhase.NONE -> {
                    controller.dismissAll()
                    setPackageFilterWide(false)
                }

                InterventionPhase.PRE_ALERT -> {
                    val span = (inter - pre).coerceAtLeast(1).toDouble()
                    val progress = ((score - pre) / span).toFloat().coerceIn(0f, 1f)
                    controller.showOrUpdatePreAlert(progress)
                    setPackageFilterWide(controller.isOverlayAttached)
                }

                InterventionPhase.INTERVENTION -> {
                    val activePin = pinnedIntervention ?: run {
                        val selected = phraseSelector.select(
                            cachedPhrases = cachedPhrases,
                            macroInterests = cachedMacroInterests,
                            locations = cachedLocations
                        )
                        val pin = PinnedInterventionState(
                            phrase = selected,
                            shownAtElapsedMs = SystemClock.elapsedRealtime(),
                            capturedSessionId = ActiveSessionTracker.activeSessionId.value,
                            capturedScore = score
                        )
                        pinnedIntervention = pin
                        val phraseId = selected.phraseId
                        if (phraseId != null) {
                            val shownAt = System.currentTimeMillis()
                            serviceScope.launch {
                                runCatching {
                                    AppDatabase.getDatabase(applicationContext)
                                        .wellbeingDao()
                                        .markPhraseShown(phraseId, shownAt)
                                }
                            }
                        }
                        pin
                    }

                    controller.showIntervention(
                        resolvedPhraseText = activePin.phrase.text,
                        continueScrolls = inter,
                        onExitInstagram = { handleExitInstagramAction() },
                        onContinue = { handleContinueAction() }
                    )
                    setPackageFilterWide(controller.isOverlayAttached)
                }
            }
        }
    }

    private fun handleExitInstagramAction() {
        recordPinnedOutcome("EXIT")
        isInstagramWindowFocused = false
        contentVisibleSinceTimestamp = 0L
        ActiveSessionTracker.resetInterventionCycle()
        overlayController?.dismissAll()
        setPackageFilterWide(false)
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private fun handleContinueAction() {
        recordPinnedOutcome("CONTINUE")
        contentVisibleSinceTimestamp = System.currentTimeMillis()
        ActiveSessionTracker.resetInterventionCycle()
        overlayController?.dismissAll()
        setPackageFilterWide(false)
    }

    private fun commitExternalDismissIfPinned() {
        recordPinnedOutcome("DISMISSED_EXTERNAL")
    }

    private fun recordPinnedOutcome(outcome: String) {
        val pin = pinnedIntervention ?: return
        if (!pin.outcomeLogged.compareAndSet(false, true)) return
        pinnedIntervention = null

        val decisionMs = (SystemClock.elapsedRealtime() - pin.shownAtElapsedMs).coerceAtLeast(0L)
        val event = InterventionEventEntity(
            timestamp = System.currentTimeMillis(),
            sessionId = pin.capturedSessionId,
            outcome = outcome,
            phraseId = pin.phrase.phraseId,
            phraseSource = pin.phrase.phraseSource,
            timeSlot = pin.phrase.timeSlot,
            weightedScrollScore = pin.capturedScore,
            timeToDecisionMs = decisionMs
        )
        serviceScope.launch {
            withContext(NonCancellable) {
                runCatching {
                    AppDatabase.getDatabase(applicationContext)
                        .wellbeingDao()
                        .insertInterventionEvent(event)
                }
            }
        }
    }

    /**
     * Allarga dinamicamente `serviceInfo.packageNames = null` solo mentre un overlay è agganciato
     * per rilevare immediatamente il cambio app; ripristina `com.instagram.android` al distacco
     * evitando IPC cross-app quando il servizio è inattivo.
     */
    private fun setPackageFilterWide(wide: Boolean) {
        if (isPackageFilterWide == wide) return
        val info = try {
            serviceInfo
        } catch (_: RuntimeException) {
            null
        } ?: return

        info.packageNames = if (wide) null else arrayOf(INSTAGRAM_PACKAGE)
        try {
            serviceInfo = info
            isPackageFilterWide = wide
        } catch (_: RuntimeException) {
            // Ignora errori durante unbind del servizio
        }
    }

    private fun isScreenInteractive(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        return powerManager?.isInteractive ?: true
    }

    private fun isKeyguardLocked(): Boolean {
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return keyguardManager?.isKeyguardLocked ?: false
    }

    /**
     * Guardia per verificare se Instagram è stato aperto direttamente bypassando il nostro launcher.
     * Se il database Room è vuoto (0 interessi) e lo stato è NOT_REQUESTED, reindirizza a MainActivity.
     */
    private fun checkDirectInstagramAccessGuard(now: Long) {
        if (hasVerifiedInterests) return
        if (now - lastGuardCheckTimestamp < GUARD_DEBOUNCE_MS) return
        lastGuardCheckTimestamp = now

        serviceScope.launch {
            try {
                val database = AppDatabase.getDatabase(applicationContext)
                val count = database.wellbeingDao().getInterestsCount()
                if (count > 0) {
                    hasVerifiedInterests = true
                } else {
                    val prefs = onboardingPrefs ?: OnboardingPreferences(applicationContext)
                    if (prefs.exportRequestStatus == ExportRequestStatus.NOT_REQUESTED) {
                        val guardIntent = Intent(applicationContext, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            putExtra("OPEN_DASHBOARD_DIRECTLY", false)
                        }
                        startActivity(guardIntent)
                    }
                }
            } catch (_: Exception) {
                // Ignora errori di accesso al DB
            }
        }
    }

    private fun triggerThrottledSampling(now: Long) {
        if (now - lastSamplingTimestamp >= SAMPLING_THROTTLE_MS) {
            lastSamplingTimestamp = now
            sampleScreenContent()
        }
    }

    private fun sampleScreenContent() {
        val rootNode = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return

        val snippets = mutableListOf<String>()
        try {
            traverseNode(rootNode, 0, snippets)
        } catch (_: Exception) {
            // Ignora eccezioni concorrenti durante l'esplorazione dell'albero di viste
        }

        if (snippets.isNotEmpty()) {
            ActiveSessionTracker.addCapturedSnippets(snippets)
        }
    }

    private fun traverseNode(node: AccessibilityNodeInfo?, depth: Int, collector: MutableList<String>) {
        if (node == null || depth > MAX_DEPTH || collector.size >= 12) return

        val text = node.text?.toString()?.trim()
        if (!text.isNullOrBlank() && isValidSnippet(text) && text !in collector) {
            collector.add(text)
        }

        val desc = node.contentDescription?.toString()?.trim()
        if (!desc.isNullOrBlank() && isValidSnippet(desc) && desc !in collector) {
            collector.add(desc)
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            if (child != null) {
                traverseNode(child, depth + 1, collector)
            }
        }
    }

    private fun isValidSnippet(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length < 3 || trimmed.length > 200) return false
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) return false
        if (!trimmed.any { it.isLetter() || it == '#' || it == '@' }) return false

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in STANDARD_UI_LABELS) return false
        if (PURE_NUMBER_REGEX.matches(trimmed)) return false
        if (TIMESTAMP_REGEX.matches(trimmed)) return false

        return true
    }

    override fun onInterrupt() {
        // Callback obbligatorio per AccessibilityService; non rimuove gli overlay visivi
    }

    override fun onUnbind(intent: Intent?): Boolean {
        commitExternalDismissIfPinned()
        isInstagramWindowFocused = false
        contentVisibleSinceTimestamp = 0L
        overlayController?.dismissAll()
        setPackageFilterWide(false)
        unregisterScreenOffReceiver()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        commitExternalDismissIfPinned()
        isInstagramWindowFocused = false
        contentVisibleSinceTimestamp = 0L
        overlayController?.dismissAll()
        setPackageFilterWide(false)
        unregisterScreenOffReceiver()
        serviceScope.cancel()
        super.onDestroy()
    }
}
