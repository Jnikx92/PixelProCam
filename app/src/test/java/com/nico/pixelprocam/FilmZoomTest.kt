package com.nico.pixelprocam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/** Nel filmato lo zoom deve ripetere il movimento del dito senza esitare, usando solo immagini vere. */
class FilmZoomTest {

    private class Filmed(val t: Double, val zoom: Double, val wall: Double)

    private val starts = doubleArrayOf(0.0, ln(5.0))
    private fun zoneOf(zoom: Double) = if (zoom < 0.999) 0 else if (zoom < 4.99) 1 else 2

    /** [path] = (millisecondo, zoom) del dito. Ritardi della fotocamera: [same] sulla stessa lente, [lens] se se ne accende un'altra. */
    private fun film(path: List<Pair<Double, Double>>, fps: Double, same: Double, lens: Double, until: Double = 2400.0, film: FilmZoom = FilmZoom()): List<Filmed> {
        film.lensStarts = starts
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()
        fun finger(t: Double): Double {
            var z = path[0].second
            for ((a, b) in path.zipWithNext()) {
                if (t >= b.first) z = b.second else {
                    if (t > a.first) {
                        val x = (t - a.first) / (b.first - a.first)
                        z = exp(ln(a.second) + (ln(b.second) - ln(a.second)) * x * x * (3 - 2 * x))
                    }
                    break
                }
            }
            return z
        }
        val asked = arrayListOf(-9e3 to path[0].second)
        val out = ArrayList<Filmed>()
        var screen = -500.0
        var frame = -500.0
        var zone = zoneOf(path[0].second)
        var wall = path[0].second
        while (screen < until) {
            val z = finger(screen)
            if (abs(z - asked.last().second) > 0.002 || (z == path.last().second && z != asked.last().second)) {
                asked.add(screen to z)
                film.onAsked(ns(screen), ln(z))
            }
            film.onShown(ns(screen), ln(z))
            while (frame <= screen) {
                // La lente in uso arriva fin dove può, poi aspetta che si accenda l'altra
                val now = asked.last { it.first <= frame - same || it === asked[0] }.second
                if (zoneOf(now) != zone) {
                    val since = asked.first { a -> zoneOf(a.second) == zoneOf(now) && asked.none { it.first > a.first && it.first <= frame - same && zoneOf(it.second) != zoneOf(now) } }.first
                    if (frame >= since + lens) {
                        zone = zoneOf(now)
                        wall = now
                    } else if (zoneOf(now) < zone) wall = max(now, exp(starts[zone - 1]))
                } else wall = now
                out.add(Filmed(frame, exp(film.next(ns(frame), ln(wall), 0.0)), wall))
                frame += 1000 / fps
            }
            screen += 1000 / 60.0
        }
        return out
    }

    private fun check(path: List<Pair<Double, Double>>, mostLate: Double, warm: Boolean = true) {
        for (fps in listOf(30.0, 60.0)) for ((same, lens) in listOf(150.0 to 229.0, 190.0 to 346.0)) {
            val film = FilmZoom()
            // La prima volta i ritardi non li conosce ancora: dopo un paio di zoom sì
            if (warm) repeat(3) {
                film(path, fps, same, lens, film = film)
                film.reset()
            }
            val seen = film(path, fps, same, lens, film = film)
            val from = path[path.size - 2].second
            val to = path.last().second
            val name = "$from > $to a $fps, ritardi $same $lens"
            for (f in seen) assertTrue("$name: bordo scoperto a ${f.t}", f.zoom >= f.wall * 0.9999)
            val late = seen.filter { it.t >= path[path.size - 2].first }
            for ((a, b) in late.zipWithNext()) assertTrue("$name: torna indietro a ${b.t}", ln(b.zoom) <= ln(a.zoom) + 1e-4)
            assertEquals("$name: arrivo", to, late.last().zoom, to * 0.002)
            val total = ln(from) - ln(to)
            val done = late.map { (ln(from) - ln(it.zoom)) / total }
            val begins = done.indexOfFirst { it > 0.03 }
            val ends = done.indexOfFirst { it > 0.97 }
            val middle = (begins..ends).map { done[it] }.zipWithNext { a, b -> b - a }
            val usual = middle.average()
            for (k in 1 until middle.size - 1) assertTrue("$name: esita (${middle.map { "%.3f".format(it) }})", middle[k] > usual * 0.28)
            assertTrue("$name: finisce dopo ${late[ends].t - path.last().first}", late[ends].t - path.last().first < mostLate)
        }
    }

    @Test
    fun indietroSullaStessaLente() = check(listOf(0.0 to 4.0, 700.0 to 4.0, 900.0 to 1.2), 330.0)

    @Test
    fun indietroPassandoPerUnaLente() = check(listOf(0.0 to 10.0, 700.0 to 10.0, 900.0 to 1.0), 520.0)

    @Test
    fun indietroDiCorsaPerTutteLeLenti() = check(listOf(0.0 to 5.0, 700.0 to 5.0, 830.0 to 0.5), 560.0)

    @Test
    fun indietroPiano() = check(listOf(0.0 to 8.0, 700.0 to 8.0, 1600.0 to 1.5), 480.0)

    @Test
    fun avantiInsiemeAlMirino() {
        val seen = film(listOf(0.0 to 1.0, 700.0 to 1.0, 950.0 to 5.0), 60.0, 150.0, 300.0)
        for (f in seen) assertTrue(f.zoom >= f.wall * 0.9999)
        val end = seen.first { it.zoom > 4.95 }
        assertTrue("arriva a ${end.t}", end.t < 990.0)
    }

    @Test
    fun cambiandoIdeaNonResta() {
        // Indietro e subito avanti: il filmato torna insieme al mirino appena lo incrocia
        val film = FilmZoom()
        val seen = film(listOf(0.0 to 4.0, 700.0 to 4.0, 850.0 to 2.0, 1000.0 to 4.0), 60.0, 150.0, 229.0, film = film)
        for (f in seen) assertTrue(f.zoom >= f.wall * 0.9999)
        for ((a, b) in seen.zipWithNext()) assertTrue("salto a ${b.t}", abs(ln(b.zoom) - ln(a.zoom)) < 0.20)
        assertEquals(4.0, seen.last().zoom, 0.01)
        assertFalse(film.behind)
    }

    @Test
    fun fermoRestaFermo() {
        val seen = film(listOf(0.0 to 3.0, 1.0 to 3.0), 60.0, 150.0, 229.0, until = 1200.0)
        for (f in seen) assertEquals(3.0, f.zoom, 1e-6)
    }
}
