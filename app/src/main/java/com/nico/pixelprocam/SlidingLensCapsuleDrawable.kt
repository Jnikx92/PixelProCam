package com.nico.pixelprocam

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import kotlin.math.min

/**
 * Sfondo capsula lenti "sottovetro" trasparente omogeneo con pillola bianca elastica scorrevole.
 * Supporta il morph fluido della larghezza/altezza della capsula e il fade-out dei numeri in uscita
 * direttamente su Canvas a 120Hz (ZERO requestLayout durante l'animazione -> zero scatti e zero testo tagliato!).
 */
class SlidingLensCapsuleDrawable(density: Float) : Drawable() {

    data class GhostLabel(
        val text: String,
        var cx: Float,
        var cy: Float,
        val textSizePx: Float,
        var alpha: Int = 255
    )

    private val strokeWidthPx = 1f * density
    private val cornerCapPx = 30f * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x6E101319
        style = Paint.Style.FILL
    }

    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x3EFFFFFF
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }

    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }

    private val ghostTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val bgRect = RectF()
    private val customBgRect = RectF()
    private var hasCustomBgRect: Boolean = false
    private val indicatorRect = RectF()
    private val clipPath = Path()
    private var ghostLabels: List<GhostLabel> = emptyList()

    private var lastSheenTop = Float.NaN
    private var lastSheenBottom = Float.NaN
    var hasIndicator: Boolean = false
        private set

    fun copyCurrentRect(out: RectF): Boolean {
        if (!hasIndicator || indicatorRect.width() <= 0f || indicatorRect.height() <= 0f) {
            return false
        }
        out.set(indicatorRect)
        return true
    }

    fun copyCurrentBgRect(out: RectF): Boolean {
        if (hasCustomBgRect && customBgRect.width() > 0f && customBgRect.height() > 0f) {
            out.set(customBgRect)
            return true
        }
        val b = bounds
        if (b.isEmpty) return false
        out.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        return true
    }

    fun setAnimatedBgRect(left: Float, top: Float, right: Float, bottom: Float) {
        if (right <= left + 2f || bottom <= top + 2f) return
        customBgRect.set(left, top, right, bottom)
        hasCustomBgRect = true
        invalidateSelf()
    }

    fun setGhostLabels(labels: List<GhostLabel>) {
        ghostLabels = labels
        invalidateSelf()
    }

    fun clearAnimatedOverlay() {
        val changed = hasCustomBgRect || ghostLabels.isNotEmpty()
        hasCustomBgRect = false
        customBgRect.setEmpty()
        ghostLabels = emptyList()
        if (changed) invalidateSelf()
    }

    fun setIndicatorRect(left: Float, top: Float, right: Float, bottom: Float) {
        if (right <= left || bottom <= top) return
        indicatorRect.set(left, top, right, bottom)
        hasIndicator = true
        invalidateSelf()
    }

    fun clearIndicator() {
        if (!hasIndicator) return
        hasIndicator = false
        indicatorRect.setEmpty()
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (!hasCustomBgRect) {
            updateGlassSheenShader(bounds.top.toFloat(), bounds.bottom.toFloat())
        }
    }

    private fun updateGlassSheenShader(top: Float, bottom: Float) {
        if (bottom <= top) return
        if (top == lastSheenTop && bottom == lastSheenBottom) return
        lastSheenTop = top
        lastSheenBottom = bottom
        sheenPaint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(0x1AFFFFFF, 0x05FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return

        val halfStroke = strokeWidthPx * 0.5f
        if (hasCustomBgRect && customBgRect.width() > 2f && customBgRect.height() > 2f) {
            bgRect.set(
                customBgRect.left + halfStroke,
                customBgRect.top + halfStroke,
                customBgRect.right - halfStroke,
                customBgRect.bottom - halfStroke
            )
        } else {
            bgRect.set(
                b.left + halfStroke,
                b.top + halfStroke,
                b.right - halfStroke,
                b.bottom - halfStroke
            )
        }
        updateGlassSheenShader(bgRect.top, bgRect.bottom)
        val outerRadius = min(cornerCapPx, min(bgRect.width(), bgRect.height()) * 0.5f)
        canvas.drawRoundRect(bgRect, outerRadius, outerRadius, bgPaint)
        canvas.drawRoundRect(bgRect, outerRadius, outerRadius, sheenPaint)
        canvas.drawRoundRect(bgRect, outerRadius, outerRadius, strokePaint)

        val needsClip = hasCustomBgRect || ghostLabels.isNotEmpty()
        val saveCount = if (needsClip) {
            val sc = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(bgRect, outerRadius, outerRadius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            sc
        } else {
            -1
        }

        if (ghostLabels.isNotEmpty()) {
            for (g in ghostLabels) {
                if (g.alpha <= 2) continue
                ghostTextPaint.textSize = g.textSizePx
                ghostTextPaint.alpha = g.alpha.coerceIn(0, 255)
                val fm = ghostTextPaint.fontMetrics
                val baselineY = g.cy - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText(g.text, g.cx, baselineY, ghostTextPaint)
            }
        }

        if (hasIndicator && indicatorRect.width() > 1f && indicatorRect.height() > 1f) {
            val pillRadius = min(indicatorRect.width(), indicatorRect.height()) * 0.5f
            canvas.drawRoundRect(indicatorRect, pillRadius, pillRadius, indicatorPaint)
        }

        if (saveCount >= 0) {
            canvas.restoreToCount(saveCount)
        }
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = (0x6E * alpha) / 255
        sheenPaint.alpha = alpha
        strokePaint.alpha = (0x3E * alpha) / 255
        indicatorPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        sheenPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        indicatorPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
