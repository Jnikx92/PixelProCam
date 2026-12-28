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
 * Raccoglie in memoria gli scatti extra subito dopo la foto principale, uno alla volta, finché c'è tempo.
 * Non ne accoda mai più di uno: se il telefono è lento si ferma prima invece di bloccare l'otturatore.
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
    /** La Notturna si fa finire: interromperla a metà darebbe una foto molto peggiore. */
    val canInterrupt: Boolean = plan.toneBoost < 1f
    private var afterwards: (() -> Unit)? = null

    /** Da chiamare subito dopo takePicture() della foto principale: CameraX accoda la richiesta. */
    fun start() {
        startedMs = SystemClock.elapsedRealtime()
        next()
    }

    private fun next() {
        if (finished) return
        if (shots.size >= plan.extraFrames || SystemClock.elapsedRealtime() - startedMs > plan.budgetMs) {
            finish()
            return
        }
        try {
            capture.takePicture(mainExecutor, object : ImageCapture.OnImageCapturedCallback() {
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
                    if (finished) return
                    if (bytes == null) {
                        finish()
                        return
                    }
                    synchronized(shots) { shots.add(bytes) }
                    onProgress(shots.size)
                    next()
                }

                override fun onError(exception: ImageCaptureException) = finish()
            })
        } catch (_: Exception) {
            finish()
        }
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
}

/** Decodifica gli scatti e li passa a [BurstFusion], controllando prima che la memoria basti. */
object BurstMerger {

    class Outcome(val merged: Int, val captured: Int, val millis: Long, val noise: Float)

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
        val base = sharpness(first)
        var best = 0
        var bestScore = base * 1.10f
        for (i in others.indices) {
            val score = sharpness(others[i])
            if (score > bestScore) {
                bestScore = score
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
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        if (available < BurstFusion.requiredBytes(w, h) * 11 / 10) return null
        val threads = (runtime.availableProcessors() - 2).coerceIn(2, 6)
        val started = SystemClock.elapsedRealtime()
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
                    if (other.width == w && other.height == h) fusion.addFrame(BitmapRows(other))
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
                    noise = fusion.measuredNoise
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
