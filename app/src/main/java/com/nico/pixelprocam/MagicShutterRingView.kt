package com.nico.pixelprocam

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Anello multicolore animato stile Pixel 11 Magic Capture attorno al pulsante di scatto:
 * - In standby mostra un alone luminoso Google/Gemini statico
 * - In registrazione ruota fluidamente a 360° e pulsa ad ogni scatto AI catturato
 */
class MagicShutterRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val ringRect = RectF()
    private val shaderMatrix = Matrix()
    private var sweepShader: SweepGradient? = null
    private var rotationAngleDeg: Float = 0f
    private var pulseAlpha: Float = 0f

    private val sweepColors = intArrayOf(
        0xFF4285F4.toInt(),
        0xFF9B72CB.toInt(),
        0xFFEA4335.toInt(),
        0xFFFBBC05.toInt(),
        0xFF34A853.toInt(),
        0xFF4285F4.toInt()
    )

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 4.6f * density
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 9.0f * density
        alpha = 95
    }

    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        color = 0xFFFFFFFF.toInt()
    }

    private var spinAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    var isRecordingAnimation: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                startSpinning()
            } else {
                stopSpinning()
            }
            invalidate()
        }

    fun triggerCapturePulse() {
        if (visibility != View.VISIBLE) return
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 460L
            addUpdateListener { anim ->
                pulseAlpha = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun startSpinning() {
        spinAnimator?.cancel()
        spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 1650L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                rotationAngleDeg = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopSpinning() {
        spinAnimator?.cancel()
        spinAnimator = null
        rotationAngleDeg = 0f
    }

    override fun onDetachedFromWindow() {
        stopSpinning()
        pulseAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val cx = w * 0.5f
        val cy = h * 0.5f
        val inset = 5.0f * density
        ringRect.set(inset, inset, w - inset, h - inset)
        sweepShader = SweepGradient(cx, cy, sweepColors, null)
        ringPaint.shader = sweepShader
        glowPaint.shader = sweepShader
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val shader = sweepShader ?: return
        val cx = width * 0.5f
        val cy = height * 0.5f

        shaderMatrix.reset()
        shaderMatrix.setRotate(rotationAngleDeg, cx, cy)
        shader.setLocalMatrix(shaderMatrix)

        if (isRecordingAnimation) {
            glowPaint.alpha = 115
            ringPaint.strokeWidth = 5.2f * density
            canvas.drawOval(ringRect, glowPaint)
            canvas.drawOval(ringRect, ringPaint)
        } else {
            glowPaint.alpha = 55
            ringPaint.strokeWidth = 3.8f * density
            canvas.drawOval(ringRect, glowPaint)
            canvas.drawOval(ringRect, ringPaint)
        }

        if (pulseAlpha > 0.02f) {
            pulsePaint.alpha = (pulseAlpha * 235f).toInt().coerceIn(0, 255)
            canvas.drawOval(ringRect, pulsePaint)
        }
    }
}
