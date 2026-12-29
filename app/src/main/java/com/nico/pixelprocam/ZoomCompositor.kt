package com.nico.pixelprocam

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tiene in memoria video gli ultimi fotogrammi e compone l'immagine da mostrare: il fotogramma scelto da
 * [ZoomSyncModel], ingrandito quanto serve, più la vecchia lente che si dissolve durante un cambio ([LensBridge]).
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
        /** Lato massimo dei fotogrammi in memoria video: di più, sullo schermo di un telefono, non si vedrebbe. */
        private const val MAX_SIDE = 1600
        private const val THUMB_W = 144
        private const val ALIGN_TIMEOUT_NS = 90_000_000L
        private const val REALIGN_NS = 220_000_000L
        private const val SHARP_SPAN = 0.85f
        private const val SOFT_SPAN = 0.72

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
            uniform vec2 uTap;
            void main() {
                vec2 p = (vTex - 0.5) * uSpan + 0.5;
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
         * vTex = punto del fotogramma che finirebbe in questo pixel senza zoom né correzioni.
         * uNowMap, uOldMap: xy = centro, z = quanto se ne vede.
         */
        const val COMPOSITE_GLSL = """
            uniform sampler2D uNow;
            uniform sampler2D uOld;
            uniform vec3 uNowMap;
            uniform vec3 uOldMap;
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

            vec3 composite(vec2 at) {
                vec2 c = at - 0.5;
                vec2 p = c * uNowMap.z + uNowMap.xy;
                vec3 now = (uNowMap.z < 0.8 ? sharpNow(p) : texture2D(uNow, p).rgb) * uNowGain;
                if (uBlend.x >= 0.0) {
                    vec2 q = c * uOldMap.z + uOldMap.xy;
                    float w = within(q, uBlend.z) * mix(1.0, uBlend.x, within(p, uBlend.y));
                    now = mix(now, texture2D(uOld, q).rgb * uOldGain, w);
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
        val blend = GLES20.glGetUniformLocation(program, "uBlend")
        val nowSize = GLES20.glGetUniformLocation(program, "uNowSize")
    }

    private class Picture(val texture: Int, val fbo: Int)

    private class Slot(val picture: Picture) {
        var ts = 0L
        var arrivedNs = 0L
        var filled = false
        var lens: String? = null
        var lensKnown = false
        val matrix = FloatArray(16)
    }

    private class Alignment(val lens: String, val startedNs: Long) {
        var done = false
        var moveX = 0.0
        var moveY = 0.0
        var scaleLog = 0.0
        var ratio: FloatArray? = null
        var found = false
    }

    /** Tutto ciò che serve per ridisegnare la stessa immagine. */
    private class Look {
        var slot: Slot? = null
        var shownLog = 0.0
        var x = 0.0
        var y = 0.0
        val nowMap = FloatArray(3)
        val oldMap = FloatArray(3)
        val nowGain = floatArrayOf(1f, 1f, 1f)
        val oldGain = floatArrayOf(1f, 1f, 1f)
        val blend = floatArrayOf(-1f, 0.001f, 0.001f)
    }

    private val bridge = LensBridge()
    val memory = LensMemory()
    private var stillSinceNs = 0L
    private val plan = ZoomSyncModel.Plan()
    private val look = Look()
    private val recording = Look()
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
    private var thumbTap = 0
    private var plain: Pass? = null
    private var oldPictures = arrayOfNulls<Picture>(2)
    private var oldIndex = 0
    private var thumb: Picture? = null
    private var aligner: LensAligner? = null
    private var thumbBuffer: ByteBuffer? = null
    private val planTs = LongArray(RING)
    private val planArrived = LongArray(RING)
    private val planSlots = arrayOfNulls<Slot>(RING)

    private var shownLens: String? = null
    private var alignment: Alignment? = null
    private var generation = 0
    private var lastSignature = 0

    /** Cambi di lente visti e, tra questi, quelli in cui le due immagini sono state allineate. */
    @Volatile var lensChanges = 0
        private set
    @Volatile var lensAligned = 0
        private set

    val animating: Boolean get() = bridge.active || alignment?.done == false
    val shownLog: Double get() = look.shownLog
    val upscale: Double get() = if (look.nowMap[2] > 0f) 1.0 / look.nowMap[2] else 1.0
    val known: Boolean get() = plan.known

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
            thumbTap = GLES20.glGetUniformLocation(thumbProgram, "uTap")
            plain = Pass(buildProgram(VERTEX, PLAIN_FRAGMENT))
        }
        if (isSetFor(w, h)) return
        freePictures()
        bufferW = w
        bufferH = h
        val shrink = min(1f, MAX_SIDE.toFloat() / max(w, h))
        width = (w * shrink).roundToInt().coerceAtLeast(1)
        height = (h * shrink).roundToInt().coerceAtLeast(1)
        repeat(RING) { slots.add(Slot(picture(width, height))) }
        for (i in 0..1) oldPictures[i] = picture(width, height)
        val a = newAligner()
        thumb = picture(a.canvasW, a.canvasH)
        thumbBuffer = ByteBuffer.allocateDirect(a.canvasW * a.canvasH * 4).order(ByteOrder.nativeOrder())
        aligner = a
        restart()
    }

    /** Nuova sessione della fotocamera: i fotogrammi di prima non valgono più. */
    fun restart() {
        generation++
        for (s in slots) {
            s.filled = false
            s.lens = null
            s.lensKnown = false
        }
        look.slot = null
        shownLens = null
        alignment = null
        bridge.clear()
        lastSignature = 0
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
            repeat(6) { a.match(narrow, wide) }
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
        val a = aligner ?: return
        thumbnail(slot, 1f, a.windowW, a.windowH)
    }

    fun warmDrawing() {
        plain?.let { warm(it, 0) }
    }

    /** Lo stesso per un programma altrui. [camera] > 0 = legge dalla texture della fotocamera. */
    fun warm(pass: Pass, camera: Int) {
        if (look.slot == null) return
        val target = oldPictures[1 - oldIndex] ?: return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        GLES20.glViewport(0, 0, 64, 64)
        bind(pass, IDENTITY, look, camera)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** Copia nella memoria video il fotogramma appena agganciato alla texture della fotocamera. */
    fun store(cameraTexture: Int, matrix: FloatArray, ts: Long, nowNs: Long) {
        val slot = freeSlot() ?: return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, slot.picture.fbo)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(copyProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glUniform1i(copyCamera, 0)
        GLES20.glUniformMatrix4fv(copyMatrix, 1, false, IDENTITY, 0)
        quad(copyPosition, copyTexCoord)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        slot.ts = ts
        slot.arrivedNs = nowNs
        slot.filled = true
        slot.lens = null
        slot.lensKnown = false
        matrix.copyInto(slot.matrix)
    }

    /**
     * Decide che cosa mostrare all'istante [nowNs]. Ritorna true se l'immagine è diversa da quella disegnata l'ultima
     * volta (o se non se n'è mai disegnata una).
     */
    fun prepare(nowNs: Long): Boolean {
        if (slots.isEmpty()) return false
        for (s in slots) {
            if (s.filled && !s.lensKnown && model.isResolved(s.ts)) {
                s.lens = model.lensOf(s.ts)
                s.lensKnown = true
            }
        }
        watchLensChange(nowNs)

        val going = alignment
        var n = 0
        for (s in slots) {
            if (!s.filled) continue
            // Le immagini della lente nuova aspettano di sapere dove vanno messe
            val foreign = s.lens != null && shownLens != null && s.lens != shownLens
            if (foreign && !(going != null && going.done && going.lens == s.lens)) continue
            planTs[n] = s.ts
            planArrived[n] = s.arrivedNs
            planSlots[n++] = s
        }
        if (n == 0) return false
        model.plan(nowNs, planTs, planArrived, n, plan)
        val slot = if (plan.index >= 0) planSlots[plan.index] else null
        slot ?: return false

        val before = look.slot
        if (slot.lens != null && slot.lens != shownLens) {
            if (shownLens != null && before != null && plan.known) crossTo(slot, nowNs)
            shownLens = slot.lens
            alignment = null
        } else if (before != null && before !== slot && plan.known && bridge.oldAlpha < 0.02f &&
            look.nowMap[2] > SHARP_SPAN && exp(plan.frameLog - plan.shownLog) < SOFT_SPAN
        ) {
            // Stessa lente ma campo molto più largo: la nuova immagine, ingrandita, è di colpo più morbida. Quella nitida
            // di prima resta sopra un attimo e si dissolve mentre lo zoom prende velocità
            crossTo(slot, nowNs)
        }
        steer(nowNs)
        bridge.fit(plan.shownLog, plan.frameLog)
        compose(look, slot, plan.shownLog, plan.frameLog, bridge.visibleX, bridge.visibleY)

        var signature = slot.ts.hashCode()
        for (v in look.nowMap) signature = signature * 31 + v.toRawBits()
        for (v in look.oldMap) signature = signature * 31 + v.toRawBits()
        for (v in look.blend) signature = signature * 31 + v.toRawBits()
        for (v in look.nowGain) signature = signature * 31 + v.toRawBits()
        val changed = signature != lastSignature
        lastSignature = signature
        return changed
    }

    /** Riassunto di ciò che si vede adesso, per diagnostica e prove. */
    fun describe(): String {
        val s = look.slot ?: return "niente"
        return "lente ${s.lens ?: "?"} ripresa a %.2fx, ingrandita %.2f volte, spostata %.1f%% %.1f%%%s".format(
            java.util.Locale.US, exp(plan.frameLog), 1f / look.nowMap[2], look.x * exp(look.shownLog) * 100, look.y * exp(look.shownLog) * 100,
            if (bridge.oldValid) ", passaggio %.0f%%".format(java.util.Locale.US, bridge.oldAlpha * 100) else ""
        )
    }

    private fun zoneOf(log: Double): Int = model.lensStarts.count { it <= log + 0.003 }

    /** Dice al passaggio tra lenti dove deve andare il centro del mirino, e in quanto tempo. */
    private fun steer(nowNs: Long) {
        val lens = shownLens
        val going = plan.toTarget
        if (going || !plan.known || bridge.oldAlpha > 0f) stillSinceNs = nowNs
        if (lens == null) {
            bridge.update(nowNs, 0.0, 0.0, 0.0, plan.shownLog)
            return
        }
        // Zoom fermo da un po': è questa la lente che il telefono usa qui. La frontale ne ha una sola: niente da ricordare
        val several = model.lensStarts.isNotEmpty()
        if (several && nowNs - stillSinceNs > 400_000_000L) memory.seen(zoneOf(plan.shownLog), lens)
        // Con il dito, verso il campo largo: il margine del fotogramma, o la vecchia immagine che copre, si consuma
        // allargando. Se finirà presto lo spostamento deve rientrare insieme a lui
        val covered = if (bridge.oldValid) plan.shownLog - bridge.oldZoomLog + 0.13 else 0.0
        val margin = max(plan.shownLog - plan.frameLog, covered)
        val shrink = if (!going && plan.velocity < -0.3 && margin > 0.02) (margin / -plan.velocity).takeIf { it < 0.45 } ?: 0.0 else 0.0
        val zone = zoneOf(plan.targetLog)
        val home = if (going && several) memory.home(zone) else null
        val within = if (going) max(0.26, plan.remainingS) else 0.0
        when {
            !going || home == lens || (home == null && zoneOf(plan.frameLog) == zone) ->
                bridge.update(nowNs, 0.0, 0.0, within, plan.shownLog, shrink)
            else -> {
                val ahead = home?.let { memory.expected(lens, it) }
                if (ahead == null) bridge.update(nowNs, 0.0, 0.0, -1.0, plan.shownLog)
                else bridge.update(nowNs, -ahead[0], -ahead[1], within, plan.shownLog)
            }
        }
    }

    /** Matrice della fotocamera per il fotogramma scelto, da combinare con quella della superficie di uscita. */
    fun frameMatrix(): FloatArray? = look.slot?.matrix

    /** Disegna nella superficie attiva. [matrix] porta dalle coordinate dello schermo a quelle del fotogramma. */
    fun draw(matrix: FloatArray) {
        plain?.let { bind(it, matrix, look) }
    }

    /** Come [draw], ma con un programma proprio, già attivo e con le sue variabili impostate. */
    fun drawWith(pass: Pass, matrix: FloatArray) = bind(pass, matrix, look)

    /**
     * Prepara l'immagine per il filmato: il fotogramma [ts], appena arrivato, con lo zoom che gli spetta. Ritorna true se
     * si può prendere dalla fotocamera a piena risoluzione; false se quel fotogramma non va ancora mostrato (inquadra
     * troppo poco, è di una lente nuova, o di colpo molto più largo): allora il filmato ripete quello del mirino, che al
     * prossimo aggiornamento comincia il passaggio.
     */
    fun prepareRecording(ts: Long): Boolean {
        val wanted = model.recordedLog(ts).let { if (it.isNaN()) look.shownLog else it }
        val fresh = slots.firstOrNull { it.filled && it.ts == ts }
        val zoom = if (fresh != null) model.zoomLogOf(ts) else Double.NaN
        val sudden = look.nowMap[2] > SHARP_SPAN && exp(zoom - wanted) < SOFT_SPAN && bridge.oldAlpha < 0.02f
        if (fresh != null && !zoom.isNaN() && (fresh.lens == null || fresh.lens == shownLens) && zoom <= wanted + 0.004 && !sudden) {
            film(fresh, if (abs(wanted - zoom) < 0.0004) zoom else max(wanted, zoom), zoom)
            return true
        }
        look.slot?.let { film(it, max(wanted, plan.frameLog), plan.frameLog) }
        return false
    }

    private fun film(slot: Slot, shown: Double, frameLog: Double) = compose(
        recording, slot, shown, frameLog,
        bridge.limited(bridge.visibleX, shown, frameLog), bridge.limited(bridge.visibleY, shown, frameLog)
    )

    /** Disegna l'immagine preparata da [prepareRecording]. [camera] > 0 = texture della fotocamera da usare al posto della copia. */
    fun drawRecording(pass: Pass, matrix: FloatArray, camera: Int) = bind(pass, matrix, recording, camera)

    /** Libera la memoria video dei fotogrammi: si ricrea da sola al prossimo [setUp]. */
    fun trim() {
        freePictures()
        bufferW = 0
        bufferH = 0
    }

    fun release() {
        freePictures()
        if (copyProgram != 0) GLES20.glDeleteProgram(copyProgram)
        if (thumbProgram != 0) GLES20.glDeleteProgram(thumbProgram)
        plain?.let { GLES20.glDeleteProgram(it.program) }
        copyProgram = 0
        thumbProgram = 0
        plain = null
    }

    /** Prima immagine di una lente diversa da quella mostrata: misura subito di quanto è spostata. */
    private fun watchLensChange(nowNs: Long) {
        val current = shownLens ?: return
        val old = look.slot ?: return
        var fresh: Slot? = null
        for (s in slots) {
            if (s.filled && s.lens != null && s.lens != current && s.ts > old.ts && (fresh == null || s.ts > fresh.ts)) fresh = s
        }
        val going = alignment
        val waited = if (going == null) 0L else nowNs - going.startedNs
        if (fresh == null) {
            // La lente nuova non c'è più: era un'esitazione del telefono
            if (going != null && (going.done || waited > ALIGN_TIMEOUT_NS)) alignment = null
            return
        }
        val lens = fresh.lens ?: return
        if (going != null && going.lens == lens) {
            if (!going.done && waited > ALIGN_TIMEOUT_NS) going.done = true
            // Se la lente nuova deve aspettare a lungo il suo turno, la misura si rifà: intanto la mano si è mossa
            if (!going.done || waited < REALIGN_NS) return
        }
        // La vecchia lente più recente, non quella mostrata: tra le due immagini passa meno tempo
        var last = old
        for (s in slots) if (s.filled && s.lens == current && s.ts > last.ts && s.ts < fresh.ts) last = s
        val next = Alignment(lens, nowNs)
        alignment = next
        try {
            align(last, fresh, next)
        } catch (_: Throwable) {
            next.done = true
        }
    }

    private fun align(old: Slot, new: Slot, result: Alignment) {
        val a = aligner
        val oldLog = model.zoomLogOf(old.ts)
        val newLog = model.zoomLogOf(new.ts)
        if (a == null || oldLog.isNaN() || newLog.isNaN()) {
            result.done = true
            return
        }
        val newIsNarrow = newLog >= oldLog
        val window = max(oldLog, newLog)
        val narrow = thumbnail(if (newIsNarrow) new else old, 1f, a.windowW, a.windowH)
        val wideSlot = if (newIsNarrow) old else new
        val wideLog = min(oldLog, newLog)
        val wide = thumbnail(wideSlot, (exp(wideLog - window) * LensAligner.CANVAS).toFloat(), a.canvasW, a.canvasH)
        val born = generation
        val job = Runnable {
            val m = try {
                a.match(narrow, wide)
            } catch (_: Throwable) {
                null
            }
            val finish = Runnable {
                if (born != generation) return@Runnable
                if (m != null && m.found) {
                    val unit = exp(-window) * (if (newIsNarrow) -1.0 else 1.0)
                    result.moveX = m.shiftX * unit
                    result.moveY = m.shiftY * unit
                    result.scaleLog = ln(m.scale.toDouble()) * (if (newIsNarrow) -1.0 else 1.0)
                    val from = if (newIsNarrow) m.wideRgb else m.narrowRgb
                    val to = if (newIsNarrow) m.narrowRgb else m.wideRgb
                    result.ratio = FloatArray(3) { c -> (from[c] + 4f) / (to[c] + 4f) }
                    result.found = true
                }
                result.done = true
            }
            if (worker != null) onAligned(finish) else finish.run()
        }
        if (worker != null) worker.execute(job) else job.run()
    }

    /** Congela ciò che si vede adesso e parte con la lente nuova, già allineata. */
    private fun crossTo(slot: Slot, nowNs: Long) {
        val target = oldPictures[1 - oldIndex] ?: return
        val pass = plain ?: return
        val newLens = slot.lens != shownLens
        val done = if (newLens) alignment?.takeIf { it.done && it.lens == slot.lens } else null
        if (newLens) lensChanges++
        if (done?.found == true) {
            lensAligned++
            onCrossing(
                "%s>%s spostata %.0f%% %.0f%%".format(
                    java.util.Locale.US, shownLens?.substringBefore('/').orEmpty(), slot.lens?.substringBefore('/').orEmpty(),
                    done.moveX * exp(look.shownLog) * 100, done.moveY * exp(look.shownLog) * 100
                )
            )
            val from = shownLens
            val to = slot.lens
            if (from != null && to != null) memory.learn(from, to, done.moveX, done.moveY)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        GLES20.glViewport(0, 0, width, height)
        bind(pass, IDENTITY, look)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        oldIndex = 1 - oldIndex
        bridge.begin(
            nowNs, look.x, look.y, done?.moveX ?: 0.0, done?.moveY ?: 0.0, done?.scaleLog ?: 0.0,
            done?.ratio, look.shownLog, wider = plan.frameLog < look.shownLog - 0.10
        )
    }

    private fun compose(l: Look, slot: Slot, shown: Double, frameLog: Double, x: Double, y: Double) {
        val b = bridge
        val frame = frameLog + b.scaleLog
        val zoom = exp(frame)
        l.slot = slot
        l.shownLog = shown
        l.x = x
        l.y = y
        l.nowMap[0] = (0.5 + x * zoom).toFloat()
        l.nowMap[1] = (0.5 + y * zoom).toFloat()
        l.nowMap[2] = exp(frame - shown).toFloat()
        for (c in 0..2) {
            l.nowGain[c] = b.gain[c]
            l.oldGain[c] = b.oldGain[c]
        }
        if (!b.oldValid) {
            l.blend[0] = -1f
            return
        }
        val oldZoom = exp(b.oldZoomLog)
        val span = exp(b.oldZoomLog - shown)
        l.oldMap[0] = (0.5 + (x - b.oldX) * oldZoom).toFloat()
        l.oldMap[1] = (0.5 + (y - b.oldY) * oldZoom).toFloat()
        l.oldMap[2] = span.toFloat()
        l.blend[0] = b.oldAlpha
        // Bordi sfumati solo dove una delle due immagini finisce dentro lo schermo
        l.blend[1] = (max(abs(x), abs(y)) * zoom * 0.6).coerceIn(0.0005, 0.05).toFloat()
        l.blend[2] = ((span - 1.0) * 0.5).coerceIn(0.0005, 0.12).toFloat()
    }

    private fun bind(pass: Pass, matrix: FloatArray, l: Look, camera: Int = 0) {
        val now = l.slot ?: return
        GLES20.glUseProgram(pass.program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        if (camera > 0) GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camera)
        else GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, now.picture.texture)
        GLES20.glUniform1i(pass.now, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, oldPictures[oldIndex]?.texture ?: 0)
        GLES20.glUniform1i(pass.old, 1)
        GLES20.glUniformMatrix4fv(pass.texMatrix, 1, false, matrix, 0)
        GLES20.glUniform3fv(pass.nowMap, 1, l.nowMap, 0)
        GLES20.glUniform3fv(pass.oldMap, 1, l.oldMap, 0)
        GLES20.glUniform3fv(pass.nowGain, 1, l.nowGain, 0)
        GLES20.glUniform3fv(pass.oldGain, 1, l.oldGain, 0)
        GLES20.glUniform3fv(pass.blend, 1, l.blend, 0)
        if (camera > 0) GLES20.glUniform2f(pass.nowSize, bufferW.toFloat(), bufferH.toFloat())
        else GLES20.glUniform2f(pass.nowSize, width.toFloat(), height.toFloat())
        quad(pass.position, pass.texCoord)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        if (camera > 0) GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    private fun thumbnail(slot: Slot, span: Float, w: Int, h: Int): ByteArray {
        val target = thumb ?: return ByteArray(w * h * 4)
        val buffer = thumbBuffer ?: return ByteArray(w * h * 4)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(thumbProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, slot.picture.texture)
        GLES20.glUniform1i(thumbNow, 0)
        GLES20.glUniform1f(thumbSpan, span)
        GLES20.glUniform2f(thumbTap, span / w / 4f, span / h / 4f)
        GLES20.glUniformMatrix4fv(thumbMatrix, 1, false, IDENTITY, 0)
        quad(thumbPosition, thumbTexCoord)
        buffer.clear()
        GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val out = ByteArray(w * h * 4)
        buffer.rewind()
        buffer.get(out)
        return out
    }

    /** Posto libero per un nuovo fotogramma: mai quello che si sta mostrando. */
    private fun freeSlot(): Slot? {
        slots.firstOrNull { !it.filled }?.let { return it }
        val shown = look.slot
        val past = shown?.let { s -> slots.filter { it !== s && it.ts < s.ts }.minByOrNull { it.ts } }
        if (past != null) return past
        // Tutti in attesa del loro turno: si rinuncia al più recente, che somiglia di più a quello che sta arrivando
        return slots.filter { it !== shown }.maxByOrNull { it.ts }
    }

    private fun picture(w: Int, h: Int): Picture {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texture = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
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
        val all = slots.map { it.picture } + oldPictures.filterNotNull() + listOfNotNull(thumb)
        for (p in all) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(p.fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(p.texture), 0)
        }
        slots.clear()
        oldPictures = arrayOfNulls(2)
        thumb = null
        look.slot = null
    }
}
