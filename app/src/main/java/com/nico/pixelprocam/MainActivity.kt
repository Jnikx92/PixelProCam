package com.nico.pixelprocam

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Gainmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.display.DisplayManager
import android.media.MediaActionSound
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraFilter
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionFilter
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.util.Consumer
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import com.nico.pixelprocam.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
open class MainActivity : AppCompatActivity(), SensorEventListener {

    private companion object {
        /** Cambio di modalità: l'ultima immagine resta almeno questo tempo. Come si scurisce e come se ne va sta in [ModeMatch.Veil]. */
        const val MODE_LEAST_MS = 90L
        /** La sua copia non è più larga di così, che è la misura delle immagini del mirino: più grande non direbbe niente di più. */
        const val COVER_WIDE = 1080
        /** Quanto si aspetta al massimo di sapere come mettere l'immagine nuova perché combaci con quella di prima. */
        const val MATCH_MS = 60L
        /** Cambiando fotocamera, quanto si aspetta al massimo che trovi luce e colori prima di farla vedere. */
        const val FLIP_LIGHT_MS = 220L
        /**
         * Due cambi di fila entro questo tempo: il secondo aspetta che barra, scritte e cornice siano arrivate. Riaprire la fotocamera ferma lo
         * schermo per qualche fotogramma, e in mezzo al movimento si vedrebbe; e se intanto ne arriva un terzo, si riapre una volta sola.
         */
        const val REOPEN_AGAIN_MS = 600L
        const val REOPEN_WAIT_MS = 260L
        /** Lato corto del mirino disegnato: vedi [fitViewfinder]. */
        const val VIEWFINDER_SIDE = 1080
        /**
         * Agganciare la Notturna del telefono ferma la schermata per uno o due decimi (95-218 ms sul Pixel 11 Pro XL), e CameraX lo può fare
         * solo lì. Prima si lascia finire tutto ciò che si muove, poi si aggancia: l'immagine si sta ancora scurendo, ma così piano che una
         * pausa non si vede.
         */
        const val SLOW_BIND_MS = 290L
        /** Fuori dall'app per più di così, tornarci è riaprirla. */
        const val REOPENED_MS = 180_000L
        /** Dopo quanto tempo senza toccare niente uno stile si toglie da solo. */
        const val STYLE_REST_MS = 30_000L
        /** Quanto si aspetta un video appena fermato, prima di riaprire la fotocamera in un'altra modalità. */
        const val CLOSING_MS = 1_500L
        /** Fotocamera frontale: quanto resta larga dopo l'ultimo zoom, e quanto in fretta l'immagine va dietro al dito (1/s). */
        const val FRONT_WIDE_MS = 900L
        /** Davanti: fin quanto si può ingrandire il campo largo senza che si veda sgranato. */
        const val FRONT_WIDE_MOST = 1.6f
        const val FRONT_GLIDE = 24.0
        /** Comparsa e scomparsa dei comandi sopra la barra zoom (Sfocato, Luce Notte). */
        const val CONTROLS_FADE_MS = 200L
        val TIMERS = listOf(0, 3, 5, 10)
        /** Il nome sulla targhetta quando la Macro è al lavoro, e fino a quale zoom ha senso: oltre c'è il teleobiettivo. */
        const val MACRO = "Macro"
        const val MACRO_MOST_ZOOM = 2.6f
        /** Mezza larghezza del vetro di uno stile rispetto all'immagine. */
        const val STYLE_PANE = 176f / 396f
        /** I social appena comparsi da soli: per questo tempo un tocco lì vale ancora per la riga di prima. */
        const val SOCIAL_SETTLES_MS = 700L
        /** Video Notturno: quanta luce in più alle ombre quando è buio del tutto. Zero sopra la metà della scala. */
        const val NIGHT_SHADOW_LIFT = 0.55f
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var haptics: HapticHelper
    private lateinit var rawCaptureHelper: RawCaptureHelper

    private var sensorManager: SensorManager? = null
    private var rotationVectorSensor: Sensor? = null
    private var accelerometer: Sensor? = null
    private val rotationMatrix = FloatArray(9)
    private var levelX: Float = 0f
    private var levelY: Float = 0f
    private var wasLevelAligned: Boolean = false

    private var insetTopPx: Int = 0
    private var insetBottomPx: Int = 0
    /** Fascia in fondo dove lo striscio in su è del telefono: ci si torna alla schermata principale. */
    private var insetGesturePx: Int = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    /** Le miniature e le ricerche nella galleria: in coda con le foto da rifinire, la seconda di due scatti compariva solo a prima finita. */
    private val galleryWorker = Executors.newSingleThreadExecutor { Thread(it, "galleria") }
    private val pendingPhotoJobs = AtomicInteger(0)

    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var camera: Camera? = null
    private var activePreview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null

    // Modalità principali e GCam
    private enum class PhotoMode(val label: String) {
        NIGHT("Notturna"),
        PORTRAIT("Ritratto"),
        STANDARD("Foto"),
        ADD_ME("Aggiungimi"),
        LONG_EXPOSURE("Lunga esp."),
        HDR("HDR+"),
        PRO("Pro")
    }

    private enum class VideoSubMode(val label: String) {
        STANDARD("Video"),
        NIGHT("Video Notturno"),
        PAN("Panoramica"),
        PRO("Pro")
    }

    private enum class VideoResolution(
        val shortLabel: String,
        val fullLabel: String,
        val supportedFps: List<Int>
    ) {
        FHD_1080P("1080p", "Full HD (1080p)", listOf(24, 30, 60)),
        UHD_4K("4K", "4K Ultra HD", listOf(24, 30, 60)),
        UHD_8K("8K", "8K Ultra HD", listOf(24, 30))
    }

    private enum class PhotoAspectRatio(val label: String) {
        RATIO_4_3("4:3"),
        RATIO_16_9("16:9")
    }

    private enum class RearSensorSlot(
        val shortLabel: String,
        val displayName: String,
        val defaultZoom: Float
    ) {
        AUTO("Auto", "Tutti e 3 i sensori", 1.0f),
        ULTRAWIDE("UW", "Ultra-grandangolare (.5x)", 0.5f),
        MAIN("1x", "Grandangolo principale (1x)", 1.0f),
        TELEPHOTO("5x", "Teleobiettivo (5x)", 5.0f),
        MACRO("Mac", "Macro dedicata (2 MP)", 1.0f)
    }

    private data class RearSensorInfo(
        val slot: RearSensorSlot,
        val physicalId: String,
        val openableCameraId: String?,
        val focalMm: Float,
        val focal35mmEq: Int,
        val opticalZoomRatio: Float,
        val aperture: Float?,
        val maxMegapixels: Int,
        val supportsOis: Boolean,
        val supportsAutofocus: Boolean,
        val minFocusDistance: Float,
        val supports4k60: Boolean,
        val supportedFpsRanges: List<Range<Int>>
    )

    private data class FrontSensorInfo(
        val cameraId: String,
        val focalMm: Float,
        val focal35mmEq: Int,
        val aperture: Float?,
        val maxMegapixels: Int,
        val supportsAutofocus: Boolean,
        val supportsOis: Boolean
    )

    private data class UltraHighResTarget(
        val openCameraId: String,
        val physicalCameraId: String?,
        val size: Size,
        val supportsHardwareUltraHdr: Boolean,
        val requiresMaxResPixelMode: Boolean,
        val slot: RearSensorSlot
    )

    private enum class GridMode(val label: String, val showGrid: Boolean, val showLevel: Boolean) {
        GRID_AND_LEVEL("Griglia e livella", true, true),
        GRID_ONLY("Griglia", true, false),
        LEVEL_ONLY("Livella", false, true),
        OFF("Nessuna", false, false);

        companion object {
            fun of(grid: Boolean, level: Boolean): GridMode = entries.first { it.showGrid == grid && it.showLevel == level }
        }
    }

    private enum class FlashMode(val label: String) {
        OFF("Flash: No"),
        AUTO("Flash: Auto"),
        ON("Flash: Sì"),
        TORCH("Torcia")
    }

    private enum class SocialTarget(val label: String, val packages: List<String>) {
        WHATSAPP("WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b")),
        INSTAGRAM("Instagram", listOf("com.instagram.android")),
        FACEBOOK("Facebook", listOf("com.facebook.katana", "com.facebook.lite")),
        TIKTOK("TikTok", listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go")),
        TELEGRAM("Telegram", listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")),
        ANY("Altre app", emptyList())
    }

    private enum class VolumeKeyAction(val label: String, val subtitle: String) {
        SHUTTER("Scatto", "Premi Volume + o - per scattare / registrare"),
        ZOOM("Zoom", "Volume + ingrandisce, Volume - riduce"),
        VOLUME("Volume", "Regola il volume di sistema")
    }

    private enum class NightSightQuickMode {
        OFF,
        AUTO,
        ON
    }

    private enum class LensColorHarmonyMode(val label: String, val subtitle: String) {
        OFF("No", "Colore nativo separato per ogni lente"),
        AUTO("Auto", "Uniforma UW / 1x / 5x / Front + ponte WB"),
        LOCK_VIDEO_WB("Blocco WB", "Uniforma lenti + blocco WB continuo in Video")
    }

    private var isVideoMode: Boolean = false
    private var currentPhotoMode: PhotoMode = PhotoMode.STANDARD
    private var currentVideoSubMode: VideoSubMode = VideoSubMode.STANDARD
    private var gridMode: GridMode = GridMode.OFF
    private var flashMode: FlashMode = FlashMode.OFF
    /** Le scelte di ogni modalità, dietro e davanti, e quella in cui si è adesso: vedi [enterSection]. */
    private val modeChoices = ModeChoices()
    private var section = ""
    private var volumeKeyAction: VolumeKeyAction = VolumeKeyAction.SHUTTER
    /** Il carosello degli stili è aperto. */
    private var isStylesPanelVisible: Boolean = false
    /** Uno stile è applicato a tutta l'immagine: la riga sotto dice qual è, e come cambiarlo o toglierlo. */
    private var styleApplied = false
    private var styleShadowsOffset: Int = 0
    private var nightSightQuickMode: NightSightQuickMode = NightSightQuickMode.AUTO
    // Notturna automatica: in Foto, al buio, lo scatto passa da solo per l'estensione Night Sight e poi torna indietro
    private var autoNightShotActive: Boolean = false
    private var autoNightStartedMs: Long = 0L

    private var videoResolution: VideoResolution = VideoResolution.UHD_4K
    private var videoFps: Int = 60
    /** Il Video Notturno ha la sua velocità: parte da 30, perché a 60 ogni posa prende metà della luce. */
    private var nightVideoFps: Int = 30
    private val wantedVideoFps: Int get() = if (isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT) nightVideoFps else videoFps
    private var hevcVideoEnabled: Boolean = false
    private val supportsHevc10Bit: Boolean get() = activeFacts?.video?.hdr?.isNotEmpty() == true
    private var portraitPhotoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
    private var photoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
    private var oneHandZoomEnabled: Boolean = true
    private var rawDngEnabled: Boolean = false
    private var currentSensorSupportsRaw: Boolean = false
    private var activeBoundCameraId: String? = null
    private var nightVideoEvBoostSteps: Int = 3
    private var isFrontCamera: Boolean = false
    private var activeExtensionMode: Int = ExtensionMode.NONE
    private var ultraHdrEnabled: Boolean = false
    private var supportsUltraHdr: Boolean = false
    private var activePhotoUsingUltraHdr: Boolean = false
    private var pixelShadowBoostEnabled: Boolean = false
    private val portraitSight by lazy { PortraitSightLink(applicationContext) { shotLog.event(it) } }
    private val portraitBokehEngine by lazy { PortraitBokehEngine(portraitSight) }
    /** Fuori dal Ritratto il riconoscimento, dopo un po', si spegne: il suo processo occupa memoria. */
    private val restSight = object : Runnable {
        override fun run() {
            when {
                !isVideoMode && currentPhotoMode == PhotoMode.PORTRAIT -> Unit
                pendingPhotoJobs.get() > 0 -> mainHandler.postDelayed(this, 10_000L)
                else -> portraitSight.close()
            }
        }
    }
    private var portraitBlurLevel: PortraitBokehEngine.BlurLevel = PortraitBokehEngine.BlurLevel.AUTO
    @Volatile private var lastPortraitFocusNormX: Float = 0.5f
    @Volatile private var lastPortraitFocusNormY: Float = 0.46f
    @Volatile private var lastPortraitFocusTimeMs: Long = 0L
    private var isAfAeLocked: Boolean = false
    private var continuousAutoFocusEnabled: Boolean = true
    private var isSettingsPanelVisible: Boolean = false
    private var sensorSupportsHighRes50Mp: Boolean = false
    private var rearHighRes50Mp: Boolean = false
    /** Davanti: foto alla misura più grande che il telefono concede alle app (fino ai 42 MP del sensore). */
    private var frontHighRes: Boolean = false
    /** Selfie salvati a specchio, come si vedono nel mirino. */
    private var mirrorSelfies: Boolean = false
    private var shutterSound: Boolean = false
    /** Come si chiama l'HDR della ripresa in corso ("HDR10+" o "HDR"); vuoto se il video è normale. */
    private var activeVideoHdr: String = ""
    private var smart50MpLowLightHdrPlus: Boolean = false
    @Volatile private var activeSensorHudTag: String = "1x"

    // Gestione completa dei 3 sensori posteriori del Pixel (Ultra-wide 0.5x, Principale 1x, Tele 5x)
    private var selectedRearSensor: RearSensorSlot = RearSensorSlot.AUTO
    // Le legge anche la fotocamera, a ogni fotogramma, dal suo thread
    private val discoveredRearSensors: MutableMap<RearSensorSlot, RearSensorInfo> = ConcurrentHashMap()
    private val physicalIdToSlot: MutableMap<String, RearSensorSlot> = ConcurrentHashMap()
    private var discoveredFrontSensor: FrontSensorInfo? = null
    private var activePixelLensProfile: Pixel11LensProfile = Pixel11LensCatalog.resolve(
        uwHasAutofocus = null,
        uwMaxMp = null,
        frontMaxMp = null,
        measuredUwZoomRatio = null
    )
    private var isBoundDirectlyToPhysicalSensor: Boolean = false
    private var directSensorOpticalFactor: Float = 1.0f
    private var activeAvailableFpsRanges: List<Range<Int>> = emptyList()
    /** ISO e tempo dell'ultimo fotogramma esposto dall'automatismo: base per calcolare il valore lasciato su Auto. */
    @Volatile private var meteredIso: Int = 100
    @Volatile private var meteredExposureNs: Long = 16_666_667L
    @Volatile private var meteredEvIndex: Int = 0
    /** Limiti dichiarati dalla fotocamera in uso, letti prima di agganciarla. */
    @Volatile private var activeFacts: CameraFacts? = null

    // Supporto intent fotocamera per app terze
    private var externalCaptureAction: String? = null
    private var externalOutputUri: Uri? = null

    private var orientationListener: OrientationEventListener? = null
    private var currentTargetRotation: Int = Surface.ROTATION_0

    // Capacità hardware del Pixel + Zoom ibrido fino a 120x
    private var minZoomRatio: Float = 0.5f
    /** Com'era l'ultima volta, di dietro: aprendo l'app la barra dello zoom ha subito i numeri giusti e non cambia forma. */
    private var rearMinZoom: Float = 0.5f
    private var maxHardwareZoomRatio: Float = 30.0f
    private val maxContinuousZoom: Float = 120.0f
    private var desiredZoomRatio: Float = 1.0f
    private var currentDigitalExtraScale: Float = 1.0f
    private var lastOpticalLensZone: Int = 1 // 0 = UW (<0.98), 1 = Main (0.98..4.95), 2 = Tele (>=4.95)

    private var isoRange: Range<Int> = Range(50, 3200)
    private var exposureTimeRange: Range<Long> = Range(100_000L, 1_000_000_000L)
    private var minFocusDistance: Float = 0f
    private var evRange: Range<Int> = Range(-12, 12)
    private var evStep: Float = 1f / 3f
    private var supportsOis: Boolean = false
    private var supportsPreviewStabilization: Boolean = false
    private var supportsZoomSettingsOverride: Boolean = false
    @Volatile private var activePhotoPreviewFpsRange: Range<Int>? = null
    @Volatile private var lastPreviewFrameUptimeNs: Long = 0L
    private var lastAppliedRenderMatrixValues: FloatArray? = null
    private var supportsHqAberration: Boolean = false
    private var supportsFastAberration: Boolean = false
    private var supportsHqShading: Boolean = false
    private var supportsFastShading: Boolean = false
    private var supportsHqHotPixel: Boolean = false
    private var supportsFastHotPixel: Boolean = false
    private var supportsHqTonemap: Boolean = false
    private var supportsFastTonemap: Boolean = false
    private var supportsHqDistortion: Boolean = false
    private var supportsFastDistortion: Boolean = false
    private var supportsHqNoiseReduction: Boolean = false
    private var supportsFastNoiseReduction: Boolean = false
    private var supportsHqEdge: Boolean = false
    private var supportsFastEdge: Boolean = false
    private var supportsEdgeOff: Boolean = false
    private var antiFlickerMode: Int? = null
    private var supportsAwbLock: Boolean = false
    private var opticalStabilizationEnabled: Boolean = true
    /** Stabilizzazione della sessione video in corso; null = nessuna. */
    private var steadyMode: Int? = null

    // Qualità Massima Foto/Video, Motore Uniformazione Colore Multi-Lente & Fluidità Low-Light Automatica
    private var maxMediaQualityEnabled: Boolean = true
    private var lensColorHarmonyMode: LensColorHarmonyMode = LensColorHarmonyMode.AUTO
    private val lensColorHarmonizer = LensColorHarmonizer()
    private val lowLightFluidityEngine = LowLightFluidityEngine()
    @Volatile private var activeVideoLockedFpsRange: Range<Int>? = null
    @Volatile private var activeVideoGlProcessor: AppleGradeSurfaceProcessor? = null
    @Volatile private var isVideoGlEffectActive: Boolean = false
    @Volatile private var isTransientAwbLockActive: Boolean = false
    private var lastAppliedColorSlot: LensColorHarmonizer.LensSlot? = null
    private var lastColorHarmonyRefreshMs: Long = 0L

    // Motore Zoom Continuo 120Hz stile iPhone (Choreographer VSync + Ponte GPU + Crossfade Ottico Seamless)
    @Volatile private var lastConfirmedHwZoom: Float = 1.0f
    @Volatile private var lastConfirmedPhysicalId: String? = null
    @Volatile private var isZoomSeamActive: Boolean = false
    @Volatile private var seamWaitingForPhysicalSwitch: Boolean = false
    private var seamBaseZoom: Float = 1.0f
    private var seamBaseScale: Float = 1.0f
    private var seamLastTriggerMs: Long = 0L
    private var seamBitmap: Bitmap? = null
    private var smoothZoomTarget: Float = 1.0f
    private var smoothZoomCurrent: Float = 1.0f
    private var isSmoothZoomLoopRunning: Boolean = false
    private var isUserActivelyScrubbingZoom: Boolean = false
    private var lastSmoothZoomFrameNs: Long = 0L

    // Motore fisico a molla analitica stile iOS / iPhone (UISpringTimingParameters) a 120Hz
    private class IosSpringInterpolator(
        private val damping: Float,
        private val angularFreq: Float
    ) : Interpolator {
        private val normEnd: Double = evalRaw(1.0).coerceAtLeast(0.0001)

        private fun evalRaw(t: Double): Double {
            val w = angularFreq.toDouble()
            val z = damping.toDouble()
            return if (z >= 0.999) {
                1.0 - exp(-w * t) * (1.0 + w * t)
            } else {
                val root = sqrt(1.0 - z * z)
                val wd = w * root
                1.0 - exp(-z * w * t) * (cos(wd * t) + (z / root) * sin(wd * t))
            }
        }

        override fun getInterpolation(input: Float): Float {
            if (input <= 0f) return 0f
            if (input >= 1f) return 1f
            return (evalRaw(input.toDouble()) / normEnd).toFloat()
        }
    }

    private var zoomAnimator: ValueAnimator? = null
    // Molla morbida iOS (pannelli, fogli, transizioni UI — zero scatti)
    private val iosInterpolator: Interpolator = IosSpringInterpolator(damping = 0.92f, angularFreq = 7.6f)
    // Molla lenta e vellutata dedicata alla rotazione Verticale <-> Orizzontale e ai numeri zoom
    private var lastDisplayRotation: Int = Surface.ROTATION_0
    // Molla tattile iOS (tasti, otturatore, pillole attive — micro-rimbalzo organico ~1.8%)
    private val iosSpringTactile: Interpolator = IosSpringInterpolator(damping = 0.78f, angularFreq = 8.2f)
    // Molla criticamente smorzata (zoom ottico e cambi fotocamera — zero overshoot, coda setosa)
    private val smoothZoomInterpolator: Interpolator = IosSpringInterpolator(damping = 1.00f, angularFreq = 7.8f)
    // Curve morbide di dissolvenza e uscita stile iPhone
    private val iosPressInInterpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1.0f)
    private val iosExitInterpolator = PathInterpolator(0.32f, 0.0f, 0.67f, 0.0f)
    private var currentFrontHwZoom: Float = -1f
    private var lastFrontZoomDispatchMs: Long = 0L
    private var lastRearZoomDispatchMs: Long = 0L
    private var lastSentRearHwZoom: Float = -1f
    // Mirino PiP + Stabilizzazione dello zoom >= 15x stile Google Camera
    private var isZoomMinimapVisible: Boolean = false
    private var isZoomMinimapExpanded: Boolean = false
    /**
     * Oltre 15x l'immagine si tiene un po' ferma da sola, e c'è la mano: un tocco la inchioda, un altro la libera. Non si accende
     * mai da sé e riparte sempre spenta, come nella Fotocamera Pixel (richiesta del 2/1/2027). Vedi [HoldStill].
     */
    private var isZoomStabilizationActive: Boolean = false
    private var handOn: Boolean = false
    /** Le misure del mirino, solo nell'app di prova: finiscono nella Diagnostica. */
    private var viewfinderLog: ViewfinderLog? = null
    private var lastBindMs = 0L
    private var videoProcessor: AppleGradeSurfaceProcessor? = null
    private var isSensorHighRate: Boolean = false
    private var motionThread: HandlerThread? = null
    /** I mirini che vogliono sapere come si muove il telefono. */
    @Volatile private var motionTracks: List<MotionTrack> = emptyList()
    private val motionFeed = object : SensorEventListener {
        private val turn = FloatArray(9)

        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(turn, event.values)
            for (track in motionTracks) track.add(event.timestamp, turn)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    private var hasValidOrientationMatrix: Boolean = false
    private val lastWorldLook = FloatArray(3) { if (it == 2) -1f else 0f }
    private val lastWorldRight = FloatArray(3) { if (it == 0) 1f else 0f }
    private val lastWorldUp = FloatArray(3) { if (it == 1) 1f else 0f }
    private val zoomMapRefLook = FloatArray(3) { if (it == 2) -1f else 0f }
    private val zoomMapRefRight = FloatArray(3) { if (it == 0) 1f else 0f }
    private val zoomMapRefUp = FloatArray(3) { if (it == 1) 1f else 0f }
    private var hasZoomMapRefOrientation: Boolean = false
    private var zoomMapRefBitmap: Bitmap? = null
    private var zoomMapRefRatio: Float = 5.0f
    private var lastZoomMapRefCaptureMs: Long = 0L
    private var zoomMapSmoothOffX: Float = 0f
    private var zoomMapSmoothOffY: Float = 0f
    private var liveMinimapFrameBitmap: Bitmap? = null
    private var isMinimapLiveFeedRunning: Boolean = false
    // Motore Dual-Stream Camera2 (Strada 1: stream fisico ampio reale nel PiP stile Google Camera)
    private var dualStreamController: DualStreamZoomController? = null
    // Mirino Foto a latenza compensata (ZoomSyncModel + ZoomSyncPreviewEffect)
    private var zoomSyncEnabled: Boolean = true
    @Volatile private var zoomSyncProcessor: ZoomSyncPreviewProcessor? = null
    private var zoomSyncFailedThisSession: Boolean = false
    /** Fotocamere ed elaborazioni (Notturna...) con cui il mirino fluido non è partito: lì si usa il classico, altrove no. */
    private val zoomSyncRefused = HashSet<Int>()
    private val zoomSyncKey: Int get() = activeExtensionMode * 2 + (if (isFrontCamera) 1 else 0)
    private var zoomSyncBoundMs: Long = 0L

    /** Se non va né dietro né davanti, senza elaborazioni del telefono, è il mirino fluido che qui non funziona. */
    private fun refuseFluidViewfinder() {
        zoomSyncRefused.add(zoomSyncKey)
        if (zoomSyncRefused.count { it / 2 == ExtensionMode.NONE } > 1) zoomSyncFailedThisSession = true
    }
    private var zoomSyncFramesAtBind: Long = 0L
    @Volatile private var isZoomSyncActive: Boolean = false

    /** Chi disegna il mirino e segue lo zoom per conto suo: la Foto o l'effetto dei video. Null = mirino classico. */
    private val zoomFollower: ZoomViewfinder?
        get() = when {
            !isZoomSyncActive || isDualStreamZoomActive -> null
            isVideoGlEffectActive -> activeVideoGlProcessor?.viewfinder?.takeIf { it.canFollow }
            else -> zoomSyncProcessor?.viewfinder
        }
    private var lastDesiredHwZoom: Float = 1.0f
    /** Ciò che il mirino deve mostrare: come sopra, più l'ingrandimento oltre il massimo della fotocamera. */
    private var lastViewfinderZoom: Float = 1.0f
    private var anticipatedLensTap: Boolean = false
    private var lensTapTargetRunnable: Runnable? = null
    // Che cosa il mirino ha imparato delle lenti: nei video l'inquadratura è diversa, quindi a parte
    private var lensMemory: String = ""
    private var lensMemoryVideo: String = ""
    /**
     * Miniatura oltre 15x con una seconda ripresa dal vivo. Richiede di chiudere e riaprire la fotocamera: il mirino si
     * ferma un attimo entrando e uscendo. Normalmente spenta: la miniatura la disegna il mirino con le immagini che ha.
     */
    private var secondCameraMiniature: Boolean = false
    private var needsRebindOnResume: Boolean = false
    /** L'app è stata nascosta: la fotocamera si è spenta. */
    private var cameraWasStopped: Boolean = false
    private var leftAtMs = 0L
    /**
     * Sessione semplice: solo mirino e foto o video, senza effetti GPU, fps forzati, stabilizzazione e Ultra HDR.
     * Si usa da sola quando quella completa non dà immagini. Vale per un aggancio soltanto: al successivo si riprova la
     * completa, e solo dopo due fallimenti resta la semplice finché l'app è aperta.
     */
    private var simpleSession: Boolean = false
    private var fullSessionFailures: Int = 0
    private var viewfinderCheck: Runnable? = null
    private var videoFramesAtBind: Long = 0L
    /** RAW o 50 MP in corso: la fotocamera è aperta direttamente, il mirino torna da solo alla fine. */
    private var directCaptureRunning: Boolean = false
    private var dualPhotoPending: Boolean = false
    // Fusione multi-scatto (BurstShots + BurstFusion) e registro tempi per la diagnostica
    private var burstFusionEnabled: Boolean = true
    private var activeBurst: BurstCapture? = null
    private val shotLog = ShotLog()
    /** Solo nell'app di prova: tutto ciò che succede, una riga per fatto, e il file dove si mette da parte (con il cavo si legge dal PC). */
    private val appDiary: AppDiary? by lazy { if (isTrial) AppDiary { SimpleDateFormat("dd/MM HH:mm:ss.SSS", Locale.US).format(Date()) } else null }
    private val diaryFile by lazy { DiaryFile(java.io.File(applicationContext.getExternalFilesDir(null) ?: applicationContext.filesDir, "registro.txt")) }
    /** Solo nelle versioni di prova: come cambia la luce mentre si registra. */
    private val filmLight: FilmLight? by lazy { if (isTrial) FilmLight() else null }
    @Volatile private var lastAfState: Int = CaptureResult.CONTROL_AF_STATE_INACTIVE
    @Volatile private var lastAeState: Int = CaptureResult.CONTROL_AE_STATE_INACTIVE
    @Volatile private var lastAwbState: Int = CaptureResult.CONTROL_AWB_STATE_INACTIVE
    /** La lente si sta spostando adesso per mettere a fuoco. */
    @Volatile private var lensMoving = false
    @Volatile private var lastTelemetryMs: Long = 0L
    /** Quando è arrivato il primo dato della fotocamera dopo l'aggancio. */
    @Volatile private var firstTelemetryMs: Long = 0L
    // Android 16: il telefono dice da solo se per questa scena conviene la notturna (0 = non lo sa)
    @Volatile private var nightIndicator: Int = 0
    @Volatile private var isDualStreamZoomActive: Boolean = false
    @Volatile private var dualStreamUnsupportedOnDevice: Boolean = false
    private var isDualStreamVideoRecording: Boolean = false
    private var dualVideoRecStartMs: Long = 0L
    private var dualStreamPendingEnterRunnable: Runnable? = null
    private var dualStreamPendingPhotoExtraCrop: Float = 1.0f
    private var dualStreamPendingPhotoStyleMatrix: ColorMatrix? = null
    /** Il mirino è coperto in attesa della fotocamera nuova: lo scopre [revealRunnable]. */
    private var waitingForReveal: Boolean = false
    private var transitionStartedMs: Long = 0L
    private var transitionMinReadyMs: Long = 0L
    private var pendingRebindRunnable: Runnable? = null
    // Immagini della fotocamera nuova arrivate davvero sullo schermo, vedi [viewfinderIsLive]
    private var textureBeforeBind: TextureView? = null
    private var boundAtMs: Long = 0L
    private var liveImages: Int = 0
    private var liveTs: Long = 0L
    private var liveSinceMs: Long = 0L
    /** Ingrandimento con cui parte la copertura del mirino: 1, salvo oltre lo zoom massimo con il mirino classico. */
    private var isOneHandZoomDragging: Boolean = false
    private var oneHandZoomMoved: Boolean = false

    // Gesti già imparati: finché uno non si è usato una volta, lo schermo lo suggerisce
    private var zoomPlusSlid: Boolean = false
    private var zoomPlusTaps: Int = 0

    // Video Rapido da modalità Foto (QuickTake: tieni premuto -> registra + scorri in avanti per zoom + lucchetto).
    // Spento per ora, come chiesto il 30/12/2026: tenendo premuto lo scatto la foto parte quando si alza il dito
    private val holdToRecord: Boolean = false
    @Volatile private var isQuickVideoRecording: Boolean = false
    @Volatile private var isQuickVideoLocked: Boolean = false
    @Volatile private var isQuickVideoRebindSession: Boolean = false
    @Volatile private var pendingStartQuickVideoAfterBind: Boolean = false
    @Volatile private var quickVideoPendingStopOnStart: Boolean = false
    private var quickHoldFingerDown: Boolean = false
    private var quickHoldTriggered: Boolean = false
    private var quickHoldStartRawX: Float = 0f
    private var quickHoldStartRawY: Float = 0f
    private var quickHoldCurrentRawX: Float = 0f
    private var quickHoldCurrentRawY: Float = 0f
    private var quickHoldZoomEngaged: Boolean = false
    private val quickLockHitRect = Rect()

    // Rete di sicurezza: se dopo il bind l'effetto GPU non disegna nulla, torna da solo al mirino classico
    private val zoomSyncWatchdogRunnable = object : Runnable {
        override fun run() {
            val processor = zoomSyncProcessor ?: return
            if (!isZoomSyncActive || processor.framesRendered != zoomSyncFramesAtBind) return
            // Finché la fotocamera non manda niente il mirino non ha colpa: telefono lento, o un'altra app che la sta
            // ancora lasciando. Rinunciare qui toglierebbe lo zoom fluido fino alla chiusura dell'app
            val now = SystemClock.elapsedRealtime()
            val sending = now - lastTelemetryMs < 700L
            if (!sending) firstTelemetryMs = 0L
            // In Notturna il telefono può non dire niente dei fotogrammi: allora conta solo il tempo
            val silent = activeExtensionMode != ExtensionMode.NONE && lastTelemetryMs < zoomSyncBoundMs
            val wait = if (silent) now - zoomSyncBoundMs < 4_500L
            else !sending || firstTelemetryMs == 0L || now - firstTelemetryMs < 2_400L
            if (isCapturing || wait) {
                mainHandler.postDelayed(this, 400L)
                return
            }
            shotLog.event("mirino fluido (${extensionLabel(activeExtensionMode)}): nessuna immagine disegnata, si passa a quello classico")
            refuseFluidViewfinder()
            bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        }
    }
    private val zoomSeamForceDissolveRunnable = Runnable { dissolveZoomSeamOverlay() }
    /** Zoom fermo da un po': la fotocamera frontale stringe davvero, e il dettaglio torna pieno. */
    private val tightenFront = Runnable {
        if (isFrontCamera && camera != null && zoomFollower != null && !isSmoothZoomLoopRunning && zoomAnimator?.isRunning != true) {
            settleCameraZoom(urgent = true)
        }
    }
    private val retuneZoomRunnable = Runnable { tuneZoomFollower() }
    /** Per le fotocamere che non dicono con quale zoom riprendono: vedi [zoomProbe]. */
    private val zoomSteps = ZoomSteps()
    private val releaseTransientAwbLockRunnable = Runnable {
        if (isTransientAwbLockActive) {
            isTransientAwbLockActive = false
            applyCamera2ProControls()
        }
    }
    private val refreshColorHarmonyPreviewRunnable = Runnable {
        applyLiveStylePreview()
    }
    private val applyLowLightControlsRunnable = Runnable {
        applyCamera2ProControls()
    }
    private val minimapLiveFeedRunnable = object : Runnable {
        override fun run() {
            if (!isMinimapLiveFeedRunning || !isZoomMinimapVisible || isFrontCamera || isDualStreamZoomActive) {
                isMinimapLiveFeedRunning = false
                return
            }
            pushLiveFrameToZoomMinimap()
            if (isMinimapLiveFeedRunning && isZoomMinimapVisible && !isDualStreamZoomActive) {
                mainHandler.postDelayed(this, 33L)
            }
        }
    }
    private val dualVideoTimerRunnable = object : Runnable {
        override fun run() {
            if (!isDualStreamVideoRecording) return
            showRecordedTime(((SystemClock.elapsedRealtime() - dualVideoRecStartMs) / 1000L).coerceAtLeast(0L))
            mainHandler.postDelayed(this, 500L)
        }
    }
    private val dualStreamOpenWatchdogRunnable = Runnable {
        if (!isDualStreamZoomActive && dualStreamController?.isOpening == true) {
            dualStreamUnsupportedOnDevice = true
            exitDualStreamZoomImmediate(rebindCameraX = true)
        } else if (binding.ivTransitionSnapshot.visibility == View.VISIBLE && isDualStreamZoomActive) {
            hideCrispHandoffSnapshot()
        }
    }
    private val smoothZoomFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isSmoothZoomLoopRunning) return
            stepSmoothZoomFrame(frameTimeNanos)
            if (isSmoothZoomLoopRunning) {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }
    private val quickVideoLongPressRunnable = Runnable {
        if (!quickHoldFingerDown || isVideoMode || isCapturing ||
            activeRecording != null || isDualStreamVideoRecording
        ) {
            return@Runnable
        }
        quickHoldTriggered = true
        quickHoldZoomEngaged = false
        quickHoldStartRawX = quickHoldCurrentRawX
        quickHoldStartRawY = quickHoldCurrentRawY
        startQuickVideoFromHold()
    }
    private val hideQuickLockAfterLockRunnable = Runnable {
        hideQuickVideoLockPill()
    }
    /** Scopre il mirino appena c'è l'immagine nuova: né prima, o si vedrebbe nero, né dopo. */
    private val revealRunnable = object : Runnable {
        override fun run() {
            if (!waitingForReveal) return
            val now = SystemClock.elapsedRealtime()
            val opening = pendingRebindRunnable != null || directCaptureRunning
            // Se la fotocamera tarda si resta sull'immagine di prima: scoprendo senza aver disegnato niente si vedrebbe nero
            val live = viewfinderIsLive(now)
            val ready = live || waitedEnough(now, max(transitionStartedMs, boundAtMs), if (liveImages == 0) 6_000L else 2_600L)
            if (!opening && now >= transitionMinReadyMs && ready) matchThenReveal(live)
            else mainHandler.postDelayed(this, 12L)
        }
    }
    private val autoHideShareDockRunnable = Runnable { setQuickShareDockVisible(false) }
    private val autoRefocusRunnable = Runnable { triggerCenterAutoFocus() }
    /** La fotocamera resta accesa quanto la schermata, e se serve il tempo di finire lo scatto. */
    private val cameraStay by lazy { CameraStay(this, mainHandler) { isCapturing && activeCountdown == null } }
    private val teleAutoRefocusRunnable = Runnable { triggerCenterAutoFocus() }

    // Stato UI
    private var timerSeconds: Int = 0
    private var isShareDockVisible: Boolean = false
    @Volatile private var isCapturing: Boolean = false
        set(value) {
            field = value
            refreshScreen()
        }
    private var activeCountdown: CountDownTimer? = null

    // Parametri manuali Pro (null = Auto)
    private var manualIso: Int? = null
    private var manualShutterNs: Long? = null
    private var manualFocusDist: Float? = null
    /** Notturna su "Paesaggio": al buio la ricerca automatica sbaglia spesso, e per ciò che è lontano il fuoco giusto si sa già. */
    private var nightFar = false
    private val farFocus: Boolean get() = nightFar && !isVideoMode && currentPhotoMode == PhotoMode.NIGHT && nightFocusOffered()
    /** Dove sta fermo il fuoco: messo a mano, o all'infinito per il paesaggio. Null = ci pensa la fotocamera. */
    private val heldFocus: Float? get() = manualFocusDist ?: if (farFocus) 0f else null
    private var evCompensation: Int = 0
    private var wbModeIndex: Int = 0

    @Volatile private var lastAutoIso: Int = 100
    @Volatile private var lastAutoExposureNs: Long = 10_000_000L

    // Stato transizione zoom fluido stile Google Camera + pillola bianca scorrevole nella capsula
    // Curva reattiva a zero pausa iniziale (parte subito a t=0 senza ease-in morto e chiude morbida su 12-16 frame)
    // Solo dove il mirino non può calcolare la curva da sé (estensioni di Google, oltre lo zoom massimo dell'hardware)
    private val fallbackZoomInterpolator = PathInterpolator(0.30f, 0.0f, 0.22f, 1.0f)
    private var isPresetTapTransition: Boolean = false
    private var presetTapTargetDisplayZoom: Float? = null

    // Media recente per condivisione 1-tap + sincronizzazione automatica rullino (anche dopo eliminazione in Google Foto)
    @Volatile private var lastSavedUri: Uri? = null
    @Volatile private var lastSavedMimeType: String = "image/jpeg"
    /**
     * La foto appena scattata, che si sta ancora rifinendo. In galleria c'è già, quindi la miniatura apre subito lei e non quella di
     * prima; per condividerla si aspetta che sia finita.
     */
    @Volatile private var freshPhoto: Uri? = null
    private var shareWhenReady: SocialTarget? = null
    private var mediaStoreObserverRegistered: Boolean = false
    private val refreshGalleryDebouncedRunnable = Runnable { verifyOrRefreshLastSavedMedia() }
    private val mediaStoreObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            if (isCapturing || activeRecording != null) return
            mainHandler.removeCallbacks(refreshGalleryDebouncedRunnable)
            mainHandler.postDelayed(refreshGalleryDebouncedRunnable, 260L)
        }
    }

    private val shutterValuesNs = longArrayOf(
        250_000L,        // 1/4000
        500_000L,        // 1/2000
        1_000_000L,      // 1/1000
        2_000_000L,      // 1/500
        4_000_000L,      // 1/250
        8_000_000L,      // 1/125
        16_666_667L,     // 1/60
        33_333_333L,     // 1/30
        66_666_667L,     // 1/15
        125_000_000L,    // 1/8
        250_000_000L,    // 1/4
        500_000_000L,    // 1/2
        1_000_000_000L,  // 1s
        2_000_000_000L,  // 2s
        4_000_000_000L   // 4s
    )

    private val wbModes = listOf(
        Pair("Auto", CaptureRequest.CONTROL_AWB_MODE_AUTO),
        Pair("Sole", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
        Pair("Nuvole", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
        Pair("Calda", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
        Pair("Fredda", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
        Pair("Ombra", CaptureRequest.CONTROL_AWB_MODE_SHADE)
    )

    private lateinit var scaleGestureDetector: ScaleGestureDetector

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onCameraPermissionGranted()
        } else {
            binding.permissionOverlay.visibility = View.VISIBLE
            cameraPermissionRefused = true
        }
    }

    private var cameraPermissionRefused = false
    private var cameraStartRequested = false

    /** Può arrivare due volte (risposta alla domanda e rientro nell'app): la fotocamera si avvia una volta sola. */
    private fun onCameraPermissionGranted() {
        binding.permissionOverlay.visibility = View.GONE
        if (!cameraStartRequested) initCameraX()
    }

    /** Dopo due rifiuti Android non mostra più la domanda: il pulsante apre la pagina dell'app nelle Impostazioni. */
    private fun askCameraPermission() {
        if (cameraPermissionRefused && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            try {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            } catch (_: Exception) {
            }
        }
        requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private var audioPermissionAsked = false

    private val requestAudioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Con o senza audio si riparte dalla strada normale, che sa anche se si è oltre 15x
        if (activeRecording == null && !isDualStreamVideoRecording) toggleVideoRecording()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isTrial) {
            CloseNotes.listen(this)
            CloseNotes.story = ownStory
            step("aperta" + if (savedInstanceState != null) " di nuovo" else "")
            shotLog.tell = { kind, text -> appDiary?.note(kind, text) }
        }
        // La fotocamera comincia a svegliarsi mentre si prepara la schermata, non dopo
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            ProcessCameraProvider.getInstance(this)
        }
        if (intent?.action == MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE) {
            openedOnLock = true
            setShowWhenLocked(true)
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // In 16:9 e nei video l'immagine arriva in cima, anche attorno al foro della fotocamera
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        onBackPressedDispatcher.addCallback(this, closePanelOnBack)
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.registerDisplayListener(displayFlipListener, mainHandler)
        haptics = HapticHelper(this)
        rawCaptureHelper = RawCaptureHelper(this)
        // Con calma, a fotocamera già partita: non serve a chi vuole scattare
        binding.root.postDelayed({ SeasonIcon.plan(applicationContext) }, 3_000L)
        mainHandler.postDelayed(warmGlass, 2_400L)
        guardFusion()
        mainHandler.postDelayed(warmFusion, 6_000L)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        rotationVectorSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        currentTargetRotation = getCurrentDisplayRotation()
        lastDisplayRotation = currentTargetRotation
        loadSavedPreferences()
        if (isTrial) viewfinderLog = ViewfinderLog({ SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) }) { Log.i("GcamPro", it); appDiary?.note("mirino", it.replaceFirst(Regex("^[0-9:]{8} "), "")) }

        handleIncomingIntent(intent)
        setupScreen()
        placeBeforeDrawing()
        applySystemBarInsets()
        setupOrientationListener()
        setupUiListeners()
        setupTouchGestures()
        binding.gridOverlay.showGrid = gridMode.showGrid
        binding.gridOverlay.showLevel = gridMode.showLevel
        refreshNow()
        findLastPhoto()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            binding.permissionOverlay.visibility = View.GONE
            initCameraX()
        } else {
            binding.permissionOverlay.visibility = View.VISIBLE
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun <T : Enum<T>> parseSavedEnum(raw: String?, values: Array<T>, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return values.firstOrNull { it.name == raw } ?: fallback
    }

    private fun loadSavedPreferences() {
        val prefs = getSharedPreferences("gcampro_prefs", Context.MODE_PRIVATE)

        // Foto & qualità
        rearHighRes50Mp = prefs.getBoolean("rear_high_res_50mp", false)
        val migratedRatio43 = prefs.getBoolean("photo_ratio_43_default_v595", false)
        if (!migratedRatio43) {
            portraitPhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
            prefs.edit()
                .putBoolean("photo_ratio_43_default_v595", true)
                .putString("photo_aspect_ratio", PhotoAspectRatio.RATIO_4_3.name)
                .putString("portrait_photo_aspect_ratio", PhotoAspectRatio.RATIO_4_3.name)
                .putString("landscape_photo_aspect_ratio", PhotoAspectRatio.RATIO_4_3.name)
                .apply()
        } else {
            val legacyRatio = prefs.getString("photo_aspect_ratio", null)
            portraitPhotoAspectRatio = parseSavedEnum(
                prefs.getString("portrait_photo_aspect_ratio", legacyRatio),
                PhotoAspectRatio.values(),
                PhotoAspectRatio.RATIO_4_3
            )
        }
        photoAspectRatio = portraitPhotoAspectRatio
        rawDngEnabled = prefs.getBoolean("raw_dng_enabled", false)
        ultraHdrEnabled = prefs.getBoolean("ultra_hdr_enabled", false)
        pixelShadowBoostEnabled = prefs.getBoolean("pixel_shadow_boost_enabled", false)
        portraitBlurLevel = parseSavedEnum(
            prefs.getString("portrait_blur_level", null),
            PortraitBokehEngine.BlurLevel.values(),
            PortraitBokehEngine.BlurLevel.AUTO
        )

        // Video: 4K a 60 f/s. Con la 6.22 ci si torna una volta anche se prima si era scelto altro (richiesta del 1/1/2027)
        if (!prefs.getBoolean("video_4k60_v622", false)) {
            prefs.edit().putBoolean("video_4k60_v622", true)
                .putString("video_resolution", VideoResolution.UHD_4K.name).putInt("video_fps", 60).apply()
        }
        videoResolution = parseSavedEnum(
            prefs.getString("video_resolution", null),
            VideoResolution.values(),
            VideoResolution.UHD_4K
        )
        if (videoResolution == VideoResolution.UHD_8K) videoResolution = VideoResolution.UHD_4K
        val savedFps = prefs.getInt("video_fps", 60)
        videoFps = if (savedFps in videoResolution.supportedFps) {
            savedFps
        } else if (60 in videoResolution.supportedFps) {
            60
        } else {
            videoResolution.supportedFps.last()
        }
        nightVideoFps = prefs.getInt("night_video_fps", 30).takeIf { it in VideoResolution.UHD_4K.supportedFps } ?: 30
        hevcVideoEnabled = prefs.getBoolean("hevc_video_enabled", false)
        nightVideoEvBoostSteps = prefs.getInt("night_video_ev_steps", 3).let {
            if (it in listOf(0, 3, 6)) it else 3
        }

        // Controlli rapidi (nell'ingranaggio)
        val savedFlash = parseSavedEnum(
            prefs.getString("flash_mode", null),
            FlashMode.values(),
            FlashMode.OFF
        )
        // Evita di accendere la torcia involontariamente all'avvio dell'app
        flashMode = if (savedFlash == FlashMode.TORCH) FlashMode.OFF else savedFlash
        timerSeconds = prefs.getInt("timer_seconds", 0).let {
            if (it in TIMERS) it else 0
        }
        gridMode = parseSavedEnum(
            prefs.getString("grid_mode", null),
            GridMode.values(),
            GridMode.OFF
        )

        // Stili fotografici e regolazioni fini: all'avvio sempre puliti su Originale (nessun preset salvato/attivo)
        currentLook = Look.ORIGINAL
        styleShadowsOffset = 0
        if (prefs.contains("photo_style") || prefs.contains("style_brightness") ||
            prefs.contains("style_shadows") || prefs.contains("style_contrast") ||
            prefs.contains("style_saturation") || prefs.contains("style_warmth")
        ) {
            prefs.edit()
                .remove("photo_style")
                .remove("style_brightness")
                .remove("style_shadows")
                .remove("style_contrast")
                .remove("style_saturation")
                .remove("style_warmth")
                .apply()
        }

        // Sensore, hardware, interfaccia e comandi
        oneHandZoomEnabled = prefs.getBoolean("one_hand_zoom_enabled", true)
        zoomPlusSlid = prefs.getBoolean("learned_zoom_slide", false)
        mirrorSelfies = prefs.getBoolean("mirror_selfies", false)
        shutterSound = prefs.getBoolean("shutter_sound", false)
        frontHighRes = prefs.getBoolean("front_high_res", false)
        haptics.enabled = prefs.getBoolean("haptics_enabled", true)
        volumeKeyAction = parseSavedEnum(
            prefs.getString("volume_key_action", null),
            VolumeKeyAction.values(),
            VolumeKeyAction.SHUTTER
        )
        isZoomMinimapExpanded = prefs.getBoolean("zoom_minimap_expanded", false)
        // Non hanno più una voce nelle impostazioni: sono sempre al loro valore migliore
        selectedRearSensor = RearSensorSlot.AUTO
        continuousAutoFocusEnabled = true
        smart50MpLowLightHdrPlus = true
        opticalStabilizationEnabled = true
        maxMediaQualityEnabled = true
        lensColorHarmonyMode = LensColorHarmonyMode.AUTO
        // La chiave la scrive solo il collaudo: sui telefoni emulati la scheda grafica finta è troppo lenta
        zoomSyncEnabled = prefs.getBoolean("collaudo_zoom_fluido", true)
        ignoreFrontLamp = prefs.getBoolean("collaudo_senza_lampada", false)
        if (prefs.getBoolean("collaudo_stili_pazienti", false)) styleRestMs = 600_000L
        secondCameraMiniature = false
        burstFusionEnabled = true
        // Android può portare queste impostazioni su un telefono nuovo: le misure delle lenti di quello vecchio lì non valgono
        val samePhone = prefs.getString("phone", Build.MODEL) == Build.MODEL
        lensMemory = if (samePhone) prefs.getString("lens_memory_photo", null).orEmpty() else ""
        rearMinZoom = prefs.getFloat("rear_min_zoom", 0.5f).takeIf { samePhone && it in 0.3f..1f } ?: 0.5f
        minZoomRatio = rearMinZoom
        lensMemoryVideo = if (samePhone) prefs.getString("lens_memory_video", null).orEmpty() else ""
        nightTakesFocus = prefs.getString("night_focus", null) == Build.FINGERPRINT
        prefs.getString("refused_4k", null)?.split('|')?.let { if (it.first() == Build.FINGERPRINT) refused4k.addAll(it.drop(1)) }
        modeChoices.restore(prefs.getString("mode_choices", null).orEmpty())
        enterSection()
    }

    private fun savePreferences() {
        val prefs = getSharedPreferences("gcampro_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("rear_high_res_50mp", rearHighRes50Mp)
            .putString("photo_aspect_ratio", portraitPhotoAspectRatio.name)
            .putString("portrait_photo_aspect_ratio", portraitPhotoAspectRatio.name)
            .putBoolean("raw_dng_enabled", rawDngEnabled)
            .putBoolean("ultra_hdr_enabled", ultraHdrEnabled)
            .putBoolean("pixel_shadow_boost_enabled", pixelShadowBoostEnabled)
            .putString("portrait_blur_level", portraitBlurLevel.name)
            .putString("video_resolution", videoResolution.name)
            .putInt("video_fps", videoFps)
            .putInt("night_video_fps", nightVideoFps)
            .putBoolean("hevc_video_enabled", hevcVideoEnabled)
            .putInt("night_video_ev_steps", nightVideoEvBoostSteps)
            .putString("flash_mode", (if (flashMode == FlashMode.TORCH) FlashMode.OFF else flashMode).name)
            .putInt("timer_seconds", timerSeconds)
            .putString("refused_4k", (listOf(Build.FINGERPRINT) + refused4k).joinToString("|"))
            .putString("mode_choices", modeChoices.apply { if (section.isNotEmpty()) this[section] = choicesNow() }.save(FlashMode.TORCH.ordinal))
            .putString("grid_mode", gridMode.name)
            .remove("photo_style")
            .remove("style_brightness")
            .remove("style_shadows")
            .remove("style_contrast")
            .remove("style_saturation")
            .remove("style_warmth")
            .putBoolean("one_hand_zoom_enabled", oneHandZoomEnabled)
            .remove("learned_settings_pull")
            .putBoolean("learned_zoom_slide", zoomPlusSlid)
            .remove("settings_handle_calls")
            .putBoolean("mirror_selfies", mirrorSelfies)
            .putBoolean("shutter_sound", shutterSound)
            .putBoolean("front_high_res", frontHighRes)
            .putBoolean("haptics_enabled", haptics.enabled)
            .putString("volume_key_action", volumeKeyAction.name)
            .putBoolean("zoom_minimap_expanded", isZoomMinimapExpanded)
            .remove("hand_on")
            .remove("lens_memory")
            .putString("lens_memory_photo", lensMemory)
            .putFloat("rear_min_zoom", rearMinZoom)
            .putString("phone", Build.MODEL)
            .putString("lens_memory_video", lensMemoryVideo)
            .apply()
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        val action = incoming?.action ?: return
        when (action) {
            MediaStore.ACTION_IMAGE_CAPTURE -> {
                externalCaptureAction = action
                externalOutputUri = IntentCompat.getParcelableExtra(incoming, MediaStore.EXTRA_OUTPUT, Uri::class.java)
                isVideoMode = false
            }
            MediaStore.ACTION_VIDEO_CAPTURE -> {
                externalCaptureAction = action
                externalOutputUri = IntentCompat.getParcelableExtra(incoming, MediaStore.EXTRA_OUTPUT, Uri::class.java)
                isVideoMode = true
            }
            MediaStore.INTENT_ACTION_VIDEO_CAMERA -> {
                isVideoMode = true
            }
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE -> {
                isVideoMode = false
            }
        }
        if (isVideoMode) flashMode = FlashMode.OFF
    }

    /**
     * L'app è già aperta e la si chiama ancora: dall'icona, con il tasto di accensione, da un'altra app. Si riusa questa schermata, con
     * lo zoom e la modalità che ha, e se sopra c'era la galleria se ne va. Prima l'icona riapriva l'ultima foto guardata, e chiamandola
     * in due modi diversi Android ne metteva una seconda copia sopra.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        step("richiamata")
        if (externalCaptureAction != null || isRecordingNow || isCapturing) return
        when (intent.action) {
            MediaStore.INTENT_ACTION_VIDEO_CAMERA -> goToVideo()
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA -> goToPhoto()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    @Suppress("DEPRECATION")
    private fun currentDisplay(): android.view.Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay

    private fun getCurrentDisplayRotation(): Int = currentDisplay()?.rotation ?: Surface.ROTATION_0

    private fun isSystemAutoRotateEnabled(): Boolean {
        return try {
            Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        } catch (_: Exception) {
            false
        }
    }

    private fun surfaceRotationToDeg(rot: Int): Int = when (rot) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun normalizeAngleDelta(deg: Float): Float {
        var d = ((deg + 180f) % 360f + 360f) % 360f - 180f
        if (d <= -180f) d += 360f
        return d
    }

    private fun setupOrientationListener() {
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val physRotation = when {
                    orientation >= 315 || orientation < 45 -> Surface.ROTATION_0
                    orientation in 45..134 -> Surface.ROTATION_270
                    orientation in 135..224 -> Surface.ROTATION_180
                    else -> Surface.ROTATION_90
                }
                if (physRotation != currentTargetRotation) {
                    currentTargetRotation = physRotation
                    appDiary?.note("telefono", "girato di ${surfaceRotationToDeg(physRotation)} gradi")
                    val dispRot = getCurrentDisplayRotation()
                    activePreview?.setTargetRotation(dispRot)
                    imageCapture?.setTargetRotation(physRotation)
                    videoCapture?.setTargetRotation(physRotation)

                    turnIcons(physRotation)
                }
            }
        }
    }

    /**
     * Girando il telefono da un lato orizzontale all'altro (180°) Android non chiama onConfigurationChanged: foto e
     * mirino oltre 15x resterebbero capovolti.
     */
    private val displayFlipListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            followDisplayFlip()
            // Fino ad Android 14 l'avviso può arrivare prima che lo schermo dica di essersi girato: si riguarda poco dopo
            mainHandler.removeCallbacks(displayFlipCheck)
            mainHandler.postDelayed(displayFlipCheck, 400L)
        }
    }

    private val displayFlipCheck = Runnable { followDisplayFlip() }

    private fun followDisplayFlip() {
        if (isDestroyed) return
        val rotation = getCurrentDisplayRotation()
        if ((rotation - lastDisplayRotation + 4) % 4 != 2) return
        lastDisplayRotation = rotation
        currentTargetRotation = rotation
        activePreview?.setTargetRotation(rotation)
        imageCapture?.setTargetRotation(rotation)
        videoCapture?.setTargetRotation(rotation)
        if (isDualStreamZoomActive) dualStreamController?.updateDisplayRotation(rotation)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // La schermata resta sempre verticale: qui cambiano solo misura della finestra, schermo (i pieghevoli) e colori del telefono
        dressScreen()
        refreshScreen()
        FullPace.ask(window, currentDisplay())
        ViewCompat.requestApplyInsets(binding.rootLayout)
    }

    /** Quanto passa da quando l'app si apre, o torna davanti, alla prima immagine dal vivo: si legge nella Diagnostica. */
    private var openedAtMs = 0L
    private var openedTs = 0L
    private val openingWatch = object : Runnable {
        override fun run() {
            val ts = findPreviewTextureView(binding.previewView)?.surfaceTexture?.timestamp ?: 0L
            val ms = SystemClock.elapsedRealtime() - openedAtMs
            if (ts != 0L && ts != openedTs) step("prima immagine dopo $ms ms")
            else if (ms < 10_000L) mainHandler.postDelayed(this, 16L)
        }
    }

    /** [since]: il momento da cui si conta, l'avvio dell'app se è appena partita. */
    private fun watchOpening(since: Long) {
        if (!isTrial) return
        openedAtMs = since
        openedTs = findPreviewTextureView(binding.previewView)?.surfaceTexture?.timestamp ?: 0L
        mainHandler.removeCallbacks(openingWatch)
        mainHandler.post(openingWatch)
    }

    override fun onStart() {
        super.onStart()
        registerMediaStoreObserver()
        // A ogni apertura la Macro riparte da Auto; un salto in galleria e ritorno non è un'apertura
        if (leftAtMs > 0L && SystemClock.elapsedRealtime() - leftAtMs > REOPENED_MS) {
            macroChoice = MacroChoice.AUTO
            modeChoices.resetMacro(MacroChoice.AUTO.ordinal)
            macroWatch.reset()
        }
    }

    override fun onStop() {
        unregisterMediaStoreObserver()
        cameraWasStopped = true
        leftAtMs = SystemClock.elapsedRealtime()
        dropHand()
        super.onStop()
        step("in secondo piano")
        mainHandler.removeCallbacks(keepDiary)
        appDiary?.let { diaryFile.save(it.take()) }
        if (isTrial && SystemClock.elapsedRealtime() - storyKeptMs > 3_000L) {
            storyKeptMs = SystemClock.elapsedRealtime()
            val story = sessionStory()
            runPhotoJob { CloseNotes.keep(applicationContext, story) }
        }
        // A schermo spento sopra il blocco non deve restare niente
        if (onLockScreen) leaveLock()
    }

    /** Aperta sopra il blocco, e non si vede più. */
    protected open fun leaveLock() = finish()

    override fun onResume() {
        super.onResume()
        // Permesso concesso dalle Impostazioni: Android non avvisa, lo si scopre solo rientrando
        if (binding.permissionOverlay.visibility == View.VISIBLE &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            onCameraPermissionGranted()
        } else if (cameraProvider == null && !cameraStartRequested &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            // L'ultima volta non era partita
            initCameraX()
        }
        orientationListener?.enable()
        dressScreen()
        FullPace.ask(window, currentDisplay())
        screenPace?.start()
        if (isTrial) {
            appDiary?.note("passo", "davanti")
            mainHandler.removeCallbacks(keepDiary)
            mainHandler.post(keepDiary)
        }
        if (cameraProvider != null && (needsRebindOnResume || viewfinderWasTaken())) {
            bindCameraUseCases(animateTransition = false)
        } else {
            // Al rientro un'altra app potrebbe tenersi ancora la fotocamera: si controlla anche qui
            camera?.let { watchViewfinder(it) }
            if (cameraWasStopped) restoreCameraAfterReturn()
        }
        if (cameraWasStopped) watchOpening(SystemClock.elapsedRealtime())
        else if (openedAtMs == 0L) {
            val started = android.os.Process.getStartElapsedRealtime()
            watchOpening(if (SystemClock.elapsedRealtime() - started < 5_000L) started else SystemClock.elapsedRealtime())
        }
        cameraWasStopped = false
        needsRebindOnResume = false
        registerOrientationSensor(highRate = isZoomMinimapVisible)
        startMotionFeed()
        verifyOrRefreshLastSavedMedia()
        syncStage(animate = false)
        refreshScreen()
        restStyleAfterReturn()
    }

    /**
     * Uscendo dall'app la fotocamera si spegne, e CameraX dimentica zoom, esposizione e torcia: al rientro ripartiva da
     * 1x, con il mirino sgranato e le foto più larghe di ciò che si vedeva. Qui le si ridà tutto.
     */
    private fun restoreCameraAfterReturn() {
        val bound = camera ?: return
        if (isDualStreamZoomActive || dualStreamController?.isOpening == true || directCaptureRunning) return
        zoomFollower?.restart()
        zoomSyncBoundMs = SystemClock.elapsedRealtime()
        mainHandler.removeCallbacks(zoomProbe)
        mainHandler.postDelayed(zoomProbe, 300L)
        tuneZoomFollower()
        sendZoomAfterStart()
        applyCamera2ProControls()
        bound.cameraControl.enableTorch(flashMode == FlashMode.TORCH)
    }

    /** La fotocamera è appena partita, e parte sempre da 1x: le si chiede lo zoom che c'era. */
    private fun sendZoomAfterStart() = applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false)

    /**
     * True se al rientro la fotocamera va riagganciata. Succede quando un'altra app (es. WhatsApp) apre GcamPro per una
     * foto, perché la fotocamera è una sola per tutte le schermate, uscendo mentre si era oltre 15x, oppure durante un
     * video rapido: quella sessione non ha lo scatto e l'otturatore resterebbe muto.
     */
    private fun viewfinderWasTaken(): Boolean {
        val provider = cameraProvider ?: return false
        if (isDualStreamZoomActive || dualStreamController?.isOpening == true || directCaptureRunning) return false
        val preview = activePreview ?: return true
        val shutterMissing = when {
            isVideoMode -> videoCapture == null
            else -> imageCapture == null
        }
        return shutterMissing || !provider.isBound(preview)
    }

    override fun onPause() {
        keepLensMemory()
        savePreferences()
        cancelCountdown()
        dimScreen()
        cancelActiveZoomTransition(resetPreviewScale = true)
        mainHandler.removeCallbacks(zoomSyncWatchdogRunnable)
        mainHandler.removeCallbacks(openingWatch)
        mainHandler.removeCallbacks(restStyle)
        mainHandler.removeCallbacks(zoomProbe)
        if (autoNightShotActive) {
            autoNightShotActive = false
            mainHandler.removeCallbacks(autoNightCaptureRunnable)
            isCapturing = false
            needsRebindOnResume = true
        }
        mainHandler.removeCallbacks(zoomMeasured)
        numberMotion.stop()
        screenPace?.stop()
        mainHandler.removeCallbacks(quickVideoLongPressRunnable)
        mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
        quickHoldFingerDown = false
        quickHoldTriggered = false
        isQuickVideoRecording = false
        isQuickVideoLocked = false
        pendingStartQuickVideoAfterBind = false
        quickVideoPendingStopOnStart = false
        isQuickVideoRebindSession = false
        binding.zoomBar.dragging = false
        isOneHandZoomDragging = false
        glassHeld = false
        setQuickShareDockVisible(false)
        hideFocus()
        // Uscendo a metà di un cambio di modalità la fotocamera è ancora quella di prima: la si riapre al rientro
        if (pendingRebindRunnable != null) needsRebindOnResume = true
        pendingRebindRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRebindRunnable = null
        mainHandler.removeCallbacks(revealRunnable)
        waitingForReveal = false
        matching = false
        revealTurn++
        binding.zoomBar.passing = false
        endPassage()
        binding.ivTransitionSnapshot.animate().cancel()
        clearTransitionSnapshot()
        stopSmoothZoomLoop()
        clearZoomSeamOverlayImmediate()
        mainHandler.removeCallbacks(teleAutoRefocusRunnable)
        mainHandler.removeCallbacks(releaseTransientAwbLockRunnable)
        mainHandler.removeCallbacks(refreshColorHarmonyPreviewRunnable)
        mainHandler.removeCallbacks(applyLowLightControlsRunnable)
        stopMinimapLiveFeed()
        exitDualStreamZoomImmediate(rebindCameraX = false)
        isTransientAwbLockActive = false
        // Uscendo durante un filmato, o mentre si chiude, al rientro si riparte da un registratore nuovo: vedi [recordingWatch]
        if (activeRecording != null || isClosingVideo) needsRebindOnResume = true
        stopRecording()
        orientationListener?.disable()
        sensorManager?.unregisterListener(this)
        isSensorHighRate = false
        stopMotionFeed()
        super.onPause()
    }

    override fun onDestroy() {
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(displayFlipListener)
        clearZoomMapReference()
        exitDualStreamZoomImmediate(rebindCameraX = false)
        try {
            // Solo i propri: unbindAll() spegnerebbe il mirino di un'altra schermata di GcamPro già in primo piano
            val own = listOfNotNull(activePreview, imageCapture, videoCapture)
            if (own.isNotEmpty()) cameraProvider?.unbind(*own.toTypedArray())
        } catch (_: Exception) {
        }
        releaseActiveVideoGlEffect()
        isZoomSyncActive = false
        zoomSyncProcessor?.release()
        zoomSyncProcessor = null
        videoProcessor?.release()
        videoProcessor = null
        portraitSight.close()
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        matchWorker.shutdown()
        galleryWorker.shutdown()
        if (CloseNotes.story === ownStory) CloseNotes.story = null
        cameraSounds?.release()
        cameraSounds = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event?.repeatCount == 0) appDiary?.note("tasto", KeyEvent.keyCodeToString(keyCode))
        if (binding.permissionOverlay.visibility == View.VISIBLE) {
            return super.onKeyDown(keyCode, event)
        }
        when (keyCode) {
            KeyEvent.KEYCODE_CAMERA -> {
                if (event == null || event.repeatCount == 0) {
                    triggerPrimaryShutter()
                }
                return true
            }
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                when (volumeKeyAction) {
                    VolumeKeyAction.SHUTTER -> {
                        if (event == null || event.repeatCount == 0) {
                            triggerPrimaryShutter()
                        }
                        return true
                    }
                    VolumeKeyAction.ZOOM -> {
                        val zoomIn = (keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                        stepZoomWithVolumeKey(zoomIn)
                        return true
                    }
                    VolumeKeyAction.VOLUME -> {
                        return super.onKeyDown(keyCode, event)
                    }
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (binding.permissionOverlay.visibility == View.VISIBLE) {
            return super.onKeyUp(keyCode, event)
        }
        when (keyCode) {
            KeyEvent.KEYCODE_CAMERA -> return true
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (volumeKeyAction != VolumeKeyAction.VOLUME) {
                    return true
                }
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun triggerPrimaryShutter() {
        keepStyle()
        shotAtMs = SystemClock.elapsedRealtime()
        val shutter = binding.btnShutter
        if (isQuickVideoRecording) {
            haptics.confirm(shutter)
            stopQuickVideoRecording()
            return
        }
        // Un secondo tocco durante il conto alla rovescia lo annulla
        if (activeCountdown != null) {
            haptics.tick(shutter)
            cancelCountdown()
            return
        }
        finishPendingRebind()
        if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning) {
            flushSmoothZoomForCapture()
        }
        closeSocial()
        setSettingsPanelVisible(false)
        if (isVideoMode) {
            haptics.confirm(shutter)
            if (activeRecording == null) {
                // Lo stile che si ha davanti finisce nel filmato: registrando il carosello non c'è, lo si applica
                if (isStylesPanelVisible) applyStyle(binding.viewfinderContent.width / dens / 2f, binding.viewfinderContent.height / dens / 2f)
                setManualVisible(false)
                hideFocus()
            }
            toggleVideoRecording()
            refreshScreen()
        } else {
            haptics.shutter(shutter)
            // Un secondo tocco mentre si raccolgono gli scatti extra vince: ci si tiene quelli già presi
            activeBurst?.let { if (it.canInterrupt) it.cancel() }
            if (isCapturing) return
            if (timerSeconds > 0) {
                startTimerAndCapture()
            } else {
                capturePhoto()
            }
        }
    }

    private fun stepZoomWithVolumeKey(zoomIn: Boolean) {
        val factor = if (zoomIn) 1.18f else (1f / 1.18f)
        val minAllowed = getEffectiveMinDisplayZoom()
        val maxAllowed = getEffectiveMaxDisplayZoom()
        val baseZ = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
        val nextZoom = (baseZ * factor).coerceIn(minAllowed, maxAllowed)
        if (abs(nextZoom - baseZ) < 0.005f) return
        setSmoothZoomTarget(nextZoom, isScrubbing = false)
        haptics.tick(binding.previewView)
        if (continuousAutoFocusEnabled && heldFocus == null && !isAfAeLocked) {
            scheduleAutoRefocus(280L)
        }
    }

    /**
     * Movimenti del telefono per il mirino, duecento volte al secondo: servono a sapere quando si muove in fretta, e allora le
     * immagini vanno dritte sullo schermo. Arrivano su un thread loro: la schermata, anche occupata, non li ritarda.
     */
    private fun startMotionFeed() {
        val sensors = sensorManager ?: return
        if (motionThread != null) return
        // Senza bussola: vicino al metallo e alle calamite quella dà scatti che non sono movimenti
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: rotationVectorSensor ?: return
        val thread = HandlerThread("GcamPro-Movimento", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        motionThread = thread
        try {
            sensors.registerListener(motionFeed, sensor, 5_000, Handler(thread.looper))
        } catch (_: Exception) {
            stopMotionFeed()
        }
    }

    private fun stopMotionFeed() {
        sensorManager?.unregisterListener(motionFeed)
        motionThread?.quitSafely()
        motionThread = null
    }

    private fun registerOrientationSensor(highRate: Boolean) {
        val mgr = sensorManager ?: return
        val sensor = rotationVectorSensor ?: accelerometer ?: return
        mgr.unregisterListener(this)
        isSensorHighRate = highRate
        val delay = if (highRate) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_UI
        mgr.registerListener(this, sensor, delay)
    }

    // Livella elettronica + tracciamento 3D giroscopico per Mirino Zoom PiP >= 15x
    override fun onSensorChanged(event: SensorEvent) {
        val trackZoomMap = !isFrontCamera && (isZoomMinimapVisible || desiredZoomRatio >= 3.5f)
        if (!gridMode.showLevel && !trackZoomMap) return

        val gx: Float
        val gy: Float
        val dispRot = getCurrentDisplayRotation()
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                gx = rotationMatrix[6]
                gy = rotationMatrix[7]

                // Estrae gli assi 3D reali della fotocamera posteriore nel sistema mondo (zero gimbal lock)
                val lx = -rotationMatrix[2]
                val ly = -rotationMatrix[5]
                val lz = -rotationMatrix[8]
                val rx: Float
                val ry: Float
                val rz: Float
                val ux: Float
                val uy: Float
                val uz: Float
                when (dispRot) {
                    Surface.ROTATION_90 -> {
                        rx = -rotationMatrix[1]; ry = -rotationMatrix[4]; rz = -rotationMatrix[7]
                        ux = rotationMatrix[0]; uy = rotationMatrix[3]; uz = rotationMatrix[6]
                    }
                    Surface.ROTATION_180 -> {
                        rx = -rotationMatrix[0]; ry = -rotationMatrix[3]; rz = -rotationMatrix[6]
                        ux = -rotationMatrix[1]; uy = -rotationMatrix[4]; uz = -rotationMatrix[7]
                    }
                    Surface.ROTATION_270 -> {
                        rx = rotationMatrix[1]; ry = rotationMatrix[4]; rz = rotationMatrix[7]
                        ux = -rotationMatrix[0]; uy = -rotationMatrix[3]; uz = -rotationMatrix[6]
                    }
                    else -> {
                        rx = rotationMatrix[0]; ry = rotationMatrix[3]; rz = rotationMatrix[6]
                        ux = rotationMatrix[1]; uy = rotationMatrix[4]; uz = rotationMatrix[7]
                    }
                }
                lastWorldLook[0] = lx; lastWorldLook[1] = ly; lastWorldLook[2] = lz
                lastWorldRight[0] = rx; lastWorldRight[1] = ry; lastWorldRight[2] = rz
                lastWorldUp[0] = ux; lastWorldUp[1] = uy; lastWorldUp[2] = uz
                hasValidOrientationMatrix = true

                if (isZoomMinimapVisible && !isFrontCamera && hasZoomMapRefOrientation) {
                    val dotLook = (lx * zoomMapRefLook[0] + ly * zoomMapRefLook[1] + lz * zoomMapRefLook[2])
                        .coerceIn(-1f, 1f)
                    val dotRight = lx * zoomMapRefRight[0] + ly * zoomMapRefRight[1] + lz * zoomMapRefRight[2]
                    val dotUp = lx * zoomMapRefUp[0] + ly * zoomMapRefUp[1] + lz * zoomMapRefUp[2]

                    val deltaHorizRad = atan2(dotRight.toDouble(), dotLook.toDouble()).toFloat()
                    val deltaVertRad = atan2(dotUp.toDouble(), dotLook.toDouble()).toFloat()

                    // FOV ottico reale 24mm-eq (distingue 16:9 Video/Foto da 4:3 Foto per scorrimento PiP 1:1)
                    val isWide16x9 = isVideoMode || photoAspectRatio == PhotoAspectRatio.RATIO_16_9
                    val baseFovHRad = if (isWide16x9) 0.70f else 0.92f
                    val baseFovVRad = 1.18f
                    val minimapFovZoom = binding.zoomMinimapView.displayFovZoom.coerceAtLeast(1.0f)
                    val refFovH = (baseFovHRad / minimapFovZoom).coerceAtLeast(0.03f)
                    val refFovV = (baseFovVRad / minimapFovZoom).coerceAtLeast(0.03f)

                    val targetOffX = (deltaHorizRad / refFovH).coerceIn(-1.5f, 1.5f)
                    val targetOffY = (-deltaVertRad / refFovV).coerceIn(-1.5f, 1.5f)
                    zoomMapSmoothOffX = zoomMapSmoothOffX * 0.54f + targetOffX * 0.46f
                    zoomMapSmoothOffY = zoomMapSmoothOffY * 0.54f + targetOffY * 0.46f

                    binding.zoomMinimapView.setOrientationOffset(zoomMapSmoothOffX, zoomMapSmoothOffY)
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                gx = event.values[0]
                gy = event.values[1]
            }
            else -> return
        }

        if (!gridMode.showLevel) return

        // Rimappa il vettore di gravità rispetto alla rotazione reale dello schermo
        val sx: Float
        val sy: Float
        when (dispRot) {
            Surface.ROTATION_90 -> {
                sx = -gy
                sy = gx
            }
            Surface.ROTATION_180 -> {
                sx = -gx
                sy = -gy
            }
            Surface.ROTATION_270 -> {
                sx = gy
                sy = -gx
            }
            else -> {
                sx = gx
                sy = gy
            }
        }

        // Si addolcisce la direzione, non l'angolo: così non c'è salto passando dal dritto al capovolto
        levelX += (sx - levelX) * 0.18f
        levelY += (sy - levelY) * 0.18f
        val strength = sqrt(levelX * levelX + levelY * levelY)
        val whole = if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) 9.81f else 1f
        // Con il telefono rivolto in basso o in alto non c'è un orizzonte
        val roll = if (strength < whole * 0.35f) Float.NaN else -Math.toDegrees(atan2(levelX.toDouble(), levelY.toDouble())).toFloat()
        binding.gridOverlay.rollAngleDegrees = roll
        val aligned = binding.gridOverlay.isLevel
        if (aligned && !wasLevelAligned) haptics.tick()
        wasLevelAligned = aligned
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // Pressione morbida stile iPhone: compressione fluida (60ms) + ritorno elastico a molla (280ms)
    private fun pulseTapAnimation(view: View) {
        val dipScale = if (view.id == R.id.btnShutter) 0.89f else 0.93f
        view.animate().cancel()
        view.animate()
            .scaleX(dipScale)
            .scaleY(dipScale)
            .setDuration(60L)
            .setInterpolator(iosPressInInterpolator)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(280L)
                    .setInterpolator(iosSpringTactile)
                    .start()
            }
            .start()
    }

    private fun initCameraX() {
        cameraStartRequested = true
        if (zoomSyncEnabled && zoomSyncProcessor == null) {
            zoomSyncProcessor = ZoomSyncPreviewProcessor().also { it.viewfinder.log = viewfinderLog; it.viewfinder.shrink = ::fitViewfinder; it.viewfinder.pace = workPace(); it.viewfinder.warmUp() }
        }
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                discoverRearSensors(provider)
                // Le estensioni (Notturna, HDR+) dipendono da un servizio del produttore: se tarda, il mirino parte lo stesso
                var viewfinderStarted = false
                fun startViewfinder() {
                    if (viewfinderStarted || isDestroyed) return
                    viewfinderStarted = true
                    bindCameraUseCases(animateTransition = false)
                }
                // Nei video e in Ritratto non servono: non si aspettano affatto
                if (isVideoMode || currentPhotoMode == PhotoMode.PORTRAIT) startViewfinder()
                else mainHandler.postDelayed({ startViewfinder() }, 1_000L)
                val extFuture = ExtensionsManager.getInstanceAsync(this, provider)
                extFuture.addListener({
                    extensionsManager = try {
                        extFuture.get()
                    } catch (_: Exception) {
                        null
                    }
                    if (!viewfinderStarted) {
                        startViewfinder()
                    } else if (!isDestroyed && activeRecording == null && !isCapturing &&
                        resolveExtensionForCurrentPhotoMode() != activeExtensionMode
                    ) {
                        bindCameraUseCases(animateTransition = false)
                    }
                }, ContextCompat.getMainExecutor(this))
            } catch (e: Exception) {
                // Al prossimo rientro ci si riprova: vedi onResume
                cameraStartRequested = false
                shotLog.event("avvio fallito: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
                notice("La fotocamera non si avvia: chiudi le altre app e riprova", 6_000L)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun discoverRearSensors(provider: ProcessCameraProvider) {
        discoveredRearSensors.clear()
        physicalIdToSlot.clear()
        discoveredFrontSensor = null

        val camManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val openableRearIds = mutableSetOf<String>()
        val logicalRearIds = mutableSetOf<String>()
        var logicalRearMinZoom: Float? = null

        for (camInfo in provider.availableCameraInfos) {
            try {
                val c2Info = Camera2CameraInfo.from(camInfo)
                val camId = c2Info.cameraId
                val facing = c2Info.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                if (facing == CameraMetadata.LENS_FACING_BACK) {
                    openableRearIds.add(camId)
                    val caps = c2Info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                        ?: IntArray(0)
                    if (caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) {
                        logicalRearIds.add(camId)
                        val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                        } else {
                            null
                        }
                        val zMin = zoomRange?.lower ?: camInfo.zoomState.value?.minZoomRatio
                        if (zMin != null && zMin in 0.45f..0.78f) {
                            logicalRearMinZoom = if (logicalRearMinZoom == null) zMin else min(logicalRearMinZoom!!, zMin)
                        }
                    }
                } else if (facing == CameraMetadata.LENS_FACING_FRONT && discoveredFrontSensor == null) {
                    val chars = camManager.getCameraCharacteristics(camId)
                    val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 2.7f
                    val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    val eqMm = Pixel11LensCatalog.compute35mmEquivalentMm(focal, sensorSize)
                    val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull()
                    val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
                    val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                    val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
                    val hasAf = minFocus > 0.05f && afModes.any { it != CameraMetadata.CONTROL_AF_MODE_OFF }

                    val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    val stdSizes = streamMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                    val hiResSizes = streamMap?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                    val maxResSizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                            ?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                    } else {
                        emptyList()
                    }
                    val maxPx = (stdSizes + hiResSizes + maxResSizes)
                        .maxOfOrNull { it.width.toLong() * it.height.toLong() } ?: 10_500_000L
                    val maxMp = (maxPx / 1_000_000.0).roundToInt().coerceAtLeast(1)

                    discoveredFrontSensor = FrontSensorInfo(
                        cameraId = camId,
                        focalMm = focal,
                        focal35mmEq = eqMm,
                        aperture = aperture,
                        maxMegapixels = maxMp,
                        supportsAutofocus = hasAf,
                        supportsOis = oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
                    )
                }
            } catch (_: Exception) {
            }
        }

        // Raccogli tutti gli ID fisici posteriori (sia standalone apribili, sia sub-sensori del multi-camera logico,
        // sia eventuali sensori ausiliari esposti da OxygenOS/OnePlus tramite cameraIdList)
        val candidateIds = linkedSetOf<String>()
        for (id in openableRearIds) {
            if (id !in logicalRearIds) {
                candidateIds.add(id)
            }
            try {
                val chars = camManager.getCameraCharacteristics(id)
                for (physId in chars.physicalCameraIds) {
                    try {
                        val pChars = camManager.getCameraCharacteristics(physId)
                        if (pChars.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK) {
                            candidateIds.add(physId)
                        }
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Scansiona cameraIdList per trovare lenti ausiliarie posteriori (es. OnePlus 13R UW/Tele JN5 e Ace 5 UW/Macro 2 MP)
        // con try/catch per singolo ID: evita che un ID vendor protetto su OxygenOS 16 interrompa la scansione.
        val systemIds = try { camManager.cameraIdList } catch (_: Exception) { emptyArray() }
        for (sysId in systemIds) {
            if (sysId in candidateIds || sysId in logicalRearIds) continue
            try {
                val chars = camManager.getCameraCharacteristics(sysId)
                if (chars.get(CameraCharacteristics.LENS_FACING) != CameraMetadata.LENS_FACING_BACK) continue
                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                if (caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) {
                    for (physId in chars.physicalCameraIds) {
                        try {
                            val pChars = camManager.getCameraCharacteristics(physId)
                            if (pChars.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK) {
                                candidateIds.add(physId)
                            }
                        } catch (_: Exception) {
                        }
                    }
                    continue
                }
                if (caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) {
                    candidateIds.add(sysId)
                }
            } catch (_: Exception) {
            }
        }

        // Su dispositivi Xiaomi / HyperOS (es. Xiaomi 13T Pro MediaTek Dimensity 9200+), gli ID fisici ausiliari
        // (UW OV13B / Tele 2x OV50D) possono essere nascosti da cameraIdList ma interrogabili direttamente via ID numerico.
        val mfgBrandLower = "${Build.MANUFACTURER.orEmpty()} ${Build.BRAND.orEmpty()}".lowercase(Locale.US)
        if (mfgBrandLower.contains("xiaomi") || mfgBrandLower.contains("redmi") || mfgBrandLower.contains("poco")) {
            val xiaomiAuxIds = arrayOf("2", "3", "4", "5", "20", "21", "22")
            for (auxId in xiaomiAuxIds) {
                if (auxId in candidateIds || auxId in logicalRearIds) continue
                try {
                    val chars = camManager.getCameraCharacteristics(auxId)
                    if (chars.get(CameraCharacteristics.LENS_FACING) != CameraMetadata.LENS_FACING_BACK) continue
                    val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                    if (caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) continue
                    if (caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) {
                        candidateIds.add(auxId)
                    }
                } catch (_: Exception) {
                }
            }
        }

        // Fallback se tutti gli ID sono logici senza physicalCameraIds esposti
        if (candidateIds.isEmpty()) {
            candidateIds.addAll(openableRearIds)
        }

        data class RawSensor(
            val id: String,
            val openableId: String?,
            val focalMm: Float,
            val focal35mmEq: Int,
            val aperture: Float?,
            val maxMp: Int,
            val supportsOis: Boolean,
            val supportsAf: Boolean,
            val minFocusDist: Float,
            val supports4k60: Boolean,
            val fpsRanges: List<Range<Int>>
        )

        val rawList = mutableListOf<RawSensor>()
        for (id in candidateIds) {
            try {
                val chars = camManager.getCameraCharacteristics(id)
                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val focal = focals?.firstOrNull() ?: continue
                val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val eqMm = Pixel11LensCatalog.compute35mmEquivalentMm(focal, sensorSize)
                val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull()
                val fps = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
                val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
                val hasOis = oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
                val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
                val hasAf = minFocus > 0.05f && afModes.any { it != CameraMetadata.CONTROL_AF_MODE_OFF }
                val has60Fps = fps.any { it.upper >= 60 }

                val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val stdSizes = streamMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                val hiResSizes = streamMap?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                val maxResSizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                        ?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                } else {
                    emptyList()
                }
                val maxPx = (stdSizes + hiResSizes + maxResSizes)
                    .maxOfOrNull { it.width.toLong() * it.height.toLong() } ?: 12_000_000L
                val maxMp = (maxPx / 1_000_000.0).roundToInt().coerceAtLeast(1)

                val openable = if (id in openableRearIds) id else null
                rawList.add(
                    RawSensor(
                        id = id,
                        openableId = openable,
                        focalMm = focal,
                        focal35mmEq = eqMm,
                        aperture = aperture,
                        maxMp = maxMp,
                        supportsOis = hasOis,
                        supportsAf = hasAf,
                        minFocusDist = minFocus,
                        supports4k60 = has60Fps,
                        fpsRanges = fps
                    )
                )
            } catch (_: Exception) {
            }
        }

        // Separa eventuali moduli macro/ausiliari <= 4 MP (es. 2 MP Macro del OnePlus Ace 5) PRIMA di smistare UW/Main/Tele:
        // evita che la 2 MP Macro venga scambiata per un Teleobiettivo o un Ultra-grandangolo!
        val hasPrimaryPool = rawList.any { it.maxMp >= 8 }
        val macroRawPool = if (hasPrimaryPool) rawList.filter { it.maxMp in 1..4 } else emptyList()
        val imagingRawPool = if (hasPrimaryPool) rawList.filter { it.maxMp >= 5 } else rawList

        // Deduplica e ordina per focale equivalente 35mm (es. ~13-16mm UW < ~24mm Principale < ~47-106mm Tele 2x/5x)
        val distinctByFocal = imagingRawPool
            .sortedWith(compareBy<RawSensor> { it.focal35mmEq }.thenBy { it.focalMm })
            .fold(mutableListOf<RawSensor>()) { acc, item ->
                val dupIdx = acc.indexOfFirst {
                    abs(it.focal35mmEq - item.focal35mmEq) <= 3 && abs(it.focalMm - item.focalMm) < 0.7f
                }
                if (dupIdx < 0) {
                    acc.add(item)
                } else if (acc[dupIdx].openableId == null && item.openableId != null) {
                    acc[dupIdx] = item
                }
                acc
            }

        val assignedRaw = mutableMapOf<RearSensorSlot, RawSensor>()
        when {
            distinctByFocal.size >= 3 -> {
                assignedRaw[RearSensorSlot.ULTRAWIDE] = distinctByFocal.first()
                val middleCandidates = distinctByFocal.subList(1, distinctByFocal.size - 1)
                assignedRaw[RearSensorSlot.MAIN] = middleCandidates.minByOrNull { abs(it.focal35mmEq - 24) } ?: distinctByFocal[1]
                assignedRaw[RearSensorSlot.TELEPHOTO] = distinctByFocal.last()
            }
            distinctByFocal.size == 2 -> {
                if (distinctByFocal[0].focal35mmEq <= 19) {
                    assignedRaw[RearSensorSlot.ULTRAWIDE] = distinctByFocal[0]
                    assignedRaw[RearSensorSlot.MAIN] = distinctByFocal[1]
                } else {
                    assignedRaw[RearSensorSlot.MAIN] = distinctByFocal[0]
                    assignedRaw[RearSensorSlot.TELEPHOTO] = distinctByFocal[1]
                }
            }
            distinctByFocal.size == 1 -> {
                assignedRaw[RearSensorSlot.MAIN] = distinctByFocal[0]
            }
        }

        // Selezione eventuale sensore Macro dedicato (es. 2 MP Macro su OnePlus Ace 5 / FW 13R)
        val macroRaw = macroRawPool
            .sortedWith(
                compareByDescending<RawSensor> { it.openableId != null }
                    .thenByDescending { it.maxMp == 2 }
                    .thenBy { it.supportsOis }
                    .thenByDescending { it.maxMp }
            )
            .firstOrNull()
        if (macroRaw != null) {
            assignedRaw[RearSensorSlot.MACRO] = macroRaw
        }

        val uwRaw = assignedRaw[RearSensorSlot.ULTRAWIDE]
        val mainRaw = assignedRaw[RearSensorSlot.MAIN]
        val teleRaw = assignedRaw[RearSensorSlot.TELEPHOTO]
        val estimatedUwRatio = logicalRearMinZoom ?: if (uwRaw != null && mainRaw != null && mainRaw.focal35mmEq > 0) {
            (uwRaw.focal35mmEq.toFloat() / mainRaw.focal35mmEq.toFloat()).coerceIn(0.48f, 0.70f)
        } else {
            null
        }

        activePixelLensProfile = Pixel11LensCatalog.resolve(
            uwHasAutofocus = uwRaw?.supportsAf,
            uwMaxMp = uwRaw?.maxMp,
            frontMaxMp = discoveredFrontSensor?.maxMegapixels,
            measuredUwZoomRatio = estimatedUwRatio,
            hasTelephotoSensor = teleRaw != null,
            hasUwSensor = uwRaw != null,
            hasDedicatedMacroSensor = macroRaw != null,
            teleMaxMp = teleRaw?.maxMp
        )
        lensColorHarmonizer.setCalibrationPreset(
            when (activePixelLensProfile.family) {
                Pixel11DeviceFamily.PIXEL_8A -> LensColorHarmonizer.CalibrationPreset.PIXEL_8A
                Pixel11DeviceFamily.ONEPLUS_13R -> LensColorHarmonizer.CalibrationPreset.ONEPLUS_13R
                Pixel11DeviceFamily.ONEPLUS_ACE_5 -> LensColorHarmonizer.CalibrationPreset.ONEPLUS_ACE_5
                Pixel11DeviceFamily.XIAOMI_13T_PRO -> LensColorHarmonizer.CalibrationPreset.XIAOMI_13T_PRO
                else -> LensColorHarmonizer.CalibrationPreset.PIXEL_PERISCOPE
            }
        )

        fun register(slot: RearSensorSlot, s: RawSensor) {
            val profileSpec = when (slot) {
                RearSensorSlot.ULTRAWIDE -> activePixelLensProfile.ultrawide
                RearSensorSlot.TELEPHOTO -> activePixelLensProfile.telephoto ?: activePixelLensProfile.wide
                RearSensorSlot.MACRO -> activePixelLensProfile.macroSpec
                else -> activePixelLensProfile.wide
            }
            val calibratedRatio = when (slot) {
                RearSensorSlot.ULTRAWIDE -> activePixelLensProfile.ultrawide.nominalZoom
                RearSensorSlot.MAIN -> 1.0f
                RearSensorSlot.MACRO -> 1.0f
                RearSensorSlot.TELEPHOTO -> {
                    if (activePixelLensProfile.family != Pixel11DeviceFamily.AUTO_HARDWARE && profileSpec != null) {
                        profileSpec.nominalZoom
                    } else {
                        val eqRatio = if (mainRaw != null && mainRaw.focal35mmEq > 0) {
                            s.focal35mmEq.toFloat() / mainRaw.focal35mmEq.toFloat()
                        } else {
                            profileSpec?.nominalZoom ?: 5.0f
                        }
                        when {
                            eqRatio in 1.75f..2.5f -> 2.0f
                            eqRatio in 2.6f..3.6f -> 3.0f
                            eqRatio in 4.0f..6.0f -> 5.0f
                            else -> profileSpec?.nominalZoom ?: 5.0f
                        }
                    }
                }
                RearSensorSlot.AUTO -> 1.0f
            }
            val effective4k60 = when {
                slot == RearSensorSlot.MACRO -> false
                slot == RearSensorSlot.ULTRAWIDE && activePixelLensProfile.ultrawide.maxVideoFps < 60 -> false
                slot == RearSensorSlot.TELEPHOTO && (activePixelLensProfile.telephoto?.maxVideoFps ?: 60) < 60 -> false
                else -> s.supports4k60
            }
            val resolvedMaxMp = if (slot == RearSensorSlot.MACRO) {
                s.maxMp
            } else {
                max(s.maxMp, if (activePixelLensProfile.family != Pixel11DeviceFamily.AUTO_HARDWARE && profileSpec != null) profileSpec.maxMegapixels else s.maxMp)
            }
            val resolvedOis = if (slot == RearSensorSlot.MACRO) {
                s.supportsOis
            } else {
                s.supportsOis || (activePixelLensProfile.family != Pixel11DeviceFamily.AUTO_HARDWARE && (profileSpec?.hasOis == true))
            }
            discoveredRearSensors[slot] = RearSensorInfo(
                slot = slot,
                physicalId = s.id,
                openableCameraId = s.openableId,
                focalMm = s.focalMm,
                focal35mmEq = s.focal35mmEq,
                opticalZoomRatio = calibratedRatio,
                aperture = s.aperture ?: profileSpec?.aperture,
                maxMegapixels = resolvedMaxMp,
                supportsOis = resolvedOis,
                supportsAutofocus = s.supportsAf,
                minFocusDistance = s.minFocusDist,
                supports4k60 = effective4k60,
                supportedFpsRanges = s.fpsRanges
            )
            physicalIdToSlot[s.id] = slot
        }

        for ((slot, raw) in assignedRaw) {
            register(slot, raw)
        }

        // Mappa eventuali duplicati di ID fisico sullo slot corretto (escludendo moduli aux <= 4 MP)
        for (raw in rawList) {
            if (raw.id !in physicalIdToSlot) {
                if (hasPrimaryPool && raw.maxMp in 1..4) {
                    if (macroRaw != null) physicalIdToSlot[raw.id] = RearSensorSlot.MACRO
                    continue
                }
                val nearest = discoveredRearSensors.values
                    .filter { it.slot != RearSensorSlot.MACRO }
                    .minByOrNull { abs(it.focal35mmEq - raw.focal35mmEq) }
                if (nearest != null) {
                    physicalIdToSlot[raw.id] = nearest.slot
                }
            }
        }

        if (selectedRearSensor == RearSensorSlot.TELEPHOTO && !hasPhysicalTelephoto()) {
            selectedRearSensor = RearSensorSlot.AUTO
        }
        if (selectedRearSensor == RearSensorSlot.MACRO &&
            discoveredRearSensors[RearSensorSlot.MACRO]?.openableCameraId == null
        ) {
            selectedRearSensor = RearSensorSlot.AUTO
        }
    }

    private fun getUltrawideOpticalZoom(): Float {
        if (minZoomRatio in 0.48f..0.75f) {
            return if (activePixelLensProfile.ultrawide.nominalZoom >= 0.58f) {
                max(minZoomRatio, 0.58f).coerceAtMost(0.65f)
            } else {
                minZoomRatio
            }
        }
        return discoveredRearSensors[RearSensorSlot.ULTRAWIDE]?.opticalZoomRatio
            ?: activePixelLensProfile.ultrawide.nominalZoom
    }

    private fun hasPhysicalTelephoto(): Boolean {
        if (discoveredRearSensors.containsKey(RearSensorSlot.TELEPHOTO)) return true
        if (discoveredRearSensors.isEmpty()) return activePixelLensProfile.hasTelephoto
        return false
    }

    private fun isRearPortraitMode(): Boolean {
        return !isFrontCamera && !isVideoMode && currentPhotoMode == PhotoMode.PORTRAIT
    }

    /** La Macro ha senso qui: dietro, in Foto, in Notturna e nel Video normale, se la grandangolare mette a fuoco da vicino. */
    private fun macroOffered(): Boolean {
        val here = if (isVideoMode) currentVideoSubMode == VideoSubMode.STANDARD
        else currentPhotoMode == PhotoMode.STANDARD || currentPhotoMode == PhotoMode.NIGHT
        return here && !isFrontCamera && selectedRearSensor == RearSensorSlot.AUTO && !isBoundDirectlyToPhysicalSensor &&
            !isMacroOnWideLens() && minZoomRatio <= 0.75f
    }

    private fun macroPossible(zoom: Float = desiredZoomRatio): Boolean =
        macroOffered() && zoom <= MACRO_MOST_ZOOM && heldFocus == null && (!isVideoMode || isVideoGlEffectActive)

    private fun macroOnAt(zoom: Float): Boolean =
        (macroChoice == MacroChoice.ON || macroChoice == MacroChoice.AUTO && macroWatch.near) && macroPossible(zoom)

    /** La Macro sta lavorando adesso. */
    private val macroOn: Boolean get() = macroOnAt(desiredZoomRatio)

    private fun getEffectiveMaxContinuousZoom(): Float {
        if (isVideoMode) {
            return maxHardwareZoomRatio.coerceIn(2.0f, 20.0f)
        }
        if (isRearPortraitMode()) {
            // Ritratto posteriore stile Fotocamera Pixel: range ottico pulito 1x -> 5x (o fino a 3x senza teleobiettivo)
            val teleMax = if (hasPhysicalTelephoto()) max(getMidTelePresetZoom(), 5.0f) else 3.0f
            return teleMax.coerceAtMost(maxHardwareZoomRatio.coerceAtLeast(2.0f))
        }
        // La Notturna si ferma a 30x, come nella Fotocamera Pixel
        if (!isFrontCamera && currentPhotoMode == PhotoMode.NIGHT) return min(30f, max(maxHardwareZoomRatio, 2f))
        return if (hasPhysicalTelephoto()) {
            maxContinuousZoom
        } else {
            max(maxHardwareZoomRatio, activePixelLensProfile.nativeSuperZoomMax).coerceAtMost(maxContinuousZoom)
        }
    }

    private fun getTelephotoOpticalZoom(): Float {
        return discoveredRearSensors[RearSensorSlot.TELEPHOTO]?.opticalZoomRatio
            ?: activePixelLensProfile.telephoto?.nominalZoom
            ?: 5.0f
    }

    private fun getTelephotoShortLabel(): String {
        return Pixel11LensCatalog.formatZoomPillLabel(getTelephotoOpticalZoom(), includeX = true)
    }

    private fun getMidTelePresetZoom(): Float {
        return activePixelLensProfile.midTelePresetZoom ?: 5.0f
    }

    private fun getSensorOpticalZoom(slot: RearSensorSlot): Float = when (slot) {
        RearSensorSlot.ULTRAWIDE -> getUltrawideOpticalZoom()
        RearSensorSlot.MAIN -> 1.0f
        RearSensorSlot.TELEPHOTO -> getTelephotoOpticalZoom()
        RearSensorSlot.MACRO -> 1.0f
        RearSensorSlot.AUTO -> 1.0f
    }

    private fun isMacroOnWideLens(): Boolean {
        val uwInfo = discoveredRearSensors[RearSensorSlot.ULTRAWIDE]
        if (uwInfo != null && !uwInfo.supportsAutofocus) return true
        return activePixelLensProfile.macroOnWideLens
    }

    private fun currentRearLensSupports60Fps(): Boolean {
        if (isFrontCamera) return true
        if (selectedRearSensor == RearSensorSlot.ULTRAWIDE) {
            val uwInfo = discoveredRearSensors[RearSensorSlot.ULTRAWIDE]
            if (uwInfo != null && !uwInfo.supports4k60) return false
            if (activePixelLensProfile.ultrawide.maxVideoFps < 60) return false
        } else if (selectedRearSensor == RearSensorSlot.TELEPHOTO) {
            val teleInfo = discoveredRearSensors[RearSensorSlot.TELEPHOTO]
            if (teleInfo != null && !teleInfo.supports4k60) return false
            if ((activePixelLensProfile.telephoto?.maxVideoFps ?: 60) < 60) return false
        } else if (selectedRearSensor == RearSensorSlot.MACRO) {
            return false
        }
        return activeCameraReaches60()
    }

    /** La fotocamera in uso regge davvero 60 fps alla risoluzione video scelta? Lo dice lei, non il catalogo. */
    private fun activeCameraReaches60(): Boolean {
        val (w, h) = videoTargetSize()
        return (activeFacts ?: return true).videoFps(60, w, h) == 60
    }

    /** Fps che un video avrebbe davvero con la fotocamera e la risoluzione attuali: quelli da scrivere sullo schermo. */
    private fun realVideoFps(): Int {
        val wanted = if (wantedVideoFps > 30 && !currentCameraSupports60Fps()) 30 else wantedVideoFps
        val (w, h) = videoTargetSize()
        return activeFacts?.videoFps(wanted, w, h) ?: wanted
    }

    /** I 24 fps "da cinema" si offrono solo se la fotocamera li dichiara: altrimenti il video uscirebbe a 30. */
    private fun activeCameraHolds24(): Boolean {
        val (w, h) = videoTargetSize()
        return (activeFacts ?: return true).videoFps(24, w, h) == 24
    }

    private fun videoTargetSize(): Pair<Int, Int> = when {
        isFrontCamera && !activePixelLensProfile.frontSupports4kVideo -> 1920 to 1080
        videoResolution == VideoResolution.FHD_1080P || !activeCameraRecords4k() || key4k() in refused4k -> 1920 to 1080
        else -> 3840 to 2160
    }

    /** 4K chiesto e non avuto, per fotocamera e immagini al secondo: lì si registra in Full HD. Vale finché il telefono non si aggiorna. */
    private val refused4k = HashSet<String>()
    private fun key4k() = "${activeFacts?.cameraId}@${if (wantedVideoFps > 30) 60 else 30}"

    /** La sessione appena agganciata doveva registrare in 4K: se il telefono ha dato di meno si rifà, in Full HD e dicendolo. */
    private fun check4k(given: Boolean) {
        if (given) return
        shotLog.event("4K a $wantedVideoFps non concesso (${key4k()})")
        refused4k.add(key4k())
        savePreferences()
        notice(if (wantedVideoFps > 30) "In 4K a 60 il telefono non registra da qui: uso il Full HD" else "Il 4K da qui non è disponibile: uso il Full HD", 4_000L)
        mainHandler.post { if (isVideoMode && activeRecording == null) bindCameraUseCases(animateTransition = false) }
    }

    private fun activeCameraRecords4k(): Boolean =
        (!isFrontCamera || activePixelLensProfile.frontSupports4kVideo) && activeFacts?.video?.records4k != false

    private fun currentCameraSupports60Fps(): Boolean {
        if (isFrontCamera) {
            if (activePixelLensProfile.front.maxVideoFps < 60 &&
                (videoResolution == VideoResolution.UHD_4K ||
                    !activePixelLensProfile.frontSupports4kVideo ||
                    activePixelLensProfile.family == Pixel11DeviceFamily.PIXEL_8A)
            ) {
                return false
            }
            return activeCameraReaches60()
        }
        return currentRearLensSupports60Fps()
    }

    private fun getBaseCameraSelector(): CameraSelector {
        if (isFrontCamera) {
            isBoundDirectlyToPhysicalSensor = false
            directSensorOpticalFactor = 1.0f
            return CameraSelector.DEFAULT_FRONT_CAMERA
        }

        val effectiveDirectSlot = when {
            selectedRearSensor != RearSensorSlot.AUTO -> selectedRearSensor
            else -> RearSensorSlot.AUTO
        }
        if (effectiveDirectSlot != RearSensorSlot.AUTO) {
            val sensorInfo = discoveredRearSensors[effectiveDirectSlot]
            val directId = sensorInfo?.openableCameraId
            if (directId != null) {
                isBoundDirectlyToPhysicalSensor = true
                directSensorOpticalFactor = getSensorOpticalZoom(effectiveDirectSlot)
                return CameraSelector.Builder()
                    .addCameraFilter(CameraFilter { infos ->
                        val matched = infos.filter { info ->
                            try {
                                Camera2CameraInfo.from(info).cameraId == directId
                            } catch (_: Exception) {
                                false
                            }
                        }
                        if (matched.isNotEmpty()) matched else infos
                    })
                    .build()
            }
        }

        isBoundDirectlyToPhysicalSensor = false
        directSensorOpticalFactor = 1.0f
        return CameraSelector.DEFAULT_BACK_CAMERA
    }

    private fun isPixelDevice(): Boolean {
        val mfg = "${Build.MANUFACTURER.orEmpty()} ${Build.BRAND.orEmpty()}".lowercase(Locale.US)
        if (mfg.contains("google")) return true
        return when (activePixelLensProfile.family) {
            Pixel11DeviceFamily.PIXEL_8,
            Pixel11DeviceFamily.PIXEL_8A,
            Pixel11DeviceFamily.PIXEL_8_PRO,
            Pixel11DeviceFamily.PIXEL_9A,
            Pixel11DeviceFamily.PIXEL_9_PRO,
            Pixel11DeviceFamily.PIXEL_9_PRO_XL,
            Pixel11DeviceFamily.PIXEL_10,
            Pixel11DeviceFamily.PIXEL_10_PRO,
            Pixel11DeviceFamily.PIXEL_10_PRO_XL,
            Pixel11DeviceFamily.PIXEL_11,
            Pixel11DeviceFamily.PIXEL_11_PRO,
            Pixel11DeviceFamily.PIXEL_11_PRO_XL -> true
            else -> false
        }
    }

    private fun hasManualPhotoProOverrides(): Boolean {
        return manualIso != null ||
            manualShutterNs != null ||
            manualFocusDist != null ||
            wbModeIndex != 0
    }

    private fun resolveExtensionForCurrentPhotoMode(): Int {
        if (isVideoMode || isQuickVideoRebindSession) return ExtensionMode.NONE
        val ext = extensionsManager ?: return ExtensionMode.NONE
        val base = getBaseCameraSelector()
        // Quando si forza un singolo sensore fisico standalone, lasciamo il controllo diretto a CameraX+Camera2
        if (isBoundDirectlyToPhysicalSensor) return ExtensionMode.NONE

        if (autoNightShotActive && currentPhotoMode == PhotoMode.STANDARD &&
            ext.isExtensionAvailable(base, ExtensionMode.NIGHT)
        ) {
            return ExtensionMode.NIGHT
        }

        val desired = when (currentPhotoMode) {
            PhotoMode.NIGHT -> ExtensionMode.NIGHT
            // Ritratto usa la pipeline nativa 60Hz + PortraitBokehEngine (ML Kit + Mappa 3D + Bokeh 48-tap):
            PhotoMode.PORTRAIT -> ExtensionMode.NONE
            PhotoMode.STANDARD -> {
                // Sui Pixel in Foto standard senza controlli manuali Pro attiva SEMPRE la vera pipeline
                // Google HDR+ & Super-Res Zoom (ExtensionMode.AUTO) su CameraX — anche con 50 MP attivo,
                // così 2x/5x/10x, Auto Luce Bassa e i fallback 12 MP usano il vero HDR+ multi-frame hardware!
                if (isPixelDevice() &&
                    !hasManualPhotoProOverrides() &&
                    nightSightQuickMode != NightSightQuickMode.OFF
                ) {
                    ExtensionMode.AUTO
                } else {
                    ExtensionMode.NONE
                }
            }
            else -> ExtensionMode.NONE
        }
        if (desired == ExtensionMode.NONE || !ext.isExtensionAvailable(base, desired)) {
            // Se su Foto standard AUTO non è disponibile su qualche dispositivo/lente, prova HDR se supportato
            if (currentPhotoMode == PhotoMode.STANDARD &&
                isPixelDevice() &&
                !hasManualPhotoProOverrides() &&
                ext.isExtensionAvailable(base, ExtensionMode.HDR)
            ) {
                return ExtensionMode.HDR
            }
            return ExtensionMode.NONE
        }
        return desired
    }

    /**
     * L'immagine che si vede nel mirino. Si chiede alla sua superficie, alla misura che ha: quella di CameraX passa da una seconda copia grande
     * quanto lo schermo, fatta dal processore, e teneva tutto fermo per 27-67 millesimi.
     */
    private fun captureFastPreviewSnapshot(): Bitmap? {
        if (isDualStreamZoomActive && binding.dualMainTextureView.isAvailable) return binding.dualMainTextureView.bitmap
        val view = findPreviewTextureView(binding.previewView)
        val aspect = view?.let { shownAspect(it) } ?: 0f
        if (view != null && view.isAvailable && aspect in 0.3f..1.2f && view.display?.rotation == Surface.ROTATION_0) {
            val w = min(COVER_WIDE, max(binding.viewfinderContent.width, COVER_WIDE / 2))
            try { view.getBitmap(w, (w / aspect).roundToInt())?.let { return it } } catch (_: Exception) { }
        }
        return binding.previewView.bitmap
    }

    /** La vista ha la misura del sensore, sdraiata, e si raddrizza stirandola: conta la forma che ha sullo schermo. */
    private fun shownAspect(view: TextureView): Float =
        ((view.width * view.scaleX) / (view.height * view.scaleY)).takeIf { it.isFinite() } ?: 0f

    /** I colori che il mirino aggiunge alle immagini che riceve (lo stile scelto): la sua copertura deve averli uguali. */
    private fun shownColorFilter(): ColorMatrixColorFilter? =
        if (isVideoGlEffectActive || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) null
        else lastAppliedRenderMatrixValues?.let { ColorMatrixColorFilter(it) }

    /**
     * Copre il mirino mentre la fotocamera si riapre, con l'ultima immagine: identica a quella che si vede, resta nitida e si scurisce piano
     * finché non arriva la nuova. Uguale cambiando modalità, formato o fotocamera. A scoprirlo ci pensa [revealRunnable], quando la nuova
     * immagine è davvero sullo schermo.
     */
    private fun startCameraTransition() {
        if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning) {
            // A metà di uno zoom: nella nuova modalità si arriva dove si stava andando, non dove lo si è interrotto
            val goal = zoomGoal()
            cancelActiveZoomTransition(resetPreviewScale = false)
            desiredZoomRatio = goal.coerceIn(getEffectiveMinDisplayZoom(), getEffectiveMaxDisplayZoom())
        }
        mainHandler.removeCallbacks(revealRunnable)
        revealTurn++
        matching = false

        val snap = binding.ivTransitionSnapshot
        // Già coperto in attesa della fotocamera: si resta su quella copertura, che continua a scurirsi da dov'è
        if (!waitingForReveal || snap.visibility != View.VISIBLE || snap.drawable == null) {
            snap.animate().cancel()
            if (crispHeld && snap.visibility == View.VISIBLE && snap.drawable != null && snap.alpha > 0.95f) {
                // C'è già l'immagine nitida di uno scatto: da qui si scurisce anche lei
                snap.alpha = 1f
                near.jump(1f)
                veil.cover()
            } else if (!takeCover()) {
                // Nessuna immagine da mostrare (es. primissimo avvio): si lascia com'è
                endPassage()
                return
            }
            endPassage()
        }
        crispHeld = false
        binding.transitionVeil.alpha = veil.dim
        binding.transitionVeil.visibility = View.VISIBLE
        snap.visibility = View.VISIBLE

        waitingForReveal = true
        binding.zoomBar.passing = true
        transitionStartedMs = SystemClock.elapsedRealtime()
        transitionMinReadyMs = transitionStartedMs + MODE_LEAST_MS
        if (Motion.wanted) passageMotion.start()
        mainHandler.post(revealRunnable)
        mainHandler.removeCallbacks(comeCloser)
        mainHandler.post(comeCloser)
    }

    /**
     * Mette nella copertura ciò che si vede nel mirino in questo momento. Se un passaggio è a metà quello che si vede è la mescolanza di due
     * immagini e di un po' di nero: si copre con quella, e il passaggio dopo comincia da dove l'altro è arrivato. Falso se non c'è niente.
     */
    private fun takeCover(): Boolean {
        val began = SystemClock.elapsedRealtime()
        val live = captureFastPreviewSnapshot() ?: return false
        val snap = binding.ivTransitionSnapshot
        val frame = binding.viewfinderContent
        val layer = binding.liveLayer
        val past = (snap.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        val magnified = binding.previewView.scaleX.coerceAtLeast(1f)
        coverZoom = seenZoom() / magnified
        coverMode = seenMode
        val crossing = passageMotion.running && veil.lifting && snap.visibility == View.VISIBLE && snap.alpha > 0.02f
        if (crossing && past != null && frame.width > 0 && frame.height > 0) {
            val w = min(COVER_WIDE, frame.width)
            val h = (w.toFloat() * frame.height / frame.width).roundToInt().coerceAtLeast(1)
            val mixed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(mixed)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            fun put(image: Bitmap, scale: Float, x: Float, y: Float, seen: Float, filter: ColorFilter?) {
                // Come la mette la vista: riempie la cornice, centrata, e poi si ingrandisce e si sposta dal centro
                val fill = max(w.toFloat() / image.width, h.toFloat() / image.height) * scale
                paint.alpha = (255f * seen).roundToInt().coerceIn(0, 255)
                paint.colorFilter = filter
                canvas.save()
                canvas.translate(w / 2f + x * w / frame.width, h / 2f + y * w / frame.width)
                canvas.scale(fill, fill)
                canvas.drawBitmap(image, -image.width / 2f, -image.height / 2f, paint)
                canvas.restore()
            }
            put(live, layer.scaleX * magnified, layer.translationX, layer.translationY, 1f, shownColorFilter())
            put(past, snap.scaleX, snap.translationX, snap.translationY, veil.old, snap.colorFilter)
            canvas.drawColor(Color.argb((255f * veil.dim).roundToInt().coerceIn(0, 255), 0, 0, 0))
            live.recycle()
            snap.colorFilter = null
            snap.setImageBitmap(mixed)
            near.jump(1f)
            snap.translationX = 0f
            snap.translationY = 0f
            coverAspect = w.toFloat() / h
            // Due immagini insieme non si confrontano con una terza: si sfuma e basta
            coverSmall = null
            veil.cover(veil.light)
        } else {
            snap.colorFilter = shownColorFilter()
            snap.setImageBitmap(live)
            // Oltre lo zoom massimo il mirino classico ingrandisce la vista, e a metà di un passaggio lo fa il passaggio: la copertura parte da lì
            near.jump(magnified * layer.scaleX)
            snap.translationX = layer.translationX
            snap.translationY = layer.translationY
            coverAspect = live.width.toFloat() / live.height
            coverSmall = try { matchWorker.submit(java.util.concurrent.Callable { smallOf(live) }) } catch (_: Exception) { null }
            veil.cover()
        }
        snap.scaleX = near.value
        snap.scaleY = near.value
        snap.alpha = 1f
        coverMs = SystemClock.elapsedRealtime() - began
        return true
    }

    /** Si è passati dalla fotocamera dietro a quella davanti, o al contrario, e la nuova immagine non si vede ancora. */
    private var flipped = false

    /** La fotocamera ha deciso quanta luce e quali colori usare. */
    private fun lightFound(): Boolean {
        val light = lastAeState == CaptureResult.CONTROL_AE_STATE_CONVERGED || lastAeState == CaptureResult.CONTROL_AE_STATE_LOCKED ||
            lastAeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
        val colors = lastAwbState == CaptureResult.CONTROL_AWB_STATE_CONVERGED || lastAwbState == CaptureResult.CONTROL_AWB_STATE_LOCKED
        return light && colors
    }

    /**
     * True quando sullo schermo c'è la fotocamera nuova, allo zoom scelto. Che il telefono dica "sto trasmettendo" non
     * basta: tra quel momento e la prima immagine disegnata passa qualche fotogramma, e scoprendo prima si vedeva nero.
     */
    private fun viewfinderIsLive(now: Long): Boolean {
        val texture = findPreviewTextureView(binding.previewView)
            ?: return binding.previewView.previewStreamState.value == PreviewView.StreamState.STREAMING
        if (texture === textureBeforeBind) return false
        val ts = texture.surfaceTexture?.timestamp ?: 0L
        if (ts != 0L && ts != liveTs) {
            liveTs = ts
            if (liveImages++ == 0) liveSinceMs = now
        }
        if (liveImages < 2) return false
        if (now - liveSinceMs > 500L) return true
        // Appena accesa, l'altra fotocamera non ha ancora trovato luce e colori: per un attimo si vedrebbe scuro o verdino
        if (flipped && now - liveSinceMs < FLIP_LIGHT_MS && !lightFound()) return false
        // I primi fotogrammi possono avere ancora lo zoom di partenza della fotocamera
        val follower = zoomFollower
        return when {
            follower != null -> !follower.model.isFed() || abs(ln(follower.model.shownZoom(lastViewfinderZoom) / lastViewfinderZoom)) < 0.02f
            lastTelemetryMs < boundAtMs -> true
            else -> abs(ln(lastConfirmedHwZoom / lastDesiredHwZoom)) < 0.02f
        }
    }

    /**
     * Dopo [usual] ms non si aspetta oltre. Se però la fotocamera non ha ancora mandato niente (telefono lento) scoprire il
     * mirino mostrerebbe solo nero: si tiene la copertura ancora un po'.
     */
    private fun waitedEnough(now: Long, since: Long, usual: Long): Boolean {
        val sending = liveImages > 0 || lastTelemetryMs > boundAtMs ||
            binding.previewView.previewStreamState.value == PreviewView.StreamState.STREAMING
        return now - since > (if (sending) usual else 8_000L)
    }

    // ---- l'immagine di prima e quella nuova combaciano: vedi [ModeMatch]

    private val matchWorker = Executors.newSingleThreadExecutor { Thread(it, "combacia") }
    private val modeMatch = ModeMatch()
    private var coverSmall: java.util.concurrent.Future<ModeMatch.Small>? = null
    private var coverZoom = 1f
    /** Quanto è costato copiare l'immagine sullo schermo: in quel tempo non si muove niente. */
    private var coverMs = 0L
    private var coverAspect = 0.75f
    private var coverMode = ""
    private var seenMode = ""
    private var matching = false
    private var revealTurn = 0

    /** Che cosa si vede: modalità, fotocamera e lente. Il margine della stabilizzazione dipende da questi. */
    private fun modeKey(zoom: Float): String = (if (isVideoMode) currentVideoSubMode.label else currentPhotoMode.label) +
        (if (isFrontCamera) " davanti" else "") + (if (zoom < 0.95f) " larga" else if (zoom < 4.8f) "" else " tele")

    /** La luce della copertura, e quanto si avvicina mentre aspetta. */
    private val veil = ModeMatch.Veil()
    private val near = Spring(1f, Spring.PASS_K, Spring.PASS_C)

    /** La modalità è già quella nuova. Se inquadrerà più da vicino, la vecchia si avvicina insieme alla cornice, senza aspettare. */
    private val comeCloser = Runnable {
        val snap = binding.ivTransitionSnapshot
        if (!waitingForReveal || flipped || isFrontCamera || !Motion.wanted || snap.visibility != View.VISIBLE || passage != null) return@Runnable
        if (near.target != 1f || snap.scaleX != 1f) return@Runnable
        val next = if (isWide16x9ViewfinderActive()) 9f / 16f else 3f / 4f
        val zooms = (coverZoom / desiredZoomRatio).takeIf { it.isFinite() && it > 0f } ?: return@Runnable
        val k = modeMatch.foresee(coverMode + ">" + modeKey(desiredZoomRatio), coverAspect, next, zooms)
        // Anche da 1x a 2x: l'immagine si avvicina insieme alla pillola dello zoom, invece di saltare quando arriva la nuova
        if (k > 1.01f) near.target = min(k, 2.4f)
    }
    private var passage: ModeMatch.Passage? = null
    private val passageMotion = Motion { dt -> stepPassage(dt) }

    /** Quanto è ingrandito ciò che si vede adesso. Davanti il numero scritto cambia tra foto e video: conta quello della fotocamera. */
    private fun seenZoom(): Float {
        val model = zoomFollower?.model
        return when {
            model != null && model.isFed() -> model.shownZoom(lastViewfinderZoom)
            isFrontCamera -> lastDesiredHwZoom
            else -> desiredZoomRatio
        }
    }

    /** Un'immagine piccola per il confronto: dimezzandola si fa la media dei punti, e la grana non inganna. */
    private fun smallOf(whole: Bitmap): ModeMatch.Small {
        var now = whole
        while (now.width >= 480) {
            val half = Bitmap.createScaledBitmap(now, now.width / 2, now.height / 2, true)
            if (now !== whole) now.recycle()
            now = half
        }
        val px = IntArray(now.width * now.height)
        now.getPixels(px, 0, now.width, 0, 0, now.width, now.height)
        return ModeMatch.Small(now.width, now.height, px).also { if (now !== whole) now.recycle() }
    }

    /**
     * La fotocamera nuova c'è: prima di scoprirla si guarda come va messa perché combaci con l'immagine di prima. Il confronto sta
     * fuori dal filo dello schermo e dura pochi millesimi; se tarda, o girando la fotocamera, si sfuma e basta. [live]: falso se non
     * si è vista nemmeno un'immagine nuova.
     */
    private fun matchThenReveal(live: Boolean) {
        if (matching) return
        val old = coverSmall
        val view = findPreviewTextureView(binding.previewView)
        val frame = binding.viewfinderContent
        if (!live || flipped || isDualStreamZoomActive || old == null || view == null || view.width == 0 || view.height == 0 ||
            frame.height == 0 || !Motion.wanted
        ) {
            fadeOutTransitionSnapshot()
            return
        }
        val aspect = shownAspect(view)
        val now = if (aspect in 0.3f..1.2f) {
            try { view.getBitmap(540, (540 / aspect).roundToInt()) } catch (_: Exception) { null }
        } else null
        if (now == null) { fadeOutTransitionSnapshot(); return }
        val began = SystemClock.elapsedRealtime()
        matching = true
        val turn = revealTurn
        val zooms = (coverZoom / seenZoom()).takeIf { it.isFinite() && it > 0f } ?: 1f
        val shape = frame.width.toFloat() / frame.height
        val key = coverMode + ">" + modeKey(seenZoom())
        fun go(fit: ModeMatch.Fit, found: Boolean = true) {
            if (turn != revealTurn || !matching || !waitingForReveal || isDestroyed) {
                // Serve per la volta dopo, e dice se il confronto è troppo lento
                if (found && fit.seen) viewfinderLog?.note(String.format(Locale.US, "%s: combaciava x%.2f, ma dopo %d ms", key, fit.extra, SystemClock.elapsedRealtime() - began))
                return
            }
            matching = false
            val snap = binding.ivTransitionSnapshot
            noteReveal(fit)
            seenMode = modeKey(seenZoom())
            waitingForReveal = false
            flipped = false
            binding.zoomBar.passing = false
            snap.animate().cancel()
            passage = ModeMatch.Passage(
                fit, coverAspect, aspect, zooms, snap.scaleX, snap.translationX / frame.width, snap.translationY / frame.height
            )
            stepPassage(0f)
            passageMotion.start()
        }
        val byNumbers = ModeMatch.Fit(1f, 0f, 0f, false)
        mainHandler.postDelayed({ go(modeMatch.byNumbers(key, coverAspect, aspect), found = false) }, MATCH_MS)
        try {
            matchWorker.execute {
                val fit = try { modeMatch.find(old.get(), smallOf(now), shape, zooms, key) } catch (_: Throwable) { byNumbers }
                now.recycle()
                mainHandler.post { go(fit) }
            }
        } catch (_: Exception) {
            go(byNumbers)
        }
    }

    private fun noteReveal(fit: ModeMatch.Fit?) {
        val how = when {
            fit == null -> "sfumata"
            !fit.seen -> "combacia per i conti"
            else -> String.format(Locale.US, "combacia x%.2f %+.1f%% %+.1f%%", fit.extra, fit.x * 100f, fit.y * 100f)
        }
        viewfinderLog?.note("${viewfinderLog?.mode}: immagine nuova dopo ${SystemClock.elapsedRealtime() - transitionStartedMs} ms, aggancio $lastBindMs ms, copia $coverMs ms, $how")
    }

    /** Un fotogramma del passaggio: la copertura che si scurisce, e quando la nuova c'è le due che si muovono insieme e si danno il cambio. */
    private fun stepPassage(dt: Float): Boolean {
        val frame = binding.viewfinderContent
        val w = frame.width.toFloat()
        val h = frame.height.toFloat()
        val snap = binding.ivTransitionSnapshot
        val p = passage
        var moving = false
        if (w <= 0f || h <= 0f) {
            if (waitingForReveal) return true
            endPassage()
            clearTransitionSnapshot()
            return false
        }
        if (p != null) {
            moving = p.step(dt, w, h)
            // Si scioglie solo quando è arrivata addosso alla nuova
            if (p.joined) veil.lift(p.fade)
            val live = binding.liveLayer
            live.scaleX = p.newScale; live.scaleY = p.newScale
            live.translationX = p.newX * w; live.translationY = p.newY * h
            snap.scaleX = p.oldScale; snap.scaleY = p.oldScale
            snap.translationX = p.oldX * w; snap.translationY = p.oldY * h
        } else if (near.step(dt)) {
            snap.scaleX = near.value; snap.scaleY = near.value
        }
        val shows = veil.step(dt)
        snap.alpha = veil.old
        binding.transitionVeil.alpha = veil.dim
        if (shows || moving) return true
        endPassage()
        clearTransitionSnapshot()
        return false
    }

    /** Fine del passaggio, anche a metà: l'immagine dal vivo torna al suo posto. */
    private fun endPassage() {
        passage = null
        passageMotion.stop()
        binding.transitionVeil.visibility = View.GONE
        val live = binding.liveLayer
        if (live.scaleX != 1f || live.translationX != 0f || live.translationY != 0f) {
            live.scaleX = 1f; live.scaleY = 1f
            live.translationX = 0f; live.translationY = 0f
        }
    }

    /** La nuova c'è, ma non si sa come metterla sopra alla vecchia: si danno il cambio sul posto. */
    private fun fadeOutTransitionSnapshot() {
        waitingForReveal = false
        matching = false
        revealTurn++
        flipped = false
        binding.zoomBar.passing = false
        seenMode = modeKey(seenZoom())
        mainHandler.removeCallbacks(revealRunnable)
        noteReveal(null)
        val snap = binding.ivTransitionSnapshot
        snap.animate().cancel()
        if (snap.visibility != View.VISIBLE || !Motion.wanted) {
            endPassage()
            clearTransitionSnapshot()
            return
        }
        veil.lift()
        passageMotion.start()
    }

    private fun clearTransitionSnapshot() {
        crispHeld = false
        val snap = binding.ivTransitionSnapshot
        snap.colorFilter = null
        // Non GONE: deve restare impaginata, perché quando la cornice cambia misura cresca con lei dal punto giusto
        snap.visibility = View.INVISIBLE
        snap.scaleX = 1f
        snap.scaleY = 1f
        snap.translationX = 0f
        snap.translationY = 0f
        snap.alpha = 1f
        snap.setImageDrawable(null)
    }

    /**
     * Riapre la fotocamera. Riaprirla tiene occupato lo schermo per qualche fotogramma: si fa quindi subito, prima che le
     * animazioni del cambio di modalità comincino, così quelle scorrono intere e intanto la fotocamera si prepara.
     */
    private fun scheduleCameraRebind(delayMs: Long = 0L) {
        pendingRebindRunnable?.let { mainHandler.removeCallbacks(it) }
        val asked = SystemClock.elapsedRealtime()
        val runnable = object : Runnable {
            override fun run() {
                // Il video appena fermato si sta ancora chiudendo: riaprendo adesso perderebbe gli ultimi istanti
                if (openRecordings > 0 && SystemClock.elapsedRealtime() - asked < CLOSING_MS) mainHandler.postDelayed(this, 25L) else rebindNow()
            }
        }
        pendingRebindRunnable = runnable
        val again = SystemClock.elapsedRealtime() - boundAtMs < REOPEN_AGAIN_MS
        val slow = Motion.wanted && resolveExtensionForCurrentPhotoMode() != ExtensionMode.NONE
        val wait = if (delayMs == 0L) max(if (again) REOPEN_WAIT_MS else 0L, if (slow) SLOW_BIND_MS else 0L) else delayMs
        if (wait == 0L) mainHandler.postAtFrontOfQueue(runnable) else mainHandler.postDelayed(runnable, wait)
    }

    private fun rebindNow() {
        pendingRebindRunnable = null
        val since = SystemClock.elapsedRealtime()
        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        lastBindMs = SystemClock.elapsedRealtime() - since
    }

    /** Si vuole scattare o registrare subito dopo aver cambiato modalità: la fotocamera si riapre adesso. */
    private fun finishPendingRebind() {
        val pending = pendingRebindRunnable ?: return
        mainHandler.removeCallbacks(pending)
        rebindNow()
    }

    private fun getEffectivePreviewScale(): Float = if (viewfinderMagnifies()) 1f else currentDigitalExtraScale

    /** Oltre lo zoom massimo della fotocamera ingrandisce il mirino stesso, al suo ritmo, invece della vista che lo contiene. */
    private fun viewfinderMagnifies(): Boolean {
        if (isFrontCamera || isDualStreamZoomActive) return false
        val follower = zoomFollower ?: return false
        // Nei video il filmato passa dallo stesso mirino: ciò che si ingrandisce sullo schermo è ingrandito anche lì
        if (isVideoGlEffectActive) return follower === activeVideoGlProcessor?.viewfinder
        // In Notturna finché non si sa niente dei fotogrammi il mirino li mostra come arrivano, senza ingrandirli
        return follower === zoomSyncProcessor?.viewfinder && (activeExtensionMode == ExtensionMode.NONE || follower.model.isFed())
    }

    /** La Macro tiene la fotocamera sulla grandangolare anche da 1x in su: l'ingrandimento lo fa il mirino. */
    private fun isMacroLockedToUw(zoom: Float = desiredZoomRatio): Boolean = macroOnAt(zoom)

    /** Zoom massimo da chiedere alla fotocamera: oltre, l'immagine si ingrandisce soltanto. */
    private fun cameraZoomLimit(): Float = if (isMacroLockedToUw()) 0.95f.coerceAtLeast(minZoomRatio) else maxHardwareZoomRatio

    /** La miniatura oltre 15x la disegna il mirino con le immagini che ha già: la fotocamera non si tocca. */
    private fun viewfinderDrawsMiniature(): Boolean = !secondCameraMiniature && !isFrontCamera && zoomFollower != null

    private fun cancelActiveZoomTransition(resetPreviewScale: Boolean = true) {
        stopSmoothZoomLoop()
        zoomAnimator?.cancel()
        zoomAnimator = null
        isPresetTapTransition = false
        presetTapTargetDisplayZoom = null
        binding.previewView.animate().cancel()
        if (resetPreviewScale) {
            val s = getEffectivePreviewScale()
            binding.previewView.scaleX = s
            binding.previewView.scaleY = s
        }
        settleCameraZoom()
    }

    // Se un'animazione viene interrotta la fotocamera può essere ancora sul valore anticipato: riallinea foto e mirino
    private fun settleCameraZoom(urgent: Boolean = false) {
        val follower = zoomFollower ?: return
        if (urgent) follower.model.held = false
        // Finché il dito è lì il campo in più resta pronto: stringere adesso vorrebbe dire aspettarlo di nuovo
        if (follower.model.held) return
        val sent = if (isFrontCamera) currentFrontHwZoom else lastSentRearHwZoom
        if (abs(sent - lastDesiredHwZoom) > 0.0015f) {
            applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false, throttleCamera = false, urgent = urgent)
        }
    }

    private fun bindSimpleSession() {
        fullSessionFailures++
        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true, simple = true)
    }

    private fun bindCameraUseCases(
        animateTransition: Boolean,
        alreadyCapturedTransition: Boolean = false,
        simple: Boolean = fullSessionFailures >= 2
    ) {
        val provider = cameraProvider ?: return
        simpleSession = simple
        pendingRebindRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRebindRunnable = null
        // Anche chi cambia modalità per altre strade (un'altra app che chiede un video) deve trovare le scelte giuste
        if (enterSection()) syncStage()
        if (animateTransition && !alreadyCapturedTransition) {
            startCameraTransition()
            if (waitingForReveal) {
                scheduleCameraRebind()
                return
            }
        }
        if (isDualStreamZoomActive || dualStreamController?.isOpening == true) {
            exitDualStreamZoomImmediate(rebindCameraX = false)
        } else {
            dualStreamPendingEnterRunnable?.let { mainHandler.removeCallbacks(it) }
            dualStreamPendingEnterRunnable = null
        }

        keepLensMemory()
        isZoomSyncActive = false
        mainHandler.removeCallbacks(zoomSyncWatchdogRunnable)
        mainHandler.removeCallbacks(zoomProbe)
        nightIndicator = 0

        // Telefoni o tablet con una fotocamera sola: si usa quella che c'è
        if (isFrontCamera && !hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) && hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
            isFrontCamera = false
            syncNightQuickMode()
        } else if (!isFrontCamera && !hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) && hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
            isFrontCamera = true
            syncNightQuickMode()
        }
        val baseSelector = getBaseCameraSelector()
        // I limiti letti dopo l'aggancio precedente potrebbero essere dell'altra fotocamera
        activeFacts = CameraFacts.of(provider, baseSelector)
        val facts = activeFacts
        activeExtensionMode = if (simpleSession) ExtensionMode.NONE else resolveExtensionForCurrentPhotoMode()
        val ext = extensionsManager
        val effectiveSelector = if (activeExtensionMode != ExtensionMode.NONE && ext != null) {
            ext.getExtensionEnabledCameraSelector(baseSelector, activeExtensionMode)
        } else {
            baseSelector
        }

        syncStage()

        // Video resta sempre fisso a 16:9; Foto segue lo switch nelle impostazioni (4:3 o 16:9)
        val photoAspectStrategy = if (photoAspectRatio == PhotoAspectRatio.RATIO_16_9) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }
        val isVideoPipeline = isVideoMode || isQuickVideoRebindSession
        val aspectStrategy = if (isVideoPipeline) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            photoAspectStrategy
        }

        // Mirino attorno a 1080 punti di lato corto: nitido sullo schermo e leggero. Tra le misure offerte si prende quella che arriva
        // a 60 immagini al secondo. Gli scatti salvati usano captureResolutionSelector, a piena risoluzione
        val wideFrame = isVideoPipeline || photoAspectRatio == PhotoAspectRatio.RATIO_16_9
        val targetPreviewSize = facts?.previewSize(wideFrame) ?: if (wideFrame) Size(1920, 1080) else Size(1440, 1080)
        val isUsingVendorExtension = !isVideoPipeline && activeExtensionMode != ExtensionMode.NONE

        val previewResolutionSelector = if (isUsingVendorExtension) {
            // Con Google Night Sight / HDR+ Extension: nessun vincolo forzato PREFER_CAPTURE_RATE/size
            // così AdvancedSessionProcessor del Pixel aggancia al 100% la sessione hardware Night/HDR+!
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspectStrategy)
                .build()
        } else {
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspectStrategy)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        targetPreviewSize,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .setAllowedResolutionMode(ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION)
                .build()
        }

        val is16MpQuadBayer = !isFrontCamera && activePixelLensProfile.rearStandardMpValue >= 16
        // La misura "piena veloce" cambia da telefono a telefono: 4080x3072 sui Pixel, 4096x3072 su molti Xiaomi e
        // OnePlus. Una misura fissa farebbe scendere questi ultimi alla successiva più piccola, spesso 8 MP.
        val target12MpSize = facts?.photoSize(wide = photoAspectRatio == PhotoAspectRatio.RATIO_16_9) ?: when {
            is16MpQuadBayer && photoAspectRatio == PhotoAspectRatio.RATIO_16_9 -> Size(4624, 2600)
            is16MpQuadBayer -> Size(4624, 3472)
            photoAspectRatio == PhotoAspectRatio.RATIO_16_9 -> Size(4032, 2268)
            else -> Size(4080, 3072)
        }

        val useHighResPhoto = shouldUseHighResPhotoCapture()
        val useFastLiveStreamFor50Mp = useHighResPhoto &&
            !isVideoPipeline &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            currentPhotoMode == PhotoMode.STANDARD &&
            resolveUltraHighResTarget(preferUltraHdr = false) != null
        val captureResolutionSelector = if (isUsingVendorExtension) {
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(photoAspectStrategy)
                .build()
        } else if (useHighResPhoto && !useFastLiveStreamFor50Mp) {
            ResolutionSelector.Builder()
                .setResolutionFilter(fullSizePhotosOnly)
                .setAspectRatioStrategy(photoAspectStrategy)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .setAllowedResolutionMode(ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION)
                .build()
        } else {
            ResolutionSelector.Builder()
                .setResolutionFilter(fullSizePhotosOnly)
                .setAspectRatioStrategy(photoAspectStrategy)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        target12MpSize,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .setAllowedResolutionMode(ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION)
                .build()
        }

        val previewBuilder = Preview.Builder()
            .setResolutionSelector(previewResolutionSelector)
            .setTargetRotation(getCurrentDisplayRotation())

        val isNightVideoActive = isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT
        val videoLimits = if (isVideoPipeline) facts?.readVideo() else null
        val effectiveVideoFps = if (!isVideoPipeline) videoFps else {
            val allowed = if (!currentCameraSupports60Fps() && wantedVideoFps > 30) 30 else wantedVideoFps
            videoTargetSize().let { (w, h) -> facts?.videoFps(allowed, w, h) ?: allowed }
        }
        lowLightFluidityEngine.resetVideoDropGuard()
        val lowLightBindTuning = lowLightFluidityEngine.resolveTuning(
            slot = getCurrentActiveLensColorSlot(),
            requestedFps = effectiveVideoFps
        )
        val targetFpsRange: Range<Int>? = when {
            simpleSession -> null
            isQuickVideoRebindSession -> videoFpsRange(30)
            // Anche in Notturno la velocità è fissa: lasciando libertà al telefono, al buio scende a 15 e il filmato va a scatti
            else -> videoFpsRange(
                if (isVideoMode && !isNightVideoActive) lowLightBindTuning.recommendedFps else effectiveVideoFps
            )
        }
        activeVideoLockedFpsRange = if (isVideoMode || isQuickVideoRebindSession) targetFpsRange else null
        lastPreviewFrameUptimeNs = 0L
        val photoPreviewFpsRange = if (!isVideoPipeline && !isUsingVendorExtension && !simpleSession) {
            photoPreviewRange(facts, targetPreviewSize)
        } else {
            null
        }
        activePhotoPreviewFpsRange = photoPreviewFpsRange

        // Chiedere una stabilizzazione che la fotocamera non ha può far fallire la sessione. Dove manca non va
        // nemmeno detto "no": CameraX spegnerebbe anche quella del video.
        val steady = videoSteady || !isVideoMode
        val stabilizeVideo = !simpleSession && steady && videoLimits?.stabilization == true
        // Con la stabilizzazione del mirino CameraX si ferma a 1440p: il 4K scelto nelle impostazioni diventava Full HD senza dirlo
        val wants4k = isVideoMode && videoTargetSize().first > 1920
        val stabilizePreview = isVideoPipeline && !simpleSession && steady && !wants4k && facts?.previewStabilization == true
        steadyMode = when {
            !isVideoPipeline || simpleSession -> null
            stabilizePreview -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            stabilizeVideo -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
            !steady && steadyOffered(facts) -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            else -> null
        }
        if (isVideoPipeline) {
            if (stabilizePreview) {
                previewBuilder.setPreviewStabilizationEnabled(true)
            }
            if ((isVideoMode || isQuickVideoRebindSession) && targetFpsRange != null) {
                previewBuilder.setTargetFrameRate(targetFpsRange)
            }
        } else if (!isUsingVendorExtension && photoPreviewFpsRange != null) {
            previewBuilder.setTargetFrameRate(photoPreviewFpsRange)
        }

        // MAI iniettare Camera2Interop.Extender sui Preview con Vendor Extensions (NIGHT / AUTO / HDR):
        // su CameraX 1.4 + Pixel AdvancedSessionProcessor causava il fallimento silenzioso di Night Sight!
        if (!isUsingVendorExtension) {
            val previewC2Ext = Camera2Interop.Extender(previewBuilder)
                .setSessionCaptureCallback(liveTelemetryCallback)
            if (isVideoMode || isQuickVideoRebindSession) {
                if (targetFpsRange != null) {
                    previewC2Ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, targetFpsRange)
                }
            } else if (!isVideoPipeline && photoPreviewFpsRange != null) {
                previewC2Ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, photoPreviewFpsRange)
            }
        }
        // Nello scatto notturno automatico lo zoom è fermo: basta la sessione del telefono così com'è
        val fluid = !isVideoPipeline && !autoNightShotActive && fluidViewfinderWanted()
        val extensionFrames = if (fluid && isUsingVendorExtension) ExtensionFrames() else null
        // Nessuna impostazione cambiata, solo l'ascolto: serve a sapere con quale zoom è stato ripreso ogni fotogramma
        extensionFrames?.let { Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(it) }
        val preview = previewBuilder.build().also {
            it.surfaceProvider = binding.previewView.surfaceProvider
        }
        activePreview = preview

        boundAtMs = SystemClock.elapsedRealtime()
        lastAeState = CaptureResult.CONTROL_AE_STATE_INACTIVE
        lastAwbState = CaptureResult.CONTROL_AWB_STATE_INACTIVE
        textureBeforeBind = findPreviewTextureView(binding.previewView)
        liveImages = 0
        try {
            provider.unbindAll()
            releaseActiveVideoGlEffect()

            var usedVideoFpsFallback = false
            activeVideoHdr = ""
            val boundCamera = if (isVideoMode) {
                imageCapture = null
                val effectiveVideoRes = if (wants4k) VideoResolution.UHD_4K else VideoResolution.FHD_1080P
                val qualitySelector = when (effectiveVideoRes) {
                    VideoResolution.FHD_1080P -> QualitySelector.fromOrderedList(
                        listOf(Quality.FHD, Quality.HD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)
                    )
                    VideoResolution.UHD_4K -> QualitySelector.fromOrderedList(
                        listOf(Quality.UHD, Quality.FHD, Quality.HD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.UHD)
                    )
                    VideoResolution.UHD_8K -> QualitySelector.fromOrderedList(
                        listOf(Quality.HIGHEST, Quality.UHD, Quality.FHD),
                        FallbackStrategy.higherQualityOrLowerThan(Quality.UHD)
                    )
                }

                fun videoCase(range: DynamicRange, bySource: Int = Recorder.VIDEO_CAPABILITIES_SOURCE_CAMCORDER_PROFILE): VideoCapture<Recorder> {
                    val recorder = Recorder.Builder().setQualitySelector(qualitySelector)
                        .setVideoCapabilitiesSource(bySource)
                        .setTargetVideoEncodingBitRate(getTargetVideoBitrateBps(tenBit = range != DynamicRange.SDR))
                        .build()
                    return VideoCapture.Builder(recorder)
                        .setVideoStabilizationEnabled(stabilizeVideo)
                        .setMirrorMode(filmMirror())
                        .setTargetRotation(currentTargetRotation)
                        .setDynamicRange(range)
                        .also { b -> targetFpsRange?.let { b.setTargetFrameRate(it) } }
                        .build()
                }
                // A 10 bit il nostro programma grafico non può lavorare: con uno stile acceso vince lo stile, senza HDR
                val hdr = if (hevcVideoEnabled && !simpleSession && !paintsVideo()) videoLimits?.hdr.orEmpty() else emptyList()

                try {
                    fun hdrKey(kind: CameraFacts.Hdr) = "${facts?.cameraId} ${CameraFacts.hdrName(kind.range)} $effectiveVideoRes $effectiveVideoFps"
                    val inHdr = hdr.filter { hdrKey(it) !in refusedHdr }.firstNotNullOfOrNull { kind ->
                        try {
                            val video = videoCase(kind.range, kind.bySource)
                            val bound = provider.bindToLifecycle(cameraStay, baseSelector, preview, video)
                            videoCapture = video
                            activeVideoHdr = CameraFacts.hdrName(kind.range)
                            bound
                        } catch (e: Exception) {
                            shotLog.event("video ${CameraFacts.hdrName(kind.range)} rifiutato: ${e.message.orEmpty().take(80)}")
                            refusedHdr.add(hdrKey(kind))
                            provider.unbindAll()
                            null
                        }
                    }
                    if (hdr.isNotEmpty()) {
                        if (inHdr == null && !hdrRefused) notice("Con questa qualità il telefono non dà l'HDR alle app")
                        hdrRefused = inHdr == null
                    }
                    inHdr ?: videoCase(DynamicRange.SDR).let { video ->
                        videoCapture = video
                        (if (simpleSession) provider.bindToLifecycle(cameraStay, baseSelector, preview, video)
                        else bindGraded(provider, baseSelector, preview, video)).also {
                            if (wants4k) check4k(given = video.selectedQuality.let { it == null || it == Quality.UHD })
                        }
                    }
                } catch (_: Exception) {
                    if (wants4k) check4k(given = false)
                    // Fallback sicuro se la lente non supporta quel frame rate fisso o H.265/HEVC 10-bit
                    usedVideoFpsFallback = true
                    activeVideoLockedFpsRange = null
                    provider.unbindAll()
                    releaseActiveVideoGlEffect()
                    val fallbackPreviewBuilder = Preview.Builder()
                        .setResolutionSelector(previewResolutionSelector)
                        .setTargetRotation(getCurrentDisplayRotation())
                    Camera2Interop.Extender(fallbackPreviewBuilder).setSessionCaptureCallback(liveTelemetryCallback)
                    val fallbackPreview = fallbackPreviewBuilder.build().also {
                        it.surfaceProvider = binding.previewView.surfaceProvider
                    }
                    activePreview = fallbackPreview
                    val fallbackRecorder = Recorder.Builder()
                        .setQualitySelector(qualitySelector)
                        .build()
                    val fallbackVideoCapture = VideoCapture.Builder(fallbackRecorder)
                        .setMirrorMode(filmMirror())
                        .setTargetRotation(currentTargetRotation)
                        .setDynamicRange(DynamicRange.SDR)
                        .build()
                    videoCapture = fallbackVideoCapture
                    provider.bindToLifecycle(cameraStay, baseSelector, fallbackPreview, fallbackVideoCapture)
                }
            } else if (isQuickVideoRebindSession) {
                // Sessione video dedicata 2-stream pulita (Preview 16:9 + VideoCapture 16:9, ZERO ImageCapture/ZSL):
                // evita corruzione stride YUV / fasce verdi nei cambi lente (0.5x <-> 1x <-> 5x) su ISP Tensor/Pixel.
                imageCapture = null
                val quickQuality = QualitySelector.fromOrderedList(
                    listOf(Quality.FHD, Quality.HD),
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)
                )
                val quickRecBuilder = Recorder.Builder().setQualitySelector(quickQuality)
                if (maxMediaQualityEnabled) {
                    quickRecBuilder.setTargetVideoEncodingBitRate(24_000_000)
                }
                val quickVideoCap = VideoCapture.Builder(quickRecBuilder.build())
                    .setVideoStabilizationEnabled(stabilizeVideo)
                    .setMirrorMode(filmMirror())
                    .setTargetRotation(currentTargetRotation)
                    .setDynamicRange(DynamicRange.SDR)
                    .also { b -> targetFpsRange?.let { b.setTargetFrameRate(it) } }
                    .build()
                videoCapture = quickVideoCap
                try {
                    // Come in Video: lo zoom col dito resta fluido e lo stile finisce anche nel filmato
                    if (simpleSession) provider.bindToLifecycle(cameraStay, baseSelector, preview, quickVideoCap)
                    else bindGraded(provider, baseSelector, preview, quickVideoCap)
                } catch (_: Exception) {
                    provider.unbindAll()
                    releaseActiveVideoGlEffect()
                    val fbPreviewBuilder = Preview.Builder()
                        .setResolutionSelector(previewResolutionSelector)
                        .setTargetRotation(getCurrentDisplayRotation())
                    Camera2Interop.Extender(fbPreviewBuilder).setSessionCaptureCallback(liveTelemetryCallback)
                    val fbPreview = fbPreviewBuilder.build().also {
                        it.surfaceProvider = binding.previewView.surfaceProvider
                    }
                    activePreview = fbPreview
                    val fbQuickVideoCap = VideoCapture.Builder(
                        Recorder.Builder().setQualitySelector(quickQuality).build()
                    )
                        .setMirrorMode(filmMirror())
                        .setTargetRotation(currentTargetRotation)
                        .setDynamicRange(DynamicRange.SDR)
                        .build()
                    videoCapture = fbQuickVideoCap
                    activeVideoLockedFpsRange = null
                    provider.bindToLifecycle(cameraStay, baseSelector, fbPreview, fbQuickVideoCap)
                }
            } else {
                videoCapture = null
                activePhotoUsingUltraHdr = false
                val captureBuilder = ImageCapture.Builder()
                    .also { tunePhotoRequest(it, provider, effectiveSelector) }
                    .setJpegQuality(if (maxMediaQualityEnabled) 100 else 98)
                    .setTargetRotation(currentTargetRotation)
                    .setResolutionSelector(captureResolutionSelector)
                    .setFlashMode(mapImageCaptureFlashMode())

                val uhdrEligibleExt = activeExtensionMode == ExtensionMode.NONE || activeExtensionMode == ExtensionMode.AUTO
                var requestedUhdr = false
                if (ultraHdrEnabled && !simpleSession && uhdrEligibleExt && (!useHighResPhoto || useFastLiveStreamFor50Mp) && activeExtensionMode != ExtensionMode.NIGHT) {
                    val lensSupportsUhdr = try {
                        val preInfo = provider.getCameraInfo(effectiveSelector)
                        ImageCapture.getImageCaptureCapabilities(preInfo)
                            .supportedOutputFormats
                            .contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                    } catch (_: Exception) {
                        false
                    }
                    if (lensSupportsUhdr) {
                        supportsUltraHdr = true
                        if (fluid) askUltraHdrBesideEffects(captureBuilder)
                        else captureBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                        requestedUhdr = true
                    }
                }

                val iCapture = captureBuilder.build()
                imageCapture = iCapture
                // Foto pura a 2 stream (Preview + ImageCapture) con Night Sight / HDR+ / Ultra HDR / MAXIMIZE_QUALITY
                try {
                    var bound = if (fluid) bindPhotoWithZoomSync(provider, effectiveSelector, preview, iCapture) else null
                    if (bound == null && fluid && requestedUhdr && !zoomSyncFailedThisSession) {
                        // Il telefono non accetta insieme foto HDR e mirino fluido: la mappa HDR la aggiunge l'app dopo lo scatto
                        val plain = ImageCapture.Builder()
                            .also { tunePhotoRequest(it, provider, effectiveSelector) }
                            .setJpegQuality(if (maxMediaQualityEnabled) 100 else 98)
                            .setTargetRotation(currentTargetRotation)
                            .setResolutionSelector(captureResolutionSelector)
                            .setFlashMode(mapImageCaptureFlashMode())
                            .build()
                        bound = bindPhotoWithZoomSync(provider, effectiveSelector, preview, plain)
                        if (bound != null) {
                            imageCapture = plain
                            requestedUhdr = false
                        }
                    }
                    if (bound == null && fluid) refuseFluidViewfinder()
                    if (bound == null && extensionFrames != null) {
                        // Come prima del mirino fluido: nella sessione del telefono solo mirino e foto, senza altro
                        activePreview = Preview.Builder()
                            .setResolutionSelector(previewResolutionSelector)
                            .setTargetRotation(getCurrentDisplayRotation())
                            .build()
                            .also { it.surfaceProvider = binding.previewView.surfaceProvider }
                    }
                    (bound ?: provider.bindToLifecycle(cameraStay, effectiveSelector, activePreview ?: preview, iCapture)).also {
                        activePhotoUsingUltraHdr = requestedUhdr
                    }
                } catch (_: Exception) {
                    isZoomSyncActive = false
                    // 0° Fallback dedicato Vendor Extension (NIGHT / AUTO): riprova bind bare senza vincoli risoluzione/UltraHDR
                    val bareExtBound = if (activeExtensionMode != ExtensionMode.NONE) {
                        try {
                            provider.unbindAll()
                            val bareCap = ImageCapture.Builder()
                                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                                .setJpegQuality(if (maxMediaQualityEnabled) 100 else 98)
                                .setTargetRotation(currentTargetRotation)
                                .setFlashMode(mapImageCaptureFlashMode())
                                .build()
                                .also { imageCapture = it }
                            val barePrev = Preview.Builder()
                                .setTargetRotation(getCurrentDisplayRotation())
                                .build()
                                .also {
                                    it.surfaceProvider = binding.previewView.surfaceProvider
                                    activePreview = it
                                }
                            activePhotoPreviewFpsRange = null
                            provider.bindToLifecycle(cameraStay, effectiveSelector, barePrev, bareCap).also {
                                activePhotoUsingUltraHdr = false
                            }
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }
                    if (bareExtBound != null) {
                        bareExtBound
                    } else {
                    // 1° Fallback: 30fps puliti su baseSelector MANTENENDO Ultra HDR 10-bit se richiesto e supportato!
                    provider.unbindAll()
                    val fallbackSelector = if (activeExtensionMode != ExtensionMode.NONE) {
                        activeExtensionMode = ExtensionMode.NONE
                        baseSelector
                    } else {
                        effectiveSelector
                    }
                    val fbCaptureBuilder = ImageCapture.Builder()
                        .also { tunePhotoRequest(it, provider, fallbackSelector) }
                        .setJpegQuality(if (maxMediaQualityEnabled) 100 else 98)
                        .setTargetRotation(currentTargetRotation)
                        .setResolutionSelector(captureResolutionSelector)
                        .setFlashMode(mapImageCaptureFlashMode())
                    var fbRequestedUhdr = false
                    if (ultraHdrEnabled && activeExtensionMode == ExtensionMode.NONE && (!useHighResPhoto || useFastLiveStreamFor50Mp)) {
                        val baseSupportsUhdr = try {
                            val baseInfo = provider.getCameraInfo(fallbackSelector)
                            ImageCapture.getImageCaptureCapabilities(baseInfo)
                                .supportedOutputFormats
                                .contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                        } catch (_: Exception) {
                            false
                        }
                        if (baseSupportsUhdr) {
                            supportsUltraHdr = true
                            fbCaptureBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                            fbRequestedUhdr = true
                        }
                    }
                    val fallbackCapture = fbCaptureBuilder.build().also { imageCapture = it }
                    val fallbackRange = photoRangeNow() ?: Range(30, 30)
                    val fbPreviewBuilder = Preview.Builder()
                        .setResolutionSelector(previewResolutionSelector)
                        .setTargetRotation(getCurrentDisplayRotation())
                    val fbC2Ext = Camera2Interop.Extender(fbPreviewBuilder)
                        .setSessionCaptureCallback(liveTelemetryCallback)
                    if (activeExtensionMode == ExtensionMode.NONE &&
                        currentPhotoMode != PhotoMode.NIGHT &&
                        currentPhotoMode != PhotoMode.LONG_EXPOSURE
                    ) {
                        fbPreviewBuilder.setTargetFrameRate(fallbackRange)
                        fbC2Ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fallbackRange)
                        activePhotoPreviewFpsRange = fallbackRange
                    } else {
                        activePhotoPreviewFpsRange = null
                    }
                    val fbPreview = fbPreviewBuilder.build().also {
                        it.surfaceProvider = binding.previewView.surfaceProvider
                    }
                    activePreview = fbPreview
                    try {
                        provider.bindToLifecycle(cameraStay, fallbackSelector, fbPreview, fallbackCapture).also {
                            activePhotoUsingUltraHdr = fbRequestedUhdr
                        }
                    } catch (_: Exception) {
                        // 2° Fallback intermedio: 30 fps fissi MANTENENDO Ultra HDR 10-bit se richiesto
                        val boundUhdr30 = if (fbRequestedUhdr) {
                            try {
                                provider.unbindAll()
                                val fb30Range = Range(30, 30)
                                val fb30PrevBuilder = Preview.Builder()
                                    .setResolutionSelector(previewResolutionSelector)
                                    .setTargetRotation(getCurrentDisplayRotation())
                                fb30PrevBuilder.setTargetFrameRate(fb30Range)
                                Camera2Interop.Extender(fb30PrevBuilder)
                                    .setSessionCaptureCallback(liveTelemetryCallback)
                                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fb30Range)
                                val fb30Prev = fb30PrevBuilder.build().also {
                                    it.surfaceProvider = binding.previewView.surfaceProvider
                                }
                                activePreview = fb30Prev
                                activePhotoPreviewFpsRange = fb30Range
                                provider.bindToLifecycle(cameraStay, fallbackSelector, fb30Prev, fallbackCapture).also {
                                    activePhotoUsingUltraHdr = true
                                }
                            } catch (_: Exception) {
                                null
                            }
                        } else {
                            null
                        }
                        if (boundUhdr30 != null) {
                            boundUhdr30
                        } else {
                        // 3° Fallback ultimo stadio: JPEG SDR sicuro senza vincoli FPS né Ultra HDR
                        provider.unbindAll()
                        activeExtensionMode = ExtensionMode.NONE
                        activePhotoPreviewFpsRange = null
                        activePhotoUsingUltraHdr = false
                        val safeCapture = ImageCapture.Builder()
                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                            .setJpegQuality(if (maxMediaQualityEnabled) 100 else 98)
                            .setTargetRotation(currentTargetRotation)
                            .setResolutionSelector(captureResolutionSelector)
                            .setFlashMode(mapImageCaptureFlashMode())
                            .build()
                            .also { imageCapture = it }
                        val safePreviewBuilder = Preview.Builder()
                            .setResolutionSelector(previewResolutionSelector)
                            .setTargetRotation(getCurrentDisplayRotation())
                        Camera2Interop.Extender(safePreviewBuilder)
                            .setSessionCaptureCallback(liveTelemetryCallback)
                        val safePreview = safePreviewBuilder.build().also {
                            it.surfaceProvider = binding.previewView.surfaceProvider
                        }
                        activePreview = safePreview
                        provider.bindToLifecycle(cameraStay, baseSelector, safePreview, safeCapture)
                        }
                    }
                    }
                }
            }

            camera = boundCamera
            if (isTrial) followForDiary(boundCamera)
            imageCapture?.setFlashMode(mapImageCaptureFlashMode())
            watchViewfinder(boundCamera)
            inspectCameraCapabilities(boundCamera)
            observeZoomState(boundCamera)
            tuneZoomFollower()

            // Applica zoom iniziale coerente con la modalità scelta
            macroWatch.reset()
            macroShown = macroOn
            sendZoomAfterStart()
            boundCamera.cameraControl.enableTorch(flashMode == FlashMode.TORCH)

            isAfAeLocked = false
            nightFocusHeld = false
            applyCamera2ProControls()
            if (continuousAutoFocusEnabled && heldFocus == null) {
                scheduleAutoRefocus(350L)
            }
            syncZoomBar()
            applyLiveStylePreview()
            refreshScreen()
            if (isQuickVideoRebindSession && pendingStartQuickVideoAfterBind) {
                pendingStartQuickVideoAfterBind = false
                if (quickHoldFingerDown || isQuickVideoLocked) {
                    startQuickVideoRecordingInternal()
                } else {
                    isQuickVideoRebindSession = false
                    isQuickVideoRecording = false
                    hideQuickVideoLockPill()
                    syncStage()
                    refreshNow()
                    bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
                    hideCrispWhenLive()
                    return
                }
            } else {
                showStatus(sessionSummary() + if (usedVideoFpsFallback) " (ripiego)" else "")
            }
        } catch (e: Exception) {
            fadeOutTransitionSnapshot()
            shotLog.event("aggancio fallito: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
            if (!simpleSession && !isDestroyed) {
                // Ultima possibilità prima di lasciare il mirino nero: la configurazione più semplice che c'è
                bindSimpleSession()
            } else {
                notice("Questa fotocamera non risponde: chiudi le altre app e riprova", 5_000L)
            }
        }
    }

    /** Mirino e video passano insieme dal nostro programma grafico: zoom fluido, colori curati e stile, uguali nel filmato. */
    private fun bindGraded(provider: ProcessCameraProvider, selector: CameraSelector, preview: Preview, video: VideoCapture<Recorder>): Camera {
        val processor = videoGraphics()
        processor.viewfinder.restart()
        syncVideoGlProcessorUniforms(processor)
        processor.setLook(currentLook)
        val group = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(video)
            .addEffect(AppleGradeVideoEffect(processor, Consumer { }))
            .build()
        return try {
            val bound = provider.bindToLifecycle(cameraStay, selector, group)
            activeVideoGlProcessor = processor
            isVideoGlEffectActive = true
            isZoomSyncActive = zoomSyncEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            bound
        } catch (_: Exception) {
            processor.release()
            videoProcessor = null
            activeVideoGlProcessor = null
            isVideoGlEffectActive = false
            isZoomSyncActive = false
            provider.unbindAll()
            provider.bindToLifecycle(cameraStay, selector, preview, video)
        }
    }

    private fun hasCamera(selector: CameraSelector): Boolean = try {
        cameraProvider?.hasCamera(selector) != false
    } catch (_: Exception) {
        true
    }

    /** Messaggio leggibile per gli errori che la fotocamera segnala da sola. Null = nessun problema. */
    private fun cameraProblem(state: CameraState?): String? = when (state?.error?.code) {
        null -> null
        CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE ->
            "La fotocamera è usata da un'altra app • chiudila e torna qui"
        CameraState.ERROR_CAMERA_DISABLED -> "La fotocamera è disattivata nelle impostazioni del telefono"
        CameraState.ERROR_CAMERA_FATAL_ERROR -> "La fotocamera non risponde • riavvia il telefono"
        CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> "Spegni Non disturbare per usare la fotocamera"
        else -> null
    }

    /**
     * Controlla che dopo l'aggancio arrivino davvero immagini. Se non arrivano riprova una volta con la sessione
     * semplice; se la fotocamera è occupata o guasta lo dice, invece di lasciare un rettangolo nero senza spiegazioni.
     */
    private fun watchViewfinder(bound: Camera) {
        viewfinderCheck?.let { mainHandler.removeCallbacks(it) }
        videoFramesAtBind = activeVideoGlProcessor?.framesRendered ?: 0L
        val since = SystemClock.elapsedRealtime()
        val check = object : Runnable {
            override fun run() {
                if (viewfinderCheck !== this || camera !== bound || isDualStreamZoomActive || directCaptureRunning) return
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                val streaming = binding.previewView.previewStreamState.value == PreviewView.StreamState.STREAMING
                val drawn = !isVideoGlEffectActive || (activeVideoGlProcessor?.framesRendered ?: 0L) != videoFramesAtBind
                if (streaming && drawn) return
                val state = bound.cameraInfo.cameraState.value
                val problem = cameraProblem(state)
                val now = SystemClock.elapsedRealtime()
                // Una registrazione o uno scatto in corso non si interrompono mai per riagganciare la fotocamera
                val busy = activeRecording != null || isClosingVideo || isCapturing || activeCountdown != null
                // Se il sensore manda fotogrammi la sessione è viva: forse è solo lento il disegno, e si aspetta di più
                val patience = if (now - lastTelemetryMs < 2_000L) 10_000L else 5_000L
                when {
                    problem != null -> {
                        shotLog.event("mirino fermo: ${state?.type} errore ${state?.error?.code}")
                        showStatus(problem)
                        notice(problem, 4_000L)
                        mainHandler.postDelayed(this, 4_000L)
                    }
                    busy -> mainHandler.postDelayed(this, 1_000L)
                    now - since < patience && state?.error?.code != CameraState.ERROR_STREAM_CONFIG ->
                        mainHandler.postDelayed(this, 500L)
                    !simpleSession -> {
                        shotLog.event("mirino senza immagini (${state?.type}, effetto video disegna=$drawn): sessione semplice")
                        bindSimpleSession()
                    }
                    else -> {
                        shotLog.event("mirino senza immagini anche con la sessione semplice (${state?.type})")
                        notice("La fotocamera non dà immagini: chiudi le altre app o riavvia il telefono", 6_000L)
                    }
                }
            }
        }
        viewfinderCheck = check
        mainHandler.postDelayed(check, 2_500L)
    }

    /**
     * Aggancia Foto con il mirino a zoom sincronizzato. Ritorna null (e lascia tutto sganciato) se l'effetto non è
     * disponibile: in quel caso il chiamante usa il bind classico.
     */
    private fun bindPhotoWithZoomSync(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        preview: Preview,
        capture: ImageCapture
    ): Camera? {
        val processor = zoomSyncProcessor ?: return null
        processor.viewfinder.restart()
        zoomSyncFramesAtBind = processor.framesRendered
        zoomSyncBoundMs = SystemClock.elapsedRealtime()
        firstTelemetryMs = 0L
        return try {
            val group = UseCaseGroup.Builder()
                .addUseCase(preview)
                .addUseCase(capture)
                .addEffect(ZoomSyncPreviewEffect(processor))
                .build()
            provider.bindToLifecycle(cameraStay, selector, group).also {
                isZoomSyncActive = true
                mainHandler.postDelayed(zoomSyncWatchdogRunnable, 2600L)
                mainHandler.postDelayed(zoomProbe, 300L)
            }
        } catch (e: Exception) {
            shotLog.event("mirino fluido rifiutato (${extensionLabel(activeExtensionMode)}): ${e.message.orEmpty().take(120)}")
            provider.unbindAll()
            null
        }
    }

    /** True se per questo aggancio si può usare il mirino a zoom fluido. Prepara la scheda grafica, se non è già pronta. */
    private fun fluidViewfinderWanted(): Boolean {
        if (!zoomSyncEnabled || zoomSyncFailedThisSession || simpleSession || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (zoomSyncKey in zoomSyncRefused) return false
        val processor = zoomSyncProcessor ?: ZoomSyncPreviewProcessor().also {
            it.viewfinder.log = viewfinderLog
            it.viewfinder.pace = workPace()
            it.viewfinder.shrink = ::fitViewfinder
            zoomSyncProcessor = it
        }
        if (processor.viewfinder.prepare(timeoutMs = 900L)) return true
        // Se è solo lenta si riprova al prossimo aggancio
        if (processor.viewfinder.isUnavailable) zoomSyncFailedThisSession = true
        return false
    }

    /**
     * Foto Ultra HDR fatta dal telefono, con il mirino a zoom fluido acceso.
     *
     * CameraX rifiuta la coppia "Ultra HDR + effetto" qualunque sia l'effetto, perché non sa applicarne uno a una foto HDR.
     * Il mirino fluido però disegna solo il mirino: la foto non la tocca. Chiedendo direttamente il formato della foto la
     * sessione è la stessa e funziona. Prima, con Ultra HDR acceso nelle impostazioni, l'aggancio falliva e l'app
     * ripiegava sul mirino classico, a scatti, su tutte le fotocamere e fino alla chiusura.
     */
    @SuppressLint("RestrictedApi")
    private fun askUltraHdrBesideEffects(builder: ImageCapture.Builder) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        builder.setBufferFormat(ImageFormat.JPEG_R)
        builder.setDynamicRange(DynamicRange.UNSPECIFIED)
    }

    /**
     * CameraX, quando si chiede un mirino a 60 fps, può scegliere una foto più piccola che regga quella velocità.
     * Qui restano solo le dimensioni vicine a quella richiesta: il primo elemento è già il preferito.
     */
    private val fullSizePhotosOnly = ResolutionFilter { sizes, _ ->
        val wanted = sizes.firstOrNull()?.let { it.width.toLong() * it.height } ?: 0L
        sizes.filter { it.width.toLong() * it.height * 100 >= wanted * 85 }
    }

    /**
     * Richiesta della sola foto (il mirino non cambia).
     *
     * Con CAPTURE_MODE_MAXIMIZE_QUALITY CameraX rifà fuoco e pre-esposizione prima di ogni scatto e aspetta fino a un
     * secondo; l'elaborazione del telefono però è la stessa. Qui lo scatto parte subito e al fuoco pensa
     * [whenCameraSettles], che aspetta solo se serve davvero.
     *
     * Rumore, contorni e toni restano dichiarati in "alta qualità" e ZSL attivo: sono le condizioni con cui il driver
     * dei Pixel usa più fotogrammi per una foto, anche se per il mirino si chiedono impostazioni veloci.
     */
    private fun tunePhotoRequest(builder: ImageCapture.Builder, provider: ProcessCameraProvider, selector: CameraSelector) {
        if (activeExtensionMode != ExtensionMode.NONE) {
            // Notturna e HDR+ di Google gestiscono da sole tutta la sequenza
            builder.setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            return
        }
        builder.setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        try {
            val info = Camera2CameraInfo.from(provider.getCameraInfo(selector))
            fun has(key: CameraCharacteristics.Key<IntArray>, mode: Int): Boolean =
                info.getCameraCharacteristic(key)?.contains(mode) == true
            val hqNoise = has(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
            )
            val hqEdge = has(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
            val hqTone = has(
                CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES,
                CameraMetadata.TONEMAP_MODE_HIGH_QUALITY
            )
            val zeroLag = currentPhotoMode != PhotoMode.LONG_EXPOSURE
            builder.camera2Interop {
                if (hqNoise) {
                    setStillCaptureRequestOption(
                        CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
                    )
                }
                if (hqEdge) {
                    setStillCaptureRequestOption(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
                }
                if (hqTone) {
                    setStillCaptureRequestOption(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)
                }
                setStillCaptureRequestOption(CaptureRequest.CONTROL_ENABLE_ZSL, zeroLag)
                setStillCaptureCallback(ContextCompat.getMainExecutor(this@MainActivity), stillResultCallback)
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Macro su Auto: se il soggetto è più vicino di quanto la lente principale riesca a mettere a fuoco si passa alla
     * grandangolare, con la stessa inquadratura; quando si allontana si torna indietro. Vedi [MacroWatch].
     */
    private fun watchMacro(result: TotalCaptureResult) {
        if (macroChoice != MacroChoice.AUTO || isCapturing || !macroPossible()) return
        val distance = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: return
        val slot = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)?.let { physicalIdToSlot[it] }
        // Il telefono ci è già passato da solo, o con questo zoom riprende comunque la grandangolare
        if (!macroOn && (slot == RearSensorSlot.ULTRAWIDE || desiredZoomRatio < 0.98f)) return
        val af = result.get(CaptureResult.CONTROL_AF_STATE)
        val sharp = af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED || af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
        val before = macroWatch.near
        val near = macroWatch.update(
            System.nanoTime(), distance, minFocusDistance, macroOn && slot != RearSensorSlot.MAIN, sharp,
            lastAutoIso >= 1600 && lastAutoExposureNs >= 30_000_000L
        )
        if (near != before) mainHandler.post { syncMacro() }
    }

    /** La Macro si accende o si spegne: cambia la lente, non l'inquadratura. */
    private fun syncMacro() {
        val on = macroOn
        if (on == macroShown || isDestroyed) return
        macroShown = on
        // Il mirino deve aspettarsi il cambio di lente, per raccordare le due immagini
        tuneZoomFollower(lenses = !on)
        mainHandler.removeCallbacks(retuneZoomRunnable)
        mainHandler.postDelayed(retuneZoomRunnable, 900L)
        if (zoomAnimator?.isRunning != true && !isSmoothZoomLoopRunning) applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false)
        if (continuousAutoFocusEnabled && !isAfAeLocked) scheduleAutoRefocus(if (on) 240L else 420L)
        refreshScreen()
    }

    private fun setMacroChoice(choice: MacroChoice) {
        macroChoice = choice
        macroWatch.reset()
        syncMacro()
        refreshScreen()
    }

    private val stillResultCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            shotLog.onStillResult(result)
            if (stillTakenNs == 0L) {
                stillTakenNs = (result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L) + (result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L) / 2
            }
        }
    }
    /** A metà della posa dell'ultima foto, secondo l'orologio della fotocamera; zero finché non si sa. */
    private var stillTakenNs = 0L

    /**
     * Esegue [action] appena fuoco ed esposizione sono fermi, cioè quasi sempre subito. Aspetta al massimo
     * [focusTimeoutMs] per il fuoco, e solo finché la lente si sposta: cercando il fuoco il telefono resta "in ricerca" anche quando
     * l'ha già trovato, e sul Pixel 11 Pro XL ogni scatto partiva 0,1-0,35 s dopo il tocco. Per la luce 80 ms.
     */
    private fun whenCameraSettles(focusTimeoutMs: Long, action: () -> Unit) {
        val started = SystemClock.elapsedRealtime()
        val poll = object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                val waited = now - started
                val fresh = activeExtensionMode == ExtensionMode.NONE && now - lastTelemetryMs < 400L
                val focusing = fresh && lensMoving && continuousAutoFocusEnabled && heldFocus == null && minFocusDistance > 0f &&
                    (lastAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN ||
                        lastAfState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN)
                val metering = fresh && manualIso == null && manualShutterNs == null &&
                    lastAeState == CaptureResult.CONTROL_AE_STATE_SEARCHING
                if ((focusing && waited < focusTimeoutMs) || (metering && waited < 80L)) {
                    mainHandler.postDelayed(this, 12L)
                } else {
                    action()
                }
            }
        }
        poll.run()
    }

    private fun inspectCameraCapabilities(boundCamera: Camera) {
        val info = boundCamera.cameraInfo

        val expState = info.exposureState
        if (expState.isExposureCompensationSupported) {
            evRange = expState.exposureCompensationRange
            evStep = expState.exposureCompensationStep.toFloat()
        } else {
            evRange = Range(0, 0)
            evStep = 1f / 3f
        }

        val facts = activeFacts
        // Anche quelli dell'altra fotocamera: leggendoli girandola, nei video, l'animazione si fermava un attimo
        val other = cameraProvider?.let { CameraFacts.of(it, if (isFrontCamera) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA) }
        val unread = listOfNotNull(facts, other).filter { it.video == null }
        if (unread.isNotEmpty()) {
            // In Foto i limiti del video servono solo al pannello Impostazioni: si leggono senza fermare il mirino
            Thread({
                for (f in unread) f.readVideo()
                runOnUiThread { if (!isDestroyed && activeFacts === facts) refreshScreen() }
            }, "GcamPro-Limiti").start()
        }

        if (!isVideoMode) {
            val baseSupportsUhdr = try {
                val baseInfo = cameraProvider?.getCameraInfo(getBaseCameraSelector()) ?: info
                ImageCapture.getImageCaptureCapabilities(baseInfo)
                    .supportedOutputFormats
                    .contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
            } catch (_: Exception) {
                try {
                    ImageCapture.getImageCaptureCapabilities(info)
                        .supportedOutputFormats
                        .contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                } catch (_: Exception) {
                    false
                }
            }
            // Se questa fotocamera non lo offre qui non si usa, ma la scelta resta: tornando all'altra deve essere ancora acceso
            supportsUltraHdr = baseSupportsUhdr
        }

        try {
            val c2Info = Camera2CameraInfo.from(info)
            activeBoundCameraId = c2Info.cameraId
            val camManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            val lockedPhysId = if (!isFrontCamera && selectedRearSensor != RearSensorSlot.AUTO) {
                discoveredRearSensors[selectedRearSensor]?.physicalId
            } else {
                null
            }
            val physChars = if (lockedPhysId != null && camManager != null) {
                try {
                    camManager.getCameraCharacteristics(lockedPhysId)
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }

            isoRange = physChars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                ?: Range(50, 3200)
            exposureTimeRange = physChars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                ?: Range(100_000L, 1_000_000_000L)
            minFocusDistance = physChars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                ?: 0f
            val oisModes = physChars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?: IntArray(0)
            val currentLensOis = oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
            supportsOis = if (!isFrontCamera) {
                currentLensOis || getRearSensorsSupportingOis().isNotEmpty()
            } else {
                currentLensOis
            }
            val videoStabModes = physChars?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                ?: IntArray(0)
            supportsPreviewStabilization = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                videoStabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)
            supportsZoomSettingsOverride = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val overrides = physChars?.get(CameraCharacteristics.CONTROL_AVAILABLE_SETTINGS_OVERRIDES)
                    ?: c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_SETTINGS_OVERRIDES)
                    ?: IntArray(0)
                overrides.contains(CameraMetadata.CONTROL_SETTINGS_OVERRIDE_ZOOM)
            } else {
                false
            }
            val abModes = physChars?.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES)
                ?: IntArray(0)
            supportsHqAberration = abModes.contains(CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
            supportsFastAberration = abModes.contains(CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST)

            val shadingModes = physChars?.get(CameraCharacteristics.SHADING_AVAILABLE_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.SHADING_AVAILABLE_MODES)
                ?: IntArray(0)
            supportsHqShading = shadingModes.contains(CameraMetadata.SHADING_MODE_HIGH_QUALITY)
            supportsFastShading = shadingModes.contains(CameraMetadata.SHADING_MODE_FAST)

            val hotPixelModes = physChars?.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES)
                ?: IntArray(0)
            supportsHqHotPixel = hotPixelModes.contains(CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY)
            supportsFastHotPixel = hotPixelModes.contains(CameraMetadata.HOT_PIXEL_MODE_FAST)

            val tonemapModes = physChars?.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
                ?: IntArray(0)
            supportsHqTonemap = tonemapModes.contains(CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)
            supportsFastTonemap = tonemapModes.contains(CameraMetadata.TONEMAP_MODE_FAST)

            val distModes = physChars?.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
                ?: IntArray(0)
            supportsHqDistortion = distModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)
            supportsFastDistortion = distModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_FAST)

            val nrModes = physChars?.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                ?: IntArray(0)
            supportsHqNoiseReduction = nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            supportsFastNoiseReduction = nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST)

            val edgeModes = physChars?.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                ?: IntArray(0)
            supportsHqEdge = edgeModes.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY)
            supportsFastEdge = edgeModes.contains(CameraMetadata.EDGE_MODE_FAST)
            supportsEdgeOff = edgeModes.contains(CameraMetadata.EDGE_MODE_OFF)

            antiFlickerMode = CameraFacts.antiFlicker(
                this,
                physChars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
                    ?: c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
            )

            supportsAwbLock = (physChars?.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)) == true

            activeAvailableFpsRanges = physChars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList()
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList()
                ?: emptyList()

            val streamMap = physChars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: c2Info.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val stdSizes = streamMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            val hiResSizes = streamMap?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            val maxResSizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (physChars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                    ?: c2Info.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION))
                    ?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            } else {
                emptyList()
            }
            val maxPixels = (stdSizes + hiResSizes + maxResSizes).maxOfOrNull { it.width.toLong() * it.height.toLong() } ?: 0L
            sensorSupportsHighRes50Mp = maxPixels >= 20_000_000L
            currentSensorSupportsRaw = resolveRawCameraIdForCapture() != null
        } catch (_: Exception) {
        }

        refreshScreen()
        if (isSettingsPanelVisible) {
            refreshScreen()
        }
        refreshScreen()
    }

    /** Quante immagini al secondo chiedere al mirino in Foto. Null = decide il telefono (Notturna, posa lunga). */
    private fun photoPreviewRange(facts: CameraFacts?, size: Size): Range<Int>? {
        if (activeExtensionMode != ExtensionMode.NONE || facts == null) return null
        if (currentPhotoMode == PhotoMode.NIGHT || currentPhotoMode == PhotoMode.LONG_EXPOSURE) return null
        // Una sola per tutte le lenti, decisa qui: cambiarla a metà di uno zoom fermerebbe il mirino
        photoRanges = facts.fps
        photoReaches60 = CameraChoices.streamReaches(facts.minFrameNs(size.width, size.height), 60)
        return photoRangeNow()
    }

    /** La luce è cambiata: si va a 60 immagini al secondo, o si torna a 30 per farne entrare di più. */
    private fun retunePhotoRate() {
        if (isVideoMode || isCapturing || zoomAnimator != null || zoomFollower?.model?.isSteady(System.nanoTime()) == false) return
        val next = photoRangeNow() ?: return
        if (next == activePhotoPreviewFpsRange) return
        viewfinderLog?.note("mirino da ${activePhotoPreviewFpsRange} a $next immagini al secondo")
        activePhotoPreviewFpsRange = next
        applyCamera2ProControls()
    }

    private var photoReaches60 = false
    private var photoRanges: List<CameraChoices.Fps> = emptyList()

    /** L'intervallo di immagini al secondo del mirino in Foto con la luce che c'è. */
    private fun photoRangeNow(): Range<Int>? = CameraChoices.photoRange(
        photoRanges, photoReaches60,
        dim = lowLightFluidityEngine.getCurrentTier() == LowLightFluidityEngine.LightTier.LOW_LIGHT, dark = isVeryDark()
    )?.let { Range(it.low, it.high) }

    /**
     * Intervallo di fps per un video, preso solo tra quelli che QUESTA fotocamera dichiara. Null = decide il telefono.
     * Chiedere valori fuori elenco (es. 60-60 a una frontale da 30) su alcuni telefoni lascia il mirino nero.
     */
    private fun videoFpsRange(targetFps: Int): Range<Int>? = activeFacts?.videoRange(targetFps)

    private fun resolveRawCameraIdForCapture(): String? {
        if (!isFrontCamera) {
            if (selectedRearSensor != RearSensorSlot.AUTO) {
                val directId = discoveredRearSensors[selectedRearSensor]?.openableCameraId
                if (directId != null && rawCaptureHelper.supportsRaw(directId)) {
                    return directId
                }
            } else {
                val zoneSlot = when (zoomToOpticalZone(desiredZoomRatio)) {
                    0 -> RearSensorSlot.ULTRAWIDE
                    2 -> RearSensorSlot.TELEPHOTO
                    else -> RearSensorSlot.MAIN
                }
                val zoneId = discoveredRearSensors[zoneSlot]?.openableCameraId
                if (zoneId != null && rawCaptureHelper.supportsRaw(zoneId)) {
                    return zoneId
                }
            }
        }
        val boundId = activeBoundCameraId
        if (boundId != null && rawCaptureHelper.supportsRaw(boundId)) {
            return boundId
        }
        return null
    }

    private val frontZoom: FrontZoom get() = if (isVideoMode) FrontZoom.VIDEO else FrontZoom.PHOTO

    private fun frontDisplayToHardwareZoom(displayZoom: Float): Float =
        frontZoom.toHardware(displayZoom, minZoomRatio, maxHardwareZoomRatio)

    private fun getActiveZoomMilestones(): FloatArray {
        return when {
            isFrontCamera -> frontZoom.stops
            isRearPortraitMode() -> {
                val midTele = getMidTelePresetZoom()
                if (hasPhysicalTelephoto()) {
                    floatArrayOf(1f, 2f, midTele)
                } else {
                    floatArrayOf(1f, 2f)
                }
            }
            isVideoMode -> {
                val uw = ((getEffectiveMinDisplayZoom() * 10f).roundToInt() / 10f).coerceIn(0.5f, 0.8f)
                val maxVidZ = getEffectiveMaxContinuousZoom()
                val midTele = getMidTelePresetZoom()
                val rawStops = if (getEffectiveMinDisplayZoom() < 0.92f) {
                    if (hasPhysicalTelephoto()) listOf(uw, 1f, 2f, midTele, 10f, 20f) else listOf(uw, 1f, 2f, 5f, 8f)
                } else {
                    if (hasPhysicalTelephoto()) listOf(1f, 2f, midTele, 10f, 20f) else listOf(1f, 2f, 5f, 8f)
                }
                rawStops.filter { it <= maxVidZ + 0.05f }.ifEmpty { listOf(1f, 2f) }.toFloatArray()
            }
            else -> {
                val uw = ((getEffectiveMinDisplayZoom() * 10f).roundToInt() / 10f).coerceIn(0.5f, 0.8f)
                val maxZ = getEffectiveMaxContinuousZoom()
                val midTele = getMidTelePresetZoom()
                val baseStops = if (getEffectiveMinDisplayZoom() < 0.92f) {
                    listOf(uw, 1f, 2f, midTele, 10f, 20f, 30f, 50f, 80f, 120f)
                } else {
                    listOf(1f, 2f, midTele, 10f, 20f, 30f, 50f, 80f, 120f)
                }
                baseStops.filter { it <= maxZ + 0.05f }.ifEmpty { listOf(1f, 2f) }.toFloatArray()
            }
        }
    }

    private fun getEffectiveMinDisplayZoom(): Float {
        if (isFrontCamera) return frontZoom.wide
        if (isRearPortraitMode() && !isBoundDirectlyToPhysicalSensor) {
            return when (selectedRearSensor) {
                RearSensorSlot.TELEPHOTO -> getTelephotoOpticalZoom().coerceIn(minZoomRatio, max(maxHardwareZoomRatio, 5.0f))
                else -> 1.0f.coerceAtLeast(minZoomRatio)
            }
        }
        val uwZoom = getUltrawideOpticalZoom()
        if (isBoundDirectlyToPhysicalSensor) return (minZoomRatio * directSensorOpticalFactor).coerceAtLeast(uwZoom)
        return when (selectedRearSensor) {
            RearSensorSlot.AUTO -> minZoomRatio.coerceAtLeast(0.5f)
            RearSensorSlot.ULTRAWIDE -> minZoomRatio.coerceAtLeast(0.5f)
            RearSensorSlot.MAIN -> 1.0f.coerceAtLeast(minZoomRatio)
            RearSensorSlot.TELEPHOTO -> getTelephotoOpticalZoom().coerceIn(minZoomRatio, max(maxHardwareZoomRatio, 5.0f))
            RearSensorSlot.MACRO -> 1.0f.coerceAtLeast(minZoomRatio)
        }
    }

    private fun getEffectiveMaxDisplayZoom(): Float {
        if (isFrontCamera) return frontZoom.most(minZoomRatio, maxHardwareZoomRatio)
        val uwZoom = getUltrawideOpticalZoom()
        val maxDeviceZoom = getEffectiveMaxContinuousZoom()
        val hasTele = hasPhysicalTelephoto()
        if (isBoundDirectlyToPhysicalSensor) {
            return when (selectedRearSensor) {
                RearSensorSlot.ULTRAWIDE -> max(maxHardwareZoomRatio * uwZoom, 2.0f).coerceAtMost(maxDeviceZoom)
                RearSensorSlot.MAIN -> max(maxHardwareZoomRatio, 30.0f).coerceAtMost(maxDeviceZoom)
                RearSensorSlot.TELEPHOTO -> maxDeviceZoom
                RearSensorSlot.MACRO -> maxHardwareZoomRatio.coerceIn(1.0f, 4.0f)
                RearSensorSlot.AUTO -> maxDeviceZoom
            }
        }
        return when (selectedRearSensor) {
            RearSensorSlot.AUTO -> maxDeviceZoom
            RearSensorSlot.ULTRAWIDE -> 0.96f.coerceAtLeast(minZoomRatio)
            RearSensorSlot.MAIN -> {
                val teleCutoff = (getTelephotoOpticalZoom() - 0.08f).coerceAtLeast(1.8f)
                if (hasTele) teleCutoff.coerceAtMost(max(maxHardwareZoomRatio, teleCutoff)) else maxDeviceZoom
            }
            RearSensorSlot.TELEPHOTO -> maxDeviceZoom
            RearSensorSlot.MACRO -> maxHardwareZoomRatio.coerceIn(1.0f, 4.0f)
        }
    }

    /**
     * Fin dove arriva lo zoom di ogni fotocamera, davanti e dietro. Girandola valevano ancora i limiti dell'altra finché la nuova non si era
     * aperta: tornando dietro la barra scriveva per un attimo 0,8 al posto di 0,5.
     */
    private val zoomLimits = HashMap<Boolean, Pair<Float, Float>>()

    private fun keepZoomLimits() {
        if (!isBoundDirectlyToPhysicalSensor) zoomLimits[isFrontCamera] = minZoomRatio to maxHardwareZoomRatio
    }

    private var zoomStates: LiveData<ZoomState>? = null

    private fun observeZoomState(boundCamera: Camera) {
        boundCamera.cameraInfo.zoomState.value?.let { initialState ->
            minZoomRatio = initialState.minZoomRatio
            maxHardwareZoomRatio = initialState.maxZoomRatio
            if (!isFrontCamera && !isBoundDirectlyToPhysicalSensor) rearMinZoom = minZoomRatio
            keepZoomLimits()
        }
        // La stessa fotocamera si riapre tante volte: l'ascolto di prima va tolto, se no ne resta uno per ogni cambio di modalità
        zoomStates?.removeObservers(this)
        zoomStates = boundCamera.cameraInfo.zoomState
        boundCamera.cameraInfo.zoomState.observe(this) { state ->
            if (boundCamera != camera) return@observe
            val rangeChanged = abs(minZoomRatio - state.minZoomRatio) > 0.005f ||
                abs(maxHardwareZoomRatio - state.maxZoomRatio) > 0.005f
            if (!rangeChanged) return@observe

            minZoomRatio = state.minZoomRatio
            if (!isFrontCamera && !isBoundDirectlyToPhysicalSensor) rearMinZoom = minZoomRatio
            maxHardwareZoomRatio = state.maxZoomRatio
            keepZoomLimits()
            tuneZoomFollower()
            syncZoomBar()
            val zoomBusy = zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning
            if (isFrontCamera && !zoomBusy) {
                applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false)
            } else if (!zoomBusy) {
                refreshScreen()
            }
        }
    }

    private fun zoomToOpticalZone(z: Float): Int {
        val teleEntry = if (getTelephotoOpticalZoom() < 3.0f) {
            (getTelephotoOpticalZoom() - 0.05f).coerceAtLeast(1.8f)
        } else {
            4.92f
        }
        return when {
            z < 0.98f -> 0  // Ultra-grandangolare
            !hasPhysicalTelephoto() || z < teleEntry -> 1  // Principale
            else -> 2       // Teleobiettivo ottico (2x su OnePlus 13R, 5x+ su Pixel Pro)
        }
    }

    // Isteresi sui punti di cambio lente fisica (evita scatti / ping-pong sfiorando 1x o tele 2x/5x)
    private fun zoomToOpticalZoneWithHysteresis(z: Float, currentZone: Int): Int {
        if (!hasPhysicalTelephoto()) {
            return when (currentZone) {
                0 -> if (z >= 1.02f) 1 else 0
                else -> if (z <= 0.94f) 0 else 1
            }
        }
        val teleZoom = getTelephotoOpticalZoom()
        val teleUp = if (teleZoom < 3.0f) teleZoom + 0.03f else 5.04f
        val teleDown = if (teleZoom < 3.0f) (teleZoom - 0.12f).coerceAtLeast(1.7f) else 4.72f
        return when (currentZone) {
            0 -> when {
                z >= teleUp -> 2
                z >= 1.02f -> 1
                else -> 0
            }
            1 -> when {
                z >= teleUp -> 2
                z <= 0.94f -> 0
                else -> 1
            }
            else -> when {
                z <= 0.94f -> 0
                z <= teleDown -> 1
                else -> 2
            }
        }
    }

    private fun startZoomSeamBridge(atZoom: Float) {
        if (isFrontCamera || isBoundDirectlyToPhysicalSensor) return
        val now = System.currentTimeMillis()
        if (now - seamLastTriggerMs < 210L) return
        val rawBmp = binding.previewView.bitmap ?: return

        seamLastTriggerMs = now
        mainHandler.removeCallbacks(zoomSeamForceDissolveRunnable)
        binding.ivZoomSeamOverlay.animate().cancel()

        val oldBmp = seamBitmap
        seamBitmap = rawBmp
        seamBaseZoom = atZoom.coerceAtLeast(0.5f)
        seamBaseScale = binding.previewView.scaleX.coerceAtLeast(1.0f)
        isZoomSeamActive = true
        seamWaitingForPhysicalSwitch = true

        binding.ivZoomSeamOverlay.apply {
            setImageBitmap(rawBmp)
            alpha = 1.0f
            scaleX = seamBaseScale
            scaleY = seamBaseScale
            translationX = binding.previewView.translationX
            translationY = binding.previewView.translationY
            visibility = View.VISIBLE
        }
        if (oldBmp != null && !oldBmp.isRecycled && oldBmp !== rawBmp) {
            oldBmp.recycle()
        }
        // Niente blocco AWB forzato sui cambi lente (evitava la dominante blu/fredda sui passaggi rapidi)
        // Fallback rapido di sicurezza (max 95ms) se il sensore impiega meno o non emette cambio ID fisico
        mainHandler.postDelayed(zoomSeamForceDissolveRunnable, 95L)
    }

    private fun updateZoomSeamOverlayScale(renderedZoom: Float) {
        if (!isZoomSeamActive || binding.ivZoomSeamOverlay.visibility != View.VISIBLE) return
        val ratio = (renderedZoom / seamBaseZoom.coerceAtLeast(0.5f)).coerceIn(0.86f, 2.8f)
        // Mai rimpicciolire sotto 1.0f per non mostrare bordi neri mentre si zooma indietro
        val targetScale = (seamBaseScale * ratio).coerceIn(1.0f, 3.4f)
        binding.ivZoomSeamOverlay.scaleX = targetScale
        binding.ivZoomSeamOverlay.scaleY = targetScale
        binding.ivZoomSeamOverlay.translationX = binding.previewView.translationX
        binding.ivZoomSeamOverlay.translationY = binding.previewView.translationY
    }

    private fun dissolveZoomSeamOverlay() {
        mainHandler.removeCallbacks(zoomSeamForceDissolveRunnable)
        seamWaitingForPhysicalSwitch = false
        if (!isZoomSeamActive && binding.ivZoomSeamOverlay.visibility != View.VISIBLE) return
        binding.ivZoomSeamOverlay.animate().cancel()
        binding.ivZoomSeamOverlay.animate()
            .alpha(0f)
            .setDuration(75L)
            .setInterpolator(iosPressInInterpolator)
            .withEndAction {
                isZoomSeamActive = false
                binding.ivZoomSeamOverlay.visibility = View.GONE
                binding.ivZoomSeamOverlay.alpha = 1f
                binding.ivZoomSeamOverlay.scaleX = 1f
                binding.ivZoomSeamOverlay.scaleY = 1f
                binding.ivZoomSeamOverlay.setImageBitmap(null)
                val old = seamBitmap
                seamBitmap = null
                if (old != null && !old.isRecycled) old.recycle()
            }
            .start()
    }

    private fun clearZoomSeamOverlayImmediate() {
        mainHandler.removeCallbacks(zoomSeamForceDissolveRunnable)
        isZoomSeamActive = false
        seamWaitingForPhysicalSwitch = false
        binding.ivZoomSeamOverlay.animate().cancel()
        binding.ivZoomSeamOverlay.visibility = View.GONE
        binding.ivZoomSeamOverlay.alpha = 1f
        binding.ivZoomSeamOverlay.scaleX = 1f
        binding.ivZoomSeamOverlay.scaleY = 1f
        binding.ivZoomSeamOverlay.setImageBitmap(null)
        val old = seamBitmap
        seamBitmap = null
        if (old != null && !old.isRecycled) old.recycle()
    }

    private fun stopSmoothZoomLoop() {
        isSmoothZoomLoopRunning = false
        isUserActivelyScrubbingZoom = false
        isPresetTapTransition = false
        Choreographer.getInstance().removeFrameCallback(smoothZoomFrameCallback)
    }

    /** Quante immagini al secondo si vedono durante gli zoom, e quanto costano: solo nella versione di prova. */
    private val screenPace: ScreenPace? by lazy {
        if (isTrial) ScreenPace(window).also { it.onLate = { late -> appDiary?.note("schermo", late) } } else null
    }

    private val zoomMeasured = object : Runnable {
        override fun run() {
            binding.previewView.display?.let { zoomFollower?.diary?.screen(it.refreshRate) }
            if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning) mainHandler.postDelayed(this, 500L) else screenPace?.zoomRests()
        }
    }

    private fun measureZoom() {
        val pace = screenPace ?: return
        pace.zoomStarts()
        mainHandler.removeCallbacks(zoomMeasured)
        mainHandler.postDelayed(zoomMeasured, 900L)
    }

    private fun setSmoothZoomTarget(targetZoom: Float, isScrubbing: Boolean, isPresetTap: Boolean = false) {
        val minAllowed = getEffectiveMinDisplayZoom()
        val maxAllowed = getEffectiveMaxDisplayZoom()
        val clamped = targetZoom.coerceIn(minAllowed, maxAllowed)

        zoomAnimator?.cancel()
        zoomAnimator = null

        val wasRunning = isSmoothZoomLoopRunning
        smoothZoomTarget = clamped
        isUserActivelyScrubbingZoom = isScrubbing
        if (isScrubbing) {
            isPresetTapTransition = false
        } else {
            isPresetTapTransition = isPresetTap
        }
        if (!wasRunning) {
            smoothZoomCurrent = desiredZoomRatio.coerceIn(minAllowed, maxAllowed)
            lastSmoothZoomFrameNs = 0L
            isSmoothZoomLoopRunning = true
            measureZoom()
            Choreographer.getInstance().postFrameCallback(smoothZoomFrameCallback)
        }
    }

    private fun finishSmoothZoomScrub() {
        isUserActivelyScrubbingZoom = false
        if (!isSmoothZoomLoopRunning) {
            applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false, throttleCamera = false)
        }
    }

    /** Lo zoom scelto: quello di arrivo, se ci si sta ancora andando. */
    private fun zoomGoal(): Float = when {
        zoomAnimator?.isRunning == true && presetTapTargetDisplayZoom != null -> presetTapTargetDisplayZoom!!
        isSmoothZoomLoopRunning -> smoothZoomTarget
        else -> desiredZoomRatio
    }

    private fun flushSmoothZoomForCapture() {
        zoomFollower?.model?.held = false
        val finalZ = zoomGoal()
        stopSmoothZoomLoop()
        zoomAnimator?.cancel()
        zoomAnimator = null
        isPresetTapTransition = false
        presetTapTargetDisplayZoom = null
        clearZoomSeamOverlayImmediate()
        applyHybridZoom(finalZ, allowMicroCrossfade = false, throttleCamera = false, usePredictiveGpuBridge = false, urgent = true)
    }

    // In Foto frontale (0.7x..1.05x) il sensore 42 MP resta fisso sul grandangolo nativo e lo zoom 0.7x <-> 1x
    // gira al 100% su GPU 120Hz: zero coda Camera2 HAL, zero lag anche su tocchi rapidissimi (identico a Pixel Camera stock).
    private fun shouldUsePureGpuFrontZoom(displayZoom: Float): Boolean {
        // Usa sempre lo zoom hardware nativo ISP sulla frontale (sia Foto che Ritratto):
        // elimina il ritaglio software 1,43x via BitmapRegionDecoder che tagliava il mento e riduceva i MP!
        return false
    }

    private fun stepSmoothZoomFrame(frameTimeNanos: Long) {
        val dtSec = if (lastSmoothZoomFrameNs == 0L) {
            0.016f
        } else {
            ((frameTimeNanos - lastSmoothZoomFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.004f, 0.045f)
        }
        lastSmoothZoomFrameNs = frameTimeNanos

        val minAllowed = getEffectiveMinDisplayZoom()
        val maxAllowed = getEffectiveMaxDisplayZoom()
        val target = smoothZoomTarget.coerceIn(minAllowed, maxAllowed)
        val current = smoothZoomCurrent.coerceIn(minAllowed, maxAllowed)

        val curLog = ln(current.toDouble()).toFloat()
        val targetLog = ln(target.toDouble()).toFloat()
        val logDiff = targetLog - curLog

        // Costante di tempo logaritmica reattiva: zero rimbalzi/pop-up su slider veloce e tap frontale
        val tauSec = when {
            isUserActivelyScrubbingZoom -> 0.014f
            isFrontCamera -> 0.024f
            else -> 0.030f
        }
        val alpha = 1f - exp((-dtSec / tauSec).toDouble()).toFloat()
        val stopThreshold = if (isPresetTapTransition) 0.0035f else 0.0015f
        val nextZoom = if (abs(logDiff) < stopThreshold && !isUserActivelyScrubbingZoom) {
            target
        } else {
            exp((curLog + logDiff * alpha).toDouble()).toFloat().coerceIn(minAllowed, maxAllowed)
        }
        smoothZoomCurrent = nextZoom

        val arrived = !isUserActivelyScrubbingZoom && abs(logDiff) < stopThreshold

        applyHybridZoom(
            targetZoom = nextZoom,
            allowMicroCrossfade = false,
            throttleCamera = !arrived,
            usePredictiveGpuBridge = false,
            skipCameraDispatch = false
        )

        if (arrived) {
            stopSmoothZoomLoop()
            applyHybridZoom(target, allowMicroCrossfade = false, throttleCamera = false, usePredictiveGpuBridge = false)
        }
    }

    // Zoom continuo ibrido 120Hz (Frontale GPU/HAL + Posteriore 0.5x -> 120x salto diretto sui preset + ponte fluido in scrub)
    private fun applyHybridZoom(
        targetZoom: Float,
        allowMicroCrossfade: Boolean,
        throttleCamera: Boolean = false,
        usePredictiveGpuBridge: Boolean = false,
        skipCameraDispatch: Boolean = false,
        cameraLeadZoom: Float? = null,
        cameraLeadHardware: Float? = null,
        urgent: Boolean = false
    ) {
        val boundCamera = camera
        if (boundCamera == null && !isDualStreamZoomActive && dualStreamController?.isOpening != true) return
        val minAllowed = getEffectiveMinDisplayZoom()
        val maxAllowed = getEffectiveMaxDisplayZoom()
        val clamped = targetZoom.coerceIn(minAllowed, maxAllowed)
        val prevZoom = desiredZoomRatio

        val newZone = if (allowMicroCrossfade) {
            zoomToOpticalZoneWithHysteresis(clamped, lastOpticalLensZone)
        } else {
            zoomToOpticalZone(clamped)
        }
        val lockLogicalUwMacro = isMacroLockedToUw(clamped)
        val logicalMacroUwCap = 0.95f.coerceAtLeast(minZoomRatio)
        val crossedOpticalZone = !isFrontCamera && !isBoundDirectlyToPhysicalSensor && !lockLogicalUwMacro && newZone != lastOpticalLensZone
        if (clamped < prevZoom - 0.002f && isZoomSeamActive) {
            // Mai congelare lo zoom indietro (es. 10x -> 0.5x): libera subito l'inquadratura ampia
            clearZoomSeamOverlayImmediate()
        } else if (!skipCameraDispatch && crossedOpticalZone && allowMicroCrossfade && clamped > prevZoom + 0.002f) {
            startZoomSeamBridge(prevZoom)
        }
        lastOpticalLensZone = newZone
        desiredZoomRatio = clamped
        if (!isSmoothZoomLoopRunning) {
            smoothZoomCurrent = clamped
            smoothZoomTarget = clamped
        }

        val pureGpuFront = shouldUsePureGpuFrontZoom(clamped)
        val frontWideHw = FrontZoom.widest(minZoomRatio).coerceIn(minZoomRatio, maxHardwareZoomRatio)
        fun limitHw(requested: Float): Float = when {
            pureGpuFront -> frontWideHw
            // In Macro su multi-camera logica (Pixel): resta bloccato <= 0.95x sull'Ultrawide 48 MP senza mai saltare sulla Principale 1x!
            lockLogicalUwMacro -> requested.coerceIn(minZoomRatio, logicalMacroUwCap)
            else -> requested.coerceIn(minZoomRatio, maxHardwareZoomRatio)
        }
        val requestedHwZoom = hardwareZoomFor(clamped)
        val desiredHwZoom = limitHw(withRoomForHand(requestedHwZoom))

        // Zoom sincronizzato: il mirino mostra subito desiredHwZoom (scala GPU), alla fotocamera va il valore anticipato
        val zoomSync = zoomFollower
        val magnifies = viewfinderMagnifies()
        val animTimeNs = AnimationUtils.currentAnimationTimeMillis() * 1_000_000L
        // Durante un tocco sui preset la curva la calcola il mirino stesso, al suo ritmo: qui si pilota solo la fotocamera
        lastViewfinderZoom = if (magnifies) max(desiredHwZoom, requestedHwZoom) else desiredHwZoom
        if (cameraLeadHardware == null) zoomSync?.setDesiredZoom(lastViewfinderZoom, animTimeNs)
        lastDesiredHwZoom = desiredHwZoom
        zoomSync?.model?.filming = activeRecording != null
        val hwZoom = when {
            zoomSync == null || !throttleCamera -> desiredHwZoom
            cameraLeadHardware != null -> limitHw(withRoomForHand(cameraLeadHardware))
            cameraLeadZoom != null -> limitHw(withRoomForHand(hardwareZoomFor(cameraLeadZoom.coerceIn(minAllowed, maxAllowed))))
            isSmoothZoomLoopRunning -> limitHw(
                withRoomForHand(zoomSync.model.cameraZoomForScrub(if (magnifies) requestedHwZoom else desiredHwZoom, animTimeNs, zoomSync.guessesZoom))
            )
            else -> desiredHwZoom
        }
        // La fotocamera non dice con quale zoom riprende: glielo si chiede un passo alla volta
        val stepwise = zoomSync?.guessesZoom == true
        fun stepAllowed() = zoomSteps.allows(hwZoom, System.nanoTime(), last = !throttleCamera, now = urgent)

        if (!skipCameraDispatch) {
            if (isFrontCamera) {
                // C'è una lente sola: finché lo zoom si muove, e ancora per un attimo, le si chiede tutto il campo e la corsa la
                // fa il mirino, senza aspettarla: così anche passando avanti e indietro tra i due numeri il campo largo c'è già.
                // Poi stringe davvero, e torna il dettaglio pieno del sensore. Oltre il secondo numero invece la fotocamera stringe
                // insieme al dito: ingrandendo tanto un campo largo si vedrebbe sgranato
                val holdsWide = zoomSync != null && !stepwise && !urgent && desiredHwZoom <= frontWideHw * FRONT_WIDE_MOST
                mainHandler.removeCallbacks(tightenFront)
                val hwZoom = if (holdsWide && (throttleCamera || desiredHwZoom > frontWideHw * 1.002f)) frontWideHw else hwZoom
                if (holdsWide && !throttleCamera && desiredHwZoom > frontWideHw * 1.002f) mainHandler.postDelayed(tightenFront, FRONT_WIDE_MS)
                val nowMs = System.currentTimeMillis()
                val frontChanged = currentFrontHwZoom < 0f || abs(hwZoom - currentFrontHwZoom) >= 0.003f
                val frontIntervalMs = 12L
                val shouldDispatchFront = if (stepwise) {
                    stepAllowed()
                } else if (pureGpuFront) {
                    // In Foto frontale 0.7x..1.0x aggancia UNA SOLA VOLTA il grandangolo hardware: ZERO chiamate HAL durante il cambio!
                    frontChanged
                } else {
                    !throttleCamera ||
                        currentFrontHwZoom < 0f ||
                        (nowMs - lastFrontZoomDispatchMs >= frontIntervalMs && abs(hwZoom - currentFrontHwZoom) >= 0.002f)
                }
                if (shouldDispatchFront) {
                    lastFrontZoomDispatchMs = nowMs
                    currentFrontHwZoom = hwZoom
                    zoomSync?.model?.onCameraCommand(hwZoom, System.nanoTime())
                    zoomSync?.onCameraAsked(hwZoom)
                    boundCamera?.cameraControl?.setZoomRatio(hwZoom)
                }
            } else {
                val nowMs = System.currentTimeMillis()
                // Pacing pulito 60 Hz (16 ms durante animazione preset, 12 ms in scrub manuale): evita accodamento richieste HAL
                val minDispatchIntervalMs = if (throttleCamera) {
                    if (isPresetTapTransition) 16L else 12L
                } else {
                    0L
                }
                val shouldDispatch = if (stepwise) stepAllowed() else !throttleCamera ||
                    crossedOpticalZone ||
                    lastSentRearHwZoom < 0f ||
                    (nowMs - lastRearZoomDispatchMs >= minDispatchIntervalMs && abs(hwZoom - lastSentRearHwZoom) >= 0.003f)
                if (shouldDispatch) {
                    lastRearZoomDispatchMs = nowMs
                    lastSentRearHwZoom = hwZoom
                    zoomSync?.model?.onCameraCommand(hwZoom, System.nanoTime())
                    zoomSync?.onCameraAsked(hwZoom)
                    if (isDualStreamZoomActive) {
                        dualStreamController?.setZoomRatio(hwZoom)
                    } else {
                        boundCamera?.cameraControl?.setZoomRatio(hwZoom)
                    }
                }
            }
        }

        // Fattore digitale reale (frontale Foto 0.7x->1x su sensore 42 MP oppure posteriore 30x->120x), usato anche nel salvataggio JPEG.
        // Nessuno scaling predittivo artificiale sulla preview hardware: elimina completamente il "pop-up" / doppio rimbalzo allo zoom!
        val extraScale = when {
            pureGpuFront -> (requestedHwZoom / max(0.05f, frontWideHw)).coerceAtLeast(1.0f)
            lockLogicalUwMacro && requestedHwZoom > logicalMacroUwCap -> (requestedHwZoom / logicalMacroUwCap).coerceAtLeast(1.0f)
            !isFrontCamera && requestedHwZoom > desiredHwZoom * 1.0005f -> requestedHwZoom / desiredHwZoom
            else -> 1.0f
        }
        currentDigitalExtraScale = extraScale
        val effectivePreviewScale = getEffectivePreviewScale()
        if (abs(binding.previewView.scaleX - effectivePreviewScale) > 0.0005f) {
            binding.previewView.scaleX = effectivePreviewScale
            binding.previewView.scaleY = effectivePreviewScale
        }
        if (isDualStreamZoomActive && abs(binding.dualMainTextureView.scaleX - effectivePreviewScale) > 0.0005f) {
            binding.dualMainTextureView.scaleX = effectivePreviewScale
            binding.dualMainTextureView.scaleY = effectivePreviewScale
        }
        if (isZoomSeamActive) {
            updateZoomSeamOverlayScale(clamped)
        }

        showZoom()
        if (macroOn != macroShown) mainHandler.post { syncMacro() }
        if (!isFrontCamera) {
            // Mai eseguire readback GPU sincrono (previewView.bitmap) durante i cambi lente 0.5x..10x:
            // cattura il riferimento PiP solo in prossimità della soglia 15x e a transizione ferma!
            if (clamped in 8.5f..14.5f && !isPresetTapTransition && zoomAnimator?.isRunning != true && !viewfinderDrawsMiniature()) {
                maybeCaptureZoomMapReference(clamped)
            }
            if (clamped >= 14.5f || isZoomMinimapVisible) {
                updateZoomMinimapUi(clamped)
            }
        } else if (isZoomMinimapVisible) {
            updateZoomMinimapUi(clamped)
        }
        // Su multi-camera logica il cambio matrice colore viene sincronizzato al frame reale in liveTelemetryCallback
        // (evita il flash di tinta anticipato prima che il sensore fisico sia effettivamente commutato!).
        if (lensColorHarmonyMode != LensColorHarmonyMode.OFF &&
            (isFrontCamera || isBoundDirectlyToPhysicalSensor || lastConfirmedPhysicalId == null)
        ) {
            val slot = getCurrentActiveLensColorSlot()
            if (slot != lastAppliedColorSlot) {
                applyLiveStylePreview()
            }
        }
    }

    /** In questa modalità la mano ha il suo posto accanto alla barra: nei video e in Ritratto no, come nella Fotocamera Pixel. */
    private fun handBelongs(): Boolean = !isFrontCamera && !isVideoMode && !rawDngEnabled &&
        (currentPhotoMode == PhotoMode.STANDARD || currentPhotoMode == PhotoMode.NIGHT)

    /** E può tenere ferma l'immagine adesso. */
    private fun handOffered(): Boolean = handBelongs() && !isQuickVideoRebindSession && !isDualStreamZoomActive && viewfinderMagnifies()

    /**
     * Zoom da chiedere alla fotocamera per mostrare [hardware]: da 10x in su un po' più largo, perché attorno a ciò che si
     * vede resti il posto per compensare il tremolio. La differenza la ritaglia il mirino, e poi la foto.
     */
    private fun withRoomForHand(hardware: Float): Float =
        if (handOffered()) hardware / HoldStill.room(displayZoomFor(hardware)) else hardware

    /** Zoom da chiedere all'hardware per mostrare [display]. Oltre il massimo ci pensa l'ingrandimento della vista. */
    private fun hardwareZoomFor(display: Float): Float = when {
        isFrontCamera -> frontDisplayToHardwareZoom(display)
        isBoundDirectlyToPhysicalSensor -> (display / directSensorOpticalFactor).coerceAtLeast(minZoomRatio)
        else -> display
    }

    /** Inverso di [hardwareZoomFor]: lo zoom scritto sui pulsanti quando la fotocamera è a [hardware]. */
    private fun displayZoomFor(hardware: Float): Float {
        if (!isFrontCamera) return if (isBoundDirectlyToPhysicalSensor) hardware * directSensorOpticalFactor else hardware
        return frontZoom.toDisplay(hardware, minZoomRatio)
    }

    /** Zoom (in logaritmo) a cui il telefono passa alla lente successiva: principale e teleobiettivo. */
    private fun lensStarts(): DoubleArray {
        if (isFrontCamera || isBoundDirectlyToPhysicalSensor || isMacroLockedToUw()) return DoubleArray(0)
        val starts = ArrayList<Double>(2)
        if (minZoomRatio < 0.98f) starts.add(0.0)
        val tele = getTelephotoOpticalZoom()
        if (hasPhysicalTelephoto() && tele > 1.3f && tele < maxHardwareZoomRatio) starts.add(ln(tele.toDouble()))
        return starts.toDoubleArray()
    }

    /**
     * Dice al mirino dove cambiano le lenti e che cosa si è già imparato di loro nelle aperture precedenti. [lenses] =
     * false lascia per ora i punti di cambio lente di prima.
     */
    private fun tuneZoomFollower(lenses: Boolean = true) {
        val follower = zoomFollower ?: return
        val photo = follower === zoomSyncProcessor?.viewfinder
        if (lenses) follower.setLensStarts(lensStarts())
        // Davanti la barra è corta e il dito la percorre in un lampo: l'immagine scivola da un numero all'altro
        follower.model.glide = if (isFrontCamera) FRONT_GLIDE else 0.0
        follower.model.topLog = if (viewfinderMagnifies()) ln(cameraZoomLimit().toDouble()) else Double.POSITIVE_INFINITY
        // Oltre 15x serve anche alla miniatura; in Ritratto solo a tornare indietro di colpo senza vuoti attorno
        follower.keepsWide = !isFrontCamera && !secondCameraMiniature &&
            (getEffectiveMaxDisplayZoom() >= 15f || (photo && isRearPortraitMode()))
        follower.zoomUnit = if (isBoundDirectlyToPhysicalSensor) directSensorOpticalFactor.coerceAtLeast(0.1f) else 1f
        follower.mayGlance = photo && follower.keepsWide && !isBoundDirectlyToPhysicalSensor
        follower.onGlance = { wide -> mainHandler.post { glanceWide(follower, wide) } }
        tuneMotionTrack(follower)
        val stored = if (photo) lensMemory.ifEmpty { LensMemory.measuredOn(Build.MODEL) } else lensMemoryVideo
        if (stored.isNotEmpty() && follower.lensMemory.save().isEmpty()) {
            follower.lensMemory.restore(stored)
            follower.model.usualLatencyNs = follower.lensMemory.latencyNs
            follower.model.usualWakes = follower.lensMemory.wakesNs
        }
        syncHand()
    }

    /** La fotocamera segna l'ora come i sensori di movimento: quasi sempre. Se no usa l'altro orologio del telefono. */
    private var cameraSharesClock = true
    private fun cameraClockNs(): Long = if (cameraSharesClock) SystemClock.elapsedRealtimeNanos() else System.nanoTime()

    /** Quanto è largo il campo a 1x e come è girato il sensore: serve a tradurre i movimenti del telefono in immagine. */
    private fun tuneMotionTrack(follower: ZoomViewfinder) {
        try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val chars = manager.getCameraCharacteristics(activeBoundCameraId ?: return)
            val size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return
            val side = max(size.width, size.height)
            // Se le lenti sono più d'una conta quella di 1x: la grandangolare di un telefono inquadra circa 1,4 volte la distanza
            val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.filter { it > 0f }
                ?.minByOrNull { abs(ln(side / it / 1.4f)) } ?: return
            val wide = isVideoMode || photoAspectRatio == PhotoAspectRatio.RATIO_16_9
            val long = side / focal
            val short = if (wide) long * 9f / 16f else min(size.width, size.height) / focal
            // Quasi tutte le fotocamere usano lo stesso orologio dei sensori; per le altre si tiene conto della differenza
            val shared = chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
                CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            cameraSharesClock = shared
            follower.motion.setField(
                long, short, chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90, isFrontCamera,
                if (shared) 0L else SystemClock.elapsedRealtimeNanos() - System.nanoTime()
            )
            motionTracks = listOfNotNull(zoomSyncProcessor?.viewfinder?.motion, activeVideoGlProcessor?.viewfinder?.motion)
        } catch (_: Exception) {
            follower.motion.setField(0f, 0f, 0)
        }
    }

    private fun keepLensMemory() {
        val follower = zoomFollower ?: return
        follower.model.usualLatencyNs.let { if (it > 0L) follower.lensMemory.latencyNs = it }
        follower.lensMemory.wakesNs = follower.model.usualWakes
        val learned = follower.lensMemory.save()
        if (learned.isEmpty()) return
        if (follower === zoomSyncProcessor?.viewfinder) lensMemory = learned else lensMemoryVideo = learned
    }

    /** True se tra i due zoom basta l'hardware, o se oltre il massimo ingrandisce il mirino stesso. */
    private fun viewfinderCanRamp(from: Float, to: Float): Boolean {
        if (viewfinderMagnifies()) return hardwareZoomFor(min(from, to)) >= minZoomRatio * 0.999f
        if (isMacroLockedToUw()) return false
        return hardwareZoomFor(max(from, to)) <= maxHardwareZoomRatio * 1.001f &&
            hardwareZoomFor(min(from, to)) >= minZoomRatio * 0.999f && currentDigitalExtraScale <= 1.001f
    }

    /**
     * Un dito si è appoggiato sui comandi dello zoom, o si è alzato. Finché è lì la fotocamera tiene un po' di campo in più,
     * senza cambiare lente e senza che si veda: se il dito parte all'indietro l'immagine lo segue subito. Davanti, dove la
     * lente è una sola, lo tiene tutto.
     */
    private fun fingerOnZoom(down: Boolean) {
        val follower = zoomFollower ?: return
        follower.model.held = down && !follower.guessesZoom && !isBoundDirectlyToPhysicalSensor && !macroOn &&
            !isCapturing && activeCountdown == null
        if (!follower.model.held) return
        if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning || follower.model.isRamping()) return
        if (isFrontCamera) {
            val widest = FrontZoom.widest(minZoomRatio).coerceIn(minZoomRatio, maxHardwareZoomRatio)
            mainHandler.removeCallbacks(tightenFront)
            anticipatedLensTap = true
            if (currentFrontHwZoom > widest * 1.02f) sendAnticipatedZoom(widest)
            return
        }
        val sent = lastSentRearHwZoom
        val roomy = follower.model.cameraZoomForScrub(max(lastViewfinderZoom, lastDesiredHwZoom), System.nanoTime())
            .coerceIn(minZoomRatio, maxHardwareZoomRatio)
        if (sent <= 0f || roomy >= sent * 0.985f) return
        anticipatedLensTap = true
        sendAnticipatedZoom(roomy)
    }

    /**
     * Dito appoggiato su un numero più largo di quello attuale: la fotocamera comincia subito ad allargare, senza che nel
     * mirino cambi nulla. Quando il dito si alza (circa un decimo di secondo dopo) il campo largo è già in arrivo.
     */
    private fun anticipateLensTap(target: Float) {
        dropLensTapTarget()
        val zoomSync = zoomFollower ?: return
        if (zoomSync.guessesZoom || isFrontCamera) return
        if (isBoundDirectlyToPhysicalSensor || macroOn) return
        if (isCapturing || activeRecording != null || activeCountdown != null) return
        if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning || zoomSync.model.isRamping()) return
        val current = lastSentRearHwZoom
        if (current <= 0f || target >= current * 0.92f || !viewfinderCanRamp(current, target)) return
        val from = ln(current.toDouble())
        val first = exp(ZoomRamp(from, ln(target.toDouble()), 0.3).cameraAt(0.0, 0.15, lensStarts())).toFloat()
            .coerceIn(minZoomRatio, maxHardwareZoomRatio)
        anticipatedLensTap = true
        sendAnticipatedZoom(first)
        // Il dito è ancora lì, fermo: è un tocco, si va già verso la lente di arrivo
        if (first > target * 1.02f) {
            lensTapTargetRunnable = Runnable { if (anticipatedLensTap) sendAnticipatedZoom(target) }
                .also { mainHandler.postDelayed(it, 50L) }
        }
    }

    private fun sendAnticipatedZoom(zoom: Float) {
        if (isFrontCamera) {
            currentFrontHwZoom = zoom
            lastFrontZoomDispatchMs = System.currentTimeMillis()
        } else {
            lastSentRearHwZoom = zoom
            lastRearZoomDispatchMs = System.currentTimeMillis()
        }
        zoomFollower?.model?.onCameraCommand(zoom, System.nanoTime())
        camera?.cameraControl?.setZoomRatio(zoom)
    }

    private fun endLensAnticipation() {
        anticipatedLensTap = false
        dropLensTapTarget()
    }

    private fun dropLensTapTarget() {
        lensTapTargetRunnable?.let { mainHandler.removeCallbacks(it) }
        lensTapTargetRunnable = null
    }

    /** Il tocco non è diventato un cambio di zoom: la fotocamera torna al valore mostrato. */
    private fun dropLensAnticipation() {
        if (!anticipatedLensTap) return
        endLensAnticipation()
        settleCameraZoom()
    }

    // Transizione zoom continua: il mirino calcola la curva da sé, la pillola bianca l'accompagna e la fotocamera riceve
    // in anticipo i valori che le serviranno. AF rapido al termine (critico per soggetti vicini a 5x/10x).
    private fun smoothAnimateZoomTo(targetZoom: Float) {
        endLensAnticipation()
        if (camera == null && !isDualStreamZoomActive) return
        val minAllowed = getEffectiveMinDisplayZoom()
        val maxAllowed = getEffectiveMaxDisplayZoom()
        val clampedTarget = targetZoom.coerceIn(minAllowed, maxAllowed)

        val startDisplayZoom = (if (isSmoothZoomLoopRunning) smoothZoomCurrent else desiredZoomRatio)
            .coerceIn(minAllowed, maxAllowed)
        val startZone = zoomToOpticalZone(startDisplayZoom)
        val targetZone = zoomToOpticalZone(clampedTarget)

        // Libera subito eventuali refocus pendenti, badge o overlay così l'HAL si dedica al 100% allo zoom
        mainHandler.removeCallbacks(autoRefocusRunnable)
        mainHandler.removeCallbacks(teleAutoRefocusRunnable)
        clearZoomSeamOverlayImmediate()
        if (isTransientAwbLockActive) {
            isTransientAwbLockActive = false
            mainHandler.removeCallbacks(releaseTransientAwbLockRunnable)
        }

        if (!isFrontCamera && startDisplayZoom in 1.0f..11.5f && clampedTarget >= 15.0f && !viewfinderDrawsMiniature()) {
            // Cattura riferimento PiP SOLO se stiamo effettivamente entrando nel PiP >= 15x (mai su 5x/10x!)
            maybeCaptureZoomMapReference(startDisplayZoom, force = true)
        }

        stopSmoothZoomLoop()
        zoomAnimator?.cancel()
        zoomAnimator = null

        if (abs(clampedTarget - startDisplayZoom) < 0.005f) {
            isPresetTapTransition = false
            presetTapTargetDisplayZoom = null
            applyHybridZoom(
                targetZoom = clampedTarget,
                allowMicroCrossfade = false,
                throttleCamera = false,
                usePredictiveGpuBridge = false,
                skipCameraDispatch = false
            )
            if (!isFrontCamera && clampedTarget >= 4.2f && continuousAutoFocusEnabled && heldFocus == null && !isAfAeLocked) {
                scheduleTeleAutoRefocus(80L)
            }
            return
        }

        val rampSync = zoomFollower?.takeIf { viewfinderCanRamp(startDisplayZoom, clampedTarget) }
        val ramp = rampSync?.let { sync ->
            val from = ln(sync.model.shownZoom(hardwareZoomFor(startDisplayZoom)).toDouble())
            val most = if (viewfinderMagnifies()) Float.MAX_VALUE else maxHardwareZoomRatio
            val to = ln(hardwareZoomFor(clampedTarget).coerceIn(minZoomRatio, most).toDouble())
            if (abs(to - from) < 0.004) null else ZoomRamp(from, to, ZoomRamp.secondsFor(from, to))
        }
        val cameraFrom = ln((if (isFrontCamera) currentFrontHwZoom else lastSentRearHwZoom).takeIf { it > 0f }?.toDouble() ?: 1.0)
        val rampLenses = lensStarts()

        val startLog = ln(startDisplayZoom.toDouble()).toFloat()
        val targetLog = ln(clampedTarget.toDouble()).toFloat()
        val logDist = abs(targetLog - startLog)
        // Durata reattiva a zero pausa iniziale (~290ms su 0.5<->1x / 1<->2x / 5<->10x, ~310ms su 2<->5x, max 385ms)
        val durationMs = if (ramp != null) {
            (ramp.seconds * 1000).toLong()
        } else {
            (300f + logDist * 95f).toLong().coerceIn(320L, 600L)
        }
        val zoomingIn = clampedTarget > startDisplayZoom
        val teleBoundary = if (hasPhysicalTelephoto() && getTelephotoOpticalZoom() >= 3.0f) 4.95f else -1f
        val isUwToMainTarget = !isFrontCamera && !isBoundDirectlyToPhysicalSensor &&
            startZone == 0 && targetZone == 1 && zoomingIn && clampedTarget in 0.99f..1.03f
        val isToTele5xTarget = !isFrontCamera && !isBoundDirectlyToPhysicalSensor &&
            startZone < 2 && targetZone == 2 && zoomingIn && teleBoundary > 0f && clampedTarget in 4.9f..5.15f

        isPresetTapTransition = true
        presetTapTargetDisplayZoom = clampedTarget
        val zoomSync = zoomFollower
        // Con lo zoom sincronizzato la curva a schermo è continua e la fotocamera riceve in anticipo il punto in cui
        // dovrà essere quando il fotogramma arriverà davvero: poco in avanti, di più indietro (serve campo largo pronto).
        fun cameraLeadAt(playTimeMs: Long): Float? {
            val model = zoomSync?.model ?: return null
            val leadMs = model.latencyMs() * (if (zoomingIn) 0.6f else 1.7f)
            val t = ((playTimeMs + leadMs) / durationMs.toFloat()).coerceIn(0f, 1f)
            val lead = exp((startLog + (targetLog - startLog) * fallbackZoomInterpolator.getInterpolation(t)).toDouble()).toFloat()
            return when {
                t >= 1f -> clampedTarget
                // Non lasciare la fotocamera ferma esattamente sul confine tra due lenti
                !isFrontCamera && lead in 0.985f..1.015f && clampedTarget !in 0.985f..1.015f ->
                    if (zoomingIn) 1.016f else 0.984f
                !isFrontCamera && teleBoundary > 0f && lead in 4.92f..5.06f && clampedTarget !in 4.92f..5.06f ->
                    if (zoomingIn) 5.07f else 4.90f
                else -> lead
            }
        }

        fun cameraAt(r: ZoomRamp, seconds: Double): Float {
            val latency = (rampSync?.model?.latencyMs() ?: 150f) / 1000.0
            return exp(r.cameraAt(seconds, latency, rampLenses, cameraFrom, rampSync?.model?.lensWakes())).toFloat()
        }

        // Impulso iniziale immediato a t=0 (elimina il lag morto di 100-150ms in partenza su tutti i cambi lente!)
        val initialFrac = if (zoomSync != null) 0f else 0.06f
        val kickZoom = exp((startLog + (targetLog - startLog) * initialFrac).toDouble())
            .toFloat()
            .coerceIn(minAllowed, maxAllowed)
        if (zoomSync != null) lastRearZoomDispatchMs = 0L
        measureZoom()
        if (ramp != null) rampSync?.startRamp(exp(ramp.to).toFloat(), ramp.seconds, System.nanoTime())
        applyHybridZoom(
            targetZoom = kickZoom,
            allowMicroCrossfade = false,
            throttleCamera = zoomSync != null,
            usePredictiveGpuBridge = false,
            skipCameraDispatch = false,
            cameraLeadZoom = if (ramp != null) null else cameraLeadAt(0L),
            cameraLeadHardware = ramp?.let { cameraAt(it, 0.0) }
        )

        val anim = ValueAnimator.ofFloat(initialFrac, 1f).apply {
            duration = durationMs
            interpolator = if (ramp != null) LinearInterpolator() else fallbackZoomInterpolator
            addUpdateListener { va ->
                val frac = va.animatedValue as Float
                var curZoom = if (ramp != null) {
                    displayZoomFor(exp(ramp.at(frac * ramp.seconds)).toFloat()).coerceIn(minAllowed, maxAllowed)
                } else {
                    exp((startLog + (targetLog - startLog) * frac).toDouble()).toFloat().coerceIn(minAllowed, maxAllowed)
                }
                val isFinal = frac >= 0.999f

                // Attraversamento pulito delle soglie ottiche IN MOVIMENTO (evita il pop-up ritardato a mirino già fermo!):
                // su 0.5x -> 1x raggiunge subito 1.00x appena supera 0.92x così l'HAL commuta UW->Principale mentre lo zoom scorre.
                if (!isFinal && zoomSync == null && !isFrontCamera && !isBoundDirectlyToPhysicalSensor) {
                    if (isUwToMainTarget && curZoom >= 0.92f) {
                        curZoom = clampedTarget
                    } else if (isToTele5xTarget && curZoom >= 4.78f) {
                        curZoom = clampedTarget
                    } else if (curZoom in 0.96f..1.03f && clampedTarget !in 0.96f..1.03f) {
                        curZoom = if (zoomingIn) 1.04f else 0.95f
                    } else if (teleBoundary > 0f && curZoom in 4.82f..5.08f && clampedTarget !in 4.82f..5.08f) {
                        curZoom = if (zoomingIn) 5.10f else 4.80f
                    }
                    curZoom = curZoom.coerceIn(minAllowed, maxAllowed)
                }

                applyHybridZoom(
                    targetZoom = curZoom,
                    allowMicroCrossfade = false,
                    throttleCamera = !isFinal,
                    usePredictiveGpuBridge = false,
                    skipCameraDispatch = false,
                    cameraLeadZoom = if (isFinal || ramp != null) null else cameraLeadAt(va.currentPlayTime),
                    cameraLeadHardware = ramp?.let { cameraAt(it, frac * it.seconds) }
                )
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                    if (zoomAnimator === animation) {
                        zoomAnimator = null
                        isPresetTapTransition = false
                        presetTapTargetDisplayZoom = null
                    }
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (zoomAnimator === animation) {
                        zoomAnimator = null
                        isPresetTapTransition = false
                        presetTapTargetDisplayZoom = null
                    }
                    if (!cancelled && (camera != null || isDualStreamZoomActive)) {
                        applyHybridZoom(
                            targetZoom = clampedTarget,
                            allowMicroCrossfade = false,
                            throttleCamera = false,
                            usePredictiveGpuBridge = false,
                            skipCameraDispatch = false
                        )
                        // In Ritratto 5x aggancia subito l'AF ravvicinato (160ms); in Foto mantiene debounce 420ms sui cambi rapidi 0.5x<->10x
                        if (!isFrontCamera && clampedTarget >= 4.2f &&
                            continuousAutoFocusEnabled && heldFocus == null && !isAfAeLocked
                        ) {
                            val afDelayMs = if (!isVideoMode && currentPhotoMode == PhotoMode.PORTRAIT) 160L else 420L
                            scheduleTeleAutoRefocus(afDelayMs)
                        }
                    }
                }
            })
        }
        zoomAnimator = anim
        anim.start()
        if (zoomSync != null && Motion.wanted) {
            numberUntilMs = SystemClock.elapsedRealtime() + durationMs + 1_200L
            numberMotion.start()
        }
    }

    // --- Mirino PiP Zoom >= 15x stile Google Camera (Live Moving Preview + Mosaico 3D) ---
    private fun findPreviewTextureView(view: View): TextureView? {
        if (view is TextureView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findPreviewTextureView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    /**
     * Il mirino si disegna grande quanto lo schermo, non quanto l'immagine della fotocamera: nei video sono 4K, quattro volte i punti che si
     * vedono, e durante uno zoom arrivavano 27 immagini al secondo (misurato sul Pixel di Nico il 2/1/2027). Null = va bene com'è.
     * Chiamato dal thread di disegno, prima della prima immagine.
     */
    private fun fitViewfinder(width: Int, height: Int): Size? {
        val side = minOf(width, height)
        if (side <= VIEWFINDER_SIDE * 5 / 4) return null
        val texture = findPreviewTextureView(binding.previewView)?.surfaceTexture ?: return null
        val k = VIEWFINDER_SIDE.toFloat() / side
        val fit = Size((width * k / 2f).roundToInt() * 2, (height * k / 2f).roundToInt() * 2)
        texture.setDefaultBufferSize(fit.width, fit.height)
        return fit
    }

    private fun startMinimapLiveFeed() {
        if (isMinimapLiveFeedRunning || isFrontCamera) return
        isMinimapLiveFeedRunning = true
        mainHandler.removeCallbacks(minimapLiveFeedRunnable)
        pushLiveFrameToZoomMinimap()
        mainHandler.postDelayed(minimapLiveFeedRunnable, 33L)
    }

    private fun stopMinimapLiveFeed() {
        isMinimapLiveFeedRunning = false
        mainHandler.removeCallbacks(minimapLiveFeedRunnable)
    }

    private fun pushLiveFrameToZoomMinimap() {
        if (!isZoomMinimapVisible || isFrontCamera || isDualStreamZoomActive) return
        val tv = findPreviewTextureView(binding.previewView) ?: return
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return

        val maxSide = 220
        val tvW = tv.width
        val tvH = tv.height
        val scale = maxSide.toFloat() / max(tvW, tvH).coerceAtLeast(1)
        val dstW = (tvW * scale).roundToInt().coerceIn(64, maxSide)
        val dstH = (tvH * scale).roundToInt().coerceIn(64, maxSide)

        val existing = liveMinimapFrameBitmap
        val targetBitmap: Bitmap = if (existing == null || existing.isRecycled || existing.width != dstW || existing.height != dstH) {
            if (existing != null && !existing.isRecycled) {
                existing.recycle()
            }
            val created = try {
                Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            } catch (_: OutOfMemoryError) {
                return
            }
            liveMinimapFrameBitmap = created
            created
        } else {
            existing
        }

        try {
            val grabbed = tv.getBitmap(targetBitmap)
            binding.zoomMinimapView.updateFallbackLiveFrame(grabbed)
        } catch (_: Exception) {
        }
    }

    // --- Motore Camera2 Dual-Stream Live PiP (Strada 1: stile Google Camera, ZERO scia) ---
    private fun canActivateDualStreamZoom(): Boolean {
        if (dualStreamUnsupportedOnDevice || viewfinderDrawsMiniature()) return false
        if (isFrontCamera || selectedRearSensor != RearSensorSlot.AUTO) return false
        if (activeRecording != null || isQuickVideoRecording) return false
        if (activeExtensionMode != ExtensionMode.NONE && activeExtensionMode != ExtensionMode.AUTO) return false
        val modeOk = (!isVideoMode && currentPhotoMode == PhotoMode.STANDARD) ||
            (isVideoMode && currentVideoSubMode == VideoSubMode.STANDARD)
        if (!modeOk) return false
        return DualStreamZoomController.isDevicePotentiallySupported(
            context = this,
            logicalCameraId = activeBoundCameraId,
            mainPhysicalId = discoveredRearSensors[RearSensorSlot.MAIN]?.physicalId,
            telePhysicalId = discoveredRearSensors[RearSensorSlot.TELEPHOTO]?.physicalId
        )
    }

    private fun buildDualStreamControlState(): DualStreamZoomController.ControlState {
        val lowLightTuning = lowLightFluidityEngine.resolveTuning(
            slot = getCurrentActiveLensColorSlot(),
            requestedFps = if (isVideoMode) wantedVideoFps else 60
        )
        val effEv = evCompensation.coerceIn(evRange.lower, evRange.upper)
        val fpsRange = if (isVideoMode) {
            activeVideoLockedFpsRange ?: videoFpsRange(lowLightTuning.recommendedFps)
        } else {
            activePhotoPreviewFpsRange ?: videoFpsRange(30)
        }
        val lockAwbNow = lensColorHarmonyMode == LensColorHarmonyMode.LOCK_VIDEO_WB && isDualStreamVideoRecording
        return DualStreamZoomController.ControlState(
            hwZoom = desiredZoomRatio.coerceIn(minZoomRatio, maxHardwareZoomRatio),
            evCompensation = effEv,
            manualIso = manualExposureNow()?.iso,
            manualShutterNs = manualExposureNow()?.ns,
            manualFocusDist = heldFocus,
            wbMode = wbModes[wbModeIndex].second,
            continuousAf = continuousAutoFocusEnabled,
            oisEnabled = opticalStabilizationEnabled || isZoomStabilizationActive,
            previewStabEnabled = isVideoMode || isZoomStabilizationActive,
            monochromeEffect = false,
            targetFpsRange = fpsRange,
            disablePreviewEdge = lowLightTuning.disablePreviewEdge,
            lockAwb = lockAwbNow,
            torchEnabled = (flashMode == FlashMode.TORCH),
            flashModeOrdinal = flashMode.ordinal
        )
    }

    private fun showCrispHandoffSnapshot(bmp: Bitmap?) {
        if (bmp == null || bmp.isRecycled) return
        // Se un cambio di modalità si sta ancora scoprendo finisce qui, o continuerebbe a sfumare anche questa
        endPassage()
        crispHeld = true
        coverSmall = null
        veil.cover()
        binding.ivTransitionSnapshot.apply {
            animate().cancel()
            setImageBitmap(bmp)
            colorFilter = shownColorFilter()
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            visibility = View.VISIBLE
        }
    }

    /** L'immagine nitida di uno scatto copre il mirino, che sotto si sta riaprendo. */
    private var crispHeld = false

    private fun hideCrispHandoffSnapshot() {
        crispHeld = false
        if (binding.ivTransitionSnapshot.visibility != View.VISIBLE) return
        binding.ivTransitionSnapshot.animate().cancel()
        binding.ivTransitionSnapshot.animate()
            .alpha(0f)
            .setDuration(120L)
            .setInterpolator(iosPressInInterpolator)
            .withEndAction {
                clearTransitionSnapshot()
            }
            .start()
    }

    /** Come [revealRunnable], per l'immagine nitida che resta ferma dopo uno scatto o un video rapido. */
    private fun hideCrispWhenLive() {
        val since = SystemClock.elapsedRealtime()
        val check = object : Runnable {
            override fun run() {
                // Nel frattempo è cominciato un cambio di modalità: a scoprire il mirino ci pensa lui
                if (waitingForReveal || isDestroyed) return
                val now = SystemClock.elapsedRealtime()
                if (viewfinderIsLive(now) || waitedEnough(now, since, 1_800L)) hideCrispHandoffSnapshot() else mainHandler.postDelayed(this, 12L)
            }
        }
        mainHandler.post(check)
    }

    private fun enterDualStreamZoomMode() {
        if (isDualStreamZoomActive || dualStreamController?.isOpening == true) return
        if (!canActivateDualStreamZoom()) return
        val logicalId = activeBoundCameraId ?: return

        showCrispHandoffSnapshot(binding.previewView.bitmap)
        stopMinimapLiveFeed()

        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        releaseActiveVideoGlEffect()

        val effScale = getEffectivePreviewScale()
        binding.dualMainTextureView.apply {
            translationX = 0f
            translationY = 0f
            scaleX = effScale
            scaleY = effScale
            visibility = View.VISIBLE
        }
        binding.zoomMinimapView.isHardwareLiveStreamActive = true

        val effVideoRes = if (videoResolution == VideoResolution.FHD_1080P) {
            Size(1920, 1080)
        } else {
            Size(3840, 2160)
        }
        val params = DualStreamZoomController.SessionParams(
            logicalCameraId = logicalId,
            mainPhysicalId = discoveredRearSensors[RearSensorSlot.MAIN]?.physicalId,
            telePhysicalId = discoveredRearSensors[RearSensorSlot.TELEPHOTO]?.physicalId,
            teleOpticalZoom = getTelephotoOpticalZoom(),
            isVideoMode = isVideoMode,
            prefer16x9 = isVideoMode || photoAspectRatio == PhotoAspectRatio.RATIO_16_9,
            preferHighResPhoto = shouldUseHighResPhotoCapture(),
            initialHwZoom = desiredZoomRatio.coerceIn(minZoomRatio, maxHardwareZoomRatio),
            displayRotation = getCurrentDisplayRotation(),
            videoWidth = effVideoRes.width,
            videoHeight = effVideoRes.height,
            videoFps = realVideoFps(),
            videoBitrateBps = getTargetVideoBitrateBps(),
            useHevcVideo = hevcVideoEnabled,
            maxMediaQuality = maxMediaQualityEnabled
        )

        val controller = dualStreamController ?: DualStreamZoomController(
            context = this,
            callbacks = object : DualStreamZoomController.Callbacks {
                override fun onDualStreamReady(pipOpticalZoom: Float, pipSensorTag: String) {
                    isDualStreamZoomActive = true
                    binding.zoomMinimapView.displayFovZoom = pipOpticalZoom
                    binding.zoomMinimapView.currentZoom = desiredZoomRatio
                    val hwZ = desiredZoomRatio.coerceIn(minZoomRatio, maxHardwareZoomRatio)
                    dualStreamController?.setZoomRatio(hwZ)
                    val s = getEffectivePreviewScale()
                    binding.dualMainTextureView.scaleX = s
                    binding.dualMainTextureView.scaleY = s
                    applyLiveStylePreview()
                }

                override fun onFirstMainFrameRendered() {
                    mainHandler.removeCallbacks(dualStreamOpenWatchdogRunnable)
                    hideCrispHandoffSnapshot()
                }

                override fun onDualStreamUnavailable(reason: String) {
                    mainHandler.removeCallbacks(dualStreamOpenWatchdogRunnable)
                    shotLog.event("oltre 15x non disponibile: $reason")
                    // Se un'altra app si è presa la fotocamera non è un limite del telefono: la volta dopo si riprova
                    if (reason != DualStreamZoomController.DISCONNECTED) dualStreamUnsupportedOnDevice = true
                    exitDualStreamZoomImmediate(rebindCameraX = true)
                }

                override fun onTelemetryFrame(
                    iso: Int?,
                    exposureNs: Long?,
                    aperture: Float?,
                    physicalId: String?,
                    wbGains: RggbChannelVector?,
                    frameDurationNs: Long?,
                    reportedFpsRange: Range<Int>?
                ) {
                    if (iso != null && manualIso == null) lastAutoIso = iso
                    if (exposureNs != null && manualShutterNs == null) lastAutoExposureNs = exposureNs
                    if (iso != null && exposureNs != null && manualIso == null && manualShutterNs == null) {
                        meteredIso = iso
                        meteredExposureNs = exposureNs
                        meteredEvIndex = evCompensation
                    }
                    val activeAperture = aperture ?: activePixelLensProfile.telephoto?.aperture ?: activePixelLensProfile.wide.aperture
                    lowLightFluidityEngine.ingestExposure(
                        iso = iso,
                        exposureNs = exposureNs,
                        aperture = activeAperture,
                        nowMs = SystemClock.elapsedRealtime(),
                        isRecording = isDualStreamVideoRecording
                    )
                    val blendChanged = lensColorHarmonizer.setLowLightBlend(lowLightFluidityEngine.getLowLightBlend())
                    val colorChanged = if (lensColorHarmonyMode != LensColorHarmonyMode.OFF && wbGains != null) {
                        lensColorHarmonizer.ingestTelemetry(physicalId ?: activeSensorHudTag, wbGains)
                    } else {
                        false
                    }
                    if (lensColorHarmonyMode != LensColorHarmonyMode.OFF && (colorChanged || blendChanged)) {
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastColorHarmonyRefreshMs >= 220L) {
                            lastColorHarmonyRefreshMs = nowMs
                            mainHandler.removeCallbacks(refreshColorHarmonyPreviewRunnable)
                            mainHandler.post(refreshColorHarmonyPreviewRunnable)
                        }
                    }
                }

                override fun onPhotoCaptured(uri: Uri?, errorMessage: String?) {
                    dualPhotoPending = false
                    val extraCrop = dualStreamPendingPhotoExtraCrop
                    val styleMat = dualStreamPendingPhotoStyleMatrix
                    dualStreamPendingPhotoStyleMatrix = null
                    if (uri != null) {
                        runPhotoJob {
                            if (extraCrop > 1.03f || styleMat != null) {
                                applyPostCaptureProcessing(uri, extraCrop, styleMat)
                            }
                            runOnUiThread {
                                if (externalCaptureAction == MediaStore.ACTION_IMAGE_CAPTURE) {
                                    deliverExternalCaptureResult(uri)
                                    return@runOnUiThread
                                }
                                lastSavedUri = uri
                                freshPhoto = null
                                lastSavedMimeType = "image/jpeg"
                                loadPhotoThumbnail(uri)
                                isCapturing = false
                                refreshScreen()
                                setQuickShareDockVisible(true, autoHide = true)
                                showStatus("Foto salvata")
                            }
                        }
                    } else {
                        isCapturing = false
                        showStatus("Errore scatto: ${errorMessage ?: "riprova"}")
                    }
                }

                override fun onVideoRecordingStarted() {
                    isDualStreamVideoRecording = true
                    dualVideoRecStartMs = SystemClock.elapsedRealtime()
                    showRecordedTime(0L)
                    refreshScreen()
                    mainHandler.removeCallbacks(dualVideoTimerRunnable)
                    mainHandler.postDelayed(dualVideoTimerRunnable, 500L)
                    applyCamera2ProControls()
                    showStatus("Registrazione video in corso...")
                }

                override fun onVideoRecordingFinalized(uri: Uri?, errorMessage: String?) {
                    val wasRec = isDualStreamVideoRecording
                    isDualStreamVideoRecording = false
                    mainHandler.removeCallbacks(dualVideoTimerRunnable)
                    hideRecordedTime()
                    refreshScreen()
                    applyCamera2ProControls()

                    if (uri != null) {
                        if (externalCaptureAction == MediaStore.ACTION_VIDEO_CAPTURE) {
                            deliverExternalCaptureResult(uri)
                            return
                        }
                        lastSavedUri = uri
                        freshPhoto = null
                        lastSavedMimeType = "video/mp4"
                        loadVideoThumbnail(uri)
                        refreshScreen()
                        setQuickShareDockVisible(true, autoHide = true)
                        showStatus("Video salvato")
                        if (!isZoomMinimapVisible && isDualStreamZoomActive) {
                            exitDualStreamZoomImmediate(rebindCameraX = true)
                        }
                    } else if (!wasRec && errorMessage != null) {
                        exitDualStreamZoomImmediate(rebindCameraX = true)
                        mainHandler.postDelayed({ startVideoRecordingInternal() }, 320L)
                    } else {
                        showStatus("Errore video: ${errorMessage ?: "sconosciuto"}")
                    }
                }
            }
        ).also { dualStreamController = it }

        mainHandler.removeCallbacks(dualStreamOpenWatchdogRunnable)
        mainHandler.postDelayed(dualStreamOpenWatchdogRunnable, 2200L)

        controller.start(
            mainView = binding.dualMainTextureView,
            pipView = binding.zoomMinimapView.pipTextureView,
            params = params,
            initialControls = buildDualStreamControlState()
        )
    }

    /** Zoom tornato sotto 15x: se una foto sta ancora arrivando la si aspetta, altrimenti andrebbe persa. */
    private fun leaveDualStreamWhenShotIsSafe(deadlineMs: Long) {
        if (dualPhotoPending && SystemClock.elapsedRealtime() < deadlineMs) {
            mainHandler.postDelayed({
                if (!isZoomMinimapVisible && isDualStreamZoomActive) leaveDualStreamWhenShotIsSafe(deadlineMs)
            }, 60L)
        } else {
            exitDualStreamZoomImmediate(rebindCameraX = true)
        }
    }

    private fun exitDualStreamZoomImmediate(rebindCameraX: Boolean) {
        dualStreamPendingEnterRunnable?.let { mainHandler.removeCallbacks(it) }
        dualStreamPendingEnterRunnable = null
        mainHandler.removeCallbacks(dualStreamOpenWatchdogRunnable)
        mainHandler.removeCallbacks(dualVideoTimerRunnable)

        val wasActiveOrOpening = isDualStreamZoomActive || dualStreamController?.isOpening == true ||
            dualStreamController?.isActive == true
        if (!wasActiveOrOpening) return
        if (dualPhotoPending) {
            dualPhotoPending = false
            isCapturing = false
        }

        if (rebindCameraX && binding.dualMainTextureView.isAvailable) {
            showCrispHandoffSnapshot(binding.dualMainTextureView.bitmap)
        }

        isDualStreamZoomActive = false
        if (isDualStreamVideoRecording) {
            isDualStreamVideoRecording = false
            hideRecordedTime()
            refreshScreen()
        }

        dualStreamController?.closeSync()

        binding.zoomMinimapView.isHardwareLiveStreamActive = false
        binding.dualMainTextureView.apply {
            animate().cancel()
            translationX = 0f
            translationY = 0f
            scaleX = 1f
            scaleY = 1f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRenderEffect(null)
            }
            visibility = View.GONE
        }

        if (rebindCameraX && cameraProvider != null) {
            bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
            hideCrispWhenLive()
        } else {
            hideCrispHandoffSnapshot()
        }
    }

    private fun clearZoomMapReference() {
        stopMinimapLiveFeed()
        val old = zoomMapRefBitmap
        zoomMapRefBitmap = null
        binding.zoomMinimapView.referenceBitmap = null
        binding.zoomMinimapView.clearFallbackState()
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
        val oldLive = liveMinimapFrameBitmap
        liveMinimapFrameBitmap = null
        if (oldLive != null && !oldLive.isRecycled) {
            oldLive.recycle()
        }
        hasZoomMapRefOrientation = false
        lastZoomMapRefCaptureMs = 0L
        zoomMapSmoothOffX = 0f
        zoomMapSmoothOffY = 0f
    }

    private fun snapshotCurrentOrientationAsZoomRef(silentViewReset: Boolean = false) {
        if (!hasValidOrientationMatrix) return
        System.arraycopy(lastWorldLook, 0, zoomMapRefLook, 0, 3)
        System.arraycopy(lastWorldRight, 0, zoomMapRefRight, 0, 3)
        System.arraycopy(lastWorldUp, 0, zoomMapRefUp, 0, 3)
        hasZoomMapRefOrientation = true
        zoomMapSmoothOffX = 0f
        zoomMapSmoothOffY = 0f
        if (!silentViewReset) {
            binding.zoomMinimapView.resetOffsetSilent()
        }
    }

    private fun maybeCaptureZoomMapReference(atZoom: Float, force: Boolean = false) {
        if (isFrontCamera) return
        val now = System.currentTimeMillis()
        val pannedAwayFromRef = if (hasValidOrientationMatrix && hasZoomMapRefOrientation) {
            val dot = (lastWorldLook[0] * zoomMapRefLook[0] +
                lastWorldLook[1] * zoomMapRefLook[1] +
                lastWorldLook[2] * zoomMapRefLook[2]).coerceIn(-1f, 1f)
            dot < 0.994f // Rotazione > ~6 gradi: il vecchio fotogramma non corrisponde più alla scena inquadrata
        } else {
            false
        }
        val hasFreshTeleRef = zoomMapRefBitmap != null &&
            zoomMapRefRatio in 4.2f..9.2f &&
            !pannedAwayFromRef &&
            (now - lastZoomMapRefCaptureMs) < 3000L

        if (!force && !pannedAwayFromRef) {
            // Mantiene preferibilmente un fotogramma ampio ~5x-8x senza sovrascriverlo con 11x-14x se siamo fermi
            if (hasFreshTeleRef && atZoom > 9.2f) return
            val minInterval = if (atZoom in 4.5f..9.2f) 380L else 900L
            if (now - lastZoomMapRefCaptureMs < minInterval) return
        } else if (!force && pannedAwayFromRef) {
            if (now - lastZoomMapRefCaptureMs < 240L) return
        }

        val rawBmp = binding.previewView.bitmap ?: return
        val maxSide = 360
        val scale = maxSide.toFloat() / max(rawBmp.width, rawBmp.height).coerceAtLeast(1)
        val thumb = if (scale < 0.95f) {
            val tw = (rawBmp.width * scale).roundToInt().coerceAtLeast(64)
            val th = (rawBmp.height * scale).roundToInt().coerceAtLeast(64)
            Bitmap.createScaledBitmap(rawBmp, tw, th, true).also {
                if (it !== rawBmp) rawBmp.recycle()
            }
        } else {
            rawBmp
        }

        val prev = zoomMapRefBitmap
        zoomMapRefBitmap = thumb
        zoomMapRefRatio = atZoom.coerceIn(0.5f, 12.0f)
        lastZoomMapRefCaptureMs = now
        binding.zoomMinimapView.referenceBitmap = thumb
        binding.zoomMinimapView.referenceZoom = zoomMapRefRatio
        snapshotCurrentOrientationAsZoomRef()
        if (prev != null && !prev.isRecycled && prev !== thumb) {
            prev.recycle()
        }
    }

    private var boxSizer: ValueAnimator? = null

    private fun applyZoomMinimapSize(animate: Boolean) {
        val v = binding.zoomMinimapView
        val targetW = when {
            isZoomMinimapExpanded -> dp(144)
            else -> dp(104)
        }
        val targetH = when {
            isZoomMinimapExpanded -> dp(192)
            else -> dp(138)
        }
        val lp = v.layoutParams ?: return
        boxSizer?.cancel()
        if (!animate || v.visibility != View.VISIBLE || (lp.width == targetW && lp.height == targetH)) {
            lp.width = targetW
            lp.height = targetH
            v.layoutParams = lp
            return
        }
        val startW = lp.width.takeIf { it > 0 } ?: v.width
        val startH = lp.height.takeIf { it > 0 } ?: v.height
        boxSizer = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 210L
            interpolator = iosInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                lp.width = (startW + (targetW - startW) * f).roundToInt()
                lp.height = (startH + (targetH - startH) * f).roundToInt()
                v.layoutParams = lp
            }
            start()
        }
    }

    /** Un tocco sulla mano: inchioda l'immagine, o la libera. */
    private fun toggleHand() {
        if (!isZoomStabilizationActive || !handOffered()) return
        handOn = !handOn
        syncHand()
    }

    /** Cambiando modalità e uscendo dall'app la mano si spegne: la riaccende chi la vuole. */
    private fun dropHand() {
        if (!handOn) return
        handOn = false
        syncHand()
    }

    /** La mano sta a destra della barra dello zoom, a portata di pollice: il suo posto lo tiene libero [BarShape]. */
    private fun syncHand() {
        // Scendendo sotto i 15x si spegne: la volta dopo la riaccende chi la vuole
        if (!isZoomStabilizationActive) handOn = false
        val offered = isZoomStabilizationActive && handOffered()
        zoomFollower?.holding = offered
        zoomFollower?.hand = offered && handOn
        binding.btnZoomStabilization.on = handOn
        binding.zoomMinimapView.isStabilized = offered && handOn
        // Dove c'è la mano la barra le ha già fatto posto: mai l'una senza l'altra
        if (offered && !binding.zoomBar.hand) {
            binding.zoomBar.hand = true
            placeZoomBar()
        }
        fadeTo(binding.btnZoomStabilization, offered)
    }

    private fun updateZoomMinimapUi(zoom: Float) {
        val threshold = if (isZoomMinimapVisible) 14.5f else 15.0f
        // Nei video niente riquadro, come nella Fotocamera Pixel: mentre si registra non si può chiedere un campo più largo
        val shouldShow = !isFrontCamera && zoom >= threshold
        val showsBox = shouldShow && !isVideoMode

        if (shouldShow && !showsBox) {
            val newlyActivatedStab = !isZoomStabilizationActive
            isZoomStabilizationActive = true
            if (isZoomMinimapVisible) hideZoomBox()
            syncHand()
            if (newlyActivatedStab && highZoomChangesCamera()) applyCamera2ProControls()
        } else if (shouldShow) {
            val newlyActivatedStab = !isZoomStabilizationActive
            isZoomStabilizationActive = true
            val drawn = viewfinderDrawsMiniature()
            binding.zoomMinimapView.follow(if (drawn) zoomFollower else null)
            if (drawn && isMinimapLiveFeedRunning) stopMinimapLiveFeed()
            if (drawn && !hasZoomMapRefOrientation) snapshotCurrentOrientationAsZoomRef(silentViewReset = true)

            // Se manca un riferimento ampio o il telefono si è spostato prima di riaprire il PiP, ricattura al volo
            val staleOnOpen = !drawn && !isZoomMinimapVisible && (
                zoomMapRefBitmap == null ||
                    zoomMapRefBitmap?.isRecycled == true ||
                    (System.currentTimeMillis() - lastZoomMapRefCaptureMs) > 4500L ||
                    (hasValidOrientationMatrix && hasZoomMapRefOrientation &&
                        (lastWorldLook[0] * zoomMapRefLook[0] +
                            lastWorldLook[1] * zoomMapRefLook[1] +
                            lastWorldLook[2] * zoomMapRefLook[2]) < 0.985f)
                )
            if (staleOnOpen) {
                maybeCaptureZoomMapReference(minOf(zoom * 0.45f, 8.0f), force = true)
            }
            binding.zoomMinimapView.currentZoom = zoom
            binding.zoomMinimapView.referenceZoom = zoomMapRefRatio
            if (!isZoomMinimapVisible) {
                isZoomMinimapVisible = true
                if (!isSensorHighRate) {
                    registerOrientationSensor(highRate = true)
                }
                applyZoomMinimapSize(animate = false)
                binding.zoomMinimapView.apply {
                    isExpanded = isZoomMinimapExpanded
                    alpha = 0f
                    scaleX = 0.84f
                    scaleY = 0.84f
                    visibility = View.VISIBLE
                    animate().cancel()
                    animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(200L)
                        .setInterpolator(iosInterpolator)
                        .start()
                }
                if (!drawn && !isDualStreamZoomActive) {
                    startMinimapLiveFeed()
                }
            } else if (!drawn && !isDualStreamZoomActive && !isMinimapLiveFeedRunning) {
                startMinimapLiveFeed()
            }
            if (!isDualStreamZoomActive && dualStreamController?.isOpening != true &&
                dualStreamPendingEnterRunnable == null && canActivateDualStreamZoom()
            ) {
                val enterTask = Runnable {
                    dualStreamPendingEnterRunnable = null
                    if (isZoomMinimapVisible && desiredZoomRatio >= 14.8f && canActivateDualStreamZoom()) {
                        enterDualStreamZoomMode()
                    }
                }
                dualStreamPendingEnterRunnable = enterTask
                mainHandler.postDelayed(enterTask, 140L)
            }
            syncHand()
            if (newlyActivatedStab && highZoomChangesCamera()) {
                applyCamera2ProControls()
            }
        } else if (isZoomMinimapVisible || isZoomStabilizationActive) {
            val cameraWasChanged = isZoomStabilizationActive && highZoomChangesCamera()
            isZoomStabilizationActive = false
            hideZoomBox()
            syncHand()
            if (cameraWasChanged) {
                applyCamera2ProControls()
            }
        }
    }

    private fun hideZoomBox() {
        isZoomMinimapVisible = false
        stopMinimapLiveFeed()
        dualStreamPendingEnterRunnable?.let { mainHandler.removeCallbacks(it) }
        dualStreamPendingEnterRunnable = null
        if ((isDualStreamZoomActive || dualStreamController?.isOpening == true) && !isDualStreamVideoRecording) {
            leaveDualStreamWhenShotIsSafe(SystemClock.elapsedRealtime() + 2_500L)
        }
        if (isSensorHighRate) {
            registerOrientationSensor(highRate = false)
        }
        binding.zoomMinimapView.animate().cancel()
        binding.zoomMinimapView.animate()
            .alpha(0f)
            .scaleX(0.86f)
            .scaleY(0.86f)
            .setDuration(165L)
            .setInterpolator(iosInterpolator)
            .withEndAction {
                if (!isZoomMinimapVisible) {
                    binding.zoomMinimapView.visibility = View.GONE
                    binding.zoomMinimapView.follow(null)
                }
            }
            .start()
    }

    /**
     * Il riquadro ha bisogno di un'immagine larga di adesso: la fotocamera si allarga finché il telefono si muove, poi torna
     * allo zoom scelto. Lo zoom sullo schermo non cambia. Mai durante uno scatto, un filmato o un altro zoom.
     */
    private fun glanceWide(follower: ZoomViewfinder, wide: Boolean) {
        if (zoomFollower !== follower || isFrontCamera || isBoundDirectlyToPhysicalSensor || lastSentRearHwZoom <= 0f) return
        val busy = zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning || follower.model.held
        if (!wide) {
            if (!busy && abs(lastSentRearHwZoom - lastDesiredHwZoom) > 0.0015f) sendAnticipatedZoom(lastDesiredHwZoom)
            return
        }
        if (busy || !glanceAllowed()) return
        // Mai cambiando lente: sarebbe lento, e si vedrebbe
        val lens = lensStarts().lastOrNull { it <= ln(lastDesiredHwZoom.toDouble()) + 0.003 }?.let { exp(it).toFloat() * 1.004f } ?: 0f
        val zoom = max(WideGlance.ZOOM.toFloat(), lens)
        if (zoom < lastDesiredHwZoom * 0.8f) sendAnticipatedZoom(zoom)
    }

    private fun glanceAllowed(): Boolean = !isVideoMode && !isCapturing && activeRecording == null && activeCountdown == null &&
        !isDualStreamZoomActive && manualShutterNs == null

    /**
     * True se passare i 15x cambia qualcosa nella fotocamera. Con il mirino a zoom fluido no, a meno che lo stabilizzatore
     * ottico fosse spento: cambiare la stabilizzazione a metà di uno zoom può fermare l'immagine per un attimo.
     */
    private fun highZoomChangesCamera(): Boolean = zoomFollower == null || (supportsOis && !opticalStabilizationEnabled)

    private fun recenterZoomMinimapAndLockFocus() {
        snapshotCurrentOrientationAsZoomRef()
        val pw = binding.previewView.width
        val ph = binding.previewView.height
        if (pw > 0 && ph > 0) {
            triggerTapToFocus(pw * 0.5f, ph * 0.5f, lockAfAe = true)
        }
    }

    /** Molti telefoni economici, e tante frontali, non accettano ISO e tempo scelti a mano: lì l'esposizione resta automatica. */
    private fun manualExposureMissing(): Boolean = activeFacts?.manualSensor == false

    /** ISO e tempo da usare in manuale, con il valore lasciato su Auto già calcolato. Null = esposizione automatica. */
    private fun manualExposureNow(): CameraChoices.Exposure? = if (manualExposureMissing()) null else CameraChoices.manualExposure(
        manualIso, manualShutterNs, meteredIso, meteredExposureNs,
        isoRange.lower, isoRange.upper, exposureTimeRange.lower, exposureTimeRange.upper,
        // Il cursore Luce continua a contare, finché uno dei due valori è su Auto
        evStops = (evCompensation - meteredEvIndex) * evStep
    )

    private fun applyCamera2ProControls() {
        // Con ISO o tempo manuali il flash non può misurare la scena: chiederlo farebbe aspettare fino a 5 secondi
        val wantedFlash = mapImageCaptureFlashMode()
        imageCapture?.let { if (activeExtensionMode == ExtensionMode.NONE && it.flashMode != wantedFlash) it.flashMode = wantedFlash }
        if (isDualStreamZoomActive) {
            dualStreamController?.updateControls(buildDualStreamControlState())
            return
        }
        val boundCamera = camera ?: return

        if (!isVideoMode && !isQuickVideoRebindSession &&
            currentPhotoMode == PhotoMode.STANDARD &&
            activeExtensionMode == ExtensionMode.AUTO &&
            hasManualPhotoProOverrides()
        ) {
            // Passaggio immediato a Camera2 Pro diretto quando l'utente usa ISO/Shutter/Focus/WB manuali
            bindCameraUseCases(animateTransition = false)
            return
        }

        val isManualExposure = manualExposureNow() != null
        val isNightVideoMode = isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT
        val isVideoLikeSession = isVideoMode || isQuickVideoRebindSession
        if (!isManualExposure && boundCamera.cameraInfo.exposureState.isExposureCompensationSupported) {
            val modeEvBoost = when {
                // Di notte un po' di luce in più, e sopra quella scelta a mano
                isNightVideoMode -> nightVideoEvBoostSteps + evCompensation
                !isVideoMode && currentPhotoMode == PhotoMode.NIGHT && activeExtensionMode == ExtensionMode.NONE -> 4 + evCompensation
                else -> evCompensation
            }
            boundCamera.cameraControl.setExposureCompensationIndex(
                modeEvBoost.coerceIn(evRange.lower, evRange.upper)
            )
        }

        if (!isVideoLikeSession && activeExtensionMode != ExtensionMode.NONE) {
            // Con Google Night Sight / HDR+ Extensions NON toccare Camera2CameraControl:
            // lascia 100% del controllo di esposizione multi-frame, OIS e NR all'ISP Google Tensor!
            holdNightFocus(boundCamera)
            return
        }

        try {
            val c2Control = Camera2CameraControl.from(boundCamera.cameraControl)
            val isLongExposureMode = !isVideoMode && currentPhotoMode == PhotoMode.LONG_EXPOSURE
            val isNightFallbackMode = !isVideoMode && currentPhotoMode == PhotoMode.NIGHT && activeExtensionMode == ExtensionMode.NONE
            val hasManualOverride = isManualExposure || heldFocus != null || wbModeIndex != 0 || isLongExposureMode || isNightFallbackMode || isNightVideoMode

            // Solo modi che questa fotocamera dichiara: una frontale a fuoco fisso, per esempio, non ha il fuoco continuo
            val facts = activeFacts
            val wantedAfMode = when {
                !continuousAutoFocusEnabled -> CaptureRequest.CONTROL_AF_MODE_AUTO
                isVideoLikeSession -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            val preferredAfMode = CameraChoices.supported(
                facts?.afModes, wantedAfMode,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE, CaptureRequest.CONTROL_AF_MODE_AUTO, CaptureRequest.CONTROL_AF_MODE_OFF
            )

            val hwEffectMode = CameraChoices.supported(
                facts?.effects,
                CaptureRequest.CONTROL_EFFECT_MODE_OFF
            )

            if (!hasManualOverride) {
                val cleanOpts = CaptureRequestOptions.Builder().apply {
                    preferredAfMode?.let { setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, it) }
                    hwEffectMode?.let { setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, it) }
                    applyOpticalStabilizationOption(this)
                }.build()
                c2Control.setCaptureRequestOptions(cleanOpts)
                return
            }

            val opts = CaptureRequestOptions.Builder()

            if (wbModeIndex != 0) {
                CameraChoices.supported(facts?.awbModes, wbModes[wbModeIndex].second)?.let {
                    opts.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, it)
                }
            }

            val held = heldFocus
            if (held != null && minFocusDistance > 0f) {
                opts.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                opts.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, held.coerceIn(0f, minFocusDistance))
            } else {
                preferredAfMode?.let { opts.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, it) }
            }

            // CONTROL_AE_MODE si tocca solo per spegnere l'automatismo: scrivere "ON" annullerebbe il flash, che CameraX
            // comanda proprio con questa voce (ON_AUTO_FLASH, ON_ALWAYS_FLASH).
            val manual = manualExposureNow()
            when {
                manual != null -> {
                    opts.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    opts.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manual.iso)
                    opts.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, manual.ns)
                }
                isLongExposureMode && !manualExposureMissing() -> {
                    // Esposizione lunga controllata (0.5s) con ISO basso per scie luminose e acqua setosa
                    opts.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    val lowIso = isoRange.lower.coerceAtLeast(50)
                    val longExp = 500_000_000L.coerceIn(exposureTimeRange.lower, exposureTimeRange.upper)
                    opts.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, lowIso)
                    opts.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, longExp)
                }
                isNightVideoMode -> {
                    // Video notturno fluido: FAST NR + EDGE OFF evita scatti/impastamento da sharpening sulla grana
                    if (supportsFastNoiseReduction) {
                        opts.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                    }
                    if (supportsEdgeOff) {
                        opts.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                    } else if (supportsFastEdge) {
                        opts.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                    }
                }
            }

            hwEffectMode?.let { opts.setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, it) }
            applyOpticalStabilizationOption(opts)

            c2Control.setCaptureRequestOptions(opts.build())
        } catch (_: Exception) {
        }
    }

    /** Zoom e lente di un fotogramma: il mirino li aspetta per mostrarlo, quindi passano prima di tutto il resto. */
    private fun forwardFrameZoom(result: CaptureResult, complete: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val zoom = result.get(CaptureResult.CONTROL_ZOOM_RATIO)?.takeIf { it > 0.1f } ?: return
        val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        val focal = result.get(CaptureResult.LENS_FOCAL_LENGTH)
        val physical = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        if (!complete && (focal == null || physical == null)) return
        lastConfirmedHwZoom = zoom
        zoomFollower?.onFrameResult(ts, zoom, "${physical.orEmpty()}/${focal ?: 0f}", whiteRecipe(result))
    }

    private val whiteTurn = FloatArray(9)

    /** Con quali guadagni e con quale matrice il telefono ha ricavato i colori di questo fotogramma: vedi [SteadyWhite]. */
    private fun whiteRecipe(result: CaptureResult): DoubleArray? {
        val gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS) ?: return null
        // Scelto a mano: si deve vedere subito
        if (wbModeIndex != 0) return null
        val turn = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
        if (turn != null) for (r in 0..2) for (c in 0..2) whiteTurn[r * 3 + c] = turn.getElement(c, r).toFloat()
        return SteadyWhite.recipe(gains.red, (gains.greenEven + gains.greenOdd) / 2f, gains.blue, if (turn != null) whiteTurn else null)
    }

    /**
     * Notturna e simili: la sessione la gestisce il telefono, che dei suoi fotogrammi può dire molto, poco o niente. Qui si
     * prende ciò che dice; se non basta ci pensa [zoomProbe].
     */
    private inner class ExtensionFrames : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            lastTelemetryMs = SystemClock.elapsedRealtime()
            if (firstTelemetryMs == 0L) firstTelemetryMs = lastTelemetryMs
            // Se lo dice, girando la fotocamera si sa quando ha trovato luce e colori, invece di aspettare sempre il massimo
            result.get(CaptureResult.CONTROL_AE_STATE)?.let { lastAeState = it }
            result.get(CaptureResult.CONTROL_AWB_STATE)?.let { lastAwbState = it }
            forwardFrameZoom(result, complete = true)
            if (isTrial) noteLight(result)
        }
    }

    /**
     * Poco dopo l'aggancio: i fotogrammi del mirino hanno il loro zoom? Se il telefono non lo dice (può succedere nella
     * Notturna) il mirino lo riconosce dalle immagini, e alla fotocamera si chiede uno zoom alla volta.
     */
    private val zoomProbe = object : Runnable {
        override fun run() {
            val follower = zoomFollower?.takeIf { it === zoomSyncProcessor?.viewfinder } ?: return
            if (follower.guessesZoom) return
            val share = follower.model.knownShare()
            val extension = activeExtensionMode != ExtensionMode.NONE
            val zooming = zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning ||
                System.currentTimeMillis() - max(lastRearZoomDispatchMs, lastFrontZoomDispatchMs) < 450L
            when {
                share.isNaN() -> if (SystemClock.elapsedRealtime() - zoomSyncBoundMs > 15_000L) return
                share >= 0.5f -> {
                    if (extension) onFrameZoomKnown("lo dice il telefono")
                    return
                }
                // Fuori dalla Notturna i dati ci sono sempre: si rinuncia solo se non ne combacia proprio nessuno
                (extension || share == 0f) && !zooming -> {
                    val present = if (isFrontCamera) currentFrontHwZoom else lastSentRearHwZoom
                    zoomSteps.start(present)
                    follower.onZoomSeen = { seen -> mainHandler.post { onZoomSeen(follower, seen) } }
                    follower.guessZoom(present)
                    onFrameZoomKnown("riconosciuto dalle immagini")
                    return
                }
            }
            mainHandler.postDelayed(this, 100L)
        }
    }

    /** Da qui il mirino può seguire lo zoom, e anche ingrandire oltre il massimo della fotocamera. */
    private fun onFrameZoomKnown(how: String) {
        shotLog.event("${extensionLabel(activeExtensionMode)}: zoom dei fotogrammi $how")
        tuneZoomFollower()
        if (zoomAnimator?.isRunning != true && !isSmoothZoomLoopRunning) {
            applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false)
        }
    }

    private fun onZoomSeen(follower: ZoomViewfinder, zoom: Float) {
        if (zoomFollower !== follower || !follower.guessesZoom) return
        zoomSteps.onSeen(zoom)
        lastConfirmedHwZoom = zoom
        // Movimento già finito: adesso si può chiedere l'ultimo pezzo
        if (zoomAnimator?.isRunning != true && !isSmoothZoomLoopRunning) settleCameraZoom()
    }

    private val liveTelemetryCallback = object : CameraCaptureSession.CaptureCallback() {
        // Alcuni telefoni mandano zoom e lente prima degli altri dati
        override fun onCaptureProgressed(session: CameraCaptureSession, request: CaptureRequest, partialResult: CaptureResult) {
            forwardFrameZoom(partialResult, complete = false)
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            forwardFrameZoom(result, complete = true)
            val focalMm = result.get(CaptureResult.LENS_FOCAL_LENGTH)
            val activePhysId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            val frameHwZoom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) result.get(CaptureResult.CONTROL_ZOOM_RATIO) else null

            result.get(CaptureResult.CONTROL_AF_STATE)?.let { lastAfState = it }
            result.get(CaptureResult.CONTROL_AE_STATE)?.let { lastAeState = it }
            result.get(CaptureResult.CONTROL_AWB_STATE)?.let { lastAwbState = it }
            lensMoving = result.get(CaptureResult.LENS_STATE) != CaptureResult.LENS_STATE_STATIONARY
            if (isTrial) noteLight(result)
            lastTelemetryMs = SystemClock.elapsedRealtime()
            if (firstTelemetryMs == 0L) firstTelemetryMs = lastTelemetryMs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                nightIndicator = result.get(CaptureResult.EXTENSION_NIGHT_MODE_INDICATOR) ?: 0
            }
            watchMacro(result)
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val wbGains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
            val frameDurNs = result.get(CaptureResult.SENSOR_FRAME_DURATION)
            val reportedAeRange = result.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)
            if (activeRecording != null && iso != null && exp != null) {
                filmLight?.note(
                    SystemClock.elapsedRealtime(), iso, result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100, exp,
                    frameDurNs ?: 0L, wbGains?.red ?: 0f, wbGains?.blue ?: 0f, desiredZoomRatio
                )
            }

            if (activePhysId != null) {
                val prevPhys = lastConfirmedPhysicalId
                lastConfirmedPhysicalId = activePhysId
                if (prevPhys != null && prevPhys != activePhysId) {
                    if (isZoomSeamActive && seamWaitingForPhysicalSwitch) {
                        seamWaitingForPhysicalSwitch = false
                        mainHandler.removeCallbacks(zoomSeamForceDissolveRunnable)
                        // Attende 45ms (1-2 frame) per stabilizzare esposizione/AWB del nuovo sensore, poi dissolve a 120Hz
                        mainHandler.postDelayed(zoomSeamForceDissolveRunnable, 45L)
                    }
                    // Sincronizza la calibrazione colore solo dove serve davvero (Video o non-Pixel o Stile personalizzato)
                    if (lensColorHarmonyMode != LensColorHarmonyMode.OFF && !isFrontCamera &&
                        (isVideoMode || isQuickVideoRebindSession || !isPixelDevice() || isCustomStyleActive())
                    ) {
                        mainHandler.post {
                            val confirmedSlot = getCurrentActiveLensColorSlot(preferConfirmedHardware = true)
                            if (confirmedSlot != lastAppliedColorSlot) {
                                applyLiveStylePreview()
                            }
                        }
                    }
                }
            }

            if (iso != null && manualIso == null) lastAutoIso = iso
            if (exp != null && manualShutterNs == null) lastAutoExposureNs = exp
            if (iso != null && exp != null && result.get(CaptureResult.CONTROL_AE_MODE) != CaptureResult.CONTROL_AE_MODE_OFF) {
                meteredIso = iso
                meteredExposureNs = exp
                meteredEvIndex = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) ?: 0
            }

            val reportedSlot = if (activePhysId != null) physicalIdToSlot[activePhysId] else null
            val focalMatchedSlot = if (focalMm != null && discoveredRearSensors.isNotEmpty()) {
                discoveredRearSensors.values.minByOrNull { abs(it.focalMm - focalMm) }?.slot
            } else {
                null
            }
            fun slotHudLabel(slot: RearSensorSlot): String =
                if (slot == RearSensorSlot.TELEPHOTO) getTelephotoShortLabel() else slot.shortLabel

            activeSensorHudTag = when {
                isFrontCamera -> "Front"
                selectedRearSensor != RearSensorSlot.AUTO && isBoundDirectlyToPhysicalSensor -> slotHudLabel(selectedRearSensor)
                reportedSlot != null -> slotHudLabel(reportedSlot)
                focalMatchedSlot != null -> slotHudLabel(focalMatchedSlot)
                focalMm != null && focalMm < 3.6f -> "UW"
                hasPhysicalTelephoto() && focalMm != null && focalMm > 11.0f -> getTelephotoShortLabel()
                else -> "1x"
            }

            val activeSlotForLight = getCurrentActiveLensColorSlot()
            val fallbackAperture = when (activeSlotForLight) {
                LensColorHarmonizer.LensSlot.ULTRAWIDE -> activePixelLensProfile.ultrawide.aperture
                LensColorHarmonizer.LensSlot.TELEPHOTO ->
                    activePixelLensProfile.telephoto?.aperture ?: activePixelLensProfile.wide.aperture
                LensColorHarmonizer.LensSlot.FRONT -> activePixelLensProfile.front.aperture
                LensColorHarmonizer.LensSlot.MAIN -> activePixelLensProfile.wide.aperture
            }
            val activeAperture = result.get(CaptureResult.LENS_APERTURE) ?: fallbackAperture
            val lightTierChanged = lowLightFluidityEngine.ingestExposure(
                iso = iso,
                exposureNs = exp,
                aperture = activeAperture,
                nowMs = SystemClock.elapsedRealtime(),
                isRecording = activeRecording != null
            )

            // Guardia anti-drop dedicata ai Video 60fps in scarsa luce: se l'HAL scende sotto ~45fps passa a [30,30] fissi
            val videoDropGuardTriggered = if (isVideoMode && currentVideoSubMode != VideoSubMode.NIGHT &&
                manualIso == null && manualShutterNs == null
            ) {
                lowLightFluidityEngine.evaluateVideoFpsHealth(
                    requestedRange = activeVideoLockedFpsRange,
                    frameDurNs = frameDurNs,
                    reportedAeRange = reportedAeRange,
                    isRecording = activeRecording != null
                )
            } else {
                false
            }

            if ((lightTierChanged || videoDropGuardTriggered) &&
                manualIso == null && manualShutterNs == null && activeRecording == null
            ) {
                if (isVideoMode && currentVideoSubMode != VideoSubMode.NIGHT) {
                    val effectiveMaxFps = realVideoFps()
                    val tuning = lowLightFluidityEngine.resolveTuning(activeSlotForLight, effectiveMaxFps)
                    val nextRange = videoFpsRange(tuning.recommendedFps)
                    if (nextRange != null && activeVideoLockedFpsRange != nextRange) {
                        activeVideoLockedFpsRange = nextRange
                    }
                    mainHandler.removeCallbacks(applyLowLightControlsRunnable)
                    mainHandler.post(applyLowLightControlsRunnable)
                }
                // In Foto si cambia velocità solo se la luce è cambiata davvero e per un po', mai durante uno zoom o uno scatto
                if (!isVideoMode && activePhotoPreviewFpsRange != null) mainHandler.post { retunePhotoRate() }
            }

            val _oisState = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)
            val blendChanged = lensColorHarmonizer.setLowLightBlend(lowLightFluidityEngine.getLowLightBlend())
            val colorChanged = if (lensColorHarmonyMode != LensColorHarmonyMode.OFF && wbGains != null) {
                val physTag = activePhysId ?: activeSensorHudTag
                lensColorHarmonizer.ingestTelemetry(physTag, wbGains)
            } else {
                false
            }
            if (isVideoGlEffectActive && (colorChanged || blendChanged)) {
                activeVideoGlProcessor?.let { syncVideoGlProcessorUniforms(it) }
            }
            val needsLiveColorHarmonyRefresh = lensColorHarmonyMode != LensColorHarmonyMode.OFF &&
                (isVideoMode || isQuickVideoRebindSession || !isPixelDevice())
            if (needsLiveColorHarmonyRefresh && (colorChanged || blendChanged)) {
                val nowMs = System.currentTimeMillis()
                // Throttle a 220ms: evita flush continui di RenderEffect su GPU durante i movimenti veloci
                if (nowMs - lastColorHarmonyRefreshMs >= 220L) {
                    lastColorHarmonyRefreshMs = nowMs
                    mainHandler.removeCallbacks(refreshColorHarmonyPreviewRunnable)
                    mainHandler.post(refreshColorHarmonyPreviewRunnable)
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // La schermata: tasti sempre allo stesso posto, mirino che in 16:9 e nei video si allunga verso l'alto
    // ------------------------------------------------------------------------------------------------------------------

    private lateinit var colors: PhoneColors
    private val dens: Float get() = resources.displayMetrics.density
    private var stage: StageGeometry? = null
    private val stageNow = FloatArray(4)
    /**
     * Bordo alto e bordo basso: due molle, perché l'immagine salga prima di scendere. Arrivano insieme alla barra dello zoom e alle scritte
     * (vedi [Spring.PASS_K]), senza rimbalzo: cambiando modalità si muove tutto come un pezzo solo.
     */
    private val stageTall = Spring(0f, 400f, 39f)
    private val stageLow = Spring(0f, 330f, 36f)
    private val stageMotion = Motion { dt ->
        val a = stageTall.step(dt)
        val b = stageLow.step(dt)
        placeViewfinder()
        a || b
    }

    /** Lo stile scelto. All'apertura è sempre Originale. */
    private var currentLook: Look = Look.ORIGINAL
    private val styleGlass by lazy { StyleGlass(binding.viewfinderContent) }
    private var glassHeld = false
    private var glassFrom = 0f
    private val glassMotion = Motion { dt ->
        val moving = styleGlass.step(dt, glassHeld)
        drawGlass()
        moving
    }

    private enum class Slot { NONE, MODES, STYLES, APPLIED, MANUAL, SOCIAL }
    private var shownSlot = Slot.NONE
    private var isManualVisible = false
    private var isMorePageVisible = false
    private var manualTool = ManualTool.LIGHT
    private val toolButtons = ArrayList<Pair<RoundButton, TextView>>()

    private enum class ManualTool(val label: String) {
        LIGHT("Luce"), SHADOWS("Ombre"), WHITE("Bianco"), FOCUS("Fuoco"), TIME("Tempo"), ISO("ISO");

        val glyph: Glyph get() = when (this) {
            LIGHT -> Glyphs.light
            SHADOWS -> Glyphs.shadows
            WHITE -> Glyphs.white
            FOCUS -> Glyphs.focus
            TIME -> Glyphs.clock
            ISO -> Glyphs.iso
        }
    }

    private val turnSpring = Spring(0f, 260f, 27f, 0.05f)
    private val turnMotion = Motion { dt ->
        val m = turnSpring.step(dt)
        applyTurn()
        m
    }

    private fun setupScreen() {
        val b = binding
        // I due tasti ai lati sono speculari: quello di sinistra gira al contrario
        b.btnStylesToggle.apply { glyph = Glyphs.styles; glyphSize = 28f; swirl = -1f }
        b.btnCameraSettings.apply { glyph = Glyphs.gear; glyphSize = 27f }
        b.btnQuickShareToggle.glyph = Glyphs.share
        b.btnSwitchCamera.apply { glyph = Glyphs.flip; glyphSize = 27f }
        b.btnOneHandZoom.apply { glyph = Glyphs.zoom; glyphSize = 24f; caption = "Zoom+"; arrows = true }
        b.btnZoomStabilization.apply { glyph = Glyphs.hand; glyphSize = 25f; clear = true }
        b.quickVideoLockPill.glyph = Glyphs.lockOpen
        b.btnShareMore.apply { glyph = Glyphs.more; glyphSize = 22f }
        b.primaryModeSwitch.apply {
            tall = 52f
            setItems(listOf(ConnectedGroup.Item(null, "Foto", Glyphs.photo, 92f, 72f), ConnectedGroup.Item(null, "Video", Glyphs.video, 92f, 72f)), 0)
            onPick = { if (it == 0) goToPhoto() else goToVideo() }
        }
        b.modeGroup.apply {
            setPadding(dp(6), dp(4), dp(6), dp(4))
            onPick = { i ->
                if (isVideoMode) videoModes.getOrNull(i)?.let { selectVideoSubMode(it, this) }
                else photoModes.getOrNull(i)?.let { selectPhotoMode(it, this) }
            }
        }
        b.styleGroup.apply {
            setPadding(dp(60), dp(4), dp(60), dp(4))
            pad = 15f
            setItems(Look.entries.map { ConnectedGroup.Item(it.label, "Stile ${it.label}") }, 0)
            onPick = { tapStyle(Look.entries[it]) }
            // Cambiando spazio la riga si rimisura: lo stile scelto torna in mezzo prima che la si veda
            addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) centreStyle(animate = false) }
        }
        b.appliedGroup.apply {
            setPadding(dp(6), dp(4), dp(6), dp(4))
            onPick = {
                if (it == 2) { haptics.click(this); dropStyle() }
                else { haptics.click(this); setStylesPanelVisible(true) }
            }
        }
        for (view in listOf(b.modeGroup, b.styleGroup, b.appliedGroup)) view.backdrop = b.viewfinderCard
        b.zoomBar.backdrop = b.viewfinderCard
        b.manualSlider.backdrop = b.viewfinderCard
        b.settingsSheet.backdrop = b.viewfinderCard
        b.badges.backdrop = b.viewfinderCard
        b.badges.onTap = { chip, off -> haptics.tick(chip); if (activeRecording == null) off() }
        for (tool in ManualTool.entries) {
            val button = RoundButton(this).apply {
                glyph = tool.glyph
                glyphSize = 24f
                contentDescription = tool.label
                setOnClickListener { haptics.tick(it); manualTool = tool; syncManual(animate = true) }
            }
            val name = TextView(this).apply {
                text = tool.label
                textSize = 12f
                typeface = Fonts.weight(600)
                gravity = Gravity.CENTER
                includeFontPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(button, LinearLayout.LayoutParams(dp(47), dp(47)))
                addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            }
            toolButtons.add(button to name)
            b.manualTools.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        for (text in listOf(b.tvRecTimer, b.tvNotice)) {
            text.typeface = Fonts.weight(if (text === b.tvRecTimer) 700 else 600)
            Fonts.round(text.paint)
        }
        dressScreen()
        b.viewfinderContent.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or, ob ->
            if ((r - l != or - ol || bt - t != ob - ot) && styleGlass.open.value > 0f) drawGlass()
        }
        b.rootLayout.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or, ob ->
            if (r - l != or - ol || bt - t != ob - ot) b.rootLayout.post { buildStage() }
        }
    }

    /** I colori del tema del telefono, su ogni comando. Cambiando sfondo del telefono cambiano anche qui. */
    private fun dressScreen() {
        val next = PhoneColors(this)
        if (::colors.isInitialized && next == colors) return
        colors = next
        val b = binding
        for (v in listOf(b.btnStylesToggle, b.btnCameraSettings, b.btnQuickShareToggle, b.btnSwitchCamera, b.btnOneHandZoom, b.btnZoomStabilization, b.quickVideoLockPill, b.btnShareMore)) v.colors = next
        for (v in listOf(b.primaryModeSwitch, b.modeGroup, b.styleGroup, b.appliedGroup)) v.colors = next
        for ((button, name) in toolButtons) { button.colors = next; name.setTextColor(next.faint) }
        b.zoomBar.colors = next
        b.manualSlider.colors = next
        b.btnShutter.colors = next
        b.countView.colors = next
        b.settingsSheet.colors = next
        b.badges.colors = next
    }

    /** Le misure dello schermo e delle sue barre sono arrivate. */
    private var insetsKnown = false

    /**
     * I comandi vanno al loro posto prima del primo disegno, non subito dopo: riaprendo l'app si vedevano per un attimo tutti ammucchiati
     * in alto a sinistra. Le misure della finestra Android le dice già adesso; se poi non fossero quelle vere, il primo disegno aspetta.
     */
    private fun placeBeforeDrawing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val metrics = windowManager.currentWindowMetrics
                takeInsets(WindowInsetsCompat.toWindowInsetsCompat(metrics.windowInsets))
                buildStage(metrics.bounds.width(), metrics.bounds.height())
            } catch (_: Exception) {
                stage = null
            }
        }
        val root = binding.root
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            private var held = 0

            override fun onPreDraw(): Boolean {
                // Al più qualche fotogramma: l'apertura non deve mai aspettare davvero
                if (held++ < 4) {
                    if (stage == null && insetsKnown) buildStage()
                    if (stage == null || root.isLayoutRequested) return false
                }
                root.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    /** Com'era fatto lo schermo quando sono arrivate le misure delle sue barre. */
    private var insetsFor = 0

    /** True se sono cambiate. */
    private fun takeInsets(windowInsets: WindowInsetsCompat): Boolean {
        val screen = resources.configuration.run { screenWidthDp * 10_000 + screenHeightDp }
        // Se sullo stesso schermo una barra sparisce del tutto è Android che la sta rifacendo: torna subito, e intanto i tasti restano dove
        // sono. Su un telefono emulato si sono visti scendere tutti e poi risalire
        val same = insetsKnown && screen == insetsFor
        insetsFor = screen
        fun held(now: Int, before: Int) = if (now == 0 && same) before else now
        // Anche con l'ora nascosta il suo posto resta contato: i tasti non si devono muovere quando sparisce
        val bars = windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
        val hole = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val top = held(max(bars.top, hole.top), insetTopPx)
        val bottom = held(max(bars.bottom, hole.bottom), insetBottomPx)
        val gesture = held(windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom, insetGesturePx)
        if (top == insetTopPx && bottom == insetBottomPx && gesture == insetGesturePx) return false
        insetTopPx = top
        insetBottomPx = bottom
        insetGesturePx = gesture
        return true
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { _, windowInsets ->
            if (takeInsets(windowInsets)) stage = null
            insetsKnown = true
            if (stage == null) binding.rootLayout.post { buildStage() }
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.rootLayout)
    }

    /** Mette i tasti al loro posto: si fa una volta, e di nuovo solo se lo schermo cambia misura. */
    private fun buildStage(w: Int = binding.rootLayout.width, h: Int = binding.rootLayout.height) {
        val b = binding
        if (w == 0 || h == 0 || isDestroyed) return
        val d = dens
        val g = StageGeometry(w / d, h / d, insetTopPx / d, insetBottomPx / d, insetGesturePx / d)
        stage = g
        fun centre(view: View, x: Float, y: Float) {
            val lp = view.layoutParams
            view.translationX = x * d - lp.width / 2f
            view.translationY = y * d - lp.height / 2f
        }
        centre(b.btnGallery, g.sideX[0], g.shutterY)
        centre(b.btnQuickShareToggle, g.sideX[1], g.shutterY)
        centre(b.quickVideoLockPill, g.sideX[1], g.shutterY)
        centre(b.btnShutter, g.middle, g.shutterY)
        // Più alta del tasto: ci stanno le freccette, e premuta si allunga fino a loro
        resize(b.btnOneHandZoom, dp(56), ((g.zoomTall + 8f) * d).roundToInt())
        centre(b.btnOneHandZoom, g.sideX[2], g.shutterY)
        centre(b.btnSwitchCamera, g.sideX[3], g.shutterY)
        val low = g.lowTop + g.lowRow / 2f
        centre(b.btnStylesToggle, g.sideX[0], low)
        centre(b.btnCameraSettings, g.sideX[3], low)
        b.primaryModeSwitch.translationY = g.lowTop * d
        for (row in listOf(b.modeGroup, b.appliedGroup)) row.translationY = (g.slotY - 24f) * d
        val slotWide = min(360f, g.width - 24f)
        resize(b.manualSlider, (slotWide * d).roundToInt(), dp(48))
        centre(b.manualSlider, g.middle, g.slotY)
        resize(b.quickShareDock, (slotWide * d).roundToInt(), dp(52))
        centre(b.quickShareDock, g.middle, g.slotY)
        val toolsLeft = g.sideX[0] + g.round / 2f + 6f
        resize(b.manualTools, ((g.width - 6f - toolsLeft) * d).roundToInt(), dp(68))
        b.manualTools.translationX = toolsLeft * d
        for ((view, rest) in manualPlaces()) view.translationY = rest
        b.settingsSheet.setStage(g)
        stageMotion.stop()
        syncStage(animate = false)
        if (isStylesPanelVisible) fitNames()
    }

    private fun resize(view: View, width: Int, height: Int) {
        val lp = view.layoutParams
        if (lp.width == width && lp.height == height) return
        lp.width = width
        lp.height = height
        view.layoutParams = lp
    }

    private fun isWide16x9ViewfinderActive(): Boolean = isVideoMode || isQuickVideoRebindSession || photoAspectRatio == PhotoAspectRatio.RATIO_16_9

    /** Porta il mirino alla forma che serve adesso. [animate]: con la molla, altrimenti di colpo. */
    private fun syncStage(animate: Boolean = true) {
        val tall = isWide16x9ViewfinderActive()
        val goal = if (tall) 1f else 0f
        stageTall.target = goal
        stageLow.target = goal
        if (!animate || stage == null || !Motion.wanted || !binding.rootLayout.isLaidOut) {
            stageTall.jump(goal)
            stageLow.jump(goal)
            placeViewfinder()
        } else if (!(stageTall.still && stageLow.still)) {
            stageMotion.start()
        }
        // In 16:9 l'immagine arriva in cima: ora e batteria le starebbero sopra
        val bars = WindowInsetsControllerCompat(window, binding.rootLayout)
        if (tall) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            bars.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun placeViewfinder() {
        val g = stage ?: return
        val b = binding
        val d = dens
        g.viewfinder(stageTall.value, stageLow.value, stageNow)
        val left = (stageNow[0] * d).roundToInt()
        val top = (stageNow[1] * d).roundToInt()
        val wide = (stageNow[2] * d).roundToInt() - left
        val tall = (stageNow[3] * d).roundToInt() - top
        for (view in listOf(b.viewfinderCard, b.focusView)) {
            val lp = view.layoutParams as FrameLayout.LayoutParams
            if (lp.leftMargin != left || lp.topMargin != top || lp.width != wide || lp.height != tall) {
                lp.leftMargin = left; lp.topMargin = top; lp.width = wide; lp.height = tall
                view.layoutParams = lp
            }
        }
        b.viewfinderCard.corner = 40f * d
        val up = stageTall.value.coerceIn(0f, 1f)
        placeZoomBar()
        b.focusView.floor = (g.barTop - 10f - stageNow[1]) * d
        b.badges.translationX = (stageNow[0] + 12f) * d
        b.badges.translationY = g.badgeTop(up) * d
        b.badges.glassy = (g.badgeTop(up) + g.badge - stageNow[1]) / g.badge
        b.tvRecTimer.translationY = (max(stageNow[1] + 16f, g.badgeTop(1f) - 4f)) * d
        noticeY = stageNow[1] + (stageNow[3] - stageNow[1]) * 0.42f
        holdStillY = max(stageNow[1] + 16f, g.badgeTop(1f) - 4f)
        b.tvNotice.translationY = (if (holdingStill) holdStillY else noticeY) * d
        b.countView.translationY = (stageNow[1] + (stageNow[3] - stageNow[1]) * 0.46f - 82f) * d
        b.zoomMinimapView.translationX = -(g.width - stageNow[2] + 12f) * d
        b.zoomMinimapView.translationY = (stageNow[1] + 14f + (g.badgeTop(1f) - 8f) * up) * d
        styleGlass.span = stageNow[2] - stageNow[0]
        b.styleScroll.translationY = (g.namesY(stageLow.value) - 24f) * d
        b.styleTitles.translationY = (stageNow[1] + 56f * up) * d
        b.styleArrows.translationY = ((stageNow[1] + stageNow[3]) / 2f - 32f) * d
        b.bottomScrim.alpha = 0.7f * stageLow.value.coerceIn(0f, 1f)
        // Mentre il bordo dell'immagine passa dietro la riga, i tasti da pieni diventano di vetro insieme a lui, o al contrario
        val under = ((stageNow[3] - (g.slotY - g.slotRow / 2f)) / g.slotRow).coerceIn(0f, 1f)
        val glassy = under > 0f
        b.modeGroup.glassy = under
        b.styleGroup.glassy = under
        b.appliedGroup.glassy = under
        b.manualSlider.overImage = under > 0.5f
        // Il vetro guarda ciò che ha dietro: se l'immagine si sposta va ridisegnato
        b.zoomBar.invalidate()
        if (glassy) { b.modeGroup.invalidate(); b.styleGroup.invalidate(); b.appliedGroup.invalidate(); b.manualSlider.invalidate() }
        b.settingsSheet.follow(stageNow)
    }

    /** Con il carosello degli stili la barra dello zoom si alza un filo, per stare dentro il vetro. */
    private fun placeZoomBar() {
        val g = stage ?: return
        val lift = StageGeometry.LIFT * styleGlass.carousel.coerceIn(0f, 1.1f)
        binding.zoomBar.translationY = (g.barTop - 12f - lift) * dens
        // Sulla stessa riga della barra, e sempre nello stesso punto: la barra non ci arriva mai
        binding.btnZoomStabilization.translationX = (binding.zoomBar.handX(g.width) - BarShape.HAND / 2f) * dens
        binding.btnZoomStabilization.translationY = (g.barTop + (g.bar - BarShape.HAND) / 2f - lift) * dens
    }

    // ---- icone dritte per chi guarda, comunque si tenga il telefono

    private fun turnIcons(rotation: Int) {
        val wanted = if (isSystemAutoRotateEnabled()) surfaceRotationToDeg(rotation).toFloat() else 0f
        val delta = normalizeAngleDelta(wanted - turnSpring.target)
        if (abs(delta) < 1f) return
        turnSpring.target += delta
        if (Motion.wanted) turnMotion.start() else { turnSpring.jump(turnSpring.target); applyTurn() }
    }

    private fun applyTurn() {
        val v = turnSpring.value
        val b = binding
        for (view in listOf(b.btnStylesToggle, b.btnCameraSettings, b.btnQuickShareToggle, b.btnSwitchCamera, b.btnOneHandZoom, b.btnZoomStabilization, b.quickVideoLockPill)) view.turn = v
        b.primaryModeSwitch.turn = v
        b.zoomBar.turn = v
        b.ivLastPhoto.rotation = v
        b.countView.turn = v
    }

    // ---- aggiornamento

    private val refreshRunnable = Runnable { refreshNow() }

    /** Riallinea la schermata allo stato dell'app. Si può chiamare quante volte si vuole: lavora una volta sola. */
    private fun refreshScreen() {
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.post(refreshRunnable)
    }

    private fun refreshNow() {
        if (isDestroyed) return
        viewfinderLog?.mode = (if (isVideoMode) currentVideoSubMode.label else currentPhotoMode.label) + if (isFrontCamera) " davanti" else ""
        appDiary?.state("scelte", choicesForDiary())
        if (screenLit && !isCapturing) dimScreen()
        if (!waitingForReveal && passage == null && pendingRebindRunnable == null) seenMode = modeKey(seenZoom())
        syncModes()
        syncZoomBar()
        syncHand()
        syncShutter()
        syncBadges()
        syncButtons()
        syncSlot()
        syncManual(animate = false)
        if (isSettingsPanelVisible) syncRows()
        if (isMorePageVisible) syncMorePage()
        mainHandler.removeCallbacks(prepareRows)
        mainHandler.postDelayed(prepareRows, 400L)
    }

    /** A pannello chiuso le righe si rifanno in un momento tranquillo: aprendolo sono già pronte. */
    private val prepareRows = Runnable { if (!isDestroyed && binding.settingsSheet.isAway) syncRows() }

    /** Anche la fusione degli scatti si prepara con calma: la prima foto al buio non deve aspettare i suoi programmi grafici. */
    private val warmFusion = Runnable { if (!isDestroyed && burstFusionEnabled) runPhotoJob { FusionGl.warm() } }

    /** Se l'ultima volta l'app è caduta unendo gli scatti con il processore grafico, questa installazione non ci riprova. */
    private fun guardFusion() {
        val install = try { packageManager.getPackageInfo(packageName, 0).lastUpdateTime } catch (_: Exception) { 0L }
        FusionGl.guard(filesDir, install) { CloseNotes.lastWasCrash(this) }
    }

    /** Poco dopo l'apertura i vetri si provano a vuoto, così il primo tocco non trova niente da preparare. */
    private val warmGlass = Runnable {
        if (isDestroyed || isRecordingNow || isSettingsPanelVisible || isStylesPanelVisible) return@Runnable
        syncMorePage()
        binding.settingsSheet.warmUp()
        styleGlass.warmUp(dens)
        // Anche i programmi grafici dei video: così il primo passaggio a Video non li aspetta
        if (cameraProvider != null && !simpleSession) videoGraphics().viewfinder.warmUp()
    }

    /**
     * Nell'ordine in cui si leggono, dietro e davanti (richiesta del 2/1/2027); strisciando sull'immagine si passa a quella accanto. Foto e
     * Notturna hanno gli stessi numeri sulla barra dello zoom: messe vicine, scorrendole la barra cambia una volta sola.
     */
    private val photoModes = listOf(PhotoMode.STANDARD, PhotoMode.NIGHT, PhotoMode.PORTRAIT)

    // ---- Macro: a ogni apertura dell'app riparte da Auto

    private enum class MacroChoice { OFF, AUTO, ON }
    private var macroChoice = MacroChoice.AUTO
    private val macroWatch = MacroWatch()
    /** Com'era l'ultima volta che si è avvisata la fotocamera. */
    private var macroShown = false

    private val videoModes = listOf(VideoSubMode.STANDARD, VideoSubMode.NIGHT)

    private fun syncModes() {
        val group = binding.modeGroup
        // Tra Foto e Video cambiano i nomi: ogni tasto diventa quello che prende il suo posto, e chi non serve più si ritira
        val turns = shownSlot == Slot.MODES && group.alpha > 0.5f
        if (isVideoMode) {
            group.setItems(videoModes.map { val t = if (it == VideoSubMode.NIGHT) "Notturno" else "Video"; ConnectedGroup.Item(t, "Modalità $t") }, videoModes.indexOf(currentVideoSubMode), turns)
        } else {
            group.setItems(photoModes.map { ConnectedGroup.Item(it.label, "Modalità ${it.label}") }, photoModes.indexOf(currentPhotoMode), turns)
        }
        binding.primaryModeSwitch.choose(if (isVideoMode) 1 else 0)
    }

    /** I numeri della barra per la modalità in uso, e lo zoom di adesso. */
    private fun syncZoomBar() {
        val most = getEffectiveMaxDisplayZoom()
        // Nei video l'ultimo numero è il 5, in Foto il 10: più in là si arriva trascinando o con due dita
        val last = if (isVideoMode) 5.35f else 10.05f
        val stops = getActiveZoomMilestones().filter { it <= last && it <= most + 0.05f }.ifEmpty { listOf(1f) }
        binding.zoomBar.scale = ZoomScale(stops.toFloatArray(), max(most, stops.last()))
        binding.zoomBar.hand = most >= HoldStill.FROM && handBelongs()
        placeZoomBar()
        showZoom()
    }

    /**
     * Lo zoom da scrivere. Dopo un tocco su un numero è quello che si vede nell'immagine: lei riparte dalla velocità che ha, e a
     * volte aspetta la fotocamera; i conti da soli la precederebbero (video del 1/1/2027: invertendo di colpo, un decimo di secondo).
     */
    private fun zoomToWrite(): Float {
        val model = zoomFollower?.model ?: return desiredZoomRatio
        if (isSmoothZoomLoopRunning || !model.isFed() || !(model.isRamping() || zoomAnimator?.isRunning == true)) return desiredZoomRatio
        val shown = displayZoomFor(model.shownZoom(lastViewfinderZoom)).coerceIn(getEffectiveMinDisplayZoom(), getEffectiveMaxDisplayZoom())
        return if (abs(ln(shown / desiredZoomRatio)) < 0.004f) desiredZoomRatio else shown
    }

    /** Dopo un tocco il numero segue l'immagine finché quella è arrivata, anche se i conti hanno già finito. */
    private var numberUntilMs = 0L
    private val numberMotion = Motion {
        val late = SystemClock.elapsedRealtime() > numberUntilMs
        val more = !late && (zoomAnimator?.isRunning == true || zoomFollower?.model?.isRamping() == true)
        if (late) binding.zoomBar.zoom = desiredZoomRatio else showZoom()
        more || (!late && binding.zoomBar.zoom != desiredZoomRatio)
    }

    /** L'unico posto che scrive lo zoom sullo schermo: lo stesso valore che muove l'immagine. */
    private fun showZoom() {
        binding.zoomBar.zoom = zoomToWrite()
        val full = highResNow()
        if (full != shownFull) {
            shownFull = full
            refreshScreen()
        }
        if (isOneHandZoomDragging && oneHandZoomMoved) binding.btnOneHandZoom.caption = ZoomScale.label(desiredZoomRatio)
    }

    private val isRecordingNow: Boolean get() = activeRecording != null || isDualStreamVideoRecording || isQuickVideoRecording

    private fun syncShutter() {
        val b = binding.btnShutter
        b.face = when {
            isQuickVideoRecording && !isQuickVideoLocked -> ShutterView.Face.HOLDING
            isRecordingNow -> ShutterView.Face.RECORDING
            isVideoMode -> ShutterView.Face.VIDEO
            else -> ShutterView.Face.PHOTO
        }
        b.working = !isVideoMode && !isQuickVideoRecording && (isCapturing || activeCountdown != null)
        b.contentDescription = when {
            isRecordingNow -> "Ferma il video"
            isVideoMode -> "Registra"
            activeCountdown != null -> "Annulla il timer"
            else -> "Scatta"
        }
        if (b.face != ShutterView.Face.HOLDING) b.slide = 0f
    }

    private var shownBadges = ""
    private var shownFull = false

    /** In alto solo ciò che è acceso; un tocco lo spegne. */
    private fun syncBadges() {
        val on = ArrayList<Badge>()
        if (isVideoMode) {
            if (flashMode == FlashMode.TORCH && !flashIsScreen()) on.add(Badge("Torcia") { setFlashModeSetting(FlashMode.OFF) })
            if (activeVideoHdr.isNotEmpty()) on.add(Badge(activeVideoHdr) { setHevcVideoEnabled(false) })
        } else {
            if (flashMode != FlashMode.OFF && (currentPhotoMode != PhotoMode.NIGHT || (flashIsScreen() && flashMode == FlashMode.ON)) &&
                !(flashMode == FlashMode.TORCH && flashIsScreen())
            ) {
                val what = if (flashIsScreen()) "Luce selfie" else "Flash"
                val name = when (flashMode) { FlashMode.AUTO -> "$what auto"; FlashMode.TORCH -> "Torcia"; else -> what }
                on.add(Badge(name) { setFlashModeSetting(FlashMode.OFF) })
            }
            if (timerSeconds > 0) on.add(Badge("Timer $timerSeconds s") { setTimerSetting(0) })
            if (highResNow()) on.add(Badge(highResLabel()) { setHighRes(false) })
            if (rawDngEnabled && currentSensorSupportsRaw && currentPhotoMode == PhotoMode.STANDARD) on.add(Badge("RAW") { setRawDngEnabled(false) })
        }
        if (hasAnyDockManualOverride() || styleShadowsOffset != 0) on.add(Badge("Manuale") { resetManualControls(); matchVideoPath() })
        // Toccandola si spegne: resta spenta finché il soggetto non si allontana. Compare da sola, quindi sta in fondo: le altre
        // targhette non si devono spostare sotto il dito
        if (macroOn) on.add(Badge(MACRO, Glyphs.flower) { macroChoice = MacroChoice.AUTO; macroWatch.dismiss(); syncMacro(); refreshScreen() })
        val key = on.joinToString("|") { it.name }
        if (key == shownBadges) return
        shownBadges = key
        binding.badges.show(on)
    }

    /** Mostra o nasconde con una dissolvenza breve, lunga [time] e che parte dopo [wait] millisecondi. Chiederlo di nuovo non la fa ripartire. */
    private fun fadeTo(view: View, shown: Boolean, animate: Boolean = true, wait: Long = 0L, time: Long = 140L) {
        val goal = if (shown) 1f else 0f
        if (view.getTag(R.id.rootLayout) == shown && (animate || view.alpha == goal)) return
        view.setTag(R.id.rootLayout, shown)
        view.animate().cancel()
        if (shown) view.visibility = View.VISIBLE
        if (!animate || !view.isLaidOut) {
            view.alpha = goal
            view.visibility = if (shown) View.VISIBLE else View.INVISIBLE
            return
        }
        view.animate().alpha(goal).setStartDelay(wait).setDuration(time).setInterpolator(iosInterpolator)
            .withEndAction { if (!shown) view.visibility = View.INVISIBLE }.start()
    }

    /** Quali tasti si vedono: registrando restano solo quelli che servono. */
    private fun syncButtons() {
        val b = binding
        val quiet = isRecordingNow
        val manual = isManualVisible
        for (view in listOf(b.btnGallery, b.btnSwitchCamera)) fadeTo(view, !quiet)
        fadeTo(b.btnQuickShareToggle, !quiet)
        // Nei video lo stesso tasto serve solo a chiudere i controlli manuali
        fadeTo(b.btnStylesToggle, !quiet && (stylesOffered() || manual))
        fadeTo(b.primaryModeSwitch, !quiet && !manual)
        fadeTo(b.btnCameraSettings, !quiet && !manual)
        fadeTo(b.manualTools, !quiet && manual)
        // Dove le targhette stanno sull'immagine, con gli stili aperti finirebbero a cavallo del vetro e addosso al nome dello stile
        val onGlass = isStylesPanelVisible && stage?.badgeOver(isWide16x9ViewfinderActive()) == true
        fadeTo(b.badges, !quiet && !isMorePageVisible && !onGlass)
        fadeTo(b.btnOneHandZoom, oneHandZoomEnabled && !(isQuickVideoRecording && !isQuickVideoLocked))
        b.btnQuickShareToggle.on = isShareDockVisible
        b.btnGallery.isEnabled = !quiet
        // Come la rotella: finché il vetro degli stili è aperto il tasto è una X, che dice che di lì si chiude
        b.btnStylesToggle.apply {
            val closes = manual || isStylesPanelVisible
            on = (isStylesPanelVisible || styleApplied) && !manual
            dot = styleApplied && !closes
            contentDescription = when {
                manual -> "Chiudi i controlli manuali"
                isStylesPanelVisible -> "Chiudi gli stili"
                styleApplied -> "Stili: ${currentLook.label}"
                else -> "Stili"
            }
            if (closes) morphTo(Glyphs.close, 24f) else morphTo(Glyphs.styles, 28f)
        }
        b.zoomBar.isEnabled = true
        // La stessa rotella apre e chiude: aperta diventa una X
        b.btnCameraSettings.apply {
            on = isSettingsPanelVisible
            contentDescription = if (isSettingsPanelVisible) "Chiudi le impostazioni" else "Impostazioni"
            if (isSettingsPanelVisible) morphTo(Glyphs.close, 24f) else morphTo(Glyphs.gear, 27f)
        }
        // Ciò che sta sotto il vetro non si legge e non si tocca. Le modalità ci stanno sotto solo quando sono sull'immagine
        fun cover(view: View, under: Boolean) {
            view.importantForAccessibility = if (under) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        cover(b.zoomBar, isSettingsPanelVisible)
        cover(b.btnZoomStabilization, isSettingsPanelVisible)
        for (row in listOf(b.modeGroup, b.appliedGroup)) cover(row, isSettingsPanelVisible && isWide16x9ViewfinderActive())
    }

    /** La riga che cambia: modalità, nomi degli stili, cursore manuale o social. Una cosa alla volta. */
    private fun syncSlot(animate: Boolean = true) {
        val b = binding
        val next = when {
            isRecordingNow -> if (isShareDockVisible) Slot.SOCIAL else Slot.NONE
            isShareDockVisible -> Slot.SOCIAL
            isManualVisible -> Slot.MANUAL
            isStylesPanelVisible -> Slot.STYLES
            styleApplied -> Slot.APPLIED
            else -> Slot.MODES
        }
        if (next == shownSlot) return
        shownSlot = next
        fun swap(view: View, slot: Slot) {
            val shown = next == slot
            if (shown && view.visibility != View.VISIBLE) view.alpha = 0f
            // Prima se ne va una riga, poi arriva l'altra: insieme, le scritte si leggerebbero una sopra l'altra
            fadeTo(view, shown, animate, wait = if (shown) 55L else 0L, time = if (shown) 130L else 70L)
        }
        swap(b.modeGroup, Slot.MODES)
        swap(b.styleScroll, Slot.STYLES)
        swap(b.appliedGroup, Slot.APPLIED)
        swap(b.manualSlider, Slot.MANUAL)
        swap(b.quickShareDock, Slot.SOCIAL)
        if (next == Slot.SOCIAL && animate && Motion.wanted) {
            b.quickShareDock.scaleX = 0.86f
            b.quickShareDock.scaleY = 0.86f
            b.quickShareDock.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(360L).setInterpolator(iosSpringTactile).start()
        } else {
            b.quickShareDock.scaleX = 1f
            b.quickShareDock.scaleY = 1f
        }
    }

    private fun setupUiListeners() {
        val b = binding
        b.btnGrantPermission.setOnClickListener { haptics.click(it); askCameraPermission() }
        b.zoomMinimapView.onToggleExpand = {
            haptics.click(b.zoomMinimapView)
            isZoomMinimapExpanded = !isZoomMinimapExpanded
            savePreferences()
            b.zoomMinimapView.isExpanded = isZoomMinimapExpanded
            applyZoomMinimapSize(animate = true)
        }
        b.zoomMinimapView.onRecenterTap = {
            haptics.confirm(b.zoomMinimapView)
            pulseTapAnimation(b.zoomMinimapView)
            recenterZoomMinimapAndLockFocus()
        }
        b.btnZoomStabilization.setOnClickListener { haptics.confirm(it); toggleHand() }
        b.btnStylesToggle.setOnClickListener {
            haptics.click(it)
            if (isManualVisible) setManualVisible(false) else setStylesPanelVisible(!isStylesPanelVisible)
        }
        b.btnCameraSettings.setOnClickListener { haptics.click(it); setSettingsPanelVisible(!isSettingsPanelVisible) }
        b.settingsSheet.askBar = { at ->
            b.zoomBar.sides(at)
            at[1] = b.zoomBar.translationY / dens + 12f
            at[3] = at[1] + (stage?.bar ?: 48f)
        }
        b.settingsSheet.onCover = { covers -> b.zoomBar.visibility = if (covers) View.INVISIBLE else View.VISIBLE }
        b.settingsSheet.onLeave = { haptics.tick(b.settingsSheet); setSettingsPanelVisible(false) }
        b.settingsSheet.onManual = { haptics.click(b.settingsSheet); setSettingsPanelVisible(false); setManualVisible(true) }
        b.settingsSheet.onMore = { haptics.click(b.settingsSheet); setMorePageVisible(true) }
        val morePage = b.settingsSheet.page
        morePage.onBack = { haptics.click(morePage); setMorePageVisible(false) }
        morePage.onVolume = {
            haptics.tick(morePage)
            volumeKeyAction = VolumeKeyAction.values()[it]
            savePreferences()
            syncMorePage()
        }
        morePage.reports = isTrial
        morePage.onReport = { haptics.confirm(morePage); afterUnlock { shareCameraDiagnostics() } }
        b.manualSlider.onSlide = {
            // Lo zero della luce si sente più degli altri
            if (manualTool == ManualTool.LIGHT && it == -evRange.lower) haptics.click(b.manualSlider) else haptics.grain(b.manualSlider)
            applyManualTool(it)
        }
        b.manualSlider.onDone = { matchVideoPath(); refreshScreen() }

        b.zoomBar.listener = object : ZoomBarView.Listener {
            override fun onFinger(down: Boolean) = fingerOnZoom(down)
            override fun onPress(zoom: Float) = anticipateLensTap(zoomOfStop(zoom))
            override fun onStop(zoom: Float) {
                haptics.tick(b.zoomBar)
                closeSocial()
                smoothAnimateZoomTo(zoomOfStop(zoom))
            }
            override fun onDragStart() = beginZoomDrag()
            override fun onDrag(zoom: Float) = dragZoomTo(zoom, b.zoomBar)
            override fun onDragEnd() = endZoomDrag()
            override fun onLetGo() = dropLensAnticipation()
        }
        setupOneHandZoomControl()
        setupShutterTouchControl()

        b.btnSwitchCamera.setOnClickListener { switchCamera(it) }
        b.btnGallery.setOnClickListener { haptics.click(it); afterUnlock { openGallery() } }
        b.btnQuickShareToggle.setOnClickListener {
            haptics.click(it)
            // Comparsi da soli proprio mentre li si chiedeva: il tocco li tiene aperti, non li chiude
            val justCame = isShareDockVisible && socialCameMs != 0L && SystemClock.elapsedRealtime() - socialCameMs < SOCIAL_SETTLES_MS
            if (lastSavedUri == null) notice("Scatta una foto o un video, poi condividilo da qui")
            else setQuickShareDockVisible(justCame || !isShareDockVisible)
        }
        val targets = listOf(
            b.btnShareWhatsapp to SocialTarget.WHATSAPP, b.btnShareInstagram to SocialTarget.INSTAGRAM,
            b.btnShareFacebook to SocialTarget.FACEBOOK, b.btnShareTiktok to SocialTarget.TIKTOK,
            b.btnShareTelegram to SocialTarget.TELEGRAM, b.btnShareMore to SocialTarget.ANY
        )
        for ((view, target) in targets) view.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            afterUnlock { shareLastMediaTo(target) }
        }
    }

    /** Il primo numero della barra è scritto tondo (0,5): la fotocamera può arrivare un filo più in là. */
    private fun zoomOfStop(stop: Float): Float =
        if (abs(stop - binding.zoomBar.scale.first) < 0.001f) getEffectiveMinDisplayZoom() else stop

    // ---- zoom col dito: la barra, Zoom+ e due dita fanno tutti la stessa cosa

    private fun beginZoomDrag() {
        closeSocial()
        fingerOnZoom(true)
        cancelActiveZoomTransition(resetPreviewScale = true)
        syncZoomBar()
        binding.zoomBar.dragging = true
    }

    private fun dragZoomTo(zoom: Float, view: View) {
        val before = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
        val next = zoom.coerceIn(getEffectiveMinDisplayZoom(), getEffectiveMaxDisplayZoom())
        setSmoothZoomTarget(next, isScrubbing = true)
        if (binding.zoomBar.scale.crosses(before, next)) haptics.notch(view)
    }

    private fun endZoomDrag() {
        fingerOnZoom(false)
        endLensAnticipation()
        finishSmoothZoomScrub()
        binding.zoomBar.dragging = false
        if (continuousAutoFocusEnabled && heldFocus == null && !isAfAeLocked) scheduleAutoRefocus(240L)
    }

    /**
     * Zoom+: un tocco va al numero dopo; premuto e trascinato fa lo zoom continuo e muove la stessa pillola. Solo in su e in
     * giù: di lato non succede niente, né lo zoom né il tocco.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupOneHandZoomControl() {
        val button = binding.btnOneHandZoom
        var startX = 0f
        var startY = 0f
        var lastX = 0f
        var lastY = 0f
        var lastTime = 0L
        var sideways = false
        // Quanto è andato di recente il dito per ogni verso: un tremolio di un punto non deve decidere niente
        var acrossFlow = 0f
        var alongFlow = 0f
        button.setOnClickListener {
            smoothAnimateZoomTo(zoomOfStop(binding.zoomBar.scale.after(zoomGoal())))
            if (!zoomPlusSlid && ++zoomPlusTaps <= 2) notice("Tieni premuto e scorri in su o in giù", 2400L)
        }
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    view.isPressed = true
                    button.on = true
                    isOneHandZoomDragging = true
                    oneHandZoomMoved = false
                    sideways = false
                    startX = event.rawX
                    startY = event.rawY
                    fingerOnZoom(true)
                    haptics.tick(view)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isOneHandZoomDragging) return@setOnTouchListener false
                    if (!oneHandZoomMoved) {
                        val across = abs(event.rawX - startX) / dens
                        val along = abs(event.rawY - startY) / dens
                        if (hypot(across, along) < 7f) return@setOnTouchListener true
                        if (along < across * 1.3f) {
                            // Di lato: si ricomincia a guardare da qui, se poi il dito sale o scende lo zoom parte
                            sideways = true
                            if (across > 14f) { startX = event.rawX; startY = event.rawY }
                            return@setOnTouchListener true
                        }
                        oneHandZoomMoved = true
                        lastX = event.rawX
                        lastY = event.rawY
                        lastTime = event.eventTime
                        acrossFlow = 0f
                        alongFlow = 0f
                        if (!zoomPlusSlid) { zoomPlusSlid = true; savePreferences() }
                        beginZoomDrag()
                        return@setOnTouchListener true
                    }
                    val dx = (event.rawX - lastX) / dens
                    val dy = (event.rawY - lastY) / dens
                    val time = max(4L, event.eventTime - lastTime)
                    lastX = event.rawX
                    lastY = event.rawY
                    lastTime = event.eventTime
                    acrossFlow = acrossFlow * 0.7f + abs(dx)
                    alongFlow = alongFlow * 0.7f + abs(dy)
                    if (alongFlow < acrossFlow || dy == 0f) return@setOnTouchListener true
                    if (abs(dy) > 0.25f) button.heading = if (dy < 0f) 1 else -1
                    // Dito lento, zoom fine; dito veloce, zoom svelto
                    val gain = min(1.7f, 0.8f + abs(dy) / time * 0.9f)
                    val scale = binding.zoomBar.scale
                    val from = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
                    dragZoomTo(scale.zoomAt(scale.positionOf(from) - dy / 56f * gain), view)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    view.isPressed = false
                    isOneHandZoomDragging = false
                    button.on = false
                    button.heading = 0
                    button.caption = "Zoom+"
                    fingerOnZoom(false)
                    if (oneHandZoomMoved) endZoomDrag()
                    else if (event.actionMasked == MotionEvent.ACTION_UP && !sideways) { closeSocial(); view.performClick() }
                    else dropLensAnticipation()
                    oneHandZoomMoved = false
                    true
                }
                else -> false
            }
        }
    }

    // ---- modalità

    private fun closePanels() {
        setQuickShareDockVisible(false)
        setSettingsPanelVisible(false)
        setStylesPanelVisible(false, sameSession = false)
        setManualVisible(false)
        hideFocus()
    }

    private fun goToPhoto() {
        if (!isVideoMode || activeRecording != null) return
        haptics.click(binding.primaryModeSwitch)
        dropHand()
        dropStyle(sameSession = false)
        closePanels()
        isVideoMode = false
        step("foto")
        syncNightQuickMode()
        startCameraTransition()
        enterSection()
        // Davanti Foto e Video hanno numeri diversi: si riparte da 1x, come aprendo la frontale
        desiredZoomRatio = if (isFrontCamera) FrontZoom.START else openingZoom(currentPhotoMode, desiredZoomRatio)
        syncStage()
        refreshNow()
        scheduleCameraRebind()
    }

    private fun goToVideo() {
        if (isVideoMode || activeRecording != null) return
        if (isCapturing) {
            binding.primaryModeSwitch.choose(0)
            notice("Un attimo, finisco lo scatto", 1200L)
            return
        }
        haptics.click(binding.primaryModeSwitch)
        dropHand()
        dropStyle(sameSession = false)
        closePanels()
        isVideoMode = true
        step("video")
        syncNightQuickMode()
        startCameraTransition()
        enterSection()
        if (isFrontCamera) desiredZoomRatio = FrontZoom.START
        else desiredZoomRatio = min(20f, chosenZoom())
        zoomOfMode = 0f
        syncStage()
        refreshNow()
        scheduleCameraRebind()
    }

    /** Dito strisciato sull'immagine: la modalità accanto. */
    private fun stepMode(delta: Int) {
        if (isRecordingNow || isCapturing) return
        if (isVideoMode) videoModes.getOrNull(videoModes.indexOf(currentVideoSubMode) + delta)?.let { selectVideoSubMode(it, binding.modeGroup) }
        else photoModes.getOrNull(photoModes.indexOf(currentPhotoMode) + delta)?.let { selectPhotoMode(it, binding.modeGroup) }
    }

    private fun switchCamera(view: View) {
        if (activeRecording != null) return
        if (isCapturing || activeRecording != null || isClosingVideo) {
            notice(if (isCapturing) "Un attimo, finisco lo scatto" else "Un attimo, salvo il video", 1200L)
            return
        }
        haptics.click(view)
        closePanels()
        clearZoomMapReference()
        clearZoomSeamOverlayImmediate()
        lastConfirmedPhysicalId = null
        lastConfirmedHwZoom = 1.0f
        lensColorHarmonizer.reset()
        lowLightFluidityEngine.reset()
        lastAppliedColorSlot = null
        isTransientAwbLockActive = false
        mainHandler.removeCallbacks(releaseTransientAwbLockRunnable)
        isZoomStabilizationActive = false
        val goingToFront = !isFrontCamera
        binding.btnSwitchCamera.spinBy(if (goingToFront) 180f else -180f)
        startCameraTransition()
        cancelActiveZoomTransition(resetPreviewScale = false)
        currentFrontHwZoom = -1f
        lastSentRearHwZoom = -1f
        isFrontCamera = goingToFront
        flipped = true
        zoomLimits[goingToFront]?.let { (least, most) -> minZoomRatio = least; maxHardwareZoomRatio = most }
        step(if (goingToFront) "fotocamera davanti" else "fotocamera dietro")
        syncNightQuickMode()
        if (enterSection()) syncStage()
        if (isFrontCamera) {
            desiredZoomRatio = FrontZoom.START
            zoomOfMode = 0f
        } else {
            desiredZoomRatio = if (isVideoMode) 1.0f else openingZoom(currentPhotoMode, 1.0f)
        }
        currentDigitalExtraScale = 1.0f
        resetManualControls(applyNow = false)
        updateZoomMinimapUi(desiredZoomRatio)
        syncHand()
        refreshNow()
        scheduleCameraRebind()
    }

    /** All'apertura il tondo mostra già l'ultima foto fatta con l'app, pronta da guardare o da condividere. */
    private fun findLastPhoto() {
        if (onLockScreen || externalCaptureAction != null || lastSavedUri != null) return
        runGalleryJob {
            val (uri, mime) = queryLatestValidAppMedia() ?: return@runGalleryJob
            runOnUiThread {
                if (isDestroyed || lastSavedUri != null) return@runOnUiThread
                lastSavedUri = uri
                freshPhoto = null
                lastSavedMimeType = mime
                // Non è una foto nuova: niente rimbalzo
                shownInGallery = uri
                if (mime.startsWith("video/")) loadVideoThumbnail(uri) else loadPhotoThumbnail(uri)
                refreshScreen()
            }
        }
    }

    // ---- aperta dalla schermata di blocco: si scatta subito, ma per guardare o condividere si deve prima sbloccare

    private var openedOnLock = false
    /** Lo scatto è partito e la foto non è ancora al sicuro nel telefono. */
    protected val isShooting: Boolean get() = isCapturing
    private val onLockScreen: Boolean
        get() = openedOnLock && (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true

    private fun afterUnlock(action: () -> Unit) {
        val guard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (!onLockScreen || guard == null) {
            action()
            return
        }
        guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = action()
        })
    }

    private fun openGallery() {
        val fresh = freshPhoto
        val uri = fresh ?: lastSavedUri
        val valid = uri != null && isMediaUriValidAndNotTrashed(uri)
        if (uri != null && !valid) verifyOrRefreshLastSavedMedia()
        val intent = if (valid) Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, if (fresh != null) "image/jpeg" else lastSavedMimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        try {
            startActivity(intent)
        } catch (_: Exception) {
            notice(if (valid) "Apri Google Foto per vedere i file" else "Scatta prima una foto o un video")
        }
    }

    /** Una foto è finita: se nessun'altra l'ha superata, da adesso la si può anche condividere. */
    private fun finishedPhoto(uri: Uri?) {
        if (uri == null || freshPhoto != uri) return
        freshPhoto = null
        runOnUiThread {
            val target = shareWhenReady ?: return@runOnUiThread
            shareWhenReady = null
            if (!isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) shareLastMediaTo(target)
        }
    }

    // ---- stili

    /**
     * Apre il carosello degli stili o lo chiude. Uno stile resta solo se lo si applica toccandolo: chiudendo senza toccare si torna ai
     * colori veri, e riaprendo il carosello quello applicato torna una scelta tra le altre (voluto da Nico, 1/1/2027).
     */
    /** Gli stili sono delle foto: Foto, Ritratto e Notturna, dietro e davanti. I video tengono i loro colori (richiesta del 2/1/2027). */
    private fun stylesOffered(): Boolean = !isVideoMode

    private fun setStylesPanelVisible(visible: Boolean, sameSession: Boolean = true) {
        if (isStylesPanelVisible == visible || (visible && !stylesOffered())) return
        isStylesPanelVisible = visible
        glassHeld = false
        if (visible) {
            styleApplied = false
            setQuickShareDockVisible(false)
            setSettingsPanelVisible(false)
            hideFocus()
            styleGlass.enter(currentLook)
            binding.styleGroup.choose(currentLook.ordinal)
            fitNames()
            binding.styleScroll.post { centreStyle(animate = false) }
            if (styleGlass.full) styleGlass.gather(Motion.wanted)
            styleGlass.open.target = 1f
            if (!Motion.wanted) styleGlass.open.jump(1f)
        } else {
            styleGlass.leave(Motion.wanted)
            takeLook(Look.ORIGINAL, sameSession)
        }
        showStyle()
    }

    /** Dopo ogni cambio degli stili: il vetro si muove, i tasti e la riga dicono che cosa c'è, e riparte l'attesa. */
    private fun showStyle() {
        if (Motion.wanted) glassMotion.start() else drawGlass()
        syncBackGesture()
        syncButtons()
        syncSlot()
        keepStyle()
    }

    /** I colori delle foto e dei video da adesso in poi. [sameSession]: la fotocamera non sta già per essere riaperta. */
    private fun takeLook(next: Look, sameSession: Boolean = true) {
        if (next == currentLook) return
        currentLook = next
        binding.styleGroup.choose(next.ordinal)
        applyVideoLook()
        applyLiveStylePreview()
        if (sameSession) matchVideoPath()
    }

    /** Via lo stile, applicato o solo davanti nel carosello: si torna ai colori veri. */
    private fun dropStyle(sameSession: Boolean = true) {
        if (isStylesPanelVisible) { setStylesPanelVisible(false, sameSession); return }
        if (!styleApplied) return
        styleApplied = false
        step("stile tolto")
        styleGlass.leave(Motion.wanted)
        takeLook(Look.ORIGINAL, sameSession)
        showStyle()
    }

    // Uno stile dimenticato acceso rovina le foto di dopo: senza toccare niente per mezzo minuto si torna ai colori veri

    private var styleUsedMs = 0L
    private var styleRestMs = STYLE_REST_MS
    private var fingerDown = false
    private val restStyle = Runnable {
        if (!isStylesPanelVisible && !styleApplied) return@Runnable
        // Mentre si registra, si scatta o si conta alla rovescia lo stile serve ancora
        if (fingerDown || isRecordingNow || isCapturing || activeCountdown != null) { keepStyle(); return@Runnable }
        dropStyle()
        notice("Colori originali", 1600L)
    }

    /** Chi fotografa sta facendo qualcosa: l'attesa ricomincia. */
    private fun keepStyle() {
        mainHandler.removeCallbacks(restStyle)
        styleUsedMs = SystemClock.elapsedRealtime()
        if (isStylesPanelVisible || styleApplied) mainHandler.postDelayed(restStyle, styleRestMs)
    }

    /** Di ritorno nell'app: il tempo passato fuori conta come attesa. */
    private fun restStyleAfterReturn() {
        if (!isStylesPanelVisible && !styleApplied) return
        val left = styleRestMs - (SystemClock.elapsedRealtime() - styleUsedMs)
        mainHandler.removeCallbacks(restStyle)
        if (left <= 0L) dropStyle() else mainHandler.postDelayed(restStyle, left)
    }

    private fun drawGlass() {
        val glass = styleGlass
        glass.apply(dens)
        val b = binding
        val last = Look.entries.lastIndex
        val at = glass.place.value.roundToInt().coerceIn(0, last)
        // Le freccette ci sono solo a vetro fermo: né mentre si scorre, né quando lo stile ha preso tutta l'immagine
        val calm = (glass.carousel * 1.8f - 0.8f).coerceIn(0f, 1f) * max(0f, 1f - abs(glass.place.value - at) * 6f)
        b.styleArrows.show(calm, b.viewfinderContent.width / dens * STYLE_PANE - 22f, left = at > 0, right = at < last)
        b.styleTitles.askText = if (at == 0) "Scorri per scegliere" else "Tocca per applicare"
        b.styleTitles.ask = calm
        b.styleTitles.show(if (glass.slides) glass.open.value else 0f, glass.place.value, glass.pitch, glass.wide.value)
        placeZoomBar()
        b.zoomBar.invalidate()
        if (isSettingsPanelVisible) b.settingsSheet.invalidate()
    }

    /**
     * Applica lo stile che si ha davanti: prende tutta l'immagine, con un'onda che parte dal punto [x], [y] (dp nel mirino), e al posto
     * dei nomi arriva la riga per cambiarlo o toglierlo. "Originale" non c'è niente da applicare: il carosello si chiude.
     */
    private fun applyStyle(x: Float, y: Float) {
        if (!isStylesPanelVisible || styleGlass.full) return
        haptics.click(binding.previewView)
        if (currentLook == Look.ORIGINAL) { setStylesPanelVisible(false); return }
        step("stile ${currentLook.label}")
        isStylesPanelVisible = false
        styleApplied = true
        glassHeld = false
        binding.appliedGroup.setItems(
            listOf(
                ConnectedGroup.Item("Cambia", "Cambia lo stile", Glyphs.back),
                ConnectedGroup.Item(currentLook.label, "${currentLook.label}, stile applicato"),
                ConnectedGroup.Item("Togli", "Togli lo stile", Glyphs.close)
            ), 1
        )
        styleGlass.spread(x, y, Motion.wanted)
        showStyle()
        binding.appliedGroup.nudge()
    }

    /** Si riprende a scorrere: torna il carosello. */
    private fun gatherStyles() {
        if (!styleGlass.full) return
        styleGlass.gather(Motion.wanted)
        if (Motion.wanted) glassMotion.start() else drawGlass()
    }

    /** Un tocco sul nome: un altro stile ci scorre; quello che si ha già davanti si applica, da sotto il nome. */
    private fun tapStyle(look: Look) {
        if (look != currentLook) { chooseLook(look); return }
        val scroll = binding.styleScroll
        val x = (scroll.paddingLeft + binding.styleGroup.centreOf(look.ordinal) - scroll.scrollX) / dens - stageNow[0]
        val y = min(stageNow[3], stage?.namesY(stageLow.value) ?: stageNow[3]) - stageNow[1]
        applyStyle(x.coerceIn(30f, max(30f, binding.viewfinderContent.width / dens - 30f)), y)
    }

    /** Lo stile accanto a quello in uso toccando in [x], [y] (pixel sull'immagine): un bordo, o la sua freccetta. Null in mezzo. */
    private fun styleBeside(x: Float, y: Float): Look? {
        val view = binding.previewView
        val edge = (if (abs(y - view.height / 2f) < 46f * dens) 66f else 26f) * dens
        val step = if (x < edge) -1 else if (x > view.width - edge) 1 else return null
        return Look.entries.getOrNull(currentLook.ordinal + step)
    }

    /** Quanto è larga la riga dei nomi: tutto lo schermo in 4:3; in 16:9 e nei video sta dentro il vetro, e non ne copre i bordi. */
    private fun fitNames() {
        val scroll = binding.styleScroll
        val frame = stage?.wide ?: return
        val inside = ((frame[2] - frame[0]) * STYLE_PANE - 8f) * dens
        val side = if (isWide16x9ViewfinderActive() && styleGlass.slides) max(0, (scroll.width / 2f - inside).roundToInt()) else 0
        if (scroll.paddingLeft != side) scroll.setPadding(side, 0, side, 0)
        binding.styleGroup.centreEnds(scroll.width - 2f * side)
    }

    /** Lo stile scelto sta sempre in mezzo alla riga, come il suo vetro: anche il primo e l'ultimo. */
    private fun centreStyle(animate: Boolean) {
        val scroll = binding.styleScroll
        val x = (binding.styleGroup.centreOf(currentLook.ordinal) - (scroll.width - scroll.paddingLeft - scroll.paddingRight) / 2f).roundToInt()
        if (animate) scroll.smoothScrollTo(x, 0) else scroll.scrollTo(x, 0)
    }

    private fun chooseLook(next: Look) {
        if (next == currentLook) return
        haptics.notch(binding.styleGroup)
        gatherStyles()
        styleGlass.choose(next, animate = Motion.wanted)
        takeLook(next)
        centreStyle(animate = true)
        showStyle()
    }

    /** Vero se il filmato ha colori scelti da chi riprende: li mette il nostro programma grafico, che a 10 bit non lavora. */
    private fun paintsVideo(): Boolean = currentLook != Look.ORIGINAL || styleShadowsOffset != 0

    /** Combinazioni di fotocamera, HDR e qualità che il telefono ha già rifiutato: riprovarle rallenterebbe e basta. */
    private val refusedHdr = HashSet<String>()
    private var hdrRefused = false

    /** Con l'HDR acceso, scegliere uno stile porta il video a quello normale; toglierlo lo riporta in HDR. */
    private fun matchVideoPath() {
        if (!isVideoMode || !hevcVideoEnabled || !supportsHevc10Bit || activeRecording != null || isClosingVideo) return
        if (paintsVideo() == activeVideoHdr.isEmpty() || (hdrRefused && !paintsVideo())) return
        if (paintsVideo()) notice("Con uno stile il video è senza HDR")
        startCameraTransition()
        scheduleCameraRebind(delayMs = 450L)
    }

    /** Lo stile dentro il filmato: nel mirino ci pensa già il vetro, dove il telefono lo permette. */
    private fun applyVideoLook() {
        activeVideoGlProcessor?.setLook(currentLook)
    }

    // ---- controlli manuali

    /** Dove stanno il cursore e gli attrezzi manuali quando sono fermi. */
    private fun manualPlaces(): List<Pair<View, Float>> {
        val g = stage ?: return emptyList()
        return listOf(binding.manualTools to (g.lowTop + 2f) * dens, binding.manualSlider to g.slotY * dens - dp(48) / 2f)
    }

    private fun setManualVisible(visible: Boolean) {
        if (isManualVisible == visible) return
        isManualVisible = visible
        syncBackGesture()
        if (visible) {
            setStylesPanelVisible(false)
            setQuickShareDockVisible(false)
            hideFocus()
        }
        syncManual(animate = false)
        syncButtons()
        syncSlot()
        if (visible && Motion.wanted) {
            for ((v, rest) in manualPlaces()) {
                v.translationY = rest + dp(26)
                v.animate().translationY(rest).alpha(1f).setDuration(320L).setInterpolator(iosSpringTactile).start()
            }
        }
    }

    private fun toolChanged(tool: ManualTool): Boolean = when (tool) {
        ManualTool.LIGHT -> evCompensation != 0
        ManualTool.SHADOWS -> styleShadowsOffset != 0
        ManualTool.WHITE -> wbModeIndex != 0
        ManualTool.FOCUS -> manualFocusDist != null
        ManualTool.TIME -> manualShutterNs != null
        ManualTool.ISO -> manualIso != null
    }

    private fun syncManual(animate: Boolean) {
        if (!isManualVisible) return
        ManualTool.entries.forEachIndexed { i, tool ->
            val (button, name) = toolButtons[i]
            button.on = tool == manualTool
            button.dot = toolChanged(tool) && tool != manualTool
            name.setTextColor(if (tool == manualTool || toolChanged(tool)) colors.text else colors.faint)
        }
        val s = binding.manualSlider
        s.glyph = manualTool.glyph
        val (steps, at, text) = when (manualTool) {
            ManualTool.LIGHT -> {
                val span = (evRange.upper - evRange.lower).coerceAtLeast(1)
                Triple(span, (evCompensation - evRange.lower).coerceIn(0, span), if (evCompensation == 0) "Auto" else String.format(Locale.ITALY, "%+.1f EV", evCompensation * evStep))
            }
            ManualTool.SHADOWS -> Triple(20, (styleShadowsOffset + 50) / 5, if (styleShadowsOffset == 0) "Auto" else String.format(Locale.ITALY, "%+d", styleShadowsOffset))
            ManualTool.WHITE -> Triple(wbModes.lastIndex, wbModeIndex, wbModes[wbModeIndex].first)
            ManualTool.FOCUS -> {
                val dist = manualFocusDist
                Triple(100, if (dist == null || minFocusDistance <= 0f) 0 else 1 + ((dist / minFocusDistance).coerceIn(0f, 1f) * 99f).roundToInt(), focusLabel(dist))
            }
            ManualTool.TIME -> {
                val valid = getValidShutterValues()
                val ns = manualShutterNs
                Triple(valid.size.coerceAtLeast(1), if (ns == null) 0 else (valid.indices.minByOrNull { abs(valid[it] - ns) } ?: -1) + 1, if (manualExposureMissing()) "Solo automatico" else ns?.let { formatShutter(it) } ?: "Auto")
            }
            ManualTool.ISO -> {
                val iso = manualIso
                val norm = if (iso == null) 0f else ((iso - isoRange.lower).toFloat() / (isoRange.upper - isoRange.lower).coerceAtLeast(1)).coerceIn(0f, 1f)
                Triple(100, if (iso == null) 0 else 1 + (sqrt(norm) * 99f).roundToInt(), if (manualExposureMissing()) "Solo automatico" else iso?.let { "ISO $it" } ?: "Auto")
            }
        }
        s.label = text
        s.isEnabled = when (manualTool) {
            ManualTool.TIME, ManualTool.ISO -> !manualExposureMissing()
            ManualTool.FOCUS -> minFocusDistance > 0f
            else -> true
        }
        s.show(steps, at, animate)
    }

    private fun focusLabel(diopters: Float?): String = when {
        minFocusDistance <= 0f -> "Fuoco fisso"
        diopters == null -> "Auto"
        diopters <= 0.05f -> "Infinito"
        diopters < 1f -> String.format(Locale.ITALY, "%.1f m", 1f / diopters)
        else -> "${(100f / diopters).roundToInt()} cm"
    }

    private fun applyManualTool(progress: Int) {
        when (manualTool) {
            ManualTool.LIGHT -> {
                evCompensation = (evRange.lower + progress).coerceIn(evRange.lower, evRange.upper)
            }
            ManualTool.SHADOWS -> { styleShadowsOffset = (progress * 5 - 50).coerceIn(-50, 50); applyLiveStylePreview() }
            ManualTool.WHITE -> wbModeIndex = progress.coerceIn(0, wbModes.lastIndex)
            ManualTool.FOCUS -> manualFocusDist = if (progress == 0 || minFocusDistance <= 0f) null else (progress - 1) / 99f * minFocusDistance
            ManualTool.TIME -> {
                val valid = getValidShutterValues()
                manualShutterNs = if (progress == 0 || valid.isEmpty() || manualExposureMissing()) null else valid[(progress - 1).coerceIn(0, valid.lastIndex)]
            }
            ManualTool.ISO -> manualIso = if (progress == 0 || manualExposureMissing()) null else {
                val ratio = (progress - 1) / 99f
                val raw = isoRange.lower + ((isoRange.upper - isoRange.lower) * ratio * ratio).roundToInt()
                ((raw + 25) / 50 * 50).coerceIn(isoRange.lower, isoRange.upper)
            }
        }
        if (manualTool != ManualTool.SHADOWS) applyCamera2ProControls()
        syncManual(animate = true)
    }

    // ---- impostazioni: solo quelle che servono nella modalità in uso

    private fun setSettingsPanelVisible(visible: Boolean) {
        if (isSettingsPanelVisible == visible) return
        isSettingsPanelVisible = visible
        isMorePageVisible = false
        syncBackGesture()
        val sheet = binding.settingsSheet
        if (visible) {
            setQuickShareDockVisible(false)
            setStylesPanelVisible(false)
            setManualVisible(false)
            hideFocus()
            // Le voci dei video servono solo nei video. In Foto le si leggeva lo stesso, qui: aprendo il pannello appena partita l'app si
            // aspettava il telefono, e l'animazione cominciava con uno scatto
            if (isVideoMode) activeFacts?.readVideo()
            syncRows()
            sheet.openUp(Motion.wanted)
        } else {
            sheet.close(Motion.wanted)
        }
        syncButtons()
        refreshScreen()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isTrial) seeTouch(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { fingerDown = false; keepStyle() }
            MotionEvent.ACTION_DOWN -> {
                fingerDown = true
                keepStyle()
                fun on(view: View) = ev.x >= view.x && ev.x <= view.x + view.width && ev.y >= view.y && ev.y <= view.y + view.height
                // La riga è cambiata da sola mentre il dito scendeva: voleva una modalità, non aprire un social
                if (isShareDockVisible && SystemClock.elapsedRealtime() - socialCameMs < SOCIAL_SETTLES_MS && on(binding.quickShareDock)) {
                    setQuickShareDockVisible(false)
                    binding.quickShareDock.visibility = View.INVISIBLE
                }
                // Toccando qualunque altra cosa le impostazioni si tolgono, e il tocco fa quello che deve fare
                if (isSettingsPanelVisible) {
                    val b = binding
                    if (!on(b.btnCameraSettings) && !b.settingsSheet.holds(ev.x, ev.y)) setSettingsPanelVisible(false)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun setMorePageVisible(visible: Boolean) {
        if (isMorePageVisible == visible || !isSettingsPanelVisible) return
        isMorePageVisible = visible
        if (visible) syncMorePage() else syncRows()
        binding.settingsSheet.stretch(visible, Motion.wanted)
        syncButtons()
    }

    /** Foto alla massima misura del sensore: dietro 50 MP, davanti tutto quello che il telefono concede. */
    private fun highResWanted(): Boolean = shouldUseHighResPhotoCapture()

    /** Vero se la prossima foto sarà davvero a quella misura: in Foto, e dove la lente inquadra da sé. A 2x o 10x no. */
    private fun highResNow(): Boolean = !isVideoMode && currentPhotoMode == PhotoMode.STANDARD && highResWanted() &&
        (isFrontCamera || isAtNativeOpticalHighResZoom())

    private fun highResLabel(): String = if (isFrontCamera) "${frontFullMp()} MP" else activePixelLensProfile.rearHighResLabel

    private fun setHighRes(on: Boolean) {
        if (isFrontCamera) {
            if (frontHighRes == on || activeRecording != null) return
            frontHighRes = on
            savePreferences()
            refreshScreen()
        } else {
            setRearHighRes50Mp(on)
        }
    }

    private fun syncRows() {
        val rows = ArrayList<SettingRow>()
        val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        fun flash() {
            val lamp = hasFlash && !flashIsScreen()
            if (!lamp && !flashIsScreen()) return
            // Di notte, davanti, "Auto" vorrebbe dire sempre
            val all = listOf(FlashMode.OFF, FlashMode.AUTO, FlashMode.ON, FlashMode.TORCH)
                .filter { (lamp || it != FlashMode.TORCH) && (currentPhotoMode != PhotoMode.NIGHT || it == FlashMode.OFF || it == FlashMode.ON) }
            val names = all.map { mapOf(FlashMode.OFF to "Off", FlashMode.AUTO to "Auto", FlashMode.ON to "On", FlashMode.TORCH to "Torcia").getValue(it) }
            rows.add(SettingRow(if (lamp) "Flash" else "Luce selfie", names, max(0, all.indexOf(flashMode))) { tapped(); setFlashModeSetting(all[it]) })
        }
        fun timer() = rows.add(SettingRow("Timer", listOf("Off", "3", "5", "10"), TIMERS.indexOf(timerSeconds)) { tapped(); setTimerSetting(TIMERS[it]) })
        fun macro() {
            if (!macroOffered()) return
            rows.add(SettingRow("Macro", listOf("Off", "Auto", "On"), macroChoice.ordinal) { tapped(); setMacroChoice(MacroChoice.entries[it]) })
        }
        fun ratio() = rows.add(SettingRow("Proporzioni", listOf("4:3", "16:9"), if (photoAspectRatio == PhotoAspectRatio.RATIO_16_9) 1 else 0) {
            tapped(); setPhotoAspectRatio(if (it == 1) PhotoAspectRatio.RATIO_16_9 else PhotoAspectRatio.RATIO_4_3)
        })
        if (isVideoMode) {
            if (hasFlash) rows.add(SettingRow("Flash", listOf("Off", "On"), if (flashMode == FlashMode.TORCH) 1 else 0) { tapped(); setFlashModeSetting(if (it == 1) FlashMode.TORCH else FlashMode.OFF) })
            val sizes = if (activeCameraRecords4k()) listOf("FHD", "4K") else listOf("FHD")
            if (sizes.size > 1) rows.add(SettingRow("Risoluzione", sizes, if (videoResolution == VideoResolution.UHD_4K && sizes.size > 1) 1 else 0) {
                tapped(); setVideoResolution(if (it == 1) VideoResolution.UHD_4K else VideoResolution.FHD_1080P)
            })
            val rates = getEffectiveSupportedFpsForCurrentCamera()
            if (rates.size > 1) rows.add(SettingRow("f/s", rates.map { it.toString() }, max(0, rates.indexOfLast { it <= wantedVideoFps })) { tapped(); setVideoFps(rates[it]) })
            if (!isFrontCamera && currentVideoSubMode == VideoSubMode.STANDARD && steadyOffered()) {
                rows.add(SettingRow("Stabilizzazione", listOf("Off", "On"), if (videoSteady) 1 else 0) { tapped(); setVideoSteady(it == 1) })
            }
            macro()
            if (supportsHevc10Bit) rows.add(SettingRow("HDR", listOf("Off", "On"), if (hevcVideoEnabled) 1 else 0) { tapped(); setHevcVideoEnabled(it == 1) })
            if (currentVideoSubMode == VideoSubMode.NIGHT) {
                val steps = listOf(0, 3, 6)
                rows.add(SettingRow("Luce", listOf("Auto", "+1", "+2"), steps.indexOf(nightVideoEvBoostSteps)) { tapped(); setNightVideoEvBoost(steps[it]) })
            }
        } else when (currentPhotoMode) {
            PhotoMode.PORTRAIT -> {
                val levels = listOf(PortraitBokehEngine.BlurLevel.AUTO, PortraitBokehEngine.BlurLevel.LIGHT, PortraitBokehEngine.BlurLevel.MEDIUM, PortraitBokehEngine.BlurLevel.STRONG)
                rows.add(SettingRow("Sfocato", listOf("Auto", "Poco", "Medio", "Molto"), levels.indexOf(portraitBlurLevel)) { tapped(); setPortraitBlurLevel(levels[it]) })
                flash(); timer(); ratio()
            }
            PhotoMode.NIGHT -> {
                if (flashIsScreen()) flash()
                timer(); macro(); ratio()
                if (nightFocusOffered()) rows.add(SettingRow("Messa a fuoco", listOf("Auto", "Paesaggio"), if (nightFar) 1 else 0) { tapped(); setNightFar(it == 1) })
            }
            else -> {
                flash(); timer(); macro(); ratio()
                if (highResAvailable()) {
                    val low = if (isFrontCamera) frontUsualLabel() else activePixelLensProfile.rearStandardLabel
                    rows.add(SettingRow("Dettaglio", listOf(low, highResLabel()), if (highResWanted()) 1 else 0) { tapped(); setHighRes(it == 1) })
                }
                if (currentSensorSupportsRaw) rows.add(SettingRow("RAW", listOf("Off", "On"), if (rawDngEnabled) 1 else 0) { tapped(); setRawDngEnabled(it == 1) })
            }
        }
        binding.settingsSheet.show(rows)
    }

    private fun tapped() = haptics.tick(binding.settingsSheet)

    private fun syncMorePage() {
        val page = binding.settingsSheet.page
        fun flip(on: Boolean, action: () -> Unit) { haptics.flip(page, on); action(); savePreferences(); syncMorePage(); refreshScreen() }
        val switches = listOf(
            SettingSwitch("Griglia", "Linee per inquadrare dritto", Glyphs.grid, gridMode.showGrid) { flip(it) { setGridModeSetting(GridMode.of(it, gridMode.showLevel)) } },
            SettingSwitch("Livella", "Compare quando sei quasi dritto", Glyphs.level, gridMode.showLevel) { flip(it) { setGridModeSetting(GridMode.of(gridMode.showGrid, it)) } },
            SettingSwitch("Tasto Zoom+", "Lo zoom con un dito solo", Glyphs.plus, oneHandZoomEnabled) { flip(it) { oneHandZoomEnabled = it } },
            SettingSwitch("Ultra HDR", "Luci più vive sugli schermi HDR", Glyphs.hdr, ultraHdrEnabled) { on ->
                flip(on) { ultraHdrEnabled = on; if (!isVideoMode) bindCameraUseCases(animateTransition = true) }
            },
            SettingSwitch("Ombre aperte", "Schiarisce le zone scure della foto", Glyphs.shadows, pixelShadowBoostEnabled) { flip(it) { pixelShadowBoostEnabled = it } },
            SettingSwitch("Selfie come li vedi", "Foto e video salvati a specchio", Glyphs.mirror, mirrorSelfies) { on ->
                flip(on) { mirrorSelfies = on; if (isVideoMode && isFrontCamera && activeRecording == null) bindCameraUseCases(animateTransition = true) }
            },
            SettingSwitch("Suono dello scatto", "Un clic a ogni foto", Glyphs.sound, shutterSound) { flip(it) { shutterSound = it } },
            SettingSwitch("Vibrazione", "Leggera, su zoom e scatto", Glyphs.buzz, haptics.enabled) { on ->
                // Accendendola si sente subito com'è
                flip(on) { haptics.enabled = on; if (on) haptics.flip(page, true) }
            }
        )
        val about = "GcamPro ${packageVersion()} • ${activePixelLensProfile.modelDisplayName}"
        page.show(switches, listOf("Scatto", "Zoom", "Volume"), volumeKeyAction.ordinal, about)
    }

    /** L'app di prova, che si installa accanto a quella del Play Store: ha in più solo la riga Diagnostica. */
    private val isTrial: Boolean get() = packageName.endsWith(".prova")

    private fun packageVersion(): String = try { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() } catch (_: Exception) { "" }

    /** Gesto Indietro: con qualcosa di aperto lo chiude, non esce dall'app. Da uno stile applicato si torna al carosello. */
    private val closePanelOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            appDiary?.note("gesto", "indietro")
            when {
                isMorePageVisible -> setMorePageVisible(false)
                isSettingsPanelVisible -> setSettingsPanelVisible(false)
                isManualVisible -> setManualVisible(false)
                isStylesPanelVisible -> setStylesPanelVisible(false)
                styleApplied -> setStylesPanelVisible(true)
            }
        }
    }

    private fun syncBackGesture() {
        closePanelOnBack.isEnabled = isSettingsPanelVisible || isStylesPanelVisible || styleApplied || isManualVisible
    }

    // ---- social

    private fun setQuickShareDockVisible(visible: Boolean, autoHide: Boolean = false) {
        mainHandler.removeCallbacks(autoHideShareDockRunnable)
        val next = visible && lastSavedUri != null && externalCaptureAction == null
        if (next && (isSettingsPanelVisible || isStylesPanelVisible || styleApplied || isManualVisible)) {
            // Chi sta scegliendo uno stile o regolando a mano vuole continuare: i social restano nel loro tasto
            if (autoHide) return
            setStylesPanelVisible(false)
            setManualVisible(false)
        }
        // Chi dopo lo scatto è già passato a un'altra modalità ha sotto il dito i loro nomi: i social gli arriverebbero lì
        if (next && autoHide && movedOnMs > shotAtMs) return
        if (next && autoHide) mainHandler.postDelayed(autoHideShareDockRunnable, 6000L)
        if (isShareDockVisible == next) return
        isShareDockVisible = next
        socialCameMs = if (next && autoHide) SystemClock.elapsedRealtime() else 0L
        binding.btnQuickShareToggle.on = next
        syncSlot()
    }

    /** Quando si è scattato l'ultima volta, e quando si è cambiato modalità o fotocamera. */
    private var shotAtMs = 0L
    private var movedOnMs = 0L

    /** Quando i social sono comparsi da soli, a foto pronta, al posto delle modalità; zero se li ha aperti chi usa l'app. */
    private var socialCameMs = 0L

    private fun closeSocial() { if (isShareDockVisible) setQuickShareDockVisible(false) }

    // ---- messaggi: solo quando qualcosa non va o serve aspettare, e per poco

    private val hideNoticeRunnable = Runnable { fadeTo(binding.tvNotice, false) }

    /** Dove vanno gli avvisi, in dp: al centro quelli da leggere, in alto [holdStill]. */
    private var noticeY = 0f
    private var holdStillY = 0f
    private var holdingStill = false

    /** In alto, dove non copre chi si sta fotografando, e solo finché la fotocamera riprende davvero. */
    private fun holdStill(mostMs: Long) {
        notice("Tieni fermo", mostMs)
        holdingStill = true
        binding.tvNotice.translationY = holdStillY * resources.displayMetrics.density
    }

    private fun endHoldStill() {
        if (!holdingStill) return
        holdingStill = false
        mainHandler.removeCallbacks(hideNoticeRunnable)
        hideNoticeRunnable.run()
    }

    private fun notice(text: String, durationMs: Long = 2600L) {
        appDiary?.note("avviso", text)
        val view = binding.tvNotice
        holdingStill = false
        view.translationY = noticeY * resources.displayMetrics.density
        view.text = text
        view.setTag(R.id.rootLayout, null)
        fadeTo(view, true)
        mainHandler.removeCallbacks(hideNoticeRunnable)
        mainHandler.postDelayed(hideNoticeRunnable, durationMs)
    }

    /** Ultima cosa successa: finisce nella diagnostica e nella descrizione letta da TalkBack, non sullo schermo. */
    private var lastStatus = ""

    private fun showStatus(msg: String) {
        lastStatus = msg
        appDiary?.note("stato", msg)
        runOnUiThread { if (!isDestroyed) binding.btnGallery.setTag(R.id.btnGallery, msg) }
    }

    // ---- dito sull'immagine: fuoco subito al tocco, modalità o stili di lato, zoom con due dita

    private fun hideFocus() {
        if (binding.focusView.shown || binding.focusView.locked) binding.focusView.hide()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchGestures() {
        scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                beginZoomDrag()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val from = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
                dragZoomTo(from * detector.scaleFactor, binding.previewView)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) = endZoomDrag()
        })
        scaleGestureDetector.isQuickScaleEnabled = false

        var downX = 0f
        var downY = 0f
        var downTime = 0L
        var way = 0            // 0 non si sa, 1 di lato, 2 in su o in giù, -1 gesto finito
        val slop = 8f * dens
        val longPress = Runnable {
            if (way != 0) return@Runnable
            way = -1
            haptics.confirm(binding.previewView)
            triggerTapToFocus(downX, downY, lockAfAe = true)
        }
        binding.previewView.setOnTouchListener { view, event ->
            scaleGestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x; downY = event.y; downTime = event.eventTime
                    way = 0
                    closeSocial()
                    mainHandler.removeCallbacks(longPress)
                    if (!isStylesPanelVisible) mainHandler.postDelayed(longPress, 480L)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    fingerOnZoom(true)
                    mainHandler.removeCallbacks(longPress)
                    if (way == 1 && isStylesPanelVisible) dropGlass(0f, 0f)
                    way = -1
                }
                MotionEvent.ACTION_POINTER_UP -> if (event.pointerCount <= 2) {
                    fingerOnZoom(false)
                    dropLensAnticipation()
                }
                MotionEvent.ACTION_MOVE -> if (way >= 0) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (way == 0 && dx * dx + dy * dy > slop * slop) {
                        mainHandler.removeCallbacks(longPress)
                        way = if (abs(dx) > abs(dy)) 1 else 2
                        // Con uno stile applicato, di lato si torna al carosello e si continua a scorrere da lì
                        if (way == 1 && styleApplied && !isManualVisible && !isRecordingNow && !isCapturing) setStylesPanelVisible(true)
                        if (way == 1 && isStylesPanelVisible) {
                            gatherStyles()
                            glassFrom = styleGlass.place.value
                            glassHeld = true
                            glassMotion.start()
                        }
                    }
                    if (way == 1 && isStylesPanelVisible) slideGlass(dx)
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPress)
                    val dx = event.x - downX
                    val quick = abs(dx) / dens / max(1L, event.eventTime - downTime)
                    when {
                        way == 1 && isStylesPanelVisible -> dropGlass(dx, quick)
                        way == 1 && abs(dx) > 40f * dens && !isManualVisible -> stepMode(if (dx < 0f) 1 else -1)
                        way == 0 && isStylesPanelVisible && !styleGlass.full && styleBeside(downX, downY) != null -> styleBeside(downX, downY)?.let { chooseLook(it) }
                        // Un tocco sul vetro applica lo stile da lì; quando ha già preso tutta l'immagine si torna a mettere a fuoco
                        way == 0 && isStylesPanelVisible && !styleGlass.full -> applyStyle(event.x / dens, event.y / dens)
                        way == 0 -> triggerTapToFocus(event.x, event.y, lockAfAe = false)
                    }
                    way = -1
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPress)
                    if (way == 1 && isStylesPanelVisible) dropGlass(0f, 0f)
                    way = -1
                    fingerOnZoom(false)
                    dropLensAnticipation()
                }
            }
            true
        }
    }

    /** Il vetro segue il dito; dopo il primo e l'ultimo stile fa resistenza. */
    private fun slideGlass(dx: Float) {
        val last = Look.entries.lastIndex.toFloat()
        var at = glassFrom - dx / dens / styleGlass.pitch
        if (at < 0f) at *= 0.3f
        if (at > last) at = last + (at - last) * 0.3f
        val near = at.roundToInt().coerceIn(0, last.toInt())
        if (near != styleGlass.place.value.roundToInt().coerceIn(0, last.toInt())) haptics.notch(binding.previewView)
        styleGlass.place.value = at
        styleGlass.place.speed = 0f
        glassMotion.start()
    }

    private fun dropGlass(dx: Float, quick: Float) {
        glassHeld = false
        val far = abs(dx) > 110f * dens || quick > 0.45f
        val next = if (far) currentLook.ordinal + (if (dx < 0f) 1 else -1) else currentLook.ordinal
        styleGlass.place.speed = -sign(dx) * min(6f, quick * 3f)
        val look = Look.entries[next.coerceIn(0, Look.entries.lastIndex)]
        if (look != currentLook) chooseLook(look) else { styleGlass.choose(look, animate = true); glassMotion.start() }
    }

    private var zoomBeforeMode = 0f
    private var zoomOfMode = 0f

    /** Lo zoom scelto da chi fotografa: quello messo da sé entrando in Ritratto o in Macro non conta, se nessuno l'ha toccato. */
    private fun chosenZoom(): Float {
        val now = zoomGoal()
        return if (zoomOfMode > 0f && abs(now - zoomOfMode) < 0.05f) zoomBeforeMode else now
    }

    /** Lo zoom con cui aprire [mode] venendo da [from], ricordando se l'ha deciso la modalità. */
    private fun openingZoom(mode: PhotoMode, from: Float): Float {
        val opens = zoomForPhotoMode(mode, from)
        zoomBeforeMode = from
        zoomOfMode = if (abs(opens - from) > 0.05f) opens else 0f
        return opens
    }

    /** Zoom con cui si apre una modalità venendo da [current]: di solito lo stesso, se quella modalità lo permette. */
    private fun zoomForPhotoMode(mode: PhotoMode, current: Float): Float {
        if (isFrontCamera || selectedRearSensor != RearSensorSlot.AUTO) return current
        return when (mode) {
            PhotoMode.PORTRAIT -> {
                val most = if (hasPhysicalTelephoto()) max(getMidTelePresetZoom(), 5.0f) else 3.0f
                if (current < 1.8f || current > most + 0.1f) 2.0f else current
            }
            PhotoMode.NIGHT -> min(30f, current)
            else -> current
        }
    }

    private fun selectPhotoMode(mode: PhotoMode, view: View) {
        if (currentPhotoMode == mode) return
        haptics.click(view)

        val prevMode = currentPhotoMode
        val zoomNow = chosenZoom()
        currentPhotoMode = mode
        fun reopensCamera() = resolveExtensionForCurrentPhotoMode() != activeExtensionMode || pendingRebindRunnable != null
        if (isCapturing && reopensCamera()) {
            // Riaprire la fotocamera adesso farebbe perdere lo scatto in corso
            currentPhotoMode = prevMode
            notice("Un attimo, finisco lo scatto", 1200L)
            return
        }

        dropHand()
        dropStyle(sameSession = false)
        setQuickShareDockVisible(false)
        setManualVisible(false)
        hideFocus()
        resetManualControls(applyNow = false)
        step("modalità ${mode.label}${if (isFrontCamera) " davanti" else ""}")

        // Impostazioni dedicate per ogni modalità GCam (rispettando il sensore se bloccato)
        val targetZoom = openingZoom(mode, zoomNow)
        nightSightQuickMode = if (mode == PhotoMode.NIGHT) NightSightQuickMode.ON else NightSightQuickMode.AUTO
        val frameBefore = photoAspectRatio
        val reopens = reopensCamera() || modeChoices[sectionKey()]?.let { it.wide != (frameBefore == PhotoAspectRatio.RATIO_16_9) } == true
        if (!reopens) enterSection()
        if (mode == PhotoMode.PORTRAIT) {
            lastPortraitFocusNormX = 0.5f
            lastPortraitFocusNormY = 0.46f
            lastPortraitFocusTimeMs = 0L
            mainHandler.removeCallbacks(restSight)
            portraitSight.open()
        } else {
            mainHandler.removeCallbacks(restSight)
            mainHandler.postDelayed(restSight, 30_000L)
        }

        if (reopens) {
            startCameraTransition()
            if (enterSection()) syncStage()
            desiredZoomRatio = targetZoom
            scheduleCameraRebind()
        } else {
            applyCamera2ProControls()
            tuneZoomFollower()
            smoothAnimateZoomTo(targetZoom)
            syncZoomBar()
            // In Ritratto la Macro non c'è: se era accesa si torna alla lente principale
            syncMacro()
        }
        refreshScreen()
        if (!reopens) showStatus(sessionSummary())
    }

    private fun selectVideoSubMode(subMode: VideoSubMode, view: View) {
        if (activeRecording != null || subMode == currentVideoSubMode) return
        haptics.click(view)
        dropStyle(sameSession = false)
        val before = filmShape()
        currentVideoSubMode = subMode
        step("modalità ${subMode.label}")
        nightSightQuickMode = if (subMode == VideoSubMode.NIGHT) NightSightQuickMode.ON else NightSightQuickMode.AUTO
        enterSection()
        setManualVisible(false)
        hideFocus()
        refreshNow()
        val bound = camera
        if (bound != null && pendingRebindRunnable == null && !simpleSession && filmShape() == before) {
            // Stessa misura e stessa velocità: cambiano solo luce e pulizia dell'immagine, e riaprire la fotocamera farebbe solo aspettare
            if (bound.cameraInfo.hasFlashUnit()) bound.cameraControl.enableTorch(flashMode == FlashMode.TORCH)
            applyCamera2ProControls()
            activeVideoGlProcessor?.let { syncVideoGlProcessorUniforms(it) }
            syncMacro()
            refreshScreen()
            showStatus(sessionSummary())
            matchVideoPath()
            return
        }
        bindCameraUseCases(animateTransition = true)
    }

    /** Ciò che decide com'è fatta la sessione dei video. */
    private fun filmShape() = listOf(isFrontCamera, videoTargetSize(), realVideoFps(), hevcVideoEnabled, videoSteady)

    private fun queryActivitiesCompat(intent: Intent): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
    }

    private fun shareDirectlyToInstagramStories(uri: Uri, mimeType: String): Boolean {
        val igPackage = "com.instagram.android"
        val normalizedMime = when {
            mimeType.startsWith("video/") -> mimeType
            mimeType.startsWith("image/") -> mimeType
            else -> "image/jpeg"
        }

        try {
            grantUriPermission(igPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }

        // 1. Metodo diretto 1-click: punta all'Activity Storie di Instagram (es. StoryShareHandlerActivity)
        //    saltando il selettore intermedio (Storie / Feed / Reels / Chat) per foto e video.
        val probeSend = Intent(Intent.ACTION_SEND).apply {
            type = normalizedMime
            setPackage(igPackage)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("GcamPro Media", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val candidates = queryActivitiesCompat(probeSend).filter { it.activityInfo?.exported == true }
        val storyActivity = candidates.firstOrNull { ri ->
            ri.activityInfo.name.lowercase(Locale.ROOT).contains("storysharehandler")
        } ?: candidates.firstOrNull { ri ->
            val cls = ri.activityInfo.name.lowercase(Locale.ROOT)
            cls.contains("story") && !cls.contains("direct") && !cls.contains("clips") && !cls.contains("feed")
        } ?: candidates.firstOrNull { ri ->
            val label = ri.loadLabel(packageManager)?.toString()?.lowercase(Locale.ROOT).orEmpty()
            (label.contains("stori") || label.contains("story") || label.contains("storia") || label.contains("histori")) &&
                !label.contains("chat") && !label.contains("direct")
        }

        if (storyActivity != null) {
            val directStorySend = Intent(probeSend).apply {
                component = ComponentName(storyActivity.activityInfo.packageName, storyActivity.activityInfo.name)
            }
            try {
                startActivity(directStorySend)
                return true
            } catch (_: Exception) {
            }
        }

        // 2. Fallback diretto ufficiale Instagram Stories (com.instagram.share.ADD_TO_STORY)
        val addToStoryIntent = Intent("com.instagram.share.ADD_TO_STORY").apply {
            setDataAndType(uri, normalizedMime)
            setPackage(igPackage)
            clipData = ClipData.newRawUri("GcamPro Media", uri)
            putExtra("source_application", packageName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (addToStoryIntent.resolveActivity(packageManager) != null) {
            try {
                startActivity(addToStoryIntent)
                return true
            } catch (_: Exception) {
            }
        }

        return false
    }

    private fun shareLastMediaTo(target: SocialTarget) {
        if (freshPhoto != null) {
            shareWhenReady = target
            notice("Un attimo, la foto è quasi pronta", 2_000L)
            return
        }
        val uri = lastSavedUri ?: run {
            notice("Nessuna foto o video recente da condividere")
            return
        }
        setQuickShareDockVisible(false)

        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = lastSavedMimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("GcamPro Media", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        if (target == SocialTarget.ANY) {
            try {
                startActivity(Intent.createChooser(baseIntent, "Condividi con..."))
            } catch (_: Exception) {
                notice("Nessuna app disponibile per la condivisione")
            }
            return
        }

        if (target == SocialTarget.INSTAGRAM) {
            if (shareDirectlyToInstagramStories(uri, lastSavedMimeType)) {
                return
            }
        }

        for (pkg in target.packages) {
            val directIntent = Intent(baseIntent).setPackage(pkg)
            if (directIntent.resolveActivity(packageManager) != null) {
                try {
                    startActivity(directIntent)
                    return
                } catch (_: Exception) {
                }
            }
        }

        Toast.makeText(this, "${target.label} non trovata, apro condivisione rapida", Toast.LENGTH_SHORT).show()
        try {
            startActivity(Intent.createChooser(baseIntent, "Condividi su ${target.label}"))
        } catch (_: Exception) {
            notice("Impossibile aprire la condivisione")
        }
    }

    private fun resetManualControls(applyNow: Boolean = true) {
        manualIso = null
        manualShutterNs = null
        manualFocusDist = null
        evCompensation = 0
        wbModeIndex = 0
        isAfAeLocked = false
        if (styleShadowsOffset != 0) {
            styleShadowsOffset = 0
            applyLiveStylePreview()
        }
        refreshScreen()
        if (!applyNow) return
        camera?.cameraControl?.cancelFocusAndMetering()
        val nextExt = resolveExtensionForCurrentPhotoMode()
        if (!isVideoMode && nextExt != activeExtensionMode) {
            bindCameraUseCases(animateTransition = false)
        } else {
            applyCamera2ProControls()
            if (continuousAutoFocusEnabled) scheduleAutoRefocus(180L)
        }
    }

    private fun scheduleAutoRefocus(delayMs: Long) {
        mainHandler.removeCallbacks(autoRefocusRunnable)
        mainHandler.postDelayed(autoRefocusRunnable, delayMs)
    }

    private fun scheduleTeleAutoRefocus(delayMs: Long) {
        mainHandler.removeCallbacks(teleAutoRefocusRunnable)
        mainHandler.postDelayed(teleAutoRefocusRunnable, delayMs)
    }

    /**
     * Il punto che la fotocamera deve guardare per mettere a fuoco ciò che nel mirino sta in ([x], [y]), in pixel della vista.
     * Oltre il suo zoom massimo, e dove l'immagine si tiene ferma, sullo schermo c'è solo una parte di ciò che lei inquadra.
     */
    private fun meteringPointAt(x: Float, y: Float): androidx.camera.core.MeteringPoint {
        val view = binding.previewView
        val w = view.width.coerceAtLeast(1).toFloat()
        val h = view.height.coerceAtLeast(1).toFloat()
        val magnified = currentDigitalExtraScale.coerceAtLeast(1f)
        val aim = zoomFollower?.takeIf { it.holding }?.centreAt(0L)?.let {
            StillCrop.turned(it[0], it[1], camera?.cameraInfo?.getSensorRotationDegrees(view.display?.rotation ?: Surface.ROTATION_0) ?: 90)
        }
        return view.meteringPointFactory.createPoint(
            w * (aim?.get(0) ?: 0.5f) + (x - w / 2f) / magnified, h * (aim?.get(1) ?: 0.5f) + (y - h / 2f) / magnified
        )
    }

    /**
     * Rimette a fuoco il centro, per esempio dopo uno zoom. Solo il fuoco: misurare qui anche la luce la faceva cambiare due volte,
     * subito e quando la misura scadeva. Nei video mai: il fuoco continuo ci arriva piano, una messa a fuoco a comando nel filmato si
     * vede andare avanti e indietro.
     */
    private fun triggerCenterAutoFocus() {
        if (!continuousAutoFocusEnabled || heldFocus != null || isAfAeLocked) return
        if (isVideoMode || isQuickVideoRebindSession || activeRecording != null) return
        if (isDualStreamZoomActive) {
            dualStreamController?.triggerAfAe(0.5f, 0.5f, lockAfAe = false)
            return
        }
        val boundCamera = camera ?: return
        val w = binding.previewView.width
        val h = binding.previewView.height
        if (w <= 0 || h <= 0) return

        try {
            val centerPoint = meteringPointAt(w / 2f, h / 2f)
            val action = FocusMeteringAction.Builder(centerPoint, FocusMeteringAction.FLAG_AF)
                .setAutoCancelDuration(1400L, TimeUnit.MILLISECONDS)
            boundCamera.cameraControl.startFocusAndMetering(action.build())
        } catch (_: Exception) {
        }
    }

    private fun triggerTapToFocus(x: Float, y: Float, lockAfAe: Boolean) {
        val boundCamera = camera
        if (boundCamera == null && !isDualStreamZoomActive) return
        mainHandler.removeCallbacks(autoRefocusRunnable)
        mainHandler.removeCallbacks(teleAutoRefocusRunnable)

        if (!lockAfAe) haptics.tick(binding.previewView)
        isAfAeLocked = lockAfAe

        val vfW = binding.previewView.width.coerceAtLeast(1).toFloat()
        val vfH = binding.previewView.height.coerceAtLeast(1).toFloat()
        val rawNormX = (x / vfW).coerceIn(0.08f, 0.92f)
        lastPortraitFocusNormX = if (isFrontCamera) (1f - rawNormX) else rawNormX
        lastPortraitFocusNormY = (y / vfH).coerceIn(0.08f, 0.92f)
        lastPortraitFocusTimeMs = SystemClock.elapsedRealtime()

        // La luce la misura la fotocamera nel punto toccato: non c'è niente da regolare
        binding.focusView.aim(x, y, lockAfAe)

        if (heldFocus != null) {
            manualFocusDist = null
            nightFar = false
            savePreferences()
            applyCamera2ProControls()
            refreshScreen()
        }

        if (isDualStreamZoomActive) {
            val w = binding.dualMainTextureView.width.coerceAtLeast(1).toFloat()
            val h = binding.dualMainTextureView.height.coerceAtLeast(1).toFloat()
            dualStreamController?.triggerAfAe(x / w, y / h, lockAfAe = lockAfAe)
            return
        }
        val safeCamera = boundCamera ?: return
        val meteringPoint = meteringPointAt(x, y)
        val flags = if (manualIso != null || manualShutterNs != null) {
            FocusMeteringAction.FLAG_AF
        } else {
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        }
        val builder = FocusMeteringAction.Builder(meteringPoint, flags)
        if (lockAfAe || !continuousAutoFocusEnabled) {
            builder.disableAutoCancel()
        } else {
            builder.setAutoCancelDuration(3, TimeUnit.SECONDS)
        }
        val future = safeCamera.cameraControl.startFocusAndMetering(builder.build())
        future.addListener({
            try {
                val res = future.get()
                if (res.isFocusSuccessful && !lockAfAe) {
                    haptics.tick(binding.previewView)
                }
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startTimerAndCapture() {
        isCapturing = true
        val view = binding.countView
        activeCountdown?.cancel()
        activeCountdown = object : CountDownTimer(timerSeconds * 1000L, 1000L) {
            // Finito o annullato, activeCountdown torna null: finché resta valorizzato il video rapido non parte
            override fun onTick(millisUntilFinished: Long) {
                view.visibility = View.VISIBLE
                view.count = ((millisUntilFinished / 1000L) + 1).toInt()
                haptics.tick()
            }

            override fun onFinish() {
                activeCountdown = null
                view.count = 0
                view.visibility = View.GONE
                haptics.shutter()
                capturePhoto()
            }
        }.start()
        refreshScreen()
    }

    /** Annulla il conto alla rovescia e libera l'otturatore, che altrimenti resterebbe bloccato. */
    private fun cancelCountdown() {
        val countdown = activeCountdown ?: return
        countdown.cancel()
        activeCountdown = null
        binding.countView.count = 0
        binding.countView.visibility = View.GONE
        isCapturing = false
        refreshScreen()
    }

    private fun getPreferredHighResRearSlot(): RearSensorSlot {
        if (selectedRearSensor != RearSensorSlot.AUTO) return selectedRearSensor
        val teleZoom = getTelephotoOpticalZoom()
        return when {
            desiredZoomRatio < 0.85f && discoveredRearSensors.containsKey(RearSensorSlot.ULTRAWIDE) ->
                RearSensorSlot.ULTRAWIDE
            hasPhysicalTelephoto() && abs(desiredZoomRatio - teleZoom) <= 0.35f ->
                RearSensorSlot.TELEPHOTO
            else -> RearSensorSlot.MAIN
        }
    }

    private fun isAtNativeOpticalHighResZoom(): Boolean {
        if (selectedRearSensor != RearSensorSlot.AUTO) return true
        val uwZoom = getUltrawideOpticalZoom()
        val teleZoom = getTelephotoOpticalZoom()
        val nearUw = desiredZoomRatio < 0.85f && abs(desiredZoomRatio - uwZoom) <= 0.16f
        val nearMain = desiredZoomRatio in 0.88f..1.35f
        val nearTele = hasPhysicalTelephoto() && abs(desiredZoomRatio - teleZoom) <= 0.35f
        return nearUw || nearMain || nearTele
    }

    /**
     * Risolve il vero sensore 50 MP / 48 MP HI RES sia quando è apribile direttamente sia quando è un
     * sub-sensore fisico della multi-camera logica "0" (es. Pixel 11 Pro XL: "2"=50MP Main, "3"=48MP UW, "4"=48MP Tele),
     * usando OutputConfiguration.setPhysicalCameraId(physId) sulla camera logica!
     */
    private fun resolveUltraHighResTarget(preferUltraHdr: Boolean = false): UltraHighResTarget? {
        val prefer16x9 = (photoAspectRatio == PhotoAspectRatio.RATIO_16_9)
        fun probeOpenAndPhysical(
            openCamId: String,
            physCamId: String?,
            slot: RearSensorSlot
        ): UltraHighResTarget? {
            val probeId = physCamId ?: openCamId
            if (preferUltraHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                rawCaptureHelper.probeHighResJpegRSpec(probeId, prefer16x9)?.let { spec ->
                    return UltraHighResTarget(
                        openCameraId = openCamId,
                        physicalCameraId = physCamId,
                        size = spec.size,
                        supportsHardwareUltraHdr = true,
                        requiresMaxResPixelMode = spec.requiresMaxResPixelMode,
                        slot = slot
                    )
                }
            }
            rawCaptureHelper.probeHighResJpegSpec(probeId, prefer16x9)?.let { spec ->
                return UltraHighResTarget(
                    openCameraId = openCamId,
                    physicalCameraId = physCamId,
                    size = spec.size,
                    supportsHardwareUltraHdr = false,
                    requiresMaxResPixelMode = spec.requiresMaxResPixelMode,
                    slot = slot
                )
            }
            return null
        }

        if (isFrontCamera) {
            val frontId = activeBoundCameraId ?: discoveredFrontSensor?.cameraId ?: return null
            return probeOpenAndPhysical(frontId, null, RearSensorSlot.AUTO)
        }

        val targetSlot = getPreferredHighResRearSlot()
        val slotInfo = discoveredRearSensors[targetSlot]
        val logicalId = activeBoundCameraId ?: "0"

        // 1. Se il sensore fisico scelto è apribile direttamente, usalo direttamente (zero overhead multi-camera)
        val directId = slotInfo?.openableCameraId
        if (directId != null) {
            probeOpenAndPhysical(directId, null, targetSlot)?.let { return it }
        }

        // 2. Su Google Pixel Pro: i 50 MP / 48 MP sono esposti sul sub-sensore fisico dentro la camera logica "0"
        val physId = slotInfo?.physicalId
        if (physId != null && physId != logicalId) {
            probeOpenAndPhysical(logicalId, physId, targetSlot)?.let { return it }
        }

        // 3. Controlla se la camera logica stessa espone direttamente >= 20 MP
        probeOpenAndPhysical(logicalId, null, targetSlot)?.let { return it }

        // 4. Ultima scansione di sicurezza su tutti i physicalCameraIds della camera logica (solo se targetSlot == MAIN)
        if (targetSlot == RearSensorSlot.MAIN) {
            try {
                val camManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                val lChars = camManager?.getCameraCharacteristics(logicalId)
                val physIds = lChars?.physicalCameraIds.orEmpty()
                for (pid in physIds) {
                    probeOpenAndPhysical(logicalId, pid, RearSensorSlot.MAIN)?.let { return it }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun capturePhoto() {
        if (!screenLit && screenFlashWanted()) {
            // Lo schermo si accende, l'esposizione si adegua alla luce nuova e poi si scatta. Un secondo tocco qui non conta
            isCapturing = true
            lightScreen()
            mainHandler.postDelayed({
                // Se intanto si è usciti dall'app lo schermo è già tornato normale: lo scatto si perde, ma l'otturatore no
                isCapturing = false
                if (screenLit) {
                    if (!isVideoMode && imageCapture != null && hasWindowFocus()) capturePhoto() else dimScreen()
                }
            }, 480L)
            return
        }
        settleCameraZoom(urgent = true)
        if (rawDngEnabled && externalCaptureAction == null) {
            val rawCamId = resolveRawCameraIdForCapture()
            if (rawCamId != null) {
                captureRawAndJpegPhoto(rawCamId)
                return
            } else {
                showStatus("RAW non supportato su questa lente • Salvo in JPEG")
            }
        }
        // Sblocca i veri 50 MP / 48 MP HI RES sulle focali ottiche native (0,5x UW / 1x Main / 5x Tele):
        // su zoom intermedi/digitali (2x, 10x, 30x) lascia sempre il multi-frame HDR+/Super-Res Zoom!
        if (externalCaptureAction == null &&
            currentPhotoMode == PhotoMode.STANDARD &&
            shouldUseHighResPhotoCapture() &&
            (isFrontCamera || isAtNativeOpticalHighResZoom()) &&
            currentDigitalExtraScale <= 1.03f &&
            !isDualStreamZoomActive
        ) {
            val isLowLightSceneNow = (manualIso == null && manualShutterNs == null) &&
                (lastAutoIso >= 550 || lastAutoExposureNs >= 38_000_000L)
            if (smart50MpLowLightHdrPlus && isLowLightSceneNow) {
                if (shouldUseAutoNightSight()) {
                    captureWithAutoNightSight()
                    return
                }
                showStatus("Poca luce rilevata • Scatto ${activePixelLensProfile.rearStandardLabel} HDR+ multi-frame...")
                captureStandardJpegPhoto()
                return
            }
            val boundRes = imageCapture?.resolutionInfo?.resolution
            val boundPixels = if (boundRes != null) boundRes.width.toLong() * boundRes.height.toLong() else 0L
            if (boundPixels < 20_000_000L) {
                val maxResTarget = resolveUltraHighResTarget(preferUltraHdr = ultraHdrEnabled)
                if (maxResTarget != null) {
                    captureMaxRes50MpPhoto(maxResTarget)
                    return
                }
            }
        }
        if (shouldUseAutoNightSight()) {
            captureWithAutoNightSight()
            return
        }
        captureStandardJpegPhoto()
    }

    /**
     * "Notturna: Auto" del dock Stili: sotto ~EV 2,6 (1/15 s a ISO 800) lo scatto in modalità Foto usa Night Sight.
     * Serve perché l'estensione AUTO non è garantita sui Pixel, e senza di essa al buio resterebbe uno scatto normale.
     */
    private fun shouldUseAutoNightSight(): Boolean {
        if (isVideoMode || isDualStreamZoomActive || isQuickVideoRecording) return false
        if (currentPhotoMode != PhotoMode.STANDARD || nightSightQuickMode != NightSightQuickMode.AUTO) return false
        if (externalCaptureAction != null || rawDngEnabled || hasManualPhotoProOverrides() || evCompensation != 0) return false
        if (flashMode != FlashMode.OFF) return false
        // Con l'estensione AUTO attiva è già il telefono a passare alla notturna
        if (activeExtensionMode != ExtensionMode.NONE) return false
        if (!isVeryDark()) return false
        val ext = extensionsManager ?: return false
        val base = getBaseCameraSelector()
        if (isBoundDirectlyToPhysicalSensor) return false
        return try {
            ext.isExtensionAvailable(base, ExtensionMode.NIGHT)
        } catch (_: Exception) {
            false
        }
    }

    /** Buio da notturna: decide il telefono se sa farlo (Android 16), altrimenti la stima da ISO e tempo di posa. */
    private fun isVeryDark(): Boolean = when (nightIndicator) {
        CameraMetadata.EXTENSION_NIGHT_MODE_INDICATOR_ON -> true
        CameraMetadata.EXTENSION_NIGHT_MODE_INDICATOR_OFF -> false
        else -> lowLightFluidityEngine.getLowLightBlend() >= (if (isFrontCamera) 0.86f else 0.78f)
    }

    private fun captureWithAutoNightSight() {
        isCapturing = true
        autoNightShotActive = true
        autoNightStartedMs = SystemClock.elapsedRealtime()
        showCrispHandoffSnapshot(captureFastPreviewSnapshot())
        holdStill(3_000L)
        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        if (activeExtensionMode != ExtensionMode.NIGHT) {
            // Night Sight non si è agganciata su questa lente: la sessione normale è già pronta, scatta con quella
            autoNightShotActive = false
            hideCrispHandoffSnapshot()
            captureStandardJpegPhoto()
            return
        }
        mainHandler.postDelayed(autoNightCaptureRunnable, 120L)
    }

    // Aspetta che la sessione notturna stia davvero trasmettendo e che esposizione e fuoco si siano assestati
    private val autoNightCaptureRunnable = object : Runnable {
        override fun run() {
            if (!autoNightShotActive) return
            val elapsed = SystemClock.elapsedRealtime() - autoNightStartedMs
            val streaming = binding.previewView.previewStreamState.value == PreviewView.StreamState.STREAMING
            if ((streaming && elapsed >= 700L) || elapsed >= 2400L) {
                hideCrispHandoffSnapshot()
                captureStandardJpegPhoto()
            } else {
                mainHandler.postDelayed(this, 40L)
            }
        }
    }

    private fun endAutoNightShot() {
        if (!autoNightShotActive) return
        autoNightShotActive = false
        mainHandler.removeCallbacks(autoNightCaptureRunnable)
        if (isFinishing || cameraProvider == null) return
        showCrispHandoffSnapshot(captureFastPreviewSnapshot())
        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        hideCrispWhenLive()
    }

    private fun captureMaxRes50MpPhoto(target: UltraHighResTarget) {
        isCapturing = true
        animateShutterFlash()
        showCrispHandoffSnapshot(captureFastPreviewSnapshot())
        val mpRounded = ((target.size.width.toLong() * target.size.height.toLong()) / 1_000_000.0).roundToInt()
        showStatus("Scatto ${mpRounded} MP HI RES (${target.size.width}×${target.size.height})...")

        val isDirectSlot = target.physicalCameraId == null &&
            !isFrontCamera &&
            discoveredRearSensors.values.any { it.openableCameraId == target.openCameraId }
        val directFactor = if (isDirectSlot) {
            discoveredRearSensors.values.firstOrNull { it.openableCameraId == target.openCameraId }?.opticalZoomRatio ?: 1.0f
        } else {
            1.0f
        }
        val effectiveZoom = when {
            // Davanti si prende tutto il sensore e si ritaglia dopo: lo zoom a piena misura molti telefoni lo ignorano
            isFrontCamera -> FrontZoom.widest(minZoomRatio).coerceIn(minZoomRatio, maxHardwareZoomRatio)
            isDirectSlot -> (desiredZoomRatio / directFactor).coerceAtLeast(1.0f)
            else -> desiredZoomRatio.coerceIn(minZoomRatio, maxHardwareZoomRatio)
        }

        val config = RawCaptureHelper.CaptureConfig(
            cameraId = target.openCameraId,
            targetRotation = currentTargetRotation,
            isFrontCamera = isFrontCamera,
            zoomRatio = effectiveZoom,
            preferHighResJpeg = true,
            preferWide16x9Jpeg = (photoAspectRatio == PhotoAspectRatio.RATIO_16_9),
            opticalStabilizationEnabled = opticalStabilizationEnabled,
            manualIso = manualExposureNow()?.iso,
            manualShutterNs = manualExposureNow()?.ns,
            manualFocusDist = heldFocus,
            evCompensation = evCompensation.coerceIn(evRange.lower, evRange.upper),
            awbMode = wbModes[wbModeIndex].second,
            flashMode = flashMode.ordinal,
            preferUltraHdr = ultraHdrEnabled,
            physicalCameraId = target.physicalCameraId,
            useMaxResPixelMode = target.requiresMaxResPixelMode
        )

        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }

        val activeStyleMatrix = if (shouldApplyColorPipeline(forStillPhoto = true)) {
            buildEffectiveColorMatrix(forStillPhoto = true)
        } else {
            null
        }
        val doShadowBoost = pixelShadowBoostEnabled
        val look = currentLook
        val front = isFrontCamera
        val mirrored = front && mirrorSelfies
        val crop = if (front) (frontDisplayToHardwareZoom(desiredZoomRatio) / effectiveZoom).coerceAtLeast(1f) else 1f
        val askedMs = SystemClock.elapsedRealtime()
        playSound(MediaActionSound.SHUTTER_CLICK)

        directCaptureRunning = true
        runPhotoJob {
            // Qualunque cosa succeda, anche a memoria finita, il mirino deve tornare
            val outcome = try {
                rawCaptureHelper.captureUltraHighResJpegSync(config)
            } catch (t: Throwable) {
                RawCaptureHelper.CaptureOutcome(false, errorMessage = t.javaClass.simpleName)
            }
            if (outcome.success && outcome.jpegUri != null && (activeStyleMatrix != null || doShadowBoost || look != Look.ORIGINAL || crop > 1.03f)) {
                applyPostCaptureProcessing(
                    uri = outcome.jpegUri,
                    scaleFactor = crop,
                    styleMatrix = activeStyleMatrix,
                    look = look,
                    applyShadowBoost = doShadowBoost
                )
            }
            if (mirrored) outcome.jpegUri?.let { mirrorSavedPhoto(it) }
            runOnUiThread {
                directCaptureRunning = false
                if (isDestroyed) return@runOnUiThread
                bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
                hideCrispWhenLive()

                if (outcome.success && outcome.jpegUri != null) {
                    isCapturing = false
                    lastSavedUri = outcome.jpegUri
                    freshPhoto = null
                    lastSavedMimeType = "image/jpeg"
                    loadPhotoThumbnail(outcome.jpegUri)
                    refreshScreen()
                    setQuickShareDockVisible(true, autoHide = true)
                    val actualMp = if (outcome.actualWidth > 0 && outcome.actualHeight > 0) {
                        ((outcome.actualWidth.toLong() * outcome.actualHeight.toLong()) / 1_000_000.0).roundToInt()
                    } else {
                        mpRounded
                    }
                    val hiTag = if (actualMp >= 24) " HI RES" else ""
                    val uhdrTag = if (outcome.usedUltraHdr) " Ultra HDR" else ""
                    showStatus("Foto ${actualMp} MP$hiTag$uhdrTag salvata")
                } else {
                    isCapturing = false
                    val reason = outcome.errorMessage?.take(48) ?: "HAL 50 MP non disponibile"
                    shotLog.event("50 MP non riuscito: $reason")
                    showStatus("Fallback ${activePixelLensProfile.rearStandardLabel} ($reason)")
                    retryAsJpeg(askedMs, 220L)
                }
            }
        }
    }

    private fun setPortraitBlurLevel(level: PortraitBokehEngine.BlurLevel) {
        if (portraitBlurLevel == level) return
        portraitBlurLevel = level
        savePreferences()
        refreshScreen()
    }

    private fun captureRawAndJpegPhoto(rawCameraId: String) {
        isCapturing = true
        animateShutterFlash()
        startCameraTransition()
        showStatus("Scatto RAW + JPEG in corso...")

        val isDirectSlot = !isFrontCamera && discoveredRearSensors.values.any { it.openableCameraId == rawCameraId }
        val directFactor = if (isDirectSlot) {
            discoveredRearSensors.values.firstOrNull { it.openableCameraId == rawCameraId }?.opticalZoomRatio ?: 1.0f
        } else {
            1.0f
        }
        val effectiveZoom = when {
            isFrontCamera -> frontDisplayToHardwareZoom(desiredZoomRatio)
            isDirectSlot -> (desiredZoomRatio / directFactor).coerceAtLeast(1.0f)
            else -> desiredZoomRatio.coerceIn(minZoomRatio, maxHardwareZoomRatio)
        }

        val config = RawCaptureHelper.CaptureConfig(
            cameraId = rawCameraId,
            targetRotation = currentTargetRotation,
            isFrontCamera = isFrontCamera,
            zoomRatio = effectiveZoom,
            preferHighResJpeg = shouldUseHighResPhotoCapture(),
            preferWide16x9Jpeg = (photoAspectRatio == PhotoAspectRatio.RATIO_16_9),
            opticalStabilizationEnabled = opticalStabilizationEnabled,
            manualIso = manualExposureNow()?.iso,
            manualShutterNs = manualExposureNow()?.ns,
            manualFocusDist = heldFocus,
            evCompensation = evCompensation.coerceIn(evRange.lower, evRange.upper),
            awbMode = wbModes[wbModeIndex].second,
            flashMode = flashMode.ordinal
        )

        // Rilascia Dual-Stream / CameraX solo per l'istante dello scatto RAW+DNG, poi riaggancia subito la preview
        if (isDualStreamZoomActive || dualStreamController?.isOpening == true) {
            exitDualStreamZoomImmediate(rebindCameraX = false)
        }
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }

        val look = currentLook
        val mirrored = isFrontCamera && mirrorSelfies
        val askedMs = SystemClock.elapsedRealtime()
        playSound(MediaActionSound.SHUTTER_CLICK)
        val activeStyleMatrix = if (shouldApplyColorPipeline(forStillPhoto = true)) buildEffectiveColorMatrix(forStillPhoto = true) else null

        directCaptureRunning = true
        runPhotoJob {
            val outcome = try {
                rawCaptureHelper.captureRawAndJpegSync(config)
            } catch (t: Throwable) {
                RawCaptureHelper.CaptureOutcome(false, errorMessage = t.javaClass.simpleName)
            }
            if (outcome.success && outcome.jpegUri != null && (activeStyleMatrix != null || look != Look.ORIGINAL)) {
                applyPostCaptureProcessing(outcome.jpegUri, 1.0f, activeStyleMatrix, look)
            }
            if (mirrored) outcome.jpegUri?.let { mirrorSavedPhoto(it) }
            runOnUiThread {
                directCaptureRunning = false
                isCapturing = false
                if (isDestroyed) return@runOnUiThread
                bindCameraUseCases(animateTransition = false)

                if (outcome.success) {
                    val previewUri = outcome.jpegUri ?: outcome.dngUri
                    if (previewUri != null) {
                        lastSavedUri = previewUri
                        freshPhoto = null
                        lastSavedMimeType = if (outcome.jpegUri != null) "image/jpeg" else "image/x-adobe-dng"
                        if (outcome.jpegUri != null) {
                            loadPhotoThumbnail(outcome.jpegUri)
                        }
                    }
                    refreshScreen()
                    setQuickShareDockVisible(true, autoHide = true)
                    val savedMsg = when {
                        outcome.dngUri != null && outcome.jpegUri != null -> "RAW (.DNG) + JPEG salvati in DCIM/GcamPro"
                        outcome.dngUri != null -> "Foto RAW (.DNG) salvata in DCIM/GcamPro"
                        else -> "Salvato solo il JPEG • DNG non riuscito (${outcome.errorMessage ?: "errore"})"
                    }
                    showStatus(savedMsg)
                } else {
                    // Il momento non si perde: si scatta comunque in JPEG
                    shotLog.event("RAW non riuscito: ${outcome.errorMessage}")
                    showStatus("RAW non riuscito • scatto in JPEG")
                    retryAsJpeg(askedMs, 260L)
                }
            }
        }
    }

    /** Lo scatto a [askedMs] non è riuscito: si rifà in JPEG, ma solo se nel frattempo non si è usciti. Rientrando non scatta da sola. */
    private fun retryAsJpeg(askedMs: Long, delayMs: Long) {
        mainHandler.postDelayed({
            if (!isCapturing && !isVideoMode && imageCapture != null && leftAtMs < askedMs && hasWindowFocus()) captureStandardJpegPhoto()
        }, delayMs)
    }

    /** Meno di 50 MB liberi: uno scatto o un video non riusciti si spiegano così, "riprova" non servirebbe a niente. */
    private fun isStorageFull(): Boolean = try {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes < 50L * 1024 * 1024
    } catch (_: Exception) {
        false
    }

    private fun shutterNotReady() {
        isCapturing = false
        notice("Un attimo, la fotocamera si sta preparando", 1500L)
    }

    private fun captureStandardJpegPhoto() {
        if (isDualStreamZoomActive) {
            isCapturing = true
            dualPhotoPending = true
            animateShutterFlash()
            dualStreamPendingPhotoExtraCrop = currentDigitalExtraScale
            dualStreamPendingPhotoStyleMatrix = if (shouldApplyColorPipeline(forStillPhoto = true)) buildEffectiveColorMatrix(forStillPhoto = true) else null
            showStatus("Scatto in corso...")
            dualStreamController?.captureJpeg(currentTargetRotation)
            return
        }
        val capture = imageCapture ?: return shutterNotReady()
        isCapturing = true
        val extraDigitalCrop = currentDigitalExtraScale
        // Da 15x in su ciò che si vede non sta al centro di ciò che la fotocamera riprende: la foto si ritaglia lì
        val aimed = zoomFollower?.takeIf { it.holding }
        val aimedTurn = try {
            camera?.cameraInfo?.getSensorRotationDegrees(capture.targetRotation) ?: 90
        } catch (_: Exception) {
            90
        }
        val exposedAt = java.util.concurrent.atomic.AtomicLong(0L)
        val aimedNow = aimed?.centreAt(0L)
        stillTakenNs = 0L
        // Ciò che si ingrandisce solo per tenere ferma l'immagine non deve rimpicciolire la foto
        val handShare = if (!handOffered() || macroOn) 1f else
            (extraDigitalCrop / max(1f, hardwareZoomFor(desiredZoomRatio) / maxHardwareZoomRatio)).coerceAtLeast(1f)
        val activeStyleMatrix = if (shouldApplyColorPipeline(forStillPhoto = true)) buildEffectiveColorMatrix(forStillPhoto = true) else null
        val look = currentLook
        val mirrored = isFrontCamera && mirrorSelfies
        val doShadowBoost = pixelShadowBoostEnabled
        val doPortraitBokeh = !isVideoMode && currentPhotoMode == PhotoMode.PORTRAIT
        val capturedFront = isFrontCamera
        val capturedExtMode = activeExtensionMode
        val doNightFallbackEnhance = !isVideoMode && currentPhotoMode == PhotoMode.NIGHT && capturedExtMode == ExtensionMode.NONE
        val activeBlurLevel = portraitBlurLevel
        val capturedZoomRatio = desiredZoomRatio.coerceAtLeast(0.5f)
        // Micro-dettaglio solo dove c'è ingrandimento (2x/5x/10x, Macro, super-zoom): a 0,5x e 1x il JPEG resta
        // quello originale dell'ISP, senza seconda compressione e con EXIF e gain map intatti.
        val doAdaptiveStillDetail = !isVideoMode && !doPortraitBokeh && !doNightFallbackEnhance && !capturedFront &&
            (capturedZoomRatio >= 1.8f || extraDigitalCrop > 1.03f || macroOn)
        val focusRecent = (SystemClock.elapsedRealtime() - lastPortraitFocusTimeMs) <= 12_000L
        val portraitFocusX = if (focusRecent) lastPortraitFocusNormX else 0.5f
        val portraitFocusY = if (focusRecent) lastPortraitFocusNormY else 0.46f
        val shot = shotLog.begin(
            String.format(
                Locale.US, "%s %s %.1fx%s", SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
                currentPhotoMode.label, capturedZoomRatio, if (capturedFront) " frontale" else ""
            ) + (if (capturedExtMode != ExtensionMode.NONE) " est. ${extensionLabel(capturedExtMode)}" else "")
        )
        val burst = planBurst(capturedZoomRatio)?.let { plan ->
            BurstCapture(capture, ContextCompat.getMainExecutor(this), plan) { taken ->
                showStatus("Tieni fermo • ${taken + 1}/${plan.extraFrames + 1}")
            }
        }
        val wantSyntheticUhdrFallback = ultraHdrEnabled && supportsUltraHdr &&
            !rawDngEnabled &&
            !activePhotoUsingUltraHdr &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            (currentPhotoMode == PhotoMode.STANDARD || currentPhotoMode == PhotoMode.PORTRAIT || currentPhotoMode == PhotoMode.NIGHT)

        val fileName = "GCAMPRO_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
            }
        }

        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()

        val captureDispatched = AtomicBoolean(false)
        val executeTakePicture = {
            if (captureDispatched.compareAndSet(false, true)) {
                animateShutterFlash()
                playSound(MediaActionSound.SHUTTER_CLICK)
                shot.sent()
                // Gli scatti di una raffica durano meno di mezzo secondo: il tempo di leggere ed è già finita
                if (currentPhotoMode == PhotoMode.NIGHT) holdStill(2_400L)
                showStatus(
                    if (burst != null) "Tieni fermo • 1/${burst.plan.extraFrames + 1}" else when (currentPhotoMode) {
                        PhotoMode.NIGHT -> "Elaborazione Foto Notturna..."
                        PhotoMode.PORTRAIT -> if (activeBlurLevel == PortraitBokehEngine.BlurLevel.AUTO) {
                            "Elaborazione Ritratto Auto..."
                        } else {
                            "Elaborazione Ritratto (${activeBlurLevel.apertureLabel})..."
                        }
                        else -> "Scatto in corso..."
                    }
                )
                capture.takePicture(
                    outputOptions,
                    ContextCompat.getMainExecutor(this),
                    object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() {
                    exposedAt.compareAndSet(0L, cameraClockNs())
                }

                override fun onCaptureProcessProgressed(progress: Int) {
                    if (progress % 25 == 0) appDiary?.note("foto", "il telefono la sta preparando: $progress%")
                }

                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    shot.saved()
                    endAutoNightShot()
                    val centre = aimed?.centreAt(if (stillTakenNs != 0L) stillTakenNs else exposedAt.get()) ?: aimedNow
                    // Lo scatto è già al sicuro su disco: l'otturatore torna subito disponibile e l'elaborazione
                    // prosegue in coda (al massimo 3 foto, poi si aspetta). Con la fusione prima finisce la raffica.
                    val queued = pendingPhotoJobs.incrementAndGet()
                    val shutterFreed = externalCaptureAction == null && queued < 3
                    if (shutterFreed) {
                        activeBurst = burst
                        if (burst == null) {
                            isCapturing = false
                        } else {
                            burst.whenFinished {
                                activeBurst = null
                                isCapturing = false
                                endHoldStill()
                                showStatus("Fusione in corso • puoi già muoverti")
                            }
                        }
                    }
                    outputFileResults.savedUri?.let {
                        if (externalCaptureAction == null) {
                            freshPhoto = it
                            loadPhotoThumbnail(it)
                        }
                    }
                    if (burst == null) endHoldStill()
                    runPhotoJob {
                    try {
                    val savedUri = outputFileResults.savedUri
                    val extraShots = burst?.await() ?: mutableListOf()
                    if (burst != null) shot.step("raffica")
                    var portraitResult: PortraitBokehEngine.BokehResult? = null
                    if (savedUri != null) {
                        // Applica ritaglio super-zoom, sfocato Ritratto 3D, miglioramento notturno OIS, dettaglio adattivo tele, stile colore e/o Ombre+
                        if (extraDigitalCrop > 1.03f || activeStyleMatrix != null || look != Look.ORIGINAL || doShadowBoost ||
                            doPortraitBokeh || doNightFallbackEnhance || doAdaptiveStillDetail || extraShots.isNotEmpty()
                        ) {
                            portraitResult = applyPostCaptureProcessing(
                                uri = savedUri,
                                scaleFactor = extraDigitalCrop,
                                styleMatrix = activeStyleMatrix,
                                look = look,
                                applyShadowBoost = doShadowBoost,
                                applyPortraitBokeh = doPortraitBokeh,
                                portraitBlur = activeBlurLevel,
                                portraitZoomRatio = capturedZoomRatio,
                                portraitFocusNormX = portraitFocusX,
                                portraitFocusNormY = portraitFocusY,
                                portraitHasExplicitTapFocus = focusRecent,
                                isFrontShot = capturedFront,
                                applyNightFallbackBoost = doNightFallbackEnhance,
                                applyAdaptiveStillDetail = doAdaptiveStillDetail,
                                usedVendorExtension = (capturedExtMode != ExtensionMode.NONE),
                                burstShots = extraShots,
                                burstPlan = burst?.plan,
                                shot = shot,
                                centre = centre,
                                sensorTurn = aimedTurn,
                                keepSize = handShare
                            )
                        }
                        if (wantSyntheticUhdrFallback) {
                            UltraHdrGainmapSynthesizer.ensureUltraHdrOnUri(this@MainActivity, savedUri)
                        }
                        if (mirrored) mirrorSavedPhoto(savedUri)
                        if (externalCaptureAction == MediaStore.ACTION_IMAGE_CAPTURE) {
                            deliverExternalCaptureResult(savedUri)
                            return@runPhotoJob
                        }
                        lastSavedUri = savedUri
                        lastSavedMimeType = "image/jpeg"
                        loadPhotoThumbnail(savedUri)
                    }
                    shotLog.done(shot)
                    if (!shutterFreed) isCapturing = false
                    if (isTrial && savedUri != null) appDiary?.note("foto", "file ${CameraDiagnostics.describePhoto(this@MainActivity, savedUri)}")
                    runOnUiThread {
                        refreshScreen()
                        setQuickShareDockVisible(true, autoHide = true)
                    }
                    val savedMsg = if (doPortraitBokeh) {
                        val res = portraitResult
                        val subjTag = when (res?.subjectType) {
                            PortraitBokehEngine.SubjectType.PERSON -> "Persona 3D"
                            PortraitBokehEngine.SubjectType.NEURAL_OBJECT -> "Soggetto AI 3D"
                            PortraitBokehEngine.SubjectType.OPTICAL_DEPTH -> "Profondità Ottica 3D"
                            else -> "Soggetto 3D"
                        }
                        when {
                            res != null && res.applied && activeBlurLevel == PortraitBokehEngine.BlurLevel.AUTO -> {
                                "Ritratto Auto ($subjTag • ${res.effectiveApertureLabel}) salvato"
                            }
                            res != null && !res.applied && activeBlurLevel == PortraitBokehEngine.BlurLevel.AUTO -> {
                                "Ritratto Auto • Nessun soggetto ravvicinato (scatto nitido)"
                            }
                            res != null && res.applied -> {
                                "Ritratto ($subjTag • ${activeBlurLevel.apertureLabel}) salvato"
                            }
                            else -> "Ritratto (${activeBlurLevel.apertureLabel}) salvato"
                        }
                    } else {
                        "Foto salvata"
                    }
                    showStatus(savedMsg)
                    } finally {
                        pendingPhotoJobs.decrementAndGet()
                        // Anche se l'elaborazione è fallita l'otturatore deve tornare libero
                        if (!shutterFreed && externalCaptureAction == null) isCapturing = false
                        finishedPhoto(outputFileResults.savedUri)
                    }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    burst?.cancel()
                    activeBurst = null
                    endAutoNightShot()
                    isCapturing = false
                    notice(if (isStorageFull()) "Memoria del telefono piena: libera spazio per scattare" else "Scatto non riuscito, riprova", 3_500L)
                    shotLog.event("errore scatto: ${exception.message.orEmpty().take(80)}")
                }
            }
        )
                burst?.start()
            }
        }

        // Su teleobiettivo periscopico 5x/10x (Ritratto/Foto) e su Macro ravvicinata, aggancia prima l'AF sul punto mirato
        // con timeout rapido (380ms Ritratto, 300ms Foto tele, 280ms Macro) per scatti sempre inchiodati a fuoco!
        val boundCam = camera
        val isPhotoOrPortraitTele = !isVideoMode && (doPortraitBokeh || currentPhotoMode == PhotoMode.STANDARD) && capturedZoomRatio >= 3.8f
        val isRearMacroAfShot = !isVideoMode && macroOn
        // In Foto con il tele o in Macro, se il fuoco è già fermo si scatta senza rifarlo
        val alreadySharp = !doPortraitBokeh &&
            SystemClock.elapsedRealtime() - lastTelemetryMs < 400L &&
            (lastAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                lastAfState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED)
        val needsPrecisionAfLock = (isPhotoOrPortraitTele || isRearMacroAfShot) &&
            !alreadySharp &&
            !isFrontCamera &&
            continuousAutoFocusEnabled &&
            heldFocus == null &&
            !isAfAeLocked &&
            boundCam != null &&
            binding.previewView.width > 0 &&
            binding.previewView.height > 0

        if (needsPrecisionAfLock && boundCam != null) {
            mainHandler.removeCallbacks(autoRefocusRunnable)
            mainHandler.removeCallbacks(teleAutoRefocusRunnable)
            showStatus(if (isRearMacroAfShot) "Messa a fuoco Macro..." else "Messa a fuoco ${capturedZoomRatio.roundToInt()}×...")
            val afTimeoutRunnable = Runnable { executeTakePicture() }
            val afTimeoutMs = when {
                doPortraitBokeh -> 380L
                isRearMacroAfShot -> 280L
                else -> 300L
            }
            mainHandler.postDelayed(afTimeoutRunnable, afTimeoutMs)
            try {
                val fxPx = (portraitFocusX * binding.previewView.width).coerceIn(1f, binding.previewView.width - 1f)
                val fyPx = (portraitFocusY * binding.previewView.height).coerceIn(1f, binding.previewView.height - 1f)
                val pt = meteringPointAt(fxPx, fyPx)
                val afAction = FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF)
                    .setAutoCancelDuration(1500L, TimeUnit.MILLISECONDS)
                    .build()
                val future = boundCam.cameraControl.startFocusAndMetering(afAction)
                future.addListener({
                    mainHandler.removeCallbacks(afTimeoutRunnable)
                    executeTakePicture()
                }, ContextCompat.getMainExecutor(this))
            } catch (_: Exception) {
                mainHandler.removeCallbacks(afTimeoutRunnable)
                executeTakePicture()
            }
        } else {
            whenCameraSettles(focusTimeoutMs = if (doPortraitBokeh) 300L else 160L) { executeTakePicture() }
        }
    }

    /**
     * Decide se questa foto merita più scatti da fondere. Null = uno scatto solo.
     *
     * Con Notturna o HDR+ di Google attive non serve: la fusione la fa già il telefono. Negli altri casi conviene
     * quando c'è poca luce o quando lo zoom ingrandisce in digitale oltre la risoluzione vera della lente.
     */
    private fun planBurst(zoom: Float): BurstPlan? {
        if (!burstFusionEnabled || activeExtensionMode != ExtensionMode.NONE) return null
        if (isVideoMode || isDualStreamZoomActive || externalCaptureAction != null) return null
        if (rawDngEnabled || flashMode != FlashMode.OFF) return null
        if ((manualShutterNs ?: 0L) > 250_000_000L) return null
        // Oltre 15x in modalità Foto resta lo scatto singolo, come nelle versioni prima
        if (currentPhotoMode == PhotoMode.STANDARD && !isFrontCamera && zoom >= 14.8f) return null
        val night = currentPhotoMode == PhotoMode.NIGHT
        if (!night && currentPhotoMode != PhotoMode.STANDARD && currentPhotoMode != PhotoMode.PORTRAIT) {
            return null
        }

        // Quanto la foto ingrandisce oltre i pixel veri: 1x, 2x (ritaglio del sensore principale), 5x e 10x sono pieni
        val tele = getTelephotoOpticalZoom()
        val full = when {
            isFrontCamera -> zoom
            zoom < 1f -> getUltrawideOpticalZoom()
            hasPhysicalTelephoto() && zoom >= tele * 2f -> tele * 2f
            hasPhysicalTelephoto() && zoom >= tele * 0.98f -> tele
            zoom >= 2f -> 2f
            else -> 1f
        }
        val magnified = (zoom / full.coerceAtLeast(0.1f)).coerceAtLeast(1f)
        val sharpen = if (magnified >= 1.4f) (0.28f + (magnified - 1.4f) * 0.32f).coerceAtMost(0.95f) else 0f

        if (night) return BurstPlan(6, 3_400L, 1f, 1f, max(sharpen, 0.18f), "notte")

        // I sensori più piccoli (ultra-grandangolo, tele, frontale) fanno grana prima del principale
        val mainSensor = !isFrontCamera && zoom >= 1f && (!hasPhysicalTelephoto() || zoom < tele * 0.98f)
        val grain = if (manualIso != null) manualIso!!.toFloat() else lastAutoIso * (if (mainSensor) 1f else 1.7f)
        val nightAllowed = nightSightQuickMode != NightSightQuickMode.OFF
        val veryDark = nightAllowed && isVeryDark()
        return when {
            veryDark -> BurstPlan(5, 2_400L, 0.40f, 1f, sharpen, "buio")
            nightAllowed && grain >= 1000f -> BurstPlan(4, 1_700L, 0f, 0.8f, sharpen, "poca luce")
            nightAllowed && grain >= 480f -> BurstPlan(3, 1_200L, 0f, 0.5f, sharpen, "interno")
            magnified >= 1.4f -> BurstPlan(4, 1_100L, 0f, 0f, sharpen, "zoom")
            else -> null
        }
    }

    // Recupero ombre & micro-contrasto leggero stile Pixel (3 righe in RAM -> ~96 KB anche su 50 MP, zero OOM)
    private fun applyPixelShadowToneBoostInPlace(bitmap: Bitmap, preserveGainmapHeadroom: Boolean) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8 || !bitmap.isMutable) return

        // 1. LUT 256 valori: apre dolcemente le ombre profonde/medie (10..120) proteggendo nero puro e alte luci
        val shadowStrength = if (preserveGainmapHeadroom) 0.055f else 0.085f
        val midPunch = if (preserveGainmapHeadroom) 0.010f else 0.015f
        val gainLut = FloatArray(256)
        gainLut[0] = 1.0f
        for (i in 1..255) {
            val y = i / 255.0f
            // Smoothstep da 0.02 a 0.14 per non alzare in grigio il nero puro / noise floor
            val t = ((y - 0.02f) / 0.12f).coerceIn(0f, 1f)
            val smoothLow = t * t * (3f - 2f * t)
            val shadowLift = shadowStrength * (1f - y).pow(2.35f) * smoothLow
            val sCurve = midPunch * sin((2.0 * Math.PI * y).toFloat())
            val yOut = (y + shadowLift + sCurve).coerceIn(0f, 1f)
            gainLut[i] = (yOut / y).coerceIn(0.92f, 1.48f)
        }

        // 2. Passaggio a 3 righe: applica tone curve + micro-contrasto locale solo su luminanza (zero aloni)
        val amount = if (preserveGainmapHeadroom) 0.20f else 0.28f
        val threshold = 4
        val maxDelta = 16
        val prevRow = IntArray(w)
        val currRow = IntArray(w)
        val nextRow = IntArray(w)
        val outRow = IntArray(w)
        val prevLuma = IntArray(w)
        val currLuma = IntArray(w)
        val nextLuma = IntArray(w)

        fun applyToneToRow(row: IntArray, lumaOut: IntArray) {
            for (x in 0 until w) {
                val px = row[x]
                val a = px ushr 24
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val y = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
                val gain = gainLut[y]
                val nr = (r * gain).roundToInt().coerceIn(0, 255)
                val ng = (g * gain).roundToInt().coerceIn(0, 255)
                val nb = (b * gain).roundToInt().coerceIn(0, 255)
                row[x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                lumaOut[x] = ((77 * nr + 150 * ng + 29 * nb) shr 8).coerceIn(0, 255)
            }
        }

        bitmap.getPixels(currRow, 0, w, 0, 0, w, 1)
        applyToneToRow(currRow, currLuma)
        System.arraycopy(currRow, 0, prevRow, 0, w)
        System.arraycopy(currLuma, 0, prevLuma, 0, w)

        for (y in 0 until h) {
            if (y + 1 < h) {
                bitmap.getPixels(nextRow, 0, w, 0, y + 1, w, 1)
                applyToneToRow(nextRow, nextLuma)
            } else {
                System.arraycopy(currRow, 0, nextRow, 0, w)
                System.arraycopy(currLuma, 0, nextLuma, 0, w)
            }

            outRow[0] = currRow[0]
            outRow[w - 1] = currRow[w - 1]
            for (x in 1 until (w - 1)) {
                val cL = currLuma[x]
                val avgL = (
                    prevLuma[x - 1] + prevLuma[x] + prevLuma[x + 1] +
                    currLuma[x - 1] + cL + currLuma[x + 1] +
                    nextLuma[x - 1] + nextLuma[x] + nextLuma[x + 1]
                ) / 9
                val diff = cL - avgL
                if (abs(diff) <= threshold) {
                    outRow[x] = currRow[x]
                } else {
                    val boost = (diff * amount).roundToInt().coerceIn(-maxDelta, maxDelta)
                    val px = currRow[x]
                    val a = px ushr 24
                    val nr = (((px shr 16) and 0xFF) + boost).coerceIn(0, 255)
                    val ng = (((px shr 8) and 0xFF) + boost).coerceIn(0, 255)
                    val nb = ((px and 0xFF) + boost).coerceIn(0, 255)
                    outRow[x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
            bitmap.setPixels(outRow, 0, w, 0, y, w, 1)

            // Avanza finestra a 3 righe senza allocazioni
            System.arraycopy(currRow, 0, prevRow, 0, w)
            System.arraycopy(currLuma, 0, prevLuma, 0, w)
            System.arraycopy(nextRow, 0, currRow, 0, w)
            System.arraycopy(nextLuma, 0, currLuma, 0, w)
        }
    }

    // Fallback computazionale Notturna OIS (solo se ExtensionMode.NIGHT non è disponibile su una lente/dispositivo):
    // curva logaritmica di recupero ombre notturne + pulizia grana croma, 1 riga in RAM (zero OOM).
    private fun applyNightFallbackToneBoostInPlace(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8 || !bitmap.isMutable) return

        // Calcola luminanza media per calibrare l'intensità del recupero notturno (forte al buio, dolce con luce moderata)
        var lumaSum = 0.0
        var sampleCount = 0
        val stepY = (h / 48).coerceAtLeast(1)
        val stepX = (w / 48).coerceAtLeast(1)
        val probeRow = IntArray(w)
        var yProbe = 0
        while (yProbe < h) {
            bitmap.getPixels(probeRow, 0, w, 0, yProbe, w, 1)
            var xProbe = 0
            while (xProbe < w) {
                val px = probeRow[xProbe]
                val yVal = 0.299 * ((px shr 16) and 0xFF) + 0.587 * ((px shr 8) and 0xFF) + 0.114 * (px and 0xFF)
                lumaSum += yVal
                sampleCount++
                xProbe += stepX
            }
            yProbe += stepY
        }
        val avgLuma = if (sampleCount > 0) (lumaSum / sampleCount).toFloat() / 255f else 0.15f
        val liftStrength = ((0.38f - avgLuma) / 0.32f).coerceIn(0.25f, 1.0f)

        val gainLut = FloatArray(256)
        gainLut[0] = 1.0f
        for (i in 1..255) {
            val y = i / 255.0f
            // Curva gamma notturna morbida (apre ombre profonde senza clippare lampade/luci blu)
            val targetGamma = 1.0 - (0.42 * liftStrength)
            val lifted = y.toDouble().pow(targetGamma).toFloat()
            val tNoise = ((y - 0.012f) / 0.055f).coerceIn(0f, 1f)
            val smoothNoise = tNoise * tNoise * (3f - 2f * tNoise)
            val yOut = (y + (lifted - y) * smoothNoise).coerceIn(0f, 1f)
            gainLut[i] = (yOut / y).coerceIn(1.0f, 3.1f)
        }

        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = row[x]
                val a = px ushr 24
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
                val gain = gainLut[luma]
                val nr = (r * gain).roundToInt().coerceIn(0, 255)
                val ng = (g * gain).roundToInt().coerceIn(0, 255)
                val nb = (b * gain).roundToInt().coerceIn(0, 255)
                row[x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    // Micro-nitidezza degli scatti ingranditi: nessuna correzione di colore, così 1x, 2x e 5x restano coerenti tra loro
    private fun applyStillDetailInPlace(bitmap: Bitmap, zoomRatio: Float, usedVendorExtension: Boolean) {
        if (!bitmap.isMutable) return
        val params = StillDetailFilter.paramsFor(zoomRatio, usedVendorExtension) ?: return
        val w = bitmap.width
        StillDetailFilter.process(
            width = w,
            height = bitmap.height,
            params = params,
            readRow = { buffer, y -> bitmap.getPixels(buffer, 0, w, 0, y, w, 1) },
            writeRow = { buffer, y -> bitmap.setPixels(buffer, 0, w, 0, y, w, 1) }
        )
    }

    /** Lo stile scelto, sui pixel della foto: la stessa ricetta di colore del vetro nel mirino. */
    private fun applyLookInPlace(bitmap: Bitmap, look: Look) {
        val w = bitmap.width
        val painter = look.Painter()
        // La grana si vede uguale su una foto piccola e su una da 50 MP
        val cell = (min(w, bitmap.height) / 1100f).coerceAtLeast(1f)
        PhotoWorkers.rows(bitmap.height, 64) { top, rows ->
            val px = IntArray(w * rows)
            bitmap.getPixels(px, 0, w, 0, top, w, rows)
            for (y in 0 until rows) painter.paintRow(px, y * w, w, top + y, cell)
            bitmap.setPixels(px, 0, w, 0, top, w, rows)
        }
    }

    /** "Selfie come li vedi": si gira solo l'indicazione di come mostrarla, i pixel restano quelli dello scatto. */
    private fun mirrorSavedPhoto(uri: Uri) {
        try {
            val jpeg = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            if (!JpegMetadataTools.mirror(jpeg)) return
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(jpeg) }
        } catch (_: Exception) {
        }
    }

    // Post-elaborazione ad alta precisione: super-zoom digitale, Sfocato Ritratto 3D, Notturna OIS, Dettaglio tele, Stili colore e Ombre+ con Gainmap & EXIF sicuri
    private fun applyPostCaptureProcessing(
        uri: Uri,
        scaleFactor: Float,
        styleMatrix: ColorMatrix?,
        look: Look = Look.ORIGINAL,
        applyShadowBoost: Boolean = false,
        applyPortraitBokeh: Boolean = false,
        portraitBlur: PortraitBokehEngine.BlurLevel = PortraitBokehEngine.BlurLevel.AUTO,
        portraitZoomRatio: Float = 2.0f,
        portraitFocusNormX: Float = 0.5f,
        portraitFocusNormY: Float = 0.46f,
        portraitHasExplicitTapFocus: Boolean = false,
        isFrontShot: Boolean = false,
        applyNightFallbackBoost: Boolean = false,
        applyAdaptiveStillDetail: Boolean = false,
        usedVendorExtension: Boolean = false,
        burstShots: MutableList<ByteArray> = mutableListOf(),
        burstPlan: BurstPlan? = null,
        shot: ShotLog.Shot? = null,
        /** Il punto da mettere al centro, in parti di fotogramma come esce dal sensore; null = il centro. Vedi [StillCrop]. */
        centre: FloatArray? = null,
        /** Di quanti gradi va girata la foto rispetto al sensore per vederla dritta. */
        sensorTurn: Int = 90,
        /** Di quanto ingrandire il ritaglio per ridargli la misura che avrebbe senza la mano. */
        keepSize: Float = 1f
    ): PortraitBokehEngine.BokehResult? {
        var portraitResult: PortraitBokehEngine.BokehResult? = null
        try {
            val originalJpeg = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            // Blocco EXIF originale della fotocamera: viene ricopiato intero nel file rielaborato (anche Ultra HDR)
            val originalExif = JpegMetadataTools.extractExifSegment(originalJpeg)
            // Con più scatti a disposizione fa da riferimento il meno mosso
            val sharpest = if (burstShots.isNotEmpty()) BurstMerger.sharpestIndex(originalJpeg, burstShots) else 0
            val sourceJpeg = if (sharpest == 0) originalJpeg else burstShots[sharpest - 1]
            val otherJpegs = ArrayList(burstShots)
            if (sharpest != 0) otherJpegs[sharpest - 1] = originalJpeg
            burstShots.clear()
            shot?.step("scelta")
            val exifTagsToKeep = arrayOf(
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_FLASH,
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF
            )
            val savedExif = mutableMapOf<String, String>()
            var savedOrientation = ExifInterface.ORIENTATION_NORMAL
            var rotation = 0f
            contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                savedOrientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                rotation = when (savedOrientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
                for (tag in exifTagsToKeep) {
                    exif.getAttribute(tag)?.let { savedExif[tag] = it }
                }
            }

            var regionCropped = false
            var usedRegion: Rect? = null
            var rawBmp: Bitmap? = null
            val decodeOpts = BitmapFactory.Options().apply {
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            if (scaleFactor > 1.03f) {
                try {
                    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(sourceJpeg, 0, sourceJpeg.size, boundsOpts)
                    val rawW = boundsOpts.outWidth
                    val rawH = boundsOpts.outHeight
                    if (rawW >= 128 && rawH >= 128) {
                        // Quasi sempre i pixel sono come escono dal sensore e a girarli ci pensa chi guarda la foto
                        val at = centre?.let { StillCrop.turned(it[0], it[1], StillCrop.alreadyTurned(sensorTurn, rotation.toInt())) }
                        val box = StillCrop.rect(rawW, rawH, scaleFactor.coerceAtMost(min(rawW, rawH) / 64f), at?.get(0) ?: 0.5f, at?.get(1) ?: 0.5f)
                        val cropRect = Rect(box[0], box[1], box[2], box[3])
                        val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            BitmapRegionDecoder.newInstance(sourceJpeg, 0, sourceJpeg.size)
                        } else {
                            @Suppress("DEPRECATION")
                            BitmapRegionDecoder.newInstance(sourceJpeg, 0, sourceJpeg.size, false)
                        }
                        if (decoder != null) {
                            try {
                                rawBmp = decoder.decodeRegion(cropRect, decodeOpts)
                                regionCropped = (rawBmp != null)
                                if (regionCropped) usedRegion = cropRect
                            } finally {
                                decoder.recycle()
                            }
                        }
                    }
                } catch (_: Exception) {
                    rawBmp = null
                    regionCropped = false
                }
            }

            if (rawBmp == null) {
                rawBmp = BitmapFactory.decodeByteArray(sourceJpeg, 0, sourceJpeg.size, decodeOpts)
            }
            var decoded = rawBmp ?: return null
            shot?.step("apertura")

            // Fusione degli scatti prima di ogni altra lavorazione, sui pixel così come li ha dati la fotocamera
            var fused = false
            if (burstPlan != null && (otherJpegs.isNotEmpty() || applyNightFallbackBoost)) {
                if (!decoded.isMutable) {
                    val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && decoded.hasGainmap()) {
                        copy.gainmap = decoded.gainmap
                    }
                    decoded.recycle()
                    decoded = copy
                }
                val outcome = BurstMerger.merge(decoded, otherJpegs, usedRegion, burstPlan)
                fused = outcome != null
                shot?.fusion = if (outcome == null) {
                    "fusione non eseguita, scatti ${otherJpegs.size + 1}"
                } else {
                    String.format(
                        Locale.US, "fusione %s%s: %d di %d scatti, rif. %d, fermi %s%%, rumore %.1f, %d ms%s",
                        burstPlan.reason, if (outcome.graphics) " grafica" else "", outcome.merged, outcome.captured, sharpest + 1,
                        outcome.still.joinToString("/") { "${(it * 100).roundToInt()}" }, outcome.noise, outcome.millis,
                        if (outcome.graphics || FusionGl.trouble.isEmpty()) (if (outcome.steps.isEmpty()) "" else " [${outcome.steps}]") else " (${FusionGl.trouble})"
                    )
                }
            }
            otherJpegs.clear()
            if (fused) shot?.step("fusione")

            var finalGainmap: Gainmap? = null
            var rotatedGainmapContents: Bitmap? = null
            // Anche ritagliando: da Android 14 il ritaglio porta con sé la sua parte dello strato HDR
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && (scaleFactor <= 1.03f || regionCropped)) {
                val srcGm = decoded.gainmap
                if (srcGm != null) {
                    if (rotation == 0f) {
                        finalGainmap = srcGm
                    } else {
                        try {
                            val gmBmp = srcGm.gainmapContents
                            val mGm = Matrix().apply { postRotate(rotation) }
                            val rotGmBmp = Bitmap.createBitmap(gmBmp, 0, 0, gmBmp.width, gmBmp.height, mGm, true)
                            rotatedGainmapContents = rotGmBmp
                            val newGm = Gainmap(rotGmBmp)
                            val rMin = srcGm.ratioMin
                            val rMax = srcGm.ratioMax
                            val gam = srcGm.gamma
                            val epsS = srcGm.epsilonSdr
                            val epsH = srcGm.epsilonHdr
                            newGm.setRatioMin(rMin[0], rMin[1], rMin[2])
                            newGm.setRatioMax(rMax[0], rMax[1], rMax[2])
                            newGm.setGamma(gam[0], gam[1], gam[2])
                            newGm.setEpsilonSdr(epsS[0], epsS[1], epsS[2])
                            newGm.setEpsilonHdr(epsH[0], epsH[1], epsH[2])
                            newGm.minDisplayRatioForHdrTransition = srcGm.minDisplayRatioForHdrTransition
                            newGm.displayRatioForFullHdr = srcGm.displayRatioForFullHdr
                            finalGainmap = newGm
                        } catch (_: Exception) {
                            finalGainmap = null
                        }
                    }
                }
            }

            // Su foto SDR (inclusi 50 MP) senza ritaglio né Ritratto, evitiamo di allocare una seconda bitmap ruotata:
            // per il Ritratto invece ruotiamo sempre dritto prima della segmentazione ML Kit così volto e tap-to-focus combaciano 1:1!
            val keepOriginalSensorOrientation = (finalGainmap == null && scaleFactor <= 1.03f && !applyPortraitBokeh)
            var deferredRecycle: Bitmap? = null
            var working = if (rotation != 0f && !keepOriginalSensorOrientation) {
                val m = Matrix().apply { postRotate(rotation) }
                val rot = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                if (finalGainmap != null && rotatedGainmapContents == null) {
                    deferredRecycle = decoded
                } else {
                    decoded.recycle()
                }
                rot
            } else {
                decoded
            }

            if (scaleFactor > 1.03f && !regionCropped) {
                // Qui la foto è già dritta
                val at = centre?.let { StillCrop.turned(it[0], it[1], sensorTurn) }
                val box = StillCrop.rect(working.width, working.height, scaleFactor, at?.get(0) ?: 0.5f, at?.get(1) ?: 0.5f)
                val cropped = Bitmap.createBitmap(working, box[0], box[1], box[2] - box[0], box[3] - box[1])
                working.recycle()
                working = cropped
            }

            if (keepSize > 1.01f) {
                val full = Bitmap.createScaledBitmap(working, (working.width * keepSize).roundToInt(), (working.height * keepSize).roundToInt(), true)
                if (full !== working) {
                    // Lo strato HDR può appartenere ancora all'immagine di partenza: la si libera alla fine
                    if (finalGainmap != null && working === decoded) deferredRecycle = working else working.recycle()
                    working = full
                }
            }

            // Upscaling solo su super-zoom spinti con ritaglio piccolo (< 1440px); su 42 MP / 50 MP 1x mantiene i pixel nativi!
            if (scaleFactor > 1.03f && working.width < 1440) {
                val targetW = 1440
                val targetH = (targetW.toFloat() * working.height / max(1, working.width)).roundToInt().coerceAtLeast(working.height)
                val upscaled = Bitmap.createScaledBitmap(working, targetW, targetH, true)
                if (upscaled !== working) {
                    if (finalGainmap != null && working === decoded) deferredRecycle = working else working.recycle()
                    working = upscaled
                }
            }

            if (applyPortraitBokeh) {
                if (!working.isMutable) {
                    val mut = working.copy(Bitmap.Config.ARGB_8888, true)
                    if (finalGainmap != null && working === decoded) {
                        deferredRecycle = working
                    } else {
                        working.recycle()
                    }
                    working = mut
                }
                portraitResult = portraitBokehEngine.applyPortraitBokehInPlace(
                    bitmap = working,
                    blurLevel = portraitBlur,
                    zoomRatio = portraitZoomRatio,
                    focusNormX = portraitFocusNormX,
                    focusNormY = portraitFocusNormY,
                    hasExplicitTapFocus = portraitHasExplicitTapFocus,
                    isFrontCamera = isFrontShot
                )
                shot?.blur = portraitResult?.story.orEmpty()
                shot?.step("sfocato")
                // Se in Ritratto Auto non c'era nessun soggetto e non ci sono altri effetti/ritagli da scrivere,
                // lascia intatto il JPEG ISP/Ultra HDR originale senza ricompressione!
                if (portraitResult?.applied == false && scaleFactor <= 1.03f && !applyShadowBoost && styleMatrix == null && look == Look.ORIGINAL && !fused) {
                    working.recycle()
                    if (deferredRecycle != null && !deferredRecycle.isRecycled) deferredRecycle.recycle()
                    if (rotatedGainmapContents != null && !rotatedGainmapContents.isRecycled) rotatedGainmapContents.recycle()
                    return portraitResult
                }
            }

            if (applyNightFallbackBoost && !fused) {
                if (!working.isMutable) {
                    val mut = working.copy(Bitmap.Config.ARGB_8888, true)
                    if (finalGainmap != null && working === decoded) {
                        deferredRecycle = working
                    } else {
                        working.recycle()
                    }
                    working = mut
                }
                applyNightFallbackToneBoostInPlace(working)
            }

            // Dopo la fusione con recupero di nitidezza un secondo passaggio farebbe solo aloni
            if (applyAdaptiveStillDetail && !(fused && (burstPlan?.sharpen ?: 0f) > 0f)) {
                if (!working.isMutable) {
                    val mut = working.copy(Bitmap.Config.ARGB_8888, true)
                    if (finalGainmap != null && working === decoded) {
                        deferredRecycle = working
                    } else {
                        working.recycle()
                    }
                    working = mut
                }
                applyStillDetailInPlace(
                    bitmap = working,
                    zoomRatio = portraitZoomRatio,
                    usedVendorExtension = usedVendorExtension
                )
            }

            if (applyShadowBoost) {
                if (!working.isMutable) {
                    val mut = working.copy(Bitmap.Config.ARGB_8888, true)
                    if (finalGainmap != null && working === decoded) {
                        deferredRecycle = working
                    } else {
                        working.recycle()
                    }
                    working = mut
                }
                applyPixelShadowToneBoostInPlace(
                    bitmap = working,
                    preserveGainmapHeadroom = (finalGainmap != null)
                )
            }

            if (styleMatrix != null) {
                val styled = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(styled)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(styleMatrix)
                }
                canvas.drawBitmap(working, 0f, 0f, paint)
                if (finalGainmap != null && working === decoded) {
                    deferredRecycle = working
                } else {
                    working.recycle()
                }
                working = styled
            }

            if (look != Look.ORIGINAL) {
                if (!working.isMutable) {
                    val mut = working.copy(Bitmap.Config.ARGB_8888, true)
                    if (finalGainmap != null && working === decoded) deferredRecycle = working else working.recycle()
                    working = mut
                }
                applyLookInPlace(working, look)
            }

            var wroteUltraHdrGainmap = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && finalGainmap != null) {
                try {
                    working.gainmap = finalGainmap
                    wroteUltraHdrGainmap = true
                } catch (_: Exception) {
                }
            }
            shot?.step("ritocchi")
            val jpegQuality = if (maxMediaQualityEnabled) 98 else 96
            val outWidth = working.width
            val outHeight = working.height
            // Prima si comprime in memoria, poi si sostituisce il file in un colpo solo: se il sistema chiude l'app
            // durante l'elaborazione, in galleria resta lo scatto originale e non un file troncato.
            val encoded = java.io.ByteArrayOutputStream(outWidth * outHeight / 2)
            val compressed = working.compress(Bitmap.CompressFormat.JPEG, jpegQuality, encoded) && encoded.size() > 0
            working.recycle()
            if (deferredRecycle != null && !deferredRecycle.isRecycled) {
                deferredRecycle.recycle()
            }
            if (rotatedGainmapContents != null && !rotatedGainmapContents.isRecycled) {
                rotatedGainmapContents.recycle()
            }

            if (!compressed) return portraitResult
            val encodedBytes = encoded.toByteArray()
            val withExif = originalExif?.let {
                JpegMetadataTools.withExif(
                    processed = encodedBytes,
                    exifSegment = it,
                    pixelsAreUpright = !keepOriginalSensorOrientation,
                    width = outWidth,
                    height = outHeight
                )
            }
            try {
                contentResolver.openOutputStream(uri, "wt")?.use { out ->
                    out.write(withExif ?: encodedBytes)
                    out.flush()
                }
            } catch (e: java.io.IOException) {
                // Spazio finito a metà: meglio la foto com'era uscita dalla fotocamera che un file rotto
                shotLog.event("foto non riscritta, rimessa l'originale: ${e.message.orEmpty().take(80)}")
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(originalJpeg) }
                return portraitResult
            }
            shot?.step("file")

            // Riserva per file senza blocco EXIF leggibile. Su Ultra HDR (MPF) NON chiamiamo ExifInterface
            // saveAttributes(), che sposterebbe gli offset della gain map rendendola illeggibile in Google Foto.
            if (withExif == null && !wroteUltraHdrGainmap) {
                try {
                    contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                        val outExif = ExifInterface(pfd.fileDescriptor)
                        for ((k, v) in savedExif) {
                            outExif.setAttribute(k, v)
                        }
                        val outOrientation = if (keepOriginalSensorOrientation) {
                            savedOrientation
                        } else {
                            ExifInterface.ORIENTATION_NORMAL
                        }
                        outExif.setAttribute(ExifInterface.TAG_ORIENTATION, outOrientation.toString())
                        outExif.saveAttributes()
                    }
                } catch (_: Exception) {
                }
            }
        } catch (t: Throwable) {
            // Anche a memoria finita: il file originale non è stato toccato e l'app resta aperta
            shotLog.event("foto non rifinita: ${t.javaClass.simpleName} ${t.message.orEmpty().take(80)}")
        }
        return portraitResult
    }

    /** Registrazioni avviate e non ancora chiuse: CameraX ne accetta una alla volta e altrimenti genera un errore. */
    private var openRecordings = 0
    private var stoppedAtMs = 0L
    /** Un filmato si sta ancora chiudendo: di solito ci mette meno di un secondo. Se non dice più niente non lo si aspetta per sempre. */
    private val isClosingVideo: Boolean get() = openRecordings > 0 && SystemClock.elapsedRealtime() - stoppedAtMs < 12_000L

    /** La registrazione appena chiesta è partita davvero, e quella lasciata perdere perché non partiva. */
    private var recordingBegan = false
    private var dropped: Recording? = null
    /**
     * Uscendo a metà di un filmato il registratore di CameraX può restare appeso alla superficie di prima, e il prossimo filmato non
     * partirebbe mai: schermo che "registra" e niente nel file (visto il 2/1/2027 su un telefono emulato). Se ne prende uno nuovo.
     */
    private val recordingWatch = Runnable {
        val stuck = activeRecording ?: return@Runnable
        if (recordingBegan || isDestroyed || !isVideoMode) return@Runnable
        shotLog.event("registratore fermo, sessione rifatta")
        dropped = stuck
        activeRecording = null
        stuck.stop()
        bindCameraUseCases(animateTransition = false)
        startVideoRecordingInternal(again = true)
    }
    /** L'ultimo video l'ha fermato chi riprende: se si chiude un po' di traverso non c'è niente da segnalare. */
    private var stopAsked = false

    /** Ferma il video. La schermata torna normale subito: il file si chiude per conto suo, e fino ad allora non ne parte un altro. */
    private fun stopRecording() {
        val rec = activeRecording ?: return
        stopAsked = true
        stoppedAtMs = SystemClock.elapsedRealtime()
        mainHandler.removeCallbacks(recordingWatch)
        rec.stop()
        activeRecording = null
        filmLight?.stop()
        hideRecordedTime()
        refreshNow()
    }

    private fun toggleVideoRecording() {
        if (isDualStreamVideoRecording) {
            dualStreamController?.stopVideoRecording()
            return
        }
        if (activeRecording != null) {
            stopRecording()
            return
        }

        if (isClosingVideo) {
            notice("Un attimo, salvo il video di prima", 1500L)
            return
        }
        if (!audioPermissionAsked &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            audioPermissionAsked = true
            requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (isDualStreamZoomActive && isVideoMode) {
            val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            dualStreamController?.startVideoRecording(
                withAudio = hasAudio,
                displayRotation = currentTargetRotation
            )
            return
        }
        startVideoRecordingInternal()
    }

    /**
     * Lo scatto. Un tocco scatta o registra; tenendolo premuto non succede altro, la foto parte quando si alza il dito. Con
     * [holdToRecord], spento per ora, tenuto premuto in Foto registra subito un video finché non si lascia: in su ingrandisce
     * e in giù allarga, a sinistra c'è il lucchetto che lascia registrare senza mani.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupShutterTouchControl() {
        val shutter = binding.btnShutter
        // Il lucchetto risponde subito anche al tocco di un secondo dito
        binding.quickVideoLockPill.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) lockQuickVideoRecording()
            true
        }
        binding.quickVideoLockPill.setOnClickListener { lockQuickVideoRecording() }
        // Anche per TalkBack e per la tastiera
        shutter.setOnClickListener { triggerPrimaryShutter() }

        shutter.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    view.isPressed = true
                    quickHoldTriggered = false
                    quickHoldZoomEngaged = false
                    if (isQuickVideoRecording && isQuickVideoLocked) {
                        // Un tocco ferma il video bloccato, appena si alza il dito
                        quickHoldFingerDown = false
                        return@setOnTouchListener true
                    }
                    quickHoldFingerDown = true
                    quickHoldStartRawX = event.rawX
                    quickHoldStartRawY = event.rawY
                    quickHoldCurrentRawX = event.rawX
                    quickHoldCurrentRawY = event.rawY
                    mainHandler.removeCallbacks(quickVideoLongPressRunnable)
                    val canRecord = holdToRecord && !isVideoMode && externalCaptureAction == null && !isCapturing && activeCountdown == null &&
                        activeRecording == null && !isClosingVideo && !isDualStreamVideoRecording && !isQuickVideoRecording
                    if (canRecord) mainHandler.postDelayed(quickVideoLongPressRunnable, 260L)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - quickHoldCurrentRawY
                    val dx = event.rawX - quickHoldCurrentRawX
                    quickHoldCurrentRawX = event.rawX
                    quickHoldCurrentRawY = event.rawY
                    if (!quickHoldFingerDown || !quickHoldTriggered || isQuickVideoLocked) return@setOnTouchListener true

                    val up = (quickHoldStartRawY - event.rawY) / dens
                    val side = (quickHoldStartRawX - event.rawX) / dens
                    // Il lucchetto vince sempre: si raggiunge anche dopo aver ingrandito, riportando il dito verso il basso
                    val lock = binding.quickVideoLockPill
                    if (lock.visibility == View.VISIBLE) {
                        lock.getGlobalVisibleRect(quickLockHitRect)
                        quickLockHitRect.inset(-dp(10), -dp(16))
                        if (quickLockHitRect.contains(event.rawX.roundToInt(), event.rawY.roundToInt())) {
                            lockQuickVideoRecording()
                            return@setOnTouchListener true
                        }
                    }
                    if (quickHoldZoomEngaged && up <= 12f) {
                        quickHoldZoomEngaged = false
                        endZoomDrag()
                    }
                    val sliding = !quickHoldZoomEngaged && side > 12f && up < 36f && side >= abs(up) * 0.9f
                    val progress = if (sliding) (side / 54f).coerceIn(0f, 1f) else 0f
                    shutter.slide = progress
                    lock.animate().cancel()
                    lock.alpha = 1f
                    lock.scaleX = 1f + 0.2f * progress
                    lock.scaleY = lock.scaleX
                    if (progress >= 1f) {
                        lockQuickVideoRecording()
                        return@setOnTouchListener true
                    }
                    if (!quickHoldZoomEngaged && up >= 22f && up > abs(side) * 1.35f) {
                        quickHoldZoomEngaged = true
                        beginZoomDrag()
                    }
                    if (quickHoldZoomEngaged && abs(dy) >= abs(dx) * 0.85f) {
                        val from = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
                        // Entro lo zoom della fotocamera: così il filmato mostra esattamente ciò che si vede
                        val most = if (isFrontCamera) frontZoom.most(minZoomRatio, maxHardwareZoomRatio) else min(maxHardwareZoomRatio, 20f)
                        dragZoomTo(min(from * exp(-dy / dens / 64f), most), view)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    view.isPressed = false
                    mainHandler.removeCallbacks(quickVideoLongPressRunnable)
                    val held = quickHoldTriggered
                    quickHoldFingerDown = false
                    quickHoldTriggered = false
                    shutter.slide = 0f
                    if (quickHoldZoomEngaged) {
                        quickHoldZoomEngaged = false
                        endZoomDrag()
                    }
                    if (held) {
                        // Dito lasciato senza passare dal lucchetto: il video finisce qui
                        if (!isQuickVideoLocked) stopQuickVideoRecording()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performClick()
                    }
                    true
                }

                else -> true
            }
        }
    }

    private fun lockQuickVideoRecording() {
        if (!isQuickVideoRecording || isQuickVideoLocked) return
        isQuickVideoLocked = true
        if (quickHoldZoomEngaged) {
            quickHoldZoomEngaged = false
            endZoomDrag()
        }
        val pill = binding.quickVideoLockPill
        haptics.confirm(pill)
        pill.glyph = Glyphs.lockShut
        pill.on = true
        pill.contentDescription = "Registrazione bloccata"
        pill.animate().cancel()
        pill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).setInterpolator(iosSpringTactile).withEndAction(null).start()
        mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
        mainHandler.postDelayed(hideQuickLockAfterLockRunnable, 650L)
        refreshNow()
    }

    private fun startQuickVideoFromHold() {
        closePanels()
        isQuickVideoRecording = true
        isQuickVideoLocked = false
        quickVideoPendingStopOnStart = false
        haptics.confirm(binding.btnShutter)
        // La torcia del telefono resta com'è; un flash a scatto in un video non serve
        showQuickVideoLockPill()
        // Copia identica del mirino per coprire il passaggio alla sessione video: né nero né fasce verdi
        showCrispHandoffSnapshot(captureFastPreviewSnapshot())
        if (isDualStreamZoomActive || dualStreamController?.isOpening == true) {
            exitDualStreamZoomImmediate(rebindCameraX = false)
        }
        isQuickVideoRebindSession = true
        syncStage()
        refreshNow()
        pendingStartQuickVideoAfterBind = true
        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        hideCrispWhenLive()
    }

    private fun startQuickVideoRecordingInternal() {
        if (videoCapture == null || activeRecording != null || isClosingVideo) {
            abortQuickVideo("Video rapido non disponibile in questo momento")
            return
        }
        startVideoRecordingInternal(isQuickVideo = true)
    }

    private fun abortQuickVideo(message: String) {
        val wasRebound = isQuickVideoRebindSession
        isQuickVideoRecording = false
        isQuickVideoLocked = false
        isQuickVideoRebindSession = false
        quickVideoPendingStopOnStart = false
        hideRecordedTime()
        hideQuickVideoLockPill()
        notice(message)
        // La sessione del video rapido non ha lo scatto: senza riaggancio l'otturatore resterebbe muto
        if (wasRebound && !isVideoMode) {
            syncStage()
            bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        }
        hideCrispHandoffSnapshot()
        refreshNow()
    }

    private fun stopQuickVideoRecording() {
        hideQuickVideoLockPill()
        if (pendingStartQuickVideoAfterBind && activeRecording == null) {
            pendingStartQuickVideoAfterBind = false
            isQuickVideoRecording = false
            isQuickVideoLocked = false
            val needsRestore = isQuickVideoRebindSession
            isQuickVideoRebindSession = false
            hideRecordedTime()
            if (needsRestore) {
                syncStage()
                bindCameraUseCases(animateTransition = false)
            }
            refreshNow()
            return
        }
        val currentRec = activeRecording
        if (currentRec != null) {
            stopAsked = true
            currentRec.stop()
            activeRecording = null
        } else {
            quickVideoPendingStopOnStart = true
        }
    }

    private var shownSeconds = -1L

    /** CameraX avvisa a ogni pezzo scritto, cento volte al secondo: riscrivere il tempo rifà i conti di tutta la schermata, e si fa solo se cambia. */
    private fun showRecordedTime(seconds: Long) {
        val view = binding.tvRecTimer
        if (seconds == shownSeconds && view.visibility == View.VISIBLE) return
        shownSeconds = seconds
        if (view.visibility != View.VISIBLE) view.alpha = 0f
        view.text = if (seconds >= 3600L) String.format(Locale.US, "%d:%02d:%02d", seconds / 3600L, seconds / 60L % 60L, seconds % 60L)
        else String.format(Locale.US, "%d:%02d", seconds / 60L, seconds % 60L)
        fadeTo(view, true)
    }

    private fun hideRecordedTime() {
        shownSeconds = -1L
        fadeTo(binding.tvRecTimer, false)
    }

    private var cameraSounds: MediaActionSound? = null

    /** Suono dello scatto, solo se scelto in Altre impostazioni. */
    private fun playSound(which: Int) {
        if (!shutterSound) return
        try {
            val sounds = cameraSounds ?: MediaActionSound().also { cameraSounds = it }
            sounds.play(which)
        } catch (_: Exception) {
        }
    }

    private fun showQuickVideoLockPill() {
        mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
        binding.quickVideoLockPill.apply {
            glyph = Glyphs.lockOpen
            on = false
            contentDescription = "Blocca la registrazione"
            animate().cancel()
            alpha = 0f
            scaleX = 0.72f
            scaleY = 0.72f
            visibility = View.VISIBLE
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260L).setInterpolator(iosSpringTactile).withEndAction(null).start()
        }
    }

    private fun hideQuickVideoLockPill() {
        mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
        val pill = binding.quickVideoLockPill
        pill.animate().cancel()
        if (pill.visibility != View.VISIBLE) return
        pill.animate().alpha(0f).scaleX(0.76f).scaleY(0.76f).setDuration(150L).setInterpolator(iosExitInterpolator)
            .withEndAction { pill.visibility = View.GONE }.start()
    }

    @SuppressLint("MissingPermission")
    private fun startVideoRecordingInternal(isQuickVideo: Boolean = false, again: Boolean = false) {
        val vCapture = videoCapture ?: return shutterNotReady()
        val prefix = if (isQuickVideo) "GCAMPRO_QUICK_" else "GCAMPRO_VID_"
        val fileName = "${prefix}${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
            }
        }

        val outputOptions = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        var recording: Recording? = null
        val onEvent = Consumer<VideoRecordEvent> { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    if (activeRecording === recording) recordingBegan = true
                    appDiary?.note("video", "partito dopo ${SystemClock.elapsedRealtime() - shotAtMs} ms dal tocco, ${filmAsked()}")
                    filmLight?.start(
                        "${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} ${currentVideoSubMode.label}" +
                            (if (isFrontCamera) " davanti" else "") + if (quickLight) " (luce svelta)" else "",
                        SystemClock.elapsedRealtime()
                    )
                    if (lensColorHarmonyMode == LensColorHarmonyMode.LOCK_VIDEO_WB) applyCamera2ProControls()
                    if (activeRecording === recording) showRecordedTime(0L)
                    if (isQuickVideo) {
                        hideCrispHandoffSnapshot()
                        if (quickVideoPendingStopOnStart || (!quickHoldFingerDown && !isQuickVideoLocked)) {
                            quickVideoPendingStopOnStart = false
                            activeRecording?.stop()
                        }
                    }
                    refreshNow()
                }
                // Dopo lo stop arriva ancora qualche avviso: il tempo non deve ricomparire
                is VideoRecordEvent.Status -> if (activeRecording === recording) {
                    showRecordedTime(TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos))
                    if (isTrial) noteFilm(event.recordingStats.recordedDurationNanos, event.recordingStats.numBytesRecorded)
                }
                is VideoRecordEvent.Finalize -> {
                    openRecordings = (openRecordings - 1).coerceAtLeast(0)
                    // Non era mai partita, e al suo posto ce n'è già un'altra: non c'è niente da dire
                    if (recording != null && recording === dropped) { dropped = null; return@Consumer }
                    // Si è chiuso da solo (spazio finito, fotocamera presa da un'altra app): di solito ci ha già pensato stopRecording
                    if (activeRecording === recording) {
                        activeRecording = null
                        filmLight?.stop()
                    }
                    val wasQuickRebind = isQuickVideo && isQuickVideoRebindSession
                    if (isQuickVideo) {
                        isQuickVideoRecording = false
                        isQuickVideoLocked = false
                        quickVideoPendingStopOnStart = false
                        isQuickVideoRebindSession = false
                        hideQuickVideoLockPill()
                    }
                    applyCamera2ProControls()
                    hideRecordedTime()
                    // Spazio finito o fotocamera spenta a metà: quello che è stato girato fin lì è un filmato valido
                    val usable = !event.hasError() || (event.recordingStats.numBytesRecorded > 0L && event.error in listOf(
                        VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE, VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
                        VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED, VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
                    ))
                    if (event.hasError()) shotLog.event("video chiuso con errore ${event.error}")
                    if (isTrial) {
                        appDiary?.note("video", String.format(
                            Locale.US, "finito: %.1f s, %.1f MB, chiuso in %d ms%s", event.recordingStats.recordedDurationNanos / 1e9, event.recordingStats.numBytesRecorded / 1_048_576.0,
                            SystemClock.elapsedRealtime() - stoppedAtMs, if (stopAsked) "" else ", senza averlo chiesto"
                        ))
                        val film = event.outputResults.outputUri
                        if (usable) diaryFile.run { appDiary?.note("video", "file ${CameraDiagnostics.describeFilm(applicationContext, film)}") }
                    }
                    if (usable) {
                        val savedUri = event.outputResults.outputUri
                        if (externalCaptureAction == MediaStore.ACTION_VIDEO_CAPTURE) {
                            deliverExternalCaptureResult(savedUri)
                        } else {
                            lastSavedUri = savedUri
                            freshPhoto = null
                            lastSavedMimeType = "video/mp4"
                            loadVideoThumbnail(savedUri)
                            setQuickShareDockVisible(true, autoHide = true)
                            showStatus(if (isQuickVideo) "Video rapido salvato" else "Video salvato")
                            if (event.hasError() && !stopAsked) notice(
                                if (event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE) "Memoria del telefono piena: il video è salvo fin qui"
                                else "Registrazione interrotta, il video è salvo fin qui", 3_500L
                            )
                        }
                    } else if (isQuickVideo && event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                        notice("Tieni premuto più a lungo per il video")
                    } else {
                        notice(
                            when {
                                event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE || isStorageFull() ->
                                    "Memoria del telefono piena: libera spazio per registrare"
                                event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "Video troppo breve"
                                else -> "Registrazione interrotta (${event.error})"
                            }, 3_500L
                        )
                    }
                    if (wasQuickRebind && !isVideoMode && !isDestroyed) {
                        showCrispHandoffSnapshot(binding.previewView.bitmap)
                        syncStage()
                        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
                        hideCrispWhenLive()
                    }
                    refreshNow()
                }
            }
        }

        try {
            var pending = vCapture.output.prepareRecording(this, outputOptions)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                pending = pending.withAudioEnabled()
            }
            step("registra: " + filmAsked())
            recording = pending.start(ContextCompat.getMainExecutor(this), onEvent)
            activeRecording = recording
            stopAsked = false
            openRecordings++
            recordingBegan = false
            mainHandler.removeCallbacks(recordingWatch)
            if (!isQuickVideo && !again) mainHandler.postDelayed(recordingWatch, 3_000L)
            refreshScreen()
        } catch (e: Exception) {
            shotLog.event("video non avviato: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}")
            if (isQuickVideo) abortQuickVideo("Video non riuscito, riprova") else notice("Video non avviato, riprova")
        }
    }

    private fun deliverExternalCaptureResult(savedUri: Uri) {
        runPhotoJob {
            val targetUri = externalOutputUri
            if (targetUri != null) {
                try {
                    contentResolver.openInputStream(savedUri)?.use { input ->
                        contentResolver.openOutputStream(targetUri)?.use { output ->
                            input.copyTo(output)
                        }
                    }
                } catch (_: Exception) {
                }
            }
            val resultIntent = Intent().apply {
                data = targetUri ?: savedUri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (targetUri == null && externalCaptureAction == MediaStore.ACTION_IMAGE_CAPTURE) {
                    // Chi non indica un file si aspetta, per contratto Android, una miniatura dentro la risposta
                    try {
                        putExtra("data", contentResolver.loadThumbnail(savedUri, Size(256, 256), null))
                    } catch (_: Exception) {
                    }
                }
            }
            runOnUiThread {
                setResult(Activity.RESULT_OK, resultIntent)
                finish()
            }
        }
    }

    /**
     * Lavoro in coda sulle foto. Se la schermata viene chiusa mentre ne resta uno, finisce su un thread a parte; un
     * errore si annota in diagnostica e basta: il file originale è già al sicuro e l'app non deve chiudersi.
     */
    private fun runPhotoJob(job: () -> Unit) = runOn(ioExecutor, job)

    private fun runGalleryJob(job: () -> Unit) = runOn(galleryWorker, job)

    private fun runOn(worker: java.util.concurrent.ExecutorService, job: () -> Unit) {
        val guarded = Runnable {
            try {
                job()
            } catch (t: Throwable) {
                Log.e("GcamPro", "Lavoro in coda non riuscito", t)
                shotLog.event("errore in coda: ${t.javaClass.simpleName} ${t.message.orEmpty().take(80)}")
            }
        }
        try {
            worker.execute(guarded)
        } catch (_: RejectedExecutionException) {
            Thread(guarded, "GcamPro-LastPhoto").start()
        }
    }

    private var shownInGallery: Uri? = null

    /** Una foto più nuova è già in mostra: quella appena rifinita non le passa davanti. */
    private fun isOutdated(uri: Uri): Boolean = freshPhoto.let { it != null && it != uri }

    /** Aprendo l'app il tondo è vuoto: la prima miniatura arriva sfumando, non di colpo. */
    private fun showInGallery(image: Bitmap) {
        val view = binding.ivLastPhoto
        val first = view.drawable == null
        view.setImageBitmap(image)
        view.animate().cancel()
        view.alpha = 1f
        if (first && Motion.wanted) {
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(160L).start()
        }
    }

    private fun loadPhotoThumbnail(uri: Uri) {
        if (isOutdated(uri)) return
        runGalleryJob {
            try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                val rawBmp = contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                } ?: return@runGalleryJob

                var rotation = 0f
                var mirrored = false
                contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    rotation = exif.rotationDegrees.toFloat()
                    mirrored = exif.isFlipped
                }

                val finalBmp = if (rotation != 0f || mirrored) {
                    val m = Matrix().apply {
                        if (mirrored) postScale(-1f, 1f)
                        postRotate(rotation)
                    }
                    Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, m, true)
                } else {
                    rawBmp
                }

                runOnUiThread {
                    if (isOutdated(uri)) return@runOnUiThread
                    showInGallery(finalBmp)
                    if (uri != shownInGallery) { shownInGallery = uri; binding.btnGallery.bounce() }
                    binding.ivVideoThumbBadge.visibility = View.GONE
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun loadVideoThumbnail(uri: Uri) {
        runGalleryJob {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this, uri)
                // Piccola: un fotogramma 4K intero sono 33 MB, per un tondino di un centimetro
                val frame = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 384)
                runOnUiThread {
                    if (frame != null) {
                        showInGallery(frame)
                        if (uri != shownInGallery) { shownInGallery = uri; binding.btnGallery.bounce() }
                    }
                    binding.ivVideoThumbBadge.visibility = View.VISIBLE
                }
            } catch (_: Exception) {
                runOnUiThread {
                    binding.ivVideoThumbBadge.visibility = View.VISIBLE
                }
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun animateShutterFlash() {
        runOnUiThread {
            binding.shutterFlash.animate().cancel()
            binding.shutterFlash.alpha = 0.56f
            binding.shutterFlash.animate()
                .alpha(0f)
                .setDuration(190L)
                .setInterpolator(iosPressInInterpolator)
                .start()
        }
    }

    private fun setRawDngEnabled(enable: Boolean) {
        if (rawDngEnabled == enable) return
        if (enable && !currentSensorSupportsRaw) {
            notice("Questa fotocamera non offre il RAW alle app")
            return
        }
        rawDngEnabled = enable
        savePreferences()
        refreshScreen()
    }

    /** Stabilizzazione del video, su sì o no: si sceglie quando nasce la sessione, cambiarla al volo fermerebbe l'immagine. */
    private var videoSteady = true

    private fun steadyOffered(facts: CameraFacts? = activeFacts): Boolean =
        facts != null && (facts.previewStabilization || facts.video?.stabilization == true)

    private fun setVideoSteady(on: Boolean) {
        if (activeRecording != null || videoSteady == on) return
        videoSteady = on
        savePreferences()
        refreshScreen()
        if (isVideoMode) bindCameraUseCases(animateTransition = true)
    }

    /**
     * La Notturna del telefono accetta di tenere fermo il fuoco? Lo scopre la diagnostica, e resta scritto fino al prossimo aggiornamento
     * del telefono. Chiederlo mentre la Notturna si accende no: Android si confonde su chi la sta usando, e uscendone l'app si chiude.
     */
    private var nightTakesFocus = false
    private var nightFocusHeld = false

    private fun nightFocusOffered(): Boolean =
        !isFrontCamera && minFocusDistance > 0f && (activeExtensionMode == ExtensionMode.NONE || nightTakesFocus)

    private fun setNightFar(on: Boolean) {
        if (nightFar == on) return
        nightFar = on
        savePreferences()
        applyCamera2ProControls()
        refreshScreen()
        if (!on) scheduleAutoRefocus(120L)
    }

    /** L'unico comando che si dà alla Notturna del telefono, e solo se dichiara di accettarlo: il fuoco fermo all'infinito. */
    private fun holdNightFocus(boundCamera: Camera) {
        val far = farFocus
        if (far == nightFocusHeld) return
        nightFocusHeld = far
        try {
            val control = Camera2CameraControl.from(boundCamera.cameraControl)
            if (far) {
                control.setCaptureRequestOptions(
                    CaptureRequestOptions.Builder()
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                        .build()
                )
            } else {
                control.clearCaptureRequestOptions()
            }
        } catch (e: Exception) {
            shotLog.event("fuoco fermo in Notturna rifiutato: ${e.message.orEmpty().take(80)}")
        }
    }

    private fun setNightVideoEvBoost(steps: Int) {
        nightVideoEvBoostSteps = steps
        savePreferences()
        refreshScreen()
        applyCamera2ProControls()
    }

    private fun sectionKey() = ModeChoices.section(isFrontCamera, isVideoMode, if (isVideoMode) currentVideoSubMode.name else currentPhotoMode.name)

    private fun choicesNow() = ModeChoices.Choice(
        flashMode.ordinal, timerSeconds, photoAspectRatio == PhotoAspectRatio.RATIO_16_9, videoResolution == VideoResolution.UHD_4K,
        wantedVideoFps, hevcVideoEnabled, macroChoice.ordinal, videoSteady, nightFar
    )

    /**
     * Si è passati in un'altra modalità o sull'altra fotocamera: le scelte di quella di prima si mettono da parte e si ritrovano le
     * sue. La prima volta parte da valori sensati. Ritorna true se cambiano le proporzioni della foto, e quindi la cornice.
     */
    private fun enterSection(): Boolean {
        val key = sectionKey()
        if (key == section) return false
        movedOnMs = SystemClock.elapsedRealtime()
        val before = choicesNow()
        // Nei video le proporzioni sono sempre 16:9 e in foto non c'è una risoluzione del video: si lascia ciò che c'era
        if (section.isNotEmpty()) modeChoices[section] = before
        val first = section.isEmpty()
        section = key
        val night = isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT
        val c = modeChoices[key] ?: if (first) before else ModeChoices.Choice(
            timer = 0, wide = before.wide, fps = if (night) nightVideoFps else if (isFrontCamera) 30 else 60, macro = MacroChoice.AUTO.ordinal
        )
        flashMode = FlashMode.entries.getOrElse(c.flash) { FlashMode.OFF }.let {
            if (isVideoMode && it != FlashMode.TORCH) FlashMode.OFF else it
        }
        timerSeconds = c.timer.takeIf { it in TIMERS } ?: 0
        macroChoice = MacroChoice.entries.getOrElse(c.macro) { MacroChoice.AUTO }
        if (isVideoMode) {
            videoResolution = if (c.uhd) VideoResolution.UHD_4K else VideoResolution.FHD_1080P
            if (c.fps in VideoResolution.UHD_4K.supportedFps) { if (night) nightVideoFps = c.fps else videoFps = c.fps }
            hevcVideoEnabled = c.hdr
            videoSteady = c.steady
        } else {
            nightFar = c.far
        }
        val ratio = if (c.wide) PhotoAspectRatio.RATIO_16_9 else PhotoAspectRatio.RATIO_4_3
        val changes = !isVideoMode && ratio != photoAspectRatio
        if (!isVideoMode) {
            photoAspectRatio = ratio
            portraitPhotoAspectRatio = ratio
        }
        savePreferences()
        return changes
    }

    private fun setPhotoAspectRatio(target: PhotoAspectRatio) {
        if (photoAspectRatio == target) return
        photoAspectRatio = target
        portraitPhotoAspectRatio = target
        savePreferences()
        refreshScreen()
        if (isVideoMode) return
        startCameraTransition()
        syncStage()
        scheduleCameraRebind()
    }

    private fun isRearHighResAvailableOnHardware(): Boolean {
        if (isFrontCamera) return false
        return sensorSupportsHighRes50Mp || resolveUltraHighResTarget(preferUltraHdr = false) != null
    }

    private val frontTargets = HashMap<String, UltraHighResTarget?>()

    /** Tutto il sensore frontale, se il telefono lo lascia usare alle app: sul Pixel 11 Pro XL sarebbero 42 MP. */
    private fun frontFullTarget(): UltraHighResTarget? {
        if (!isFrontCamera) return null
        val key = "${activeBoundCameraId ?: discoveredFrontSensor?.cameraId} ${photoAspectRatio.name}"
        return if (frontTargets.containsKey(key)) frontTargets[key]
        else resolveUltraHighResTarget(preferUltraHdr = false).also { frontTargets[key] = it }
    }

    private fun frontFullMp(): Int = frontFullTarget()?.size?.let { (it.width.toLong() * it.height / 1_000_000.0).roundToInt() } ?: 0

    private fun frontUsualLabel(): String = realPhotoMpLabel()?.substringBefore(',')?.removeSuffix(" MP")?.let { "$it MP" } ?: "Normale"

    /** Vero se c'è una misura più grande di quella normale da offrire nelle impostazioni. */
    private fun highResAvailable(): Boolean = if (isFrontCamera) frontFullTarget() != null else isRearHighResAvailableOnHardware()

    /** Che cosa sta usando la fotocamera adesso, per la diagnostica. */
    private fun sessionSummary(): String {
        if (isVideoMode) {
            val res = when (videoCapture?.selectedQuality) {
                Quality.UHD -> "4K"
                Quality.FHD -> "1080p"
                Quality.HD -> "720p"
                Quality.SD -> "480p"
                else -> videoResolution.shortLabel
            }
            return "${currentVideoSubMode.label} $res ${activeVideoLockedFpsRange?.upper ?: realVideoFps()} fps $activeVideoHdr".trim()
        }
        return "${currentPhotoMode.label} ${realPhotoMpLabel().orEmpty()} ${extensionLabel(activeExtensionMode)}".trim()
    }

    private fun shouldUseHighResPhotoCapture(): Boolean {
        // Davanti la foto normale unisce i pixel del sensore: è più pronta e regge meglio il controluce. La misura piena
        // è una scelta di chi vuole tutto il dettaglio
        if (isFrontCamera) return frontHighRes && frontFullTarget() != null
        if (selectedRearSensor == RearSensorSlot.MACRO) return false
        if (activePixelLensProfile.family == Pixel11DeviceFamily.PIXEL_8A && !isRearHighResAvailableOnHardware()) {
            return false
        }
        return rearHighRes50Mp
    }

    /** Megapixel della foto che verrà salvata davvero, non quelli del catalogo. Null finché il mirino non è agganciato. */
    private fun realPhotoMpLabel(): String? {
        val size = imageCapture?.resolutionInfo?.resolution ?: return null
        val mp = size.width.toLong() * size.height / 1_000_000.0
        return if (mp >= 11.5) "${mp.toInt()} MP" else String.format(Locale.ITALY, "%.1f", mp).removeSuffix(",0") + " MP"
    }

    private fun setRearHighRes50Mp(enable50Mp: Boolean) {
        if (isFrontCamera || activeRecording != null) return
        if (enable50Mp && !isRearHighResAvailableOnHardware()) {
            notice("Questa lente non offre la misura piena alle app")
            return
        }
        if (rearHighRes50Mp == enable50Mp) return
        rearHighRes50Mp = enable50Mp
        savePreferences()
        refreshScreen()
        if (!isVideoMode) bindCameraUseCases(animateTransition = true)
    }

    /** Vero se Ombre è regolato a mano: gli stili hanno la loro tabella, vedi [Look]. */
    private fun isCustomStyleActive(): Boolean = styleShadowsOffset != 0

    private fun hasAnyDockManualOverride(): Boolean =
        manualIso != null || manualShutterNs != null || manualFocusDist != null || evCompensation != 0 || wbModeIndex != 0

    /** Ombre: apre o chiude le zone scure, lasciando fermi i chiari. */
    private fun buildActiveStyleColorMatrix(): ColorMatrix {
        val contrast = (1f - styleShadowsOffset * 0.0028f).coerceIn(0.6f, 1.65f)
        val move = (1f - contrast) * 128f + styleShadowsOffset * 0.92f
        return ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, move,
                0f, contrast, 0f, 0f, move,
                0f, 0f, contrast, 0f, move,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    /** I programmi grafici dei video si preparano una volta sola: rifarli a ogni passaggio Foto/Video allungava l'attesa. */
    private fun videoGraphics(): AppleGradeSurfaceProcessor = videoProcessor ?: AppleGradeSurfaceProcessor().also {
        it.viewfinder.log = viewfinderLog
        it.viewfinder.pace = workPace()
        it.viewfinder.shrink = ::fitViewfinder
        videoProcessor = it
    }

    /** Il mirino dice ad Android quanto lavora, così ha i core veloci quando servono: vedi [WorkPace]. */
    private fun workPace() = WorkPace(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) getSystemService(android.os.PerformanceHintManager::class.java) else null
    )

    private fun releaseActiveVideoGlEffect() {
        isVideoGlEffectActive = false
        activeVideoGlProcessor = null
        lastAppliedRenderMatrixValues = null
    }

    private fun syncVideoGlProcessorUniforms(processor: AppleGradeSurfaceProcessor) {
        val slot = getCurrentActiveLensColorSlot()
        val tuning = lowLightFluidityEngine.resolveTuning(
            slot = slot,
            requestedFps = if (isVideoMode) wantedVideoFps else 60
        )
        val matrix = if (shouldApplyColorPipeline()) buildEffectiveColorMatrix() else null
        processor.updateParameters(
            colorMatrix = matrix,
            lowLightBlend = tuning.lowLightBlend,
            chromaStrength = tuning.chromaDenoiseStrength,
            shadowLift = if (isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT) NIGHT_SHADOW_LIFT else 0f
        )
    }

    private fun getCurrentActiveLensColorSlot(preferConfirmedHardware: Boolean = true): LensColorHarmonizer.LensSlot {
        if (isFrontCamera) return LensColorHarmonizer.LensSlot.FRONT
        if (macroOn) return LensColorHarmonizer.LensSlot.ULTRAWIDE
        if (selectedRearSensor != RearSensorSlot.AUTO) {
            return when (selectedRearSensor) {
                RearSensorSlot.ULTRAWIDE -> LensColorHarmonizer.LensSlot.ULTRAWIDE
                RearSensorSlot.TELEPHOTO -> LensColorHarmonizer.LensSlot.TELEPHOTO
                else -> LensColorHarmonizer.LensSlot.MAIN
            }
        }
        if (preferConfirmedHardware) {
            val physId = lastConfirmedPhysicalId
            val confirmedSlot = if (physId != null) physicalIdToSlot[physId] else null
            if (confirmedSlot != null) {
                return when (confirmedSlot) {
                    RearSensorSlot.ULTRAWIDE -> LensColorHarmonizer.LensSlot.ULTRAWIDE
                    RearSensorSlot.TELEPHOTO -> LensColorHarmonizer.LensSlot.TELEPHOTO
                    else -> LensColorHarmonizer.LensSlot.MAIN
                }
            }
        }
        return when (zoomToOpticalZone(desiredZoomRatio)) {
            0 -> LensColorHarmonizer.LensSlot.ULTRAWIDE
            2 -> LensColorHarmonizer.LensSlot.TELEPHOTO
            else -> LensColorHarmonizer.LensSlot.MAIN
        }
    }

    private fun shouldApplyColorPipeline(forStillPhoto: Boolean = false): Boolean {
        if (isCustomStyleActive()) return true
        if (lensColorHarmonyMode == LensColorHarmonyMode.OFF) return false
        // Sui Pixel in modalità Foto (Stile Originale), l'ISP multi-camera Tensor armonizza già nativamente
        // 0,5x / 1x / 5x: evitiamo setRenderEffect() su PreviewView a ogni cambio lente (zero stalli RenderThread
        // e zero ricompressione JPEG su tutte le lenti!).
        if (forStillPhoto && isPixelDevice()) return false
        val slot = getCurrentActiveLensColorSlot()
        if (forStillPhoto && slot == LensColorHarmonizer.LensSlot.MAIN) return false
        return lensColorHarmonizer.isNonIdentity(slot, includeLowLight = !forStillPhoto)
    }

    private fun buildEffectiveColorMatrix(forStillPhoto: Boolean = false): ColorMatrix {
        val slot = getCurrentActiveLensColorSlot()
        val cm = ColorMatrix()
        if (lensColorHarmonyMode != LensColorHarmonyMode.OFF) {
            val allowLowLight = !forStillPhoto
            if (lensColorHarmonizer.isNonIdentity(slot, includeLowLight = allowLowLight)) {
                cm.postConcat(lensColorHarmonizer.buildLensMatrix(slot, includeLowLight = allowLowLight))
            }
        }
        if (isCustomStyleActive()) {
            cm.postConcat(buildActiveStyleColorMatrix())
        }
        return cm
    }

    /**
     * Passando dalla luce al buio la nostra esposizione ci mette qualche secondo, quella della Fotocamera Pixel meno di uno. Nei filmati il
     * telefono la muove piano apposta; con questo gli si dice che è un mirino, dove corre di più. Spento: va misurato prima di tenerlo, e si
     * farà quando si torna sulla luce nei filmati.
     */
    private val quickLight = false

    /** Nei filmati come nelle foto: a specchio solo se lo si è scelto, o le scritte si leggerebbero al contrario. */
    private fun filmMirror(): Int = if (mirrorSelfies) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else MirrorMode.MIRROR_MODE_OFF

    /** Bit al secondo del filmato. A 10 bit si usa H.265, che a parità di qualità ne chiede meno. */
    private fun getTargetVideoBitrateBps(tenBit: Boolean = false): Int {
        val base = when (videoResolution) {
            VideoResolution.UHD_8K -> 100_000_000
            VideoResolution.UHD_4K -> if (realVideoFps() >= 60) 80_000_000 else 55_000_000
            VideoResolution.FHD_1080P -> if (realVideoFps() >= 60) 28_000_000 else 20_000_000
        }
        return if (tenBit) (base * 0.85f).toInt() else base
    }

    private fun applyLiveStylePreview() {
        val isPhotoPreview = !isVideoMode && !isQuickVideoRebindSession
        val active = shouldApplyColorPipeline(forStillPhoto = isPhotoPreview)
        val slot = getCurrentActiveLensColorSlot()
        lastAppliedColorSlot = slot
        val effectiveMatrix = if (active) buildEffectiveColorMatrix(forStillPhoto = isPhotoPreview) else null
        val nextArr = effectiveMatrix?.array
        val prevArr = lastAppliedRenderMatrixValues
        val matrixChanged = when {
            nextArr == null && prevArr == null -> false
            nextArr == null || prevArr == null -> true
            else -> nextArr.indices.any { abs(nextArr[it] - prevArr[it]) >= 0.012f }
        }
        if (isVideoGlEffectActive) {
            activeVideoGlProcessor?.let { syncVideoGlProcessorUniforms(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                binding.previewView.setRenderEffect(null)
            }
            lastAppliedRenderMatrixValues = nextArr?.copyOf()
        } else if (matrixChanged) {
            lastAppliedRenderMatrixValues = nextArr?.copyOf()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (effectiveMatrix != null) {
                    val fx = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(effectiveMatrix))
                    binding.previewView.setRenderEffect(fx)
                    if (isDualStreamZoomActive) {
                        binding.dualMainTextureView.setRenderEffect(fx)
                    }
                } else {
                    binding.previewView.setRenderEffect(null)
                    binding.dualMainTextureView.setRenderEffect(null)
                }
            }
        }
        // La miniatura oltre 15x sta fuori dal vetro: prende la tinta più vicina allo stile
        val small = ColorMatrix()
        effectiveMatrix?.let { small.postConcat(it) }
        if (currentLook != Look.ORIGINAL) small.postConcat(ColorMatrix(LookMatrix.of(currentLook)))
        binding.zoomMinimapView.styleColorFilter =
            if (effectiveMatrix != null || currentLook != Look.ORIGINAL) ColorMatrixColorFilter(small) else null
    }

    private fun getEffectiveSupportedFpsForCurrentCamera(): List<Int> {
        if (isFrontCamera) {
            return if (currentCameraSupports60Fps()) listOf(30, 60) else listOf(30)
        }
        val base = if (videoResolution == VideoResolution.UHD_8K &&
            activePixelLensProfile.family == Pixel11DeviceFamily.XIAOMI_13T_PRO
        ) {
            listOf(24)
        } else {
            videoResolution.supportedFps
        }
        val reachable = if (!currentRearLensSupports60Fps()) base.filter { it <= 30 } else base
        return if (activeCameraHolds24()) reachable else reachable.filter { it != 24 }.ifEmpty { listOf(30) }
    }

    private fun getRearSensorsSupportingOis(): List<RearSensorSlot> {
        val slots = listOf(RearSensorSlot.ULTRAWIDE, RearSensorSlot.MAIN, RearSensorSlot.TELEPHOTO)
        return slots.filter { slot ->
            discoveredRearSensors[slot]?.supportsOis == true
        }
    }

    private fun applyOpticalStabilizationOption(builder: CaptureRequestOptions.Builder) {
        if (supportsOis) {
            val enableOis = opticalStabilizationEnabled || (isZoomStabilizationActive && !isFrontCamera)
            builder.setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (enableOis) {
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                } else {
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                }
            )
        }
        val recording = isVideoMode || isQuickVideoRebindSession
        if (recording) {
            // La stessa con cui è nata la sessione: cambiarla al volo fermerebbe l'immagine
            steadyMode?.let { builder.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, it) }
            if (quickLight) builder.setCaptureRequestOption(CaptureRequest.CONTROL_CAPTURE_INTENT, CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && supportsPreviewStabilization && !simpleSession) {
            // Oltre 15x l'immagine la tiene ferma la mano; quella della fotocamera serve solo dove il mirino fluido non c'è
            val steadyZoom = isZoomStabilizationActive && zoomFollower == null
            if (!isFrontCamera && steadyZoom) {
                builder.setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                )
            } else if (!isFrontCamera) {
                builder.setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                )
            }
        }
        // Android 14+ Zero-Latency Zoom Override: inietta i cambi zoom in testa alla pipeline Camera2 HAL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && supportsZoomSettingsOverride) {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_SETTINGS_OVERRIDE,
                CameraMetadata.CONTROL_SETTINGS_OVERRIDE_ZOOM
            )
        }

        // Mantiene bloccato il frame rate fluido (60 fps / 30 fps rigidi) sia in Foto che in Video
        // anche dopo tap-to-focus, cambi zoom o cali di luce improvvisi (elimina scatti a 15 fps).
        val isNightPhotoFallback = !isVideoMode && currentPhotoMode == PhotoMode.NIGHT
        val isNightVideo = isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT
        val isNightPhotoOrVideo = isNightPhotoFallback || isNightVideo
        val isManualExposureNow = manualExposureNow() != null
        val lowLightTuning = lowLightFluidityEngine.resolveTuning(
            slot = getCurrentActiveLensColorSlot(),
            requestedFps = if (isVideoMode) wantedVideoFps else 60
        )
        val photoFps = activePhotoPreviewFpsRange
        val videoFpsLocked = activeVideoLockedFpsRange
        if ((isVideoMode || isQuickVideoRebindSession) && !isManualExposureNow && videoFpsLocked != null) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, videoFpsLocked)
        } else if (!isVideoMode && !isQuickVideoRebindSession && activeExtensionMode == ExtensionMode.NONE &&
            !isNightPhotoOrVideo && currentPhotoMode != PhotoMode.LONG_EXPOSURE &&
            !isManualExposureNow && photoFps != null
        ) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, photoFps)
        }

        // Antisfarfallio secondo la rete elettrica del paese (50 Hz in Italia): evita le bande scure sotto le luci di casa
        antiFlickerMode?.let { builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, it) }

        // Pipeline ISP separata tra Video e Foto:
        // - In Video / Magic Capture / Video Rapido: FAST + EDGE_MODE_OFF al buio (zero lag, zero effetto acquerello).
        // - In Foto: NON sovrascriviamo NR/Edge/Tonemap con FAST/OFF via Camera2CameraControl (altrimenti CameraX
        //   li applica anche a ImageCapture.takePicture() degradando nitidezza e gamma dinamica degli scatti!).
        val isVideoLikeSession = isVideoMode || isQuickVideoRebindSession
        if (isVideoLikeSession) {
            if (maxMediaQualityEnabled) {
                builder.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_MODE,
                    CameraMetadata.COLOR_CORRECTION_MODE_FAST
                )
                if (supportsFastAberration) {
                    builder.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                        CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST
                    )
                }
                if (supportsFastShading) {
                    builder.setCaptureRequestOption(
                        CaptureRequest.SHADING_MODE,
                        CameraMetadata.SHADING_MODE_FAST
                    )
                }
                if (supportsFastHotPixel) {
                    builder.setCaptureRequestOption(
                        CaptureRequest.HOT_PIXEL_MODE,
                        CameraMetadata.HOT_PIXEL_MODE_FAST
                    )
                }
                if (supportsFastTonemap) {
                    builder.setCaptureRequestOption(
                        CaptureRequest.TONEMAP_MODE,
                        CameraMetadata.TONEMAP_MODE_FAST
                    )
                }
                if (supportsFastDistortion) {
                    builder.setCaptureRequestOption(
                        CaptureRequest.DISTORTION_CORRECTION_MODE,
                        CameraMetadata.DISTORTION_CORRECTION_MODE_FAST
                    )
                }
            }
            if (supportsFastNoiseReduction) {
                builder.setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CameraMetadata.NOISE_REDUCTION_MODE_FAST
                )
            }
            val videoEdgeMode = when {
                (lowLightTuning.disablePreviewEdge || isNightVideo) && supportsEdgeOff ->
                    CameraMetadata.EDGE_MODE_OFF
                supportsFastEdge -> CameraMetadata.EDGE_MODE_FAST
                else -> null
            }
            if (videoEdgeMode != null) {
                builder.setCaptureRequestOption(CaptureRequest.EDGE_MODE, videoEdgeMode)
            }
        } else if (isNightPhotoFallback && maxMediaQualityEnabled) {
            builder.setCaptureRequestOption(
                CaptureRequest.COLOR_CORRECTION_MODE,
                CameraMetadata.COLOR_CORRECTION_MODE_HIGH_QUALITY
            )
            if (supportsHqAberration) {
                builder.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                    CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
                )
            }
            if (supportsHqShading) {
                builder.setCaptureRequestOption(
                    CaptureRequest.SHADING_MODE,
                    CameraMetadata.SHADING_MODE_HIGH_QUALITY
                )
            }
            if (supportsHqHotPixel) {
                builder.setCaptureRequestOption(
                    CaptureRequest.HOT_PIXEL_MODE,
                    CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY
                )
            }
            if (supportsHqTonemap) {
                builder.setCaptureRequestOption(
                    CaptureRequest.TONEMAP_MODE,
                    CameraMetadata.TONEMAP_MODE_HIGH_QUALITY
                )
            }
            if (supportsHqDistortion) {
                builder.setCaptureRequestOption(
                    CaptureRequest.DISTORTION_CORRECTION_MODE,
                    CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
                )
            }
            if (supportsHqNoiseReduction) {
                builder.setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
                )
            }
            if (supportsHqEdge) {
                builder.setCaptureRequestOption(
                    CaptureRequest.EDGE_MODE,
                    CameraMetadata.EDGE_MODE_HIGH_QUALITY
                )
            }
        }

        // Il bianco si ferma solo un attimo nei cambi di lente. Bloccarlo per tutto un filmato cominciato al buio, come si faceva,
        // lasciava i colori del buio anche dopo aver acceso la luce: il viso diventava azzurro
        if (supportsAwbLock && wbModeIndex == 0) {
            val lockAwbNow = (lensColorHarmonyMode != LensColorHarmonyMode.OFF && isTransientAwbLockActive) ||
                (lensColorHarmonyMode == LensColorHarmonyMode.LOCK_VIDEO_WB && activeRecording != null)
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, lockAwbNow)
        }
    }

    private fun setVideoResolution(targetRes: VideoResolution) {
        if (activeRecording != null) return
        if (targetRes == VideoResolution.UHD_4K && !activeCameraRecords4k()) {
            notice("Questa fotocamera non registra in 4K")
            return
        }
        if (videoResolution == targetRes) return
        // La velocità scelta resta: dove la fotocamera non ci arriva ci pensa [realVideoFps]
        videoResolution = targetRes
        savePreferences()
        refreshScreen()
        if (isVideoMode) bindCameraUseCases(animateTransition = true)
    }

    private fun setVideoFps(targetFps: Int) {
        if (activeRecording != null || wantedVideoFps == targetFps) return
        if (targetFps !in getEffectiveSupportedFpsForCurrentCamera()) {
            notice("Questa fotocamera non arriva a $targetFps immagini al secondo")
            return
        }
        if (currentVideoSubMode == VideoSubMode.NIGHT) nightVideoFps = targetFps else videoFps = targetFps
        savePreferences()
        refreshScreen()
        if (isVideoMode) bindCameraUseCases(animateTransition = true)
    }

    /** Video in HDR a 10 bit: HDR10+ se il telefono lo offre alle app, altrimenti HLG, quello della Fotocamera Pixel. */
    private fun setHevcVideoEnabled(enableHevc: Boolean) {
        if (activeRecording != null || hevcVideoEnabled == enableHevc) return
        activeFacts?.readVideo()
        if (enableHevc && !supportsHevc10Bit) {
            notice("Questa fotocamera non registra in HDR")
            return
        }
        hevcVideoEnabled = enableHevc
        savePreferences()
        refreshScreen()
        if (isVideoMode) bindCameraUseCases(animateTransition = true)
    }

    private fun setFlashModeSetting(target: FlashMode) {
        val hasLamp = camera?.cameraInfo?.hasFlashUnit() == true
        if (target != FlashMode.OFF && !hasLamp && !flashIsScreen()) {
            notice("Questa fotocamera non ha il flash")
            return
        }
        if (isVideoMode && (target == FlashMode.AUTO || target == FlashMode.ON)) {
            return
        }
        flashMode = target
        savePreferences()
        if (isDualStreamZoomActive) {
            applyCamera2ProControls()
        } else {
            camera?.cameraControl?.enableTorch(flashMode == FlashMode.TORCH)
            imageCapture?.setFlashMode(mapImageCaptureFlashMode())
        }
        refreshScreen()
    }

    private fun setTimerSetting(seconds: Int) {
        timerSeconds = seconds
        savePreferences()
        refreshScreen()
    }

    private fun setGridModeSetting(mode: GridMode) {
        gridMode = mode
        savePreferences()
        binding.gridOverlay.showGrid = gridMode.showGrid
        binding.gridOverlay.showLevel = gridMode.showLevel
        refreshScreen()
    }

    // ---- che cosa è successo in questa sessione: serve se l'app si chiude di colpo, e alla diagnostica fatta dopo averla riaperta

    private val steps = java.util.ArrayDeque<String>()
    private var storyKeptMs = 0L
    private val ownStory: () -> String = { appDiary?.let { diaryFile.saveNow(it.take()) }; sessionStory() }

    /** Un passo di chi usa l'app (modalità, fotocamera, registrazione), con l'ora. Solo nell'app di prova. */
    private fun step(what: String) {
        if (!isTrial) return
        appDiary?.note("passo", what)
        synchronized(steps) {
            steps.addLast("${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} $what")
            while (steps.size > 60) steps.removeFirst()
        }
    }

    private fun sessionStory(): String = buildString {
        fun part(name: String, lines: () -> List<String>) {
            val all = try { lines() } catch (_: Throwable) { emptyList() }
            if (all.isNotEmpty()) append(name).append(":\n").append(all.joinToString("") { "    ${it.take(if (name == "Luce nei filmati") 1_400 else 420)}\n" })
        }
        part("Passi") { synchronized(steps) { steps.toList() } }
        part("Ultimi zoom") { zoomFollower?.diary?.lines().orEmpty() }
        part("Ritmo degli zoom") { screenPace?.lines().orEmpty() }
        part("Misure del mirino") { viewfinderLog?.lines().orEmpty() }
        part("Eventi") { shotLog.eventLines() }
        part("Scatti") { shotLog.lines() }
        part("Luce nei filmati") { filmLight?.lines().orEmpty() }
    }

    // ---- il registro: vedi [AppDiary]. Tutto ciò che segue lavora solo nell'app di prova

    private val finger = FingerNotes()

    /** Ogni tocco, dal momento in cui il dito si appoggia a quando si alza: su che cosa, quanto è durato, dove è andato. */
    private fun seeTouch(ev: MotionEvent) {
        val diary = appDiary ?: return
        val x = ev.x / dens
        val y = ev.y / dens
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> finger.down(touchedName(ev.x, ev.y), x, y, ev.eventTime, SystemClock.uptimeMillis() - ev.eventTime)
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> finger.move(
                x, y, ev.pointerCount, if (ev.pointerCount > 1) hypot(ev.getX(0) - ev.getX(1), ev.getY(0) - ev.getY(1)) / dens else 0f
            )
            MotionEvent.ACTION_UP -> diary.note("dito", finger.up(x, y, ev.eventTime, lost = false))
            MotionEvent.ACTION_CANCEL -> diary.note("dito", finger.up(x, y, ev.eventTime, lost = true))
        }
    }

    /** Il nome di ciò che sta sotto al dito: quello che leggerebbe TalkBack, o quello che ha nella schermata. */
    private fun touchedName(x: Float, y: Float): String {
        fun under(view: View, px: Float, py: Float): View? {
            if (view.visibility != View.VISIBLE || view.alpha < 0.05f || view === binding.gridOverlay) return null
            if (view is ViewGroup) for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                val cx = px + view.scrollX - child.x
                val cy = py + view.scrollY - child.y
                if (cx >= 0f && cy >= 0f && cx < child.width && cy < child.height) under(child, cx, cy)?.let { return it }
            }
            return view.takeIf { it.isClickable || !it.contentDescription.isNullOrEmpty() || it === binding.previewView }
        }
        val hit = try { under(binding.rootLayout, x, y) } catch (_: Exception) { null } ?: return "niente"
        if (hit === binding.previewView || hit === binding.focusView) {
            val at = stageNow
            return String.format(
                Locale.US, "immagine al %.0f%% e %.0f%%", ((x / dens - at[0]) / max(1f, at[2] - at[0]) * 100f), ((y / dens - at[1]) / max(1f, at[3] - at[1]) * 100f)
            )
        }
        hit.contentDescription?.toString()?.takeIf { it.isNotEmpty() }?.let { return "\"${it.take(60)}\"" }
        return try { resources.getResourceEntryName(hit.id) } catch (_: Exception) { hit.javaClass.simpleName }
    }

    /** Ogni scelta che si può fare nell'app, com'è adesso. */
    private fun choicesForDiary(): List<AppDiary.Fact> {
        fun on(value: Boolean) = if (value) "sì" else "no"
        val zoom = ZoomScale.label(desiredZoomRatio)
        // Le scelte dei video si leggono solo lì: in Foto costerebbero un'attesa
        val film = if (!isVideoMode) emptyList() else listOf(
            AppDiary.Fact("video", "${if (videoTargetSize().first > 1920) "4K" else "Full HD"} a ${realVideoFps()}"),
            AppDiary.Fact("HDR nei video", if (hevcVideoEnabled) activeVideoHdr.ifEmpty { "chiesto" } else "no"),
            AppDiary.Fact("stabilizzazione", on(videoSteady))
        )
        return film + listOf(
            AppDiary.Fact("modalità", if (isVideoMode) "Video ${currentVideoSubMode.label}" else currentPhotoMode.label),
            AppDiary.Fact("fotocamera", if (isFrontCamera) "davanti" else "dietro"),
            AppDiary.Fact("zoom", zoom, if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning) "si muove" else zoom),
            AppDiary.Fact("formato foto", photoAspectRatio.name.removePrefix("RATIO_").replace('_', ':')),
            AppDiary.Fact("flash", flashMode.name),
            AppDiary.Fact("timer", "$timerSeconds s"),
            AppDiary.Fact("risoluzione piena", on(highResNow())),
            AppDiary.Fact("RAW", on(rawDngEnabled)),
            AppDiary.Fact("Ultra HDR", on(ultraHdrEnabled)),
            AppDiary.Fact("sfocato", portraitBlurLevel.label),
            AppDiary.Fact("Macro", "${macroChoice.name}${if (macroOn) " accesa" else ""}"),
            AppDiary.Fact("fuoco lontano", on(farFocus)),
            AppDiary.Fact("mano", if (handOn) "accesa" else if (handOffered() && isZoomStabilizationActive) "offerta" else "no"),
            AppDiary.Fact("stile", if (isStylesPanelVisible) "scelta aperta su ${currentLook.label}" else currentLook.label),
            AppDiary.Fact("comandi a mano", "ISO ${manualIso ?: "auto"}, tempo ${manualShutterNs?.let { "${it / 1_000} us" } ?: "auto"}, fuoco ${manualFocusDist ?: "auto"}, bianco $wbModeIndex, luce $evCompensation, ombre $styleShadowsOffset"),
            AppDiary.Fact("aperto", when {
                isMorePageVisible -> "Altre impostazioni"
                isSettingsPanelVisible -> "impostazioni"
                isManualVisible -> "controlli manuali"
                isShareDockVisible -> "condivisione"
                else -> "niente"
            }),
            AppDiary.Fact("griglia", gridMode.label),
            AppDiary.Fact("tasti volume", volumeKeyAction.label),
            AppDiary.Fact("Zoom+", on(oneHandZoomEnabled)),
            AppDiary.Fact("selfie a specchio", on(mirrorSelfies)),
            AppDiary.Fact("suono", on(shutterSound)),
            AppDiary.Fact("vibrazione", on(haptics.enabled)),
            AppDiary.Fact("sta", if (isRecordingNow) "registrando" else if (isCapturing) "scattando" else "aspettando")
        )
    }

    private var lightAtMs = 0L

    /** Una volta al secondo: luce, messa a fuoco, lente e bianco. Arriva da un altro filo; si scrive solo ciò che cambia davvero. */
    private fun noteLight(result: CaptureResult) {
        val diary = appDiary ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lightAtMs < 1_000L) return
        lightAtMs = now
        val facts = ArrayList<AppDiary.Fact>()
        val iso = (result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0) * (result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100
        val ms = (result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L) / 1e6
        if (iso > 0 && ms > 0) facts.add(
            AppDiary.Fact("luce", String.format(Locale.US, "ISO %d e %.1f ms", iso, ms), ((ln(iso * ms) / ln(2.0)) * 2.0).roundToInt().toString() + "/" + ((ln(ms) / ln(2.0)) * 2.0).roundToInt())
        )
        result.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { d ->
            facts.add(AppDiary.Fact("a fuoco", if (d < 0.05f) "lontano" else String.format(Locale.US, "%.2f m", 1f / d), (d * 1.5f).roundToInt().toString()))
        }
        result.get(CaptureResult.CONTROL_AF_STATE)?.let { af ->
            facts.add(AppDiary.Fact("messa a fuoco", when (af) {
                CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN, CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> "cerca"
                CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED, CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "trovata"
                CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> "NON trovata"
                else -> "ferma"
            }))
        }
        result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)?.let { facts.add(AppDiary.Fact("lente", it)) }
        result.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { g ->
            facts.add(AppDiary.Fact("bianco", String.format(Locale.US, "rosso x%.2f blu x%.2f", g.red, g.blue), "${(g.red * 5f).roundToInt()}/${(g.blue * 5f).roundToInt()}"))
        }
        (result.get(CaptureResult.SENSOR_FRAME_DURATION) ?: 0L).takeIf { it > 0L }?.let { ns ->
            val fps = (1e9 / ns).roundToInt()
            facts.add(AppDiary.Fact("sensore", "$fps immagini al secondo", (fps / 4).toString()))
        }
        diary.state("fotocamera", facts)
    }

    private var stateSeen: LiveData<CameraState>? = null

    /** Ogni volta che la fotocamera si riapre: com'è fatta la sessione, e come sta la fotocamera da lì in poi. */
    private fun followForDiary(bound: Camera) {
        val diary = appDiary ?: return
        zoomFollower?.diary?.onTrip = { diary.note("zoom", it) }
        diary.note("fotocamera", buildString {
            append("agganciata ").append(if (isFrontCamera) "davanti" else "dietro")
            append(", estensione ").append(extensionLabel(activeExtensionMode))
            append(", mirino ").append(activePreview?.resolutionInfo?.resolution?.toString() ?: "?")
            imageCapture?.resolutionInfo?.resolution?.let { append(", foto ").append(it) }
            if (isVideoMode) append(", filmato ").append(filmAsked())
            append(", mirino ").append(if (isZoomSyncActive || isVideoGlEffectActive) "fluido" else "classico")
            if (simpleSession) append(", SESSIONE SEMPLICE")
        })
        stateSeen?.removeObservers(this)
        stateSeen = bound.cameraInfo.cameraState.also { live ->
            live.observe(this) { now -> diary.note("fotocamera", "${now.type}${now.error?.let { " ERRORE ${it.code}" } ?: ""}") }
        }
    }

    private var filmNotedS = -1L

    /** Mentre si registra, ogni cinque secondi: quanto è lungo, quanto pesa e con che zoom. */
    private fun noteFilm(lastedNs: Long, bytes: Long) {
        val s = lastedNs / 5_000_000_000L
        if (s == filmNotedS) return
        filmNotedS = s
        appDiary?.note("video", String.format(
            Locale.US, "%d s, %.1f MB, zoom %s, ISO %d e %.1f ms", lastedNs / 1_000_000_000L, bytes / 1_048_576.0, ZoomScale.label(desiredZoomRatio), lastAutoIso, lastAutoExposureNs / 1e6
        ))
    }

    private var vitalsAtMs = 0L

    /** Ogni due secondi le righe nuove vanno su file; ogni venti si guarda come sta il telefono. */
    private val keepDiary = object : Runnable {
        override fun run() {
            val diary = appDiary ?: return
            val now = SystemClock.elapsedRealtime()
            if (now - vitalsAtMs > 20_000L) {
                vitalsAtMs = now
                diaryFile.run { diary.state("telefono", CameraDiagnostics.vitals(applicationContext)) }
            }
            diaryFile.run { diaryFile.saveNow(diary.take()) }
            mainHandler.postDelayed(this, 2_000L)
        }
    }

    /** La misura del video che si è chiesta e quella che la fotocamera ha dato. */
    private fun filmAsked(): String = videoCapture?.let { v ->
        val got = try { v.selectedQuality?.let { q -> mapOf(Quality.UHD to "4K", Quality.FHD to "Full HD", Quality.HD to "HD")[q] ?: "altro" } } catch (_: Throwable) { null }
        "scelto ${if (videoTargetSize().first > 1920) "4K" else "Full HD"} a ${realVideoFps()}, avuto ${got ?: "?"}"
    } ?: "-"

    // Rapporto tecnico: cosa espone davvero questo telefono alle app (lenti, estensioni, formati, fps, zoom)
    private fun shareCameraDiagnostics() {
        showStatus("Preparo la diagnostica fotocamera...")
        val follower = zoomFollower
        val session = listOf(
            "Modalità" to (if (isVideoMode) currentVideoSubMode.label else currentPhotoMode.label),
            "Camera agganciata" to "${activeBoundCameraId ?: "?"} (${if (isFrontCamera) "frontale" else "posteriore"})",
            "Profilo riconosciuto" to "${activePixelLensProfile.modelDisplayName} / ${activePixelLensProfile.family.name}",
            "Lenti rilevate" to discoveredRearSensors.values.joinToString { info ->
                "${info.slot.name}=id ${info.physicalId}${if (info.openableCameraId != null) " apribile" else ""} ${info.focal35mmEq}mm ${info.maxMegapixels}MP"
            },
            "Estensione attiva" to extensionLabel(activeExtensionMode),
            "Estensioni CameraX posteriore" to describeExtensions(CameraSelector.DEFAULT_BACK_CAMERA),
            "Estensioni CameraX frontale" to describeExtensions(CameraSelector.DEFAULT_FRONT_CAMERA),
            "Risoluzione foto" to (imageCapture?.resolutionInfo?.resolution?.let { "${it.width}x${it.height}" } ?: "-"),
            "Ultra HDR richiesto/attivo" to "$ultraHdrEnabled / $activePhotoUsingUltraHdr",
            "Immagini al secondo chieste" to ((if (isVideoMode) activeVideoLockedFpsRange else activePhotoPreviewFpsRange)?.toString() ?: "decide il telefono"),
            "Immagini dalla fotocamera" to "${zoomFollower?.frameSize ?: "-"}, mirino disegnato a ${zoomFollower?.drawnSize ?: "-"}",
            "Filmato" to filmAsked(),
            "Lenti chieste in anticipo di" to (zoomFollower?.wakes ?: "-"),
            "Zoom" to String.format(Locale.US, "%.2f (hw %.2f-%.2f)", desiredZoomRatio, minZoomRatio, maxHardwareZoomRatio),
            "Zoom override HAL" to supportsZoomSettingsOverride.toString(),
            "Zoom sincronizzato" to when {
                !zoomSyncEnabled -> "spento"
                zoomSyncFailedThisSession -> "non riuscito, mirino classico"
                follower != null -> String.format(
                    Locale.US, "attivo, ritardo fotocamera %.0f ms, dati %+.0f ms, sensore %.1f fps, %d immagini, lenti cambiate %d (allineate %d)",
                    follower.model.latencyMs(), follower.model.resultDelayMs(), follower.model.measuredFps(),
                    follower.framesRendered, follower.lensChanges, follower.lensAligned
                )
                else -> "in attesa"
            },
            "Confronto immagini" to (follower?.comparisons ?: "-"),
            "Miniatura oltre 15x" to (if (secondCameraMiniature) "seconda ripresa" else "disegnata dal mirino"),
            "Ultimi zoom" to (follower?.diary?.lines()?.takeIf { it.isNotEmpty() }?.joinToString("") { "\n    $it" } ?: "-"),
            "Ritmo dello schermo in tutta la sessione" to (screenPace?.whole() ?: "-"),
            "Ritmo degli zoom" to (screenPace?.lines()?.takeIf { it.isNotEmpty() }?.joinToString("") { "\n    $it" } ?: "-"),
            "Lenti imparate" to (follower?.lensMemory?.save()?.ifEmpty { null } ?: "-"),
            "Luce e colori tra le lenti" to (follower?.lensMemory?.describeTints()?.ifEmpty { null } ?: "ancora nessuna misura"),
            "Bianco del mirino" to (follower?.whiteNote ?: "-"),
            "Tremolio oltre 15x" to (follower?.shake?.takeIf { it.seconds > 0.5 }?.let {
                String.format(Locale.US, "%.0f s: nella fotocamera %.2f%% dello schermo, sullo schermo %.2f%%", it.seconds, it.taken, it.shown)
            } ?: "-"),
            "Grafica" to (follower?.graphics?.ifEmpty { null } ?: "-"),
            "Ritmo del mirino" to (follower?.pace?.let {
                String.format(Locale.US, "%s, di solito %.1f ms per immagine, al massimo %.1f", if (it.active) "comunicato ad Android" else "non comunicato", it.usualMs, it.longestMs)
            } ?: "-"),
            "Sguardi larghi per il riquadro" to (follower?.glances?.toString() ?: "-"),
            "Misure del mirino" to (viewfinderLog?.lines()?.takeIf { it.isNotEmpty() }?.joinToString("") { "\n    $it" } ?: "-"),
            "Ultima esposizione" to String.format(Locale.US, "ISO %d, %.1f ms", lastAutoIso, lastAutoExposureNs / 1_000_000.0),
            "Luce nei filmati" to (filmLight?.lines()?.takeIf { it.isNotEmpty() }?.joinToString("") { "\n    $it" } ?: "-"),
            "Buio stimato (0-1)" to String.format(Locale.US, "%.2f", lowLightFluidityEngine.getLowLightBlend()),
            "Indicatore notte del telefono" to when (nightIndicator) {
                CameraMetadata.EXTENSION_NIGHT_MODE_INDICATOR_ON -> "sì"
                CameraMetadata.EXTENSION_NIGHT_MODE_INDICATOR_OFF -> "no"
                else -> "non disponibile"
            },
            "Fusione multi-scatto" to (if (burstFusionEnabled) "attiva" else "spenta"),
            "Video HDR offerti da questa fotocamera" to (activeFacts?.readVideo()?.ranges?.joinToString()?.ifEmpty { null } ?: "nessuno"),
            "Video HDR scelto/attivo" to "$hevcVideoEnabled / ${activeVideoHdr.ifEmpty { "no" }}",
            "Frontale, misura piena" to (discoveredFrontSensor?.cameraId?.let { id ->
                rawCaptureHelper.probeHighResJpegSpec(id, preferWide16x9 = false)?.size?.let { "${it.width}x${it.height}" }
            } ?: "non offerta alle app"),
            "Vetro" to when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> "semplice"
                GlassShaders.plateWorks && GlassShaders.styleWorks -> "completo"
                else -> "semplice, programma grafico rifiutato"
            },
            "Schermo" to String.format(Locale.US, "%.0f x %.0f dp, alto %.0f, basso %.0f", binding.rootLayout.width / dens, binding.rootLayout.height / dens, insetTopPx / dens, insetBottomPx / dens),
            "Ultimo messaggio" to lastStatus,
            "Memoria app" to "${Runtime.getRuntime().maxMemory() / 1_048_576} MB"
        ) + CameraDiagnostics.describePhone(this) + listOf(
            "Fine sessione" to SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        ) + shotLog.eventLines().map { "Evento" to it } +
            shotLog.lines().mapIndexed { i, line -> "Scatto ${i + 1}" to line }
        val rear = if (!isFrontCamera) activeBoundCameraId else null
        runPhotoJob {
            val uri = try {
                appDiary?.let { diaryFile.saveNow(it.take()) }
                val report = CameraDiagnostics.buildReport(this, session) + "\n== Registro di tutto ciò che è successo ==\n" + diaryFile.read()
                if (rear != null && CameraFacts.nightTakesFocus(this, rear)) runOnUiThread {
                    nightTakesFocus = true
                    getSharedPreferences("gcampro_prefs", Context.MODE_PRIVATE).edit().putString("night_focus", Build.FINGERPRINT).apply()
                }
                CameraDiagnostics.saveToDownloads(this, report)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (uri == null) {
                    notice("Diagnostica non riuscita")
                } else {
                    notice("Diagnostica salvata in Download/GcamPro")
                    try {
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivity(Intent.createChooser(send, "Condividi diagnostica"))
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun extensionLabel(mode: Int): String = when (mode) {
        ExtensionMode.NIGHT -> "NOTTURNA"
        ExtensionMode.AUTO -> "AUTO"
        ExtensionMode.HDR -> "HDR"
        else -> "nessuna"
    }

    private fun describeExtensions(selector: CameraSelector): String {
        val ext = extensionsManager ?: return "gestore non disponibile"
        val modes = listOf(ExtensionMode.AUTO, ExtensionMode.HDR, ExtensionMode.NIGHT)
        return modes.joinToString { mode ->
            val available = try {
                ext.isExtensionAvailable(selector, mode)
            } catch (_: Exception) {
                false
            }
            "${extensionLabel(mode)}=${if (available) "sì" else "no"}"
        }
    }

    private fun isNightModeActive(): Boolean =
        if (isVideoMode) currentVideoSubMode == VideoSubMode.NIGHT else currentPhotoMode == PhotoMode.NIGHT

    /** Il comando Notturna del dock segue la modalità attiva; se è spento resta spento. */
    private fun syncNightQuickMode() {
        if (isNightModeActive()) {
            nightSightQuickMode = NightSightQuickMode.ON
        } else if (nightSightQuickMode == NightSightQuickMode.ON) {
            nightSightQuickMode = NightSightQuickMode.AUTO
        }
    }

    private fun getValidShutterValues(): List<Long> {
        return shutterValuesNs.filter { it in exposureTimeRange.lower..exposureTimeRange.upper }
    }

    /** Il flash misura da solo la scena: con ISO, tempo o posa lunga decisi a mano resta spento. */
    private fun flashAllowed(): Boolean = manualExposureNow() == null && currentPhotoMode != PhotoMode.LONG_EXPOSURE

    private fun mapImageCaptureFlashMode(): Int = if (!flashAllowed() || flashIsScreen()) ImageCapture.FLASH_MODE_OFF else when (flashMode) {
        FlashMode.OFF, FlashMode.TORCH -> ImageCapture.FLASH_MODE_OFF
        FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
    }

    // ---- flash davanti: lo schermo bianco alla massima luce, per l'attimo dello scatto

    private var screenLit = false
    private val dimScreenRunnable = Runnable { dimScreen() }

    /** Quasi nessun telefono ha una lampada davanti: lì il flash è lo schermo. */
    private fun flashIsScreen(): Boolean = isFrontCamera && (ignoreFrontLamp || camera?.cameraInfo?.hasFlashUnit() != true)

    /** La scrive solo il collaudo: i telefoni emulati hanno una lampada finta anche davanti. */
    private var ignoreFrontLamp = false

    private fun screenFlashWanted(): Boolean = !isVideoMode && flashIsScreen() && flashAllowed() &&
        (flashMode == FlashMode.ON || (flashMode == FlashMode.AUTO && currentPhotoMode != PhotoMode.NIGHT && isVeryDark()))

    private fun lightScreen() {
        screenLit = true
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        val light = binding.screenFlash
        light.animate().cancel()
        light.alpha = 1f
        light.visibility = View.VISIBLE
        mainHandler.removeCallbacks(dimScreenRunnable)
        // Se lo scatto si perde per strada lo schermo non deve restare bianco
        mainHandler.postDelayed(dimScreenRunnable, 6000L)
    }

    private fun dimScreen() {
        mainHandler.removeCallbacks(dimScreenRunnable)
        if (!screenLit) return
        screenLit = false
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        val light = binding.screenFlash
        light.animate().cancel()
        light.animate().alpha(0f).setDuration(180L).setInterpolator(iosInterpolator).withEndAction { if (!screenLit) light.visibility = View.GONE }.start()
    }

    private fun formatShutter(ns: Long): String {
        val seconds = ns / 1_000_000_000.0
        return if (seconds >= 0.5) {
            String.format(Locale.US, "%.1fs", seconds)
        } else {
            val denom = (1.0 / seconds).roundToInt().coerceAtLeast(1)
            "1/${denom}s"
        }
    }

    private fun registerMediaStoreObserver() {
        if (mediaStoreObserverRegistered) return
        try {
            contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaStoreObserver
            )
            contentResolver.registerContentObserver(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaStoreObserver
            )
            mediaStoreObserverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterMediaStoreObserver() {
        mainHandler.removeCallbacks(refreshGalleryDebouncedRunnable)
        if (!mediaStoreObserverRegistered) return
        try {
            contentResolver.unregisterContentObserver(mediaStoreObserver)
        } catch (_: Exception) {
        }
        mediaStoreObserverRegistered = false
    }

    private fun isMediaUriValidAndNotTrashed(uri: Uri): Boolean {
        return try {
            val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED)
            } else {
                arrayOf(MediaStore.MediaColumns._ID)
            }
            val existsInStore = contentResolver.query(uri, cols, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val trashedIdx = cursor.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
                    if (trashedIdx >= 0 && cursor.getInt(trashedIdx) == 1) {
                        return@use false
                    }
                }
                true
            } ?: false
            if (!existsInStore) return false
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun queryLatestValidAppMedia(): Pair<Uri, String>? {
        var bestUri: Uri? = null
        var bestMime = "image/jpeg"
        var bestDate = -1L

        fun scanCollection(collectionUri: Uri, defaultMime: String) {
            val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.MediaColumns.IS_TRASHED,
                    MediaStore.MediaColumns.IS_PENDING
                )
            } else {
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.MediaColumns.IS_PENDING
                )
            }
            try {
                contentResolver.query(
                    collectionUri,
                    cols,
                    null,
                    null,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val dateIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                    val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                    val trashedIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        cursor.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
                    } else -1
                    val pendingIdx = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)

                    var checked = 0
                    while (cursor.moveToNext() && checked < 6) {
                        if (trashedIdx >= 0 && cursor.getInt(trashedIdx) == 1) continue
                        if (pendingIdx >= 0 && cursor.getInt(pendingIdx) == 1) continue
                        if (idIdx < 0) break
                        val id = cursor.getLong(idIdx)
                        val candidateUri = ContentUris.withAppendedId(collectionUri, id)
                        checked++
                        if (!isMediaUriValidAndNotTrashed(candidateUri)) continue
                        val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                        if (date >= bestDate) {
                            bestDate = date
                            bestUri = candidateUri
                            bestMime = (if (mimeIdx >= 0) cursor.getString(mimeIdx) else null) ?: defaultMime
                        }
                        break
                    }
                }
            } catch (_: Exception) {
            }
        }

        scanCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/jpeg")
        scanCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video/mp4")
        return bestUri?.let { it to bestMime }
    }

    private fun clearGalleryThumbnailAndResetUi() {
        lastSavedUri = null
        lastSavedMimeType = "image/jpeg"
        binding.ivLastPhoto.setImageDrawable(null)
        binding.ivVideoThumbBadge.visibility = View.GONE
        setQuickShareDockVisible(false)
        refreshScreen()
    }

    private fun verifyOrRefreshLastSavedMedia() {
        // Niente da mostrare finora: magari all'apertura l'archivio non era ancora pronto, come appena acceso il telefono
        val currentUri = lastSavedUri ?: run { findLastPhoto(); return }
        runGalleryJob {
            if (isMediaUriValidAndNotTrashed(currentUri)) return@runGalleryJob
            val fallback = queryLatestValidAppMedia()
            runOnUiThread {
                if (lastSavedUri != currentUri) return@runOnUiThread
                if (fallback != null) {
                    val (nextUri, nextMime) = fallback
                    lastSavedUri = nextUri
                    lastSavedMimeType = nextMime
                    setQuickShareDockVisible(false)
                    refreshScreen()
                    if (nextMime.startsWith("video/")) {
                        loadVideoThumbnail(nextUri)
                    } else {
                        loadPhotoThumbnail(nextUri)
                    }
                } else {
                    clearGalleryThumbnailAndResetUi()
                }
            }
        }
    }

}
