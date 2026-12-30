package com.nico.pixelprocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Una riga delle impostazioni: un nome e poche scelte, tutte in vista. */
class SettingRow(val title: String, val options: List<String>, val chosen: Int, val enabled: Boolean = true, val pick: (Int) -> Unit)

/** Un interruttore della pagina "Altro". */
class SettingSwitch(val title: String, val detail: String, val glyph: Glyph, val on: Boolean, val enabled: Boolean = true, val flip: (Boolean) -> Unit)

private fun View.px(value: Float) = (value * resources.displayMetrics.density + 0.5f).toInt()

private fun View.words(size: Float, weight: Int, ink: Int) = TextView(context).apply {
    textSize = size
    typeface = Fonts.weight(weight)
    Fonts.round(paint)
    setTextColor(ink)
    includeFontPadding = false
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

/** Un tasto con una parola sola, dentro il vetro. */
class WordButton(context: Context) : FrameLayout(context) {
    private val group = ConnectedGroup(context).apply { onGlass = true; pad = 17f }
    var onTap: (() -> Unit)? = null
    var colors: PhoneColors
        get() = group.colors
        set(value) { group.colors = value }

    init {
        group.onPick = { onTap?.invoke() }
        addView(group, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    fun write(word: String, tall: Float, size: Float) {
        group.tall = tall
        group.textSize = size
        group.setItems(listOf(ConnectedGroup.Item(word, word)), -1)
    }
}

/**
 * Le impostazioni: un vetro che sale dal bordo basso dell'immagine e lì rientra. Sta dentro la sua cornice, con gli stessi
 * lati, lo stesso fondo e gli stessi angoli, in ogni formato: così non copre mai un tasto. Dentro ci sono solo le righe che
 * servono nella modalità in uso; "Altro" lo allunga fino a coprire tutta l'immagine. Si chiude solo quando lo decide chi lo
 * usa: con la X, con la freccetta, tirandolo giù o toccando fuori.
 */
class SettingsSheet @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private class Line(val title: String, val view: LinearLayout, val name: TextView, val group: ConnectedGroup)

    private val density = resources.displayMetrics.density
    private val inside = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val stack = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    // L'angolo di fuori dei due tasti gira insieme a quello dell'immagine
    private val keys = ConnectedGroup(context).apply { tall = SheetShape.KEYS; textSize = 15f; onGlass = true; cradle = SheetShape.CORNER - SheetShape.EDGE }
    private val lines = ArrayList<Line>()
    private var rows: List<SettingRow> = emptyList()
    private var rowTall = SheetShape.ROW

    /** La pagina "Altro", nello stesso vetro. */
    val page = MorePage(context)

    private var stage: StageGeometry? = null
    private val shape = SheetShape()

    /** I bordi dell'immagine in questo momento, in dp: sinistro, alto, destro, basso. */
    private val frame = FloatArray(4)
    private val glass = GlassPlate(this, sheet = true)
    private val box = RectF()
    private val edge = RectF()
    private val path = Path()
    private val window = Path()
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 0 chiuse, 1 aperte; e quanto il vetro è allungato per la pagina "Altro". Li muove la molla, oppure il dito. */
    private val open = Spring(0f, 250f, 25f)
    private val more = Spring(0f, 240f, 28f)
    /** Quante righe si vedono: se ne compare o sparisce una a vetro aperto, il bordo ci arriva piano. */
    private val count = Spring(5f, 300f, 31f)
    private var shine = 0f
    /** Quanto il vetro ha superato il foro della fotocamera, in dp. */
    private var under = 0f
    private val motion = Motion { step(it) }

    /** Vero da quando si apre a quando si comincia a chiudere. */
    var isOpen = false
        private set
    var isFar = false
        private set

    /** Il vetro tenuto dal dito: da che punto è partito e quanto va veloce. */
    private class Pull(val from: Float, val y: Float) {
        var speed = 0f
        var last = Float.NaN
        var time = 0L
    }

    private var pull: Pull? = null
    private var downX = 0f
    private var downY = 0f

    /** Si sta provando il vetro a vuoto: si disegna, ma non si vede. */
    private var warming = false

    var onManual: (() -> Unit)? = null
    var onMore: (() -> Unit)? = null
    /** Lo si è tirato giù col dito. */
    var onLeave: (() -> Unit)? = null
    /** A che punto è, da 0 a 1: la freccetta sotto Foto e Video si gira insieme a lui. */
    var onMove: ((Float) -> Unit)? = null
    var backdrop: Backdrop?
        get() = glass.backdrop
        set(value) { glass.backdrop = value }
    var colors = PhoneColors.first(context)
        set(value) { field = value; dress() }

    init {
        clipChildren = false
        inside.id = R.id.settingsList
        page.id = R.id.morePage
        val side = px(SheetShape.EDGE)
        inside.addView(stack, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(SheetShape.HEAD) })
        inside.addView(keys, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(SheetShape.KEYS)).apply { setMargins(side, px(6f), side, side) })
        addView(inside, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        keys.onPick = { if (it == 0) onManual?.invoke() else onMore?.invoke() }
        // Nascosta ma già misurata: aprendola non resta niente da preparare
        visibility = INVISIBLE
        dress()
    }

    /** Quanto posto c'è: da chiamare quando lo schermo cambia misura. */
    fun setStage(g: StageGeometry) {
        stage = g
        g.photo.copyInto(frame)
        keys.setItems(listOf(ConnectedGroup.Item("Manuale", "Manuale"), ConnectedGroup.Item("Altro", "Altro")), -1)
        fit()
        settle()
        if (visibility == VISIBLE) place()
    }

    /** L'immagine si è mossa o ha cambiato forma: il vetro resta attaccato al suo bordo. */
    fun follow(edges: FloatArray) {
        if (edges.contentEquals(frame)) return
        edges.copyInto(frame)
        // Rifare le misure costa: solo se cambia la larghezza, o se è aperta "Altro", che è alta quanto l'immagine
        if (isFar || abs(frame[0] - laidLeft) > 0.3f || abs(frame[2] - laidRight) > 0.3f) settle()
        if (visibility == VISIBLE) place()
    }

    private var laidLeft = 0f
    private var laidRight = 0f

    /** Il contenuto largo quanto l'immagine, e la pagina "Altro" anche alta uguale. */
    private fun settle() {
        laidLeft = frame[0]
        laidRight = frame[2]
        val left = px(frame[0])
        val right = px((stage?.width ?: return) - frame[2])
        for (v in listOf<View>(inside, page)) (v.layoutParams as LayoutParams).apply { leftMargin = left; rightMargin = right }
        keys.least = (frame[2] - frame[0] - 2f * SheetShape.EDGE - 3f) / 2f
        keys.textSize = 15f
        // Dove l'immagine arriva in cima allo schermo le voci cominciano sotto il foro della fotocamera
        val tall = frame[3] - max(frame[1], stage?.hole ?: 0f)
        (page.layoutParams as LayoutParams).height = px(tall)
        page.fit(tall)
        keys.requestLayout()
        inside.requestLayout()
        page.requestLayout()
    }

    /** Se l'immagine è bassa le righe si stringono un filo, uguali nei due formati: cambiandolo non si devono muovere. */
    private fun fit() {
        val g = stage ?: return
        rowTall = if (lines.isEmpty()) SheetShape.ROW else ((g.lowFrame - SheetShape.listTall(0f, 0f)) / lines.size).coerceIn(34f, SheetShape.ROW)
        for (l in lines) if (l.view.layoutParams.height != px(rowTall)) {
            l.view.layoutParams.height = px(rowTall)
            l.view.requestLayout()
        }
    }

    /** Quanto è alto il vetro aperto, in dp: le righe che servono, oppure tutta l'immagine. */
    private fun rise(): Float {
        val all = frame[3] - frame[1]
        val list = min(all, SheetShape.listTall(count.value, rowTall))
        return min(all, list + (all - list) * more.value)
    }

    /** Quanto sarà alto con le righe di adesso, in dp, quando avrà finito di aprirsi. */
    val restTall: Float get() = SheetShape.listTall(count.target, rowTall)

    private fun dress() {
        keys.colors = colors
        page.colors = colors
        for (l in lines) { l.name.setTextColor(colors.text); l.group.colors = colors }
        invalidate()
    }

    fun show(next: List<SettingRow>) {
        rows = next
        val same = lines.size == next.size && lines.indices.all { lines[it].title == next[it].title }
        if (!same) {
            stack.removeAllViews()
            lines.clear()
            next.forEachIndexed { i, row ->
                val name = words(16f, 600, colors.text).apply { text = row.title }
                val group = ConnectedGroup(context).apply {
                    tall = 36f; pad = 12f; least = 40f; inner = 11f; textSize = 14f; onGlass = true
                    colors = this@SettingsSheet.colors
                    setPadding(0, px(3f), 0, px(3f))
                    onPick = { k -> rows.getOrNull(i)?.pick?.invoke(k) }
                }
                val line = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    setPadding(px(20f), 0, px(SheetShape.EDGE), 0)
                    addView(name, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    addView(group, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                }
                stack.addView(line, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(rowTall)))
                lines.add(Line(row.title, line, name, group))
            }
            fit()
            if (isOpen && Motion.wanted) { count.target = next.size.toFloat(); motion.start() } else count.jump(next.size.toFloat())
        }
        next.forEachIndexed { i, row ->
            val l = lines[i]
            l.group.setItems(row.options.map { ConnectedGroup.Item(it, "${row.title}: $it") }, row.chosen)
            l.group.isEnabled = row.enabled
            l.name.alpha = if (row.enabled) 1f else 0.5f
        }
        if (visibility == VISIBLE) place()
    }

    // ---- aprirsi e chiudersi

    fun openUp(animate: Boolean) {
        isOpen = true
        isFar = false
        warming = false
        accessibilityPaneTitle = "Impostazioni"
        visibility = VISIBLE
        more.jump(0f)
        open.aim(1f, 250f, 25f)
        // Se la sta tirando su il dito, la molla aspetta che la lasci
        if (pull == null) run(animate)
    }

    /** La pagina "Altro" ([far]) o di nuovo le righe. */
    fun stretch(far: Boolean, animate: Boolean) {
        if (isFar == far) return
        isFar = far
        if (far) { settle(); page.toTop() }
        more.target = if (far) 1f else 0f
        run(animate)
    }

    fun close(animate: Boolean) {
        isOpen = false
        pull = null
        // Mira un filo sotto il bordo: ci arriva senza fermarsi sulla soglia
        open.aim(-0.02f, 230f, 29f)
        run(animate)
    }

    private fun run(animate: Boolean) {
        if (animate && isAttachedToWindow) motion.start()
        else {
            motion.stop()
            shine = 0f
            more.jump(more.target)
            open.jump(max(0f, open.target))
            if (isOpen) place() else gone()
        }
    }

    private fun gone() {
        open.jump(0f)
        more.jump(0f)
        shine = 0f
        isFar = false
        if (visibility == VISIBLE) {
            visibility = INVISIBLE
            accessibilityPaneTitle = null
        }
        onMove?.invoke(0f)
    }

    /** Vero se si può rifare le righe senza che si veda: è chiusa del tutto. */
    val isAway: Boolean get() = !isOpen && pull == null && visibility != VISIBLE

    /**
     * Prova il vetro una volta, a vuoto: il primo disegno di un programma grafico è lento, e aprendo le impostazioni si
     * vedrebbe.
     */
    fun warmUp() {
        if (!isAway || stage == null) return
        warming = true
        place()
        visibility = VISIBLE
        postDelayed({
            if (warming) {
                warming = false
                if (!isOpen && pull == null && !motion.running) visibility = INVISIBLE
            }
        }, 90L)
    }

    private fun step(dt: Float): Boolean {
        val held = pull != null
        val a = if (held) false else open.step(dt)
        val b = more.step(dt)
        val c = count.step(dt)
        if (!isOpen && !held && open.value <= 0.002f) {
            gone()
            return false
        }
        val lit = min(1f, max(abs(if (held) 0f else open.speed) / 7f, abs(more.speed) / 5f))
        shine += (lit - shine) * min(1f, dt * (if (lit > shine) 18f else 6f))
        if (shine < 0.004f) shine = 0f
        place()
        return a || b || c || shine > 0f
    }

    /** Mette ogni cosa al suo posto per come sono adesso i due numeri. */
    private fun place() {
        val o = open.value
        val m = more.value
        shape.at(if (warming) 0.2f else o, rise(), frame)
        val s = shape
        box.set(s.left * density, s.top * density, s.right * density, s.bottom * density)
        edge.set(frame[0] * density, frame[1] * density, frame[2] * density, frame[3] * density)
        path.rewind()
        path.addRoundRect(box, s.corner * density, s.corner * density, Path.Direction.CW)
        val round = SheetShape.CORNER * density
        window.rewind()
        window.addRoundRect(edge, round, round, Path.Direction.CW)
        val seen = ((o - 0.2f) * 3f).coerceIn(0f, 1f)
        show(inside, seen * (1f - m * 2.6f).coerceIn(0f, 1f), box.top - 14f * m * density)
        // Maniglia e scritte salgono con il vetro e si fermano sotto il foro della fotocamera; il vetro arriva in cima da solo
        under = max(0f, (stage?.hole ?: 0f) - s.top)
        show(page, seen * ((m - 0.3f) * 2f).coerceIn(0f, 1f), box.top + (26f * (1f - m) + under) * density)
        // Le righe più lontane dal bordo lo seguono con un filo di ritardo, come una fisarmonica
        lines.forEachIndexed { i, l -> l.view.translationY = (1f - o) * 9f * (i + 1) * density }
        keys.translationY = (1f - o) * 9f * (lines.size + 1) * density
        if (!warming) onMove?.invoke(o)
        invalidate()
    }

    private fun show(view: View, alpha: Float, y: Float) {
        view.alpha = alpha
        view.translationY = y
        val next = if (alpha > 0.01f) VISIBLE else INVISIBLE
        if (view.visibility != next) view.visibility = next
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (stage == null) return
        val s = shape
        val o = open.value
        val seen = if (warming) 0.008f else min(1f, o * 14f)
        if (seen <= 0f) return
        canvas.save()
        // Appena nato il vetro è basso e i suoi angoli sono più stretti di quelli dell'immagine: non deve sporgere
        if (s.corner < SheetShape.CORNER) canvas.clipPath(window)
        val layer = if (seen < 1f) canvas.saveLayerAlpha(box, (255f * seen).toInt()) else -1
        val sweep = (s.right - s.left) * (0.75f - 1.1f * min(1f, o))
        glass.draw(canvas, box, s.corner * density, density, colors.panel, shine, sweep)
        if (layer >= 0) canvas.restoreToCount(layer)
        canvas.save()
        canvas.clipPath(path)
        super.dispatchDraw(canvas)
        grip.color = fade(0xFFFFFFFF.toInt(), 0.5f * ((o - 0.12f) * 4f).coerceIn(0f, 1f))
        val x = box.centerX()
        val y = box.top + (10f + under) * density
        canvas.drawRoundRect(x - 16f * density, y - 2f * density, x + 16f * density, y + 2f * density, 2f * density, 2f * density, grip)
        canvas.restore()
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        if (isOpen) { open.jump(1f); more.jump(more.target); shine = 0f } else gone()
    }

    // ---- il dito

    fun holds(x: Float, y: Float): Boolean = visibility == VISIBLE && box.contains(x, y)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Fuori dal vetro, o mentre se ne va, il tocco è per chi sta sotto
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!(isOpen && holds(ev.x, ev.y))) return false
            downX = ev.x
            downY = ev.y
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && pull == null && drags(ev)) take(ev)
        return pull != null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (pull == null && drags(event)) take(event)
                val p = pull ?: return true
                pullTo(p.from - (event.y - p.y) / density / max(1f, rise()), event.eventTime)
            }
            // Basta tirarla giù di un dito, che sia corta o allungata
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pull != null) letGo(1f - 84f / max(168f, rise()))
        }
        return true
    }

    /** Un filo prima della soglia del telefono: altrimenti la lista della pagina "Altro" si prenderebbe il gesto. */
    private fun drags(ev: MotionEvent): Boolean {
        val dy = ev.y - downY
        if (abs(dy) < 7f * density || abs(dy) <= abs(ev.x - downX)) return false
        return if (isFar) dy > 0f && page.atTop(downY - box.top - under * density) else true
    }

    private fun take(ev: MotionEvent) {
        pull = Pull(open.value, ev.y)
        open.speed = 0f
    }

    /** Il vetro sale quanto il dito che striscia in su, dalla freccetta, dai tasti o dall'immagine: [up] è la strada fatta, in dp. */
    fun pullUp(up: Float, time: Long) {
        val p = pull ?: Pull(max(0f, open.value), 0f).also { pull = it }
        warming = false
        pullTo(p.from + up / max(1f, rise()), time)
    }

    private fun pullTo(to: Float, time: Long) {
        val p = pull ?: return
        val next = max(0f, if (to > 1f) 1f + (to - 1f) * 0.12f else to)
        if (!p.last.isNaN() && time > p.time) p.speed = p.speed * 0.4f + (next - p.last) / max(4L, time - p.time) * 1000f * 0.6f
        p.last = next
        p.time = time
        open.value = next
        open.speed = 0f
        if (visibility != VISIBLE) visibility = VISIBLE
        if (!motion.running) place()
    }

    /** Il dito si alza: oltre [far], o con un colpo in su, resta aperta; altrimenti rientra. Vero se resta aperta. */
    fun letGo(far: Float = 0.3f): Boolean {
        val p = pull ?: return isOpen
        pull = null
        val speed = p.speed.coerceIn(-7f, 7f)
        val stays = speed > 1.4f || (speed > -1.4f && open.value > far)
        open.speed = speed
        if (stays) {
            open.aim(1f, 250f, 25f)
            run(Motion.wanted)
        } else onLeave?.invoke()
        return stays
    }
}

/**
 * La freccetta delle impostazioni, sotto Foto e Video. Da chiuse punta in su: si tira su o si tocca. Da aperte si gira in giù,
 * e toccandola le chiude. Finché non la si è tirata una volta dice anche che cosa apre.
 */
class HandleView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xDBFFFFFF.toInt()
    }
    private val words = Fonts.paint(14f * density, 600).apply { textAlign = Paint.Align.LEFT; color = 0xFFFFFFFF.toInt() }
    private val wide = words.measureText(WORD)
    private val arrow = Path()

    /** La parola, da 0 a 1, e il respiro della freccetta mentre c'è. */
    private val said = Spring(0f, 240f, 27f)
    private var beat = 0f
    private var open = 0f
    private val motion = Motion { dt ->
        val moving = said.step(dt)
        val talks = said.target > 0f
        beat = if (talks || moving) (beat + dt) % BEAT else 0f
        invalidate()
        moving || talks
    }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    /** Dice, o smette di dire, che cosa apre. */
    fun tell(on: Boolean) {
        val goal = if (on) 1f else 0f
        if (said.target == goal) return
        said.target = goal
        if (on) beat = 0f
        if (Motion.wanted && isAttachedToWindow) motion.start() else { said.jump(goal); invalidate() }
    }

    /** A che punto sono le impostazioni: la freccetta si gira con loro, e a metà strada si alza un filo. */
    fun follow(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (next == open) return
        open = next
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        motion.stop()
        said.jump(0f)
    }

    override fun onDraw(canvas: Canvas) {
        val t = said.value.coerceIn(0f, 1f)
        val x = width / 2f - (wide + 8f * density) / 2f * t
        val sway = if (Motion.wanted) t * (3f * cos(2f * PI.toFloat() * beat / BEAT) - 0.5f) else 0f
        val y = height / 2f + (sway - 5f * sin(PI.toFloat() * open)) * density
        val k = ((open - 0.25f) / 0.5f).coerceIn(0f, 1f)
        val bend = (3.2f - 6.4f * k * k * (3f - 2f * k)) * density
        arrow.rewind()
        arrow.moveTo(x - 10f * density, y + bend)
        arrow.lineTo(x, y - bend)
        arrow.lineTo(x + 10f * density, y + bend)
        canvas.drawPath(arrow, line)
        if (t > 0.02f) {
            words.alpha = (235f * t * t).toInt()
            canvas.drawText(WORD, x + 22f * density, Fonts.baseline(words, height / 2f), words)
        }
    }

    private companion object {
        const val WORD = "Impostazioni"
        const val BEAT = 1.25f
    }
}

/** La pagina "Altro": le scelte che si fanno una volta sola. */
class MorePage(context: Context) : LinearLayout(context) {
    private class Line(val title: String, val row: LinearLayout, val name: TextView, val detail: TextView, val switch: SwitchView)

    private val head = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val back = RoundButton(context).apply { glyph = Glyphs.back; glyphSize = 23f; onGlass = true; contentDescription = "Indietro" }
    private val title = words(21f, 600, 0xFFFFFFFF.toInt()).apply { text = "Altre impostazioni" }
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val first = LinearLayout(context).apply { orientation = VERTICAL }
    private val volumeRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val volumeName = words(16f, 600, 0xFFFFFFFF.toInt()).apply { text = "Tasti volume" }
    private val volume = ConnectedGroup(context).apply { tall = 36f; pad = 12f; least = 40f; inner = 11f; textSize = 14f; onGlass = true }
    private val reportRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val reportName = words(16f, 600, 0xFFFFFFFF.toInt()).apply { text = "Diagnostica" }
    private val report = WordButton(context)
    private val version = words(13f, 500, 0xFFFFFFFF.toInt()).apply { gravity = Gravity.CENTER; maxLines = 2 }
    private val lines = ArrayList<Line>()
    private var switches: List<SettingSwitch> = emptyList()

    var onBack: (() -> Unit)? = null
    var onVolume: ((Int) -> Unit)? = null
    var onReport: (() -> Unit)? = null
    /** La riga Diagnostica: serve solo a chi prova l'app. Nella versione finale non c'è. */
    var reports = false
        set(value) {
            if (field == value) return
            field = value
            reportRow.visibility = if (value) View.VISIBLE else View.GONE
        }
    var colors = PhoneColors.first(context)
        set(value) { field = value; dress() }

    init {
        orientation = VERTICAL
        setPadding(0, px(SheetShape.HEAD - 2f), 0, 0)
        head.setPadding(px(10f), 0, px(16f), 0)
        head.addView(back, LayoutParams(px(42f), px(42f)))
        head.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(12f) })
        addView(head, LayoutParams(LayoutParams.MATCH_PARENT, px(SheetShape.BAR)))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = px(2f) })
        list.addView(first, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        volumeRow.setPadding(px(20f), 0, px(9f), 0)
        volumeRow.addView(volumeName, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        volumeRow.addView(volume, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        list.addView(volumeRow, LayoutParams(LayoutParams.MATCH_PARENT, px(SheetShape.PAGE_ROW - SheetShape.PAGE_LESS)))
        reportRow.setPadding(px(20f), 0, px(9f), 0)
        reportRow.addView(reportName, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        report.write("Condividi", 36f, 14f)
        reportRow.addView(report, LayoutParams(LayoutParams.WRAP_CONTENT, px(36f)))
        reportRow.visibility = View.GONE
        list.addView(reportRow, LayoutParams(LayoutParams.MATCH_PARENT, px(SheetShape.PAGE_ROW - SheetShape.PAGE_LESS)))
        list.addView(version, LayoutParams(LayoutParams.MATCH_PARENT, px(SheetShape.ABOUT)))
        back.setOnClickListener { onBack?.invoke() }
        volume.onPick = { onVolume?.invoke(it) }
        report.onTap = { onReport?.invoke() }
        dress()
    }

    private var rowTall = SheetShape.PAGE_ROW

    /** Le righe si dividono [tall] dp, cioè l'immagine: in 4:3 si stringono quel che serve, in 16:9 si allargano; ciò che avanza va metà sopra e metà sotto. */
    fun fit(tall: Float) {
        val switches = max(lines.size, 8)
        val last = if (reports) 2 else 1
        val next = SheetShape.pageRow(tall, switches, last)
        val top = px(SheetShape.HEAD - 2f + SheetShape.pageAir(tall, switches, last))
        if (paddingTop != top) setPadding(0, top, 0, 0)
        if (next == rowTall) return
        rowTall = next
        for (l in lines) l.row.layoutParams.height = px(next)
        volumeRow.layoutParams.height = px(next - SheetShape.PAGE_LESS)
        reportRow.layoutParams.height = px(next - SheetShape.PAGE_LESS)
        list.requestLayout()
    }

    /** Vero se da [y], in pixel dal bordo alto del vetro, si può tirare giù senza togliere il gesto alla lista. */
    fun atTop(y: Float): Boolean = scroll.scrollY == 0 || y < paddingTop + px(SheetShape.BAR)

    fun toTop() = scroll.scrollTo(0, 0)

    private fun dress() {
        back.colors = colors
        volume.colors = colors
        report.colors = colors
        title.setTextColor(colors.text)
        for (t in listOf(volumeName, reportName)) t.setTextColor(colors.text)
        version.setTextColor(colors.faint)
        for (l in lines) { l.name.setTextColor(colors.text); l.detail.setTextColor(colors.faint); l.switch.colors = colors }
    }

    fun show(next: List<SettingSwitch>, volumeOptions: List<String>, volumeChosen: Int, about: String) {
        switches = next
        val same = lines.size == next.size && lines.indices.all { lines[it].title == next[it].title }
        if (!same) {
            first.removeAllViews()
            lines.clear()
            next.forEachIndexed { i, item ->
                val icon = object : View(context) {
                    override fun onDraw(canvas: Canvas) = item.glyph.draw(canvas, width / 2f, height / 2f, px(24f).toFloat(), colors.faint)
                }
                val name = words(16f, 600, colors.text).apply { text = item.title }
                val detail = words(13f, 500, colors.faint).apply { text = item.detail }
                val switch = SwitchView(context).apply { colors = this@MorePage.colors; on = item.on; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
                val text = LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(name)
                    addView(detail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(3f) })
                }
                val row = object : LinearLayout(context) {
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        info.className = android.widget.Switch::class.java.name
                        info.isCheckable = true
                        info.isChecked = switch.on
                    }
                }.apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(16f), 0, px(16f), 0)
                    addView(icon, LayoutParams(px(24f), px(24f)))
                    addView(text, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(16f); rightMargin = px(12f) })
                    addView(switch)
                    contentDescription = item.title
                    setOnClickListener { switches.getOrNull(i)?.let { s -> if (s.enabled) s.flip(!s.on) } }
                }
                first.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, px(rowTall)))
                lines.add(Line(item.title, row, name, detail, switch))
            }
        }
        next.forEachIndexed { i, item ->
            lines[i].switch.on = item.on
            lines[i].detail.text = item.detail
            lines[i].row.alpha = if (item.enabled) 1f else 0.5f
        }
        volume.setItems(volumeOptions.map { ConnectedGroup.Item(it, "Tasti volume: $it") }, volumeChosen)
        version.text = about
    }
}
