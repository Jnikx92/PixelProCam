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
import kotlin.math.min

/**
 * Lo zoom deve scorrere senza salti anche se la fotocamera risponde tardi. La fotocamera finta di questi test ha i ritardi
 * misurati fotogramma per fotogramma in un video girato sul Pixel 11 Pro XL.
 */
class ZoomFluidityTest {

    // ------------------------------------------------------------------ fotocamera finta

    private class Frame(val ts: Double, val arrives: Double, val dataAt: Double, val zoom: Double, val lens: Int)

    /** Un aggiornamento dello schermo: istante, zoom mostrato, zoom e lente del fotogramma usato. */
    private class Shown(val t: Double, val zoom: Double, val frameZoom: Double, val lens: Int, val known: Boolean, val ts: Double)

    private fun lensFor(zoom: Double) = if (zoom < 0.999) 0 else if (zoom < 4.99) 1 else 2

    /**
     * [taps] = (millisecondo, zoom toccato); il primo è lo zoom di partenza. [scrub] = dito sul carosello. Ritorna quello
     * che si vede a ogni aggiornamento dello schermo.
     */
    private fun play(
        taps: List<Pair<Double, Double>>, fps: Double, hz: Double = 60.0, until: Double = 1800.0, seed: Long = 1L,
        dataLate: Double = -5.0, top: Double = Double.POSITIVE_INFINITY, touch: Double = Double.NaN,
        late: Double = if (fps > 25) 150.0 else 190.0,
        wake: DoubleArray = doubleArrayOf(216.0, 229.0, 346.0), // accensione di ultragrandangolo, principale, teleobiettivo
        scrub: ((Double) -> Double)? = null
    ): List<Shown> {
        val latency = late
        val random = Random(seed)
        val model = ZoomSyncModel()
        val starts = doubleArrayOf(0.0, ln(5.0))
        model.lensStarts = starts
        model.topLog = ln(top)
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()

        val first = taps[0].second
        val commands = arrayListOf(-9e3 to min(first, 30.0))
        var sent = min(first, 30.0)
        var sentAt = -1e9
        fun send(t: Double, zoom: Double, always: Boolean) {
            if (zoom == sent || (!always && abs(zoom - sent) < 0.003)) return
            commands.add(t to zoom)
            sent = zoom
            sentAt = t
            model.onCameraCommand(zoom.toFloat(), ns(t))
        }

        var lens = lensFor(first)
        var zoomNow = min(first, 30.0)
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
                    if (!touch.isNaN() && t >= touch) model.held = true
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
                    if (t - sentAt >= 15.9 || s == 0.0) send(t, exp(r.cameraAt(s, model.latencyMs() / 1000.0, starts, cameraFrom, model.lensWakes())), false)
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
                film.add(f.arrives to exp(model.film.next(model.screenTime(ns(f.ts)), ln(f.zoom), 0.0)))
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
                    out.add(Shown(t, if (plan.known) exp(plan.shownLog) else f.zoom, f.zoom, f.lens, plan.known, f.ts))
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

    // ------------------------------------------------------------------ dito che cambia idea

    /** Il dito va da [a] a [b] in [up] ms e torna subito a [c] in [down] ms. Ritorna quanto l'immagine resta ferma in media. */
    private fun stuckTurningBack(a: Double, b: Double, c: Double, up: Double, down: Double): Double {
        fun ease(f0: Double): Double { val f = f0.coerceIn(0.0, 1.0); return f * f * (3 - 2 * f) }
        val want = { t: Double ->
            if (t < up) exp(ln(a) + (ln(b) - ln(a)) * ease(t / up)) else exp(ln(b) + (ln(c) - ln(b)) * ease((t - up) / down))
        }
        var sum = 0.0
        for (seed in 1L..6L) {
            val shown = play(listOf(0.0 to a), 30.0, 120.0, up + down + 900, seed, scrub = want).filter { it.t >= -20 }
            for (s in shown) assertTrue("bordo a ${s.t}", s.zoom >= s.frameZoom * 0.997)
            assertEquals("alla fine lo zoom è quello del dito", c, shown.last().zoom, c * 0.012)
            var run = 0.0
            var longest = 0.0
            for ((p, q) in shown.filter { it.t >= up }.zipWithNext()) {
                val behind = stops(want(q.t), q.zoom) > 0.15
                run = if (behind && abs(stops(p.zoom, q.zoom)) < 0.004) run + q.t - p.t else 0.0
                longest = max(longest, run)
            }
            sum += longest
        }
        return sum / 6
    }

    /** Quanto resta sullo schermo, al massimo, la stessa immagine della fotocamera tra [from] e [to]. */
    private fun longestHold(shown: List<Shown>, from: Double, to: Double): Double {
        var since = Double.NaN
        var ts = Double.NaN
        var worst = 0.0
        for (s in shown) {
            if (s.ts != ts) {
                if (!since.isNaN() && s.t in from..to) worst = max(worst, s.t - since)
                since = s.t
                ts = s.ts
            }
        }
        return worst
    }

    @Test
    fun `se la fotocamera risponde in fretta il mirino non resta fermo ad aspettare lo zoom`() {
        // Diagnostica del 1/1/2027: ritardo 102 ms e lenti pronte poco dopo. A ogni passaggio, avanti, la stessa immagine restava 84-134 ms
        val quick = doubleArrayOf(137.0, 137.0, 137.0)
        for (fps in listOf(60.0, 30.0)) for (seed in 1L..4L) {
            val taps = listOf(0.0 to 0.5, 200.0 to 5.0, 1800.0 to 0.5, 3400.0 to 5.0, 5000.0 to 1.0, 6400.0 to 10.0)
            val shown = play(taps, fps, 120.0, 7800.0, seed, late = 102.0, wake = quick)
            val most = if (fps > 40) 52.0 else 88.0
            assertTrue("$fps f/s, prima volta: ${longestHold(shown, 200.0, 1800.0)} ms", longestHold(shown, 200.0, 1800.0) <= most)
            assertTrue("$fps f/s, poi: ${longestHold(shown, 3400.0, 5000.0)} ms", longestHold(shown, 3400.0, 5000.0) <= most)
            assertTrue("$fps f/s, da 1x a 10x: ${longestHold(shown, 6400.0, 7800.0)} ms", longestHold(shown, 6400.0, 7800.0) <= most)
            // E arriva quando deve: la corsa non si frena da sola
            val arrived = shown.first { it.t > 3400 && it.zoom > 4.97 }.t - 3400
            assertTrue("$fps f/s arriva dopo $arrived ms", arrived < ZoomRamp.secondsFor(ln(0.5), ln(5.0)) * 1000 + 25)
        }
    }

    @Test
    fun `quando chiedere ogni lente si impara e si ricorda`() {
        fun ns(ms: Double) = ((ms + 1000) * 1e6).toLong()
        val model = ZoomSyncModel()
        model.lensStarts = doubleArrayOf(0.0, ln(5.0))
        assertEquals(ZoomRamp.LENS_WAKE_S, model.lensWakes()[0], 1e-9)
        var t = 0.0
        fun frame(zoom: Double, late: Double) { model.onFrameLatched(ns(t), ns(t + late)); model.onFrameResult(ns(t), zoom.toFloat(), "x", ns(t + late + 1)) }
        // Stessa lente: il ritardo normale è 100 ms
        for (k in 0 until 40) {
            val zoom = 1.2 + 0.05 * (k / 8)
            if (k % 8 == 0) model.onCameraCommand(zoom.toFloat(), ns(t + 50 - 100))
            frame(zoom, 50.0)
            t += 16.7
        }
        val usual = model.latencyMs()
        // Poi il teleobiettivo, pronto 60 ms più tardi di così
        model.onCameraCommand(5.0f, ns(t))
        repeat(9) { t += 16.7; frame(1.4, 50.0) }
        t += 16.7
        frame(5.0, 50.0)
        val wake = model.lensWakes()[1] * 1000
        val expected = 10 * 16.7 + 50 - usual - 9
        assertEquals("misurato $wake", expected, wake, 2.0)
        val memory = LensMemory().also { it.wakesNs = model.usualWakes }
        val again = ZoomSyncModel().also { it.lensStarts = doubleArrayOf(0.0, ln(5.0)); it.usualWakes = LensMemory().apply { restore(memory.save()) }.wakesNs }
        assertEquals(wake, again.lensWakes()[1] * 1000, 0.1)
        assertEquals("mai misurata", ZoomRamp.LENS_WAKE_S, again.lensWakes()[0], 1e-9)
    }

    /** Telefono che gira piano di lato, fotocamera a [fps]: di quanto avanza la scena a ogni aggiornamento dello schermo (120 Hz). */
    private fun scroll(fps: Double, speed: Double, trust: Double, tremor: Boolean = false): List<Double> {
        val motion = MotionTrack()
        motion.setField(1f, 1.33f, 0)
        fun angle(ms: Double) = if (tremor) 0.004 * kotlin.math.sin(ms / 28) else speed * ms / 1000
        // Da che parte va la scena girando in su questo angolo
        val side = doubleArrayOf(0.0, 0.0)
        val pan = SmoothPan()
        val places = ArrayList<Double>()
        var t = 0.0
        var sensed = -10.0
        while (t < 700) {
            while (sensed <= t) {
                val a = angle(sensed).toFloat()
                val ns = ((sensed + 1000) * 1e6).toLong()
                motion.add(ns, floatArrayOf(kotlin.math.cos(a), 0f, kotlin.math.sin(a), 0f, 1f, 0f, -kotlin.math.sin(a), 0f, kotlin.math.cos(a)), ns)
                sensed += 5.0
            }
            // L'immagine sullo schermo: l'ultima arrivata, ripresa 60 ms prima di arrivare
            val frame = kotlin.math.floor((t - 60) / (1000 / fps)) * (1000 / fps)
            if (frame >= 0) {
                pan.update(((t + 1000) * 1e6).toLong(), ((frame + 1000) * 1e6).toLong(), motion, 1.0, 0.0, 0.0, trust, 1.0, allowed = true)
                if (abs(side[0]) < 1e-9) motion.moved(1_000_000_000L, ((t + 1000) * 1e6).toLong(), side)
                places.add(angle(frame) * (if (side[0] < 0) -1 else 1) + pan.x)
            }
            t += 1000.0 / 120
        }
        return places.drop(45).zipWithNext { a, b -> abs(b - a) }
    }

    @Test
    fun `spostando il telefono la scena scorre a ogni aggiornamento dello schermo anche con poche immagini`() {
        for (fps in listOf(30.0, 24.0)) {
            val steps = scroll(fps, 0.5, trust = 0.9)
            val mean = steps.average()
            assertEquals("$fps f/s: avanza quanto gira il telefono", 0.5 / 120, mean, 0.0006)
            assertTrue("$fps f/s: passi da ${steps.min()} a ${steps.max()}", steps.max() < mean * 1.35 && steps.min() > mean * 0.65)
            // Senza sapere se il sensore dice il vero non si tocca niente: tre aggiornamenti su quattro con la stessa immagine
            assertTrue(scroll(fps, 0.5, trust = 0.0).count { it < 1e-6 } > steps.size * 0.6)
        }
        assertTrue("il tremolio non si insegue", scroll(30.0, 0.0, trust = 0.9, tremor = true).count { it < 1e-6 } > 20)
    }

    @Test
    fun `tornando indietro di colpo l'immagine riparte presto`() {
        // Nella registrazione del 29/12 restava ferma 150-250 ms e poi cadeva tutta insieme
        assertTrue("1 > 10 > 2: ${stuckTurningBack(1.0, 10.0, 2.0, 700.0, 500.0)} ms", stuckTurningBack(1.0, 10.0, 2.0, 700.0, 500.0) < 40)
        assertTrue("5 > 12 > 5: ${stuckTurningBack(5.0, 12.0, 5.0, 500.0, 350.0)} ms", stuckTurningBack(5.0, 12.0, 5.0, 500.0, 350.0) < 80)
        assertTrue("1 > 4 > 1: ${stuckTurningBack(1.0, 4.0, 1.0, 500.0, 350.0)} ms", stuckTurningBack(1.0, 4.0, 1.0, 500.0, 350.0) < 95)
    }

    /** Il dito, appoggiato da [rests] ms, è lanciato da [a] a [b]: accelera in 60 ms, corre a [speed] ln/s e frena in 90. */
    private fun fling(a: Double, b: Double, speed: Double, rests: Double, check: (List<Shown>, (Double) -> Double, Double) -> Unit) {
        val way = abs(ln(b / a))
        val run = max(0.0, way / speed * 1000 - 75)
        val top = if (run > 0) speed else way / 0.075
        val end = 150 + run
        val finger = { t: Double ->
            val gone = when {
                t <= 0 -> 0.0
                t < 60 -> top * t * t / 120_000
                t < 60 + run -> top * (t - 30) / 1000
                t < end -> { val y = t - 60 - run; top * (30 + run + y - y * y / 180) / 1000 }
                else -> way
            }
            exp(ln(a) + (if (b < a) -1 else 1) * min(way, gone))
        }
        for (seed in 1L..8L) check(play(listOf(0.0 to a), 30.0, 60.0, end + 900, seed, top = 30.0, touch = -rests, scrub = finger).filter { it.t >= -20 }, finger, end)
    }

    @Test
    fun `lanciando il dito indietro da lontano l'immagine rallenta ma non si ferma`() {
        // Nella registrazione del 30/12, da 120x o 30x a 9x in due decimi di secondo, restava ferma da 80 a 200 ms
        val cases = listOf(
            // da, a, velocità, da quanto è appoggiato il dito, pausa massima
            listOf(120.0, 9.0, 12.0, 0.0, 40.0), listOf(120.0, 1.0, 13.0, 0.0, 40.0), listOf(60.0, 5.0, 12.0, 0.0, 40.0),
            listOf(30.0, 9.0, 12.0, 90.0, 75.0), listOf(30.0, 1.0, 12.0, 90.0, 75.0), listOf(10.0, 1.0, 10.0, 90.0, 60.0), listOf(10.0, 2.0, 5.0, 90.0, 60.0)
        )
        for ((from, to, speed, rests, most) in cases) {
            var pauses = 0.0
            fling(from, to, speed, rests) { shown, finger, end ->
                var run = 0.0
                var longest = 0.0
                for ((p, q) in shown.zipWithNext()) {
                    run = if (stops(finger(q.t), q.zoom) > 0.15 && abs(stops(p.zoom, q.zoom)) < 0.012) run + q.t - p.t else 0.0
                    longest = max(longest, run)
                }
                pauses += longest / 8
                val arrived = shown.first { s -> shown.all { it.t < s.t || abs(ln(it.zoom / to)) < 0.03 } }.t - end
                assertTrue("$from > $to: arriva dopo $arrived ms", arrived < 450)
                // Mentre si accende la lente di arrivo la fotocamera riprende ancora più largo: il mirino non deve seguirla
                assertTrue("$from > $to: si allarga fino a ${shown.minOf { it.zoom }}", shown.minOf { it.zoom } > to * 0.985)
                for (s in shown) assertTrue("$from > $to: bordo a ${s.t}", s.zoom >= s.frameZoom * 0.997)
            }
            assertTrue("$from > $to: ferma $pauses ms", pauses < most)
        }
    }

    @Test
    fun `un dito appoggiato non fa cambiare lente`() {
        val model = ZoomSyncModel()
        model.lensStarts = doubleArrayOf(0.0, ln(5.0))
        model.topLog = ln(30.0)
        model.held = true
        for ((zoom, least) in listOf(1.0 to 1.0, 1.1 to 1.0, 2.0 to 1.6, 5.0 to 5.0, 5.4 to 5.0, 10.0 to 8.0, 30.0 to 24.0, 120.0 to 24.0, 0.7 to 0.55)) {
            val asked = model.cameraZoomForScrub(zoom.toFloat(), 1_000_000_000L).toDouble()
            assertTrue("a $zoom chiede $asked", asked >= least * 0.9999 && asked <= zoom)
        }
        model.held = false
        assertEquals(10f, model.cameraZoomForScrub(10f, 1_000_000_000L), 0f)
    }

    /** Fotocamera frontale: il dito passa da [a] a [b] in [ms]; la fotocamera resta larga, la corsa la fa il mirino. */
    private fun flick(a: Double, b: Double, ms: Double, hz: Double): List<Double> {
        val model = ZoomSyncModel()
        model.glide = 24.0
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()
        model.onCameraCommand(1f, ns(-300.0))
        val plan = ZoomSyncModel.Plan()
        val out = ArrayList<Double>()
        val frames = ArrayList<Double>()
        var t = -300.0
        while (t < 900) {
            model.onDesiredZoom(exp(ln(a) + (ln(b) - ln(a)) * (t / ms).coerceIn(0.0, 1.0)).toFloat(), ns(t))
            if (frames.isEmpty() || t - frames.last() > 33) {
                frames.add(t)
                model.onFrameResult(ns(t - 60), 1f, "davanti", ns(t))
            }
            val ring = frames.takeLast(6)
            model.plan(ns(t), LongArray(ring.size) { ns(ring[it] - 60) }, LongArray(ring.size) { ns(ring[it]) }, ring.size, plan)
            if (t >= 0) out.add(exp(plan.shownLog))
            t += 1000 / hz
        }
        return out
    }

    @Test
    fun `davanti da un numero all'altro l'immagine scivola anche se il dito scatta`() {
        // Nella registrazione del 30/12 da 1x a 1,4x si vedevano da due a quattro gradini, fino al 40% in un colpo
        for (hz in listOf(60.0, 120.0)) for ((a, b) in listOf(1.0 to 1.4, 1.4 to 1.0)) for (ms in listOf(1.0, 35.0, 70.0, 200.0)) {
            val shown = flick(a, b, ms, hz)
            val name = "$a > $b in $ms ms, schermo $hz"
            val steps = shown.zipWithNext { p, q -> abs(stops(p, q)) * hz / 60 }
            assertTrue("$name: passo ${steps.max()}", steps.max() < 0.085)
            assertTrue("$name: supera l'arrivo", shown.all { it in min(a, b) * 0.9995..max(a, b) * 1.0005 })
            assertTrue("$name: torna indietro", shown.zipWithNext().all { (p, q) -> if (b > a) q >= p - 1e-6 else q <= p + 1e-6 })
            val arrives = shown.indexOfFirst { abs(stops(it, b)) < 0.01 } * 1000 / hz
            assertTrue("$name: arriva dopo $arrives ms", arrives < ms + 270)
            assertEquals(name, b, shown.last(), 0.0005)
        }
    }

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

    // ------------------------------------------------------------------ ingrandimento vero diverso dal dichiarato

    /**
     * Corsa da [a] a [b] su un telefono in cui i fotogrammi di arrivo sono davvero ingranditi [shift] in più (ln) del
     * dichiarato. Ritorna l'ingrandimento vero sullo schermo, a ogni aggiornamento.
     */
    private fun trueZoom(a: Double, b: Double, shift: Double, expected: Double, arrives: Double): List<Double> {
        val model = ZoomSyncModel()
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()
        val plan = ZoomSyncModel.Plan()
        val frames = ArrayList<Triple<Double, Double, Double>>() // ora, zoom dichiarato, differenza vera
        val out = ArrayList<Double>()
        model.onDesiredZoom(a.toFloat(), ns(-400.0))
        var t = -400.0
        var next = t
        var started = false
        while (t < 1200) {
            if (t >= 0 && !started) {
                started = true
                model.startRamp(b.toFloat(), ZoomRamp.secondsFor(ln(a), ln(b)), ns(t), expected)
            }
            if (t >= next) {
                next += 33.3
                val there = t >= arrives
                val f = Triple(t - 60, ln(if (there) b else a), if (there) shift else 0.0)
                frames.add(f)
                model.onFrameResult(ns(f.first), exp(f.second).toFloat(), "unica", ns(t))
                model.onMeasured(f.second, f.third)
            }
            val ring = frames.takeLast(6)
            model.plan(
                ns(t), LongArray(ring.size) { ns(ring[it].first) }, LongArray(ring.size) { ns(ring[it].first + 60) }, ring.size, plan,
                DoubleArray(ring.size) { ring[it].third }
            )
            if (t >= -20) {
                out.add(plan.shownLog)
                assertTrue("mai bordi neri", plan.frameLog <= plan.shownLog + 0.002)
            }
            t += 1000.0 / 60
        }
        assertEquals("a riposo si vede l'immagine così com'è", plan.frameLog, plan.shownLog, 0.0006)
        assertEquals(ln(b) + shift, plan.shownLog, 0.001)
        assertTrue(model.isIdle(ns(t)))
        return out
    }

    @Test
    fun `lo zoom arriva dritto sull'immagine vera anche se il telefono ne dichiara un'altra`() {
        for ((a, b, shift) in listOf(Triple(0.5, 1.0, -0.08), Triple(1.0, 0.5, 0.08), Triple(1.0, 2.0, 0.087), Triple(2.0, 5.0, -0.10), Triple(5.0, 2.0, 0.10))) {
            // Già visto altre volte: un movimento solo, senza tornare indietro
            val steps = trueZoom(a, b, shift, shift, 230.0).zipWithNext { p, q -> (q - p) / ln(2.0) * (if (b > a) 1 else -1) }
            assertTrue("$a > $b torna indietro di ${steps.min()}", steps.min() > -0.002)
            assertTrue("$a > $b strappo ${steps.zipWithNext { p, q -> abs(q - p) }.max()}", steps.zipWithNext { p, q -> abs(q - p) }.max() < 0.055)
            // La prima volta, anche se l'immagine arriva a corsa finita: nessun salto
            val first = trueZoom(a, b, shift, 0.0, 420.0).zipWithNext { p, q -> abs(q - p) / ln(2.0) }
            assertTrue("$a > $b la prima volta: passo ${first.max()}", first.max() < 0.13)
        }
    }

    @Test
    fun `il ritardo della fotocamera si misura solo dal primo fotogramma con lo zoom nuovo`() {
        // Contando anche i fotogrammi dopo, uguali al primo, risultava sempre il massimo e la fotocamera correva avanti
        val model = ZoomSyncModel()
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()
        val commands = arrayListOf(-1e9 to 1.0)
        var next = 0.0
        var t = 0.0
        while (t < 16_000) {
            val k = (t / 1000).toInt()
            val zoom = if (k % 2 == 0) 1.0 else 1.0 + 2.0 * ((t % 1000) / 300).coerceAtMost(1.0)
            if (zoom != commands.last().second && t - commands.last().first >= 16) {
                commands.add(t to zoom)
                model.onCameraCommand(zoom.toFloat(), ns(t))
            }
            if (t >= next) {
                next += 33.3
                val seen = commands.last { it.first <= t - 230 }.second
                model.onFrameResult(ns(t - 80), seen.toFloat(), "unica", ns(t))
                model.onFrameLatched(ns(t - 80), ns(t))
            }
            t += 1
        }
        assertEquals(245.0, model.latencyMs().toDouble(), 25.0)
        assertTrue(model.usualLatencyNs in 210_000_000L..280_000_000L)
    }

    @Test
    fun `oltre lo zoom massimo della fotocamera l'immagine si ingrandisce soltanto`() {
        val model = ZoomSyncModel()
        model.topLog = ln(30.0)
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()
        val plan = ZoomSyncModel.Plan()
        val ring = ArrayList<Double>()
        var before = Double.NaN
        var t = 0.0
        while (t < 2500) {
            // Il dito va da 20x a 80x in mezzo secondo e si ferma
            val want = 20.0 * exp(ln(4.0) * (t / 500).coerceIn(0.0, 1.0))
            model.onDesiredZoom(want.toFloat(), ns(t))
            if (ring.isEmpty() || t - ring.last() > 33) {
                ring.add(t)
                val w = 20.0 * exp(ln(4.0) * ((t - 200) / 500).coerceIn(0.0, 1.0))
                model.onFrameResult(ns(t), w.coerceAtMost(30.0).toFloat(), "unica", ns(t))
            }
            val r = ring.takeLast(6)
            model.plan(ns(t), LongArray(r.size) { ns(r[it]) }, LongArray(r.size) { ns(r[it]) }, r.size, plan)
            if (!before.isNaN()) assertTrue("passo ${plan.shownZoom - before} a $t", abs(plan.shownZoom - before) < 0.09)
            before = plan.shownZoom
            t += 1000.0 / 60
        }
        assertEquals(80.0, exp(plan.shownLog), 0.5)
        assertEquals(30.0, exp(plan.frameLog), 0.1)
        assertTrue("fermo: non serve ridisegnare di continuo", model.isIdle(ns(t)))
    }

    // ------------------------------------------------------------------ fotocamera che non dice il suo zoom

    @Test
    fun `si capisce se i fotogrammi del mirino hanno il loro zoom`() {
        // [share] = quanti fotogrammi hanno i loro dati; [clock] = differenza tra i due orologi
        fun known(share: Int, clock: Long): Float {
            val model = ZoomSyncModel()
            for (i in 0 until 40) {
                val ts = 1_000_000_000L + i * 33_000_000L
                if (i < 14) assertTrue("dopo $i fotogrammi è presto per dirlo", model.knownShare().isNaN())
                // I dati dell'ultimo arrivano sempre dopo l'immagine
                if (i > 0 && (i - 1) % 10 < share) model.onFrameResult(ts - 33_000_000L + clock, 2f, null, ts)
                model.onFrameLatched(ts, ts + 60_000_000L)
            }
            return model.knownShare()
        }
        assertEquals("li manda tutti", 1f, known(10, 0L), 0.001f)
        assertEquals("non li manda", 0f, known(0, 0L), 0.001f)
        assertEquals("li manda con un altro orologio", 0f, known(10, 7_000_000_000L), 0.001f)
        assertTrue("ne manda uno su cinque", known(2, 0L) < 0.4f)
    }

    @Test
    fun `a una fotocamera muta si chiede uno zoom alla volta`() {
        val steps = ZoomSteps()
        fun ms(t: Int) = t * 1_000_000L
        steps.start(1f)
        assertFalse("un ritocco che non si vede aspetta la fine del movimento", steps.allows(1.05f, ms(0), last = false))
        assertTrue(steps.allows(1.4f, ms(10), last = false))
        assertTrue(steps.waiting)
        for (t in 26..200 step 16) assertFalse("prima va visto quello di prima", steps.allows(1.4f + t / 200f, ms(t), last = false))
        steps.onSeen(1f) // le immagini sono ancora quelle vecchie
        assertFalse(steps.allows(2f, ms(210), last = true))
        steps.onSeen(1.4f)
        assertFalse(steps.waiting)
        assertTrue("arrivato: tocca al prossimo", steps.allows(2f, ms(230), last = true))
        assertFalse("già chiesto", steps.allows(2f, ms(240), last = true, now = true))
        assertTrue("uno scatto non aspetta", steps.allows(1.7f, ms(250), last = true, now = true))
        steps.onSeen(1.7f)
        assertTrue("alla fine contano anche i ritocchi", steps.allows(1.75f, ms(400), last = true))
        steps.onSeen(1.75f)
        assertTrue(steps.allows(5f, ms(500), last = true))
        assertFalse(steps.allows(1f, ms(2100), last = true))
        assertTrue("il mirino non risponde: non si resta bloccati", steps.allows(1f, ms(2300), last = true))
    }

    /** Le immagini di una fotocamera muta: a [changesAt] ms cambia lo zoom. [likeness] = quanto si somigliano con lo zoom giusto. */
    private fun recognise(likeness: Float, crossing: Float, changesAt: Int, sure: Boolean, from: Double = 1.0, to: Double = 2.0): List<Double?> {
        val guess = ZoomGuess()
        fun ms(t: Int) = 1_000_000_000L + t * 1_000_000L
        guess.start(ln(from))
        assertEquals("niente da indovinare", listOf(ln(from)), guess.candidates(ms(0)))
        guess.ask(ln(to), ms(0))
        val out = ArrayList<Double?>()
        var before = from
        for (t in 0..1500 step 33) {
            val real = if (t < changesAt) from else to
            val c = guess.candidates(ms(t))
            // Due immagini combaciano solo se si suppone lo zoom vero, e meno se nel frattempo è cambiato
            val tries = c.map { ZoomGuess.Try(it, if (abs(exp(it) / real - 1) > 0.01) 0.2f else if (real == before) likeness else crossing) }
            val best = tries.maxByOrNull { it.likeness }!!
            val certain = c.size > 1 && sure && best.likeness > 0.62f
            val zoom = if (c.size == 1) c[0] else if (certain) best.zoom else guess.decide(ms(t), tries)
            out.add(zoom?.let { exp(it) })
            if (zoom == null) continue
            guess.settle(ms(t), zoom, certain, tries.first { it.zoom == zoom }.likeness)
            before = real
        }
        assertFalse(guess.waiting)
        assertEquals(to, exp(guess.present), 1e-9)
        return out
    }

    @Test
    fun `lo zoom di una fotocamera muta si riconosce dalle immagini`() {
        for (changesAt in listOf(130, 200, 260, 400)) for ((from, to) in listOf(1.0 to 2.0, 2.0 to 0.5)) {
            fun check(name: String, seen: List<Double?>, skips: Boolean = false) = seen.forEachIndexed { i, z ->
                if (z != null || !skips) assertEquals("$name, cambia a $changesAt, immagine a ${i * 33} ms", if (i * 33 < changesAt) from else to, z ?: -1.0, 0.01)
            }
            check("scena chiara", recognise(0.95f, 0.85f, changesAt, sure = true, from, to))
            check("poco dettaglio, ma si somigliano", recognise(0.75f, 0.60f, changesAt, sure = false, from, to))
            // Le due lenti sono così diverse che le immagini non combaciano: basta che prima si riconoscessero
            check("cambio di lente non confrontabile", recognise(0.90f, 0.30f, changesAt, sure = true, from, to))
        }
        // Al buio decide il tempo: attorno al momento solito l'immagine si salta, e poi non si torna indietro
        for (changesAt in listOf(150, 230, 350)) {
            val seen = recognise(0.25f, 0.2f, changesAt, sure = false)
            seen.forEachIndexed { i, z -> if (z != null) assertEquals("buio, immagine a ${i * 33} ms", if (i * 33 < changesAt) 1.0 else 2.0, z, 0.01) }
            assertTrue("troppe immagini saltate: ${seen.count { it == null }}", seen.count { it == null } <= 7)
        }
    }

    @Test
    fun `se la fotocamera muta non da segni si crede che abbia obbedito`() {
        // Le immagini combaciano sempre come se non fosse cambiato niente: dopo un po' si va avanti lo stesso
        val guess = ZoomGuess()
        fun ms(t: Int) = 1_000_000_000L + t * 1_000_000L
        guess.start(ln(1.0))
        guess.ask(ln(3.0), ms(0))
        assertEquals(listOf(ln(1.0)), guess.candidates(ms(30)))
        assertEquals("prima quello di adesso", ln(1.0), guess.candidates(ms(100)).first(), 1e-9)
        assertEquals("poi quello chiesto", ln(3.0), guess.candidates(ms(300)).first(), 1e-9)
        assertFalse(guess.settle(ms(300), ln(1.0), true, 0.95f))
        assertEquals(listOf(ln(3.0)), guess.candidates(ms(1400)))
        assertTrue(guess.settle(ms(1400), ln(3.0), false))
        assertFalse(guess.waiting)
        // Richiamata indietro prima che si vedesse altro: quando le immagini sono ancora uguali da un po' è finita
        guess.ask(ln(5.0), ms(2000))
        guess.ask(ln(3.0), ms(2050))
        assertFalse(guess.settle(ms(2200), ln(3.0), true, 0.95f))
        assertTrue(guess.settle(ms(2450), ln(3.0), true, 0.95f))
        assertFalse(guess.waiting)
    }

    @Test
    fun `tornando indietro con il dito a una fotocamera muta si chiede piu campo e subito`() {
        val model = ZoomSyncModel()
        fun ns(t: Double) = ((t + 1e6) * 1e6).toLong()
        var want = 4.0
        for (i in 0..12) {
            want = 4.0 * exp(-0.9 * i / 60.0) // piano: poco più di uno stop al secondo
            model.onDesiredZoom(want.toFloat(), ns(i * 1000.0 / 60))
        }
        val now = ns(12 * 1000.0 / 60)
        val usual = model.cameraZoomForScrub(want.toFloat(), now)
        val ahead = model.cameraZoomForScrub(want.toFloat(), now, stepwise = true)
        assertTrue("di solito $usual su $want", usual < want && usual > want * 0.7)
        assertTrue("con un passo alla volta $ahead", ahead < want * 0.65 && ahead > want * 0.3)
        // In avanti ingrandisce il mirino: non serve anticipare
        for (i in 13..24) model.onDesiredZoom((want * exp(0.9 * (i - 12) / 60.0)).toFloat(), ns(i * 1000.0 / 60))
        val up = (want * exp(0.9 * 12 / 60.0)).toFloat()
        assertEquals(up, model.cameraZoomForScrub(up, ns(24 * 1000.0 / 60), stepwise = true), 0.001f)
    }

    // ------------------------------------------------------------------ movimenti del telefono

    /** Telefono dritto che guarda verso l'orizzonte, girato a destra di [yaw] e in su di [pitch] (radianti). */
    private fun turn(yaw: Double, pitch: Double): FloatArray {
        val look = doubleArrayOf(kotlin.math.sin(yaw) * cos(pitch), cos(yaw) * cos(pitch), kotlin.math.sin(pitch))
        val right = doubleArrayOf(cos(yaw), -kotlin.math.sin(yaw), 0.0)
        val up = doubleArrayOf(
            right[1] * look[2] - right[2] * look[1], right[2] * look[0] - right[0] * look[2], right[0] * look[1] - right[1] * look[0]
        )
        // Colonne = assi del telefono (destra, su, verso chi guarda) nel mondo
        return FloatArray(9) { i -> (if (i % 3 == 0) right[i / 3] else if (i % 3 == 1) up[i / 3] else -look[i / 3]).toFloat() }
    }

    @Test
    fun `girando il telefono la scena si sposta dalla parte opposta`() {
        val out = DoubleArray(2)
        val angle = 0.05
        // Sensore girato di 90 gradi: a destra nel fotogramma c'è il basso del telefono, in basso la sua sinistra
        val back = MotionTrack().apply { setField(1.44f, 1.08f, 90) }
        for (i in 0..10) back.add(1_000_000_000L + i * 20_000_000L, turn(angle * i / 10, 0.0))
        assertTrue(back.moved(1_000_000_000L, 1_200_000_000L, out))
        assertEquals(0.0, out[0], 1e-3)
        assertEquals("a destra: la scena va a sinistra, cioè in basso nel fotogramma", kotlin.math.tan(angle) / 1.08, out[1], 1e-3)
        val raised = MotionTrack().apply { setField(1.44f, 1.08f, 90) }
        for (i in 0..10) raised.add(1_000_000_000L + i * 20_000_000L, turn(0.0, angle * i / 10))
        assertTrue(raised.moved(1_000_000_000L, 1_200_000_000L, out))
        assertEquals("in su: la scena scende, cioè va a destra nel fotogramma", kotlin.math.tan(angle) / 1.44, out[0], 1e-3)
        assertEquals(0.0, out[1], 1e-3)
        // A metà strada, tra una lettura del sensore e l'altra
        assertTrue(raised.moved(1_000_000_000L, 1_110_000_000L, out))
        assertEquals(kotlin.math.tan(angle * 0.55) / 1.44, out[0], 1e-3)
        assertFalse("orari di un altro orologio", raised.moved(5_000_000_000L, 5_100_000_000L, out))
    }

    @Test
    fun `quanto corre il telefono lo dice il sensore e il tremolio non conta come spostamento`() {
        val ms = 1_000_000L
        val track = MotionTrack().apply { setField(1.44f, 1.08f, 90) }
        assertTrue("senza letture non si sa", track.speed(0L).isNaN())
        for (i in 0..60) track.add(1_000 * ms + i * 10 * ms, turn(0.01 * i, 0.0), 1_000 * ms + i * 10 * ms)
        val now = 1_600 * ms
        // Un centesimo di radiante ogni centesimo di secondo: 1 rad/s, cioè 1/1,08 di campo al secondo
        assertEquals(1.0 / 1.08, track.speed(now), 0.03)
        assertEquals(0.24 / 1.08, track.travel(now, 240 * ms), 0.02)
        assertTrue("il sensore tace da un pezzo", track.speed(now + 400 * ms).isNaN())
        val hand = MotionTrack().apply { setField(1.44f, 1.08f, 90) }
        for (i in 0..60) hand.add(1_000 * ms + i * 10 * ms, turn(0.004 * kotlin.math.sin(i * 0.01 * 2 * Math.PI * 4.17), 0.0), 1_000 * ms + i * 10 * ms)
        assertTrue("andata e ritorno si annullano", hand.travel(now, 240 * ms) < 0.002)
    }

    @Test
    fun `con la frontale la scena va dall'altra parte e l'orologio diverso si corregge`() {
        val out = DoubleArray(2)
        val rear = MotionTrack().apply { setField(1.44f, 1.08f, 90) }
        val front = MotionTrack().apply { setField(1.44f, 1.08f, 90, faces = true) }
        val late = MotionTrack().apply { setField(1.44f, 1.08f, 90, aheadNs = 5_000_000_000L) }
        for (i in 0..10) {
            val at = 1_000_000_000L + i * 20_000_000L
            rear.add(at, turn(0.005 * i, 0.0)); front.add(at, turn(0.005 * i, 0.0)); late.add(at + 5_000_000_000L, turn(0.005 * i, 0.0))
        }
        assertTrue(rear.moved(1_000_000_000L, 1_200_000_000L, out))
        val seen = out[1]
        assertTrue(front.moved(1_000_000_000L, 1_200_000_000L, out))
        assertEquals("girandosi a destra, chi guarda dallo schermo si sposta alla sua sinistra... che nell'immagine è ancora a destra", abs(seen), abs(out[1]), 2e-3)
        assertTrue(late.moved(1_000_000_000L, 1_200_000_000L, out))
        assertEquals(seen, out[1], 1e-6)
    }

    /** Il riquadro a 8x mentre ci si sposta di [speed] riquadri al secondo fino a [stop] ms: quando si chiede il campo largo. */
    private fun glances(speed: Double, stop: Int, shake: Double = 0.0): List<Pair<Int, Boolean>> {
        val g = WideGlance()
        val out = ArrayList<Pair<Int, Boolean>>()
        var place = 0.0
        var wideAt = 0.0
        var wideTs = 0
        var asked = -1
        var left = -1
        var now = false
        for (ms in 0..3_000 step 33) {
            val going = ms in 500..stop
            if (going) place += speed * 0.033
            val at = place + shake * kotlin.math.sin(ms * 0.02)
            // La fotocamera ci mette 200 ms, sia ad allargarsi sia a tornare
            val wideNow = asked >= 0 && ms - asked >= 200 && (left < 0 || ms - left < 200)
            if (wideNow) { wideAt = at; wideTs = ms }
            val margin = 0.026 - abs(at - wideAt)
            val net = if (going) speed else 0.0
            val on = g.update(ms * 1_000_000L, margin, (ms - wideTs) * 1_000_000L, abs(at - wideAt), net, net + shake * 20, going || shake > 0.0, wideNow, allowed = true)
            if (on != now) {
                out.add(ms to on)
                if (on) { asked = ms; left = -1 } else left = ms
                now = on
            }
        }
        return out
    }

    @Test
    fun `il riquadro chiede il campo largo solo quando ci si sposta davvero`() {
        val run = glances(1.2, 1_800)
        assertEquals("una volta sola: $run", 2, run.size)
        assertTrue("parte appena serve: $run", run[0].second && run[0].first in 500..640)
        assertTrue("finisce appena ci si ferma: $run", !run[1].second && run[1].first in 1_800..1_950)
        assertTrue("fermi non si perde nitidezza", glances(0.0, 0).isEmpty())
        assertTrue("il tremolio della mano non basta", glances(0.0, 0, shake = 0.03).isEmpty())
    }

    @Test
    fun `senza immagini larghe il riquadro le chiede anche da fermo ma una volta`() {
        val g = WideGlance()
        var on = 0
        var was = false
        for (ms in 0..2_400 step 33) {
            val now = g.update(ms * 1_000_000L, -1.0, 0L, 0.0, 0.0, 0.0, moving = false, wideNow = was, allowed = true)
            if (now && !was) on++
            was = now
        }
        assertEquals(1, on)
        val still = WideGlance()
        for (ms in 0..2_400 step 33) assertFalse("mai mentre si scatta o si registra", still.update(ms * 1_000_000L, -1.0, 0L, 0.0, 5.0, 5.0, true, false, allowed = false))
    }

    @Test
    fun `il registro dice di chi e la colpa di una fermata`() {
        val log = ViewfinderLog()
        log.mode = "Foto"
        var ms = 0L
        fun show(ts: Long) = log.shown(ts, ms * 1_000_000L, 2.0, 1.5, rushing = true, wide = false)
        for (k in 1..30) { log.arrived(ms * 1_000_000L); ms += 5; show(k.toLong()); ms += 28 }
        // La fotocamera continua a mandare immagini e noi non le mostriamo
        repeat(4) { log.arrived(ms * 1_000_000L); ms += 33 }
        show(40)
        // La fotocamera tace
        ms += 150; log.arrived(ms * 1_000_000L); ms += 5; show(41)
        val lines = log.lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0], lines[0].startsWith("Foto 2-5x:") && "fermate nostre 1 (max 160 ms)" in lines[0] && "della fotocamera 1 (max 155 ms)" in lines[0])
        assertTrue(lines[1], "nostra" in lines[1])
        assertTrue(lines[2], "della fotocamera" in lines[2])
    }

    @Test
    fun `un fotogramma appena piu stretto si mostra subito invece di fermare il mirino`() {
        val m = ZoomSyncModel()
        val ms = 1_000_000L
        m.onDesiredZoom(5f, 0L)
        val plan = ZoomSyncModel.Plan()
        val ts = LongArray(2)
        val at = LongArray(2)
        val shift = DoubleArray(2)
        for (k in 1..40) { m.onFrameResult(k * 33 * ms, 5f, "a", k * 33 * ms) }
        ts[0] = 39 * 33 * ms; ts[1] = 40 * 33 * ms
        at[0] = ts[0]; at[1] = ts[1]
        m.plan(1_340 * ms, ts, at, 2, plan, shift)
        assertEquals("la più recente", 1, plan.index)
        // L'ultima risulta ingrandita mezzo punto in più del dichiarato
        m.onFrameResult(41 * 33 * ms, 5f, "a", 41 * 33 * ms)
        ts[0] = ts[1]; at[0] = at[1]; ts[1] = 41 * 33 * ms; at[1] = ts[1]; shift[1] = 0.005
        m.onMeasured(ln(5.0), 0.005)
        m.plan(1_372 * ms, ts, at, 2, plan, shift)
        assertEquals("non si aspetta", 1, plan.index)
        assertEquals("riempie lo schermo", plan.shownLog, plan.frameLog, 1e-9)
        // Una lente nuova più stretta dell'8%: si mostra alla sua misura, se c'è chi copre il bordo
        m.onFrameResult(42 * 33 * ms, 5f, "b", 42 * 33 * ms)
        ts[0] = ts[1]; at[0] = at[1]; shift[0] = shift[1]; ts[1] = 42 * 33 * ms; at[1] = ts[1]; shift[1] = 0.085
        m.onMeasured(ln(5.0), 0.085)
        m.plan(1_405 * ms, ts, at, 2, plan, shift)
        assertEquals("senza copertura si aspetta", 0, plan.index)
        m.covers = true
        m.plan(1_410 * ms, ts, at, 2, plan, shift)
        assertEquals(1, plan.index)
        assertTrue("più stretta dello schermo", plan.frameLog > plan.shownLog + 0.05)
        m.covers = false
        m.rushing = true
        m.plan(1_413 * ms, ts, at, 2, plan, shift)
        assertEquals("di corsa si accetta il gradino", 1, plan.index)
        assertEquals(plan.shownLog, plan.frameLog, 1e-9)
    }

    @Test
    fun `se la fotocamera torna da un campo piu largo lo zoom sullo schermo non scivola`() {
        val m = ZoomSyncModel()
        val ms = 1_000_000L
        m.onDesiredZoom(30f, 0L)
        m.onCameraCommand(30f, 0L)
        val plan = ZoomSyncModel.Plan()
        var k = 0
        fun run(until: Int, zoom: Float) {
            while (k * 33 < until) {
                k++
                m.onFrameResult(k * 33 * ms, zoom, "a", k * 33 * ms)
                m.plan(k * 33 * ms, longArrayOf(k * 33 * ms), longArrayOf(k * 33 * ms), 1, plan, doubleArrayOf(0.0))
                assertEquals("a ${k * 33} ms", 30.0, exp(plan.shownZoom), 0.05)
            }
        }
        run(2_000, 30f)
        m.onCameraCommand(7.6f, 2_000 * ms)
        run(4_000, 7.6f)
        // Chiesto di nuovo 30x, ma per un po' arrivano ancora immagini larghe
        m.onCameraCommand(30f, 4_000 * ms)
        run(4_300, 7.6f)
        run(5_000, 30f)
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
    fun `si scopre quando una lente ingrandisce più o meno del dichiarato`() {
        // Sul Pixel 11 Pro XL il quadro a 1x e a 5x è più largo dell'8-9% rispetto a quello che dovrebbe essere
        val a = LensAligner(144, 108)
        val wide = picture(a.canvasW, a.canvasH, 0.0, 0.0, 1.0, ::texture)
        for (scale in listOf(0.88, 0.92, 1.0, 1.06, 1.11)) for ((dx, dy) in listOf(0.0 to 0.0, 3.0 to -2.0, -15.0 to 9.0)) {
            val narrow = picture(144, 108, 0.0, 0.0, 0.8) { x, y -> texture(x * scale + dx, y * scale + dy) }
            val m = a.match(narrow, wide)
            assertTrue("scala $scale spostamento $dx $dy: punteggio ${m.score}", m.found)
            assertEquals("scala", scale, m.scale.toDouble(), 0.006)
            assertEquals("spostamento", dx / 144, m.shiftX.toDouble(), 0.008)
            assertEquals("spostamento", dy / 108, m.shiftY.toDouble(), 0.008)
            assertTrue("sicuro della misura: ${m.scaleError}", m.scaleError < 0.012f)
        }
    }

    @Test
    fun `con un bordo solo si misura attraverso il bordo e non si inventa niente lungo di esso`() {
        // Un tetto contro il cielo, lo stipite di una porta: spostarsi lungo il bordo non cambia l'immagine
        val a = LensAligner(144, 108)
        val grain = java.util.Random(4)
        fun edge(w: Int, h: Int, dx: Double, dy: Double, slope: Double) = picture(w, h, dx, dy, 1.0) { x, y ->
            val d = (y - slope * x) / kotlin.math.sqrt(1 + slope * slope)
            90 + 70 / (1 + exp(d * 1.6)) + grain.nextGaussian() * 1.5
        }
        for (slope in listOf(0.0, 0.4)) for ((dx, dy) in listOf(0.0 to 0.0, 4.0 to 3.0, 17.0 to -11.0)) {
            val m = a.match(edge(144, 108, dx, dy, slope), edge(a.canvasW, a.canvasH, 0.0, 0.0, slope))
            val n = kotlin.math.sqrt(1 + slope * slope)
            val x = m.shiftX * 144.0
            val y = m.shiftY * 108.0
            val name = "pendenza $slope, spostamento $dx $dy: trovato $x $y"
            assertTrue(name, m.found)
            assertFalse(name, m.whole)
            assertEquals("$name, attraverso il bordo", (dy - slope * dx) / n, (y - slope * x) / n, 0.8)
            assertEquals("$name, lungo il bordo", 0.0, (x + slope * y) / n, 0.8)
            assertTrue("$name: l'ingrandimento da qui non si vede (${m.scaleError})", m.scaleError > 0.012f || abs(m.scale - 1f) < 0.004f)
        }
    }

    @Test
    fun `davanti a un muro bianco non si inventa uno spostamento`() {
        val a = LensAligner(144, 192)
        val m = a.match(picture(144, 192, 0.0, 0.0, 1.0) { _, _ -> 180.0 }, picture(a.canvasW, a.canvasH, 0.0, 0.0, 1.0) { _, _ -> 180.0 })
        assertFalse(m.found)
    }

    @Test
    fun `davanti a un muro la luce si confronta lo stesso`() {
        val a = LensAligner(144, 192)
        fun compare(light: Double, narrow: (Double, Double) -> Double, wide: (Double, Double) -> Double): LensAligner.Match =
            a.match(picture(144, 192, 0.0, 0.0, light, narrow), picture(a.canvasW, a.canvasH, 0.0, 0.0, 1.0, wide))
        // Un muro intero, e uno con un pezzo di cielo che nelle due immagini non sta nello stesso posto
        for ((up, down) in listOf(-999.0 to -999.0, -75.0 to -40.0)) {
            val m = compare(0.7, { _, y -> if (y < up) 230.0 else 150.0 }, { _, y -> if (y < down) 230.0 else 150.0 })
            assertTrue("bordo a $up e $down", m.light)
            if (!m.found) for (c in 0..2) assertEquals(0.7, (m.narrowRgb[c] / m.wideRgb[c]).toDouble(), 0.03)
        }
        // Scene ricche ma diverse: non c'è niente da confrontare
        assertFalse(compare(1.0, ::texture) { x, y -> texture(y * 1.7 + 911, x * 1.3 - 403) }.light)
    }

    // ------------------------------------------------------------------ passaggio da una lente all'altra

    @Test
    fun `al cambio di lente l'immagine non si sposta e poi rientra piano`() {
        val bridge = LensBridge()
        val zoom = ln(5.0)
        // La lente nuova vede tutto spostato del 25% dello schermo e più scuro del 20%
        val move = 0.25 / 5
        bridge.begin(1_000_000_000L, 0.0, 0.0, move, 0.0, zoom, LensBridge.FADE_S)
        assertEquals("parte esattamente dov'era", move, bridge.offsetX, 1e-9)
        assertEquals(1f, bridge.oldAlpha, 0f)
        assertEquals("con la luce di prima", 1.0, bridge.lightLeft, 1e-9)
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
        assertEquals(0.0, bridge.lightLeft, 1e-9)
        assertFalse(bridge.active)
    }

    @Test
    fun `senza margine lo spostamento non scopre mai i bordi`() {
        val bridge = LensBridge()
        assertEquals("fotogramma grande quanto lo schermo", 0.0, bridge.room(0.1, 0.0, ln(5.0), ln(5.0)), 1e-9)
        // Fotogramma largo il doppio: avanza metà schermo per parte
        val free = (1 / 2.5 - 1 / 5.0) / 2
        assertEquals(free, bridge.room(0.5, 0.0, ln(5.0), ln(2.5)), 1e-9)
    }

    @Test
    fun `tornando indietro con il telefono che si muove non restano strisce scoperte`() {
        // Nella registrazione del 29/12, 5 ritorni su 5 da oltre 15x mostravano pezzi di immagine stirati ai bordi
        var worst = 0.0
        for (screenMove in listOf(0.05, 0.15, 0.30, 0.45)) for (speed in listOf(-0.5, -2.0, -5.0, -9.0)) for (late in listOf(0.0, 0.12, 0.3)) for (side in listOf(1, -1)) {
            val bridge = LensBridge()
            var shown = ln(12.0)
            val move = side * screenMove / 12.0
            var t = 1_000_000_000L
            bridge.begin(t, 0.0, 0.0, move, 0.0, shown, LensBridge.FADE_WIDER_S)
            repeat(90) {
                t += 16_666_667L
                shown = max(ln(0.6), shown + speed / 60)
                bridge.update(t, 0.0, 0.0, 0.0, shown)
                // Il fotogramma non è mai più stretto dello schermo; [late] = quanto è più largo
                val frame = shown - late
                bridge.fit(shown, frame)
                val x = bridge.visibleX
                for (c in listOf(-0.5, 0.5)) {
                    val now = c * exp(frame - shown) + 0.5 + x * exp(frame)
                    val span = exp(bridge.oldZoomLog - shown)
                    val feather = ((span - 1.0) * 0.5).coerceIn(0.0005, 0.12)
                    val old = c * span + 0.5 + (x - bridge.oldX) * exp(bridge.oldZoomLog)
                    val byNew = max(0.0, max(-now, now - 1.0))
                    val byOld = if (bridge.oldValid && min(old, 1 - old) >= feather - 0.001) 0.0 else 1.0
                    if (byOld > 0.0) worst = max(worst, byNew)
                }
            }
        }
        assertTrue("striscia scoperta larga il ${"%.1f".format(worst * 100)}% dello schermo", worst < 0.002)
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
    fun `gli spostamenti imparati valgono per la stessa scena anche passando da una lente intermedia`() {
        val memory = LensMemory()
        val now = 500_000_000_000L
        repeat(4) { memory.learn("uw/2.2", "main/6.9", 0.05, 0.01, now) }
        memory.learn("main/6.9", "tele/18.0", -0.03, 0.004, now)
        memory.seen(2, "tele/18.0")
        assertEquals("tele/18.0", memory.home(2))
        assertEquals(0.03, memory.expected("tele/18.0", "main/6.9", now + 5_000_000_000L)!![0], 1e-6)
        val through = memory.expected("uw/2.2", "tele/18.0", now + 5_000_000_000L)
        assertNotNull(through)
        assertEquals(0.02, through!![0], 1e-6)
        assertEquals(0.014, through[1], 1e-6)
        assertNull(memory.expected("uw/2.2", "frontale", now))
        // Un minuto dopo si starà inquadrando altro, a un'altra distanza: meglio non prevedere che prevedere male
        assertNull(memory.expected("uw/2.2", "main/6.9", now + 70_000_000_000L))
        memory.learn("uw/2.2", "main/6.9", 0.01, 0.0, now + 80_000_000_000L)
        assertEquals("si ricomincia dalla scena nuova", 0.01, memory.expected("uw/2.2", "main/6.9", now + 81_000_000_000L)!![0], 1e-6)
        val restored = LensMemory().apply { restore(memory.save()) }
        assertEquals("quale lente lavora a ogni zoom resta", "tele/18.0", restored.home(2))
        assertNull(restored.expected("uw/2.2", "main/6.9", now + 81_000_000_000L))
        LensMemory().restore("robaccia|m;x|z;;|m;a>b;NaN?;1|s;x|s;1.0>2.0;ciao|l;x")
    }

    @Test
    fun `di quanto il dichiarato sbaglia si ricorda per ogni coppia di zoom`() {
        val memory = LensMemory()
        assertEquals("mai visto", 0.0, memory.scale(ln(0.5), ln(1.0)), 0.0)
        repeat(5) { memory.learnScale(ln(0.5), ln(1.0), -0.08) }
        memory.learnScale(ln(1.0), ln(2.0), 0.9) // assurdo: si ignora
        memory.latencyNs = 230_000_000L
        val restored = LensMemory().apply { restore(memory.save()) }
        for (m in listOf(memory, restored)) {
            assertEquals(-0.08, m.scale(ln(0.5), ln(1.0)), 1e-6)
            assertEquals("al ritorno è il contrario", 0.08, m.scale(ln(1.0), ln(0.5)), 1e-6)
            assertEquals(0.0, m.scale(ln(1.0), ln(2.0)), 0.0)
            assertEquals(230_000_000L, m.latencyNs)
        }
        val pixel = LensMemory().apply { restore(LensMemory.measuredOn("Pixel 11 Pro XL")) }
        assertEquals(-0.05, pixel.scale(ln(0.5), ln(1.0)), 0.01)
        assertEquals("il passaggio si conosce prima di farlo", -0.05, pixel.leap("3/2.02", "2/6.9", 1L)!![0], 1e-9)
        assertEquals(0.061, pixel.leap("4/19.52", "3/2.02", 1L)!![0], 1e-9)
        assertNull(pixel.leap("3/2.02", "7/1.0", 1L))
        assertEquals("", LensMemory.measuredOn("Pixel 10"))
    }

    @Test
    fun `i colori di una lente si ricordano la luce della scena no`() {
        val minute = 60_000_000_000L
        val memory = LensMemory()
        // La grandangolare vede una finestra e si scurisce del 14%, e per conto suo è un po' più fredda
        repeat(20) { memory.learnTint("main/6.9", "uw/2.0", doubleArrayOf(-0.17, -0.15, -0.13), minute) }
        val here = memory.evenOut("main/6.9", "uw/2.0", minute + 5)!!
        assertTrue("nella stessa scena si pareggia la luce: ${here.average()}", here.average() in 0.10..0.14)
        assertEquals("e la tinta", 0.04, here[0] - here[2], 0.006)
        val later = memory.evenOut("main/6.9", "uw/2.0", minute * 4)!!
        assertEquals("in un'altra scena la luce non c'entra più", 0.0, later.average(), 1e-3)
        assertEquals(0.04, later[0] - later[2], 0.006)
        val restored = LensMemory().apply { restore(memory.save() + "|t;fascia1>uw/2.0;0.2;0.0;0.0;3") }
        assertEquals(0.0, restored.evenOut("main/6.9", "uw/2.0", minute)!!.average(), 1e-3)
        assertNull("misure senza il nome della lente", restored.evenOut("fascia1", "uw/2.0", minute))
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
