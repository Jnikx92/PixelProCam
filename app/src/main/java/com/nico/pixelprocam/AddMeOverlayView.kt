package com.nico.pixelprocam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

class AddMeOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class TargetSide { AUTO, LEFT, RIGHT }

    var isStep2: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var ghostBitmap: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    var ghostAlpha: Float = 0.44f
        set(value) {
            field = value.coerceIn(0f, 0.85f)
            invalidate()
        }

    var splitFraction: Float = 0.5f
        set(value) {
            field = value.coerceIn(0.22f, 0.78f)
            invalidate()
        }

    var targetSide: TargetSide = TargetSide.AUTO
        set(value) {
            field = value
            invalidate()
        }

    var isAlignedWithFirstShot: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var rollDeltaDegrees: Float = 0f
        set(value) {
            field = value
            if (isStep2) invalidate()
        }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ghostDimPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val guideBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        strokeWidth = 3.2f * resources.displayMetrics.density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val guideAlignedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF34A853.toInt()
        strokeWidth = 4.0f * resources.displayMetrics.density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val splitLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDFFFFFF.toInt()
        strokeWidth = 2.2f * resources.displayMetrics.density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(
            floatArrayOf(10f * resources.displayMetrics.density, 8f * resources.displayMetrics.density),
            0f
        )
    }

    private val handleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEEFFFFFF.toInt()
        style = Paint.Style.FILL
    }

    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66000000
        strokeWidth = 1.5f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }

    private val handleIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111318.toInt()
        strokeWidth = 2.0f * resources.displayMetrics.density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB814171D.toInt()
        style = Paint.Style.FILL
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 11f * resources.displayMetrics.density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val zoneHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1EFFFFFF
        style = Paint.Style.FILL
    }

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val pillRect = RectF()

    fun isNearSplitHandle(touchX: Float): Boolean {
        if (!isStep2 || width <= 0) return false
        val splitX = width * splitFraction
        return abs(touchX - splitX) <= 34f * resources.displayMetrics.density
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = resources.displayMetrics.density
        val splitX = w * splitFraction

        if (!isStep2) {
            // Passo 1: guida leggera sullo spazio da lasciare libero
            if (targetSide != TargetSide.AUTO) {
                val left = if (targetSide == TargetSide.LEFT) 0f else splitX
                val right = if (targetSide == TargetSide.LEFT) splitX else w
                canvas.drawRect(left, 0f, right, h, zoneHintPaint)
                canvas.drawLine(splitX, h * 0.14f, splitX, h * 0.80f, splitLinePaint)

                val freeCx = (left + right) * 0.5f
                val groupCx = if (targetSide == TargetSide.LEFT) (splitX + w) * 0.5f else splitX * 0.5f
                drawZonePill(canvas, freeCx, h * 0.20f, "Spazio per te", d)
                drawZonePill(canvas, groupCx, h * 0.20f, "Gruppo", d)
            }
            return
        }

        // Passo 2: ghost semi-trasparente del primo scatto per riallineare lo sfondo stile AR
        val bmp = ghostBitmap
        if (bmp != null && !bmp.isRecycled && ghostAlpha > 0.01f) {
            computeCenterCropSrc(bmp.width, bmp.height, w, h, srcRect)
            dstRect.set(0f, 0f, w, h)

            if (targetSide == TargetSide.AUTO) {
                ghostPaint.alpha = (ghostAlpha * 255f).toInt().coerceIn(0, 255)
                canvas.drawBitmap(bmp, srcRect, dstRect, ghostPaint)
            } else {
                // Lato mantenuto dal 1° scatto più nitido; lato del 2° fotografo più trasparente
                val keepLeft = (targetSide == TargetSide.RIGHT)
                val keepAlpha = (ghostAlpha * 1.18f * 255f).toInt().coerceIn(0, 215)
                val liveAlpha = (ghostAlpha * 0.58f * 255f).toInt().coerceIn(0, 145)

                canvas.save()
                canvas.clipRect(0f, 0f, splitX, h)
                ghostPaint.alpha = if (keepLeft) keepAlpha else liveAlpha
                canvas.drawBitmap(bmp, srcRect, dstRect, ghostPaint)
                canvas.restore()

                canvas.save()
                canvas.clipRect(splitX, 0f, w, h)
                ghostDimPaint.alpha = if (keepLeft) liveAlpha else keepAlpha
                canvas.drawBitmap(bmp, srcRect, dstRect, ghostDimPaint)
                canvas.restore()
            }
        }

        // 4 angoli guida stile mirino AR di Google Camera (verdi quando il telefono è allineato al 1° scatto)
        val bracketPaint = if (isAlignedWithFirstShot) guideAlignedPaint else guideBracketPaint
        val inset = 22f * d
        val len = 26f * d
        val topY = inset + 36f * d
        val botY = h - inset - 82f * d
        // Top-left
        canvas.drawLine(inset, topY, inset + len, topY, bracketPaint)
        canvas.drawLine(inset, topY, inset, topY + len, bracketPaint)
        // Top-right
        canvas.drawLine(w - inset - len, topY, w - inset, topY, bracketPaint)
        canvas.drawLine(w - inset, topY, w - inset, topY + len, bracketPaint)
        // Bottom-left
        canvas.drawLine(inset, botY, inset + len, botY, bracketPaint)
        canvas.drawLine(inset, botY - len, inset, botY, bracketPaint)
        // Bottom-right
        canvas.drawLine(w - inset - len, botY, w - inset, botY, bracketPaint)
        canvas.drawLine(w - inset, botY - len, w - inset, botY, bracketPaint)

        // Linea verticale di fusione trascinabile + maniglia centrale
        val lineTop = h * 0.14f
        val lineBot = h * 0.78f
        canvas.drawLine(splitX, lineTop, splitX, lineBot, splitLinePaint)

        val handleY = h * 0.46f
        val handleR = 15f * d
        canvas.drawCircle(splitX, handleY, handleR, handleBgPaint)
        canvas.drawCircle(splitX, handleY, handleR, handleStrokePaint)
        // Frecce sinistra/destra dentro la maniglia
        val arrowOff = 5.5f * d
        val arrowSize = 3.5f * d
        canvas.drawLine(splitX - arrowOff, handleY, splitX - arrowOff + arrowSize, handleY - arrowSize, handleIconPaint)
        canvas.drawLine(splitX - arrowOff, handleY, splitX - arrowOff + arrowSize, handleY + arrowSize, handleIconPaint)
        canvas.drawLine(splitX + arrowOff, handleY, splitX + arrowOff - arrowSize, handleY - arrowSize, handleIconPaint)
        canvas.drawLine(splitX + arrowOff, handleY, splitX + arrowOff - arrowSize, handleY + arrowSize, handleIconPaint)

        // Etichette discrete delle due metà
        val leftCx = splitX * 0.5f
        val rightCx = splitX + (w - splitX) * 0.5f
        when (targetSide) {
            TargetSide.LEFT -> {
                drawZonePill(canvas, leftCx, h * 0.19f, "Tu (2°)", d)
                drawZonePill(canvas, rightCx, h * 0.19f, "Gruppo (1°)", d)
            }
            TargetSide.RIGHT -> {
                drawZonePill(canvas, leftCx, h * 0.19f, "Gruppo (1°)", d)
                drawZonePill(canvas, rightCx, h * 0.19f, "Tu (2°)", d)
            }
            TargetSide.AUTO -> {
                val alignText = if (isAlignedWithFirstShot) "Allineato ✓" else "Allinea sfondo"
                drawZonePill(canvas, w * 0.5f, h * 0.19f, alignText, d)
            }
        }
    }

    private fun drawZonePill(canvas: Canvas, cx: Float, cy: Float, text: String, d: Float) {
        val textW = labelTextPaint.measureText(text)
        val padH = 10f * d
        val halfH = 11f * d
        val halfW = textW * 0.5f + padH
        val clampedCx = cx.coerceIn(halfW + 8f * d, width - halfW - 8f * d)
        pillRect.set(clampedCx - halfW, cy - halfH, clampedCx + halfW, cy + halfH)
        canvas.drawRoundRect(pillRect, halfH, halfH, labelBgPaint)
        val baseline = cy - (labelTextPaint.descent() + labelTextPaint.ascent()) * 0.5f
        canvas.drawText(text, clampedCx, baseline, labelTextPaint)
    }

    private fun computeCenterCropSrc(bmpW: Int, bmpH: Int, viewW: Float, viewH: Float, out: Rect) {
        val bmpRatio = bmpW.toFloat() / bmpH.coerceAtLeast(1)
        val viewRatio = viewW / viewH.coerceAtLeast(1f)
        if (bmpRatio > viewRatio) {
            val newW = (bmpH * viewRatio).toInt().coerceIn(1, bmpW)
            val left = (bmpW - newW) / 2
            out.set(left, 0, left + newW, bmpH)
        } else {
            val newH = (bmpW / viewRatio).toInt().coerceIn(1, bmpH)
            val top = (bmpH - newH) / 2
            out.set(0, top, bmpW, top + newH)
        }
    }
}
