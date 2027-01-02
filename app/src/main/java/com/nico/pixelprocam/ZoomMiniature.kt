package com.nico.pixelprocam

import android.opengl.GLES20
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * La miniatura che oltre 15x mostra dove si sta puntando, disegnata dalla scheda grafica con le immagini che ha già.
 *
 * Fino alla 6.13 per averla si chiudeva la fotocamera e la si riapriva con due flussi: nel video girato sul Pixel 11 Pro
 * XL il mirino restava fermo quasi mezzo secondo, poi buio, poi sfocato, sia entrando sia uscendo. Ora la fotocamera non
 * si riapre: il contorno è l'ultima immagine ampia vista, che scorre con i movimenti del telefono; al centro c'è, dal vivo,
 * ciò che la fotocamera inquadra adesso. Quando ci si sposta le si chiede per un attimo un campo più largo: vedi [WideGlance].
 *
 * Va usata dal thread OpenGL. Posizioni e ingrandimenti sono quelli di [ZoomCompositor].
 */
class ZoomMiniature {

    companion object {
        /** Zoom inquadrato dal riquadro, quando c'è un'immagine abbastanza ampia. */
        private val WINDOW_LOG = ln(8.0)
        private const val WINDOW_S = 0.09
        // Cinque immagini, ognuna la più larga vista nella sua fascia di zoom: 0,5x; 1x; 2x; da 3x a 5x; 10x. Stando fermi su un
        // numero ci sono quindi sempre quelle più larghe, che fanno da sfondo a chi torna indietro di corsa (vedi [back]). Il
        // riquadro usa le due più strette: l'ultima è nitida, l'altra lascia margine per spostarsi
        private val TOPS = doubleArrayOf(ln(0.97), ln(1.6), ln(2.9), ln(5.6), ln(14.0))
        private val WIDTHS = intArrayOf(1600, 1600, 1600, 1200, 800)
        private const val REFRESH_NS = 400_000_000L
        // Più stretta di così rispetto a quella già in memoria, nella stessa fascia, non la sostituisce
        private const val SAME_WIDTH = 0.02
        // Il riquadro ne mostra due: con quelle più larghe ancora ci si confronta solo se non c'è altro
        private const val COMPARED = 3
        // Per quanto un'immagine larga, vista o ritrovata di recente, può fare da sfondo al mirino che si allarga
        private const val BACK_FRESH_NS = 4_000_000_000L
        // Se la scena è troppo uniforme per ritrovarcisi vale il sensore di movimento, ma non per sempre
        private const val BACK_BLIND_NS = 30_000_000_000L
        // Più piccolo di così, dentro l'immagine larga, ciò che si inquadra non si ritrova (ln: 14 volte)
        private const val CHECK_MOST = 2.65
        // Dopo qualche minuto senza ritrovarci dentro ciò che si inquadra, la scena attorno può essere tutt'altra
        private const val OLD_NS = 180_000_000_000L

        private const val KEEP_FRAGMENT = """
            precision highp float;
            varying vec2 vTex;
            uniform sampler2D uNow;
            void main() {
                gl_FragColor = vec4(texture2D(uNow, vTex).rgb, 1.0);
            }
        """

        /** Le mappe: xy = centro, z = quanto se ne vede. Colori: rgb = correzione, a = 1 se l'immagine c'è. */
        const val MINIATURE_GLSL = """
            uniform sampler2D uNow;
            uniform sampler2D uWide;
            uniform sampler2D uMedium;
            uniform vec3 uNowMap;
            uniform vec3 uWideMap;
            uniform vec3 uMediumMap;
            uniform vec4 uWideGain;
            uniform vec4 uMediumGain;
            uniform vec2 uTap;

            float inside(vec2 p, float feather) {
                vec2 d = min(p, 1.0 - p);
                return clamp(min(d.x, d.y) / feather + 0.5, 0.0, 1.0);
            }

            vec3 around(sampler2D image, vec2 p, vec2 tap) {
                return (texture2D(image, p + tap * vec2(-0.5, -0.5)).rgb + texture2D(image, p + tap * vec2(0.5, -0.5)).rgb +
                    texture2D(image, p + tap * vec2(-0.5, 0.5)).rgb + texture2D(image, p + tap * vec2(0.5, 0.5)).rgb) * 0.25;
            }

            // La luce di ciò che si inquadra, sfocatissima: si vede dove manca ancora un'immagine ampia, al posto del nero
            vec3 glow(vec2 at) {
                vec4 s = vec4(0.0);
                for (int j = 0; j < 4; j++) {
                    for (int i = 0; i < 4; i++) {
                        vec2 q = (vec2(float(i), float(j)) + 0.5) * 0.25;
                        vec2 d = (at - q) * 2.6;
                        s += vec4(texture2D(uNow, q).rgb, 1.0) * exp(-dot(d, d));
                    }
                }
                return s.rgb / s.a;
            }

            vec3 miniature(vec2 at) {
                vec2 c = at - 0.5;
                vec2 w = c * uWideMap.z + uWideMap.xy;
                float seen = uWideGain.a * inside(w, 0.05);
                vec3 color = seen < 1.0 ? glow(at) * 0.6 : vec3(0.0);
                if (seen > 0.0) color = mix(color, around(uWide, w, uTap * uWideMap.z * 0.5) * uWideGain.rgb, seen);
                vec2 m = c * uMediumMap.z + uMediumMap.xy;
                float hasMedium = uMediumGain.a * inside(m, 0.05);
                if (hasMedium > 0.0) color = mix(color, around(uMedium, m, uTap * uMediumMap.z * 0.5) * uMediumGain.rgb, hasMedium);
                vec2 p = c * uNowMap.z + uNowMap.xy;
                float live = inside(p, 0.03);
                if (live > 0.0) {
                    vec3 s = vec3(0.0);
                    for (int j = 0; j < 4; j++) {
                        for (int i = 0; i < 4; i++) {
                            s += texture2D(uNow, p + (vec2(float(i), float(j)) - 1.5) * uTap * uNowMap.z * 0.25).rgb;
                        }
                    }
                    color = mix(color, s / 16.0, live);
                }
                return min(color, 1.0);
            }
        """

        private const val PLAIN_FRAGMENT = "precision highp float;\nvarying vec2 vTex;\n" + MINIATURE_GLSL + """
            void main() {
                gl_FragColor = vec4(miniature(vTex), 1.0);
            }
        """
    }

    /** Programma che disegna la miniatura. Chi vuole aggiungere i propri colori ne crea uno con MINIATURE_GLSL. */
    class Pass(val program: Int) {
        internal val position = GLES20.glGetAttribLocation(program, "aPosition")
        internal val texCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        internal val texMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        internal val now = GLES20.glGetUniformLocation(program, "uNow")
        internal val wide = GLES20.glGetUniformLocation(program, "uWide")
        internal val medium = GLES20.glGetUniformLocation(program, "uMedium")
        internal val nowMap = GLES20.glGetUniformLocation(program, "uNowMap")
        internal val wideMap = GLES20.glGetUniformLocation(program, "uWideMap")
        internal val mediumMap = GLES20.glGetUniformLocation(program, "uMediumMap")
        internal val wideGain = GLES20.glGetUniformLocation(program, "uWideGain")
        internal val mediumGain = GLES20.glGetUniformLocation(program, "uMediumGain")
        internal val tap = GLES20.glGetUniformLocation(program, "uTap")
    }

    /** Immagine tenuta da parte. Posizione, ingrandimento e luminosità come in ZoomCompositor.Slot. */
    private class Kept(val texture: Int, val fbo: Int, val width: Int, val height: Int) {
        var filled = false
        var ts = 0L
        /** Ultima volta che si è visto che combacia ancora con l'immagine dal vivo, e ultima volta che si è provato a vederlo. */
        var goodTs = 0L
        var triedTs = 0L
        /** Ultima volta che la posizione è stata proprio misurata: vedi [believe]. */
        var sureTs = 0L
        /** La sua luminosità è già stata confrontata con quella dal vivo. */
        var lit = false
        /** Quando si è messa da parte quella più stretta, la posizione di questa era appena stata controllata. */
        var tied = false
        var log = 0.0
        var x = 0.0
        var y = 0.0
        val tone = DoubleArray(3)
        /** Da quale lente viene, e con che ricetta dei colori: vedi [SteadyWhite]. */
        var lens: String? = null
        var white: DoubleArray? = null
        val map = FloatArray(3)
        val gain = FloatArray(4)
    }

    private var keepProgram = 0
    private var keepPosition = 0
    private var keepTexCoord = 0
    private var keepMatrix = 0
    private var keepNow = 0
    private var plain: Pass? = null
    /** Quanto avanza dell'immagine ampia oltre il bordo del riquadro, in parti di riquadro; negativo = manca. */
    var margin = -1.0
        private set
    /** Quando è stata ripresa l'immagine ampia più recente tra quelle che si vedono. */
    var wideTs = 0L
        private set
    /** Di quanti riquadri ci si è spostati da allora. */
    var away = 0.0
        private set
    private var windowShown = WINDOW_LOG
    private var drawnNs = 0L
    private val kept = arrayOfNulls<Kept>(TOPS.size)
    /** Quelle che si vedono nel riquadro, dalla più larga alla più stretta: valgono le prime, quante dice chi disegna. */
    private val around = arrayOfNulls<Kept>(TOPS.size)
    private val nowMap = FloatArray(3)

    /**
     * Zoom scritto sui pulsanti (ln) quando la fotocamera dichiara 1x: diverso da zero solo se si apre da solo un
     * teleobiettivo, il cui 1x è già un 3x o un 5x.
     */
    @Volatile var unitLog = 0.0
    /** Zoom (ln, come sui pulsanti) inquadrato dal riquadro in questo momento. */
    @Volatile var windowLog = WINDOW_LOG
        private set
    /** Questa scheda grafica sa l'OpenGL ES 3. */
    var modern = false
    /** C'è almeno un'immagine ampia da mettere attorno. */
    @Volatile var hasWide = false
        private set

    fun setUp() {
        if (keepProgram != 0) return
        keepProgram = ZoomCompositor.buildProgram(ZoomCompositor.VERTEX, KEEP_FRAGMENT)
        keepPosition = GLES20.glGetAttribLocation(keepProgram, "aPosition")
        keepTexCoord = GLES20.glGetAttribLocation(keepProgram, "aTexCoord")
        keepMatrix = GLES20.glGetUniformLocation(keepProgram, "uTexMatrix")
        keepNow = GLES20.glGetUniformLocation(keepProgram, "uNow")
        plain = Pass(ZoomCompositor.buildProgram(ZoomCompositor.VERTEX, PLAIN_FRAGMENT))
    }

    /** Nuova sessione: le immagini di prima non hanno più una posizione nota. */
    fun forget() {
        for (k in kept) k?.filled = false
        hasWide = false
    }

    /** La scala vera riparte da quella dichiarata: vedi ZoomSyncModel.settle. */
    fun rebase(shift: Double) {
        for (k in kept) if (k != null) k.log -= shift
    }

    /**
     * Un fotogramma appena arrivato, grande [w] x [h]: se è abbastanza ampio si mette da parte. [zoom] = dichiarato,
     * [log] = vero (ln); [moving] = zoom in corso, ogni fotogramma può essere l'ultimo di quell'ampiezza.
     */
    fun offer(
        texture: Int, w: Int, h: Int, ts: Long, zoom: Double, log: Double, x: Double, y: Double, tone: DoubleArray, moving: Boolean,
        lens: String? = null, white: DoubleArray? = null, shown: Int = 0, young: Boolean = false, picture: (Int, Int) -> IntArray
    ) {
        val i = TOPS.indexOfFirst { zoom + unitLog <= it }
        if (i < 0) return
        val kw = min(WIDTHS[i], w)
        val kh = (kw.toFloat() * h / w).roundToInt().coerceAtLeast(1)
        var k = kept[i]
        if (k == null || k.width != kw || k.height != kh) {
            drop(i)
            k = picture(kw, kh).let { Kept(it[0], it[1], kw, kh) }
            kept[i] = k
        }
        if (k.filled) {
            // È sullo schermo, e tra un attimo la si congela per passare al fotogramma dal vivo: riscritta adesso si vedrebbe un lampo
            if (k.texture == shown) return
            // La lente appena accesa sta ancora cercando la luce: se ce n'è già una larga uguale, e buona, si tiene quella
            if (young && ts - k.goodTs in 0L..BACK_FRESH_NS && abs(log - k.log) < 0.06) return
            if (!moving && ts - k.ts in 0L..REFRESH_NS) return
            // Chi si avvicina non perde la più larga, finché si sa dove sta
            if (log > k.log + SAME_WIDTH && ts - k.goodTs in 0L..BACK_FRESH_NS) return
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, k.fbo)
        ZoomCompositor.startOver(modern)
        GLES20.glViewport(0, 0, k.width, k.height)
        GLES20.glUseProgram(keepProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(keepNow, 0)
        GLES20.glUniformMatrix4fv(keepMatrix, 1, false, ZoomCompositor.IDENTITY, 0)
        ZoomCompositor.quad(keepPosition, keepTexCoord)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        k.filled = true
        hasWide = true
        k.ts = ts
        k.goodTs = ts
        k.triedTs = ts
        k.sureTs = ts
        k.lit = false
        k.log = log
        k.x = x
        k.y = y
        tone.copyInto(k.tone)
        k.lens = lens
        k.white = white
        for (n in 0 until i) kept[n]?.let { it.tied = ts - it.goodTs < BACK_FRESH_NS }
        // Le immagini più strette e più vecchie di questa sono superate
        for (n in i + 1 until kept.size) kept[n]?.filled = false
    }

    /** Quante immagini ampie ci sono con cui confrontarsi: l'ultra-grandangolare, troppo piccola, solo se è l'unica. */
    val count: Int get() = (1 until kept.size).count { kept[it]?.filled == true }.let {
        if (it == 0 && kept[0]?.filled == true) 1 else min(it, COMPARED)
    }

    /**
     * Immagine ampia da confrontare con quella dal vivo per ritrovare la posizione: posto in memoria, texture,
     * ingrandimento, x, y. [turn] = 0 per la più stretta, poi via via le più ampie.
     */
    fun reference(turn: Int): DoubleArray? {
        var left = turn
        for (i in kept.indices.reversed()) {
            val k = kept[i] ?: continue
            if (k.filled && left-- == 0) return doubleArrayOf(i.toDouble(), k.texture.toDouble(), k.log, k.x, k.y)
        }
        return null
    }

    /** Lo sfondo scelto per il mirino: dove va disegnato, e con che colori. */
    class Back {
        var texture = 0
        /** xy = centro, z = quanto se ne vede. */
        val map = FloatArray(3)
        val gain = floatArrayOf(1f, 1f, 1f)
        var lens: String? = null
        var white: DoubleArray? = null
    }

    private fun usable(k: Kept?, ts: Long, slackNs: Long): Boolean = k != null && k.filled && ts - k.goodTs < BACK_FRESH_NS + slackNs

    /**
     * Posto in memoria dell'immagine larga di cui conviene ricontrollare la posizione, per chi sta riprendendo con lo zoom [log]
     * (ln), se non lo si fa da almeno [restNs]: prima la più stretta, dove ci si ritrova meglio, e che di solito garantisce anche per
     * le altre; se lì non ci si ritrova, la volta dopo tocca a quella più larga. -1 = vanno tutte bene, o non si possono confrontare.
     */
    fun stale(ts: Long, log: Double, restNs: Long): Int {
        for (i in kept.indices.reversed()) {
            val k = kept[i] ?: continue
            if (!k.filled || log - k.log !in 0.15..CHECK_MOST || ts - max(k.goodTs, k.triedTs) < restNs) continue
            k.triedTs = ts
            return i
        }
        return -1
    }

    /**
     * In quale delle immagini tenute da parte si può cercare il posto di un fotogramma appena arrivato, grande [log]: la più vicina di
     * ingrandimento, purché non sia più stretta di lui. -1 se non ce n'è.
     */
    fun entry(ts: Long, log: Double, slackNs: Long): Int {
        var best = -1
        for (i in kept.indices) {
            val k = kept[i] ?: continue
            if (!usable(k, ts, slackNs) || log - k.log !in -0.12..1.0) continue
            if (best < 0 || abs(k.log - log) < abs(kept[best]!!.log - log)) best = i
        }
        return best
    }

    /** La luminosità (ln) dell'immagine nel posto [index]: null se non c'è più. */
    fun toneAt(index: Int): DoubleArray? = kept.getOrNull(index)?.takeIf { it.filled }?.tone?.copyOf()

    /** Come [reference], per l'immagine nel posto [index]. */
    fun referenceAt(index: Int): DoubleArray? = kept.getOrNull(index)?.takeIf { it.filled }?.let {
        doubleArrayOf(index.toDouble(), it.texture.toDouble(), it.log, it.x, it.y)
    }

    /** Lo zoom più largo (ln) che [k] riempie da sola con il centro spostato di tanto; infinito se non lo copre proprio. */
    private fun fills(k: Kept, dx: Double, dy: Double): Double {
        val left = exp(-k.log) - 2.0 * max(abs(dx), abs(dy))
        return if (left < 1e-4) Double.POSITIVE_INFINITY else -ln(left)
    }

    /**
     * Fin dove si può allargare il mirino mettendo una di queste immagini attorno a quella dal vivo, mentre la fotocamera arriva:
     * zoom vero (ln), infinito se non ce n'è una adatta. [ts] = ora del fotogramma mostrato, che si trova in [x], [y];
     * [centerX], [centerY] = punto al centro del mirino. [slackNs] = quanto più vecchia può essere, se la si sta già usando.
     */
    fun backReach(ts: Long, x: Double, y: Double, centerX: Double, centerY: Double, slackNs: Long): Double {
        var best = Double.POSITIVE_INFINITY
        for (k in kept) if (k != null && usable(k, ts, slackNs)) best = min(best, fills(k, centerX + k.x - x, centerY + k.y - y))
        return best
    }

    /** Lo sfondo per lo zoom [shown] (ln): la più nitida che copre tutto lo schermo, o la più larga. False se non ce n'è. */
    fun back(
        ts: Long, shown: Double, x: Double, y: Double, centerX: Double, centerY: Double, tone: DoubleArray, slackNs: Long, out: Back
    ): Boolean {
        var best: Kept? = null
        for (k in kept) {
            if (k == null || !usable(k, ts, slackNs)) continue
            if (best == null || fills(k, centerX + k.x - x, centerY + k.y - y) <= shown + 0.001) best = k
        }
        val k = best ?: return false
        val z = exp(k.log)
        out.texture = k.texture
        out.map[0] = (0.5 + (centerX + k.x - x) * z).toFloat()
        out.map[1] = (0.5 + (centerY + k.y - y) * z).toFloat()
        out.map[2] = exp(k.log - shown).toFloat()
        out.lens = k.lens
        out.white = k.white
        gainsOf(k, tone, out.gain)
        return true
    }

    /**
     * L'immagine nel posto [index] risulta spostata di tanto, e ingrandita [scale] in più (ln), rispetto al previsto. Le più
     * ampie si spostano con lei: la loro posizione era stata misurata partendo da lì. Le più strette no: tra le due può
     * esserci stato un cambio di lente.
     */
    fun nudge(index: Int, dx: Double, dy: Double, scale: Double = 0.0) {
        for (i in 0..min(index, kept.size - 1)) kept[i]?.let {
            it.x += dx
            it.y += dy
            it.log += scale
        }
    }

    /** True se un fotogramma con questo zoom (ln, dichiarato) si mette da parte. */
    fun wants(zoom: Double): Boolean = zoom + unitLog <= TOPS.last()

    /** Di quanto schiarire e tingere l'immagine [k] perché somigli a quella dal vivo, chiara [tone]. */
    private fun gainsOf(k: Kept, tone: DoubleArray, out: FloatArray) {
        for (c in 0..2) gap[c] = tone[c] - k.tone[c]
        ZoomCompositor.balance(gap, 1.1)
        for (c in 0..2) out[c] = exp(gap[c]).toFloat()
    }

    private val gap = DoubleArray(3)

    /**
     * L'immagine nel posto [index] combacia ancora con quella dal vivo, ripresa all'ora [ts]; [tone] = la sua luminosità
     * (ln) misurata adesso.
     */
    fun confirm(index: Int, ts: Long, tone: DoubleArray) {
        relight(index, tone)
        for (i in 0..index) kept[i]?.let {
            if (i != index && !it.tied) return@let
            it.goodTs = max(it.goodTs, ts)
            it.sureTs = it.goodTs
        }
    }

    /** Ciò che si inquadra è troppo uniforme per ritrovarlo in quella immagine: per un po' ci si fida del sensore di movimento. */
    fun believe(index: Int = kept.size - 1, ts: Long) {
        for (i in 0..index) kept[i]?.let {
            if ((i == index || it.tied) && ts - it.sureTs < BACK_BLIND_NS && ts - it.goodTs < BACK_FRESH_NS * 2) it.goodTs = max(it.goodTs, ts)
        }
    }

    /** Come [confirm], ma solo per la luminosità: la scena è troppo uniforme per dire se combacia ancora. */
    fun relight(index: Int, tone: DoubleArray) {
        val k = kept[index] ?: return
        // La prima volta tutta insieme, poi un po' per volta: una misura sola può essere imprecisa. Ma se è cambiato parecchio è stata
        // l'esposizione automatica: arrivandoci piano, chi intanto si allargava vedeva una cornice più chiara attorno all'immagine
        val gap = (0..2).maxOf { c -> abs(tone[c] - k.tone[c]) }
        val part = if (k.lit) 0.35 + 0.65 * ((gap - 0.05) / 0.10).coerceIn(0.0, 1.0) else 1.0
        k.lit = true
        val d = DoubleArray(3) { c -> (tone[c] - k.tone[c]) * part }
        for (i in 0..index) kept[i]?.let { for (c in 0..2) it.tone[c] += d[c] }
    }

    /**
     * Disegna nella superficie attiva, grande [w] x [h]. [matrix] porta dallo schermo al fotogramma; [now] = fotogramma
     * mostrato, ripreso all'ora [ts], con ingrandimento [log] ([shift] in più del dichiarato) e posizione [x], [y];
     * [centerX], [centerY] = punto al centro del mirino.
     */
    fun draw(
        custom: Pass?, matrix: FloatArray, w: Int, h: Int, now: Int, ts: Long, log: Double, shift: Double, x: Double, y: Double,
        tone: DoubleArray, centerX: Double, centerY: Double
    ) {
        val pass = custom ?: plain ?: return
        var near = 0
        val usual = WINDOW_LOG - unitLog
        for (k in kept) {
            if (k == null || !k.filled) continue
            // Dove si trovava, in quell'immagine, il punto che adesso è al centro
            val z = exp(k.log)
            k.map[0] = (0.5 + (centerX + k.x - x) * z).toFloat()
            k.map[1] = (0.5 + (centerY + k.y - y) * z).toFloat()
            if (ts - k.goodTs > OLD_NS) k.filled = false
            // Più lontana di così non si vedrebbe
            if (!k.filled || max(abs(k.map[0] - 0.5f), abs(k.map[1] - 0.5f)) > 0.5 + exp(k.log - usual) * 0.5) continue
            around[near++] = k
        }
        // Dalla più larga alla più stretta. Contano le due più strette: sono le più nitide, e di solito le più recenti
        val medium = if (near > 1) around[near - 1] else null
        var wide = if (near > 1) around[near - 2] else around[0].takeIf { near == 1 }
        hasWide = kept.any { it?.filled == true }
        // Senza niente da mettere attorno il riquadro si riempie con ciò che si inquadra: meglio che un bordo nero
        val goal = max(usual + shift, min(wide?.log ?: usual, log - 0.2)).coerceAtMost(log + 0.035)
        val nowNs = System.nanoTime()
        val dt = (nowNs - drawnNs) / 1e9
        drawnNs = nowNs
        // Il riquadro non cambia misura di scatto quando arriva un'immagine più larga o più stretta
        windowShown = if (dt > 0.4) goal else windowShown + (goal - windowShown) * (1.0 - exp(-dt / WINDOW_S))
        val window = min(windowShown, log + 0.035)
        windowLog = window - shift + unitLog
        val zoom = exp(log)
        nowMap[0] = (0.5 + centerX * zoom).toFloat()
        nowMap[1] = (0.5 + centerY * zoom).toFloat()
        nowMap[2] = exp(log - window).toFloat()
        for (k in arrayOf(wide, medium)) if (k != null) {
            k.map[2] = exp(k.log - window).toFloat()
            // L'esposizione intanto è cambiata: il contorno segue quella di adesso, come farebbe un'immagine dal vivo
            gainsOf(k, tone, k.gain)
            k.gain[3] = 1f
        }
        margin = spare(nowMap)
        wideTs = if (margin >= -0.02) ts else 0L
        away = 0.0
        for (k in arrayOf(wide, medium)) if (k != null) {
            margin = max(margin, spare(k.map))
            if (k.ts <= wideTs) continue
            wideTs = k.ts
            away = max(abs(k.map[0] - 0.5f), abs(k.map[1] - 0.5f)) / max(1e-4f, k.map[2]).toDouble()
        }
        // Spostandosi, la seconda può non arrivare fino al bordo: al suo posto si disegna la prima che riempie tutto il riquadro,
        // anche se meno nitida, e non una fascia grigia. I conti qui sopra restano sulle due strette: lo sguardo largo si chiede lo stesso
        if (wide != null && spare(wide.map) < 0.0) {
            for (n in near - 3 downTo 0) {
                val k = around[n] ?: continue
                k.map[2] = exp(k.log - window).toFloat()
                gainsOf(k, tone, k.gain)
                k.gain[3] = 1f
                wide = k
                if (spare(k.map) >= 0.0) break
            }
        }
        if (custom == null) GLES20.glUseProgram(pass.program)
        bind(0, now, pass.now)
        bind(1, wide?.texture ?: now, pass.wide)
        bind(2, medium?.texture ?: now, pass.medium)
        GLES20.glUniformMatrix4fv(pass.texMatrix, 1, false, matrix, 0)
        GLES20.glUniform3fv(pass.nowMap, 1, nowMap, 0)
        GLES20.glUniform3fv(pass.wideMap, 1, wide?.map ?: nowMap, 0)
        GLES20.glUniform3fv(pass.mediumMap, 1, medium?.map ?: nowMap, 0)
        GLES20.glUniform4fv(pass.wideGain, 1, wide?.gain ?: NOTHING, 0)
        GLES20.glUniform4fv(pass.mediumGain, 1, medium?.gain ?: NOTHING, 0)
        // Quanto è grande un punto del riquadro nel fotogramma intero (che è girato: il lato lungo è orizzontale)
        GLES20.glUniform2f(pass.tap, 1f / max(w, h), 1f / min(w, h))
        ZoomCompositor.quad(pass.position, pass.texCoord)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    /** Quanto l'immagine sporge oltre il riquadro, dal lato dove sporge meno. */
    private fun spare(map: FloatArray): Double {
        val half = map[2] / 2f
        val side = min(min(map[0] - half, 1f - map[0] - half), min(map[1] - half, 1f - map[1] - half))
        return (side / max(1e-4f, map[2])).toDouble()
    }

    private val NOTHING = FloatArray(4)

    private fun bind(unit: Int, texture: Int, location: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(location, unit)
    }

    private fun drop(i: Int) {
        val k = kept[i] ?: return
        GLES20.glDeleteFramebuffers(1, intArrayOf(k.fbo), 0)
        GLES20.glDeleteTextures(1, intArrayOf(k.texture), 0)
        kept[i] = null
        hasWide = kept.any { it?.filled == true }
    }

    fun release(programs: Boolean = true) {
        for (i in kept.indices) drop(i)
        if (!programs) return
        if (keepProgram != 0) GLES20.glDeleteProgram(keepProgram)
        plain?.let { GLES20.glDeleteProgram(it.program) }
        keepProgram = 0
        plain = null
    }
}

/**
 * Come si è girato il telefono, dal sensore di rotazione (Kotlin puro): serve quando le immagini non bastano per capirlo,
 * perché troppo mosse, buie o uniformi. Si può scrivere da un thread e leggere da un altro.
 */
class MotionTrack {

    private companion object {
        // Cinque secondi a duecento letture al secondo: durante uno scatto lungo il mirino può restare fermo anche tre
        private const val SIZE = 1024
        private const val STALE_NS = 160_000_000L
        private const val SPEED_NS = 45_000_000L
    }

    private val times = LongArray(SIZE)
    private val turns = Array(SIZE) { FloatArray(9) }
    private var count = 0
    private var heardNs = 0L

    /** Quanto l'orologio del sensore è avanti rispetto a quello della fotocamera, se non è lo stesso. */
    private var clockAheadNs = 0L
    /** La fotocamera guarda dalla parte dello schermo. */
    private var front = false

    /** Da rotazione del telefono (tangenti verso destra e verso l'alto) a spostamento nel fotogramma, in campi a 1x. */
    private val field = FloatArray(4)

    /**
     * [longSide], [shortSide] = quanto è largo il campo a 1x, in tangenti; [sensorDegrees] = come è girato il sensore
     * rispetto al telefono; [faces] = è la fotocamera frontale; [aheadNs] = differenza tra i due orologi. Tutto a zero =
     * il movimento non si usa.
     */
    @Synchronized
    fun setField(longSide: Float, shortSide: Float, sensorDegrees: Int, faces: Boolean = false, aheadNs: Long = 0L) {
        field.fill(0f)
        front = faces
        // Meno di un decimo di secondo di differenza è solo il tempo passato tra una lettura e l'altra dei due orologi
        if (abs(aheadNs - clockAheadNs) > 100_000_000L) {
            clockAheadNs = aheadNs
            count = 0
        }
        if (longSide <= 0f || shortSide <= 0f) return
        when (((sensorDegrees % 360) + 360) % 360) {
            0 -> {
                field[0] = -1f / longSide
                field[3] = 1f / shortSide
            }
            90 -> {
                field[1] = 1f / longSide
                field[2] = 1f / shortSide
            }
            180 -> {
                field[0] = 1f / longSide
                field[3] = -1f / shortSide
            }
            270 -> {
                field[1] = -1f / longSide
                field[2] = -1f / shortSide
            }
        }
    }

    /** [turn] = matrice 3x3 per righe che porta dagli assi del telefono a quelli del mondo; [nowNs] = quando è arrivata. */
    @Synchronized
    fun add(sensorNs: Long, turn: FloatArray, nowNs: Long = System.nanoTime()) {
        val timeNs = sensorNs - clockAheadNs
        if (count > 0 && timeNs <= times[(count - 1) % SIZE]) return
        val i = count % SIZE
        times[i] = timeNs
        turn.copyInto(turns[i], 0, 0, 9)
        heardNs = nowNs
        count++
    }

    private fun at(timeNs: Long): FloatArray? {
        val oldest = max(0, count - SIZE)
        // Quasi sempre si chiede un istante di poco fa: si cerca dalla fine
        var a = count - 1
        while (a > oldest && times[a % SIZE] > timeNs) a--
        if (a < 0 || (abs(times[a % SIZE] - timeNs) > STALE_NS && (a + 1 >= count || times[(a + 1) % SIZE] - timeNs > STALE_NS))) return null
        // Tra due letture si procede a velocità costante
        if (a + 1 >= count) return turns[a % SIZE]
        val span = (times[(a + 1) % SIZE] - times[a % SIZE]).toFloat()
        val f = ((timeNs - times[a % SIZE]) / max(1f, span)).coerceIn(0f, 1f)
        val p = turns[a % SIZE]
        val q = turns[(a + 1) % SIZE]
        return FloatArray(9) { p[it] + (q[it] - p[it]) * f }
    }

    private val step = DoubleArray(2)

    /** Quanto corre la scena nel fotogramma adesso, in campi a 1x al secondo. NaN = il sensore non c'è o tace. */
    @Synchronized
    fun speed(nowNs: Long): Double {
        if (count < 2 || nowNs - heardNs > STALE_NS) return Double.NaN
        val last = times[(count - 1) % SIZE]
        var k = count - 1
        while (k > max(0, count - SIZE) && last - times[k % SIZE] < SPEED_NS) k--
        val span = last - times[k % SIZE]
        if (span < 4_000_000L || span > STALE_NS * 2 || !moved(times[k % SIZE], last, step)) return Double.NaN
        return kotlin.math.hypot(step[0], step[1]) / (span / 1e9)
    }

    /** Di quanto ci si è spostati negli ultimi [spanNs], in campi a 1x: andata e ritorno si annullano. Zero se non si sa. */
    @Synchronized
    fun travel(nowNs: Long, spanNs: Long): Double {
        if (count < 2 || nowNs - heardNs > STALE_NS) return 0.0
        val last = times[(count - 1) % SIZE]
        return if (moved(last - spanNs, last, step)) kotlin.math.hypot(step[0], step[1]) else 0.0
    }

    /** Di quanto si è spostata la scena nel fotogramma tra due istanti, in campi a 1x. Zero se non si sa. */
    @Synchronized
    fun moved(fromNs: Long, toNs: Long, out: DoubleArray): Boolean {
        out[0] = 0.0
        out[1] = 0.0
        if (count == 0 || (field[0] == 0f && field[1] == 0f)) return false
        val p = at(fromNs) ?: return false
        val q = at(toNs) ?: return false
        // Direzione in cui si guarda adesso (-z, o z con la frontale), vista dal telefono di prima
        val look = if (front) 1f else -1f
        var x = 0f
        var y = 0f
        var z = 0f
        for (r in 0..2) {
            val w = look * q[r * 3 + 2]
            x += p[r * 3] * w
            y += p[r * 3 + 1] * w
            z += p[r * 3 + 2] * w
        }
        if (z * look < 0.3f) return false
        // Verso destra e verso l'alto per chi guarda da quella fotocamera
        val u = -look * x / abs(z)
        val v = y / abs(z)
        out[0] = (field[0] * u + field[1] * v).toDouble()
        out[1] = (field[2] * u + field[3] * v).toDouble()
        return true
    }
}
