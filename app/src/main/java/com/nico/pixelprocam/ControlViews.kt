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
    // Arriva senza rimbalzo, prima che la fotocamera si riapra: l'icona non si ferma mai storta
    private val spin = Spring(0f, 380f, 39f, 0.05f)
    /** Il passaggio da un'icona all'altra. */
    private val swap = Spring(1f, 260f, 26f)
    private var past: Glyph? = null
    private var pastSize = 0f
    /** Da che parte girano le icone che si scambiano: 1 in senso orario, -1 al contrario. */
    var swirl = 1f
    /** Quanto il tasto con le freccette si è allungato, e da che parte pendono: 1 in su, -1 in giù. */
    private val stretch = Spring(0f, 420f, 26f)
    private val lean = Spring(0f, 520f, 40f)
    private val tip = Path()
    private val tipLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val motion = Motion { dt ->
        val a = shape.step(dt); val b = light.step(dt); val c = spin.step(dt); val d = swap.step(dt)
        val e = stretch.step(dt); val f = lean.step(dt)
        if (swap.still) past = null
        invalidate()
        a || b || c || d || e || f
    }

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
    /** Dentro il vetro delle impostazioni: il fondo è solo un velo più chiaro. */
    var onGlass = false
        set(value) { field = value; invalidate() }
    /**
     * Una freccetta sopra e una sotto: dicono che il tasto si può tenere premuto e scorrere. Premuto si allunga fino a
     * prenderle dentro, e si accende quella dalla parte del dito.
     */
    var arrows = false
        set(value) { field = value; invalidate() }
    /** Da che parte va il dito: 1 in su, -1 in giù, 0 ancora fermo. */
    var heading = 0
        set(value) { if (field != value) { field = value; lean.target = value.toFloat(); run() } }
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

    /** Un'altra icona al posto di questa: girando, la prima se ne va mentre arriva la seconda. */
    fun morphTo(next: Glyph, size: Float) {
        if (glyph === next) return
        past = glyph
        pastSize = glyphSize
        glyph = next
        glyphSize = size
        swap.jump(0f)
        swap.target = 1f
        run()
    }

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
        stretch.target = if (arrows) shape.target else 0f
        run()
    }

    private fun run() {
        if (isAttachedToWindow && Motion.wanted) motion.start()
        else rest()
    }

    private fun rest() {
        shape.jump(shape.target); light.jump(light.target); spin.jump(spin.target); swap.jump(1f)
        stretch.jump(stretch.target); lean.jump(lean.target)
        past = null
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        rest()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val lit = light.value.coerceIn(0f, 1f)
        // Con le freccette la vista è più alta del tasto: a riposo è tondo, premuto diventa una capsula
        val tall = if (arrows) w + (h - 8f * density - w) * stretch.value else h
        box.set(0f, (h - tall) / 2f, w, (h + tall) / 2f)
        val round = min(w, tall) / 2f
        val soft = if (arrows) round else round * 0.63f
        val r = max(0f, round + (soft - round) * shape.value)
        path.rewind()
        path.addRoundRect(box, r, r, Path.Direction.CW)
        paint.color = ColorUtils.blendARGB(if (onGlass) GLASS_KEY else if (clear) colors.veil else colors.key, colors.accent, lit)
        canvas.drawPath(path, paint)
        sheen.draw(canvas, path, box, density, on)
        // Di colpo a metà: sfumando, per un attimo l'icona avrebbe lo stesso grigio del fondo
        val ink = if (lit > 0.5f) colors.onAccent else colors.text
        val word = caption
        val old = past
        canvas.save()
        if (turn != 0f) canvas.rotate(turn, w / 2f, h / 2f)
        if (old != null) {
            val k = swap.value.coerceIn(0f, 1f)
            val gone = 1f - min(1f, k * 2.2f)
            val come = min(1f, k * 1.8f)
            if (gone > 0f) old.draw(canvas, w / 2f, h / 2f, pastSize * density * (1f - 0.5f * k), fade(ink, gone), 130f * k * swirl)
            glyph?.draw(canvas, w / 2f, h / 2f, glyphSize * density * (0.5f + 0.5f * swap.value), fade(ink, come), 90f * (swap.value - 1f) * swirl)
        } else if (word == null) {
            glyph?.draw(canvas, w / 2f, h / 2f, glyphSize * density, ink, spin.value)
        } else {
            glyph?.draw(canvas, w / 2f, h / 2f - 6.5f * density, glyphSize * density, ink)
            label.color = ink
            canvas.drawText(word, w / 2f, h / 2f + 15.5f * density, label)
        }
        canvas.restore()
        if (arrows) {
            drawTip(canvas, w / 2f, h / 2f, 1, lit)
            drawTip(canvas, w / 2f, h / 2f, -1, lit)
        }
        if (dot) {
            paint.color = colors.accent
            canvas.drawCircle(w * 0.80f, h * 0.20f, 4.5f * density, paint)
        }
    }

    /** La freccetta sopra ([side] 1) o sotto (-1): fuori dal tondo a riposo, dentro la capsula quando è premuto. */
    private fun drawTip(canvas: Canvas, x: Float, y: Float, side: Int, lit: Float) {
        val mine = max(0f, lean.value * side)
        val other = max(0f, -lean.value * side)
        val far = 38.5f - 5f * stretch.value.coerceIn(0f, 1f) + 2f * mine
        val size = (1f + 0.2f * mine) * density
        val cy = y - far * side * density
        tip.rewind()
        tip.moveTo(x - 6.5f * size, cy + 2.4f * size * side)
        tip.lineTo(x, cy - 2.4f * size * side)
        tip.lineTo(x + 6.5f * size, cy + 2.4f * size * side)
        tipLine.strokeWidth = 2.4f * density
        tipLine.color = if (lit > 0.5f) fade(colors.onAccent, 0.55f + 0.45f * mine - 0.27f * other) else fade(colors.faint, 0.72f)
        canvas.drawPath(tip, tipLine)
    }
}

/** Il fondo dei tasti spenti dentro il vetro delle impostazioni: bianco, quasi trasparente. */
private const val GLASS_KEY = 0x21FFFFFF
/** Posto, in dp, per l'icona accanto alla scritta di un tasto. */
private const val SMALL_GLYPH = 18f

/**
 * Gruppo di tasti collegati di Material 3 Expressive: quello scelto si stacca con la sua forma tonda, quello premuto si
 * allarga e stringe i vicini. Serve per le modalità, per Foto e Video, per i nomi degli stili e per ogni scelta delle
 * impostazioni.
 */
class ConnectedGroup @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    class Item(val text: String?, val description: String, val glyph: Glyph? = null, /** Larghezza in dp, scelto e non. */ val wide: Float = 0f, val narrow: Float = 0f) {
        internal fun looksLike(other: Item) = text == other.text && glyph === other.glyph
    }

    /** Un tasto della fila. Quando la fila cambia resta lo stesso: diventa quello nuovo, oppure si ritira. */
    private inner class Spot(val index: Int, var item: Item) : View(context) {
        val press = Spring.quick()
        val pick = Spring(0f, 700f, 52f)
        val shape = Spring.quick()
        /** Quanto è largo, in pixel, e quanto c'è: da 0, ritirato, a 1. */
        val size = Spring(0f, Spring.PASS_K, Spring.PASS_C, 0.3f)
        val here = Spring(1f, Spring.PASS_K, Spring.PASS_C)
        /** La scritta di prima, e quanto si legge già quella nuova. */
        var past: Item? = null
        val swap = Spring(1f, 260f, 32f)
        var natural = 0f
        val rect = RectF()
        val sheen = Sheen()

        init {
            isClickable = true
            isFocusable = true
            setOnClickListener { if (this@ConnectedGroup.isEnabled) onPick?.invoke(index) }
        }

        /** Da adesso vale [next]. Se si cambia ancora a metà, si riparte da come si legge in quel momento. */
        fun become(next: Item) {
            val now = item
            item = next
            if (now.looksLike(next)) return
            val seen = swap.value.coerceIn(0f, 1f)
            if (past == null || past!!.looksLike(next) || seen >= 0.5f) {
                past = now
                swap.value = 1f - seen
                swap.speed = 0f
            }
            swap.target = 1f
        }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
        override fun drawableStateChanged() {
            super.drawableStateChanged()
            this@ConnectedGroup.follow()
        }
    }

    private val density = resources.displayMetrics.density
    /** I tasti che si vedono: quelli di [items], e in fondo quelli che si stanno ritirando. */
    private val spots = ArrayList<Spot>()
    private var items: List<Item> = emptyList()
    private val gap = 3f * density
    private val path = Path()
    private val all = Path()
    private val corners = FloatArray(8)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val span = RectF()
    private val label = Fonts.paint(15f * density, 600)
    private val glass = GlassPlate(this)
    /** Il colpetto del tasto scelto, quando ciò che rappresenta si applica. */
    private val pop = Spring(0f, 340f, 17f)
    private val motion = Motion { dt ->
        var moving = pop.step(dt)
        for (s in spots) {
            moving = s.press.step(dt) or s.pick.step(dt) or s.shape.step(dt) or s.size.step(dt) or s.here.step(dt) or s.swap.step(dt) or moving
            if (s.swap.still) s.past = null
        }
        drop()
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
    /** Angolo in basso dei due tasti di fuori, in dp: serve quando la fila sta nell'angolo tondo di un vetro. */
    var cradle = 0f
    var textSize = 15f
        set(value) { field = value; label.textSize = value * density; measureText(); rest() }
    /** Colore di fondo dei tasti spenti: quello dei tasti, o quello più chiaro dentro le righe dei pannelli. */
    var onPanel = false
    /** Dentro il vetro delle impostazioni: tasti spenti trasparenti. */
    var onGlass = false
    var turn = 0f
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Quanto c'è l'immagine dietro la fila: da 0, sul nero, tasti pieni, a 1, tasti di vetro. Cambia mentre l'immagine le passa sotto. */
    var glassy = 0f
        set(value) { val v = value.coerceIn(0f, 1f); if (field != v) { field = v; invalidate() } }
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

    /**
     * Cambia i tasti. [turn]: quelli di prima si trasformano nei nuovi, uno per uno, e chi non serve più si ritira; se no si scambiano
     * di colpo. Chiamarla ancora a metà non fa ricominciare niente: ognuno va verso il posto nuovo da dove si trova.
     */
    fun setItems(list: List<Item>, pick: Int = chosen, turn: Boolean = false) {
        if (list.size == items.size && list.indices.all { list[it].looksLike(items[it]) && list[it].description == items[it].description }) {
            choose(pick)
            return
        }
        val turns = turn && items.isNotEmpty() && isAttachedToWindow && width > 0 && Motion.wanted
        items = list
        if (!turns) {
            removeAllViews()
            spots.clear()
        }
        list.forEachIndexed { i, item ->
            val s = spots.getOrNull(i)
            if (s != null) s.become(item) else {
                val fresh = Spot(i, item)
                if (turns) fresh.here.jump(0f)
                spots.add(fresh)
                addView(fresh)
            }
        }
        chosen = pick
        spots.forEachIndexed { i, s ->
            val stays = i < list.size
            s.here.target = if (stays) 1f else 0f
            // Chi si ritira non si tocca e non si legge più, ma si vede finché non se n'è andato
            s.visibility = if (stays) VISIBLE else INVISIBLE
            if (stays) s.contentDescription = s.item.description
            s.isSelected = i == pick
        }
        measureText()
        if (turns) {
            follow()
        } else rest()
        requestLayout()
        invalidate()
    }

    /** I tasti che si sono ritirati del tutto non servono più. */
    private fun drop() {
        while (spots.size > items.size && spots.last().here.let { it.target == 0f && it.still }) removeView(spots.removeAt(spots.lastIndex))
    }

    fun nudge() {
        if (!Motion.wanted || !isAttachedToWindow) return
        pop.speed = 3.4f
        motion.start()
    }

    fun choose(index: Int) {
        if (chosen == index) return
        chosen = index
        spots.forEachIndexed { i, s -> s.isSelected = i == index }
        follow()
    }

    /** Centro del tasto [index], per portarlo in vista quando la riga scorre. */
    fun centreOf(index: Int): Float = spots.getOrNull(index)?.rect?.centerX() ?: 0f

    /** In una riga che scorre, larga [room] pixel: spazio ai lati perché anche il primo e l'ultimo tasto possano stare in mezzo. */
    fun centreEnds(room: Float) {
        val first = spots.firstOrNull() ?: return
        val left = max(0f, (room - first.natural) / 2f).toInt()
        val right = max(0f, (room - spots.last().natural) / 2f).toInt()
        if (left != paddingLeft || right != paddingRight) setPadding(left, paddingTop, right, paddingBottom)
    }

    private fun measureText() {
        for (s in spots) {
            val it = s.item
            val beside = if (it.glyph != null && it.text != null) SMALL_GLYPH * density else 0f
            s.natural = if (it.wide > 0f) it.narrow * density else max(least * density, label.measureText(it.text ?: "") + beside + pad * 2f * density)
            s.size.target = s.natural
        }
    }

    private fun follow() {
        // La fila si sta rifacendo: i tasti avvisano uno per uno, quando gli altri non ci sono ancora
        if (spots.size < items.size) return
        spots.forEachIndexed { i, s ->
            s.press.target = if (s.isPressed) 1f else 0f
            s.pick.target = if (i == chosen) 1f else 0f
            s.shape.target = s.pick.target
        }
        if (isAttachedToWindow && Motion.wanted) motion.start() else rest()
    }

    /** Tutto al suo posto, subito. */
    private fun rest() {
        pop.jump(0f)
        spots.forEachIndexed { i, s ->
            val on = if (i == chosen) 1f else 0f
            s.pick.jump(on); s.shape.jump(on)
            s.press.jump(if (s.isPressed) 1f else 0f)
            s.size.jump(s.natural)
            s.here.jump(if (i < items.size) 1f else 0f)
            s.swap.jump(1f)
            s.past = null
        }
        drop()
        arrange()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        rest()
    }

    /** Quanto c'è tutta la fila, da 0 a 1: stringendosi si stringono anche i suoi tasti. Serve alle targhette. */
    var shown = 1f
        set(value) { val v = value.coerceIn(0f, 1f); if (field != v) { field = v; arrange(); invalidate() } }

    private fun seenOf(i: Int): Float = spots[i].here.value.coerceIn(0f, 1f) * shown

    private fun widthOf(i: Int): Float {
        val s = spots[i]
        val w = if (s.item.wide > 0f) (s.item.narrow + (s.item.wide - s.item.narrow) * s.shape.value) * density else s.size.value
        return max(0f, w) * seenOf(i)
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
        if (items.isEmpty() || spots.size < items.size || width == 0) return
        var sum = 0f
        for (i in spots.indices) sum += widthOf(i) + if (i > 0) gap * seenOf(i) else 0f
        val free = (width - paddingLeft - paddingRight).toFloat()
        val squeeze = if (sum > free) free / sum else 1f
        var x = paddingLeft + (free - sum * squeeze) / 2f
        val y = paddingTop.toFloat()
        val h = tall * density
        for (i in spots.indices) {
            if (i > 0) x += gap * seenOf(i) * squeeze
            val w = widthOf(i) * squeeze
            spots[i].rect.set(x, y, x + w, y + h)
            x += w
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
        val outer = min(r.height() / 2f, max(0f, r.width()) / 2f)
        val small = min(inner * density, outer)
        val free = small + (outer - small) * max(0f, s.shape.value)
        val left = if (i == 0) outer else free
        // Ritirati quelli dopo, questo chiude lui la fila
        var after = 0f
        for (k in i + 1 until spots.size) after = max(after, seenOf(k))
        val right = free + (outer - free) * (1f - after)
        corners[0] = left; corners[1] = left; corners[6] = left; corners[7] = left
        corners[2] = right; corners[3] = right; corners[4] = right; corners[5] = right
        if (cradle > 0f) {
            val deep = min(cradle * density, r.height())
            val high = min(outer, r.height() - deep)
            if (i == 0) { corners[0] = high; corners[1] = high; corners[6] = deep; corners[7] = deep }
            if (i == items.lastIndex) { corners[2] = high; corners[3] = high; corners[4] = deep; corners[5] = deep }
        }
        into.addRoundRect(r, corners, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (items.isEmpty() || spots.size < items.size) return
        val lively = isEnabled
        if (glassy > 0f) {
            all.rewind()
            span.setEmpty()
            for (i in spots.indices) if (seenOf(i) > 0f) { shape(i, all); span.union(spots[i].rect) }
            canvas.save()
            canvas.clipPath(all)
            glass.draw(canvas, span, 0f, density, colors.panel)
            canvas.restore()
        }
        // Dal tasto pieno al vetro: il colore si scioglie mentre l'immagine gli passa dietro
        val rest = when { onGlass -> GLASS_KEY; onPanel -> colors.raised; else -> ColorUtils.blendARGB(colors.key, fade(colors.panel, 0.18f), glassy) }
        for (i in spots.indices) {
            val s = spots[i]
            val seen = ((seenOf(i) - 0.25f) / 0.75f).coerceIn(0f, 1f)
            if (seen == 0f) continue
            val lit = s.pick.value.coerceIn(0f, 1f)
            path.rewind()
            shape(i, path)
            paint.color = ColorUtils.blendARGB(rest, colors.accent, lit)
            if (!lively) paint.color = fade(paint.color, 0.45f)
            if (seen < 1f) paint.color = fade(paint.color, seen)
            val pops = i == chosen && pop.value != 0f
            if (pops) { canvas.save(); canvas.scale(1f + pop.value, 1f + pop.value, s.rect.centerX(), s.rect.centerY()) }
            canvas.drawPath(path, paint)
            if (seen > 0.6f) s.sheen.draw(canvas, path, s.rect, density, lit > 0.5f)
            // Il colore della scritta cambia di colpo a metà: sfumando, per un attimo sarebbe uguale al fondo
            var ink = if (lit > 0.5f) colors.onAccent else colors.text
            if (!lively) ink = fade(ink, 0.45f)
            if (seen < 1f) ink = fade(ink, seen * seen)
            val past = s.past
            // Un tasto che si stringe o cambia può essere più corto della scritta: fuori dal bordo non si legge
            val tight = past != null || seen < 1f
            if (tight) { canvas.save(); canvas.clipPath(path) }
            if (past == null) write(canvas, s.item, s.rect, ink) else {
                // Le due scritte si danno il cambio nello stesso posto: la prima se ne va, poi arriva l'altra. Se cambia solo l'ultima lettera
                // (Notturna e Notturno) si sovrappongono, e la parola non si spegne mai
                val k = s.swap.value.coerceIn(0f, 1f)
                val alike = s.item.text?.dropLast(1) == past.text?.dropLast(1)
                write(canvas, past, s.rect, fade(ink, (if (alike) 2f - k * 2f else 1f - k * 2.1f).coerceIn(0f, 1f)))
                write(canvas, s.item, s.rect, fade(ink, (if (alike) k * 2f else (k - 0.4f) / 0.6f).coerceIn(0f, 1f)))
            }
            if (tight) canvas.restore()
            if (pops) canvas.restore()
        }
    }

    private fun write(canvas: Canvas, item: Item, at: RectF, ink: Int) {
        if (Color.alpha(ink) == 0) return
        if (item.glyph != null && item.text == null) {
            item.glyph.draw(canvas, at.centerX(), at.centerY(), 27f * density, ink, turn)
            return
        }
        label.color = ink
        // Con l'icona accanto: prima lei, poi la scritta
        val beside = if (item.glyph != null) SMALL_GLYPH * density else 0f
        val words = label.measureText(item.text ?: "")
        item.glyph?.draw(canvas, at.centerX() - words / 2f, at.centerY(), (SMALL_GLYPH - 1f) * density, ink)
        canvas.drawText(item.text ?: "", at.centerX() + beside / 2f, Fonts.baseline(label, at.centerY()), label)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidate()
    }
}

/** Una targhetta: che cosa è acceso, e come si spegne toccandola. */
class Badge(val name: String, val glyph: Glyph? = null, val off: () -> Unit)

/**
 * Le targhette in alto. Quella nuova si fa posto tra le altre e quella che si spegne si stringe: le altre scivolano, non saltano.
 */
class BadgeRow @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    private inner class Chip(val name: String) {
        val here = Spring(0f, Spring.PASS_K, Spring.PASS_C, 0.004f)
        var off: (() -> Unit)? = null
        val view = ConnectedGroup(context).apply {
            tall = TALL
            pad = 11f
            textSize = 13f
            colors = this@BadgeRow.colors
            glassy = this@BadgeRow.glassy
            backdrop = this@BadgeRow.backdrop
            onPick = { off?.let { onTap?.invoke(this, it) } }
        }
    }

    private val density = resources.displayMetrics.density
    private val chips = ArrayList<Chip>()
    private val motion = Motion { dt ->
        var moving = false
        for (c in chips) moving = c.here.step(dt) or moving
        drop()
        place()
        moving
    }

    /** Si è toccata una targhetta, e che cosa fa spegnerla. */
    var onTap: ((View, () -> Unit) -> Unit)? = null
    var backdrop: Backdrop? = null
        set(value) { field = value; for (c in chips) c.view.backdrop = value }
    var colors = PhoneColors.first(context)
        set(value) { field = value; for (c in chips) c.view.colors = value }
    /** Quanto le targhette stanno sull'immagine, invece che sul nero sopra di lei. */
    var glassy = 0f
        set(value) { if (field != value) { field = value; for (c in chips) c.view.glassy = value } }

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun show(next: List<Badge>) {
        val moves = isLaidOut && isShown && Motion.wanted
        for (c in chips) if (next.none { it.name == c.name }) {
            c.here.target = 0f
            c.off = null
        }
        val leaving = chips.withIndex().filter { it.value.here.target == 0f && it.value.off == null }
        val row = ArrayList<Chip>()
        for (b in next) {
            val chip = chips.firstOrNull { it.name == b.name } ?: Chip(b.name).also {
                it.view.setItems(listOf(ConnectedGroup.Item(b.name, "${b.name}: tocca per spegnere", b.glyph)), if (b.glyph != null) 0 else -1)
                addView(it.view)
            }
            chip.off = b.off
            chip.here.target = 1f
            row.add(chip)
        }
        // Chi se ne va resta dov'era finché non è sparito
        for ((i, c) in leaving) row.add(min(i, row.size), c)
        chips.clear()
        chips.addAll(row)
        if (moves) motion.start() else settle()
    }

    private fun settle() {
        motion.stop()
        for (c in chips) c.here.jump(c.here.target)
        drop()
        place()
    }

    private fun drop() {
        val gone = chips.filter { it.here.target == 0f && it.here.still }
        for (c in gone) { removeView(c.view); chips.remove(c) }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        settle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (TALL * density + 0.5f).toInt())
        val tall = MeasureSpec.makeMeasureSpec((TALL * density + 0.5f).toInt(), MeasureSpec.EXACTLY)
        for (c in chips) c.view.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), tall)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (c in chips) c.view.layout(0, 0, c.view.measuredWidth, c.view.measuredHeight)
        place()
    }

    private fun place() {
        var x = 0f
        for (c in chips) {
            val k = c.here.value.coerceIn(0f, 1f)
            val v = c.view
            // La targhetta è larga quanto c'è, in mezzo al suo posto: il bordo sinistro cade sempre dove finisce quella prima
            v.shown = k
            v.translationX = x - v.measuredWidth * (1f - k) / 2f
            x += (v.measuredWidth + GAP * density) * k
        }
    }

    private companion object {
        const val TALL = 28f
        const val GAP = 5f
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
    /** Quanto è rosso il centro: da Foto a Video ci arriva sfumando, e a metà si può tornare indietro. */
    private val heat = Spring(0f, Spring.PASS_K, Spring.PASS_C)
    private val core = Path()
    private val wave = Path()
    private val part = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4.5f * density; color = Color.WHITE }
    private val measure = PathMeasure()
    private val motion = Motion(step = ::step)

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
        heat.target = if (face == Face.PHOTO) 0f else 1f
        if (isAttachedToWindow && Motion.wanted) motion.start()
        else { radius.jump(radius.target); petals.jump(petals.target); square.jump(square.target); heat.jump(heat.target); pull = -22f * slide; invalidate() }
    }

    private fun step(dt: Float): Boolean {
        val a = radius.step(dt)
        val b = petals.step(dt)
        val c = square.step(dt)
        val d = heat.step(dt)
        val goal = -22f * slide
        pull += (goal - pull) * min(1f, dt * 22f)
        if (abs(goal - pull) < 0.1f) pull = goal
        val busy = petals.target > 0f
        if (busy) turning += dt * 0.9f
        invalidate()
        return a || b || c || d || busy || pull != goal || progress >= 0f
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
        paint.color = ColorUtils.blendARGB(Color.WHITE, colors.red, heat.value.coerceIn(0f, 1f))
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
    private val words = Fonts.paint(22f * density, 700)
    private val hint = Fonts.paint(13f * density, 600)
    private var open = 0f
    private var place = 0f
    private var pitch = 0f
    private var wide = 0f

    /** Quanto si vede [askText] sotto il nome: mai mentre si scorre. */
    var ask = 0f
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Che cosa fare con lo stile che si ha davanti. */
    var askText = ""
        set(value) { if (field != value) { field = value; invalidate() } }

    /** [wide]: da 0 a 1 mentre lo stile prende tutta l'immagine; il nome cresce e svanisce. */
    fun show(open: Float, place: Float, pitch: Float, wide: Float) {
        this.open = open.coerceIn(0f, 1f)
        this.place = place
        this.pitch = pitch
        this.wide = max(0f, wide)
        visibility = if (this.open > 0.001f && this.wide < 0.999f) VISIBLE else INVISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (open <= 0f) return
        val left = open * max(0f, 1f - wide)
        for (look in Look.entries) {
            val d = look.ordinal - place
            val seen = max(0f, 1f - abs(d) * 1.15f) * left
            if (seen <= 0.01f) continue
            words.write(seen, 7f, 0xE6000000.toInt())
            val x = width / 2f + d * pitch * (4f - left) / 3f * density
            val centre = height / 2f - (1f - open) * 16f * density + 10f * wide * density
            val y = centre - (words.ascent() + words.descent()) / 2f
            canvas.save()
            canvas.scale(1f + 0.55f * wide, 1f + 0.55f * wide, x, centre)
            // Due volte: l'ombra deve bastare anche su un cielo bianco
            repeat(2) { canvas.drawText(look.label, x, y, words) }
            canvas.restore()
        }
        if (ask > 0.01f) {
            hint.write(0.92f * ask, 5f, 0xD9000000.toInt())
            canvas.drawText(askText, width / 2f, height / 2f + 29f * density, hint)
        }
    }

    /**
     * Bianco visibile per [seen], da 0 a 1, con la sua ombra. Android non sfuma da sé un'ombra già trasparente: mentre la
     * scritta svanisce, al suo posto resterebbe una macchia scura.
     */
    private fun Paint.write(seen: Float, spread: Float, shadow: Int) {
        color = fade(Color.WHITE, seen)
        setShadowLayer(spread * density, 0f, density, fade(shadow, seen * seen))
    }
}

/**
 * Ai due bordi del vetro in uso, due freccette che spingono piano verso l'esterno: dicono che gli stili si scorrono. Ci sono
 * solo dalla parte dove c'è un altro stile, mai mentre si scorre o quando quello scelto ha preso tutta l'immagine.
 */
class StyleArrowsView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val box = RectF()
    private val path = Path()
    private val tip = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x5C14141A }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.7f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val sheens = arrayOf(Sheen(), Sheen())
    private val sides = arrayOf(Spring(0f, 520f, 45f), Spring(0f, 520f, 45f))
    private var seen = 0f
    private var reach = 0f
    private var beat = 0f
    private val motion = Motion { dt ->
        val moving = sides[0].step(dt) or sides[1].step(dt)
        beat = (beat + dt / BEAT) % 1f
        // Tra una spinta e l'altra non c'è niente da ridisegnare
        if (moving || beat < REST + 0.05f) invalidate()
        moving || seen > 0f
    }

    /** [seen] da 0 a 1; [reach] è la distanza dal centro alle freccette, in dp; [left] e [right] se di là c'è un altro stile. */
    fun show(seen: Float, reach: Float, left: Boolean, right: Boolean) {
        val before = this.seen
        this.seen = seen.coerceIn(0f, 1f)
        this.reach = reach
        sides[0].target = if (left) 1f else 0f
        sides[1].target = if (right) 1f else 0f
        if (this.seen <= 0f) {
            if (before > 0f) { motion.stop(); beat = 0f; sides.forEach { it.jump(it.target) }; visibility = INVISIBLE }
            return
        }
        if (visibility != VISIBLE) visibility = VISIBLE
        if (Motion.wanted && isAttachedToWindow) motion.start() else sides.forEach { it.jump(it.target) }
        invalidate()
    }

    /** Con l'app in secondo piano le freccette stanno ferme: continuando terrebbero sveglio il telefono per niente. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) motion.stop() else if (seen > 0f && Motion.wanted && isAttachedToWindow) motion.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
    }

    override fun onDraw(canvas: Canvas) {
        if (seen <= 0f) return
        val push = if (Motion.wanted) push(beat) else 0f
        for (i in 0..1) {
            val a = seen * sides[i].value.coerceIn(0f, 1f)
            if (a <= 0.01f) continue
            val way = if (i == 0) -1f else 1f
            val x = width / 2f + way * (reach + 5f * push) * density
            val y = height / 2f
            box.set(x - 14f * density, y - 26f * density, x + 14f * density, y + 26f * density)
            val layer = if (a < 1f) canvas.saveLayerAlpha(box, (255f * a).toInt()) else -1
            path.rewind()
            path.addRoundRect(box, 14f * density, 14f * density, Path.Direction.CW)
            canvas.drawPath(path, fill)
            sheens[i].draw(canvas, path, box, density, false)
            // La punta va un filo più lontano della sua pastiglia
            val p = x + way * 3f * push * density
            tip.rewind()
            tip.moveTo(p - way * 2.5f * density, y - 6.5f * density)
            tip.lineTo(p + way * 2.5f * density, y)
            tip.lineTo(p - way * 2.5f * density, y + 6.5f * density)
            canvas.drawPath(tip, line)
            if (layer >= 0) canvas.restoreToCount(layer)
        }
    }

    /** Una spinta verso l'esterno, un filo di ritorno, e poi ferma: [t] va da 0 a 1 in un giro. */
    private fun push(t: Float): Float {
        fun ease(from: Float, to: Float): Float { val x = ((t - from) / (to - from)).coerceIn(0f, 1f); return x * x * (3f - 2f * x) }
        return ease(0f, 0.2f) - 1.2f * ease(0.2f, 0.4f) + 0.2f * ease(0.4f, REST)
    }

    private companion object {
        const val BEAT = 1.9f
        const val REST = 0.58f
    }
}
