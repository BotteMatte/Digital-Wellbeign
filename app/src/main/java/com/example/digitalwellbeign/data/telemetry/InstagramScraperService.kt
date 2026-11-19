package com.example.digitalwellbeign.data.telemetry

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.digitalwellbeign.MainActivity
import com.example.digitalwellbeign.R
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.OnboardingPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Servizio di accessibilità per lo scraping dinamico e non intrusivo dei contenuti visualizzati su Instagram.
 * Campiona i testi e gli hashtag dallo schermo in modo throttled ed estrae le metriche di interazione
 * (frequenza di scroll, click, dwell time medio e doomscrolling passivo).
 * Funge inoltre da guardia contro l'apertura non configurata dell'app e attiva le notifiche/toast di intervento.
 */
class InstagramScraperService : AccessibilityService() {

    companion object {
        const val INSTAGRAM_PACKAGE = "com.instagram.android"
        const val INTERVENTION_CHANNEL_ID = "digital_wellbeing_intervention_channel"
        const val INTERVENTION_NOTIFICATION_ID = 3001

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

        /**
         * Regex per identificare contatori numerici o metriche pure (es. 1.234, 15k, 4.2M).
         */
        private val PURE_NUMBER_REGEX = Regex("""^[\d\s.,kKmM]+$""")

        /**
         * Regex per identificare indicazioni temporali relative (es. 1 h, 2m, 3 giorni fa).
         */
        private val TIMESTAMP_REGEX = Regex(
            """^(?:\d+\s*(?:s|sec|m|min|h|ore?|d|g|gg|giorn[io]|sett|w|weeks?|mesi|months?|anni|years?|ago|fa)|\d+:\d+(?::\d+)?)$""",
            RegexOption.IGNORE_CASE
        )
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lastScrollEventTimestamp: Long = 0L
    private var lastSamplingTimestamp: Long = 0L
    private var lastGuardCheckTimestamp: Long = 0L
    private var hasVerifiedInterests: Boolean = false

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // 1. Filtro package Instagram
        val eventPkg = event.packageName?.toString() ?: return
        if (eventPkg != INSTAGRAM_PACKAGE) return

        val now = System.currentTimeMillis()

        // 2. Guardia su apertura diretta di Instagram:
        // Se com.instagram.android è andato in primo piano, verifichiamo in modo asincrono e leggero
        // se il database Room (WellbeingDao) contiene interessi (> 0).
        // Se il DB è vuoto, reindirizziamo subito l'utente su MainActivity per completare il setup.
        checkDirectInstagramAccessGuard(now)

        // 3. Opera in sinergia: se il monitoraggio non è attivo, risparmia CPU e batteria
        if (!ActiveSessionTracker.isServiceRunning.value) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                // Debounce minimo di 400ms per non contare micro-scroll dello stesso swipe
                if (now - lastScrollEventTimestamp >= MIN_SCROLL_DEBOUNCE_MS) {
                    val dwellMs = if (lastScrollEventTimestamp > 0L) now - lastScrollEventTimestamp else 0L
                    lastScrollEventTimestamp = now
                    ActiveSessionTracker.recordScroll(now, dwellMs)
                    checkAndHandleInterventionTrigger()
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
     * Guardia per verificare se Instagram è stato aperto direttamente bypassando il nostro launcher.
     * Se il database Room è vuoto (0 interessi) e lo stato è NOT_REQUESTED, reindirizza l'utente a MainActivity
     * per obbligarlo a richiedere i dati o caricare il file .zip.
     * Se invece lo stato è WAITING_EMAIL (Grace Period), non rimanda forzatamente l'utente alla schermata di blocco,
     * consentendogli di utilizzare Instagram mentre attende l'email da Meta.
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
                    val prefs = OnboardingPreferences(applicationContext)
                    // Lascia il blocco attivo solo quando lo stato è NOT_REQUESTED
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

    /**
     * Verifica se è scattato il trigger di intervento Digital Wellbeing al superamento della soglia di scroll.
     * Mostra un Toast e una notifica ad alta priorità, consumando il trigger.
     */
    private fun checkAndHandleInterventionTrigger() {
        if (ActiveSessionTracker.shouldTriggerWellbeingIntervention.value) {
            val threshold = ActiveSessionTracker.scrollThresholdForIntervention.value
            ActiveSessionTracker.consumeInterventionTrigger()

            val alertMessage = "Soglia di $threshold scroll raggiunta! [Qui scatterà il servizio di Digital Wellbeing]"

            // 1. Mostra Toast immediato sopra lo schermo di Instagram
            mainHandler.post {
                Toast.makeText(applicationContext, alertMessage, Toast.LENGTH_LONG).show()
            }

            // 2. Mostra notifica Heads-Up ad alta priorità
            showInterventionNotification(alertMessage)
        }
    }

    /**
     * Visualizza una notifica ad alta priorità per avvisare l'utente del superamento della soglia.
     */
    private fun showInterventionNotification(message: String) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                INTERVENTION_CHANNEL_ID,
                "Interventi Digital Wellbeing",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifiche di avviso al superamento della soglia di scroll su Instagram"
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("OPEN_DASHBOARD_DIRECTLY", true)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            1001,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, INTERVENTION_CHANNEL_ID)
            .setContentTitle("Digital Wellbeing Research")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        notificationManager.notify(INTERVENTION_NOTIFICATION_ID, notification)
    }

    /**
     * Esegue il campionamento della schermata al massimo una volta ogni 2500ms.
     */
    private fun triggerThrottledSampling(now: Long) {
        if (now - lastSamplingTimestamp >= SAMPLING_THROTTLE_MS) {
            lastSamplingTimestamp = now
            sampleScreenContent()
        }
    }

    /**
     * Esplora l'albero delle viste [rootInActiveWindow] fino a profondità 12,
     * estraendo testi, didascalie o hashtag significativi.
     */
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
            // Ignora eventuali eccezioni durante l'esplorazione concorrente dell'albero di viste
        }

        if (snippets.isNotEmpty()) {
            ActiveSessionTracker.addCapturedSnippets(snippets)
        }
    }

    /**
     * Visita ricorsiva dell'albero delle viste con limite di profondità.
     */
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

    /**
     * Filtra etichette di navigazione, pulsanti generici, numeri e timestamp,
     * trattenendo solo testi e hashtag con potenziale valore semantico.
     */
    private fun isValidSnippet(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length < 3 || trimmed.length > 200) return false
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) return false

        // Deve contenere almeno una lettera o un hashtag/mention
        if (!trimmed.any { it.isLetter() || it == '#' || it == '@' }) return false

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in STANDARD_UI_LABELS) return false

        if (PURE_NUMBER_REGEX.matches(trimmed)) return false
        if (TIMESTAMP_REGEX.matches(trimmed)) return false

        return true
    }

    override fun onInterrupt() {
        // Callback obbligatorio per AccessibilityService
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}

