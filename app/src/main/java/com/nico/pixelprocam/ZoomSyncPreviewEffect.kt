package com.nico.pixelprocam

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.core.util.Consumer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Effetto CameraX SOLO sul mirino Foto: ridisegna l'ultimo fotogramma alla frequenza del display applicando la scala
 * calcolata da [ZoomSyncModel]. Non tocca ImageCapture: la foto salvata resta quella della fotocamera.
 */
class ZoomSyncPreviewEffect(processor: ZoomSyncPreviewProcessor) : CameraEffect(
    PREVIEW,
    processor.executor,
    processor,
    Consumer { }
)

class ZoomSyncPreviewProcessor : SurfaceProcessor {

    private companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform float uInvScale;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vec2 centered = (aTexCoord - vec2(0.5)) * uInvScale + vec2(0.5);
                vTexCoord = (uTexMatrix * vec4(centered, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uCameraTex;
            void main() {
                gl_FragColor = vec4(texture2D(uCameraTex, vTexCoord).rgb, 1.0);
            }
        """

        private val QUAD_POS = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        private val QUAD_TEX = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    }

    private class InputSlot(
        val textureId: Int,
        val surfaceTexture: SurfaceTexture,
        val surface: Surface
    ) {
        var pendingFrames: Int = 0
        var hasFrame: Boolean = false
        var timestampNs: Long = 0L
        var isReleased: Boolean = false
    }

    private class OutputTarget(
        val surface: Surface,
        val eglSurface: EGLSurface,
        val width: Int,
        val height: Int
    ) {
        var swapConfigured: Boolean = false
    }

    val model = ZoomSyncModel()

    // -4 = Process.THREAD_PRIORITY_DISPLAY
    private val glThread = HandlerThread("GcamPro-ZoomSync", -4).apply { start() }
    private val glHandler = Handler(glThread.looper)
    val executor: Executor = Executor { cmd -> glHandler.post(cmd) }

    /** Fotogrammi realmente disegnati: se dopo il bind resta fermo, MainActivity torna al mirino classico. */
    @Volatile var framesRendered: Long = 0L
        private set
    @Volatile private var isReleased: Boolean = false
    @Volatile private var isLoopRunning: Boolean = false

    // Da qui in giù: solo thread GL
    private var glState: Int = 0 // 0 = da creare, 1 = pronto, -1 = non disponibile
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var dummySurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var programId: Int = 0
    private var locPosition: Int = -1
    private var locTexCoord: Int = -1
    private var locTexMatrix: Int = -1
    private var locInvScale: Int = -1
    private var locCameraTex: Int = -1
    private val posBuffer: FloatBuffer = floatBufferOf(QUAD_POS)
    private val texBuffer: FloatBuffer = floatBufferOf(QUAD_TEX)
    private val inputTransform = FloatArray(16)
    private val outputTransform = FloatArray(16)
    private var activeInput: InputSlot? = null
    private val outputs = LinkedHashMap<SurfaceOutput, OutputTarget>()
    private var lastDrawnScale: Float = 1.0f

    private val vsyncCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val slot = activeInput
            if (isReleased || slot == null || outputs.isEmpty()) {
                isLoopRunning = false
                return
            }
            val fresh = latchLatestFrame(slot)
            render(slot, frameTimeNanos, force = fresh)
            if (model.isIdle(System.nanoTime())) {
                isLoopRunning = false
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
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
            ready = ensureGl()
            latch.countDown()
        }
        if (!posted) return false
        return try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS) && ready
        } catch (_: InterruptedException) {
            false
        }
    }

    fun setDesiredZoom(zoom: Float, timeNs: Long) {
        model.onDesiredZoom(zoom, timeNs)
        if (!isLoopRunning && !isReleased) {
            glHandler.post {
                if (!isLoopRunning && !isReleased && glState == 1 && activeInput != null && outputs.isNotEmpty()) {
                    isLoopRunning = true
                    Choreographer.getInstance().postFrameCallback(vsyncCallback)
                }
            }
        }
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (isReleased || !ensureGl()) {
            request.willNotProvideSurface()
            return
        }
        try {
            makeDummyCurrent()
            val size = request.resolution
            val textureId = createExternalTexture()
            val st = SurfaceTexture(textureId)
            st.setDefaultBufferSize(size.width.coerceAtLeast(1), size.height.coerceAtLeast(1))
            val slot = InputSlot(textureId, st, Surface(st))
            st.setOnFrameAvailableListener({ onCameraFrame(slot) }, glHandler)
            activeInput = slot
            request.provideSurface(slot.surface, executor) { releaseInput(slot) }
        } catch (_: Throwable) {
            request.willNotProvideSurface()
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        val config = eglConfig
        if (isReleased || !ensureGl() || config == null) {
            surfaceOutput.close()
            return
        }
        try {
            val surface = surfaceOutput.getSurface(executor) { removeOutput(surfaceOutput) }
            val eglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0
            )
            if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
                surfaceOutput.close()
                return
            }
            val size = surfaceOutput.size
            outputs[surfaceOutput] = OutputTarget(
                surface = surface,
                eglSurface = eglSurface,
                width = size.width.coerceAtLeast(1),
                height = size.height.coerceAtLeast(1)
            )
            activeInput?.let { if (it.hasFrame) render(it, System.nanoTime(), force = true) }
        } catch (_: Throwable) {
            surfaceOutput.close()
        }
    }

    private fun onCameraFrame(slot: InputSlot) {
        if (isReleased || slot.isReleased) return
        slot.pendingFrames++
        if (slot !== activeInput) {
            // Sessione vecchia in chiusura: consuma comunque il buffer per non bloccare la fotocamera
            latchLatestFrame(slot)
            return
        }
        // Durante lo zoom disegna solo il vsync: cadenza regolare e mai due buffer nello stesso refresh
        if (isLoopRunning) return
        if (latchLatestFrame(slot)) render(slot, System.nanoTime(), force = true)
    }

    private fun latchLatestFrame(slot: InputSlot): Boolean {
        if (slot.isReleased || slot.pendingFrames <= 0) return false
        return try {
            makeDummyCurrent()
            repeat(slot.pendingFrames.coerceAtMost(4)) { slot.surfaceTexture.updateTexImage() }
            slot.pendingFrames = 0
            slot.timestampNs = slot.surfaceTexture.timestamp
            slot.hasFrame = true
            model.onFrameLatched(slot.timestampNs, System.nanoTime())
            true
        } catch (_: Throwable) {
            slot.pendingFrames = 0
            false
        }
    }

    private fun render(slot: InputSlot, vsyncNs: Long, force: Boolean) {
        if (!slot.hasFrame || slot.isReleased || outputs.isEmpty()) return
        val scale = model.resolveScale(slot.timestampNs, vsyncNs)
        if (!force && abs(scale - lastDrawnScale) < 0.0004f) return
        lastDrawnScale = scale
        try {
            slot.surfaceTexture.getTransformMatrix(inputTransform)
            for ((surfaceOutput, target) in outputs) {
                if (!target.surface.isValid) continue
                surfaceOutput.updateTransformMatrix(outputTransform, inputTransform)
                if (!EGL14.eglMakeCurrent(eglDisplay, target.eglSurface, target.eglSurface, eglContext)) continue
                if (!target.swapConfigured) {
                    // Il thread GL non deve mai restare in attesa del thread UI
                    EGL14.eglSwapInterval(eglDisplay, 0)
                    target.swapConfigured = true
                }
                GLES20.glViewport(0, 0, target.width, target.height)
                GLES20.glUseProgram(programId)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, slot.textureId)
                GLES20.glUniform1i(locCameraTex, 0)
                GLES20.glUniform1f(locInvScale, 1.0f / scale.coerceAtLeast(1.0f))
                GLES20.glUniformMatrix4fv(locTexMatrix, 1, false, outputTransform, 0)
                GLES20.glEnableVertexAttribArray(locPosition)
                GLES20.glVertexAttribPointer(locPosition, 2, GLES20.GL_FLOAT, false, 0, posBuffer)
                GLES20.glEnableVertexAttribArray(locTexCoord)
                GLES20.glVertexAttribPointer(locTexCoord, 2, GLES20.GL_FLOAT, false, 0, texBuffer)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GLES20.glDisableVertexAttribArray(locPosition)
                GLES20.glDisableVertexAttribArray(locTexCoord)
                if (EGL14.eglSwapBuffers(eglDisplay, target.eglSurface)) framesRendered++
            }
            makeDummyCurrent()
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
                for (key in outputs.keys.toList()) removeOutput(key)
                activeInput?.let { releaseInput(it) }
                if (glState == 1) {
                    makeDummyCurrent()
                    if (programId != 0) GLES20.glDeleteProgram(programId)
                    EGL14.eglMakeCurrent(
                        eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                    )
                    EGL14.eglDestroySurface(eglDisplay, dummySurface)
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                }
                glState = -1
            } catch (_: Throwable) {
            } finally {
                glThread.quitSafely()
            }
        }
    }

    private fun releaseInput(slot: InputSlot) {
        if (slot.isReleased) return
        slot.isReleased = true
        if (activeInput === slot) activeInput = null
        try {
            slot.surfaceTexture.setOnFrameAvailableListener(null)
            slot.surface.release()
            slot.surfaceTexture.release()
            if (glState == 1) {
                makeDummyCurrent()
                GLES20.glDeleteTextures(1, intArrayOf(slot.textureId), 0)
            }
        } catch (_: Throwable) {
        }
    }

    private fun removeOutput(surfaceOutput: SurfaceOutput) {
        val target = outputs.remove(surfaceOutput)
        try {
            if (target != null && glState == 1) {
                makeDummyCurrent()
                EGL14.eglDestroySurface(eglDisplay, target.eglSurface)
            }
        } catch (_: Throwable) {
        }
        try {
            surfaceOutput.close()
        } catch (_: Throwable) {
        }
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
        )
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

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        programId = GLES20.glCreateProgram()
        GLES20.glAttachShader(programId, vs)
        GLES20.glAttachShader(programId, fs)
        GLES20.glLinkProgram(programId)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "glLinkProgram: ${GLES20.glGetProgramInfoLog(programId)}" }
        locPosition = GLES20.glGetAttribLocation(programId, "aPosition")
        locTexCoord = GLES20.glGetAttribLocation(programId, "aTexCoord")
        locTexMatrix = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        locInvScale = GLES20.glGetUniformLocation(programId, "uInvScale")
        locCameraTex = GLES20.glGetUniformLocation(programId, "uCameraTex")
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

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source.trimIndent())
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "glCompileShader: ${GLES20.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun makeDummyCurrent() {
        EGL14.eglMakeCurrent(eglDisplay, dummySurface, dummySurface, eglContext)
    }

    private fun floatBufferOf(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            position(0)
        }
}
