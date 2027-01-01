package com.nico.pixelprocam

import android.graphics.ColorMatrix
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import androidx.camera.core.CameraEffect
import androidx.core.util.Consumer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

/**
 * Effetto GPU OpenGL ES 2.0 condiviso tra Preview e VideoCapture (CameraX CameraEffect).
 * Garantisce corrispondenza cromatica al 100% tra ciò che appare nel mirino e il file MP4 salvato:
 * - Denoising edge-aware SOLO sulla crominanza YCbCr in bassa luce (luminanza intatta -> zero impastamento).
 * - Matrice cromatica unificata (LensColorHarmonizer 4 sensori + eventuale regolazione Ombre).
 * - Stile scelto ([Look]) solo nel filmato: nel mirino lo mette il vetro ([StyleGlass]), con la stessa tabella.
 * - Curva tonale filmica stile Apple (ancoraggio neri puliti + roll-off morbido alte luci + desaturazione ombre estreme).
 * - Timestamp hardware via EGLExt.eglPresentationTimeANDROID per cadenza frame perfetta sul MediaCodec.
 * - Zoom fluido e cambi di lente nascosti, nel mirino e nel filmato ([ZoomViewfinder]).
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

class AppleGradeSurfaceProcessor private constructor(private val painter: VideoGradePainter) :
    ZoomSurfaces(ZoomViewfinder("GcamPro-GL-Effect", painter)) {

    constructor() : this(VideoGradePainter())

    fun updateParameters(
        colorMatrix: ColorMatrix?,
        lowLightBlend: Float,
        chromaStrength: Float,
        blackPointAnchor: Float,
        hlRolloff: Float
    ) = painter.updateParameters(colorMatrix, lowLightBlend, chromaStrength, blackPointAnchor, hlRolloff)

    fun setLook(look: Look) = painter.setLook(look)
}

/** Resa colore dei video. Lo stesso calcolo per l'immagine ferma e per quella composta durante uno zoom. */
class VideoGradePainter : ZoomPainter {

    private companion object {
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

        private const val GRADE_UNIFORMS = """
            uniform mat4 uColorMatrix;
            uniform float uBlackAnchor;
            uniform float uHighlightRolloff;
            uniform float uLowLightFactor;
            uniform sampler2D uLook;
            uniform vec3 uLookMix;
        """

        // Unità grafica della tabella degli stili: le prime sono dei fotogrammi
        private const val LOOK_UNIT = 6

        private const val GRADE_FUNCTIONS = """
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

            vec3 grade(vec3 rgb) {
                // Applica calibrazione multi-lente (LensColorHarmonizer) + eventuale stile attivo
                rgb = clamp((uColorMatrix * vec4(rgb, 1.0)).rgb, 0.0, 1.0);

                // Curva tonale filmica + desaturazione morbida delle ombre estreme in bassa luce
                rgb = appleFilmicCurve(rgb, uBlackAnchor * uLowLightFactor, uHighlightRolloff);
                float finalLuma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                float shadowDesat = 1.0 - (0.16 * uLowLightFactor * (1.0 - smoothstep(0.0, 0.16, finalLuma)));
                rgb = mix(vec3(finalLuma), rgb, shadowDesat);

                return clamp(rgb, 0.0, 1.0);
            }

            // Uno stile per riga di quadri: vedi Look.screenTable
            vec3 lookAt(float look, vec3 rgb) {
                vec3 q = rgb * 15.0;
                float low = floor(q.b);
                float high = min(low + 1.0, 15.0);
                float v = (look * 16.0 + q.g + 0.5) / 160.0;
                vec3 a = texture2D(uLook, vec2((low * 16.0 + q.r + 0.5) / 256.0, v)).rgb;
                vec3 b = texture2D(uLook, vec2((high * 16.0 + q.r + 0.5) / 256.0, v)).rgb;
                return mix(a, b, q.b - low);
            }

            // uLookMix: stile di prima, stile di adesso, quanto si è già passati (negativo = nessuno stile)
            vec3 styled(vec3 rgb) {
                if (uLookMix.z < 0.0) return rgb;
                vec3 now = lookAt(uLookMix.y, rgb);
                if (uLookMix.z >= 1.0) return now;
                return mix(lookAt(uLookMix.x, rgb), now, uLookMix.z);
            }
        """

        // Immagine intera della fotocamera, con pulizia del colore nelle ombre
        private const val CAMERA_FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;

            varying vec2 vTexCoord;
            uniform samplerExternalOES uCameraTex;
            uniform vec2 uTexelSize;
            uniform float uChromaDenoise;
            uniform vec3 uLens;
        """ + GRADE_UNIFORMS + GRADE_FUNCTIONS + """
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

                gl_FragColor = vec4(styled(grade(min(rgb * uLens, 1.0))), 1.0);
            }
        """

        // Immagine composta durante uno zoom: dura mezzo secondo, la pulizia del colore non si noterebbe
        private const val ZOOM_MAIN = """
            void main() {
                gl_FragColor = vec4(styled(grade(composite(vTex))), 1.0);
            }
        """
        private const val ZOOM_FRAGMENT =
            "precision highp float;\nvarying vec2 vTex;\n" + ZoomCompositor.COMPOSITE_GLSL + GRADE_UNIFORMS + GRADE_FUNCTIONS + ZOOM_MAIN
        private const val MINIATURE_FRAGMENT =
            "precision highp float;\nvarying vec2 vTex;\n" + ZoomMiniature.MINIATURE_GLSL + GRADE_UNIFORMS + GRADE_FUNCTIONS + """
            void main() {
                gl_FragColor = vec4(grade(miniature(vTex)), 1.0);
            }
        """
    }

    private class Grade(program: Int) {
        val colorMatrix = GLES20.glGetUniformLocation(program, "uColorMatrix")
        val blackAnchor = GLES20.glGetUniformLocation(program, "uBlackAnchor")
        val highlightRolloff = GLES20.glGetUniformLocation(program, "uHighlightRolloff")
        val lowLightFactor = GLES20.glGetUniformLocation(program, "uLowLightFactor")
        val look = GLES20.glGetUniformLocation(program, "uLook")
        val lookMix = GLES20.glGetUniformLocation(program, "uLookMix")
    }

    private var cameraProgram = 0
    private var cameraGrade: Grade? = null
    private var locPosition = -1
    private var locTexCoord = -1
    private var locTexMatrix = -1
    private var locCameraTex = -1
    private var locTexelSize = -1
    private var locChromaDenoise = -1
    private var locLens = -1
    private var zoomPass: ZoomCompositor.Pass? = null
    private var zoomGrade: Grade? = null
    private var recordPass: ZoomCompositor.Pass? = null
    private var recordGrade: Grade? = null
    private var miniaturePass: ZoomMiniature.Pass? = null
    private var miniatureGrade: Grade? = null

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

    @Volatile private var wantedLook = Look.ORIGINAL
    private var lookBefore = Look.ORIGINAL
    private var lookNow = Look.ORIGINAL
    private var lookSinceNs = 0L
    private var lookUsedNs = 0L
    private var lookTexture = 0

    /** Lo stile da mettere nel filmato. A registrazione in corso si passa dall'uno all'altro in un quarto di secondo. */
    fun setLook(look: Look) {
        wantedLook = look
    }

    override fun setUp() {
        lookTexture = tableTexture()
        cameraProgram = ZoomCompositor.buildProgram(VERTEX_SHADER, CAMERA_FRAGMENT)
        cameraGrade = Grade(cameraProgram)
        locPosition = GLES20.glGetAttribLocation(cameraProgram, "aPosition")
        locTexCoord = GLES20.glGetAttribLocation(cameraProgram, "aTexCoord")
        locTexMatrix = GLES20.glGetUniformLocation(cameraProgram, "uTexMatrix")
        locCameraTex = GLES20.glGetUniformLocation(cameraProgram, "uCameraTex")
        locTexelSize = GLES20.glGetUniformLocation(cameraProgram, "uTexelSize")
        locChromaDenoise = GLES20.glGetUniformLocation(cameraProgram, "uChromaDenoise")
        locLens = GLES20.glGetUniformLocation(cameraProgram, "uLens")
        zoomPass = ZoomCompositor.Pass(ZoomCompositor.buildProgram(ZoomCompositor.VERTEX, ZOOM_FRAGMENT))
            .also { zoomGrade = Grade(it.program) }
        recordPass = ZoomCompositor.Pass(ZoomCompositor.buildProgram(ZoomCompositor.VERTEX, ZoomCompositor.fromCamera(ZOOM_FRAGMENT)))
            .also { recordGrade = Grade(it.program) }
        miniaturePass = ZoomMiniature.Pass(ZoomCompositor.buildProgram(ZoomCompositor.VERTEX, MINIATURE_FRAGMENT))
            .also { miniatureGrade = Grade(it.program) }
    }

    // Valori in uso: seguono quelli richiesti in circa un decimo di secondo. Al cambio di lente la correzione dei colori
    // cambia di colpo, e nel filmato si vedrebbe uno scalino
    private val shown = FloatArray(19)
    private var shownNs = 0L

    private fun tableTexture(): Int {
        val table = Look.screenTable()
        val pixels = ByteBuffer.allocateDirect(table.size * 4).order(ByteOrder.nativeOrder())
        for (c in table) {
            pixels.put((c shr 16).toByte()).put((c shr 8).toByte()).put(c.toByte()).put(0xFF.toByte())
        }
        pixels.position(0)
        val name = IntArray(1)
        GLES20.glGenTextures(1, name, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LOOK_UNIT)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, name[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val side = Look.SCREEN_SIDE
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, side * side, side * Look.entries.size, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        return name[0]
    }

    /** Prepara lo stile per il disegno che segue: nel mirino mai, nel filmato quello scelto. */
    private fun applyLook(g: Grade, recording: Boolean) {
        if (g.look < 0) return
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LOOK_UNIT)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lookTexture)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUniform1i(g.look, LOOK_UNIT)
        var mix = -1f
        if (recording) {
            val now = System.nanoTime()
            val wanted = wantedLook
            if (now - lookUsedNs > 400_000_000L) {
                // Comincia un filmato: subito lo stile giusto, nessuna sfumatura da quello di prima
                lookBefore = wanted
                lookNow = wanted
                lookSinceNs = 0L
            }
            lookUsedNs = now
            var t = ((now - lookSinceNs) / 0.25e9).coerceIn(0.0, 1.0)
            if (t >= 1.0) {
                lookBefore = lookNow
                if (wanted != lookNow) {
                    lookNow = wanted
                    lookSinceNs = now
                    t = 0.0
                }
            }
            if (lookBefore != Look.ORIGINAL || lookNow != Look.ORIGINAL) mix = (t * t * (3.0 - 2.0 * t)).toFloat()
        }
        GLES20.glUniform3f(g.lookMix, lookBefore.ordinal.toFloat(), lookNow.ordinal.toFloat(), mix)
    }

    private fun apply(g: Grade?, recording: Boolean) {
        g ?: return
        applyLook(g, recording)
        val now = System.nanoTime()
        val k = if (shownNs == 0L) 1f else (1.0 - exp(-(now - shownNs) / 0.11e9)).toFloat()
        shownNs = now
        val wanted = colorMatrixGl
        for (i in 0..15) shown[i] += (wanted[i] - shown[i]) * k
        shown[16] += (blackAnchor - shown[16]) * k
        shown[17] += (highlightRolloff - shown[17]) * k
        shown[18] += (lowLightFactor - shown[18]) * k
        GLES20.glUniformMatrix4fv(g.colorMatrix, 1, false, shown, 0)
        GLES20.glUniform1f(g.blackAnchor, shown[16])
        GLES20.glUniform1f(g.highlightRolloff, shown[17])
        GLES20.glUniform1f(g.lowLightFactor, shown[18])
    }

    override fun paintCamera(camera: Int, width: Int, height: Int, matrix: FloatArray, gain: FloatArray, recording: Boolean) {
        GLES20.glUseProgram(cameraProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camera)
        GLES20.glUniform1i(locCameraTex, 0)
        GLES20.glUniformMatrix4fv(locTexMatrix, 1, false, matrix, 0)
        GLES20.glUniform2f(locTexelSize, 1.0f / width, 1.0f / height)
        GLES20.glUniform1f(locChromaDenoise, chromaDenoise)
        GLES20.glUniform3f(locLens, gain[0], gain[1], gain[2])
        apply(cameraGrade, recording)
        ZoomCompositor.quad(locPosition, locTexCoord)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    override fun warm(step: Int, compositor: ZoomCompositor, camera: Int) {
        if (step == 2) {
            val pass = miniaturePass ?: return
            GLES20.glUseProgram(pass.program)
            apply(miniatureGrade, false)
            compositor.warmMiniature(pass)
            return
        }
        val pass = (if (step == 0) zoomPass else recordPass) ?: return
        GLES20.glUseProgram(pass.program)
        apply(if (step == 0) zoomGrade else recordGrade, false)
        compositor.warm(pass, if (step == 0) 0 else camera)
    }

    override fun paintViewfinder(compositor: ZoomCompositor, matrix: FloatArray) {
        val pass = zoomPass ?: return
        GLES20.glUseProgram(pass.program)
        apply(zoomGrade, false)
        compositor.drawWith(pass, matrix)
    }

    override fun paintRecording(compositor: ZoomCompositor, matrix: FloatArray, camera: Int) {
        val pass = (if (camera > 0) recordPass else zoomPass) ?: return
        GLES20.glUseProgram(pass.program)
        apply(if (camera > 0) recordGrade else zoomGrade, true)
        compositor.drawRecording(pass, matrix, camera)
    }

    override fun paintMiniature(compositor: ZoomCompositor, matrix: FloatArray, width: Int, height: Int) {
        val pass = miniaturePass ?: return
        GLES20.glUseProgram(pass.program)
        apply(miniatureGrade, false)
        compositor.drawMiniature(matrix, width, height, pass)
    }

    override fun release() {
        if (cameraProgram != 0) GLES20.glDeleteProgram(cameraProgram)
        miniaturePass?.let { GLES20.glDeleteProgram(it.program) }
        miniaturePass = null
        zoomPass?.let { GLES20.glDeleteProgram(it.program) }
        recordPass?.let { GLES20.glDeleteProgram(it.program) }
        if (lookTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(lookTexture), 0)
        lookTexture = 0
        cameraProgram = 0
        zoomPass = null
        recordPass = null
    }
}
