package com.nico.pixelprocam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** La fusione deve togliere rumore quando gli scatti coincidono e non rovinare niente quando non coincidono. */
class BurstFusionTest {

    private val rnd = Random(42)

    private fun scene(s: Int, x: Double, y: Double): Double {
        val waves = sin((x + s * 13) * 0.043) * cos((y - s * 7) * 0.031) * 50
        val checks = if (((floor((x + s) / 23) + floor((y + 2 * s) / 31)).toInt() and 1) == 0) 30.0 else -30.0
        return 118 + waves + checks + 14 * sin(x * 0.61 + s) * sin(y * 0.47)
    }

    private fun frame(w: Int, h: Int, s: Int, dx: Double, dy: Double, rot: Double, sigma: Double, gain: Double = 1.0): IntArray {
        val c = cos(rot)
        val q = sin(rot)
        return IntArray(w * h) { i ->
            val xx = i % w - w / 2.0
            val yy = i / w - h / 2.0
            val v = scene(s, c * xx - q * yy + w / 2.0 + dx, q * xx + c * yy + h / 2.0 + dy) * gain
            fun ch(k: Double) = (v * k + rnd.nextGaussian() * sigma).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (ch(1.0) shl 16) or (ch(0.8) shl 8) or ch(0.6)
        }
    }

    private fun mse(a: IntArray, b: IntArray): Double {
        var sum = 0.0
        for (i in a.indices) for (sh in intArrayOf(0, 8, 16)) {
            val d = ((a[i] shr sh) and 255) - ((b[i] shr sh) and 255)
            sum += d * d
        }
        return sum / a.size / 3
    }

    private fun source(px: IntArray, w: Int) =
        BurstFusion.PixelSource { top, rows, out -> System.arraycopy(px, top * w, out, 0, rows * w) }

    private fun fuse(w: Int, h: Int, frames: List<IntArray>, cleanup: Float = 0f): Pair<IntArray, Int> {
        val out = IntArray(w * h)
        BurstFusion(w, h, frames.size, 2).use { f ->
            f.setReference(source(frames[0], w))
            for (i in 1 until frames.size) {
                val r = f.addFrame(source(frames[i], w))
                assertTrue(r.shiftX.isFinite() && r.shiftY.isFinite() && r.staticFraction in 0f..1f)
            }
            f.writeResult({ top, rows, p -> System.arraycopy(p, 0, out, top * w, rows * w) }, null, cleanup)
            return out to f.framesMerged
        }
    }

    @Test
    fun `scatti mossi della stessa scena riducono il rumore`() {
        val w = 512
        val h = 400
        val clean = frame(w, h, 5, 0.0, 0.0, 0.0, 0.0)
        val shots = listOf(frame(w, h, 5, 0.0, 0.0, 0.0, 9.0)) + List(5) {
            frame(w, h, 5, rnd.nextDouble() * 20 - 10, rnd.nextDouble() * 20 - 10, (rnd.nextDouble() - .5) * 0.01, 9.0, 0.97 + rnd.nextDouble() * 0.06)
        }
        val (out, merged) = fuse(w, h, shots)
        assertEquals(6, merged)
        val gain = mse(shots[0], clean) / mse(out, clean)
        assertTrue("rumore ridotto solo di $gain volte", gain > 2.5)
    }

    /** Finestre di un palazzo, piastrelle, mattoni: il motivo accanto non deve essere scambiato per quello giusto. */
    @Test
    fun `i motivi ripetuti non ingannano l'allineamento`() {
        val w = 640
        val h = 480
        var good = 0
        repeat(6) { k ->
            val ref = frame(w, h, 40 + k * 7, 0.0, 0.0, 0.0, 6.0)
            val dx = rnd.nextDouble() * 20 - 10
            val dy = rnd.nextDouble() * 20 - 10
            val other = frame(w, h, 40 + k * 7, dx, dy, 0.001, 6.0)
            BurstFusion(w, h, 2, 2).use { f ->
                f.setReference(source(ref, w))
                val r = f.addFrame(source(other, w))
                if (r.accepted && abs(r.shiftX + dx) < 1.5 && abs(r.shiftY + dy) < 1.5) good++
            }
        }
        assertEquals("allineamenti giusti su 6", 6, good)
    }

    @Test
    fun `scatti estranei neri bianchi o di rumore puro non sporcano la foto`() {
        val w = 360
        val h = 300
        val clean = frame(w, h, 9, 0.0, 0.0, 0.0, 0.0)
        val ref = frame(w, h, 9, 0.0, 0.0, 0.0, 5.0)
        val strangers = listOf(
            IntArray(w * h) { 0xFF shl 24 },
            IntArray(w * h) { -1 },
            frame(w, h, 509, 3.0, 9.0, 0.0, 5.0),
            IntArray(w * h) { rnd.nextInt() or (0xFF shl 24) }
        )
        for ((k, s) in strangers.withIndex()) {
            val (out, _) = fuse(w, h, listOf(ref, s, s))
            assertTrue("scatto estraneo $k ha rovinato la foto", mse(out, clean) <= mse(ref, clean) * 1.25 + 0.6)
        }
    }

    @Test
    fun `dimensioni insolite non danno errori e l'immagine resta opaca`() {
        for ((w, h) in listOf(256 to 256, 257 to 301, 640 to 259, 263 to 777)) {
            val a = frame(w, h, 3, 0.0, 0.0, 0.0, 6.0)
            val b = frame(w, h, 3, 4.0, -3.0, 0.002, 6.0)
            val (out, _) = fuse(w, h, listOf(a, b), cleanup = 1f)
            assertTrue(out.all { (it ushr 24) == 255 })
        }
    }

    @Test
    fun `la memoria richiesta cresce con la foto e resta ragionevole a 12 MP`() {
        val small = BurstFusion.requiredBytes(2040, 1536)
        val big = BurstFusion.requiredBytes(4080, 3072)
        assertTrue(small in 1 until big)
        assertTrue("${big / 1_000_000} MB", big < 330_000_000L)
    }

    @Test
    fun `la curva notturna apre le ombre e non spegne le luci`() {
        val w = 400
        val h = 300
        // Una scena notturna vera: quasi tutto buio, con una fonte di luce
        val map = NightToneMap.build(w, h, 6, 1f) { x, _ -> if (x < w * 85 / 100) 18f else 235f }
        val dark = map.gainAt(40, 150, 18f)
        val light = map.gainAt(360, 150, 235f)
        assertTrue("ombre x$dark", dark > 1.25f)
        assertTrue("luci x$light", light in 0.95f..1.15f)
        for (x in 0 until w step 13) for (l in 0..255 step 15) {
            val g = map.gainAt(x, 100, l.toFloat())
            assertTrue(g.isFinite() && g in 0.5f..6f)
        }
        assertFalse(NightToneMap.build(8, 8, 1, 0.4f) { _, _ -> 0f }.gainAt(7, 7, 0f).isNaN())
    }
}
