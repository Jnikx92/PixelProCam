package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Il bianco del mirino fermo durante gli zoom, con una fotocamera finta che cambia idea come quella di Nico. */
class SteadyWhiteTest {

    private val turn = floatArrayOf(1.72f, -0.55f, -0.17f, -0.21f, 1.49f, -0.28f, 0.03f, -0.52f, 1.49f)
    private val other = floatArrayOf(1.58f, -0.45f, -0.13f, -0.25f, 1.55f, -0.30f, 0.01f, -0.48f, 1.47f)
    private val wall = doubleArrayOf(0.21, 0.40, 0.26)

    private fun recipe(red: Double, blue: Double, m: FloatArray = turn) = SteadyWhite.recipe(red.toFloat(), 1f, blue.toFloat(), m)!!

    /** Il colore lineare di un muro nel fotogramma ricavato con questa ricetta. */
    private fun frame(r: DoubleArray, sensor: DoubleArray = wall) = DoubleArray(3) { i -> (0..2).sumOf { r[i * 3 + it] * sensor[it] } }

    private fun shown(w: SteadyWhite, r: DoubleArray, sensor: DoubleArray = wall): DoubleArray {
        val m = FloatArray(9)
        w.write(m)
        val f = frame(r, sensor)
        return DoubleArray(3) { i -> m[i] * f[0] + m[3 + i] * f[1] + m[6 + i] * f[2] }
    }

    private fun tint(c: DoubleArray) = doubleArrayOf(ln(c[0] / c[1]), ln(c[2] / c[1]))

    /** Gli fa vedere dieci confronti in cui i colori seguono le ricette ([honest]) o vanno per conto loro. */
    private fun teach(w: SteadyWhite, honest: Boolean = true, times: Int = 10) {
        val rnd = java.util.Random(4)
        repeat(times) {
            val a = recipe(1.9 * exp(rnd.nextGaussian() * 0.12), 2.1 * exp(rnd.nextGaussian() * 0.12))
            val b = recipe(1.9 * exp(rnd.nextGaussian() * 0.12), 2.1 * exp(rnd.nextGaussian() * 0.12))
            fun seen(r: DoubleArray) = FloatArray(3) { (frame(r)[it].coerceIn(0.0, 1.0).pow(1 / 2.2) * 255).toFloat() }
            val from = seen(a)
            val to = if (honest) seen(b) else seen(recipe(1.9 * exp(rnd.nextGaussian() * 0.12), 2.1 * exp(rnd.nextGaussian() * 0.12)))
            val step = DoubleArray(3) { ln((to[it] + 4.0) / (from[it] + 4.0)) }
            w.judge(a, b, from, step[0] - step[1] + rnd.nextGaussian() * 0.01, step[2] - step[1] + rnd.nextGaussian() * 0.01)
        }
    }

    @Test
    fun `durante uno zoom i colori restano quelli, poi tornano piano a quelli del telefono`() {
        val w = SteadyWhite()
        teach(w)
        assertTrue("i colori seguono le ricette", w.trusted)
        var n = 5_000_000_000L
        val first = recipe(1.9, 2.1)
        repeat(240) { n += 8_333_333L; w.show(first, "2/6.9", n, zooming = false) }
        val before = tint(shown(w, first))
        // Un secondo di zoom: il telefono cambia i guadagni del venti per cento, a scalini, un fotogramma ogni quattro aggiornamenti
        var now = first
        var worst = 0.0
        for (i in 0 until 120) {
            n += 8_333_333L
            if (i % 4 == 0) now = recipe(1.9 * (1 + 0.22 * sin(i / 14.0)), 2.1 * (1 - 0.25 * sin(i / 11.0)))
            w.show(now, "2/6.9", n, zooming = true)
            val t = tint(shown(w, now))
            worst = max(worst, max(abs(t[0] - before[0]), abs(t[1] - before[1])))
        }
        assertTrue("durante lo zoom la tinta si sposta di $worst", worst < 0.02)
        val phone = tint(frame(now))
        assertTrue("il telefono invece l'ha cambiata", abs(phone[0] - before[0]) > 0.04 || abs(phone[1] - before[1]) > 0.04)
        // Poi ci si arriva piano: mai di colpo, e alla fine il mirino ha i colori della foto
        var last = tint(shown(w, now))
        for (i in 0 until 1200) {
            n += 8_333_333L
            w.show(now, "2/6.9", n, zooming = false)
            val t = tint(shown(w, now))
            assertTrue("salto di ${abs(t[0] - last[0])}", abs(t[0] - last[0]) < 0.006 && abs(t[1] - last[1]) < 0.006)
            last = t
        }
        assertEquals(phone[0], last[0], 0.01)
        assertEquals(phone[1], last[1], 0.01)
        assertFalse("a riposo non resta niente da correggere", w.active)
    }

    @Test
    fun `senza prove, o se i colori non seguono le ricette, non si tocca niente`() {
        for (honest in listOf(null, false)) {
            val w = SteadyWhite()
            if (honest != null) teach(w, honest, 40)
            assertFalse(w.trusted)
            var n = 5_000_000_000L
            w.show(recipe(1.9, 2.1), "2/6.9", n, zooming = true)
            repeat(50) { n += 33_000_000L; w.show(recipe(1.9 + it * 0.01, 2.1 - it * 0.01), "2/6.9", n, zooming = true) }
            assertFalse("i colori restano quelli del telefono", w.active)
        }
    }

    @Test
    fun `cambiando lente la correzione continua, e un'immagine messa da parte prende gli stessi colori`() {
        val w = SteadyWhite()
        teach(w)
        var n = 5_000_000_000L
        val start = recipe(1.9, 2.1)
        repeat(200) { n += 8_333_333L; w.show(start, "2/6.9", n, zooming = false) }
        val before = tint(shown(w, start))
        val moved = recipe(1.6, 2.5)
        repeat(10) { n += 8_333_333L; w.show(moved, "2/6.9", n, zooming = true) }
        val held = FloatArray(9).also { w.write(it) }
        // L'altra lente ha un'altra ricetta per lo stesso bianco: non è un cambiamento da correggere
        repeat(10) { n += 8_333_333L; w.show(recipe(2.2, 1.8, other), "4/19.52", n, zooming = true) }
        val after = FloatArray(9).also { w.write(it) }
        for (i in 0..8) assertEquals(held[i], after[i], 1e-5f)
        // L'immagine larga di prima, ripresa con la ricetta di partenza: sullo schermo ha i colori che aveva
        val m = FloatArray(9)
        assertTrue(w.write(start, "2/6.9", m))
        val f = frame(start)
        val t = tint(DoubleArray(3) { i -> m[i] * f[0] + m[3 + i] * f[1] + m[6 + i] * f[2] })
        assertEquals(before[0], t[0], 0.02)
        assertEquals(before[1], t[1], 0.02)
    }

    @Test
    fun `ciò che si è imparato resta tra un'apertura e l'altra`() {
        val w = SteadyWhite()
        assertEquals(null, w.learned())
        teach(w, times = 30)
        val memory = LensMemory()
        memory.white = w.learned()
        val again = LensMemory()
        again.restore(memory.save())
        val next = SteadyWhite()
        next.remember(again.white!!)
        assertTrue("si fida da subito", next.trusted)
        next.restart()
        assertTrue("anche dopo aver cambiato modalità", next.trusted)
        val odd = SteadyWhite()
        odd.remember(doubleArrayOf(5.0, Double.NaN, 1.0, 1.0))
        odd.remember(doubleArrayOf(-3.0, 1.0, 1.0, 1.0))
        odd.remember(doubleArrayOf(9.0))
        assertFalse("una memoria rovinata non conta", odd.hasLearned)
    }

    @Test
    fun `con ricette senza senso non succede niente di strano`() {
        assertEquals(null, SteadyWhite.recipe(0f, 1f, 1f, turn))
        assertEquals(null, SteadyWhite.recipe(Float.NaN, 1f, 1f, turn))
        val w = SteadyWhite()
        teach(w)
        val rnd = java.util.Random(9)
        var n = 1_000_000_000L
        val out = FloatArray(9)
        repeat(4000) {
            n += (rnd.nextDouble() * 40e6).toLong()
            val m = FloatArray(9) { (rnd.nextGaussian() * 1.4).toFloat() }
            val r = SteadyWhite.recipe((rnd.nextDouble() * 6).toFloat(), 1f, (rnd.nextDouble() * 6).toFloat(), if (rnd.nextInt(4) == 0) null else m)
            w.show(r, if (rnd.nextInt(6) == 0) null else listOf("a", "b", "c")[rnd.nextInt(3)], n, rnd.nextBoolean(), rnd.nextDouble() * 3)
            w.write(out)
            assertTrue(out.all { it.isFinite() })
            for (r3 in 0..2) assertTrue("un grigio cambia troppo", out[r3] + out[3 + r3] + out[6 + r3] in 0.4f..2.3f)
            w.write(r, "a", out)
            assertTrue(out.all { it.isFinite() })
            if (rnd.nextInt(200) == 0) w.restart()
        }
    }
}
