package com.nico.pixelprocam

import android.graphics.Bitmap
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** La fusione degli scatti fatta dal processore grafico dà la stessa foto di quella fatta dal processore. */
@RunWith(AndroidJUnit4::class)
class FusionGlTest {

    private val w = 1280
    private val h = 960

    /** Onde, riquadri e trama fine, spostati di [dx], [dy]; [box] = dove sta un oggetto che si muove. */
    private fun shot(dx: Float, dy: Float, seed: Long, noise: Float, light: Float = 1f, box: Int = -1): IntArray {
        val rnd = java.util.Random(seed)
        return IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val u = x + dx
            val v = y + dy
            val a = 110 + 50 * sin(u * 0.011f + sin(v * 0.004f) * 3) + 28 * sin(v * 0.019f + u * 0.003f) +
                (if ((floor(u / 90).toInt() + floor(v / 70).toInt()) % 3 == 0) 24 else 0) + 9 * sin(u * 0.41f) * sin(v * 0.37f)
            val moving = box >= 0 && x in box..box + 200 && y in h / 3..h * 2 / 3
            fun ch(c: Float) = (c * light + rnd.nextGaussian().toFloat() * noise).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (ch(if (moving) 210f else a * 0.9f + 10) shl 16) or (ch(if (moving) 60f else a) shl 8) or
                ch(if (moving) 50f else a * 0.8f + 20)
        }
    }

    private fun bitmap(px: IntArray) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }

    private fun far(a: IntArray, b: IntArray): Double {
        var sum = 0L
        for (i in a.indices) for (s in intArrayOf(0, 8, 16)) sum += abs(((a[i] shr s) and 255) - ((b[i] shr s) and 255))
        return sum.toDouble() / a.size / 3
    }

    private fun compare(name: String, shots: List<IntArray>, tone: Float, cleanup: Float, sharpen: Float) {
        val cpu = IntArray(w * h)
        fun rows(p: IntArray) = BurstFusion.PixelSource { top, rows, out -> System.arraycopy(p, top * w, out, 0, rows * w) }
        val first = BurstFusion(w, h, shots.size, 2).use { f ->
            f.setReference(rows(shots[0]))
            val reports = shots.drop(1).map { f.addFrame(rows(it)) }
            val map = if (tone > 0f) NightToneMap.build(w, h, f.framesMerged, tone) { x, y -> f.lumaAt(x, y) } else null
            f.writeResult({ top, rows, p -> System.arraycopy(p, 0, cpu, top * w, rows * w) }, map, cleanup, sharpen)
            reports
        }
        val target = bitmap(shots[0])
        val started = System.nanoTime()
        fun graphics() = FusionGl.run(w, h, 2) { f ->
            f.setReference(target)
            val reports = shots.drop(1).map { f.addFrame(bitmap(it)) }
            f.finish(target, tone, cleanup, sharpen)
            reports
        }
        var second = graphics()
        // Ogni tanto il telefono emulato confonde un foglio nuovo con uno cancellato e rifiuta la rilettura (GL2Encoder, 0x502). L'app in
        // quel caso fa la foto con il processore; qui si riprova, perché si vogliono confrontare le due strade
        for (again in 1..3) if (second == null && "rileggo" in FusionGl.trouble) { target.setPixels(shots[0], 0, w, 0, 0, w, h); second = graphics() }
        assertNotNull("$name: ${FusionGl.trouble}", second)
        val gpu = IntArray(w * h).also { target.getPixels(it, 0, w, 0, 0, w, h) }
        val off = far(cpu, gpu)
        Log.i("GcamProTest", "fusione $name: scarto %.3f livelli, %d ms".format(off, (System.nanoTime() - started) / 1_000_000))
        assertEquals("$name: scatti accettati", first.map { it.accepted }, second!!.map { it.accepted })
        assertTrue("$name: scarto $off", off < 0.6)
    }

    @Test
    fun graphicsAndProcessorGiveTheSamePhoto() {
        compare("interno", listOf(shot(0f, 0f, 1, 4f), shot(7.3f, -4.1f, 2, 4f), shot(15.2f, -9.6f, 3, 4f, 1.05f)), 0f, 0.5f, 0f)
        compare("oggetto", listOf(shot(0f, 0f, 1, 3f, box = 200), shot(2.3f, -1.1f, 2, 3f, box = 270)), 0f, 0.5f, 0.4f)
        compare("notte", List(5) { shot(it * 3.1f, it * -1.7f, it + 1L, 5f, 0.25f) }, 1f, 1f, 0.18f)
        compare("scena diversa", listOf(shot(0f, 0f, 1, 4f), shot(613f, 377f, 2, 4f, 0.6f)), 0f, 0.5f, 0f)
    }

    /** Il giro vero, dai file della fotocamera: la fa il processore grafico, e la grana cala. */
    @Test
    fun aBurstOfJpegsComesOutCleaner() {
        fun jpeg(px: IntArray) = ByteArrayOutputStream().also { bitmap(px).compress(Bitmap.CompressFormat.JPEG, 98, it) }.toByteArray()
        val clean = shot(0f, 0f, 1, 0f)
        val others = listOf(shot(3.3f, 1.2f, 2, 8f), shot(5.9f, 2.7f, 3, 8f), shot(8.1f, 1.9f, 4, 8f)).map { jpeg(it) }
        val noisy = shot(0f, 0f, 1, 8f)
        val target = bitmap(noisy)
        val outcome = BurstMerger.merge(target, others, null, BurstPlan(3, 1_000L, 0f, 0.5f, 0f, "prova"))
        assertNotNull(outcome)
        Log.i("GcamProTest", "raffica: ${outcome!!.merged} di ${outcome.captured}, ${outcome.millis} ms, grafica ${outcome.graphics} ${FusionGl.trouble}")
        assertTrue("non l'ha fatta il processore grafico: ${FusionGl.trouble}", outcome.graphics)
        assertEquals(4, outcome.merged)
        val out = IntArray(w * h).also { target.getPixels(it, 0, w, 0, 0, w, h) }
        val before = far(clean, noisy)
        val after = far(clean, out)
        assertTrue("la grana doveva almeno dimezzarsi: da $before a $after", after < before * 0.55)
    }
}
