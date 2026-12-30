package com.nico.pixelprocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

class GridOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x52FFFFFF
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    private val levelRefPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x70FFFFFF
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val levelActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 4.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    var showGrid: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var showLevel: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** Quanto è storto il telefono, in gradi. NaN: è rivolto in basso o in alto e l'orizzonte non c'è. */
    var rollAngleDegrees: Float = Float.NaN
        set(value) {
            if (value.isNaN() && field.isNaN() || abs(field - value) < 0.1f) return
            val before = seen(field)
            field = value
            if (showLevel && (before || seen(value))) invalidate()
        }

    /** Di quanto manca il dritto più vicino, tenendo il telefono in verticale o di lato. */
    private fun tilt(roll: Float) = roll - (roll / 90f).roundToInt() * 90f
    private fun seen(roll: Float) = !roll.isNaN() && abs(tilt(roll)) < SHOWN_WITHIN

    val isLevel: Boolean get() = !rollAngleDegrees.isNaN() && abs(tilt(rollAngleDegrees)) <= 1f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (showGrid) {
            canvas.drawLine(w / 3f, 0f, w / 3f, h, linePaint)
            canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, linePaint)
            canvas.drawLine(0f, h / 3f, w, h / 3f, linePaint)
            canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, linePaint)
        }

        // Compare da sola solo quando si è quasi dritti: chi inquadra di sbieco apposta non la vede
        if (showLevel && seen(rollAngleDegrees)) {
            val cx = w / 2f
            val cy = h / 2f
            val d = resources.displayMetrics.density
            val off = tilt(rollAngleDegrees)
            val quarter = rollAngleDegrees - off
            val half = 34f * d
            val gap = 7f * d
            val far = 46f * d
            canvas.save()
            canvas.rotate(-quarter, cx, cy)
            levelRefPaint.strokeWidth = 1.5f * d
            levelActivePaint.strokeWidth = 2f * d
            if (isLevel) {
                canvas.drawLine(cx - far, cy, cx + far, cy, levelActivePaint)
            } else {
                canvas.drawLine(cx - far, cy, cx - half - 4f * d, cy, levelRefPaint)
                canvas.drawLine(cx + half + 4f * d, cy, cx + far, cy, levelRefPaint)
                canvas.rotate(-off, cx, cy)
                canvas.drawLine(cx - half, cy, cx - gap, cy, levelActivePaint)
                canvas.drawLine(cx + gap, cy, cx + half, cy, levelActivePaint)
            }
            canvas.restore()
        }
    }

    private companion object {
        const val SHOWN_WITHIN = 9f
    }
}
