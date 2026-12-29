package com.nico.pixelprocam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min

/**
 * Mirino Picture-in-Picture LIVE stile Google Camera per zoom >= 15x:
 * - Di norma lo disegna il mirino stesso con le immagini che ha già ([follow], ZoomMiniature): nessuna pausa.
 * - Modalità Hardware Dual-Stream (Pixel & multi-camera logiche): contiene un vero TextureView live
 *   collegato al sensore fisico ampio (Tele 5x nativo o Principale 1x) -> video continuo nitido, ZERO scie!
 * - Modalità Fallback sicura (durante registrazione CameraX avviata a 1x o telefoni single-stream):
 *   mostra direttamente il fotogramma live pulito a pieno riquadro senza alcun mosaico a timbri -> ZERO scie!
 */
class ZoomMinimapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val cornerRadius = 11f * density

    // Vero TextureView hardware per lo stream fisico ampio in tempo reale (Strada 1)
    val pipTextureView: TextureView = TextureView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        visibility = View.GONE
        isClickable = false
        isFocusable = false
    }

    var isHardwareLiveStreamActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                pipTextureView.visibility = if (value) View.VISIBLE else View.GONE
                invalidate()
            }
        }

    private var viewfinder: ZoomViewfinder? = null
    private var painted: PaintedSurface? = null
    private var drawnFov = 0f

    /**
     * Da qui in poi il riquadro lo disegna [source], insieme al mirino e senza toccare la fotocamera. Null = non più.
     */
    fun follow(source: ZoomViewfinder?) {
        if (viewfinder === source) return
        viewfinder?.showsMiniature = false
        painted?.close()
        painted = null
        viewfinder = source
        reticleLeadNormX = 0f
        reticleLeadNormY = 0f
        if (source == null) {
            pipTextureView.surfaceTextureListener = null
            isHardwareLiveStreamActive = false
            return
        }
        source.showsMiniature = true
        pipTextureView.alpha = 1f
        isHardwareLiveStreamActive = true
        painted = PaintedSurface(pipTextureView, source) {
            // Il campo inquadrato dal riquadro è cambiato: il rettangolo va ridisegnato della misura giusta
            if (abs(source.miniatureZoom - drawnFov) > drawnFov * 0.01f) invalidate()
        }
    }

    /** La superficie del riquadro, aperta e chiusa sul thread OpenGL del mirino. */
    private class PaintedSurface(
        view: TextureView, private val source: ZoomViewfinder, private val onPainted: () -> Unit
    ) : TextureView.SurfaceTextureListener {
        private var output: ZoomViewfinder.Output? = null
        private var surface: Surface? = null

        init {
            view.surfaceTextureListener = this
            if (view.isAvailable) view.surfaceTexture?.let { open(it) }
        }

        private fun open(texture: SurfaceTexture) = source.executor.execute {
            if (output == null) {
                val s = Surface(texture)
                output = source.openMiniature(s)
                if (output == null) s.release() else surface = s
            }
        }

        fun close(texture: SurfaceTexture? = null) = source.executor.execute {
            output?.let { source.closeOutput(it) }
            output = null
            surface?.release()
            surface = null
            texture?.release()
        }

        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open(texture)

        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
            // La libera il thread che ci sta disegnando, quando ha finito
            close(texture)
            return false
        }

        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = onPainted()
    }

    var displayFovZoom: Float = 5.0f
        set(value) {
            val clamped = value.coerceIn(1.0f, 14.0f)
            if (field != clamped) {
                field = clamped
                if (visibility == View.VISIBLE) invalidate()
            }
        }

    var referenceZoom: Float = 5.0f
        set(value) {
            val clamped = value.coerceIn(0.5f, 14.0f)
            field = clamped
            if (!isHardwareLiveStreamActive) {
                displayFovZoom = clamped.coerceIn(4.2f, 8.2f)
            }
            if (visibility == View.VISIBLE) invalidate()
        }

    var referenceBitmap: Bitmap? = null
        set(value) {
            field = value
            if (visibility == View.VISIBLE && !isHardwareLiveStreamActive) invalidate()
        }

    var currentZoom: Float = 15.0f
        set(value) {
            val clamped = value.coerceIn(1.0f, 120.0f)
            if (field != clamped) {
                field = clamped
                if (visibility == View.VISIBLE) invalidate()
            }
        }

    var isStabilized: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (visibility == View.VISIBLE) invalidate()
            }
        }

    var isExpanded: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var styleColorFilter: ColorFilter? = null
        set(value) {
            field = value
            bmpPaint.colorFilter = value
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (value != null) {
                    pipTextureView.setRenderEffect(RenderEffect.createColorFilterEffect(value))
                } else {
                    pipTextureView.setRenderEffect(null)
                }
            }
            if (visibility == View.VISIBLE) invalidate()
        }

    var onToggleExpand: (() -> Unit)? = null
    var onRecenterTap: (() -> Unit)? = null

    private var liveFallbackBitmap: Bitmap? = null
    private var reticleLeadNormX: Float = 0f
    private var reticleLeadNormY: Float = 0f
    private var lastNormX: Float = 0f
    private var lastNormY: Float = 0f

    private val clipPath = Path()
    private val viewRect = RectF()
    private val srcRect = Rect()
    private val reticleRect = RectF()
    private val expandBtnRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE111318.toInt()
        style = Paint.Style.FILL
    }

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val reticleShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66000000
        strokeWidth = 3.8f * density
        style = Paint.Style.STROKE
    }

    private val reticleYellowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFDD663.toInt()
        strokeWidth = 2.2f * density
        style = Paint.Style.STROKE
    }

    private val reticleStablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFEA59.toInt()
        strokeWidth = 2.6f * density
        style = Paint.Style.STROKE
    }

    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDFDD663.toInt()
        strokeWidth = 1.4f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEBFFFFFF.toInt()
        strokeWidth = 1.6f * density
        style = Paint.Style.STROKE
    }

    private val expandBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB814171D.toInt()
        style = Paint.Style.FILL
    }

    private val expandIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 1.7f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val cornerArrowPath = Path()
    private var downX = 0f
    private var downY = 0f

    init {
        setWillNotDraw(false)
        addView(pipTextureView)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
            }
        }
        clipToOutline = true
    }

    fun resetOffsetSilent() {
        lastNormX = 0f
        lastNormY = 0f
        reticleLeadNormX = 0f
        reticleLeadNormY = 0f
        if (visibility == View.VISIBLE) invalidate()
    }

    fun setOrientationOffset(normX: Float, normY: Float) {
        val dx = normX - lastNormX
        val dy = normY - lastNormY
        lastNormX = normX
        lastNormY = normY
        // Qui il contorno scorre davvero con il telefono: il rettangolo resta al centro
        if (viewfinder != null) return
        reticleLeadNormX = (reticleLeadNormX * 0.72f + (dx * 0.30f)).coerceIn(-0.055f, 0.055f)
        reticleLeadNormY = (reticleLeadNormY * 0.72f + (dy * 0.30f)).coerceIn(-0.055f, 0.055f)
        if (visibility == View.VISIBLE) invalidate()
    }

    /**
     * Aggiornamento pulito in modalità fallback (nessun accumulo/stamping su mosaico -> zero scie!).
     */
    fun updateFallbackLiveFrame(liveBmp: Bitmap) {
        if (liveBmp.isRecycled) return
        liveFallbackBitmap = liveBmp
        reticleLeadNormX *= 0.80f
        reticleLeadNormY *= 0.80f
        if (abs(reticleLeadNormX) < 0.001f) reticleLeadNormX = 0f
        if (abs(reticleLeadNormY) < 0.001f) reticleLeadNormY = 0f
        if (visibility == View.VISIBLE && !isHardwareLiveStreamActive) {
            invalidate()
        }
    }

    fun clearFallbackState() {
        liveFallbackBitmap = null
        reticleLeadNormX = 0f
        reticleLeadNormY = 0f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        viewRect.set(0f, 0f, w.toFloat(), h.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(viewRect, cornerRadius, cornerRadius, Path.Direction.CW)
        invalidateOutline()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Quando il dual-stream hardware è attivo, pipTextureView disegna il vero video live in dispatchDraw.
        // In modalità fallback disegniamo il fotogramma live pulito a tutto riquadro (ZERO scia / ZERO mosaico).
        if (!isHardwareLiveStreamActive) {
            val viewRatio = w / h
            val fallbackBmp = liveFallbackBitmap?.takeIf { !it.isRecycled }
                ?: referenceBitmap?.takeIf { !it.isRecycled }
            if (fallbackBmp != null) {
                computeCenterCropSrc(fallbackBmp.width, fallbackBmp.height, viewRatio, srcRect)
                canvas.drawBitmap(fallbackBmp, srcRect, viewRect, bmpPaint)
            }
        }
        canvas.restore()
    }

    override fun dispatchDraw(canvas: Canvas) {
        // 1. Disegna il figlio pipTextureView (vero video live wide/tele quando attivo)
        super.dispatchDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.save()
        canvas.clipPath(clipPath)

        // 2. Rettangolo giallo centrato proporzionale allo zoom reale (displayFovZoom / currentZoom)
        val fov = viewfinder?.miniatureZoom ?: displayFovZoom
        drawnFov = fov
        val ratio = (fov / currentZoom.coerceAtLeast(1f)).coerceIn(0.11f, 0.78f)
        val boxW = (w * ratio).coerceAtLeast(14f * density)
        val boxH = (h * ratio).coerceAtLeast(18f * density)

        val pad = 3.5f * density
        val minCx = boxW * 0.5f + pad
        val maxCx = w - boxW * 0.5f - pad
        val minCy = boxH * 0.5f + pad
        val maxCy = h - boxH * 0.5f - pad
        val rawCx = w * 0.5f + reticleLeadNormX * w
        val rawCy = h * 0.5f + reticleLeadNormY * h
        val boxCx = rawCx.coerceIn(minCx.coerceAtMost(maxCx), maxCx.coerceAtLeast(minCx))
        val boxCy = rawCy.coerceIn(minCy.coerceAtMost(maxCy), maxCy.coerceAtLeast(minCy))

        reticleRect.set(boxCx - boxW * 0.5f, boxCy - boxH * 0.5f, boxCx + boxW * 0.5f, boxCy + boxH * 0.5f)
        val rCorner = 3.5f * density

        // Se il riquadro mostra già tutto e solo ciò che si inquadra non c'è niente da delimitare
        if (fov < currentZoom * 0.95f) {
            canvas.drawRoundRect(reticleRect, rCorner, rCorner, reticleShadowPaint)
            val strokePaint = if (isStabilized) reticleStablePaint else reticleYellowPaint
            canvas.drawRoundRect(reticleRect, rCorner, rCorner, strokePaint)
        }

        // Mirino a croce centrale su zoom spinti (>= 35x)
        if (currentZoom >= 35f) {
            val tick = min(boxW, boxH) * 0.24f
            canvas.drawLine(boxCx - tick, boxCy, boxCx + tick, boxCy, crosshairPaint)
            canvas.drawLine(boxCx, boxCy - tick, boxCx, boxCy + tick, crosshairPaint)
        }

        // 3. Tasto compatto in basso a destra con 4 frecce diagonali (stile Google Camera)
        val btnSize = 25f * density
        val btnMargin = 6f * density
        expandBtnRect.set(
            w - btnMargin - btnSize,
            h - btnMargin - btnSize,
            w - btnMargin,
            h - btnMargin
        )
        canvas.drawRoundRect(expandBtnRect, 6.5f * density, 6.5f * density, expandBgPaint)
        drawFourCornerArrows(canvas, expandBtnRect, inward = isExpanded)

        canvas.restore()

        // 4. Bordo bianco nitido esterno
        val halfStroke = borderPaint.strokeWidth * 0.5f
        canvas.drawRoundRect(
            halfStroke,
            halfStroke,
            w - halfStroke,
            h - halfStroke,
            cornerRadius,
            cornerRadius,
            borderPaint
        )
    }

    private fun drawFourCornerArrows(canvas: Canvas, rect: RectF, inward: Boolean) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val outer = rect.width() * 0.29f
        val inner = rect.width() * 0.11f
        val arm = rect.width() * 0.16f

        val dirs = arrayOf(
            Pair(-1f, -1f),
            Pair(1f, -1f),
            Pair(-1f, 1f),
            Pair(1f, 1f)
        )
        for ((sx, sy) in dirs) {
            val tipX = cx + sx * (if (inward) inner else outer)
            val tipY = cy + sy * (if (inward) inner else outer)
            val tailX = cx + sx * (if (inward) outer else inner)
            val tailY = cy + sy * (if (inward) outer else inner)

            canvas.drawLine(tailX, tailY, tipX, tipY, expandIconPaint)

            val hDir = if (inward) sx else -sx
            val vDir = if (inward) sy else -sy
            cornerArrowPath.reset()
            cornerArrowPath.moveTo(tipX + hDir * arm, tipY)
            cornerArrowPath.lineTo(tipX, tipY)
            cornerArrowPath.lineTo(tipX, tipY + vDir * arm)
            canvas.drawPath(cornerArrowPath, expandIconPaint)
        }
    }

    private fun computeCenterCropSrc(bmpW: Int, bmpH: Int, viewRatio: Float, out: Rect) {
        val bmpRatio = bmpW.toFloat() / bmpH.coerceAtLeast(1)
        val safeViewRatio = viewRatio.coerceAtLeast(0.1f)
        if (bmpRatio > safeViewRatio) {
            val newW = (bmpH * safeViewRatio).toInt().coerceIn(1, bmpW)
            val left = (bmpW - newW) / 2
            out.set(left, 0, left + newW, bmpH)
        } else {
            val newH = (bmpW / safeViewRatio).toInt().coerceIn(1, bmpH)
            val top = (bmpH - newH) / 2
            out.set(0, top, bmpW, top + newH)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != View.VISIBLE) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val slop = 18f * density
                if (abs(event.x - downX) <= slop && abs(event.y - downY) <= slop) {
                    val hitMargin = 10f * density
                    val hitExpand = event.x >= (expandBtnRect.left - hitMargin) &&
                        event.y >= (expandBtnRect.top - hitMargin)
                    if (hitExpand) {
                        onToggleExpand?.invoke()
                    } else {
                        onRecenterTap?.invoke()
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }
}
