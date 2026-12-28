package com.nico.pixelprocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import kotlin.math.ceil

/**
 * Pillola TextView adattiva a misura e disegno deterministici:
 * - Usa un TextPaint dedicato (senza mai modificare lo stato interno di TextView.paint)
 * - Bypassando le cache interne di StaticLayout/BoringLayout impedisce qualsiasi rottura
 *   di dimensioni o centratura durante rotazioni rapide Orizzontale <-> Verticale.
 */
class VerticalPillTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val pillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    init {
        includeFontPadding = false
    }

    var verticalText: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                forceLayout()
                requestLayout()
                invalidate()
            }
        }

    var verticalAxisTextPaddingPx: Int = (28f * density).toInt()
        set(value) {
            if (field != value) {
                field = value
                if (verticalText) {
                    forceLayout()
                    requestLayout()
                    invalidate()
                }
            }
        }

    var verticalMinLengthPx: Int = (56f * density).toInt()
        set(value) {
            if (field != value) {
                field = value
                if (verticalText) {
                    forceLayout()
                    requestLayout()
                    invalidate()
                }
            }
        }

    /**
     * Rotazione fluida del solo testo attorno al centro della pillola (es. numeri zoom 0.5..10x
     * che seguono la rotazione fisica dello smartphone senza far oscillare i bordi della pillola).
     */
    var textRotationDegrees: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private fun syncPillPaint() {
        val src = paint
        pillPaint.set(src)
        pillPaint.isAntiAlias = true
        pillPaint.textAlign = Paint.Align.CENTER
        pillPaint.color = currentTextColor
        pillPaint.drawableState = drawableState
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        forceLayout()
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        syncPillPaint()
        val label = text?.toString().orEmpty()
        val textWidth = pillPaint.measureText(label)
        val fm = pillPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent

        val desiredW: Int
        val desiredH: Int
        if (verticalText) {
            desiredW = (ceil(textHeight).toInt() + paddingLeft + paddingRight)
                .coerceAtLeast(suggestedMinimumWidth)
            desiredH = (ceil(textWidth).toInt() + verticalAxisTextPaddingPx)
                .coerceAtLeast(verticalMinLengthPx)
                .coerceAtLeast(suggestedMinimumHeight)
        } else {
            desiredW = (ceil(textWidth).toInt() + paddingLeft + paddingRight)
                .coerceAtLeast(suggestedMinimumWidth)
            desiredH = (ceil(textHeight).toInt() + paddingTop + paddingBottom)
                .coerceAtLeast(suggestedMinimumHeight)
        }

        val w = resolveSize(desiredW, widthMeasureSpec)
        val h = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val label = text?.toString()
        if (label.isNullOrEmpty() || width <= 0 || height <= 0) return

        syncPillPaint()
        val fm = pillPaint.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) * 0.5f

        if (verticalText) {
            val availLen = (height - 8f * density).coerceAtLeast(1f)
            val drawn = TextUtils.ellipsize(label, pillPaint, availLen, TextUtils.TruncateAt.END).toString()
            canvas.save()
            canvas.translate(width * 0.5f, height * 0.5f)
            canvas.rotate(-90f + textRotationDegrees)
            canvas.drawText(drawn, 0f, baselineOffset, pillPaint)
            canvas.restore()
        } else {
            val availLen = (width - 8f * density).coerceAtLeast(1f)
            val drawn = TextUtils.ellipsize(label, pillPaint, availLen, TextUtils.TruncateAt.END).toString()
            if (textRotationDegrees != 0f) {
                canvas.save()
                canvas.translate(width * 0.5f, height * 0.5f)
                canvas.rotate(textRotationDegrees)
                canvas.drawText(drawn, 0f, baselineOffset, pillPaint)
                canvas.restore()
            } else {
                canvas.drawText(drawn, width * 0.5f, height * 0.5f + baselineOffset, pillPaint)
            }
        }
    }
}
