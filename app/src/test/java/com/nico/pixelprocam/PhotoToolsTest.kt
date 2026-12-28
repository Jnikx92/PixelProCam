package com.nico.pixelprocam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.math.abs

class PhotoToolsTest {

    // ------------------------------------------------------------------ dati EXIF

    /** EXIF minimo little endian: larghezza, altezza e orientamento. */
    private fun exif(orientation: Int): ByteArray {
        val t = ByteArrayOutputStream()
        fun le16(v: Int) { t.write(v and 255); t.write(v shr 8) }
        fun le32(v: Int) { le16(v and 0xFFFF); le16(v ushr 16) }
        t.write("Exif".toByteArray()); le16(0)
        t.write("II".toByteArray()); le16(42); le32(8)
        le16(3)
        for ((tag, v) in listOf(0x0100 to 4080, 0x0101 to 3072)) { le16(tag); le16(4); le32(1); le32(v) }
        le16(0x0112); le16(3); le32(1); le16(orientation); le16(0)
        le32(0)
        val body = t.toByteArray()
        val len = body.size + 2
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + body
    }

    private val plainJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
        byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 16) + "JFIF".toByteArray() + ByteArray(10) +
        byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2, 9, 9, 9, 0xFF.toByte(), 0xD9.toByte())

    @Test
    fun `i dati di scatto passano nella foto rielaborata`() {
        val seg = exif(6)
        val withIt = plainJpeg.copyOfRange(0, 2) + seg + plainJpeg.copyOfRange(2, plainJpeg.size)
        assertArrayEquals(seg, JpegMetadataTools.extractExifSegment(withIt))
        assertNull(JpegMetadataTools.extractExifSegment(plainJpeg))

        val out = JpegMetadataTools.withExif(plainJpeg, seg, pixelsAreUpright = true, width = 3072, height = 4080)
        assertNotNull(out)
        val moved = JpegMetadataTools.extractExifSegment(out!!)!!
        assertEquals("orientamento azzerato", 1, moved[4 + 6 + 8 + 2 + 24 + 8].toInt())
        assertEquals("il resto del file non cambia", plainJpeg.size + seg.size, out.size)
        assertNull("mai due blocchi EXIF", JpegMetadataTools.withExif(withIt, seg, true, 10, 10))
    }

    @Test
    fun `file tagliati o corrotti non fanno mai cadere l'app`() {
        val rnd = Random(11)
        val good = plainJpeg.copyOfRange(0, 2) + exif(3) + plainJpeg.copyOfRange(2, plainJpeg.size)
        repeat(20_000) {
            val b = good.copyOf(rnd.nextInt(good.size + 1))
            repeat(rnd.nextInt(4)) { if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = rnd.nextInt().toByte() }
            val seg = try {
                JpegMetadataTools.extractExifSegment(b)
            } catch (e: RuntimeException) {
                throw AssertionError("errore su un file di ${b.size} byte", e)
            }
            JpegMetadataTools.withExif(plainJpeg, seg ?: b, rnd.nextBoolean(), 100, 200)
        }
    }

    // ------------------------------------------------------------------ nitidezza

    @Test
    fun `la nitidezza lascia intatte le zone lisce e rispetta il tetto`() {
        val w = 64
        val h = 48
        val p = StillDetailFilter.paramsFor(5f, false)!!
        fun run(px: IntArray): IntArray {
            val out = IntArray(w * h)
            StillDetailFilter.process(w, h, p, { b, y -> System.arraycopy(px, y * w, b, 0, w) }, { b, y -> System.arraycopy(b, 0, out, y * w, w) })
            return out
        }
        val flat = IntArray(w * h) { 0xFF7A7A7A.toInt() }
        assertArrayEquals(flat, run(flat))
        val edge = IntArray(w * h) { i -> if (i % w < w / 2) 0xFF404040.toInt() else 0xFFC0C0C0.toInt() }
        val sharp = run(edge)
        var changed = 0
        for (i in edge.indices) {
            val d = abs((sharp[i] and 255) - (edge[i] and 255))
            assertTrue("aumento di $d oltre il tetto ${p.maxBoost}", d <= p.maxBoost + 1)
            if (d > 0) changed++
        }
        assertTrue("il contorno deve diventare più nitido", changed > 0)
    }

    // ------------------------------------------------------------------ contorno del ritratto

    @Test
    fun `il contorno del ritratto segue il bordo vero e non quello a gradini della maschera`() {
        val w = 320
        val h = 240
        val truth = { x: Int, y: Int -> (x - 160) * (x - 160) + (y - 130) * (y - 130) < 80 * 80 }
        val rnd = Random(2)
        val px = IntArray(w * h) { i ->
            val inside = truth(i % w, i / w)
            val n = rnd.nextInt(7) - 3
            val c = if (inside) intArrayOf(196 + n, 150 + n, 120 + n) else intArrayOf(40 + n, 70 + n, 110 + n)
            (255 shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2]
        }
        val mw = 20
        val mh = 15
        val mask = FloatArray(mw * mh) { i -> if (truth((i % mw) * 16 + 8, (i / mw) * 16 + 8)) 1f else 0f }
        val m = MatteRefiner.build(w, h, { top, rows, out -> System.arraycopy(px, top * w, out, 0, rows * w) }, mask, mw, mh)
        val row = FloatArray(w)
        var coarse = 0.0
        var fine = 0.0
        for (y in 0 until h) {
            m.alphaRow(px, y * w, y, w, h, row)
            for (x in 0 until w) {
                assertTrue(row[x] in 0f..1f)
                val t = if (truth(x, y)) 1.0 else 0.0
                fine += abs(row[x] - t)
                coarse += abs(mask[minOf(mh - 1, y / 16) * mw + minOf(mw - 1, x / 16)] - t)
            }
        }
        assertTrue("errore $fine contro $coarse della maschera grezza", fine < coarse * 0.35)
    }

    // ------------------------------------------------------------------ lavori in parallelo

    @Test
    fun `ogni riga viene elaborata una volta sola e gli errori non si perdono`() {
        for (total in listOf(1, 7, 64, 65, 3072)) {
            val seen = AtomicIntegerArray(total)
            PhotoWorkers.rows(total, 32) { top, rows -> for (y in top until top + rows) seen.incrementAndGet(y) }
            for (y in 0 until total) assertEquals("riga $y di $total", 1, seen.get(y))
        }
        try {
            PhotoWorkers.rows(100, 10) { top, _ -> if (top == 50) throw IllegalStateException("prova") }
            throw AssertionError("l'errore è stato nascosto")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is IllegalStateException)
        }
    }

    // ------------------------------------------------------------------ zoom sincronizzato

    @Test
    fun `lo zoom sincronizzato segue il dito non mostra bordi e a fermo coincide con la foto`() {
        val m = ZoomSyncModel()
        val ms = 1_000_000L
        val latency = 100 * ms
        var t = 0L
        val sent = ArrayList<Pair<Long, Float>>()
        fun wanted(at: Long): Float = when {
            at < 300 * ms -> 1f
            at < 1300 * ms -> 1f + 4f * ((at - 300 * ms).toFloat() / (1000 * ms))
            else -> 5f
        }
        var worst = 0.0
        var lastScale = 0f
        while (t < 2600 * ms) {
            m.onDesiredZoom(wanted(t), t)
            m.onCameraCommand(wanted(t), t)
            sent.add(t to wanted(t))
            if ((t / ms) % 33 == 0L) {
                val frameT = t - 30 * ms
                val z = sent.lastOrNull { it.first <= t - latency }?.second ?: 1f
                m.onFrameResult(frameT, z)
                m.onFrameLatched(frameT, t)
                val scale = m.resolveScale(frameT, t)
                assertTrue("scala $scale mostrerebbe bordi neri", scale >= 1f && scale.isFinite())
                if (t in 500 * ms..1250 * ms) worst = maxOf(worst, abs(scale * z / wanted(t) - 1.0))
                lastScale = scale
            }
            t += ms
        }
        assertTrue("durante il movimento sbaglia del ${(worst * 100).toInt()}%", worst < 0.08)
        assertEquals("a zoom fermo niente ingrandimento finto", 1f, lastScale, 0.002f)
        assertTrue(m.isIdle(t + 1_000 * ms))
    }

    // ------------------------------------------------------------------ telefoni sconosciuti

    @Test
    fun `un telefono sconosciuto riceve sempre un profilo utilizzabile`() {
        for (uwAf in listOf(null, true, false)) for (tele in listOf(null, true, false)) for (uwMp in listOf(null, 2, 8, 50)) {
            for (ratio in listOf(null, 0.3f, 0.5f, 0.6f, 0.9f)) {
                val p = Pixel11LensCatalog.resolve(
                    uwHasAutofocus = uwAf, uwMaxMp = uwMp, frontMaxMp = 12, measuredUwZoomRatio = ratio, hasTelephotoSensor = tele
                )
                if (tele == false) assertNull("tele inventato", p.telephoto)
                assertTrue(p.ultrawide.nominalZoom in 0.4f..0.75f)
                assertTrue(p.nativeSuperZoomMax >= 8f)
            }
        }
        assertEquals(24, Pixel11LensCatalog.compute35mmEquivalentMm(0f, null))
        assertTrue(Pixel11LensCatalog.compute35mmEquivalentMm(6.9f, null) in 8..300)
    }
}
