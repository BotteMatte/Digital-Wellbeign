package com.example.digitalwellbeign.data.telemetry

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * View Android leggera per la Fase 1 (Pre-allerta): disegna una vignettatura progressiva
 * lungo i quattro bordi dello schermo ("tunnel vision") lasciando il centro completamente
 * trasparente e non interattivo.
 */
class EdgeVignetteView(context: Context) : View(context) {

    companion object {
        private const val BAND_THICKNESS_RATIO = 0.12f
        private const val MIN_EDGE_ALPHA = 0.25f
        private const val MAX_EDGE_ALPHA = 0.65f
        private const val PROGRESS_EPSILON = 0.01f
    }

    private var progress: Float = 0f
    private var lastAppliedAlpha: Int = -1

    private val topPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bottomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var bandSizePx: Float = 0f

    init {
        isClickable = false
        isFocusable = false
    }

    /**
     * Aggiorna il progresso della pre-allerta in `0f..1f` e ricostruisce gli shader
     * solo se la variazione supera [PROGRESS_EPSILON].
     */
    fun updateProgress(newProgress: Float) {
        val clamped = newProgress.coerceIn(0f, 1f)
        if (lastAppliedAlpha >= 0 && abs(clamped - progress) < PROGRESS_EPSILON) {
            return
        }
        progress = clamped
        rebuildShadersIfReady()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bandSizePx = min(w, h) * BAND_THICKNESS_RATIO
        rebuildShadersIfReady(force = true)
    }

    private fun rebuildShadersIfReady(force: Boolean = false) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || bandSizePx <= 0f) return

        val alphaFraction = MIN_EDGE_ALPHA + (MAX_EDGE_ALPHA - MIN_EDGE_ALPHA) * progress
        val edgeAlpha = (alphaFraction * 255f).roundToInt().coerceIn(0, 255)
        if (!force && edgeAlpha == lastAppliedAlpha) return
        lastAppliedAlpha = edgeAlpha

        val edgeColor = Color.argb(edgeAlpha, 0, 0, 0)
        val transparent = Color.TRANSPARENT

        topPaint.shader = LinearGradient(
            0f, 0f, 0f, bandSizePx,
            edgeColor, transparent, Shader.TileMode.CLAMP
        )
        bottomPaint.shader = LinearGradient(
            0f, h, 0f, h - bandSizePx,
            edgeColor, transparent, Shader.TileMode.CLAMP
        )
        leftPaint.shader = LinearGradient(
            0f, 0f, bandSizePx, 0f,
            edgeColor, transparent, Shader.TileMode.CLAMP
        )
        rightPaint.shader = LinearGradient(
            w, 0f, w - bandSizePx, 0f,
            edgeColor, transparent, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || bandSizePx <= 0f) return

        if (lastAppliedAlpha < 0) {
            rebuildShadersIfReady(force = true)
        }

        canvas.drawRect(0f, 0f, w, bandSizePx, topPaint)
        canvas.drawRect(0f, h - bandSizePx, w, h, bottomPaint)
        canvas.drawRect(0f, 0f, bandSizePx, h, leftPaint)
        canvas.drawRect(w - bandSizePx, 0f, w, h, rightPaint)
    }
}
