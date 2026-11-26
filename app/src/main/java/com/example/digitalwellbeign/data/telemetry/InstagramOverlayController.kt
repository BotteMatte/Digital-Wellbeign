package com.example.digitalwellbeign.data.telemetry

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.digitalwellbeign.data.local.UserInterestEntity

/**
 * Controller dedicato al ciclo di vita degli overlay `TYPE_ACCESSIBILITY_OVERLAY` su Instagram:
 * - Fase 1 (Pre-allerta): [EdgeVignetteView] non interattiva ai bordi dello schermo.
 * - Fase 2 (Intervento): modale bloccante con blur nativo Android 12+ (fallback scrim scuro),
 *   blocco del tasto/gesto Indietro su API 26–36, prompt calibrato sul top interest e bottoni di scelta.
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
        private const val TEXT_SECONDARY_COLOR = 0xFFE0E0E0.toInt()
        private const val LOCATION_CATEGORY = "Luogo di Interesse"
    }

    private val windowManager: WindowManager by lazy {
        service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var preAlertView: EdgeVignetteView? = null
    private var preAlertParams: WindowManager.LayoutParams? = null
    private var lastPreAlertBlurRadius: Int = -1
    private var interventionView: View? = null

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
        topInterest: UserInterestEntity?,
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
                topInterest = topInterest,
                continueScrolls = continueScrolls,
                onExitInstagram = onExitInstagram,
                onContinue = onContinue
            )

            try {
                windowManager.addView(root, params)
                interventionView = root
                root.requestFocus()
            } catch (_: RuntimeException) {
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

    private fun buildInterventionView(
        useNativeBlur: Boolean,
        topInterest: UserInterestEntity?,
        continueScrolls: Int,
        onExitInstagram: () -> Unit,
        onContinue: () -> Unit
    ): View {
        val root = InterventionRootFrameLayout(service).apply {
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
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val bodyText = when {
            topInterest == null ->
                "Stai scorrendo da un po'. Vuoi prenderti una pausa da Instagram?"
            topInterest.category == LOCATION_CATEGORY ->
                "Stai scorrendo molto: che ne dici di una pausa o un'attività legata a ${topInterest.topic}?"
            else ->
                "Stai scorrendo molto: invece del feed, potresti dedicarti a ${topInterest.topic}."
        }

        val bodyView = TextView(service).apply {
            text = bodyText
            setTextColor(TEXT_SECONDARY_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(3).toFloat(), 1f)
        }

        val exitButton = createStyledButton(
            label = "Esco da Instagram",
            backgroundColor = PRIMARY_BUTTON_COLOR,
            onClick = onExitInstagram
        )

        val continueButton = createStyledButton(
            label = "Continua per altri $continueScrolls scroll",
            backgroundColor = SECONDARY_BUTTON_COLOR,
            onClick = onContinue
        )

        card.addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            bodyView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(14)
                bottomMargin = dp(22)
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

        root.addView(
            card,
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
     * Contenitore radice della modale che blocca il tasto/gesto Indietro su API 26–36:
     * - Consuma `KeyEvent.KEYCODE_BACK` in `dispatchKeyEvent` incondizionatamente su tutte le API.
     * - Registra un [OnBackInvokedCallback] con [OnBackInvokedDispatcher.PRIORITY_OVERLAY] su API 33+.
     */
    private class InterventionRootFrameLayout(context: Context) : FrameLayout(context) {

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
