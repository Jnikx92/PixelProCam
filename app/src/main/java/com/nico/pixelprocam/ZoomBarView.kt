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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * La barra dello zoom: vetro sopra l'immagine, i numeri fermi e una pillola che dice dove si è. C'è un numero solo, quello
 * nella pillola: la barra non ne tiene uno suo, mostra lo zoom che le viene dato. Mentre si trascina la pillola è una goccia.
 * Oltre l'ultimo numero si allunga verso sinistra, e a destra resta libero il posto della mano: vedi [BarShape].
 */
class ZoomBarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    interface Listener {
        /** Un dito si è appoggiato sulla barra, in qualunque punto, o si è alzato. */
        fun onFinger(down: Boolean)
        /** Dito appoggiato su un numero, prima ancora che si alzi: la fotocamera può cominciare a prepararsi. */
        fun onPress(zoom: Float)
        fun onStop(zoom: Float)
        fun onDragStart()
        fun onDrag(zoom: Float)
        fun onDragEnd()
        fun onLetGo()
    }

    private val density = resources.displayMetrics.density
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
    /** La barra che diventa un'altra, e come dev'essere e come si vede in questo momento. */
    private val morph = BarMorph()
    private val goal = BarMorph.Look()
    private val before = BarMorph.Look()
    private val look = BarMorph.Look()
    private val motion = Motion { dt ->
        val a = held.step(dt)
        val b = morph.step(dt)
        invalidate()
        a || b
    }
    private val slop = max(5f * density, ViewConfiguration.get(context).scaledTouchSlop * 0.7f)

    var listener: Listener? = null
    var colors = PhoneColors.first(context)
        set(value) { field = value; invalidate() }
    var backdrop: Backdrop?
        get() = glass.backdrop
        set(value) { glass.backdrop = value }
    var turn = 0f
        set(value) { if (field != value) { field = value; invalidate() } }

    var scale = ZoomScale(floatArrayOf(1f, 2f), 2f)
        set(value) {
            if (field == value) return
            change {
                field = value
                // Cambiando modalità o fotocamera con il dito già sulla barra: quel numero può non esserci più, e l'app si chiudeva
                pressed = -1
                rebuild()
            }
        }

    /** In questa modalità accanto alla barra, da 15x in su, può comparire la mano: il suo posto resta libero. */
    var hand = false
        set(value) {
            if (field == value) return
            change {
                field = value
                rebuild()
            }
        }

    /**
     * Vero da quando si cambia modalità o fotocamera a quando si vede la nuova: anche lo zoom, che in quella può essere un altro, ci arriva
     * scivolando. Negli altri momenti la barra mostra lo zoom di adesso, senza addolcirlo.
     */
    var passing = false

    private var shape = BarShape(0f, 1, 0f, false)

    /** Cambia la barra con [what] senza stacchi: ciò che si vede resta dov'è, e da lì va al posto nuovo. */
    private inline fun change(what: () -> Unit) {
        val slides = slidesNow()
        if (slides) aim(before)
        what()
        if (!slides) return
        aim(goal)
        morph.turn(before, goal)
        motion.start()
    }

    private fun slidesNow() = width > 0 && isLaidOut && isShown && Motion.wanted

    /** Il numero 1 è quello da cui si contano gli altri: dietro e davanti c'è sempre. */
    private val anchor: Int get() = max(0, scale.stops.indexOfFirst { abs(it - 1f) < 0.01f })

    /** Dove deve stare ogni cosa, con lo zoom e i numeri di adesso. */
    private fun aim(into: BarMorph.Look) {
        val now = position
        val zero = shape.zero(now)
        into.step = shape.step
        into.one = zero + anchor * shape.step
        into.left = shape.left(now)
        into.right = shape.right(now)
        into.pill = zero + now * shape.step
        into.zoom = ln(max(zoom, 0.01f))
    }

    /** Il bordo sinistro e quello destro del vetro come si vedono adesso, in dp, al posto 0 e al posto 2 di [out]. */
    fun sides(out: FloatArray) {
        aim(goal)
        morph.seen(goal, look)
        out[0] = look.left
        out[2] = look.right
    }

    /** Il centro della mano, in dp, su uno schermo largo [wide] dp. */
    fun handX(wide: Float): Float = shapeOn(wide).handX

    private fun shapeOn(wide: Float) = BarShape(wide, scale.stops.size, scale.length, hand)

    private fun fit() {
        shape = shapeOn(width / density)
        slide()
    }

    /** Lo zoom mostrato. È lo stesso valore che muove l'immagine, mai una copia addolcita. */
    var zoom = 1f
        set(value) {
            if (field == value) return
            if (passing && !dragging) change { field = value } else field = value
            text = ZoomScale.label(value)
            slide()
            invalidate()
        }

    private val position: Float get() = scale.positionOf(zoom.coerceIn(scale.first, scale.last))

    /** I posti per chi usa TalkBack seguono i numeri quando la barra scorre. */
    private fun slide() {
        val by = -shape.slid(position) * shape.step * density
        for (s in spots) s.translationX = by
    }
    private var text = "1×"

    /** Qualcuno sta trascinando lo zoom: la barra, Zoom+, le due dita o lo scatto tenuto premuto. */
    var dragging = false
        set(value) {
            if (field == value) return
            field = value
            // Il dito comanda subito, anche se si sta ancora passando a un'altra modalità
            if (value) passing = false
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
        val words = scale.stops.map { ZoomScale.label(it).dropLast(1) }
        morph.rename(words, FloatArray(words.size) { number.measureText(words[it]) / 2f / density }, anchor, slidesNow())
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
        if (width > 0) fit()
        requestLayout()
        invalidate()
    }

    /** Dove si vede adesso il punto [at] della scala. */
    private fun xOf(at: Float): Float {
        aim(goal)
        morph.seen(goal, look)
        return (look.one + (at - anchor) * look.step) * density
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        val w = MeasureSpec.makeMeasureSpec((50f * density).toInt(), MeasureSpec.EXACTLY)
        val h = MeasureSpec.makeMeasureSpec((48f * density).toInt(), MeasureSpec.EXACTLY)
        for (s in spots) s.measure(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fit()
        val y = ((height - 48f * density) / 2f).toInt()
        spots.forEachIndexed { i, s ->
            val x = ((shape.zero(0f) + i * shape.step) * density - s.measuredWidth / 2f).toInt()
            s.layout(x, y, x + s.measuredWidth, y + s.measuredHeight)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        held.jump(held.target)
        morph.settle()
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        val y = height / 2f
        aim(goal)
        morph.seen(goal, look)
        val step = look.step * density
        val zero = (look.one - anchor * look.step) * density
        val x = look.pill * density
        cap.set(look.left * density, y - half, look.right * density, y + half)
        glass.draw(canvas, cap, half, density, colors.panel)
        val hold = held.value.coerceIn(0f, 1f)

        // Puntini e numeri svaniscono prima che la goccia li tocchi, e nessun puntino esce dal vetro
        if (hold > 0f) {
            for (i in 0 until scale.length.roundToInt()) for (f in DOTS) {
                val at = zero + (i + f) * step
                val seen = ZoomScale.dotSeen(at / density, x / density, cap.right / density)
                if (seen == 0f) continue
                paint.color = fade(0xFFFFFFFF.toInt(), 0.75f * hold * seen)
                canvas.drawCircle(at, y, 1.5f * density, paint)
            }
        }
        for (name in morph.names) {
            val seen = morph.seenOf(name, look)
            if (seen > 0f) {
                number.alpha = (255 * seen).toInt()
                write(canvas, name.word, (look.one + name.slot * look.step) * density, y, number)
            }
        }

        val s = 1f + 0.16f * held.value
        val wide = ZoomScale.PILL_HALF * density * s
        pill.set(x - wide, y - 20f * density * s, x + wide, y + 20f * density * s)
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
        write(canvas, if (look.zoom == goal.zoom) text else ZoomScale.label(exp(look.zoom)), x, y, big)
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
    /** Di quanti passi la barra era già scorsa quando il dito si è appoggiato, e quanta strada ha fatto da lì. */
    private var lent = 0f
    private var gone = 0f

    private fun stopAt(x: Float): Int {
        val first = xOf(0f)
        val step = look.step * density
        val i = ((x - first) / step).roundToInt()
        return if (i in scale.stops.indices && abs(x - xOf(i.toFloat())) <= step * 0.52f) i else -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Fuori dal vetro il tocco è per l'immagine
                if (event.x < cap.left - 6f * density || event.x > cap.right + 6f * density || abs(event.y - height / 2f) > half + 6f * density) return false
                downX = event.x
                moved = false
                lent = shape.slid(position)
                gone = 0f
                pressed = stopAt(event.x)
                parent?.requestDisallowInterceptTouchEvent(true)
                listener?.onFinger(true)
                if (pressed >= 0) listener?.onPress(scale.stops[pressed])
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && abs(event.x - downX) > slop) {
                    moved = true
                    listener?.onLetGo()
                    listener?.onDragStart()
                }
                // Partiti con la barra già scorsa, pillola e dito non stanno allo stesso punto della scala: ci tornano strada facendo
                gone = max(gone, abs(event.x - downX) / (density * shape.step))
                if (moved) listener?.onDrag(scale.zoomAt(shape.positionAt(event.x / density, lent * max(0f, 1f - gone / BarShape.CATCH))))
                return true
            }
            MotionEvent.ACTION_UP -> {
                listener?.onFinger(false)
                if (moved) listener?.onDragEnd()
                else {
                    val stop = scale.stops.getOrNull(pressed)
                    if (stop != null) listener?.onStop(stop) else listener?.onLetGo()
                }
                moved = false
                pressed = -1
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                listener?.onFinger(false)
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

    var colors = PhoneColors.first(context)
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

/** Il cerchio del fuoco. La luce la misura la fotocamera nel punto toccato: qui non c'è niente da regolare. */
class FocusView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; color = 0xFFFFFFFF.toInt() }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f * density; color = 0x26000000 }
    private val size = Spring(1f, 420f, 24f)
    private val motion = Motion { dt ->
        val m = size.step(dt)
        if (closing > 0f) { closing -= dt; if (closing <= 0f) { shown = false; animate().alpha(0f).setDuration(180L).start() } }
        invalidate()
        m || closing > 0f
    }
    private var closing = 0f
    private var fx = 0f
    private var fy = 0f

    var shown = false
        private set
    /** Fuoco e luce bloccati tenendo premuto: il cerchio resta. */
    var locked = false
        private set
    /** Fin dove può arrivare il cerchio, in basso: sotto c'è la barra dello zoom. */
    var floor = 0f

    fun aim(x: Float, y: Float, lock: Boolean) {
        val m = 42f * density
        fx = x.coerceIn(m, max(m, width - m))
        fy = y.coerceIn(m, max(m, (if (floor > 0f) floor else height.toFloat()) - m))
        locked = lock
        shown = true
        animate().cancel()
        alpha = 1f
        closing = if (lock) 0f else 2.6f
        size.value = 1.5f
        size.target = if (lock) 0.88f else 1f
        if (!Motion.wanted) size.jump(size.target)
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
    }
}
