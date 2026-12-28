package com.nico.pixelprocam

import android.graphics.ColorMatrix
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
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.core.util.Consumer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * Effetto GPU OpenGL ES 2.0 condiviso tra Preview e VideoCapture (CameraX CameraEffect).
 * Garantisce corrispondenza cromatica al 100% tra ciò che appare nel mirino e il file MP4 salvato:
 * - Denoising edge-aware SOLO sulla crominanza YCbCr in bassa luce (luminanza intatta -> zero impastamento).
 * - Matrice cromatica unificata (LensColorHarmonizer 4 sensori + eventuale Stile Fotografico attivo).
 * - Curva tonale filmica stile Apple (ancoraggio neri puliti + roll-off morbido alte luci + desaturazione ombre estreme).
 * - Timestamp hardware via EGLExt.eglPresentationTimeANDROID per cadenza frame perfetta sul MediaCodec.
 */
class AppleGradeVideoEffect(
    processor: AppleGradeSurfaceProcessor,
    errorListener: Consumer<Throwable> = Consumer { }
) : CameraEffect(
    PREVIEW or VIDEO_CAPTURE,
    processor.executor,
    processor,
    errorListener
)

class AppleGradeSurfaceProcessor : SurfaceProcessor, SurfaceTexture.OnFrameAvailableListener {

    private companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;

            varying vec2 vTexCoord;
            uniform samplerExternalOES uCameraTex;
            uniform vec2 uTexelSize;
            uniform mat4 uColorMatrix;
            uniform float uChromaDenoise;
            uniform float uBlackAnchor;
            uniform float uHighlightRolloff;
            uniform float uLowLightFactor;

            vec3 rgbToYCbCr(vec3 rgb) {
                float y  =  0.2126 * rgb.r + 0.7152 * rgb.g + 0.0722 * rgb.b;
                float cb = (rgb.b - y) / 1.8556;
                float cr = (rgb.r - y) / 1.5748;
                return vec3(y, cb, cr);
            }

            vec3 yCbCrToRgb(vec3 ycc) {
                float r = ycc.x + 1.5748 * ycc.z;
                float b = ycc.x + 1.8556 * ycc.y;
                float g = (ycc.x - 0.2126 * r - 0.0722 * b) / 0.7152;
                return vec3(r, g, b);
            }

            vec3 appleFilmicCurve(vec3 c, float blackAnchor, float rolloff) {
                vec3 anchored = max(c - vec3(blackAnchor), vec3(0.0)) / max(1.0 - blackAnchor, 0.001);
                vec3 rolled = anchored / (1.0 + rolloff * max(anchored - 0.65, 0.0));
                vec3 sCurve = mix(rolled, rolled * rolled * (3.0 - 2.0 * rolled), 0.10);
                return clamp(sCurve, 0.0, 1.0);
            }

            void main() {
                vec3 centerRgb = texture2D(uCameraTex, vTexCoord).rgb;
                vec3 centerYcc = rgbToYCbCr(centerRgb);

                // Pulizia SOLO cromatica (Cb/Cr) adattata alla luminosità: toglie macchie viola/verdi nelle ombre
                // lasciando la luminanza Y intatta (zero effetto acquerello/impastato).
                float shadowMask = 1.0 - smoothstep(0.05, 0.42, centerYcc.x);
                float effChroma = uChromaDenoise * uLowLightFactor * shadowMask;

                vec2 finalChroma = centerYcc.yz;
                if (effChroma > 0.02) {
                    vec2 sumC = centerYcc.yz * 2.0;
                    float wSum = 2.0;

                    vec3 s0 = rgbToYCbCr(texture2D(uCameraTex, vTexCoord + vec2( uTexelSize.x,  0.0)).rgb);
                    float w0 = exp(-abs(centerYcc.x - s0.x) * 18.0);
                    sumC += s0.yz * w0; wSum += w0;

                    vec3 s1 = rgbToYCbCr(texture2D(uCameraTex, vTexCoord + vec2(-uTexelSize.x,  0.0)).rgb);
                    float w1 = exp(-abs(centerYcc.x - s1.x) * 18.0);
                    sumC += s1.yz * w1; wSum += w1;

                    vec3 s2 = rgbToYCbCr(texture2D(uCameraTex, vTexCoord + vec2( 0.0,  uTexelSize.y)).rgb);
                    float w2 = exp(-abs(centerYcc.x - s2.x) * 18.0);
                    sumC += s2.yz * w2; wSum += w2;

                    vec3 s3 = rgbToYCbCr(texture2D(uCameraTex, vTexCoord + vec2( 0.0, -uTexelSize.y)).rgb);
                    float w3 = exp(-abs(centerYcc.x - s3.x) * 18.0);
                    sumC += s3.yz * w3; wSum += w3;

                    finalChroma = mix(centerYcc.yz, sumC / wSum, effChroma);
                }

                vec3 rgb = yCbCrToRgb(vec3(centerYcc.x, finalChroma));

                // Applica calibrazione multi-lente (LensColorHarmonizer) + eventuale stile attivo
                rgb = clamp((uColorMatrix * vec4(rgb, 1.0)).rgb, 0.0, 1.0);

                // Curva tonale filmica + desaturazione morbida delle ombre estreme in bassa luce
                rgb = appleFilmicCurve(rgb, uBlackAnchor * uLowLightFactor, uHighlightRolloff);
                float finalLuma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                float shadowDesat = 1.0 - (0.16 * uLowLightFactor * (1.0 - smoothstep(0.0, 0.16, finalLuma)));
                rgb = mix(vec3(finalLuma), rgb, shadowDesat);

                gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
            }
        """

        private val QUAD_POS = floatArrayOf(
            -1.0f, -1.0f,
             1.0f, -1.0f,
            -1.0f,  1.0f,
             1.0f,  1.0f
        )

        private val QUAD_TEX = floatArrayOf(
            0.0f, 0.0f,
            1.0f, 0.0f,
            0.0f, 1.0f,
            1.0f, 1.0f
        )
    }

    private data class OutputTarget(
        val surface: Surface,
        val eglSurface: EGLSurface,
        val width: Int,
        val height: Int
    )

    private val glThread = HandlerThread("GcamPro-GL-Effect").apply { start() }
    private val glHandler = Handler(glThread.looper)
    val executor: Executor = Executor { cmd ->
        if (!isReleased) {
            glHandler.post(cmd)
        }
    }

    @Volatile private var isReleased: Boolean = false
    /** Fotogrammi disegnati: se dopo l'aggancio non cresce, MainActivity passa alla sessione senza effetti. */
    @Volatile var framesRendered: Long = 0L
        private set
    private var eglInitialized: Boolean = false

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var dummySurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var programId: Int = 0
    private var oesTextureId: Int = 0
    private var locPosition: Int = -1
    private var locTexCoord: Int = -1
    private var locTexMatrix: Int = -1
    private var locCameraTex: Int = -1
    private var locTexelSize: Int = -1
    private var locColorMatrix: Int = -1
    private var locChromaDenoise: Int = -1
    private var locBlackAnchor: Int = -1
    private var locHighlightRolloff: Int = -1
    private var locLowLightFactor: Int = -1

    private val posBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_POS.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(QUAD_POS)
            position(0)
        }
    private val texBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_TEX.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(QUAD_TEX)
            position(0)
        }

    private var activeSurfaceTexture: SurfaceTexture? = null
    private var activeInputSurface: Surface? = null
    private var inputWidth: Int = 1920
    private var inputHeight: Int = 1080

    private val outputTargets = LinkedHashMap<SurfaceOutput, OutputTarget>()
    private var drawOrder: List<Pair<SurfaceOutput, OutputTarget>> = emptyList()
    private val inputTransform = FloatArray(16)
    private val outputTransform = FloatArray(16)

    // Parametri lock-free aggiornati dal thread UI / telemetria Camera2
    @Volatile private var colorMatrixGl: FloatArray = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    @Volatile private var lowLightFactor: Float = 0f
    @Volatile private var chromaDenoise: Float = 0.35f
    @Volatile private var blackAnchor: Float = 0.012f
    @Volatile private var highlightRolloff: Float = 0.16f

    fun updateParameters(
        colorMatrix: ColorMatrix?,
        lowLightBlend: Float,
        chromaStrength: Float,
        blackPointAnchor: Float,
        hlRolloff: Float
    ) {
        lowLightFactor = lowLightBlend.coerceIn(0f, 1f)
        chromaDenoise = chromaStrength.coerceIn(0f, 0.75f)
        blackAnchor = blackPointAnchor.coerceIn(0f, 0.04f)
        highlightRolloff = hlRolloff.coerceIn(0f, 0.35f)

        val glMat = FloatArray(16)
        if (colorMatrix == null) {
            Matrix.setIdentityM(glMat, 0)
        } else {
            val a = colorMatrix.array
            // Conversione esatta da ColorMatrix Android (4x5 row-major) a GLSL mat4 (column-major)
            glMat[0] = a[0];  glMat[1] = a[5];  glMat[2] = a[10]; glMat[3] = 0f
            glMat[4] = a[1];  glMat[5] = a[6];  glMat[6] = a[11]; glMat[7] = 0f
            glMat[8] = a[2];  glMat[9] = a[7];  glMat[10] = a[12]; glMat[11] = 0f
            glMat[12] = a[4] / 255f
            glMat[13] = a[9] / 255f
            glMat[14] = a[14] / 255f
            glMat[15] = 1f
        }
        colorMatrixGl = glMat
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (isReleased) {
            request.willNotProvideSurface()
            return
        }
        try {
            ensureEglInitialized()
            makeDummyCurrent()

            val res = request.resolution
            inputWidth = res.width.coerceAtLeast(1)
            inputHeight = res.height.coerceAtLeast(1)

            val st = SurfaceTexture(oesTextureId).apply {
                setDefaultBufferSize(inputWidth, inputHeight)
                setOnFrameAvailableListener(this@AppleGradeSurfaceProcessor, glHandler)
            }
            val surface = Surface(st)
            activeSurfaceTexture = st
            activeInputSurface = surface

            request.provideSurface(surface, executor) {
                st.setOnFrameAvailableListener(null)
                st.release()
                surface.release()
                if (activeSurfaceTexture === st) {
                    activeSurfaceTexture = null
                    activeInputSurface = null
                }
            }
        } catch (_: Throwable) {
            request.willNotProvideSurface()
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (isReleased) {
            surfaceOutput.close()
            return
        }
        try {
            ensureEglInitialized()
            val surface = surfaceOutput.getSurface(executor) {
                removeOutputTarget(surfaceOutput)
            }
            val cfg = eglConfig
            if (cfg == null || !surface.isValid) {
                surfaceOutput.close()
                return
            }
            val eglSurf = EGL14.eglCreateWindowSurface(
                eglDisplay,
                cfg,
                surface,
                intArrayOf(EGL14.EGL_NONE),
                0
            )
            if (eglSurf == null || eglSurf == EGL14.EGL_NO_SURFACE) {
                surfaceOutput.close()
                return
            }
            val size = surfaceOutput.size
            outputTargets[surfaceOutput] = OutputTarget(
                surface = surface,
                eglSurface = eglSurf,
                width = size.width.coerceAtLeast(1),
                height = size.height.coerceAtLeast(1)
            )
            refreshDrawOrder()
        } catch (_: Throwable) {
            surfaceOutput.close()
        }
    }

    private fun isVideoOutput(output: SurfaceOutput): Boolean = (output.targets and CameraEffect.VIDEO_CAPTURE) != 0

    /**
     * Prima si disegna il filmato da salvare, poi il mirino. Il mirino usa swap interval 0: un'animazione
     * dell'interfaccia non può più trattenere il thread GPU e far perdere fotogrammi alla registrazione.
     */
    private fun refreshDrawOrder() {
        drawOrder = outputTargets.toList().sortedByDescending { isVideoOutput(it.first) }
        for ((output, target) in drawOrder) {
            if (isVideoOutput(output)) continue
            if (EGL14.eglMakeCurrent(eglDisplay, target.eglSurface, target.eglSurface, eglContext)) {
                EGL14.eglSwapInterval(eglDisplay, 0)
            }
        }
        makeDummyCurrent()
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
        if (isReleased || !eglInitialized) return
        try {
            makeDummyCurrent()
            surfaceTexture.updateTexImage()
            if (outputTargets.isEmpty()) return

            surfaceTexture.getTransformMatrix(inputTransform)
            val timestampNs = surfaceTexture.timestamp
            val mat = colorMatrixGl
            val llFactor = lowLightFactor
            val chDenoise = chromaDenoise
            val blkAnchor = blackAnchor
            val hlRoll = highlightRolloff
            val texelX = 1.0f / inputWidth.coerceAtLeast(1).toFloat()
            val texelY = 1.0f / inputHeight.coerceAtLeast(1).toFloat()

            for ((surfaceOutput, target) in drawOrder) {
                if (!target.surface.isValid) continue
                surfaceOutput.updateTransformMatrix(outputTransform, inputTransform)

                if (!EGL14.eglMakeCurrent(eglDisplay, target.eglSurface, target.eglSurface, eglContext)) {
                    continue
                }
                GLES20.glViewport(0, 0, target.width, target.height)
                GLES20.glUseProgram(programId)

                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
                GLES20.glUniform1i(locCameraTex, 0)
                GLES20.glUniformMatrix4fv(locTexMatrix, 1, false, outputTransform, 0)
                GLES20.glUniform2f(locTexelSize, texelX, texelY)
                GLES20.glUniformMatrix4fv(locColorMatrix, 1, false, mat, 0)
                GLES20.glUniform1f(locChromaDenoise, chDenoise)
                GLES20.glUniform1f(locBlackAnchor, blkAnchor)
                GLES20.glUniform1f(locHighlightRolloff, hlRoll)
                GLES20.glUniform1f(locLowLightFactor, llFactor)

                GLES20.glEnableVertexAttribArray(locPosition)
                GLES20.glVertexAttribPointer(locPosition, 2, GLES20.GL_FLOAT, false, 0, posBuffer)
                GLES20.glEnableVertexAttribArray(locTexCoord)
                GLES20.glVertexAttribPointer(locTexCoord, 2, GLES20.GL_FLOAT, false, 0, texBuffer)

                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                GLES20.glDisableVertexAttribArray(locPosition)
                GLES20.glDisableVertexAttribArray(locTexCoord)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

                EGLExt.eglPresentationTimeANDROID(eglDisplay, target.eglSurface, timestampNs)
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
                val keys = outputTargets.keys.toList()
                for (k in keys) {
                    removeOutputTarget(k)
                }
                activeSurfaceTexture?.setOnFrameAvailableListener(null)
                activeSurfaceTexture?.release()
                activeSurfaceTexture = null
                activeInputSurface?.release()
                activeInputSurface = null

                if (eglInitialized) {
                    makeDummyCurrent()
                    if (oesTextureId != 0) {
                        GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
                        oesTextureId = 0
                    }
                    if (programId != 0) {
                        GLES20.glDeleteProgram(programId)
                        programId = 0
                    }
                    EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT
                    )
                    if (dummySurface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(eglDisplay, dummySurface)
                        dummySurface = EGL14.EGL_NO_SURFACE
                    }
                    if (eglContext != EGL14.EGL_NO_CONTEXT) {
                        EGL14.eglDestroyContext(eglDisplay, eglContext)
                        eglContext = EGL14.EGL_NO_CONTEXT
                    }
                    if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                        EGL14.eglTerminate(eglDisplay)
                        eglDisplay = EGL14.EGL_NO_DISPLAY
                    }
                    eglInitialized = false
                }
            } catch (_: Throwable) {
            } finally {
                glThread.quitSafely()
            }
        }
    }

    private fun removeOutputTarget(surfaceOutput: SurfaceOutput) {
        val target = outputTargets.remove(surfaceOutput)
        drawOrder = drawOrder.filter { it.first !== surfaceOutput }
        if (target != null && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            makeDummyCurrent()
            EGL14.eglDestroySurface(eglDisplay, target.eglSurface)
        }
        try {
            surfaceOutput.close()
        } catch (_: Throwable) {
        }
    }

    private fun ensureEglInitialized() {
        if (eglInitialized) return

        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw IllegalStateException("EGL initialize failed")
        }

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
            numConfigs[0] <= 0 || configs[0] == null
        ) {
            throw IllegalStateException("EGL chooseConfig failed")
        }
        eglConfig = configs[0]

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw IllegalStateException("EGL createContext failed")
        }

        val pbufAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE
        )
        dummySurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufAttribs, 0)
        if (dummySurface == EGL14.EGL_NO_SURFACE) {
            throw IllegalStateException("EGL createPbufferSurface failed")
        }

        makeDummyCurrent()

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        oesTextureId = texIds[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        programId = GLES20.glCreateProgram()
        GLES20.glAttachShader(programId, vShader)
        GLES20.glAttachShader(programId, fShader)
        GLES20.glLinkProgram(programId)
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(programId)
            GLES20.glDeleteProgram(programId)
            programId = 0
            throw IllegalStateException("GL program link failed: $log")
        }

        locPosition = GLES20.glGetAttribLocation(programId, "aPosition")
        locTexCoord = GLES20.glGetAttribLocation(programId, "aTexCoord")
        locTexMatrix = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        locCameraTex = GLES20.glGetUniformLocation(programId, "uCameraTex")
        locTexelSize = GLES20.glGetUniformLocation(programId, "uTexelSize")
        locColorMatrix = GLES20.glGetUniformLocation(programId, "uColorMatrix")
        locChromaDenoise = GLES20.glGetUniformLocation(programId, "uChromaDenoise")
        locBlackAnchor = GLES20.glGetUniformLocation(programId, "uBlackAnchor")
        locHighlightRolloff = GLES20.glGetUniformLocation(programId, "uHighlightRolloff")
        locLowLightFactor = GLES20.glGetUniformLocation(programId, "uLowLightFactor")

        eglInitialized = true
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("GL shader compile failed: $log")
        }
        return shader
    }

    private fun makeDummyCurrent() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY &&
            dummySurface != EGL14.EGL_NO_SURFACE &&
            eglContext != EGL14.EGL_NO_CONTEXT
        ) {
            EGL14.eglMakeCurrent(eglDisplay, dummySurface, dummySurface, eglContext)
        }
    }
}
