package com.nico.pixelprocam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Quanti scatti extra raccogliere e come rifinire la fusione.
 *
 * [toneBoost]: 0 lascia la luminosità com'è, 1 è la modalità Notturna. [cleanup]: pulizia della grana rimasta.
 * [sharpen]: nitidezza recuperata sullo zoom digitale.
 */
data class BurstPlan(
    val extraFrames: Int,
    val budgetMs: Long,
    val toneBoost: Float,
    val cleanup: Float,
    val sharpen: Float,
    val reason: String
)

/**
 * Raccoglie in memoria gli scatti extra subito dopo la foto principale, finché c'è tempo. Ne chiede due per volta: con uno solo la
 * fotocamera restava ferma ad aspettare il file del precedente, e tra uno scatto e l'altro passava un decimo di secondo in cui la mano
 * si muove. Non di più: se il telefono è lento ci si ferma prima, invece di bloccare l'otturatore.
 */
class BurstCapture(
    private val capture: ImageCapture,
    private val mainExecutor: Executor,
    val plan: BurstPlan,
    private val onProgress: (taken: Int) -> Unit
) {
    private val shots = ArrayList<ByteArray>()
    private val done = CountDownLatch(1)
    private var startedMs = 0L
    private var finished = false
    private var asked = 0
    private var coming = 0
    /** La Notturna si fa finire: interromperla a metà darebbe una foto molto peggiore. */
    val canInterrupt: Boolean = plan.toneBoost < 1f
    private var afterwards: (() -> Unit)? = null

    /** Da chiamare subito dopo takePicture() della foto principale: CameraX accoda la richiesta. */
    fun start() {
        startedMs = SystemClock.elapsedRealtime()
        next()
    }

    private fun next() {
        while (!finished && coming < AHEAD && asked < plan.extraFrames && SystemClock.elapsedRealtime() - startedMs <= plan.budgetMs) ask()
        if (coming == 0) finish()
    }

    private fun ask() {
        asked++
        coming++
        try {
            // Ogni file pesa qualche MB: si copia fuori dal thread della schermata, che intanto disegna
            capture.takePicture(copier, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bytes = try {
                        val buffer = image.planes[0].buffer
                        buffer.rewind()
                        ByteArray(buffer.remaining()).also { buffer.get(it) }
                    } catch (_: Exception) {
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    } finally {
                        image.close()
                    }
                    mainExecutor.execute { arrived(bytes) }
                }

                override fun onError(exception: ImageCaptureException) = mainExecutor.execute { arrived(null) }
            })
        } catch (_: Exception) {
            coming--
            finish()
        }
    }

    private fun arrived(bytes: ByteArray?) {
        coming--
        if (finished) return
        if (bytes == null) {
            finish()
            return
        }
        synchronized(shots) { shots.add(bytes) }
        onProgress(shots.size)
        next()
    }

    private fun finish() {
        if (finished) return
        finished = true
        done.countDown()
        afterwards?.invoke()
        afterwards = null
    }

    fun cancel() = finish()

    /** Esegue [action] quando la raffica è conclusa (subito, se lo è già). Solo dal thread principale. */
    fun whenFinished(action: () -> Unit) {
        if (finished) action() else afterwards = action
    }

    /**
     * Consegna gli scatti raccolti, aspettando la fine della raffica. Mai dal thread principale.
     * Qui non ne resta copia: ogni foto pesa una decina di MB e chi la riceve la butta appena usata.
     */
    fun await(): MutableList<ByteArray> {
        done.await(plan.budgetMs + 4_000L, TimeUnit.MILLISECONDS)
        return synchronized(shots) { ArrayList(shots).also { shots.clear() } }
    }

    private companion object {
        const val AHEAD = 2
        val copier: Executor by lazy {
            Executors.newSingleThreadExecutor { task -> Thread(task, "gcampro-raffica").apply { isDaemon = true } }
        }
    }
}

/** Decodifica gli scatti e li passa a [FusionGl]; se il telefono non ce la fa, a [BurstFusion], controllando che la memoria basti. */
object BurstMerger {

    /** [still] = quanta parte di foto era ferma in ogni scatto aggiunto, da 0 a 1: sotto 0,28 lo scatto si butta. */
    class Outcome(
        val merged: Int, val captured: Int, val millis: Long, val noise: Float, val still: List<Float>, val graphics: Boolean,
        /** Quanto è durata ogni parte, in millesimi. */
        val steps: String = ""
    )

    private class BitmapRows(private val bitmap: Bitmap) : BurstFusion.PixelSource, BurstFusion.PixelSink {
        override fun readRows(top: Int, rows: Int, out: IntArray) {
            bitmap.getPixels(out, 0, bitmap.width, 0, top, bitmap.width, rows)
        }

        override fun writeRows(top: Int, rows: Int, pixels: IntArray) {
            bitmap.setPixels(pixels, 0, bitmap.width, 0, top, bitmap.width, rows)
        }
    }

    /**
     * Indice dello scatto più nitido (0 = foto principale): a mano libera, al buio, uno dei primi è quasi sempre meno
     * mosso degli altri. Si cambia solo se il vantaggio è chiaro.
     */
    fun sharpestIndex(first: ByteArray, others: List<ByteArray>): Int {
        val scores = FloatArray(others.size + 1)
        PhotoWorkers.each(scores.indices.toList()) { scores[it] = sharpness(if (it == 0) first else others[it - 1]) }
        var best = 0
        var bestScore = scores[0] * 1.10f
        for (i in others.indices) {
            if (scores[i + 1] > bestScore) {
                bestScore = scores[i + 1]
                best = i + 1
            }
        }
        return best
    }

    private fun sharpness(jpeg: ByteArray): Float {
        val options = BitmapFactory.Options().apply { inSampleSize = 4 }
        val small = try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        } catch (_: Throwable) {
            null
        } ?: return 0f
        val w = small.width
        val h = small.height
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        small.recycle()
        var energy = 0.0
        var level = 0.0
        var n = 0
        for (y in h / 8 until h - h / 8 - 1) {
            val row = y * w
            for (x in w / 8 until w - w / 8 - 1) {
                val g = (pixels[row + x] shr 8) and 0xFF
                val dx = ((pixels[row + x + 1] shr 8) and 0xFF) - g
                val dy = ((pixels[row + w + x] shr 8) and 0xFF) - g
                energy += (dx * dx + dy * dy).toDouble()
                level += g
                n++
            }
        }
        if (n == 0 || level <= 0.0) return 0f
        val mean = level / n
        return (energy / n / (mean * mean)).toFloat()
    }

    /**
     * Fonde [others] dentro [target], che contiene già la foto di riferimento decodificata. Ritorna null, senza
     * toccarla, se la memoria non basta.
     */
    fun merge(target: Bitmap, others: List<ByteArray>, region: Rect?, plan: BurstPlan): Outcome? {
        val w = target.width
        val h = target.height
        if (w < 256 || h < 256 || !target.isMutable) return null
        val runtime = Runtime.getRuntime()
        val threads = (runtime.availableProcessors() - 2).coerceIn(2, 6)
        val started = SystemClock.elapsedRealtime()
        onGraphics(target, others, region, plan, threads, started)?.let { return it }
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        if (available < BurstFusion.requiredBytes(w, h) * 11 / 10) return null
        val still = ArrayList<Float>()
        val decoder = Executors.newSingleThreadExecutor()
        var writing = false
        try {
            BurstFusion(w, h, others.size + 1, threads).use { fusion ->
                val pixels = BitmapRows(target)
                fusion.setReference(pixels)
                // Mentre uno scatto si allinea, il successivo si sta già decodificando
                fun decodeLater(i: Int) = if (i < others.size) decoder.submit(Callable { decode(others[i], region) }) else null
                var pending = decodeLater(0)
                for (i in others.indices) {
                    val other = pending?.get()
                    pending = decodeLater(i + 1)
                    if (other == null) continue
                    if (other.width == w && other.height == h) still.add(fusion.addFrame(BitmapRows(other)).staticFraction)
                    other.recycle()
                }
                val tone = if (plan.toneBoost > 0f) {
                    NightToneMap.build(w, h, fusion.framesMerged, plan.toneBoost) { x, y -> fusion.lumaAt(x, y) }
                } else {
                    null
                }
                writing = true
                fusion.writeResult(pixels, tone, plan.cleanup, if (fusion.framesMerged > 1) plan.sharpen else 0f)
                return Outcome(
                    merged = fusion.framesMerged,
                    captured = others.size + 1,
                    millis = SystemClock.elapsedRealtime() - started,
                    noise = fusion.measuredNoise,
                    still = still,
                    graphics = false
                )
            }
        } catch (t: Throwable) {
            // A metà scrittura l'immagine non è più buona: chi chiama deve tenersi il file originale
            if (writing) throw IllegalStateException("Fusione interrotta", t)
            return null
        } finally {
            decoder.shutdownNow()
        }
    }

    /** Lo stesso lavoro fatto dal processore grafico, in una frazione del tempo. Null = non si può, e [target] è intatto. */
    private fun onGraphics(target: Bitmap, others: List<ByteArray>, region: Rect?, plan: BurstPlan, threads: Int, started: Long): Outcome? {
        val w = target.width
        val h = target.height
        val decoders = Executors.newFixedThreadPool(2)
        try {
            return FusionGl.run(w, h, threads) { fusion ->
                // Mentre uno scatto si allinea, i due successivi si stanno già decodificando. Non di più: ognuno pesa 50 MB
                val coming = ArrayDeque<Future<Bitmap?>>()
                var asked = 0
                fun ask() {
                    while (asked < others.size && coming.size < 2) {
                        val jpeg = others[asked++]
                        coming.addLast(decoders.submit(Callable { decode(jpeg, region) }))
                    }
                }
                ask()
                fusion.setReference(target)
                val still = ArrayList<Float>()
                while (coming.isNotEmpty()) {
                    val other = fusion.timed("apro") { coming.removeFirst().get() }
                    ask()
                    if (other == null) continue
                    if (other.width == w && other.height == h) still.add(fusion.addFrame(other).staticFraction)
                    other.recycle()
                }
                fusion.finish(target, plan.toneBoost, plan.cleanup, if (fusion.framesMerged > 1) plan.sharpen else 0f)
                Outcome(
                    merged = fusion.framesMerged,
                    captured = others.size + 1,
                    millis = SystemClock.elapsedRealtime() - started,
                    noise = fusion.measuredNoise,
                    still = still,
                    graphics = true,
                    steps = fusion.steps
                )
            }
        } finally {
            decoders.shutdownNow()
        }
    }

    private fun decode(jpeg: ByteArray, region: Rect?): Bitmap? = try {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        if (region == null) {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        } else {
            val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(jpeg, 0, jpeg.size)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(jpeg, 0, jpeg.size, false)
            }
            try {
                decoder?.decodeRegion(region, options)
            } finally {
                decoder?.recycle()
            }
        }
    } catch (_: Throwable) {
        null
    }
}
