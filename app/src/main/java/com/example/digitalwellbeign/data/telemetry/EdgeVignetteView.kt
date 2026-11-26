package com.example.digitalwellbeign.data.telemetry

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * View Android per la Fase 1 (Pre-allerta): disegna una vignettatura ellittica calda
 * (ambra -> rosso-ambra, visibile sia in Dark Mode sia in Light Mode) che si restringe
 * progressivamente verso il centro ("tunnel vision") accompagnata da una pulsazione lenta
 * ("respiro", ciclo 2.6s) sull'opacità periferica, lasciando il centro trasparente e non interattivo.
 */
class EdgeVignetteView(context: Context) : View(context) {

    companion object {
        private const val MIN_EDGE_ALPHA = 0.50f
        private const val MAX_EDGE_ALPHA = 0.88f
        private const val MIN_INNER_CLEAR_STOP = 0.38f
        private const val MAX_INNER_CLEAR_STOP = 0.58f
        private const val MID_ALPHA_FACTOR = 0.48f
        private const val PROGRESS_EPSILON = 0.01f

        private const val PULSE_MIN_FACTOR = 0.72f
        private const val PULSE_MAX_FACTOR = 1.0f
        private const val PULSE_HALF_CYCLE_MS = 1_300L

        // Colore caldo ambra (#E65100) che vira verso rosso-ambra (#D32F2F) avvicinandosi all'intervento
        private const val START_R = 230
        private const val START_G = 81
        private const val START_B = 0
        private const val END_R = 211
        private const val END_G = 47
        private const val END_B = 47
    }

    private var progress: Float = 0f
    private var pulseFactor: Float = PULSE_MAX_FACTOR
    private var lastBuiltProgress: Float = -1f

    private val radialPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderMatrix = Matrix()
    private var pulseAnimator: ValueAnimator? = null

    init {
        isClickable = false
        isFocusable = false
    }

    /**
     * Aggiorna il progresso della pre-allerta in `0f..1f` e ricostruisce lo shader radiale
     * solo se la variazione supera [PROGRESS_EPSILON].
     */
    fun updateProgress(newProgress: Float) {
        val clamped = newProgress.coerceIn(0f, 1f)
        if (lastBuiltProgress >= 0f && abs(clamped - progress) < PROGRESS_EPSILON) {
            return
        }
        progress = clamped
        rebuildShaderIfReady()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startPulseAnimation()
    }

    override fun onDetachedFromWindow() {
        stopPulseAnimation()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaderIfReady(force = true)
    }

    private fun startPulseAnimation() {
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ValueAnimator.ofFloat(PULSE_MIN_FACTOR, PULSE_MAX_FACTOR).apply {
            duration = PULSE_HALF_CYCLE_MS
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animator ->
                pulseFactor = animator.animatedValue as Float
                radialPaint.alpha = (pulseFactor * 255f).roundToInt().coerceIn(0, 255)
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun stopPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    private fun rebuildShaderIfReady(force: Boolean = false) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!force && lastBuiltProgress >= 0f && abs(progress - lastBuiltProgress) < PROGRESS_EPSILON) {
            return
        }
        lastBuiltProgress = progress

        val r = (START_R + (END_R - START_R) * progress).roundToInt().coerceIn(0, 255)
        val g = (START_G + (END_G - START_G) * progress).roundToInt().coerceIn(0, 255)
        val b = (START_B + (END_B - START_B) * progress).roundToInt().coerceIn(0, 255)

        val alphaFraction = MIN_EDGE_ALPHA + (MAX_EDGE_ALPHA - MIN_EDGE_ALPHA) * progress
        val edgeAlpha = (alphaFraction * 255f).roundToInt().coerceIn(0, 255)
        val midAlpha = (edgeAlpha * MID_ALPHA_FACTOR).roundToInt().coerceIn(0, 255)

        val innerClearStop = MAX_INNER_CLEAR_STOP -
            (MAX_INNER_CLEAR_STOP - MIN_INNER_CLEAR_STOP) * progress
        val midStop = innerClearStop + (1f - innerClearStop) * 0.55f

        val colors = intArrayOf(
            Color.TRANSPARENT,
            Color.TRANSPARENT,
            Color.argb(midAlpha, r, g, b),
            Color.argb(edgeAlpha, r, g, b)
        )
        val stops = floatArrayOf(0f, innerClearStop, midStop, 1f)

        val cx = w / 2f
        val cy = h / 2f
        val baseRadius = (w * 0.72f).coerceAtLeast(1f)
        val gradient = RadialGradient(
            cx,
            cy,
            baseRadius,
            colors,
            stops,
            Shader.TileMode.CLAMP
        )

        // Adatta il gradiente radiale all'aspect ratio verticale dello schermo
        // in modo che tutti e 4 i bordi (inclusi sinistro e destro) siano chiaramente visibili
        shaderMatrix.reset()
        shaderMatrix.setScale(1f, h / w, cx, cy)
        gradient.setLocalMatrix(shaderMatrix)

        radialPaint.shader = gradient
        radialPaint.alpha = (pulseFactor * 255f).roundToInt().coerceIn(0, 255)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (lastBuiltProgress < 0f) {
            rebuildShaderIfReady(force = true)
        }
        canvas.drawRect(0f, 0f, w, h, radialPaint)
    }
}
