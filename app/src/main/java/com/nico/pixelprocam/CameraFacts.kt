package com.nico.pixelprocam

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.telephony.TelephonyManager
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.Recorder
import java.util.concurrent.ConcurrentHashMap

/**
 * Ciò che una fotocamera dichiara di saper fare, letto PRIMA di agganciarla.
 *
 * Serve perché, cambiando fotocamera, i limiti letti dopo l'ultimo aggancio sono ancora quelli dell'altra: la frontale
 * di molti telefoni arriva a 30 fps, ha fuoco fisso e niente stabilizzazione, anche se la posteriore fa tutto.
 */
@OptIn(ExperimentalCamera2Interop::class)
class CameraFacts private constructor(private val info: CameraInfo) {

    private val c2 = Camera2CameraInfo.from(info)
    private val streams = c2.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)

    val cameraId: String = c2.cameraId

    val fps: List<CameraChoices.Fps> =
        c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { CameraChoices.Fps(it.lower, it.upper) }.orEmpty()

    val afModes: IntArray? = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
    val awbModes: IntArray? = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
    val effects: IntArray? = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS)

    /** Senza questa capacità ISO e tempo manuali vengono ignorati o rifiutati. */
    val manualSensor: Boolean =
        c2.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true

    val previewStabilization: Boolean = try {
        Preview.getPreviewCapabilities(info).isStabilizationSupported
    } catch (_: Exception) {
        false
    }

    class VideoLimits(
        val records4k: Boolean,
        /** HDR a 10 bit da provare, dal migliore: HDR10+ se fotocamera e codificatore lo fanno insieme, poi HLG, poi HDR10. */
        val hdr: List<Hdr>,
        /** Tutti quelli offerti, per la diagnostica. */
        val ranges: List<String>,
        val stabilization: Boolean
    )

    /** [bySource]: da dove il motore video deve prendere i limiti perché accetti questo formato. */
    class Hdr(val range: DynamicRange, val bySource: Int)

    /** Limiti del video, null finché [readVideo] non li ha letti. */
    @Volatile var video: VideoLimits? = null
        private set

    /**
     * Legge una volta sola che cosa registrano davvero fotocamera e codificatori insieme. CameraX deve interrogare i
     * codificatori e può volerci un attimo: in Foto si chiama da un altro thread, così l'avvio non rallenta.
     */
    @Synchronized
    fun readVideo(): VideoLimits {
        video?.let { return it }
        val limits = try {
            val caps = Recorder.getVideoCapabilities(info)
            val listed = caps.supportedDynamicRanges
            // Molti telefoni non mettono HDR10+ tra i loro profili pronti anche se fotocamera e codificatore lo sanno fare
            val able = try {
                Recorder.getVideoCapabilities(info, Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES).supportedDynamicRanges
            } catch (_: Exception) {
                emptySet()
            }
            VideoLimits(
                records4k = Quality.UHD in caps.getSupportedQualities(DynamicRange.SDR),
                hdr = HDR_BY_CHOICE.mapNotNull {
                    when (it) {
                        in listed -> Hdr(it, Recorder.VIDEO_CAPABILITIES_SOURCE_CAMCORDER_PROFILE)
                        in able -> Hdr(it, Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES)
                        else -> null
                    }
                },
                ranges = listed.map { hdrName(it) } + (able - listed).map { "${hdrName(it)} dal codificatore" },
                stabilization = caps.isStabilizationSupported
            )
        } catch (_: Exception) {
            VideoLimits(records4k = false, hdr = emptyList(), ranges = emptyList(), stabilization = false)
        }
        video = limits
        return limits
    }

    /** Tempo minimo tra due fotogrammi a questa risoluzione, 0 se il telefono non lo dichiara o non la offre. */
    fun minFrameNs(width: Int, height: Int): Long = try {
        streams?.getOutputMinFrameDuration(SurfaceTexture::class.java, Size(width, height)) ?: 0L
    } catch (_: Exception) {
        0L
    }

    /** Le misure offerte per il mirino, ognuna con il tempo minimo tra due immagini (ns). */
    val previewSizes: List<Pair<CameraChoices.Dim, Long>> by lazy {
        try {
            streams?.getOutputSizes(SurfaceTexture::class.java)?.map { CameraChoices.Dim(it.width, it.height) to minFrameNs(it.width, it.height) }.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun previewSize(wide: Boolean): Size = CameraChoices.previewSize(previewSizes, wide).let { Size(it.w, it.h) }

    /** True se la fotocamera offre un flusso video di queste dimensioni. */
    fun offersVideo(width: Int, height: Int): Boolean = try {
        streams?.getOutputSizes(SurfaceTexture::class.java)?.any { it.width == width && it.height == height } == true
    } catch (_: Exception) {
        false
    }

    private val realFps = ConcurrentHashMap<Triple<Int, Int, Int>, Int>()

    /** Fps reali per un video: se la risoluzione chiesta non c'è, vale la prima più piccola offerta. */
    fun videoFps(want: Int, width: Int, height: Int): Int = realFps.getOrPut(Triple(want, width, height)) {
        val steps = listOf(3840 to 2160, 1920 to 1080, 1280 to 720)
        val used = steps.firstOrNull { (w, h) -> w <= width && h <= height && offersVideo(w, h) }
        CameraChoices.videoFps(fps, want, if (used == null) 0L else minFrameNs(used.first, used.second))
    }

    fun videoRange(target: Int): Range<Int>? = CameraChoices.videoRange(fps, target)?.let { Range(it.low, it.high) }

    fun nightVideoRange(cap: Int): Range<Int>? = CameraChoices.nightVideoRange(fps, cap)?.let { Range(it.low, it.high) }

    /** La foto normale più grande che questo sensore offre nel formato chiesto. */
    fun photoSize(wide: Boolean): Size? {
        val sizes = try {
            streams?.getOutputSizes(ImageFormat.JPEG)?.map { CameraChoices.Dim(it.width, it.height) }.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        return CameraChoices.photoSize(sizes, wide)?.let { Size(it.w, it.h) }
    }

    companion object {
        private val known = HashMap<String, CameraFacts>()

        private val HDR_BY_CHOICE = listOf(DynamicRange.HDR10_PLUS_10_BIT, DynamicRange.HLG_10_BIT, DynamicRange.HDR10_10_BIT)

        fun hdrName(range: DynamicRange): String = when (range) {
            DynamicRange.HDR10_PLUS_10_BIT -> "HDR10+"
            DynamicRange.HDR10_10_BIT -> "HDR10"
            DynamicRange.HLG_10_BIT -> "HDR"
            DynamicRange.SDR -> "normale"
            else -> "HDR a 10 bit"
        }

        /** Modo antisfarfallio per questa fotocamera nel paese in cui si trova il telefono. Null = non toccare niente. */
        fun antiFlicker(context: Context, modes: IntArray?): Int? {
            val country = try {
                (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.networkCountryIso
            } catch (_: Exception) {
                null
            }
            return CameraChoices.antiFlicker(modes, country)
        }

        /**
         * La Notturna del telefono accetta un fuoco fermo? Interrogarla può voler dire avviare un altro programma: mai dal thread
         * principale, e mai mentre una sessione della Notturna nasce o muore.
         */
        fun nightTakesFocus(context: Context, cameraId: String): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            return try {
                val keys = context.getSystemService(CameraManager::class.java).getCameraExtensionCharacteristics(cameraId)
                    .getAvailableCaptureRequestKeys(CameraExtensionCharacteristics.EXTENSION_NIGHT)
                CaptureRequest.LENS_FOCUS_DISTANCE in keys && CaptureRequest.CONTROL_AF_MODE in keys
            } catch (_: Throwable) {
                false
            }
        }

        fun of(info: CameraInfo): CameraFacts? = try {
            val id = Camera2CameraInfo.from(info).cameraId
            synchronized(known) { known.getOrPut(id) { CameraFacts(info) } }
        } catch (_: Exception) {
            null
        }

        fun of(provider: ProcessCameraProvider, selector: CameraSelector): CameraFacts? = try {
            of(provider.getCameraInfo(selector))
        } catch (_: Exception) {
            null
        }
    }
}
