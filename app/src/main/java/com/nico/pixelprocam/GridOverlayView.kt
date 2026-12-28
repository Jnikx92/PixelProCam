package com.nico.pixelprocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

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

    // Maschera permanente dei 4 angoli arrotondati (22dp) a zero allocazioni GPU:
    // impedisce qualsiasi lampo di angoli squadrati su PreviewView o snapshot durante le transizioni
    private val cornerMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        style = Paint.Style.FILL
    }
    private val cornerMaskPath = Path()
    private val cornerMaskRect = RectF()
    private var lastMaskW: Float = -1f
    private var lastMaskH: Float = -1f

    var cornerMaskRadiusPx: Float = 22f * resources.displayMetrics.density
        set(value) {
            if (field != value) {
                field = value
                lastMaskW = -1f
                invalidate()
            }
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

    var rollAngleDegrees: Float = 0f
        set(value) {
            if (abs(field - value) < 0.15f) return
            field = value
            if (showLevel) invalidate()
        }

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

        if (showLevel) {
            val cx = w / 2f
            val cy = h / 2f
            val isAligned = abs(rollAngleDegrees) <= 1.5f
            val halfSpan = 52f
            val gap = 16f

            // Fixed horizontal reference ticks
            canvas.drawLine(cx - halfSpan - 18f, cy, cx - halfSpan - 4f, cy, levelRefPaint)
            canvas.drawLine(cx + halfSpan + 4f, cy, cx + halfSpan + 18f, cy, levelRefPaint)

            // Rotating horizon bar (snaps crisp solid white at 0 deg)
            canvas.save()
            canvas.rotate(-rollAngleDegrees.coerceIn(-45f, 45f), cx, cy)
            val barPaint = if (isAligned) levelActivePaint else levelRefPaint
            if (isAligned) {
                canvas.drawLine(cx - halfSpan, cy, cx + halfSpan, cy, barPaint)
            } else {
                canvas.drawLine(cx - halfSpan, cy, cx - gap, cy, barPaint)
                canvas.drawLine(cx + gap, cy, cx + halfSpan, cy, barPaint)
            }
            canvas.restore()
        }

        if (cornerMaskRadiusPx > 0f) {
            if (w != lastMaskW || h != lastMaskH) {
                lastMaskW = w
                lastMaskH = h
                cornerMaskPath.reset()
                cornerMaskPath.fillType = Path.FillType.EVEN_ODD
                cornerMaskPath.addRect(-2f, -2f, w + 2f, h + 2f, Path.Direction.CW)
                cornerMaskRect.set(0f, 0f, w, h)
                cornerMaskPath.addRoundRect(cornerMaskRect, cornerMaskRadiusPx, cornerMaskRadiusPx, Path.Direction.CW)
            }
            canvas.drawPath(cornerMaskPath, cornerMaskPaint)
        }
    }
}
