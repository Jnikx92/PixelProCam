package com.nico.pixelprocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Switch
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Tasto tondo in stile Material 3 Expressive: premuto o acceso diventa un quadrato morbido, con una molla, e acceso prende
 * il colore del tema. Le icone girano col telefono.
 */
class RoundButton @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val box = RectF()
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Sheen()
    private val label = Fonts.paint(10.5f * density, 700)
    private val shape = Spring.quick()
    private val light = Spring(0f, 700f, 52f)
    private val spin = Spring(0f, 210f, 20f, 0.05f)
    private val motion = Motion { dt -> val a = shape.step(dt); val b = light.step(dt); val c = spin.step(dt); invalidate(); a || b || c }

    var colors = PhoneColors.first(context)
        set(value) { field = value; invalidate() }
    var glyph: Glyph? = null
        set(value) { field = value; invalidate() }
    var glyphSize = 26f
        set(value) { field = value; invalidate() }
    var caption: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Il puntino che dice che qualcosa è acceso, senza scriverlo sull'immagine. */
    var dot = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Fondo trasparente, per i tasti che stanno sopra l'immagine. */
    var clear = false
        set(value) { field = value; invalidate() }
    /** Di quanto è girato il telefono: le icone restano dritte per chi guarda. */
    var turn = 0f
        set(value) { if (field != value) { field = value; invalidate() } }

    var on = false
        set(value) {
            if (field == value) return
            field = value
            isSelected = value
            follow()
        }

    private var ready = false

    init {
        isClickable = true
        isFocusable = true
        ready = true
    }

    /** Mezzo giro in più dell'icona: il cambio di fotocamera. */
    fun spinBy(degrees: Float) { spin.target += degrees; run() }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        follow()
    }

    private fun follow() {
        // Chiamata anche dal costruttore della vista, prima che le molle esistano
        if (!ready) return
        shape.target = if (on || isPressed) 1f else 0f
        light.target = if (on) 1f else 0f
        run()
    }

    private fun run() {
        if (isAttachedToWindow && Motion.wanted) motion.start()
        else { shape.jump(shape.target); light.jump(light.target); spin.jump(spin.target); invalidate() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        shape.jump(shape.target); light.jump(light.target); spin.jump(spin.target)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val lit = light.value.coerceIn(0f, 1f)
        box.set(0f, 0f, w, h)
        val round = min(w, h) / 2f
        val soft = round * 0.63f
        val r = max(0f, round + (soft - round) * shape.value)
        path.rewind()
        path.addRoundRect(box, r, r, Path.Direction.CW)
        paint.color = ColorUtils.blendARGB(if (clear) colors.veil else colors.key, colors.accent, lit)
        canvas.drawPath(path, paint)
        sheen.draw(canvas, path, box, density, on)
        // Di colpo a metà: sfumando, per un attimo l'icona avrebbe lo stesso grigio del fondo
        val ink = if (lit > 0.5f) colors.onAccent else colors.text
        val word = caption
        canvas.save()
        if (turn != 0f) canvas.rotate(turn, w / 2f, h / 2f)
        if (word == null) {
            glyph?.draw(canvas, w / 2f, h / 2f, glyphSize * density, ink, spin.value)
        } else {
            glyph?.draw(canvas, w / 2f, h / 2f - 6.5f * density, glyphSize * density, ink)
            label.color = ink
            canvas.drawText(word, w / 2f, h / 2f + 15.5f * density, label)
        }
        canvas.restore()
        if (dot) {
            paint.color = colors.accent
            canvas.drawCircle(w * 0.80f, h * 0.20f, 4.5f * density, paint)
        }
    }
}

/**
 * Gruppo di tasti collegati di Material 3 Expressive: quello scelto si stacca con la sua forma tonda, quello premuto si
 * allarga e stringe i vicini. Serve per le modalità, per Foto e Video, per i nomi degli stili e per ogni scelta delle
 * impostazioni.
 */
class ConnectedGroup @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    class Item(val text: String?, val description: String, val glyph: Glyph? = null, /** Larghezza in dp, scelto e non. */ val wide: Float = 0f, val narrow: Float = 0f)

    private inner class Spot(val index: Int) : View(context) {
        val press = Spring.quick()
        val pick = Spring(0f, 700f, 52f)
        val shape = Spring.quick()
        var natural = 0f
        val rect = RectF()

        init {
            isClickable = true
            isFocusable = true
            setOnClickListener { if (this@ConnectedGroup.isEnabled) onPick?.invoke(index) }
        }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
        override fun drawableStateChanged() {
            super.drawableStateChanged()
            this@ConnectedGroup.follow()
        }
    }

    private val density = resources.displayMetrics.density
    private val spots = ArrayList<Spot>()
    private var items: List<Item> = emptyList()
    private val gap = 3f * density
    private val path = Path()
    private val all = Path()
    private val corners = FloatArray(8)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val span = RectF()
    private val sheens = ArrayList<Sheen>()
    private val label = Fonts.paint(15f * density, 600)
    private val glass = GlassPlate(this)
    private val motion = Motion { dt ->
        var moving = false
        for (s in spots) { moving = s.press.step(dt) or s.pick.step(dt) or s.shape.step(dt) or moving }
        arrange()
        invalidate()
        moving
    }

    var onPick: ((Int) -> Unit)? = null
    var colors = PhoneColors.first(context)
        set(value) { field = value; invalidate() }
    /** Altezza dei tasti, spazio ai lati della scritta, larghezza minima e angoli interni, in dp. */
    var tall = 40f
    var pad = 17f
    var least = 0f
    var inner = 13f
    var textSize = 15f
        set(value) { field = value; label.textSize = value * density; measureText() }
    /** Colore di fondo dei tasti spenti: quello dei tasti, o quello più chiaro dentro le righe dei pannelli. */
    var onPanel = false
    var turn = 0f
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Con l'immagine dietro (16:9 e video) i tasti spenti diventano di vetro. */
    var overImage = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var backdrop: Backdrop?
        get() = glass.backdrop
        set(value) { glass.backdrop = value }

    var chosen = -1
        private set

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    fun setItems(list: List<Item>, pick: Int = chosen) {
        if (list.size == items.size && list.indices.all { list[it].text == items[it].text && list[it].description == items[it].description && list[it].glyph === items[it].glyph }) {
            choose(pick)
            return
        }
        items = list
        removeAllViews()
        spots.clear(); sheens.clear()
        list.forEachIndexed { i, item ->
            val s = Spot(i)
            s.contentDescription = item.description
            spots.add(s); sheens.add(Sheen())
            addView(s)
        }
        chosen = pick
        spots.forEachIndexed { i, s ->
            s.isSelected = i == pick
            s.pick.jump(if (i == pick) 1f else 0f); s.shape.jump(s.pick.value)
        }
        measureText()
        requestLayout()
        invalidate()
    }

    fun choose(index: Int) {
        if (chosen == index) return
        chosen = index
        spots.forEachIndexed { i, s -> s.isSelected = i == index }
        follow()
    }

    /** Centro del tasto [index], per portarlo in vista quando la riga scorre. */
    fun centreOf(index: Int): Float = spots.getOrNull(index)?.rect?.centerX() ?: 0f

    private fun measureText() {
        items.forEachIndexed { i, it ->
            val s = spots.getOrNull(i) ?: return@forEachIndexed
            s.natural = if (it.wide > 0f) it.narrow * density else max(least * density, label.measureText(it.text ?: "") + pad * 2f * density)
        }
    }

    private fun follow() {
        spots.forEachIndexed { i, s ->
            s.press.target = if (s.isPressed) 1f else 0f
            s.pick.target = if (i == chosen) 1f else 0f
            s.shape.target = s.pick.target
        }
        if (isAttachedToWindow && Motion.wanted) motion.start() else settle()
    }

    private fun settle() {
        for (s in spots) { s.press.jump(s.press.target); s.pick.jump(s.pick.target); s.shape.jump(s.shape.target) }
        arrange()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        settle()
    }

    private fun widthOf(i: Int): Float {
        val it = items[i]
        val s = spots[i]
        return if (it.wide > 0f) (it.narrow + (it.wide - it.narrow) * s.shape.value) * density else s.natural
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var w = 0f
        // Con larghezze che cambiano la somma resta la stessa: uno solo è largo
        for (i in items.indices) w += if (items[i].wide > 0f) (if (i == max(0, chosen)) items[i].wide else items[i].narrow) * density else spots[i].natural
        w += gap * max(0, items.size - 1) + paddingLeft + paddingRight
        val h = tall * density + paddingTop + paddingBottom
        val total = (w + 0.5f).toInt()
        val room = MeasureSpec.getSize(widthMeasureSpec)
        val fits = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> room
            MeasureSpec.AT_MOST -> min(total, room)
            else -> total
        }
        setMeasuredDimension(fits, resolveSize((h + 0.5f).toInt(), heightMeasureSpec))
        for (s in spots) s.measure(MeasureSpec.makeMeasureSpec((s.natural + 0.5f).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((tall * density).toInt(), MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = arrange()

    /** Posto di ogni tasto: tutti di seguito, centrati; quello premuto prende qualche punto ai vicini. */
    private fun arrange() {
        if (items.isEmpty() || width == 0) return
        var sum = gap * (items.size - 1)
        for (i in items.indices) sum += widthOf(i)
        val free = (width - paddingLeft - paddingRight).toFloat()
        val squeeze = if (sum > free) free / sum else 1f
        var x = paddingLeft + (free - sum * squeeze) / 2f
        val y = paddingTop.toFloat()
        val h = tall * density
        for (i in items.indices) {
            val w = widthOf(i) * squeeze
            spots[i].rect.set(x, y, x + w, y + h)
            x += w + gap * squeeze
        }
        val grow = 4f * density
        for (i in items.indices) {
            val p = spots[i].press.value * grow
            if (p == 0f) continue
            if (i > 0) { spots[i].rect.left -= p; spots[i - 1].rect.right -= p }
            if (i < items.lastIndex) { spots[i].rect.right += p; spots[i + 1].rect.left += p }
        }
        for (s in spots) {
            val r = s.rect
            val top = (r.centerY() - max(r.height(), 48f * density) / 2f).toInt()
            s.layout((r.left - gap / 2f).toInt(), top, (r.right + gap / 2f).toInt(), top + max(r.height(), 48f * density).toInt())
        }
    }

    private fun shape(i: Int, into: Path) {
        val s = spots[i]
        val r = s.rect
        val outer = min(r.height() / 2f, r.width() / 2f)
        val small = min(inner * density, outer)
        val free = small + (outer - small) * max(0f, s.shape.value)
        val left = if (i == 0) outer else free
        val right = if (i == items.lastIndex) outer else free
        corners[0] = left; corners[1] = left; corners[6] = left; corners[7] = left
        corners[2] = right; corners[3] = right; corners[4] = right; corners[5] = right
        into.addRoundRect(r, corners, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (items.isEmpty()) return
        val faded = isEnabled
        if (overImage) {
            all.rewind()
            span.setEmpty()
            for (i in items.indices) { shape(i, all); span.union(spots[i].rect) }
            canvas.save()
            canvas.clipPath(all)
            glass.draw(canvas, span, 0f, density, colors.panel)
            canvas.restore()
        }
        for (i in items.indices) {
            val s = spots[i]
            val lit = s.pick.value.coerceIn(0f, 1f)
            path.rewind()
            shape(i, path)
            val rest = when { overImage -> fade(colors.panel, 0.18f); onPanel -> colors.raised; else -> colors.key }
            paint.color = ColorUtils.blendARGB(rest, colors.accent, lit)
            if (!faded) paint.color = fade(paint.color, 0.45f)
            canvas.drawPath(path, paint)
            sheens[i].draw(canvas, path, s.rect, density, lit > 0.5f)
            // Il colore della scritta cambia di colpo a metà: sfumando, per un attimo sarebbe uguale al fondo
            var ink = if (lit > 0.5f) colors.onAccent else colors.text
            if (!faded) ink = fade(ink, 0.45f)
            val item = items[i]
            if (item.glyph != null) item.glyph.draw(canvas, s.rect.centerX(), s.rect.centerY(), 27f * density, ink, turn)
            else {
                label.color = ink
                canvas.drawText(item.text ?: "", s.rect.centerX(), Fonts.baseline(label, s.rect.centerY()), label)
            }
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidate()
    }
}

/** Lo scatto. Tondo bianco; premuto e mentre lavora prende la forma di un fiore, rosso nei video, quadrato quando registra. */
class ShutterView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    enum class Face { PHOTO, VIDEO, RECORDING, /** Video al volo col dito sopra. */ HOLDING }

    private val density = resources.displayMetrics.density
    private val radius = Spring(33f, 520f, 26f, 0.02f)
    private val petals = Spring(0f, 420f, 24f, 0.0004f)
    private val square = Spring(0f, 420f, 34f)
    private var pull = 0f
    private var turning = 0f
    private var tint = Color.WHITE
    private val core = Path()
    private val wave = Path()
    private val part = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4.5f * density; color = Color.WHITE }
    private val measure = PathMeasure()
    private val motion = Motion(::step)

    var colors = PhoneColors.first(context)
    var face = Face.PHOTO
        set(value) { if (field != value) { field = value; follow() } }
    /** Conto alla rovescia, posa notturna, foto in arrivo. */
    var working = false
        set(value) { if (field != value) { field = value; follow() } }
    /** Quanto manca alla fine della posa, da 0 a 1; negativo se non lo si sa. */
    var progress = -1f
        set(value) { if (field != value) { field = value; follow() } }
    /** Dito che scivola verso il lucchetto: di quanto si sposta il centro, da 0 a 1. */
    var slide = 0f
        set(value) { if (field != value) { field = value; follow() } }

    private var ready = false

    init {
        isClickable = true
        isFocusable = true
        ready = true
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (ready) follow()
    }

    private fun follow() {
        val busy = isPressed || working || progress >= 0f
        val rolling = face == Face.RECORDING
        radius.target = when { rolling -> 15f; face == Face.HOLDING -> 31f; isPressed -> 29f; else -> 33f }
        petals.target = if (busy && !rolling && face != Face.HOLDING) 0.07f else 0f
        square.target = if (rolling) 1f else 0f
        tint = if (face == Face.PHOTO) Color.WHITE else colors.red
        if (isAttachedToWindow && Motion.wanted) motion.start()
        else { radius.jump(radius.target); petals.jump(petals.target); square.jump(square.target); pull = -22f * slide; invalidate() }
    }

    private fun step(dt: Float): Boolean {
        val a = radius.step(dt)
        val b = petals.step(dt)
        val c = square.step(dt)
        val goal = -22f * slide
        pull += (goal - pull) * min(1f, dt * 22f)
        if (abs(goal - pull) < 0.1f) pull = goal
        val busy = petals.target > 0f
        if (busy) turning += dt * 0.9f
        invalidate()
        return a || b || c || busy || pull != goal || progress >= 0f
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
    }

    /** Cerchio a petali che può diventare un quadrato morbido. */
    private fun blob(into: Path, r: Float, count: Int, amount: Float, turn: Float, sq: Float) {
        into.rewind()
        val n = 96
        val e = 2f / (2f + sq * 4f)
        for (i in 0 until n) {
            val a = i / n.toFloat() * 2f * PI.toFloat()
            val c = cos(a)
            val s = sin(a)
            val m = if (sq > 0.001f) 1f / (abs(c).pow(2f / e) + abs(s).pow(2f / e)).pow(e / 2f) else 1f
            val d = r * (1f + amount * cos(count * a)) * m
            val x = d * cos(a + turn)
            val y = d * sin(a + turn)
            if (i == 0) into.moveTo(x, y) else into.lineTo(x, y)
        }
        into.close()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        val r = 41.5f * density * min(width, height) / (88f * density)
        ring.color = Color.WHITE
        ring.alpha = if (progress >= 0f) 64 else 255
        canvas.drawCircle(0f, 0f, r, ring)
        if (progress > 0f) {
            blob(wave, r, 16, 0.035f, (-PI / 2).toFloat(), 0f)
            measure.setPath(wave, true)
            part.rewind()
            measure.getSegment(0f, measure.length * progress.coerceIn(0f, 1f), part, true)
            ring.color = colors.accent
            ring.strokeCap = Paint.Cap.ROUND
            canvas.drawPath(part, ring)
        }
        val turn = if (face == Face.RECORDING) 0f else turning
        blob(core, radius.value * density, 9, petals.value, turn, max(0f, square.value))
        paint.color = tint
        canvas.translate(pull * density, 0f)
        canvas.drawPath(core, paint)
        canvas.restore()
    }
}

/** Il conto alla rovescia: un numero grande dentro un fiore che gira piano. */
class CountView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val number = Fonts.paint(84f * density, 700)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val size = Spring(1f, 330f, 18f)
    private var turning = 0f
    private val motion = Motion { dt -> size.step(dt); turning += dt * 40f; invalidate(); visibility == VISIBLE }
    var colors = PhoneColors.first(context)
    var turn = 0f

    var count = 0
        set(value) {
            if (field == value) return
            field = value
            contentDescription = value.toString()
            if (value > 0) { size.value = 0.5f; size.target = 1f; if (isAttachedToWindow && Motion.wanted) motion.start() else size.jump(1f) } else motion.stop()
            invalidate()
        }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
    }

    override fun onDraw(canvas: Canvas) {
        if (count <= 0) return
        val r = min(width, height) / 2f * 0.93f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(size.value, size.value)
        path.rewind()
        for (i in 0 until 120) {
            val a = i / 120f * 2f * PI.toFloat()
            val d = r * (1f + 0.07f * cos(9f * a)) / 1.07f
            val x = d * cos(a + turning * PI.toFloat() / 180f)
            val y = d * sin(a + turning * PI.toFloat() / 180f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.color = colors.accent
        canvas.drawPath(path, paint)
        number.color = colors.onAccent
        if (turn != 0f) canvas.rotate(turn)
        canvas.drawText(count.toString(), 0f, Fonts.baseline(number, 0f), number)
        canvas.restore()
    }
}

/** Interruttore di Material 3: il pomello cresce quando è acceso e porta una spunta o una croce. */
class SwitchView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val slide = Spring(0f, 420f, 28f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val mark = Path()
    private val box = RectF()
    private val motion = Motion { dt -> val m = slide.step(dt); invalidate(); m }
    var colors = PhoneColors.first(context)

    var on = false
        set(value) {
            if (field == value) return
            field = value
            slide.target = if (value) 1f else 0f
            if (isAttachedToWindow && Motion.wanted) motion.start() else { slide.jump(slide.target); invalidate() }
        }

    override fun getAccessibilityClassName(): CharSequence = Switch::class.java.name

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension((52f * density).toInt(), (32f * density).toInt())

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        slide.jump(slide.target)
    }

    override fun onDraw(canvas: Canvas) {
        val k = slide.value.coerceIn(0f, 1f)
        val d = density
        box.set(d, d, width - d, height - d)
        paint.color = ColorUtils.blendARGB(colors.raised, colors.accent, k)
        canvas.drawRoundRect(box, box.height() / 2f, box.height() / 2f, paint)
        line.color = ColorUtils.blendARGB(colors.faint, colors.accent, k)
        line.strokeWidth = 2f * d
        canvas.drawRoundRect(box, box.height() / 2f, box.height() / 2f, line)
        val x = (16f + 20f * slide.value) * d
        val y = height / 2f
        paint.color = ColorUtils.blendARGB(colors.faint, colors.onAccent, k)
        canvas.drawCircle(x, y, (9f + 3f * k) * d, paint)
        line.color = if (k > 0.5f) colors.accent else colors.raised
        line.strokeWidth = 2f * d
        mark.rewind()
        if (k > 0.5f) { mark.moveTo(x - 4.5f * d, y + 0.3f * d); mark.lineTo(x - 1.5f * d, y + 3.3f * d); mark.lineTo(x + 4.5f * d, y - 3f * d) }
        else { mark.moveTo(x - 3f * d, y - 3f * d); mark.lineTo(x + 3f * d, y + 3f * d); mark.moveTo(x + 3f * d, y - 3f * d); mark.lineTo(x - 3f * d, y + 3f * d) }
        canvas.drawPath(mark, line)
    }
}

/** L'ultima foto, in un tondo che premuto diventa un quadrato morbido come gli altri tasti. */
class RoundFrame @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private val density = resources.displayMetrics.density
    private val shape = Spring.quick()
    private val pop = Spring(1f, 380f, 17f)
    private val motion = Motion { dt ->
        val m = shape.step(dt)
        val n = pop.step(dt)
        invalidateOutline()
        scaleX = pop.value; scaleY = pop.value
        m || n
    }
    private var ready = false

    init {
        isClickable = true
        isFocusable = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = view.height / 2f
                outline.setRoundRect(0, 0, view.width, view.height, r * (1f - 0.37f * shape.value.coerceIn(0f, 1.2f)))
            }
        }
        clipToOutline = true
        setBackgroundColor(0xFF2B2B30.toInt())
        ready = true
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (!ready) return
        shape.target = if (isPressed) 1f else 0f
        if (isAttachedToWindow && Motion.wanted) motion.start() else { shape.jump(shape.target); invalidateOutline() }
    }

    /** È arrivata una foto nuova. */
    fun bounce() {
        if (!isAttachedToWindow || !Motion.wanted) return
        pop.value = 0.8f
        pop.target = 1f
        motion.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        pop.jump(1f)
        scaleX = 1f; scaleY = 1f
    }
}

/** I nomi degli stili scritti in cima ai loro vetri, mentre si scelgono. Chiusa la scelta non resta scritto niente. */
class StyleTitlesView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val words = Fonts.paint(22f * density, 700).apply {
        color = Color.WHITE
        setShadowLayer(7f * density, 0f, 1f * density, 0xE6000000.toInt())
    }
    private var open = 0f
    private var place = 0f
    private var pitch = 0f

    fun show(open: Float, place: Float, pitch: Float) {
        this.open = open.coerceIn(0f, 1f)
        this.place = place
        this.pitch = pitch
        visibility = if (this.open > 0.001f) VISIBLE else INVISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (open <= 0f) return
        for (look in Look.entries) {
            val d = look.ordinal - place
            val seen = max(0f, 1f - abs(d) * 1.15f) * open
            if (seen <= 0.01f) continue
            words.alpha = (255 * seen).toInt()
            val x = width / 2f + d * pitch * density
            val y = height / 2f - (1f - open) * 16f * density - (words.ascent() + words.descent()) / 2f
            // Due volte: l'ombra deve bastare anche su un cielo bianco
            repeat(2) { canvas.drawText(look.label, x, y, words) }
        }
    }
}
