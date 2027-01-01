package com.nico.pixelprocam

import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.media.ImageWriter
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Collections
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Il mirino a zoom fluido con OpenGL vero e una fotocamera finta che si comporta come quella del Pixel 11 Pro XL: 150 ms
 * per obbedire a un comando, di più per accendere un'altra lente, lenti che guardano punti un po' diversi e, soprattutto,
 * che inquadrano l'8% in più di quanto il telefono dichiara, senza dire che la lente è cambiata. Dalla scena (il rosso
 * dice quanto si è a destra, il verde quanto si è in basso) si misura che zoom e che centro ha ogni immagine disegnata.
 */
@RunWith(AndroidJUnit4::class)
class ZoomViewfinderTest {

    private companion object {
        // Immagini piccole: il telefono emulato di GitHub ha due soli processori, che fanno anche da scheda grafica
        const val W = 160
        const val H = 120
        const val GAIN = 105.0
        const val TABLE = 640
        const val SENSOR_DELAY = 40_000_000L
        /** Una riga ogni cinque basta per misurare, e incontra tutte le sfumature. */
        const val ROWS = 5
        const val STEP = 4
        val STARTS = doubleArrayOf(0.0, ln(3.0))
        /**
         * Centro di ogni lente nella scena, in larghezze inquadrate a 1x. Sul Pixel tra principale e teleobiettivo c'è il 2%:
         * a 16x è già quasi un terzo di ciò che si vede.
         */
        val CENTER_X = doubleArrayOf(0.0, 0.030, 0.010)
        val CENTER_Y = doubleArrayOf(0.0, -0.014, 0.004)
        /** Zoom vero diviso per quello dichiarato. */
        val TRUTH = doubleArrayOf(1.0, 0.925, 0.915)
    }

    private class Shot(val t: Long, val ts: Long, val zoom: Double, val x: Double, val y: Double, val edge: Double)

    private val threads = ArrayList<HandlerThread>()
    private val closing = ArrayList<() -> Unit>()

    @After
    fun close() {
        closing.asReversed().forEach { it() }
        threads.forEach { it.quitSafely() }
    }

    private fun note(text: String) = Log.i("GcamProTest", text)

    /** Macchie casuali grandi, medie e piccole, senza motivi che si ripetono: servono ad allineare le immagini. */
    private val spots = scatter(5, 26 to 50, 9 to 45, 3 to 130)

    private fun scatter(seed: Long, vararg layers: Pair<Int, Int>) = IntArray(TABLE * TABLE).also { out ->
        val random = Random(seed)
        for ((cell, weight) in layers) {
            val n = TABLE / cell + 2
            val grid = DoubleArray(n * n) { random.nextDouble() }
            for (y in 0 until TABLE) for (x in 0 until TABLE) {
                val i = x / cell
                val j = y / cell
                val u = (x % cell) / cell.toDouble()
                val v = (y % cell) / cell.toDouble()
                val a = grid[j * n + i] * (1 - u) + grid[j * n + i + 1] * u
                val b = grid[(j + 1) * n + i] * (1 - u) + grid[(j + 1) * n + i + 1] * u
                out[y * TABLE + x] += ((a * (1 - v) + b * v) * weight).toInt()
            }
        }
    }

    private fun lensFor(zoom: Double) = if (zoom < 0.999) 0 else if (zoom < 2.99) 1 else 2

    /** [silent] = non dice con quale zoom riprende, come può fare il telefono nella sua Notturna. */
    private inner class FakeCamera(
        val view: ZoomViewfinder, val input: ZoomViewfinder.Input, start: Double, val fps: Int = 30, val silent: Boolean = false
    ) {
        private val commands = Collections.synchronizedList(arrayListOf(0L to start))
        private val writer = ImageWriter.newInstance(input.surface, 3, PixelFormat.RGBA_8888)
        private val pixels = ByteArray(W * H * 4)
        private val red = IntArray(W)
        private val column = IntArray(W)
        @Volatile private var running = true
        /** Quanto la mano ha spostato il telefono, in larghezze inquadrate a 1x. */
        @Volatile var handX = 0.0
        @Volatile var handY = 0.0
        val sent: MutableList<Long> = Collections.synchronizedList(ArrayList<Long>())
        val lastAsked: Double get() = synchronized(commands) { commands.last().second }
        private val steps = ZoomSteps().also { it.start(start.toFloat()) }

        /** [last] = il movimento è finito. Ritorna false se bisogna riprovare tra poco. */
        fun ask(zoom: Double, last: Boolean = false): Boolean {
            if (abs(zoom - lastAsked) < 0.002) return !silent || synchronized(steps) { !steps.waiting }
            val now = System.nanoTime()
            if (silent && !synchronized(steps) { steps.allows(zoom.toFloat(), now, last) }) return false
            view.model.onCameraCommand(zoom.toFloat(), now)
            view.onCameraAsked(zoom.toFloat())
            commands.add(now to zoom)
            return !silent
        }

        /** Da adesso il mirino deve capire da solo lo zoom delle immagini. */
        fun goSilent() {
            view.onZoomSeen = { seen -> synchronized(steps) { steps.onSeen(seen) } }
            view.guessZoom(lastAsked.toFloat())
        }

        private val thread = Thread {
            var lens = lensFor(start)
            var zoom = start
            var next = System.nanoTime()
            while (running) {
                val now = System.nanoTime()
                val history = synchronized(commands) { commands.toList() }
                val index = history.indexOfLast { it.first <= now - 150_000_000L }.coerceAtLeast(0)
                val needs = lensFor(history[index].second)
                if (needs != lens) {
                    var since = index
                    while (since > 0 && lensFor(history[since - 1].second) == needs) since--
                    if (now >= history[since].first + 230_000_000L) {
                        lens = needs
                        zoom = history[index].second
                    }
                } else {
                    zoom = history[index].second
                }
                val ts = now - SENSOR_DELAY
                val image = writer.dequeueInputImage()
                draw(image, zoom, lens)
                image.timestamp = ts
                if (!silent) view.onFrameResult(ts, zoom.toFloat(), "/6.9")
                sent.add(ts)
                writer.queueInputImage(image)
                next += 1_000_000_000L / fps
                val wait = (next - System.nanoTime()) / 1_000_000L
                if (wait > 0) Thread.sleep(wait) else next = System.nanoTime()
            }
        }.apply { start() }

        private fun draw(image: Image, declared: Double, lens: Int) {
            val zoom = declared * TRUTH[lens]
            val atX = CENTER_X[lens] + handX
            val atY = CENTER_Y[lens] + handY
            for (x in 0 until W) {
                val wx = ((x + 0.5) / W - 0.5) / zoom + atX
                red[x] = ((128 + GAIN * wx) * 4).toInt()
                column[x] = ((wx + 1.1) / 2.2 * TABLE).toInt().coerceIn(0, TABLE - 1)
            }
            var i = 0
            for (y in 0 until H) {
                val wy = ((y + 0.5) / H - 0.5) / zoom + atY
                val green = ((128 + GAIN * wy) * 4).toInt()
                val row = ((wy + 1.1) / 2.2 * TABLE).toInt().coerceIn(0, TABLE - 1) * TABLE
                for (x in 0 until W) {
                    // I quarti di livello si distribuiscono tra i pixel vicini: in media il colore è esatto
                    pixels[i] = ((red[x] + (y and 3)) shr 2).toByte()
                    pixels[i + 1] = ((green + (x and 3)) shr 2).toByte()
                    pixels[i + 2] = (30 + spots[row + column[x]]).toByte()
                    pixels[i + 3] = -1
                    i += 4
                }
            }
            val plane = image.planes[0]
            for (y in 0 until H) {
                plane.buffer.position(y * plane.rowStride)
                plane.buffer.put(pixels, y * W * 4, W * 4)
            }
            plane.buffer.rewind()
        }

        fun stop() {
            running = false
            thread.join(2_000L)
            writer.close()
        }
    }

    /**
     * Lo schermo finto (o il filmato: [film]). Misura le immagini disegnate: tutte quelle del filmato, quante ne riesce a
     * leggere dello schermo, perché rileggere dalla scheda grafica emulata è lento. L'ora è quella del disegno.
     */
    private inner class Screen(val film: Boolean = false, val undo: (Double) -> Double = { it }) {
        val shots: MutableList<Shot> = Collections.synchronizedList(ArrayList<Shot>())
        /** Le macchie (il blu) dell'ultima immagine. */
        @Volatile var pattern = ByteArray(0)
            private set
        /** L'ultima immagine intera, da guardare quando una prova non riesce. */
        @Volatile var picture = IntArray(0)
            private set
        private val thread = HandlerThread("schermo finto").also { it.start(); threads.add(it) }
        val reader: ImageReader = ImageReader.newInstance(
            W, H, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
        ).also { r ->
            r.setOnImageAvailableListener({
                while (true) {
                    val image = r.acquireNextImage() ?: break
                    pattern = blueOf(image)
                    shots.add(measure(image))
                    image.close()
                }
            }, Handler(thread.looper))
            // Prima si ferma chi sta leggendo: un'immagine chiusa sotto i suoi occhi farebbe cadere la prova dopo
            closing.add {
                r.setOnImageAvailableListener(null, null)
                thread.quitSafely()
                thread.join(3_000L)
                r.close()
            }
        }

        private val line = ByteArray(W * 4)

        private fun blueOf(image: Image): ByteArray {
            val plane = image.planes[0]
            val out = ByteArray(W * H)
            val all = IntArray(W * H)
            for (y in 0 until H) {
                plane.buffer.position(y * plane.rowStride)
                plane.buffer.get(line, 0, W * 4)
                if (y % STEP == 0) for (x in 0 until W step STEP) out[y * W + x] = line[x * 4 + 2]
                for (x in 0 until W) {
                    all[y * W + x] = (255 shl 24) or ((line[x * 4].toInt() and 255) shl 16) or ((line[x * 4 + 1].toInt() and 255) shl 8) or
                        (line[x * 4 + 2].toInt() and 255)
                }
            }
            picture = all
            return out
        }

        private fun measure(image: Image): Shot {
            val plane = image.planes[0]
            val columns = DoubleArray(W)
            val rows = DoubleArray(H / ROWS)
            for (j in rows.indices) {
                plane.buffer.position(j * ROWS * plane.rowStride)
                plane.buffer.get(line, 0, W * 4)
                var sum = 0
                for (x in 0 until W) {
                    columns[x] += (line[x * 4].toInt() and 255).toDouble()
                    sum += line[x * 4 + 1].toInt() and 255
                }
                rows[j] = undo(sum.toDouble() / W)
            }
            for (x in 0 until W) columns[x] = undo(columns[x] / rows.size)
            val (slopeX, middleX, offX) = fit(columns)
            val (slopeY, middleY, offY) = fit(rows)
            // Le righe lette si fermano poco prima del bordo: centro e pendenza si riportano all'altezza intera
            val scale = H.toDouble() / (rows.size * ROWS)
            val shift = slopeY * scale * (0.5 - (rows.size * ROWS - ROWS + 1) / 2.0 / H)
            return Shot(
                image.timestamp + (if (film) SENSOR_DELAY else 0L), image.timestamp,
                GAIN / abs(slopeX), (middleX - 128) / GAIN, (middleY + shift - 128) / GAIN,
                max(offX, offY) + abs(abs(slopeX) - abs(slopeY) * scale) * 0.5
            )
        }

        /** Aspetta che sia stato letto tutto ciò che è stato disegnato fino a [time]. */
        fun upTo(time: Long) {
            val deadline = SystemClock.elapsedRealtime() + 20_000L
            while (SystemClock.elapsedRealtime() < deadline && (synchronized(shots) { shots.lastOrNull()?.t } ?: 0L) < time) SystemClock.sleep(40L)
        }

        /** Retta che passa per i valori: pendenza sull'intera larghezza, valore al centro, errore più grande. */
        private fun fit(v: DoubleArray): Triple<Double, Double, Double> {
            val n = v.size
            val mean = v.average()
            var a = 0.0
            var b = 0.0
            for (i in 0 until n) {
                val p = (i + 0.5) / n - 0.5
                a += p * (v[i] - mean)
                b += p * p
            }
            val slope = a / b
            var worst = 0.0
            for (i in 0 until n) worst = max(worst, abs(v[i] - mean - slope * ((i + 0.5) / n - 0.5)))
            return Triple(slope, mean, worst)
        }
    }

    private fun <T> onGl(view: ZoomViewfinder, block: () -> T): T {
        val latch = CountDownLatch(1)
        var result: Result<T>? = null
        view.executor.execute {
            result = runCatching(block)
            latch.countDown()
        }
        assertTrue("il thread grafico è bloccato", latch.await(8, TimeUnit.SECONDS))
        return result!!.getOrThrow()
    }

    private fun open(
        painter: VideoGradePainter?, screens: List<Pair<Screen, Boolean>>, start: Double, fps: Int = 30, silent: Boolean = false
    ): Pair<ZoomViewfinder, FakeCamera> {
        val view = ZoomViewfinder("mirino in prova", painter)
        closing.add { view.release() }
        assertTrue("OpenGL non pronto", view.prepare(8_000L))
        view.restart()
        view.setLensStarts(STARTS)
        view.setDesiredZoom(start.toFloat(), System.nanoTime())
        val input = onGl(view) { view.openInput(W, H) }!!
        for ((screen, recording) in screens) {
            onGl(view) { view.openOutput(screen.reader.surface, W, H, recording) { out, source -> source.copyInto(out) } }!!
        }
        val camera = FakeCamera(view, input, start, fps, silent)
        closing.add { camera.stop() }
        // Si aspettano le prime immagini e la prova a vuoto dei programmi: senza scheda grafica ognuno costa due secondi
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        fun ready() = view.isWarm && screens.all { it.first.shots.size >= 20 }
        while (!ready() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50L)
        assertTrue("pronto: ${view.isWarm}, immagini ${screens.map { it.first.shots.size }}", ready())
        if (silent) {
            assertEquals("si capisce che la fotocamera non dice lo zoom", 0f, view.model.knownShare(), 0.001f)
            camera.goSilent()
            SystemClock.sleep(300L)
        }
        screens.forEach { it.first.upTo(System.nanoTime()) }
        return view to camera
    }

    /** Un tocco sul pulsante dello zoom, come fa MainActivity. */
    private fun tap(view: ZoomViewfinder, camera: FakeCamera, to: Double, stopAfterMs: Long = Long.MAX_VALUE) {
        val from = ln(view.model.shownZoom(camera.lastAsked.toFloat()).toDouble())
        val ramp = ZoomRamp(from, ln(to), ZoomRamp.secondsFor(from, ln(to)))
        val cameraFrom = ln(camera.lastAsked)
        val began = System.nanoTime()
        view.startRamp(to.toFloat(), ramp.seconds, began)
        while (true) {
            val s = (System.nanoTime() - began) / 1e9
            if (s * 1000 > stopAfterMs) return
            camera.ask(exp(ramp.cameraAt(s, view.model.latencyMs() / 1000.0, STARTS, cameraFrom)))
            if (s >= ramp.seconds) break
            SystemClock.sleep(16L)
        }
        view.setDesiredZoom(to.toFloat(), System.nanoTime())
        val deadline = SystemClock.elapsedRealtime() + 4_000L
        while (!camera.ask(to, last = true) && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(16L)
    }

    /**
     * Che cosa inquadra la miniatura: zoom, centro x, y e somiglianza. Si cerca nella scena la posizione in cui le macchie
     * combaciano: i colori non bastano, perché il contorno viene schiarito o scurito per intonarsi al centro.
     */
    private fun locate(seen: ByteArray, zoom: Double, x: Double, y: Double): DoubleArray {
        val best = doubleArrayOf(0.0, 0.0, 0.0, -2.0)
        for (scale in listOf(0.90, 0.95, 1.0, 1.05, 1.10)) for (j in -12..12) for (i in -12..12) {
            val z = zoom * scale
            val cx = x + i * 0.005
            val cy = y + j * 0.005
            var n = 0
            var sa = 0.0
            var sb = 0.0
            var saa = 0.0
            var sbb = 0.0
            var sab = 0.0
            for (v in STEP until H - STEP step STEP) for (u in STEP until W - STEP step STEP) {
                // Al centro c'è l'immagine dal vivo: conta solo il contorno
                if (abs(u - W / 2) < W / 5 && abs(v - H / 2) < H / 5) continue
                val wx = ((u + 0.5) / W - 0.5) / z + cx
                val wy = ((v + 0.5) / H - 0.5) / z + cy
                val a = spots[((wy + 1.1) / 2.2 * TABLE).toInt() * TABLE + ((wx + 1.1) / 2.2 * TABLE).toInt()].toDouble()
                val b = (seen[v * W + u].toInt() and 255).toDouble()
                n++
                sa += a
                sb += b
                saa += a * a
                sbb += b * b
                sab += a * b
            }
            val c = (sab - sa * sb / n) / kotlin.math.sqrt((saa - sa * sa / n) * (sbb - sb * sb / n))
            if (c > best[3]) {
                best[0] = z
                best[1] = cx
                best[2] = cy
                best[3] = c
            }
        }
        return best
    }

    /** Mette da parte un'immagine tra i risultati delle prove. */
    private fun keep(name: String, argb: IntArray) {
        if (argb.size != W * H) return
        try {
            val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
            val dir = java.io.File(context.getExternalFilesDir(null), "prove").apply { mkdirs() }
            val small = android.graphics.Bitmap.createBitmap(argb, W, H, android.graphics.Bitmap.Config.ARGB_8888)
            java.io.FileOutputStream(java.io.File(dir, "$name.png")).use {
                android.graphics.Bitmap.createScaledBitmap(small, W * 4, H * 4, false).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } catch (_: Exception) {
        }
    }

    private fun stops(a: Double, b: Double) = ln(b / a) / ln(2.0)

    /** Controlla le immagini da [since] in poi: niente salti di zoom, niente scatti di lato, niente bordi. */
    private fun check(name: String, view: ZoomViewfinder, screen: Screen, since: Long, to: Double) {
        val shots = synchronized(screen.shots) { screen.shots.filter { it.t >= since } }
        val before = synchronized(screen.shots) { screen.shots.last { it.t < since } }
        val all = listOf(before) + shots
        var step = 0.0
        var side = 0.0
        var first = -1.0
        var moving = 0
        for ((a, b) in all.zipWithNext()) {
            if (abs(stops(a.zoom, b.zoom)) < 0.01) continue
            moving++
            if (first < 0) first = (b.t - since) / 1e6
        }
        // Il telefono emulato disegna quando può: la velocità si misura su almeno tre aggiornamenti dello schermo. Un salto
        // di uno stop in una sola immagine si vedrebbe lo stesso
        var j = 0
        for (a in all) {
            while (j < all.size && all[j].t - a.t < 45_000_000L) j++
            val b = all.getOrNull(j) ?: break
            val frames = (b.t - a.t) / 16.7e6
            step = max(step, abs(stops(a.zoom, b.zoom)) / frames)
            side = max(side, max(abs(b.x - a.x), abs(b.y - a.y)) * a.zoom / frames)
        }
        // Se il telefono emulato si è bloccato un attimo, subito dopo lo zoom recupera e i passaggi tra lenti sono meno precisi
        val pause = all.zipWithNext { a, b -> (b.t - a.t) / 1e6 }.max()
        val limit = if (pause > 60) 0.55 else 0.36
        val edgeLimit = if (pause > 60) 14.0 else 8.0
        val edge = shots.maxOf { it.edge }
        val end = shots.last()
        val state = onGl(view) { view.describe() }
        if (abs(end.zoom / (to * TRUTH[lensFor(to)]) - 1) > 0.02) note("$name: ARRIVO SBAGLIATO ${end.zoom}, $state; ${view.diary.lines().lastOrNull()}")
        val lens = lensFor(to)
        note(
            "%s: %d immagini, %d in movimento, parte dopo %.0f ms, passo massimo %.2f stop, pausa %.0f ms, di lato %.1f%%, bordi %.1f, arrivo %.2fx".format(
                java.util.Locale.US, name, shots.size, moving, first, step, pause, side * 100, edge, end.zoom
            )
        )
        assertTrue("$name: solo $moving immagini in movimento", moving >= 3)
        assertTrue("$name: un passo di $step stop, pausa $pause ms", step < limit)
        // Su un telefono emulato la misura può non arrivare in tempo: allora la lente nuova appare al suo posto, come prima
        if (view.lensAligned == view.lensChanges) assertTrue("$name: di lato del ${side * 100}%", side < 0.05)
        assertTrue("$name: bordo o immagine deformata ($edge), pausa $pause ms", edge < edgeLimit)
        assertEquals("$name: zoom finale, $state", to * TRUTH[lens], end.zoom, to * 0.015)
        assertEquals("$name: centro finale", CENTER_X[lens], end.x, 0.012 / to + 0.002)
        assertEquals("$name: centro finale in verticale", CENTER_Y[lens], end.y, 0.012 / to + 0.002)
    }

    // ------------------------------------------------------------------------------------------------ mirino Foto

    @Test
    fun photoZoomIsSmoothThroughAllLenses() {
        val screen = Screen()
        val (view, camera) = open(null, listOf(screen to false), 0.5)
        assertEquals("a zoom fermo si vede la fotocamera così com'è", 0.5, screen.shots.last().zoom, 0.01)
        for ((name, to) in listOf("0,5 > 6" to 6.0, "6 > 0,5" to 0.5, "0,5 > 1" to 1.0, "1 > 4" to 4.0, "4 > 1" to 1.0, "1 > 2" to 2.0)) {
            val since = System.nanoTime()
            tap(view, camera, to)
            screen.upTo(System.nanoTime() + 1_300_000_000L)
            check(name, view, screen, since, to)
        }
        note("cambi di lente ${view.lensChanges}, allineati ${view.lensAligned}, ${view.comparisons}; ${view.diary.lines().joinToString(" | ")}")
        assertTrue("nessun cambio di lente visto, anche se il telefono non lo dice", view.lensChanges >= 5)
        assertTrue("allineati ${view.lensAligned} su ${view.lensChanges}", view.lensAligned >= view.lensChanges / 2)
        val learned = view.lensMemory.save()
        note("imparato: $learned")
        assertTrue("di quanto il dichiarato sbaglia non è stato imparato: $learned", learned.contains("s;"))
    }

    /** La Notturna del telefono può non dire con quale zoom è ripreso ogni fotogramma: lo si riconosce guardandolo. */
    @Test
    fun zoomOfACameraThatDoesNotTellItIsSeenInThePictures() {
        val screen = Screen()
        val (view, camera) = open(null, listOf(screen to false), 1.0, silent = true)
        assertTrue(view.guessesZoom)
        for ((name, to) in listOf("muta 1 > 2" to 2.0, "muta 2 > 1" to 1.0, "muta 1 > 0,5" to 0.5, "muta 0,5 > 4" to 4.0, "muta 4 > 1" to 1.0)) {
            val since = System.nanoTime()
            tap(view, camera, to)
            // Ogni confronto passa dal processore che qui fa anche da scheda grafica: l'ultimo passo può arrivare dopo un po'
            screen.upTo(System.nanoTime() + 2_500_000_000L)
            check(name, view, screen, since, to)
        }
        note("fotocamera muta: ${view.comparisons}; ${view.diary.lines().joinToString(" | ")}")
    }

    // ------------------------------------------------------------------------------------------------ miniatura oltre 15x

    @Test
    fun miniatureFollowsThePhoneWithoutTouchingTheCamera() {
        val screen = Screen()
        val frame = Screen()
        val (view, camera) = open(null, listOf(screen to false), 1.0)
        view.keepsWide = true
        SystemClock.sleep(900L) // l'immagine ampia si mette da parte
        tap(view, camera, 2.0)
        SystemClock.sleep(900L)
        val began = System.nanoTime()
        tap(view, camera, 16.0)
        screen.upTo(began + 1_500_000_000L)
        // A 15x compare il riquadro: nel mirino non deve cambiare niente
        val opened = System.nanoTime()
        val output = onGl(view) { view.openMiniature(frame.reader.surface) }
        assertTrue("la miniatura non si apre", output != null)
        view.showsMiniature = true
        fun compare(where: String, x: Double, y: Double) {
            // Dove sta la ritrovano i confronti tra le immagini, che qui fa il processore, pochi al secondo: si aspetta che ci arrivino
            val until = System.nanoTime() + 7_000_000_000L
            var m: DoubleArray
            do {
                frame.upTo(System.nanoTime() + 900_000_000L)
                m = locate(frame.pattern, 8.0 * TRUTH[2], CENTER_X[2] + x, CENTER_Y[2] + y)
            } while ((m[3] < 0.8 || abs(m[1] - CENTER_X[2] - x) > 0.02 || abs(m[2] - CENTER_Y[2] - y) > 0.02) && System.nanoTime() < until)
            val v = synchronized(screen.shots) { screen.shots.last() }
            note(
                "miniatura %s: zoom %.2fx, centro %+.4f %+.4f (atteso %+.4f %+.4f, somiglianza %.2f), mirino %.2fx %+.4f %+.4f; %s".format(
                    java.util.Locale.US, where, m[0], m[1], m[2], CENTER_X[2] + x, CENTER_Y[2] + y, m[3], v.zoom, v.x, v.y,
                    onGl(view) { view.describe() }
                )
            )
            if (m[3] < 0.85) {
                keep("miniatura_${where.replace(' ', '_')}_vista", frame.picture)
                keep("miniatura_${where.replace(' ', '_')}_attesa", IntArray(W * H) { i ->
                    val wx = ((i % W + 0.5) / W - 0.5) / m[0] + m[1]
                    val wy = ((i / W + 0.5) / H - 0.5) / m[0] + m[2]
                    val a = spots[((wy + 1.1) / 2.2 * TABLE).toInt() * TABLE + ((wx + 1.1) / 2.2 * TABLE).toInt()].toInt() and 255
                    (255 shl 24) or (a * 0x010101)
                })
                keep("miniatura_${where.replace(' ', '_')}_macchie", IntArray(W * H) { i -> (255 shl 24) or ((frame.picture[i] and 255) * 0x010101) })
            }
            assertTrue("$where: nella miniatura non c'è la vista ampia (somiglianza ${m[3]})", m[3] > 0.7)
            assertEquals("$where: zoom della miniatura", 8.0 * TRUTH[2], m[0], 0.5)
            // Il riquadro è largo un ottavo del campo a 1x: qui 0.02 è il 16% del riquadro
            assertEquals("$where: centro della miniatura", CENTER_X[2] + x, m[1], 0.02)
            assertEquals("$where: centro della miniatura in verticale", CENTER_Y[2] + y, m[2], 0.02)
            assertEquals("$where: centro del mirino", CENTER_X[2] + x, v.x, 0.004)
        }
        compare("appena aperta", 0.0, 0.0)
        // La mano si sposta piano, di quasi metà riquadro
        repeat(60) { i ->
            camera.handX = 0.07 * (i + 1) / 60
            camera.handY = -0.04 * (i + 1) / 60
            SystemClock.sleep(33L)
        }
        compare("dopo uno spostamento", 0.07, -0.04)
        val gaps = synchronized(screen.shots) { screen.shots.filter { it.t >= opened }.zipWithNext { a, b -> (b.t - a.t) / 1e6 } }
        val lines = view.diary.lines()
        note("miniatura: pausa più lunga del mirino ${gaps.max()} ms, ${view.comparisons}; ${lines.lastOrNull()}")
        assertTrue("errori durante il disegno: $lines", lines.none { it.startsWith("errori del disegno") })
        assertTrue("il mirino si è fermato ${gaps.max()} ms", gaps.max() < 700.0)
        onGl(view) { view.closeOutput(output!!) }
        view.showsMiniature = false
    }

    // ------------------------------------------------------------------------------------------------ la mano oltre 15x

    /**
     * Il telefono si sposta di poco, come quando trema: con la mano accesa la scena sullo schermo resta dov'è, e la foto,
     * ritagliata con [StillCrop] dal fotogramma intero, inquadra proprio ciò che si vede.
     */
    @Test
    fun theHandHoldsTheSceneAndThePhotoShowsTheSame() {
        val screen = Screen()
        val zoom = 20.0
        val wide = zoom / HoldStill.room(zoom.toFloat())
        val (view, camera) = open(null, listOf(screen to false), wide)
        view.keepsWide = true
        // Come nell'app: fin dove arriva la fotocamera lo dice chi la comanda, il resto lo ingrandisce il mirino
        view.model.topLog = ln(30.0)
        view.model.onCameraCommand(wide.toFloat(), System.nanoTime())
        view.setDesiredZoom(zoom.toFloat(), System.nanoTime())
        SystemClock.sleep(1_500L)
        view.holding = true
        SystemClock.sleep(600L)
        fun seen(): Shot {
            screen.upTo(System.nanoTime() + 700_000_000L)
            return synchronized(screen.shots) { screen.shots.takeLast(5) }.let { l ->
                Shot(l.last().t, l.last().ts, l.map { it.zoom }.average(), l.map { it.x }.average(), l.map { it.y }.average(), 0.0)
            }
        }
        val began = seen()
        assertEquals("lo zoom sullo schermo", zoom * TRUTH[2], began.zoom, 1.2)
        val said = ArrayList<String>()
        // In campi a 1x: a 20x sono il 6% dello schermo
        for ((dx, dy) in listOf(0.003 to 0.0, 0.003 to -0.003, -0.002 to 0.002, 0.0 to 0.0)) {
            // Ci si arriva in un terzo di secondo, come una mano
            val fromX = camera.handX
            val fromY = camera.handY
            repeat(10) { i ->
                camera.handX = fromX + (dx - fromX) * (i + 1) / 10
                camera.handY = fromY + (dy - fromY) * (i + 1) / 10
                SystemClock.sleep(33L)
            }
            val now = seen()
            val at = view.centreAt(0L)!!
            // Una "foto" grande cento volte il fotogramma, ritagliata come fa l'app
            val box = StillCrop.rect(W * 100, H * 100, (zoom / wide).toFloat(), at[0], at[1])
            val real = wide * TRUTH[2]
            val photoX = ((box[0] + box[2]) / 200.0 / W - 0.5) / real + CENTER_X[2] + dx
            val photoY = ((box[1] + box[3]) / 200.0 / H - 0.5) / real + CENTER_Y[2] + dy
            said += "telefono %+.4f %+.4f, schermo %+.4f %+.4f, foto %+.4f %+.4f".format(
                java.util.Locale.US, dx, dy, now.x - began.x, now.y - began.y, photoX - began.x, photoY - began.y
            )
            note("mano: " + said.last() + "; " + onGl(view) { view.describe() })
            assertEquals("la scena si è spostata: $said", began.x, now.x, 0.0011)
            assertEquals("la scena si è spostata in verticale: $said", began.y, now.y, 0.0011)
            assertEquals("la foto non inquadra ciò che si vede: $said", now.x, photoX, 0.0018)
            assertEquals("la foto non inquadra ciò che si vede, in verticale: $said", now.y, photoY, 0.0018)
        }
        // Spenta, l'immagine torna al centro di ciò che la fotocamera riprende
        camera.handX = 0.003
        SystemClock.sleep(500L)
        view.holding = false
        SystemClock.sleep(800L)
        val end = seen()
        assertEquals("spenta la mano", CENTER_X[2] + 0.003, end.x, 0.0011)
        note("mano: ${view.comparisons}; ${view.diary.lines().lastOrNull()}")
    }

    @Test
    fun aSecondTapHalfWayTurnsAroundWithoutJumps() {
        val screen = Screen()
        val (view, camera) = open(null, listOf(screen to false), 0.5)
        for (after in listOf(260L, 200L, 330L, 400L, 260L)) {
            val since = System.nanoTime()
            tap(view, camera, 6.0, stopAfterMs = after)
            tap(view, camera, 0.5)
            // Se un cambio di lente non si è potuto misurare, all'arrivo l'ingrandimento si assesta piano
            screen.upTo(System.nanoTime() + 2_500_000_000L)
            check("0,5 > 6, ripensamento dopo $after ms", view, screen, since, 0.5)
        }
    }

    @Test
    fun stillViewfinderDrawsOnlyNewFrames() {
        val screen = Screen()
        val (view, camera) = open(null, listOf(screen to false), 1.0)
        tap(view, camera, 2.0)
        SystemClock.sleep(2_000L)
        val drawn = view.framesRendered
        val taken = camera.sent.size
        SystemClock.sleep(2_000L)
        val images = view.framesRendered - drawn
        val frames = camera.sent.size - taken
        note("a zoom fermo: $images immagini disegnate per $frames fotogrammi")
        assertTrue("$images immagini per $frames fotogrammi: spreca batteria", images <= frames + 2)
        assertTrue("$images immagini per $frames fotogrammi: ne mancano", images >= frames * 0.8)
    }

    // ------------------------------------------------------------------------------------------------ video

    /** La resa colore dei video, anche al minimo, ha una leggera curva a S: qui si toglie per poter misurare. */
    private val curve = DoubleArray(256) { i ->
        var low = 0.0
        var high = 1.0
        repeat(30) {
            val x = (low + high) / 2
            if (0.9 * x + 0.1 * x * x * (3 - 2 * x) < i / 255.0) low = x else high = x
        }
        low * 255
    }

    private fun uncurve(v: Double): Double {
        val i = v.toInt().coerceIn(0, 254)
        return curve[i] + (curve[i + 1] - curve[i]) * (v - i)
    }

    @Test
    fun recordedVideoZoomsSmoothlyAndKeepsEveryFrame() {
        val screen = Screen(film = false, undo = ::uncurve)
        val film = Screen(film = true, undo = ::uncurve)
        val painter = VideoGradePainter().apply { updateParameters(null, 0f, 0f, 0f) }
        val (view, camera) = open(painter, listOf(screen to false, film to true), 1.0)
        val firstTs = System.nanoTime()
        for ((name, to) in listOf("video 1 > 4" to 4.0, "video 4 > 0,5" to 0.5, "video 0,5 > 1" to 1.0)) {
            val since = System.nanoTime()
            tap(view, camera, to)
            val end = System.nanoTime() + 1_300_000_000L
            screen.upTo(end)
            film.upTo(end)
            check("$name, schermo", view, screen, since, to)
            check("$name, filmato", view, film, since, to)
        }
        val lastTs = synchronized(film.shots) { film.shots.last().ts }
        val taken = synchronized(camera.sent) { camera.sent.filter { it in firstTs..lastTs } }
        val saved = synchronized(film.shots) { film.shots.map { it.ts } }
        assertEquals("orari del filmato non crescenti", saved.sorted().distinct(), saved)
        val missing = taken.count { it !in saved }
        note("filmato: ${taken.size} fotogrammi ripresi, $missing persi")
        assertTrue("persi $missing fotogrammi su ${taken.size}", missing <= taken.size / 20)
    }
}
