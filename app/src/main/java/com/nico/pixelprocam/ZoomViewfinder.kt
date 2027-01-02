package com.nico.pixelprocam

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Trace
import android.util.Size
import android.view.Choreographer
import android.view.Surface
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.ln

/** Chi disegna il mirino e sa calcolare da sé la curva dello zoom: la modalità Foto e i video con effetto GPU. */
interface ZoomFollower {
    val viewfinder: ZoomViewfinder
}

/** Come colorare l'immagine. Il mirino Foto la lascia com'è; il video applica la sua resa. Solo thread OpenGL. */
interface ZoomPainter {
    fun setUp()

    /** Fa girare una volta a vuoto un programma dello zoom, [step] da 0 a 2: il primo uso è lento. */
    fun warm(step: Int, compositor: ZoomCompositor, camera: Int)

    /**
     * Il fotogramma della fotocamera, intero e senza passaggi in corso. [gain] = correzione di luce e colori di questa lente (rosso,
     * verde, blu); [recording]: va nel filmato, non nel mirino.
     */
    fun paintCamera(camera: Int, width: Int, height: Int, matrix: FloatArray, gain: FloatArray, recording: Boolean)

    /** Ciò che si vede nel mirino durante uno zoom. */
    fun paintViewfinder(compositor: ZoomCompositor, matrix: FloatArray)

    /** L'immagine per il filmato durante uno zoom. [camera]: vedi [ZoomCompositor.drawRecording]. */
    fun paintRecording(compositor: ZoomCompositor, matrix: FloatArray, camera: Int)

    /** Il riquadro che oltre 15x mostra dove si punta, grande [width] x [height]. */
    fun paintMiniature(compositor: ZoomCompositor, matrix: FloatArray, width: Int, height: Int)

    fun release()
}

/**
 * Il mirino a zoom fluido, su un thread OpenGL tutto suo: riceve i fotogrammi su una superficie e li disegna su una o più
 * altre (schermo e, nei video, il filmato da salvare). Non dipende da CameraX, così si prova anche con una fotocamera
 * finta. Senza [painter] è il mirino Foto.
 */
class ZoomViewfinder(name: String, private val painter: ZoomPainter? = null) {

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val WARM_DELAY_MS = 500L
        private const val WARM_NEXT_MS = 200L
        /** Ogni quanto si guarda se la scheda grafica ha consegnato le immagini da confrontare. */
        private const val COLLECT_MS = 2L
    }

    class Input internal constructor(
        internal val textureId: Int,
        internal val texture: SurfaceTexture,
        val surface: Surface,
        internal val width: Int,
        internal val height: Int
    ) {
        internal var pending = 0
        internal var released = false
        internal var ts = 0L
        internal val matrix = FloatArray(16)
    }

    class Output internal constructor(
        internal val surface: Surface,
        internal val eglSurface: EGLSurface,
        internal val width: Int,
        internal val height: Int,
        internal val recording: Boolean,
        internal val miniature: Boolean,
        internal val transform: (FloatArray, FloatArray) -> Unit
    ) {
        internal var configured = false
    }

    val model = ZoomSyncModel()
    val diary = ZoomDiary()
    /** Solo nell'app di prova: vedi [ViewfinderLog]. */
    @Volatile var log: ViewfinderLog? = null

    // -4 = Process.THREAD_PRIORITY_DISPLAY
    private val glThread = HandlerThread(name, -4).apply { start() }
    private val glHandler = Handler(glThread.looper)
    // Anche nei video il confronto si fa altrove: sul posto teneva fermo il mirino a ogni fotogramma. Vedi [filmFrame]
    private val alignWorker = Executors.newSingleThreadExecutor { job ->
        Thread({
            // Da questo confronto dipende dove va la prossima immagine: sui core veloci, come chi la disegna
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            } catch (_: Throwable) {
            }
            pace?.join()
            job.run()
        }, "GcamPro-Lenti")
    }
    /** Il ritmo del lavoro, da dire ad Android: vedi [WorkPace]. Si sceglie prima di aprire la fotocamera. */
    @Volatile var pace: WorkPace? = null
        set(value) {
            field = value
            if (value != null) glHandler.post { value.join() }
        }
    val executor: Executor = Executor { cmd -> glHandler.post(cmd) }

    /** La scheda grafica e il suo programma di controllo, per la diagnostica. */
    @Volatile var graphics = ""
        private set
    /** Rimpicciolisce la superficie del mirino, se è più grande dello schermo: riceve la misura chiesta, rende quella data (null = va bene). */
    @Volatile var shrink: ((Int, Int) -> Size?)? = null
    /** A che misura si disegna il mirino: per la diagnostica. */
    @Volatile var drawnSize = "-"
        private set
    /** Fotogrammi realmente disegnati: se dopo il bind resta fermo, MainActivity torna al mirino classico. */
    @Volatile var framesRendered: Long = 0L
        private set
    /** False se manca la memoria video per seguire lo zoom: le immagini si mostrano come arrivano. */
    @Volatile var canFollow = true
        private set
    /** True quando tutti i programmi grafici sono già stati usati almeno una volta. */
    @Volatile var isWarm = false
        private set
    val lensChanges: Int get() = compositor.lensChanges
    val lensAligned: Int get() = compositor.lensAligned
    val lensMemory: LensMemory get() = compositor.memory
    /** Quanti confronti tra immagini, quanti senza esito, e quali lenti dichiara il telefono. */
    val comparisons: String
        get() = String.format(
            Locale.US, "%d confronti, %d non riusciti, lettura %.1f ms (massimo %.1f), risposta dopo %.0f ms (massimo %.0f), lenti dichiarate %s",
            compositor.compared, compositor.unclear, compositor.readNs / 1e6, compositor.longestReadNs / 1e6,
            compositor.answerNs / 1e6, compositor.longestAnswerNs / 1e6,
            synchronized(compositor.declared) { compositor.declared.joinToString(" ").ifEmpty { "nessuna" } }
        )
    /** Misura delle immagini che arrivano davvero dalla fotocamera, e con quanto anticipo si chiede ogni lente: per la diagnostica. */
    val frameSize: String get() = compositor.frameSize
    val wakes: String get() = model.lensWakes().joinToString(" ") { String.format(Locale.US, "%.0f", it * 1000) }.ifEmpty { "-" } + " ms"
    /** Che cosa si vede adesso. Solo dal thread di [executor]. */
    fun describe(): String = compositor.describe()
    /** Movimenti del telefono: servono alla miniatura quando le immagini non bastano. */
    val motion: MotionTrack get() = compositor.motion
    /** Si può arrivare oltre 15x: le immagini ampie si mettono da parte per la miniatura. */
    var keepsWide: Boolean
        get() = compositor.keepsWide
        set(value) {
            compositor.keepsWide = value
        }
    /** C'è già un'immagine ampia da mettere attorno alla miniatura. */
    val hasWide: Boolean get() = compositor.hasWide
    /** Zoom scritto sui pulsanti quando la fotocamera dichiara 1x: 5 se si apre da solo un teleobiettivo 5x. */
    var zoomUnit: Float
        get() = compositor.zoomUnit.toFloat()
        set(value) {
            compositor.zoomUnit = value.toDouble()
        }
    /** True se la fotocamera non dice con quale zoom riprende e lo si riconosce dalle immagini: vedi [guessZoom]. */
    @Volatile var guessesZoom = false
        private set
    /** Le immagini hanno lo zoom chiesto (solo con [guessesZoom]). Chiamato dal thread di disegno. */
    @Volatile var onZoomSeen: ((Float) -> Unit)? = null
    /** Il riquadro può chiedere alla fotocamera un campo più largo mentre il telefono si muove: vedi [WideGlance]. */
    var mayGlance: Boolean
        get() = compositor.mayGlance
        set(value) {
            compositor.mayGlance = value
        }
    /** L'immagine si tiene ferma sulla scena. La fotocamera deve riprendere più largo: vedi [HoldStill]. */
    var holding: Boolean
        get() = compositor.holding
        set(value) {
            compositor.holding = value
        }
    /** La mano è accesa: si tiene più forte. */
    var hand: Boolean
        get() = compositor.hand
        set(value) {
            compositor.hand = value
        }
    val shake: ShakeMeter get() = compositor.shake
    /** Che cosa stava al centro dello schermo nel fotogramma ripreso all'ora [ts]: vedi [ZoomCompositor.centreAt]. */
    fun centreAt(ts: Long): FloatArray? = compositor.centreAt(ts)
    /** Chiamato dal thread di disegno: true = serve il campo largo, false = si torna allo zoom scelto. */
    @Volatile var onGlance: ((Boolean) -> Unit)? = null
    val glances: Int get() = compositor.glances
    /** La miniatura è sullo schermo: vedi [openMiniature]. */
    var showsMiniature: Boolean
        get() = compositor.showsMiniature
        set(value) {
            compositor.showsMiniature = value
        }
    @Volatile private var isReleased = false
    @Volatile private var isLoopRunning = false
    @Volatile private var awaitedTs = 0L
    @Volatile private var askedNs = 0L

    /** Il telefono non può disegnare questo mirino, e non è solo questione di aspettare. */
    val isUnavailable: Boolean get() = glState == -1 || !canFollow || isReleased

    // Da qui in giù: solo thread GL
    @Volatile private var glState = 0 // 0 = da creare, 1 = pronto, -1 = non disponibile
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var dummySurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private val compositor = ZoomCompositor(model, alignWorker, onAligned = { finish ->
        if (!isReleased) glHandler.post {
            finish.run()
            releaseFilm()
            // Durante uno zoom disegna solo il vsync, ma il prossimo confronto può cominciare subito
            if (!isLoopRunning) tick(System.nanoTime(), force = false) else if (guessesZoom) compare()
        }
    }, onCrossing = { diary.lens(it) }).also { c ->
        c.onZoomSeen = { onZoomSeen?.invoke(exp(it).toFloat()) }
        c.onGlance = { onGlance?.invoke(it) }
        c.films = painter != null
    }
    private val drawMatrix = FloatArray(16)
    private var activeInput: Input? = null
    private val outputs = ArrayList<Output>()

    private var vsyncNs = 0L
    private var periodNs = 16_666_667L
    private var slowerCount = 0

    /**
     * La vista che mostra il mirino prende l'ultima immagine pronta qualche millesimo dopo ogni aggiornamento dello schermo.
     * Disegnando nello stesso momento si arrivava ora prima ora dopo di lei: un'immagine doppia, una saltata (nel video
     * girato sul Pixel lo zoom avanzava a passi 0,44 - 0,21 - 0,63 mentre il pulsante si muoveva regolare). Si disegna
     * quindi a metà strada tra due aggiornamenti: ogni immagine viene mostrata, sempre con lo stesso ritardo.
     */
    private val vsyncCallback: Choreographer.FrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (isReleased || !isLoopRunning || activeInput == null || outputs.isEmpty()) {
                isLoopRunning = false
                activeInput?.let { drain(it) }
                return
            }
            measurePeriod(frameTimeNanos)
            vsyncNs = frameTimeNanos
            glHandler.removeCallbacks(step)
            glHandler.postAtTime(step, (frameTimeNanos + periodNs / 2) / 1_000_000L)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val step: Runnable = Runnable {
        val input = activeInput
        if (isReleased || !isLoopRunning || input == null || outputs.isEmpty()) return@Runnable
        val began = System.nanoTime()
        // Nei video i fotogrammi si agganciano appena arrivano, per dare al filmato una cadenza esatta
        if (painter == null) marked("prende") { latch(input) }
        marked("mirino") { drawScreens(vsyncNs, force = false) }
        releaseFilm()
        marked("confronta") { compare() }
        pace?.report(System.nanoTime() - began, periodNs)
        if (model.isIdle(System.nanoTime()) && !compositor.animating) {
            isLoopRunning = false
            Choreographer.getInstance().removeFrameCallback(vsyncCallback)
        }
    }

    /** Tempo tra due aggiornamenti dello schermo: 16,7 ms a 60 Hz, 8,3 a 120. Un aggiornamento perso non deve ingannare. */
    private fun measurePeriod(frameTimeNanos: Long) {
        val d = frameTimeNanos - vsyncNs
        if (d !in 3_000_000L..35_000_000L) return
        if (d < periodNs * 3 / 2) {
            slowerCount = 0
            periodNs = if (d < periodNs * 3 / 4) d else periodNs + (d - periodNs) / 4
        } else if (++slowerCount >= 4) {
            slowerCount = 0
            periodNs = d
        }
    }

    private val overdue = Runnable { if (!isLoopRunning) tick(System.nanoTime(), force = false) }

    // Poco dopo l'apertura, un programma alla volta: così ogni pausa è più corta di un fotogramma o due
    private var warmStep = 0
    private val warmPrograms: Runnable = object : Runnable {
        override fun run() {
            val input = activeInput
            if (isWarm || isReleased || input == null || !canFollow) return
            if (isLoopRunning || !compositor.hasPicture) {
                glHandler.postDelayed(this, WARM_DELAY_MS)
                return
            }
            try {
                makeDummyCurrent()
                when (warmStep) {
                    0 -> compositor.warmThumbnail()
                    1 -> compositor.warmDrawing()
                    2 -> if (painter == null) compositor.warmMiniature(null) else painter.warm(2, compositor, input.textureId)
                    else -> painter?.warm(warmStep - 3, compositor, input.textureId)
                }
                makeDummyCurrent()
            } catch (_: Throwable) {
            }
            warmStep++
            if (warmStep < (if (painter == null) 3 else 5)) glHandler.postDelayed(this, WARM_NEXT_MS) else isWarm = true
        }
    }

    // Fuori dalla modalità Foto i fotogrammi in memoria video (circa 47 MB) non servono
    private val trimMemory = Runnable {
        if (activeInput == null && glState == 1) {
            makeDummyCurrent()
            compositor.trim()
        }
    }

    /** Avvia OpenGL in anticipo senza aspettare, così al primo bind è già pronto. */
    fun warmUp() {
        glHandler.post { ensureGl() }
    }

    /** Prepara OpenGL prima del bind. Se ritorna false il chiamante usa il mirino classico: mai schermo nero. */
    fun prepare(timeoutMs: Long): Boolean {
        if (isReleased) return false
        val latch = CountDownLatch(1)
        var ready = false
        // Davanti agli altri: su un telefono lento la coda può essere piena di fotogrammi ancora da disegnare, e si
        // rinuncerebbe per niente. Uscendo dalla Notturna del telefono, che ne accumula di più, succedeva sempre
        val posted = glHandler.postAtFrontOfQueue {
            ready = ensureGl() && canFollow
            latch.countDown()
        }
        if (!posted) return false
        return try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS) && ready
        } catch (_: InterruptedException) {
            false
        }
    }

    /** Nuova sessione della fotocamera. */
    fun restart() {
        model.reset()
        guessesZoom = false
        glHandler.post { if (glState == 1) compositor.restart() }
    }

    /**
     * La fotocamera non dice con quale zoom riprende: da qui in poi lo si riconosce dalle immagini. [present] = quello che
     * hanno adesso. Ogni zoom chiesto va annunciato con [onCameraAsked], uno alla volta: vedi [ZoomSteps].
     */
    fun guessZoom(present: Float) {
        if (present <= 0f || guessesZoom) return
        guessesZoom = true
        glHandler.post {
            model.forgetFrames()
            compositor.guess(ln(present.toDouble()))
        }
    }

    fun onCameraAsked(zoom: Float) {
        if (!guessesZoom || zoom <= 0f) return
        val now = System.nanoTime()
        glHandler.post { compositor.ask(ln(zoom.toDouble()), now) }
    }

    /** Zoom (ln) a cui il telefono passa alla lente successiva: principale, teleobiettivo. */
    fun setLensStarts(starts: DoubleArray) {
        model.lensStarts = starts
    }

    fun setDesiredZoom(zoom: Float, timeNs: Long) {
        if (!isLoopRunning) askedNs = System.nanoTime()
        model.onDesiredZoom(zoom, timeNs)
        wake()
    }

    fun startRamp(zoom: Float, seconds: Double, nowNs: Long) {
        askedNs = nowNs
        val still = model.isIdle(nowNs) || !isLoopRunning
        val shift = compositor.startTrip(ln(model.shownZoom(zoom).toDouble()), ln(zoom.toDouble()), still)
        model.startRamp(zoom, seconds, nowNs, shift)
        wake()
    }

    /** Come si è comportato il bianco automatico, e che cosa si è corretto: per la diagnostica. */
    val whiteNote: String get() = compositor.white.describe()

    /** Dati di un fotogramma (thread della fotocamera): se il mirino li stava aspettando, disegna subito. [white]: vedi [SteadyWhite]. */
    fun onFrameResult(sensorTs: Long, zoom: Float, lens: String?, white: DoubleArray? = null) {
        if (guessesZoom) return
        model.onFrameResult(sensorTs, zoom, lens, System.nanoTime(), white)
        if (!isLoopRunning && awaitedTs != 0L && !isReleased) {
            glHandler.post { if (!isLoopRunning) tick(System.nanoTime(), force = false) }
        }
    }

    /** Zoom inquadrato dal riquadro della miniatura, come sui pulsanti: di solito 5x. */
    val miniatureZoom: Float get() = compositor.miniatureZoom.toFloat()

    /** Superficie su cui la fotocamera scrive i fotogrammi. Solo dal thread di [executor]. */
    fun openInput(width: Int, height: Int): Input? {
        if (isReleased || !ensureGl()) return null
        return try {
            makeDummyCurrent()
            glHandler.removeCallbacks(trimMemory)
            activeInput?.let { drain(it) }
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            if (painter == null) compositor.setUp(w, h)
            compositor.restart()
            model.onNewSession()
            awaitedTs = 0L
            val textureId = createExternalTexture()
            val texture = SurfaceTexture(textureId)
            texture.setDefaultBufferSize(w, h)
            val input = Input(textureId, texture, Surface(texture), w, h)
            texture.setOnFrameAvailableListener({ onCameraFrame(input) }, glHandler)
            activeInput = input
            if (!isWarm) {
                glHandler.removeCallbacks(warmPrograms)
                glHandler.postDelayed(warmPrograms, WARM_DELAY_MS)
            }
            input
        } catch (_: Throwable) {
            null
        }
    }

    fun closeInput(input: Input) {
        if (input.released) return
        input.released = true
        if (activeInput === input) {
            activeInput = null
            glHandler.postDelayed(trimMemory, 4_000L)
        }
        try {
            input.texture.setOnFrameAvailableListener(null)
            input.surface.release()
            input.texture.release()
            if (glState == 1) {
                makeDummyCurrent()
                GLES20.glDeleteTextures(1, intArrayOf(input.textureId), 0)
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Superficie su cui disegnare. [recording] = è il filmato da salvare. [transform] riceve la matrice del fotogramma e
     * scrive quella che porta dallo schermo al fotogramma, con rotazione, taglio e specchio.
     */
    fun openOutput(
        surface: Surface, width: Int, height: Int, recording: Boolean = false, transform: (FloatArray, FloatArray) -> Unit
    ): Output? {
        if (isReleased || !ensureGl() || !surface.isValid) return null
        val config = eglConfig ?: return null
        // Nei video la fotocamera riprende in 4K, ma lo schermo ne mostra un quarto: disegnare tutti quei punti costava 30 ms per immagine
        val fit = if (recording) null else try { shrink?.invoke(width, height) } catch (_: Throwable) { null }
        val eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) return null
        val w = (fit?.width ?: width).coerceAtLeast(1)
        val h = (fit?.height ?: height).coerceAtLeast(1)
        if (!recording) drawnSize = "${w}x$h"
        val output = Output(surface, eglSurface, w, h, recording, false, transform)
        outputs.add(output)
        if (painter == null && !isLoopRunning) tick(System.nanoTime(), force = true)
        return output
    }

    /**
     * Superficie della miniatura che oltre 15x mostra dove si punta. Si disegna insieme al mirino, con le immagini che ci
     * sono già: la fotocamera non se ne accorge. Solo dal thread di [executor].
     */
    fun openMiniature(surface: Surface): Output? {
        if (isReleased || !ensureGl() || !canFollow || !surface.isValid) return null
        val config = eglConfig ?: return null
        val eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) return null
        val output = Output(surface, eglSurface, 1, 1, recording = false, miniature = true) { _, _ -> }
        outputs.add(output)
        drawMiniature()
        return output
    }

    fun closeOutput(output: Output) {
        // Gli ultimi fotogrammi del filmato, se stavano ancora aspettando
        if (output.recording && painter != null && glState == 1) {
            try {
                while (compositor.filmWaiting != 0L) writeWaiting(painter)
            } catch (_: Throwable) {
            }
            makeDummyCurrent()
            compositor.closeFilm()
        }
        if (!outputs.remove(output)) return
        if (outputs.isEmpty()) activeInput?.let { drain(it) }
        try {
            if (glState == 1) {
                makeDummyCurrent()
                EGL14.eglDestroySurface(eglDisplay, output.eglSurface)
            }
        } catch (_: Throwable) {
        }
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        glHandler.post {
            try {
                Choreographer.getInstance().removeFrameCallback(vsyncCallback)
                isLoopRunning = false
                for (output in outputs.toList()) closeOutput(output)
                activeInput?.let { closeInput(it) }
                glHandler.removeCallbacksAndMessages(null)
                if (glState == 1) {
                    makeDummyCurrent()
                    compositor.release()
                    painter?.release()
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(eglDisplay, dummySurface)
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                }
                glState = -1
            } catch (_: Throwable) {
            } finally {
                pace?.close()
                alignWorker.shutdownNow()
                glThread.quitSafely()
            }
        }
    }

    private fun wake() {
        if (isLoopRunning || isReleased) return
        glHandler.post {
            if (!isReleased && glState == 1 && canFollow && activeInput != null && outputs.isNotEmpty()) startLoop()
        }
    }

    private fun startLoop() {
        if (isLoopRunning || !canFollow) return
        isLoopRunning = true
        Choreographer.getInstance().removeFrameCallback(vsyncCallback)
        Choreographer.getInstance().postFrameCallback(vsyncCallback)
    }

    private fun onCameraFrame(input: Input) {
        if (isReleased || input.released) return
        input.pending++
        if (input !== activeInput) {
            // Sessione vecchia in chiusura: consuma comunque il buffer per non bloccare la fotocamera
            drain(input)
            return
        }
        if (painter != null) {
            onVideoFrame(input, painter)
            return
        }
        // Durante lo zoom disegna solo il vsync: cadenza regolare e mai due buffer nello stesso refresh
        if (isLoopRunning) return
        latch(input)
        tick(System.nanoTime(), force = false)
    }

    /** Dopo il disegno c'è tempo: si guarda dove va messo il fotogramma appena arrivato, per il prossimo. */
    private fun compare() {
        if (!compositor.comparing) return
        try {
            makeDummyCurrent()
            compositor.compare(System.nanoTime())
        } catch (e: Throwable) {
            recover(e)
        }
        if (compositor.awaitsPixels) {
            glHandler.removeCallbacks(collectPixels)
            glHandler.postDelayed(collectPixels, COLLECT_MS)
        }
    }

    /** Ripassa a ritirare le immagini chieste alla scheda grafica, senza mai fermarsi ad aspettarle. */
    private val collectPixels = object : Runnable {
        override fun run() {
            if (isReleased || glState != 1 || !compositor.awaitsPixels) return
            try {
                makeDummyCurrent()
                if (!compositor.collect()) glHandler.postDelayed(this, COLLECT_MS)
            } catch (e: Throwable) {
                recover(e)
            }
        }
    }

    /** Porta nella memoria video tutti i fotogrammi arrivati, ognuno con il suo orario. */
    private fun latch(input: Input) {
        if (input.released || input.pending <= 0) return
        val count = input.pending
        input.pending = 0
        try {
            makeDummyCurrent()
            // Se la scheda grafica è rimasta indietro i più vecchi non servono, ma vanno tolti dalla coda lo stesso
            repeat(count - 4) { input.texture.updateTexImage() }
            repeat(count.coerceAtMost(4)) { latchOne(input) }
        } catch (_: Throwable) {
        }
    }

    private fun latchOne(input: Input) {
        input.texture.updateTexImage()
        input.texture.getTransformMatrix(input.matrix)
        input.ts = input.texture.timestamp
        if (!canFollow) return
        val now = System.nanoTime()
        log?.arrived(now)
        model.onFrameLatched(input.ts, now)
        if (painter != null && !readyForVideo(input)) return
        compositor.store(input.textureId, input.matrix, input.ts, now)
        awaitedTs = if (model.isResolved(input.ts)) 0L else input.ts
    }

    /**
     * Nei video la memoria per seguire lo zoom si prende solo se serve davvero (Android 10 e zoom sincronizzato spento non
     * ne hanno bisogno). La registrazione viene prima di tutto: se la memoria non basta si va avanti senza.
     */
    private fun readyForVideo(input: Input): Boolean {
        if (!model.isFed()) return false
        if (compositor.isSetFor(input.width, input.height)) return true
        try {
            compositor.setUp(input.width, input.height)
            compositor.rehearse()
        } catch (_: Throwable) {
            canFollow = false
            compositor.trim()
        }
        makeDummyCurrent()
        return canFollow
    }

    /**
     * Toglie dalla coda i fotogrammi che nessuno mostrerà. Nessuno va lasciato lì: nella Notturna chi li scrive è un pezzo
     * di Android che, a coda piena, aspetta per sempre, e la fotocamera non si chiuderebbe più.
     */
    private fun drain(input: Input) {
        if (input.released || input.pending <= 0) return
        val count = input.pending
        input.pending = 0
        try {
            makeDummyCurrent()
            repeat(count) { input.texture.updateTexImage() }
        } catch (_: Throwable) {
        }
    }

    /** Un disegno fuori dal ritmo dello schermo: a zoom fermo i fotogrammi si mostrano appena arrivano. */
    private fun tick(nowNs: Long, force: Boolean) {
        if (isReleased || activeInput == null || outputs.isEmpty()) return
        glHandler.removeCallbacks(overdue)
        if (painter == null) {
            drawScreens(nowNs, force)
            compare()
        }
        if (awaitedTs != 0L && model.isResolved(awaitedTs)) awaitedTs = 0L
        when {
            compositor.animating || !model.isIdle(nowNs) -> startLoop()
            awaitedTs != 0L && painter == null -> glHandler.postDelayed(overdue, 60L)
        }
    }

    /**
     * Video: ogni fotogramma va subito nel filmato, prima di tutto il resto. A zoom fermo filmato e mirino usano l'immagine della
     * fotocamera così com'è; durante uno zoom passano dal compositore, e il filmato può finire il movimento un po' dopo il mirino.
     */
    private fun onVideoFrame(input: Input, painter: ZoomPainter) {
        val count = input.pending
        input.pending = 0
        val began = System.nanoTime()
        repeat(count) {
            try {
                makeDummyCurrent()
                latchOne(input)
                // Durante uno zoom il tempo è quello dello schermo: un fotogramma che arriva a metà tra due aggiornamenti
                // non deve far avanzare la corsa, o sul mirino i passi diventerebbero disuguali
                val now = System.nanoTime()
                val clock = if (isLoopRunning && now - vsyncNs in 0L..60_000_000L) vsyncNs else now
                val moving = canFollow && compositor.isSetFor(input.width, input.height) && run {
                    compositor.prepare(clock)
                    note(clock)
                    // Con la Macro l'immagine è ingrandita anche a zoom fermo, e il filmato con lei
                    compositor.known && (compositor.animating || !model.isIdle(now) || compositor.upscale > 1.003)
                }
                filmFrame(input, painter, moving || compositor.filming)
                if (moving) {
                    startLoop()
                    compare()
                } else {
                    for (output in outputs) {
                        if (output.recording || output.miniature) continue
                        paint(output, input.matrix, input.ts) { matrix ->
                            painter.paintCamera(input.textureId, input.width, input.height, matrix, compositor.restGain, false)
                        }
                    }
                    log?.shown(input.ts, System.nanoTime(), exp(compositor.shownLog), compositor.pace, compositor.inRush, wide = false)
                    if (canFollow && compositor.hasPicture) drawMiniature()
                    // A zoom fermo resta da seguire ciò che si muove attorno alla miniatura, se c'è
                    compare()
                }
                makeDummyCurrent()
            } catch (e: Throwable) {
                recover(e)
            }
        }
        if (count > 0) pace?.report((System.nanoTime() - began) / count, model.frameNs())
    }

    /**
     * Il fotogramma appena arrivato va nel filmato: subito, o in coda. Durante uno zoom prima di scriverlo bisogna sapere dove
     * metterlo, e il confronto dura un po': intanto ne arrivano altri, ma nel filmato entrano in ordine, ognuno con la sua ora.
     */
    private fun filmFrame(input: Input, painter: ZoomPainter, changing: Boolean) {
        if (outputs.none { it.recording }) return
        if (!changing) {
            while (compositor.filmWaiting != 0L) writeWaiting(painter)
            compositor.filmStill()
            film(input.matrix, input.ts) { painter.paintCamera(input.textureId, input.width, input.height, it, compositor.restGain, true) }
            return
        }
        if (compositor.filmIsFull) writeWaiting(painter)
        val first = compositor.filmWaiting == 0L && !compositor.isWaiting(input.ts)
        if (!first) makeDummyCurrent()
        if (first || !compositor.holdForFilm(input.textureId, input.matrix, input.ts)) {
            while (compositor.filmWaiting != 0L) writeWaiting(painter)
            val whole = compositor.prepareRecording(input.ts)
            film(input.matrix, input.ts) { painter.paintRecording(compositor, it, if (whole) input.textureId else 0) }
        }
        releaseFilm()
    }

    private inline fun film(source: FloatArray, ts: Long, content: (FloatArray) -> Unit) {
        for (output in outputs) if (output.recording) paint(output, source, ts) { content(it) }
    }

    /** Scrive nel filmato il fotogramma che aspetta da più tempo. */
    private fun writeWaiting(painter: ZoomPainter) {
        val ts = compositor.filmWaiting
        val source = compositor.filmMatrix ?: return
        makeDummyCurrent()
        val whole = compositor.prepareRecording(ts)
        film(source, ts) { painter.paintRecording(compositor, it, if (whole) -1 else 0) }
        compositor.filmDone()
    }

    /** Di quelli che il filmato aspettava si sa dove vanno: si scrivono. */
    private fun releaseFilm() {
        val painter = painter ?: return
        if (compositor.filmWaiting == 0L || compositor.isWaiting(compositor.filmWaiting)) return
        try {
            makeDummyCurrent()
            while (compositor.filmWaiting != 0L && !compositor.isWaiting(compositor.filmWaiting)) writeWaiting(painter)
            makeDummyCurrent()
        } catch (e: Throwable) {
            recover(e)
        }
    }

    /** Un errore imprevisto non deve fermare il mirino: si riparte dal prossimo fotogramma, senza passaggi in corso. */
    private fun recover(error: Throwable) {
        diary.trouble("${error.javaClass.simpleName} ${error.message.orEmpty()}")
        try {
            makeDummyCurrent()
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            compositor.restart()
        } catch (_: Throwable) {
        }
    }

    private fun drawScreens(nowNs: Long, force: Boolean) {
        try {
            makeDummyCurrent()
            val changed = marked("decide") { compositor.prepare(nowNs) }
            if (!changed && !force) return
            Trace.setCounter("zoom", (exp(compositor.shownLog) * 1000).toLong())
            note(nowNs)
            val source = compositor.frameMatrix() ?: return
            for (output in outputs) {
                if (output.recording || output.miniature) continue
                paint(output, source, 0L) { matrix ->
                    if (painter == null) compositor.draw(matrix) else painter.paintViewfinder(compositor, matrix)
                }
            }
            compositor.drawn()
            log?.shown(compositor.shownTs, System.nanoTime(), exp(compositor.shownLog), compositor.pace, compositor.inRush, compositor.glancing)
            drawMiniature()
            makeDummyCurrent()
        } catch (e: Throwable) {
            recover(e)
        }
    }

    private val miniatureMatrix = FloatArray(16)
    private val fitMatrix = FloatArray(16)
    private val sizeQuery = IntArray(1)

    /** La miniatura è orientata come lo schermo; se le proporzioni sono diverse ne mostra la parte centrale. */
    private fun drawMiniature() {
        val output = outputs.firstOrNull { it.miniature } ?: return
        val screen = outputs.firstOrNull { !it.miniature && !it.recording } ?: return
        val source = compositor.frameMatrix() ?: return
        if (!output.surface.isValid) return
        if (!EGL14.eglMakeCurrent(eglDisplay, output.eglSurface, output.eglSurface, eglContext)) return
        if (!output.configured) {
            EGL14.eglSwapInterval(eglDisplay, 0)
            output.configured = true
        }
        // Il riquadro si può allargare con un tocco: la misura vera la sa la superficie
        EGL14.eglQuerySurface(eglDisplay, output.eglSurface, EGL14.EGL_WIDTH, sizeQuery, 0)
        val w = sizeQuery[0].coerceAtLeast(1)
        EGL14.eglQuerySurface(eglDisplay, output.eglSurface, EGL14.EGL_HEIGHT, sizeQuery, 0)
        val h = sizeQuery[0].coerceAtLeast(1)
        screen.transform(drawMatrix, source)
        val mine = w.toFloat() / h
        val whole = screen.width.toFloat() / screen.height
        val sx = if (mine < whole) mine / whole else 1f
        val sy = if (mine < whole) 1f else whole / mine
        Matrix.setIdentityM(fitMatrix, 0)
        Matrix.translateM(fitMatrix, 0, 0.5f - 0.5f * sx, 0.5f - 0.5f * sy, 0f)
        Matrix.scaleM(fitMatrix, 0, sx, sy, 1f)
        Matrix.multiplyMM(miniatureMatrix, 0, drawMatrix, 0, fitMatrix, 0)
        GLES20.glViewport(0, 0, w, h)
        marked("riquadro") {
            if (painter == null) compositor.drawMiniature(miniatureMatrix, w, h) else painter.paintMiniature(compositor, miniatureMatrix, w, h)
            EGL14.eglSwapBuffers(eglDisplay, output.eglSurface)
        }
    }

    private inline fun paint(output: Output, source: FloatArray, ts: Long, content: (FloatArray) -> Unit) {
        if (!output.surface.isValid) return
        output.transform(drawMatrix, source)
        if (!EGL14.eglMakeCurrent(eglDisplay, output.eglSurface, output.eglSurface, eglContext)) return
        if (!output.configured) {
            // Il thread GL non deve mai restare in attesa del thread UI: vale per lo schermo, non per il filmato
            if (!output.recording) EGL14.eglSwapInterval(eglDisplay, 0)
            output.configured = true
        }
        GLES20.glViewport(0, 0, output.width, output.height)
        marked("disegna") { content(drawMatrix) }
        // Solo il filmato ha bisogno dell'ora dello scatto; una volta data resterebbe anche per i disegni successivi
        if (output.recording) EGLExt.eglPresentationTimeANDROID(eglDisplay, output.eglSurface, ts)
        if (marked("consegna") { EGL14.eglSwapBuffers(eglDisplay, output.eglSurface) }) framesRendered++
    }

    /** Un segno nella traccia del telefono, per vedere dove va il tempo. Senza nessuno che la registra non costa niente. */
    private inline fun <T> marked(name: String, work: () -> T): T {
        Trace.beginSection(name)
        try {
            return work()
        } finally {
            Trace.endSection()
        }
    }

    private fun note(nowNs: Long) {
        if (compositor.known) diary.frame(nowNs, compositor.shownLog, askedNs, compositor.upscale, compositor.inRush, compositor.onBack)
    }

    private fun ensureGl(): Boolean {
        if (glState != 0) return glState == 1
        glState = try {
            initGl()
            1
        } catch (_: Throwable) {
            -1
        }
        return glState == 1
    }

    private fun initGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize" }
        // La versione 3 sa consegnare le immagini da confrontare senza farsi aspettare; dove non c'è basta la 2
        for (kind in intArrayOf(3, 2)) {
            val base = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, if (kind == 3) EGLExt.EGL_OPENGL_ES3_BIT_KHR else EGL14.EGL_OPENGL_ES2_BIT
            ) + (if (painter != null) intArrayOf(EGL_RECORDABLE_ANDROID, 1) else IntArray(0))
            val config = chooseConfig(
                base + intArrayOf(
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE
                )
            ) ?: chooseConfig(base + intArrayOf(EGL14.EGL_NONE)) ?: continue
            val context = EGL14.eglCreateContext(
                eglDisplay, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, kind, EGL14.EGL_NONE), 0
            )
            if (context == null || context == EGL14.EGL_NO_CONTEXT) continue
            eglConfig = config
            eglContext = context
            break
        }
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        dummySurface = EGL14.eglCreatePbufferSurface(
            eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        check(dummySurface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface" }
        makeDummyCurrent()
        graphics = "${GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()}, ${GLES20.glGetString(GLES20.GL_VERSION).orEmpty()}"
        compositor.readsLater = GLES20.glGetString(GLES20.GL_VERSION).orEmpty().startsWith("OpenGL ES 3")
        if (painter != null) {
            painter.setUp()
            return
        }
        // La misura del mirino normale: se cambia, la memoria si ricrea quando arriva la superficie vera
        compositor.setUp(1440, 1080)
        compositor.rehearse()
    }

    private fun chooseConfig(attribs: IntArray): EGLConfig? {
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val ok = EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, count, 0)
        return if (ok && count[0] > 0) configs[0] else null
    }

    private fun createExternalTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, ids[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(target, 0)
        return ids[0]
    }

    private fun makeDummyCurrent() {
        EGL14.eglMakeCurrent(eglDisplay, dummySurface, dummySurface, eglContext)
    }
}
