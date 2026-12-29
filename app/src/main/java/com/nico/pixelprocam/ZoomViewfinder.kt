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
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Chi disegna il mirino e sa calcolare da sé la curva dello zoom: la modalità Foto e i video con effetto GPU. */
interface ZoomFollower {
    val viewfinder: ZoomViewfinder
}

/** Come colorare l'immagine. Il mirino Foto la lascia com'è; il video applica la sua resa. Solo thread OpenGL. */
interface ZoomPainter {
    fun setUp()

    /** Fa girare una volta a vuoto un programma dello zoom, [step] 0 o 1: il primo uso è lento. */
    fun warm(step: Int, compositor: ZoomCompositor, camera: Int)

    /** Il fotogramma della fotocamera, intero e senza passaggi in corso. */
    fun paintCamera(camera: Int, width: Int, height: Int, matrix: FloatArray)

    /** Ciò che si vede nel mirino durante uno zoom. */
    fun paintViewfinder(compositor: ZoomCompositor, matrix: FloatArray)

    /** L'immagine per il filmato durante uno zoom. [camera] > 0 = dalla fotocamera, a piena risoluzione. */
    fun paintRecording(compositor: ZoomCompositor, matrix: FloatArray, camera: Int)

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
        internal val transform: (FloatArray, FloatArray) -> Unit
    ) {
        internal var configured = false
    }

    val model = ZoomSyncModel()
    val diary = ZoomDiary()

    // -4 = Process.THREAD_PRIORITY_DISPLAY
    private val glThread = HandlerThread(name, -4).apply { start() }
    private val glHandler = Handler(glThread.looper)
    // Nei video l'allineamento si fa sul posto: il filmato non può aspettare il fotogramma dopo
    private val alignWorker = if (painter == null) Executors.newSingleThreadExecutor { job -> Thread(job, "GcamPro-Lenti") } else null
    val executor: Executor = Executor { cmd -> glHandler.post(cmd) }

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
    @Volatile private var isReleased = false
    @Volatile private var isLoopRunning = false
    @Volatile private var awaitedTs = 0L
    @Volatile private var askedNs = 0L

    // Da qui in giù: solo thread GL
    private var glState = 0 // 0 = da creare, 1 = pronto, -1 = non disponibile
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var dummySurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private val compositor = ZoomCompositor(model, alignWorker, onAligned = { finish ->
        if (!isReleased) glHandler.post {
            finish.run()
            if (!isLoopRunning) tick(System.nanoTime(), force = false)
        }
    }, onCrossing = { diary.lens(it) })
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
        // Nei video i fotogrammi si agganciano appena arrivano, per dare al filmato una cadenza esatta
        if (painter == null) latch(input)
        drawScreens(vsyncNs, force = false)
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
                    else -> painter?.warm(warmStep - 2, compositor, input.textureId)
                }
                makeDummyCurrent()
            } catch (_: Throwable) {
            }
            warmStep++
            if (warmStep < (if (painter == null) 2 else 4)) glHandler.postDelayed(this, WARM_NEXT_MS) else isWarm = true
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
        val posted = glHandler.post {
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
        glHandler.post { if (glState == 1) compositor.restart() }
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
        model.startRamp(zoom, seconds, nowNs)
        wake()
    }

    /** Dati di un fotogramma (thread della fotocamera): se il mirino li stava aspettando, disegna subito. */
    fun onFrameResult(sensorTs: Long, zoom: Float, lens: String?) {
        model.onFrameResult(sensorTs, zoom, lens, System.nanoTime())
        if (!isLoopRunning && awaitedTs != 0L && !isReleased) {
            glHandler.post { if (!isLoopRunning) tick(System.nanoTime(), force = false) }
        }
    }

    /** Superficie su cui la fotocamera scrive i fotogrammi. Solo dal thread di [executor]. */
    fun openInput(width: Int, height: Int): Input? {
        if (isReleased || !ensureGl()) return null
        return try {
            makeDummyCurrent()
            glHandler.removeCallbacks(trimMemory)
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
        val eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) return null
        val output = Output(surface, eglSurface, width.coerceAtLeast(1), height.coerceAtLeast(1), recording, transform)
        outputs.add(output)
        if (painter == null && !isLoopRunning) tick(System.nanoTime(), force = true)
        return output
    }

    fun closeOutput(output: Output) {
        if (!outputs.remove(output)) return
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
                alignWorker?.shutdownNow()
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

    /** Porta nella memoria video tutti i fotogrammi arrivati, ognuno con il suo orario. */
    private fun latch(input: Input) {
        if (input.released || input.pending <= 0) return
        val count = input.pending.coerceAtMost(4)
        input.pending = 0
        try {
            makeDummyCurrent()
            repeat(count) { latchOne(input) }
        } catch (_: Throwable) {
        }
    }

    private fun latchOne(input: Input) {
        input.texture.updateTexImage()
        input.texture.getTransformMatrix(input.matrix)
        input.ts = input.texture.timestamp
        if (!canFollow) return
        val now = System.nanoTime()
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
        } catch (_: Throwable) {
            canFollow = false
            compositor.trim()
        }
        makeDummyCurrent()
        return canFollow
    }

    private fun drain(input: Input) {
        val count = input.pending.coerceAtMost(4)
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
        if (painter == null) drawScreens(nowNs, force)
        if (awaitedTs != 0L && model.isResolved(awaitedTs)) awaitedTs = 0L
        when {
            compositor.animating || !model.isIdle(nowNs) -> startLoop()
            awaitedTs != 0L && painter == null -> glHandler.postDelayed(overdue, 60L)
        }
    }

    /**
     * Video: ogni fotogramma va subito nel filmato, prima di tutto il resto. A zoom fermo filmato e mirino usano
     * l'immagine della fotocamera così com'è; durante uno zoom passano dal compositore.
     */
    private fun onVideoFrame(input: Input, painter: ZoomPainter) {
        val count = input.pending.coerceAtMost(4)
        input.pending = 0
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
                    compositor.known && (compositor.animating || !model.isIdle(now))
                }
                val direct = !moving || compositor.prepareRecording(input.ts)
                for (output in outputs) {
                    if (!output.recording) continue
                    paint(output, input.matrix, input.ts) { matrix ->
                        if (moving) painter.paintRecording(compositor, matrix, if (direct) input.textureId else 0)
                        else painter.paintCamera(input.textureId, input.width, input.height, matrix)
                    }
                }
                if (moving) {
                    startLoop()
                } else {
                    for (output in outputs) {
                        if (output.recording) continue
                        paint(output, input.matrix, input.ts) { matrix ->
                            painter.paintCamera(input.textureId, input.width, input.height, matrix)
                        }
                    }
                }
                makeDummyCurrent()
            } catch (e: Throwable) {
                recover(e)
            }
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
            val changed = compositor.prepare(nowNs)
            if (!changed && !force) return
            note(nowNs)
            val source = compositor.frameMatrix() ?: return
            for (output in outputs) {
                if (output.recording) continue
                paint(output, source, 0L) { matrix ->
                    if (painter == null) compositor.draw(matrix) else painter.paintViewfinder(compositor, matrix)
                }
            }
            makeDummyCurrent()
        } catch (e: Throwable) {
            recover(e)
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
        content(drawMatrix)
        // Solo il filmato ha bisogno dell'ora dello scatto; una volta data resterebbe anche per i disegni successivi
        if (output.recording) EGLExt.eglPresentationTimeANDROID(eglDisplay, output.eglSurface, ts)
        if (EGL14.eglSwapBuffers(eglDisplay, output.eglSurface)) framesRendered++
    }

    private fun note(nowNs: Long) {
        if (compositor.known) diary.frame(nowNs, compositor.shownLog, askedNs, compositor.upscale)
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
        val base = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT
        ) + (if (painter != null) intArrayOf(EGL_RECORDABLE_ANDROID, 1) else IntArray(0))
        eglConfig = chooseConfig(
            base + intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE
            )
        ) ?: chooseConfig(base + intArrayOf(EGL14.EGL_NONE))
        check(eglConfig != null) { "eglChooseConfig" }
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        dummySurface = EGL14.eglCreatePbufferSurface(
            eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        check(dummySurface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface" }
        makeDummyCurrent()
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
