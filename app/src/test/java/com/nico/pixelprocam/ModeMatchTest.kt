package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cambio di modalità: l'immagine di prima e quella nuova devono combaciare, e restare attaccate mentre la vecchia svanisce. */
class ModeMatchTest {

    /** La scena, con macchie di ogni misura: [x] e [y] in larghezze del sensore dal centro. */
    private fun scene(x: Float, y: Float): Int {
        var v = 128.0
        v += 34 * sin(x * 9.0 + 1.3 * sin(y * 7.0)) + 27 * sin(y * 13.0 - 2.1 * sin(x * 5.0 + 1.0)) + 17 * sin(x * 31.0 + y * 23.0)
        if (x + 0.3f * y > 0.22f) v += 45
        if (y > 0.31f && x < 0.05f) v -= 50
        val g = v.toInt().coerceIn(0, 255)
        return (255 shl 24) or (g shl 16) or ((g * 9 / 10) shl 8) or (g * 8 / 10)
    }

    /** Ciò che si vede: [width] = quanta larghezza del sensore sta nell'immagine, centrata in [cx], [cy]. */
    private fun shot(aspect: Float, width: Float, cx: Float = 0f, cy: Float = 0f): ModeMatch.Small {
        val w = 270
        val h = (w / aspect).toInt()
        val px = IntArray(w * h) { scene(cx + ((it % w + 0.5f) / w - 0.5f) * width, cy + ((it / w + 0.5f) / h - 0.5f) * width / aspect) }
        return ModeMatch.Small(w, h, px)
    }

    private val photo = 0.75f
    private val video = 0.5625f

    @Test
    fun `da video a foto si trova il margine della stabilizzazione e lo spostamento della mano`() {
        // Il margine che si tiene la stabilizzazione cambia da telefono a telefono, e può anche non esserci
        for (margin in floatArrayOf(1f, 1.08f, 1.16f, 1.25f)) {
            val fit = ModeMatch().find(shot(video, 0.75f / margin, 0.01f, -0.008f), shot(photo, 1f), photo, 1f)
            assertTrue("margine $margin", fit.seen)
            assertEquals(1f / margin, fit.extra, 0.008f)
            // Il centro della vecchia sta nella nuova un po' a destra e in alto
            assertEquals(0.01f, fit.x, 0.004f)
            assertEquals(-0.008f * photo, fit.y, 0.004f)
        }
    }

    @Test
    fun `quando non si riconosce niente vale l'ultima misura`() {
        val match = ModeMatch()
        assertTrue(match.find(shot(video, 0.75f / 1.1f), shot(photo, 1f), photo, 1f, "Video>Foto").seen)
        val dark = ModeMatch.Small(270, 480, IntArray(270 * 480) { 0xFF101010.toInt() })
        val fit = match.find(dark, ModeMatch.Small(270, 360, IntArray(270 * 360) { 0xFF101010.toInt() }), photo, 1f, "Video>Foto")
        assertTrue(!fit.seen)
        assertEquals(1f / 1.1f, fit.extra, 0.01f)
    }

    @Test
    fun `da foto a video la vecchia va avvicinata`() {
        for (margin in floatArrayOf(1f, 1.08f, 1.16f, 1.25f)) {
            val fit = ModeMatch().find(shot(photo, 1f), shot(video, 0.75f / margin, 0.01f, 0.006f), video, 1f)
            assertTrue("margine $margin", fit.seen)
            assertEquals(margin, fit.extra, 0.01f)
        }
    }

    @Test
    fun `senza niente da riconoscere valgono i conti`() {
        val dark = ModeMatch.Small(270, 360, IntArray(270 * 360) { 0xFF101010.toInt() })
        val fit = ModeMatch().find(dark, ModeMatch.Small(270, 360, IntArray(270 * 360) { 0xFF101010.toInt() }), photo, 1f)
        assertTrue(!fit.seen && fit.extra == 1f && fit.x == 0f)
    }

    /** Dove finisce sullo schermo un punto della scena, nella vecchia e nella nuova, a ogni passo. */
    private fun play(fit: ModeMatch.Fit, old: Float, new: Float, k: Float, hz: Int): List<FloatArray> {
        val p = ModeMatch.Passage(fit, old, new, 1f, 1f, 0f, 0f)
        val veil = ModeMatch.Veil()
        veil.cover()
        repeat(hz / 4) { veil.step(1f / hz) }
        val out = ArrayList<FloatArray>()
        val frame = if (new == photo) 360f / 480f else 360f / 640f
        var more = true
        while (more) {
            val moves = p.step(1f / hz, frame, 1f)
            if (p.joined) veil.lift(p.fade)
            more = veil.step(1f / hz) || moves
            // Un punto a x = 0,3 nella vecchia sta nella nuova a 0,3 * k + spostamento
            val inNew = 0.3f * k + fit.x
            out.add(floatArrayOf(p.oldX + p.oldScale * 0.3f, p.newX + p.newScale * inNew, veil.old, p.newScale, p.newX, veil.dim))
            assertTrue("troppo lungo", out.size < hz)
        }
        return out
    }

    @Test
    fun `mentre la vecchia svanisce le due immagini restano attaccate`() {
        for (hz in intArrayOf(60, 120)) {
            // Da video a foto: la nuova parte ingrandita 1,44 volte e si apre
            val opens = play(ModeMatch.Fit(1f / 1.08f, 0.012f, -0.006f, true), video, photo, 0.75f / 1.08f, hz)
            assertEquals(1.44f, opens.first()[3], 0.03f)
            for (f in opens) if (f[2] > 0.03f) assertTrue("doppia di ${f[0] - f[1]}", abs(f[0] - f[1]) < 0.004f)
            assertEquals(1f, opens.last()[3], 1e-4f)
            assertEquals(0f, opens.last()[4], 1e-4f)
            assertEquals(0f, opens.last()[5], 1e-4f)
            // La nuova non scopre mai il nero attorno a sé
            for (f in opens) assertTrue(f[3] >= 1f && abs(f[4]) <= (f[3] - 1f) / 2f + 1e-4f)
            // Nessun passo brusco: si apre piano
            for (i in 1 until opens.size) assertTrue(opens[i - 1][3] - opens[i][3] < 3.2f / hz)

            // Da foto a video: la vecchia raggiunge la nuova prima di svanire
            val joins = play(ModeMatch.Fit(1.08f, 0.01f, 0f, true), photo, video, 1.08f, hz)
            for (f in joins) {
                assertEquals(1f, f[3], 1e-4f)
                if (f[2] < 0.36f && f[2] > 0.02f) assertTrue("doppia di ${f[0] - f[1]}", abs(f[0] - f[1]) < 0.007f)
            }
        }
    }

    /** La luce che si vede in un punto bianco della vecchia e della nuova: copertura, immagine dal vivo, velo scuro davanti a tutte e due. */
    private fun ModeMatch.Veil.shown(base: Float, live: Float = 1f): Float = (1f - dim) * (old * base + (1f - old) * live)

    /** Cambiando modalità la luce cala e risale senza mai uno scalino, e aspettando a lungo non si ferma di colpo. */
    @Test
    fun `la luce del passaggio non fa scalini`() {
        for (hz in intArrayOf(60, 120)) for (wait in floatArrayOf(0.02f, 0.1f, 0.3f, 0.6f, 1.5f)) {
            val veil = ModeMatch.Veil()
            veil.cover()
            var before = 1f
            val all = ArrayList<Float>()
            repeat((wait * hz).toInt()) {
                assertTrue(veil.step(1f / hz))
                val now = veil.shown(1f)
                assertTrue("aspettando la luce risale", now <= before + 1e-5f)
                all.add(now); before = now
            }
            assertTrue("si scurisce troppo: $before", before >= ModeMatch.DIM - 1e-4f)
            veil.lift()
            var steps = 0
            while (veil.step(1f / hz)) {
                val now = veil.shown(1f)
                assertTrue("sciogliendosi la luce cala di ${before - now}", now >= before - 0.004f)
                assertTrue("scalino di ${now - before} a $hz", abs(now - before) < 3.4f / hz)
                veil.lift()
                all.add(now); before = now; steps++
                assertTrue("troppo lungo", steps < hz)
            }
            assertEquals(0f, veil.old, 1e-4f)
            assertEquals(0f, veil.dim, 1e-4f)
        }
    }

    /** Cambiando ancora a metà si copre con ciò che si vede: la luce continua da lì, e dopo tanti cambi di fila non è diventato buio. */
    @Test
    fun `cambiando tante volte di fila la luce continua da dove e'`() {
        val hz = 120
        val veil = ModeMatch.Veil()
        veil.cover()
        var before = 1f
        var base = 1f
        for (turn in 0 until 12) {
            repeat(10 + turn * 4) { veil.step(1f / hz); val now = veil.shown(base); assertTrue("scalino ${now - before} al cambio $turn", abs(now - before) < 0.03f); before = now }
            veil.lift()
            repeat(6 + (turn * 7) % 19) { veil.step(1f / hz); val now = veil.shown(base); assertTrue("scalino ${now - before} al cambio $turn", abs(now - before) < 0.03f); before = now }
            // Ciò che si vede diventa la nuova copertura
            base = veil.shown(base)
            assertEquals("la luce dichiarata non è quella che si vede", base, veil.light, 0.02f)
            veil.cover(veil.light)
            assertEquals(1f, veil.old, 1e-6f)
            assertTrue("troppo buio: $base", base > ModeMatch.DIM - 0.03f)
        }
    }
}
