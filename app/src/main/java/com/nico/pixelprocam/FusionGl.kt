package com.nico.pixelprocam

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * La fusione degli scatti fatta dal processore grafico, con gli stessi conti di [BurstFusion]: lì il telefono ci mette due secondi con
 * quasi tutti i core al massimo, qui qualche decimo. Al processore resta solo capire come si è spostata l'immagine ([BurstAligner]).
 *
 * Le passate a piena risoluzione vanno a fasce e il contesto è a bassa priorità: intanto il mirino deve restare fluido. La foto si tocca
 * solo alla fine, in un colpo: se qualcosa va storto prima, l'immagine è intatta e ci pensa [BurstFusion].
 */
internal class FusionGl private constructor(private val gl: Bench, private val w: Int, private val h: Int, threads: Int) : AutoCloseable {

    private class Sheet(val texture: Int, val fbo: Int, val w: Int, val h: Int)

    private val pool = FusionPool(threads)
    private val moves = BurstAligner(w, h, pool)
    private val made = ArrayList<Sheet>()

    private val hw = w / 2
    private val hh = h / 2

    private val reference = sheet(GLES30.GL_RGBA8, w, h, smooth = true)
    private val other = sheet(GLES30.GL_RGBA8, w, h, smooth = true)
    /** Somma dei colori per il loro peso, e nell'ultimo canale la somma dei pesi: 1 = uno scatto intero. */
    private val sum = sheet(GLES30.GL_RGBA16F, w, h)
    private val refHalf = sheet(GLES30.GL_RGBA8, hw, hh, smooth = true)
    private val otherHalf = sheet(GLES30.GL_RGBA8, hw, hh, smooth = true)
    private val quarter = sheet(GLES30.GL_RGBA8, w / 4, h / 4)
    private val differences = sheet(GLES30.GL_RGBA16F, hw, hh)
    private val stats = sheet(GLES30.GL_RGBA8, hw, hh)
    private val weightRaw = sheet(GLES30.GL_R8, hw, hh)
    private val weightRow = sheet(GLES30.GL_R8, hw, hh)
    private val weight = sheet(GLES30.GL_R8, hw, hh)
    private val grid = texture(GLES30.GL_NEAREST)

    var framesMerged = 1
        private set
    var measuredNoise = 0f
        private set

    /** Quanto è durata ogni parte, in millesimi, per la diagnostica. La scheda grafica lavora per conto suo: il conto lo paga chi rilegge. */
    private val spent = LinkedHashMap<String, Long>()
    val steps: String get() = spent.entries.joinToString(" ") { "${it.key} ${it.value / 1_000_000}" }

    inline fun <T> timed(name: String, work: () -> T): T {
        val began = System.nanoTime()
        try { return work() } finally { note(name, System.nanoTime() - began) }
    }

    fun note(name: String, ns: Long) { spent[name] = (spent[name] ?: 0L) + ns }

    /** Da quale bitmap parte: diventa il riferimento, ciò a cui gli altri si allineano. */
    fun setReference(bitmap: Bitmap) {
        timed("carico") { load(bitmap, reference) }
        pass(START, sum, BANDS) { it.texture("uSrc", 0, reference.texture) }
        pass(HALF, refHalf) { it.texture("uSrc", 0, reference.texture) }
        timed("luce") { readLuma(reference, moves.refLevels[0]) }
        moves.shrink(moves.refLevels)
        framesMerged = 1
    }

    /** Allinea [bitmap] al riferimento e la somma dove coincide. Finito, la bitmap non serve più. */
    fun addFrame(bitmap: Bitmap): BurstFusion.FrameReport {
        timed("carico") { load(bitmap, other) }
        pass(HALF, otherHalf) { it.texture("uSrc", 0, other.texture) }
        timed("luce") { readLuma(other, moves.altLevels[0]) }
        timed("confronto") {
            moves.shrink(moves.altLevels)
            moves.align()
        }
        loadGrid()
        val gains = channelGains()
        val still = timed("pesi") { buildWeights(gains) }
        val taken = still >= BurstFusion.MIN_STATIC_FRACTION
        if (taken) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
            pass(ADD, sum, BANDS, fresh = false) {
                it.texture("uSrc", 0, other.texture)
                it.texture("uWeight", 1, weight.texture)
                motion(it, 2)
                it.three("uGain", gains[0], gains[1], gains[2])
            }
            GLES30.glDisable(GLES30.GL_BLEND)
            framesMerged++
        }
        return BurstFusion.FrameReport(taken, moves.affine[0], moves.affine[3], moves.rotationDeg, still)
    }

    /** Scrive il risultato in [target]. Come [BurstFusion.writeResult]; [toneBoost] è la forza della curva notturna, 0 = nessuna. */
    fun finish(target: Bitmap, toneBoost: Float, cleanup: Float, sharpen: Float) {
        val grain = timed("grana") { if (cleanup > 0f || sharpen > 0f) remainingGrain() else FloatArray(256) }
        val grainTable = texture(GLES30.GL_NEAREST)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, grainTable)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R32F, 256, 1, 0, GLES30.GL_RED, GLES30.GL_FLOAT, floats(grain))
        val tone = timed("toni") { if (toneBoost > 0f) toneMap(toneBoost) else null }
        val toneTable = IntArray(1)
        try {
            // Senza curva serve lo stesso qualcosa di valido da leggere: una tabella che non cambia niente
            GLES30.glGenTextures(1, toneTable, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, toneTable[0])
            for (side in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_TEXTURE_WRAP_R)) {
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, side, GLES30.GL_CLAMP_TO_EDGE)
            }
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            val values = tone?.gains ?: floatArrayOf(1f)
            GLES30.glTexImage3D(
                GLES30.GL_TEXTURE_3D, 0, GLES30.GL_R16F, if (tone == null) 1 else NightToneMap.BINS, tone?.cellsX ?: 1, tone?.cellsY ?: 1, 0,
                GLES30.GL_RED, GLES30.GL_FLOAT, floats(values)
            )
            // Lo scatto appena sommato non serve più: il suo foglio tiene il risultato
            pass(FINISH, other, BANDS) {
                it.texture("uSum", 0, sum.texture)
                it.texture("uGrain", 1, grainTable)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + 2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, toneTable[0])
                it.whole("uTone", 2)
                it.three("uCells", if (tone == null) 1f else NightToneMap.BINS.toFloat(), tone?.cellsX?.toFloat() ?: 1f, tone?.cellsY?.toFloat() ?: 1f)
                it.three("uScale", if (tone == null) 0f else NightToneMap.Z_SCALE, tone?.scaleX ?: 0f, tone?.scaleY ?: 0f)
                it.one("uCleanup", cleanup)
                it.one("uSharpen", sharpen)
                it.one("uFrames", framesMerged.toFloat())
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + 2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
            timed("lettura") { unload(other, target) }
        } finally {
            GLES30.glDeleteTextures(1, toneTable, 0)
            GLES30.glDeleteTextures(1, intArrayOf(grainTable), 0)
        }
    }

    override fun close() {
        pool.close()
        for (s in made) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(s.fbo), 0)
            GLES30.glDeleteTextures(1, intArrayOf(s.texture), 0)
        }
        made.clear()
        GLES30.glDeleteTextures(1, intArrayOf(grid), 0)
    }

    // --------------------------------------------------------------- i conti

    /** La luminosità a un quarto della misura, a 16 bit, per l'allineamento. */
    private fun readLuma(from: Sheet, to: BurstAligner.Plane) {
        pass(QUARTER, quarter) { it.texture("uSrc", 0, from.texture) }
        val px = read(quarter)
        val data = to.data
        for (i in data.indices) data[i] = sixteen(px, i * 4) * (255f / 65535f)
    }

    private fun loadGrid() {
        val both = FloatArray(moves.gridW * moves.gridH * 2)
        for (i in 0 until moves.gridW * moves.gridH) {
            both[i * 2] = moves.gridDx[i]
            both[i * 2 + 1] = moves.gridDy[i]
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, grid)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG32F, moves.gridW, moves.gridH, 0, GLES30.GL_RG, GLES30.GL_FLOAT, floats(both)
        )
    }

    private fun motion(p: Program, unit: Int) {
        val a = moves.affine
        p.texture("uGrid", unit, grid)
        p.three("uAcross", a[0], a[1], a[2])
        p.three("uDown", a[3], a[4], a[5])
        p.three("uMiddle", moves.centerX, moves.centerY, moves.norm)
    }

    /** Piccole differenze di esposizione o bilanciamento, canale per canale: qualche decina di migliaia di punti presi qua e là. */
    private fun channelGains(): FloatArray {
        val across = (hw - 16) / GAIN_STEP
        val down = (hh - 16) / GAIN_STEP
        val at = sheet(GLES30.GL_RGBA8, across * 2, down)
        pass(PAIRS, at) {
            it.texture("uRef", 0, refHalf.texture)
            it.texture("uOther", 1, otherHalf.texture)
            motion(it, 2)
            it.whole("uAcrossCount", across)
        }
        val px = read(at)
        drop(at)
        val ref = DoubleArray(3)
        val alt = DoubleArray(3)
        for (y in 0 until down) for (x in 0 until across) {
            val p = (y * across * 2 + x) * 4
            val q = p + across * 4
            if (byte(px, q + 3) == 0) continue
            val lumaP = luma(px, p)
            // Fuori le luci bruciate e ciò che si è mosso
            if (lumaP !in 6..235 || kotlin.math.abs(lumaP - luma(px, q)) >= 28) continue
            for (c in 0 until 3) {
                ref[c] += byte(px, p + c).toDouble()
                alt[c] += byte(px, q + c).toDouble()
            }
        }
        return FloatArray(3) { c -> if (alt[c] > 500.0) (ref[c] / alt[c]).toFloat().coerceIn(0.8f, 1.25f) else 1f }
    }

    /** Quanto conta il nuovo scatto in ogni punto, in [weight]. Ritorna la parte di foto rimasta ferma (0..1). */
    private fun buildWeights(gains: FloatArray): Float {
        pass(DIFFERENCES, differences) {
            it.texture("uRef", 0, refHalf.texture)
            it.texture("uOther", 1, otherHalf.texture)
            motion(it, 2)
            it.three("uGain", gains[0], gains[1], gains[2])
        }
        pass(STATS, stats) {
            it.texture("uDiff", 0, differences.texture)
            it.texture("uRef", 1, refHalf.texture)
        }
        // Il rumore si misura su un punto ogni sedici, e la somiglianza di fondo su blocchi da 16 pixel veri: bastano e avanzano
        val some = sheet(GLES30.GL_RGBA8, hw / SAMPLE, hh / SAMPLE)
        val blocks = sheet(GLES30.GL_RGBA8, hw / 8, hh / 8)
        val noise: Array<FloatArray>
        try {
            pass(SAMPLED, some) { it.texture("uSrc", 0, stats.texture) }
            pass(BLOCKS, blocks) { it.texture("uDiff", 0, differences.texture) }
            val px = read(some)
            val hist = Array(3) { IntArray(BurstFusion.NOISE_BINS * 256) }
            for (i in 0 until some.w * some.h) {
                val bin = (byte(px, i * 4 + 3) shr 4) * 256
                for (c in 0 until 3) hist[c][bin + byte(px, i * 4 + c)]++
            }
            val flat = read(blocks)
            val mean = FloatArray(blocks.w * blocks.h) { (sixteen(flat, it * 4) / 65535f - 0.5f) * BLOCK_SPAN }
            if (!moves.sameScene(mean, mean.size)) return 0f
            noise = Array(3) { BurstFusion.noisePerBin(arrayOf(hist[it]), enough = 400 / (SAMPLE * SAMPLE) + 20) }
        } finally {
            drop(some)
            drop(blocks)
        }
        measuredNoise = max(measuredNoise, noise[0][4] / BurstFusion.DIFF_SCALE)
        pass(WEIGHT_RAW, weightRaw) {
            it.texture("uStats", 0, stats.texture)
            it.texture("uRef", 1, refHalf.texture)
            val n = FloatArray((BurstFusion.NOISE_BINS + 1) * 3) { i -> noise[i % 3][i / 3] }
            GLES30.glUniform3fv(it.at("uNoise"), BurstFusion.NOISE_BINS + 1, n, 0)
        }
        pass(WEIGHT_ROW, weightRow) { it.texture("uSrc", 0, weightRaw.texture) }
        pass(WEIGHT, weight) {
            it.texture("uSrc", 0, weightRaw.texture)
            it.texture("uRow", 1, weightRow.texture)
        }
        val kept = sheet(GLES30.GL_RGBA8, hw / SAMPLE, hh / SAMPLE)
        pass(SAMPLED, kept) { it.texture("uSrc", 0, weight.texture) }
        val px = read(kept)
        var n = 0
        for (i in 0 until kept.w * kept.h) if (byte(px, i * 4) >= 128) n++
        val share = n.toFloat() / (kept.w * kept.h)
        drop(kept)
        return share
    }

    /** Grana rimasta per ogni livello di luminosità: vedi [BurstFusion.grainTable]. */
    private fun remainingGrain(): FloatArray {
        val step = max(1, h / 400)
        val some = sheet(GLES30.GL_RGBA8, (w - 4) / 3, (h - 4) / step)
        pass(GRAIN, some) {
            it.texture("uSum", 0, sum.texture)
            it.whole("uStep", step)
            it.one("uFrames", framesMerged.toFloat())
        }
        val px = read(some)
        val hist = IntArray(BurstFusion.NOISE_BINS * 256)
        for (i in 0 until some.w * some.h) if (byte(px, i * 4 + 2) != 0) hist[(byte(px, i * 4 + 1) shr 4) * 256 + byte(px, i * 4)]++
        drop(some)
        return BurstFusion.grainTable(hist)
    }

    private fun toneMap(boost: Float): NightToneMap {
        val step = NightToneMap.step(w, h)
        val some = sheet(GLES30.GL_RGBA8, (w - step / 2 + step - 1) / step, (h - step / 2 + step - 1) / step)
        pass(LUMA_SOME, some) {
            it.texture("uSum", 0, sum.texture)
            it.whole("uStep", step)
        }
        val px = read(some)
        drop(some)
        return NightToneMap.build(w, h, framesMerged, boost) { x, y -> sixteen(px, (y / step * some.w + x / step) * 4) * (255f / 65535f) }
    }

    // --------------------------------------------------------------- la grafica

    private fun texture(filter: Int): Int {
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return id[0]
    }

    private fun sheet(format: Int, w: Int, h: Int, smooth: Boolean = false): Sheet {
        val texture = texture(if (smooth) GLES30.GL_LINEAR else GLES30.GL_NEAREST)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, w, h)
        val id = IntArray(1)
        GLES30.glGenFramebuffers(1, id, 0)
        val s = Sheet(texture, id[0], w, h)
        made.add(s)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, id[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE && GLES30.glGetError() == GLES30.GL_NO_ERROR) { "foglio $format ${w}x$h: $status" }
        return s
    }

    private fun drop(s: Sheet) {
        if (!made.remove(s)) return
        GLES30.glDeleteFramebuffers(1, intArrayOf(s.fbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(s.texture), 0)
    }

    private fun load(bitmap: Bitmap, to: Sheet) {
        require(bitmap.width == to.w && bitmap.height == to.h) { "misura diversa" }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, to.texture)
        GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bitmap, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE)
        gl.check("carico")
    }

    /** Una passata su tutto [to], in [bands] fasce. [fresh]: ciò che c'era prima non conta. */
    private inline fun pass(source: String, to: Sheet, bands: Int = 1, fresh: Boolean = true, set: (Program) -> Unit) {
        val p = gl.program(source)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, to.fbo)
        GLES30.glViewport(0, 0, to.w, to.h)
        if (fresh) GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0), 0)
        GLES30.glUseProgram(p.id)
        set(p)
        if (bands == 1) {
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        } else {
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            for (b in 0 until bands) {
                val top = to.h * b / bands
                GLES30.glScissor(0, top, to.w, to.h * (b + 1) / bands - top)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
                GLES30.glFlush()
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }
        gl.check("passata")
    }

    private fun read(from: Sheet): ByteBuffer {
        val out = gl.small(from.w * from.h * 4)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, from.fbo)
        GLES30.glReadPixels(0, 0, from.w, from.h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, out)
        gl.check("rileggo")
        return out
    }

    /** L'immagine finita, tutta insieme, nella bitmap. */
    private fun unload(from: Sheet, to: Bitmap) {
        val bytes = from.w * from.h * 4
        val id = IntArray(1)
        GLES30.glGenBuffers(1, id, 0)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, id[0])
        try {
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes, null, GLES30.GL_STREAM_READ)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, from.fbo)
            GLES30.glReadPixels(0, 0, from.w, from.h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
            gl.check("risultato")
            val map = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, bytes, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
            checkNotNull(map) { "risultato non leggibile" }
            to.copyPixelsFromBuffer(map.order(ByteOrder.nativeOrder()))
            GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
        } finally {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glDeleteBuffers(1, id, 0)
        }
    }

    private fun floats(v: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }

    private fun byte(b: ByteBuffer, at: Int): Int = b.get(at).toInt() and 0xFF

    private fun sixteen(b: ByteBuffer, at: Int): Int = (byte(b, at) shl 8) or byte(b, at + 1)

    private fun luma(b: ByteBuffer, at: Int): Int = (77 * byte(b, at) + 150 * byte(b, at + 1) + 29 * byte(b, at + 2)) shr 8

    /** Un programma grafico e le sue voci. */
    private class Program(val id: Int) {
        private val places = HashMap<String, Int>()
        fun at(name: String): Int = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
        fun one(name: String, v: Float) = GLES30.glUniform1f(at(name), v)
        fun whole(name: String, v: Int) = GLES30.glUniform1i(at(name), v)
        fun three(name: String, a: Float, b: Float, c: Float) = GLES30.glUniform3f(at(name), a, b, c)
        fun texture(name: String, unit: Int, texture: Int) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glUniform1i(at(name), unit)
        }
    }

    /** Il banco di lavoro: un contesto senza schermo e i programmi già pronti. Resta per tutta la vita dell'app, le immagini no. */
    private class Bench {
        private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: EGLContext
        private val surface: EGLSurface
        private val programs = HashMap<String, Program>()
        private var scratch: ByteBuffer? = null
        val biggest: Int

        init {
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val wanted = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE
            )
            check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0) { "nessuna configurazione" }
            val polite = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty().contains("EGL_IMG_context_priority")
            val plain = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val low = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL_CONTEXT_PRIORITY_LEVEL_IMG, EGL_CONTEXT_PRIORITY_LOW_IMG, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, if (polite) low else plain, 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "nessun contesto" }
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "contesto non attivo" }
            val size = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, size, 0)
            biggest = size[0]
        }

        fun enter() = check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "contesto non attivo" }

        fun leave() {
            scratch = null
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        }

        /** Un solo spazio per tutte le riletture piccole: chi lo riempie lo usa prima della prossima. */
        fun small(bytes: Int): ByteBuffer {
            val had = scratch
            if (had != null && had.capacity() >= bytes) return had.apply { clear() }
            return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).also { scratch = it }
        }

        fun program(fragment: String): Program = programs.getOrPut(fragment) {
            val id = GLES30.glCreateProgram()
            for ((type, text) in listOf(GLES30.GL_VERTEX_SHADER to VERTEX, GLES30.GL_FRAGMENT_SHADER to HEAD + fragment)) {
                val s = GLES30.glCreateShader(type)
                GLES30.glShaderSource(s, text)
                GLES30.glCompileShader(s)
                val ok = IntArray(1)
                GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "programma: ${GLES30.glGetShaderInfoLog(s)}" }
                GLES30.glAttachShader(id, s)
                GLES30.glDeleteShader(s)
            }
            GLES30.glLinkProgram(id)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "programma: ${GLES30.glGetProgramInfoLog(id)}" }
            Program(id)
        }

        fun check(where: String) {
            val e = GLES30.glGetError()
            check(e == GLES30.GL_NO_ERROR) { "$where: errore grafico 0x${Integer.toHexString(e)}" }
        }
    }

    companion object {
        private const val EGL_OPENGL_ES3_BIT = 0x40
        private const val EGL_CONTEXT_PRIORITY_LEVEL_IMG = 0x3100
        private const val EGL_CONTEXT_PRIORITY_LOW_IMG = 0x3103

        private const val BANDS = 12        // circa un milione di pixel per volta
        private const val SAMPLE = 4        // un punto ogni 4, in larghezza e in altezza, per misurare il rumore
        private const val GAIN_STEP = 7
        private const val BLOCK_SPAN = 64f  // i blocchi si leggono tra -32 e +32 livelli

        private var bench: Bench? = null
        /** Il telefono ha già detto di no: non si riprova a ogni foto. */
        private var refused = false
        /** Perché l'ultima volta non si è usata, per la diagnostica. */
        @Volatile var trouble = ""
            private set
        /** C'è solo mentre si lavora: trovarlo all'avvio vuol dire che l'app è caduta qui dentro. */
        private var mark: File? = null

        /**
         * Da chiamare all'avvio. Se l'ultima volta l'app è caduta durante una fusione, questa installazione non ci riprova e le foto le
         * unisce il processore: un errore del programma grafico non si può intercettare, e non deve ripetersi a ogni scatto.
         * [crashed] dice se l'ultima chiusura è stata un errore: se è stato il telefono a chiudere l'app, si può riprovare.
         */
        @Synchronized
        fun guard(dir: File, install: Long, crashed: () -> Boolean) {
            val gone = File(dir, "fusione-vietata-$install")
            val now = File(dir, "fusione-in-corso")
            mark = now
            if (now.exists()) {
                if (crashed()) gone.writeText("1")
                now.delete()
            }
            if (gone.exists()) {
                refused = true
                trouble = "l'app era caduta durante la fusione grafica"
            }
        }

        /**
         * Prepara il lavoro per foto da [w] x [h], lo fa fare a [work] e libera tutto. Null se il telefono non ce la fa o qualcosa è
         * andato storto: [work] tocca la foto solo come ultima cosa, quindi si può ripartire con [BurstFusion].
         */
        @Synchronized
        fun <T> run(w: Int, h: Int, threads: Int, work: (FusionGl) -> T): T? {
            if (refused) return null
            trouble = ""
            try { mark?.createNewFile() } catch (_: Exception) { }
            val b = try {
                bench?.also { it.enter() } ?: Bench().also { bench = it }
            } catch (t: Throwable) {
                refused = true
                trouble = t.message.orEmpty()
                mark?.delete()
                return null
            }
            return try {
                check(max(w, h) <= b.biggest) { "foto troppo grande" }
                // Se l'ultima volta qualcosa è andato storto a metà, qui non ne deve restare niente
                GLES30.glDisable(GLES30.GL_BLEND)
                GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                for (n in 1..16) if (GLES30.glGetError() == GLES30.GL_NO_ERROR) break
                FusionGl(b, w, h, threads).use(work)
            } catch (t: Throwable) {
                trouble = t.message.orEmpty().take(120)
                // Un programma che questo telefono non accetta non migliorerà alla prossima foto
                if (trouble.startsWith("programma")) refused = true
                null
            } finally {
                b.leave()
                mark?.delete()
            }
        }

        /** Prepara i programmi grafici con una foto minuscola: la prima volta sono lenti, e non deve capitare dopo uno scatto. */
        fun warm() {
            if (bench != null) return
            run(320, 256, 1) { f ->
                val tiny = Bitmap.createBitmap(320, 256, Bitmap.Config.ARGB_8888)
                tiny.eraseColor(0xFF808080.toInt())
                f.setReference(tiny)
                f.addFrame(tiny)
                f.finish(tiny, 0f, 0.5f, 0f)
                tiny.recycle()
            }
        }

        private const val VERTEX = """#version 300 es
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

        // Ciò che serve a più passate: lo spostamento in un punto è lo stesso di BurstAligner.motionAt
        private const val HEAD = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler3D;
const vec3 LUMA = vec3(0.299, 0.587, 0.114);
uniform sampler2D uGrid;
uniform vec3 uAcross;
uniform vec3 uDown;
uniform vec3 uMiddle;
vec2 motionAt(vec2 p) {
    vec2 n = (p - uMiddle.xy) * uMiddle.z;
    vec2 g = p * (1.0 / 64.0);
    ivec2 k = min(ivec2(g), textureSize(uGrid, 0) - 2);
    vec2 f = g - vec2(k);
    vec2 a = mix(texelFetch(uGrid, k, 0).xy, texelFetch(uGrid, k + ivec2(1, 0), 0).xy, f.x);
    vec2 b = mix(texelFetch(uGrid, k + ivec2(0, 1), 0).xy, texelFetch(uGrid, k + ivec2(1, 1), 0).xy, f.x);
    return vec2(uAcross.x + uAcross.y * n.x + uAcross.z * n.y, uDown.x + uDown.y * n.x + uDown.z * n.y) + mix(a, b, f.y);
}
vec2 two(float v) {
    float n = floor(clamp(v, 0.0, 1.0) * 65535.0 + 0.5);
    float hi = floor(n / 256.0);
    return vec2(hi, n - hi * 256.0) / 255.0;
}
"""

        private const val START = """
uniform sampler2D uSrc;
out vec4 o;
void main() { o = vec4(texelFetch(uSrc, ivec2(gl_FragCoord.xy), 0).rgb, 1.0); }
"""

        private const val HALF = """
uniform sampler2D uSrc;
out vec4 o;
void main() { o = vec4(textureLod(uSrc, (floor(gl_FragCoord.xy) * 2.0 + 1.0) / vec2(textureSize(uSrc, 0)), 0.0).rgb, 1.0); }
"""

        private const val QUARTER = """
uniform sampler2D uSrc;
out vec4 o;
void main() {
    vec2 s = 1.0 / vec2(textureSize(uSrc, 0));
    vec2 p = floor(gl_FragCoord.xy) * 4.0 + 1.0;
    vec3 c = textureLod(uSrc, p * s, 0.0).rgb + textureLod(uSrc, (p + vec2(2.0, 0.0)) * s, 0.0).rgb +
        textureLod(uSrc, (p + vec2(0.0, 2.0)) * s, 0.0).rgb + textureLod(uSrc, (p + 2.0) * s, 0.0).rgb;
    o = vec4(two(dot(c, LUMA) * 0.25), 0.0, 1.0);
}
"""

        private const val PAIRS = """
uniform sampler2D uRef;
uniform sampler2D uOther;
uniform int uAcrossCount;
out vec4 o;
void main() {
    ivec2 at = ivec2(gl_FragCoord.xy);
    bool second = at.x >= uAcrossCount;
    if (second) at.x -= uAcrossCount;
    ivec2 p = at * 7 + 8;
    if (!second) { o = vec4(texelFetch(uRef, p, 0).rgb, 1.0); return; }
    ivec2 q = ivec2(floor(vec2(p) + motionAt(vec2(p) * 2.0 + 0.5) * 0.5 + 0.5));
    ivec2 size = textureSize(uOther, 0);
    o = q.x < 0 || q.y < 0 || q.x >= size.x || q.y >= size.y ? vec4(0.0) : vec4(texelFetch(uOther, q, 0).rgb, 1.0);
}
"""

        private const val DIFFERENCES = """
uniform sampler2D uRef;
uniform sampler2D uOther;
uniform vec3 uGain;
out vec4 o;
void main() {
    vec2 p = floor(gl_FragCoord.xy);
    vec2 s = p + motionAt(p * 2.0 + 0.5) * 0.5;
    vec3 a = textureLod(uOther, (s + 0.5) / vec2(textureSize(uOther, 0)), 0.0).rgb * uGain;
    vec3 d = (texelFetch(uRef, ivec2(p), 0).rgb - a) * 255.0;
    o = vec4(dot(d, LUMA), d.r - d.g, d.b - d.g, 1.0);
}
"""

        // Su 3x3 (6x6 pixel veri): media con segno per luminosità e colore, senza segno per la trama
        private const val STATS = """
uniform sampler2D uDiff;
uniform sampler2D uRef;
out vec4 o;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 most = textureSize(uDiff, 0) - 1;
    vec3 sum = vec3(0.0);
    float t = 0.0;
    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
        vec3 d = texelFetch(uDiff, clamp(p + ivec2(i, j), ivec2(0), most), 0).rgb;
        sum += d;
        t += abs(d.x);
    }
    vec3 q = abs(sum) * (4.0 / 9.0);
    float y = floor(dot(floor(texelFetch(uRef, p, 0).rgb * 255.0 + 0.5), vec3(77.0, 150.0, 29.0)) / 256.0);
    o = vec4(floor(min(vec3(q.x, max(q.y, q.z), t * (4.0 / 9.0)), 255.0)), y) / 255.0;
}
"""

        private const val SAMPLED = """
uniform sampler2D uSrc;
out vec4 o;
void main() { o = texelFetch(uSrc, ivec2(gl_FragCoord.xy) * 4 + 2, 0); }
"""

        private const val BLOCKS = """
uniform sampler2D uDiff;
out vec4 o;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy) * 8;
    float sum = 0.0;
    for (int j = 0; j < 8; j++) for (int i = 0; i < 8; i++) sum += texelFetch(uDiff, p + ivec2(i, j), 0).x;
    o = vec4(two(sum / 64.0 / 64.0 + 0.5), 0.0, 1.0);
}
"""

        private const val WEIGHT_RAW = """
uniform sampler2D uStats;
uniform sampler2D uRef;
uniform vec3 uNoise[17];
out vec4 o;
float lumaAt(ivec2 q) { return dot(texelFetch(uRef, clamp(q, ivec2(0), textureSize(uRef, 0) - 1), 0).rgb, LUMA) * 255.0; }
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float pos = clamp(lumaAt(p) / 16.0 - 0.5, 0.0, 14.999);
    int b = int(pos);
    vec3 s = mix(uNoise[b], uNoise[b + 1], pos - float(b));
    // Tolleranza ai contorni: un decimo di pixel di errore non deve sembrare movimento
    float edge = (abs(lumaAt(p + ivec2(1, 0)) - lumaAt(p - ivec2(1, 0))) + abs(lumaAt(p + ivec2(0, 1)) - lumaAt(p - ivec2(0, 1)))) * 0.24;
    vec3 q = texelFetch(uStats, p, 0).rgb * 255.0;
    float d = max(max(q.x / (s.x * 2.4 + edge), q.y / (s.y * 2.6 + edge)), q.z / (s.z * 1.35 + edge * 1.5));
    o = vec4(clamp(2.0 - d, 0.0, 1.0), 0.0, 0.0, 1.0);
}
"""

        private const val WEIGHT_ROW = """
uniform sampler2D uSrc;
out vec4 o;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    int most = textureSize(uSrc, 0).x - 1;
    float sum = 0.0;
    for (int i = -6; i <= 6; i++) sum += 1.0 - texelFetch(uSrc, ivec2(clamp(p.x + i, 0, most), p.y), 0).r;
    o = vec4(sum / 13.0, 0.0, 0.0, 1.0);
}
"""

        // Dentro un oggetto che si muove capita che qualche punto somigli per caso: se attorno quasi tutto è cambiato, si scarta lo stesso
        private const val WEIGHT = """
uniform sampler2D uSrc;
uniform sampler2D uRow;
out vec4 o;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 most = textureSize(uSrc, 0) - 1;
    float changed = 0.0;
    for (int j = -6; j <= 6; j++) changed += texelFetch(uRow, ivec2(p.x, clamp(p.y + j, 0, most.y)), 0).r;
    float low = 1.0;
    float mean = 0.0;
    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
        float v = texelFetch(uSrc, clamp(p + ivec2(i, j), ivec2(0), most), 0).r;
        low = min(low, v);
        mean += v * float((2 - abs(i)) * (2 - abs(j))) / 16.0;
    }
    // Metà minimo e metà media: allarga la zona esclusa senza creare un gradino
    o = vec4((low + mean) * 0.5 * clamp(1.0 - (changed / 13.0 - 0.05) / 0.17, 0.0, 1.0), 0.0, 0.0, 1.0);
}
"""

        private const val ADD = """
uniform sampler2D uSrc;
uniform sampler2D uWeight;
uniform vec3 uGain;
out vec4 o;
vec4 cubic(float t) {
    return vec4(t * (-0.5 + t * (1.0 - 0.5 * t)), 1.0 + t * t * (-2.5 + 1.5 * t), t * (0.5 + t * (2.0 - 1.5 * t)), t * t * (-0.5 + 0.5 * t));
}
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float k = texelFetch(uWeight, min(p >> 1, textureSize(uWeight, 0) - 1), 0).r;
    if (k <= 0.0) { o = vec4(0.0); return; }
    vec2 s = vec2(p) + motionAt(vec2(p));
    vec2 from = floor(s);
    vec4 cx = cubic(s.x - from.x);
    vec4 cy = cubic(s.y - from.y);
    ivec2 q = ivec2(from) - 1;
    ivec2 most = textureSize(uSrc, 0) - 1;
    vec3 c = vec3(0.0);
    for (int j = 0; j < 4; j++) {
        vec3 row = vec3(0.0);
        for (int i = 0; i < 4; i++) row += texelFetch(uSrc, clamp(q + ivec2(i, j), ivec2(0), most), 0).rgb * cx[i];
        c += row * cy[j];
    }
    o = vec4(clamp(c * uGain, 0.0, 1.0) * k, k);
}
"""

        private const val GRAIN = """
uniform sampler2D uSum;
uniform int uStep;
uniform float uFrames;
out vec4 o;
float lumaAt(ivec2 q) { vec4 s = texelFetch(uSum, q, 0); return dot(s.rgb, LUMA) / s.a * 255.0; }
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy) * ivec2(3, uStep) + 2;
    float c = lumaAt(p);
    float lap = abs(4.0 * c - lumaAt(p - ivec2(1, 0)) - lumaAt(p + ivec2(1, 0)) - lumaAt(p - ivec2(0, 1)) - lumaAt(p + ivec2(0, 1))) * 8.0;
    // Solo dove hanno contribuito tutti gli scatti
    o = vec4(floor(min(lap, 255.0)) / 255.0, floor(min(c, 255.0)) / 255.0, texelFetch(uSum, p, 0).a >= uFrames * 0.9 ? 1.0 : 0.0, 1.0);
}
"""

        private const val LUMA_SOME = """
uniform sampler2D uSum;
uniform int uStep;
out vec4 o;
void main() {
    vec4 s = texelFetch(uSum, ivec2(gl_FragCoord.xy) * uStep + uStep / 2, 0);
    o = vec4(two(dot(s.rgb, LUMA) / s.a), 0.0, 1.0);
}
"""

        private const val FINISH = """
uniform sampler2D uSum;
uniform sampler2D uGrain;
uniform sampler3D uTone;
uniform vec3 uCells;
uniform vec3 uScale;
uniform float uCleanup;
uniform float uSharpen;
uniform float uFrames;
out vec4 o;
const float SOFT[5] = float[5](1.0, 4.0, 6.0, 4.0, 1.0);
vec3 parts(vec4 s) {
    vec3 c = s.rgb * (255.0 / s.a);
    float l = dot(c, LUMA);
    return vec3(l, c.r - l, c.b - l);
}
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 s = texelFetch(uSum, p, 0);
    vec3 v = parts(s);
    float luma = v.x;
    float gain = textureLod(uTone, (vec3(min(luma, 255.0), vec2(p)) * uScale + 0.5) / uCells, 0.0).r;
    float sigma = texelFetch(uGrain, ivec2(clamp(int(luma), 0, 255), 0), 0).r * sqrt(uFrames / max(1.0, s.a));
    // La grana che darebbe fastidio è quella che si vede dopo aver schiarito
    float visible = sigma * gain;
    bool clean = uCleanup > 0.0 && visible > 0.7;
    if (clean || uSharpen > 0.0) {
        ivec2 most = textureSize(uSum, 0) - 1;
        float limit = sigma * 2.3;
        vec4 sum = vec4(0.0);
        float soft = 0.0;
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
            vec3 n = parts(texelFetch(uSum, clamp(p + ivec2(i, j), ivec2(0), most), 0));
            if (abs(n.x - luma) < limit) sum += vec4(n, 1.0);
            soft += n.x * SOFT[i + 2] * SOFT[j + 2];
        }
        if (clean) {
            vec3 a = sum.xyz / max(sum.w, 1.0);
            v.x += (a.x - v.x) * min(0.9, (visible - 0.7) * 0.45) * uCleanup;
            v.yz += (a.yz - v.yz) * min(1.0, (visible - 0.4) * 0.9) * uCleanup;
        }
        if (uSharpen > 0.0) {
            // Si rinforza solo ciò che supera la grana, con un tetto contro gli aloni
            float detail = luma - soft / 256.0;
            float core = sigma * 0.9;
            v.x += clamp((detail > core ? detail - core : detail < -core ? detail + core : 0.0) * uSharpen, -20.0, 20.0);
        }
    }
    vec3 c = vec3(v.x + v.y, v.x - (0.299 * v.y + 0.114 * v.z) / 0.587, v.x + v.z) * gain;
    // Se un canale satura si schiarisce verso il bianco invece di cambiare tinta
    float peak = max(c.r, max(c.g, c.b));
    if (peak > 255.0 && gain > 1.001) {
        float l = v.x * gain;
        c = l >= 255.0 ? vec3(255.0) : l + (c - l) * ((255.0 - l) / (peak - l));
    }
    // Retino finissimo al posto dell'arrotondamento secco
    float dither = fract(52.9829189 * fract(0.06711056 * float(p.x) + 0.00583715 * float(p.y)));
    o = vec4(floor(clamp(c + dither, 0.0, 255.0)) / 255.0, 1.0);
}
"""
    }
}
