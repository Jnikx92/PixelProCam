package com.nico.pixelprocam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

class ZoomWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var minZoom: Float = 0.5f
        set(value) {
            val v = value.coerceAtLeast(0.5f)
            if (abs(field - v) < 0.0005f) return
            field = v
            if (maxZoom < v + 0.05f) {
                maxZoom = v + 0.05f
            }
            currentZoom = currentZoom.coerceIn(field, maxZoom)
            if (visibility == View.VISIBLE) invalidate()
        }

    var maxZoom: Float = 120.0f
        set(value) {
            val v = value.coerceAtLeast(minZoom + 0.05f)
            if (abs(field - v) < 0.0005f) return
            field = v
            currentZoom = currentZoom.coerceIn(minZoom, field)
            if (visibility == View.VISIBLE) invalidate()
        }

    var customMilestones: FloatArray? = null
        set(value) {
            field = value
            if (visibility == View.VISIBLE) invalidate()
        }

    var currentZoom: Float = 1.0f
        set(value) {
            val v = value.coerceIn(minZoom, maxZoom)
            if (abs(field - v) < 0.0005f) return
            field = v
            if (visibility == View.VISIBLE) invalidate()
        }

    var isVerticalOrientation: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var textRotationDegrees: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                if (visibility == View.VISIBLE) invalidate()
            }
        }

    var isDragging: Boolean = false
        private set

    var onScrubStarted: (() -> Unit)? = null
    var onZoomScrubbed: ((Float, Boolean) -> Unit)? = null
    var onScrubFinished: (() -> Unit)? = null

    private val baseMilestones = floatArrayOf(1f, 2f, 5f, 10f, 20f, 30f, 50f, 80f, 120f)
    private val needleRect = RectF()

    private fun getActiveMilestones(): FloatArray {
        val custom = customMilestones
        if (custom != null && custom.isNotEmpty()) return custom
        return if (minZoom < 0.92f) {
            val wideStop = ((minZoom * 10f).roundToInt() / 10f).coerceIn(0.5f, 0.8f)
            floatArrayOf(wideStop) + baseMilestones
        } else {
            baseMilestones
        }
    }

    private fun formatMilestoneLabel(m: Float): String {
        val nearestInt = m.roundToInt().toFloat()
        return if (m < 1f || abs(m - nearestInt) >= 0.05f) {
            String.format(java.util.Locale.ITALY, "%.1f", m)
        } else {
            "${m.roundToInt()}"
        }
    }

    private var lastTouchPos: Float = 0f
    private var lastTickBucket: Int = -1

    private val minorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = 2.2f
        strokeCap = Paint.Cap.ROUND
    }

    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        strokeWidth = 2.8f
        strokeCap = Paint.Cap.ROUND
    }

    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE6E8F2.toInt()
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD9E6E8F0.toInt()
        textSize = 26f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    val effectiveTickStep: Float
        get() {
            val logSpan = (ln(maxZoom.toDouble()) - ln(minZoom.toDouble())).toFloat().coerceAtLeast(0.05f)
            return if (logSpan < 0.70f) {
                (logSpan / 12f).coerceIn(0.020f, 0.036f)
            } else {
                0.085f
            }
        }

    val effectivePixelsPerLogUnit: Float
        get() {
            val d = resources.displayMetrics.density
            val span = if (isVerticalOrientation) height.toFloat() else width.toFloat()
            val logSpan = (ln(maxZoom.toDouble()) - ln(minZoom.toDouble())).toFloat().coerceAtLeast(0.05f)
            if (logSpan < 0.70f) {
                val targetPx = if (span > 0f) (span * 0.60f / logSpan) else (d * 420f)
                return targetPx.coerceIn(d * 240f, d * 560f)
            }
            val base = d * 104f
            return if (span > 0f) (span * 0.36f).coerceIn(d * 84f, base) else base
        }

    private val pixelsPerLogUnit: Float
        get() = effectivePixelsPerLogUnit

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val curLog = ln(currentZoom.toDouble()).toFloat()
        val minLog = ln(minZoom.toDouble()).toFloat()
        val maxLog = ln(maxZoom.toDouble()).toFloat()
        val pxPerLog = pixelsPerLogUnit

        minorTickPaint.strokeWidth = 1.4f * density
        majorTickPaint.strokeWidth = 1.7f * density
        labelPaint.textSize = 11f * density
        val fm = labelPaint.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) * 0.5f

        if (isVerticalOrientation) {
            val cy = h / 2f
            val tickRight = w - 9f * density
            val minorLeft = tickRight - 9f * density
            val majorLeft = tickRight - 14.5f * density
            val labelX = majorLeft * 0.48f

            val step = effectiveTickStep
            var logPos = minLog
            while (logPos <= maxLog + 0.001f) {
                val dy = -(logPos - curLog) * pxPerLog
                val y = cy + dy
                if (y in (14f * density)..(h - 14f * density)) {
                    val edgeFade = (1f - (abs(dy) / (h * 0.48f))).coerceIn(0.08f, 1f)
                    minorTickPaint.alpha = (edgeFade * 165f).roundToInt()
                    canvas.drawLine(minorLeft, y, tickRight, y, minorTickPaint)
                }
                logPos += step
            }

            for (m in getActiveMilestones()) {
                if (m < minZoom - 0.02f || m > maxZoom + 0.02f) continue
                val mLog = ln(m.toDouble()).toFloat()
                val dy = -(mLog - curLog) * pxPerLog
                val y = cy + dy
                if (y in (16f * density)..(h - 16f * density)) {
                    val edgeFade = (1f - (abs(dy) / (h * 0.48f))).coerceIn(0.10f, 1f)
                    majorTickPaint.alpha = (edgeFade * 235f).roundToInt()
                    labelPaint.alpha = (edgeFade * 235f).roundToInt()
                    canvas.drawLine(majorLeft, y, tickRight, y, majorTickPaint)
                    val txt = formatMilestoneLabel(m)
                    if (textRotationDegrees != 0f) {
                        canvas.save()
                        canvas.translate(labelX, y)
                        canvas.rotate(textRotationDegrees)
                        canvas.drawText(txt, 0f, baselineOffset, labelPaint)
                        canvas.restore()
                    } else {
                        canvas.drawText(txt, labelX, y + baselineOffset, labelPaint)
                    }
                }
            }

            val barHalfH = 2.3f * density
            needleRect.set(tickRight - 18f * density, cy - barHalfH, tickRight + 0.5f * density, cy + barHalfH)
            canvas.drawRoundRect(needleRect, barHalfH, barHalfH, needlePaint)
            return
        }

        val cx = w / 2f
        val tickBottom = h * 0.54f
        val minorTop = tickBottom - 9f * density
        val majorTop = tickBottom - 14.5f * density
        val labelCy = h * 0.77f

        val step = effectiveTickStep
        var logPos = minLog
        while (logPos <= maxLog + 0.001f) {
            val dx = (logPos - curLog) * pxPerLog
            val x = cx + dx
            if (x in (18f * density)..(w - 18f * density)) {
                val edgeFade = (1f - (abs(dx) / (w * 0.46f))).coerceIn(0.08f, 1f)
                minorTickPaint.alpha = (edgeFade * 165f).roundToInt()
                canvas.drawLine(x, minorTop, x, tickBottom, minorTickPaint)
            }
            logPos += step
        }

        for (m in getActiveMilestones()) {
            if (m < minZoom - 0.02f || m > maxZoom + 0.02f) continue
            val mLog = ln(m.toDouble()).toFloat()
            val dx = (mLog - curLog) * pxPerLog
            val x = cx + dx
            if (x in (20f * density)..(w - 20f * density)) {
                val edgeFade = (1f - (abs(dx) / (w * 0.46f))).coerceIn(0.10f, 1f)
                majorTickPaint.alpha = (edgeFade * 235f).roundToInt()
                labelPaint.alpha = (edgeFade * 235f).roundToInt()
                canvas.drawLine(x, majorTop, x, tickBottom, majorTickPaint)
                val txt = formatMilestoneLabel(m)
                if (textRotationDegrees != 0f) {
                    canvas.save()
                    canvas.translate(x, labelCy)
                    canvas.rotate(textRotationDegrees)
                    canvas.drawText(txt, 0f, baselineOffset, labelPaint)
                    canvas.restore()
                } else {
                    canvas.drawText(txt, x, labelCy + baselineOffset, labelPaint)
                }
            }
        }

        val barHalfW = 2.4f * density
        needleRect.set(cx - barHalfW, majorTop - 1.5f * density, cx + barHalfW, tickBottom + 2.5f * density)
        canvas.drawRoundRect(needleRect, barHalfW, barHalfW, needlePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                // Usa rawX/rawY (coordinate assolute schermo): immune da qualsiasi relayout/spostamento della view
                lastTouchPos = if (isVerticalOrientation) event.rawY else event.rawX
                lastTickBucket = (ln(currentZoom.toDouble()) / effectiveTickStep.toDouble()).roundToInt()
                onScrubStarted?.invoke()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val pos = if (isVerticalOrientation) event.rawY else event.rawX
                val delta = pos - lastTouchPos
                lastTouchPos = pos

                val curLog = ln(currentZoom.toDouble()).toFloat()
                val minLog = ln(minZoom.toDouble()).toFloat()
                val maxLog = ln(maxZoom.toDouble()).toFloat()
                val logDelta = if (isVerticalOrientation) (delta / pixelsPerLogUnit) else (-delta / pixelsPerLogUnit)
                val nextLog = (curLog + logDelta).coerceIn(minLog, maxLog)
                val nextZoom = exp(nextLog.toDouble()).toFloat().coerceIn(minZoom, maxZoom)
                currentZoom = nextZoom

                val bucket = (nextLog / effectiveTickStep).roundToInt()
                val crossedTick = bucket != lastTickBucket
                if (crossedTick) {
                    lastTickBucket = bucket
                }
                onZoomScrubbed?.invoke(nextZoom, crossedTick)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                isDragging = false
                onScrubFinished?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
