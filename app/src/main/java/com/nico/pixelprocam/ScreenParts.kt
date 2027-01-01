package com.nico.pixelprocam

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.view.Choreographer
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import kotlin.math.abs

/** I colori del tema del telefono (Material You). Prima di Android 12 il telefono non li offre: si usano quelli di riserva. */
class PhoneColors(context: Context) {
    private val resources = context.applicationContext.resources

    private fun system(name: String): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val id = resources.getIdentifier(name, "color", "android")
        if (id == 0) return null
        return try { resources.getColor(id, null) } catch (_: Exception) { null }
    }

    private fun between(first: String, second: String, share: Float): Int? {
        val a = system(first) ?: return null
        val b = system(second) ?: return null
        return ColorUtils.blendARGB(a, b, share)
    }

    /** Tasto acceso, e ciò che ci sta scritto sopra. */
    val accent = system("system_secondary_dark") ?: system("system_accent2_200") ?: 0xFFC3C6D7.toInt()
    val onAccent = system("system_on_secondary_dark") ?: system("system_accent2_800") ?: 0xFF2B2F3D.toInt()
    /** Tasti spenti, righe dei pannelli, scelte dentro le righe, fondo delle schermate. */
    val key = system("system_surface_container_high_dark") ?: between("system_neutral1_900", "system_neutral1_800", 0.62f) ?: 0xFF2B2B30.toInt()
    val panel = system("system_surface_container_dark") ?: between("system_neutral1_900", "system_neutral1_800", 0.2f) ?: 0xFF1F1F23.toInt()
    val raised = system("system_surface_container_highest_dark") ?: between("system_neutral1_800", "system_neutral1_700", 0.2f) ?: 0xFF35353B.toInt()
    val ground = system("system_surface_dark") ?: system("system_neutral1_900") ?: 0xFF131316.toInt()
    val text = system("system_on_surface_dark") ?: system("system_neutral1_100") ?: 0xFFE4E2E8.toInt()
    val faint = system("system_on_surface_variant_dark") ?: system("system_neutral2_200") ?: 0xFFC2C1CB.toInt()
    val red = 0xFFEA4335.toInt()
    /** Lo stesso colore dei tasti, trasparente: per ciò che sta sopra l'immagine. */
    val veil = ColorUtils.setAlphaComponent(panel, 150)

    override fun equals(other: Any?) = other is PhoneColors && other.accent == accent && other.key == key && other.panel == panel
    override fun hashCode() = accent * 31 + key

    companion object {
        private var known: PhoneColors? = null

        /** Quelli con cui nascono le viste: letti una volta sola, l'apertura è più svelta. Poi li dà MainActivity. */
        fun first(context: Context): PhoneColors = known ?: PhoneColors(context).also { known = it }
    }
}

/** Il carattere del telefono, nella versione arrotondata dove c'è. */
object Fonts {
    private val family: Typeface by lazy {
        listOf("google-sans-flex", "google-sans-text", "google-sans").map { Typeface.create(it, Typeface.NORMAL) }
            .firstOrNull { it != Typeface.DEFAULT } ?: Typeface.DEFAULT
    }
    private val known = HashMap<Int, Typeface>()

    fun weight(value: Int): Typeface = known.getOrPut(value) { Typeface.create(family, value, false) }

    fun paint(size: Float, weight: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = weight(weight)
        textSize = size
        textAlign = Paint.Align.CENTER
        round(this)
    }

    /** Lettere arrotondate, se il carattere le ha; altrimenti resta com'è. */
    fun round(paint: Paint) {
        try { paint.fontVariationSettings = "'ROND' 100" } catch (_: Exception) { }
    }

    /** Linea di base per scrivere a metà altezza. */
    fun baseline(paint: Paint, centre: Float): Float = centre - (paint.descent() + paint.ascent()) / 2f
}

/** Un'icona: una parte piena e una a tratto, disegnate su un quadrato da 24. */
class Glyph(fill: String?, line: String?, private val stroke: Float = 2f, private val evenOdd: Boolean = false) {
    private val full = fill?.let { PathParser.createPathFromPathData(it) }?.apply { if (evenOdd) fillType = Path.FillType.EVEN_ODD }
    private val drawn = line?.let { PathParser.createPathFromPathData(it) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    fun draw(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int, turn: Float = 0f) {
        val s = size / 24f
        canvas.save()
        canvas.translate(cx, cy)
        if (turn != 0f) canvas.rotate(turn)
        canvas.scale(s, s)
        canvas.translate(-12f, -12f)
        paint.color = color
        if (full != null) { paint.style = Paint.Style.FILL; canvas.drawPath(full, paint) }
        if (drawn != null) { paint.style = Paint.Style.STROKE; paint.strokeWidth = stroke; canvas.drawPath(drawn, paint) }
        canvas.restore()
    }
}

/** Le icone della schermata. */
object Glyphs {
    private fun dot(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    val share by lazy { Glyph(dot(6f, 12f, 2.8f) + dot(17.8f, 5.4f, 2.8f) + dot(17.8f, 18.6f, 2.8f), "M8.3 10.8l7.3 -4.2M8.3 13.2l7.3 4.2", 2.1f) }
    val flip by lazy { Glyph(null, "M4.7 10.8A7.5 7.5 0 0 1 18.4 8M18.9 3.9V8.3H14.5M19.3 13.2A7.5 7.5 0 0 1 5.6 16M5.1 20.1V15.7H9.5", 2.1f) }
    val zoom by lazy { Glyph(null, dot(10.5f, 10.5f, 6.3f) + "M15.3 15.3L19.8 19.8M10.5 8v5M8 10.5h5", 2.2f) }
    val styles by lazy {
        Glyph(
            "M5 12.8h11.6l-5.2 5.2a1.4 1.4 0 0 1 -2 0zM19.9 15c1 1.3 1.5 2.2 1.5 3a1.5 1.5 0 0 1 -3 0c0 -0.8 0.5 -1.7 1.5 -3z",
            "M8.3 3.6l8.3 8.3a1.2 1.2 0 0 1 0 1.7l-5 5a1.7 1.7 0 0 1 -2.4 0l-4.6 -4.6a1.7 1.7 0 0 1 0 -2.4l6 -6"
        )
    }
    val close by lazy { Glyph(null, "M6.5 6.5l11 11M17.5 6.5l-11 11", 2.4f) }
    val back by lazy { Glyph(null, "M19 12H5.5M11.5 5.5L5 12l6.5 6.5", 2.2f) }
    val photo by lazy {
        Glyph(
            "M9.7 4.5h4.6c0.6 0 1.1 0.3 1.5 0.7l1.1 1.3h1.6a3 3 0 0 1 3 3v7a3 3 0 0 1 -3 3h-13a3 3 0 0 1 -3 -3v-7a3 3 0 0 1 3 -3h1.6l1.1 -1.3" +
                "c0.4 -0.4 0.9 -0.7 1.5 -0.7zM12 8.7a4.3 4.3 0 1 0 0 8.6a4.3 4.3 0 0 0 0 -8.6zM12 10.7a2.3 2.3 0 1 1 0 4.6a2.3 2.3 0 0 1 0 -4.6z",
            null, evenOdd = true
        )
    }
    val video by lazy { Glyph("M5.5 6h8.5a3 3 0 0 1 3 3v6a3 3 0 0 1 -3 3H5.5a3 3 0 0 1 -3 -3V9a3 3 0 0 1 3 -3zM18.2 10.4l3.1 -2.2a0.7 0.7 0 0 1 1.1 0.6v6.4a0.7 0.7 0 0 1 -1.1 0.6l-3.1 -2.2z", null) }
    val gear by lazy {
        Glyph(
            null,
            "M10.3 3.8h3.4l0.6 2.3l1.9 1.1l2.3 -0.7l1.7 2.9l-1.7 1.6v2l1.7 1.6l-1.7 2.9l-2.3 -0.7l-1.9 1.1l-0.6 2.3h-3.4l-0.6 -2.3l-1.9 -1.1" +
                "l-2.3 0.7l-1.7 -2.9l1.7 -1.6v-2L3.8 9.4l1.7 -2.9l2.3 0.7l1.9 -1.1z" + dot(12f, 12f, 2.9f)
        )
    }
    val lockOpen by lazy { Glyph("M8.2 10.5h7.6a3 3 0 0 1 3 3v3.5a3 3 0 0 1 -3 3h-7.6a3 3 0 0 1 -3 -3v-3.5a3 3 0 0 1 3 -3z", "M8 10.5V7.5a4 4 0 0 1 7.7 -1.5", 2.2f) }
    val lockShut by lazy { Glyph("M8.2 10.5h7.6a3 3 0 0 1 3 3v3.5a3 3 0 0 1 -3 3h-7.6a3 3 0 0 1 -3 -3v-3.5a3 3 0 0 1 3 -3z", "M8 10.5V8a4 4 0 0 1 8 0v2.5", 2.2f) }
    val steady by lazy { Glyph(null, "M4 8.5c-1.2 1.2 -1.2 2.3 0 3.5s1.2 2.3 0 3.5M20 8.5c1.2 1.2 1.2 2.3 0 3.5s-1.2 2.3 0 3.5M10.5 5.5h3a2.5 2.5 0 0 1 2.5 2.5v8a2.5 2.5 0 0 1 -2.5 2.5h-3a2.5 2.5 0 0 1 -2.5 -2.5v-8a2.5 2.5 0 0 1 2.5 -2.5z") }
    /** Tiene fermo lo zoom spinto: la mano che trema, come nella Fotocamera Pixel. */
    val hand by lazy {
        Glyph(
            "M7.9 11.2h9v4.3a4.9 4.9 0 0 1 -4.9 4.9h-0.5c-1.8 0 -3.1 -0.8 -4.1 -2.3l-2.5 -3.9a1.2 1.2 0 0 1 1.9 -1.45l1.1 1.25z",
            "M8.9 12.4V7.3M11.3 11.4V5.7M13.7 11.4V6.3M16 12.6V8.5M2.6 7.4c-1 1 -1 1.9 0 2.9s1 1.9 0 2.9M20.9 7.4c1 1 1 1.9 0 2.9s-1 1.9 0 2.9", 1.9f
        )
    }
    val flower by lazy {
        Glyph(
            dot(12f, 5.35f, 2.08f) + dot(15.38f, 7.8f, 2.08f) + dot(14.09f, 11.77f, 2.08f) + dot(9.91f, 11.77f, 2.08f) + dot(8.62f, 7.8f, 2.08f) +
                dot(12f, 8.9f, 1.25f),
            "M12 14.6V21M12 20.8c-0.2 -2.5 -2 -4 -5 -4.1M12 20.8c0.2 -2.5 2 -4 5 -4.1", 1.9f
        )
    }
    val more by lazy { Glyph(dot(5.5f, 12f, 2f) + dot(12f, 12f, 2f) + dot(18.5f, 12f, 2f), null) }
    val play by lazy { Glyph("M8.5 6.2a1 1 0 0 1 1.5 -0.9l8.4 5.1a1.9 1.9 0 0 1 0 3.2l-8.4 5.1a1 1 0 0 1 -1.5 -0.9z", null) }

    // Controlli manuali
    val light by lazy { Glyph(null, dot(12f, 12f, 3.8f) + "M12 2.8v1.6M12 19.6v1.6M2.8 12h1.6M19.6 12h1.6M5.5 5.5l1.1 1.1M17.4 17.4l1.1 1.1M5.5 18.5l1.1 -1.1M17.4 6.6l1.1 -1.1") }
    val shadows by lazy { Glyph("M12 3.5a8.5 8.5 0 0 1 0 17c-3.3 0 -6 -3.8 -6 -8.5s2.7 -8.5 6 -8.5z", dot(12f, 12f, 8.5f)) }
    val white by lazy { Glyph(dot(9f, 16.5f, 3f), "M11.5 13V5.5a2.5 2.5 0 0 0 -5 0V13a4.5 4.5 0 1 0 5 0zM15.5 6h5M15.5 10h3.5") }
    val focus by lazy { Glyph(dot(12f, 12f, 2f), "M4 8.5V7a3 3 0 0 1 3 -3h1.5M15.5 4H17a3 3 0 0 1 3 3v1.5M20 15.5V17a3 3 0 0 1 -3 3h-1.5M8.5 20H7a3 3 0 0 1 -3 -3v-1.5") }
    val clock by lazy { Glyph(null, dot(12f, 13.3f, 7.8f) + "M12 9.5v3.9l2.6 1.7M9.5 2.5h5") }
    val iso by lazy { Glyph(null, "M4.5 10.5l6 -6M4.5 16.5l12 -12M7.5 19.5l12 -12M13.5 19.5l6 -6") }

    // Altre impostazioni
    val grid by lazy { Glyph(null, "M6.5 3.5h11a3 3 0 0 1 3 3v11a3 3 0 0 1 -3 3h-11a3 3 0 0 1 -3 -3v-11a3 3 0 0 1 3 -3zM9.2 3.5v17M14.8 3.5v17M3.5 9.2h17M3.5 14.8h17", 1.9f) }
    val level by lazy { Glyph(null, "M2.5 12h5M16.500 12h5M7.5 12a4.5 4.5 0 1 0 9 0a4.5 4.5 0 1 0 -9 0zM12 9.500v5", 1.9f) }
    val buzz by lazy { Glyph(null, "M9.5 4h5a2 2 0 0 1 2 2v12a2 2 0 0 1 -2 2h-5a2 2 0 0 1 -2 -2V6a2 2 0 0 1 2 -2zM4 9v6M20 9v6M1.5 10.5v3M22.5 10.5v3", 1.9f) }
    val plus by lazy { Glyph(null, dot(10.5f, 10.5f, 6.5f) + "M15.3 15.3L20 20M10.5 8v5M8 10.5h5", 1.9f) }
    val hdr by lazy { Glyph(null, "M3.5 15.5a8.5 8.5 0 0 1 17 0M1.5 19h21M12 2.5v1.5M4.6 6.1l1 1M19.4 6.1l-1 1M12 11.5v4", 1.9f) }
    val mirror by lazy { Glyph(null, "M12 3v18M8.5 7.5L3.5 18h5zM15.5 7.5l5 10.5h-5z", 1.9f) }
    val sound by lazy { Glyph(null, "M4 9.5v5h3.5l5 4v-13l-5 4zM16 9.5a3.5 3.5 0 0 1 0 5M18.500 6.500a7.500 7.500 0 0 1 0 11", 1.9f) }
    val place by lazy { Glyph(null, "M12 21c4.5 -4.3 7 -7.7 7 -10.8A7 7 0 0 0 5 10.2C5 13.3 7.5 16.700 12 21z" + dot(12f, 10.200f, 2.500f), 1.9f) }
}

/** Un valore attaccato a una molla: quello che dà ai movimenti di Material 3 Expressive il loro piccolo rimbalzo. */
class Spring(var value: Float, private var stiffness: Float, private var damping: Float, private val close: Float = 0.0015f) {
    var target = value
    var speed = 0f

    val still: Boolean get() = value == target && speed == 0f

    fun jump(to: Float) { target = to; value = to; speed = 0f }

    /** Verso [to] con un'altra molla: chi si apre rimbalza un filo, chi si chiude no. */
    fun aim(to: Float, stiffness: Float, damping: Float) {
        this.stiffness = stiffness
        this.damping = damping
        target = to
    }

    /** Un passo di [dt] secondi. Vero se si è mosso. */
    fun step(dt: Float): Boolean {
        if (still) return false
        // Passi corti: con uno solo, lungo, una molla rigida scapperebbe
        var left = dt
        while (left > 0f) {
            val t = minOf(left, 0.008f)
            speed += ((target - value) * stiffness - speed * damping) * t
            value += speed * t
            left -= t
        }
        if (abs(target - value) < close && abs(speed) < close * 14f) { value = target; speed = 0f }
        return true
    }

    companion object {
        /** Cambio di forma e di posto dei tasti. */
        fun quick(value: Float = 0f) = Spring(value, 420f, 24f)
    }
}

/** Chiama [step] a ogni fotogramma dello schermo finché risponde vero. [quick]: falso per ciò che sta quasi sempre fermo, e non merita lo schermo a 120. */
class Motion(private val quick: Boolean = true, private val step: (Float) -> Boolean) : Choreographer.FrameCallback {
    private var last = 0L
    var running = false
        private set

    fun start() {
        if (running) return
        running = true
        last = 0L
        if (quick) beat?.invoke()
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (last == 0L) 0.008f else ((frameTimeNanos - last) / 1e9f).coerceIn(0.001f, 0.034f)
        last = frameTimeNanos
        if (quick) beat?.invoke()
        // Un passo può anche fermare tutto: senza guardarlo, ripartendo i passi per fotogramma diventerebbero due
        if (step(dt) && running) Choreographer.getInstance().postFrameCallback(this) else running = false
    }

    companion object {
        /** Avvisato a ogni passo di ogni animazione: vedi [PaceView]. */
        var beat: (() -> Unit)? = null

        /** Chi ha spento le animazioni del telefono non le vuole nemmeno qui. */
        val wanted: Boolean get() = ValueAnimator.areAnimatorsEnabled()
    }
}

/** Il filo di luce sul bordo alto dei tasti: è il pizzico di vetro sui tasti a fondo nero. */
class Sheen {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var top = Float.NaN
    private var bottom = Float.NaN
    private var bright = false

    fun draw(canvas: Canvas, path: Path, box: RectF, density: Float, on: Boolean) {
        if (box.top != top || box.bottom != bottom || on != bright) {
            top = box.top; bottom = box.bottom; bright = on
            val h = box.height()
            val high = if (on) 0x4DFFFFFF else 0x1AFFFFFF
            val low = if (on) 0x00FFFFFF else 0x04FFFFFF
            fill.shader = LinearGradient(0f, box.top, 0f, box.top + h * 0.6f, high, low, Shader.TileMode.CLAMP)
            edge.shader = LinearGradient(
                0f, box.top, 0f, box.bottom,
                intArrayOf(if (on) 0xB3FFFFFF.toInt() else 0x42FFFFFF, 0x14FFFFFF, 0x10FFFFFF), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP
            )
        }
        edge.strokeWidth = density
        canvas.drawPath(path, fill)
        canvas.save()
        canvas.clipPath(path)
        canvas.drawPath(path, edge)
        canvas.restore()
    }
}

fun fade(color: Int, alpha: Float): Int = Color.argb((Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt(), Color.red(color), Color.green(color), Color.blue(color))
