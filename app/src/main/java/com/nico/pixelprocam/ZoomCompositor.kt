package com.nico.pixelprocam

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Tiene in memoria video gli ultimi fotogrammi e compone l'immagine da mostrare: il fotogramma scelto da
 * [ZoomSyncModel], ingrandito quanto serve, più la vecchia lente che si dissolve durante un cambio ([LensBridge]).
 *
 * Durante uno zoom ogni fotogramma si confronta con quello prima ([LensAligner]) e si scopre dove va messo davvero:
 * quanto è ingrandito, di quanto è spostato, se è di un'altra lente. Non ci si fida di ciò che il telefono dichiara: il
 * Pixel 11 Pro XL non segnala il cambio di lente e a 1x inquadra l'8% in più del dovuto (video girato sul telefono).
 *
 * Va usato da un solo thread, quello con il contesto OpenGL attivo. Non sa nulla di CameraX né di superfici: chi lo usa
 * gli passa i fotogrammi con [store] e gli chiede di disegnare con [draw].
 */
class ZoomCompositor(
    private val model: ZoomSyncModel,
    private val worker: Executor?,
    private val onAligned: (Runnable) -> Unit,
    private val onCrossing: (String) -> Unit = {}
) {

    companion object {
        private const val RING = 6
        /** Con un filmato da scrivere: i suoi fotogrammi aspettano il loro turno, e il mirino ha bisogno degli altri. */
        private const val RING_FILM = 10
        private const val FILM_QUEUE = 4
        /** Lato massimo dei fotogrammi in memoria video: di più, sullo schermo di un telefono, non si vedrebbe. */
        private const val MAX_SIDE = 1600
        private const val THUMB_W = 144
        // Un confronto che tarda non deve fermare il mirino: più di così non si aspetta
        private const val COMPARE_TIMEOUT_NS = 45_000_000L
        // Passando a un'altra lente invece vale la pena: sbagliare dove metterla si vede di più di un'immagine un attimo più vecchia
        private const val CROSSING_TIMEOUT_NS = 90_000_000L
        /** Quando si sa già dove va la lente nuova basta poco: nel frattempo si resta su quella di prima. */
        private const val LEAP_TIMEOUT_NS = 40_000_000L
        /** Per tanto tempo una lente appena accesa può riprendere troppo chiaro o troppo scuro. */
        private const val YOUNG_LENS_NS = 450_000_000L
        /** Una lente appena accesa che ingrandisce così tanto di più o di meno (ln) del dichiarato non è pronta; dopo questo tempo lo è. */
        private const val ODD_SCALE = 0.06
        /** La prima volta che la si vede, di quanto sbaglia il dichiarato non si sa ancora. */
        private const val VERY_ODD_SCALE = 0.13
        private const val ODD_NS = 120_000_000L
        /** Fino a quanto zoom di differenza (ln) due viste si possono ancora confrontare, e per quanto tempo al massimo si guarda chi entra. */
        private const val ENTER_REACH = 1.0
        private const val ENTER_PATIENCE_NS = 62_000_000L
        // Quelli per la miniatura non fermano nessuno: su un telefono lento possono metterci di più
        private const val ASIDE_TIMEOUT_NS = 160_000_000L
        // Telefono in movimento, in schermi al secondo: da qui in su la mano copre ogni cambio di lente, e raccordarlo farebbe
        // solo restare indietro l'immagine. Per tornare alla calma bisogna rallentare di più, e per un po'
        private const val RUSH_ON = 1.0
        // Nei video la stabilizzazione assorbe buona parte di ciò che sente il sensore
        private const val RUSH_FILM = 1.8
        private const val RUSH_OFF = 0.6
        // Durante uno zoom due immagini vicine si confrontano bene anche se tra l'una e l'altra ci si è spostati di un decimo di schermo
        private const val RUSH_TRIP = 2.5
        private const val RUSH_CALM_NS = 140_000_000L
        // Una dissolvenza già cominciata si porta a termine: ricominciandola a ogni fotogramma l'immagine vecchia non se ne va mai
        private const val FADE_BUSY = 0.10f
        /** Nel filmato, a lente appena cambiata: quanto può mancare ai bordi, che intanto copre l'immagine di prima (ln). */
        private const val FILM_COVER = 0.15
        private const val FILM_REACH = 0.50
        // Finito uno sguardo largo, per quanto possono ancora arrivare immagini di quello zoom
        private const val GLANCE_TAIL_NS = 700_000_000L
        // Dopo l'ultimo cambio di zoom si continua a guardare per un po': la lente nuova può arrivare in ritardo
        private const val WATCH_NS = 700_000_000L
        // Dopo quanto la lente nuova ha assestato esposizione e colori, e si può dire quanto è diversa dall'altra
        private const val TINT_NS = 560_000_000L
        private const val TINT_LATEST_NS = 690_000_000L
        private const val CROSSING_NS = 600_000_000L
        private const val HELD_NS = 90_000_000L
        private const val SHARP_SPAN = 0.85f
        private const val SOFT_SPAN = 0.72
        // Oltre queste differenze tra due fotogrammi di fila la vista è cambiata: lente o modo di ripresa diverso
        private const val SCALE_JUMP = 0.025
        private const val SCALE_JUMP_CROSSING = 0.012
        private const val MOVE_JUMP = 0.08
        private const val MOVE_JUMP_CROSSING = 0.012
        private const val TONE_JUMP = 0.05
        private const val ROUGH_TONE = 0.35
        private const val SCALE_NOISE = 0.0015
        private const val SURE_SCALE = 0.012f
        private const val MAX_SHIFT_STEP = 0.18
        // Ogni quanto, con la miniatura sullo schermo, si ricontrolla dove si è rispetto all'immagine ampia
        private const val ANCHOR_NS = 450_000_000L
        // Rileggere due miniature dalla scheda grafica dovrebbe costare pochi millesimi; se su un telefono costa di più i
        // confronti si diradano: meglio qualche fotogramma in meno che un mirino che si ferma ad aspettarli
        private const val SLOW_READ_NS = 8_000_000.0
        private const val SLOW_READ_REST = 5
        private const val USUAL_READ_NS = 2_500_000.0
        private const val READ_STEP_NS = 700_000.0
        // Tenendo ferma l'immagine: da quanti schermi al secondo in su, a 30x, ci si rinuncia
        private const val HOLD_RUSH = 2.5
        // Quanta scena si confronta, in schermi: più è larga più ci sono dettagli, più è stretta più la misura è fine
        private const val HOLD_WINDOW = 2.0
        private const val HOLD_WHOLE = 0.92
        // Lo sfondo che copre ciò che la fotocamera non riprende ancora: da quanto scoperto comincia, quanto sfuma il bordo del
        // fotogramma dal vivo, e da che misura in giù quello si dissolve, perché non resti un francobollo nitido in mezzo
        private const val BACK_GAP = 0.003
        private const val BACK_FEATHER = 0.34f
        /** Di quanto (ln) lo schermo è più largo dell'immagine dal vivo quando comincia a sciogliersi, e quando non c'è più. */
        private const val BACK_MELTS_FROM = 0.03
        private const val BACK_MELTED = 0.44
        /** Lo stesso per la vecchia immagine che si dissolve sopra la nuova. */
        private const val OLD_MELTS_FROM = 0.04
        private const val OLD_MELTED = 0.36
        private const val BACK_LONGER_NS = 1_200_000_000L
        // Col dito che va e viene la fotocamera può metterci di più: un'immagine larga di qualche secondo fa è meglio di una ferma
        private const val BACK_SWING_NS = 5_000_000_000L
        private const val BACK_CHECK_NS = 650_000_000L
        // L'immagine larga dal vivo e lo sfondo non combaciano mai proprio alla perfezione: sovrapposti più a lungo si vedono doppi
        private const val BACK_FADE_S = 0.10
        /** Di quanto (ln) lo schermo è più largo dell'immagine dal vivo quando comincia a prendere la luce dello sfondo, e quando l'ha presa. */
        private const val BENDS_FROM = 0.05
        private const val BENT = 0.60
        private const val BEND_S = 0.06
        // Il fotogramma di riferimento: fin dove ci si può spostare, e per quanto tempo vale
        private const val ANCHOR_REACH = 0.30
        /** In quanto tempo si scioglie la correzione di una previsione (s). */
        private const val SLACK_S = 0.085
        /** Una differenza di scala più piccola, con la stessa lente, è solo imprecisione della misura. */
        private const val TRACK_NOISE = 0.004
        private const val SURE_KEPT_NS = 200_000_000L
        private const val ANCHOR_OLD_NS = 2_500_000_000L

        const val VERTEX = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPosition;
                vTex = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val COPY_FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 vTex;
            uniform samplerExternalOES uCamera;
            void main() {
                gl_FragColor = vec4(texture2D(uCamera, vTex).rgb, 1.0);
            }
        """

        private const val THUMB_FRAGMENT = """
            precision highp float;
            varying vec2 vTex;
            uniform sampler2D uNow;
            uniform float uSpan;
            uniform vec2 uCenter;
            uniform vec2 uTap;
            void main() {
                vec2 p = (vTex - 0.5) * uSpan + uCenter;
                vec3 s = vec3(0.0);
                for (int j = 0; j < 4; j++) {
                    for (int i = 0; i < 4; i++) {
                        s += texture2D(uNow, p + (vec2(float(i), float(j)) - 1.5) * uTap).rgb;
                    }
                }
                vec2 d = min(p, 1.0 - p);
                gl_FragColor = vec4(s / 16.0, step(0.0, min(d.x, d.y)));
            }
        """

        /**
         * Più o meno luce senza toccare il bianco: una finestra bruciata resta bianca. Moltiplicando e basta, tornando dal
         * teleobiettivo al grandangolo diventava grigia per un secondo. [gainFor] dice quale valore usare.
         */
        const val LIT_GLSL = """
            vec3 lit(vec3 c, vec3 g) {
                return c * g / (1.0 + (g - 1.0) * c);
            }
        """

        /** Di quanto si aggiunge o si toglie luce, al massimo, e quanto possono differire i tre colori tra loro (ln): due lenti vere si scostano di pochi centesimi. */
        private const val MOST_LIGHT = 0.6
        private const val MOST_TINT = 0.04

        /**
         * Da una differenza [d] tra due immagini (ln, per rosso, verde e blu) la luce, uguale per i tre colori, e la tinta, sempre poca.
         * Con una fiamma o un'insegna nella zona in comune i conti fatti colore per colore tingevano tutto il resto: i muri diventavano
         * azzurri, o marroni, a ogni cambio di lente (visto da Nico, 1/1/2027).
         */
        internal fun balance(d: DoubleArray, most: Double = MOST_LIGHT) {
            val light = (d[0] + d[1] + d[2]) / 3.0
            for (c in 0..2) d[c] = light.coerceIn(-most, most) + (d[c] - light).coerceIn(-MOST_TINT, MOST_TINT)
        }

        /**
         * Il valore per lit() con cui un'immagine che in media sta a [level] (0-1) diventa [ratio] volte più chiara. [level] è lo stesso per
         * i tre colori: con tre valori diversi un grigio non resterebbe grigio.
         */
        internal fun gainFor(ratio: Double, level: Double): Float {
            val m = level.coerceIn(0.01, 0.80)
            val r = min(ratio, 0.96 / m)
            return (r * (1.0 - m) / (1.0 - r * m)).coerceIn(0.2, 5.0).toFloat()
        }

        /**
         * vTex = punto del fotogramma che finirebbe in questo pixel senza zoom né correzioni.
         * uNowMap, uOldMap, uBackMap: xy = centro, z = quanto se ne vede. uBackGain.a = quanto conta il fotogramma dal vivo
         * dove c'è, sopra lo sfondo; negativo = niente sfondo.
         */
        const val COMPOSITE_GLSL = LIT_GLSL + """
            uniform mat3 uNowWhite;
            uniform mat3 uBackWhite;
            uniform vec2 uWhiteOn;
            uniform sampler2D uNow;
            uniform sampler2D uOld;
            uniform sampler2D uBack;
            uniform vec3 uNowMap;
            uniform vec3 uOldMap;
            uniform vec4 uBackMap;
            uniform vec4 uBackGain;
            uniform vec3 uNowGain;
            uniform vec3 uOldGain;
            uniform vec3 uBlend;
            uniform vec2 uNowSize;

            vec3 sharpNow(vec2 uv) {
                vec2 pos = uv * uNowSize;
                vec2 c = floor(pos - 0.5) + 0.5;
                vec2 f = pos - c;
                vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
                vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
                vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
                vec2 w3 = f * f * (-0.5 + 0.5 * f);
                vec2 w12 = w1 + w2;
                vec2 a = (c - 1.0) / uNowSize;
                vec2 b = (c + w2 / w12) / uNowSize;
                vec2 d = (c + 2.0) / uNowSize;
                vec3 s = texture2D(uNow, vec2(b.x, b.y)).rgb * w12.x * w12.y;
                s += texture2D(uNow, vec2(a.x, b.y)).rgb * w0.x * w12.y;
                s += texture2D(uNow, vec2(d.x, b.y)).rgb * w3.x * w12.y;
                s += texture2D(uNow, vec2(b.x, a.y)).rgb * w12.x * w0.y;
                s += texture2D(uNow, vec2(b.x, d.y)).rgb * w12.x * w3.y;
                s += texture2D(uNow, vec2(a.x, a.y)).rgb * w0.x * w0.y;
                s += texture2D(uNow, vec2(d.x, a.y)).rgb * w3.x * w0.y;
                s += texture2D(uNow, vec2(a.x, d.y)).rgb * w0.x * w3.y;
                s += texture2D(uNow, vec2(d.x, d.y)).rgb * w3.x * w3.y;
                return clamp(s, 0.0, 1.0);
            }

            float within(vec2 p, float feather) {
                vec2 d = min(p, 1.0 - p);
                return clamp(min(d.x, d.y) / feather, 0.0, 1.0);
            }

            // Come sopra, ma con gli angoli tondi: la vecchia immagine si ritira senza che se ne veda il riquadro
            float soft(vec2 p, float feather) {
                vec2 d = smoothstep(vec2(0.0), vec2(feather), min(p, 1.0 - p));
                return d.x * d.y;
            }

            // Il bianco tenuto fermo, in luce lineare: vedi SteadyWhite. Ciò che è bruciato resta bianco
            vec3 steady(vec3 c, mat3 turn) {
                vec3 s = pow(clamp(turn * pow(c, vec3(2.2)), 0.0, 1.0), vec3(1.0 / 2.2));
                return mix(s, c, smoothstep(0.82, 0.99, max(c.r, max(c.g, c.b))));
            }

            vec3 composite(vec2 at) {
                vec2 c = at - 0.5;
                vec2 p = c * uNowMap.z + uNowMap.xy;
                vec3 now = uNowMap.z < 0.8 ? sharpNow(p) : texture2D(uNow, p).rgb;
                if (uWhiteOn.x > 0.5) now = steady(now, uNowWhite);
                now = lit(now, uNowGain);
                if (uBackGain.a >= 0.0) {
                    vec3 back = texture2D(uBack, c * uBackMap.z + uBackMap.xy).rgb;
                    if (uWhiteOn.y > 0.5) back = steady(back, uBackWhite);
                    back = lit(back, uBackGain.rgb);
                    now = mix(back, now, soft(p, uBackMap.w) * uBackGain.a);
                }
                if (uBlend.x >= 0.0) {
                    vec2 q = c * uOldMap.z + uOldMap.xy;
                    float w = within(q, uBlend.z) * mix(1.0, uBlend.x * soft(q, min(uBlend.z * 2.8, 0.34)), within(p, uBlend.y));
                    now = mix(now, lit(texture2D(uOld, q).rgb, uOldGain), w);
                }
                return min(now, 1.0);
            }
        """

        private const val PLAIN_FRAGMENT = "precision highp float;\nvarying vec2 vTex;\n" + COMPOSITE_GLSL + """
            void main() {
                gl_FragColor = vec4(composite(vTex), 1.0);
            }
        """

        private val QUAD_POS = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        private val QUAD_TEX = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        val IDENTITY = FloatArray(16).also { for (i in 0..3) it[i * 5] = 1f }
        @Volatile private var rehearsed = false

        private fun floatBuffer(values: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(values)
                position(0)
            }

        private val posBuffer = floatBuffer(QUAD_POS)
        private val texBuffer = floatBuffer(QUAD_TEX)

        private val COLOR_ONLY = intArrayOf(GLES20.GL_COLOR_ATTACHMENT0)

        /**
         * Ciò che c'era in questa immagine non serve più: la si ridisegna tutta. Le schede grafiche dei telefoni lavorano a
         * riquadri, e senza saperlo li ricaricherebbero dalla memoria prima di ogni disegno: in 4K sono 33 MB per volta.
         */
        fun startOver(modern: Boolean) {
            if (modern) GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, COLOR_ONLY, 0) else GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }

        /** Disegna un rettangolo grande quanto la superficie attiva. */
        fun quad(position: Int, texCoord: Int) {
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, posBuffer)
            GLES20.glEnableVertexAttribArray(texCoord)
            GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT, false, 0, texBuffer)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(position)
            GLES20.glDisableVertexAttribArray(texCoord)
        }

        /**
         * Lo stesso programma di composizione, ma con il fotogramma preso dalla fotocamera invece che dalla copia. Senza la
         * lettura "nitida": l'immagine è già a piena risoluzione e qui conta la velocità.
         */
        fun fromCamera(fragment: String): String = "#extension GL_OES_EGL_image_external : require\n" +
            fragment.replace("uniform sampler2D uNow;", "uniform samplerExternalOES uNow;")
                .replace("uNowMap.z < 0.8 ? sharpNow(p) : texture2D(uNow, p).rgb", "texture2D(uNow, p).rgb")

        fun buildProgram(vertex: String, fragment: String): Int {
            fun compile(type: Int, source: String): Int {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, source.trimIndent())
                GLES20.glCompileShader(shader)
                val status = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
                check(status[0] != 0) { "glCompileShader: ${GLES20.glGetShaderInfoLog(shader)}" }
                return shader
            }
            val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
            check(linked[0] != 0) { "glLinkProgram: ${GLES20.glGetProgramInfoLog(program)}" }
            return program
        }
    }

    /** Programma che disegna l'immagine composta. Chi vuole aggiungere i propri colori ne crea uno con COMPOSITE_GLSL. */
    class Pass(val program: Int) {
        val position = GLES20.glGetAttribLocation(program, "aPosition")
        val texCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        val texMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        val now = GLES20.glGetUniformLocation(program, "uNow")
        val old = GLES20.glGetUniformLocation(program, "uOld")
        val nowMap = GLES20.glGetUniformLocation(program, "uNowMap")
        val oldMap = GLES20.glGetUniformLocation(program, "uOldMap")
        val nowGain = GLES20.glGetUniformLocation(program, "uNowGain")
        val oldGain = GLES20.glGetUniformLocation(program, "uOldGain")
        val back = GLES20.glGetUniformLocation(program, "uBack")
        val backMap = GLES20.glGetUniformLocation(program, "uBackMap")
        val backGain = GLES20.glGetUniformLocation(program, "uBackGain")
        val blend = GLES20.glGetUniformLocation(program, "uBlend")
        val nowSize = GLES20.glGetUniformLocation(program, "uNowSize")
        val nowWhite = GLES20.glGetUniformLocation(program, "uNowWhite")
        val backWhite = GLES20.glGetUniformLocation(program, "uBackWhite")
        val whiteOn = GLES20.glGetUniformLocation(program, "uWhiteOn")
    }

    private class Picture(val texture: Int, val fbo: Int)

    private class Slot(val picture: Picture) {
        var ts = 0L
        var arrivedNs = 0L
        var filled = false
        val matrix = FloatArray(16)

        /** Zoom (ln) e lente dichiarati dal telefono, quando i dati sono arrivati. */
        var known = false
        var zoom = 0.0
        var lens: String? = null
        /** La ricetta dei suoi colori, se il telefono la dice: può arrivare un attimo dopo il resto. */
        var white: DoubleArray? = null

        /** True quando si sa dove va messo rispetto a quelli prima. */
        var placed = false
        /** Ingrandimento vero meno dichiarato (ln). */
        var shift = 0.0
        /** Dove si trova uno stesso punto della scena, in campi a 1x. Conta solo la differenza tra due fotogrammi. */
        var x = 0.0
        var y = 0.0
        /** La parte di [x] e [y] dovuta al cambio di lente e non alla mano: solo questa si raccorda. */
        var lensX = 0.0
        var lensY = 0.0
        /** Luminosità di rosso, verde e blu (ln). Anche qui conta solo la differenza. */
        val tone = DoubleArray(3)
        /** E quanto sono chiari in media (0-1), dall'ultimo confronto: vedi [gainFor]. */
        val level = doubleArrayOf(0.35, 0.35, 0.35)
        val brightness: Double get() = (level[0] + level[1] + level[2]) / 3.0
        /** Cambia ogni volta che cambia la lente o il modo di riprendere. */
        var view = 0
        var label = ""
        /** La posizione viene da un confronto tra immagini, non da una stima. */
        var seen = false
        /** Vista nuova di cui non si è potuta misurare bene la posizione: meglio passarci in fretta. */
        var doubtful = false

        fun follow(other: Slot) {
            shift = other.shift
            x = other.x
            y = other.y
            lensX = other.lensX
            lensY = other.lensY
            other.tone.copyInto(tone)
            other.level.copyInto(level)
            view = other.view
            label = other.label
            seen = false
            doubtful = other.doubtful
        }
    }

    /**
     * Confronto in corso tra un fotogramma e uno precedente di cui si conosce già la posizione. Se [aside] il fotogramma
     * si mostra lo stesso, e il risultato serve solo alla miniatura; [old] assente = si confronta con l'immagine ampia.
     */
    private class Comparison(val fresh: Slot, val old: Slot?, val askedNs: Long, val crossing: Boolean, val aside: Boolean = false) {
        val freshTs = fresh.ts
        /** Il fotogramma è già al suo posto, previsto: qui si misura di quanto la previsione sbagliava. Vedi [settleTrack]. */
        var track = false
        /** Per i confronti con un'immagine ampia: quale (0 = la più stretta) e in che posto di memoria si trova. */
        var turn = 0
        /** È entrata un'altra lente. */
        var entrance = false
        /** E di quanto è spostata si sa già: scala (ln), x, y. Vedi [leapTo]. */
        var leap: DoubleArray? = null
        /** Una precisa, invece: vedi [checkBack]. */
        var place = -1
        /** È entrata un'altra lente mentre sullo schermo c'è lo sfondo: il fotogramma di prima. Vedi [enterOnBack]. */
        var from: Slot? = null
        var index = 0
        var started = false
        var narrowIsFresh = true
        var windowLog = 0.0
        // Per i fotogrammi di cui non si sa lo zoom: quelli ancora da provare, dal più probabile, e quelli già provati
        var others: List<Double>? = null
        var tries: List<ZoomGuess.Try> = emptyList()
        /** Con la mano accesa: si guarda solo la parte che si vede, e si cerca dove sta adesso. */
        var steady = false
        /** Dove dovrebbe trovarsi la scena nel fotogramma nuovo. */
        var guessX = 0.0
        var guessY = 0.0
        var field = 0.0
    }

    /** Tutto ciò che serve per ridisegnare la stessa immagine. */
    private class Look {
        var slot: Slot? = null
        var shownLog = 0.0
        var frameLog = 0.0
        var x = 0.0
        var y = 0.0
        /** La parte di [x] e [y] dovuta alla mano: vedi [HoldStill]. */
        var heldX = 0.0
        var heldY = 0.0
        val nowMap = FloatArray(3)
        val oldMap = FloatArray(3)
        val nowGain = floatArrayOf(1f, 1f, 1f)
        val oldGain = floatArrayOf(1f, 1f, 1f)
        /** Quante volte più chiara si mostra l'immagine dal vivo. */
        val ratio = doubleArrayOf(1.0, 1.0, 1.0)
        /** Quanto (ln) si è già passati dalla luce dell'immagine dal vivo a quella dello sfondo: vedi [dressBack]. */
        val bend = DoubleArray(3)
        val blend = floatArrayOf(-1f, 0.001f, 0.001f)
        /** L'immagine larga vista poco fa, attorno a quella dal vivo. */
        var back = 0
        val backMap = FloatArray(4)
        val backGain = floatArrayOf(1f, 1f, 1f, -1f)
        /** Il bianco tenuto fermo, per l'immagine dal vivo e per lo sfondo, e se serve: vedi [SteadyWhite]. */
        val white = FloatArray(9)
        val backWhite = FloatArray(9)
        val whiteOn = floatArrayOf(0f, 0f)
    }

    /** Una vista che va avanti per conto suo, con il suo passaggio tra lenti: lo schermo, o il filmato. */
    private class Scene {
        val bridge = LensBridge()
        val look = Look()
        /** L'immagine che si dissolve sopra quella nuova. Due: una può servire a disegnare l'altra. */
        val old = arrayOfNulls<Picture>(2)
        var oldIndex = 0
        var frozenX = 0.0
        var frozenY = 0.0
        /** Luminosità (ln, rosso verde blu) che si vedeva quando è cominciato il passaggio: vedi [lightOf]. */
        val light = DoubleArray(3)
        val oldTexture: Int get() = old[oldIndex]?.texture ?: 0

        // Una previsione corretta un attimo dopo: la differenza, di scala e di luce, non salta sullo schermo ma si scioglie
        var slackLog = 0.0
        val slackTone = DoubleArray(3)
        private var slackNs = 0L
        val settling: Boolean get() = slackLog != 0.0 || slackTone.any { it != 0.0 }

        fun ease(nowNs: Long) {
            val dt = if (slackNs == 0L) 0.0 else ((nowNs - slackNs) / 1e9).coerceIn(0.0, 0.05)
            slackNs = nowNs
            if (!settling) return
            val left = exp(-dt / SLACK_S)
            slackLog *= left
            if (abs(slackLog) < 0.0002) slackLog = 0.0
            for (c in 0..2) {
                slackTone[c] *= left
                if (abs(slackTone[c]) < 0.0008) slackTone[c] = 0.0
            }
        }

        fun steady() {
            slackLog = 0.0
            slackTone.fill(0.0)
        }
    }

    private val screen = Scene()
    private val film = Scene()
    private val scenes = listOf(screen, film)
    private val bridge = screen.bridge
    /** L'ultimo fotogramma di cui un confronto ha detto posizione e luce: i prossimi si misurano da lì. */
    private var sure: Slot? = null
    private var sureTs = 0L
    private val look = screen.look
    private val around = ZoomMiniature.Back()
    /** Il bianco del mirino. Nei video no: il filmato avrebbe altri colori. */
    val white = SteadyWhite()
    /** Da quando lo sfondo si vede; 0 = non si vede. */
    private var backedNs = 0L
    val memory = LensMemory()
    private var stillSinceNs = 0L
    private val plan = ZoomSyncModel.Plan()
    private val slots = ArrayList<Slot>()
    private var bufferW = 0
    private var bufferH = 0
    private var width = 0
    private var height = 0
    private var copyProgram = 0
    private var copyPosition = 0
    private var copyTexCoord = 0
    private var copyMatrix = 0
    private var copyCamera = 0
    private var thumbProgram = 0
    private var thumbPosition = 0
    private var thumbTexCoord = 0
    private var thumbMatrix = 0
    private var thumbNow = 0
    private var thumbSpan = 0
    private var thumbCenter = 0
    private var thumbTap = 0
    private var plain: Pass? = null
    private var thumb: Picture? = null
    private var aligner: LensAligner? = null
    private var thumbBuffer: ByteBuffer? = null
    private var spare: Array<Pair<ByteArray, ByteArray>> = emptyArray()
    private var spareIndex = 0
    private val planTs = LongArray(RING_FILM)
    private val planArrived = LongArray(RING_FILM)
    private val planShift = DoubleArray(RING_FILM)
    private val planSlots = arrayOfNulls<Slot>(RING_FILM)

    private var comparison: Comparison? = null
    private var views = 0
    private var watchUntil = 0L
    private var crossingUntil = 0L
    private var usualMove = 0.01
    private var generation = 0
    private var signature = 0
    private var drawnSignature = 0

    /**
     * True se la scheda grafica sa consegnare più tardi le immagini da rileggere (OpenGL ES 3). Aspettarle sul posto
     * fermava il disegno anche 30 ms: nella registrazione del 30/12 la Notturna cominciava ogni zoom a 20-30 immagini al
     * secondo, e il video ne mostrava 30 invece di 60.
     */
    @Volatile var readsLater = false
        set(value) {
            field = value
            mini.modern = value
        }
    private var reading: Comparison? = null
    private var readFence = 0L
    private var readBuffer = 0
    private var readChecked = false
    /** C'è una rilettura da ritirare: vedi [collect]. */
    val awaitsPixels: Boolean get() = reading != null

    private val guess = ZoomGuess()
    private var placedAtNs = 0L
    /** Le immagini hanno lo zoom chiesto (ln). Solo se si sta indovinando. */
    @Volatile var onZoomSeen: ((Double) -> Unit)? = null

    // Ultima corsa verso un pulsante: a immagine ferma si impara di quanto l'arrivo si scosta dal dichiarato
    @Volatile private var trip: DoubleArray? = null

    /** Cambi di lente o di ripresa visti e, tra questi, quelli in cui le due immagini sono state allineate. */
    @Volatile var lensChanges = 0
        private set
    @Volatile var lensAligned = 0
        private set
    /** Immagini confrontate e, tra queste, quelle troppo buie o uniformi per capirne la posizione. */
    @Volatile var compared = 0
        private set
    @Volatile var unclear = 0
        private set
    /**
     * Quanto resta fermo il disegno per rileggere le due immagini di un confronto, di solito e al massimo (nanosecondi).
     * Il primo valore si muove a piccoli passi: una lettura lenta ogni tanto non lo cambia.
     */
    @Volatile var readNs = USUAL_READ_NS
        private set
    @Volatile var longestReadNs = 0L
        private set
    /** L'orologio con cui si misura quel costo: le prove su un PC ne usano uno finto. */
    var clock: () -> Long = System::nanoTime
    private var lastReadNs = 0L
    /** Lenti dichiarate dal telefono nei dati dei fotogrammi: se è sempre la stessa, non segnala i cambi. */
    val declared = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    private val mini = ZoomMiniature()
    /** Movimenti del telefono, per la miniatura. */
    val motion = MotionTrack()
    private val moved = DoubleArray(2)
    private var rushing = false
    private var calmSinceNs = 0L
    // Senza sensore la corsa si riconosce dalle immagini: fino a quando si crede che la mano si muova
    private var handUntilNs = 0L
    /** Il telefono si sta muovendo in fretta: i fotogrammi vanno dritti sullo schermo. */
    val inRush: Boolean get() = rushing
    /** Attorno all'immagine dal vivo si vede quella larga tenuta da parte. */
    val onBack: Boolean get() = backedNs != 0L
    /** Quanti schermi al secondo attraversa la scena, secondo il sensore. */
    var pace = 0.0
        private set
    val glancing: Boolean get() = glance.active
    // Quanto sensore e immagini vanno d'accordo: se si contraddicono il sensore non si usa. Con la stabilizzazione l'immagine
    // si sposta meno di quanto giri il telefono: anche questo si impara
    private var motionTrust = 0.0
    private var motionGain = 1.0
    private var weighed = 0
    private var weighedNs = 0L
    // Fascia di zoom appena attraversata per cui un cambio di lente si è già visto
    private var crossingSeen = false
    private var lastAnchorNs = 0L
    private var lastLookNs = 0L
    private var keptTs = 0L
    private var nudgeX = 0.0
    private var nudgeY = 0.0
    private var nudgeIndex = 0
    // Confronti con le immagini ampie fatti da quando la miniatura è sullo schermo
    @Volatile private var anchors = 0
    private var anchoredLast = false
    /** Si può arrivare oltre 15x: le immagini ampie si mettono da parte, serviranno alla miniatura. */
    @Volatile var keepsWide = false
    /** La miniatura è sullo schermo: la posizione si segue anche a zoom fermo. */
    @Volatile var showsMiniature = false
        set(value) {
            if (value && !field) anchors = 0
            field = value
        }

    /** Sguardo largo per il riquadro: [mayGlance] = si può adesso; [onGlance] = chiedere il campo largo, o tornare allo zoom scelto. */
    @Volatile var mayGlance = false
    var onGlance: ((Boolean) -> Unit)? = null
    private val glance = WideGlance()
    private var glancedUntilNs = 0L
    private var glancedFrom = 0.0
    val glances: Int get() = glance.count

    /** Da 15x in su l'immagine si tiene ferma sulla scena anche se il telefono trema; [hand] = la mano è accesa: di più. Vedi [HoldStill]. */
    @Volatile var holding = false
    @Volatile var hand = false
    private val hold = HoldStill()
    /** Quanto balla l'immagine da 15x in su: per la Diagnostica. */
    val shake = ShakeMeter()
    private val pan = SmoothPan()
    /** Con chi si confrontano i fotogrammi mentre si tiene fermo: sempre lo stesso, così gli errori non si sommano. */
    private var anchor: Slot? = null
    private var anchorTs = 0L
    private val seenTs = LongArray(64)
    private val seenAt = Array(64) { FloatArray(3) }
    private var seenCount = 0

    val animating: Boolean get() = bridge.active || hold.moving || pan.active || screen.settling || comparison?.aside == false
    /** C'è un confronto da avviare: vedi [compare]. */
    val comparing: Boolean get() = comparison != null
    val shownLog: Double get() = plan.shownZoom
    val upscale: Double get() = if (look.nowMap[2] > 0f) 1.0 / look.nowMap[2] else 1.0
    val known: Boolean get() = plan.known
    /** Ora dello scatto dell'immagine mostrata. */
    val shownTs: Long get() = look.slot?.ts ?: 0L

    val frameSize: String get() = "${bufferW}x$bufferH"

    fun isSetFor(w: Int, h: Int): Boolean = w == bufferW && h == bufferH && slots.isNotEmpty()

    /** Crea programmi e memoria. Lancia un'eccezione se il telefono non lo permette. */
    fun setUp(w: Int, h: Int) {
        if (copyProgram == 0) {
            copyProgram = buildProgram(VERTEX, COPY_FRAGMENT)
            copyPosition = GLES20.glGetAttribLocation(copyProgram, "aPosition")
            copyTexCoord = GLES20.glGetAttribLocation(copyProgram, "aTexCoord")
            copyMatrix = GLES20.glGetUniformLocation(copyProgram, "uTexMatrix")
            copyCamera = GLES20.glGetUniformLocation(copyProgram, "uCamera")
            thumbProgram = buildProgram(VERTEX, THUMB_FRAGMENT)
            thumbPosition = GLES20.glGetAttribLocation(thumbProgram, "aPosition")
            thumbTexCoord = GLES20.glGetAttribLocation(thumbProgram, "aTexCoord")
            thumbMatrix = GLES20.glGetUniformLocation(thumbProgram, "uTexMatrix")
            thumbNow = GLES20.glGetUniformLocation(thumbProgram, "uNow")
            thumbSpan = GLES20.glGetUniformLocation(thumbProgram, "uSpan")
            thumbCenter = GLES20.glGetUniformLocation(thumbProgram, "uCenter")
            thumbTap = GLES20.glGetUniformLocation(thumbProgram, "uTap")
            plain = Pass(buildProgram(VERTEX, PLAIN_FRAGMENT))
            mini.setUp()
        }
        if (isSetFor(w, h)) return
        freePictures()
        bufferW = w
        bufferH = h
        val shrink = min(1f, MAX_SIDE.toFloat() / max(w, h))
        width = (w * shrink).roundToInt().coerceAtLeast(1)
        height = (h * shrink).roundToInt().coerceAtLeast(1)
        repeat(if (films) RING_FILM else RING) { slots.add(Slot(picture(width, height))) }
        for (i in 0..1) {
            screen.old[i] = picture(width, height)
            if (films) film.old[i] = picture(width, height)
        }
        val a = newAligner()
        thumb = picture(a.canvasW, a.canvasH + a.windowH)
        thumbBuffer = ByteBuffer.allocateDirect(a.canvasW * (a.canvasH + a.windowH) * 4).order(ByteOrder.nativeOrder())
        // Tre coppie a turno: un confronto in ritardo può star ancora leggendo la sua
        spare = Array(3) { Pair(ByteArray(a.windowW * a.windowH * 4), ByteArray(a.canvasW * a.canvasH * 4)) }
        aligner = a
        restart()
    }

    /** Nuova sessione della fotocamera: i fotogrammi di prima non valgono più. */
    fun restart() {
        generation++
        for (s in slots) s.filled = false
        look.slot = null
        mini.forget()
        white.restart()
        nudgeX = 0.0
        nudgeY = 0.0
        declared.clear()
        comparison = null
        guess.stop()
        trip = null
        watchUntil = 0L
        crossingUntil = 0L
        usualMove = 0.01
        bridge.clear()
        film.bridge.clear()
        for (s in scenes) s.steady()
        sure = null
        film.look.slot = null
        filmedTs = 0L
        while (filmQueue.isNotEmpty()) filmDone()
        lensStep = null
        rushing = false
        model.rushing = false
        glance.reset()
        glancedUntilNs = 0L
        hold.clear()
        pan.rest()
        anchor = null
        synchronized(seenTs) { seenCount = 0 }
        handUntilNs = 0L
        // Si riparte da ciò che si sapeva di questa fotocamera, ma con riserva: le prime misure lo confermano o lo smentiscono
        weighed = if (memory.motion == null) 0 else 3
        motionTrust = memory.motion?.get(0) ?: 0.0
        motionGain = memory.motion?.get(1) ?: 1.0
        weighedNs = 0L
        restZoom = Double.NaN
        backedNs = 0L
        lastBackNs = 0L
        look.back = 0
        look.backGain[3] = -1f
        drawnSignature = 0
    }

    /**
     * Sta per partire una corsa tra due zoom dichiarati (ln). Ritorna di quanto, le altre volte, l'immagine di arrivo si
     * scostava dal dichiarato: così la corsa punta subito nel posto giusto. [still] = si parte da fermi: solo allora il
     * risultato insegna qualcosa. Da qualsiasi thread.
     */
    fun startTrip(from: Double, to: Double, still: Boolean): Double {
        tripFrames = 0
        trip = if (still) doubleArrayOf(from, to, model.driftTarget) else null
        return if (still) memory.scale(from, to) else 0.0
    }

    private fun newAligner() =
        LensAligner(THUMB_W, ((THUMB_W * height.toFloat() / width) / 12f).roundToInt().coerceAtLeast(4) * 12)

    /** Fa girare qualche volta l'allineamento a vuoto: al primo cambio di lente il codice è già compilato e veloce. */
    fun rehearse() {
        if (rehearsed || width == 0) return
        rehearsed = true
        val a = newAligner()
        val job = Runnable {
            val narrow = ByteArray(a.windowW * a.windowH * 4)
            val wide = ByteArray(a.canvasW * a.canvasH * 4)
            fun paint(out: ByteArray, w: Int, h: Int, dx: Int, dy: Int) {
                for (y in 0 until h) for (x in 0 until w) {
                    val u = x + dx
                    val v = y + dy
                    val c = ((u * 37 xor v * 91) and 63) + (if ((u / 9 + v / 7) % 3 == 0) 120 else 40)
                    val i = (y * w + x) * 4
                    for (k in 0..2) out[i + k] = c.toByte()
                    out[i + 3] = -1
                }
            }
            paint(narrow, a.windowW, a.windowH, (a.canvasW - a.windowW) / 2 + 5, (a.canvasH - a.windowH) / 2 - 4)
            paint(wide, a.canvasW, a.canvasH, 0, 0)
            repeat(5) { a.match(narrow, wide) }
            // Anche la strada breve, quella di quasi tutti i confronti: due immagini già sovrapposte
            for (y in 0 until a.windowH) for (x in 0 until a.windowW) for (k in 0..3) {
                narrow[(y * a.windowW + x) * 4 + k] =
                    wide[((y + (a.canvasH - a.windowH) / 2) * a.canvasW + x + (a.canvasW - a.windowW) / 2) * 4 + k]
            }
            repeat(16) { a.match(narrow, wide) }
        }
        Thread(job, "GcamPro-Lenti-prova").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** True dopo la prima immagine: da qui in poi si possono provare i programmi con [warm]. */
    val hasPicture: Boolean get() = look.slot != null

    /**
     * Fa girare una volta, su immagini che non si vedono, i programmi che servono solo durante uno zoom: la scheda grafica
     * li prepara al primo uso, e lo farebbe proprio al primo cambio di lente.
     */
    fun warmThumbnail() {
        val slot = look.slot ?: return
        thumbnails(slot, slot.picture.texture, LensAligner.CANVAS, 0.5f, 0.5f)
        // La prima volta conta anche la preparazione del programma: non è il costo normale
        readNs = USUAL_READ_NS
        longestReadNs = 0L
    }

    /** Disegna una volta la miniatura dove non si vede: il primo uso di un programma è lento. */
    fun warmMiniature(custom: ZoomMiniature.Pass?) {
        val slot = look.slot ?: return
        val target = screen.old[1 - screen.oldIndex] ?: return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        GLES20.glViewport(0, 0, 64, 64)
        custom?.let { GLES20.glUseProgram(it.program) }
        mini.draw(custom, IDENTITY, 64, 64, slot.picture.texture, slot.ts, look.frameLog, slot.shift, slot.x, slot.y, slot.tone, 0.0, 0.0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun warmDrawing() {
        plain?.let { warm(it, 0) }
    }

    /** Lo stesso per un programma altrui. [camera] > 0 = legge dalla texture della fotocamera. */
    fun warm(pass: Pass, camera: Int) {
        if (look.slot == null) return
        val target = screen.old[1 - screen.oldIndex] ?: return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        GLES20.glViewport(0, 0, 64, 64)
        bind(pass, IDENTITY, screen, camera)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** Copia nella memoria video il fotogramma appena agganciato alla texture della fotocamera. */
    fun store(cameraTexture: Int, matrix: FloatArray, ts: Long, nowNs: Long) {
        val slot = freeSlot() ?: return
        copy(cameraTexture, slot.picture, width, height)
        if (comparison?.let { it.fresh === slot || it.old === slot } == true) comparison = null
        slot.ts = ts
        slot.arrivedNs = nowNs
        slot.filled = true
        slot.known = false
        slot.placed = false
        slot.lens = null
        slot.white = null
        matrix.copyInto(slot.matrix)
    }

    private fun copy(cameraTexture: Int, to: Picture, w: Int, h: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, to.fbo)
        startOver(readsLater)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(copyProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glUniform1i(copyCamera, 0)
        GLES20.glUniformMatrix4fv(copyMatrix, 1, false, IDENTITY, 0)
        quad(copyPosition, copyTexCoord)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /**
     * Decide che cosa mostrare all'istante [nowNs]. Ritorna true se l'immagine è diversa da quella disegnata l'ultima
     * volta, vedi [drawn] (o se non se n'è mai disegnata una).
     */
    fun prepare(nowNs: Long): Boolean {
        if (slots.isEmpty()) return false
        screen.ease(nowNs)
        feelRush(nowNs)
        lookWider(nowNs)
        place(nowNs)
        settle(nowNs)

        val last = newest { it.placed } ?: look.slot
        var n = 0
        for (s in slots) {
            // I fotogrammi appena arrivati aspettano di sapere dove vanno messi; quelli senza dati si mettono come gli altri
            if (!s.filled || (s.known && !s.placed) || (guesses && !s.known)) continue
            if (!s.placed) {
                if (last == null) s.x = 0.0 else s.follow(last)
            }
            planTs[n] = s.ts
            planArrived[n] = s.arrivedNs
            planShift[n] = s.shift
            planSlots[n++] = s
        }
        if (n == 0) return false
        model.covers = look.slot != null
        model.backLog = backReach(nowNs, last)
        model.plan(nowNs, planTs, planArrived, n, plan, planShift)
        val slot = if (plan.index >= 0) planSlots[plan.index] else null
        slot ?: return false

        val before = look.slot
        val backed = plan.known && model.backLog < plan.frameLog && plan.frameLog > plan.shownLog + BACK_GAP
        if (backed && !restZoom.isNaN()) memory.scale(restZoom, plan.shownZoom).let { if (it != 0.0) model.expect(it) }
        if (rushing) {
            bridge.rush()
            if (before != null && plan.known && slot.view != before.view) relight(screen, before)
        } else if (before != null && before !== slot && slot.view == before.view) bridge.carry(slot.x - before.x, slot.y - before.y)
        if (before != null && before !== slot && plan.known && !rushing) {
            val span = exp(plan.frameLog - plan.shownLog)
            val free = bridge.oldAlpha < 0.02f
            when {
                slot.view != before.view && bridge.oldValid && bridge.oldAlpha > FADE_BUSY -> {
                    bridge.retarget(slot.lensX - before.lensX, slot.lensY - before.lensY)
                    bridge.carry(slot.x - before.x - slot.lensX + before.lensX, slot.y - before.y - slot.lensY + before.lensY)
                }
                slot.view != before.view -> crossTo(
                    screen, slot, nowNs,
                    // Se le due immagini non combaciano, sovrapposte a lungo si vedrebbero doppie
                    if (slot.doubtful) LensBridge.FADE_DOUBTFUL_S
                    else if (backedNs != 0L) BACK_FADE_S
                    else if (plan.frameLog < look.shownLog - 0.10) LensBridge.FADE_WIDER_S else LensBridge.FADE_S
                )
                // È arrivata l'immagine larga dal vivo: prende il posto dello sfondo sfumando
                !backed && backedNs != 0L && free -> crossTo(screen, slot, nowNs, BACK_FADE_S)
                // Stessa lente ma campo molto più largo: la nuova immagine, ingrandita, è di colpo più morbida. Quella
                // nitida di prima resta sopra un attimo e si dissolve mentre lo zoom prende velocità
                free && look.nowMap[2] > SHARP_SPAN && span < SOFT_SPAN -> crossTo(screen, slot, nowNs, LensBridge.FADE_WIDER_S)
                // Stessa lente, ma misurata un po' più stretta: il bordo lo copre ciò che si vedeva fino a un attimo fa
                !backed && !bridge.oldValid && plan.frameLog > plan.shownLog + 0.002 -> crossTo(screen, slot, nowNs, LensBridge.FADE_SHARPER_S)
                // Il contrario: per un po' si è ingrandita la stessa immagine, e quella nuova è di colpo più nitida
                free && span > look.nowMap[2] * 1.22f && (slot.ts - before.ts > HELD_NS || span > look.nowMap[2] * 1.6f) ->
                    crossTo(screen, slot, nowNs, LensBridge.FADE_SHARPER_S)
            }
        }
        bridge.covering = !backed && plan.known && plan.frameLog > plan.shownLog + 0.0008
        feelLight(screen, slot)
        steer(nowNs, slot)
        // Con lo sfondo attorno lo spazio per spostare l'immagine è il suo
        val frame = if (backed) min(plan.frameLog, model.backLog) else plan.frameLog
        bridge.fit(plan.shownLog, frame)
        // Lo scarto della lente lo raccorda già il passaggio: qui conta solo ciò che ha fatto la mano
        val sceneX = slot.x - slot.lensX
        val sceneY = slot.y - slot.lensY
        hold.update(nowNs, sceneX, sceneY, plan.shownLog, frame, mini.unitLog, holding && plan.known, hand)
        val unit = exp(plan.shownLog)
        shake.feel(nowNs, sceneX * unit, sceneY * unit, (sceneX - hold.x) * unit, (sceneY - hold.y) * unit, holding && plan.known && model.isSteady(nowNs))
        look.heldX = hold.x
        look.heldY = hold.y
        // Nei video le immagini sono già 60 al secondo, e a zoom fermo il mirino è l'immagine della fotocamera così com'è
        val spare = max(0.0, (exp(-frame) - exp(-plan.shownLog)) / 2.0)
        pan.update(
            nowNs, slot.ts, motion, unit, max(0.0, spare - abs(bridge.visibleX)), max(0.0, spare - abs(bridge.visibleY)),
            motionTrust, motionGain, allowed = !films && !holding && !guesses && plan.known && !glance.active
        )
        val told = slot.lens?.takeIf { toldLens(it) }
        if (!white.hasLearned) memory.white?.let { white.remember(it) }
        if (films) white.watch(whiteOf(slot), told, nowNs)
        else white.show(whiteOf(slot), told, nowNs, zooming = !model.isSteady(nowNs), pace = pace)
        compose(screen, slot, plan.shownLog, plan.frameLog, bridge.visibleX + hold.x - pan.x, bridge.visibleY + hold.y - pan.y)
        dressBack(slot, nowNs, backed)
        remember(slot.ts)

        var sum = slot.ts.hashCode()
        for (v in look.nowMap) sum = sum * 31 + v.toRawBits()
        for (v in look.oldMap) sum = sum * 31 + v.toRawBits()
        for (v in look.blend) sum = sum * 31 + v.toRawBits()
        for (v in look.nowGain) sum = sum * 31 + v.toRawBits()
        for (v in look.backMap) sum = sum * 31 + v.toRawBits()
        for (v in look.backGain) sum = sum * 31 + v.toRawBits()
        for (v in look.whiteOn) sum = sum * 31 + v.toRawBits()
        if (look.whiteOn[0] > 0f) for (v in look.white) sum = sum * 31 + v.toRawBits()
        signature = sum
        return signature != drawnSignature
    }

    /** Fin dove ci si può allargare con le immagini larghe viste poco fa: vedi [ZoomSyncModel.backLog]. */
    private fun backReach(nowNs: Long, last: Slot?): Double {
        val s = look.slot ?: last ?: return Double.POSITIVE_INFINITY
        if (!keepsWide || guesses || !plan.known) return Double.POSITIVE_INFINITY
        val calm = model.isSteady(nowNs)
        // Con il telefono in corsa non si sa bene dove metterle; ma se una è già sullo schermo ci resta finché serve. Durante uno zoom
        // invece servono sempre: nei video, dove la stabilizzazione e il sensore non vanno d'accordo, l'immagine restava ferma
        if (calm && backedNs == 0L && model.rushing && !sensed(nowNs)) return Double.POSITIVE_INFINITY
        if (backedNs != 0L && nowNs - backedNs > (if (calm) BACK_LONGER_NS else BACK_SWING_NS)) return Double.POSITIVE_INFINITY
        return mini.backReach(s.ts, s.x, s.y, look.x, look.y, if (backedNs != 0L) BACK_LONGER_NS else 0L)
    }

    /** Il sensore di movimento c'è, e di solito va d'accordo con le immagini. */
    private fun sensed(nowNs: Long): Boolean = !glance.active && motionTrust > -0.2 && !motion.speed(nowNs).isNaN()

    /** Sceglie lo sfondo per l'immagine appena composta, se serve. */
    private fun dressBack(slot: Slot, nowNs: Long, backed: Boolean) {
        val l = look
        if (!backed || !mini.back(slot.ts, l.shownLog, slot.x, slot.y, l.x, l.y, slot.tone, BACK_LONGER_NS, around)) {
            backedNs = 0L
            bent = 0.0
            bentNs = nowNs
            l.back = 0
            l.backGain[3] = -1f
            return
        }
        if (backedNs == 0L) backedNs = nowNs
        l.back = around.texture
        around.map.copyInto(l.backMap)
        l.whiteOn[1] = if (!films && white.write(around.white, around.lens, l.backWhite)) 1f else 0f
        for (c in 0..2) toBack[c] = ln(around.gain[c].toDouble().coerceAtLeast(0.05)) + ln(l.ratio[c])
        balance(toBack)
        // Allargandosi si passa alla luce dell'immagine larga, che è quella giusta per tutta la scena. Tenendo quella del teleobiettivo,
        // regolata su un angolo buio, la stanza tornava slavata o bruciata, e all'arrivo dell'immagine dal vivo cambiava di colpo
        val goal = ((ln(l.nowMap[2].toDouble()) - BENDS_FROM) / (BENT - BENDS_FROM)).coerceIn(0.0, 1.0).let { it * it * (3.0 - 2.0 * it) }
        bent += (goal - bent) * (1.0 - exp(-((nowNs - bentNs) / 1e9).coerceIn(0.0, 0.05) / BEND_S))
        bentNs = nowNs
        val around1 = (around.gain[0] + around.gain[1] + around.gain[2]) / 3.0
        for (c in 0..2) {
            l.bend[c] = -bent * toBack[c]
            l.nowGain[c] = gainFor(l.ratio[c] * exp(l.bend[c]), slot.brightness)
            l.backGain[c] = gainFor(exp(toBack[c] + l.bend[c]), slot.brightness / around1.coerceAtLeast(0.05))
        }
        // L'immagine dal vivo non deve mai diventare un riquadro in mezzo allo schermo: appena comincia a non riempirlo il suo bordo
        // sfuma largo, e quando ne copre due terzi si è già sciolta nell'altra. Luce e nitidezza delle due non sono mai proprio uguali
        val open = (l.nowMap[2] - 1f).coerceAtLeast(0f)
        l.backMap[3] = (open * 1.3f).coerceIn(0.0005f, BACK_FEATHER)
        val gone = ((ln(l.nowMap[2].toDouble()) - BACK_MELTS_FROM) / (BACK_MELTED - BACK_MELTS_FROM)).coerceIn(0.0, 1.0)
        l.backGain[3] = (1.0 - gone * gone * (3.0 - 2.0 * gone)).toFloat()
    }

    /** Dove stava il centro del mirino nei fotogrammi mostrati, in parti di fotogramma, e quanto se ne vedeva: serve alle foto. */
    private fun remember(ts: Long) = synchronized(seenTs) {
        val i = if (seenCount > 0 && seenTs[(seenCount - 1) % seenTs.size] == ts) seenCount - 1 else seenCount++
        seenTs[i % seenTs.size] = ts
        look.nowMap.copyInto(seenAt[i % seenTs.size])
    }

    /**
     * Dove stava il centro del mirino nel fotogramma ripreso all'ora [ts], o in quello più vicino: x, y e quanta parte se ne
     * vedeva. Zero = l'ultimo mostrato. Null = non si è ancora mostrato niente. Da qualsiasi thread.
     */
    fun centreAt(ts: Long): FloatArray? = synchronized(seenTs) {
        var best = -1
        for (i in max(0, seenCount - seenTs.size) until seenCount) {
            val k = i % seenTs.size
            if (best < 0 || ts == 0L || abs(seenTs[k] - ts) <= abs(seenTs[best] - ts)) best = k
        }
        if (best < 0) null else seenAt[best].copyOf()
    }

    /** Capisce se il telefono si muove in fretta: dal sensore, o dalle immagini se il sensore non c'è. */
    private fun feelRush(nowNs: Long) {
        // Toccando un numero il telefono trema, e a 10x basta poco per sembrare una corsa: l'immagine larga entrava senza che se ne guardasse
        // la luce, e tornando a 0,5x si vedeva un lampo (Nico, 2/1/2027, 10:50). Durante uno zoom conta il campo più largo tra quello che
        // si vede e quello a cui si va, e serve una corsa vera
        val trip = plan.known && !model.isSteady(nowNs)
        val unit = exp(plan.shownZoom + if (trip) min(0.0, plan.targetLog - plan.shownLog) else 0.0)
        // Dove l'immagine si tiene ferma il tremolio non conta, per quanto sia forte: conta di quanto ci si sposta davvero
        val v = if (holding && !motion.speed(nowNs).isNaN()) {
            motion.travel(nowNs, WideGlance.SPAN_NS) * 1e9 / WideGlance.SPAN_NS * unit / max(1.0, HOLD_RUSH * (unit / 30.0).pow(0.7))
        } else {
            motion.speed(nowNs) * unit
        }
        pace = if (v.isNaN()) 0.0 else v
        // Il sensore sente solo le rotazioni: camminando di lato vicino a un oggetto parlano le immagini. Non durante uno zoom, però:
        // tra un campo e l'altro uno spostamento può essere la lente, o la stabilizzazione che ricomincia
        val much = if (films) RUSH_ON * RUSH_FILM else if (trip) RUSH_TRIP else RUSH_ON
        val fast = (nowNs < handUntilNs && !trip) || (!v.isNaN() && v > much)
        when {
            fast -> {
                rushing = true
                calmSinceNs = 0L
            }
            !rushing -> Unit
            trip && !v.isNaN() && v < RUSH_OFF -> rushing = false
            !v.isNaN() && v > RUSH_OFF -> calmSinceNs = 0L
            calmSinceNs == 0L -> calmSinceNs = nowNs
            nowNs - calmSinceNs > RUSH_CALM_NS -> rushing = false
        }
        model.rushing = rushing || glance.active
    }

    /** Con il riquadro sullo schermo: se il telefono si sposta serve un'immagine larga di adesso. Vedi [WideGlance]. */
    private fun lookWider(nowNs: Long) {
        val before = glance.active
        val slot = look.slot
        val allowed = mayGlance && showsMiniature && keepsWide && !guesses && slot != null && plan.known && !plan.toTarget && model.isSteady(nowNs)
        val unit = exp(mini.windowLog)
        val speed = motion.travel(nowNs, WideGlance.SPAN_NS) * 1e9 / WideGlance.SPAN_NS * unit
        val now = motion.speed(nowNs).let { if (it.isNaN()) 0.0 else it * unit }
        // Larga davvero, non solo quel tanto che serve alla mano o oltre lo zoom massimo della fotocamera
        val wideNow = plan.frameZoom < glancedFrom - 0.2
        glance.update(nowNs, mini.margin, (slot?.ts ?: 0L) - mini.wideTs, mini.away, speed, now, rushing, wideNow, allowed)
        if (glance.active) glancedUntilNs = nowNs + GLANCE_TAIL_NS
        if (glance.active == before) return
        if (glance.active) glancedFrom = plan.frameZoom
        model.rushing = rushing || glance.active
        onGlance?.invoke(glance.active)
    }

    /** L'immagine preparata è andata sullo schermo. */
    fun drawn() {
        drawnSignature = signature
    }

    /** Il fotogramma [ts] è arrivato, ma non si sa ancora dove va messo. */
    fun isWaiting(ts: Long): Boolean = slots.any { it.filled && it.ts == ts && !it.placed }

    private inline fun newest(test: (Slot) -> Boolean): Slot? {
        var best: Slot? = null
        for (s in slots) if (s.filled && test(s) && (best == null || s.ts > best.ts)) best = s
        return best
    }

    /** Immagine ferma e passaggi finiti: la scala vera riparte da quella dichiarata. */
    private fun settle(nowNs: Long) {
        learnTrip()
        learnTint()
        if (bridge.oldValid || comparison != null || nowNs < lastSettleNs + 100_000_000L) return
        lastSettleNs = nowNs
        if (!model.isIdle(nowNs) || newest { true }?.let { it.placed && it.ts >= watchUntil } != true) return
        if (model.drift == 0.0) {
            restZoom = plan.shownZoom
            return
        }
        restZoom = plan.shownZoom
        val d = model.settle()
        for (s in slots) s.shift -= d
        mini.rebase(d)
    }

    /** Un cambio di lente appena misurato: con che luce e colori si è partiti. */
    private class LensStep(val from: String, val to: String, val tone: DoubleArray, val ts: Long)
    private var lensStep: LensStep? = null

    /** La lente nuova si è assestata, e i confronti l'hanno seguita fin qui: si impara quanto la sua resa è diversa. */
    private fun learnTint() {
        val c = lensStep ?: return
        val s = newest { it.placed } ?: return
        if (rushing || s.label != c.to || s.ts - c.ts > TINT_LATEST_NS) lensStep = null
        else if (s.ts - c.ts >= TINT_NS) {
            lensStep = null
            memory.learnTint(c.from, c.to, DoubleArray(3) { s.tone[it] - c.tone[it] }, System.nanoTime())
        }
    }

    /** Arrivati a un pulsante, e con la stessa vista da qualche fotogramma: si impara di quanto il dichiarato sbagliava. */
    private fun learnTrip() {
        val t = trip ?: return
        val s = newest { it.placed } ?: return
        if (s.ts == tripTs) return
        tripTs = s.ts
        if (abs(s.zoom - t[1]) > 0.01 || s.view != tripView) {
            tripView = s.view
            tripFrames = 0
        } else if (++tripFrames == 6) {
            trip = null
            memory.learnScale(t[0], t[1], s.shift - t[2])
        }
    }

    private var tripTs = 0L
    /** Zoom (ln, dichiarato) a cui ci si è fermati l'ultima volta: la scala vera riparte da lì. */
    private var restZoom = Double.NaN
    private var tripView = -1
    private var tripFrames = 0
    private var lastSettleNs = 0L

    /**
     * La fotocamera non dice con quale zoom riprende: da qui in poi lo si riconosce dalle immagini. [zoom] (ln) = quello di
     * adesso; quelli che si chiedono vanno annunciati con [ask]. Vedi [ZoomGuess].
     */
    fun guess(zoom: Double) = guess.start(zoom)

    val guesses: Boolean get() = guess.active

    /** Si è chiesto alla fotocamera un altro zoom (ln). */
    fun ask(zoom: Double, nowNs: Long) = guess.ask(zoom, nowNs)

    /** Dà uno zoom ai fotogrammi appena arrivati, in ordine; se non è certo avvia il confronto che lo dirà. */
    private fun identify(nowNs: Long) {
        while (true) {
            var s: Slot? = null
            var waiting = 0
            for (q in slots) if (q.filled && !q.known) {
                waiting++
                if (s == null || q.ts < s.ts) s = q
            }
            val fresh = s ?: return
            if (waiting > 1 && guess.waiting) {
                // Telefono lento: arrivano più in fretta di quanto si riesca a guardarle. Conta l'ultima
                fresh.filled = false
                continue
            }
            val candidates = guess.candidates(fresh.arrivedNs)
            val old = newest { it.placed && it.ts < fresh.ts } ?: look.slot?.takeIf { it.placed && it !== fresh }
            if (candidates.size > 1 && old != null) return suppose(fresh, old, candidates, emptyList(), nowNs)
            name(fresh, candidates.first(), sure = false, Float.NaN, nowNs)
        }
    }

    /** Suppone che lo zoom sia il primo di [candidates] e avvia il confronto per vedere se è vero. */
    private fun suppose(fresh: Slot, old: Slot, candidates: List<Double>, tries: List<ZoomGuess.Try>, nowNs: Long) {
        fresh.zoom = candidates.first()
        val crossing = zoneOf(fresh.zoom) != zoneOf(old.zoom) || fresh.ts < crossingUntil
        comparison = Comparison(fresh, old, nowNs, crossing).also {
            it.others = candidates.drop(1)
            it.tries = tries
        }
    }

    private fun name(s: Slot, zoom: Double, sure: Boolean, likeness: Float, nowNs: Long) {
        model.onFrameResult(s.ts, exp(zoom).toFloat(), null, nowNs)
        s.zoom = zoom
        s.known = true
        if (guess.settle(s.arrivedNs, zoom, sure, likeness)) onZoomSeen?.invoke(zoom)
    }

    /**
     * Esito di un confronto fatto per capire lo zoom. Se quello supposto è giusto il fotogramma si mette al suo posto come
     * tutti gli altri, altrimenti si prova il prossimo; finiti anche quelli si sceglie il più probabile. Ritorna false se
     * il fotogramma non è ancora pronto, o se si è rinunciato a mostrarlo.
     */
    private fun settleGuess(c: Comparison, m: LensAligner.Match?, others: List<Double>): Boolean {
        val fresh = c.fresh
        val old = c.old ?: return true
        val fits = when {
            m == null || !m.found -> false
            // Combacia, ma non si riesce a misurare l'ingrandimento: vale solo se le possibilità sono ben diverse
            m.scaleError >= SURE_SCALE -> others.all { abs(it - fresh.zoom) > 0.10 }
            else -> {
                val real = fresh.zoom + ln(m.scale.toDouble()) * (if (c.narrowIsFresh) -1.0 else 1.0)
                others.all { abs(real - it) > abs(real - fresh.zoom) }
            }
        }
        val tries = c.tries + ZoomGuess.Try(fresh.zoom, m?.score ?: -2f)
        if (!fits && others.isNotEmpty()) {
            suppose(fresh, old, others, tries, placedAtNs)
            return false
        }
        val zoom = if (fits) fresh.zoom else guess.decide(fresh.arrivedNs, tries)
        if (zoom == null) {
            fresh.filled = false
            return false
        }
        name(fresh, zoom, fits, tries.firstOrNull { it.zoom == zoom }?.likeness ?: Float.NaN, placedAtNs)
        if (zoneOf(zoom) != zoneOf(old.zoom)) {
            crossingUntil = fresh.ts + CROSSING_NS
            crossingSeen = false
        }
        if (abs(zoom - old.zoom) > SCALE_NOISE) watchUntil = max(watchUntil, fresh.ts + WATCH_NS)
        return true
    }

    /** Prende i dati dei fotogrammi arrivati e, in ordine di tempo, decide dove va messo ognuno. */
    private fun place(nowNs: Long) {
        placedAtNs = nowNs
        if (guesses) {
            // Capire lo zoom viene prima dei confronti per la miniatura
            if (guess.waiting && comparison?.aside == true) comparison = null
            if (!guess.waiting || comparison == null) identify(nowNs)
        }
        for (s in slots) if (s.filled && !s.known && model.isResolved(s.ts)) {
            s.zoom = model.zoomLogOf(s.ts)
            s.lens = model.lensOf(s.ts)
            s.known = true
            s.lens?.let { if (declared.size < 8) declared.add(it) }
        }
        val rush = rushing
        // In corsa non si confronta e non si aspetta: il fotogramma che lo stava facendo si mostra come gli altri, qui sotto.
        // Resta solo il confronto che serve a capire con quale zoom è stato ripreso
        if (rush && comparison?.let { !it.aside && it.others == null } == true) comparison = null
        comparison?.let {
            val late = nowNs - it.askedNs > (if (it.leap != null) LEAP_TIMEOUT_NS else if (it.crossing) CROSSING_TIMEOUT_NS else COMPARE_TIMEOUT_NS)
            if (it.aside) {
                if (nowNs - it.askedNs > ASIDE_TIMEOUT_NS) comparison = null
                // Tenendo ferma l'immagine il confronto con quella ampia va portato a termine: il fotogramma nuovo aspetta un attimo
                else if (holding && !rush && it.old == null && !late) return
            } else if (late) conclude(it, null) else return
        }
        while (true) {
            var s: Slot? = null
            var waiting = 0
            for (q in slots) if (q.filled && q.known && !q.placed) {
                waiting++
                if (s == null || q.ts < s.ts) s = q
            }
            val fresh = s ?: return
            val old = newest { it.placed && it.ts < fresh.ts } ?: look.slot?.takeIf { it.placed && it !== fresh }
            if (old == null) {
                fresh.shift = model.holdDrift()
                fresh.x = 0.0
                fresh.y = 0.0
                fresh.tone.fill(0.0)
                fresh.view = ++views
                fresh.label = labelFor(fresh)
                fresh.placed = true
                keep(fresh, moving = false)
                continue
            }
            if (fresh.ts < old.ts) {
                // Più vecchio di quello già mostrato: non serve più
                fresh.filled = false
                continue
            }
            val otherLens = fresh.lens != null && old.lens != null && fresh.lens != old.lens
            // Uno zoom chiesto da noi per il riquadro: la lente è la stessa, non c'è niente da scoprire né da raccordare
            val ours = !otherLens && (glance.active || nowNs < glancedUntilNs) && model.isSteady(nowNs)
            if (ours) Unit else if (abs(fresh.zoom - old.zoom) > SCALE_NOISE) {
                // L'ultima immagine prima di allontanarsi da uno zoom ampio è la più fresca che si avrà
                if (old.ts != keptTs) keep(old, moving = true)
                watchUntil = max(watchUntil, fresh.ts + WATCH_NS)
            } else if (otherLens) watchUntil = max(watchUntil, fresh.ts + WATCH_NS)
            if (zoneOf(fresh.zoom) != zoneOf(old.zoom)) {
                crossingUntil = fresh.ts + CROSSING_NS
                crossingSeen = false
            }
            // Con una lente sola, e lo stesso zoom di prima, non c'è niente da scoprire
            val certain = model.lensStarts.isEmpty() && !otherLens && abs(fresh.zoom - old.zoom) <= SCALE_NOISE
            val rest = resting(nowNs)
            val same = !otherLens && abs(fresh.zoom - old.zoom) <= SCALE_NOISE
            // Il telefono dice quale lente riprende, ed è quella di prima: il fotogramma va subito accanto all'altro. Quanto si è mosso
            // e quanto è cambiata la luce lo dice un confronto fatto intanto, senza trattenerlo
            val told = !holding && !guesses && fresh.lens != null && fresh.lens == old.lens && tells(fresh.lens!!)
            if (otherLens && !holding && !guesses && !rush && !rest && tells(fresh.lens!!)) {
                val name = labelFor(fresh)
                if (entering != name) {
                    entering = name
                    enteringTs = fresh.ts
                    enteringNs = nowNs
                    enteringOdd = false
                }
                val leap = memory.leap(old.label, name, System.nanoTime())
                // Andando e tornando di corsa una vista è un francobollo dentro l'altra: a guardarle non si capisce niente, e intanto il
                // mirino starebbe fermo. Lo stesso se la si sta già guardando da un po'
                val small = abs(fresh.zoom - old.zoom) > ENTER_REACH
                if (small || nowNs - enteringNs > ENTER_PATIENCE_NS) {
                    // Sullo schermo però c'è lo sfondo, largo quanto lui: il fotogramma si mette dove dice lo sfondo, e con la sua luce
                    val on = if (small && backedNs != 0L) mini.entry(fresh.ts, fresh.zoom + old.shift + (leap?.get(0) ?: 0.0), BACK_LONGER_NS) else -1
                    if (on >= 0) {
                        guessLeap(fresh, old, leap)
                        comparison = Comparison(fresh, null, nowNs, crossing = true).also {
                            it.place = on
                            it.from = old
                        }
                        return
                    }
                    if (leap == null) {
                        conclude(Comparison(fresh, old, nowNs, crossing = true), null)
                        continue
                    }
                    leapTo(fresh, old, leap)
                    if (!small) {
                        comparison = Comparison(fresh, old, nowNs, crossing = true, aside = true).also { it.track = true }
                    }
                    continue
                }
                // Passaggio già fatto altre volte: si sa dove va messa la lente nuova. Ma appena accesa può riprendere ancora con un
                // altro ingrandimento, e si vedrebbe doppio: prima di mostrarla la si guarda. Se la risposta tarda, vale ciò che si sapeva
                comparison = Comparison(fresh, old, nowNs, crossing = true).also {
                    it.entrance = true
                    it.leap = leap
                }
                return
            }
            if (holding && same && !rush && !rest && model.isFed() && (fresh.ts >= watchUntil || certain)) {
                if (waiting > 2 && fresh !== look.slot) {
                    fresh.filled = false
                    continue
                }
                comparison = steadily(fresh, old, nowNs)
                return
            }
            if (told || fresh.ts >= watchUntil || certain || rush || rest || !model.isFed()) {
                fresh.follow(old)
                // A zoom fermo il mirino deve finire esattamente sull'immagine della fotocamera, comunque sia andata la corsa
                model.onMeasured(fresh.zoom, fresh.shift)
                // Passaggio tra due lenti che il telefono ha raccordato da sé: non si è visto, ma ormai è avvenuto
                if (rush || rest || (fresh.ts > crossingUntil && !named)) fresh.label = labelFor(fresh)
                fresh.placed = true
                if (motionTrust > -0.5 && motion.moved(old.ts, fresh.ts, moved)) {
                    fresh.x += moved[0] * motionGain
                    fresh.y += moved[1] * motionGain
                    // In corsa non si confronta: le immagini larghe restano buone finché il sensore sa dire dove sono
                    if (rush && keepsWide && motionTrust > -0.2) mini.believe(ts = fresh.ts)
                }
                if (waiting == 1 && comparison == null && !rest && !guesses) {
                    if (told && !rush && fresh.ts < watchUntil) track(fresh, old, nowNs)
                    else if (!films && !holding && pan.travelling && (!rush || weighed < 6) && nowNs - weighedNs > (if (weighed < 6) 70_000_000L else 500_000_000L)) {
                        // Per scorrere con il sensore bisogna sapere quanto dice il vero: ogni tanto, spostandosi, lo si chiede alle immagini
                        weighedNs = nowNs
                        track(fresh, old, nowNs)
                    }
                }
                if (keepsWide) {
                    keep(fresh, moving = glance.active)
                    if (comparison == null) {
                        if (showsMiniature) lookAround(fresh, old, nowNs) else if (!rush) checkBack(fresh, nowNs)
                    }
                }
                continue
            }
            // Più fotogrammi di quanti se ne riesca a confrontare: si guarda il più recente
            if (waiting > 2 && fresh !== look.slot) {
                fresh.filled = false
                continue
            }
            comparison = Comparison(fresh, old, nowNs, fresh.ts < crossingUntil)
            return
        }
    }

    /** [fresh] è della stessa lente di [old] ed è già al suo posto: intanto si misura di quanto luce e posizione sono cambiate. */
    private fun track(fresh: Slot, old: Slot, nowNs: Long) {
        // Sempre dall'ultimo misurato: da un fotogramma all'altro si perderebbe ciò che è successo in mezzo
        val from = sure?.takeIf { it.filled && it.placed && it.ts == sureTs && it.view == fresh.view && it !== fresh } ?: old
        comparison = Comparison(fresh, from, nowNs, crossing = false, aside = true).also { it.track = true }
    }

    /** La lente che sta entrando, e da quando arrivano i suoi fotogrammi. */
    private var entering = ""
    private var enteringTs = 0L
    private var enteringNs = 0L
    private var enteringOdd = false
    /** Da quale fotogramma riprende la lente in uso. */
    private var enteredTs = 0L
    /** Fotogrammi di una lente appena accesa scartati perché il loro ingrandimento non era quello dichiarato. */
    @Volatile var oddFrames = 0
        private set

    /** Dove dovrebbe stare un fotogramma di un'altra lente: accanto a [old], più ciò che ha fatto la mano e ciò che si sa delle due lenti. */
    private fun guessLeap(fresh: Slot, old: Slot, leap: DoubleArray?) {
        fresh.follow(old)
        if (motionTrust > -0.5 && motion.moved(old.ts, fresh.ts, moved)) {
            fresh.x += moved[0] * motionGain
            fresh.y += moved[1] * motionGain
        }
        if (leap == null) return
        fresh.shift += leap[0]
        fresh.x += leap[1]
        fresh.y += leap[2]
        fresh.lensX += leap[1]
        fresh.lensY += leap[2]
    }

    /**
     * Esito del confronto con lo sfondo. Tornando di corsa da 30x a 0,5x il primo fotogramma largo non si può confrontare con quello di
     * prima, che dentro ci sta venti volte: messo a memoria non combaciava con ciò che si vedeva, e arrivava doppio e con un'altra luce.
     */
    private fun enterOnBack(c: Comparison, m: LensAligner.Match?) {
        val fresh = c.fresh
        val old = c.from ?: return
        if (!old.filled) return
        val tone = mini.toneAt(c.place)
        val light = if (m == null || tone == null || !(m.found || m.light)) null else {
            val step = DoubleArray(3) { k -> ln((m.narrowRgb[k] + 4.0) / (m.wideRgb[k] + 4.0)) }
            val even = step.average()
            DoubleArray(3) { k -> tone[k] + even + (step[k] - even).coerceIn(-0.10, 0.10) }
        }
        if (m == null || !m.found) {
            unclear++
            val leap = memory.leap(old.label, labelFor(fresh), System.nanoTime())
            if (leap != null) leapTo(fresh, old, leap) else conclude(Comparison(fresh, old, c.askedNs, crossing = true), null)
        } else {
            compared++
            lensAligned++
            val field = exp(-c.windowLog)
            fresh.x -= m.shiftX * field
            fresh.y -= m.shiftY * field
            if (m.scaleError < SURE_SCALE) fresh.shift -= ln(m.scale.toDouble()).coerceIn(-MAX_SHIFT_STEP, MAX_SHIFT_STEP)
            // Ciò che ha fatto la mano si vede subito, ciò che hanno di diverso le due lenti si raccorda
            val turned = motionTrust > -0.5 && motion.moved(old.ts, fresh.ts, moved)
            fresh.lensX = old.lensX + fresh.x - old.x - (if (turned) moved[0] * motionGain else 0.0)
            fresh.lensY = old.lensY + fresh.y - old.y - (if (turned) moved[1] * motionGain else 0.0)
            fresh.placed = true
            fresh.seen = true
            enter(fresh)
            sure = fresh
            sureTs = fresh.ts
            model.onMeasured(fresh.zoom, fresh.shift)
            onCrossing(
                "%.1fx sullo sfondo: scala %+.1f%% spostata %+.1f%% %+.1f%% luce %+.0f%% (%.2f)".format(
                    java.util.Locale.US, exp(fresh.zoom), (m.scale - 1) * 100, m.shiftX * 100, m.shiftY * 100,
                    if (light == null || tone == null) 0.0 else (exp(light.average() - tone.average()) - 1) * 100, m.score
                )
            )
        }
        if (light != null && m != null) for (k in 0..2) {
            fresh.tone[k] = light[k]
            fresh.level[k] = m.narrowRgb[k] / 255.0
        }
        if (m != null && m.found) keep(fresh, moving = true)
    }

    /** È entrata un'altra lente, e di quanto è spostata si sa già: [leap] = scala (ln), x, y. */
    private fun leapTo(fresh: Slot, old: Slot, leap: DoubleArray) {
        guessLeap(fresh, old, leap)
        fresh.placed = true
        enter(fresh)
        lensStep = LensStep(old.label, fresh.label, old.tone.copyOf(), fresh.ts)
        model.onMeasured(fresh.zoom, fresh.shift)
        keep(fresh, moving = true)
    }

    /** Esito di [track] o di [leapTo]: di quanto la previsione sbagliava. Chi è già sullo schermo ci arriva piano, gli altri subito. */
    private fun settleTrack(c: Comparison, m: LensAligner.Match?) {
        val fresh = c.fresh
        val old = c.old ?: return
        if (!fresh.placed || !old.filled) return
        if (m == null || (!m.found && !m.light)) {
            unclear++
            if (c.crossing) onCrossing("%.1fx non confrontabile".format(java.util.Locale.US, exp(fresh.zoom)))
            return
        }
        compared++
        val sign = if (c.narrowIsFresh) -1.0 else 1.0
        val unit = exp(-c.windowLog) * sign
        val ratio = lightStep(m, c)
        val tone = DoubleArray(3) { old.tone[it] + ratio[it] - fresh.tone[it] }
        var shift = 0.0
        var dx = 0.0
        var dy = 0.0
        var lensX = 0.0
        var lensY = 0.0
        if (m.found) {
            if (m.scaleError < SURE_SCALE) {
                val step = (ln(m.scale.toDouble()) * sign).coerceIn(-MAX_SHIFT_STEP, MAX_SHIFT_STEP)
                shift = old.shift + step - fresh.shift
                if (abs(shift) < (if (c.crossing) SCALE_NOISE else TRACK_NOISE)) shift = 0.0
                if (c.crossing && m.whole) memory.learnStep(old.label, fresh.label, step)
            }
            val moveX = m.shiftX * unit
            val moveY = m.shiftY * unit
            dx = old.x + moveX - fresh.x
            dy = old.y + moveY - fresh.y
            val turned = motion.moved(old.ts, fresh.ts, moved)
            if (c.crossing) {
                val handX = if (turned && motionTrust > -0.5) moved[0] * motionGain else 0.0
                val handY = if (turned && motionTrust > -0.5) moved[1] * motionGain else 0.0
                lensX = moveX - handX - (fresh.lensX - old.lensX)
                lensY = moveY - handY - (fresh.lensY - old.lensY)
                lensAligned++
                if (m.whole) memory.learn(old.label, fresh.label, moveX - handX, moveY - handY, System.nanoTime())
                onCrossing(
                    "%.1fx scala %+.1f%% spostata %+.0f%% %+.0f%% luce %+.0f%% (%.2f), prevista entro %.1f%%".format(
                        java.util.Locale.US, exp(fresh.zoom), (exp(fresh.shift + shift - old.shift) - 1) * 100, moveX * exp(c.windowLog) * 100,
                        moveY * exp(c.windowLog) * 100, (exp(ratio[1]) - 1) * 100, m.score,
                        max(abs(shift), max(abs(lensX), abs(lensY)) * exp(c.windowLog)) * 100
                    )
                )
            } else if (turned) weigh(moveX, moveY, exp(-c.windowLog))
        }
        for (s in slots) if (s.filled && s.placed && s.ts >= fresh.ts && s.view == fresh.view) {
            s.shift += shift
            s.x += dx
            s.y += dy
            s.lensX += lensX
            s.lensY += lensY
            for (k in 0..2) s.tone[k] += tone[k]
        }
        fresh.seen = true
        sure = fresh
        sureTs = fresh.ts
        for (scene in scenes) {
            val on = scene.look.slot ?: continue
            if (on.view != fresh.view || on.ts < fresh.ts) continue
            scene.slackLog = (scene.slackLog + shift).coerceIn(-0.05, 0.05)
            for (k in 0..2) scene.slackTone[k] = (scene.slackTone[k] + tone[k] * scene.bridge.lightLeft).coerceIn(-0.25, 0.25)
            if (scene.bridge.oldValid && (lensX != 0.0 || lensY != 0.0)) scene.bridge.retarget(lensX, lensY)
        }
        newest { it.placed && it.view == fresh.view }?.let { model.onMeasured(it.zoom, it.shift) }
    }

    /** L'immagine si tiene ferma: dove sta adesso, in [fresh], ciò che si vede? [old] = l'ultimo fotogramma messo a posto. */
    private fun steadily(fresh: Slot, old: Slot, nowNs: Long): Comparison {
        val a = anchor?.takeIf {
            it.filled && it.placed && it.ts == anchorTs && it !== fresh && it.view == old.view &&
                abs(it.zoom - fresh.zoom) <= SCALE_NOISE && fresh.ts - it.ts < ANCHOR_OLD_NS
        }
        val from = a ?: old
        anchor = from
        anchorTs = from.ts
        return Comparison(fresh, from, nowNs, crossing = false).also {
            it.steady = true
            it.guessX = old.x
            it.guessY = old.y
            if (motionTrust > 0.2 && motion.moved(old.ts, fresh.ts, moved)) {
                it.guessX += moved[0] * motionGain
                it.guessY += moved[1] * motionGain
            }
        }
    }

    /** Esito di [steadily]: il fotogramma va dove dice l'immagine; se non si capisce, dove dice il sensore. */
    private fun settleSteady(c: Comparison, m: LensAligner.Match?) {
        val fresh = c.fresh
        val last = newest { it.placed && it.ts < fresh.ts } ?: look.slot?.takeIf { it.placed && it !== fresh } ?: c.old ?: return
        val seen = m != null && m.found
        val step = if (seen && m!!.scaleError < SURE_SCALE) ln(m.scale.toDouble()) else 0.0
        if (abs(step) > SCALE_JUMP) {
            // Il telefono ha cambiato lente o modo di riprendere da solo, a zoom fermo: lo si guarda per intero
            anchor = null
            comparison = Comparison(fresh, last, placedAtNs, crossing = false)
            return
        }
        fresh.follow(last)
        fresh.placed = true
        fresh.x = c.guessX
        fresh.y = c.guessY
        if (seen) {
            compared++
            fresh.x -= m!!.shiftX * c.field
            fresh.y -= m.shiftY * c.field
            fresh.seen = true
            val ratio = lightStep(m, c)
            val from = c.old
            if (from != null) for (k in 0..2) fresh.tone[k] = from.tone[k] + ratio[k]
            if ((0..2).maxOf { abs(fresh.tone[it] - last.tone[it]) } > TONE_JUMP) fresh.view = ++views
            if (motion.moved(last.ts, fresh.ts, moved)) weigh(fresh.x - last.x, fresh.y - last.y, c.field)
        } else {
            unclear++
        }
        val from = c.old
        // Ci si è spostati parecchio: da qui in poi il riferimento è questo
        if (from == null || (seen && hypot(fresh.x - from.x, fresh.y - from.y) > ANCHOR_REACH * c.field)) {
            anchor = fresh
            anchorTs = fresh.ts
        }
        model.onMeasured(fresh.zoom, fresh.shift)
        if (keepsWide) keep(fresh, moving = glance.active)
        if (keepsWide && seen) {
            if (showsMiniature) anchorWide(fresh, placedAtNs) else checkBack(fresh, placedAtNs)
        }
    }

    /** Se il fotogramma è ampio si mette da parte per la miniatura. */
    private fun keep(s: Slot, moving: Boolean) {
        if (!keepsWide || !mini.wants(s.zoom)) return
        keptTs = s.ts
        finishNudge()
        mini.offer(
            s.picture.texture, width, height, s.ts, s.zoom, s.zoom + s.shift, s.x, s.y, s.tone, moving, s.lens?.takeIf { toldLens(it) }, whiteOf(s),
            shown = if (backedNs != 0L) look.back else 0, young = s.ts - enteredTs in 0L..YOUNG_LENS_NS
        ) { w, h ->
            picture(w, h).let { intArrayOf(it.texture, it.fbo) }
        }
    }

    /** A zoom fermo, con la miniatura sullo schermo: segue i movimenti confrontando le immagini, senza farle aspettare. */
    private fun lookAround(fresh: Slot, last: Slot, nowNs: Long) {
        // Nei video il confronto si fa sul posto: uno ogni tanto basta, in mezzo c'è il sensore
        if ((worker == null && nowNs - lastLookNs < 90_000_000L) || resting(nowNs)) return
        lastLookNs = nowNs
        // In mezzo si segue il movimento da un fotogramma all'altro
        if (anchorWide(fresh, nowNs)) return
        val seen = newest { it.placed && it.seen && it.ts < fresh.ts } ?: last
        comparison = Comparison(fresh, seen, nowNs, crossing = false, aside = true)
    }

    private var fingerWasDown = false
    private var lastBackNs = 0L

    /**
     * A zoom fermo, ogni tanto, si controlla dove si è nelle immagini larghe viste prima: così chi torna indietro di colpo trova lo
     * sfondo pronto, e che combacia. Appena un dito arriva sui comandi dello zoom si controlla subito, prima che si muova.
     */
    private fun checkBack(fresh: Slot, nowNs: Long) {
        val down = model.held
        val now = down && !fingerWasDown
        fingerWasDown = down
        if (guesses || resting(nowNs) || (!now && nowNs - lastBackNs < (if (down) 60_000_000L else BACK_CHECK_NS))) return
        val place = mini.stale(fresh.ts, fresh.zoom + fresh.shift, if (down) 150_000_000L else BACK_CHECK_NS)
        if (place < 0) return
        lastBackNs = nowNs
        comparison = Comparison(fresh, null, nowNs, crossing = false, aside = true).also { it.place = place }
    }

    /**
     * Controlla dove si trova [fresh] in una delle immagini attorno alla miniatura: appena aperta tutte, una dopo l'altra, poi
     * una ogni tanto. False se non è il momento.
     */
    private fun anchorWide(fresh: Slot, nowNs: Long): Boolean {
        val count = mini.count
        val pause = if (anchors < count) 0L else ANCHOR_NS
        if (count == 0 || anchoredLast || nowNs - lastAnchorNs <= pause) {
            anchoredLast = false
            return false
        }
        lastAnchorNs = nowNs
        anchoredLast = true
        comparison = Comparison(fresh, null, nowNs, crossing = false, aside = true).also { it.turn = anchors++ % count }
        return true
    }

    /** Su questo telefono rileggere le immagini è lento e l'ultima lettura è appena finita. Nei video non si può aspettare. */
    private fun resting(nowNs: Long): Boolean =
        worker != null && readNs > SLOW_READ_NS && nowNs - lastReadNs < (readNs * SLOW_READ_REST).toLong()

    /** Mette a posto subito i fotogrammi arrivati. Serve solo senza un thread di lavoro. */
    fun placeNow(nowNs: Long) {
        if (slots.isEmpty()) return
        place(nowNs)
        compare(nowNs)
    }

    /**
     * Da chiamare quando c'è tempo, dopo aver disegnato: prepara le miniature del confronto in attesa e lo avvia. Senza
     * un thread di lavoro lo fa sul posto, fino all'ultimo fotogramma arrivato. Se poi [awaitsPixels] si ripassa con
     * [collect].
     */
    fun compare(nowNs: Long) {
        while (true) {
            val c = comparison ?: return
            if (c.started) return
            c.started = true
            try {
                start(c)
            } catch (_: Throwable) {
                conclude(c, null)
            }
            if (worker != null || comparison === c) return
            place(nowNs)
        }
    }

    private fun start(c: Comparison) {
        if (aligner == null) return conclude(c, null)
        val old = c.old
        if (c.steady && old != null) {
            val log = c.fresh.zoom + old.shift
            val whole = exp(-log)
            c.field = min(HOLD_WHOLE * whole, HOLD_WINDOW * exp(-plan.shownLog))
            c.windowLog = -ln(c.field)
            val free = (whole - c.field) / 2.0
            // Il centro di ciò che si vede, dove dovrebbe trovarsi nel fotogramma nuovo; nel riferimento sta un po' più in là
            val shown = look.slot ?: c.fresh
            val x = (look.x + c.guessX - shown.x).coerceIn(-free, free)
            val y = (look.y + c.guessY - shown.y).coerceIn(-free, free)
            val span = (c.field / whole).toFloat()
            thumbnails(
                c.fresh, old.picture.texture, span * LensAligner.CANVAS,
                (0.5 + (x + old.x - c.guessX) / whole).toFloat(), (0.5 + (y + old.y - c.guessY) / whole).toFloat(),
                span, (0.5 + x / whole).toFloat(), (0.5 + y / whole).toFloat()
            )
        } else if (old != null) {
            val freshLog = c.fresh.zoom + old.shift
            val oldLog = old.zoom + old.shift
            c.narrowIsFresh = freshLog >= oldLog
            c.windowLog = max(freshLog, oldLog)
            val span = exp(min(freshLog, oldLog) - c.windowLog) * LensAligner.CANVAS
            thumbnails(
                if (c.narrowIsFresh) c.fresh else old, (if (c.narrowIsFresh) old else c.fresh).picture.texture, span.toFloat(), 0.5f, 0.5f
            )
        } else {
            // La parte dell'immagine ampia in cui il fotogramma dovrebbe trovarsi
            val ref = (if (c.place >= 0) mini.referenceAt(c.place) else mini.reference(c.turn)) ?: return conclude(c, null)
            c.index = ref[0].toInt()
            c.windowLog = c.fresh.zoom + c.fresh.shift
            val zoom = exp(ref[2])
            thumbnails(
                c.fresh, ref[1].toInt(), (exp(ref[2] - c.windowLog) * LensAligner.CANVAS).toFloat(),
                (0.5 + (ref[3] - c.fresh.x) * zoom).toFloat(), (0.5 + (ref[4] - c.fresh.y) * zoom).toFloat()
            )
        }
        if (readsLater && askPixels()) {
            reading = c
            return
        }
        match(c, readPixels())
    }

    /** Ritira la rilettura chiesta da [compare], se è pronta, e avvia il confronto. False se bisogna ripassare. */
    fun collect(): Boolean {
        val c = reading ?: return true
        if (comparison !== c) {
            dropReading()
            return true
        }
        val state = GLES30.glClientWaitSync(readFence, 0, 0L)
        if (state == GLES30.GL_TIMEOUT_EXPIRED) return false
        val pixels = if (state == GLES30.GL_WAIT_FAILED) null else takePixels()
        dropReading()
        if (pixels != null) {
            match(c, pixels)
        } else {
            readsLater = false
            conclude(c, null)
        }
        return true
    }

    private fun match(c: Comparison, pixels: Pair<ByteArray, ByteArray>) {
        val a = aligner ?: return conclude(c, null)
        val (narrow, wide) = pixels
        val born = generation
        val job = Runnable {
            val m = try {
                a.match(narrow, wide, far = !c.steady, fine = c.steady)
            } catch (_: Throwable) {
                null
            }
            val finish = Runnable {
                if (born == generation && comparison === c) {
                    noteAnswer(System.nanoTime() - c.askedNs)
                    conclude(c, m)
                }
            }
            if (worker != null) onAligned(finish) else finish.run()
        }
        if (worker != null) worker.execute(job) else job.run()
    }

    /** Quanto passa da quando si chiede un confronto a quando se ne ha l'esito: di solito e al massimo (ns). */
    @Volatile var answerNs = 0.0
        private set
    @Volatile var longestAnswerNs = 0L
        private set

    private fun noteAnswer(ns: Long) {
        if (ns !in 1L..1_000_000_000L) return
        answerNs = if (answerNs == 0.0) ns.toDouble() else answerNs + (ns - answerNs) * 0.05
        longestAnswerNs = max(longestAnswerNs, ns)
    }

    /** Il fotogramma si mette dove dice l'immagine, o accanto a quello prima se la scena non basta per capirlo. */
    private fun conclude(c: Comparison, match: LensAligner.Match?) {
        comparison = null
        val fresh = c.fresh
        if (!fresh.filled || fresh.ts != c.freshTs) return
        val supposed = fresh.zoom
        c.others?.let { if (!settleGuess(c, match, it)) return }
        // Deciso per uno zoom diverso da quello dell'ultimo confronto: di quel confronto non resta niente di buono
        val m = if (fresh.zoom == supposed) match else null
        if (c.entrance && fresh.ts - enteringTs < ODD_NS) {
            val step = if (m != null && m.found && m.scaleError < SURE_SCALE) ln(m.scale.toDouble()) * (if (c.narrowIsFresh) -1.0 else 1.0) else Double.NaN
            // Il confronto arriva fino al 15% di ingrandimento in più o in meno: se la scena ha dettagli e non combacia da nessuna parte è
            // quasi certamente quello. E se quello prima sbagliava e di questo non si sa, non ci si fida
            val odd = if (!step.isNaN()) abs(step - (c.leap?.get(0) ?: 0.0)) > (if (c.leap != null) ODD_SCALE else VERY_ODD_SCALE)
            else enteringOdd || (m != null && !m.found && m.rich)
            if (odd) {
                // Si resta sulla lente di prima ancora per un fotogramma
                enteringOdd = true
                fresh.filled = false
                oddFrames++
                return
            }
        }
        if (c.from != null) {
            if (fresh.ts - enteringTs < ODD_NS && m != null && !m.found && m.rich) {
                // Dettagli ne ha, ma nello sfondo non c'è: la lente appena accesa non è ancora pronta
                fresh.filled = false
                oddFrames++
                return
            }
            return enterOnBack(c, m)
        }
        c.leap?.let { leap ->
            leapTo(fresh, c.old ?: return, leap)
            return settleTrack(c, m)
        }
        if (c.track) return settleTrack(c, m)
        if (c.steady) return settleSteady(c, m)
        val old = c.old
        if (c.aside || old == null) {
            if (m != null && m.found) correct(fresh, old, m, c)
            else if (m != null && old == null) {
                if (m.light) mini.relight(c.index, toneOfWide(fresh, m))
                // Dove si è lo dicono intanto i fotogrammi inseguiti uno per uno, da 15x in su, o il sensore di movimento
                val followed = (holding && fresh.seen) || (motionTrust > -0.2 && motion.moved(fresh.ts - 50_000_000L, fresh.ts, moved))
                if (m.weak && followed) mini.believe(c.index, fresh.ts)
            }
            return
        }
        val turned = motion.moved(old.ts, fresh.ts, moved)
        fresh.follow(old)
        fresh.placed = true
        compared++
        val scaleIsKnown = m != null && m.found && m.scaleError < SURE_SCALE
        // Con una misura mancante non si può dire di quanto il dichiarato sbagliava: meglio tenersi ciò che si sapeva
        if (!scaleIsKnown) trip = null
        val otherLens = fresh.lens != null && old.lens != null && fresh.lens != old.lens
        val crossedNow = zoneOf(fresh.zoom) != zoneOf(old.zoom)
        var changed = otherLens
        if (m != null && m.found) {
            val sign = if (c.narrowIsFresh) -1.0 else 1.0
            val unit = exp(-c.windowLog) * sign
            var step = if (scaleIsKnown) (ln(m.scale.toDouble()) * sign).coerceIn(-MAX_SHIFT_STEP, MAX_SHIFT_STEP) else 0.0
            if (abs(step) < SCALE_NOISE) step = 0.0
            var moveX = m.shiftX * unit
            var moveY = m.shiftY * unit
            // Il movimento della mano non è un cambio di lente: si toglie, se il sensore è d'accordo con le immagini e se
            // toglierlo spiega davvero ciò che si è visto (con la stabilizzazione l'immagine può essere rimasta ferma)
            var handX = 0.0
            var handY = 0.0
            if (turned && motionTrust > 0.2) {
                val hx = moved[0] * motionGain
                val hy = moved[1] * motionGain
                if (hypot(moveX - hx, moveY - hy) < hypot(moveX, moveY)) {
                    handX = hx
                    handY = hy
                }
            }
            val move = max(abs(moveX - handX), abs(moveY - handY)) * exp(c.windowLog)
            val ratio = lightStep(m, c)
            val tone = ratio.maxOf { abs(it) }
            val far = move > max(MOVE_JUMP, usualMove * 4)
            // Uno spostamento e nient'altro è la mano: cambiando lente cambiano anche la scala o la luce
            val slid = far && !otherLens && abs(step) < SCALE_JUMP && tone < TONE_JUMP * 2
            if (slid) handUntilNs = placedAtNs + 200_000_000L
            // Appena passati in un'altra fascia di zoom bastano indizi più piccoli, ma uno spostamento da solo conta una volta
            // sola: le altre è la mano
            val crossed = c.crossing && !slid && (abs(step) > SCALE_JUMP_CROSSING || tone > TONE_JUMP ||
                (!crossingSeen && move > max(MOVE_JUMP_CROSSING, usualMove * 3)))
            changed = changed || abs(step) > SCALE_JUMP || (far && !slid) || crossed
            if (changed && c.crossing) crossingSeen = true
            var guessed = changed && !m.whole
            if (guessed) {
                // Lungo un bordo solo non si vede di quanto ci si è spostati: lo si sa se un attimo fa è stato misurato
                memory.expected(old.label, labelFor(fresh), System.nanoTime())?.let { known ->
                    guessed = false
                    val a = m.alongX.toDouble()
                    val b = m.alongY.toDouble()
                    val w = width.toDouble()
                    val h = height.toDouble()
                    // La direzione che si vede è in pixel: il resto si prende dalla memoria
                    val missing = -b * (known[0] * w) + a * (known[1] * h)
                    moveX += -b * missing / w
                    moveY += a * missing / h
                }
            }
            fresh.shift = old.shift + step
            fresh.x = old.x + moveX
            fresh.y = old.y + moveY
            if (changed) {
                fresh.lensX = old.lensX + moveX - handX
                fresh.lensY = old.lensY + moveY - handY
            }
            fresh.seen = true
            fresh.doubtful = guessed
            for (k in 0..2) fresh.tone[k] = old.tone[k] + ratio[k]
            if (turned && !changed) weigh(moveX, moveY, exp(-c.windowLog))
            if (changed) {
                enter(fresh)
                lensAligned++
                if (old.label != fresh.label) lensStep = LensStep(old.label, fresh.label, old.tone.copyOf(), fresh.ts)
                if (old.label != fresh.label && m.whole) {
                    memory.learn(old.label, fresh.label, moveX - handX, moveY - handY, System.nanoTime())
                    if (otherLens && scaleIsKnown) memory.learnStep(old.label, fresh.label, step)
                }
                onCrossing(
                    "%.1fx scala %+.1f%% spostata %+.0f%% %+.0f%% luce %+.0f%% (%.2f)".format(
                        java.util.Locale.US, exp(fresh.zoom), (exp(step) - 1) * 100, moveX * exp(c.windowLog) * 100,
                        moveY * exp(c.windowLog) * 100, (exp(ratio[1]) - 1) * 100, m.score
                    )
                )
            } else {
                // Stessa inquadratura, ma di colpo più chiara o più scura: anche la luce si raccorda
                if (tone > TONE_JUMP) fresh.view = ++views
                usualMove += (min(move, 0.06) - usualMove) * 0.2
            }
        } else {
            unclear++
            if (m != null && m.light) {
                // Un muro, il cielo, il buio: dove si è non si capisce, ma se è cambiata la luce sì
                val ratio = lightStep(m, c)
                for (k in 0..2) fresh.tone[k] += ratio[k]
                if (ratio.maxOf { abs(it) } > TONE_JUMP) fresh.view = ++views
            }
            if (turned && motionTrust > -0.5 && !otherLens) {
                fresh.x += moved[0] * motionGain
                fresh.y += moved[1] * motionGain
            }
            if (changed || crossedNow) {
                // Troppo buio o uniforme per confrontare: si usa ciò che si è imparato le altre volte, se c'è
                val from = old.label
                enter(fresh)
                fresh.doubtful = true
                if (m != null && !m.light) {
                    // Le due viste riprendono quasi la stessa cosa: una differenza di luce non troppo grande è della lente, e va
                    // raccordata anche se non si sa di quanto ci si è spostati. Altrimenti si vedrebbe un lampo
                    val ratio = lightStep(m, c)
                    if (ratio.all { abs(it) < ROUGH_TONE }) for (k in 0..2) fresh.tone[k] += ratio[k]
                }
                if (from != fresh.label) memory.expected(from, fresh.label, System.nanoTime())?.let {
                    fresh.x += it[0]
                    fresh.y += it[1]
                    fresh.lensX += it[0]
                    fresh.lensY += it[1]
                }
                onCrossing("%.1fx non confrontabile".format(java.util.Locale.US, exp(fresh.zoom)))
            }
        }
        model.onMeasured(fresh.zoom, fresh.shift)
        keep(fresh, moving = true)
    }

    /** Quanto è cambiata la luminosità dal fotogramma vecchio al nuovo, per rosso, verde e blu (ln). */
    private fun lightStep(m: LensAligner.Match, c: Comparison): DoubleArray {
        val from = if (c.narrowIsFresh) m.wideRgb else m.narrowRgb
        val to = if (c.narrowIsFresh) m.narrowRgb else m.wideRgb
        val step = DoubleArray(3) { k -> ln((to[k] + 4.0) / (from[k] + 4.0)) }
        for (k in 0..2) c.fresh.level[k] = to[k] / 255.0
        // La luce si crede sempre; la tinta solo se la zona in comune è abbastanza chiara. Nel buio bastano due livelli di
        // grana per far sembrare rossa o azzurra una lente, e quella tinta finirebbe su tutta l'immagine
        val light = step.average()
        var trust = (((from.sum() + to.sum()) / 6.0 - 14.0) / 46.0).coerceIn(0.0, 1.0)
        val old = c.old
        if (!films && old != null && old.lens == c.fresh.lens) {
            val a = whiteOf(old)
            val b = whiteOf(c.fresh)
            if (a != null && b != null) {
                // Stessa lente: se la tinta è cambiata è stato il bianco automatico, e a quello ci pensa già SteadyWhite
                if (trust > 0.3) {
                    white.judge(a, b, from, step[0] - step[1], step[2] - step[1])
                    memory.white = white.learned()
                }
                if (white.trusted) trust = 0.0
            }
        }
        return DoubleArray(3) { k -> light + ((step[k] - light) * trust).coerceIn(-0.10, 0.10) }
    }

    /** Luminosità dell'immagine ampia (ln), misurata confrontandola con [fresh]. */
    private fun toneOfWide(fresh: Slot, m: LensAligner.Match): DoubleArray =
        DoubleArray(3) { k -> fresh.tone[k] - ln((m.narrowRgb[k] + 4.0) / (m.wideRgb[k] + 4.0)) }

    /** Il sensore di rotazione dice [moved], le immagini [x], [y]: conta solo se il movimento è abbastanza grande. */
    private fun weigh(x: Double, y: Double, field: Double) {
        val a = hypot(x, y)
        val b = hypot(moved[0], moved[1])
        if (min(a, b) < 0.012 * field) return
        val same = (x * moved[0] + y * moved[1]) / (a * b)
        // Le prime misure contano di più: dopo due o tre spostamenti si sa già se ci si può fidare
        val k = max(0.08, 1.0 / (++weighed + 1))
        motionTrust += (same - motionTrust) * k
        if (b > 0.004 * field) motionGain += (((a / b) * same).coerceIn(0.0, 1.4) - motionGain) * k
        memory.motion = doubleArrayOf(motionTrust, motionGain)
    }

    /** Risultato di un confronto fatto per la miniatura: aggiusta la posizione stimata di questo fotogramma e dei seguenti. */
    private fun correct(fresh: Slot, old: Slot?, m: LensAligner.Match, c: Comparison) {
        val field = exp(-c.windowLog)
        if (old == null) {
            // Rispetto all'immagine ampia: si sposta il contorno, un po' per volta
            finishNudge()
            nudgeX = m.shiftX * field
            nudgeY = m.shiftY * field
            nudgeIndex = c.index
            // Se il cambio di lente non si era potuto misurare, anche l'ingrandimento del contorno può essere sbagliato
            val scale = ln(m.scale.toDouble())
            if (m.scaleError < SURE_SCALE && abs(scale) > 0.004) mini.nudge(c.index, 0.0, 0.0, scale * 0.5)
            mini.confirm(c.index, fresh.ts, toneOfWide(fresh, m))
            // Se il contorno non si vede non c'è niente da fare piano
            if (!showsMiniature) finishNudge()
            return
        }
        val sign = if (c.narrowIsFresh) -1.0 else 1.0
        val moveX = m.shiftX * field * sign
        val moveY = m.shiftY * field * sign
        if (motion.moved(old.ts, fresh.ts, moved)) weigh(moveX, moveY, field)
        val dx = old.x + moveX - fresh.x
        val dy = old.y + moveY - fresh.y
        val light = lightStep(m, c).also { for (k in 0..2) it[k] += old.tone[k] - fresh.tone[k] }
        for (s in slots) if (s.filled && s.placed && s.ts >= fresh.ts) {
            s.x += dx
            s.y += dy
            for (k in 0..2) s.tone[k] += light[k]
        }
        fresh.seen = true
    }

    /**
     * Disegna la miniatura nella superficie attiva, grande [w] x [h]. [matrix] come in [draw]; [custom] = programma con i
     * propri colori, già attivo.
     */
    fun drawMiniature(matrix: FloatArray, w: Int, h: Int, custom: ZoomMiniature.Pass? = null) {
        val slot = look.slot ?: return
        if (nudgeX != 0.0 || nudgeY != 0.0) {
            mini.nudge(nudgeIndex, nudgeX * 0.3, nudgeY * 0.3)
            nudgeX *= 0.7
            nudgeY *= 0.7
            if (abs(nudgeX) + abs(nudgeY) < 1e-5) finishNudge()
        }
        mini.draw(
            custom, matrix, w, h, slot.picture.texture, slot.ts, look.frameLog, slot.shift, slot.x, slot.y, slot.tone, look.x, look.y
        )
    }

    /** La correzione del contorno si vede piano; quella che resta si applica prima di cominciarne un'altra. */
    private fun finishNudge() {
        if (nudgeX != 0.0 || nudgeY != 0.0) mini.nudge(nudgeIndex, nudgeX, nudgeY)
        nudgeX = 0.0
        nudgeY = 0.0
    }

    /** Zoom inquadrato dal riquadro della miniatura, come sui pulsanti. */
    val miniatureZoom: Double get() = exp(mini.windowLog)
    /** C'è un'immagine ampia da mettere attorno alla miniatura. */
    val hasWide: Boolean get() = mini.hasWide
    /** Zoom scritto sui pulsanti quando la fotocamera dichiara 1x. */
    var zoomUnit: Double
        get() = exp(mini.unitLog)
        set(value) {
            mini.unitLog = ln(value)
        }

    /** Da questo fotogramma in poi la vista è un'altra. */
    private fun enter(s: Slot) {
        enteredTs = s.ts
        s.view = ++views
        s.label = labelFor(s)
        entering = ""
        crossingUntil = 0L
        lensChanges++
    }

    /** Nome della lente: quello dichiarato, se il telefono ne dichiara più d'una, altrimenti la fascia di zoom. */
    private fun labelFor(s: Slot): String = s.lens?.takeIf { named } ?: "fascia${zoneOf(s.zoom)}"

    private fun whiteOf(s: Slot): DoubleArray? = s.white ?: model.whiteOf(s.ts)?.also { s.white = it }

    /** Di questa lente si sa che è sempre lei: il telefono la chiama per nome, o ce n'è una sola. */
    private fun toldLens(lens: String): Boolean = tells(lens) || model.lensStarts.isEmpty()

    /** Il telefono dice quale lente riprende ogni fotogramma (numero della lente, barra, focale), non solo che la fotocamera è una. */
    private fun tells(lens: String): Boolean = !lens.startsWith("/") && !lens.startsWith("unica")

    /** Le lenti si chiamano per nome, non per fascia di zoom. */
    private val named: Boolean get() = declared.size > 1 || synchronized(declared) { declared.firstOrNull()?.let { tells(it) } == true }

    /** Riassunto di ciò che si vede adesso, per diagnostica e prove. */
    fun describe(): String {
        val s = look.slot ?: return "niente"
        return "${s.label} vista ${s.view} ripresa a %.2fx (vera %.2fx), ingrandita %.2f volte, spostata %.1f%% %.1f%%, luce %.2f, scala %+.3f verso %+.3f%s".format(
            java.util.Locale.US, exp(plan.frameZoom), exp(plan.frameLog), 1f / look.nowMap[2],
            look.x * exp(look.shownLog) * 100, look.y * exp(look.shownLog) * 100, look.nowGain[1], model.drift, model.driftTarget,
            if (bridge.oldValid) ", passaggio %.0f%%".format(java.util.Locale.US, bridge.oldAlpha * 100) else ""
        )
    }

    private fun zoneOf(log: Double): Int = model.lensStarts.count { it <= log + 0.003 }

    /** Dice al passaggio tra lenti dove deve andare il centro del mirino, e in quanto tempo. */
    private fun steer(nowNs: Long, slot: Slot) {
        val lens = slot.label
        val going = plan.toTarget
        if (going || !plan.known || bridge.oldAlpha > 0f) stillSinceNs = nowNs
        // Zoom fermo da un po': è questa la lente che il telefono usa qui. La frontale ne ha una sola: niente da ricordare
        val several = model.lensStarts.isNotEmpty()
        if (several && named && nowNs - stillSinceNs > 400_000_000L) memory.seen(zoneOf(plan.shownZoom), lens)
        // Con il dito, verso il campo largo: il margine del fotogramma, o la vecchia immagine che copre, si consuma
        // allargando. Se finirà presto lo spostamento deve rientrare insieme a lui
        val covered = if (bridge.oldValid) plan.shownLog - bridge.oldZoomLog + 0.13 else 0.0
        val margin = max(plan.shownLog - plan.frameLog, covered)
        val shrink = if (!going && plan.velocity < -0.3 && margin > 0.02) (margin / -plan.velocity).takeIf { it < 0.45 } ?: 0.0 else 0.0
        val zone = zoneOf(plan.targetLog)
        val home = if (going && several) (if (named) memory.home(zone) else "fascia$zone") else null
        val within = if (going) max(0.26, plan.remainingS) else 0.0
        when {
            !going || home == lens || (home == null && zoneOf(plan.frameZoom) == zone) ->
                bridge.update(nowNs, 0.0, 0.0, within, plan.shownLog, shrink)
            else -> {
                val ahead = home?.let { memory.expected(lens, it, System.nanoTime()) }
                if (ahead == null) bridge.update(nowNs, 0.0, 0.0, -1.0, plan.shownLog)
                else bridge.update(nowNs, -ahead[0], -ahead[1], within, plan.shownLog)
            }
        }
    }

    /** Matrice della fotocamera per il fotogramma scelto, da combinare con quella della superficie di uscita. */
    fun frameMatrix(): FloatArray? = look.slot?.matrix

    /** Disegna nella superficie attiva. [matrix] porta dalle coordinate dello schermo a quelle del fotogramma. */
    fun draw(matrix: FloatArray) {
        plain?.let { bind(it, matrix, screen) }
    }

    /** Come [draw], ma con un programma proprio, già attivo e con le sue variabili impostate. */
    fun drawWith(pass: Pass, matrix: FloatArray) = bind(pass, matrix, screen)

    /** C'è un filmato da scrivere: il suo passaggio tra lenti ha bisogno di due immagini in più. */
    var films = false

    /** Il filmato sta finendo un movimento che il mirino ha già fatto, o un passaggio tra lenti. */
    val filming: Boolean get() = filmedTs != 0L && (model.film.behind || film.bridge.active || film.look.nowMap[2] < 0.997f)
    private var filmedTs = 0L

    /** Il filmato torna all'immagine della fotocamera così com'è. */
    fun filmStill() {
        filmedTs = 0L
        film.look.slot = null
        film.bridge.clear()
    }

    /**
     * Un fotogramma a piena risoluzione che aspetta di entrare nel filmato. Per sapere dove metterlo serve un confronto, e intanto
     * ne arriva un altro che prende il suo posto sulla superficie della fotocamera: se ne tiene una copia.
     */
    private class Filmed(val picture: Picture) {
        var ts = 0L
        val matrix = FloatArray(16)
    }

    private val filmQueue = java.util.ArrayDeque<Filmed>()
    private val filmSpare = java.util.ArrayDeque<Filmed>()
    private var filmMade = 0

    /** L'ora del fotogramma che aspetta da più tempo di entrare nel filmato; 0 = nessuno. */
    val filmWaiting: Long get() = filmQueue.peekFirst()?.ts ?: 0L
    val filmMatrix: FloatArray? get() = filmQueue.peekFirst()?.matrix
    val filmIsFull: Boolean get() = filmQueue.size >= FILM_QUEUE

    /** Mette in attesa il fotogramma che sta sulla superficie della fotocamera. False se manca la memoria. */
    fun holdForFilm(cameraTexture: Int, matrix: FloatArray, ts: Long): Boolean {
        val f = filmSpare.pollFirst() ?: if (filmMade >= FILM_QUEUE || bufferW == 0) return false else try {
            Filmed(picture(bufferW, bufferH)).also { filmMade++ }
        } catch (_: Throwable) {
            filmMade = FILM_QUEUE
            return false
        }
        copy(cameraTexture, f.picture, bufferW, bufferH)
        f.ts = ts
        matrix.copyInto(f.matrix)
        filmQueue.addLast(f)
        return true
    }

    /** Il più vecchio è nel filmato: la sua copia serve per il prossimo. */
    fun filmDone() {
        filmQueue.pollFirst()?.let { filmSpare.addLast(it) }
    }

    /** Finita la registrazione le copie a piena risoluzione (33 MB l'una in 4K) si liberano. */
    fun closeFilm() {
        for (f in filmQueue + filmSpare) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(f.picture.fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(f.picture.texture), 0)
        }
        filmQueue.clear()
        filmSpare.clear()
        filmMade = 0
    }

    /**
     * Prepara l'immagine per il filmato: il fotogramma [ts], appena arrivato, con lo zoom che gli spetta ([FilmZoom]). Il filmato ha
     * i suoi passaggi tra lenti, perché nel mirino possono essere già finiti. Ritorna true se si può prendere dalla fotocamera a
     * piena risoluzione; false se di quel fotogramma non si sa ancora abbastanza: allora si ripete quello di prima.
     */
    fun prepareRecording(ts: Long): Boolean {
        val l = film.look
        val b = film.bridge
        val clock = model.screenTime(ts)
        if (filmedTs == 0L || l.slot?.filled != true) {
            // Comincia adesso a muoversi: fino al fotogramma di prima era l'immagine della fotocamera così com'è
            b.clear()
            (newest { it.placed && it.ts < ts } ?: newest { it.placed })?.let { compose(film, it, it.zoom + it.shift, it.zoom + it.shift, 0.0, 0.0) }
        }
        filmedTs = ts
        val before = l.slot
        val own = slots.firstOrNull { it.filled && it.ts == ts && it.known }
        val fresh = if (own?.placed == true) own else beside(before, own, ts)
        if (fresh == null) {
            val same = before ?: look.slot ?: return false
            val wall = same.zoom + same.shift
            compose(film, same, max(wall, model.film.next(clock, wall, same.shift)), wall, b.visibleX, b.visibleY)
            return false
        }
        val wall = fresh.zoom + fresh.shift
        val changed = before != null && fresh.view != before.view
        // Stringendo, la lente nuova può arrivare quando il filmato è ancora più largo di lei. Il bordo lo copre l'immagine di prima, che
        // arrivava più in là: saltare subito al campo della nuova, e poi aspettare, nei filmati del telefono si vedeva come uno strappo
        val lent = if (changed) wall - l.shownLog else if (b.oldValid) wall - b.oldZoomLog else 0.0
        val shown = model.film.next(clock, wall, fresh.shift, if (rushing) 0.0 else if (changed || b.oldValid) lent.coerceIn(FILM_COVER, FILM_REACH) else 0.0)
        val span = exp(wall - shown)
        val free = b.oldAlpha < 0.02f
        when {
            before == null -> Unit
            rushing -> {
                b.rush()
                if (changed) relight(film, before)
            }
            changed && b.oldValid && b.oldAlpha > FADE_BUSY -> {
                b.retarget(fresh.lensX - before.lensX, fresh.lensY - before.lensY)
                b.carry(fresh.x - before.x - fresh.lensX + before.lensX, fresh.y - before.y - fresh.lensY + before.lensY)
            }
            changed -> crossTo(
                film, fresh, clock,
                if (fresh.doubtful) LensBridge.FADE_DOUBTFUL_S else if (wall < l.shownLog - 0.10) LensBridge.FADE_WIDER_S else LensBridge.FADE_S
            )
            // Stessa lente, ma l'immagine diventa di colpo più morbida, o più nitida: vedi [prepare]
            free && l.nowMap[2] > SHARP_SPAN && span < SOFT_SPAN -> crossTo(film, fresh, clock, LensBridge.FADE_WIDER_S)
            free && span > l.nowMap[2] * 1.6f -> crossTo(film, fresh, clock, LensBridge.FADE_SHARPER_S)
            else -> b.carry(fresh.x - before.x, fresh.y - before.y)
        }
        b.covering = wall > shown + 0.0008
        feelLight(film, fresh)
        steerFilm(clock, fresh, shown)
        b.fit(shown, wall)
        compose(film, fresh, if (abs(shown - wall) < 0.0004) wall else shown, wall, b.visibleX, b.visibleY)
        return true
    }

    /**
     * Un fotogramma del filmato di cui il confronto non è arrivato in tempo, o che il mirino ha saltato. Se la lente è quella di
     * prima sta di sicuro accanto a [before]; se no, null.
     */
    private fun beside(before: Slot?, own: Slot?, ts: Long): Slot? {
        before ?: return null
        val zoom = own?.zoom ?: model.zoomLogOf(ts)
        if (zoom.isNaN() || zoneOf(zoom) != zoneOf(before.zoom) || (own != null && own.lens != before.lens)) return null
        return Slot(before.picture).also {
            it.follow(before)
            it.ts = ts
            it.zoom = zoom
            it.lens = before.lens
            it.filled = true
            it.known = true
            it.placed = true
        }
    }

    /** Come [steer], per il filmato: dove sta andando si sa già, perché il mirino c'è passato poco fa. */
    private fun steerFilm(nowNs: Long, slot: Slot, shown: Double) {
        val b = film.bridge
        val going = model.film.behind || plan.toTarget
        val zone = zoneOf(plan.shownZoom)
        val home = if (!going || model.lensStarts.isEmpty()) null else if (named) memory.home(zone) else "fascia$zone"
        val within = if (going) max(0.26, plan.remainingS) else 0.0
        if (!going || home == slot.label || (home == null && zoneOf(slot.zoom) == zone)) return b.update(nowNs, 0.0, 0.0, within, shown)
        val ahead = home?.let { memory.expected(slot.label, it, System.nanoTime()) }
        if (ahead == null) b.update(nowNs, 0.0, 0.0, -1.0, shown) else b.update(nowNs, -ahead[0], -ahead[1], within, shown)
    }

    /**
     * Disegna l'immagine preparata da [prepareRecording]. [camera] > 0 = texture della fotocamera da usare al posto della copia
     * piccola; minore di zero = la copia a piena risoluzione che aspetta da più tempo.
     */
    fun drawRecording(pass: Pass, matrix: FloatArray, camera: Int) =
        bind(pass, matrix, film, max(0, camera), if (camera < 0) filmQueue.peekFirst()?.picture?.texture ?: 0 else 0)

    /** Libera la memoria video dei fotogrammi: si ricrea da sola al prossimo [setUp]. */
    fun trim() {
        mini.release(programs = false)
        freePictures()
        bufferW = 0
        bufferH = 0
    }

    fun release() {
        mini.release()
        freePictures()
        if (copyProgram != 0) GLES20.glDeleteProgram(copyProgram)
        if (thumbProgram != 0) GLES20.glDeleteProgram(thumbProgram)
        plain?.let { GLES20.glDeleteProgram(it.program) }
        copyProgram = 0
        thumbProgram = 0
        plain = null
    }

    /** Congela ciò che si vede adesso e passa a [slot], già al posto giusto: la vecchia immagine si dissolve sopra. */
    private fun crossTo(scene: Scene, slot: Slot, nowNs: Long, seconds: Double) {
        val bridge = scene.bridge
        val look = scene.look
        val target = scene.old[1 - scene.oldIndex] ?: return
        val pass = plain ?: return
        val before = look.slot ?: return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        startOver(readsLater)
        GLES20.glViewport(0, 0, width, height)
        bind(pass, IDENTITY, scene)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        scene.oldIndex = 1 - scene.oldIndex
        scene.frozenX = look.heldX
        scene.frozenY = look.heldY
        relight(scene, before)
        // Troppo lontane per combaciare: il telefono si è mosso, oppure la misura è sbagliata. Si dissolvono e basta
        val apart = max(abs(look.x + slot.x - before.x), abs(look.y + slot.y - before.y)) * exp(look.shownLog) > LensBridge.TOO_FAR
        if (apart) bridge.begin(nowNs, 0.0, 0.0, 0.0, 0.0, look.shownLog, LensBridge.FADE_DOUBTFUL_S) else {
            // Si raccorda solo ciò che ha spostato la lente; quello che ha fatto la mano si deve vedere subito
            val lensX = slot.lensX - before.lensX
            val lensY = slot.lensY - before.lensY
            bridge.begin(nowNs, look.x - look.heldX, look.y - look.heldY, lensX, lensY, look.shownLog, seconds)
            bridge.carry(slot.x - before.x - lensX, slot.y - before.y - lensY)
        }
    }

    /** La luce che si vede adesso diventa quella di partenza del nuovo passaggio. */
    private fun relight(scene: Scene, before: Slot) {
        val even = lift(before.label)
        for (c in 0..2) {
            scene.light[c] = lightOf(scene, before, even, c) + scene.look.bend[c]
            scene.look.bend[c] = 0.0
        }
        if (scene === screen) bent = 0.0
        scene.bridge.light()
    }

    /** Di quanto (ln) la luce di [slot] si scosta da quella che si sta trattenendo: vedi [LensBridge.lightGap]. */
    private fun feelLight(scene: Scene, slot: Slot) {
        if (scene.bridge.lightLeft <= 0.0) return
        val even = lift(slot.label)
        var gap = 0.0
        for (c in 0..2) gap += (slot.tone[c] + (even?.get(c) ?: 0.0) - scene.light[c]) / 3.0
        scene.bridge.lightGap = gap
    }

    /**
     * Luminosità (ln) con cui va mostrato [slot]. Appena cambiata lente è quella che si vedeva prima, qualunque cosa faccia intanto
     * l'esposizione automatica della lente nuova, che i confronti tra immagini seguono; poi va piano verso la sua.
     */
    private fun lightOf(scene: Scene, slot: Slot, even: DoubleArray?, c: Int): Double {
        val own = slot.tone[c] + (even?.get(c) ?: 0.0)
        return own + (scene.light[c] - own) * scene.bridge.lightLeft
    }

    /** Di quanto correggere (ln) una lente perché abbia la luce e i colori della principale: l'hanno detto i passaggi di prima. */
    private fun lift(label: String): DoubleArray? {
        // In Foto la correzione arriverà insieme a quella del file salvato: il mirino non deve promettere colori diversi
        if (!films) return null
        val zone = zoneOf(0.0)
        val main = (if (named) memory.home(zone) else "fascia$zone") ?: return null
        return if (label == main) null else memory.evenOut(main, label, System.nanoTime())
    }

    /** Correzione di luce e colori per l'immagine della fotocamera così com'è, a zoom fermo. */
    val restGain: FloatArray
        get() {
            val even = look.slot?.let { lift(it.label) }
            for (c in 0..2) restGains[c] = if (even == null) 1f else gainFor(exp(even[c]), look.slot?.brightness ?: 0.35)
            return restGains
        }
    private val restGains = floatArrayOf(1f, 1f, 1f)
    private val toNow = DoubleArray(3)
    private val toOld = DoubleArray(3)
    private val toBack = DoubleArray(3)

    /** Quanto si è già passati alla luce dello sfondo, da 0 a 1: vedi [dressBack]. */
    private var bent = 0.0
    private var bentNs = 0L

    private fun compose(scene: Scene, slot: Slot, shown: Double, frameLog: Double, x: Double, y: Double) {
        val b = scene.bridge
        val l = scene.look
        l.bend.fill(0.0)
        val zoom = exp(frameLog)
        l.slot = slot
        l.shownLog = shown
        l.frameLog = frameLog
        l.x = x
        l.y = y
        l.nowMap[0] = (0.5 + x * zoom).toFloat()
        l.nowMap[1] = (0.5 + y * zoom).toFloat()
        // La scala appena corretta ci arriva piano, ma senza uscire dal fotogramma
        val drawn = frameLog - scene.slackLog
        l.nowMap[2] = exp(if (drawn > frameLog) max(frameLog, min(drawn, shown)) - shown else drawn - shown).toFloat()
        l.whiteOn[0] = if (!films && white.active) 1f else 0f
        l.whiteOn[1] = 0f
        if (l.whiteOn[0] > 0f) white.write(l.white)
        val even = lift(slot.label)
        for (c in 0..2) {
            val light = lightOf(scene, slot, even, c)
            toNow[c] = light - slot.tone[c] + scene.slackTone[c]
            toOld[c] = light - scene.light[c]
        }
        balance(toNow)
        balance(toOld)
        for (c in 0..2) {
            val ratio = exp(toNow[c])
            val past = exp(toOld[c])
            l.ratio[c] = ratio
            l.nowGain[c] = gainFor(ratio, slot.brightness)
            // La vecchia immagine e la nuova, corrette, in media sono chiare uguali
            l.oldGain[c] = gainFor(past, slot.brightness * ratio / past)
        }
        l.backGain[3] = -1f
        if (!b.oldValid) {
            l.blend[0] = -1f
            return
        }
        val oldZoom = exp(b.oldZoomLog)
        val span = exp(b.oldZoomLog - shown)
        l.oldMap[0] = (0.5 + (x - scene.frozenX - b.oldX - b.carryX) * oldZoom).toFloat()
        l.oldMap[1] = (0.5 + (y - scene.frozenY - b.oldY - b.carryY) * oldZoom).toFloat()
        l.oldMap[2] = span.toFloat()
        // Allargando in fretta la vecchia immagine si ritira verso il centro: prima che diventi un riquadro che sfuma deve essere sparita
        val shrunk = ((b.oldZoomLog - shown - OLD_MELTS_FROM) / (OLD_MELTED - OLD_MELTS_FROM)).coerceIn(0.0, 1.0)
        l.blend[0] = b.oldAlpha * (1.0 - shrunk * shrunk * (3.0 - 2.0 * shrunk)).toFloat()
        // Bordi sfumati solo dove una delle due immagini finisce dentro lo schermo
        l.blend[1] = max(
            (max(abs(x), abs(y)) * zoom * 0.6).coerceIn(0.0005, 0.05), (max(0f, l.nowMap[2] - 1f) * 0.9).coerceAtMost(0.24)
        ).toFloat()
        l.blend[2] = ((span - 1.0) * 0.5).coerceIn(0.0005, 0.12).toFloat()
    }

    private fun bind(pass: Pass, matrix: FloatArray, scene: Scene, camera: Int = 0, whole: Int = 0) {
        val l = scene.look
        val now = l.slot ?: return
        GLES20.glUseProgram(pass.program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        if (camera > 0) GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camera)
        else GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (whole > 0) whole else now.picture.texture)
        GLES20.glUniform1i(pass.now, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, scene.oldTexture)
        GLES20.glUniform1i(pass.old, 1)
        GLES20.glUniformMatrix4fv(pass.texMatrix, 1, false, matrix, 0)
        GLES20.glUniform3fv(pass.nowMap, 1, l.nowMap, 0)
        GLES20.glUniform3fv(pass.oldMap, 1, l.oldMap, 0)
        GLES20.glUniform3fv(pass.nowGain, 1, l.nowGain, 0)
        GLES20.glUniform3fv(pass.oldGain, 1, l.oldGain, 0)
        GLES20.glUniform3fv(pass.blend, 1, l.blend, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (l.backGain[3] >= 0f) l.back else scene.oldTexture)
        GLES20.glUniform1i(pass.back, 2)
        GLES20.glUniform4fv(pass.backMap, 1, l.backMap, 0)
        GLES20.glUniform4fv(pass.backGain, 1, l.backGain, 0)
        GLES20.glUniform2fv(pass.whiteOn, 1, l.whiteOn, 0)
        if (l.whiteOn[0] > 0f) GLES20.glUniformMatrix3fv(pass.nowWhite, 1, false, l.white, 0)
        if (l.whiteOn[1] > 0f) GLES20.glUniformMatrix3fv(pass.backWhite, 1, false, l.backWhite, 0)
        if (camera > 0 || whole > 0) GLES20.glUniform2f(pass.nowSize, bufferW.toFloat(), bufferH.toFloat())
        else GLES20.glUniform2f(pass.nowSize, width.toFloat(), height.toFloat())
        quad(pass.position, pass.texCoord)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        if (camera > 0) GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    /**
     * Disegna le due miniature di un confronto: [narrow] intera; della texture [wide] un riquadro largo [span] volte il suo
     * lato con il centro in ([centerX], [centerY]). Poi si rileggono tutte insieme: [readPixels] o [askPixels].
     * Con [part] minore di 1 anche di [narrow] si prende solo un riquadro, con il centro in ([partX], [partY]).
     */
    private fun thumbnails(
        narrow: Slot, wide: Int, span: Float, centerX: Float, centerY: Float, part: Float = 1f, partX: Float = 0.5f, partY: Float = 0.5f
    ) {
        val a = aligner ?: throw IllegalStateException()
        val target = thumb ?: throw IllegalStateException()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        GLES20.glUseProgram(thumbProgram)
        GLES20.glUniform1i(thumbNow, 0)
        GLES20.glUniformMatrix4fv(thumbMatrix, 1, false, IDENTITY, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        fun draw(texture: Int, extent: Float, u: Float, v: Float, y: Int, w: Int, h: Int) {
            GLES20.glViewport(0, y, w, h)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glUniform1f(thumbSpan, extent)
            GLES20.glUniform2f(thumbCenter, u, v)
            GLES20.glUniform2f(thumbTap, extent / w / 4f, extent / h / 4f)
            quad(thumbPosition, thumbTexCoord)
        }
        draw(wide, span, centerX, centerY, 0, a.canvasW, a.canvasH)
        draw(narrow.picture.texture, part, partX, partY, a.canvasH, a.windowW, a.windowH)
        GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)
    }

    /** Rilegge le miniature appena disegnate e aspetta di averle: il disegno resta fermo finché non arrivano. */
    private fun readPixels(): Pair<ByteArray, ByteArray> {
        val a = aligner ?: throw IllegalStateException()
        val buffer = thumbBuffer ?: throw IllegalStateException()
        val began = clock()
        buffer.clear()
        GLES20.glReadPixels(0, 0, a.canvasW, a.canvasH + a.windowH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        noteCost(began)
        return unpack(a, buffer)
    }

    private fun noteCost(began: Long) {
        lastReadNs = clock()
        val cost = lastReadNs - began
        readNs += (cost - readNs).coerceIn(-READ_STEP_NS, READ_STEP_NS)
        longestReadNs = max(longestReadNs, cost)
    }

    /** Chiede la rilettura delle miniature e non aspetta. False se questo telefono non lo sa fare: si legge sul posto. */
    private fun askPixels(): Boolean {
        val a = aligner ?: return false
        dropReading()
        try {
            val target = GLES30.GL_PIXEL_PACK_BUFFER
            // Contati: con la scheda grafica in avaria gli errori non finirebbero mai, e il mirino resterebbe fermo per sempre
            if (!readChecked) for (n in 1..16) if (GLES20.glGetError() == GLES20.GL_NO_ERROR) break
            if (readBuffer == 0) {
                val ids = IntArray(1)
                GLES30.glGenBuffers(1, ids, 0)
                readBuffer = ids[0]
                GLES30.glBindBuffer(target, readBuffer)
                GLES30.glBufferData(target, a.canvasW * (a.canvasH + a.windowH) * 4, null, GLES30.GL_STREAM_READ)
            } else {
                GLES30.glBindBuffer(target, readBuffer)
            }
            GLES30.glReadPixels(0, 0, a.canvasW, a.canvasH + a.windowH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 0)
            GLES30.glBindBuffer(target, 0)
            readFence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            check(readFence != 0L && (readChecked || GLES20.glGetError() == GLES20.GL_NO_ERROR))
            readChecked = true
            GLES20.glFlush()
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            return true
        } catch (_: Throwable) {
            readsLater = false
            dropReading()
            freeReadBuffer()
            return false
        }
    }

    private fun takePixels(): Pair<ByteArray, ByteArray>? {
        val a = aligner ?: return null
        val began = clock()
        val target = GLES30.GL_PIXEL_PACK_BUFFER
        return try {
            GLES30.glBindBuffer(target, readBuffer)
            val size = a.canvasW * (a.canvasH + a.windowH) * 4
            val mapped = GLES30.glMapBufferRange(target, 0, size, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
            val out = mapped?.let { unpack(a, it) }
            if (mapped != null) GLES30.glUnmapBuffer(target)
            noteCost(began)
            out
        } catch (_: Throwable) {
            null
        } finally {
            GLES30.glBindBuffer(target, 0)
        }
    }

    private fun dropReading() {
        reading = null
        if (readFence != 0L) GLES30.glDeleteSync(readFence)
        readFence = 0L
    }

    private fun freeReadBuffer() {
        if (readBuffer != 0) GLES30.glDeleteBuffers(1, intArrayOf(readBuffer), 0)
        readBuffer = 0
    }

    private fun unpack(a: LensAligner, buffer: ByteBuffer): Pair<ByteArray, ByteArray> {
        spareIndex = (spareIndex + 1) % spare.size
        val (outNarrow, outWide) = spare[spareIndex]
        buffer.rewind()
        buffer.get(outWide)
        for (y in 0 until a.windowH) {
            buffer.position((a.canvasH + y) * a.canvasW * 4)
            buffer.get(outNarrow, y * a.windowW * 4, a.windowW * 4)
        }
        return spare[spareIndex]
    }

    /** Posto libero per un nuovo fotogramma: mai quello che si sta mostrando. */
    private fun freeSlot(): Slot? {
        val shown = look.slot
        val c = comparison
        // Chi è sotto confronto non si tocca: su un telefono lento ogni nuovo arrivo farebbe ricominciare tutto da capo
        fun busy(s: Slot) = s === shown || (s === film.look.slot && filmedTs != 0L) || s === c?.fresh || s === c?.old ||
            (holding && s === anchor && s.ts == anchorTs) || (s === sure && s.ts == sureTs && (shown?.ts ?: 0L) - sureTs < SURE_KEPT_NS)
        slots.firstOrNull { !it.filled && !busy(it) }?.let { return it }
        val past = shown?.let { s -> slots.filter { !busy(it) && it.ts < s.ts }.minByOrNull { it.ts } }
        if (past != null) return past
        // Tutti in attesa del loro turno: si rinuncia al più recente, che somiglia di più a quello che sta arrivando
        return slots.filter { !busy(it) }.maxByOrNull { it.ts } ?: slots.filter { it !== shown }.maxByOrNull { it.ts }
    }

    private fun picture(w: Int, h: Int): Picture {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texture = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        // Di un soffio oltre il bordo, scorrendo, si vede l'immagine specchiata: stirare l'ultima riga si noterebbe (vedi [SmoothPan])
        val edge = if (readsLater) GLES20.GL_MIRRORED_REPEAT else GLES20.GL_CLAMP_TO_EDGE
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, edge)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, edge)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glGenFramebuffers(1, ids, 0)
        val fbo = ids[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        check(status == GLES20.GL_FRAMEBUFFER_COMPLETE) { "framebuffer $status" }
        return Picture(texture, fbo)
    }

    private fun freePictures() {
        closeFilm()
        dropReading()
        freeReadBuffer()
        val all = slots.map { it.picture } + screen.old.filterNotNull() + film.old.filterNotNull() + listOfNotNull(thumb)
        for (p in all) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(p.fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(p.texture), 0)
        }
        slots.clear()
        for (scene in listOf(screen, film)) scene.old.fill(null)
        thumb = null
        look.slot = null
    }
}
