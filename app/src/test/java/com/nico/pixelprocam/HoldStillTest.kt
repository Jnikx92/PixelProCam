package com.nico.pixelprocam

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** La mano oltre 15x, il ritaglio delle foto e la Macro automatica. */
class HoldStillTest {

    private val vsync = 8_333_333L

    /** Il telefono guarda in [hand] (schermi): ritorna dove si vede il centro, in schermi, a ogni aggiornamento dello schermo. */
    private fun watch(zoom: Float, seconds: Double, on: Boolean = true, tight: Boolean = true, hand: (Double) -> Double): List<Double> {
        val hold = HoldStill()
        val shown = ln(zoom.toDouble())
        // La fotocamera arriva a 30x: più su il margine è quello che avanza
        val frame = ln(min(30.0, zoom.toDouble() / HoldStill.room(zoom)))
        val screen = exp(-shown)
        val out = ArrayList<Double>()
        var t = 0.0
        var n = 1_000_000_000L
        while (t < seconds) {
            // I fotogrammi sono 30 al secondo: tra uno e l'altro la scena nel fotogramma non cambia
            val frameT = Math.floor(t * 30) / 30
            val scene = -hand(frameT) * screen
            hold.update(n, scene, 0.0, shown, frame, 0.0, on, tight)
            assertTrue("il ritaglio non esce dal fotogramma", abs(hold.x) <= (exp(-frame) - screen) / 2 + 1e-9)
            out += hand(frameT) + hold.x / screen
            t += vsync / 1e9
            n += vsync
        }
        return out
    }

    @Test
    fun `con la mano accesa il tremolio non si vede`() {
        for (zoom in listOf(20f, 30f, 60f, 120f)) {
            // Un decimo di grado, tre volte al secondo: a 120x sono quasi due decimi di schermo per parte
            val amp = 0.045 * zoom / 30
            val seen = watch(zoom, 3.0) { t -> amp * sin(2 * PI * 3 * t) }
            val late = seen.drop(60)
            assertTrue("a ${zoom}x si muove di ${late.max() - late.min()} schermi", late.max() - late.min() < 0.002)
        }
    }

    @Test
    fun `spostandosi davvero l'immagine segue, senza scatti e senza correre oltre`() {
        for (speed in listOf(0.3, 1.0, 2.0)) {
            val seen = watch(30f, 4.0) { t -> speed * (t - 0.5).coerceIn(0.0, 2.0) }
            val end = speed * 2.0
            assertEquals("a $speed schermi al secondo arriva", end, seen.last(), HoldStill.reach(ln(30.0)) + 0.01)
            var fastest = 0.0
            for (i in 1 until seen.size) {
                val step = seen[i] - seen[i - 1]
                assertTrue("non torna mai indietro", step > -1e-6)
                fastest = max(fastest, step)
            }
            assertTrue("il passo più lungo è ${fastest / (speed * vsync / 1e9)} volte quello del telefono", fastest < speed * vsync / 1e9 * 1.9)
        }
    }

    /** Quanto va e viene, più di una volta e mezza al secondo, in centesimi di schermo. */
    private fun shake(path: List<Double>): Double {
        val meter = ShakeMeter()
        path.forEachIndexed { i, v -> meter.feel(1_000_000_000L + i * vsync, v, 0.0, v, 0.0, true) }
        return meter.shown
    }

    @Test
    fun `senza la mano l'immagine balla molto meno del telefono, ma segue chi si sposta`() {
        for (zoom in listOf(15f, 30f, 60f, 120f)) {
            // Il dondolio vero di una mano (video del 2/1/2027, a 120x): lento e ampio, con sopra un tremito piccolo e svelto
            val k = zoom / 120.0
            fun hand(t: Double) = k * (0.16 * sin(2 * PI * 0.8 * t) + 0.05 * sin(2 * PI * 2.3 * t + 1) + 0.02 * sin(2 * PI * 5.1 * t + 2))
            val phone = ArrayList<Double>()
            for (i in 0 until 720) phone += hand(Math.floor(i * vsync / 1e9 * 30) / 30)
            val loose = watch(zoom, 6.0, tight = false) { hand(it) }
            val firm = watch(zoom, 6.0, tight = true) { hand(it) }
            assertTrue("a ${zoom}x balla ${shake(loose)} contro ${shake(phone)} del telefono", shake(loose) < shake(phone) * 0.32)
            assertTrue("con la mano a ${zoom}x è ferma (${shake(firm)})", shake(firm) < 0.05)
        }
        // Spostandosi di uno schermo e mezzo in sei decimi di secondo: la segue, e quando ci si ferma si ferma anche lei
        val seen = watch(120f, 3.0, tight = false) { t -> 1.5 * ((t - 0.5) / 0.6).coerceIn(0.0, 1.0) }
        val half = seen.indexOfFirst { it > 0.75 } * vsync / 1e9
        assertTrue("a metà strada è indietro di ${half - 0.8} s", half - 0.8 < 0.24)
        assertTrue("si ferma a ${seen.last()}", seen.last() in 1.25..1.5)
        val stopped = seen.drop(((1.1 + 0.45) / (vsync / 1e9)).toInt())
        assertTrue("dopo mezzo secondo scivola ancora di ${stopped.max() - stopped.min()}", stopped.max() - stopped.min() < 0.05)
        for (i in 1 until seen.size) assertTrue("non torna mai indietro", seen[i] - seen[i - 1] > -1e-6)
    }

    @Test
    fun `accendendo e spegnendo la mano l'immagine non salta`() {
        val hold = HoldStill()
        val shown = ln(120.0)
        val frame = ln(30.0)
        val screen = exp(-shown)
        var n = 1_000_000_000L
        var before = 0.0
        for (i in 0 until 900) {
            val t = i * vsync / 1e9
            val scene = -(0.25 * sin(2 * PI * 0.5 * t)) * screen
            hold.update(n, scene, 0.0, shown, frame, 0.0, true, hand = i / 180 % 2 == 1)
            val seen = (hold.x - scene) / screen - 0.0
            if (i > 0) assertTrue("salto di ${abs(seen - before)} a $t s", abs(seen - before) < 0.02)
            before = seen
            n += vsync
        }
    }

    @Test
    fun `il misuratore sente il tremito e non gli spostamenti`() {
        val m = ShakeMeter()
        var n = 1_000_000_000L
        for (i in 0 until 1200) {
            val t = i * vsync / 1e9
            // Nella fotocamera un tremito di tre volte al secondo, sullo schermo solo uno spostamento lento
            m.feel(n, 0.03 * sin(2 * PI * 3 * t), 0.0, 0.1 * t, 0.0, true)
            n += vsync
        }
        assertEquals("il tremito", 2.1, m.taken, 0.35)
        assertTrue("lo spostamento ${m.shown}", m.shown < 1.2)
        val before = m.seconds
        m.feel(n + 2_000_000_000L, 5.0, 0.0, 5.0, 0.0, true)
        m.feel(n + 2_008_000_000L, 9.0, 0.0, 9.0, 0.0, false)
        assertEquals("dopo una pausa o durante uno zoom non si conta", before, m.seconds, 0.0)
    }

    @Test
    fun `spegnendola l'immagine torna al centro`() {
        val hold = HoldStill()
        val shown = ln(30.0)
        val frame = ln(30.0 / HoldStill.room(30f))
        var n = 1_000_000_000L
        hold.update(n, 0.0, 0.0, shown, frame, 0.0, true)
        repeat(30) { n += vsync; hold.update(n, 0.08 / 30, 0.0, shown, frame, 0.0, true) }
        assertEquals(0.08 / 30, hold.x, 1e-6)
        repeat(200) { n += vsync; hold.update(n, 0.08 / 30, 0.0, shown, frame, 0.0, false) }
        assertEquals(0.0, hold.x, 0.0)
        assertFalse(hold.moving)
    }

    @Test
    fun `il margine chiesto alla fotocamera cresce senza salti`() {
        assertEquals(1f, HoldStill.room(5f), 0f)
        assertEquals("a 10x tutto il dettaglio", 1f, HoldStill.room(10f), 1e-6f)
        assertEquals(1.24f, HoldStill.room(15f), 0.001f)
        assertEquals(1.5f, HoldStill.room(30f), 0.001f)
        assertEquals(1.5f, HoldStill.room(120f), 0.001f)
        var z = 10f
        var before = 10f
        while (z < 120f) {
            val camera = z / HoldStill.room(z)
            assertTrue("ingrandendo la fotocamera non si allarga mai (${z}x)", camera >= before - 1e-3f)
            before = camera
            z *= 1.002f
        }
    }

    // ------------------------------------------------------------------ il ritaglio della foto

    @Test
    fun `la foto si ritaglia dove guardava il mirino, comunque siano girati i pixel`() {
        // Un punto in alto a destra nel sensore, girando in senso orario, finisce in basso a destra
        assertArrayEquals(floatArrayOf(0.8f, 0.9f), StillCrop.turned(0.9f, 0.2f, 90), 1e-6f)
        assertArrayEquals(floatArrayOf(0.1f, 0.8f), StillCrop.turned(0.9f, 0.2f, 180), 1e-6f)
        assertArrayEquals(floatArrayOf(0.2f, 0.1f), StillCrop.turned(0.9f, 0.2f, 270), 1e-6f)
        assertArrayEquals(floatArrayOf(0.9f, 0.2f), StillCrop.turned(0.9f, 0.2f, 360), 1e-6f)
        for (d in listOf(0, 90, 180, 270)) {
            val a = StillCrop.turned(0.63f, 0.28f, d)
            assertArrayEquals("andata e ritorno di $d gradi", floatArrayOf(0.63f, 0.28f), StillCrop.turned(a[0], a[1], 360 - d), 1e-6f)
        }
        assertEquals("pixel come escono dal sensore, dritti solo per chi guarda", 0, StillCrop.alreadyTurned(90, 90))
        assertEquals("pixel già girati dal telefono", 90, StillCrop.alreadyTurned(90, 0))
        assertEquals(270, StillCrop.alreadyTurned(0, 90))
    }

    @Test
    fun `il ritaglio resta dentro la foto e non cambia misura`() {
        assertArrayEquals("al centro", intArrayOf(1000, 750, 3000, 2250), StillCrop.rect(4000, 3000, 2f, 0.5f, 0.5f))
        assertArrayEquals("spostato", intArrayOf(1400, 600, 3400, 2100), StillCrop.rect(4000, 3000, 2f, 0.6f, 0.45f))
        for (x in listOf(-1f, 0f, 0.05f, 0.95f, 2f)) for (y in listOf(0f, 0.5f, 1f)) for (k in listOf(1f, 1.24f, 1.5f, 4f)) {
            val r = StillCrop.rect(4080, 3072, k, x, y)
            assertTrue(r[0] >= 0 && r[1] >= 0 && r[2] <= 4080 && r[3] <= 3072)
            assertEquals(4080 / k, (r[2] - r[0]).toFloat(), 1f)
            assertEquals(3072 / k, (r[3] - r[1]).toFloat(), 1f)
        }
    }

    // ------------------------------------------------------------------ la misura fine

    @Test
    fun `con la grana la misura fine non finisce sempre a mezzo punto`() {
        val a = LensAligner(144, 192)
        val rnd = java.util.Random(4)
        val spots = DoubleArray(6400) { rnd.nextDouble() - 0.5 }
        // Macchie larghe sei punti, e sopra molta grana: diversa in ogni immagine, come al buio o a 120x
        fun scene(x: Double, y: Double): Double {
            val u = x / 6 + 40
            val v = y / 6 + 40
            val i = Math.floor(u).toInt()
            val j = Math.floor(v).toInt()
            fun at(m: Int, n: Int) = spots[Math.floorMod(n, 80) * 80 + Math.floorMod(m, 80)]
            val p = (u - i) * (u - i) * (3 - 2 * (u - i))
            val q = (v - j) * (v - j) * (3 - 2 * (v - j))
            return 110 + 50 * ((at(i, j) * (1 - p) + at(i + 1, j) * p) * (1 - q) + (at(i, j + 1) * (1 - p) + at(i + 1, j + 1) * p) * q)
        }
        fun paint(w: Int, h: Int, dx: Double, dy: Double) = ByteArray(w * h * 4).also { b ->
            for (y in 0 until h) for (x in 0 until w) {
                val v = (scene(x - (w - 1) / 2.0 + dx, y - (h - 1) / 2.0 + dy) + rnd.nextGaussian() * 3.0).toInt().coerceIn(0, 255).toByte()
                val i = (y * w + x) * 4
                for (k in 0..2) b[i + k] = v
                b[i + 3] = -1
            }
        }
        var worst = 0.0
        for (k in 0..10) {
            val shift = k * 0.1
            val m = a.match(paint(144, 192, shift, -shift / 2), paint(a.canvasW, a.canvasH, 0.0, 0.0), far = false, fine = true)
            assertTrue("trovato a $shift", m.found)
            worst = max(worst, max(abs(m.shiftX * 144 - shift), abs(m.shiftY * 192 + shift / 2)))
        }
        assertTrue("errore massimo $worst punti", worst < 0.06)
    }

    // ------------------------------------------------------------------ la Macro automatica

    private class Clock { var t = 10_000_000_000L }

    private fun MacroWatch.see(c: Clock, seconds: Double, distance: Float, wide: Boolean = false, sharp: Boolean = true, dark: Boolean = false) {
        val end = c.t + (seconds * 1e9).toLong()
        while (c.t < end) { update(c.t, distance, 5f, wide, sharp, dark); c.t += 33_000_000L }
    }

    @Test
    fun `la Macro si accende da vicino e si spegne allontanandosi`() {
        val c = Clock()
        val m = MacroWatch()
        m.see(c, 2.0, 1f)
        assertFalse("lontano no", m.near)
        m.see(c, 0.2, 5f, sharp = false)
        assertFalse("un attimo solo no", m.near)
        m.see(c, 0.5, 5f, sharp = false)
        assertTrue("al limite e ancora sfocata: è vicino", m.near)
        m.see(c, 2.0, 8f, wide = true)
        assertTrue("resta", m.near)
        m.see(c, 1.0, 1.5f, wide = true)
        assertFalse("allontanandosi torna la lente di prima", m.near)
    }

    @Test
    fun `spenta a mano la Macro non torna finché non ci si allontana`() {
        val c = Clock()
        val m = MacroWatch()
        m.see(c, 1.0, 5f, sharp = false)
        assertTrue(m.near)
        m.dismiss()
        m.see(c, 4.0, 5f, sharp = false)
        assertFalse("lo ha deciso chi scatta", m.near)
        m.see(c, 1.0, 1f)
        m.see(c, 2.0, 5f, sharp = false)
        assertTrue("un altro soggetto vicino", m.near)
    }

    @Test
    fun `se il fuoco stava solo cercando la Macro non va avanti e indietro`() {
        val c = Clock()
        val m = MacroWatch()
        m.see(c, 1.0, 5f, sharp = false)
        assertTrue(m.near)
        m.see(c, 1.0, 1f, wide = true)
        assertFalse(m.near)
        m.see(c, 3.0, 5f, sharp = false)
        assertFalse("per qualche secondo non ci ricasca", m.near)
        m.see(c, 8.0, 5f, sharp = false)
        assertTrue("se il soggetto è davvero vicino poi si accende", m.near)
    }

    @Test
    fun `al buio la Macro aspetta di essere sicura`() {
        val c = Clock()
        val m = MacroWatch()
        m.see(c, 1.0, 5f, sharp = false, dark = true)
        assertFalse(m.near)
        m.see(c, 1.0, 5f, sharp = false, dark = true)
        assertTrue(m.near)
    }

    @Test
    fun `dove il telefono non dice la distanza la Macro non si accende da sola`() {
        val m = MacroWatch()
        var t = 1_000_000_000L
        repeat(200) { m.update(t, 0f, 0f, wide = false, sharp = false, dark = false); t += 33_000_000L }
        assertFalse(m.near)
    }
}
