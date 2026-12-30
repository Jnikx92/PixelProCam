package com.nico.pixelprocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import androidx.core.graphics.ColorUtils
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * La scala dello zoom: dove sta ogni numero sulla barra. Tra un numero e il successivo c'è sempre la stessa distanza e lo
 * zoom cresce in proporzione; oltre l'ultimo numero la barra si allunga fino a [most]. Niente classi Android.
 */
class ZoomScale(val stops: FloatArray, val most: Float) {
    private val all = if (most > stops.last() * 1.02f) stops + most else stops

    val first: Float get() = all.first()
    val last: Float get() = all.last()
    /** Quanti passi ha la scala, compreso il tratto senza numeri. */
    val length: Float get() = (all.size - 1).toFloat()

    fun positionOf(zoom: Float): Float {
        if (all.size < 2) return 0f
        var i = 0
        while (i < all.size - 2 && zoom > all[i + 1]) i++
        return i + ln(max(zoom, 0.01f) / all[i]) / ln(all[i + 1] / all[i])
    }

    fun zoomAt(position: Float): Float {
        if (all.size < 2) return all[0]
        val v = position.coerceIn(0f, length)
        val i = min(all.size - 2, v.toInt())
        return all[i] * (all[i + 1] / all[i]).pow(v - i)
    }

    /** Il numero dopo, per il tocco su Zoom+: dopo l'ultimo si ricomincia da 1. */
    fun after(zoom: Float): Float = stops.firstOrNull { it > zoom * 1.02f } ?: if (stops.any { abs(it - 1f) < 0.01f }) 1f else stops[0]

    /** Vero se tra i due zoom c'è un numero della barra: lì si sente uno scatto. */
    fun crosses(from: Float, to: Float): Boolean = all.any { (from - it) * (to - it) < 0f || (to == it && from != it) }

    override fun equals(other: Any?) = other is ZoomScale && other.all.contentEquals(all) && other.stops.size == stops.size
    override fun hashCode() = all.contentHashCode()

    companion object {
        /** Un modo solo di scrivere lo zoom, ovunque: "0,5×", "1×", "4,6×", "23×". */
        fun label(zoom: Float): String {
            if (zoom >= 9.95f) return "${zoom.roundToInt()}×"
            val tenths = (zoom * 10f).roundToInt()
            return if (tenths % 10 == 0) "${tenths / 10}×" else String.format(Locale.ITALY, "%.1f×", tenths / 10f)
        }
    }
}

/**
 * La barra dello zoom: vetro sopra l'immagine, i numeri fermi e una pillola che dice dove si è. C'è un numero solo, quello
 * nella pillola: la barra non ne tiene uno suo, mostra lo zoom che le viene dato. Mentre si trascina la pillola è una goccia.
 */
class ZoomBarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    interface Listener {
        /** Dito appoggiato su un numero, prima ancora che si alzi: la fotocamera può cominciare a prepararsi. */
        fun onPress(zoom: Float)
        fun onStop(zoom: Float)
        fun onDragStart()
        fun onDrag(zoom: Float)
        fun onDragEnd()
        fun onLetGo()
    }

    private val density = resources.displayMetrics.density
    private val step = 54f * density
    private val half = 24f * density
    private val number = Fonts.paint(16f * density, 600).apply { color = 0xFFFFFFFF.toInt() }
    private val big = Fonts.paint(16f * density, 750)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val drop = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cap = RectF()
    private val pill = RectF()
    private val glass = GlassPlate(this)
    private val spots = ArrayList<View>()
    private val held = Spring(0f, 420f, 24f)
    private val motion = Motion { dt -> val m = held.step(dt); invalidate(); m }
    private val slop = max(5f * density, ViewConfiguration.get(context).scaledTouchSlop * 0.7f)

    var listener: Listener? = null
    var colors = PhoneColors(context)
        set(value) { field = value; invalidate() }
    var backdrop: Backdrop?
        get() = glass.backdrop
        set(value) { glass.backdrop = value }
    var turn = 0f
        set(value) { if (field != value) { field = value; invalidate() } }

    var scale = ZoomScale(floatArrayOf(1f, 2f), 2f)
        set(value) {
            if (field == value) return
            field = value
            rebuild()
        }

    /** Lo zoom mostrato. È lo stesso valore che muove l'immagine, mai una copia addolcita. */
    var zoom = 1f
        set(value) {
            if (field == value) return
            field = value
            text = ZoomScale.label(value)
            invalidate()
        }
    private var text = "1×"

    /** Qualcuno sta trascinando lo zoom: la barra, Zoom+, le due dita o lo scatto tenuto premuto. */
    var dragging = false
        set(value) {
            if (field == value) return
            field = value
            held.target = if (value) 1f else 0f
            if (isAttachedToWindow && Motion.wanted) motion.start() else { held.jump(held.target); invalidate() }
        }

    init {
        setWillNotDraw(false)
        rebuild()
    }

    private fun rebuild() {
        removeAllViews()
        spots.clear()
        for (z in scale.stops) {
            // Il disegno lo fa la barra; questi servono a chi usa TalkBack
            val spot = object : View(context) {
                override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
            }
            spot.isClickable = true
            spot.contentDescription = "Zoom ${ZoomScale.label(z)}"
            spot.setOnClickListener { listener?.onStop(z) }
            spots.add(spot)
            addView(spot)
        }
        requestLayout()
        invalidate()
    }

    private fun xOf(position: Float) = width / 2f + (position - (scale.stops.size - 1) / 2f) * step

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        val w = MeasureSpec.makeMeasureSpec((50f * density).toInt(), MeasureSpec.EXACTLY)
        val h = MeasureSpec.makeMeasureSpec((48f * density).toInt(), MeasureSpec.EXACTLY)
        for (s in spots) s.measure(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val y = ((height - 48f * density) / 2f).toInt()
        spots.forEachIndexed { i, s ->
            val x = (xOf(i.toFloat()) - s.measuredWidth / 2f).toInt()
            s.layout(x, y, x + s.measuredWidth, y + s.measuredHeight)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        held.jump(held.target)
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        val y = height / 2f
        val x = xOf(scale.positionOf(zoom.coerceIn(scale.first, scale.last)))
        val n = scale.stops.size
        cap.set(xOf(0f) - 30f * density, y - half, max(xOf(n - 1f), x) + 30f * density, y + half)
        glass.draw(canvas, cap, half, density, colors.panel)
        val hold = held.value.coerceIn(0f, 1f)

        if (hold > 0f) {
            paint.color = fade(0xFFFFFFFF.toInt(), 0.75f * hold)
            for (i in 0 until scale.length.roundToInt()) for (f in DOTS) {
                val at = xOf(i + f)
                if (abs(at - x) > 40f * density && at < cap.right - 12f * density) canvas.drawCircle(at, y, 1.5f * density, paint)
            }
        }
        scale.stops.forEachIndexed { i, z ->
            val at = xOf(i.toFloat())
            val seen = ((abs(at - x) / density - 36f) / 10f).coerceIn(0f, 1f)
            if (seen > 0f) {
                number.alpha = (255 * seen).toInt()
                write(canvas, ZoomScale.label(z).dropLast(1), at, y, number)
            }
        }

        val s = 1f + 0.16f * held.value
        pill.set(x - 26f * density * s, y - 20f * density * s, x + 26f * density * s, y + 20f * density * s)
        val r = pill.height() / 2f
        paint.color = ColorUtils.blendARGB(colors.accent, 0x33FFFFFF, hold)
        canvas.drawRoundRect(pill, r, r, paint)
        // Il bordo di luce: tenue da ferma, pieno quando è una goccia
        if (drop.shader == null || shadedAt != y) {
            shadedAt = y
            rim.shader = LinearGradient(0f, y - 24f * density, 0f, y + 24f * density, intArrayOf(0xF2FFFFFF.toInt(), 0x2EFFFFFF, 0x73FFFFFF), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            drop.shader = LinearGradient(0f, y - 24f * density, 0f, y + 6f * density, 0x4DFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(pill, r, r, drop)
        rim.strokeWidth = (0.8f + 0.7f * hold) * density
        rim.alpha = (110 + 145 * hold).toInt()
        pill.inset(rim.strokeWidth / 2f, rim.strokeWidth / 2f)
        canvas.drawRoundRect(pill, r, r, rim)
        big.color = ColorUtils.blendARGB(colors.onAccent, 0xFFFFFFFF.toInt(), hold)
        big.textSize = 16f * density * (1f + 0.12f * hold)
        write(canvas, text, x, y, big)
    }

    private var shadedAt = Float.NaN

    private fun write(canvas: Canvas, word: String, x: Float, y: Float, with: Paint) {
        if (turn == 0f) {
            canvas.drawText(word, x, Fonts.baseline(with, y), with)
            return
        }
        canvas.save()
        canvas.rotate(turn, x, y)
        canvas.drawText(word, x, Fonts.baseline(with, y), with)
        canvas.restore()
    }

    // Il dito parla con la barra intera: un tocco va al numero, trascinando si scorre
    override fun onInterceptTouchEvent(ev: MotionEvent) = true

    private var downX = 0f
    private var pressed = -1
    private var moved = false

    private fun stopAt(x: Float): Int {
        val i = ((x - xOf(0f)) / step).roundToInt()
        return if (i in scale.stops.indices && abs(x - xOf(i.toFloat())) <= step * 0.52f) i else -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Fuori dal vetro il tocco è per l'immagine
                if (event.x < cap.left - 6f * density || event.x > cap.right + 6f * density || abs(event.y - height / 2f) > half + 6f * density) return false
                downX = event.x
                moved = false
                pressed = stopAt(event.x)
                parent?.requestDisallowInterceptTouchEvent(true)
                if (pressed >= 0) listener?.onPress(scale.stops[pressed])
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && abs(event.x - downX) > slop) {
                    moved = true
                    listener?.onLetGo()
                    listener?.onDragStart()
                }
                if (moved) listener?.onDrag(scale.zoomAt((event.x - xOf(0f)) / step))
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (moved) listener?.onDragEnd()
                else if (pressed >= 0) listener?.onStop(scale.stops[pressed])
                else listener?.onLetGo()
                moved = false
                pressed = -1
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (moved) listener?.onDragEnd() else listener?.onLetGo()
                moved = false
                pressed = -1
                return true
            }
        }
        return false
    }

    private companion object {
        val DOTS = floatArrayOf(0.36f, 0.5f, 0.64f)
    }
}

/** Cursore di un controllo manuale: la parte piena arriva dove si è, con l'icona e il valore scritti sopra. */
class LevelSlider @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val path = android.graphics.Path()
    private val words = Fonts.paint(16f * density, 700)
    private val at = Spring(0f, 700f, 48f, 0.0008f)
    private val motion = Motion { dt -> val m = at.step(dt); invalidate(); m }
    private val glass = GlassPlate(this)

    var colors = PhoneColors(context)
        set(value) { field = value; invalidate() }
    var backdrop: Backdrop?
        get() = glass.backdrop
        set(value) { glass.backdrop = value }
    var overImage = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var glyph: Glyph? = null
        set(value) { field = value; invalidate() }
    var label = ""
        set(value) { if (field != value) { field = value; contentDescription = value; invalidate() } }
    /** Numero di tacche e tacca attuale. */
    var steps = 100
    var progress = 0
        private set
    var onSlide: ((Int) -> Unit)? = null
    var onDone: (() -> Unit)? = null

    fun show(steps: Int, progress: Int, animate: Boolean) {
        this.steps = max(1, steps)
        this.progress = progress.coerceIn(0, this.steps)
        at.target = this.progress / this.steps.toFloat()
        if (animate && isAttachedToWindow && Motion.wanted) motion.start() else { at.jump(at.target); invalidate() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        at.jump(at.target)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val from = START * density
                val to = width - END * density
                val next = ((event.x - from) / max(1f, to - from) * steps).roundToInt().coerceIn(0, steps)
                if (next != progress) {
                    show(steps, next, animate = true)
                    onSlide?.invoke(next)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onDone?.invoke()
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val h = 40f * density
        val top = (height - h) / 2f
        val x = START * density + at.value.coerceIn(0f, 1f) * (width - (START + END) * density)
        val soft = 18f * density
        val hard = 4f * density
        box.set(x + 6f * density, top, width.toFloat(), top + h)
        if (box.width() > hard) {
            path.rewind()
            path.addRoundRect(box, floatArrayOf(hard, hard, soft, soft, soft, soft, hard, hard), android.graphics.Path.Direction.CW)
            if (overImage) {
                canvas.save(); canvas.clipPath(path); glass.draw(canvas, box, 0f, density, colors.panel); canvas.restore()
            } else {
                paint.color = colors.key
                canvas.drawPath(path, paint)
            }
        }
        box.set(0f, top, x - 6f * density, top + h)
        path.rewind()
        path.addRoundRect(box, floatArrayOf(soft, soft, hard, hard, hard, hard, soft, soft), android.graphics.Path.Direction.CW)
        paint.color = colors.accent
        canvas.drawPath(path, paint)
        canvas.drawRoundRect(x - 2f * density, 0f, x + 2f * density, height.toFloat(), 2f * density, 2f * density, paint)
        glyph?.draw(canvas, 24f * density, height / 2f, 24f * density, colors.onAccent)
        val inside = x > width * 0.55f
        words.color = if (inside) colors.onAccent else colors.text
        words.textAlign = if (inside) Paint.Align.LEFT else Paint.Align.RIGHT
        canvas.drawText(label, if (inside) 46f * density else width - 18f * density, Fonts.baseline(words, height / 2f), words)
    }

    private companion object {
        /** Dove comincia e dove finisce la corsa, in dp: il primo tratto è dell'icona. */
        const val START = 50f
        const val END = 14f
    }
}

/** Il cerchio del fuoco e, accanto, la luce: si trascina il dito in su o in giù per schiarire o scurire. */
class FocusView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; color = 0xFFFFFFFF.toInt() }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f * density; color = 0x26000000 }
    private val size = Spring(1f, 420f, 24f)
    private val meter = RectF()
    private val clip = android.graphics.Path()
    private val glass = GlassPlate(this)
    private val motion = Motion { dt ->
        val m = size.step(dt)
        if (closing > 0f) { closing -= dt; if (closing <= 0f) { shown = false; animate().alpha(0f).setDuration(180L).start() } }
        invalidate()
        m || closing > 0f
    }
    private var closing = 0f
    private var fx = 0f
    private var fy = 0f

    var colors = PhoneColors(context)
    var backdrop: Backdrop?
        get() = glass.backdrop
        set(value) { glass.backdrop = value }
    var shown = false
        private set
    /** Fuoco e luce bloccati tenendo premuto: il cerchio resta. */
    var locked = false
        private set
    /** Luce scelta, da -1 a 1. */
    var light = 0f
        set(value) { field = value; invalidate() }
    /** Fin dove può arrivare il misuratore, in basso: sotto c'è la barra dello zoom. */
    var floor = 0f

    fun aim(x: Float, y: Float, lock: Boolean) {
        val m = 42f * density
        fx = x.coerceIn(m, max(m, width - m))
        fy = y.coerceIn(m, max(m, (if (floor > 0f) floor else height.toFloat()) - m))
        locked = lock
        shown = true
        light = 0f
        animate().cancel()
        alpha = 1f
        closing = if (lock) 0f else 2.6f
        size.value = 1.5f
        size.target = if (lock) 0.88f else 1f
        if (Motion.wanted) motion.start() else { size.jump(size.target); stayAwake() }
    }

    /** Si sta regolando la luce: il cerchio resta ancora un po'. */
    fun stayAwake() {
        if (!shown || locked) return
        closing = 2.6f
        motion.start()
    }

    fun hide() {
        locked = false
        shown = false
        closing = 0f
        animate().cancel()
        alpha = 0f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
    }

    override fun onDraw(canvas: Canvas) {
        if (alpha == 0f || width == 0) return
        val r = 32f * density * size.value
        canvas.drawCircle(fx, fy, r, shadow)
        canvas.drawCircle(fx, fy, r, ring)
        if (locked) {
            Glyphs.lockShut.draw(canvas, fx, fy - r - 18f * density, 20f * density, 0xFFFFFFFF.toInt())
        }
        val left = if (fx > width - 86f * density) fx - 82f * density else fx + 46f * density
        val h = 120f * density
        val most = (if (floor > 0f) floor else height.toFloat()) - h - 10f * density
        val top = (fy - h / 2f).coerceIn(14f * density, max(14f * density, most))
        meter.set(left, top, left + 36f * density, top + h)
        val round = 18f * density
        glass.draw(canvas, meter, round, density, colors.panel)
        clip.rewind()
        clip.addRoundRect(meter, round, round, android.graphics.Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        val full = h * (0.5f + 0.44f * light)
        paint.color = colors.accent
        canvas.drawRect(meter.left, meter.bottom - full, meter.right, meter.bottom, paint)
        canvas.restore()
        Glyphs.sun.draw(canvas, meter.centerX(), meter.bottom - 19f * density, 22f * density, if (light > -0.7f) colors.onAccent else 0xFFFFFFFF.toInt())
    }
}
