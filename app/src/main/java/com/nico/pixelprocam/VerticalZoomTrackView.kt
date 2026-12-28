package com.nico.pixelprocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

class VerticalZoomTrackView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var minZoom: Float = 0.5f
        set(value) {
            val v = value.coerceAtLeast(0.5f)
            if (abs(field - v) < 0.0005f) return
            field = v
            if (visibility == View.VISIBLE) invalidate()
        }

    var maxZoom: Float = 120.0f
        set(value) {
            val v = value.coerceAtLeast(2.0f)
            if (abs(field - v) < 0.0005f) return
            field = v
            if (visibility == View.VISIBLE) invalidate()
        }

    var currentZoom: Float = 1.0f
        set(value) {
            val v = value.coerceIn(minZoom, maxZoom)
            if (abs(field - v) < 0.0005f) return
            field = v
            if (visibility == View.VISIBLE) invalidate()
        }

    private val milestones = floatArrayOf(1f, 2f, 5f, 10f, 30f, 80f)

    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x4DFFFFFF
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }

    private val trackActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = 2.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }

    private val thumbCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111318.toInt()
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = resources.displayMetrics.density
        val cx = w / 2f
        val topPad = 24f * d
        val bottomPad = 22f * d
        val railHeight = (h - topPad - bottomPad).coerceAtLeast(20f)

        trackBgPaint.strokeWidth = 2.8f * d
        trackActivePaint.strokeWidth = 3.2f * d
        tickPaint.strokeWidth = 1.4f * d
        labelPaint.textSize = 8.5f * d

        // Top & bottom range labels
        val topLabel = "${maxZoom.roundToInt()}x"
        val bottomLabel = if (minZoom < 1f) String.format(java.util.Locale.US, "%.1f", minZoom) else "${minZoom.roundToInt()}x"
        canvas.drawText(topLabel, cx, 14f * d, labelPaint)
        canvas.drawText(bottomLabel, cx, h - 7f * d, labelPaint)

        // Vertical rail background
        val railTop = topPad
        val railBottom = topPad + railHeight
        canvas.drawLine(cx, railTop, cx, railBottom, trackBgPaint)

        val minLog = ln(minZoom.toDouble()).toFloat()
        val maxLog = ln(maxZoom.toDouble()).toFloat().coerceAtLeast(minLog + 0.01f)
        val curLog = ln(currentZoom.coerceIn(minZoom, maxZoom).toDouble()).toFloat()
        val frac = ((curLog - minLog) / (maxLog - minLog)).coerceIn(0f, 1f)

        // Milestone notches
        val tickHalfW = 5.5f * d
        for (m in milestones) {
            if (m <= minZoom + 0.05f || m >= maxZoom - 0.5f) continue
            val mLog = ln(m.toDouble()).toFloat()
            val mFrac = ((mLog - minLog) / (maxLog - minLog)).coerceIn(0f, 1f)
            val y = railBottom - mFrac * railHeight
            canvas.drawLine(cx - tickHalfW, y, cx + tickHalfW, y, tickPaint)
        }

        // Active filled rail from bottom up to thumb
        val thumbY = railBottom - frac * railHeight
        canvas.drawLine(cx, railBottom, cx, thumbY, trackActivePaint)

        // Crisp circular thumb
        canvas.drawCircle(cx, thumbY, 6.2f * d, thumbPaint)
        canvas.drawCircle(cx, thumbY, 2.2f * d, thumbCorePaint)
    }
}
