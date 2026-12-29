package com.nico.pixelprocam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max

/**
 * Lo zoom deve scorrere senza salti anche se la fotocamera risponde tardi. La fotocamera finta di questi test ha i ritardi
 * misurati fotogramma per fotogramma in un video girato sul Pixel 11 Pro XL.
 */
class ZoomFluidityTest {

    // ------------------------------------------------------------------ fotocamera finta

    private class Frame(val ts: Double, val arrives: Double, val dataAt: Double, val zoom: Double, val lens: Int)

    /** Un aggiornamento dello schermo: istante, zoom mostrato, zoom e lente del fotogramma usato. */
    private class Shown(val t: Double, val zoom: Double, val frameZoom: Double, val lens: Int, val known: Boolean)

    private fun lensFor(zoom: Double) = if (zoom < 0.999) 0 else if (zoom < 4.99) 1 else 2

    /**
     * [taps] = (millisecondo, zoom toccato); il primo è lo zoom di partenza. [scrub] = dito sul carosello. Ritorna quello
     * che si vede a ogni aggiornamento dello schermo.
     */
    private fun play(
        taps: List<Pair<Double, Double>>, fps: Double, hz: Double = 60.0, until: Double = 1800.0, seed: Long = 1L,
        dataLate: Double = -5.0, scrub: ((Double) -> Double)? = null
    ): List<Shown> {
        val latency = if (fps > 25) 150.0 else 190.0
        val wake = doubleArrayOf(216.0, 229.0, 346.0) // accensione di ultragrandangolo, principale, teleobiettivo
        val random = Random(seed)
        val model = ZoomSyncModel()
        val starts = doubleArrayOf(0.0, ln(5.0))
        model.lensStarts = starts
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()

        val first = taps[0].second
        val commands = arrayListOf(-9e3 to first)
        var sent = first
        var sentAt = -1e9
        fun send(t: Double, zoom: Double, always: Boolean) {
            if (zoom == sent || (!always && abs(zoom - sent) < 0.003)) return
            commands.add(t to zoom)
            sent = zoom
            sentAt = t
            model.onCameraCommand(zoom.toFloat(), ns(t))
        }

        var lens = lensFor(first)
        var zoomNow = first
        val images = ArrayList<Frame>()
        val data = ArrayList<Frame>()
        val ring = ArrayList<Frame>()
        val out = ArrayList<Shown>()
        film.clear()
        val plan = ZoomSyncModel.Plan()
        var ramp: ZoomRamp? = null
        var rampAt = 0.0
        var cameraFrom = 0.0
        var target = first
        var nextTap = 1
        var showing: Frame? = null
        var t = -600.0
        var uiAt = t
        var frameAt = t
        model.onDesiredZoom(first.toFloat(), ns(t - 1))
        while (t < until) {
            if (t >= uiAt) {
                uiAt += 1000.0 / 60
                if (scrub != null) {
                    val want = scrub(t)
                    model.onDesiredZoom(want.toFloat(), ns(t))
                    if (t - sentAt >= 12) send(t, model.cameraZoomForScrub(want.toFloat(), ns(t)).toDouble().coerceIn(0.5, 30.0), false)
                }
                if (nextTap < taps.size && t >= taps[nextTap].first) {
                    target = taps[nextTap++].second
                    val from = ln(model.shownZoom(first.toFloat()).toDouble())
                    val r = ZoomRamp(from, ln(target), ZoomRamp.secondsFor(from, ln(target)))
                    ramp = r
                    rampAt = t
                    cameraFrom = ln(sent)
                    model.startRamp(target.toFloat(), r.seconds, ns(t))
                }
                ramp?.let { r ->
                    val s = (t - rampAt) / 1000
                    if (t - sentAt >= 15.9 || s == 0.0) send(t, exp(r.cameraAt(s, model.latencyMs() / 1000.0, starts, cameraFrom)), false)
                    if (s > r.seconds) {
                        send(t, target, true)
                        model.onDesiredZoom(target.toFloat(), ns(t))
                        ramp = null
                    }
                }
            }
            while (frameAt <= t) {
                val arrives = frameAt + 80
                val index = commands.indexOfLast { it.first <= arrives - latency }.coerceAtLeast(0)
                val asked = commands[index].second
                val needs = lensFor(asked)
                if (needs != lens) {
                    // La lente nuova si accende dal primo comando che la chiede; intanto la vecchia tiene il suo zoom
                    var since = index
                    while (since > 0 && lensFor(commands[since - 1].second) == needs) since--
                    if (arrives >= commands[since].first + wake[needs]) {
                        lens = needs
                        zoomNow = asked
                    }
                } else {
                    zoomNow = asked
                }
                val f = Frame(frameAt, arrives, arrives + dataLate + 8 * random.nextDouble(), zoomNow, lens)
                images.add(f)
                data.add(f)
                frameAt += 1000 / fps * (1 + 0.02 * (random.nextDouble() - 0.5))
            }
            for (f in data.filter { it.dataAt <= t }) {
                model.onFrameResult(ns(f.ts), f.zoom.toFloat(), "L${f.lens}", ns(t))
                data.remove(f)
            }
            for (f in images.filter { it.arrives <= t }) {
                images.remove(f)
                model.onFrameLatched(ns(f.ts), ns(f.arrives))
                film.add(f.arrives to exp(model.recordedLog(ns(f.ts))))
                if (ring.size >= 6) {
                    val now = showing
                    val old = ring.filter { it !== now && (now == null || it.ts < now.ts) }.minByOrNull { it.ts }
                    ring.remove(old ?: ring.filter { it !== now }.maxByOrNull { it.ts })
                }
                ring.add(f)
            }
            if (ring.isNotEmpty()) {
                model.plan(ns(t), LongArray(ring.size) { ns(ring[it].ts) }, LongArray(ring.size) { ns(ring[it].arrives) }, ring.size, plan)
                if (plan.index >= 0) {
                    val f = ring[plan.index]
                    showing = f
                    out.add(Shown(t, if (plan.known) exp(plan.shownLog) else f.zoom, f.zoom, f.lens, plan.known))
                }
            }
            t += 1000 / hz
        }
        resting = model.isIdle(ns(t))
        return out
    }

    private var resting = false
    /** Zoom di ogni fotogramma nel filmato: arrivano a metà tra due aggiornamenti dello schermo. */
    private val film = ArrayList<Pair<Double, Double>>()

    private fun stops(a: Double, b: Double) = ln(b / a) / ln(2.0)

    /** Passo più lungo tra due immagini, in stop riferiti a uno schermo da 60 Hz. */
    private fun longestStep(shown: List<Shown>, hz: Double) =
        shown.zipWithNext { a, b -> abs(stops(a.zoom, b.zoom)) }.max() * hz / 60

    /** Millisecondi più lunghi senza movimento tra l'inizio e la fine dello zoom. */
    private fun longestPause(shown: List<Shown>): Double {
        val moves = shown.zipWithNext().filter { (a, b) -> abs(stops(a.zoom, b.zoom)) > 0.004 }.map { it.second.t }
        return moves.zipWithNext { a, b -> b - a }.maxOrNull() ?: 0.0
    }

    private fun firstMove(shown: List<Shown>, after: Double) =
        shown.zipWithNext().first { (a, b) -> b.t > after && abs(stops(a.zoom, b.zoom)) > 0.004 }.second.t - after

    // ------------------------------------------------------------------ tocco sui pulsanti

    @Test
    fun `tra due zoom qualsiasi niente salti ne fermate ne bordi neri`() {
        val stopsList = listOf(0.5, 1.0, 2.0, 5.0, 10.0)
        for (hz in listOf(60.0, 120.0)) for (fps in listOf(30.0, 20.0)) for (from in stopsList) for (to in stopsList) {
            if (from == to) continue
            val name = "$from > $to a $fps fps, schermo $hz"
            val shown = play(listOf(0.0 to from, 0.0 to to), fps, hz).filter { it.t >= -20 }
            // Nel video il salto più grande era di 2,1 stop verso il campo largo e 1,36 verso il teleobiettivo
            assertTrue("$name: passo ${longestStep(shown, hz)}", longestStep(shown, hz) < 0.23)
            assertTrue("$name: fermo ${longestPause(shown)} ms", longestPause(shown) <= 34.0)
            assertTrue("$name: parte dopo ${firstMove(shown, 0.0)} ms", firstMove(shown, 0.0) < if (to > from) 40.0 else 300.0)
            for (s in shown) assertTrue("$name: bordo a ${s.t}", s.zoom >= s.frameZoom * 0.997)
            val towards = if (to > from) 1 else -1
            for ((a, b) in shown.zipWithNext()) assertTrue("$name: torna indietro a ${b.t}", towards * stops(a.zoom, b.zoom) > -0.002)
            assertEquals(name, to, shown.last().zoom, to * 0.001)
            assertEquals("$name: a zoom fermo niente ingrandimento finto", to, shown.last().frameZoom, to * 0.001)
            assertTrue("$name: a zoom fermo lo schermo non va ridisegnato di continuo", resting)
        }
    }

    @Test
    fun `indietro la velocita non fa su e giu mentre si accende la lente larga`() {
        // 10x > 0,5x: prima il teleobiettivo al suo massimo campo, poi l'ultragrandangolo che deve accendersi
        val shown = play(listOf(0.0 to 10.0, 0.0 to 0.5, 1400.0 to 10.0, 2800.0 to 0.5), 30.0, until = 4200.0).filter { it.t > 2790 }
        val speed = shown.zipWithNext { a, b -> -stops(a.zoom, b.zoom) }.filter { it > 0.004 }
        val top = speed.indices.maxByOrNull { speed[it] }!!
        var dip = 0.0
        var best = 0.0
        for (v in speed.take(top)) {
            best = max(best, v)
            dip = max(dip, 1 - v / best)
        }
        assertTrue("la velocità cala del ${(dip * 100).toInt()}% e poi risale", dip < 0.45)
    }

    @Test
    fun `un secondo tocco a meta corsa riprende da li senza strappi`() {
        for (at in listOf(100.0, 200.0, 300.0, 400.0)) for ((a, b) in listOf(0.5 to 10.0, 10.0 to 0.5, 1.0 to 5.0)) {
            val shown = play(listOf(0.0 to a, 0.0 to b, at to a), 30.0).filter { it.t >= -20 }
            assertTrue("$a > $b, ripensamento a $at: passo ${longestStep(shown, 60.0)}", longestStep(shown, 60.0) < 0.23)
            assertEquals(a, shown.last().zoom, a * 0.001)
            for (s in shown) assertTrue("bordo", s.zoom >= s.frameZoom * 0.997)
        }
    }

    @Test
    fun `nel filmato ogni fotogramma avanza quanto deve anche se arriva tra due aggiornamenti dello schermo`() {
        for (fps in listOf(30.0, 60.0)) for ((a, b) in listOf(0.5 to 10.0, 1.0 to 2.0)) {
            play(listOf(0.0 to a, 0.0 to b), fps, seed = 4L)
            val steps = film.filter { it.first > 0 }.zipWithNext { p, q -> stops(p.second, q.second) }
            assertTrue("$a > $b a $fps fps torna indietro: ${steps.min()}", steps.min() > -0.003)
            // Due passi vicini si somigliano: niente fotogrammi doppi o saltati
            val jerk = steps.zipWithNext { p, q -> abs(q - p) }.max()
            assertTrue("$a > $b a $fps fps: da un passo al successivo cambia di $jerk stop", jerk < if (fps < 40) 0.13 else 0.05)
            assertEquals(b, film.last().second, b * 0.001)
        }
    }

    @Test
    fun `se i dati dei fotogrammi arrivano dopo le immagini lo zoom resta continuo`() {
        for (late in listOf(12.0, 30.0)) for ((a, b) in listOf(0.5 to 10.0, 10.0 to 0.5)) {
            val shown = play(listOf(0.0 to a, 0.0 to b), 30.0, dataLate = late).filter { it.t >= -20 }
            assertTrue("ritardo $late: passo ${longestStep(shown, 60.0)}", longestStep(shown, 60.0) < 0.23)
            assertEquals(b, shown.last().zoom, b * 0.001)
        }
    }

    @Test
    fun `con il dito sul carosello lo zoom segue senza salti`() {
        for (fps in listOf(30.0, 20.0)) {
            val wave = { t: Double -> if (t <= 0 || t >= 1200) 1.0 else exp(ln(3.0) * (0.5 - 0.5 * cos(2 * PI * t / 1200))) }
            val shown = play(listOf(0.0 to 1.0), fps, scrub = wave).filter { it.t >= 0 }
            assertTrue("passo ${longestStep(shown, 60.0)}", longestStep(shown, 60.0) < 0.20)
            val late = shown.filter { it.t in 50.0..600.0 }.maxOf { abs(stops(it.zoom, wave(it.t - 8.5))) }
            assertTrue("in avanti il mirino è in ritardo di $late stop", late < 0.03)
            assertEquals(1.0, shown.last().zoom, 0.001)
        }
    }

    // ------------------------------------------------------------------ curva

    @Test
    fun `la corsa parte da ferma arriva precisa e chiede alla fotocamera valori sensati`() {
        val starts = doubleArrayOf(0.0, ln(5.0))
        for ((a, b) in listOf(0.5 to 10.0, 10.0 to 0.5, 1.0 to 2.0, 5.0 to 1.0)) {
            val r = ZoomRamp(ln(a), ln(b), ZoomRamp.secondsFor(ln(a), ln(b)))
            assertEquals(ln(a), r.at(0.0), 1e-9)
            assertEquals(ln(b), r.at(r.seconds), 1e-9)
            assertTrue(abs(r.velocityAt(0.0)) < 1.5)
            assertTrue(r.seconds in 0.26..0.62)
            var last = r.at(0.0)
            for (i in 1..200) {
                val now = r.at(r.seconds * i / 200)
                assertTrue(if (b > a) now >= last - 1e-9 else now <= last + 1e-9)
                last = now
                val ask = r.cameraAt(r.seconds * i / 200, 0.15, starts)
                assertTrue("$a > $b chiede ${exp(ask)}", ask in minOf(ln(a), ln(b)) - 0.01..maxOf(ln(a), ln(b)) + 0.01)
            }
            assertEquals(ln(b), r.cameraAt(r.seconds, 0.15, starts), 1e-9)
        }
    }

    // ------------------------------------------------------------------ allineamento delle lenti

    /** Scena finta: macchie casuali grandi e piccole, senza motivi che si ripetono. */
    private fun texture(x: Double, y: Double): Double {
        fun spots(size: Double, seed: Int): Double {
            val u = x / size
            val v = y / size
            val i = floor(u).toInt()
            val j = floor(v).toInt()
            fun at(a: Int, b: Int): Double {
                var h = a * 374761393 + b * 668265263 + seed * 1274126177
                h = (h xor (h ushr 13)) * 1274126177
                return ((h xor (h ushr 16)) and 1023) / 1023.0
            }
            val fx = (u - i).let { it * it * (3 - 2 * it) }
            val fy = (v - j).let { it * it * (3 - 2 * it) }
            return (at(i, j) * (1 - fx) + at(i + 1, j) * fx) * (1 - fy) + (at(i, j + 1) * (1 - fx) + at(i + 1, j + 1) * fx) * fy
        }
        return 30 + 120 * spots(27.0, 1) + 90 * spots(9.0, 2)
    }

    private fun picture(w: Int, h: Int, dx: Double, dy: Double, light: Double, texture: (Double, Double) -> Double): ByteArray {
        val out = ByteArray(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            val v = (texture(x - w / 2 + dx, y - h / 2 + dy) * light).coerceIn(0.0, 255.0).toInt().toByte()
            for (k in 0..2) out[(y * w + x) * 4 + k] = v
            out[(y * w + x) * 4 + 3] = -1
        }
        return out
    }

    @Test
    fun `lo spostamento tra due lenti si misura anche con luce diversa`() {
        val a = LensAligner(144, 192)
        for ((dx, dy) in listOf(0.0 to 0.0, 21.0 to -9.0, -46.0 to 14.0, 33.0 to 30.0)) {
            val m = a.match(picture(144, 192, dx, dy, 0.72, ::texture), picture(a.canvasW, a.canvasH, 0.0, 0.0, 1.0, ::texture))
            assertTrue("$dx $dy: punteggio ${m.score}", m.found)
            assertEquals(dx / 144, m.shiftX.toDouble(), 0.012)
            assertEquals(dy / 192, m.shiftY.toDouble(), 0.012)
            assertEquals(1.0, m.scale.toDouble(), 0.03)
            assertEquals("rapporto di luce", 0.72, (m.narrowRgb[1] / m.wideRgb[1]).toDouble(), 0.05)
        }
    }

    @Test
    fun `davanti a un muro bianco non si inventa uno spostamento`() {
        val a = LensAligner(144, 192)
        val m = a.match(picture(144, 192, 0.0, 0.0, 1.0) { _, _ -> 180.0 }, picture(a.canvasW, a.canvasH, 0.0, 0.0, 1.0) { _, _ -> 180.0 })
        assertFalse(m.found)
    }

    // ------------------------------------------------------------------ passaggio da una lente all'altra

    @Test
    fun `al cambio di lente l'immagine non si sposta e poi rientra piano`() {
        val bridge = LensBridge()
        val zoom = ln(5.0)
        // La lente nuova vede tutto spostato del 25% dello schermo e più scuro del 20%
        val move = 0.25 / 5
        bridge.begin(1_000_000_000L, 0.0, 0.0, move, 0.0, 0.01, floatArrayOf(1.25f, 1.25f, 1.25f), zoom, wider = false)
        assertEquals("parte esattamente dov'era", move, bridge.offsetX, 1e-9)
        assertEquals(1f, bridge.oldAlpha, 0f)
        assertEquals(1.25f, bridge.gain[1], 0.001f)
        var before = bridge.offsetX
        var fastest = 0.0
        var t = 1_000_000_000L
        repeat(120) {
            t += 16_666_667L
            bridge.update(t, 0.0, 0.0, 0.0, zoom)
            fastest = max(fastest, abs(bridge.offsetX - before) * 5)
            before = bridge.offsetX
        }
        assertTrue("al massimo ${fastest * 100}% di schermo per immagine", fastest < 0.025)
        assertEquals(0.0, bridge.offsetX, 1e-6)
        assertEquals(1f, bridge.gain[1], 0.001f)
        assertFalse(bridge.active)
    }

    @Test
    fun `senza margine lo spostamento non scopre mai i bordi`() {
        val bridge = LensBridge()
        assertEquals("fotogramma grande quanto lo schermo", 0.0, bridge.limited(0.1, ln(5.0), ln(5.0)), 1e-9)
        // Fotogramma largo il doppio: avanza metà schermo per parte
        val free = (1 / 2.5 - 1 / 5.0) / 2
        assertEquals(free, bridge.limited(0.5, ln(5.0), ln(2.5)), 1e-9)
        assertEquals(-0.01, bridge.limited(-0.01, ln(5.0), ln(2.5)), 1e-9)
    }

    @Test
    fun `se il margine cambia a ogni fotogramma l'immagine non trema`() {
        val bridge = LensBridge()
        var t = 1_000_000_000L
        val shown = ln(1.5)
        val seen = ArrayList<Double>()
        repeat(60) { i ->
            t += 16_666_667L
            bridge.update(t, -0.05, 0.0, 0.3, shown)
            // Fotogrammi ora un po' più larghi ora appena sufficienti, come quando si allarga con il dito
            bridge.fit(shown, shown - if (i / 2 % 2 == 0) 0.05 else 0.02)
            seen.add(bridge.visibleX * 1.5)
        }
        val back = seen.zipWithNext { a, b -> b - a }.drop(12)
        assertTrue("trema del ${back.max() * 100}%", back.max() < 0.006)
    }

    @Test
    fun `gli spostamenti imparati valgono anche passando da una lente intermedia e dopo un riavvio`() {
        val memory = LensMemory()
        repeat(4) { memory.learn("uw/2.2", "main/6.9", 0.05, 0.01) }
        memory.learn("main/6.9", "tele/18.0", -0.03, 0.004)
        memory.seen(2, "tele/18.0")
        val restored = LensMemory().apply { restore(memory.save()) }
        for (m in listOf(memory, restored)) {
            assertEquals("tele/18.0", m.home(2))
            val direct = m.expected("tele/18.0", "main/6.9")
            assertNotNull(direct)
            assertEquals(0.03, direct!![0], 1e-6)
            val through = m.expected("uw/2.2", "tele/18.0")
            assertNotNull(through)
            assertEquals(0.02, through!![0], 1e-6)
            assertEquals(0.014, through[1], 1e-6)
            assertNull(m.expected("uw/2.2", "frontale"))
        }
        LensMemory().restore("robaccia|m;x|z;;|m;a>b;NaN?;1")
    }

    // ------------------------------------------------------------------ appunti per la Diagnostica

    @Test
    fun `la diagnostica racconta gli scatti`() {
        val diary = ZoomDiary()
        var t = 5_000_000_000L
        val asked = t
        diary.frame(t, 0.0, asked, 1.0)
        fun go(zoom: Double, ms: Long) {
            t += ms * 1_000_000L
            diary.frame(t, ln(zoom), asked, 1.4)
        }
        for (z in listOf(1.0, 1.0, 1.1, 1.2)) go(z, 17)
        go(1.2, 100)
        go(2.4, 17)
        diary.lens("2>4 spostata 12% 3%")
        for (i in 1..20) go(2.4, 17)
        val line = diary.lines().single()
        assertTrue(line, line.startsWith("1.0x → 2.4x: parte dopo 51 ms"))
        assertTrue(line, line.contains("passo 0.98") || line.contains("passo 1.00"))
        assertTrue(line, line.contains("fermata 117 ms"))
        assertTrue(line, line.contains("2>4 spostata 12% 3%"))
    }

    @Test
    fun `il programma del filmato legge direttamente dalla fotocamera`() {
        val shader = ZoomCompositor.fromCamera("precision highp float;\n" + ZoomCompositor.COMPOSITE_GLSL)
        assertTrue(shader.startsWith("#extension GL_OES_EGL_image_external : require"))
        assertTrue(shader.contains("uniform samplerExternalOES uNow;"))
        assertFalse("la lettura nitida non serve a piena risoluzione", shader.contains("? sharpNow(p)"))
    }
}
