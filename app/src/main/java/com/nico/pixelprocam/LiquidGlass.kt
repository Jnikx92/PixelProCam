package com.nico.pixelprocam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Il riquadro del mirino, con gli angoli tondi. Tiene i suoi contenuti in un nodo di disegno a parte, così il vetro che ci
 * sta sopra può ridisegnarli, sfocati e piegati ai bordi, senza copiare l'immagine: si aggiorna da solo a ogni fotogramma.
 */
class Backdrop @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private val node = RenderNode("mirino")

    var corner: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidateOutline()
        }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, corner)
        }
        clipToOutline = true
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated || width == 0 || height == 0) {
            super.dispatchDraw(canvas)
            return
        }
        node.setPosition(0, 0, width, height)
        val recording = node.beginRecording()
        try {
            super.dispatchDraw(recording)
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
    }

    fun paintOn(canvas: Canvas): Boolean {
        if (!node.hasDisplayList()) return false
        canvas.drawRenderNode(node)
        return true
    }
}

/**
 * Una lastra di vetro sopra il mirino: sfoca ciò che ha dietro, lo piega verso i bordi e prende un filo di luce in alto.
 * Da Android 13 il vetro è completo, da 12 solo sfocato, prima è un velo trasparente.
 */
class GlassPlate(private val view: View) {
    var backdrop: Backdrop? = null

    private val node = RenderNode("vetro")
    private val here = IntArray(2)
    private val there = IntArray(2)
    private val path = Path()
    private val veil = Paint(Paint.ANTI_ALIAS_FLAG)
    private var made = ""

    /** Disegna la lastra nel rettangolo [box] (coordinate della vista) con angoli [radius]. */
    fun draw(canvas: Canvas, box: RectF, radius: Float, density: Float, tone: Int) {
        val behind = backdrop
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || behind == null || !canvas.isHardwareAccelerated) {
            veil.color = fade(tone, 0.62f)
            canvas.drawRoundRect(box, radius, radius, veil)
            return
        }
        val m = (12f * density).toInt()
        val l = floor(box.left).toInt() - m
        val t = floor(box.top).toInt() - m
        val r = floor(box.right).toInt() + 1 + m
        val b = floor(box.bottom).toInt() + 1 + m
        node.setPosition(l, t, r, b)
        view.getLocationInWindow(here)
        behind.getLocationInWindow(there)
        val recording = node.beginRecording()
        val drawn = try {
            recording.translate((there[0] - here[0] - l).toFloat(), (there[1] - here[1] - t).toFloat())
            behind.paintOn(recording)
        } finally {
            node.endRecording()
        }
        val wanted = "${r - l}x${b - t} $radius $tone"
        val full = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && GlassShaders.plateWorks
        if (wanted != made) {
            made = wanted
            val blur = RenderEffect.createBlurEffect(9f * density, 9f * density, Shader.TileMode.CLAMP)
            val lens = if (full) GlassShaders.plate(m.toFloat() + box.width() / 2f, m.toFloat() + box.height() / 2f, box.width() / 2f, box.height() / 2f, radius, density, tone) else null
            node.setRenderEffect(if (lens != null) RenderEffect.createChainEffect(lens, blur) else blur)
        }
        if (full) {
            canvas.drawRenderNode(node)
            return
        }
        path.rewind()
        path.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        if (drawn) canvas.drawRenderNode(node)
        veil.color = fade(tone, 0.42f)
        canvas.drawRect(box, veil)
        canvas.restore()
    }
}

/**
 * Lo stile scelto, sopra tutto ciò che il mirino mostra. Con la scelta degli stili aperta l'immagine resta ferma e davanti
 * scorrono i vetri, uno per stile, che ai lati si toccano e si fondono come gocce.
 */
class StyleGlass(private val target: View) {
    var look: Look = Look.ORIGINAL
        private set

    /** Vetro davanti (0..1) e quale stile sta al centro (con la virgola mentre scorre). */
    val open = Spring(0f, 330f, 27f)
    val place = Spring(0f, 150f, 21f)

    private var shine = 0f
    private var pace = 0f
    private var seed = 0f
    private val panes = FloatArray(GlassShaders.PANES * 4)
    private var firstPane = 0
    private var applied = ""

    /** Il vetro scorrevole c'è solo da Android 13. Prima gli stili si vedono, senza vetro. */
    val slides: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && GlassShaders.styleWorks

    /** Distanza tra un vetro e il successivo, in dp. */
    val pitch = 360f

    fun choose(next: Look, animate: Boolean) {
        look = next
        place.target = next.ordinal.toFloat()
        if (!animate || open.value < 0.02f) place.jump(next.ordinal.toFloat())
    }

    /** Un passo dell'animazione. [dragging]: il dito tiene il vetro, che non va da nessuna parte da solo. */
    fun step(dt: Float, dragging: Boolean): Boolean {
        val before = place.value
        var moving = open.step(dt)
        if (!dragging) moving = place.step(dt) || moving
        if (open.value <= 0.001f && open.target == 0f && !dragging) place.jump(look.ordinal.toFloat())
        val speed = if (dt > 0f) (place.value - before) / dt else 0f
        pace = pace * 0.72f + speed * 0.28f
        val lit = max(min(1f, abs(pace) / 3.2f), if (!open.still) 0.8f * min(1f, abs(open.speed) / 4f) else 0f)
        shine += (lit - shine) * min(1f, dt * (if (lit > shine) 16f else 5f))
        if (shine < 0.004f) shine = 0f
        if (abs(pace) < 0.01f) pace = 0f
        return moving || shine > 0f || pace != 0f || dragging
    }

    /** Ricalcola i colori del mirino. Da chiamare quando cambia lo stile, il vetro si muove o il mirino cambia misura. */
    fun apply(density: Float) {
        val plain = look == Look.ORIGINAL && open.value <= 0.001f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && GlassShaders.styleWorks) {
            if (plain) {
                if (applied.isNotEmpty()) { applied = ""; target.setRenderEffect(null) }
                return
            }
            val still = open.value <= 0.001f
            val name = "${look.name} ${target.width}x${target.height}"
            if (still && applied == name) return
            layPanes(density)
            seed = (seed + 7.31f) % 97f
            target.setRenderEffect(
                GlassShaders.style(
                    target.width.toFloat(), target.height.toFloat(), density, look,
                    if (still) 0f else min(1f, open.value), 5f + 30f * min(1f, abs(pace) / 5f), shine, seed, firstPane, panes
                )
            )
            applied = if (still) name else "si muove"
            return
        }
        // Senza programmi grafici propri: la tinta più vicina che una matrice di colore può dare
        val name = if (look == Look.ORIGINAL) "" else look.name
        if (applied == name) return
        applied = name
        if (look == Look.ORIGINAL) {
            target.setLayerType(View.LAYER_TYPE_NONE, null)
        } else {
            target.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = ColorMatrixColorFilter(LookMatrix.of(look)) })
        }
    }

    private fun layPanes(density: Float) {
        val w = target.width / density
        val h = target.height / density
        val o = max(0f, open.value)
        val rush = min(1f, abs(pace) / 3.2f)
        val step = 480f + (pitch - 480f) * o
        // Solo i vetri vicini: gli altri sono fuori dallo schermo
        firstPane = floor(place.value - 1.7f).toInt() + 1
        for (n in 0 until GlassShaders.PANES) {
            val i = firstPane + n
            val d = i - place.value
            val near = i in Look.entries.indices && abs(d) < 1.7f && o > 0.001f
            val k = n * 4
            panes[k] = if (near) w / 2f + d * step else 0f
            panes[k + 1] = if (near) h / 2f else 0f
            panes[k + 2] = if (near) (236f + (176f - 236f) * o) * (w / 396f) * (1f + rush * 0.012f) else 0f
            panes[k + 3] = if (near) (h / 2f + 40f - 52f * o) * (1f - rush * 0.012f) else 0f
        }
    }
}

/** I programmi grafici del vetro. Se il telefono li rifiuta si passa alle versioni semplici, senza che l'app se ne accorga. */
object GlassShaders {
    private const val TAG = "GcamPro"

    /** Vetri che si possono vedere insieme mentre scorrono. */
    const val PANES = 4

    // Rettangolo tondo: quanto si è lontani dal bordo (negativo dentro) e da che parte si esce
    private const val BOX = """
        float3 box(float2 p, float2 h, float r) {
            float2 q = abs(p) - h + r;
            float2 s = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
            float2 o = max(q, float2(0.0));
            float l = length(o);
            float m = max(q.x, q.y);
            float2 n = m > 0.0 ? o / max(l, 0.001) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
            return float3(min(m, 0.0) + l - r, n * s);
        }
    """

    const val PLATE = """
        uniform shader content;
        uniform float4 cap;
        uniform float corner;
        uniform float dens;
        uniform float3 tone;
    """ + BOX + """
        half4 main(float2 xy) {
            float3 b = box((xy - cap.xy) / dens, cap.zw / dens, corner / dens);
            float a = 1.0 - smoothstep(-0.5, 0.8, b.x);
            float shade = 0.2 * exp(-max(b.x, 0.0) / 6.0) * (1.0 - a);
            float k = 1.0 - clamp(-b.x / 13.0, 0.0, 1.0);
            k = k * k * k;
            float3 c = float3(content.eval(xy - b.yz * k * 26.0 * dens).rgb);
            c = mix(c, tone, 0.34) * 0.9 + 0.03;
            float u = dot(b.yz, float2(-0.4, -0.92));
            c += (1.0 - smoothstep(0.1, 1.4, abs(b.x + 1.0))) * (0.12 + 0.5 * pow(max(u, 0.0), 1.4) + 0.26 * pow(max(-u, 0.0), 2.0));
            c = clamp(c, 0.0, 1.0);
            return half4(half3(c * a), half(a + shade));
        }
    """

    // Le letture dell'immagine si fanno sempre tutte, per ogni punto: metterle dentro un "se" che cambia da un punto a
    // quello accanto lascia al programma grafico del telefono un risultato non definito, che si vede come puntini sul bordo
    const val STYLE = """
        uniform shader content;
        uniform shader lut;
        uniform float2 size;
        uniform float dens;
        uniform float still;
        uniform float merge;
        uniform float seed;
        uniform float open;
        uniform float shine;
        uniform float first;
        uniform float4 pane[$PANES];
    """ + BOX + """
        float3 look(float k, float3 c) {
            c = clamp(c, 0.0, 1.0) * 15.0;
            float b = floor(c.b);
            float e = min(b + 1.0, 15.0);
            float2 q = float2(c.r + 0.5, k * 16.0 + c.g + 0.5);
            float3 one = float3(lut.eval(q + float2(b * 16.0, 0.0)).rgb);
            float3 two = float3(lut.eval(q + float2(e * 16.0, 0.0)).rgb);
            return mix(one, two, c.b - b);
        }
        float noise(float2 p) {
            float3 q = fract(float3(p.x, p.y, p.x) * 0.1031);
            q += dot(q, q.yzx + 33.33);
            return fract((q.x + q.y) * q.z);
        }
        // Quanta grana ha uno stile sta nell'ultima riga della tabella
        float3 rough(float k, float3 c, float2 p) {
            float g = float(lut.eval(float2(k + 0.5, 160.5)).r) * 0.25;
            float n = noise(floor(p * 1.5) + seed) - 0.5;
            return c + n * g * (1.2 - 0.7 * dot(c, float3(0.333)));
        }
        // Ai bordi dello schermo il vetro guarda anche fuori dall'immagine: lì la si vede riflessa
        float3 seen(float2 q) {
            q = abs(q);
            return float3(content.eval(size - abs(size - q)).rgb);
        }
        half4 main(float2 xy) {
            float2 p = xy / dens;
            half4 raw = content.eval(xy);
            if (open <= 0.0) {
                return half4(half3(clamp(rough(still, look(still, float3(raw.rgb)), p), 0.0, 1.0)), raw.a);
            }
            float3 m = float3(1000.0, 0.0, 0.0);
            float one = 0.0;
            float two = 0.0;
            float d1 = 1000.0;
            float d2 = 1000.0;
            float4 mine = pane[0];
            for (int i = 0; i < $PANES; i++) {
                float4 v = pane[i];
                if (v.z > 0.0 && abs(p.x - v.x) <= v.z + 40.0) {
                    float3 b = box(p - v.xy, v.zw, 34.0);
                    float h = max(merge - abs(m.x - b.x), 0.0) / merge;
                    float w = b.x < m.x ? 1.0 - 0.5 * h : 0.5 * h;
                    if (b.x < d1) { d2 = d1; two = one; d1 = b.x; one = first + float(i); mine = v; }
                    else if (b.x < d2) { d2 = b.x; two = first + float(i); }
                    m = float3(min(m.x, b.x) - h * h * merge * 0.25, mix(m.yz, b.yz, w));
                }
            }
            float3 below = look(0.0, float3(raw.rgb)) * (1.0 - open * (0.42 + 0.3 * exp(-max(m.x, 0.0) / 10.0)));
            float cover = 1.0 - smoothstep(-0.5, 0.8, m.x);
            float both = 0.5 * (1.0 - smoothstep(0.0, 1.0, (d2 - d1) / merge));
            float k = 1.0 - clamp(-m.x / 21.0, 0.0, 1.0);
            float e = k * k * k * open;
            float2 off = -m.yz * e * 42.0 * dens;
            float u = dot(m.yz, float2(-0.5, -0.86));
            float line = ((1.0 - smoothstep(0.1, 1.5, abs(m.x + 1.2))) * (0.26 + 0.74 * pow(max(u, 0.0), 1.5) + 0.5 * pow(max(-u, 0.0), 2.2))
                + (1.0 - smoothstep(0.0, 7.0, abs(m.x + 9.0))) * 0.1 * max(u, 0.0)) * open;
            float ray = dot(p - mine.xy, normalize(float2(1.0, 0.42))) / 230.0;
            float gleam = shine * (0.16 * (1.0 - smoothstep(0.0, 0.42, abs(ray + 0.12))) + 0.08 * (1.0 - smoothstep(0.0, 0.12, abs(ray - 0.42))));
            float2 z = off * e * 0.2;
            float3 c = float3(seen(xy + off + z).r, seen(xy + off).g, seen(xy + off - z).b);
            float3 o = rough(one, mix(look(one, c), look(two, c), both), p);
            o = mix(o, float3(1.0), min(1.0, e * 0.09 + line * 0.85 + gleam));
            o = mix(below, clamp(o, 0.0, 1.0), cover);
            return half4(half3(o), raw.a);
        }
    """

    /** Vero se il telefono ha accettato il programma; si prova una volta sola. */
    val plateWorks: Boolean by lazy { works("lastra", PLATE) }
    val styleWorks: Boolean by lazy { works("stili", STYLE) }

    private fun works(name: String, code: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            compile(code)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Vetro semplice, $name non accettato: ${e.message.orEmpty().take(600)}")
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun compile(code: String) = RuntimeShader(code)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun plate(cx: Float, cy: Float, hw: Float, hh: Float, radius: Float, density: Float, tone: Int): RenderEffect {
        val s = RuntimeShader(PLATE)
        s.setFloatUniform("cap", cx, cy, hw, hh)
        s.setFloatUniform("corner", radius)
        s.setFloatUniform("dens", density)
        s.setFloatUniform("tone", Color.red(tone) / 255f, Color.green(tone) / 255f, Color.blue(tone) / 255f)
        return RenderEffect.createRuntimeShaderEffect(s, "content")
    }

    private var styleShader: Any? = null

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun style(
        width: Float, height: Float, density: Float, look: Look, open: Float, merge: Float, shine: Float, seed: Float, first: Int, panes: FloatArray
    ): RenderEffect {
        val s = (styleShader as? RuntimeShader) ?: RuntimeShader(STYLE).also { fresh ->
            val n = Look.SCREEN_SIDE
            val tall = n * Look.entries.size
            val table = Bitmap.createBitmap(n * n, tall + 1, Bitmap.Config.ARGB_8888)
            table.setPixels(Look.screenTable(), 0, n * n, 0, 0, n * n, tall)
            for (style in Look.entries) (style.grain * 4f * 255f).roundToInt().let { table.setPixel(style.ordinal, tall, Color.rgb(it, it, it)) }
            val source = BitmapShader(table, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            source.filterMode = BitmapShader.FILTER_MODE_LINEAR
            fresh.setInputBuffer("lut", source)
            styleShader = fresh
        }
        // Mezzo pixel dentro: sull'ultima riga un bordo trasparente si vedrebbe
        s.setFloatUniform("size", width - 0.5f, height - 0.5f)
        s.setFloatUniform("dens", density)
        s.setFloatUniform("still", look.ordinal.toFloat())
        s.setFloatUniform("merge", merge)
        s.setFloatUniform("seed", seed)
        s.setFloatUniform("open", open)
        s.setFloatUniform("shine", shine)
        s.setFloatUniform("first", first.toFloat())
        s.setFloatUniform("pane", panes)
        return RenderEffect.createRuntimeShaderEffect(s, "content")
    }
}

/** La matrice di colore che più assomiglia a uno stile: per i telefoni senza vetro e per la miniatura oltre 15x. */
object LookMatrix {
    private val known = HashMap<Look, FloatArray>()

    fun of(look: Look): FloatArray = known.getOrPut(look) { fit(look) }

    /** Minimi quadrati sui colori di una griglia: per ogni canale tre pesi e una costante. */
    internal fun fit(look: Look): FloatArray {
        val a = Array(4) { DoubleArray(4) }
        val b = Array(4) { DoubleArray(3) }
        val c = FloatArray(3)
        val v = DoubleArray(4)
        for (r in 0..8) for (g in 0..8) for (bl in 0..8) {
            look.shade(r / 8f, g / 8f, bl / 8f, c)
            v[0] = r / 8.0; v[1] = g / 8.0; v[2] = bl / 8.0; v[3] = 1.0
            // I grigi e i colori spenti sono molto più comuni di quelli accesi
            val w = 1.0 / (0.15 + (max(r, max(g, bl)) - min(r, min(g, bl))) / 8.0)
            for (i in 0..3) {
                for (j in 0..3) a[i][j] += v[i] * v[j] * w
                for (k in 0..2) b[i][k] += v[i] * c[k] * w
            }
        }
        for (i in 0..3) {
            var best = i
            for (j in i + 1..3) if (abs(a[j][i]) > abs(a[best][i])) best = j
            val ra = a[i]; a[i] = a[best]; a[best] = ra
            val rb = b[i]; b[i] = b[best]; b[best] = rb
            for (j in 0..3) {
                if (j == i) continue
                val f = a[j][i] / a[i][i]
                for (k in i..3) a[j][k] -= f * a[i][k]
                for (k in 0..2) b[j][k] -= f * b[i][k]
            }
        }
        val out = FloatArray(20)
        for (k in 0..2) {
            for (i in 0..2) out[k * 5 + i] = (b[i][k] / a[i][i]).toFloat()
            out[k * 5 + 4] = (b[3][k] / a[3][3] * 255.0).toFloat()
        }
        out[18] = 1f
        return out
    }
}
