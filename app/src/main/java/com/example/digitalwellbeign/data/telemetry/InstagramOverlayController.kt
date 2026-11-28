package com.example.digitalwellbeign.data.telemetry

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/**
 * Controller dedicato al ciclo di vita degli overlay `TYPE_ACCESSIBILITY_OVERLAY` su Instagram:
 * - Fase 1 (Pre-allerta): [EdgeVignetteView] non interattiva ai bordi dello schermo.
 * - Fase 2 (Intervento): modale bloccante con blur nativo Android 12+ (fallback scrim scuro),
 *   blocco del tasto/gesto Indietro su API 26–36, frase di positive mind-wandering in [ScrollView],
 *   pulsante immediato `"Esco da Instagram"` e frizione singola (2.5 s press-and-hold monotonico,
 *   o countdown 2.5 s + tap standard per TalkBack/click accessibile) su `"Continua"`.
 */
class InstagramOverlayController(
    private val service: AccessibilityService
) {

    companion object {
        private const val PRE_ALERT_MIN_BLUR_RADIUS_PX = 20
        private const val PRE_ALERT_MAX_BLUR_RADIUS_PX = 45
        private const val BLUR_BEHIND_RADIUS_PX = 80
        private const val BLUR_TINT_COLOR = 0x80000000.toInt()
        private const val FALLBACK_SCRIM_COLOR = 0xD9000000.toInt()
        private const val CARD_BG_COLOR = 0xFF1E1E24.toInt()
        private const val PRIMARY_BUTTON_COLOR = 0xFFD32F2F.toInt()
        private const val SECONDARY_BUTTON_COLOR = 0xFF37474F.toInt()
        private const val SECONDARY_BUTTON_FILL_COLOR = 0xFF546E7A.toInt()
        private const val TEXT_PHRASE_COLOR = 0xFFF5F5F7.toInt()
        private const val TEXT_SUBTITLE_COLOR = 0xFFB0BEC5.toInt()
        private const val TICK_INTERVAL_MS = 50L
        private const val MAX_CLIP_LEVEL = 10_000
    }

    private val windowManager: WindowManager by lazy {
        service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }
    private val accessibilityManager: AccessibilityManager? by lazy {
        service.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var preAlertView: EdgeVignetteView? = null
    private var preAlertParams: WindowManager.LayoutParams? = null
    private var lastPreAlertBlurRadius: Int = -1
    private var interventionView: View? = null
    private var activeCleanup: (() -> Unit)? = null

    val isOverlayAttached: Boolean
        get() = preAlertView != null || interventionView != null

    /**
     * Mostra o aggiorna la vignettatura + blur progressivo di Fase 1 (Pre-allerta),
     * rimuovendo eventuali modali di Fase 2.
     */
    fun showOrUpdatePreAlert(progress: Float) {
        runOnMainThread {
            detachInterventionLocked()

            val clampedProgress = progress.coerceIn(0f, 1f)
            val useNativeBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                windowManager.isCrossWindowBlurEnabled
            val targetBlurRadius = (
                PRE_ALERT_MIN_BLUR_RADIUS_PX +
                    (PRE_ALERT_MAX_BLUR_RADIUS_PX - PRE_ALERT_MIN_BLUR_RADIUS_PX) * clampedProgress
                ).toInt()

            val existing = preAlertView
            val existingParams = preAlertParams
            if (existing != null && existingParams != null) {
                existing.updateProgress(clampedProgress)
                if (useNativeBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    kotlin.math.abs(targetBlurRadius - lastPreAlertBlurRadius) >= 2
                ) {
                    existingParams.blurBehindRadius = targetBlurRadius
                    try {
                        windowManager.updateViewLayout(existing, existingParams)
                        lastPreAlertBlurRadius = targetBlurRadius
                    } catch (_: RuntimeException) {
                        // Ignora errori di layout update se la view si sta scollegando
                    }
                }
                return@runOnMainThread
            }

            val vignette = EdgeVignetteView(service).apply {
                updateProgress(clampedProgress)
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                applyCutoutMode(this)
                if (useNativeBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    @Suppress("DEPRECATION")
                    flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    blurBehindRadius = targetBlurRadius
                }
            }

            try {
                windowManager.addView(vignette, params)
                preAlertView = vignette
                preAlertParams = params
                lastPreAlertBlurRadius = if (useNativeBlur) targetBlurRadius else -1
            } catch (_: RuntimeException) {
                preAlertView = null
                preAlertParams = null
                lastPreAlertBlurRadius = -1
            }
        }
    }

    /**
     * Mostra la modale bloccante di Fase 2 (Intervento), rimuovendo la vignettatura di Fase 1.
     * Idempotente se la modale è già visibile.
     */
    fun showIntervention(
        resolvedPhraseText: String,
        continueScrolls: Int,
        onExitInstagram: () -> Unit,
        onContinue: () -> Unit
    ) {
        runOnMainThread {
            detachPreAlertLocked()
            if (interventionView != null) return@runOnMainThread

            val useNativeBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                windowManager.isCrossWindowBlurEnabled

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                applyCutoutMode(this)
                if (useNativeBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    @Suppress("DEPRECATION")
                    flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    blurBehindRadius = BLUR_BEHIND_RADIUS_PX
                }
            }

            val root = buildInterventionView(
                useNativeBlur = useNativeBlur,
                resolvedPhraseText = resolvedPhraseText,
                continueScrolls = continueScrolls,
                onExitInstagram = onExitInstagram,
                onContinue = onContinue
            )

            try {
                windowManager.addView(root, params)
                interventionView = root
                root.requestFocus()
            } catch (_: RuntimeException) {
                activeCleanup?.invoke()
                activeCleanup = null
                interventionView = null
            }
        }
    }

    /**
     * Rimuove in modo idempotente qualsiasi overlay (Fase 1 o Fase 2) attualmente agganciato.
     */
    fun dismissAll() {
        runOnMainThread {
            detachPreAlertLocked()
            detachInterventionLocked()
        }
    }

    private fun detachPreAlertLocked() {
        val view = preAlertView ?: return
        preAlertView = null
        preAlertParams = null
        lastPreAlertBlurRadius = -1
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: IllegalArgumentException) {
            // View già scollegata dal WindowManager
        } catch (_: RuntimeException) {
            // Teardown sicuro su unbind/process kill
        }
    }

    private fun detachInterventionLocked() {
        activeCleanup?.invoke()
        activeCleanup = null
        val view = interventionView ?: return
        interventionView = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: IllegalArgumentException) {
            // View già scollegata dal WindowManager
        } catch (_: RuntimeException) {
            // Teardown sicuro su unbind/process kill
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildInterventionView(
        useNativeBlur: Boolean,
        resolvedPhraseText: String,
        continueScrolls: Int,
        onExitInstagram: () -> Unit,
        onContinue: () -> Unit
    ): View {
        val actionFired = AtomicBoolean(false)
        val holdController = HoldToContinueController(HoldToContinueController.HOLD_DURATION_MS)
        var progressAnimator: ValueAnimator? = null
        var tickRunnable: Runnable? = null
        var lastAnnouncedSec = -1

        val cancelTimersAndAnimators: () -> Unit = {
            tickRunnable?.let { mainHandler.removeCallbacks(it) }
            tickRunnable = null
            progressAnimator?.cancel()
            progressAnimator = null
        }
        activeCleanup = cancelTimersAndAnimators

        val root = InterventionRootFrameLayout(service, onDetachCleanup = cancelTimersAndAnimators).apply {
            setBackgroundColor(if (useNativeBlur) BLUR_TINT_COLOR else FALLBACK_SCRIM_COLOR)
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
        }

        val baseHorizontalPadding = dp(24)
        val baseVerticalPadding = dp(24)
        root.setPadding(
            baseHorizontalPadding,
            baseVerticalPadding,
            baseHorizontalPadding,
            baseVerticalPadding
        )

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(
                baseHorizontalPadding + safe.left,
                baseVerticalPadding + safe.top,
                baseHorizontalPadding + safe.right,
                baseVerticalPadding + safe.bottom
            )
            insets
        }

        val scrollView = ScrollView(service).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = dp(24)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(CARD_BG_COLOR)
            }
            elevation = dp(12).toFloat()
        }

        val titleView = TextView(service).apply {
            text = "Pausa Digital Wellbeing"
            setTextColor(TEXT_SUBTITLE_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val phraseView = TextView(service).apply {
            text = resolvedPhraseText
            setTextColor(TEXT_PHRASE_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1.05f)
        }

        val exitButton = createStyledButton(
            label = "Esco da Instagram",
            backgroundColor = PRIMARY_BUTTON_COLOR
        ) {
            if (actionFired.compareAndSet(false, true)) {
                cancelTimersAndAnimators()
                onExitInstagram()
            }
        }

        val holdDefaultLabel = "Tieni premuto per continuare (+$continueScrolls scroll)"
        val cornerPx = dp(12).toFloat()
        val baseDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(SECONDARY_BUTTON_COLOR)
        }
        val fillShape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(SECONDARY_BUTTON_FILL_COLOR)
        }
        val clipFillDrawable = ClipDrawable(fillShape, Gravity.START, ClipDrawable.HORIZONTAL).apply {
            level = 0
        }
        val continueBg = LayerDrawable(arrayOf(baseDrawable, clipFillDrawable))

        val isTouchExploration = accessibilityManager?.isTouchExplorationEnabled == true

        val continueButton = Button(service).apply {
            text = if (isTouchExploration) "Attendi 3s per continuare..." else holdDefaultLabel
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            val vPad = dp(12)
            val hPad = dp(16)
            setPadding(hPad, vPad, hPad, vPad)
            background = continueBg
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

        fun fireContinueOnce() {
            if (actionFired.compareAndSet(false, true)) {
                cancelTimersAndAnimators()
                onContinue()
            }
        }

        fun resetHoldVisuals() {
            cancelTimersAndAnimators()
            holdController.onPressReleaseOrCancel()
            clipFillDrawable.level = 0
            continueButton.text = holdDefaultLabel
        }

        fun startAssistiveCountdown() {
            cancelTimersAndAnimators()
            holdController.onAssistiveStart(SystemClock.uptimeMillis())
            lastAnnouncedSec = -1

            val runnable = object : Runnable {
                override fun run() {
                    if (actionFired.get()) return
                    when (val state = holdController.onTick(SystemClock.uptimeMillis())) {
                        is HoldToContinueController.HoldUiState.Countdown -> {
                            val sec = ceil(state.remainingMs / 1000.0).toInt().coerceAtLeast(1)
                            val frac = 1f - (state.remainingMs.toFloat() / HoldToContinueController.HOLD_DURATION_MS.toFloat())
                            clipFillDrawable.level = (frac * MAX_CLIP_LEVEL).toInt().coerceIn(0, MAX_CLIP_LEVEL)
                            if (sec != lastAnnouncedSec) {
                                lastAnnouncedSec = sec
                                continueButton.text = "Attendi ${sec}s per continuare..."
                            }
                            mainHandler.postDelayed(this, TICK_INTERVAL_MS)
                        }
                        is HoldToContinueController.HoldUiState.ReadyTap -> {
                            clipFillDrawable.level = MAX_CLIP_LEVEL
                            continueButton.text = "Tocca per continuare (+$continueScrolls scroll)"
                            tickRunnable = null
                        }
                        is HoldToContinueController.HoldUiState.Completed -> {
                            fireContinueOnce()
                        }
                        else -> {
                            tickRunnable = null
                        }
                    }
                }
            }
            tickRunnable = runnable
            mainHandler.post(runnable)
        }

        if (isTouchExploration) {
            startAssistiveCountdown()
        }

        // Standard click / TalkBack / Switch Access / Voice Access / Keyboard activation path
        continueButton.setOnClickListener {
            if (actionFired.get()) return@setOnClickListener
            val state = holdController.onAssistiveTap(SystemClock.uptimeMillis())
            when (state) {
                is HoldToContinueController.HoldUiState.Completed -> fireContinueOnce()
                is HoldToContinueController.HoldUiState.Countdown -> {
                    if (tickRunnable == null) {
                        startAssistiveCountdown()
                    }
                }
                else -> Unit
            }
        }

        // Standard touch press-and-hold path (bypassed when TalkBack touch exploration is active)
        continueButton.setOnTouchListener { v, event ->
            if (accessibilityManager?.isTouchExplorationEnabled == true) {
                return@setOnTouchListener false
            }
            if (actionFired.get()) return@setOnTouchListener true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    cancelTimersAndAnimators()
                    holdController.onPressDown(SystemClock.uptimeMillis())
                    continueButton.text = "Continua a tenere premuto..."

                    // Visual-only smooth fill; completion is strictly gated by monotonic uptimeMillis
                    progressAnimator = ValueAnimator.ofInt(0, MAX_CLIP_LEVEL).apply {
                        duration = HoldToContinueController.HOLD_DURATION_MS
                        addUpdateListener { anim ->
                            if (holdController.currentState is HoldToContinueController.HoldUiState.Holding) {
                                clipFillDrawable.level = anim.animatedValue as Int
                            }
                        }
                        start()
                    }

                    val runnable = object : Runnable {
                        override fun run() {
                            if (actionFired.get()) return
                            when (val st = holdController.onTick(SystemClock.uptimeMillis())) {
                                is HoldToContinueController.HoldUiState.Completed -> {
                                    clipFillDrawable.level = MAX_CLIP_LEVEL
                                    v.parent?.requestDisallowInterceptTouchEvent(false)
                                    fireContinueOnce()
                                }
                                is HoldToContinueController.HoldUiState.Holding -> {
                                    // Keep progress accurate even when ANIMATOR_DURATION_SCALE == 0
                                    clipFillDrawable.level = (st.progress * MAX_CLIP_LEVEL).toInt().coerceIn(0, MAX_CLIP_LEVEL)
                                    mainHandler.postDelayed(this, TICK_INTERVAL_MS)
                                }
                                else -> {
                                    tickRunnable = null
                                }
                            }
                        }
                    }
                    tickRunnable = runnable
                    mainHandler.postDelayed(runnable, TICK_INTERVAL_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val inside = event.x in 0f..v.width.toFloat() && event.y in 0f..v.height.toFloat()
                    if (!inside && holdController.currentState is HoldToContinueController.HoldUiState.Holding) {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        resetHoldVisuals()
                    }
                    true
                }

                MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (holdController.currentState is HoldToContinueController.HoldUiState.Holding) {
                        resetHoldVisuals()
                    }
                    true
                }

                else -> false
            }
        }

        card.addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            phraseView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(24)
            }
        )
        card.addView(
            exitButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            continueButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
        )

        scrollView.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        root.addView(
            scrollView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        return root
    }

    private fun createStyledButton(
        label: String,
        backgroundColor: Int,
        onClick: () -> Unit
    ): Button {
        return Button(service).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            val vPad = dp(12)
            val hPad = dp(16)
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(backgroundColor)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun applyCutoutMode(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            service.resources.displayMetrics
        ).toInt()

    /**
     * Contenitore radice della modale che blocca il tasto/gesto Indietro su API 26–36
     * e garantisce la cancellazione di timer/animator su `onDetachedFromWindow`.
     */
    private class InterventionRootFrameLayout(
        context: Context,
        private val onDetachCleanup: () -> Unit
    ) : FrameLayout(context) {

        private var backInvokedCallback: OnBackInvokedCallback? = null

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            requestFocus()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val callback = OnBackInvokedCallback {
                    // Consuma il gesto Predictive Back finché l'utente non sceglie un pulsante
                }
                backInvokedCallback = callback
                findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    callback
                )
            }
        }

        override fun onDetachedFromWindow() {
            onDetachCleanup()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                backInvokedCallback?.let { callback ->
                    findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback)
                }
                backInvokedCallback = null
            }
            super.onDetachedFromWindow()
        }
    }
}
