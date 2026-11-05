package com.example.digitalwellbeign.data.telemetry

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Servizio di accessibilità per lo scraping dinamico e non intrusivo dei contenuti visualizzati su Instagram.
 * Campiona i testi e gli hashtag dallo schermo in modo throttled ed estrae le metriche di interazione
 * (frequenza di scroll, click, dwell time medio e doomscrolling passivo).
 */
class InstagramScraperService : AccessibilityService() {

    companion object {
        const val INSTAGRAM_PACKAGE = "com.instagram.android"
        private const val MIN_SCROLL_DEBOUNCE_MS = 400L
        private const val SAMPLING_THROTTLE_MS = 2500L
        private const val MAX_DEPTH = 12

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

    private var lastScrollEventTimestamp: Long = 0L
    private var lastSamplingTimestamp: Long = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // 1. Verifica duty-cycling con ActiveSessionTracker e filtro package Instagram
        val eventPkg = event.packageName?.toString() ?: return
        if (eventPkg != INSTAGRAM_PACKAGE) return

        // Opera in sinergia: se il monitoraggio non è attivo, risparmia CPU e batteria
        if (!ActiveSessionTracker.isServiceRunning.value) return

        val now = System.currentTimeMillis()

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                // Debounce minimo di 400ms per non contare micro-scroll dello stesso swipe
                if (now - lastScrollEventTimestamp >= MIN_SCROLL_DEBOUNCE_MS) {
                    val dwellMs = if (lastScrollEventTimestamp > 0L) now - lastScrollEventTimestamp else 0L
                    lastScrollEventTimestamp = now
                    ActiveSessionTracker.recordScroll(now, dwellMs)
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
}
