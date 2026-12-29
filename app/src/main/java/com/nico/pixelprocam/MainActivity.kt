package com.nico.pixelprocam

import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.database.ContentObserver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Gainmap
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.TransitionDrawable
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
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.transition.AutoTransition
import android.transition.ChangeBounds
import android.transition.ChangeImageTransform
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.util.Log
import android.util.Range
import android.util.Size
import android.util.TypedValue
import android.view.Choreographer
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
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
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.util.Consumer
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import com.nico.pixelprocam.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.ln
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class MainActivity : AppCompatActivity(), SensorEventListener {

    private companion object {
        /** Cambio di modalità: in quanto tempo il mirino si copre, e quando si riapre la fotocamera. */
        const val MODE_FADE_MS = 170L
        const val REOPEN_DELAY_MS = 230L
        /** Comparsa e scomparsa dei comandi sopra la barra zoom (Sfocato, Luce Notte). */
        const val CONTROLS_FADE_MS = 200L
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var haptics: HapticHelper
    private lateinit var rawCaptureHelper: RawCaptureHelper

    private var sensorManager: SensorManager? = null
    private var rotationVectorSensor: Sensor? = null
    private var accelerometer: Sensor? = null
    private val rotationMatrix = FloatArray(9)
    private var smoothedRollDeg: Float = 0f
    private var wasLevelAligned: Boolean = false

    // Stato orientamento e WindowInsets per layout verticale + orizzontale
    private var isLandscapeUi: Boolean = false
    private var insetLeftPx: Int = 0
    private var insetTopPx: Int = 0
    private var insetRightPx: Int = 0
    private var insetBottomPx: Int = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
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
        MACRO("Macro"),
        LONG_EXPOSURE("Lunga esp."),
        HDR("HDR+"),
        PRO("Pro")
    }

    private enum class VideoSubMode(val label: String) {
        STANDARD("Video"),
        NIGHT("Video Notturno"),
        MACRO("Macro"),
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

    private enum class ActiveLensPill {
        Z05, Z1, Z2, Z5, Z10, Z120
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
        GRID_AND_LEVEL("Griglia: Sì", true, true),
        LEVEL_ONLY("Livella: Sì", false, true),
        OFF("Griglia: No", false, false)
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

    private enum class ProTab { ISO, SHUTTER, FOCUS, EV, WB }

    private enum class VolumeKeyAction(val label: String, val subtitle: String) {
        SHUTTER("Scatto", "Premi Volume + o - per scattare / registrare"),
        ZOOM("Zoom", "Volume + ingrandisce, Volume - riduce"),
        VOLUME("Volume", "Regola il volume di sistema")
    }

    private enum class PhotoStyle(
        val label: String,
        val subtitle: String,
        val saturation: Float,
        val contrast: Float,
        val warmth: Float,
        val tint: Float,
        val lift: Float,
        val isMonochrome: Boolean = false
    ) {
        ORIGINAL("Originale", "Naturale Pixel", 1.0f, 1.0f, 0.0f, 0.0f, 0.0f),
        VIVID("Vivido", "Colori brillanti e ricchi", 1.28f, 1.08f, 0.04f, 0.0f, 0.0f),
        WARM("Caldo", "Toni dorati e avvolgenti", 1.08f, 1.03f, 0.24f, 0.03f, 3.0f),
        COOL("Freddo", "Toni nitidi e bluastri", 1.03f, 1.05f, -0.24f, -0.02f, 0.0f),
        CONTRAST("Contrasto", "Neri profondi e incisivi", 1.06f, 1.24f, 0.0f, 0.0f, -7.0f),
        CINEMA("Cinema", "Look cinematografico bilanciato", 0.94f, 1.15f, 0.11f, -0.06f, 5.0f),
        FILM("Pellicola", "Morbido analogico caldo", 0.90f, 0.94f, 0.16f, 0.04f, 14.0f),
        BW("B&N", "Bianco e nero classico", 0.0f, 1.12f, 0.0f, 0.0f, 2.0f, isMonochrome = true),
        BW_DRAMATIC("B&N Pro", "Monocromatico ad alto contrasto", 0.0f, 1.36f, 0.0f, 0.0f, -10.0f, isMonochrome = true)
    }

    private enum class StyleTab(val label: String) {
        BRIGHTNESS("Luce"),
        CONTRAST("Contrasto"),
        SATURATION("Colore"),
        WARMTH("Calore")
    }

    private enum class DockTool {
        STYLES,
        NIGHT_SIGHT,
        SHADOWS,
        EXPOSURE,
        WB,
        FOCUS,
        SHUTTER,
        ISO
    }

    private enum class NightSightQuickMode {
        OFF,
        AUTO,
        ON
    }

    private enum class MagicAutoShotsLevel(val maxShots: Int, val minIntervalMs: Long, val label: String) {
        MANUAL(0, 0L, "Solo scatto manuale"),
        AUTO(6, 2400L, "Auto • Cattura fino a 6 momenti migliori"),
        MAX(10, 1500L, "Max • Cattura fino a 10 momenti migliori")
    }

    private enum class AppLaunchMode(val label: String) {
        PHOTO("Apre l'app direttamente in modalità Foto"),
        VIDEO("Apre l'app direttamente in modalità Video"),
        MAGIC_CAPTURE("Apre l'app direttamente in Magic Capture")
    }

    private enum class LensColorHarmonyMode(val label: String, val subtitle: String) {
        OFF("No", "Colore nativo separato per ogni lente"),
        AUTO("Auto", "Uniforma UW / 1x / 5x / Front + ponte WB"),
        LOCK_VIDEO_WB("Blocco WB", "Uniforma lenti + blocco WB continuo in Video")
    }

    private enum class CameraTransitionStyle {
        NONE,
        /** Ogni cambio di modalità o di impostazione che riapre la fotocamera: sempre la stessa dissolvenza. */
        MODE_CHANGE,
        FLIP_TO_FRONT,
        FLIP_TO_REAR,
        ROTATION_MORPH
    }

    private var isVideoMode: Boolean = false
    private var currentPhotoMode: PhotoMode = PhotoMode.STANDARD
    /** Notturna o Macro, se la si è lasciata passando alla frontale: vedi [carryPhotoModeAcross]. */
    private var rearModeToRestore: PhotoMode? = null
    private var addMeStep: Int = 1 // 1 = scatta gruppo, 2 = allinea sfondo e scatta 2° foto
    private var addMeFirstShotFile: File? = null
    private var addMeFirstShotRollDeg: Float = 0f
    private var addMeFirstShotDigitalCrop: Float = 1.0f
    private var addMeTargetSide: AddMeOverlayView.TargetSide = AddMeOverlayView.TargetSide.AUTO
    private var addMeSplitFraction: Float = 0.50f
    private var addMeGhostAlphaLevel: Int = 0 // 0 = 44%, 1 = 68%, 2 = 0%
    private var isDraggingAddMeSplit: Boolean = false
    private var wasAddMeRollAligned: Boolean = false
    private var currentVideoSubMode: VideoSubMode = VideoSubMode.STANDARD
    private var gridMode: GridMode = GridMode.OFF
    private var flashMode: FlashMode = FlashMode.OFF
    private var volumeKeyAction: VolumeKeyAction = VolumeKeyAction.SHUTTER
    private var selectedProTab: ProTab = ProTab.ISO
    private var selectedPhotoStyle: PhotoStyle = PhotoStyle.ORIGINAL
    private var selectedStyleTab: StyleTab = StyleTab.BRIGHTNESS
    private var isStylesPanelVisible: Boolean = false
    private var styleBrightnessOffset: Int = 0
    private var styleShadowsOffset: Int = 0
    private var styleContrastOffset: Int = 0
    private var styleSaturationOffset: Int = 0
    private var styleWarmthOffset: Int = 0
    private var lastStyleSeekHapticProgress: Int = 50
    private var selectedDockTool: DockTool = DockTool.STYLES
    private var isDockControlExpanded: Boolean = false
    private var isInStylesSubDock: Boolean = true
    private var activeStyleTuneTab: StyleTab? = null
    private var isStylesPresetStripOpen: Boolean = false
    private var nightSightQuickMode: NightSightQuickMode = NightSightQuickMode.AUTO
    // Notturna automatica: in Foto, al buio, lo scatto passa da solo per l'estensione Night Sight e poi torna indietro
    private var autoNightShotActive: Boolean = false
    private var autoNightStartedMs: Long = 0L
    private var lastDockSeekHapticProgress: Int = -1

    // Suite completa Magic Capture (Pixel 11 / 11 Pro / 11 Pro XL)
    private val magicCaptureEngine = MagicCaptureEngine()
    private var isMagicCaptureMode: Boolean = false
    private var isMagicPanelVisible: Boolean = false
    private var magicVideoBoostEnabled: Boolean = false
    private var magicProStableEnabled: Boolean = true
    private var magicAutoShotsLevel: MagicAutoShotsLevel = MagicAutoShotsLevel.AUTO
    private var magicAutoEditEnabled: Boolean = true
    private var magicLimit2MinEnabled: Boolean = true
    private var appLaunchMode: AppLaunchMode = AppLaunchMode.PHOTO
    private var magicAutoShotCount: Int = 0
    private var magicManualShotCount: Int = 0
    @Volatile private var isMagicStillCapturing: Boolean = false
    private var magicCountdownWarned: Boolean = false
    private var magicImageCaptureAvailable: Boolean = false
    private var lastMagicVideoUri: Uri? = null
    private var lastMagicVideoDurationMs: Long = 0L
    private var magicFramePreviewSeq: Int = 0

    private var videoResolution: VideoResolution = VideoResolution.UHD_4K
    private var videoFps: Int = 60
    private var hevcVideoEnabled: Boolean = false
    private val supportsHevc10Bit: Boolean get() = activeFacts?.video?.hlg10 == true
    private var activeVideoUsingHevc: Boolean = false
    private var portraitPhotoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
    private var landscapePhotoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
    private var photoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
    private var oneHandZoomEnabled: Boolean = true
    private var rawDngEnabled: Boolean = false
    private var currentSensorSupportsRaw: Boolean = false
    private var activeBoundCameraId: String? = null
    private var nightVideoEvBoostSteps: Int = 3
    private var nightVideoAdaptiveLightFps: Boolean = true
    private var isFrontCamera: Boolean = false
    private var activeExtensionMode: Int = ExtensionMode.NONE
    private var ultraHdrEnabled: Boolean = false
    private var supportsUltraHdr: Boolean = false
    private var activePhotoUsingUltraHdr: Boolean = false
    private var supportsMaxResUltraHdr: Boolean = false
    private var pixelShadowBoostEnabled: Boolean = false
    private val portraitBokehEngine by lazy { PortraitBokehEngine() }
    private var portraitBlurLevel: PortraitBokehEngine.BlurLevel = PortraitBokehEngine.BlurLevel.AUTO
    @Volatile private var lastPortraitFocusNormX: Float = 0.5f
    @Volatile private var lastPortraitFocusNormY: Float = 0.46f
    @Volatile private var lastPortraitFocusTimeMs: Long = 0L
    private var isAfAeLocked: Boolean = false
    private var continuousAutoFocusEnabled: Boolean = true
    private var isSettingsPanelVisible: Boolean = false
    private var actualCaptureResolutionText: String = ""
    private var sensorSupportsHighRes50Mp: Boolean = false
    private var rearHighRes50Mp: Boolean = false
    private var smart50MpLowLightHdrPlus: Boolean = false
    @Volatile private var activeSensorHudTag: String = "1x"

    // Gestione completa dei 3 sensori posteriori del Pixel (Ultra-wide 0.5x, Principale 1x, Tele 5x)
    private var selectedRearSensor: RearSensorSlot = RearSensorSlot.AUTO
    private val discoveredRearSensors = mutableMapOf<RearSensorSlot, RearSensorInfo>()
    private val physicalIdToSlot = mutableMapOf<String, RearSensorSlot>()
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
    private var maxHardwareZoomRatio: Float = 30.0f
    private val maxContinuousZoom: Float = 120.0f
    private var desiredZoomRatio: Float = 1.0f
    private var currentDigitalExtraScale: Float = 1.0f
    private var lastOpticalLensZone: Int = 1 // 0 = UW (<0.98), 1 = Main (0.98..4.95), 2 = Tele (>=4.95)
    private var lastMicroFadeMs: Long = 0L

    private var isoRange: Range<Int> = Range(50, 3200)
    private var exposureTimeRange: Range<Long> = Range(100_000L, 1_000_000_000L)
    private var minFocusDistance: Float = 0f
    private var evRange: Range<Int> = Range(-12, 12)
    private var evStep: Float = 1f / 3f
    private var supportsOis: Boolean = false
    private var supportsPreviewStabilization: Boolean = false
    private var supportsZoomSettingsOverride: Boolean = false
    @Volatile private var activePhotoPreviewFpsRange: Range<Int>? = null
    private val photoLensBestFpsCache = mutableMapOf<String, Range<Int>>()
    @Volatile private var fpsProbeLensKey: String? = null
    @Volatile private var fpsProbeTierIndex: Int = 0
    @Volatile private var fpsProbeLadder: List<Range<Int>> = emptyList()
    @Volatile private var fpsProbeWarmupFrames: Int = 0
    @Volatile private var fpsProbeSampleCount: Int = 0
    @Volatile private var fpsProbeFrameMsSum: Float = 0f
    @Volatile private var fpsProbeReportedLowHits: Int = 0
    @Volatile private var fpsProbeLockedForKey: Boolean = false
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
    private var lastLensUiActiveStateKey: Int = Int.MIN_VALUE
    private var lastFrontWidePillState: Boolean? = null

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
    private val iosRotationInterpolator: Interpolator = IosSpringInterpolator(damping = 0.96f, angularFreq = 5.4f)
    private var lensNumbersRotationAnimator: ValueAnimator? = null
    private var currentLensTextRotationDeg: Float = 0f
    private var lastDisplayRotation: Int = Surface.ROTATION_0
    // Molla tattile iOS (tasti, otturatore, pillole attive — micro-rimbalzo organico ~1.8%)
    private val iosSpringTactile: Interpolator = IosSpringInterpolator(damping = 0.78f, angularFreq = 8.2f)
    // Molla unificata per pannelli Impostazioni & Stili (apertura elastica fluida con micro-rimbalzo morbido identico)
    private val panelSpringInterpolator: Interpolator = IosSpringInterpolator(damping = 0.84f, angularFreq = 7.8f)
    // Molla criticamente smorzata (zoom ottico e cambi fotocamera — zero overshoot, coda setosa)
    private val smoothZoomInterpolator: Interpolator = IosSpringInterpolator(damping = 1.00f, angularFreq = 7.8f)
    // Curve morbide di dissolvenza e uscita stile iPhone
    private val iosPressInInterpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1.0f)
    private val iosExitInterpolator = PathInterpolator(0.32f, 0.0f, 0.67f, 0.0f)
    private val gcamEmphasizedInterpolator: Interpolator = iosInterpolator
    private val gcamFlipOutInterpolator = PathInterpolator(0.38f, 0.0f, 0.82f, 0.28f)
    private val gcamFlipInInterpolator: Interpolator = iosInterpolator
    private val shutterOvershootInterpolator: Interpolator = iosSpringTactile
    private var currentFrontHwZoom: Float = -1f
    private var lastFrontZoomDispatchMs: Long = 0L
    private var lastRearZoomDispatchMs: Long = 0L
    private var lastSentRearHwZoom: Float = -1f
    // Mirino PiP + Stabilizzazione dello zoom >= 15x stile Google Camera
    private var isZoomMinimapVisible: Boolean = false
    private var isZoomMinimapExpanded: Boolean = false
    private var isZoomStabilizationActive: Boolean = false
    private var isZoomStabilizationLocked: Boolean = false
    private val zoomStabRefLook = FloatArray(3) { if (it == 2) -1f else 0f }
    private val zoomStabRefRight = FloatArray(3) { if (it == 0) 1f else 0f }
    private val zoomStabRefUp = FloatArray(3) { if (it == 1) 1f else 0f }
    private var hasZoomStabRefOrientation: Boolean = false
    private var zoomStabOffsetPxX: Float = 0f
    private var zoomStabOffsetPxY: Float = 0f
    private var isSensorHighRate: Boolean = false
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
    /** Attesa della prima immagine ampia, quando la fotocamera parte con uno zoom oltre 15x: vedi [sendZoomAfterStart]. */
    private var wideLook: Runnable? = null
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
    @Volatile private var lastAfState: Int = CaptureResult.CONTROL_AF_STATE_INACTIVE
    @Volatile private var lastAeState: Int = CaptureResult.CONTROL_AE_STATE_INACTIVE
    @Volatile private var lastTelemetryMs: Long = 0L
    /** Quando è arrivato il primo dato della fotocamera dopo l'aggancio. */
    @Volatile private var firstTelemetryMs: Long = 0L
    // Android 16: il telefono dice da solo se per questa scena conviene la notturna (0 = non lo sa)
    @Volatile private var nightIndicator: Int = 0
    private var nearLimitSinceMs: Long = 0L
    private var lastMacroHintMs: Long = 0L
    private var macroHintUntilMs: Long = 0L
    @Volatile private var isDualStreamZoomActive: Boolean = false
    @Volatile private var dualStreamUnsupportedOnDevice: Boolean = false
    private var isDualStreamVideoRecording: Boolean = false
    private var dualVideoRecStartMs: Long = 0L
    private var dualStreamPendingEnterRunnable: Runnable? = null
    private var dualStreamPendingPhotoExtraCrop: Float = 1.0f
    private var dualStreamPendingPhotoStyleMatrix: ColorMatrix? = null
    private var prevSensorLookX: Float = 0f
    private var prevSensorLookY: Float = 0f
    private var prevSensorLookZ: Float = -1f
    private var prevSensorTsNs: Long = 0L
    private var smoothedAngVelDegPerSec: Float = 0f
    private val pillActiveState = java.util.WeakHashMap<TextView, Boolean>()
    private var lastHapticLensBucket: Int = 1
    /** Il mirino è coperto in attesa della fotocamera nuova: lo scopre [revealRunnable]. */
    private var waitingForReveal: Boolean = false
    private var transitionStartedMs: Long = 0L
    private var transitionMinReadyMs: Long = 0L
    private var activeTransitionStyle: CameraTransitionStyle = CameraTransitionStyle.NONE
    private var pendingRebindRunnable: Runnable? = null
    // Immagini della fotocamera nuova arrivate davvero sullo schermo, vedi [viewfinderIsLive]
    private var textureBeforeBind: TextureView? = null
    private var boundAtMs: Long = 0L
    private var liveImages: Int = 0
    private var liveTs: Long = 0L
    private var liveSinceMs: Long = 0L
    /** Ingrandimento con cui parte la copertura del mirino: 1, salvo oltre lo zoom massimo con il mirino classico. */
    private var coverScale: Float = 1f
    private var pendingCenterModePillRunnable: Runnable? = null
    private var lastUiVideoMode: Boolean = false
    private var isZoomWheelVisible: Boolean = false
    private var isLensHoldSliderActive: Boolean = false
    private var lensHoldSliderMoved: Boolean = false
    private var lensTouchDownRawX: Float = 0f
    private var lensTouchDownRawY: Float = 0f
    private var lensTouchLastRawX: Float = 0f
    private var lensTouchLastRawY: Float = 0f
    private var lensHoldLastTickBucket: Int = -1
    private var activeLensTouchView: View? = null
    private var isOneHandZoomDragging: Boolean = false
    private var oneHandZoomMoved: Boolean = false
    private var oneHandZoomStartRawY: Float = 0f
    private var oneHandZoomLastRawY: Float = 0f
    private var oneHandZoomLastTickBucket: Int = -1

    // Video Rapido da modalità Foto (QuickTake: tieni premuto -> registra + scorri in avanti per zoom + lucchetto)
    @Volatile private var isQuickVideoRecording: Boolean = false
    @Volatile private var isQuickVideoLocked: Boolean = false
    @Volatile private var isQuickVideoRebindSession: Boolean = false
    @Volatile private var pendingStartQuickVideoAfterBind: Boolean = false
    @Volatile private var quickVideoPendingStopOnStart: Boolean = false
    @Volatile private var quickVideoPrebound: Boolean = false
    private var quickHoldFingerDown: Boolean = false
    private var quickHoldTriggered: Boolean = false
    private var quickHoldStartRawX: Float = 0f
    private var quickHoldStartRawY: Float = 0f
    private var quickHoldCurrentRawX: Float = 0f
    private var quickHoldCurrentRawY: Float = 0f
    private var quickHoldLastZoomAxis: Float = 0f
    private var quickHoldLastLateralAxis: Float = 0f
    private var quickHoldZoomEngaged: Boolean = false
    private var quickHoldLastTickBucket: Int = -1
    private val quickLockHitRect = Rect()

    private val hideZoomBadgeRunnable = Runnable {
        binding.tvZoomBadge.animate()
            .alpha(0f)
            .scaleX(0.94f)
            .scaleY(0.94f)
            .setDuration(260L)
            .setInterpolator(iosPressInInterpolator)
            .withEndAction {
                binding.tvZoomBadge.visibility = View.GONE
                binding.tvZoomBadge.scaleX = 1f
                binding.tvZoomBadge.scaleY = 1f
            }.start()
    }
    private val hideZoomWheelRunnable = Runnable { setZoomWheelVisible(false) }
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
            val secs = ((SystemClock.elapsedRealtime() - dualVideoRecStartMs) / 1000L).coerceAtLeast(0L)
            val mm = secs / 60
            val ss = secs % 60
            binding.tvRecTimer.text = String.format(Locale.US, "REG %02d:%02d", mm, ss)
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
    private val lensHoldActivateRunnable = Runnable {
        val targetView = activeLensTouchView ?: return@Runnable
        activateLensHoldSlider(targetView)
    }
    private val quickVideoLongPressRunnable = Runnable {
        if (!quickHoldFingerDown || isVideoMode || isMagicCaptureMode || isCapturing ||
            activeRecording != null || isDualStreamVideoRecording
        ) {
            return@Runnable
        }
        quickHoldTriggered = true
        quickHoldZoomEngaged = false
        quickHoldStartRawX = quickHoldCurrentRawX
        quickHoldStartRawY = quickHoldCurrentRawY
        quickHoldLastZoomAxis = if (isLandscapeUi) quickHoldCurrentRawX else quickHoldCurrentRawY
        quickHoldLastLateralAxis = if (isLandscapeUi) quickHoldCurrentRawY else quickHoldCurrentRawX
        quickHoldLastTickBucket = (ln(desiredZoomRatio.coerceAtLeast(0.5f).toDouble()) / 0.085).roundToInt()
        startQuickVideoFromHold()
    }
    private val hideQuickLockAfterLockRunnable = Runnable {
        hideQuickVideoLockPill(animate = true)
    }
    private var quickTimerBlinkVisible: Boolean = true
    private val quickTimerBlinkRunnable = object : Runnable {
        override fun run() {
            if (!isQuickVideoRecording || binding.quickVideoTimerPill.visibility != View.VISIBLE) return
            quickTimerBlinkVisible = !quickTimerBlinkVisible
            binding.ivQuickTimerRecIcon.animate().cancel()
            binding.ivQuickTimerRecIcon.animate()
                .alpha(if (quickTimerBlinkVisible) 1f else 0f)
                .setDuration(140L)
                .start()
            mainHandler.postDelayed(this, 560L)
        }
    }
    private val hideModeBannerRunnable = Runnable {
        binding.tvModeBanner.animate()
            .alpha(0f)
            .translationY(-dp(4).toFloat())
            .setDuration(260L)
            .setInterpolator(iosPressInInterpolator)
            .withEndAction {
                binding.tvModeBanner.visibility = View.GONE
                binding.tvModeBanner.translationY = 0f
            }.start()
    }
    /** Scopre il mirino appena c'è l'immagine nuova: né prima, o si vedrebbe nero, né dopo. */
    private val revealRunnable = object : Runnable {
        override fun run() {
            if (!waitingForReveal) return
            val now = SystemClock.elapsedRealtime()
            val opening = pendingRebindRunnable != null || directCaptureRunning
            val ready = viewfinderIsLive(now) || waitedEnough(now, max(transitionStartedMs, boundAtMs), 2_600L)
            if (!opening && now >= transitionMinReadyMs && ready) fadeOutTransitionSnapshot()
            else mainHandler.postDelayed(this, 12L)
        }
    }
    private val autoHideShareDockRunnable = Runnable { setQuickShareDockVisible(false) }
    private val autoRefocusRunnable = Runnable { triggerCenterAutoFocus(afOnly = false) }
    private val teleAutoRefocusRunnable = Runnable { triggerCenterAutoFocus(afOnly = true) }
    @Volatile private var lastTelePhysAfTriggerMs: Long = 0L
    private val magicAnalyzeRunnable = object : Runnable {
        override fun run() {
            if (!isMagicCaptureMode || activeRecording == null) return
            evaluateMagicLiveMoment()
            mainHandler.postDelayed(this, 560L)
        }
    }

    // Stato UI
    private var timerSeconds: Int = 0
    private var isProPanelVisible: Boolean = false
    private var isShareDockVisible: Boolean = false
    private var isCapturing: Boolean = false
    private var activeCountdown: CountDownTimer? = null
    private var lastSeekBarHapticProgress: Int = -1

    // Parametri manuali Pro (null = Auto)
    private var manualIso: Int? = null
    private var manualShutterNs: Long? = null
    private var manualFocusDist: Float? = null
    private var evCompensation: Int = 0
    private var wbModeIndex: Int = 0

    @Volatile private var lastAutoIso: Int = 100
    @Volatile private var lastAutoExposureNs: Long = 10_000_000L

    // Stato transizione zoom fluido stile Google Camera + pillola bianca scorrevole nella capsula
    // Curva reattiva a zero pausa iniziale (parte subito a t=0 senza ease-in morto e chiude morbida su 12-16 frame)
    // Solo dove il mirino non può calcolare la curva da sé (estensioni di Google, oltre lo zoom massimo dell'hardware)
    private val fallbackZoomInterpolator = PathInterpolator(0.30f, 0.0f, 0.22f, 1.0f)
    // Molle elastiche stile Pixel Camera per la barra zoom (allungamento liquido in volo + rimbalzino morbido all'arrivo)
    private val lensPillLeadSpring: Interpolator = IosSpringInterpolator(damping = 0.70f, angularFreq = 9.6f)
    private val lensPillTrailSpring: Interpolator = IosSpringInterpolator(damping = 0.78f, angularFreq = 7.4f)
    private val lensCapsuleMorphSpring: Interpolator = IosSpringInterpolator(damping = 0.80f, angularFreq = 8.4f)
    private var isPresetTapTransition: Boolean = false
    private var presetTapTargetHwZoom: Float = -1f
    private var presetTapTargetDisplayZoom: Float? = null
    private var nextLensPillAnimDurationMs: Long = 320L
    private var nextLensPillAnimStartDelayMs: Long = 0L
    private var pillSlideFromView: TextView? = null
    private var pillSlideToView: TextView? = null
    private var isZoomStabBtnVisibleUi: Boolean = false
    private lateinit var lensCapsuleDrawable: SlidingLensCapsuleDrawable
    // Barra dei pulsanti zoom: quanto si deve vedere (0 o 1) e la dissolvenza che ce la porta, vedi [syncLensBar]
    private var lensBarGoal: Float = 1f
    private var lensBarFade: ValueAnimator? = null
    /** Durante un video rapido restano solo otturatore, lucchetto e tempo. */
    private var quickVideoChromeHidden: Boolean = false
    private var lensPillIndicatorAnimator: ValueAnimator? = null
    private var lensCapsuleMorphAnimator: ValueAnimator? = null
    private var isLensCapsuleMorphRunning: Boolean = false
    private var pendingLensMorphPreDraw: android.view.ViewTreeObserver.OnPreDrawListener? = null
    private var activeLensButtonView: View? = null
    private var suppressNextLensPillAnim: Boolean = true

    // Media recente per condivisione 1-tap + sincronizzazione automatica rullino (anche dopo eliminazione in Google Foto)
    @Volatile private var lastSavedUri: Uri? = null
    @Volatile private var lastSavedMimeType: String = "image/jpeg"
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
    private lateinit var tapGestureDetector: GestureDetector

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

        WindowCompat.setDecorFitsSystemWindows(window, false)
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

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        rotationVectorSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        isLandscapeUi = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        currentTargetRotation = getCurrentDisplayRotation()
        lastDisplayRotation = currentTargetRotation
        loadSavedPreferences()

        if (intent?.action !in listOf(
                MediaStore.ACTION_IMAGE_CAPTURE,
                MediaStore.ACTION_VIDEO_CAPTURE,
                MediaStore.INTENT_ACTION_VIDEO_CAMERA,
                MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
            )
        ) {
            when (appLaunchMode) {
                AppLaunchMode.PHOTO -> {
                    isVideoMode = false
                    isMagicCaptureMode = false
                }
                AppLaunchMode.VIDEO -> {
                    isVideoMode = true
                    isMagicCaptureMode = false
                }
                AppLaunchMode.MAGIC_CAPTURE -> {
                    isVideoMode = false
                    isMagicCaptureMode = true
                    isFrontCamera = false
                }
            }
        }
        handleIncomingIntent(intent)
        applySystemBarInsets()
        setupOrientationListener()
        setupUiListeners()
        setupTouchGestures()
        setupZoomWheel()
        setupSlidingLensCapsule()
        setupOneHandZoomControl()

        binding.gridOverlay.showGrid = gridMode.showGrid
        binding.gridOverlay.showLevel = gridMode.showLevel
        lastUiVideoMode = isVideoMode
        updatePrimaryModeUi(animate = false)
        updatePhotoModeButtonsUi()
        updateVideoSubModeButtonsUi()
        updateProTabStyles()
        updateProTabLabels()
        syncSeekBarToCurrentTab()
        updateQuickShareButtonState()
        updateResolutionUi()
        updateSettingsPanelUi()
        updateStylesPanelUi()
        updateMagicCaptureUi()
        applyLiveStylePreview()
        ensureViewfinderRoundedCorners()
        applyOrientationLayout(isLandscapeUi, animate = false)
        updateZoomStabilizationButtonUi()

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
        smart50MpLowLightHdrPlus = prefs.getBoolean("smart_50mp_low_light_hdr", false)
        val migratedRatio43 = prefs.getBoolean("photo_ratio_43_default_v595", false)
        if (!migratedRatio43) {
            portraitPhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
            landscapePhotoAspectRatio = PhotoAspectRatio.RATIO_4_3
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
            landscapePhotoAspectRatio = parseSavedEnum(
                prefs.getString("landscape_photo_aspect_ratio", null),
                PhotoAspectRatio.values(),
                PhotoAspectRatio.RATIO_4_3
            )
        }
        photoAspectRatio = if (isLandscapeUi) landscapePhotoAspectRatio else portraitPhotoAspectRatio
        rawDngEnabled = prefs.getBoolean("raw_dng_enabled", false)
        ultraHdrEnabled = prefs.getBoolean("ultra_hdr_enabled", false)
        pixelShadowBoostEnabled = prefs.getBoolean("pixel_shadow_boost_enabled", false)
        portraitBlurLevel = parseSavedEnum(
            prefs.getString("portrait_blur_level", null),
            PortraitBokehEngine.BlurLevel.values(),
            PortraitBokehEngine.BlurLevel.AUTO
        )
        continuousAutoFocusEnabled = prefs.getBoolean("continuous_af_enabled", true)

        // Video (default 4K 60 fps)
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
        hevcVideoEnabled = prefs.getBoolean("hevc_video_enabled", false)
        nightVideoEvBoostSteps = prefs.getInt("night_video_ev_steps", 3).let {
            if (it in listOf(0, 3, 6)) it else 3
        }
        nightVideoAdaptiveLightFps = prefs.getBoolean("night_video_adaptive_fps", true)

        // Controlli rapidi (nell'ingranaggio)
        val savedFlash = parseSavedEnum(
            prefs.getString("flash_mode", null),
            FlashMode.values(),
            FlashMode.OFF
        )
        // Evita di accendere la torcia involontariamente all'avvio dell'app
        flashMode = if (savedFlash == FlashMode.TORCH) FlashMode.OFF else savedFlash
        timerSeconds = prefs.getInt("timer_seconds", 0).let {
            if (it in listOf(0, 3, 10)) it else 0
        }
        gridMode = parseSavedEnum(
            prefs.getString("grid_mode", null),
            GridMode.values(),
            GridMode.OFF
        )

        // Stili fotografici e regolazioni fini: all'avvio sempre puliti su Originale (nessun preset salvato/attivo)
        selectedPhotoStyle = PhotoStyle.ORIGINAL
        styleBrightnessOffset = 0
        styleShadowsOffset = 0
        styleContrastOffset = 0
        styleSaturationOffset = 0
        styleWarmthOffset = 0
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
        selectedRearSensor = parseSavedEnum(
            prefs.getString("selected_rear_sensor", null),
            RearSensorSlot.values(),
            RearSensorSlot.AUTO
        )
        if (selectedRearSensor != RearSensorSlot.AUTO) {
            desiredZoomRatio = selectedRearSensor.defaultZoom
        }
        oneHandZoomEnabled = prefs.getBoolean("one_hand_zoom_enabled", true)
        opticalStabilizationEnabled = prefs.getBoolean("ois_enabled", true)
        haptics.enabled = prefs.getBoolean("haptics_enabled", true)
        volumeKeyAction = parseSavedEnum(
            prefs.getString("volume_key_action", null),
            VolumeKeyAction.values(),
            VolumeKeyAction.SHUTTER
        )
        isZoomMinimapExpanded = prefs.getBoolean("zoom_minimap_expanded", false)
        addMeTargetSide = parseSavedEnum(
            prefs.getString("add_me_target_side", null),
            AddMeOverlayView.TargetSide.values(),
            AddMeOverlayView.TargetSide.AUTO
        )
        magicVideoBoostEnabled = prefs.getBoolean("magic_video_boost", false)
        magicProStableEnabled = prefs.getBoolean("magic_pro_stable", true)
        magicAutoShotsLevel = parseSavedEnum(
            prefs.getString("magic_auto_shots_level", null),
            MagicAutoShotsLevel.values(),
            MagicAutoShotsLevel.AUTO
        )
        magicAutoEditEnabled = prefs.getBoolean("magic_auto_edit", true)
        magicLimit2MinEnabled = prefs.getBoolean("magic_limit_2min", true)
        appLaunchMode = parseSavedEnum(
            prefs.getString("app_launch_mode", null),
            AppLaunchMode.values(),
            AppLaunchMode.PHOTO
        )
        maxMediaQualityEnabled = prefs.getBoolean("max_media_quality", true)
        lensColorHarmonyMode = parseSavedEnum(
            prefs.getString("lens_color_harmony_mode", null),
            LensColorHarmonyMode.values(),
            LensColorHarmonyMode.AUTO
        )
        zoomSyncEnabled = prefs.getBoolean("zoom_sync_enabled", true)
        lensMemory = prefs.getString("lens_memory_photo", null).orEmpty()
        lensMemoryVideo = prefs.getString("lens_memory_video", null).orEmpty()
        secondCameraMiniature = prefs.getBoolean("second_camera_miniature", false)
        burstFusionEnabled = prefs.getBoolean("burst_fusion_enabled", true)
    }

    private fun savePreferences() {
        val prefs = getSharedPreferences("gcampro_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("rear_high_res_50mp", rearHighRes50Mp)
            .putBoolean("smart_50mp_low_light_hdr", smart50MpLowLightHdrPlus)
            .putString("photo_aspect_ratio", portraitPhotoAspectRatio.name)
            .putString("portrait_photo_aspect_ratio", portraitPhotoAspectRatio.name)
            .putString("landscape_photo_aspect_ratio", landscapePhotoAspectRatio.name)
            .putBoolean("raw_dng_enabled", rawDngEnabled)
            .putBoolean("ultra_hdr_enabled", ultraHdrEnabled)
            .putBoolean("pixel_shadow_boost_enabled", pixelShadowBoostEnabled)
            .putString("portrait_blur_level", portraitBlurLevel.name)
            .putBoolean("continuous_af_enabled", continuousAutoFocusEnabled)
            .putString("video_resolution", videoResolution.name)
            .putInt("video_fps", videoFps)
            .putBoolean("hevc_video_enabled", hevcVideoEnabled)
            .putInt("night_video_ev_steps", nightVideoEvBoostSteps)
            .putBoolean("night_video_adaptive_fps", nightVideoAdaptiveLightFps)
            .putString("flash_mode", if (flashMode == FlashMode.TORCH) FlashMode.OFF.name else flashMode.name)
            .putInt("timer_seconds", timerSeconds)
            .putString("grid_mode", gridMode.name)
            .remove("photo_style")
            .remove("style_brightness")
            .remove("style_shadows")
            .remove("style_contrast")
            .remove("style_saturation")
            .remove("style_warmth")
            .putString("selected_rear_sensor", selectedRearSensor.name)
            .putBoolean("one_hand_zoom_enabled", oneHandZoomEnabled)
            .putBoolean("ois_enabled", opticalStabilizationEnabled)
            .putBoolean("haptics_enabled", haptics.enabled)
            .putString("volume_key_action", volumeKeyAction.name)
            .putBoolean("zoom_minimap_expanded", isZoomMinimapExpanded)
            .putString("add_me_target_side", addMeTargetSide.name)
            .putBoolean("magic_video_boost", magicVideoBoostEnabled)
            .putBoolean("magic_pro_stable", magicProStableEnabled)
            .putString("magic_auto_shots_level", magicAutoShotsLevel.name)
            .putBoolean("magic_auto_edit", magicAutoEditEnabled)
            .putBoolean("magic_limit_2min", magicLimit2MinEnabled)
            .putString("app_launch_mode", appLaunchMode.name)
            .putBoolean("max_media_quality", maxMediaQualityEnabled)
            .putString("lens_color_harmony_mode", lensColorHarmonyMode.name)
            .putBoolean("zoom_sync_enabled", zoomSyncEnabled)
            .remove("lens_memory")
            .putString("lens_memory_photo", lensMemory)
            .putString("lens_memory_video", lensMemoryVideo)
            .putBoolean("second_camera_miniature", secondCameraMiniature)
            .putBoolean("burst_fusion_enabled", burstFusionEnabled)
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
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA -> {
                isVideoMode = false
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun getCurrentDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
    }

    private fun isSystemAutoRotateEnabled(): Boolean {
        return try {
            Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        } catch (_: Exception) {
            false
        }
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { _, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val changed = bars.left != insetLeftPx ||
                bars.top != insetTopPx ||
                bars.right != insetRightPx ||
                bars.bottom != insetBottomPx
            insetLeftPx = bars.left
            insetTopPx = bars.top
            insetRightPx = bars.right
            insetBottomPx = bars.bottom
            if (changed) {
                applySafeInsetsPadding(isLandscapeUi)
                updateViewfinderDimensions(animate = false)
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.rootLayout)
    }

    private fun applySafeInsetsPadding(landscape: Boolean) {
        if (landscape) {
            val safeTop = max(insetTopPx, dp(6))
            val safeBottom = max(insetBottomPx, dp(6))
            binding.topBar.updatePadding(
                left = insetLeftPx + dp(8),
                top = safeTop + dp(6),
                right = dp(6),
                bottom = safeBottom + dp(6)
            )
            binding.previewStage.updatePadding(
                left = dp(2),
                top = safeTop,
                right = dp(2),
                bottom = safeBottom
            )
            binding.viewfinderChromeLayer.updatePadding(
                left = dp(2),
                top = safeTop,
                right = dp(2),
                bottom = safeBottom
            )
            binding.modeBarHost.updatePadding(
                left = dp(2),
                top = safeTop,
                right = dp(2),
                bottom = safeBottom
            )
            binding.bottomControls.updatePadding(
                left = dp(2),
                top = safeTop,
                right = 0,
                bottom = safeBottom
            )
            binding.shutterRow.updatePadding(left = 0, top = 0, right = 0, bottom = 0)
            binding.bottomDockSlot.updatePadding(
                left = 0,
                top = 0,
                right = insetRightPx + dp(8),
                bottom = 0
            )
            val dockLp = binding.bottomDockSlot.layoutParams
            if (dockLp != null && dockLp.height != LinearLayout.LayoutParams.MATCH_PARENT) {
                dockLp.width = LinearLayout.LayoutParams.WRAP_CONTENT
                dockLp.height = LinearLayout.LayoutParams.MATCH_PARENT
                binding.bottomDockSlot.layoutParams = dockLp
            }
        } else {
            binding.topBar.updatePadding(
                left = insetLeftPx + dp(14),
                top = insetTopPx + dp(4),
                right = insetRightPx + dp(14),
                bottom = dp(4)
            )
            binding.previewStage.updatePadding(0, 0, 0, 0)
            binding.viewfinderChromeLayer.updatePadding(0, 0, 0, 0)
            binding.modeBarHost.updatePadding(
                left = insetLeftPx,
                top = dp(4),
                right = insetRightPx,
                bottom = dp(4)
            )
            binding.bottomControls.updatePadding(
                left = insetLeftPx,
                top = 0,
                right = insetRightPx,
                bottom = 0
            )
            binding.shutterRow.updatePadding(left = 0, top = dp(6), right = 0, bottom = 0)
            val bottomDockPad = insetBottomPx + dp(10)
            binding.bottomDockSlot.updatePadding(
                left = 0,
                top = 0,
                right = 0,
                bottom = bottomDockPad
            )
            val dockLp = binding.bottomDockSlot.layoutParams
            val targetDockH = dp(88) + bottomDockPad
            if (dockLp != null && dockLp.height != targetDockH) {
                dockLp.width = LinearLayout.LayoutParams.MATCH_PARENT
                dockLp.height = targetDockH
                binding.bottomDockSlot.layoutParams = dockLp
            }
            val timerLp = binding.quickVideoTimerPill.layoutParams as? ConstraintLayout.LayoutParams
            if (timerLp != null) {
                timerLp.bottomMargin = insetBottomPx + dp(24)
                binding.quickVideoTimerPill.layoutParams = timerLp
            }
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

    private fun getLensStepPillViews(): List<VerticalPillTextView> = listOf(
        binding.btnLens05x,
        binding.btnLens1x,
        binding.btnLens2x,
        binding.btnLens5x,
        binding.btnLens10x
    )

    private fun setLensNumbersRotationImmediate(deg: Float) {
        currentLensTextRotationDeg = deg
        getLensStepPillViews().forEach { it.textRotationDegrees = deg }
        binding.zoomWheelView.textRotationDegrees = deg
    }

    private fun animateLensNumbersRotation(startDeg: Float, targetDeg: Float, durationMs: Long) {
        lensNumbersRotationAnimator?.cancel()
        val delta = normalizeAngleDelta(targetDeg - startDeg)
        val endDeg = startDeg + delta
        if (abs(delta) < 0.5f) {
            setLensNumbersRotationImmediate(normalizeAngleDelta(targetDeg))
            return
        }
        setLensNumbersRotationImmediate(startDeg)
        lensNumbersRotationAnimator = ValueAnimator.ofFloat(startDeg, endDeg).apply {
            duration = durationMs
            interpolator = iosRotationInterpolator
            addUpdateListener { anim ->
                setLensNumbersRotationImmediate(anim.animatedValue as Float)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    setLensNumbersRotationImmediate(normalizeAngleDelta(targetDeg))
                }
            })
            start()
        }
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
                    val dispRot = getCurrentDisplayRotation()
                    activePreview?.setTargetRotation(dispRot)
                    imageCapture?.setTargetRotation(physRotation)
                    videoCapture?.setTargetRotation(physRotation)

                    // Rispetta il blocco rotazione del telefono: i pulsanti zoom ruotano solo quando
                    // lo schermo ruota davvero (rotazione automatica attiva o pulsante rotazione Pixel)
                    if (currentLensTextRotationDeg != 0f && lensNumbersRotationAnimator?.isRunning != true) {
                        setLensNumbersRotationImmediate(0f)
                    }
                }
            }
        }
    }

    private fun getActiveOrientationPhotoAspectRatio(): PhotoAspectRatio {
        return if (isLandscapeUi) landscapePhotoAspectRatio else portraitPhotoAspectRatio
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
        val newLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        val prevDisplayRot = lastDisplayRotation
        val displayRot = getCurrentDisplayRotation()
        lastDisplayRotation = displayRot
        currentTargetRotation = displayRot
        activePreview?.setTargetRotation(displayRot)
        imageCapture?.setTargetRotation(displayRot)
        videoCapture?.setTargetRotation(displayRot)
        if (isDualStreamZoomActive) {
            dualStreamController?.updateDisplayRotation(displayRot)
        }

        // Calcola l'esatto angolo fisico di rotazione (es. -90° da verticale a orizzontale sinistro, +90° al rientro)
        val rotationDeltaDeg = normalizeAngleDelta(
            (surfaceRotationToDeg(prevDisplayRot) - surfaceRotationToDeg(displayRot)).toFloat()
        )

        if (newLandscape != isLandscapeUi) {
            val prevRatio = photoAspectRatio
            isLandscapeUi = newLandscape
            photoAspectRatio = getActiveOrientationPhotoAspectRatio()
            val ratioChanged = !isVideoMode && (photoAspectRatio != prevRatio)

            // Morbida dissolvenza rallentata e sincronizzata del mirino durante la rotazione Verticale <-> Orizzontale
            if (activeRecording == null) {
                startCameraTransition(CameraTransitionStyle.ROTATION_MORPH)
            }

            applyOrientationLayout(
                landscape = isLandscapeUi,
                animate = true,
                fromRotation = true,
                rotationDeltaDeg = rotationDeltaDeg
            )
            updateSettingsPanelUi()

            if (isSystemAutoRotateEnabled()) {
                haptics.tick()
            }

            if (ratioChanged && activeRecording == null && cameraProvider != null) {
                scheduleCameraRebind(delayMs = 80L)
            }
        } else if (abs(rotationDeltaDeg) > 1f) {
            // Rotazione 180° (es. orizzontale sinistro <-> orizzontale destro): sincronizza numeri zoom e icone
            val startTextDeg = normalizeAngleDelta(currentLensTextRotationDeg + rotationDeltaDeg)
            animateLensNumbersRotation(startTextDeg, 0f, durationMs = 640L)
        }
        ViewCompat.requestApplyInsets(binding.rootLayout)
    }

    private fun reparentModeBar(bar: LinearLayout, targetParent: ViewGroup) {
        if (bar.parent === targetParent) return
        (bar.parent as? ViewGroup)?.removeView(bar)
        targetParent.addView(bar)
    }

    private fun ensureChildOrder(container: LinearLayout, orderedChildren: List<View>) {
        val matches = container.childCount == orderedChildren.size &&
            orderedChildren.indices.all { container.getChildAt(it) === orderedChildren[it] }
        if (!matches) {
            container.removeAllViews()
            orderedChildren.forEach { container.addView(it) }
        }
    }

    private fun styleModeBarPills(bar: LinearLayout, vertical: Boolean) {
        bar.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        bar.gravity = android.view.Gravity.CENTER
        val compactCenteredBar = (bar === binding.photoModeBar || bar === binding.videoModeBar)
        if (vertical) {
            bar.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                if (compactCenteredBar) android.view.Gravity.CENTER else (android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL)
            )
            bar.setPadding(0, dp(10), 0, dp(10))
        } else {
            bar.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                if (compactCenteredBar) android.view.Gravity.CENTER else (android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL)
            )
            bar.setPadding(dp(12), 0, dp(12), 0)
        }

        // Dimensioni, font (12.5sp) e centratura IDENTICI tra verticale e orizzontale
        for (i in 0 until bar.childCount) {
            val tv = bar.getChildAt(i) as? VerticalPillTextView ?: continue
            tv.animate().cancel()
            tv.scaleX = 1f
            tv.scaleY = 1f
            tv.rotation = 0f
            tv.translationX = 0f
            tv.translationY = 0f
            tv.gravity = android.view.Gravity.CENTER
            tv.includeFontPadding = false
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            tv.maxLines = 1
            tv.ellipsize = null
            if (vertical) {
                tv.verticalText = true
                tv.verticalAxisTextPaddingPx = dp(28)
                tv.verticalMinLengthPx = dp(56)
                tv.minWidth = 0
                tv.minHeight = dp(56)
                tv.layoutParams = LinearLayout.LayoutParams(
                    dp(38),
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    setMargins(0, dp(3), 0, dp(3))
                }
                tv.setPadding(0, 0, 0, 0)
            } else {
                tv.verticalText = false
                tv.minWidth = dp(56)
                tv.minHeight = dp(38)
                tv.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(38)
                ).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setMargins(dp(3), 0, dp(3), 0)
                }
                tv.setPadding(dp(14), 0, dp(14), 0)
            }
            tv.forceLayout()
            tv.requestLayout()
            tv.invalidate()
        }
        bar.forceLayout()
        bar.requestLayout()
    }

    private fun getActivePhotoModeScroll(): View {
        return if (isLandscapeUi) binding.photoSubModeVerticalScroll else binding.photoSubModeScroll
    }

    private fun getActiveVideoModeScroll(): View {
        return if (isLandscapeUi) binding.videoSubModeVerticalScroll else binding.videoSubModeScroll
    }

    private fun syncModeScrollVisibility() {
        val allScrolls = listOf(
            binding.photoSubModeScroll,
            binding.videoSubModeScroll,
            binding.photoSubModeVerticalScroll,
            binding.videoSubModeVerticalScroll
        )
        val activeView = if (isVideoMode) getActiveVideoModeScroll() else getActivePhotoModeScroll()
        allScrolls.forEach { v ->
            v.animate().cancel()
            v.alpha = 1f
            v.scaleX = 1f
            v.scaleY = 1f
            v.translationX = 0f
            v.translationY = 0f
            v.visibility = if (v === activeView) View.VISIBLE else View.GONE
        }
    }

    private fun centerActiveModePill(immediate: Boolean = false) {
        pendingCenterModePillRunnable?.let { mainHandler.removeCallbacks(it) }
        val expectedLandscape = isLandscapeUi
        val expectedVideo = isVideoMode

        val runnable = Runnable {
            pendingCenterModePillRunnable = null
            if (isLandscapeUi != expectedLandscape || isVideoMode != expectedVideo) return@Runnable
            if (isVideoMode) {
                val activePill = when (currentVideoSubMode) {
                    VideoSubMode.NIGHT -> binding.btnVideoNight
                    else -> binding.btnVideoStd
                }
                if (isLandscapeUi) {
                    val sv = binding.videoSubModeVerticalScroll
                    if (sv.height <= 0 || activePill.height <= 0) return@Runnable
                    val targetY = (activePill.top + activePill.height / 2) - (sv.height / 2)
                    if (immediate) sv.scrollTo(0, targetY.coerceAtLeast(0)) else sv.smoothScrollTo(0, targetY.coerceAtLeast(0))
                } else {
                    val hsv = binding.videoSubModeScroll
                    if (hsv.width <= 0 || activePill.width <= 0) return@Runnable
                    val targetX = (activePill.left + activePill.width / 2) - (hsv.width / 2)
                    if (immediate) hsv.scrollTo(targetX.coerceAtLeast(0), 0) else hsv.smoothScrollTo(targetX.coerceAtLeast(0), 0)
                }
            } else {
                val activePill = when (currentPhotoMode) {
                    PhotoMode.NIGHT -> binding.btnModeNight
                    PhotoMode.PORTRAIT -> binding.btnModePortrait
                    PhotoMode.MACRO -> binding.btnModeMacro
                    else -> binding.btnModePhotoStd
                }
                if (isLandscapeUi) {
                    val sv = binding.photoSubModeVerticalScroll
                    if (sv.height <= 0 || activePill.height <= 0) return@Runnable
                    val targetY = (activePill.top + activePill.height / 2) - (sv.height / 2)
                    if (immediate) sv.scrollTo(0, targetY.coerceAtLeast(0)) else sv.smoothScrollTo(0, targetY.coerceAtLeast(0))
                } else {
                    val hsv = binding.photoSubModeScroll
                    if (hsv.width <= 0 || activePill.width <= 0) return@Runnable
                    val targetX = (activePill.left + activePill.width / 2) - (hsv.width / 2)
                    if (immediate) hsv.scrollTo(targetX.coerceAtLeast(0), 0) else hsv.smoothScrollTo(targetX.coerceAtLeast(0), 0)
                }
            }
        }
        pendingCenterModePillRunnable = runnable
        binding.modeBarHost.post(runnable)
    }

    private fun centerActiveModePillInLandscape() = centerActiveModePill()

    private fun resetOrientationAnimatedProperties() {
        val views = listOf<View>(
            binding.modeBarHost,
            binding.primaryModeSwitch,
            binding.btnPrimaryPhoto,
            binding.btnPrimaryVideo,
            binding.btnCameraSettings,
            binding.btnStylesToggle,
            binding.btnSwitchCamera,
            binding.btnGallery,
            binding.btnQuickShareToggle,
            binding.btnMagicCapture,
            binding.btnOneHandZoom,
            binding.btnShutter,
            binding.magicShutterRing,
            binding.zoomIntegratedGroup,
            binding.tvZoomCarouselPill,
            binding.btnZoomStabilization,
            binding.zoomWheelView
        )
        syncLensBar(animate = false)
        views.forEach { v ->
            v.animate().cancel()
            v.scaleX = 1f
            v.scaleY = 1f
            v.rotation = 0f
            v.translationX = 0f
            v.translationY = 0f
            v.alpha = when {
                v === binding.btnQuickShareToggle && lastSavedUri == null -> 0.35f
                v === binding.primaryModeSwitch && activeRecording != null -> 0.35f
                v === binding.btnSwitchCamera && activeRecording != null -> 0.35f
                else -> 1f
            }
        }
        if (!isZoomWheelVisible) {
            // Girando il telefono mentre la ghiera si chiude: la dissolvenza è stata fermata qui sopra, la si conclude
            binding.zoomWheelView.visibility = View.GONE
            binding.tvZoomCarouselPill.visibility = View.GONE
        }
    }

    private fun runSynchronizedRotationChoreography(toLandscape: Boolean, rotationDeltaDeg: Float) {
        val dur = 640L
        val effectiveDelta = if (abs(rotationDeltaDeg) > 1f) {
            rotationDeltaDeg
        } else {
            if (toLandscape) -90f else 90f
        }
        val iconRotStart = (effectiveDelta * 0.42f).coerceIn(-45f, 45f)
        val slidePx = dp(14).toFloat()

        // 1. Barra modalità: scivolata rallentata e vellutata lungo il nuovo asse
        binding.modeBarHost.animate().cancel()
        binding.modeBarHost.alpha = 0f
        binding.modeBarHost.scaleX = 0.94f
        binding.modeBarHost.scaleY = 0.94f
        binding.modeBarHost.translationX = if (toLandscape) slidePx else 0f
        binding.modeBarHost.translationY = if (toLandscape) 0f else slidePx
        binding.modeBarHost.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(dur)
            .setInterpolator(iosRotationInterpolator)
            .start()

        // 2. Selettore Foto | Video: ingresso lento e fluido sincronizzato
        binding.primaryModeSwitch.animate().cancel()
        binding.primaryModeSwitch.alpha = 0.18f
        binding.primaryModeSwitch.scaleX = 0.92f
        binding.primaryModeSwitch.scaleY = 0.92f
        binding.primaryModeSwitch.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(dur)
            .setInterpolator(iosRotationInterpolator)
            .start()

        // 3. Tasti circolari e icone: rotazione morbida e rallentata nella stessa direzione fisica del telefono
        val rotatingControls = listOf<View>(
            binding.btnCameraSettings,
            binding.btnStylesToggle,
            binding.btnSwitchCamera,
            binding.btnGallery,
            binding.btnQuickShareToggle,
            binding.btnMagicCapture,
            binding.btnOneHandZoom
        )
        rotatingControls.forEach { v ->
            v.animate().cancel()
            v.alpha = 0.50f
            v.scaleX = 0.90f
            v.scaleY = 0.90f
            v.rotation = iconRotStart
            v.animate()
                .alpha(if (v === binding.btnQuickShareToggle && lastSavedUri == null) 0.35f else 1f)
                .scaleX(1f)
                .scaleY(1f)
                .rotation(0f)
                .setDuration(dur)
                .setInterpolator(iosRotationInterpolator)
                .start()
        }

        // 4. Otturatore: micro-respiro morbido sincronizzato
        binding.btnShutter.animate().cancel()
        binding.btnShutter.scaleX = 0.93f
        binding.btnShutter.scaleY = 0.93f
        binding.btnShutter.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(dur)
            .setInterpolator(iosRotationInterpolator)
            .start()

        // 5. Gruppo zoom integrato (capsula lenti <-> carosello Pixel + Stabilizzazione zoom)
        if (binding.zoomIntegratedGroup.visibility == View.VISIBLE) {
            binding.zoomIntegratedGroup.animate().cancel()
            binding.zoomIntegratedGroup.alpha = 0.35f
            binding.zoomIntegratedGroup.scaleX = 0.92f
            binding.zoomIntegratedGroup.scaleY = 0.92f
            binding.zoomIntegratedGroup.translationX = if (toLandscape) slidePx else 0f
            binding.zoomIntegratedGroup.translationY = if (toLandscape) 0f else slidePx
            binding.zoomIntegratedGroup.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .translationY(0f)
                .setDuration(dur)
                .setInterpolator(iosRotationInterpolator)
                .start()
        }
        val startNumbersDeg = normalizeAngleDelta(currentLensTextRotationDeg + effectiveDelta)
        animateLensNumbersRotation(startNumbersDeg, 0f, durationMs = dur)
    }

    private fun cancelLensCapsuleMorphImmediate() {
        pendingLensMorphPreDraw?.let { listener ->
            if (binding.lensCapsule.viewTreeObserver.isAlive) {
                binding.lensCapsule.viewTreeObserver.removeOnPreDrawListener(listener)
            }
        }
        pendingLensMorphPreDraw = null
        isLensCapsuleMorphRunning = false
        lensCapsuleMorphAnimator?.cancel()
        lensCapsuleMorphAnimator = null
        if (::lensCapsuleDrawable.isInitialized) {
            lensCapsuleDrawable.clearAnimatedOverlay()
        }
        binding.lensCapsule.minimumWidth = 0
        binding.lensCapsule.minimumHeight = 0
        val lp = binding.lensCapsule.layoutParams
        if (lp != null && (lp.width != FrameLayout.LayoutParams.WRAP_CONTENT || lp.height != FrameLayout.LayoutParams.WRAP_CONTENT)) {
            lp.width = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
            binding.lensCapsule.layoutParams = lp
        }
        binding.lensCapsule.animate().cancel()
        binding.lensCapsule.translationX = 0f
        binding.lensCapsule.translationY = 0f
        binding.lensCapsule.scaleX = 1f
        binding.lensCapsule.scaleY = 1f
        getLensStepPillViews().forEach { pill ->
            pill.animate().cancel()
            pill.alpha = 1f
            pill.scaleX = 1f
            pill.scaleY = 1f
            pill.translationX = 0f
            pill.translationY = 0f
        }
    }

    private fun configureLensCapsuleOrientation(landscape: Boolean) {
        suppressNextLensPillAnim = true
        lensPillIndicatorAnimator?.cancel()
        lensPillIndicatorAnimator = null
        cancelLensCapsuleMorphImmediate()
        val group = binding.zoomIntegratedGroup
        val barRow = binding.zoomBarRow
        val capsule = binding.lensCapsule
        val pill = binding.tvZoomCarouselPill
        val stabBtn = binding.btnZoomStabilization
        val targetParent: ViewGroup = if (landscape) binding.viewfinderChromeLayer else binding.zoomControlContainer
        if (group.parent !== targetParent) {
            (group.parent as? ViewGroup)?.removeView(group)
            targetParent.addView(group)
        }

        if (landscape) {
            // In orizzontale: gruppo integrato sul bordo destro del mirino (pillola live a sinistra + barra verticale lenti/carosello + Stabilizzazione sotto)
            group.orientation = LinearLayout.HORIZONTAL
            group.gravity = android.view.Gravity.CENTER_VERTICAL
            group.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            ).apply {
                marginEnd = dp(10)
            }
            pill.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                marginEnd = dp(8)
                bottomMargin = 0
            }
            barRow.orientation = LinearLayout.VERTICAL
            barRow.gravity = android.view.Gravity.CENTER_HORIZONTAL
            stabBtn.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginStart = 0
                topMargin = dp(6)
            }

            capsule.orientation = LinearLayout.VERTICAL
            capsule.gravity = android.view.Gravity.CENTER_HORIZONTAL
            capsule.setPadding(dp(4), dp(5), dp(4), dp(5))
            capsule.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER
            )
            ensureChildOrder(
                capsule,
                listOf(
                    binding.btnLens10x,
                    binding.btnLens5x,
                    binding.btnLens2x,
                    binding.btnLens1x,
                    binding.btnLens05x,
                    binding.btnZoomWheelToggle
                )
            )
            getLensStepPillViews().forEach { tv ->
                tv.verticalText = false
                tv.layoutParams = LinearLayout.LayoutParams(dp(50), dp(44)).apply {
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    setMargins(0, dp(2), 0, dp(2))
                }
                tv.forceLayout()
                tv.requestLayout()
            }
        } else {
            // In verticale: gruppo integrato in basso al centro dentro zoomControlContainer (pillola live sopra + barra orizzontale lenti/carosello + Stabilizzazione a destra)
            ensureChildOrder(
                binding.zoomControlContainer,
                listOf(
                    binding.nightVideoControls,
                    binding.portraitBokehControls,
                    binding.addMeControls,
                    binding.magicCaptureControls,
                    binding.zoomIntegratedGroup
                )
            )
            group.orientation = LinearLayout.VERTICAL
            group.gravity = android.view.Gravity.CENTER_HORIZONTAL
            group.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
            }
            pill.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                bottomMargin = dp(8)
                marginEnd = 0
            }
            barRow.orientation = LinearLayout.HORIZONTAL
            barRow.gravity = android.view.Gravity.CENTER_VERTICAL
            stabBtn.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginStart = dp(6)
                topMargin = 0
            }

            capsule.orientation = LinearLayout.HORIZONTAL
            capsule.gravity = android.view.Gravity.CENTER
            capsule.setPadding(dp(5), dp(4), dp(5), dp(4))
            capsule.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER
            )
            ensureChildOrder(
                capsule,
                listOf(
                    binding.btnLens05x,
                    binding.btnLens1x,
                    binding.btnLens2x,
                    binding.btnLens5x,
                    binding.btnLens10x,
                    binding.btnZoomWheelToggle
                )
            )
            getLensStepPillViews().forEach { tv ->
                tv.verticalText = false
                val wDp = if (tv.id == R.id.btnLens10x) 54 else 50
                tv.layoutParams = LinearLayout.LayoutParams(dp(wDp), dp(44)).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setMargins(dp(2), 0, dp(2), 0)
                }
                tv.forceLayout()
                tv.requestLayout()
            }
        }
        syncZoomBarRowSymmetry(landscape)
        capsule.forceLayout()
        capsule.requestLayout()
        configureZoomWheelOrientation(landscape)
        capsule.post { syncZoomWheelLengthToCapsule() }
    }

    // Mantiene la barra lenti/carosello perfettamente centrata e immobile (0px di salto) quando compare/scompare
    // la mano della stabilizzazione a 15x, usando INVISIBLE + padding simmetrico sul lato opposto.
    private fun syncZoomBarRowSymmetry(landscape: Boolean = isLandscapeUi) {
        val barRow = binding.zoomBarRow
        if (isFrontCamera) {
            if (barRow.paddingLeft != 0 || barRow.paddingTop != 0 || barRow.paddingRight != 0 || barRow.paddingBottom != 0) {
                barRow.setPadding(0, 0, 0, 0)
            }
            return
        }
        val stabSlotPx = dp(50) // 44dp pulsante + 6dp margine
        if (landscape) {
            if (barRow.paddingTop != stabSlotPx || barRow.paddingLeft != 0 || barRow.paddingRight != 0 || barRow.paddingBottom != 0) {
                barRow.setPadding(0, stabSlotPx, 0, 0)
            }
        } else {
            val availableW = (resources.displayMetrics.widthPixels - dp(24)).coerceAtLeast(dp(300))
            val slotW = computeLensCapsuleSpanPx(false)
            val symStart = (availableW - slotW - stabSlotPx).coerceIn(0, stabSlotPx)
            if (barRow.paddingLeft != symStart || barRow.paddingTop != 0 || barRow.paddingRight != 0 || barRow.paddingBottom != 0) {
                barRow.setPadding(symStart, 0, 0, 0)
            }
        }
    }

    private fun computeLensCapsuleSpanPx(landscape: Boolean): Int {
        val visiblePills = getLensStepPillViews().filter { it.visibility == View.VISIBLE }
        val count = visiblePills.size.coerceAtLeast(2)
        return if (landscape) {
            (count * dp(48) + dp(10)).coerceAtLeast(dp(228))
        } else {
            val pillsSum = visiblePills.sumOf { pill ->
                dp(if (pill.id == R.id.btnLens10x) 54 else 50) + dp(4)
            }
            (pillsSum + dp(10)).coerceAtLeast(dp(284))
        }
    }

    private fun syncZoomWheelLengthToCapsule() {
        val capsule = binding.lensCapsule
        val wheel = binding.zoomWheelView
        val lp = wheel.layoutParams ?: return
        val expectedSpan = computeLensCapsuleSpanPx(isLandscapeUi)
        if (isLandscapeUi) {
            val measuredH = if (capsule.height > capsule.width && capsule.height >= dp(120)) {
                max(capsule.height, dp(228))
            } else {
                expectedSpan
            }
            val targetW = dp(54)
            if (lp.width != targetW || lp.height != measuredH) {
                lp.width = targetW
                lp.height = measuredH
                wheel.layoutParams = lp
            }
        } else {
            val sideReserve = if (isFrontCamera) dp(44) else dp(124)
            val maxW = (resources.displayMetrics.widthPixels - sideReserve).coerceAtLeast(dp(228))
            val minW = if (isFrontCamera) dp(248) else dp(256)
            val measuredW = if (capsule.width > capsule.height && capsule.width >= dp(120)) {
                max(capsule.width, minW).coerceAtMost(maxW)
            } else {
                expectedSpan.coerceAtMost(maxW)
            }
            val targetH = dp(54)
            if (lp.width != measuredW || lp.height != targetH) {
                lp.width = measuredW
                lp.height = targetH
                wheel.layoutParams = lp
            }
        }
    }

    private fun configureZoomWheelOrientation(landscape: Boolean) {
        val wheel = binding.zoomWheelView
        wheel.isVerticalOrientation = landscape
        if (wheel.parent !== binding.zoomBarSlot) {
            (wheel.parent as? ViewGroup)?.removeView(wheel)
            binding.zoomBarSlot.addView(wheel)
        }

        val spanPx = computeLensCapsuleSpanPx(landscape)
        if (landscape) {
            wheel.layoutParams = FrameLayout.LayoutParams(
                dp(54),
                spanPx,
                android.view.Gravity.CENTER
            )
        } else {
            val sideReserve = if (isFrontCamera) dp(44) else dp(124)
            val maxW = (resources.displayMetrics.widthPixels - sideReserve).coerceAtLeast(dp(228))
            wheel.layoutParams = FrameLayout.LayoutParams(
                spanPx.coerceAtMost(maxW),
                dp(54),
                android.view.Gravity.CENTER
            )
        }
        wheel.forceLayout()
        wheel.requestLayout()
        syncZoomWheelLengthToCapsule()
    }

    private fun applyOrientationLayout(
        landscape: Boolean,
        animate: Boolean,
        fromRotation: Boolean = false,
        rotationDeltaDeg: Float = 0f
    ) {
        // Termina sempre eventuali transizioni ChangeBounds residue (evita layout/testi rotti nelle rotazioni rapide!)
        TransitionManager.endTransitions(binding.rootLayout)
        resetOrientationAnimatedProperties()
        if (animate && !fromRotation) {
            animateLayoutChange(240L)
        }

        // 1. Constraint principali su rootLayout
        val rootSet = ConstraintSet()
        rootSet.clone(binding.rootLayout)

        rootSet.clear(R.id.topBar)
        rootSet.clear(R.id.previewStage)
        rootSet.clear(R.id.viewfinderChromeLayer)
        rootSet.clear(R.id.modeBarHost)
        rootSet.clear(R.id.bottomControls)

        if (landscape) {
            // Colonna sinistra (WRAP_CONTENT + insetLeftPx: Ingranaggio su, Stili giù, mai schiacciati)
            rootSet.constrainWidth(R.id.topBar, ConstraintSet.WRAP_CONTENT)
            rootSet.constrainHeight(R.id.topBar, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.connect(R.id.topBar, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            rootSet.connect(R.id.topBar, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            rootSet.connect(R.id.topBar, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            // Estrema destra: bottomControls (colonna Otturatore 94dp + switch Video/Foto 44dp identici al verticale)
            rootSet.constrainWidth(R.id.bottomControls, ConstraintSet.WRAP_CONTENT)
            rootSet.constrainHeight(R.id.bottomControls, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.connect(R.id.bottomControls, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            rootSet.connect(R.id.bottomControls, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            rootSet.connect(R.id.bottomControls, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            // Colonna verticale Modalità (46dp, identica all'altezza 46dp in verticale) sulla destra FUORI dal mirino
            rootSet.constrainWidth(R.id.modeBarHost, dp(46))
            rootSet.constrainHeight(R.id.modeBarHost, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.connect(R.id.modeBarHost, ConstraintSet.END, R.id.bottomControls, ConstraintSet.START)
            rootSet.connect(R.id.modeBarHost, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            rootSet.connect(R.id.modeBarHost, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            // Area sicura overlay/zoom (sempre tra topBar e modeBarHost -> zero rimbalzi tra 4:3 e 16:9!)
            rootSet.constrainWidth(R.id.viewfinderChromeLayer, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.viewfinderChromeLayer, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.START, R.id.topBar, ConstraintSet.END)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.END, R.id.modeBarHost, ConstraintSet.START)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            // Centro principale: previewStage in 4:3 sta tra topBar e modeBarHost; in 16:9 si estende dietro modeBarHost + shutterRow
            val isWideNow = isWide16x9ViewfinderActive()
            rootSet.constrainWidth(R.id.previewStage, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.previewStage, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.connect(R.id.previewStage, ConstraintSet.START, R.id.topBar, ConstraintSet.END)
            if (isWideNow) {
                rootSet.connect(R.id.previewStage, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, getLandscapeWideEndMarginPx())
            } else {
                rootSet.connect(R.id.previewStage, ConstraintSet.END, R.id.modeBarHost, ConstraintSet.START)
            }
            rootSet.connect(R.id.previewStage, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            rootSet.connect(R.id.previewStage, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
        } else {
            // Verticale: topBar in alto
            rootSet.constrainWidth(R.id.topBar, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.topBar, ConstraintSet.WRAP_CONTENT)
            rootSet.connect(R.id.topBar, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            rootSet.connect(R.id.topBar, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            rootSet.connect(R.id.topBar, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            // Verticale: bottomControls in basso
            rootSet.constrainWidth(R.id.bottomControls, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.bottomControls, ConstraintSet.WRAP_CONTENT)
            rootSet.connect(R.id.bottomControls, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            rootSet.connect(R.id.bottomControls, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            rootSet.connect(R.id.bottomControls, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            // Verticale: modeBarHost sopra bottomControls
            rootSet.constrainWidth(R.id.modeBarHost, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.modeBarHost, ConstraintSet.WRAP_CONTENT)
            rootSet.connect(R.id.modeBarHost, ConstraintSet.BOTTOM, R.id.bottomControls, ConstraintSet.TOP)
            rootSet.connect(R.id.modeBarHost, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            rootSet.connect(R.id.modeBarHost, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            // Verticale: area sicura overlay/zoom sempre tra topBar e modeBarHost (zero rimbalzi tra 4:3 e 16:9!)
            rootSet.constrainWidth(R.id.viewfinderChromeLayer, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.viewfinderChromeLayer, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.TOP, R.id.topBar, ConstraintSet.BOTTOM)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.BOTTOM, R.id.modeBarHost, ConstraintSet.TOP)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            rootSet.connect(R.id.viewfinderChromeLayer, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            // Verticale: previewStage in 4:3 sta tra topBar e modeBarHost; in 16:9 scende dietro modeBarHost + shutterRow!
            val isWideNow = isWide16x9ViewfinderActive()
            rootSet.constrainWidth(R.id.previewStage, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.previewStage, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.connect(R.id.previewStage, ConstraintSet.TOP, R.id.topBar, ConstraintSet.BOTTOM)
            if (isWideNow) {
                rootSet.connect(R.id.previewStage, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, getPortraitWideBottomMarginPx())
            } else {
                rootSet.connect(R.id.previewStage, ConstraintSet.BOTTOM, R.id.modeBarHost, ConstraintSet.TOP)
            }
            rootSet.connect(R.id.previewStage, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            rootSet.connect(R.id.previewStage, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        }
        rootSet.clear(R.id.quickVideoTimerPill)
        rootSet.constrainWidth(R.id.quickVideoTimerPill, ConstraintSet.WRAP_CONTENT)
        rootSet.constrainHeight(R.id.quickVideoTimerPill, dp(30))
        if (landscape) {
            rootSet.connect(R.id.quickVideoTimerPill, ConstraintSet.TOP, R.id.previewStage, ConstraintSet.TOP, max(insetTopPx, dp(6)) + dp(12))
            rootSet.connect(R.id.quickVideoTimerPill, ConstraintSet.START, R.id.previewStage, ConstraintSet.START)
            rootSet.connect(R.id.quickVideoTimerPill, ConstraintSet.END, R.id.previewStage, ConstraintSet.END)
        } else {
            rootSet.connect(R.id.quickVideoTimerPill, ConstraintSet.BOTTOM, R.id.bottomControls, ConstraintSet.BOTTOM, insetBottomPx + dp(24))
            rootSet.connect(R.id.quickVideoTimerPill, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            rootSet.connect(R.id.quickVideoTimerPill, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        }
        rootSet.setVisibility(
            R.id.quickVideoTimerPill,
            if (isQuickVideoRecording) View.VISIBLE else View.GONE
        )
        // Riposiziona pannelli Stili e Impostazioni preservando SEMPRE lo stato reale di visibilità (fix apertura automatica all'avvio!)
        val stylesRoot = binding.stylesPanelInclude.root
        val settingsRoot = binding.settingsPanelInclude.root
        val stylesVis = if (isStylesPanelVisible) View.VISIBLE else View.GONE
        val settingsVis = if (isSettingsPanelVisible) View.VISIBLE else View.GONE

        if (landscape) {
            if (stylesRoot.parent !== binding.rootLayout) {
                (stylesRoot.parent as? ViewGroup)?.removeView(stylesRoot)
                binding.rootLayout.addView(stylesRoot)
            }
            stylesRoot.setBackgroundResource(R.drawable.bg_unified_panel)
            stylesRoot.elevation = dp(16).toFloat()
            rootSet.clear(R.id.stylesPanelInclude)
            rootSet.constrainWidth(R.id.stylesPanelInclude, ConstraintSet.MATCH_CONSTRAINT)
            rootSet.constrainHeight(R.id.stylesPanelInclude, ConstraintSet.WRAP_CONTENT)
            rootSet.connect(R.id.stylesPanelInclude, ConstraintSet.START, R.id.viewfinderChromeLayer, ConstraintSet.START, dp(12))
            rootSet.connect(R.id.stylesPanelInclude, ConstraintSet.END, R.id.viewfinderChromeLayer, ConstraintSet.END, dp(12))
            rootSet.connect(R.id.stylesPanelInclude, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, dp(8))
            rootSet.setVisibility(R.id.stylesPanelInclude, stylesVis)
        } else {
            if (stylesRoot.parent !== binding.bottomDockSlot) {
                (stylesRoot.parent as? ViewGroup)?.removeView(stylesRoot)
                binding.bottomDockSlot.addView(
                    stylesRoot,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.CENTER_VERTICAL
                    )
                )
            }
            stylesRoot.setBackgroundColor(ContextCompat.getColor(this, R.color.black))
            stylesRoot.elevation = 0f
        }

        // Impostazioni resta sempre in rootLayout centrato su viewfinderChromeLayer (sopra modeBarHost in 4:3 e 16:9!)
        rootSet.clear(R.id.settingsPanelInclude)
        rootSet.constrainWidth(R.id.settingsPanelInclude, ConstraintSet.MATCH_CONSTRAINT)
        rootSet.constrainHeight(R.id.settingsPanelInclude, ConstraintSet.MATCH_CONSTRAINT)
        rootSet.connect(R.id.settingsPanelInclude, ConstraintSet.TOP, R.id.viewfinderChromeLayer, ConstraintSet.TOP, dp(12))
        rootSet.connect(R.id.settingsPanelInclude, ConstraintSet.BOTTOM, R.id.viewfinderChromeLayer, ConstraintSet.BOTTOM, dp(12))
        rootSet.connect(R.id.settingsPanelInclude, ConstraintSet.START, R.id.viewfinderChromeLayer, ConstraintSet.START, dp(12))
        rootSet.connect(R.id.settingsPanelInclude, ConstraintSet.END, R.id.viewfinderChromeLayer, ConstraintSet.END, dp(12))
        rootSet.setVisibility(R.id.settingsPanelInclude, settingsVis)

        rootSet.applyTo(binding.rootLayout)
        stylesRoot.visibility = stylesVis
        settingsRoot.visibility = settingsVis
        binding.pixelStylesOverlay.root.visibility = stylesVis
        binding.primaryControlsTray.visibility = if (!landscape && isStylesPanelVisible) View.INVISIBLE else View.VISIBLE
        if (!isQuickVideoRecording) {
            binding.quickVideoTimerPill.visibility = View.GONE
        }

        // 2. Orienta e posiziona Ingranaggio e Stili (46x46dp identici in entrambi gli orientamenti):
        //    - Orizzontale: Ingranaggio SU (in alto a sinistra) e Stili SOTTO (in basso a sinistra)
        //    - Verticale: Stili a sinistra e Ingranaggio a destra
        ensureChildOrder(
            binding.topBarRow2,
            if (landscape) {
                listOf(binding.btnCameraSettings, binding.topBarRow2Spacer, binding.btnStylesToggle)
            } else {
                listOf(binding.btnStylesToggle, binding.topBarRow2Spacer, binding.btnCameraSettings)
            }
        )

        if (landscape) {
            binding.topBar.minimumWidth = dp(58)
            binding.topBar.gravity = android.view.Gravity.CENTER_HORIZONTAL
            binding.topBarRow2.orientation = LinearLayout.VERTICAL
            binding.topBarRow2.gravity = android.view.Gravity.CENTER_HORIZONTAL
            binding.topBarRow2.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            binding.btnCameraSettings.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            binding.topBarRow2Spacer.layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
            binding.btnStylesToggle.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        } else {
            binding.topBar.minimumWidth = 0
            binding.topBar.gravity = android.view.Gravity.NO_GRAVITY
            binding.topBarRow2.orientation = LinearLayout.HORIZONTAL
            binding.topBarRow2.gravity = android.view.Gravity.CENTER_VERTICAL
            binding.topBarRow2.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            binding.btnStylesToggle.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            binding.topBarRow2Spacer.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            binding.btnCameraSettings.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        }

        // 2b. Barra modalità con dimensioni/font/centratura identici in entrambi gli orientamenti
        if (landscape) {
            reparentModeBar(binding.photoModeBar, binding.photoSubModeVerticalScroll)
            reparentModeBar(binding.videoModeBar, binding.videoSubModeVerticalScroll)
            styleModeBarPills(binding.photoModeBar, vertical = true)
            styleModeBarPills(binding.videoModeBar, vertical = true)
        } else {
            reparentModeBar(binding.photoModeBar, binding.photoSubModeScroll)
            reparentModeBar(binding.videoModeBar, binding.videoSubModeScroll)
            styleModeBarPills(binding.photoModeBar, vertical = false)
            styleModeBarPills(binding.videoModeBar, vertical = false)
        }
        syncModeScrollVisibility()

        // 3. Plancia otturatore con DIMENSIONI 100% UNIFICATE tra Verticale e Orizzontale:
        //    Otturatore 86dp | Cambio camera 54dp | Rullino 54dp | Condividi 44dp | Zoom+ 68x44dp | Foto/Video 176x44dp
        val shutterSet = ConstraintSet()
        shutterSet.clone(binding.shutterRow)
        shutterSet.clear(R.id.btnGallery)
        shutterSet.clear(R.id.btnQuickShareToggle)
        shutterSet.clear(R.id.btnMagicCapture)
        shutterSet.clear(R.id.magicShutterRing)
        shutterSet.clear(R.id.btnShutter)
        shutterSet.clear(R.id.quickVideoLockPill)
        shutterSet.clear(R.id.btnOneHandZoom)
        shutterSet.clear(R.id.btnSwitchCamera)

        if (landscape) {
            binding.bottomControls.orientation = LinearLayout.HORIZONTAL
            binding.bottomControls.gravity = android.view.Gravity.CENTER_VERTICAL

            binding.shutterRow.layoutParams = LinearLayout.LayoutParams(
                dp(102),
                LinearLayout.LayoutParams.MATCH_PARENT
            )

            // Esterno in alto: Cambio fotocamera squircle grande (60x60dp)
            shutterSet.constrainWidth(R.id.btnSwitchCamera, dp(60))
            shutterSet.constrainHeight(R.id.btnSwitchCamera, dp(60))
            shutterSet.connect(R.id.btnSwitchCamera, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, dp(8))
            shutterSet.connect(R.id.btnSwitchCamera, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            shutterSet.connect(R.id.btnSwitchCamera, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            // Interno superiore: Zoom+ squircle 50x50dp centrato tra Cambio fotocamera e Otturatore
            shutterSet.constrainWidth(R.id.btnOneHandZoom, dp(50))
            shutterSet.constrainHeight(R.id.btnOneHandZoom, dp(50))
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.TOP, R.id.btnSwitchCamera, ConstraintSet.BOTTOM, dp(4))
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.BOTTOM, R.id.btnShutter, ConstraintSet.TOP, dp(4))
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            // Centro: Otturatore 90x90dp
            shutterSet.constrainWidth(R.id.btnShutter, dp(90))
            shutterSet.constrainHeight(R.id.btnShutter, dp(90))
            shutterSet.connect(R.id.btnShutter, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            shutterSet.connect(R.id.btnShutter, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            shutterSet.connect(R.id.btnShutter, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            shutterSet.connect(R.id.btnShutter, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            shutterSet.constrainWidth(R.id.magicShutterRing, dp(100))
            shutterSet.constrainHeight(R.id.magicShutterRing, dp(100))
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.TOP, R.id.btnShutter, ConstraintSet.TOP)
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.BOTTOM, R.id.btnShutter, ConstraintSet.BOTTOM)
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.START, R.id.btnShutter, ConstraintSet.START)
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.END, R.id.btnShutter, ConstraintSet.END)

            shutterSet.constrainWidth(R.id.quickVideoLockPill, dp(52))
            shutterSet.constrainHeight(R.id.quickVideoLockPill, dp(52))
            shutterSet.connect(R.id.quickVideoLockPill, ConstraintSet.TOP, R.id.btnShutter, ConstraintSet.BOTTOM, dp(18))
            shutterSet.connect(R.id.quickVideoLockPill, ConstraintSet.START, R.id.btnShutter, ConstraintSet.START)
            shutterSet.connect(R.id.quickVideoLockPill, ConstraintSet.END, R.id.btnShutter, ConstraintSet.END)

            // Interno inferiore: Condividi squircle 50x50dp centrato tra Otturatore e Galleria (speculare a Zoom+)
            shutterSet.constrainWidth(R.id.btnQuickShareToggle, dp(50))
            shutterSet.constrainHeight(R.id.btnQuickShareToggle, dp(50))
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.TOP, R.id.btnShutter, ConstraintSet.BOTTOM, dp(4))
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.BOTTOM, R.id.btnGallery, ConstraintSet.TOP, dp(4))
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

            // Esterno in basso: Galleria squircle grande (60x60dp, r=18dp)
            shutterSet.constrainWidth(R.id.btnGallery, dp(60))
            shutterSet.constrainHeight(R.id.btnGallery, dp(60))
            shutterSet.connect(R.id.btnGallery, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, dp(8))
            shutterSet.connect(R.id.btnGallery, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            shutterSet.connect(R.id.btnGallery, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            binding.btnGallery.radius = dp(18).toFloat()

            binding.bottomDockSlot.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            ).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            binding.primaryControlsTray.apply {
                animate().cancel()
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
                translationY = 0f
                visibility = View.VISIBLE
            }
            // Selettore minimal Video (SOPRA) | Foto (SOTTO) con soli simboli in VERTICALE (44x132dp)
            binding.primaryModeSwitch.orientation = LinearLayout.VERTICAL
            ensureChildOrder(
                binding.primaryModeSwitch,
                listOf(binding.btnPrimaryVideo, binding.btnPrimaryPhoto)
            )
            binding.primaryModeSwitch.layoutParams = LinearLayout.LayoutParams(dp(44), dp(132)).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                marginStart = dp(6)
                topMargin = 0
            }
            binding.btnPrimaryVideo.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            binding.btnPrimaryPhoto.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            binding.tvStatus.visibility = View.GONE
        } else {
            binding.bottomControls.orientation = LinearLayout.VERTICAL
            binding.bottomControls.gravity = android.view.Gravity.CENTER

            binding.shutterRow.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(108)
            )

            // Esterno a sinistra: Galleria squircle grande (62x62dp, r=18dp)
            shutterSet.constrainWidth(R.id.btnGallery, dp(62))
            shutterSet.constrainHeight(R.id.btnGallery, dp(62))
            shutterSet.connect(R.id.btnGallery, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, dp(12))
            shutterSet.connect(R.id.btnGallery, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            shutterSet.connect(R.id.btnGallery, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            binding.btnGallery.radius = dp(18).toFloat()

            // Interno a sinistra: Condividi squircle 50x50dp centrato perfettamente tra Galleria e Otturatore
            shutterSet.constrainWidth(R.id.btnQuickShareToggle, dp(50))
            shutterSet.constrainHeight(R.id.btnQuickShareToggle, dp(50))
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.START, R.id.btnGallery, ConstraintSet.END, dp(4))
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.END, R.id.btnShutter, ConstraintSet.START, dp(4))
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            shutterSet.connect(R.id.btnQuickShareToggle, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            // Centro: Otturatore 90x90dp
            shutterSet.constrainWidth(R.id.btnShutter, dp(90))
            shutterSet.constrainHeight(R.id.btnShutter, dp(90))
            shutterSet.connect(R.id.btnShutter, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            shutterSet.connect(R.id.btnShutter, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            shutterSet.connect(R.id.btnShutter, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            shutterSet.connect(R.id.btnShutter, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            shutterSet.constrainWidth(R.id.magicShutterRing, dp(100))
            shutterSet.constrainHeight(R.id.magicShutterRing, dp(100))
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.START, R.id.btnShutter, ConstraintSet.START)
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.END, R.id.btnShutter, ConstraintSet.END)
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.TOP, R.id.btnShutter, ConstraintSet.TOP)
            shutterSet.connect(R.id.magicShutterRing, ConstraintSet.BOTTOM, R.id.btnShutter, ConstraintSet.BOTTOM)

            shutterSet.constrainWidth(R.id.quickVideoLockPill, dp(52))
            shutterSet.constrainHeight(R.id.quickVideoLockPill, dp(52))
            shutterSet.connect(R.id.quickVideoLockPill, ConstraintSet.END, R.id.btnShutter, ConstraintSet.START, dp(28))
            shutterSet.connect(R.id.quickVideoLockPill, ConstraintSet.TOP, R.id.btnShutter, ConstraintSet.TOP)
            shutterSet.connect(R.id.quickVideoLockPill, ConstraintSet.BOTTOM, R.id.btnShutter, ConstraintSet.BOTTOM)

            // Interno a destra: Zoom+ squircle 50x50dp centrato perfettamente tra Otturatore e Cambio Fotocamera (gemello di Condividi)
            shutterSet.constrainWidth(R.id.btnOneHandZoom, dp(50))
            shutterSet.constrainHeight(R.id.btnOneHandZoom, dp(50))
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.START, R.id.btnShutter, ConstraintSet.END, dp(4))
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.END, R.id.btnSwitchCamera, ConstraintSet.START, dp(4))
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            shutterSet.connect(R.id.btnOneHandZoom, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            // Esterno a destra: Cambio Fotocamera squircle grande (62x62dp, r=18dp)
            shutterSet.constrainWidth(R.id.btnSwitchCamera, dp(62))
            shutterSet.constrainHeight(R.id.btnSwitchCamera, dp(62))
            shutterSet.connect(R.id.btnSwitchCamera, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, dp(12))
            shutterSet.connect(R.id.btnSwitchCamera, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            shutterSet.connect(R.id.btnSwitchCamera, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)

            binding.bottomDockSlot.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(88) + insetBottomPx + dp(10)
            )
            binding.primaryControlsTray.apply {
                animate().cancel()
                alpha = if (isStylesPanelVisible) 0f else 1f
                scaleX = 1f
                scaleY = 1f
                translationY = 0f
                visibility = if (isStylesPanelVisible) View.INVISIBLE else View.VISIBLE
            }
            // Selettore minimal Foto | Video con soli simboli stile Google Camera (132x44dp)
            binding.primaryModeSwitch.orientation = LinearLayout.HORIZONTAL
            ensureChildOrder(
                binding.primaryModeSwitch,
                listOf(binding.btnPrimaryPhoto, binding.btnPrimaryVideo)
            )
            binding.primaryModeSwitch.layoutParams = LinearLayout.LayoutParams(
                dp(132), dp(44)
            ).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                marginStart = 0
                topMargin = dp(6)
            }
            binding.btnPrimaryPhoto.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f
            )
            binding.btnPrimaryVideo.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f
            )
            binding.tvStatus.visibility = View.VISIBLE
        }
        shutterSet.setVisibility(R.id.btnMagicCapture, View.GONE)
        shutterSet.setVisibility(
            R.id.quickVideoLockPill,
            if (isQuickVideoRecording && !isQuickVideoLocked) View.VISIBLE else View.GONE
        )
        shutterSet.setVisibility(R.id.magicShutterRing, View.GONE)
        shutterSet.applyTo(binding.shutterRow)
        binding.btnMagicCapture.visibility = View.GONE
        if (!isQuickVideoRecording || isQuickVideoLocked) {
            binding.quickVideoLockPill.visibility = View.GONE
        }
        updateOneHandZoomVisibility()

        // 4. Capsula lenti zoom (orizzontale in verticale, verticale sul bordo destro in orizzontale)
        configureLensCapsuleOrientation(landscape)
        if (!fromRotation) {
            lensNumbersRotationAnimator?.cancel()
            setLensNumbersRotationImmediate(0f)
        }

        // 5. Adatta barra verticale zoom live + mirino PiP (in orizzontale li sposta a sinistra della capsula zoom verticale)
        val trackLp = binding.verticalZoomTrack.layoutParams as FrameLayout.LayoutParams
        trackLp.height = if (landscape) dp(154) else dp(188)
        trackLp.bottomMargin = if (landscape) dp(24) else dp(56)
        trackLp.marginEnd = if (landscape) dp(72) else dp(12)
        binding.verticalZoomTrack.layoutParams = trackLp
        applyZoomMinimapSize(animate = false)

        binding.btnOneHandZoom.forceLayout()
        binding.btnPrimaryPhoto.forceLayout()
        binding.btnPrimaryVideo.forceLayout()
        binding.primaryModeSwitch.forceLayout()
        binding.modeBarHost.forceLayout()

        applySafeInsetsPadding(landscape)
        updateViewfinderDimensions()
        binding.rootLayout.requestLayout()
        centerActiveModePill(immediate = fromRotation)

        if (animate && fromRotation) {
            runSynchronizedRotationChoreography(toLandscape = landscape, rotationDeltaDeg = rotationDeltaDeg)
        }
    }

    private fun showViewfinderCornerMask() {
        binding.gridOverlay.cornerMaskRadiusPx = dp(22).toFloat()
        binding.gridOverlay.invalidate()
    }

    private fun hideViewfinderCornerMask() {
        // La maschera 22dp in GridOverlayView resta sempre attiva a costo zero per impedire angoli squadrati
        binding.viewfinderCornerMask.visibility = View.GONE
    }

    private fun ensureViewfinderRoundedCorners() {
        val radiusPx = dp(22).toFloat()
        val roundedProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                if (view.width > 0 && view.height > 0) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
        }
        binding.viewfinderCard.radius = radiusPx
        binding.viewfinderCard.clipToOutline = true
        binding.viewfinderCard.outlineProvider = roundedProvider
        binding.viewfinderCard.invalidateOutline()

        binding.viewfinderContent.clipToOutline = true
        binding.viewfinderContent.outlineProvider = roundedProvider
        binding.viewfinderContent.invalidateOutline()

        binding.ivTransitionSnapshot.clipToOutline = true
        binding.ivTransitionSnapshot.outlineProvider = roundedProvider
        binding.ivTransitionSnapshot.invalidateOutline()

        binding.gridOverlay.cornerMaskRadiusPx = radiusPx
    }

    private fun isWide16x9ViewfinderActive(): Boolean {
        val isVideoPipeline = isVideoMode || isMagicCaptureMode
        return isVideoPipeline || photoAspectRatio == PhotoAspectRatio.RATIO_16_9
    }

    private fun getPortraitWideBottomMarginPx(): Int {
        val measured = binding.bottomDockSlot.height
        val fallback = dp(88) + insetBottomPx + dp(10)
        return (if (measured > 0) measured else fallback) + dp(2)
    }

    private fun getLandscapeWideEndMarginPx(): Int {
        val measured = binding.bottomDockSlot.width
        val fallback = dp(50) + insetRightPx + dp(8)
        return (if (measured > 0) measured else fallback) + dp(2)
    }

    private fun updateWideControlsBackdrop(isWide: Boolean) {
        if (isWide) {
            if (isLandscapeUi) {
                binding.modeBarHost.setBackgroundResource(R.drawable.bg_wide_modebar_scrim_landscape)
                binding.shutterRow.setBackgroundResource(R.drawable.bg_wide_shutter_scrim_landscape)
            } else {
                binding.modeBarHost.setBackgroundResource(R.drawable.bg_wide_modebar_scrim_portrait)
                binding.shutterRow.setBackgroundResource(R.drawable.bg_wide_shutter_scrim_portrait)
            }
        } else {
            binding.modeBarHost.background = null
            binding.shutterRow.background = null
        }
    }

    private fun updateViewfinderDimensions(animate: Boolean = false) {
        ensureViewfinderRoundedCorners()
        val isWide = isWide16x9ViewfinderActive()
        updateWideControlsBackdrop(isWide)

        val stageLp = binding.previewStage.layoutParams as? ConstraintLayout.LayoutParams
        val cardLp = binding.viewfinderCard.layoutParams as ConstraintLayout.LayoutParams

        // Foto 4:3 -> 3:4 completo in verticale / 4:3 completo in orizzontale sopra/accanto a modeBarHost;
        // Video 16:9 e Foto 16:9 -> taglio unico esteso dietro modeBarHost + shutterRow con angoli arrotondati 22dp!
        val nextRatio = when {
            !isWide -> if (isLandscapeUi) "4:3" else "3:4"
            isLandscapeUi -> "16:9"
            else -> null
        }

        val targetStageBottom = if (!isLandscapeUi && isWide) ConstraintLayout.LayoutParams.PARENT_ID else ConstraintLayout.LayoutParams.UNSET
        val targetStageBottomToTop = if (!isLandscapeUi && !isWide) R.id.modeBarHost else ConstraintLayout.LayoutParams.UNSET
        val targetStageBottomMargin = if (!isLandscapeUi && isWide) getPortraitWideBottomMarginPx() else 0

        val targetStageEnd = if (isLandscapeUi && isWide) ConstraintLayout.LayoutParams.PARENT_ID else ConstraintLayout.LayoutParams.UNSET
        val targetStageEndToStart = if (isLandscapeUi && !isWide) R.id.modeBarHost else ConstraintLayout.LayoutParams.UNSET
        val targetStageEndMargin = if (isLandscapeUi && isWide) getLandscapeWideEndMarginPx() else 0

        val stageNeedsChange = stageLp != null && (
            if (isLandscapeUi) {
                stageLp.endToEnd != targetStageEnd ||
                    stageLp.endToStart != targetStageEndToStart ||
                    stageLp.marginEnd != targetStageEndMargin
            } else {
                stageLp.bottomToBottom != targetStageBottom ||
                    stageLp.bottomToTop != targetStageBottomToTop ||
                    stageLp.bottomMargin != targetStageBottomMargin
            }
        )
        val cardNeedsChange = cardLp.dimensionRatio != nextRatio

        if (animate && (stageNeedsChange || cardNeedsChange)) {
            val frame = ChangeBounds().apply {
                addTarget(binding.previewStage)
                addTarget(binding.viewfinderCard)
                addTarget(binding.viewfinderContent)
                addTarget(binding.ivTransitionSnapshot)
                addTarget(binding.gridOverlay)
            }
            val picture = ChangeImageTransform().apply { addTarget(binding.ivTransitionSnapshot) }
            val growing = TransitionSet().apply {
                ordering = TransitionSet.ORDERING_TOGETHER
                addTransition(frame)
                addTransition(picture)
                duration = 250L
                interpolator = iosInterpolator
            }
            TransitionManager.beginDelayedTransition(binding.rootLayout, growing)
        }

        if (stageNeedsChange && stageLp != null) {
            if (isLandscapeUi) {
                stageLp.endToEnd = targetStageEnd
                stageLp.endToStart = targetStageEndToStart
                stageLp.marginEnd = targetStageEndMargin
                stageLp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                stageLp.bottomToTop = ConstraintLayout.LayoutParams.UNSET
                stageLp.bottomMargin = 0
            } else {
                stageLp.bottomToBottom = targetStageBottom
                stageLp.bottomToTop = targetStageBottomToTop
                stageLp.bottomMargin = targetStageBottomMargin
                stageLp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                stageLp.endToStart = ConstraintLayout.LayoutParams.UNSET
                stageLp.marginEnd = 0
            }
            binding.previewStage.layoutParams = stageLp
        }

        if (cardNeedsChange) {
            cardLp.dimensionRatio = nextRatio
            binding.viewfinderCard.layoutParams = cardLp
            binding.viewfinderCard.requestLayout()
        }

        binding.viewfinderCard.post { ensureViewfinderRoundedCorners() }
    }

    override fun onStart() {
        super.onStart()
        registerMediaStoreObserver()
    }

    override fun onStop() {
        unregisterMediaStoreObserver()
        cameraWasStopped = true
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Permesso concesso dalle Impostazioni: Android non avvisa, lo si scopre solo rientrando
        if (binding.permissionOverlay.visibility == View.VISIBLE &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            onCameraPermissionGranted()
        }
        orientationListener?.enable()
        val liveLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (liveLandscape != isLandscapeUi) {
            val prevRatio = photoAspectRatio
            isLandscapeUi = liveLandscape
            photoAspectRatio = getActiveOrientationPhotoAspectRatio()
            applyOrientationLayout(isLandscapeUi, animate = false)
            updateSettingsPanelUi()
            if (!isVideoMode && photoAspectRatio != prevRatio && cameraProvider != null) {
                bindCameraUseCases(animateTransition = false)
                needsRebindOnResume = false
            }
        }
        if (cameraProvider != null && (needsRebindOnResume || viewfinderWasTaken())) {
            bindCameraUseCases(animateTransition = false)
        } else {
            // Al rientro un'altra app potrebbe tenersi ancora la fotocamera: si controlla anche qui
            camera?.let { watchViewfinder(it) }
            if (cameraWasStopped) restoreCameraAfterReturn()
        }
        cameraWasStopped = false
        needsRebindOnResume = false
        if (currentLensTextRotationDeg != 0f && lensNumbersRotationAnimator?.isRunning != true) {
            setLensNumbersRotationImmediate(0f)
        }
        registerOrientationSensor(highRate = isZoomMinimapVisible)
        verifyOrRefreshLastSavedMedia()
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

    /**
     * La fotocamera è appena partita, e parte sempre da 1x: le si chiede lo zoom che c'era. Oltre 15x prima si lascia
     * passare un'immagine ampia: è il contorno della miniatura, che altrimenti non ci sarebbe.
     */
    private fun sendZoomAfterStart() {
        dropWideLook()
        val follower = zoomFollower
        val wanted = desiredZoomRatio
        if (follower == null || wanted < 14.5f || !viewfinderDrawsMiniature()) {
            applyHybridZoom(wanted, allowMicroCrossfade = false)
            return
        }
        applyHybridZoom(wanted, allowMicroCrossfade = false, skipCameraDispatch = true)
        lastSentRearHwZoom = 1f
        lastAeState = CaptureResult.CONTROL_AE_STATE_INACTIVE
        val until = SystemClock.elapsedRealtime() + 2_000L
        val look = object : Runnable {
            var seenAt = 0L
            override fun run() {
                if (wideLook !== this) return
                val now = SystemClock.elapsedRealtime()
                if (seenAt == 0L && follower.hasWide) seenAt = now
                // Le prime immagini possono essere bruciate o buie: si aspetta un attimo che l'esposizione si assesti
                val settled = lastAeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                    lastAeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                    lastAeState == CaptureResult.CONTROL_AE_STATE_LOCKED
                val ready = seenAt != 0L && (settled || now - seenAt >= 400L)
                if (ready || now >= until) endWideLook() else mainHandler.postDelayed(this, 12L)
            }
        }
        wideLook = look
        // Solo dopo che il mirino ha dimenticato le immagini di prima
        follower.executor.execute { mainHandler.post(look) }
    }

    /** Fine dello sguardo ampio: la fotocamera va allo zoom scelto. Lo chiede anche chi sta per scattare, registrare o uscire. */
    private fun endWideLook() {
        if (wideLook == null) return
        dropWideLook()
        // Se intanto si è toccato lo zoom, ci ha già pensato quel tocco
        if (zoomAnimator?.isRunning != true && !isSmoothZoomLoopRunning) applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false)
    }

    private fun dropWideLook() {
        wideLook?.let { mainHandler.removeCallbacks(it) }
        wideLook = null
    }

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
            isVideoMode || isMagicCaptureMode -> videoCapture == null
            else -> imageCapture == null
        }
        return shutterMissing || !provider.isBound(preview)
    }

    override fun onPause() {
        endWideLook()
        keepLensMemory()
        savePreferences()
        cancelCountdown()
        lensNumbersRotationAnimator?.cancel()
        lensNumbersRotationAnimator = null
        lensPillIndicatorAnimator?.cancel()
        lensPillIndicatorAnimator = null
        cancelActiveZoomTransition(resetPreviewScale = true)
        mainHandler.removeCallbacks(zoomSyncWatchdogRunnable)
        mainHandler.removeCallbacks(zoomProbe)
        if (autoNightShotActive) {
            autoNightShotActive = false
            mainHandler.removeCallbacks(autoNightCaptureRunnable)
            isCapturing = false
            needsRebindOnResume = true
        }
        mainHandler.removeCallbacks(lensHoldActivateRunnable)
        mainHandler.removeCallbacks(normalScreenRunnable)
        setPreviewRate(fast = false)
        mainHandler.removeCallbacks(quickVideoLongPressRunnable)
        mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
        mainHandler.removeCallbacks(quickTimerBlinkRunnable)
        binding.quickVideoTimerPill.visibility = View.GONE
        quickHoldFingerDown = false
        quickHoldTriggered = false
        isQuickVideoRecording = false
        isQuickVideoLocked = false
        pendingStartQuickVideoAfterBind = false
        quickVideoPendingStopOnStart = false
        isQuickVideoRebindSession = false
        hideQuickVideoLockPill(animate = false)
        restoreQuickVideoUiChrome()
        // Uscendo a metà di un cambio di modalità la fotocamera è ancora quella di prima: la si riapre al rientro
        if (pendingRebindRunnable != null) needsRebindOnResume = true
        pendingRebindRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRebindRunnable = null
        pendingCenterModePillRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingCenterModePillRunnable = null
        mainHandler.removeCallbacks(revealRunnable)
        waitingForReveal = false
        activeTransitionStyle = CameraTransitionStyle.NONE
        binding.ivTransitionSnapshot.animate().cancel()
        clearTransitionSnapshot()
        binding.transitionBackdrop.animate().cancel()
        binding.transitionBackdrop.visibility = View.GONE
        hideViewfinderCornerMask()
        isLensHoldSliderActive = false
        activeLensTouchView = null
        cancelLensCapsuleMorphImmediate()
        stopSmoothZoomLoop()
        clearZoomSeamOverlayImmediate()
        mainHandler.removeCallbacks(teleAutoRefocusRunnable)
        mainHandler.removeCallbacks(releaseTransientAwbLockRunnable)
        mainHandler.removeCallbacks(refreshColorHarmonyPreviewRunnable)
        mainHandler.removeCallbacks(applyLowLightControlsRunnable)
        stopMinimapLiveFeed()
        exitDualStreamZoomImmediate(rebindCameraX = false)
        isTransientAwbLockActive = false
        mainHandler.removeCallbacks(magicAnalyzeRunnable)
        binding.magicShutterRing.isRecordingAnimation = false
        resetZoomStabilizationLock(animate = false)
        if (activeRecording != null) {
            activeRecording?.stop()
            activeRecording = null
        }
        orientationListener?.disable()
        sensorManager?.unregisterListener(this)
        isSensorHighRate = false
        super.onPause()
    }

    override fun onDestroy() {
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(displayFlipListener)
        resetAddMeSession(showFeedback = false)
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
        portraitBokehEngine.close()
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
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
        if (isQuickVideoRecording) {
            haptics.confirm(binding.btnShutter)
            pulseTapAnimation(binding.btnShutter)
            stopQuickVideoRecording()
            return
        }
        finishPendingRebind()
        if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning) {
            flushSmoothZoomForCapture()
        }
        val shutterView = binding.btnShutter
        pulseTapAnimation(shutterView)
        setQuickShareDockVisible(false)
        setZoomWheelVisible(false)
        setSettingsPanelVisible(false)
        setStylesPanelVisible(false)
        setMagicPanelVisible(false)
        if (isMagicCaptureMode || isVideoMode) {
            haptics.confirm(shutterView)
            toggleVideoRecording()
        } else {
            haptics.shutter(shutterView)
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
        if (isFrontCamera) {
            val target = if (zoomIn) getFrontSecondaryZoomRatio() else getFrontWideZoomRatio()
            haptics.tick(binding.previewView)
            smoothAnimateZoomTo(target)
            return
        }
        val factor = if (zoomIn) 1.18f else (1f / 1.18f)
        val minAllowed = getEffectiveMinDisplayZoom()
        val maxAllowed = getEffectiveMaxDisplayZoom()
        val baseZ = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
        val nextZoom = (baseZ * factor).coerceIn(minAllowed, maxAllowed)
        if (abs(nextZoom - baseZ) < 0.005f) return
        setSmoothZoomTarget(nextZoom, isScrubbing = false)
        showZoomBadge(nextZoom, forceDuringRecording = true)
        haptics.tick(binding.previewView)
        if (continuousAutoFocusEnabled && manualFocusDist == null && !isAfAeLocked) {
            scheduleAutoRefocus(280L)
        }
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
        val addMeAlignActive = !isVideoMode && currentPhotoMode == PhotoMode.ADD_ME && addMeStep == 2
        val follower = zoomFollower?.takeIf { it.keepsWide }
        val trackZoomMap = !isFrontCamera && (isZoomMinimapVisible || desiredZoomRatio >= 3.5f || follower != null)
        if (!gridMode.showLevel && !addMeAlignActive && !trackZoomMap) return

        val gx: Float
        val gy: Float
        val dispRot = getCurrentDisplayRotation()
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                follower?.motion?.add(event.timestamp, rotationMatrix)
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
                    val isWide16x9 = isVideoMode || isMagicCaptureMode || photoAspectRatio == PhotoAspectRatio.RATIO_16_9
                    val baseFovHRad = when {
                        isLandscapeUi -> 1.18f
                        isWide16x9 -> 0.70f
                        else -> 0.92f
                    }
                    val baseFovVRad = when {
                        !isLandscapeUi -> 1.18f
                        isWide16x9 -> 0.70f
                        else -> 0.92f
                    }
                    val minimapFovZoom = binding.zoomMinimapView.displayFovZoom.coerceAtLeast(1.0f)
                    val refFovH = (baseFovHRad / minimapFovZoom).coerceAtLeast(0.03f)
                    val refFovV = (baseFovVRad / minimapFovZoom).coerceAtLeast(0.03f)

                    val targetOffX = (deltaHorizRad / refFovH).coerceIn(-1.5f, 1.5f)
                    val targetOffY = (-deltaVertRad / refFovV).coerceIn(-1.5f, 1.5f)
                    zoomMapSmoothOffX = zoomMapSmoothOffX * 0.54f + targetOffX * 0.46f
                    zoomMapSmoothOffY = zoomMapSmoothOffY * 0.54f + targetOffY * 0.46f

                    if (prevSensorTsNs > 0L) {
                        val dtSec = ((event.timestamp - prevSensorTsNs) / 1_000_000_000.0).toFloat()
                        if (dtSec in 0.002f..0.25f) {
                            val cosAng = (lx * prevSensorLookX + ly * prevSensorLookY + lz * prevSensorLookZ)
                                .coerceIn(-1f, 1f)
                            val degStep = Math.toDegrees(kotlin.math.acos(cosAng.toDouble())).toFloat()
                            val vel = degStep / dtSec
                            smoothedAngVelDegPerSec = smoothedAngVelDegPerSec * 0.78f + vel * 0.22f
                        }
                    }
                    prevSensorLookX = lx
                    prevSensorLookY = ly
                    prevSensorLookZ = lz
                    prevSensorTsNs = event.timestamp

                    binding.zoomMinimapView.setOrientationOffset(zoomMapSmoothOffX, zoomMapSmoothOffY)
                    binding.zoomMinimapView.isStabilized = isZoomStabilizationLocked || (smoothedAngVelDegPerSec < 3.2f)

                    // Stabilizzazione elettronica live del mirino (Digital Gimbal Lock) quando l'utente blocca la Stabilizzazione dello zoom
                    if (isZoomStabilizationLocked && isZoomStabilizationActive && hasZoomStabRefOrientation) {
                        val sDotLook = (lx * zoomStabRefLook[0] + ly * zoomStabRefLook[1] + lz * zoomStabRefLook[2])
                            .coerceIn(-1f, 1f)
                        val sDotRight = lx * zoomStabRefRight[0] + ly * zoomStabRefRight[1] + lz * zoomStabRefRight[2]
                        val sDotUp = lx * zoomStabRefUp[0] + ly * zoomStabRefUp[1] + lz * zoomStabRefUp[2]

                        val sHorizRad = atan2(sDotRight.toDouble(), sDotLook.toDouble()).toFloat()
                        val sVertRad = atan2(sDotUp.toDouble(), sDotLook.toDouble()).toFloat()

                        val pw = binding.previewView.width.toFloat()
                        val ph = binding.previewView.height.toFloat()
                        if (pw > 0f && ph > 0f) {
                            val liveZoom = desiredZoomRatio.coerceAtLeast(1.0f)
                            val liveFovH = (baseFovHRad / liveZoom).coerceAtLeast(0.012f)
                            val liveFovV = (baseFovVRad / liveZoom).coerceAtLeast(0.012f)
                            val extraMarginFrac = (getZoomStabBufferScale() - 1.0f) * 0.46f
                            val maxShiftX = pw * extraMarginFrac
                            val maxShiftY = ph * extraMarginFrac

                            // Compensa il tremolio della mano in contro-fase (mantenendo la scena ferma nel mirino)
                            val rawTargetX = (sHorizRad / liveFovH) * pw * 0.78f
                            val rawTargetY = -(sVertRad / liveFovV) * ph * 0.78f

                            // Se l'utente sposta intenzionalmente l'inquadratura oltre il margine, riallinea dolcemente il riferimento
                            if (abs(rawTargetX) > maxShiftX * 0.88f || abs(rawTargetY) > maxShiftY * 0.88f) {
                                blendZoomStabReferenceTowardCurrent(0.14f)
                            }
                            val clampedX = rawTargetX.coerceIn(-maxShiftX, maxShiftX)
                            val clampedY = rawTargetY.coerceIn(-maxShiftY, maxShiftY)
                            zoomStabOffsetPxX = zoomStabOffsetPxX * 0.58f + clampedX * 0.42f
                            zoomStabOffsetPxY = zoomStabOffsetPxY * 0.58f + clampedY * 0.42f
                            if (isDualStreamZoomActive) {
                                binding.dualMainTextureView.translationX = zoomStabOffsetPxX
                                binding.dualMainTextureView.translationY = zoomStabOffsetPxY
                            } else {
                                binding.previewView.translationX = zoomStabOffsetPxX
                                binding.previewView.translationY = zoomStabOffsetPxY
                            }
                        }
                    }
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                gx = event.values[0]
                gy = event.values[1]
            }
            else -> return
        }

        if (!gridMode.showLevel && !addMeAlignActive) return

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

        val rawRoll = -Math.toDegrees(atan2(sx.toDouble(), sy.toDouble())).toFloat()
        smoothedRollDeg = smoothedRollDeg * 0.82f + rawRoll * 0.18f
        if (gridMode.showLevel) {
            binding.gridOverlay.rollAngleDegrees = smoothedRollDeg
            val aligned = abs(smoothedRollDeg) <= 1.5f
            if (aligned && !wasLevelAligned) {
                haptics.tick()
            }
            wasLevelAligned = aligned
        }
        if (addMeAlignActive) {
            val delta = smoothedRollDeg - addMeFirstShotRollDeg
            val addMeAligned = abs(delta) <= 2.2f
            binding.addMeOverlay.rollDeltaDegrees = delta
            binding.addMeOverlay.isAlignedWithFirstShot = addMeAligned
            if (addMeAligned && !wasAddMeRollAligned) {
                haptics.tick()
            }
            wasAddMeRollAligned = addMeAligned
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun animateLayoutChange(durationMs: Long = 320L) {
        TransitionManager.endTransitions(binding.rootLayout)
        val transition = AutoTransition().apply {
            duration = durationMs
            interpolator = iosInterpolator
            // Il mirino resta fuori: la sua copertura sfumata compariva in ritardo, con un quarto di secondo di nero
            excludeTarget(binding.previewStage, true)
            excludeChildren(binding.previewStage, true)
            // Esclude sempre la capsula lenti e i controlli sovrapposti al mirino (Sfocato/Notte/Aggiungimi):
            // evita che ChangeBounds/Fade desincronizzi la pillola bianca o renda semi-trasparente la barra Sfocato!
            excludeTarget(binding.zoomControlContainer, true)
            excludeChildren(binding.zoomControlContainer, true)
            excludeTarget(binding.lensCapsule, true)
            excludeChildren(binding.lensCapsule, true)
            excludeTarget(binding.portraitBokehControls, true)
            excludeChildren(binding.portraitBokehControls, true)
        }
        TransitionManager.beginDelayedTransition(binding.rootLayout, transition)
    }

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
            zoomSyncProcessor = ZoomSyncPreviewProcessor().also { it.viewfinder.warmUp() }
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
                mainHandler.postDelayed({ startViewfinder() }, 1_000L)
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
                showStatus("Errore avvio fotocamera: ${e.message}")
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

    private fun hasPhysicalMacro(): Boolean {
        return discoveredRearSensors.containsKey(RearSensorSlot.MACRO)
    }

    private fun isRearPortraitMode(): Boolean {
        return !isFrontCamera && !isVideoMode && !isMagicCaptureMode && currentPhotoMode == PhotoMode.PORTRAIT
    }

    private fun isRearMacroMode(): Boolean {
        return !isFrontCamera && !isVideoMode && !isMagicCaptureMode && currentPhotoMode == PhotoMode.MACRO
    }

    private fun isRearUwMacroMode(): Boolean {
        return isRearMacroMode() &&
            selectedRearSensor == RearSensorSlot.AUTO &&
            !isMacroOnWideLens() &&
            (discoveredRearSensors.containsKey(RearSensorSlot.ULTRAWIDE) || minZoomRatio <= 0.75f)
    }

    private fun getEffectiveMaxContinuousZoom(): Float {
        if (isVideoMode && !isMagicCaptureMode) {
            return maxHardwareZoomRatio.coerceIn(2.0f, 20.0f)
        }
        if (isRearPortraitMode()) {
            // Ritratto posteriore stile Fotocamera Pixel: range ottico pulito 1x -> 5x (o fino a 3x senza teleobiettivo)
            val teleMax = if (hasPhysicalTelephoto()) max(getMidTelePresetZoom(), 5.0f) else 3.0f
            return teleMax.coerceAtMost(maxHardwareZoomRatio.coerceAtLeast(2.0f))
        }
        if (isRearMacroMode()) {
            // Macro Focus su Ultrawide 48 MP: range pulito 0,5x -> 2x (default 1x) senza saltare sulla lente principale
            return 2.0f
        }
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

    private fun getMacroTargetZoom(): Float {
        // Default 1x (crop centrale 2x sull'Ultrawide 48 MP -> nessuna distorsione, nessuna ombra, stile Pixel Macro Focus!)
        return 1.0f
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
        val wanted = if (videoFps > 30 && !currentCameraSupports60Fps()) 30 else videoFps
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
        videoResolution == VideoResolution.FHD_1080P || !activeCameraRecords4k() -> 1920 to 1080
        else -> 3840 to 2160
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
            isRearUwMacroMode() -> RearSensorSlot.ULTRAWIDE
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
        return isProPanelVisible ||
            manualIso != null ||
            manualShutterNs != null ||
            manualFocusDist != null ||
            wbModeIndex != 0
    }

    private fun resolveExtensionForCurrentPhotoMode(): Int {
        if (isVideoMode || isMagicCaptureMode || isQuickVideoRebindSession) return ExtensionMode.NONE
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

    // Usa la bitmap esattamente trasformata da CameraX (usata solo per Foto<->Video e Flip 3D)
    private fun captureFastPreviewSnapshot(): Bitmap? =
        if (isDualStreamZoomActive && binding.dualMainTextureView.isAvailable) {
            binding.dualMainTextureView.bitmap
        } else {
            binding.previewView.bitmap
        }

    // Sfocatura morbida ultra-rapida (<1ms) stile vetro satinato di Google Camera
    private fun createFrostedSnapshot(src: Bitmap): Bitmap {
        val targetW = (src.width / 10).coerceIn(28, 84)
        val targetH = (src.height / 10).coerceIn(28, 112)
        val small = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        val w = small.width
        val h = small.height
        val pix = IntArray(w * h)
        val tmp = IntArray(w * h)
        small.getPixels(pix, 0, w, 0, 0, w, h)
        val radius = 2
        val span = radius * 2 + 1

        repeat(2) {
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var r = 0
                    var g = 0
                    var b = 0
                    for (k in -radius..radius) {
                        val c = pix[row + (x + k).coerceIn(0, w - 1)]
                        r += (c shr 16) and 0xFF
                        g += (c shr 8) and 0xFF
                        b += c and 0xFF
                    }
                    tmp[row + x] = (0xFF shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                }
            }
            for (x in 0 until w) {
                for (y in 0 until h) {
                    var r = 0
                    var g = 0
                    var b = 0
                    for (k in -radius..radius) {
                        val c = tmp[(y + k).coerceIn(0, h - 1) * w + x]
                        r += (c shr 16) and 0xFF
                        g += (c shr 8) and 0xFF
                        b += c and 0xFF
                    }
                    pix[y * w + x] = (0xFF shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                }
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pix, 0, w, 0, 0, w, h)
        if (small !== src) small.recycle()
        return out
    }

    /** I colori che il mirino aggiunge alle immagini che riceve (lo stile scelto): la sua copertura deve averli uguali. */
    private fun shownColorFilter(): ColorMatrixColorFilter? =
        if (isVideoGlEffectActive || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) null
        else lastAppliedRenderMatrixValues?.let { ColorMatrixColorFilter(it) }

    private fun clearSnapshotBlurEffect() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.ivTransitionSnapshot.setRenderEffect(null)
        }
    }

    /**
     * Copre il mirino mentre la fotocamera si riapre. Si parte sempre dall'ultima immagine, identica a quella che si vede,
     * che si sfoca da sola: cambiando modalità sul posto, passando da una fotocamera all'altra mentre il quadro gira su sé
     * stesso. A scoprirlo ci pensa [revealRunnable], quando la nuova immagine è davvero sullo schermo.
     */
    private fun startCameraTransition(style: CameraTransitionStyle = CameraTransitionStyle.MODE_CHANGE) {
        if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning) {
            // A metà di uno zoom: nella nuova modalità si arriva dove si stava andando, non dove lo si è interrotto
            val goal = zoomGoal()
            cancelActiveZoomTransition(resetPreviewScale = false)
            desiredZoomRatio = goal.coerceIn(getEffectiveMinDisplayZoom(), getEffectiveMaxDisplayZoom())
        }
        mainHandler.removeCallbacks(revealRunnable)

        val snap = binding.ivTransitionSnapshot
        val backdrop = binding.transitionBackdrop
        // Già coperto, o in piena dissolvenza: si riparte da ciò che si vede, senza un salto
        if (snap.visibility != View.VISIBLE || snap.drawable == null || snap.alpha < 0.05f) {
            // Nessuna immagine da sfocare (es. primissimo avvio): si lascia com'è
            val live = captureFastPreviewSnapshot() ?: return
            val frosted = createFrostedSnapshot(live)
            snap.animate().cancel()
            clearSnapshotBlurEffect()
            snap.colorFilter = shownColorFilter()
            if (style == CameraTransitionStyle.ROTATION_MORPH) {
                live.recycle()
                snap.setImageBitmap(frosted)
            } else {
                val blurring = TransitionDrawable(arrayOf(BitmapDrawable(resources, live), BitmapDrawable(resources, frosted)))
                snap.setImageDrawable(blurring)
                blurring.startTransition(MODE_FADE_MS.toInt())
            }
            snap.alpha = 1f
            snap.rotation = 0f
            snap.rotationY = 0f
            snap.translationX = 0f
            // Oltre lo zoom massimo il mirino classico ingrandisce la vista: la copertura parte da lì
            coverScale = binding.previewView.scaleX.coerceAtLeast(1f)
            snap.scaleX = coverScale
            snap.scaleY = coverScale
        } else {
            snap.animate().cancel()
        }
        backdrop.animate().cancel()
        ensureViewfinderRoundedCorners()
        showViewfinderCornerMask()
        snap.cameraDistance = 10000f * resources.displayMetrics.density
        snap.visibility = View.VISIBLE

        waitingForReveal = true
        activeTransitionStyle = style
        transitionStartedMs = SystemClock.elapsedRealtime()

        when (style) {
            CameraTransitionStyle.FLIP_TO_FRONT, CameraTransitionStyle.FLIP_TO_REAR -> {
                val goingFront = (style == CameraTransitionStyle.FLIP_TO_FRONT)
                val outAngle = if (goingFront) 86f else -86f
                val inStartAngle = -outAngle
                transitionMinReadyMs = transitionStartedMs + 410L
                snap.alpha = 1f
                backdrop.alpha = 1f
                backdrop.visibility = View.VISIBLE

                snap.animate()
                    .rotationY(outAngle)
                    .scaleX(0.90f * coverScale)
                    .scaleY(0.90f * coverScale)
                    .alpha(0.76f)
                    .setDuration(170L)
                    .setInterpolator(gcamFlipOutInterpolator)
                    .withEndAction {
                        if (activeTransitionStyle != style) return@withEndAction
                        coverScale = 1f
                        snap.rotationY = inStartAngle
                        snap.scaleX = -0.90f
                        snap.scaleY = 0.90f
                        snap.animate()
                            .rotationY(0f)
                            .scaleX(-1.0f)
                            .scaleY(1.0f)
                            .alpha(1f)
                            .setDuration(240L)
                            .setInterpolator(iosInterpolator)
                            .start()
                    }
                    .start()
            }

            CameraTransitionStyle.ROTATION_MORPH -> {
                transitionMinReadyMs = transitionStartedMs + 310L
                snap.alpha = 1f
                backdrop.alpha = 1f
                backdrop.visibility = View.VISIBLE
                snap.scaleX = 1.018f
                snap.scaleY = 1.018f
                snap.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(420L)
                    .setInterpolator(iosRotationInterpolator)
                    .start()
            }

            else -> {
                transitionMinReadyMs = transitionStartedMs + MODE_FADE_MS
                snap.animate()
                    .alpha(1f)
                    .rotationY(0f)
                    .scaleX(if (snap.scaleX < 0f) -1.03f else 1.03f * coverScale)
                    .scaleY(1.03f * coverScale)
                    .setDuration(MODE_FADE_MS)
                    .setInterpolator(smoothZoomInterpolator)
                    .withEndAction {
                        if (waitingForReveal && activeTransitionStyle == style) {
                            backdrop.alpha = 1f
                            backdrop.visibility = View.VISIBLE
                        }
                    }
                    .start()
            }
        }
        mainHandler.post(revealRunnable)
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
        // I primi fotogrammi possono avere ancora lo zoom di partenza della fotocamera
        if (wideLook != null) return false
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

    private fun fadeOutTransitionSnapshot() {
        val rotation = (activeTransitionStyle == CameraTransitionStyle.ROTATION_MORPH)
        waitingForReveal = false
        activeTransitionStyle = CameraTransitionStyle.NONE
        mainHandler.removeCallbacks(revealRunnable)

        ensureViewfinderRoundedCorners()
        // Rimuove il backdrop nero sotto lo snapshot sfocato così il fade-out dissolve direttamente sul feed live
        binding.transitionBackdrop.animate().cancel()
        binding.transitionBackdrop.visibility = View.GONE

        val snap = binding.ivTransitionSnapshot
        if (snap.visibility != View.VISIBLE) {
            hideViewfinderCornerMask()
            return
        }
        snap.animate().cancel()
        snap.animate()
            .alpha(0f)
            .scaleX(if (snap.scaleX < 0f) -1.0f else coverScale)
            .scaleY(coverScale)
            .rotationY(0f)
            .setDuration(if (rotation) 420L else 260L)
            .setInterpolator(if (rotation) iosRotationInterpolator else iosPressInInterpolator)
            .withEndAction { clearTransitionSnapshot() }
            .start()
    }

    private fun clearTransitionSnapshot() {
        val snap = binding.ivTransitionSnapshot
        clearSnapshotBlurEffect()
        snap.colorFilter = null
        // Non GONE: deve restare impaginata, perché quando la cornice cambia misura cresca con lei dal punto giusto
        snap.visibility = View.INVISIBLE
        snap.scaleX = 1f
        snap.scaleY = 1f
        snap.rotation = 0f
        snap.rotationY = 0f
        snap.translationX = 0f
        snap.alpha = 1f
        snap.setImageDrawable(null)
        hideViewfinderCornerMask()
    }

    /**
     * Riapre la fotocamera tra un attimo. Il ritardo normale basta perché il mirino sia già coperto e le animazioni della
     * barra zoom e delle modalità siano finite: riaprirla tiene occupato lo schermo per qualche fotogramma.
     */
    private fun scheduleCameraRebind(delayMs: Long = REOPEN_DELAY_MS) {
        pendingRebindRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingRebindRunnable = null
            bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        }
        pendingRebindRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    /** Si vuole scattare o registrare subito dopo aver cambiato modalità: la fotocamera si riapre adesso. */
    private fun finishPendingRebind() {
        val pending = pendingRebindRunnable ?: return
        mainHandler.removeCallbacks(pending)
        pending.run()
    }

    private fun getZoomStabBufferScale(): Float {
        return if (isZoomStabilizationLocked && isZoomStabilizationActive && !isFrontCamera) 1.14f else 1.0f
    }

    private fun getEffectivePreviewScale(): Float {
        return (if (viewfinderMagnifies()) 1f else currentDigitalExtraScale) * getZoomStabBufferScale()
    }

    /** Oltre lo zoom massimo della fotocamera ingrandisce il mirino stesso, al suo ritmo, invece della vista che lo contiene. */
    private fun viewfinderMagnifies(): Boolean {
        if (isFrontCamera || isDualStreamZoomActive) return false
        val follower = zoomFollower ?: return false
        // In Notturna finché non si sa niente dei fotogrammi il mirino li mostra come arrivano, senza ingrandirli
        return follower === zoomSyncProcessor?.viewfinder && (activeExtensionMode == ExtensionMode.NONE || follower.model.isFed())
    }

    /** True se la Macro usa l'ultra-grandangolo dentro la fotocamera composta: ci si resta finché lo zoom non arriva a 1x. */
    private fun isMacroLockedToUw(): Boolean = isRearUwMacroMode() && !isBoundDirectlyToPhysicalSensor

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
        if (zoomFollower == null) return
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
        } else if (!isFrontCamera && !hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) && hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
            isFrontCamera = true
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

        updateViewfinderDimensions()

        // Video resta sempre fisso a 16:9; Foto segue lo switch nelle impostazioni (4:3 o 16:9)
        val photoAspectStrategy = if (photoAspectRatio == PhotoAspectRatio.RATIO_16_9) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }
        val isVideoPipeline = isVideoMode || isMagicCaptureMode || isQuickVideoRebindSession
        val aspectStrategy = if (isVideoPipeline) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            photoAspectStrategy
        }

        // Risoluzione mirino calibrata su 1080p (1440x1080 in 4:3, 1920x1080 in 16:9):
        // nitidezza piena sullo schermo, 2-3x meno banda GPU/TextureView e sblocco frame rate nativo 60fps.
        // Gli scatti salvati usano captureResolutionSelector a piena risoluzione (12 MP / 50 MP / 42 MP).
        val targetPreviewSize = if (isVideoPipeline || photoAspectRatio == PhotoAspectRatio.RATIO_16_9) {
            Size(1920, 1080)
        } else {
            Size(1440, 1080)
        }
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
            val allowed = if ((isNightVideoActive || !currentCameraSupports60Fps()) && videoFps > 30) 30 else videoFps
            videoTargetSize().let { (w, h) -> facts?.videoFps(allowed, w, h) ?: allowed }
        }
        lowLightFluidityEngine.resetVideoDropGuard()
        val lowLightBindTuning = lowLightFluidityEngine.resolveTuning(
            slot = getCurrentActiveLensColorSlot(),
            requestedFps = effectiveVideoFps,
            isPixelProProfile = isPixelProLowLightDevice()
        )
        val targetFpsRange: Range<Int>? = when {
            simpleSession -> null
            isQuickVideoRebindSession -> videoFpsRange(30)
            // Notturno: intervallo variabile (es. 15-30) per far entrare molta più luce
            isNightVideoActive && nightVideoAdaptiveLightFps -> facts?.nightVideoRange(effectiveVideoFps.coerceAtMost(30))
            else -> videoFpsRange(
                if (isVideoMode && !isNightVideoActive) lowLightBindTuning.recommendedFps else effectiveVideoFps
            )
        }
        activeVideoLockedFpsRange = if ((isVideoMode || isQuickVideoRebindSession) &&
            !(isNightVideoActive && nightVideoAdaptiveLightFps)
        ) {
            targetFpsRange
        } else {
            null
        }
        resetPhotoFpsProbeState()
        val photoPreviewFpsRange = if (!isVideoPipeline && !isUsingVendorExtension && !simpleSession) {
            resolvePhotoPreviewFpsRange(provider, effectiveSelector, targetPreviewSize)
        } else {
            null
        }
        activePhotoPreviewFpsRange = photoPreviewFpsRange

        // Chiedere una stabilizzazione che la fotocamera non ha può far fallire la sessione. Dove manca non va
        // nemmeno detto "no": CameraX spegnerebbe anche quella del video.
        val stabilizeVideo = !simpleSession && videoLimits?.stabilization == true
        val stabilizePreview = isVideoPipeline && !simpleSession && facts?.previewStabilization == true
        if (isVideoPipeline) {
            if (stabilizePreview) {
                previewBuilder.setPreviewStabilizationEnabled(!isMagicCaptureMode || magicProStableEnabled)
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
        textureBeforeBind = findPreviewTextureView(binding.previewView)
        liveImages = 0
        try {
            provider.unbindAll()
            releaseActiveVideoGlEffect()

            var usedVideoFpsFallback = false
            magicImageCaptureAvailable = false
            val boundCamera = if (isMagicCaptureMode) {
                val magicQualitySelector = if (magicVideoBoostEnabled) {
                    QualitySelector.fromOrderedList(
                        listOf(Quality.UHD, Quality.FHD, Quality.HD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.UHD)
                    )
                } else {
                    QualitySelector.fromOrderedList(
                        listOf(Quality.FHD, Quality.UHD, Quality.HD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)
                    )
                }
                val magicRecorderBuilder = Recorder.Builder()
                    .setQualitySelector(magicQualitySelector)
                if (maxMediaQualityEnabled) {
                    magicRecorderBuilder.setTargetVideoEncodingBitRate(getTargetVideoBitrateBps(isMagic = true))
                }
                val magicRecorder = magicRecorderBuilder.build()
                val useHdr10 = magicVideoBoostEnabled && videoLimits?.hlg10 == true
                val magicVideoBuilder = VideoCapture.Builder(magicRecorder)
                    .setVideoStabilizationEnabled(magicProStableEnabled && stabilizeVideo)
                    .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                    .setTargetRotation(currentTargetRotation)
                    .setDynamicRange(if (useHdr10) DynamicRange.HLG_10_BIT else DynamicRange.SDR)
                val magicVideoCap = magicVideoBuilder.build()

                val magicStillSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(4032, 2268),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                        )
                    )
                    .setAllowedResolutionMode(ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION)
                    .build()
                val magicStillCap = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(if (maxMediaQualityEnabled) 100 else 96)
                    .setTargetRotation(currentTargetRotation)
                    .setResolutionSelector(magicStillSelector)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .build()

                try {
                    videoCapture = magicVideoCap
                    imageCapture = magicStillCap
                    activeVideoUsingHevc = useHdr10
                    val bound = provider.bindToLifecycle(this, baseSelector, preview, magicVideoCap, magicStillCap)
                    magicImageCaptureAvailable = true
                    bound
                } catch (_: Exception) {
                    usedVideoFpsFallback = true
                    provider.unbindAll()
                    val fbPreviewBuilder = Preview.Builder()
                        .setResolutionSelector(previewResolutionSelector)
                        .setTargetRotation(getCurrentDisplayRotation())
                    if (magicProStableEnabled && stabilizePreview) {
                        fbPreviewBuilder.setPreviewStabilizationEnabled(true)
                    }
                    Camera2Interop.Extender(fbPreviewBuilder).setSessionCaptureCallback(liveTelemetryCallback)
                    val fbPreview = fbPreviewBuilder.build().also {
                        it.surfaceProvider = binding.previewView.surfaceProvider
                    }
                    activePreview = fbPreview
                    val fbRecorder = Recorder.Builder()
                        .setQualitySelector(magicQualitySelector)
                        .build()
                    val fbVideoCap = VideoCapture.Builder(fbRecorder)
                        .setVideoStabilizationEnabled(magicProStableEnabled && stabilizeVideo)
                        .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                        .setTargetRotation(currentTargetRotation)
                        .setDynamicRange(if (useHdr10) DynamicRange.HLG_10_BIT else DynamicRange.SDR)
                        .build()
                    videoCapture = fbVideoCap
                    imageCapture = null
                    magicImageCaptureAvailable = false
                    try {
                        activeVideoUsingHevc = useHdr10
                        provider.bindToLifecycle(this, baseSelector, fbPreview, fbVideoCap)
                    } catch (_: Exception) {
                        provider.unbindAll()
                        val sdrVideoCap = VideoCapture.Builder(
                            Recorder.Builder().setQualitySelector(magicQualitySelector).build()
                        )
                            .setVideoStabilizationEnabled(magicProStableEnabled && stabilizeVideo)
                            .setTargetRotation(currentTargetRotation)
                            .setDynamicRange(DynamicRange.SDR)
                            .build()
                        videoCapture = sdrVideoCap
                        activeVideoUsingHevc = false
                        provider.bindToLifecycle(this, baseSelector, fbPreview, sdrVideoCap)
                    }
                }
            } else if (isVideoMode) {
                imageCapture = null
                val effectiveVideoRes = when {
                    isFrontCamera && !activePixelLensProfile.frontSupports4kVideo -> VideoResolution.FHD_1080P
                    videoResolution == VideoResolution.UHD_8K -> VideoResolution.UHD_4K
                    else -> videoResolution
                }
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

                val recorderBuilder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                if (maxMediaQualityEnabled) {
                    recorderBuilder.setTargetVideoEncodingBitRate(getTargetVideoBitrateBps(isMagic = false))
                }
                val recorder = recorderBuilder.build()

                val primaryVideoBuilder = VideoCapture.Builder(recorder)
                    .setVideoStabilizationEnabled(stabilizeVideo)
                    .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                    .setTargetRotation(currentTargetRotation)
                targetFpsRange?.let { primaryVideoBuilder.setTargetFrameRate(it) }

                // L'H.265 dell'app è a 10 bit: se questa fotocamera non lo offre si resta in H.264, senza perdere gli fps
                val useHevc = hevcVideoEnabled && videoLimits?.hlg10 == true && !simpleSession
                if (useHevc) {
                    primaryVideoBuilder.setDynamicRange(DynamicRange.HLG_10_BIT)
                } else {
                    primaryVideoBuilder.setDynamicRange(DynamicRange.SDR)
                }
                val primaryVideoCapture = primaryVideoBuilder.build()

                try {
                    videoCapture = primaryVideoCapture
                    activeVideoUsingHevc = useHevc
                    if (!useHevc && !simpleSession) {
                        // Pipeline GPU Apple Color & Chroma-Clean condivisa tra Preview e VideoCapture (SDR)
                        val glProcessor = AppleGradeSurfaceProcessor()
                        syncVideoGlProcessorUniforms(glProcessor)
                        val glEffect = AppleGradeVideoEffect(glProcessor, Consumer { })
                        val group = UseCaseGroup.Builder()
                            .addUseCase(preview)
                            .addUseCase(primaryVideoCapture)
                            .addEffect(glEffect)
                            .build()
                        try {
                            val boundWithGl = provider.bindToLifecycle(this, baseSelector, group)
                            activeVideoGlProcessor = glProcessor
                            isVideoGlEffectActive = true
                            isZoomSyncActive = zoomSyncEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                            boundWithGl
                        } catch (_: Exception) {
                            glProcessor.release()
                            activeVideoGlProcessor = null
                            isVideoGlEffectActive = false
                            isZoomSyncActive = false
                            provider.unbindAll()
                            provider.bindToLifecycle(this, baseSelector, preview, primaryVideoCapture)
                        }
                    } else {
                        provider.bindToLifecycle(this, baseSelector, preview, primaryVideoCapture)
                    }
                } catch (_: Exception) {
                    // Fallback sicuro se la lente non supporta quel frame rate fisso o H.265/HEVC 10-bit
                    usedVideoFpsFallback = true
                    activeVideoUsingHevc = false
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
                        .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                        .setTargetRotation(currentTargetRotation)
                        .setDynamicRange(DynamicRange.SDR)
                        .build()
                    videoCapture = fallbackVideoCapture
                    provider.bindToLifecycle(this, baseSelector, fallbackPreview, fallbackVideoCapture)
                }
            } else if (isQuickVideoRebindSession) {
                // Sessione video dedicata 2-stream pulita (Preview 16:9 + VideoCapture 16:9, ZERO ImageCapture/ZSL):
                // evita corruzione stride YUV / fasce verdi nei cambi lente (0.5x <-> 1x <-> 5x) su ISP Tensor/Pixel.
                imageCapture = null
                quickVideoPrebound = false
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
                    .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                    .setTargetRotation(currentTargetRotation)
                    .setDynamicRange(DynamicRange.SDR)
                    .also { b -> targetFpsRange?.let { b.setTargetFrameRate(it) } }
                    .build()
                videoCapture = quickVideoCap
                activeVideoUsingHevc = false
                try {
                    provider.bindToLifecycle(this, baseSelector, preview, quickVideoCap)
                } catch (_: Exception) {
                    provider.unbindAll()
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
                        .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                        .setTargetRotation(currentTargetRotation)
                        .setDynamicRange(DynamicRange.SDR)
                        .build()
                    videoCapture = fbQuickVideoCap
                    activeVideoLockedFpsRange = null
                    provider.bindToLifecycle(this, baseSelector, fbPreview, fbQuickVideoCap)
                }
            } else {
                videoCapture = null
                quickVideoPrebound = false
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
                    (bound ?: provider.bindToLifecycle(this, effectiveSelector, activePreview ?: preview, iCapture)).also {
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
                            provider.bindToLifecycle(this, effectiveSelector, barePrev, bareCap).also {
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
                    val fallbackRange = resolveBestAdaptive60FallbackRange(provider, fallbackSelector)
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
                        provider.bindToLifecycle(this, fallbackSelector, fbPreview, fallbackCapture).also {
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
                                provider.bindToLifecycle(this, fallbackSelector, fb30Prev, fallbackCapture).also {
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
                        provider.bindToLifecycle(this, baseSelector, safePreview, safeCapture)
                        }
                    }
                    }
                }
            }

            camera = boundCamera
            watchViewfinder(boundCamera)
            inspectCameraCapabilities(boundCamera)
            observeZoomState(boundCamera)
            tuneZoomFollower()

            // Applica zoom iniziale coerente con la modalità scelta
            sendZoomAfterStart()
            boundCamera.cameraControl.enableTorch(flashMode == FlashMode.TORCH)

            val boundRes = imageCapture?.resolutionInfo?.resolution
            val ultraMaxTarget = if (!isVideoPipeline && shouldUseHighResPhotoCapture()) {
                resolveUltraHighResTarget(preferUltraHdr = ultraHdrEnabled)
            } else {
                null
            }
            val ultraMaxRes = ultraMaxTarget?.size
            supportsMaxResUltraHdr = if (!isVideoPipeline) {
                resolveUltraHighResTarget(preferUltraHdr = true)?.supportsHardwareUltraHdr == true
            } else {
                false
            }
            val effectiveDisplayRes = when {
                ultraMaxRes != null && (boundRes == null ||
                    ultraMaxRes.width.toLong() * ultraMaxRes.height.toLong() > boundRes.width.toLong() * boundRes.height.toLong()) ->
                    ultraMaxRes
                else -> boundRes
            }
            actualCaptureResolutionText = if (effectiveDisplayRes != null) {
                val mp = (effectiveDisplayRes.width.toLong() * effectiveDisplayRes.height.toLong()) / 1_000_000.0
                String.format(Locale.US, "%.0f MP (%d×%d)", mp, effectiveDisplayRes.width, effectiveDisplayRes.height)
            } else {
                ""
            }

            isAfAeLocked = false
            applyCamera2ProControls()
            if (continuousAutoFocusEnabled && manualFocusDist == null) {
                scheduleAutoRefocus(350L)
            }
            if (!alreadyCapturedTransition) {
                updatePrimaryModeUi(animate = false)
            } else {
                updateQualityButtonUi()
                updateResolutionUi()
                updateNightVideoControlsUi()
                updatePortraitBokehControlsUi()
            }
            syncZoomWheelConfig()
            updatePhotoModeButtonsUi()
            updateVideoSubModeButtonsUi()
            updateLensButtonsUi()
            updateResolutionUi()
            updateSettingsPanelUi()
            applyLiveStylePreview()
            updateMagicCaptureUi()
            if (isQuickVideoRebindSession && pendingStartQuickVideoAfterBind) {
                pendingStartQuickVideoAfterBind = false
                if (quickHoldFingerDown || isQuickVideoLocked) {
                    startQuickVideoRecordingInternal()
                } else {
                    isQuickVideoRebindSession = false
                    isQuickVideoRecording = false
                    hideQuickVideoLockPill(animate = false)
                    restoreQuickVideoUiChrome()
                    bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
                    hideCrispWhenLive()
                    return
                }
            } else {
                showStatus(buildDefaultStatusText(usedVideoFpsFallback, isNightVideoActive, effectiveVideoFps))
            }
        } catch (e: Exception) {
            fadeOutTransitionSnapshot()
            shotLog.event("aggancio fallito: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
            if (!simpleSession && !isDestroyed) {
                // Ultima possibilità prima di lasciare il mirino nero: la configurazione più semplice che c'è
                bindSimpleSession()
            } else {
                showStatus("Errore sensore: ${e.message}")
            }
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
                val busy = activeRecording != null || openRecordings > 0 || isCapturing || activeCountdown != null
                // Se il sensore manda fotogrammi la sessione è viva: forse è solo lento il disegno, e si aspetta di più
                val patience = if (now - lastTelemetryMs < 2_000L) 10_000L else 5_000L
                when {
                    problem != null -> {
                        shotLog.event("mirino fermo: ${state?.type} errore ${state?.error?.code}")
                        showStatus(problem)
                        showModeBanner(problem, durationMs = 4_000L)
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
                        showStatus("La fotocamera non dà immagini • chiudi le altre app o riavvia il telefono")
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
            provider.bindToLifecycle(this, selector, group).also {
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
        val processor = zoomSyncProcessor ?: ZoomSyncPreviewProcessor().also { zoomSyncProcessor = it }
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
     * Il soggetto è più vicino di quanto la lente principale riesca a mettere a fuoco: propone la Macro.
     * Se il telefono è già passato da solo all'ultra-grandangolo non dice niente.
     */
    private fun watchNearLimit(result: TotalCaptureResult) {
        val distance = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: return
        val slot = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)?.let { physicalIdToSlot[it] }
        val atLimit = !isFrontCamera && !isVideoMode && !isMagicCaptureMode && currentPhotoMode == PhotoMode.STANDARD &&
            desiredZoomRatio in 0.98f..2.6f && selectedRearSensor == RearSensorSlot.AUTO && manualFocusDist == null &&
            slot != RearSensorSlot.ULTRAWIDE && minFocusDistance > 2f && distance >= minFocusDistance * 0.97f
        val now = SystemClock.elapsedRealtime()
        if (!atLimit) {
            nearLimitSinceMs = 0L
            return
        }
        if (nearLimitSinceMs == 0L) nearLimitSinceMs = now
        if (now - nearLimitSinceMs < 900L || now - lastMacroHintMs < 30_000L) return
        lastMacroHintMs = now
        mainHandler.post {
            if (isCapturing || isFinishing || currentPhotoMode != PhotoMode.STANDARD || isVideoMode) return@post
            macroHintUntilMs = SystemClock.elapsedRealtime() + 3_600L
            showModeBanner("Troppo vicino per questa lente • tocca qui per la Macro", durationMs = 3_600L)
        }
    }

    private val stillResultCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            shotLog.onStillResult(result)
        }
    }

    /**
     * Esegue [action] appena fuoco ed esposizione sono fermi, cioè quasi sempre subito. Aspetta al massimo
     * [focusTimeoutMs] per il fuoco e 160 ms per la luce.
     */
    private fun whenCameraSettles(focusTimeoutMs: Long, action: () -> Unit) {
        val started = SystemClock.elapsedRealtime()
        val poll = object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                val waited = now - started
                val fresh = activeExtensionMode == ExtensionMode.NONE && now - lastTelemetryMs < 400L
                val focusing = fresh && continuousAutoFocusEnabled && manualFocusDist == null && minFocusDistance > 0f &&
                    (lastAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN ||
                        lastAfState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN)
                val metering = fresh && manualIso == null && manualShutterNs == null &&
                    lastAeState == CaptureResult.CONTROL_AE_STATE_SEARCHING
                if ((focusing && waited < focusTimeoutMs) || (metering && waited < 160L)) {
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
        if (facts != null && facts.video == null) {
            // In Foto i limiti del video servono solo al pannello Impostazioni: si leggono senza fermare il mirino
            Thread({
                facts.readVideo()
                runOnUiThread { if (!isDestroyed && activeFacts === facts) updateSettingsPanelUi() }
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

        updateQualityButtonUi()
        if (isSettingsPanelVisible) {
            updateSettingsPanelUi()
        }
        syncSeekBarToCurrentTab()
    }

    private fun resetPhotoFpsProbeState() {
        fpsProbeLensKey = null
        fpsProbeTierIndex = 0
        fpsProbeLadder = emptyList()
        fpsProbeWarmupFrames = 0
        fpsProbeSampleCount = 0
        fpsProbeFrameMsSum = 0f
        fpsProbeReportedLowHits = 0
        fpsProbeLockedForKey = false
        lastPreviewFrameUptimeNs = 0L
    }

    private fun buildLockedPhotoFpsLadder(
        availableRanges: List<Range<Int>>,
        allow60Fps: Boolean,
        preferAdaptive60: Boolean = false
    ): List<Range<Int>> {
        val ladder = mutableListOf<Range<Int>>()
        if (availableRanges.isEmpty()) {
            if (allow60Fps) {
                if (preferAdaptive60) {
                    ladder.add(Range(30, 60))
                    ladder.add(Range(60, 60))
                } else {
                    ladder.add(Range(60, 60))
                    ladder.add(Range(30, 60))
                }
            }
            ladder.add(Range(30, 30))
            return ladder
        }
        if (allow60Fps) {
            val strict60 = availableRanges.firstOrNull { it.lower == 60 && it.upper == 60 }
            // Include TUTTI i range adattivi 60 fps esposti dai Pixel (es. [30,60], [24,60], [15,60], [12,60])
            val adaptive60s = availableRanges
                .filter { it.upper >= 58 && it.lower in 12..59 }
                .sortedWith(compareByDescending<Range<Int>> { it.lower }.thenByDescending { it.upper })

            if (preferAdaptive60) {
                // Con Ultra HDR 10-bit attivo: priorità al range adattivo 60 fps (accettato dall'HAL senza scendere a 30 fps!)
                adaptive60s.forEach { if (it !in ladder) ladder.add(it) }
                strict60?.let { if (it !in ladder) ladder.add(it) }
            } else {
                strict60?.let { ladder.add(it) }
                adaptive60s.forEach { if (it !in ladder) ladder.add(it) }
            }
        }
        availableRanges.firstOrNull { it.lower == 30 && it.upper == 30 }
            ?.let { if (it !in ladder) ladder.add(it) }
        availableRanges.filter { it.upper in 30..35 && it.lower in 24..29 }
            .maxByOrNull { it.lower }
            ?.let { if (it !in ladder) ladder.add(it) }
        if (ladder.isEmpty()) {
            availableRanges.filter { it.upper >= 30 }
                .maxWithOrNull(compareBy<Range<Int>> { it.lower }.thenBy { it.upper })
                ?.let { ladder.add(it) }
        }
        return ladder
    }

    private fun getPhotoFpsCacheKey(lensTag: String): String {
        val camTag = if (isFrontCamera) "F" else "R"
        val resTag = if (shouldUseHighResPhotoCapture()) "HI" else "12"
        val uhdrTag = if (ultraHdrEnabled && (!shouldUseHighResPhotoCapture() || activePhotoUsingUltraHdr)) "UHDR" else "SDR"
        return "${camTag}_${lensTag}_${photoAspectRatio.name}_${resTag}_${uhdrTag}"
    }

    /**
     * Mirino fino a 60 fps, che con poca luce rallenta. Dove il telefono lo offre si ferma a 24, come la Fotocamera Pixel:
     * a 15 il mirino si muove a scatti, e lo scatto guadagnerebbe solo mezzo diaframma ma con più mosso.
     */
    private val calmestPreviewRange = compareBy<Range<Int>> { it.lower !in 20..24 }
        .thenBy { abs(it.lower - 15) }.thenByDescending { it.upper }

    private fun resolveBestAdaptive60FallbackRange(
        provider: ProcessCameraProvider,
        selector: CameraSelector
    ): Range<Int> {
        val directRanges = try {
            val preInfo = provider.getCameraInfo(selector)
            val c2 = Camera2CameraInfo.from(preInfo)
            c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.toList()
                .orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        val candidates = if (directRanges.isNotEmpty()) directRanges else activeAvailableFpsRanges
        val adaptive60 = candidates
            .filter { it.upper >= 58 && it.lower in 10..30 }
            .minWithOrNull(calmestPreviewRange)
            ?: candidates
                .filter { it.upper >= 58 && it.lower in 31..59 }
                .minByOrNull { it.lower }
        if (adaptive60 != null) return adaptive60
        return candidates.firstOrNull { it.lower == 30 && it.upper == 30 } ?: Range(30, 30)
    }

    // Risolve il range FPS ottimale per il mirino Foto controllando la durata minima reale del frame
    // per la risoluzione di preview e la cache verificata per singola lente (evita rigetti silenziosi HAL -> 15 fps!).
    private fun resolvePhotoPreviewFpsRange(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        targetPreviewSize: Size
    ): Range<Int>? {
        if (activeExtensionMode != ExtensionMode.NONE) return null
        if (currentPhotoMode == PhotoMode.NIGHT || currentPhotoMode == PhotoMode.LONG_EXPOSURE) return null

        val initialLensTag = when {
            isFrontCamera -> "Front"
            selectedRearSensor != RearSensorSlot.AUTO -> selectedRearSensor.shortLabel
            else -> when (zoomToOpticalZone(desiredZoomRatio)) {
                0 -> RearSensorSlot.ULTRAWIDE.shortLabel
                2 -> RearSensorSlot.TELEPHOTO.shortLabel
                else -> RearSensorSlot.MAIN.shortLabel
            }
        }
        val initialCacheKey = getPhotoFpsCacheKey(initialLensTag)
        photoLensBestFpsCache[initialCacheKey]?.let { cached ->
            fpsProbeLensKey = initialCacheKey
            fpsProbeLockedForKey = true
            return cached
        }

        var previewSupports60Hz = true
        val directRanges = try {
            val preInfo = provider.getCameraInfo(selector)
            val c2 = Camera2CameraInfo.from(preInfo)
            val streamMap = c2.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            if (streamMap != null) {
                val sizes = streamMap.getOutputSizes(SurfaceTexture::class.java).orEmpty()
                val matchedSize = sizes.minByOrNull {
                    abs(it.width - targetPreviewSize.width) + abs(it.height - targetPreviewSize.height)
                }
                if (matchedSize != null) {
                    val minDurNs = streamMap.getOutputMinFrameDuration(SurfaceTexture::class.java, matchedSize)
                    if (minDurNs > 18_500_000L) {
                        previewSupports60Hz = false
                    }
                }
            }
            c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.toList()
                .orEmpty()
        } catch (_: Exception) {
            emptyList()
        }

        val slotForZoom = when {
            isFrontCamera -> null
            selectedRearSensor != RearSensorSlot.AUTO -> selectedRearSensor
            else -> when (zoomToOpticalZone(desiredZoomRatio)) {
                0 -> RearSensorSlot.ULTRAWIDE
                2 -> RearSensorSlot.TELEPHOTO
                else -> RearSensorSlot.MAIN
            }
        }
        val sensorRanges = slotForZoom?.let { discoveredRearSensors[it]?.supportedFpsRanges }.orEmpty()
        val candidates = when {
            directRanges.isNotEmpty() -> directRanges
            sensorRanges.isNotEmpty() -> sensorRanges
            else -> activeAvailableFpsRanges
        }
        // Stile Fotocamera Pixel: un UNICO range adattivo 60 Hz condiviso da TUTTE le lenti (0,5x / 1x / 2x / 5x / 10x),
        // impostato UNA SOLA VOLTA al bind e MAI mutato durante i cambi lente (elimina al 100% i freeze HAL da 180-258 ms!).
        val unifiedAdaptive60 = if (previewSupports60Hz) {
            candidates
                .filter { it.upper >= 58 && it.lower in 10..30 }
                .minWithOrNull(calmestPreviewRange)
                ?: candidates
                    .filter { it.upper >= 58 && it.lower in 31..59 }
                    .minByOrNull { it.lower }
        } else {
            null
        }
        val chosen = unifiedAdaptive60
            ?: candidates.firstOrNull { it.upper >= 30 && it.lower in 10..30 }
            ?: buildLockedPhotoFpsLadder(
                availableRanges = candidates,
                allow60Fps = previewSupports60Hz,
                preferAdaptive60 = true
            ).firstOrNull()
        fpsProbeLensKey = initialCacheKey
        fpsProbeLadder = chosen?.let { listOf(it) } ?: emptyList()
        fpsProbeTierIndex = 0
        fpsProbeLockedForKey = true
        return chosen
    }

    // In modalità Foto NON mutiamo mai CONTROL_AE_TARGET_FPS_RANGE al volo sui cambi lente (evita il flush
    // della pipeline Camera2 Tensor che causava i freeze da 180-258 ms su 0,5x e 10x).
    private fun evaluatePhotoPreviewFpsTelemetry(
        physId: String?,
        frameDurNs: Long?,
        reportedAeRange: Range<Int>?
    ) {
        // Range adattivo unificato già bloccato al bind: zero chiamate setCaptureRequestOptions durante i cambi lente!
        return
    }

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

    // Frontale: 0,7x = tutto il campo, 1x = come la Fotocamera Pixel. Uguali in Foto, Ritratto e Video: prima in Video
    // gli stessi campi si chiamavano 1x e 1,4x, e passando dall'uno all'altro l'inquadratura saltava
    private fun getFrontWideZoomRatio(): Float = 0.7f

    private fun getFrontSecondaryZoomRatio(): Float = 1.0f

    private fun getFrontWideHardwareZoom(): Float {
        return if (minZoomRatio > 0.01f && minZoomRatio < 0.98f) minZoomRatio else 1.0f
    }

    private fun frontDisplayToHardwareZoom(displayZoom: Float): Float {
        val wideHw = getFrontWideHardwareZoom()
        // Calibrazione 1:1 Fotocamera Pixel: 0,7x = grandangolo nativo pieno (wideHw),
        // 1,0x = zoom hardware nativo ISP 1,26x (stessa inquadratura Pixel e piena nitidezza ISP, mai ritaglio 1,43x!)
        val t = ((displayZoom - 0.7f) / 0.3f).coerceIn(0f, 1f)
        val target1xHw = if (wideHw <= 0.78f) {
            min(1.0f, wideHw * 1.26f)
        } else {
            wideHw * 1.26f
        }
        val hw = if (displayZoom <= 1.0f) {
            wideHw + (target1xHw - wideHw) * t
        } else {
            target1xHw * displayZoom
        }
        return hw.coerceIn(minZoomRatio, maxHardwareZoomRatio)
    }

    private fun getFrontMaxDisplayZoom(): Float = getFrontSecondaryZoomRatio()

    private fun getActiveZoomMilestones(): FloatArray {
        return when {
            isFrontCamera -> floatArrayOf(0.7f, 0.8f, 0.9f, 1.0f)
            isRearPortraitMode() -> {
                val midTele = getMidTelePresetZoom()
                if (hasPhysicalTelephoto()) {
                    floatArrayOf(1f, 2f, midTele)
                } else {
                    floatArrayOf(1f, 2f)
                }
            }
            isRearMacroMode() -> {
                if (isRearUwMacroMode()) {
                    val uw = ((getEffectiveMinDisplayZoom() * 10f).roundToInt() / 10f).coerceIn(0.5f, 0.8f)
                    floatArrayOf(uw, 1f, 2f)
                } else {
                    floatArrayOf(1f, 2f)
                }
            }
            isVideoMode && !isMagicCaptureMode -> {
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

    private fun syncZoomWheelConfig() {
        val effMin = getEffectiveMinDisplayZoom()
        val effMax = getEffectiveMaxDisplayZoom().coerceAtLeast(effMin + 0.05f)
        binding.zoomWheelView.minZoom = effMin
        binding.zoomWheelView.maxZoom = effMax
        binding.zoomWheelView.customMilestones = getActiveZoomMilestones()
        binding.zoomWheelView.currentZoom = desiredZoomRatio.coerceIn(effMin, effMax)
        binding.verticalZoomTrack.minZoom = effMin
        binding.verticalZoomTrack.maxZoom = effMax
    }

    private fun getEffectiveMinDisplayZoom(): Float {
        if (isFrontCamera) return getFrontWideZoomRatio()
        if (isRearPortraitMode() && !isBoundDirectlyToPhysicalSensor) {
            return when (selectedRearSensor) {
                RearSensorSlot.TELEPHOTO -> getTelephotoOpticalZoom().coerceIn(minZoomRatio, max(maxHardwareZoomRatio, 5.0f))
                else -> 1.0f.coerceAtLeast(minZoomRatio)
            }
        }
        val uwZoom = getUltrawideOpticalZoom()
        if (isRearMacroMode() && !isBoundDirectlyToPhysicalSensor) {
            return if (isRearUwMacroMode()) minZoomRatio.coerceAtLeast(0.5f) else 1.0f.coerceAtLeast(minZoomRatio)
        }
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
        if (isFrontCamera) return getFrontMaxDisplayZoom()
        val uwZoom = getUltrawideOpticalZoom()
        val maxDeviceZoom = getEffectiveMaxContinuousZoom()
        val hasTele = hasPhysicalTelephoto()
        if (isRearMacroMode()) {
            return 2.0f
        }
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

    private fun observeZoomState(boundCamera: Camera) {
        boundCamera.cameraInfo.zoomState.value?.let { initialState ->
            minZoomRatio = initialState.minZoomRatio
            maxHardwareZoomRatio = initialState.maxZoomRatio
        }
        boundCamera.cameraInfo.zoomState.observe(this) { state ->
            if (boundCamera != camera) return@observe
            val rangeChanged = abs(minZoomRatio - state.minZoomRatio) > 0.005f ||
                abs(maxHardwareZoomRatio - state.maxZoomRatio) > 0.005f
            if (!rangeChanged) return@observe

            minZoomRatio = state.minZoomRatio
            maxHardwareZoomRatio = state.maxZoomRatio
            tuneZoomFollower()
            syncZoomWheelConfig()
            val zoomBusy = zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning
            if (isFrontCamera && !zoomBusy) {
                applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false)
            } else if (!zoomBusy) {
                updateLensButtonsUi()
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
        presetTapTargetHwZoom = -1f
        Choreographer.getInstance().removeFrameCallback(smoothZoomFrameCallback)
    }

    private val normalScreenRunnable = object : Runnable {
        override fun run() {
            if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning) mainHandler.postDelayed(this, 500L)
            else setPreviewRate(fast = false)
        }
    }

    /** Durante uno zoom lo schermo lavora alla frequenza massima (120 Hz sui Pixel Pro); da fermo torna a risparmiare. */
    private fun useFastScreenForZoom() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        mainHandler.removeCallbacks(normalScreenRunnable)
        mainHandler.postDelayed(normalScreenRunnable, 900L)
        setPreviewRate(fast = true)
    }

    private fun setPreviewRate(fast: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        findPreviewTextureView(binding.previewView)?.setRequestedFrameRate(
            if (fast) View.REQUESTED_FRAME_RATE_CATEGORY_HIGH else View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        )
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
            presetTapTargetHwZoom = -1f
        } else {
            isPresetTapTransition = isPresetTap
        }
        if (!wasRunning) {
            smoothZoomCurrent = desiredZoomRatio.coerceIn(minAllowed, maxAllowed)
            lastSmoothZoomFrameNs = 0L
            isSmoothZoomLoopRunning = true
            useFastScreenForZoom()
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
        val lockLogicalUwMacro = isMacroLockedToUw()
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
        val frontWideHw = getFrontWideHardwareZoom().coerceIn(minZoomRatio, maxHardwareZoomRatio)
        fun limitHw(requested: Float): Float = when {
            pureGpuFront -> frontWideHw
            // In Macro su multi-camera logica (Pixel): resta bloccato <= 0.95x sull'Ultrawide 48 MP senza mai saltare sulla Principale 1x!
            lockLogicalUwMacro -> requested.coerceIn(minZoomRatio, logicalMacroUwCap)
            else -> requested.coerceIn(minZoomRatio, maxHardwareZoomRatio)
        }
        val requestedHwZoom = hardwareZoomFor(clamped)
        val desiredHwZoom = limitHw(requestedHwZoom)

        // Zoom sincronizzato: il mirino mostra subito desiredHwZoom (scala GPU), alla fotocamera va il valore anticipato
        val zoomSync = zoomFollower
        val magnifies = viewfinderMagnifies()
        val animTimeNs = AnimationUtils.currentAnimationTimeMillis() * 1_000_000L
        // Durante un tocco sui preset la curva la calcola il mirino stesso, al suo ritmo: qui si pilota solo la fotocamera
        lastViewfinderZoom = if (magnifies) max(desiredHwZoom, requestedHwZoom) else desiredHwZoom
        if (cameraLeadHardware == null) zoomSync?.setDesiredZoom(lastViewfinderZoom, animTimeNs)
        lastDesiredHwZoom = desiredHwZoom
        val hwZoom = when {
            zoomSync == null || !throttleCamera -> desiredHwZoom
            cameraLeadHardware != null -> limitHw(cameraLeadHardware)
            cameraLeadZoom != null -> limitHw(hardwareZoomFor(cameraLeadZoom.coerceIn(minAllowed, maxAllowed)))
            isSmoothZoomLoopRunning -> limitHw(
                zoomSync.model.cameraZoomForScrub(if (magnifies) requestedHwZoom else desiredHwZoom, animTimeNs, zoomSync.guessesZoom)
            )
            else -> desiredHwZoom
        }
        // La fotocamera non dice con quale zoom riprende: glielo si chiede un passo alla volta
        val stepwise = zoomSync?.guessesZoom == true
        fun stepAllowed() = zoomSteps.allows(hwZoom, System.nanoTime(), last = !throttleCamera, now = urgent)

        if (!skipCameraDispatch) {
            if (isFrontCamera) {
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
            !isFrontCamera && requestedHwZoom > maxHardwareZoomRatio -> (requestedHwZoom / maxHardwareZoomRatio).coerceAtLeast(1.0f)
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

        if (binding.zoomWheelView.visibility == View.VISIBLE && !binding.zoomWheelView.isDragging && !isLensHoldSliderActive) {
            binding.zoomWheelView.currentZoom = clamped
            updateZoomCarouselPillText(clamped)
        }
        if (binding.verticalZoomTrack.visibility == View.VISIBLE) {
            binding.verticalZoomTrack.currentZoom = clamped
        }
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
        if (!isPresetTapTransition || presetTapTargetDisplayZoom == null) {
            updateLensButtonsUi()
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

    /** Zoom da chiedere all'hardware per mostrare [display]. Oltre il massimo ci pensa l'ingrandimento della vista. */
    private fun hardwareZoomFor(display: Float): Float = when {
        isFrontCamera -> frontDisplayToHardwareZoom(display)
        isBoundDirectlyToPhysicalSensor -> (display / directSensorOpticalFactor).coerceAtLeast(minZoomRatio)
        else -> display
    }

    /** Inverso di [hardwareZoomFor]: lo zoom scritto sui pulsanti quando la fotocamera è a [hardware]. */
    private fun displayZoomFor(hardware: Float): Float {
        if (!isFrontCamera) return if (isBoundDirectlyToPhysicalSensor) hardware * directSensorOpticalFactor else hardware
        val wide = getFrontWideHardwareZoom()
        val narrow = frontDisplayToHardwareZoom(1f)
        return if (hardware < narrow && narrow > wide + 0.001f) 0.7f + 0.3f * (hardware - wide) / (narrow - wide) else hardware / narrow
    }

    /** Zoom (in logaritmo) a cui il telefono passa alla lente successiva: principale e teleobiettivo. */
    private fun lensStarts(): DoubleArray {
        if (isFrontCamera || isBoundDirectlyToPhysicalSensor || isRearUwMacroMode()) return DoubleArray(0)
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
        follower.model.topLog = if (viewfinderMagnifies()) ln(cameraZoomLimit().toDouble()) else Double.POSITIVE_INFINITY
        follower.keepsWide = !isFrontCamera && !secondCameraMiniature && getEffectiveMaxDisplayZoom() >= 15f
        follower.zoomUnit = if (isBoundDirectlyToPhysicalSensor) directSensorOpticalFactor.coerceAtLeast(0.1f) else 1f
        if (follower.keepsWide) tuneMotionTrack(follower)
        val stored = if (photo) lensMemory.ifEmpty { LensMemory.measuredOn(Build.MODEL) } else lensMemoryVideo
        if (stored.isNotEmpty() && follower.lensMemory.save().isEmpty()) {
            follower.lensMemory.restore(stored)
            follower.model.usualLatencyNs = follower.lensMemory.latencyNs
        }
    }

    /** Quanto è largo il campo a 1x e come è girato il sensore: serve a tradurre i movimenti del telefono in immagine. */
    private fun tuneMotionTrack(follower: ZoomViewfinder) {
        try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val chars = manager.getCameraCharacteristics(activeBoundCameraId ?: return)
            val size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return
            val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.takeIf { it > 0f } ?: return
            val wide = isVideoMode || photoAspectRatio == PhotoAspectRatio.RATIO_16_9
            val long = max(size.width, size.height) / focal
            val short = if (wide) long * 9f / 16f else min(size.width, size.height) / focal
            follower.motion.setField(long, short, chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
        } catch (_: Exception) {
            follower.motion.setField(0f, 0f, 0)
        }
    }

    private fun keepLensMemory() {
        val follower = zoomFollower ?: return
        follower.model.usualLatencyNs.let { if (it > 0L) follower.lensMemory.latencyNs = it }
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
     * Dito appoggiato su un preset più ampio di quello attuale: la fotocamera comincia subito ad allargare, senza che nel
     * mirino cambi nulla. Quando il dito si alza (circa un decimo di secondo dopo) il campo largo è già in arrivo.
     */
    private fun anticipateLensTap(view: View) {
        endLensAnticipation()
        val zoomSync = zoomFollower ?: return
        if (zoomSync.guessesZoom) return
        if (isFrontCamera || isBoundDirectlyToPhysicalSensor || selectedRearSensor != RearSensorSlot.AUTO || isRearMacroMode()) return
        if (isCapturing || activeRecording != null || activeCountdown != null) return
        if (zoomAnimator?.isRunning == true || isSmoothZoomLoopRunning || zoomSync.model.isRamping()) return
        val target = when (view) {
            binding.btnLens05x -> getEffectiveMinDisplayZoom()
            binding.btnLens1x -> 1.0f
            binding.btnLens2x -> if (hasPhysicalTelephoto() && getTelephotoOpticalZoom() <= 2.4f) getTelephotoOpticalZoom() else 2.0f
            binding.btnLens5x -> getMidTelePresetZoom()
            else -> return
        }
        val current = lastSentRearHwZoom
        if (current <= 0f || target >= current * 0.92f || !viewfinderCanRamp(current, target)) return
        val from = ln(current.toDouble())
        val first = exp(ZoomRamp(from, ln(target.toDouble()), 0.3).cameraAt(0.0, 0.15, lensStarts())).toFloat()
            .coerceIn(minZoomRatio, maxHardwareZoomRatio)
        anticipatedLensTap = true
        sendAnticipatedZoom(first)
        // Il dito è ancora lì, fermo: è un tocco, si va già verso la lente di arrivo
        if (first > target * 1.02f) {
            lensTapTargetRunnable = Runnable {
                val slop = 3f * resources.displayMetrics.density
                val still = abs(lensTouchLastRawX - lensTouchDownRawX) < slop && abs(lensTouchLastRawY - lensTouchDownRawY) < slop
                if (anticipatedLensTap && activeLensTouchView === view && !isLensHoldSliderActive && still) sendAnticipatedZoom(target)
            }.also { mainHandler.postDelayed(it, 50L) }
        }
    }

    private fun sendAnticipatedZoom(zoom: Float) {
        lastSentRearHwZoom = zoom
        lastRearZoomDispatchMs = System.currentTimeMillis()
        zoomFollower?.model?.onCameraCommand(zoom, System.nanoTime())
        camera?.cameraControl?.setZoomRatio(zoom)
    }

    private fun endLensAnticipation() {
        anticipatedLensTap = false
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
        mainHandler.removeCallbacks(hideZoomBadgeRunnable)
        if (binding.tvZoomBadge.visibility == View.VISIBLE) {
            binding.tvZoomBadge.animate().cancel()
            binding.tvZoomBadge.visibility = View.GONE
        }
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
            if (!isFrontCamera && clampedTarget >= 4.2f && continuousAutoFocusEnabled && manualFocusDist == null && !isAfAeLocked) {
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
        nextLensPillAnimDurationMs = (durationMs * 0.80f).toLong().coerceIn(220L, 285L)
        nextLensPillAnimStartDelayMs = 0L
        updateLensButtonsUi()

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
            return exp(r.cameraAt(seconds, latency, rampLenses, cameraFrom)).toFloat()
        }

        // Impulso iniziale immediato a t=0 (elimina il lag morto di 100-150ms in partenza su tutti i cambi lente!)
        val initialFrac = if (zoomSync != null) 0f else 0.06f
        val kickZoom = exp((startLog + (targetLog - startLog) * initialFrac).toDouble())
            .toFloat()
            .coerceIn(minAllowed, maxAllowed)
        if (zoomSync != null) lastRearZoomDispatchMs = 0L
        useFastScreenForZoom()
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
                            continuousAutoFocusEnabled && manualFocusDist == null && !isAfAeLocked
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
        if (isMagicCaptureMode || activeRecording != null || isQuickVideoRecording) return false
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
            requestedFps = if (isVideoMode) videoFps else 60,
            isPixelProProfile = isPixelProLowLightDevice()
        )
        val effEv = if (manualIso == null && manualShutterNs == null && evCompensation == 0) {
            lowLightTuning.evProtectionBias.coerceIn(evRange.lower, evRange.upper)
        } else {
            evCompensation.coerceIn(evRange.lower, evRange.upper)
        }
        val fpsRange = if (isVideoMode) {
            activeVideoLockedFpsRange ?: videoFpsRange(lowLightTuning.recommendedFps)
        } else {
            activePhotoPreviewFpsRange ?: videoFpsRange(30)
        }
        val autoLowLightAwbLock = isVideoMode && isDualStreamVideoRecording && lowLightTuning.shouldLockVideoAwb
        val lockAwbNow = (lensColorHarmonyMode == LensColorHarmonyMode.LOCK_VIDEO_WB && isDualStreamVideoRecording) ||
            autoLowLightAwbLock
        return DualStreamZoomController.ControlState(
            hwZoom = desiredZoomRatio.coerceIn(minZoomRatio, maxHardwareZoomRatio),
            evCompensation = effEv,
            manualIso = manualExposureNow()?.iso,
            manualShutterNs = manualExposureNow()?.ns,
            manualFocusDist = manualFocusDist,
            wbMode = wbModes[wbModeIndex].second,
            continuousAf = continuousAutoFocusEnabled,
            oisEnabled = opticalStabilizationEnabled || isZoomStabilizationActive,
            previewStabEnabled = isVideoMode || isZoomStabilizationActive,
            monochromeEffect = selectedPhotoStyle.isMonochrome,
            targetFpsRange = fpsRange,
            disablePreviewEdge = lowLightTuning.disablePreviewEdge,
            lockAwb = lockAwbNow,
            torchEnabled = (flashMode == FlashMode.TORCH),
            flashModeOrdinal = flashMode.ordinal
        )
    }

    private fun showCrispHandoffSnapshot(bmp: Bitmap?) {
        if (bmp == null || bmp.isRecycled) return
        binding.ivTransitionSnapshot.apply {
            animate().cancel()
            clearSnapshotBlurEffect()
            setImageBitmap(bmp)
            colorFilter = shownColorFilter()
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            visibility = View.VISIBLE
        }
    }

    private fun hideCrispHandoffSnapshot() {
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
            translationX = zoomStabOffsetPxX
            translationY = zoomStabOffsetPxY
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
            videoBitrateBps = getTargetVideoBitrateBps(isMagic = false),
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
                                lastSavedMimeType = "image/jpeg"
                                loadPhotoThumbnail(uri)
                                isCapturing = false
                                updateQuickShareButtonState()
                                if (!isProPanelVisible) {
                                    setQuickShareDockVisible(true, autoHide = true)
                                }
                                showStatus("Foto salvata • Tocca un logo per condividere")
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
                    binding.tvZoomBadge.visibility = View.GONE
                    binding.primaryModeSwitch.alpha = 0.35f
                    binding.btnShutter.setBackgroundResource(R.drawable.bg_shutter_video_rec)
                    binding.tvRecTimer.text = "REG 00:00"
                    binding.tvRecTimer.visibility = View.VISIBLE
                    binding.btnSwitchCamera.alpha = 0.35f
                    mainHandler.removeCallbacks(dualVideoTimerRunnable)
                    mainHandler.postDelayed(dualVideoTimerRunnable, 500L)
                    applyCamera2ProControls()
                    showStatus("Registrazione video in corso...")
                }

                override fun onVideoRecordingFinalized(uri: Uri?, errorMessage: String?) {
                    val wasRec = isDualStreamVideoRecording
                    isDualStreamVideoRecording = false
                    mainHandler.removeCallbacks(dualVideoTimerRunnable)
                    binding.tvRecTimer.visibility = View.GONE
                    binding.primaryModeSwitch.alpha = 1.0f
                    binding.btnSwitchCamera.alpha = 1.0f
                    binding.btnShutter.setBackgroundResource(R.drawable.bg_shutter_video_idle)
                    applyCamera2ProControls()

                    if (uri != null) {
                        if (externalCaptureAction == MediaStore.ACTION_VIDEO_CAPTURE) {
                            deliverExternalCaptureResult(uri)
                            return
                        }
                        lastSavedUri = uri
                        lastSavedMimeType = "video/mp4"
                        loadVideoThumbnail(uri)
                        updateQuickShareButtonState()
                        if (!isProPanelVisible) {
                            setQuickShareDockVisible(true, autoHide = true)
                        }
                        showStatus("Video salvato • Tocca un logo per condividere")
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
            binding.tvRecTimer.visibility = View.GONE
            binding.primaryModeSwitch.alpha = 1.0f
            binding.btnSwitchCamera.alpha = 1.0f
            binding.btnShutter.setBackgroundResource(
                if (isVideoMode) R.drawable.bg_shutter_video_idle else R.drawable.bg_shutter_photo
            )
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

    private fun applyZoomMinimapSize(animate: Boolean) {
        val v = binding.zoomMinimapView
        val targetW = when {
            isLandscapeUi && isZoomMinimapExpanded -> dp(192)
            isLandscapeUi -> dp(138)
            isZoomMinimapExpanded -> dp(144)
            else -> dp(104)
        }
        val targetH = when {
            isLandscapeUi && isZoomMinimapExpanded -> dp(144)
            isLandscapeUi -> dp(104)
            isZoomMinimapExpanded -> dp(192)
            else -> dp(138)
        }
        val lp = v.layoutParams ?: return
        if (lp is FrameLayout.LayoutParams) {
            lp.marginEnd = if (isLandscapeUi) dp(72) else dp(12)
        }
        if (!animate || v.visibility != View.VISIBLE || (lp.width == targetW && lp.height == targetH)) {
            lp.width = targetW
            lp.height = targetH
            v.layoutParams = lp
            return
        }
        val startW = lp.width.takeIf { it > 0 } ?: v.width
        val startH = lp.height.takeIf { it > 0 } ?: v.height
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 210L
            interpolator = gcamEmphasizedInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                lp.width = (startW + (targetW - startW) * f).roundToInt()
                lp.height = (startH + (targetH - startH) * f).roundToInt()
                v.layoutParams = lp
            }
            start()
        }
    }

    private fun snapshotZoomStabReference() {
        if (!hasValidOrientationMatrix) return
        System.arraycopy(lastWorldLook, 0, zoomStabRefLook, 0, 3)
        System.arraycopy(lastWorldRight, 0, zoomStabRefRight, 0, 3)
        System.arraycopy(lastWorldUp, 0, zoomStabRefUp, 0, 3)
        hasZoomStabRefOrientation = true
        zoomStabOffsetPxX = 0f
        zoomStabOffsetPxY = 0f
    }

    private fun blendZoomStabReferenceTowardCurrent(alpha: Float) {
        if (!hasValidOrientationMatrix || !hasZoomStabRefOrientation) return
        val inv = 1f - alpha
        for (i in 0..2) {
            zoomStabRefLook[i] = zoomStabRefLook[i] * inv + lastWorldLook[i] * alpha
            zoomStabRefRight[i] = zoomStabRefRight[i] * inv + lastWorldRight[i] * alpha
            zoomStabRefUp[i] = zoomStabRefUp[i] * inv + lastWorldUp[i] * alpha
        }
        fun norm(v: FloatArray) {
            val len = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (len > 0.0001f) {
                v[0] /= len; v[1] /= len; v[2] /= len
            }
        }
        norm(zoomStabRefLook)
        norm(zoomStabRefRight)
        norm(zoomStabRefUp)
    }

    private fun lockCenterAfAeSilently() {
        if (isDualStreamZoomActive) {
            isAfAeLocked = true
            dualStreamController?.triggerAfAe(0.5f, 0.5f, lockAfAe = true)
            return
        }
        val boundCamera = camera ?: return
        val pw = binding.previewView.width
        val ph = binding.previewView.height
        if (pw <= 0 || ph <= 0) return
        isAfAeLocked = true
        try {
            val centerPt = binding.previewView.meteringPointFactory.createPoint(pw * 0.5f, ph * 0.5f)
            val flags = if (manualIso != null || manualShutterNs != null) {
                FocusMeteringAction.FLAG_AF
            } else {
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            }
            val action = FocusMeteringAction.Builder(centerPt, flags)
                .disableAutoCancel()
                .build()
            boundCamera.cameraControl.startFocusAndMetering(action)
        } catch (_: Exception) {
        }
    }

    private fun resetZoomStabilizationLock(animate: Boolean = true) {
        val wasLocked = isZoomStabilizationLocked
        isZoomStabilizationLocked = false
        hasZoomStabRefOrientation = false
        zoomStabOffsetPxX = 0f
        zoomStabOffsetPxY = 0f
        if (wasLocked) {
            isAfAeLocked = false
            if (isDualStreamZoomActive) {
                dualStreamController?.cancelAfAeLock()
            } else {
                camera?.cameraControl?.cancelFocusAndMetering()
            }
        }
        val targetScale = getEffectivePreviewScale()
        val activeView: View = if (isDualStreamZoomActive) binding.dualMainTextureView else binding.previewView
        binding.previewView.animate().cancel()
        binding.dualMainTextureView.animate().cancel()
        if (animate && wasLocked) {
            activeView.animate()
                .translationX(0f)
                .translationY(0f)
                .scaleX(targetScale)
                .scaleY(targetScale)
                .setDuration(220L)
                .setInterpolator(iosInterpolator)
                .start()
        } else {
            binding.previewView.translationX = 0f
            binding.previewView.translationY = 0f
            binding.previewView.scaleX = targetScale
            binding.previewView.scaleY = targetScale
            binding.dualMainTextureView.translationX = 0f
            binding.dualMainTextureView.translationY = 0f
            binding.dualMainTextureView.scaleX = targetScale
            binding.dualMainTextureView.scaleY = targetScale
        }
        updateZoomStabilizationButtonUi()
    }

    private fun toggleZoomStabilizationLock() {
        if (!isZoomStabilizationActive || isFrontCamera) return
        if (!isZoomStabilizationLocked) {
            isZoomStabilizationLocked = true
            snapshotZoomStabReference()
            snapshotCurrentOrientationAsZoomRef()
            if (!isSensorHighRate) {
                registerOrientationSensor(highRate = true)
            }
            val targetScale = getEffectivePreviewScale()
            val activeView: View = if (isDualStreamZoomActive) binding.dualMainTextureView else binding.previewView
            activeView.animate().cancel()
            activeView.animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .setDuration(220L)
                .setInterpolator(iosInterpolator)
                .start()
            lockCenterAfAeSilently()
            applyCamera2ProControls()
            binding.zoomMinimapView.isStabilized = true
            updateZoomStabilizationButtonUi()
            showModeBanner("Stabilizzazione zoom bloccata • Inquadratura ferma", durationMs = 2000L)
        } else {
            resetZoomStabilizationLock(animate = true)
            applyCamera2ProControls()
            if (continuousAutoFocusEnabled && manualFocusDist == null) {
                scheduleAutoRefocus(180L)
            }
            showModeBanner("Stabilizzazione zoom: Auto", durationMs = 1500L)
        }
    }

    private fun updateZoomStabilizationButtonUi() {
        val btn = binding.btnZoomStabilization
        syncZoomBarRowSymmetry(isLandscapeUi)

        // Su frontale il tasto non serve: GONE e padding simmetrico a 0
        if (isFrontCamera) {
            isZoomStabBtnVisibleUi = false
            btn.animate().cancel()
            btn.visibility = View.GONE
            btn.isClickable = false
            btn.isFocusable = false
            btn.isEnabled = false
            btn.alpha = 1f
            btn.scaleX = 1f
            btn.scaleY = 1f
            return
        }

        // Su posteriore usa sempre INVISIBLE <-> VISIBLE (mai GONE): zero relayout e 0px di salto sul carosello a 14x-15x!
        val showBtn = isZoomStabilizationActive
        if (showBtn) {
            btn.setBackgroundResource(
                if (isZoomStabilizationLocked) R.drawable.bg_circle_button_active else R.drawable.bg_circle_button
            )
            binding.ivZoomStabIcon.setImageResource(
                if (isZoomStabilizationLocked) R.drawable.ic_zoom_stab_dark else R.drawable.ic_zoom_stab
            )
            btn.isClickable = true
            btn.isFocusable = true
            btn.isEnabled = true
            if (!isZoomStabBtnVisibleUi || btn.visibility != View.VISIBLE) {
                isZoomStabBtnVisibleUi = true
                btn.animate().cancel()
                btn.alpha = 0f
                btn.scaleX = 0.82f
                btn.scaleY = 0.82f
                btn.visibility = View.VISIBLE
                btn.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180L)
                    .setInterpolator(iosInterpolator)
                    .start()
            }
        } else {
            val wasVisible = isZoomStabBtnVisibleUi || btn.visibility == View.VISIBLE
            isZoomStabBtnVisibleUi = false
            btn.isClickable = false
            btn.isFocusable = false
            btn.isEnabled = false
            if (wasVisible) {
                btn.animate().cancel()
                btn.animate()
                    .alpha(0f)
                    .scaleX(0.84f)
                    .scaleY(0.84f)
                    .setDuration(140L)
                    .setInterpolator(iosExitInterpolator)
                    .withEndAction {
                        if (!isZoomStabBtnVisibleUi && !isFrontCamera) {
                            btn.visibility = View.INVISIBLE
                            btn.alpha = 1f
                            btn.scaleX = 1f
                            btn.scaleY = 1f
                        }
                    }
                    .start()
            } else if (btn.visibility != View.INVISIBLE) {
                btn.visibility = View.INVISIBLE
            }
        }
    }

    private fun updateZoomMinimapUi(zoom: Float) {
        val addMeStep2 = !isVideoMode && currentPhotoMode == PhotoMode.ADD_ME && addMeStep == 2
        val threshold = if (isZoomMinimapVisible) 14.5f else 15.0f
        val shouldShow = !isFrontCamera && !addMeStep2 && zoom >= threshold

        if (shouldShow) {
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
                        .setInterpolator(gcamEmphasizedInterpolator)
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
            updateZoomStabilizationButtonUi()
            if (newlyActivatedStab && highZoomChangesCamera()) {
                applyCamera2ProControls()
            }
        } else if (isZoomMinimapVisible || isZoomStabilizationActive) {
            isZoomMinimapVisible = false
            stopMinimapLiveFeed()
            dualStreamPendingEnterRunnable?.let { mainHandler.removeCallbacks(it) }
            dualStreamPendingEnterRunnable = null
            if ((isDualStreamZoomActive || dualStreamController?.isOpening == true) && !isDualStreamVideoRecording) {
                leaveDualStreamWhenShotIsSafe(SystemClock.elapsedRealtime() + 2_500L)
            }
            val cameraWasChanged = isZoomStabilizationActive && (isZoomStabilizationLocked || highZoomChangesCamera())
            isZoomStabilizationActive = false
            resetZoomStabilizationLock(animate = true)
            if (isSensorHighRate) {
                registerOrientationSensor(highRate = false)
            }
            binding.zoomMinimapView.animate().cancel()
            binding.zoomMinimapView.animate()
                .alpha(0f)
                .scaleX(0.86f)
                .scaleY(0.86f)
                .setDuration(165L)
                .setInterpolator(gcamEmphasizedInterpolator)
                .withEndAction {
                    if (!isZoomMinimapVisible) {
                        binding.zoomMinimapView.visibility = View.GONE
                        binding.zoomMinimapView.follow(null)
                    }
                }
                .start()
            if (cameraWasChanged) {
                applyCamera2ProControls()
            }
        }
    }

    /**
     * True se passare i 15x cambia qualcosa nella fotocamera. Con il mirino a zoom fluido no, a meno che lo stabilizzatore
     * ottico fosse spento: cambiare la stabilizzazione a metà di uno zoom può fermare l'immagine per un attimo.
     */
    private fun highZoomChangesCamera(): Boolean = zoomFollower == null || (supportsOis && !opticalStabilizationEnabled)

    private fun recenterZoomMinimapAndLockFocus() {
        snapshotCurrentOrientationAsZoomRef()
        if (isZoomStabilizationLocked) {
            snapshotZoomStabReference()
            binding.previewView.translationX = 0f
            binding.previewView.translationY = 0f
            binding.dualMainTextureView.translationX = 0f
            binding.dualMainTextureView.translationY = 0f
        }
        val pw = binding.previewView.width
        val ph = binding.previewView.height
        if (pw > 0 && ph > 0) {
            triggerTapToFocus(pw * 0.5f, ph * 0.5f, lockAfAe = true)
        }
        showModeBanner("Mirino ricentrato • Fuoco bloccato", durationMs = 1500L)
    }

    private fun formatCarouselZoomPill(zoom: Float): String {
        return when {
            zoom < 1.0f -> String.format(Locale.ITALY, "%.1f×", zoom)
            zoom >= 9.95f -> "${zoom.roundToInt()}×"
            abs(zoom - zoom.roundToInt()) < 0.05f -> "${zoom.roundToInt()}×"
            else -> String.format(Locale.ITALY, "%.1f×", zoom)
        }
    }

    private fun updateZoomCarouselPillText(zoom: Float) {
        val label = formatCarouselZoomPill(zoom)
        if (binding.tvZoomCarouselPill.text != label) {
            binding.tvZoomCarouselPill.text = label
        }
    }

    private fun setupZoomWheel() {
        binding.zoomWheelView.onScrubStarted = {
            zoomAnimator?.cancel()
            zoomAnimator = null
            isPresetTapTransition = false
            presetTapTargetDisplayZoom = null
            mainHandler.removeCallbacks(hideZoomWheelRunnable)
        }
        binding.zoomWheelView.onZoomScrubbed = { zoom, crossedTick ->
            setSmoothZoomTarget(zoom, isScrubbing = true)
            updateZoomCarouselPillText(zoom)
            if (crossedTick) {
                val nearMilestone = getActiveZoomMilestones().any {
                    abs(zoom - it) / it < 0.03f
                }
                if (nearMilestone) haptics.click(binding.zoomWheelView) else haptics.tick(binding.zoomWheelView)
            }
            mainHandler.removeCallbacks(hideZoomWheelRunnable)
        }
        binding.zoomWheelView.onScrubFinished = {
            finishSmoothZoomScrub()
            updateZoomCarouselPillText(smoothZoomTarget)
            mainHandler.removeCallbacks(hideZoomWheelRunnable)
            mainHandler.postDelayed(hideZoomWheelRunnable, 2000L)
            if (continuousAutoFocusEnabled && manualFocusDist == null && !isAfAeLocked) {
                scheduleAutoRefocus(260L)
            }
        }
        setupLensHoldSliderControls()
    }

    private fun activateLensHoldSlider(view: View) {
        if (isLensHoldSliderActive) return
        isLensHoldSliderActive = true
        cancelActiveZoomTransition(resetPreviewScale = true)
        dropLensAnticipation()

        if (!isFrontCamera && selectedRearSensor != RearSensorSlot.AUTO && activeRecording == null) {
            selectedRearSensor = RearSensorSlot.AUTO
            if (isBoundDirectlyToPhysicalSensor) {
                bindCameraUseCases(animateTransition = false)
            } else {
                camera?.let { inspectCameraCapabilities(it) }
                updateSettingsPanelUi()
            }
        }

        if (isShareDockVisible) setQuickShareDockVisible(false)
        if (isSettingsPanelVisible) setSettingsPanelVisible(false)
        if (isStylesPanelVisible) setStylesPanelVisible(false)
        if (isProPanelVisible) {
            isProPanelVisible = false
            binding.proPanel.visibility = View.GONE
            updatePhotoModeButtonsUi()
            updateVideoSubModeButtonsUi()
        }

        syncZoomWheelConfig()
        updateZoomCarouselPillText(desiredZoomRatio)
        setZoomWheelVisible(true, autoHide = false)
        val tickStep = binding.zoomWheelView.effectiveTickStep.toDouble()
        lensHoldLastTickBucket = (ln(desiredZoomRatio.coerceAtLeast(0.5f).toDouble()) / tickStep).roundToInt()
        haptics.click(view)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupLensHoldSliderControls() {
        val lensStepViews = listOf(
            binding.btnLens05x,
            binding.btnLens1x,
            binding.btnLens2x,
            binding.btnLens5x,
            binding.btnLens10x
        )

        val holdSliderListener = View.OnTouchListener { view, event ->
            val density = resources.displayMetrics.density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    lensTouchDownRawX = event.rawX
                    lensTouchDownRawY = event.rawY
                    lensTouchLastRawX = event.rawX
                    lensTouchLastRawY = event.rawY
                    isLensHoldSliderActive = false
                    lensHoldSliderMoved = false
                    activeLensTouchView = view
                    mainHandler.removeCallbacks(lensHoldActivateRunnable)
                    mainHandler.postDelayed(lensHoldActivateRunnable, 180L)
                    anticipateLensTap(view)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val totalDx = abs(event.rawX - lensTouchDownRawX)
                    val totalDy = abs(event.rawY - lensTouchDownRawY)
                    val stepDx = event.rawX - lensTouchLastRawX
                    val stepDy = event.rawY - lensTouchLastRawY
                    lensTouchLastRawX = event.rawX
                    lensTouchLastRawY = event.rawY

                    val primaryMove = if (isLandscapeUi) totalDy else totalDx
                    if (!isLensHoldSliderActive && primaryMove > 7f * density) {
                        mainHandler.removeCallbacks(lensHoldActivateRunnable)
                        activateLensHoldSlider(view)
                    }

                    if (isLensHoldSliderActive) {
                        if (primaryMove > 5f * density) {
                            lensHoldSliderMoved = true
                        }
                        val minZ = getEffectiveMinDisplayZoom().coerceAtLeast(0.5f)
                        val maxZ = getEffectiveMaxDisplayZoom().coerceAtLeast(minZ + 0.05f)
                        val baseZ = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
                        val curLog = ln(baseZ.coerceIn(minZ, maxZ).toDouble()).toFloat()
                        val minLog = ln(minZ.toDouble()).toFloat()
                        val maxLog = ln(maxZ.toDouble()).toFloat()

                        // Sincronizzato 1:1 con il carosello zoom (anche sull'intervallo stretto della frontale, 0,7-1x)
                        val pixelsPerLogUnit = binding.zoomWheelView.effectivePixelsPerLogUnit
                        val logDelta = if (isLandscapeUi) {
                            stepDy / pixelsPerLogUnit
                        } else {
                            -stepDx / pixelsPerLogUnit
                        }
                        val nextLog = (curLog + logDelta).coerceIn(minLog, maxLog)
                        val nextZoom = exp(nextLog.toDouble()).toFloat().coerceIn(minZ, maxZ)

                        setSmoothZoomTarget(nextZoom, isScrubbing = true)
                        binding.zoomWheelView.currentZoom = nextZoom
                        updateZoomCarouselPillText(nextZoom)

                        val tickStep = binding.zoomWheelView.effectiveTickStep
                        val bucket = (nextLog / tickStep).roundToInt()
                        if (bucket != lensHoldLastTickBucket) {
                            lensHoldLastTickBucket = bucket
                            val nearMilestone = getActiveZoomMilestones().any { abs(nextZoom - it) / it < 0.03f }
                            if (nearMilestone) haptics.click(view) else haptics.tick(view)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    mainHandler.removeCallbacks(lensHoldActivateRunnable)
                    activeLensTouchView = null

                    if (isLensHoldSliderActive) {
                        isLensHoldSliderActive = false
                        finishSmoothZoomScrub()
                        mainHandler.removeCallbacks(hideZoomWheelRunnable)
                        val hideDelay = if (lensHoldSliderMoved) 1800L else 2200L
                        mainHandler.postDelayed(hideZoomWheelRunnable, hideDelay)
                        if (continuousAutoFocusEnabled && manualFocusDist == null && !isAfAeLocked) {
                            scheduleAutoRefocus(260L)
                        }
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && view != binding.lensCapsule) {
                        val tapSlop = 16f * density
                        if (abs(event.rawX - lensTouchDownRawX) <= tapSlop &&
                            abs(event.rawY - lensTouchDownRawY) <= tapSlop
                        ) {
                            view.performClick()
                        }
                    }
                    dropLensAnticipation()
                    true
                }

                else -> false
            }
        }

        lensStepViews.forEach { it.setOnTouchListener(holdSliderListener) }
        binding.lensCapsule.setOnTouchListener(holdSliderListener)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupOneHandZoomControl() {
        val milestones = listOf(0.5f, 1f, 2f, 5f, 10f, 20f, 30f, 50f, 80f, 120f)
        binding.btnOneHandZoom.setOnTouchListener { view, event ->
            val density = resources.displayMetrics.density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    cancelActiveZoomTransition(resetPreviewScale = true)
                    isOneHandZoomDragging = true
                    oneHandZoomMoved = false
                    oneHandZoomStartRawY = event.rawY
                    oneHandZoomLastRawY = event.rawY
                    oneHandZoomLastTickBucket = (ln(desiredZoomRatio.coerceAtLeast(0.5f).toDouble()) / 0.085).roundToInt()

                    if (isShareDockVisible) setQuickShareDockVisible(false)
                    if (isSettingsPanelVisible) setSettingsPanelVisible(false)
                    if (isStylesPanelVisible) setStylesPanelVisible(false)
                    if (isZoomWheelVisible) setZoomWheelVisible(false)
                    if (isProPanelVisible) {
                        isProPanelVisible = false
                        binding.proPanel.visibility = View.GONE
                        updatePhotoModeButtonsUi()
                        updateVideoSubModeButtonsUi()
                    }

                    haptics.click(view)
                    val darkTint = ContextCompat.getColor(this, R.color.ink_dark)
                    binding.btnOneHandZoom.setBackgroundResource(R.drawable.bg_squircle_inner_active)
                    binding.ivOneHandZoomIcon.setColorFilter(darkTint)
                    binding.tvOneHandZoomLabel.setTextColor(darkTint)
                    binding.tvOneHandZoomLabel.text = formatCompactZoom(desiredZoomRatio)
                    binding.btnOneHandZoom.animate().cancel()
                    binding.btnOneHandZoom.animate()
                        .scaleX(1.07f)
                        .scaleY(1.07f)
                        .setDuration(130L)
                        .setInterpolator(iosInterpolator)
                        .start()

                    binding.verticalZoomTrack.minZoom = getEffectiveMinDisplayZoom()
                    binding.verticalZoomTrack.maxZoom = getEffectiveMaxDisplayZoom()
                    binding.verticalZoomTrack.currentZoom = desiredZoomRatio
                    binding.verticalZoomTrack.apply {
                        alpha = 0f
                        scaleY = 0.86f
                        visibility = View.VISIBLE
                        animate().cancel()
                        animate()
                            .alpha(1f)
                            .scaleY(1f)
                            .setDuration(160L)
                            .setInterpolator(iosInterpolator)
                            .start()
                    }
                    showZoomBadge(desiredZoomRatio, forceDuringRecording = true)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!isOneHandZoomDragging) return@setOnTouchListener false
                    if (abs(event.rawY - oneHandZoomStartRawY) > 6f * density) {
                        oneHandZoomMoved = true
                    }

                    val dy = event.rawY - oneHandZoomLastRawY
                    oneHandZoomLastRawY = event.rawY

                    val minZ = getEffectiveMinDisplayZoom().coerceAtLeast(0.5f)
                    val maxZ = getEffectiveMaxDisplayZoom().coerceAtLeast(minZ + 0.1f)
                    val baseZ = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
                    val curLog = ln(baseZ.coerceIn(minZ, maxZ).toDouble()).toFloat()
                    val minLog = ln(minZ.toDouble()).toFloat()
                    val maxLog = ln(maxZ.toDouble()).toFloat()

                    // Trascina verso l'alto per ingrandire fino a 120x, verso il basso per tornare a 0.5x
                    val pixelsPerLogUnit = (if (isLandscapeUi) 48f else 56f) * density
                    val nextLog = (curLog - dy / pixelsPerLogUnit).coerceIn(minLog, maxLog)
                    val nextZoom = exp(nextLog.toDouble()).toFloat().coerceIn(minZ, maxZ)

                    setSmoothZoomTarget(nextZoom, isScrubbing = true)
                    showZoomBadge(nextZoom, forceDuringRecording = true)
                    binding.tvOneHandZoomLabel.text = formatCompactZoom(nextZoom)
                    binding.verticalZoomTrack.currentZoom = nextZoom

                    val bucket = (nextLog / 0.085f).roundToInt()
                    if (bucket != oneHandZoomLastTickBucket) {
                        oneHandZoomLastTickBucket = bucket
                        val nearMilestone = milestones.any { abs(nextZoom - it) / it < 0.03f }
                        if (nearMilestone) haptics.click(view) else haptics.tick(view)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    isOneHandZoomDragging = false
                    finishSmoothZoomScrub()

                    val whiteTint = ContextCompat.getColor(this, R.color.white)
                    binding.btnOneHandZoom.setBackgroundResource(R.drawable.bg_squircle_inner)
                    binding.ivOneHandZoomIcon.clearColorFilter()
                    binding.tvOneHandZoomLabel.setTextColor(whiteTint)
                    binding.tvOneHandZoomLabel.text = "Zoom+"
                    binding.btnOneHandZoom.animate().cancel()
                    binding.btnOneHandZoom.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150L)
                        .setInterpolator(iosInterpolator)
                        .start()

                    binding.verticalZoomTrack.animate().cancel()
                    binding.verticalZoomTrack.animate()
                        .alpha(0f)
                        .scaleY(0.88f)
                        .setDuration(155L)
                        .setInterpolator(iosInterpolator)
                        .withEndAction {
                            binding.verticalZoomTrack.visibility = View.GONE
                        }
                        .start()

                    if (!oneHandZoomMoved) {
                        showModeBanner("Tieni premuto Zoom+ e trascina su o giù")
                    } else {
                        if (continuousAutoFocusEnabled && manualFocusDist == null && !isAfAeLocked) {
                            scheduleAutoRefocus(240L)
                        }
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun formatCompactZoom(zoom: Float): String {
        return if (zoom >= 10f) {
            String.format(Locale.US, "%dx", zoom.roundToInt())
        } else {
            String.format(Locale.US, "%.1fx", zoom)
        }
    }

    private fun updateOneHandZoomVisibility() {
        val lockZoomInAddMe = !isVideoMode && currentPhotoMode == PhotoMode.ADD_ME && addMeStep == 2
        val hideForQuickLock = isQuickVideoRecording
        val show = oneHandZoomEnabled && !isFrontCamera && !lockZoomInAddMe && !hideForQuickLock
        binding.btnOneHandZoom.visibility = when {
            show -> View.VISIBLE
            hideForQuickLock -> View.INVISIBLE
            else -> View.GONE
        }
        binding.btnOneHandZoom.isClickable = show
        binding.btnOneHandZoom.isEnabled = show
        if (!show && !isOneHandZoomDragging) {
            binding.verticalZoomTrack.visibility = View.GONE
        }
    }

    /**
     * Mostra o nasconde la barra dei pulsanti zoom. È l'unico posto che ne decide la visibilità, con una dissolvenza tutta
     * sua: prima la usavano anche il rinculo e il ridisegno della barra, e cambiando modalità o fotocamera con la ghiera
     * aperta l'ultimo arrivato fermava la dissolvenza sul nascere. I pulsanti restavano invisibili, in tutte le modalità,
     * finché non si riapriva e richiudeva la ghiera. Si può chiamare quante volte si vuole: rimette a posto ciò che trova.
     */
    private fun syncLensBar(animate: Boolean = true) {
        val capsule = binding.lensCapsule
        val goal = if (isZoomWheelVisible || quickVideoChromeHidden) 0f else 1f
        val fading = lensBarFade?.isRunning == true
        if (fading && goal == lensBarGoal && animate) return
        lensBarGoal = goal
        val wanted = if (goal > 0f) View.VISIBLE else View.INVISIBLE
        if (!fading && capsule.alpha == goal && capsule.visibility == wanted) return
        dropLensBarFade()
        // Finché era nascosta non la si vedeva, qualunque fosse la sua trasparenza
        if (capsule.visibility != View.VISIBLE) capsule.alpha = 0f
        if (goal > 0f) capsule.visibility = View.VISIBLE
        if (!animate || !capsule.isLaidOut) {
            settleLensBar()
            return
        }
        val fade = ValueAnimator.ofFloat(capsule.alpha, goal).apply {
            duration = if (goal > 0f) 230L else 140L
            interpolator = if (goal > 0f) iosInterpolator else iosExitInterpolator
            addUpdateListener { va ->
                val seen = (va.animatedValue as Float).coerceIn(0f, 1f)
                capsule.alpha = seen
                val s = if (isLensCapsuleMorphRunning) 1f else 0.92f + 0.08f * seen
                capsule.scaleX = s
                capsule.scaleY = s
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (lensBarFade === animation) settleLensBar()
                }
            })
        }
        lensBarFade = fade
        fade.start()
    }

    /** Ferma la dissolvenza dov'è. */
    private fun dropLensBarFade() {
        val fade = lensBarFade
        lensBarFade = null
        fade?.cancel()
    }

    private fun settleLensBar() {
        lensBarFade = null
        binding.lensCapsule.apply {
            alpha = lensBarGoal
            scaleX = 1f
            scaleY = 1f
            visibility = if (lensBarGoal > 0f) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun setZoomWheelVisible(visible: Boolean, autoHide: Boolean = true) {
        mainHandler.removeCallbacks(hideZoomWheelRunnable)
        val shouldShow = visible
        if (isZoomWheelVisible == shouldShow) {
            if (shouldShow) {
                updateZoomCarouselPillText(desiredZoomRatio)
                if (autoHide) mainHandler.postDelayed(hideZoomWheelRunnable, 2000L)
            }
            return
        }
        isZoomWheelVisible = shouldShow
        if (shouldShow) {
            if (isShareDockVisible) setQuickShareDockVisible(false)
            if (isSettingsPanelVisible) setSettingsPanelVisible(false)
            if (isStylesPanelVisible) setStylesPanelVisible(false)
            if (isMagicPanelVisible) setMagicPanelVisible(false)
            mainHandler.removeCallbacks(hideZoomBadgeRunnable)
            binding.tvZoomBadge.animate().cancel()
            binding.tvZoomBadge.visibility = View.GONE

            configureZoomWheelOrientation(isLandscapeUi)
            syncZoomWheelConfig()
            updateZoomCarouselPillText(desiredZoomRatio)

            binding.zoomWheelView.apply {
                alpha = 0f
                scaleX = 0.88f
                scaleY = 0.94f
                translationX = 0f
                translationY = 0f
                visibility = View.VISIBLE
                bringToFront()
                animate().cancel()
                animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(iosInterpolator)
                    .start()
            }

            val pillEnterShift = dp(8).toFloat()
            binding.tvZoomCarouselPill.apply {
                alpha = 0f
                scaleX = 0.86f
                scaleY = 0.86f
                translationX = if (isLandscapeUi) pillEnterShift else 0f
                translationY = if (isLandscapeUi) 0f else pillEnterShift
                visibility = View.VISIBLE
                animate().cancel()
                animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationX(0f)
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(iosInterpolator)
                    .start()
            }

            if (autoHide) {
                mainHandler.postDelayed(hideZoomWheelRunnable, 2000L)
            }
        } else {
            binding.zoomWheelView.animate().cancel()
            binding.zoomWheelView.animate()
                .alpha(0f)
                .scaleX(0.90f)
                .scaleY(0.94f)
                .setDuration(190L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (!isZoomWheelVisible) {
                        binding.zoomWheelView.visibility = View.GONE
                        binding.zoomWheelView.scaleX = 1f
                        binding.zoomWheelView.scaleY = 1f
                    }
                }
                .start()

            binding.tvZoomCarouselPill.animate().cancel()
            binding.tvZoomCarouselPill.animate()
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .translationY(if (isLandscapeUi) 0f else dp(6).toFloat())
                .translationX(if (isLandscapeUi) dp(6).toFloat() else 0f)
                .setDuration(170L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (!isZoomWheelVisible) {
                        binding.tvZoomCarouselPill.visibility = View.GONE
                        binding.tvZoomCarouselPill.translationX = 0f
                        binding.tvZoomCarouselPill.translationY = 0f
                        binding.tvZoomCarouselPill.scaleX = 1f
                        binding.tvZoomCarouselPill.scaleY = 1f
                    }
                }
                .start()
        }
        syncLensBar()
        updateZoomStabilizationButtonUi()
        updateLensButtonsUi()
        updateNightVideoControlsUi()
        updatePortraitBokehControlsUi()
        updateAddMeUi()
        updateMagicCaptureUi()
    }

    private fun showZoomBadge(zoom: Float, forceDuringRecording: Boolean = false) {
        if (isZoomWheelVisible) {
            updateZoomCarouselPillText(zoom)
            return
        }
        if (activeRecording != null && !forceDuringRecording) return
        binding.tvZoomBadge.text = if (zoom >= 10f) {
            String.format(Locale.US, "%dx", zoom.roundToInt())
        } else {
            String.format(Locale.US, "%.1fx", zoom)
        }
        if (binding.tvZoomBadge.visibility != View.VISIBLE) {
            binding.tvZoomBadge.alpha = 0f
            binding.tvZoomBadge.scaleX = 0.90f
            binding.tvZoomBadge.scaleY = 0.90f
            binding.tvZoomBadge.visibility = View.VISIBLE
            binding.tvZoomBadge.animate().cancel()
            binding.tvZoomBadge.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(iosInterpolator)
                .start()
        } else {
            binding.tvZoomBadge.animate().cancel()
            binding.tvZoomBadge.alpha = 1f
            binding.tvZoomBadge.scaleX = 1f
            binding.tvZoomBadge.scaleY = 1f
        }
        mainHandler.removeCallbacks(hideZoomBadgeRunnable)
        mainHandler.postDelayed(hideZoomBadgeRunnable, 950L)
    }

    private fun showModeBanner(text: String, durationMs: Long = 2200L) {
        val wasHidden = binding.tvModeBanner.visibility != View.VISIBLE
        binding.tvModeBanner.text = text
        binding.tvModeBanner.animate().cancel()
        if (wasHidden) {
            binding.tvModeBanner.alpha = 0f
            binding.tvModeBanner.translationY = -dp(5).toFloat()
            binding.tvModeBanner.visibility = View.VISIBLE
            binding.tvModeBanner.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(iosInterpolator)
                .start()
        } else {
            binding.tvModeBanner.alpha = 1f
            binding.tvModeBanner.translationY = 0f
            binding.tvModeBanner.visibility = View.VISIBLE
        }
        mainHandler.removeCallbacks(hideModeBannerRunnable)
        if (durationMs > 0L) {
            mainHandler.postDelayed(hideModeBannerRunnable, durationMs)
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

        if (!isVideoMode && !isMagicCaptureMode && !isQuickVideoRebindSession &&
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
        val isVideoLikeSession = isVideoMode || isMagicCaptureMode || isQuickVideoRebindSession
        val lowLightTuning = lowLightFluidityEngine.resolveTuning(
            slot = getCurrentActiveLensColorSlot(),
            requestedFps = if (isVideoMode) videoFps else 60,
            isPixelProProfile = isPixelProLowLightDevice()
        )
        if (!isManualExposure && boundCamera.cameraInfo.exposureState.isExposureCompensationSupported) {
            val modeEvBoost = when {
                isNightVideoMode -> nightVideoEvBoostSteps
                !isVideoMode && currentPhotoMode == PhotoMode.NIGHT && activeExtensionMode == ExtensionMode.NONE -> 4
                // Micro-protezione ombre -1 EV SOLO in Video / Video Rapido (mai sulle Foto, per non chiudere le ombre!)
                evCompensation == 0 && !isMagicCaptureMode && (isVideoMode || isQuickVideoRebindSession) ->
                    lowLightTuning.evProtectionBias
                else -> evCompensation
            }
            boundCamera.cameraControl.setExposureCompensationIndex(
                modeEvBoost.coerceIn(evRange.lower, evRange.upper)
            )
        }

        if (!isVideoLikeSession && activeExtensionMode != ExtensionMode.NONE) {
            // Con Google Night Sight / HDR+ Extensions NON toccare Camera2CameraControl:
            // lascia 100% del controllo di esposizione multi-frame, OIS e NR all'ISP Google Tensor!
            return
        }

        try {
            val c2Control = Camera2CameraControl.from(boundCamera.cameraControl)
            val isLongExposureMode = !isVideoMode && currentPhotoMode == PhotoMode.LONG_EXPOSURE
            val isNightFallbackMode = !isVideoMode && currentPhotoMode == PhotoMode.NIGHT && activeExtensionMode == ExtensionMode.NONE
            val hasManualOverride = isManualExposure || manualFocusDist != null || wbModeIndex != 0 || isLongExposureMode || isNightFallbackMode || isNightVideoMode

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
                if (selectedPhotoStyle.isMonochrome) CaptureRequest.CONTROL_EFFECT_MODE_MONO else CaptureRequest.CONTROL_EFFECT_MODE_OFF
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

            if (manualFocusDist != null && minFocusDistance > 0f) {
                opts.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                opts.setCaptureRequestOption(
                    CaptureRequest.LENS_FOCUS_DISTANCE,
                    manualFocusDist!!.coerceIn(0f, max(0f, minFocusDistance))
                )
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
        zoomFollower?.onFrameResult(ts, zoom, "${physical.orEmpty()}/${focal ?: 0f}")
    }

    /**
     * Notturna e simili: la sessione la gestisce il telefono, che dei suoi fotogrammi può dire molto, poco o niente. Qui si
     * prende ciò che dice; se non basta ci pensa [zoomProbe].
     */
    private inner class ExtensionFrames : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            lastTelemetryMs = SystemClock.elapsedRealtime()
            if (firstTelemetryMs == 0L) firstTelemetryMs = lastTelemetryMs
            forwardFrameZoom(result, complete = true)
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
            lastTelemetryMs = SystemClock.elapsedRealtime()
            if (firstTelemetryMs == 0L) firstTelemetryMs = lastTelemetryMs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                nightIndicator = result.get(CaptureResult.EXTENSION_NIGHT_MODE_INDICATOR) ?: 0
            }
            watchNearLimit(result)
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val wbGains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
            val frameDurNs = result.get(CaptureResult.SENSOR_FRAME_DURATION)
            val reportedAeRange = result.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)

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
                        (isVideoMode || isMagicCaptureMode || isQuickVideoRebindSession || !isPixelDevice() || isCustomStyleActive())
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

            evaluatePhotoPreviewFpsTelemetry(activePhysId, frameDurNs, reportedAeRange)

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
                val pixelPro = isPixelProLowLightDevice()
                if (isVideoMode && currentVideoSubMode != VideoSubMode.NIGHT) {
                    val effectiveMaxFps = realVideoFps()
                    val tuning = lowLightFluidityEngine.resolveTuning(activeSlotForLight, effectiveMaxFps, pixelPro)
                    val nextRange = videoFpsRange(tuning.recommendedFps)
                    if (nextRange != null && activeVideoLockedFpsRange != nextRange) {
                        activeVideoLockedFpsRange = nextRange
                    }
                    mainHandler.removeCallbacks(applyLowLightControlsRunnable)
                    mainHandler.post(applyLowLightControlsRunnable)
                }
                // In modalità Foto lasciamo il range adattivo 60 Hz unificato gestito nativamente dall'ISP Tensor:
                // nessuna chiamata setCaptureRequestOptions al volo su cambio lente / luce -> ZERO freeze da 200 ms!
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
                (isVideoMode || isMagicCaptureMode || isQuickVideoRebindSession || !isPixelDevice())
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

    private fun setupUiListeners() {
        binding.zoomMinimapView.onToggleExpand = {
            haptics.click(binding.zoomMinimapView)
            isZoomMinimapExpanded = !isZoomMinimapExpanded
            savePreferences()
            binding.zoomMinimapView.isExpanded = isZoomMinimapExpanded
            applyZoomMinimapSize(animate = true)
        }
        binding.zoomMinimapView.onRecenterTap = {
            haptics.confirm(binding.zoomMinimapView)
            pulseTapAnimation(binding.zoomMinimapView)
            recenterZoomMinimapAndLockFocus()
        }

        binding.btnGrantPermission.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            askCameraPermission()
        }

        binding.settingsPanelInclude.btnRes12Mp.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setRearHighRes50Mp(false)
        }

        binding.settingsPanelInclude.btnRes50Mp.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (!isFrontCamera) {
                setRearHighRes50Mp(true)
            }
        }

        binding.settingsPanelInclude.btn50MpLowLightAuto.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (!smart50MpLowLightHdrPlus) {
                smart50MpLowLightHdrPlus = true
                savePreferences()
                updateSettingsPanelUi()
                showModeBanner("${activePixelLensProfile.rearHighResLabel} al buio • Auto ${activePixelLensProfile.rearStandardLabel} HDR+ multi-frame", durationMs = 1800L)
            }
        }

        binding.settingsPanelInclude.btn50MpLowLightForce.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (smart50MpLowLightHdrPlus) {
                smart50MpLowLightHdrPlus = false
                savePreferences()
                updateSettingsPanelUi()
                showModeBanner("${activePixelLensProfile.rearHighResLabel} al buio • Sempre ${activePixelLensProfile.rearHighResLabel} HI RES", durationMs = 1800L)
            }
        }

        binding.btnStylesToggle.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setStylesPanelVisible(!isStylesPanelVisible)
        }

        // Controlli Stili stile Pixel Camera (pillola in alto + frecce laterali + sotto-barra compatta sotto l'otturatore)
        binding.pixelStylesOverlay.tvPixelStyleActivePill.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            toggleStylesPresetStrip(!isStylesPresetStripOpen)
        }
        binding.pixelStylesOverlay.btnStylePrevArrow.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            stepPhotoStyleCarousel(delta = -1)
        }
        binding.pixelStylesOverlay.btnStyleNextArrow.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            stepPhotoStyleCarousel(delta = +1)
        }

        binding.pixelStylesOverlay.btnStyleOriginal.setOnClickListener { selectPhotoStyle(PhotoStyle.ORIGINAL, it) }
        binding.pixelStylesOverlay.btnStyleVivid.setOnClickListener { selectPhotoStyle(PhotoStyle.VIVID, it) }
        binding.pixelStylesOverlay.btnStyleWarm.setOnClickListener { selectPhotoStyle(PhotoStyle.WARM, it) }
        binding.pixelStylesOverlay.btnStyleCool.setOnClickListener { selectPhotoStyle(PhotoStyle.COOL, it) }
        binding.pixelStylesOverlay.btnStyleContrast.setOnClickListener { selectPhotoStyle(PhotoStyle.CONTRAST, it) }
        binding.pixelStylesOverlay.btnStyleCinema.setOnClickListener { selectPhotoStyle(PhotoStyle.CINEMA, it) }
        binding.pixelStylesOverlay.btnStyleFilm.setOnClickListener { selectPhotoStyle(PhotoStyle.FILM, it) }
        binding.pixelStylesOverlay.btnStyleBw.setOnClickListener { selectPhotoStyle(PhotoStyle.BW, it) }
        binding.pixelStylesOverlay.btnStyleBwDramatic.setOnClickListener { selectPhotoStyle(PhotoStyle.BW_DRAMATIC, it) }

        binding.stylesPanelInclude.dockSubBack.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            switchStylesDockLevel(enterStylesSubDock = false, animate = true)
        }
        binding.stylesPanelInclude.dockSubStylePreset.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (activeStyleTuneTab != null) {
                activeStyleTuneTab = null
                updateStylesPanelUi()
                syncModalPanelChrome()
            } else {
                toggleStylesPresetStrip(!isStylesPresetStripOpen)
            }
        }
        binding.stylesPanelInclude.dockSubBrightness.setOnClickListener { selectStyleSubTab(StyleTab.BRIGHTNESS, it) }
        binding.stylesPanelInclude.dockSubContrast.setOnClickListener { selectStyleSubTab(StyleTab.CONTRAST, it) }
        binding.stylesPanelInclude.dockSubSaturation.setOnClickListener { selectStyleSubTab(StyleTab.SATURATION, it) }
        binding.stylesPanelInclude.dockSubWarmth.setOnClickListener { selectStyleSubTab(StyleTab.WARMTH, it) }
        binding.stylesPanelInclude.dockSubReset.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            resetPhotoStyles()
        }

        // Pulsante Stabilizzazione dello zoom (icona mano >= 15x stile Google Camera)
        binding.btnZoomStabilization.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            if (isZoomWheelVisible) {
                mainHandler.removeCallbacks(hideZoomWheelRunnable)
                mainHandler.postDelayed(hideZoomWheelRunnable, 2200L)
            }
            toggleZoomStabilizationLock()
        }

        // Pulsante Suite Magic Capture (Pixel 11 / 11 Pro / 11 Pro XL) tra Condividi e Otturatore
        binding.btnMagicCapture.setOnClickListener {
            if (activeRecording != null || isCapturing) return@setOnClickListener
            haptics.confirm(it)
            pulseTapAnimation(it)
            toggleMagicCaptureMode()
        }
        binding.btnMagicCapture.setOnLongClickListener {
            if (activeRecording != null) return@setOnLongClickListener true
            haptics.confirm(it)
            pulseTapAnimation(it)
            setMagicPanelVisible(!isMagicPanelVisible)
            true
        }

        // Barra rapida Magic Capture nel mirino
        binding.btnMagicBoostToggle.setOnClickListener {
            if (activeRecording != null) return@setOnClickListener
            haptics.click(it)
            pulseTapAnimation(it)
            setMagicVideoBoostEnabled(!magicVideoBoostEnabled)
        }
        binding.btnMagicStableToggle.setOnClickListener {
            if (activeRecording != null) return@setOnClickListener
            haptics.click(it)
            pulseTapAnimation(it)
            setMagicProStableEnabled(!magicProStableEnabled)
        }
        binding.btnMagicAutoEditToggle.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            magicAutoEditEnabled = !magicAutoEditEnabled
            savePreferences()
            updateMagicCaptureUi()
            updateMagicPanelUi()
            showModeBanner(
                if (magicAutoEditEnabled) "Magic Capture • Modifica automatica attiva"
                else "Magic Capture • Scatti originali (Auto Edit disattivo)",
                durationMs = 1500L
            )
        }
        binding.btnMagicSuiteSheet.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setMagicPanelVisible(!isMagicPanelVisible)
        }

        // Pannello completo Suite Magic Capture
        binding.magicPanelInclude.btnCloseMagicPanel.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setMagicPanelVisible(false)
        }
        binding.magicPanelInclude.btnMagicBoostOff.setOnClickListener {
            if (activeRecording != null) return@setOnClickListener
            haptics.click(it); pulseTapAnimation(it); setMagicVideoBoostEnabled(false)
        }
        binding.magicPanelInclude.btnMagicBoostOn.setOnClickListener {
            if (activeRecording != null) return@setOnClickListener
            haptics.click(it); pulseTapAnimation(it); setMagicVideoBoostEnabled(true)
        }
        binding.magicPanelInclude.btnMagicStableOff.setOnClickListener {
            if (activeRecording != null) return@setOnClickListener
            haptics.click(it); pulseTapAnimation(it); setMagicProStableEnabled(false)
        }
        binding.magicPanelInclude.btnMagicStableOn.setOnClickListener {
            if (activeRecording != null) return@setOnClickListener
            haptics.click(it); pulseTapAnimation(it); setMagicProStableEnabled(true)
        }
        binding.magicPanelInclude.btnMagicAutoManual.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            magicAutoShotsLevel = MagicAutoShotsLevel.MANUAL
            savePreferences(); updateMagicPanelUi()
        }
        binding.magicPanelInclude.btnMagicAutoBalanced.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            magicAutoShotsLevel = MagicAutoShotsLevel.AUTO
            savePreferences(); updateMagicPanelUi()
        }
        binding.magicPanelInclude.btnMagicAutoMax.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            magicAutoShotsLevel = MagicAutoShotsLevel.MAX
            savePreferences(); updateMagicPanelUi()
        }
        binding.magicPanelInclude.btnMagicAutoEditOff.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            magicAutoEditEnabled = false
            savePreferences(); updateMagicCaptureUi(); updateMagicPanelUi()
        }
        binding.magicPanelInclude.btnMagicAutoEditOn.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            magicAutoEditEnabled = true
            savePreferences(); updateMagicCaptureUi(); updateMagicPanelUi()
        }
        binding.magicPanelInclude.btnMagicLimit2m.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            magicLimit2MinEnabled = true
            savePreferences(); updateMagicPanelUi()
        }
        binding.magicPanelInclude.btnMagicLimitUnl.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            magicLimit2MinEnabled = false
            savePreferences(); updateMagicPanelUi()
        }
        binding.magicPanelInclude.btnLaunchPhoto.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            appLaunchMode = AppLaunchMode.PHOTO
            savePreferences(); updateMagicPanelUi()
            showModeBanner("Avvio app: Foto", durationMs = 1400L)
        }
        binding.magicPanelInclude.btnLaunchVideo.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            appLaunchMode = AppLaunchMode.VIDEO
            savePreferences(); updateMagicPanelUi()
            showModeBanner("Avvio app: Video", durationMs = 1400L)
        }
        binding.magicPanelInclude.btnLaunchMagic.setOnClickListener {
            haptics.click(it); pulseTapAnimation(it)
            appLaunchMode = AppLaunchMode.MAGIC_CAPTURE
            savePreferences(); updateMagicPanelUi()
            showModeBanner("Avvio app: Magic Capture", durationMs = 1400L)
        }

        binding.magicPanelInclude.magicFrameSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                loadMagicFramePreviewAtProgress(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                haptics.tick(seekBar)
            }
        })
        binding.magicPanelInclude.btnMagicSaveFrame.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            saveSelectedMagicFrameHd()
        }

        // Dock Google Camera (Stili | Foto Notturna | Ombre | Esposizione | Bilanciamento bianco | Messa a fuoco | Tempo di esposizione | ISO | Reimposta)
        binding.stylesPanelInclude.btnStylesHandle.setOnClickListener {
            haptics.tick(it)
            setStylesPanelVisible(false)
        }
        binding.stylesPanelInclude.dockItemStyles.setOnClickListener { selectDockTool(DockTool.STYLES, it) }
        binding.stylesPanelInclude.dockItemNight.setOnClickListener { selectDockTool(DockTool.NIGHT_SIGHT, it) }
        binding.stylesPanelInclude.dockItemShadows.setOnClickListener { selectDockTool(DockTool.SHADOWS, it) }
        binding.stylesPanelInclude.dockItemExposure.setOnClickListener { selectDockTool(DockTool.EXPOSURE, it) }
        binding.stylesPanelInclude.dockItemWb.setOnClickListener { selectDockTool(DockTool.WB, it) }
        binding.stylesPanelInclude.dockItemFocus.setOnClickListener { selectDockTool(DockTool.FOCUS, it) }
        binding.stylesPanelInclude.dockItemShutter.setOnClickListener { selectDockTool(DockTool.SHUTTER, it) }
        binding.stylesPanelInclude.dockItemIso.setOnClickListener { selectDockTool(DockTool.ISO, it) }
        binding.stylesPanelInclude.dockItemReset.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            resetAllStylesAndDockControls()
        }

        binding.pixelStylesOverlay.btnDockNightOff.setOnClickListener { setDockNightSightMode(NightSightQuickMode.OFF, it) }
        binding.pixelStylesOverlay.btnDockNightAuto.setOnClickListener { setDockNightSightMode(NightSightQuickMode.AUTO, it) }
        binding.pixelStylesOverlay.btnDockNightOn.setOnClickListener { setDockNightSightMode(NightSightQuickMode.ON, it) }

        val dockWbButtons = listOf(
            binding.pixelStylesOverlay.btnDockWb0,
            binding.pixelStylesOverlay.btnDockWb1,
            binding.pixelStylesOverlay.btnDockWb2,
            binding.pixelStylesOverlay.btnDockWb3,
            binding.pixelStylesOverlay.btnDockWb4,
            binding.pixelStylesOverlay.btnDockWb5
        )
        dockWbButtons.forEachIndexed { idx, btn ->
            btn.setOnClickListener {
                haptics.tick(it)
                pulseTapAnimation(it)
                wbModeIndex = idx.coerceIn(0, wbModes.lastIndex)
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
                updateStylesPanelUi()
            }
        }

        binding.pixelStylesOverlay.btnPixelFloatValue.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            resetActivePixelFloatingControl()
        }
        binding.pixelStylesOverlay.btnPixelSliderMinus.setOnClickListener {
            haptics.tick(it)
            nudgePixelFloatingSlider(-1)
        }
        binding.pixelStylesOverlay.btnPixelSliderPlus.setOnClickListener {
            haptics.tick(it)
            nudgePixelFloatingSlider(+1)
        }

        binding.pixelStylesOverlay.dockParamSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                var effectiveProgress = progress
                if (isInStylesSubDock && activeStyleTuneTab != null) {
                    if (abs(progress - 50) <= 2) {
                        effectiveProgress = 50
                        if (seekBar?.progress != 50) seekBar?.progress = 50
                    }
                    if (abs(effectiveProgress - lastStyleSeekHapticProgress) >= 4 || effectiveProgress == 50) {
                        lastStyleSeekHapticProgress = effectiveProgress
                        if (effectiveProgress == 50) haptics.click(seekBar) else haptics.tick(seekBar)
                    }
                    applyStyleSeekBarProgress(effectiveProgress)
                    return
                }
                if (selectedDockTool == DockTool.SHADOWS && abs(progress - 50) <= 2) {
                    effectiveProgress = 50
                    if (seekBar?.progress != 50) seekBar?.progress = 50
                } else if (selectedDockTool == DockTool.EXPOSURE) {
                    val zeroPos = (0 - evRange.lower).coerceIn(0, max(1, evRange.upper - evRange.lower))
                    if (abs(progress - zeroPos) <= 1 && progress != zeroPos) {
                        effectiveProgress = zeroPos
                        seekBar?.progress = zeroPos
                    }
                }
                val stepThreshold = when (selectedDockTool) {
                    DockTool.WB, DockTool.EXPOSURE, DockTool.SHUTTER -> 1
                    else -> 4
                }
                if (lastDockSeekHapticProgress < 0 || abs(effectiveProgress - lastDockSeekHapticProgress) >= stepThreshold) {
                    lastDockSeekHapticProgress = effectiveProgress
                    val atZero = (selectedDockTool == DockTool.SHADOWS && effectiveProgress == 50) ||
                        (selectedDockTool == DockTool.EXPOSURE && effectiveProgress == (0 - evRange.lower)) ||
                        (selectedDockTool != DockTool.SHADOWS && selectedDockTool != DockTool.EXPOSURE && effectiveProgress == 0)
                    if (atZero) haptics.click(seekBar) else haptics.tick(seekBar)
                }
                applyDockSliderProgress(effectiveProgress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                lastDockSeekHapticProgress = seekBar?.progress ?: -1
                lastStyleSeekHapticProgress = seekBar?.progress ?: 50
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if ((isInStylesSubDock && activeStyleTuneTab != null) || selectedDockTool == DockTool.SHADOWS) {
                    savePreferences()
                }
            }
        })

        binding.btnCameraSettings.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setSettingsPanelVisible(!isSettingsPanelVisible)
        }

        binding.settingsPanelInclude.btnCloseSettings.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setSettingsPanelVisible(false)
        }
        binding.settingsPanelInclude.btnSettingsHandle.setOnClickListener {
            haptics.tick(it)
            setSettingsPanelVisible(false)
        }
        binding.panelBackdropScrim.setOnClickListener {
            haptics.tick(it)
            if (isSettingsPanelVisible) setSettingsPanelVisible(false)
            if (isStylesPanelVisible) setStylesPanelVisible(false)
        }

        // Selezione sensore posteriore (Auto / Ultra-wide .5x / Principale 1x / Tele 5x)
        binding.settingsPanelInclude.btnSensorAuto.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            selectRearSensor(RearSensorSlot.AUTO)
        }
        binding.settingsPanelInclude.btnSensorUw.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            selectRearSensor(RearSensorSlot.ULTRAWIDE)
        }
        binding.settingsPanelInclude.btnSensorMain.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            selectRearSensor(RearSensorSlot.MAIN)
        }
        binding.settingsPanelInclude.btnSensorTele.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            selectRearSensor(RearSensorSlot.TELEPHOTO)
        }
        binding.settingsPanelInclude.btnSensorMacro.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            selectRearSensor(RearSensorSlot.MACRO)
        }

        binding.settingsPanelInclude.btnRatio43.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setPhotoAspectRatio(PhotoAspectRatio.RATIO_4_3)
        }

        binding.settingsPanelInclude.btnRatio169.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setPhotoAspectRatio(PhotoAspectRatio.RATIO_16_9)
        }

        binding.settingsPanelInclude.btnSettingsOneHandOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            oneHandZoomEnabled = false
            savePreferences()
            updateOneHandZoomVisibility()
            updateSettingsPanelUi()
            showStatus("Pulsante Zoom+ nascosto")
        }

        binding.settingsPanelInclude.btnSettingsOneHandOn.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            oneHandZoomEnabled = true
            savePreferences()
            updateOneHandZoomVisibility()
            updateSettingsPanelUi()
            showStatus("Pulsante Zoom+ attivo")
        }

        binding.settingsPanelInclude.btnSettingsRawOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setRawDngEnabled(false)
        }

        binding.settingsPanelInclude.btnSettingsRawOn.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setRawDngEnabled(true)
        }

        binding.settingsPanelInclude.btnSettingsAfCont.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setContinuousAutoFocus(true)
        }

        binding.settingsPanelInclude.btnSettingsAfTouch.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setContinuousAutoFocus(false)
        }

        binding.settingsPanelInclude.btnSettingsUhdrOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (ultraHdrEnabled) {
                ultraHdrEnabled = false
                savePreferences()
                updateQualityButtonUi()
                updateSettingsPanelUi()
                if (!isVideoMode) bindCameraUseCases(animateTransition = true)
            }
        }

        binding.settingsPanelInclude.btnSettingsUhdrOn.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (!supportsUltraHdr && !isVideoMode) {
                showStatus("Ultra HDR 10-bit non supportato su questa lente")
                return@setOnClickListener
            }
            if (!isVideoMode && currentPhotoMode != PhotoMode.STANDARD && currentPhotoMode != PhotoMode.PORTRAIT) {
                showStatus("Ultra HDR disponibile in modalità Foto e Ritratto")
                return@setOnClickListener
            }
            if (!ultraHdrEnabled) {
                ultraHdrEnabled = true
                savePreferences()
                updateQualityButtonUi()
                updateSettingsPanelUi()
                if (!isVideoMode) bindCameraUseCases(animateTransition = true)
            }
        }

        binding.settingsPanelInclude.btnSettingsShadowBoostOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (pixelShadowBoostEnabled) {
                pixelShadowBoostEnabled = false
                savePreferences()
                updateSettingsPanelUi()
                showModeBanner("Recupero Ombre HDR+ disattivato • Scatto ISP puro", durationMs = 1700L)
            }
        }

        binding.settingsPanelInclude.btnSettingsShadowBoostOn.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (!pixelShadowBoostEnabled) {
                pixelShadowBoostEnabled = true
                savePreferences()
                updateSettingsPanelUi()
                showModeBanner("Recupero Ombre HDR+ attivo • Ombre aperte & micro-contrasto", durationMs = 1900L)
            }
        }

        binding.settingsPanelInclude.btnSettingsVidFhd.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setVideoResolution(VideoResolution.FHD_1080P)
        }

        binding.settingsPanelInclude.btnSettingsVid4k.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setVideoResolution(VideoResolution.UHD_4K)
        }

        binding.settingsPanelInclude.btnSettingsVid8k.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setVideoResolution(VideoResolution.UHD_8K)
        }

        binding.settingsPanelInclude.btnSettingsFps24.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setVideoFps(24)
        }

        binding.settingsPanelInclude.btnSettingsFps30.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setVideoFps(30)
        }

        binding.settingsPanelInclude.btnSettingsFps60.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setVideoFps(60)
        }

        binding.settingsPanelInclude.btnSettingsCodecH264.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setHevcVideoEnabled(false)
        }

        binding.settingsPanelInclude.btnSettingsCodecHevc.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setHevcVideoEnabled(true)
        }

        binding.settingsPanelInclude.btnSettingsQualityStd.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setMaxMediaQualityEnabled(false)
        }
        binding.settingsPanelInclude.btnSettingsQualityMax.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            setMaxMediaQualityEnabled(true)
        }

        binding.settingsPanelInclude.btnSettingsColorHarmonyOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setLensColorHarmonyMode(LensColorHarmonyMode.OFF)
        }
        binding.settingsPanelInclude.btnSettingsColorHarmonyAuto.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            setLensColorHarmonyMode(LensColorHarmonyMode.AUTO)
        }
        binding.settingsPanelInclude.btnSettingsColorHarmonyLock.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            setLensColorHarmonyMode(LensColorHarmonyMode.LOCK_VIDEO_WB)
        }

        binding.settingsPanelInclude.btnSettingsOisOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (activeRecording != null) return@setOnClickListener
            opticalStabilizationEnabled = false
            savePreferences()
            applyCamera2ProControls()
            updateSettingsPanelUi()
            if (isVideoMode) bindCameraUseCases(animateTransition = false)
            showStatus("Stabilizzazione ottica disattivata")
        }

        binding.settingsPanelInclude.btnSettingsOisOn.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            if (activeRecording != null) return@setOnClickListener
            opticalStabilizationEnabled = true
            savePreferences()
            applyCamera2ProControls()
            updateSettingsPanelUi()
            if (isVideoMode) bindCameraUseCases(animateTransition = false)
            showStatus("Stabilizzazione ottica (OIS) attiva")
        }

        binding.settingsPanelInclude.btnSettingsHapticOff.setOnClickListener {
            pulseTapAnimation(it)
            haptics.enabled = false
            savePreferences()
            updateSettingsPanelUi()
            showStatus("Feedback aptico disattivato")
        }

        binding.settingsPanelInclude.btnSettingsHapticOn.setOnClickListener {
            haptics.enabled = true
            savePreferences()
            haptics.confirm(it)
            pulseTapAnimation(it)
            updateSettingsPanelUi()
            showStatus("Feedback aptico attivato")
        }

        binding.settingsPanelInclude.btnSettingsZoomSyncOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setZoomSyncEnabled(false)
        }
        binding.settingsPanelInclude.btnSettingsZoomSyncOn.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setZoomSyncEnabled(true)
        }
        binding.settingsPanelInclude.btnSettingsMiniatureFluid.setOnClickListener {
            haptics.tick(it)
            setSecondCameraMiniature(false)
        }
        binding.settingsPanelInclude.btnSettingsMiniatureLive.setOnClickListener {
            haptics.tick(it)
            setSecondCameraMiniature(true)
        }
        binding.settingsPanelInclude.btnSettingsBurstOff.setOnClickListener {
            haptics.tick(it)
            setBurstFusionEnabled(false)
        }
        binding.settingsPanelInclude.btnSettingsBurstOn.setOnClickListener {
            haptics.tick(it)
            setBurstFusionEnabled(true)
        }
        binding.settingsPanelInclude.btnSettingsExportDiag.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            shareCameraDiagnostics()
        }

        binding.settingsPanelInclude.btnSettingsVolShutter.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            volumeKeyAction = VolumeKeyAction.SHUTTER
            savePreferences()
            updateSettingsPanelUi()
            showStatus("Tasti volume: Otturatore")
        }

        binding.settingsPanelInclude.btnSettingsVolZoom.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            volumeKeyAction = VolumeKeyAction.ZOOM
            savePreferences()
            updateSettingsPanelUi()
            showStatus("Tasti volume: Zoom")
        }

        binding.settingsPanelInclude.btnSettingsVolSystem.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            volumeKeyAction = VolumeKeyAction.VOLUME
            savePreferences()
            updateSettingsPanelUi()
            showStatus("Tasti volume: Volume di sistema")
        }

        // Controlli Flash, Timer e Griglia spostati nel pannello Impostazioni (ingranaggio)
        binding.settingsPanelInclude.btnSettingsFlashOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setFlashModeSetting(FlashMode.OFF)
        }
        binding.settingsPanelInclude.btnSettingsFlashAuto.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setFlashModeSetting(FlashMode.AUTO)
        }
        binding.settingsPanelInclude.btnSettingsFlashOn.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setFlashModeSetting(FlashMode.ON)
        }
        binding.settingsPanelInclude.btnSettingsFlashTorch.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setFlashModeSetting(FlashMode.TORCH)
        }

        binding.settingsPanelInclude.btnSettingsTimer0.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setTimerSetting(0)
        }
        binding.settingsPanelInclude.btnSettingsTimer3.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setTimerSetting(3)
        }
        binding.settingsPanelInclude.btnSettingsTimer10.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setTimerSetting(10)
        }

        binding.settingsPanelInclude.btnSettingsGridOff.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setGridModeSetting(GridMode.OFF)
        }
        binding.settingsPanelInclude.btnSettingsGridLevel.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setGridModeSetting(GridMode.LEVEL_ONLY)
        }
        binding.settingsPanelInclude.btnSettingsGridAll.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            setGridModeSetting(GridMode.GRID_AND_LEVEL)
        }

        // Capsula Lenti Rapide stile Google Camera: tocco = transizione fluida + pillola bianca scorrevole; tieni premuto = carosello
        binding.btnLens05x.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            if (isFrontCamera) {
                smoothAnimateZoomTo(getFrontWideZoomRatio())
            } else if (isRearMacroMode()) {
                smoothAnimateZoomTo(getEffectiveMinDisplayZoom())
            } else {
                handleLensPresetTap(getUltrawideOpticalZoom(), RearSensorSlot.ULTRAWIDE)
            }
        }
        binding.btnLens1x.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            if (isFrontCamera) {
                smoothAnimateZoomTo(getFrontSecondaryZoomRatio())
            } else if (isRearMacroMode()) {
                smoothAnimateZoomTo(1.0f)
            } else {
                handleLensPresetTap(1.0f, RearSensorSlot.MAIN)
            }
        }
        binding.btnLens2x.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            if (isRearMacroMode()) {
                smoothAnimateZoomTo(2.0f)
                return@setOnClickListener
            }
            val teleZoom = getTelephotoOpticalZoom()
            if (hasPhysicalTelephoto() && teleZoom <= 2.4f) {
                handleLensPresetTap(teleZoom, RearSensorSlot.TELEPHOTO)
            } else {
                handleLensPresetTap(2.0f, RearSensorSlot.MAIN)
            }
        }
        binding.btnLens5x.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            handleLensPresetTap(getMidTelePresetZoom(), RearSensorSlot.TELEPHOTO)
        }
        binding.btnLens10x.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            handleLensPresetTap(10.0f, RearSensorSlot.TELEPHOTO)
        }

        // Selettore Principale Foto | Video con transizione fluida stile Google Camera
        binding.btnPrimaryPhoto.setOnClickListener {
            if ((!isVideoMode && !isMagicCaptureMode) || activeRecording != null) return@setOnClickListener
            haptics.click(it)
            isMagicCaptureMode = false
            isVideoMode = false
            setQuickShareDockVisible(false)
            setZoomWheelVisible(false)
            setSettingsPanelVisible(false)
            setStylesPanelVisible(false)
            setMagicPanelVisible(false)
            startCameraTransition()
            updateViewfinderDimensions(animate = true)
            syncZoomWheelConfig()
            updateLensButtonsUi()
            updatePrimaryModeUi(animate = true)
            scheduleCameraRebind()
        }

        binding.btnPrimaryVideo.setOnClickListener {
            if ((isVideoMode && !isMagicCaptureMode) || isCapturing || activeRecording != null) return@setOnClickListener
            haptics.click(it)
            if (addMeStep == 2) resetAddMeSession(showFeedback = false)
            isMagicCaptureMode = false
            isVideoMode = true
            setMagicPanelVisible(false)
            if (isProPanelVisible) {
                isProPanelVisible = false
                binding.proPanel.animate().cancel()
                binding.proPanel.animate()
                    .alpha(0f)
                    .translationY(16f)
                    .setDuration(140L)
                    .setInterpolator(gcamEmphasizedInterpolator)
                    .withEndAction {
                        binding.proPanel.visibility = View.GONE
                        binding.proPanel.alpha = 1f
                        binding.proPanel.translationY = 0f
                    }
                    .start()
            }
            setQuickShareDockVisible(false)
            setZoomWheelVisible(false)
            setSettingsPanelVisible(false)
            setStylesPanelVisible(false)
            if (flashMode != FlashMode.TORCH) {
                flashMode = FlashMode.OFF
            }
            startCameraTransition()
            // Lo zoom resta quello scelto, anche sulla frontale: l'inquadratura non deve cambiare da sola
            if (!isFrontCamera && desiredZoomRatio > 20.0f) desiredZoomRatio = 20.0f
            updateViewfinderDimensions(animate = true)
            syncZoomWheelConfig()
            updateLensButtonsUi()
            updatePrimaryModeUi(animate = true)
            scheduleCameraRebind()
        }

        // Controlli dedicati Sfocato Ritratto (Auto adattivo + Manuale f/2.8 • f/2.0 • f/1.4)
        binding.btnPortraitBlurAuto.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            setPortraitBlurLevel(PortraitBokehEngine.BlurLevel.AUTO)
        }
        binding.btnPortraitBlurLight.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            setPortraitBlurLevel(PortraitBokehEngine.BlurLevel.LIGHT)
        }
        binding.btnPortraitBlurMedium.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            setPortraitBlurLevel(PortraitBokehEngine.BlurLevel.MEDIUM)
        }
        binding.btnPortraitBlurStrong.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            setPortraitBlurLevel(PortraitBokehEngine.BlurLevel.STRONG)
        }

        // Carosello Modalità Foto GCam essenziale (Notturna | Ritratto | Foto | Macro)
        binding.btnModeNight.setOnClickListener { selectPhotoMode(PhotoMode.NIGHT, it) }
        binding.btnModePortrait.setOnClickListener { selectPhotoMode(PhotoMode.PORTRAIT, it) }
        binding.btnModePhotoStd.setOnClickListener { selectPhotoMode(PhotoMode.STANDARD, it) }
        binding.btnModeMacro.setOnClickListener { selectPhotoMode(PhotoMode.MACRO, it) }
        binding.tvModeBanner.setOnClickListener {
            if (SystemClock.elapsedRealtime() < macroHintUntilMs) {
                macroHintUntilMs = 0L
                selectPhotoMode(PhotoMode.MACRO, binding.btnModeMacro)
            }
        }
        binding.addMeOverlay.visibility = View.GONE
        binding.addMeControls.visibility = View.GONE

        // Carosello Modalità Video essenziale (Video | Video Notturno)
        binding.btnVideoStd.setOnClickListener { selectVideoSubMode(VideoSubMode.STANDARD, it) }
        binding.btnVideoNight.setOnClickListener { selectVideoSubMode(VideoSubMode.NIGHT, it) }

        // Controlli dedicati Video Notturno (Luminosità + Cattura luce adattiva)
        binding.btnNightVidEvAuto.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            setNightVideoEvBoost(0)
        }
        binding.btnNightVidEv1.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            setNightVideoEvBoost(3)
        }
        binding.btnNightVidEv2.setOnClickListener {
            haptics.tick(it)
            pulseTapAnimation(it)
            setNightVideoEvBoost(6)
        }
        binding.btnNightVidLowFps.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (activeRecording != null) return@setOnClickListener
            nightVideoAdaptiveLightFps = !nightVideoAdaptiveLightFps
            savePreferences()
            updateNightVideoControlsUi()
            showModeBanner(
                if (nightVideoAdaptiveLightFps) "Video Notturno • Esposizione adattiva (più luce)"
                else "Video Notturno • Frame rate bloccato"
            )
            if (isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT) {
                bindCameraUseCases(animateTransition = true)
            }
        }


        // Schede Pannello Pro
        binding.tabIso.setOnClickListener { haptics.tick(it); pulseTapAnimation(it); selectProTab(ProTab.ISO) }
        binding.tabShutter.setOnClickListener { haptics.tick(it); pulseTapAnimation(it); selectProTab(ProTab.SHUTTER) }
        binding.tabFocus.setOnClickListener { haptics.tick(it); pulseTapAnimation(it); selectProTab(ProTab.FOCUS) }
        binding.tabEv.setOnClickListener { haptics.tick(it); pulseTapAnimation(it); selectProTab(ProTab.EV) }
        binding.tabWb.setOnClickListener { haptics.tick(it); pulseTapAnimation(it); selectProTab(ProTab.WB) }

        binding.btnProReset.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            resetManualControls()
            showStatus("Controlli Pro ripristinati su Auto")
        }

        binding.proSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val stepInterval = if ((seekBar?.max ?: 100) > 25) 4 else 1
                if (abs(progress - lastSeekBarHapticProgress) >= stepInterval || progress == 0) {
                    lastSeekBarHapticProgress = progress
                    haptics.tick(seekBar)
                }
                applySeekBarProgress(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                lastSeekBarHapticProgress = seekBar?.progress ?: -1
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // Otturatore Principale (tap = scatto/stop; tieni premuto in Foto = Video Rapido + Zoom + Lucchetto)
        setupShutterTouchControl()

        // Cambio Fotocamera Fronte/Retro con animazione Flip 3D e morph UI stile Google Camera
        binding.btnSwitchCamera.setOnClickListener {
            if (isMagicCaptureMode && activeRecording != null) {
                haptics.shutter(it)
                pulseTapAnimation(it)
                captureMagicStillPhoto(isManual = true)
                return@setOnClickListener
            }
            if (activeRecording != null || isCapturing) return@setOnClickListener
            if (isMagicCaptureMode) {
                showModeBanner("Magic Capture utilizza le fotocamere posteriori", durationMs = 1800L)
                return@setOnClickListener
            }
            haptics.click(it)
            pulseTapAnimation(it)
            setQuickShareDockVisible(false)
            setZoomWheelVisible(false)
            setSettingsPanelVisible(false)
            setStylesPanelVisible(false)

            if (addMeStep == 2) resetAddMeSession(showFeedback = false)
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
            resetZoomStabilizationLock(animate = false)
            val goingToFront = !isFrontCamera
            binding.ivSwitchIcon.animate().cancel()
            binding.ivSwitchIcon.animate()
                .rotationBy(if (goingToFront) 180f else -180f)
                .setDuration(480L)
                .setInterpolator(iosSpringTactile)
                .start()

            startCameraTransition(
                if (goingToFront) CameraTransitionStyle.FLIP_TO_FRONT else CameraTransitionStyle.FLIP_TO_REAR
            )

            cancelActiveZoomTransition(resetPreviewScale = false)
            mainHandler.removeCallbacks(lensHoldActivateRunnable)
            isLensHoldSliderActive = false
            activeLensTouchView = null
            currentFrontHwZoom = -1f
            lastSentRearHwZoom = -1f
            lastFrontWidePillState = null
            suppressNextLensPillAnim = true
            isFrontCamera = goingToFront
            carryPhotoModeAcross(toFront = goingToFront)
            if (isFrontCamera) {
                desiredZoomRatio = 1.0f
                if (videoFps !in listOf(30, 60)) {
                    videoFps = 30
                }
            } else {
                desiredZoomRatio = when {
                    selectedRearSensor != RearSensorSlot.AUTO -> selectedRearSensor.defaultZoom
                    isVideoMode -> 1.0f
                    else -> zoomForPhotoMode(currentPhotoMode, 1.0f)
                }
            }
            currentDigitalExtraScale = 1.0f
            resetManualControls(applyNow = false)

            syncModesForCamera(animate = true)
            updatePhotoModeButtonsUi()
            updateZoomStabilizationButtonUi()
            updateLensButtonsUi()
            updateResolutionUi()
            updateQualityButtonUi()
            updateZoomMinimapUi(desiredZoomRatio)
            scheduleCameraRebind(delayMs = 180L)
        }

        // Galleria Miniatura
        binding.btnGallery.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            val uri = lastSavedUri
            if (uri != null && !isMediaUriValidAndNotTrashed(uri)) {
                verifyOrRefreshLastSavedMedia()
                val fallbackIntent = Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                try {
                    startActivity(fallbackIntent)
                } catch (_: Exception) {
                    Toast.makeText(this, "Scatta prima una foto o un video", Toast.LENGTH_SHORT).show()
                }
                return@setOnClickListener
            }
            if (uri != null) {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, lastSavedMimeType)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(this, "Apri Google Foto per vedere i file", Toast.LENGTH_SHORT).show()
                }
            } else {
                val intent = Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                try {
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(this, "Scatta prima una foto o un video", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // Condivisione Rapida Social Verticale (Non Invasiva)
        binding.btnQuickShareToggle.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            if (lastSavedUri == null) {
                showStatus("Scatta una foto o un video per condividere subito")
                return@setOnClickListener
            }
            if (isProPanelVisible) {
                isProPanelVisible = false
                animateLayoutChange(200L)
                binding.proPanel.visibility = View.GONE
                updatePhotoModeButtonsUi()
                updateVideoSubModeButtonsUi()
            }
            setQuickShareDockVisible(!isShareDockVisible, autoHide = false)
        }

        binding.btnShareWhatsapp.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            shareLastMediaTo(SocialTarget.WHATSAPP)
        }
        binding.btnShareInstagram.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            shareLastMediaTo(SocialTarget.INSTAGRAM)
        }
        binding.btnShareFacebook.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            shareLastMediaTo(SocialTarget.FACEBOOK)
        }
        binding.btnShareTiktok.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            shareLastMediaTo(SocialTarget.TIKTOK)
        }
        binding.btnShareTelegram.setOnClickListener {
            haptics.confirm(it)
            pulseTapAnimation(it)
            shareLastMediaTo(SocialTarget.TELEGRAM)
        }
        binding.btnShareMore.setOnClickListener {
            haptics.click(it)
            pulseTapAnimation(it)
            shareLastMediaTo(SocialTarget.ANY)
        }
    }

    /** Zoom con cui si apre una modalità venendo da [current]: di solito lo stesso, se quella modalità lo permette. */
    private fun zoomForPhotoMode(mode: PhotoMode, current: Float): Float {
        if (isFrontCamera || selectedRearSensor != RearSensorSlot.AUTO) return current
        return when (mode) {
            PhotoMode.PORTRAIT -> {
                val most = if (hasPhysicalTelephoto()) max(getMidTelePresetZoom(), 5.0f) else 3.0f
                if (current < 1.8f || current > most + 0.1f) 2.0f else current
            }
            PhotoMode.MACRO -> getMacroTargetZoom()
            else -> current
        }
    }

    private fun selectPhotoMode(mode: PhotoMode, view: View) {
        haptics.click(view)
        pulseTapAnimation(view)
        if (currentPhotoMode == mode && !isProPanelVisible) return
        if (isFrontCamera && isRearOnly(mode)) return

        val prevMode = currentPhotoMode
        val prevWasUwMacro = isRearUwMacroMode()
        val zoomNow = zoomGoal()
        currentPhotoMode = mode
        val nextIsUwMacro = isRearUwMacroMode()
        val uwDirectOpenable = discoveredRearSensors[RearSensorSlot.ULTRAWIDE]?.openableCameraId != null
        fun reopensCamera() = resolveExtensionForCurrentPhotoMode() != activeExtensionMode || pendingRebindRunnable != null ||
            (uwDirectOpenable && prevWasUwMacro != nextIsUwMacro)
        if (isCapturing && reopensCamera()) {
            // Riaprire la fotocamera adesso farebbe perdere lo scatto in corso
            currentPhotoMode = prevMode
            showModeBanner("Un attimo, finisco lo scatto", durationMs = 1200L)
            return
        }

        if (prevMode == PhotoMode.ADD_ME) {
            resetAddMeSession(showFeedback = false)
        }
        closeProPanel()
        setQuickShareDockVisible(false)
        setZoomWheelVisible(false)
        resetManualControls(applyNow = false)

        // Impostazioni dedicate per ogni modalità GCam (rispettando il sensore se bloccato)
        val targetZoom = zoomForPhotoMode(mode, zoomNow)
        nightSightQuickMode = if (mode == PhotoMode.NIGHT) NightSightQuickMode.ON else NightSightQuickMode.AUTO
        val reopens = reopensCamera()
        when (mode) {
            PhotoMode.NIGHT -> {
                showModeBanner("Foto Notturna • Tieni fermo durante lo scatto")
            }
            PhotoMode.PORTRAIT -> {
                lastPortraitFocusNormX = 0.5f
                lastPortraitFocusNormY = 0.46f
                lastPortraitFocusTimeMs = 0L
                runPhotoJob { portraitBokehEngine.warmupNeuralModels() }
                val blurSummary = if (portraitBlurLevel == PortraitBokehEngine.BlurLevel.AUTO) {
                    "Sfocato Auto (adattivo sul soggetto)"
                } else {
                    "Sfocato ${portraitBlurLevel.label} (${portraitBlurLevel.apertureLabel})"
                }
                showModeBanner("Ritratto • $blurSummary")
            }
            PhotoMode.MACRO -> {
                val macroWide = isMacroOnWideLens()
                val uwMp = discoveredRearSensors[RearSensorSlot.ULTRAWIDE]?.maxMegapixels ?: activePixelLensProfile.ultrawide.maxMegapixels
                val macroLensDesc = if (macroWide) {
                    "Grandangolo 1×"
                } else {
                    "Ultrawide ${uwMp} MP bloccata • 1×"
                }
                val macroExtra = if (selectedRearSensor == RearSensorSlot.AUTO && discoveredRearSensors[RearSensorSlot.MACRO]?.openableCameraId != null) {
                    " • Sensore Macro 2 MP in Impostazioni"
                } else {
                    ""
                }
                showModeBanner("Macro Focus ($macroLensDesc)$macroExtra • Avvicinati al soggetto")
            }
            PhotoMode.LONG_EXPOSURE -> {
                showModeBanner("Esposizione Lunga (0.5s) • Tieni fermo lo smartphone")
            }
            PhotoMode.HDR -> {
                showModeBanner("HDR+ • Gamma dinamica estesa")
            }
            PhotoMode.ADD_ME -> {
                showModeBanner("Aggiungimi • 1/2: Scatta il gruppo lasciando spazio per te", durationMs = 2800L)
            }
            PhotoMode.STANDARD, PhotoMode.PRO -> {}
        }

        if (reopens) {
            startCameraTransition()
            desiredZoomRatio = targetZoom
            scheduleCameraRebind()
        } else {
            applyCamera2ProControls()
            // Verso la Macro, o da lì, cambia lente: il mirino deve aspettarselo per raccordare le due immagini
            tuneZoomFollower(lenses = !nextIsUwMacro)
            mainHandler.removeCallbacks(retuneZoomRunnable)
            mainHandler.postDelayed(retuneZoomRunnable, 900L)
            if (prevWasUwMacro != nextIsUwMacro && !viewfinderMagnifies()) {
                // Handoff istantaneo tra Ultrawide Macro (<=0.95x) e Principale 1x anche a parità di displayZoom 1.0x!
                syncZoomWheelConfig()
                applyHybridZoom(targetZoom, allowMicroCrossfade = false)
            } else {
                smoothAnimateZoomTo(targetZoom)
                syncZoomWheelConfig()
            }
        }
        updateLensButtonsUi()
        updatePhotoModeButtonsUi()
        updateQualityButtonUi()
        if (!reopens) showStatus(buildDefaultStatusText())
    }

    private fun closeProPanel() {
        if (!isProPanelVisible) return
        isProPanelVisible = false
        animateLayoutChange(230L)
        binding.proPanel.visibility = View.GONE
    }

    private fun selectVideoSubMode(subMode: VideoSubMode, view: View) {
        if (activeRecording != null) return
        haptics.click(view)
        pulseTapAnimation(view)
        val wasNight = currentVideoSubMode == VideoSubMode.NIGHT
        currentVideoSubMode = subMode
        nightSightQuickMode = if (subMode == VideoSubMode.NIGHT) NightSightQuickMode.ON else NightSightQuickMode.AUTO
        closeProPanel()
        setZoomWheelVisible(false)

        val sensorAuto = selectedRearSensor == RearSensorSlot.AUTO
        when (subMode) {
            VideoSubMode.STANDARD -> showModeBanner("Video Stabilizzato")
            VideoSubMode.NIGHT -> showModeBanner("Video Notturno • Riduzione rumore e luce potenziata")
            VideoSubMode.MACRO -> {
                val macroWide = isMacroOnWideLens()
                if (!isFrontCamera && sensorAuto) smoothAnimateZoomTo(getMacroTargetZoom())
                val macroLensDesc = if (macroWide) "Grandangolo 1x" else "Ultra-grandangolare ${Pixel11LensCatalog.formatZoomPillLabel(getUltrawideOpticalZoom(), true)}"
                showModeBanner("Video Macro ($macroLensDesc) • Messa a fuoco ravvicinata")
            }
            VideoSubMode.PAN -> {
                if (!isFrontCamera && sensorAuto) smoothAnimateZoomTo(2.0f)
                showModeBanner("Panoramica fluida • Movimento lento")
            }
            VideoSubMode.PRO -> {}
        }
        updateVideoSubModeButtonsUi()
        updateNightVideoControlsUi()

        val isNowNight = subMode == VideoSubMode.NIGHT
        if (wasNight != isNowNight) {
            bindCameraUseCases(animateTransition = true)
        } else {
            applyCamera2ProControls()
            showStatus("GcamPro • ${subMode.label} ${videoResolution.shortLabel} ${videoFps}fps")
        }
    }

    private fun setQuickShareDockVisible(visible: Boolean, autoHide: Boolean = false) {
        mainHandler.removeCallbacks(autoHideShareDockRunnable)
        isShareDockVisible = visible && lastSavedUri != null

        binding.btnQuickShareToggle.setBackgroundResource(
            if (isShareDockVisible) R.drawable.bg_squircle_inner_active else R.drawable.bg_squircle_inner
        )
        binding.ivQuickShareIcon.setImageResource(
            if (isShareDockVisible) R.drawable.ic_share_quick_dark else R.drawable.ic_share_quick
        )

        if (isShareDockVisible) {
            if (isZoomWheelVisible) setZoomWheelVisible(false)
            if (isSettingsPanelVisible) setSettingsPanelVisible(false)
            if (isStylesPanelVisible) setStylesPanelVisible(false)
            binding.quickShareDock.apply {
                if (visibility != View.VISIBLE) {
                    alpha = 0f
                    translationY = 26f
                    scaleX = 0.92f
                    scaleY = 0.92f
                    visibility = View.VISIBLE
                }
                animate().cancel()
                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(330L)
                    .setInterpolator(iosInterpolator)
                    .start()
            }
            if (autoHide) {
                mainHandler.postDelayed(autoHideShareDockRunnable, 5000L)
            }
        } else {
            if (binding.quickShareDock.visibility == View.VISIBLE) {
                binding.quickShareDock.animate().cancel()
                binding.quickShareDock.animate()
                    .alpha(0f)
                    .translationY(18f)
                    .scaleX(0.95f)
                    .scaleY(0.95f)
                    .setDuration(200L)
                    .setInterpolator(iosExitInterpolator)
                    .withEndAction {
                        binding.quickShareDock.visibility = View.GONE
                    }
                    .start()
            }
        }
    }

    private fun updateQuickShareButtonState() {
        val hasMedia = lastSavedUri != null
        binding.btnQuickShareToggle.alpha = if (hasMedia) 1.0f else 0.35f
        binding.tvShareLabel.text = "Social"
    }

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
        val uri = lastSavedUri ?: run {
            showStatus("Nessuna foto o video recente da condividere")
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
                showStatus("Nessuna app disponibile per la condivisione")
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
            showStatus("Impossibile aprire la condivisione")
        }
    }

    private fun resetManualControls(applyNow: Boolean = true) {
        manualIso = null
        manualShutterNs = null
        manualFocusDist = null
        evCompensation = 0
        wbModeIndex = 0
        isAfAeLocked = false
        updateProTabLabels()
        syncSeekBarToCurrentTab()
        if (isStylesPanelVisible) {
            updateStylesPanelUi()
        } else {
            updateStylesToggleButtonUi()
        }
        if (applyNow) {
            camera?.cameraControl?.cancelFocusAndMetering()
            val nextExt = resolveExtensionForCurrentPhotoMode()
            if (!isVideoMode && !isMagicCaptureMode && nextExt != activeExtensionMode) {
                bindCameraUseCases(animateTransition = false)
            } else {
                applyCamera2ProControls()
                updateSettingsPanelUi()
                if (continuousAutoFocusEnabled) scheduleAutoRefocus(180L)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchGestures() {
        scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelActiveZoomTransition(resetPreviewScale = true)
                syncZoomWheelConfig()
                setZoomWheelVisible(true, autoHide = false)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val baseZ = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
                val nextZoom = baseZ * detector.scaleFactor
                setSmoothZoomTarget(nextZoom, isScrubbing = true)
                updateZoomCarouselPillText(nextZoom.coerceIn(getEffectiveMinDisplayZoom(), getEffectiveMaxDisplayZoom()))

                val bucket = zoomToLensBucket(nextZoom)
                if (bucket != lastHapticLensBucket) {
                    lastHapticLensBucket = bucket
                    haptics.tick(binding.previewView)
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                finishSmoothZoomScrub()
                if (isZoomWheelVisible) {
                    mainHandler.removeCallbacks(hideZoomWheelRunnable)
                    mainHandler.postDelayed(hideZoomWheelRunnable, 1800L)
                }
                if (continuousAutoFocusEnabled && manualFocusDist == null && !isAfAeLocked) {
                    scheduleAutoRefocus(260L)
                }
            }
        })

        tapGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isShareDockVisible) setQuickShareDockVisible(false)
                if (isSettingsPanelVisible) {
                    setSettingsPanelVisible(false)
                    return true
                }
                if (isStylesPanelVisible) {
                    if (isStylesPresetStripOpen) {
                        toggleStylesPresetStrip(false)
                    } else {
                        setStylesPanelVisible(false)
                    }
                    return true
                }
                if (isMagicPanelVisible) {
                    setMagicPanelVisible(false)
                    return true
                }
                triggerTapToFocus(e.x, e.y, lockAfAe = false)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (isStylesPanelVisible && isInStylesSubDock && e1 != null) {
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    if (abs(dx) > dp(42) && abs(dx) > abs(dy) * 1.25f) {
                        haptics.tick(binding.previewView)
                        stepPhotoStyleCarousel(delta = if (dx < 0f) +1 else -1)
                        return true
                    }
                }
                return super.onFling(e1, e2, velocityX, velocityY)
            }

            override fun onLongPress(e: MotionEvent) {
                haptics.confirm(binding.previewView)
                triggerTapToFocus(e.x, e.y, lockAfAe = true)
            }
        })

        binding.previewView.setOnTouchListener { view, event ->
            val inAddMeStep2 = !isVideoMode && currentPhotoMode == PhotoMode.ADD_ME && addMeStep == 2
            if (inAddMeStep2) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (binding.addMeOverlay.isNearSplitHandle(event.x)) {
                            isDraggingAddMeSplit = true
                            haptics.tick(view)
                            return@setOnTouchListener true
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (isDraggingAddMeSplit && view.width > 0) {
                            addMeSplitFraction = (event.x / view.width.toFloat()).coerceIn(0.22f, 0.78f)
                            binding.addMeOverlay.splitFraction = addMeSplitFraction
                            return@setOnTouchListener true
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (isDraggingAddMeSplit) {
                            isDraggingAddMeSplit = false
                            haptics.tick(view)
                            return@setOnTouchListener true
                        }
                    }
                }
                // In Passo 2 manteniamo la stessa focale del 1° scatto (solo tap-to-focus)
                tapGestureDetector.onTouchEvent(event)
                return@setOnTouchListener true
            }
            scaleGestureDetector.onTouchEvent(event)
            if (!scaleGestureDetector.isInProgress) {
                tapGestureDetector.onTouchEvent(event)
            }
            true
        }
    }

    private fun zoomToLensBucket(z: Float): Int = when {
        z < 0.85f -> 0
        z < 1.65f -> 1
        z < 4.2f -> 2
        z < 8.5f -> 3
        z < 25f -> 4
        z < 55f -> 5
        z < 95f -> 6
        else -> 7
    }

    private fun setContinuousAutoFocus(enabled: Boolean) {
        continuousAutoFocusEnabled = enabled
        savePreferences()
        isAfAeLocked = false
        if (enabled && manualFocusDist != null) {
            manualFocusDist = null
            updateProTabLabels()
            if (selectedProTab == ProTab.FOCUS) syncSeekBarToCurrentTab()
        }
        applyCamera2ProControls()
        updateSettingsPanelUi()

        if (enabled) {
            camera?.cameraControl?.cancelFocusAndMetering()
            scheduleAutoRefocus(150L)
            showModeBanner("Messa a fuoco automatica continua attiva")
            showStatus("Messa a fuoco automatica continua attiva")
        } else {
            mainHandler.removeCallbacks(autoRefocusRunnable)
            showModeBanner("Messa a fuoco al tocco • Tocca il soggetto")
            showStatus("Messa a fuoco al tocco attiva")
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

    private fun triggerCenterAutoFocus(afOnly: Boolean = false) {
        if (!continuousAutoFocusEnabled || manualFocusDist != null || isAfAeLocked) return
        if (isDualStreamZoomActive) {
            dualStreamController?.triggerAfAe(0.5f, 0.5f, lockAfAe = false)
            return
        }
        val boundCamera = camera ?: return
        val w = binding.previewView.width
        val h = binding.previewView.height
        if (w <= 0 || h <= 0) return

        try {
            val centerPoint = binding.previewView.meteringPointFactory.createPoint(w / 2f, h / 2f)
            val flags = if (afOnly || manualIso != null || manualShutterNs != null) {
                FocusMeteringAction.FLAG_AF
            } else {
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            }
            val actionBuilder = FocusMeteringAction.Builder(centerPoint, flags)
            if (afOnly) {
                // Breve aggancio AF (1.4s) senza toccare AE, poi rientra subito in CONTINUOUS_PICTURE fluido
                actionBuilder.setAutoCancelDuration(1400L, TimeUnit.MILLISECONDS)
            } else {
                actionBuilder.setAutoCancelDuration(2, TimeUnit.SECONDS)
            }
            boundCamera.cameraControl.startFocusAndMetering(actionBuilder.build())
        } catch (_: Exception) {
        }
    }

    private fun triggerTapToFocus(x: Float, y: Float, lockAfAe: Boolean) {
        val boundCamera = camera
        if (boundCamera == null && !isDualStreamZoomActive) return
        mainHandler.removeCallbacks(autoRefocusRunnable)
        mainHandler.removeCallbacks(teleAutoRefocusRunnable)

        val wasLocked = isAfAeLocked
        if (!lockAfAe) haptics.tick(binding.previewView)
        isAfAeLocked = lockAfAe

        val vfW = binding.previewView.width.coerceAtLeast(1).toFloat()
        val vfH = binding.previewView.height.coerceAtLeast(1).toFloat()
        val rawNormX = (x / vfW).coerceIn(0.08f, 0.92f)
        lastPortraitFocusNormX = if (isFrontCamera) (1f - rawNormX) else rawNormX
        lastPortraitFocusNormY = (y / vfH).coerceIn(0.08f, 0.92f)
        lastPortraitFocusTimeMs = SystemClock.elapsedRealtime()

        val ringSizePx = if (binding.focusRing.width > 0) {
            binding.focusRing.width.toFloat()
        } else {
            68f * resources.displayMetrics.density
        }

        binding.focusRing.apply {
            this.x = x - ringSizePx / 2f
            this.y = y - ringSizePx / 2f
            visibility = View.VISIBLE
            scaleX = 1.38f
            scaleY = 1.38f
            alpha = 1f
            animate().cancel()
            if (lockAfAe) {
                animate().scaleX(0.92f).scaleY(0.92f).setDuration(260L).setInterpolator(iosSpringTactile).start()
                showModeBanner("Blocco Fuoco/Luce attivo • Tocca per sbloccare", durationMs = 2600L)
            } else {
                if (wasLocked) {
                    showModeBanner("Messa a fuoco automatica ripristinata", durationMs = 1800L)
                }
                animate().scaleX(1f).scaleY(1f).setDuration(250L).setInterpolator(iosInterpolator).withEndAction {
                    animate().alpha(0f).setStartDelay(780L).setDuration(300L).setInterpolator(iosPressInInterpolator).withEndAction {
                        visibility = View.GONE
                    }.start()
                }.start()
            }
        }

        if (manualFocusDist != null) {
            manualFocusDist = null
            updateProTabLabels()
            if (selectedProTab == ProTab.FOCUS) syncSeekBarToCurrentTab()
            applyCamera2ProControls()
            updateSettingsPanelUi()
        }

        if (isDualStreamZoomActive) {
            val w = binding.dualMainTextureView.width.coerceAtLeast(1).toFloat()
            val h = binding.dualMainTextureView.height.coerceAtLeast(1).toFloat()
            dualStreamController?.triggerAfAe(x / w, y / h, lockAfAe = lockAfAe)
            return
        }
        val safeCamera = boundCamera ?: return
        // Oltre lo zoom massimo della fotocamera lo schermo mostra solo il centro di ciò che lei inquadra
        val magnified = currentDigitalExtraScale.coerceAtLeast(1f)
        val meteringPoint = binding.previewView.meteringPointFactory.createPoint(
            vfW / 2f + (x - vfW / 2f) / magnified, vfH / 2f + (y - vfH / 2f) / magnified
        )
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
        binding.tvCountdown.visibility = View.VISIBLE
        activeCountdown?.cancel()
        activeCountdown = object : CountDownTimer(timerSeconds * 1000L, 1000L) {
            // Finito o annullato, activeCountdown torna null: finché resta valorizzato il video rapido non parte
            override fun onTick(millisUntilFinished: Long) {
                val sec = ((millisUntilFinished / 1000L) + 1).toInt()
                binding.tvCountdown.text = sec.toString()
                haptics.tick()
            }

            override fun onFinish() {
                activeCountdown = null
                binding.tvCountdown.visibility = View.GONE
                haptics.shutter()
                capturePhoto()
            }
        }.start()
    }

    /** Annulla il conto alla rovescia e libera l'otturatore, che altrimenti resterebbe bloccato. */
    private fun cancelCountdown() {
        val countdown = activeCountdown ?: return
        countdown.cancel()
        activeCountdown = null
        binding.tvCountdown.visibility = View.GONE
        isCapturing = false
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
        if (wideLook != null) {
            // La fotocamera è appena partita ed è ancora a 1x: prima lo zoom, poi lo scatto
            endWideLook()
            mainHandler.postDelayed({ if (!isCapturing && !isVideoMode && imageCapture != null && hasWindowFocus()) capturePhoto() }, 380L)
            return
        }
        settleCameraZoom(urgent = true)
        if (currentPhotoMode == PhotoMode.ADD_ME && !isVideoMode) {
            captureAddMeShot()
            return
        }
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
            !isFrontCamera &&
            currentPhotoMode == PhotoMode.STANDARD &&
            shouldUseHighResPhotoCapture() &&
            isAtNativeOpticalHighResZoom() &&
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
        if (isVideoMode || isMagicCaptureMode || isDualStreamZoomActive || isQuickVideoRecording) return false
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
        showModeBanner("Notturna automatica • Tieni fermo", durationMs = 2400L)
        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        if (activeExtensionMode != ExtensionMode.NIGHT) {
            // Night Sight non si è agganciata su questa lente: la sessione normale è già pronta, scatta con quella
            autoNightShotActive = false
            hideCrispHandoffSnapshot()
            captureStandardJpegPhoto()
            return
        }
        showStatus("Poca luce • Notturna automatica, tieni fermo...")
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
            isFrontCamera -> frontDisplayToHardwareZoom(desiredZoomRatio)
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
            manualFocusDist = manualFocusDist,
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

        directCaptureRunning = true
        runPhotoJob {
            val outcome = rawCaptureHelper.captureUltraHighResJpegSync(config)
            if (outcome.success && outcome.jpegUri != null && (activeStyleMatrix != null || doShadowBoost)) {
                applyPostCaptureProcessing(
                    uri = outcome.jpegUri,
                    scaleFactor = 1.0f,
                    styleMatrix = activeStyleMatrix,
                    applyShadowBoost = doShadowBoost
                )
            }
            runOnUiThread {
                directCaptureRunning = false
                if (isDestroyed) return@runOnUiThread
                bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
                hideCrispWhenLive()

                if (outcome.success && outcome.jpegUri != null) {
                    isCapturing = false
                    lastSavedUri = outcome.jpegUri
                    lastSavedMimeType = "image/jpeg"
                    loadPhotoThumbnail(outcome.jpegUri)
                    updateQuickShareButtonState()
                    if (!isProPanelVisible) {
                        setQuickShareDockVisible(true, autoHide = true)
                    }
                    val actualMp = if (outcome.actualWidth > 0 && outcome.actualHeight > 0) {
                        ((outcome.actualWidth.toLong() * outcome.actualHeight.toLong()) / 1_000_000.0).roundToInt()
                    } else {
                        mpRounded
                    }
                    val hiTag = if (actualMp >= 24) " HI RES" else ""
                    val uhdrTag = if (outcome.usedUltraHdr) " Ultra HDR" else ""
                    showStatus("Foto ${actualMp} MP$hiTag$uhdrTag salvata • Tocca un logo per condividere")
                } else {
                    isCapturing = false
                    val reason = outcome.errorMessage?.take(48) ?: "HAL 50 MP non disponibile"
                    showStatus("Fallback ${activePixelLensProfile.rearStandardLabel} ($reason)")
                    mainHandler.postDelayed({
                        if (!isCapturing && !isVideoMode && imageCapture != null) {
                            captureStandardJpegPhoto()
                        }
                    }, 220L)
                }
            }
        }
    }

    private fun resetAddMeSession(showFeedback: Boolean) {
        addMeStep = 1
        wasAddMeRollAligned = false
        isDraggingAddMeSplit = false
        try {
            addMeFirstShotFile?.delete()
        } catch (_: Exception) {
        }
        addMeFirstShotFile = null
        val oldGhost = binding.addMeOverlay.ghostBitmap
        binding.addMeOverlay.ghostBitmap = null
        if (oldGhost != null && !oldGhost.isRecycled) {
            oldGhost.recycle()
        }
        binding.addMeOverlay.isStep2 = false
        binding.addMeOverlay.isAlignedWithFirstShot = false
        updateAddMeUi()
        if (showFeedback) {
            showModeBanner("Aggiungimi • Pronto per il 1° scatto", durationMs = 1800L)
            showStatus("Aggiungimi • Passo 1/2: scatta il gruppo")
        }
    }

    private fun setPortraitBlurLevel(level: PortraitBokehEngine.BlurLevel) {
        if (portraitBlurLevel == level) return
        portraitBlurLevel = level
        savePreferences()
        updatePortraitBokehControlsUi()
        val msg = if (level == PortraitBokehEngine.BlurLevel.AUTO) {
            "Ritratto • Sfocato Auto (adattivo al soggetto)"
        } else {
            "Ritratto • Sfocato manuale ${level.label} (${level.apertureLabel})"
        }
        showModeBanner(msg, durationMs = 1600L)
        showStatus(buildDefaultStatusText())
    }

    private val controlsShown = java.util.WeakHashMap<View, Boolean>()

    /** Fa comparire o sparire un gruppo di comandi sopra la barra zoom, sempre con la stessa dissolvenza. */
    private fun fadeControls(view: View, show: Boolean) {
        val before = controlsShown.put(view, show)
        if (before == show && (!show || view.visibility == View.VISIBLE)) return
        view.animate().cancel()
        if (before == null) {
            view.alpha = 1f
            view.visibility = if (show) View.VISIBLE else View.GONE
            return
        }
        if (show) {
            if (view.visibility != View.VISIBLE) view.alpha = 0f
            view.visibility = View.VISIBLE
            view.animate()
                .alpha(1f)
                .setDuration(CONTROLS_FADE_MS)
                .setInterpolator(iosInterpolator)
                .start()
        } else {
            view.animate()
                .alpha(0f)
                .setDuration(CONTROLS_FADE_MS * 2 / 3)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (controlsShown[view] == false) {
                        view.visibility = View.GONE
                        view.alpha = 1f
                    }
                }
                .start()
        }
    }

    private fun updatePortraitBokehControlsUi() {
        val show = !isVideoMode && !isMagicCaptureMode && currentPhotoMode == PhotoMode.PORTRAIT && !isZoomWheelVisible
        if (show && zoomHiddenByPanel) {
            // Ricompaiono insieme alla barra zoom, chiudendo il pannello
            controlsShown[binding.portraitBokehControls] = true
            binding.portraitBokehControls.animate().cancel()
            binding.portraitBokehControls.alpha = 0f
            binding.portraitBokehControls.visibility = View.INVISIBLE
        } else {
            fadeControls(binding.portraitBokehControls, show)
        }
        if (!show) return
        setPillStyle(binding.btnPortraitBlurAuto, portraitBlurLevel == PortraitBokehEngine.BlurLevel.AUTO)
        setPillStyle(binding.btnPortraitBlurLight, portraitBlurLevel == PortraitBokehEngine.BlurLevel.LIGHT)
        setPillStyle(binding.btnPortraitBlurMedium, portraitBlurLevel == PortraitBokehEngine.BlurLevel.MEDIUM)
        setPillStyle(binding.btnPortraitBlurStrong, portraitBlurLevel == PortraitBokehEngine.BlurLevel.STRONG)
    }

    private fun updateAddMeUi() {
        val active = !isVideoMode && currentPhotoMode == PhotoMode.ADD_ME
        binding.addMeOverlay.visibility = if (active) View.VISIBLE else View.GONE
        binding.addMeControls.visibility = if (active && !isZoomWheelVisible) View.VISIBLE else View.GONE

        // In Passo 2 nasconde il gruppo zoom integrato per mantenere identica la focale tra i due scatti
        val lockLensInStep2 = active && addMeStep == 2
        binding.zoomIntegratedGroup.visibility = zoomGroupVisibility(lensLocked = lockLensInStep2)
        syncLensBar()
        if (lockLensInStep2 && isZoomMinimapVisible) {
            updateZoomMinimapUi(1.0f)
        }

        if (!active) return

        binding.addMeOverlay.isStep2 = (addMeStep == 2)
        binding.addMeOverlay.targetSide = addMeTargetSide
        binding.addMeOverlay.splitFraction = addMeSplitFraction
        binding.addMeOverlay.ghostAlpha = when (addMeGhostAlphaLevel) {
            1 -> 0.68f
            2 -> 0.0f
            else -> 0.44f
        }

        binding.tvAddMeStep.text = if (addMeStep == 1) "1/2" else "2/2"
        setPillStyle(binding.btnAddMeAuto, addMeTargetSide == AddMeOverlayView.TargetSide.AUTO)
        setPillStyle(binding.btnAddMeLeft, addMeTargetSide == AddMeOverlayView.TargetSide.LEFT)
        setPillStyle(binding.btnAddMeRight, addMeTargetSide == AddMeOverlayView.TargetSide.RIGHT)

        binding.btnAddMeGhost.visibility = if (addMeStep == 2) View.VISIBLE else View.GONE
        binding.btnAddMeReset.visibility = if (addMeStep == 2) View.VISIBLE else View.GONE
        if (addMeStep == 2) {
            binding.btnAddMeGhost.text = when (addMeGhostAlphaLevel) {
                1 -> "Ghost+"
                2 -> "Ghost 0"
                else -> "Ghost"
            }
            setPillStyle(binding.btnAddMeGhost, addMeGhostAlphaLevel != 2)
        }
    }

    private fun captureAddMeShot() {
        val capture = imageCapture ?: return shutterNotReady()
        isCapturing = true
        animateShutterFlash()

        if (addMeStep == 1) {
            // PASSO 1: salva il primo scatto (gruppo) in cache e attiva la guida fantasma per il 2° fotografo
            val previewGhost = binding.previewView.bitmap?.let { raw ->
                val targetW = 720
                val targetH = (targetW.toFloat() * raw.height / raw.width.coerceAtLeast(1)).roundToInt().coerceAtLeast(64)
                val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
                if (scaled !== raw) raw.recycle()
                scaled
            }
            val firstRoll = smoothedRollDeg
            val firstCrop = currentDigitalExtraScale

            try { addMeFirstShotFile?.delete() } catch (_: Exception) {}
            val shot1File = File(cacheDir, "addme_shot1_${System.currentTimeMillis()}.jpg")
            showStatus("Aggiungimi • Acquisizione 1° scatto...")

            val outOpts = ImageCapture.OutputFileOptions.Builder(shot1File).build()
            capture.takePicture(
                outOpts,
                ioExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        runOnUiThread {
                            isCapturing = false
                            addMeFirstShotFile = shot1File
                            addMeFirstShotRollDeg = firstRoll
                            addMeFirstShotDigitalCrop = firstCrop
                            addMeStep = 2
                            wasAddMeRollAligned = false
                            val prevGhost = binding.addMeOverlay.ghostBitmap
                            binding.addMeOverlay.ghostBitmap = previewGhost
                            if (prevGhost != null && !prevGhost.isRecycled && prevGhost !== previewGhost) {
                                prevGhost.recycle()
                            }
                            updateAddMeUi()
                            haptics.confirm(binding.btnShutter)
                            showModeBanner("Passo 2/2 • Scambia telefono, allinea lo sfondo e scatta", durationMs = 3400L)
                            showStatus("Aggiungimi • 2/2: Allinea sullo sfondo fantasma e scatta")
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        try { shot1File.delete() } catch (_: Exception) {}
                        if (previewGhost != null && !previewGhost.isRecycled) previewGhost.recycle()
                        runOnUiThread {
                            isCapturing = false
                            showStatus("Errore 1° scatto Aggiungimi: ${exception.message}")
                        }
                    }
                }
            )
        } else {
            // PASSO 2: acquisisce il 2° scatto e fonde automaticamente le due persone nella stessa scena
            val shot1File = addMeFirstShotFile
            if (shot1File == null || !shot1File.exists()) {
                isCapturing = false
                resetAddMeSession(showFeedback = true)
                return
            }
            val shot2File = File(cacheDir, "addme_shot2_${System.currentTimeMillis()}.jpg")
            val activeStyleMatrix = if (shouldApplyColorPipeline()) buildEffectiveColorMatrix() else null
            val chosenSide = when (addMeTargetSide) {
                AddMeOverlayView.TargetSide.LEFT -> AddMeMerger.MergeSide.SECOND_ON_LEFT
                AddMeOverlayView.TargetSide.RIGHT -> AddMeMerger.MergeSide.SECOND_ON_RIGHT
                AddMeOverlayView.TargetSide.AUTO -> AddMeMerger.MergeSide.AUTO
            }
            val chosenSplit = addMeSplitFraction
            val chosenCrop = addMeFirstShotDigitalCrop

            showModeBanner("Fusione Aggiungimi in corso...", durationMs = 0L)
            showStatus("Aggiungimi • Allineamento e fusione intelligente...")

            val outOpts = ImageCapture.OutputFileOptions.Builder(shot2File).build()
            capture.takePicture(
                outOpts,
                ioExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        val result = AddMeMerger.mergeAndSave(
                            context = this@MainActivity,
                            shot1File = shot1File,
                            shot2File = shot2File,
                            side = chosenSide,
                            splitFraction = chosenSplit,
                            extraDigitalCrop = chosenCrop,
                            styleMatrix = activeStyleMatrix
                        )
                        try { shot1File.delete() } catch (_: Exception) {}
                        try { shot2File.delete() } catch (_: Exception) {}

                        runOnUiThread {
                            isCapturing = false
                            addMeFirstShotFile = null
                            resetAddMeSession(showFeedback = false)

                            if (result.success && result.savedUri != null) {
                                val savedUri = result.savedUri
                                if (externalCaptureAction == MediaStore.ACTION_IMAGE_CAPTURE) {
                                    deliverExternalCaptureResult(savedUri)
                                    return@runOnUiThread
                                }
                                lastSavedUri = savedUri
                                lastSavedMimeType = "image/jpeg"
                                loadPhotoThumbnail(savedUri)
                                updateQuickShareButtonState()
                                if (!isProPanelVisible) {
                                    setQuickShareDockVisible(true, autoHide = true)
                                }
                                haptics.confirm(binding.btnShutter)
                                showModeBanner("Foto Aggiungimi salvata!", durationMs = 2200L)
                                showStatus("Foto Aggiungimi salvata • Tocca un logo per condividere")
                            } else {
                                showModeBanner("Fusione non riuscita", durationMs = 2200L)
                                showStatus("Errore Aggiungimi: ${result.errorMessage ?: "riprova"}")
                            }
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        try { shot2File.delete() } catch (_: Exception) {}
                        runOnUiThread {
                            isCapturing = false
                            showModeBanner("Errore 2° scatto • Riprova", durationMs = 2000L)
                            showStatus("Errore 2° scatto Aggiungimi: ${exception.message}")
                        }
                    }
                }
            )
        }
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
            manualFocusDist = manualFocusDist,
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

        val activeStyleMatrix = if (shouldApplyColorPipeline(forStillPhoto = true)) buildEffectiveColorMatrix(forStillPhoto = true) else null

        directCaptureRunning = true
        runPhotoJob {
            val outcome = rawCaptureHelper.captureRawAndJpegSync(config)
            if (outcome.success && outcome.jpegUri != null && activeStyleMatrix != null) {
                applyPostCaptureProcessing(outcome.jpegUri, 1.0f, activeStyleMatrix)
            }
            runOnUiThread {
                directCaptureRunning = false
                isCapturing = false
                if (isDestroyed) return@runOnUiThread
                bindCameraUseCases(animateTransition = false)

                if (outcome.success) {
                    val previewUri = outcome.jpegUri ?: outcome.dngUri
                    if (previewUri != null) {
                        lastSavedUri = previewUri
                        lastSavedMimeType = if (outcome.jpegUri != null) "image/jpeg" else "image/x-adobe-dng"
                        if (outcome.jpegUri != null) {
                            loadPhotoThumbnail(outcome.jpegUri)
                        }
                    }
                    updateQuickShareButtonState()
                    if (!isProPanelVisible) {
                        setQuickShareDockVisible(true, autoHide = true)
                    }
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
                    mainHandler.postDelayed({
                        if (!isCapturing && !isVideoMode && imageCapture != null && hasWindowFocus()) captureStandardJpegPhoto()
                    }, 260L)
                }
            }
        }
    }

    private fun shutterNotReady() {
        isCapturing = false
        showStatus("La fotocamera non è ancora pronta • riprova")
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
        val activeStyleMatrix = if (shouldApplyColorPipeline(forStillPhoto = true)) buildEffectiveColorMatrix(forStillPhoto = true) else null
        val doShadowBoost = pixelShadowBoostEnabled && currentPhotoMode != PhotoMode.LONG_EXPOSURE
        val doPortraitBokeh = !isVideoMode && currentPhotoMode == PhotoMode.PORTRAIT
        val capturedFront = isFrontCamera
        val capturedExtMode = activeExtensionMode
        val doNightFallbackEnhance = !isVideoMode && currentPhotoMode == PhotoMode.NIGHT && capturedExtMode == ExtensionMode.NONE
        val activeBlurLevel = portraitBlurLevel
        val capturedZoomRatio = desiredZoomRatio.coerceAtLeast(0.5f)
        // Micro-dettaglio solo dove c'è ingrandimento (2x/5x/10x, Macro, super-zoom): a 0,5x e 1x il JPEG resta
        // quello originale dell'ISP, senza seconda compressione e con EXIF e gain map intatti.
        val doAdaptiveStillDetail = !isVideoMode && !doPortraitBokeh && !doNightFallbackEnhance && !capturedFront &&
            (capturedZoomRatio >= 1.8f || extraDigitalCrop > 1.03f || currentPhotoMode == PhotoMode.MACRO)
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
                shot.sent()
                showStatus(
                    if (burst != null) "Tieni fermo • 1/${burst.plan.extraFrames + 1}" else when (currentPhotoMode) {
                        PhotoMode.NIGHT -> "Elaborazione Foto Notturna..."
                        PhotoMode.PORTRAIT -> if (activeBlurLevel == PortraitBokehEngine.BlurLevel.AUTO) {
                            "Elaborazione Ritratto Auto..."
                        } else {
                            "Elaborazione Ritratto (${activeBlurLevel.apertureLabel})..."
                        }
                        PhotoMode.LONG_EXPOSURE -> "Esposizione Lunga in corso..."
                        else -> "Scatto in corso..."
                    }
                )
                capture.takePicture(
                    outputOptions,
                    ContextCompat.getMainExecutor(this),
                    object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    shot.saved()
                    endAutoNightShot()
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
                                showStatus("Fusione in corso • puoi già muoverti")
                            }
                        }
                    }
                    outputFileResults.savedUri?.let { if (externalCaptureAction == null) loadPhotoThumbnail(it) }
                    runPhotoJob {
                    try {
                    val savedUri = outputFileResults.savedUri
                    val extraShots = burst?.await() ?: mutableListOf()
                    var portraitResult: PortraitBokehEngine.BokehResult? = null
                    if (savedUri != null) {
                        // Applica ritaglio super-zoom, sfocato Ritratto 3D, miglioramento notturno OIS, dettaglio adattivo tele, stile colore e/o Ombre+
                        if (extraDigitalCrop > 1.03f || activeStyleMatrix != null || doShadowBoost ||
                            doPortraitBokeh || doNightFallbackEnhance || doAdaptiveStillDetail || extraShots.isNotEmpty()
                        ) {
                            portraitResult = applyPostCaptureProcessing(
                                uri = savedUri,
                                scaleFactor = extraDigitalCrop,
                                styleMatrix = activeStyleMatrix,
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
                                shot = shot
                            )
                        }
                        if (wantSyntheticUhdrFallback) {
                            UltraHdrGainmapSynthesizer.ensureUltraHdrOnUri(this@MainActivity, savedUri)
                        }
                        if (externalCaptureAction == MediaStore.ACTION_IMAGE_CAPTURE) {
                            deliverExternalCaptureResult(savedUri)
                            return@runPhotoJob
                        }
                        lastSavedUri = savedUri
                        lastSavedMimeType = "image/jpeg"
                        loadPhotoThumbnail(savedUri)
                    }
                    shot.ready()
                    if (!shutterFreed) isCapturing = false
                    runOnUiThread {
                        updateQuickShareButtonState()
                        if (!isProPanelVisible) {
                            setQuickShareDockVisible(true, autoHide = true)
                        }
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
                            else -> "Ritratto (${activeBlurLevel.apertureLabel}) salvato • Tocca un logo per condividere"
                        }
                    } else {
                        "Foto salvata • Tocca un logo per condividere"
                    }
                    showStatus(savedMsg)
                    } finally {
                        pendingPhotoJobs.decrementAndGet()
                        // Anche se l'elaborazione è fallita l'otturatore deve tornare libero
                        if (!shutterFreed && externalCaptureAction == null) isCapturing = false
                    }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    burst?.cancel()
                    activeBurst = null
                    endAutoNightShot()
                    isCapturing = false
                    showStatus("Errore scatto: ${exception.message}")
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
        val isRearMacroAfShot = !isVideoMode && !isFrontCamera && currentPhotoMode == PhotoMode.MACRO
        // In Foto con il tele, se il fuoco è già fermo si scatta senza rifarlo
        val alreadySharp = !doPortraitBokeh && !isRearMacroAfShot &&
            SystemClock.elapsedRealtime() - lastTelemetryMs < 400L &&
            (lastAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                lastAfState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED)
        val needsPrecisionAfLock = (isPhotoOrPortraitTele || isRearMacroAfShot) &&
            !alreadySharp &&
            !isFrontCamera &&
            continuousAutoFocusEnabled &&
            manualFocusDist == null &&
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
                val pt = binding.previewView.meteringPointFactory.createPoint(fxPx, fyPx)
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
            whenCameraSettles(focusTimeoutMs = 380L) { executeTakePicture() }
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
        if (isVideoMode || isMagicCaptureMode || isDualStreamZoomActive || externalCaptureAction != null) return null
        if (rawDngEnabled || flashMode != FlashMode.OFF) return null
        if ((manualShutterNs ?: 0L) > 250_000_000L) return null
        // Oltre 15x in modalità Foto resta lo scatto singolo, come nelle versioni prima
        if (currentPhotoMode == PhotoMode.STANDARD && !isFrontCamera && zoom >= 14.8f) return null
        val night = currentPhotoMode == PhotoMode.NIGHT
        if (!night && currentPhotoMode != PhotoMode.STANDARD && currentPhotoMode != PhotoMode.PORTRAIT &&
            currentPhotoMode != PhotoMode.MACRO
        ) {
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

    // Post-elaborazione ad alta precisione: super-zoom digitale, Sfocato Ritratto 3D, Notturna OIS, Dettaglio tele, Stili colore e Ombre+ con Gainmap & EXIF sicuri
    private fun applyPostCaptureProcessing(
        uri: Uri,
        scaleFactor: Float,
        styleMatrix: ColorMatrix?,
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
        shot: ShotLog.Shot? = null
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
                        val cropRawW = (rawW / scaleFactor).roundToInt().coerceIn(64, rawW)
                        val cropRawH = (rawH / scaleFactor).roundToInt().coerceIn(64, rawH)
                        val left = ((rawW - cropRawW) / 2).coerceAtLeast(0)
                        val top = ((rawH - cropRawH) / 2).coerceAtLeast(0)
                        val cropRect = Rect(left, top, left + cropRawW, top + cropRawH)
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
                        Locale.US, "fusione %s: %d di %d scatti, rif. %d, rumore %.1f, %d ms",
                        burstPlan.reason, outcome.merged, outcome.captured, sharpest + 1, outcome.noise, outcome.millis
                    )
                }
            }
            otherJpegs.clear()

            var finalGainmap: Gainmap? = null
            var rotatedGainmapContents: Bitmap? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && scaleFactor <= 1.03f) {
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
                val cropW = (working.width / scaleFactor).roundToInt().coerceIn(64, working.width)
                val cropH = (working.height / scaleFactor).roundToInt().coerceAtLeast(64).coerceAtMost(working.height)
                val left = ((working.width - cropW) / 2).coerceAtLeast(0)
                val top = ((working.height - cropH) / 2).coerceAtLeast(0)
                val cropped = Bitmap.createBitmap(working, left, top, cropW, cropH)
                working.recycle()
                working = cropped
            }

            // Upscaling solo su super-zoom spinti con ritaglio piccolo (< 1440px); su 42 MP / 50 MP 1x mantiene i pixel nativi!
            if (scaleFactor > 1.03f && working.width < 1440) {
                val targetW = 1440
                val targetH = (targetW.toFloat() * working.height / max(1, working.width)).roundToInt().coerceAtLeast(working.height)
                val upscaled = Bitmap.createScaledBitmap(working, targetW, targetH, true)
                if (upscaled !== working) working.recycle()
                working = upscaled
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
                // Se in Ritratto Auto non c'era nessun soggetto e non ci sono altri effetti/ritagli da scrivere,
                // lascia intatto il JPEG ISP/Ultra HDR originale senza ricompressione!
                if (portraitResult?.applied == false && scaleFactor <= 1.03f && !applyShadowBoost && styleMatrix == null && !fused) {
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

            var wroteUltraHdrGainmap = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && finalGainmap != null) {
                try {
                    working.gainmap = finalGainmap
                    wroteUltraHdrGainmap = true
                } catch (_: Exception) {
                }
            }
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
            contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(withExif ?: encodedBytes)
                out.flush()
            }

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
        } catch (_: Throwable) {
            // Anche a memoria finita: il file originale non è stato toccato e l'app resta aperta
        }
        return portraitResult
    }

    /** Registrazioni avviate e non ancora chiuse: CameraX ne accetta una alla volta e altrimenti genera un errore. */
    private var openRecordings = 0

    private fun toggleVideoRecording() {
        if (isDualStreamVideoRecording) {
            dualStreamController?.stopVideoRecording()
            return
        }
        val currentRec = activeRecording
        if (currentRec != null) {
            currentRec.stop()
            activeRecording = null
            return
        }

        if (openRecordings > 0) {
            showStatus("Salvo il video precedente • un attimo")
            return
        }
        if (!audioPermissionAsked &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            audioPermissionAsked = true
            requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (isDualStreamZoomActive && isVideoMode && !isMagicCaptureMode) {
            val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            dualStreamController?.startVideoRecording(
                withAudio = hasAudio,
                displayRotation = currentTargetRotation
            )
            return
        }
        startVideoRecordingInternal()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupShutterTouchControl() {
        val milestones = listOf(0.5f, 1f, 2f, 5f, 10f, 20f)

        // Il lucchetto risponde ISTANTANEAMENTE anche al tocco diretto con un secondo dito (ACTION_DOWN)
        binding.quickVideoLockPill.setOnTouchListener { lockView, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                if (isQuickVideoRecording && !isQuickVideoLocked) {
                    lockView.parent?.requestDisallowInterceptTouchEvent(true)
                    lockQuickVideoRecording()
                    return@setOnTouchListener true
                }
            }
            false
        }
        binding.quickVideoLockPill.setOnClickListener {
            if (isQuickVideoRecording && !isQuickVideoLocked) {
                lockQuickVideoRecording()
            }
        }

        binding.btnShutter.setOnTouchListener { view, event ->
            val density = resources.displayMetrics.density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    binding.btnShutter.animate().cancel()
                    binding.btnShutter.animate()
                        .scaleX(0.92f)
                        .scaleY(0.92f)
                        .setDuration(90L)
                        .setInterpolator(iosPressInInterpolator)
                        .start()

                    // Se siamo già in Video Rapido bloccato: un tap sull'otturatore lo ferma subito al rilascio
                    if (isQuickVideoRecording && isQuickVideoLocked) {
                        quickHoldFingerDown = false
                        quickHoldTriggered = false
                        return@setOnTouchListener true
                    }

                    val inPhotoMode = !isVideoMode && !isMagicCaptureMode
                    val addMeStep2 = inPhotoMode && currentPhotoMode == PhotoMode.ADD_ME && addMeStep == 2
                    val externalStillOnly = externalCaptureAction == MediaStore.ACTION_IMAGE_CAPTURE
                    val eligibleForQuickHold = inPhotoMode &&
                        !addMeStep2 &&
                        !externalStillOnly &&
                        !isCapturing &&
                        activeCountdown == null &&
                        activeRecording == null &&
                        !isDualStreamVideoRecording &&
                        !isQuickVideoRecording

                    quickHoldFingerDown = true
                    quickHoldTriggered = false
                    quickHoldZoomEngaged = false
                    quickHoldStartRawX = event.rawX
                    quickHoldStartRawY = event.rawY
                    quickHoldCurrentRawX = event.rawX
                    quickHoldCurrentRawY = event.rawY
                    quickHoldLastZoomAxis = if (isLandscapeUi) event.rawX else event.rawY
                    quickHoldLastLateralAxis = if (isLandscapeUi) event.rawY else event.rawX

                    mainHandler.removeCallbacks(quickVideoLongPressRunnable)
                    if (eligibleForQuickHold) {
                        mainHandler.postDelayed(quickVideoLongPressRunnable, 250L)
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    quickHoldCurrentRawX = event.rawX
                    quickHoldCurrentRawY = event.rawY
                    if (!quickHoldFingerDown || !quickHoldTriggered || isQuickVideoLocked) {
                        return@setOnTouchListener true
                    }

                    // Stile Fotocamera Pixel:
                    // - Asse "in avanti" verso il mirino (zoom): ALTO in verticale (Y decresce), SINISTRA in orizzontale (X decresce).
                    // - Asse laterale verso il lucchetto: SINISTRA in verticale (X decresce), BASSO in orizzontale (Y cresce).
                    val forwardDeltaPx = if (isLandscapeUi) {
                        quickHoldStartRawX - event.rawX
                    } else {
                        quickHoldStartRawY - event.rawY
                    }
                    val lockSlidePx = if (isLandscapeUi) {
                        event.rawY - quickHoldStartRawY
                    } else {
                        quickHoldStartRawX - event.rawX
                    }

                    val curZoomAxis = if (isLandscapeUi) event.rawX else event.rawY
                    val curLateralAxis = if (isLandscapeUi) event.rawY else event.rawX
                    val stepZoomAxis = curZoomAxis - quickHoldLastZoomAxis
                    val stepLateralAxis = curLateralAxis - quickHoldLastLateralAxis
                    quickHoldLastZoomAxis = curZoomAxis
                    quickHoldLastLateralAxis = curLateralAxis

                    // 1. Priorità assoluta al Lucchetto: raggiungibile SEMPRE scorrendo sul lucchetto
                    //    (anche se prima hai zoomato e poi riporti il dito verso l'otturatore/lucchetto)
                    var hitLockPill = false
                    if (binding.quickVideoLockPill.visibility == View.VISIBLE) {
                        binding.quickVideoLockPill.getGlobalVisibleRect(quickLockHitRect)
                        val margin = (16f * density).roundToInt()
                        quickLockHitRect.inset(-margin, -margin)
                        hitLockPill = quickLockHitRect.contains(event.rawX.roundToInt(), event.rawY.roundToInt())
                    }

                    if (hitLockPill) {
                        quickHoldZoomEngaged = false
                        lockQuickVideoRecording()
                        return@setOnTouchListener true
                    }

                    // Se il dito rientra nella zona bassa dell'otturatore, sgancia lo zoom per lasciare libero il lucchetto
                    if (quickHoldZoomEngaged && forwardDeltaPx <= 12f * density) {
                        quickHoldZoomEngaged = false
                    }

                    val lockThresholdPx = 54f * density
                    val isSlidingToLock = !quickHoldZoomEngaged &&
                        lockSlidePx > 12f * density &&
                        forwardDeltaPx < 36f * density &&
                        lockSlidePx >= abs(forwardDeltaPx) * 0.9f

                    if (isSlidingToLock) {
                        val progress = (lockSlidePx / lockThresholdPx).coerceIn(0f, 1f)
                        val maxShift = 22f * density * progress
                        if (isLandscapeUi) {
                            binding.btnShutter.translationY = maxShift
                            binding.btnShutter.translationX = 0f
                        } else {
                            binding.btnShutter.translationX = -maxShift
                            binding.btnShutter.translationY = 0f
                        }
                        val lockScale = 1.0f + 0.18f * progress
                        binding.quickVideoLockPill.scaleX = lockScale
                        binding.quickVideoLockPill.scaleY = lockScale

                        if (lockSlidePx >= lockThresholdPx) {
                            lockQuickVideoRecording()
                            return@setOnTouchListener true
                        }
                        return@setOnTouchListener true
                    } else {
                        if (abs(binding.btnShutter.translationX) > 0.5f || abs(binding.btnShutter.translationY) > 0.5f) {
                            binding.btnShutter.translationX = 0f
                            binding.btnShutter.translationY = 0f
                            binding.quickVideoLockPill.scaleX = 1f
                            binding.quickVideoLockPill.scaleY = 1f
                        }
                    }

                    // 2. Zoom SOLO nel cono strettamente "in avanti" (verso il mirino):
                    //    mai a destra/sinistra, mai all'indietro, così il lucchetto resta sempre libero e cliccabile.
                    val inForwardCone = forwardDeltaPx >= 22f * density &&
                        forwardDeltaPx > abs(lockSlidePx) * 1.35f

                    if (!quickHoldZoomEngaged && inForwardCone) {
                        quickHoldZoomEngaged = true
                        cancelActiveZoomTransition(resetPreviewScale = false)
                    }

                    if (quickHoldZoomEngaged &&
                        forwardDeltaPx > 12f * density &&
                        abs(stepZoomAxis) > 0.25f &&
                        abs(stepZoomAxis) >= abs(stepLateralAxis) * 0.85f
                    ) {
                        val minZ = getEffectiveMinDisplayZoom().coerceAtLeast(0.5f)
                        // In Video Rapido resta entro lo zoom hardware del sensore (max 20x) così anteprima e MP4 coincidono al 100%
                        val maxQuickZ = if (isFrontCamera) {
                            getFrontMaxDisplayZoom()
                        } else {
                            maxHardwareZoomRatio.coerceAtMost(20.0f).coerceAtLeast(minZ + 0.5f)
                        }
                        val baseZ = if (isSmoothZoomLoopRunning) smoothZoomTarget else desiredZoomRatio
                        val curLog = ln(baseZ.coerceIn(minZ, maxQuickZ).toDouble()).toFloat()
                        val minLog = ln(minZ.toDouble()).toFloat()
                        val maxLog = ln(maxQuickZ.toDouble()).toFloat()

                        val pixelsPerLogUnit = (if (isLandscapeUi) 58f else 64f) * density
                        // Delta negativo = dito verso l'alto (portrait) o verso sinistra (landscape) -> aumenta lo zoom
                        val nextLog = (curLog - stepZoomAxis / pixelsPerLogUnit).coerceIn(minLog, maxLog)
                        val nextZoom = exp(nextLog.toDouble()).toFloat().coerceIn(minZ, maxQuickZ)

                        setSmoothZoomTarget(nextZoom, isScrubbing = true)
                        showZoomBadge(nextZoom, forceDuringRecording = true)

                        val bucket = (nextLog / 0.085f).roundToInt()
                        if (bucket != quickHoldLastTickBucket) {
                            quickHoldLastTickBucket = bucket
                            val nearMilestone = milestones.any { abs(nextZoom - it) / it < 0.03f }
                            if (nearMilestone) haptics.click(view) else haptics.tick(view)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    mainHandler.removeCallbacks(quickVideoLongPressRunnable)

                    val wasTriggered = quickHoldTriggered
                    val wasLockedAtRelease = isQuickVideoLocked
                    quickHoldFingerDown = false
                    quickHoldTriggered = false
                    quickHoldZoomEngaged = false

                    binding.btnShutter.animate().cancel()
                    binding.btnShutter.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150L)
                        .setInterpolator(iosInterpolator)
                        .start()

                    if (wasTriggered) {
                        finishSmoothZoomScrub()
                        if (!wasLockedAtRelease) {
                            // Dito lasciato senza bloccare sul lucchetto -> ferma subito il Video Rapido
                            stopQuickVideoRecording()
                        }
                        return@setOnTouchListener true
                    }

                    // Tap rapido (non hold): ferma Video Rapido bloccato oppure esegue lo scatto/registrazione normale
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (isQuickVideoRecording && isQuickVideoLocked) {
                            haptics.confirm(binding.btnShutter)
                            stopQuickVideoRecording()
                        } else {
                            triggerPrimaryShutter()
                        }
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun showQuickVideoLockPill() {
        mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
        binding.quickVideoLockPill.apply {
            setBackgroundResource(R.drawable.bg_quick_lock_pill)
            binding.ivQuickVideoLockIcon.setImageResource(R.drawable.ic_quick_lock_pixel)
            alpha = 0f
            scaleX = 0.72f
            scaleY = 0.72f
            visibility = View.VISIBLE
            bringToFront()
            animate().cancel()
            animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200L)
                .setInterpolator(iosSpringTactile)
                .start()
        }
    }

    private fun hideQuickVideoLockPill(animate: Boolean) {
        mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
        val pill = binding.quickVideoLockPill
        pill.animate().cancel()
        if (!animate || pill.visibility != View.VISIBLE) {
            pill.visibility = View.GONE
            pill.alpha = 1f
            pill.scaleX = 1f
            pill.scaleY = 1f
            return
        }
        pill.animate()
            .alpha(0f)
            .scaleX(0.76f)
            .scaleY(0.76f)
            .setDuration(150L)
            .setInterpolator(iosExitInterpolator)
            .withEndAction {
                pill.visibility = View.GONE
                pill.alpha = 1f
                pill.scaleX = 1f
                pill.scaleY = 1f
            }
            .start()
    }

    private fun showQuickVideoTimerPill() {
        mainHandler.removeCallbacks(quickTimerBlinkRunnable)
        binding.tvRecTimer.visibility = View.GONE
        binding.tvQuickTimerText.text = "00:00"
        quickTimerBlinkVisible = true
        binding.ivQuickTimerRecIcon.animate().cancel()
        binding.ivQuickTimerRecIcon.alpha = 1f
        binding.quickVideoTimerPill.apply {
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
            visibility = View.VISIBLE
            bringToFront()
            animate().cancel()
            animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .setInterpolator(iosInterpolator)
                .start()
        }
        mainHandler.postDelayed(quickTimerBlinkRunnable, 560L)
    }

    private fun hideQuickVideoTimerPill(animate: Boolean) {
        mainHandler.removeCallbacks(quickTimerBlinkRunnable)
        binding.ivQuickTimerRecIcon.animate().cancel()
        binding.ivQuickTimerRecIcon.alpha = 1f
        val pill = binding.quickVideoTimerPill
        pill.animate().cancel()
        if (!animate || pill.visibility != View.VISIBLE) {
            pill.visibility = View.GONE
            pill.alpha = 1f
            pill.scaleX = 1f
            pill.scaleY = 1f
            return
        }
        pill.animate()
            .alpha(0f)
            .scaleX(0.90f)
            .scaleY(0.90f)
            .setDuration(140L)
            .setInterpolator(iosExitInterpolator)
            .withEndAction {
                pill.visibility = View.GONE
                pill.alpha = 1f
                pill.scaleX = 1f
                pill.scaleY = 1f
            }
            .start()
    }

    private fun fadeQuickChromeView(view: View, targetAlpha: Float, durationMs: Long) {
        view.animate().cancel()
        view.animate()
            .alpha(targetAlpha)
            .setDuration(durationMs)
            .setInterpolator(iosInterpolator)
            .start()
    }

    private fun applyQuickVideoRecordingUiChrome(locked: Boolean) {
        // Interfaccia pulita su nero puro identica alla Fotocamera Pixel:
        // restano visibili SOLO lucchetto a sinistra, grande otturatore rosso al centro e pillola timer rossa in basso!
        fadeQuickChromeView(binding.topBar, 0f, 140L)
        quickVideoChromeHidden = true
        syncLensBar()
        fadeQuickChromeView(binding.portraitBokehControls, 0f, 140L)
        fadeQuickChromeView(binding.modeBarHost, 0f, 140L)
        fadeQuickChromeView(binding.primaryModeSwitch, 0f, 140L)
        fadeQuickChromeView(binding.tvStatus, 0f, 140L)
        fadeQuickChromeView(binding.btnGallery, 0f, 140L)
        fadeQuickChromeView(binding.btnQuickShareToggle, 0f, 140L)
        fadeQuickChromeView(binding.btnMagicCapture, 0f, 140L)
        fadeQuickChromeView(binding.btnSwitchCamera, 0f, 140L)
        binding.tvRecTimer.visibility = View.GONE
        updateOneHandZoomVisibility()

        binding.btnShutter.setBackgroundResource(
            if (locked) R.drawable.bg_shutter_quick_locked else R.drawable.bg_shutter_quick_hold
        )
        binding.btnShutter.animate().cancel()
        binding.btnShutter.animate()
            .translationX(0f)
            .translationY(0f)
            .scaleX(if (locked) 1.0f else 1.06f)
            .scaleY(if (locked) 1.0f else 1.06f)
            .setDuration(170L)
            .setInterpolator(iosInterpolator)
            .start()
    }

    private fun restoreQuickVideoUiChrome() {
        hideQuickVideoTimerPill(animate = true)
        fadeQuickChromeView(binding.topBar, 1f, 170L)
        quickVideoChromeHidden = false
        syncLensBar()
        fadeQuickChromeView(binding.portraitBokehControls, 1f, 170L)
        fadeQuickChromeView(binding.modeBarHost, 1f, 170L)
        fadeQuickChromeView(binding.primaryModeSwitch, 1f, 170L)
        fadeQuickChromeView(binding.tvStatus, 1f, 170L)
        fadeQuickChromeView(binding.btnGallery, 1f, 170L)
        fadeQuickChromeView(binding.btnQuickShareToggle, if (lastSavedUri != null) 1f else 0.35f, 170L)
        fadeQuickChromeView(binding.btnMagicCapture, 1f, 170L)
        fadeQuickChromeView(binding.btnSwitchCamera, 1f, 170L)
        binding.btnOneHandZoom.alpha = 1.0f
        updateOneHandZoomVisibility()
        binding.btnShutter.animate().cancel()
        binding.btnShutter.translationX = 0f
        binding.btnShutter.translationY = 0f
        binding.btnShutter.scaleX = 1f
        binding.btnShutter.scaleY = 1f
        if (!isVideoMode && !isMagicCaptureMode) {
            binding.btnShutter.setBackgroundResource(R.drawable.bg_shutter_photo)
        }
    }

    private fun lockQuickVideoRecording() {
        if (!isQuickVideoRecording || isQuickVideoLocked) return
        isQuickVideoLocked = true
        quickHoldZoomEngaged = false
        finishSmoothZoomScrub()
        haptics.confirm(binding.quickVideoLockPill)

        binding.quickVideoLockPill.setBackgroundResource(R.drawable.bg_quick_lock_pill_active)
        binding.ivQuickVideoLockIcon.setImageResource(R.drawable.ic_quick_lock_closed)
        binding.quickVideoLockPill.animate().cancel()
        binding.quickVideoLockPill.animate()
            .scaleX(1.16f)
            .scaleY(1.16f)
            .setDuration(145L)
            .setInterpolator(iosSpringTactile)
            .withEndAction {
                mainHandler.removeCallbacks(hideQuickLockAfterLockRunnable)
                mainHandler.postDelayed(hideQuickLockAfterLockRunnable, 420L)
            }
            .start()

        applyQuickVideoRecordingUiChrome(locked = true)
    }

    private fun startQuickVideoFromHold() {
        setQuickShareDockVisible(false)
        setZoomWheelVisible(false)
        setSettingsPanelVisible(false)
        setStylesPanelVisible(false)
        setMagicPanelVisible(false)
        binding.tvModeBanner.animate().cancel()
        binding.tvModeBanner.visibility = View.GONE

        isQuickVideoRecording = true
        isQuickVideoLocked = false
        quickVideoPendingStopOnStart = false

        haptics.confirm(binding.btnShutter)
        showQuickVideoLockPill()
        showQuickVideoTimerPill()
        applyQuickVideoRecordingUiChrome(locked = false)

        // Cattura snapshot 1:1 del mirino per mascherare il passaggio pulito alla sessione 2-stream Video (zero flash nero, zero fasce verdi)
        showCrispHandoffSnapshot(captureFastPreviewSnapshot())
        if (isDualStreamZoomActive || dualStreamController?.isOpening == true) {
            exitDualStreamZoomImmediate(rebindCameraX = false)
        }
        isQuickVideoRebindSession = true
        pendingStartQuickVideoAfterBind = true
        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        hideCrispWhenLive()
    }

    private fun startQuickVideoRecordingInternal() {
        if (videoCapture == null || openRecordings > 0) {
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
        binding.tvRecTimer.visibility = View.GONE
        hideQuickVideoLockPill(animate = true)
        restoreQuickVideoUiChrome()
        showStatus(message)
        // La sessione del video rapido non ha lo scatto: senza riaggancio l'otturatore resterebbe muto
        if (wasRebound && !isVideoMode && !isMagicCaptureMode) {
            bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
        }
        hideCrispHandoffSnapshot()
    }

    private fun stopQuickVideoRecording() {
        hideQuickVideoLockPill(animate = true)
        hideQuickVideoTimerPill(animate = true)
        if (pendingStartQuickVideoAfterBind && activeRecording == null) {
            pendingStartQuickVideoAfterBind = false
            isQuickVideoRecording = false
            isQuickVideoLocked = false
            val needsRestore = isQuickVideoRebindSession
            isQuickVideoRebindSession = false
            binding.tvRecTimer.visibility = View.GONE
            restoreQuickVideoUiChrome()
            if (needsRestore) {
                bindCameraUseCases(animateTransition = false)
            }
            return
        }
        val currentRec = activeRecording
        if (currentRec != null) {
            currentRec.stop()
            activeRecording = null
        } else {
            quickVideoPendingStopOnStart = true
        }
    }

    @SuppressLint("MissingPermission")
    private fun startVideoRecordingInternal(isQuickVideo: Boolean = false) {
        val vCapture = videoCapture ?: return
        endWideLook()
        val sessionMagic = isMagicCaptureMode && !isQuickVideo
        val sessionQuick = isQuickVideo
        val prefix = when {
            sessionMagic -> "GCAMPRO_MAGIC_"
            sessionQuick -> "GCAMPRO_QUICK_"
            else -> "GCAMPRO_VID_"
        }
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
                    if (!sessionQuick) {
                        binding.tvZoomBadge.visibility = View.GONE
                    }
                    if (lensColorHarmonyMode == LensColorHarmonyMode.LOCK_VIDEO_WB ||
                        lowLightFluidityEngine.getCurrentTier() == LowLightFluidityEngine.LightTier.LOW_LIGHT
                    ) {
                        applyCamera2ProControls()
                    }
                    if (sessionQuick) {
                        hideCrispHandoffSnapshot()
                        applyQuickVideoRecordingUiChrome(locked = isQuickVideoLocked)
                        if (binding.quickVideoTimerPill.visibility != View.VISIBLE) {
                            showQuickVideoTimerPill()
                        }
                        binding.tvRecTimer.visibility = View.GONE
                        if (quickVideoPendingStopOnStart || (!quickHoldFingerDown && !isQuickVideoLocked)) {
                            quickVideoPendingStopOnStart = false
                            activeRecording?.stop()
                        }
                    } else if (sessionMagic) {
                        binding.primaryModeSwitch.alpha = 0.35f
                        magicCaptureEngine.resetSession()
                        magicAutoShotCount = 0
                        magicManualShotCount = 0
                        magicCountdownWarned = false
                        isMagicStillCapturing = false
                        binding.btnShutter.setBackgroundResource(R.drawable.bg_shutter_magic_rec)
                        binding.magicShutterRing.visibility = View.VISIBLE
                        binding.magicShutterRing.isRecordingAnimation = true
                        binding.tvRecTimer.text = "✦ 00:00"
                        binding.tvRecTimer.visibility = View.VISIBLE
                        binding.btnSwitchCamera.alpha = 1.0f
                        binding.btnSwitchCamera.setBackgroundResource(R.drawable.bg_squircle_button_active)
                        binding.ivSwitchIcon.setImageResource(R.drawable.ic_magic_snap)
                        binding.btnMagicCapture.alpha = 0.45f
                        updateMagicStatusChip(0L)
                        if (magicAutoShotsLevel.maxShots > 0) {
                            mainHandler.removeCallbacks(magicAnalyzeRunnable)
                            mainHandler.postDelayed(magicAnalyzeRunnable, 950L)
                        }
                        showStatus("✦ Magic Capture attiva • Scatto AI automatico + tasto destra manuale")
                    } else {
                        binding.primaryModeSwitch.alpha = 0.35f
                        binding.btnShutter.setBackgroundResource(R.drawable.bg_shutter_video_rec)
                        binding.tvRecTimer.text = "REG 00:00"
                        binding.tvRecTimer.visibility = View.VISIBLE
                        binding.btnSwitchCamera.alpha = 0.35f
                        showStatus("Registrazione video in corso...")
                    }
                }
                is VideoRecordEvent.Status -> {
                    val secs = TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos)
                    val mm = secs / 60
                    val ss = secs % 60
                    if (sessionMagic) {
                        val totalPhotos = magicAutoShotCount + magicManualShotCount
                        binding.tvRecTimer.text = if (totalPhotos > 0) {
                            String.format(Locale.US, "✦ %02d:%02d · %d foto", mm, ss, totalPhotos)
                        } else {
                            String.format(Locale.US, "✦ %02d:%02d", mm, ss)
                        }
                        updateMagicStatusChip(secs)
                        if (magicLimit2MinEnabled) {
                            if (secs == 105L && !magicCountdownWarned) {
                                magicCountdownWarned = true
                                haptics.tick()
                                showModeBanner("Magic Capture • 15 secondi al limite di 2 min", durationMs = 2600L)
                            } else if (secs >= 120L) {
                                activeRecording?.stop()
                            }
                        }
                    } else if (sessionQuick) {
                        binding.tvQuickTimerText.text = String.format(Locale.US, "%02d:%02d", mm, ss)
                    } else {
                        binding.tvRecTimer.text = String.format(Locale.US, "REG %02d:%02d", mm, ss)
                    }
                }
                is VideoRecordEvent.Finalize -> {
                    openRecordings = (openRecordings - 1).coerceAtLeast(0)
                    if (activeRecording === recording) activeRecording = null
                    val wasQuickRebind = sessionQuick && isQuickVideoRebindSession
                    if (sessionQuick) {
                        isQuickVideoRecording = false
                        isQuickVideoLocked = false
                        quickVideoPendingStopOnStart = false
                        isQuickVideoRebindSession = false
                        hideQuickVideoLockPill(animate = true)
                        restoreQuickVideoUiChrome()
                    }
                    mainHandler.removeCallbacks(magicAnalyzeRunnable)
                    applyCamera2ProControls()
                    binding.magicShutterRing.isRecordingAnimation = false
                    binding.tvRecTimer.visibility = View.GONE
                    binding.primaryModeSwitch.alpha = 1.0f
                    binding.btnSwitchCamera.alpha = 1.0f
                    binding.btnSwitchCamera.setBackgroundResource(R.drawable.bg_squircle_button)
                    binding.ivSwitchIcon.setImageResource(R.drawable.ic_flip_camera)
                    binding.btnMagicCapture.alpha = 1.0f
                    binding.btnShutter.setBackgroundResource(
                        when {
                            isMagicCaptureMode -> R.drawable.bg_shutter_magic_idle
                            isVideoMode -> R.drawable.bg_shutter_video_idle
                            else -> R.drawable.bg_shutter_photo
                        }
                    )
                    updateMagicCaptureUi()

                    // Spazio finito o fotocamera spenta a metà: quello che è stato girato fin lì è un filmato valido
                    val usable = !event.hasError() || (event.recordingStats.numBytesRecorded > 0L && event.error in listOf(
                        VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE, VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
                        VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED, VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
                    ))
                    if (event.hasError()) shotLog.event("video chiuso con errore ${event.error}")
                    if (usable) {
                        val savedUri = event.outputResults.outputUri
                        if (externalCaptureAction == MediaStore.ACTION_VIDEO_CAPTURE) {
                            deliverExternalCaptureResult(savedUri)
                        } else if (sessionMagic) {
                            lastSavedUri = savedUri
                            lastSavedMimeType = "video/mp4"
                            lastMagicVideoUri = savedUri
                            loadVideoThumbnail(savedUri)
                            updateQuickShareButtonState()
                            setQuickShareDockVisible(true, autoHide = true)

                            val capturedSoFar = magicAutoShotCount + magicManualShotCount
                            val targetFallbackCount = when {
                                magicAutoShotsLevel == MagicAutoShotsLevel.MANUAL -> 0
                                capturedSoFar == 0 -> 3
                                !magicImageCaptureAvailable && capturedSoFar < 3 -> 3 - capturedSoFar
                                else -> 0
                            }
                            val styleMat = if (shouldApplyColorPipeline()) buildEffectiveColorMatrix() else null
                            val doAutoEdit = magicAutoEditEnabled

                            runPhotoJob {
                                val ret = MediaMetadataRetriever()
                                try {
                                    ret.setDataSource(this@MainActivity, savedUri)
                                    lastMagicVideoDurationMs = ret.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                        ?.toLongOrNull() ?: 0L
                                } catch (_: Exception) {
                                    lastMagicVideoDurationMs = 0L
                                } finally {
                                    try { ret.release() } catch (_: Exception) {}
                                }

                                val extracted = if (targetFallbackCount > 0) {
                                    MagicCaptureEngine.extractBestStillsFromVideo(
                                        context = this@MainActivity,
                                        videoUri = savedUri,
                                        maxCount = targetFallbackCount,
                                        autoEdit = doAutoEdit,
                                        styleMatrix = styleMat
                                    )
                                } else {
                                    emptyList()
                                }

                                val finalTotal = capturedSoFar + extracted.size
                                runOnUiThread {
                                    val summary = if (finalTotal > 0) {
                                        "✦ Magic Capture: Video + $finalTotal foto migliori salvate!"
                                    } else {
                                        "✦ Magic Capture: Video salvato in DCIM/GcamPro"
                                    }
                                    showModeBanner(summary, durationMs = 2800L)
                                    showStatus("$summary • Apri Suite per estrarre altri fotogrammi HD")
                                    if (isMagicPanelVisible) {
                                        updateMagicPanelUi()
                                    }
                                }
                            }
                        } else {
                            lastSavedUri = savedUri
                            lastSavedMimeType = "video/mp4"
                            loadVideoThumbnail(savedUri)
                            updateQuickShareButtonState()
                            setQuickShareDockVisible(true, autoHide = true)
                            showStatus(
                                if (sessionQuick) "Video rapido salvato • Tocca un logo per condividere"
                                else "Video salvato • Tocca un logo per condividere"
                            )
                        }
                    } else if (sessionQuick && event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                        showStatus("Tieni premuto più a lungo per registrare un video rapido")
                    } else {
                        showStatus(
                            if (event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) "Video troppo breve • niente da salvare"
                            else "Registrazione interrotta (${event.error})"
                        )
                    }
                    if (wasQuickRebind && !isVideoMode && !isMagicCaptureMode && !isDestroyed) {
                        showCrispHandoffSnapshot(binding.previewView.bitmap)
                        bindCameraUseCases(animateTransition = false, alreadyCapturedTransition = true)
                        hideCrispWhenLive()
                    }
                }
            }
        }
        try {
            var pending = vCapture.output.prepareRecording(this, outputOptions)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                pending = pending.withAudioEnabled()
            }
            recording = pending.start(ContextCompat.getMainExecutor(this), onEvent)
            activeRecording = recording
            openRecordings++
        } catch (e: Exception) {
            shotLog.event("video non avviato: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}")
            if (sessionQuick) abortQuickVideo("Video rapido non riuscito • riprova") else showStatus("Video non avviato • riprova")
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
    private fun runPhotoJob(job: () -> Unit) {
        val guarded = Runnable {
            try {
                job()
            } catch (t: Throwable) {
                Log.e("GcamPro", "Lavoro in coda non riuscito", t)
                shotLog.event("errore in coda: ${t.javaClass.simpleName} ${t.message.orEmpty().take(80)}")
            }
        }
        try {
            ioExecutor.execute(guarded)
        } catch (_: RejectedExecutionException) {
            Thread(guarded, "GcamPro-LastPhoto").start()
        }
    }

    private fun loadPhotoThumbnail(uri: Uri) {
        runPhotoJob {
            try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                val rawBmp = contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                } ?: return@runPhotoJob

                val rotation = contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f

                val finalBmp = if (rotation != 0f) {
                    val m = Matrix().apply { postRotate(rotation) }
                    Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, m, true)
                } else {
                    rawBmp
                }

                runOnUiThread {
                    binding.ivLastPhoto.setImageBitmap(finalBmp)
                    binding.ivVideoThumbBadge.visibility = View.GONE
                    binding.tvGalleryPlaceholder.visibility = View.GONE
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun loadVideoThumbnail(uri: Uri) {
        runPhotoJob {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this, uri)
                val frame = retriever.getFrameAtTime(0)
                runOnUiThread {
                    if (frame != null) {
                        binding.ivLastPhoto.setImageBitmap(frame)
                        binding.tvGalleryPlaceholder.visibility = View.GONE
                    }
                    binding.ivVideoThumbBadge.visibility = View.VISIBLE
                }
            } catch (_: Exception) {
                runOnUiThread {
                    binding.ivVideoThumbBadge.visibility = View.VISIBLE
                    binding.tvGalleryPlaceholder.visibility = View.GONE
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

    private fun animateShutterModeMorph(targetBgRes: Int) {
        val shutter = binding.btnShutter
        shutter.animate().cancel()
        shutter.animate()
            .scaleX(0.84f)
            .scaleY(0.84f)
            .setDuration(115L)
            .setInterpolator(iosPressInInterpolator)
            .withEndAction {
                shutter.setBackgroundResource(targetBgRes)
                shutter.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(320L)
                    .setInterpolator(iosSpringTactile)
                    .start()
            }
            .start()
    }

    private fun animatePrimaryPillSwap(toVideo: Boolean) {
        val activeBtn = if (toVideo) binding.btnPrimaryVideo else binding.btnPrimaryPhoto
        val inactiveBtn = if (toVideo) binding.btnPrimaryPhoto else binding.btnPrimaryVideo
        val activeIcon = if (toVideo) binding.ivPrimaryVideoIcon else binding.ivPrimaryPhotoIcon
        val inactiveIcon = if (toVideo) binding.ivPrimaryPhotoIcon else binding.ivPrimaryVideoIcon
        val darkColor = ContextCompat.getColor(this, R.color.ink_dark)
        val inactiveColor = ContextCompat.getColor(this, R.color.white)

        activeBtn.setBackgroundResource(R.drawable.bg_pill_active)
        inactiveBtn.background = null

        val shiftPx = dp(10).toFloat() * (if (toVideo) -1f else 1f)
        activeBtn.animate().cancel()
        activeBtn.scaleX = 0.92f
        activeBtn.scaleY = 0.92f
        if (isLandscapeUi) {
            // In orizzontale Video è SOPRA e Foto è SOTTO: scorre morbido dalla pillola precedente a quella attiva
            activeBtn.translationY = -shiftPx
            activeBtn.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(320L)
                .setInterpolator(iosSpringTactile)
                .start()
        } else {
            activeBtn.translationX = shiftPx
            activeBtn.animate()
                .translationX(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(320L)
                .setInterpolator(iosSpringTactile)
                .start()
        }

        val evaluator = ArgbEvaluator()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = iosInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                activeIcon.setColorFilter(evaluator.evaluate(f, inactiveColor, darkColor) as Int)
                inactiveIcon.setColorFilter(evaluator.evaluate(f, darkColor, inactiveColor) as Int)
            }
            start()
        }
    }

    private fun animateSubModeCrossSlide(toVideo: Boolean) {
        val outView = if (toVideo) getActivePhotoModeScroll() else getActiveVideoModeScroll()
        val inView = if (toVideo) getActiveVideoModeScroll() else getActivePhotoModeScroll()
        val slideDist = dp(26).toFloat() * (if (toVideo) 1f else -1f)

        // Nasconde gli scroll dell'altro orientamento
        listOf(
            binding.photoSubModeScroll,
            binding.videoSubModeScroll,
            binding.photoSubModeVerticalScroll,
            binding.videoSubModeVerticalScroll
        ).forEach { v ->
            if (v !== outView && v !== inView) {
                v.animate().cancel()
                v.visibility = View.GONE
                v.alpha = 1f
                v.translationX = 0f
                v.translationY = 0f
            }
        }

        outView.animate().cancel()
        inView.animate().cancel()

        if (outView.visibility == View.VISIBLE) {
            val anim = outView.animate()
                .alpha(0f)
                .setDuration(170L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    outView.visibility = View.GONE
                    outView.alpha = 1f
                    outView.translationX = 0f
                    outView.translationY = 0f
                }
            if (isLandscapeUi) anim.translationY(-slideDist) else anim.translationX(-slideDist)
            anim.start()
        } else {
            outView.visibility = View.GONE
            outView.alpha = 1f
            outView.translationX = 0f
            outView.translationY = 0f
        }

        inView.visibility = View.VISIBLE
        inView.alpha = 0f
        if (isLandscapeUi) {
            inView.translationX = 0f
            inView.translationY = slideDist
            inView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(320L)
                .setInterpolator(iosInterpolator)
                .start()
            centerActiveModePillInLandscape()
        } else {
            inView.translationY = 0f
            inView.translationX = slideDist
            inView.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(320L)
                .setInterpolator(iosInterpolator)
                .start()
        }
    }

    private fun animateTopBarModeMorph() {
        val views = listOf(
            binding.btnStylesToggle,
            binding.btnCameraSettings
        )
        views.forEach { v ->
            v.animate().cancel()
            v.scaleX = 0.92f
            v.scaleY = 0.92f
            v.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200L)
                .setInterpolator(gcamEmphasizedInterpolator)
                .start()
        }
    }

    private fun updatePrimaryModeUi(animate: Boolean = false) {
        val modeChanged = (isVideoMode != lastUiVideoMode)
        lastUiVideoMode = isVideoMode
        val shutterRes = when {
            isMagicCaptureMode -> if (activeRecording != null) R.drawable.bg_shutter_magic_rec else R.drawable.bg_shutter_magic_idle
            isVideoMode -> if (activeRecording != null) R.drawable.bg_shutter_video_rec else R.drawable.bg_shutter_video_idle
            isQuickVideoRecording -> if (isQuickVideoLocked) R.drawable.bg_shutter_quick_locked else R.drawable.bg_shutter_quick_hold
            else -> R.drawable.bg_shutter_photo
        }

        if (animate && modeChanged) {
            animatePrimaryPillSwap(toVideo = isVideoMode)
            animateSubModeCrossSlide(toVideo = isVideoMode)
            animateShutterModeMorph(shutterRes)
            updateQualityButtonUi()
            updateResolutionUi()
            updateNightVideoControlsUi()
            updatePortraitBokehControlsUi()
            updateAddMeUi()
            animateTopBarModeMorph()
            return
        }

        val darkIconColor = ContextCompat.getColor(this, R.color.ink_dark)
        val lightIconColor = ContextCompat.getColor(this, R.color.white)
        if (isVideoMode) {
            binding.btnPrimaryVideo.setBackgroundResource(R.drawable.bg_pill_active)
            binding.ivPrimaryVideoIcon.setColorFilter(darkIconColor)
            binding.btnPrimaryPhoto.background = null
            binding.ivPrimaryPhotoIcon.setColorFilter(lightIconColor)
        } else {
            binding.btnPrimaryPhoto.setBackgroundResource(R.drawable.bg_pill_active)
            binding.ivPrimaryPhotoIcon.setColorFilter(darkIconColor)
            binding.btnPrimaryVideo.background = null
            binding.ivPrimaryVideoIcon.setColorFilter(lightIconColor)
        }
        syncModeScrollVisibility()
        binding.btnShutter.setBackgroundResource(shutterRes)
        updateQualityButtonUi()
        updateResolutionUi()
        updateNightVideoControlsUi()
        updatePortraitBokehControlsUi()
        updateAddMeUi()
    }

    private fun setRawDngEnabled(enable: Boolean) {
        if (rawDngEnabled == enable) return
        if (enable && !currentSensorSupportsRaw) {
            showModeBanner("RAW (.DNG) non supportato su questa fotocamera")
            showStatus("RAW (.DNG) non supportato su questa fotocamera")
            return
        }
        rawDngEnabled = enable
        savePreferences()
        updateResolutionUi()
        updateSettingsPanelUi()
        if (rawDngEnabled) {
            showModeBanner("RAW (.DNG) + JPEG attivo")
            showStatus("RAW (.DNG) + JPEG attivato")
        } else {
            showModeBanner("Formato foto: Solo JPEG")
            showStatus("Formato foto: Solo JPEG")
        }
    }

    private fun setNightVideoEvBoost(steps: Int) {
        nightVideoEvBoostSteps = steps
        savePreferences()
        updateNightVideoControlsUi()
        applyCamera2ProControls()
        val label = when (steps) {
            0 -> "Auto"
            3 -> "+1 EV"
            else -> "+2 EV"
        }
        showStatus("Video Notturno • Luce $label")
    }

    private fun updateNightVideoControlsUi() {
        val show = isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT && !isZoomWheelVisible
        fadeControls(binding.nightVideoControls, show)
        if (!show) return

        setPillStyle(binding.btnNightVidEvAuto, nightVideoEvBoostSteps == 0)
        setPillStyle(binding.btnNightVidEv1, nightVideoEvBoostSteps == 3)
        setPillStyle(binding.btnNightVidEv2, nightVideoEvBoostSteps >= 6)
        setPillStyle(binding.btnNightVidLowFps, nightVideoAdaptiveLightFps)
        binding.btnNightVidLowFps.text = if (nightVideoAdaptiveLightFps) "Luce+" else "Fisso"
    }

    private fun setPhotoAspectRatio(target: PhotoAspectRatio) {
        if (photoAspectRatio == target) return
        photoAspectRatio = target
        if (isLandscapeUi) {
            landscapePhotoAspectRatio = target
        } else {
            portraitPhotoAspectRatio = target
        }
        savePreferences()
        val isVideoPipeline = isVideoMode || isMagicCaptureMode
        updateViewfinderDimensions(animate = !isVideoPipeline)
        updateSettingsPanelUi()
        val orientTag = if (isLandscapeUi) "Orizzontale" else "Verticale"
        showModeBanner("Foto ${target.label} ($orientTag) • Video 16:9 fisso")
        if (!isVideoPipeline) {
            bindCameraUseCases(animateTransition = true)
        } else {
            showStatus("GcamPro • Video 16:9 fisso (cornice ${target.label})")
        }
    }

    private fun isRearHighResAvailableOnHardware(): Boolean {
        if (isFrontCamera) return false
        return sensorSupportsHighRes50Mp || resolveUltraHighResTarget(preferUltraHdr = false) != null
    }

    private fun shouldUseHighResPhotoCapture(): Boolean {
        // Sulla frontale usa sempre la pipeline binnata nativa CameraX HDR+ multi-frame (~10.5-13 MP):
        // scatto istantaneo senza micromosso a 0,7x e zero grana da remosaic!
        if (isFrontCamera) return false
        if (selectedRearSensor == RearSensorSlot.MACRO) return false
        if (currentPhotoMode == PhotoMode.MACRO) return false
        if (activePixelLensProfile.family == Pixel11DeviceFamily.PIXEL_8A && !isRearHighResAvailableOnHardware()) {
            return false
        }
        return rearHighRes50Mp
    }

    private fun getCurrentPhotoMpNumber(): String {
        if (!isFrontCamera && selectedRearSensor == RearSensorSlot.MACRO) {
            return (discoveredRearSensors[RearSensorSlot.MACRO]?.maxMegapixels ?: 2).toString()
        }
        return if (isFrontCamera) {
            val boundRes = imageCapture?.resolutionInfo?.resolution
            val mp = if (boundRes != null) {
                (boundRes.width.toDouble() * boundRes.height.toDouble()) / 1_000_000.0
            } else {
                activePixelLensProfile.front.maxMegapixels.toDouble()
            }
            if (mp in 9.5..11.2) "10,5" else mp.roundToInt().coerceIn(8, 20).toString()
        } else if (shouldUseHighResPhotoCapture()) {
            val activeRearMp = if (selectedRearSensor != RearSensorSlot.AUTO) {
                discoveredRearSensors[selectedRearSensor]?.maxMegapixels
            } else {
                null
            }
            (activeRearMp ?: activePixelLensProfile.rearHighResMpValue).toString()
        } else {
            activePixelLensProfile.rearStandardMpValue.toString()
        }
    }

    private fun getCurrentPhotoMpLabel(): String = "${getCurrentPhotoMpNumber()} MP"

    /** Megapixel della foto che verrà salvata davvero, non quelli del catalogo. Null finché il mirino non è agganciato. */
    private fun realPhotoMpLabel(): String? {
        val size = imageCapture?.resolutionInfo?.resolution ?: return null
        val mp = size.width.toLong() * size.height / 1_000_000.0
        return if (mp >= 11.5) "${mp.toInt()} MP" else String.format(Locale.ITALY, "%.1f", mp).removeSuffix(",0") + " MP"
    }

    private fun setRearHighRes50Mp(enable50Mp: Boolean) {
        if (isFrontCamera || activeRecording != null) return
        val stdLabel = activePixelLensProfile.rearStandardLabel
        val hiLabel = activePixelLensProfile.rearHighResLabel
        if (enable50Mp && activePixelLensProfile.family == Pixel11DeviceFamily.PIXEL_8A && !isRearHighResAvailableOnHardware()) {
            val msg = "Su Pixel 8a l'HAL espone $stdLabel Quad Bayer HDR+ (64 MP non esposto da Camera2)"
            showModeBanner(msg)
            showStatus(msg)
            return
        }
        if (rearHighRes50Mp == enable50Mp) return
        rearHighRes50Mp = enable50Mp
        savePreferences()
        updateResolutionUi()
        updateSettingsPanelUi()
        val label = if (enable50Mp) "$hiLabel • Massima definizione" else "$stdLabel • Scatto rapido"
        showModeBanner("Fotocamere posteriori • $label")
        if (!isVideoMode) {
            bindCameraUseCases(animateTransition = true)
        } else {
            showStatus("Foto posteriori impostate a ${if (enable50Mp) hiLabel else stdLabel}")
        }
    }

    private fun isCustomStyleActive(): Boolean {
        return selectedPhotoStyle != PhotoStyle.ORIGINAL ||
            styleBrightnessOffset != 0 ||
            styleShadowsOffset != 0 ||
            styleContrastOffset != 0 ||
            styleSaturationOffset != 0 ||
            styleWarmthOffset != 0
    }

    private fun hasAnyDockManualOverride(): Boolean {
        return manualIso != null ||
            manualShutterNs != null ||
            manualFocusDist != null ||
            evCompensation != 0 ||
            wbModeIndex != 0 ||
            nightSightQuickMode == NightSightQuickMode.ON
    }

    private fun buildActiveStyleColorMatrix(): ColorMatrix {
        val preset = selectedPhotoStyle
        val totalSat = if (preset.isMonochrome) {
            0f
        } else {
            (preset.saturation + styleSaturationOffset * 0.015f).coerceIn(0f, 2.0f)
        }
        val shadowLift = styleShadowsOffset * 0.92f
        val shadowContrastDelta = -styleShadowsOffset * 0.0028f
        val totalContrast = (preset.contrast + styleContrastOffset * 0.008f + shadowContrastDelta).coerceIn(0.6f, 1.65f)
        val totalLift = (preset.lift + styleBrightnessOffset * 0.85f + shadowLift).coerceIn(-75f, 75f)
        val totalWarmth = (preset.warmth + styleWarmthOffset * 0.005f).coerceIn(-0.40f, 0.40f)

        val cm = ColorMatrix()

        val satMatrix = ColorMatrix()
        satMatrix.setSaturation(totalSat)
        cm.postConcat(satMatrix)

        if (abs(totalWarmth) > 0.001f || abs(preset.tint) > 0.001f) {
            val rScale = (1f + totalWarmth * 0.44f).coerceIn(0.65f, 1.38f)
            val gScale = (1f + totalWarmth * 0.08f + preset.tint * 0.28f).coerceIn(0.75f, 1.25f)
            val bScale = (1f - totalWarmth * 0.44f).coerceIn(0.65f, 1.38f)
            val colorBalance = ColorMatrix(
                floatArrayOf(
                    rScale, 0f, 0f, 0f, 0f,
                    0f, gScale, 0f, 0f, 0f,
                    0f, 0f, bScale, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(colorBalance)
        }

        if (abs(totalContrast - 1f) > 0.001f || abs(totalLift) > 0.05f) {
            val translate = (1f - totalContrast) * 128f + totalLift
            val toneMatrix = ColorMatrix(
                floatArrayOf(
                    totalContrast, 0f, 0f, 0f, translate,
                    0f, totalContrast, 0f, 0f, translate,
                    0f, 0f, totalContrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(toneMatrix)
        }

        return cm
    }

    private fun isPixelProLowLightDevice(): Boolean = when (activePixelLensProfile.family) {
        Pixel11DeviceFamily.PIXEL_11_PRO_XL,
        Pixel11DeviceFamily.PIXEL_11_PRO,
        Pixel11DeviceFamily.PIXEL_11,
        Pixel11DeviceFamily.PIXEL_10_PRO_XL,
        Pixel11DeviceFamily.PIXEL_10_PRO,
        Pixel11DeviceFamily.PIXEL_9_PRO_XL,
        Pixel11DeviceFamily.PIXEL_9_PRO,
        Pixel11DeviceFamily.PIXEL_8_PRO -> true
        else -> false
    }

    private fun releaseActiveVideoGlEffect() {
        isVideoGlEffectActive = false
        activeVideoGlProcessor?.release()
        activeVideoGlProcessor = null
        lastAppliedRenderMatrixValues = null
    }

    private fun syncVideoGlProcessorUniforms(processor: AppleGradeSurfaceProcessor) {
        val slot = getCurrentActiveLensColorSlot()
        val tuning = lowLightFluidityEngine.resolveTuning(
            slot = slot,
            requestedFps = if (isVideoMode) videoFps else 60,
            isPixelProProfile = isPixelProLowLightDevice()
        )
        val matrix = if (shouldApplyColorPipeline()) buildEffectiveColorMatrix() else null
        processor.updateParameters(
            colorMatrix = matrix,
            lowLightBlend = tuning.lowLightBlend,
            chromaStrength = tuning.chromaDenoiseStrength,
            blackPointAnchor = tuning.blackPointAnchor,
            hlRolloff = tuning.highlightRolloff
        )
    }

    private fun getCurrentActiveLensColorSlot(preferConfirmedHardware: Boolean = true): LensColorHarmonizer.LensSlot {
        if (isFrontCamera) return LensColorHarmonizer.LensSlot.FRONT
        if (isRearUwMacroMode()) return LensColorHarmonizer.LensSlot.ULTRAWIDE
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
        if (lensColorHarmonyMode != LensColorHarmonyMode.OFF && !selectedPhotoStyle.isMonochrome) {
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

    private fun triggerTransientLensAwbLock() {
        if (lensColorHarmonyMode == LensColorHarmonyMode.OFF || !supportsAwbLock || wbModeIndex != 0) return
        mainHandler.removeCallbacks(releaseTransientAwbLockRunnable)
        if (!isTransientAwbLockActive) {
            isTransientAwbLockActive = true
            applyCamera2ProControls()
        }
        mainHandler.postDelayed(releaseTransientAwbLockRunnable, 680L)
    }

    private fun getTargetVideoBitrateBps(isMagic: Boolean): Int {
        if (isMagic) {
            return if (magicVideoBoostEnabled) 75_000_000 else 32_000_000
        }
        return when (videoResolution) {
            VideoResolution.UHD_8K -> 100_000_000
            VideoResolution.UHD_4K -> if (videoFps >= 60) 80_000_000 else 55_000_000
            VideoResolution.FHD_1080P -> if (videoFps >= 60) 28_000_000 else 20_000_000
        }
    }

    private fun setMaxMediaQualityEnabled(enable: Boolean) {
        if (activeRecording != null) return
        if (maxMediaQualityEnabled == enable) return
        maxMediaQualityEnabled = enable
        savePreferences()
        updateSettingsPanelUi()
        applyCamera2ProControls()
        showModeBanner(
            if (enable) "Qualità Massima attiva • ISP HQ, JPEG 100 & Bitrate Cinema"
            else "Qualità Standard attiva",
            durationMs = 1900L
        )
        bindCameraUseCases(animateTransition = false)
    }

    private fun setLensColorHarmonyMode(mode: LensColorHarmonyMode) {
        if (lensColorHarmonyMode == mode) return
        lensColorHarmonyMode = mode
        if (mode == LensColorHarmonyMode.OFF) {
            lensColorHarmonizer.reset()
            isTransientAwbLockActive = false
            mainHandler.removeCallbacks(releaseTransientAwbLockRunnable)
        }
        lastAppliedColorSlot = null
        savePreferences()
        updateSettingsPanelUi()
        applyCamera2ProControls()
        applyLiveStylePreview()
        showModeBanner("Colore uniforme lenti: ${mode.label}", durationMs = 1700L)
    }

    private fun applyLiveStylePreview() {
        val isPhotoPreview = !isVideoMode && !isMagicCaptureMode && !isQuickVideoRebindSession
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
            binding.zoomMinimapView.styleColorFilter = if (effectiveMatrix != null) {
                ColorMatrixColorFilter(effectiveMatrix)
            } else {
                null
            }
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
            binding.zoomMinimapView.styleColorFilter = if (effectiveMatrix != null) {
                ColorMatrixColorFilter(effectiveMatrix)
            } else {
                null
            }
        }
        updateStylesToggleButtonUi()
    }

    private fun updateStylesToggleButtonUi() {
        val active = isStylesPanelVisible || isCustomStyleActive() || hasAnyDockManualOverride()
        binding.btnStylesToggle.setBackgroundResource(
            if (active) R.drawable.bg_circle_button_active else R.drawable.bg_circle_button
        )
        binding.ivStylesIcon.setImageResource(
            if (active) R.drawable.ic_styles_dark else R.drawable.ic_styles
        )
    }

    /** Vero mentre Impostazioni o un cursore prendono il posto dei pulsanti zoom. */
    private var zoomHiddenByPanel = false

    private fun zoomGroupVisibility(lensLocked: Boolean): Int = when {
        lensLocked -> View.GONE
        zoomHiddenByPanel -> View.INVISIBLE
        else -> View.VISIBLE
    }

    private fun syncModalPanelChrome() {
        val showBackdropScrim = isSettingsPanelVisible

        binding.panelBackdropScrim.animate().cancel()
        if (showBackdropScrim) {
            if (binding.panelBackdropScrim.visibility != View.VISIBLE) {
                binding.panelBackdropScrim.alpha = 0f
                binding.panelBackdropScrim.visibility = View.VISIBLE
            }
            binding.panelBackdropScrim.animate()
                .alpha(1f)
                .setDuration(240L)
                .setInterpolator(iosInterpolator)
                .start()
        } else if (binding.panelBackdropScrim.visibility == View.VISIBLE) {
            binding.panelBackdropScrim.animate()
                .alpha(0f)
                .setDuration(190L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (!isSettingsPanelVisible) {
                        binding.panelBackdropScrim.visibility = View.GONE
                    }
                }
                .start()
        }

        // Lo zoom resta VISIBILE quando sfogli gli Stili; si nasconde dolcemente solo quando apri Impostazioni
        // oppure quando stai regolando uno slider flottante nel mirino (comportamento Pixel Camera).
        val floatingControlVisible = isStylesPanelVisible && isPixelFloatingControlActive()
        val hideZoomForPanel = isSettingsPanelVisible || floatingControlVisible
        val chromeAlpha = if (hideZoomForPanel) 0f else 1f
        val chromeShiftY = if (hideZoomForPanel) dp(8).toFloat() else 0f
        // Trasparenti non basta: i pulsanti zoom riceverebbero i tocchi destinati al cursore che prende il loro posto
        zoomHiddenByPanel = hideZoomForPanel
        binding.zoomIntegratedGroup.animate().cancel()
        if (!hideZoomForPanel && binding.zoomIntegratedGroup.visibility == View.INVISIBLE) {
            binding.zoomIntegratedGroup.visibility = View.VISIBLE
        }
        binding.zoomIntegratedGroup.animate()
            .alpha(chromeAlpha)
            .translationY(chromeShiftY)
            .setDuration(if (hideZoomForPanel) 160L else 240L)
            .setInterpolator(iosInterpolator)
            .withEndAction {
                if (zoomHiddenByPanel && binding.zoomIntegratedGroup.visibility == View.VISIBLE) {
                    binding.zoomIntegratedGroup.visibility = View.INVISIBLE
                }
            }
            .start()
        binding.zoomIntegratedGroup.isEnabled = !hideZoomForPanel

        binding.modeBarHost.animate().cancel()
        if (isStylesPanelVisible) {
            binding.modeBarHost.animate()
                .alpha(0f)
                .setDuration(150L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (isStylesPanelVisible) binding.modeBarHost.visibility = View.INVISIBLE
                }
                .start()
        } else {
            if (binding.modeBarHost.visibility != View.VISIBLE) {
                binding.modeBarHost.alpha = 0f
                binding.modeBarHost.visibility = View.VISIBLE
            }
            binding.modeBarHost.animate()
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(iosInterpolator)
                .start()
        }

        if (binding.portraitBokehControls.visibility != View.GONE && controlsShown[binding.portraitBokehControls] != false) {
            binding.portraitBokehControls.animate().cancel()
            if (!hideZoomForPanel) binding.portraitBokehControls.visibility = View.VISIBLE
            binding.portraitBokehControls.animate()
                .alpha(chromeAlpha)
                .translationY(chromeShiftY)
                .setDuration(if (hideZoomForPanel) 160L else 240L)
                .setInterpolator(iosInterpolator)
                .withEndAction {
                    if (zoomHiddenByPanel && binding.portraitBokehControls.visibility == View.VISIBLE) {
                        binding.portraitBokehControls.visibility = View.INVISIBLE
                    }
                }
                .start()
        }
    }

    private fun isPixelFloatingControlActive(): Boolean {
        if (!isStylesPanelVisible) return false
        return if (isInStylesSubDock) {
            activeStyleTuneTab != null
        } else {
            isDockControlExpanded && selectedDockTool != DockTool.STYLES
        }
    }

    /** Gesto Indietro: con un pannello aperto chiude il pannello, non l'app. */
    private val closePanelOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                isSettingsPanelVisible -> setSettingsPanelVisible(false)
                isStylesPanelVisible -> setStylesPanelVisible(false)
                isMagicPanelVisible -> setMagicPanelVisible(false)
            }
        }
    }

    private fun syncBackGesture() {
        closePanelOnBack.isEnabled = isSettingsPanelVisible || isStylesPanelVisible || isMagicPanelVisible
    }

    private fun setStylesPanelVisible(visible: Boolean) {
        if (isStylesPanelVisible == visible) return
        isStylesPanelVisible = visible
        syncBackGesture()
        updateStylesToggleButtonUi()

        // Micro-animazione icona secchiello sincronizzata a 340ms con la rotazione dell'ingranaggio Impostazioni
        binding.ivStylesIcon.animate().cancel()
        binding.ivStylesIcon.animate()
            .rotation(if (visible) -20f else 0f)
            .scaleX(if (visible) 1.06f else 1f)
            .scaleY(if (visible) 1.06f else 1f)
            .setDuration(340L)
            .setInterpolator(iosSpringTactile)
            .start()

        if (visible) {
            if (isShareDockVisible) setQuickShareDockVisible(false)
            if (isZoomWheelVisible) setZoomWheelVisible(false)
            if (isSettingsPanelVisible) setSettingsPanelVisible(false)
            if (isMagicPanelVisible) setMagicPanelVisible(false)
            if (isProPanelVisible) {
                isProPanelVisible = false
                binding.proPanel.visibility = View.GONE
                updatePhotoModeButtonsUi()
                updateVideoSubModeButtonsUi()
            }
            isInStylesSubDock = true
            activeStyleTuneTab = null
            isDockControlExpanded = false
            isStylesPresetStripOpen = false
            selectedDockTool = DockTool.STYLES

            updateStylesPanelUi()
            syncModalPanelChrome()

            // Dissolvenza + micro-scala simultanea del selettore Foto/Video dentro lo slot fisso 88dp (ZERO salto di layout!)
            if (!isLandscapeUi) {
                binding.primaryControlsTray.animate().cancel()
                binding.primaryControlsTray.animate()
                    .alpha(0f)
                    .scaleX(0.92f)
                    .scaleY(0.92f)
                    .translationY(-dp(6).toFloat())
                    .setDuration(160L)
                    .setInterpolator(iosExitInterpolator)
                    .withEndAction {
                        if (isStylesPanelVisible && !isLandscapeUi) {
                            binding.primaryControlsTray.visibility = View.INVISIBLE
                            binding.primaryControlsTray.scaleX = 1f
                            binding.primaryControlsTray.scaleY = 1f
                            binding.primaryControlsTray.translationY = 0f
                        }
                    }
                    .start()
            }

            // IDENTICA animazione a molla elastica delle Impostazioni (340ms, scale 0.90 -> 1.0, salita 12dp -> 0)
            binding.stylesPanelInclude.root.apply {
                animate().cancel()
                alpha = 0f
                translationY = dp(12).toFloat()
                scaleX = 0.90f
                scaleY = 0.90f
                visibility = View.VISIBLE
                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(340L)
                    .setInterpolator(panelSpringInterpolator)
                    .start()
            }
            // Ingresso sfalsato (+45ms) delle icone interne, speculare allo ScrollView di Impostazioni
            binding.stylesPanelInclude.dockRowsHost.apply {
                animate().cancel()
                alpha = 0f
                translationY = dp(12).toFloat()
                scaleX = 0.96f
                scaleY = 0.96f
                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(45L)
                    .setDuration(260L)
                    .setInterpolator(panelSpringInterpolator)
                    .start()
            }

            // Overlay mirino (pillola superiore stile + frecce laterali) con lo stesso rimbalzo elastico
            binding.pixelStylesOverlay.root.apply {
                animate().cancel()
                alpha = 1f
                visibility = View.VISIBLE
            }
            binding.pixelStylesOverlay.pixelStyleTopBar.apply {
                animate().cancel()
                alpha = 0f
                translationY = -dp(10).toFloat()
                scaleX = 0.88f
                scaleY = 0.88f
                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(340L)
                    .setInterpolator(panelSpringInterpolator)
                    .start()
            }
            binding.pixelStylesOverlay.btnStylePrevArrow.apply {
                animate().cancel()
                alpha = 0f
                translationX = -dp(12).toFloat()
                scaleX = 0.86f
                scaleY = 0.86f
                animate()
                    .alpha(1f)
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(320L)
                    .setInterpolator(panelSpringInterpolator)
                    .start()
            }
            binding.pixelStylesOverlay.btnStyleNextArrow.apply {
                animate().cancel()
                alpha = 0f
                translationX = dp(12).toFloat()
                scaleX = 0.86f
                scaleY = 0.86f
                animate()
                    .alpha(1f)
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(320L)
                    .setInterpolator(panelSpringInterpolator)
                    .start()
            }
        } else {
            isStylesPresetStripOpen = false
            activeStyleTuneTab = null
            isDockControlExpanded = false
            syncModalPanelChrome()

            binding.pixelStylesOverlay.pixelStyleTopBar.animate().cancel()
            binding.pixelStylesOverlay.pixelStyleTopBar.animate()
                .alpha(0f)
                .translationY(-dp(8).toFloat())
                .scaleX(0.92f)
                .scaleY(0.92f)
                .setDuration(190L)
                .setInterpolator(iosExitInterpolator)
                .start()
            binding.pixelStylesOverlay.btnStylePrevArrow.animate().cancel()
            binding.pixelStylesOverlay.btnStylePrevArrow.animate()
                .alpha(0f)
                .translationX(-dp(10).toFloat())
                .scaleX(0.90f)
                .scaleY(0.90f)
                .setDuration(190L)
                .setInterpolator(iosExitInterpolator)
                .start()
            binding.pixelStylesOverlay.btnStyleNextArrow.animate().cancel()
            binding.pixelStylesOverlay.btnStyleNextArrow.animate()
                .alpha(0f)
                .translationX(dp(10).toFloat())
                .scaleX(0.90f)
                .scaleY(0.90f)
                .setDuration(190L)
                .setInterpolator(iosExitInterpolator)
                .start()

            binding.pixelStylesOverlay.root.animate().cancel()
            binding.pixelStylesOverlay.root.animate()
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (!isStylesPanelVisible) {
                        binding.pixelStylesOverlay.root.visibility = View.GONE
                        binding.pixelStylesOverlay.pixelStyleTopBar.apply {
                            alpha = 1f; translationY = 0f; scaleX = 1f; scaleY = 1f
                        }
                        binding.pixelStylesOverlay.btnStylePrevArrow.apply {
                            alpha = 1f; translationX = 0f; scaleX = 1f; scaleY = 1f
                        }
                        binding.pixelStylesOverlay.btnStyleNextArrow.apply {
                            alpha = 1f; translationX = 0f; scaleX = 1f; scaleY = 1f
                        }
                    }
                }
                .start()

            // Uscita Stili identica a Impostazioni (210ms, scale -> 0.92, discesa 10dp)
            binding.stylesPanelInclude.dockRowsHost.animate().cancel()
            binding.stylesPanelInclude.root.animate().cancel()
            binding.stylesPanelInclude.root.animate()
                .alpha(0f)
                .translationY(dp(10).toFloat())
                .scaleX(0.92f)
                .scaleY(0.92f)
                .setDuration(210L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (!isStylesPanelVisible) {
                        binding.stylesPanelInclude.root.visibility = View.GONE
                        binding.stylesPanelInclude.root.scaleX = 1f
                        binding.stylesPanelInclude.root.scaleY = 1f
                        binding.stylesPanelInclude.root.translationY = 0f
                        binding.stylesPanelInclude.dockRowsHost.apply {
                            alpha = 1f; scaleX = 1f; scaleY = 1f; translationY = 0f
                        }
                    }
                }
                .start()

            // Ritorno elastico simultaneo del selettore Foto/Video dentro lo slot fisso 88dp (zero buco nero!)
            if (!isLandscapeUi) {
                binding.primaryControlsTray.apply {
                    animate().cancel()
                    alpha = 0f
                    scaleX = 0.90f
                    scaleY = 0.90f
                    translationY = dp(8).toFloat()
                    visibility = View.VISIBLE
                    animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .setStartDelay(45L)
                        .setDuration(300L)
                        .setInterpolator(panelSpringInterpolator)
                        .start()
                }
            }
        }
    }

    private fun switchStylesDockLevel(enterStylesSubDock: Boolean, animate: Boolean) {
        if (isInStylesSubDock == enterStylesSubDock) return
        isInStylesSubDock = enterStylesSubDock
        isStylesPresetStripOpen = false
        if (enterStylesSubDock) {
            selectedDockTool = DockTool.STYLES
            isDockControlExpanded = false
            activeStyleTuneTab = null
        } else {
            activeStyleTuneTab = null
            isDockControlExpanded = false
        }
        updateStylesPanelUi()
        syncModalPanelChrome()
        if (animate) {
            val incoming = if (enterStylesSubDock) {
                binding.stylesPanelInclude.stylesSubDockScroll
            } else {
                binding.stylesPanelInclude.stylesDockScroll
            }
            val startShift = if (enterStylesSubDock) dp(24).toFloat() else -dp(24).toFloat()
            incoming.animate().cancel()
            incoming.alpha = 0f
            incoming.translationX = startShift
            incoming.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(230L)
                .setInterpolator(iosInterpolator)
                .start()
        }
    }

    private fun scrollActiveStylePresetIntoView(immediate: Boolean = false) {
        val strip = binding.pixelStylesOverlay.stylesPresetScroll
        if (strip.visibility != View.VISIBLE) return
        val activePill = when (selectedPhotoStyle) {
            PhotoStyle.ORIGINAL -> binding.pixelStylesOverlay.btnStyleOriginal
            PhotoStyle.VIVID -> binding.pixelStylesOverlay.btnStyleVivid
            PhotoStyle.WARM -> binding.pixelStylesOverlay.btnStyleWarm
            PhotoStyle.COOL -> binding.pixelStylesOverlay.btnStyleCool
            PhotoStyle.CONTRAST -> binding.pixelStylesOverlay.btnStyleContrast
            PhotoStyle.CINEMA -> binding.pixelStylesOverlay.btnStyleCinema
            PhotoStyle.FILM -> binding.pixelStylesOverlay.btnStyleFilm
            PhotoStyle.BW -> binding.pixelStylesOverlay.btnStyleBw
            PhotoStyle.BW_DRAMATIC -> binding.pixelStylesOverlay.btnStyleBwDramatic
        }
        strip.post {
            val content = strip.getChildAt(0) ?: return@post
            val viewportWidth = strip.width - strip.paddingLeft - strip.paddingRight
            if (viewportWidth <= 0 || activePill.width <= 0) return@post
            val maxScroll = (content.width - viewportWidth).coerceAtLeast(0)
            val targetX = ((activePill.left + activePill.width / 2) - (viewportWidth / 2))
                .coerceIn(0, maxScroll)
            if (immediate) strip.scrollTo(targetX, 0) else strip.smoothScrollTo(targetX, 0)
        }
    }

    private fun toggleStylesPresetStrip(open: Boolean) {
        isStylesPresetStripOpen = open
        val strip = binding.pixelStylesOverlay.stylesPresetScroll
        strip.animate().cancel()
        if (open) {
            strip.alpha = 0f
            strip.translationY = -dp(8).toFloat()
            strip.visibility = View.VISIBLE
            scrollActiveStylePresetIntoView(immediate = true)
            strip.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(panelSpringInterpolator)
                .start()
        } else {
            strip.animate()
                .alpha(0f)
                .translationY(-dp(6).toFloat())
                .setDuration(150L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (!isStylesPresetStripOpen) {
                        strip.visibility = View.GONE
                        strip.translationY = 0f
                    }
                }
                .start()
        }
        updatePixelStyleTopBarUi(syncPresetStripVisibility = false)
    }

    private fun stepPhotoStyleCarousel(delta: Int) {
        val all = PhotoStyle.values()
        val curIdx = all.indexOf(selectedPhotoStyle).coerceAtLeast(0)
        val nextIdx = (curIdx + delta + all.size) % all.size
        applyPhotoStyleWithPixelAnimation(all[nextIdx], direction = if (delta >= 0) 1 else -1)
    }

    private fun selectPhotoStyle(style: PhotoStyle, view: View) {
        haptics.click(view)
        pulseTapAnimation(view)
        val all = PhotoStyle.values()
        val curIdx = all.indexOf(selectedPhotoStyle)
        val nextIdx = all.indexOf(style)
        val dir = if (nextIdx >= curIdx) 1 else -1
        applyPhotoStyleWithPixelAnimation(style, direction = dir)
    }

    private fun applyPhotoStyleWithPixelAnimation(style: PhotoStyle, direction: Int) {
        val changed = (style != selectedPhotoStyle)
        val monoChanged = (selectedPhotoStyle.isMonochrome != style.isMonochrome)

        if (changed) {
            val snap = captureFastPreviewSnapshot()
            val swipeView = binding.pixelStylesOverlay.ivStyleSwipeSnapshot
            val cardW = binding.viewfinderCard.width.coerceAtLeast(dp(260)).toFloat()
            if (snap != null) {
                swipeView.animate().cancel()
                swipeView.setImageBitmap(snap)
                swipeView.alpha = 1f
                swipeView.scaleX = 1f
                swipeView.scaleY = 1f
                swipeView.translationX = 0f
                swipeView.visibility = View.VISIBLE
                swipeView.animate()
                    .translationX(-direction * cardW * 0.36f)
                    .scaleX(0.94f)
                    .scaleY(0.94f)
                    .alpha(0f)
                    .setDuration(270L)
                    .setInterpolator(iosInterpolator)
                    .withEndAction {
                        swipeView.visibility = View.GONE
                        swipeView.setImageDrawable(null)
                        swipeView.translationX = 0f
                        swipeView.scaleX = 1f
                        swipeView.scaleY = 1f
                    }
                    .start()
            }
            binding.previewView.animate().cancel()
            binding.previewView.translationX = direction * dp(32).toFloat()
            binding.previewView.alpha = 0.72f
            binding.previewView.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(270L)
                .setInterpolator(iosInterpolator)
                .start()
        }

        selectedPhotoStyle = style
        if (style == PhotoStyle.ORIGINAL) {
            styleBrightnessOffset = 0
            styleContrastOffset = 0
            styleSaturationOffset = 0
            styleWarmthOffset = 0
        }
        savePreferences()
        updateStylesPanelUi()
        if (isStylesPresetStripOpen) {
            scrollActiveStylePresetIntoView(immediate = false)
        }
        applyLiveStylePreview()
        if (monoChanged) {
            applyCamera2ProControls()
        }

        binding.pixelStylesOverlay.tvPixelStyleActivePill.apply {
            animate().cancel()
            scaleX = 0.88f
            scaleY = 0.88f
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(230L)
                .setInterpolator(iosSpringTactile)
                .start()
        }
    }

    private fun resetPhotoStyles() {
        val wasMono = selectedPhotoStyle.isMonochrome
        selectedPhotoStyle = PhotoStyle.ORIGINAL
        styleBrightnessOffset = 0
        styleContrastOffset = 0
        styleSaturationOffset = 0
        styleWarmthOffset = 0
        activeStyleTuneTab = null
        savePreferences()
        updateStylesPanelUi()
        syncModalPanelChrome()
        applyLiveStylePreview()
        if (wasMono) {
            applyCamera2ProControls()
        }
        showModeBanner("Stili ripristinati su Originale", durationMs = 1500L)
    }

    private fun selectStyleSubTab(tab: StyleTab, view: View) {
        haptics.click(view)
        pulseTapAnimation(view)
        if (tab == StyleTab.SATURATION && selectedPhotoStyle.isMonochrome) {
            showModeBanner("Colore disattivato in Bianco e Nero", durationMs = 1300L)
            return
        }
        val wasActive = (activeStyleTuneTab == tab)
        activeStyleTuneTab = if (wasActive) null else tab
        selectedStyleTab = tab
        if (activeStyleTuneTab != null) {
            isStylesPresetStripOpen = false
        }
        updateStylesPanelUi()
        syncModalPanelChrome()
        if (activeStyleTuneTab != null) {
            animatePixelFloatingControlIn()
        }
    }

    private fun animatePixelFloatingControlIn() {
        binding.pixelStylesOverlay.pixelFloatingControlBox.apply {
            animate().cancel()
            alpha = 0f
            translationY = dp(12).toFloat()
            visibility = View.VISIBLE
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(210L)
                .setInterpolator(iosInterpolator)
                .start()
        }
    }

    private fun formatSignedStyleOffset(value: Int): String = when {
        value > 0 -> "+$value"
        else -> value.toString()
    }

    private fun getCurrentStyleTabOffset(): Int = when (selectedStyleTab) {
        StyleTab.BRIGHTNESS -> styleBrightnessOffset
        StyleTab.CONTRAST -> styleContrastOffset
        StyleTab.SATURATION -> styleSaturationOffset
        StyleTab.WARMTH -> styleWarmthOffset
    }

    private fun applyStyleSeekBarProgress(progress: Int) {
        val offset = (progress - 50).coerceIn(-50, 50)
        when (selectedStyleTab) {
            StyleTab.BRIGHTNESS -> styleBrightnessOffset = offset
            StyleTab.CONTRAST -> styleContrastOffset = offset
            StyleTab.SATURATION -> styleSaturationOffset = offset
            StyleTab.WARMTH -> styleWarmthOffset = offset
        }
        binding.pixelStylesOverlay.btnPixelFloatValue.text = "${selectedStyleTab.label} ${formatSignedStyleOffset(offset)}"
        updateDockTilesUi()
        updateStylesToggleButtonUi()
        applyLiveStylePreview()
    }

    private fun syncStyleSeekBar() {
        val offset = getCurrentStyleTabOffset()
        binding.pixelStylesOverlay.dockParamSeekBar.max = 100
        binding.pixelStylesOverlay.dockParamSeekBar.progress = (offset + 50).coerceIn(0, 100)
        val disabledSat = selectedStyleTab == StyleTab.SATURATION && selectedPhotoStyle.isMonochrome
        binding.pixelStylesOverlay.dockParamSeekBar.isEnabled = !disabledSat
        binding.pixelStylesOverlay.dockParamSeekBar.alpha = if (disabledSat) 0.35f else 1.0f
        binding.pixelStylesOverlay.btnPixelFloatValue.text = if (disabledSat) {
            "Colore: B&N"
        } else {
            "${selectedStyleTab.label} ${formatSignedStyleOffset(offset)}"
        }
    }

    private fun nudgePixelFloatingSlider(stepDir: Int) {
        val sb = binding.pixelStylesOverlay.dockParamSeekBar
        if (!sb.isEnabled) return
        val delta = if (isInStylesSubDock && activeStyleTuneTab != null) {
            stepDir * 4
        } else {
            when (selectedDockTool) {
                DockTool.WB, DockTool.EXPOSURE, DockTool.SHUTTER -> stepDir
                else -> stepDir * 4
            }
        }
        val next = (sb.progress + delta).coerceIn(0, sb.max)
        sb.progress = next
        if (isInStylesSubDock && activeStyleTuneTab != null) {
            applyStyleSeekBarProgress(next)
            savePreferences()
        } else {
            applyDockSliderProgress(next)
            if (selectedDockTool == DockTool.SHADOWS) savePreferences()
        }
    }

    private fun resetActivePixelFloatingControl() {
        if (isInStylesSubDock && activeStyleTuneTab != null) {
            when (activeStyleTuneTab) {
                StyleTab.BRIGHTNESS -> styleBrightnessOffset = 0
                StyleTab.CONTRAST -> styleContrastOffset = 0
                StyleTab.SATURATION -> styleSaturationOffset = 0
                StyleTab.WARMTH -> styleWarmthOffset = 0
                null -> {}
            }
            savePreferences()
            applyLiveStylePreview()
            updateStylesPanelUi()
            return
        }
        resetActiveDockSliderTool()
    }

    private fun selectDockTool(tool: DockTool, view: View) {
        haptics.click(view)
        pulseTapAnimation(view)
        if (tool == DockTool.STYLES) {
            switchStylesDockLevel(enterStylesSubDock = true, animate = true)
            return
        }
        val wasExpanded = isDockControlExpanded
        val changedTool = selectedDockTool != tool
        if (selectedDockTool == tool && isDockControlExpanded) {
            isDockControlExpanded = false
        } else {
            selectedDockTool = tool
            isDockControlExpanded = true
        }
        updateStylesPanelUi()
        syncModalPanelChrome()
        if (isDockControlExpanded && (changedTool || !wasExpanded)) {
            animatePixelFloatingControlIn()
        }
    }

    private fun setDockNightSightMode(mode: NightSightQuickMode, view: View) {
        haptics.click(view)
        pulseTapAnimation(view)
        if (mode == NightSightQuickMode.ON && isFrontCamera && !isVideoMode) return
        nightSightQuickMode = mode
        if (!isVideoMode) {
            val targetPhotoMode = when (mode) {
                NightSightQuickMode.ON -> PhotoMode.NIGHT
                NightSightQuickMode.AUTO, NightSightQuickMode.OFF ->
                    if (currentPhotoMode == PhotoMode.NIGHT) PhotoMode.STANDARD else currentPhotoMode
            }
            val prevExt = activeExtensionMode
            val modeChanged = targetPhotoMode != currentPhotoMode
            if (modeChanged) {
                currentPhotoMode = targetPhotoMode
            }
            val nextExt = resolveExtensionForCurrentPhotoMode()
            if (nextExt != prevExt) {
                bindCameraUseCases(animateTransition = true)
            } else if (modeChanged) {
                applyCamera2ProControls()
            }
            if (modeChanged) {
                updatePhotoModeButtonsUi()
                updateQualityButtonUi()
            }
            val banner = when (mode) {
                NightSightQuickMode.ON -> "Foto Notturna attiva • Tieni fermo durante lo scatto"
                NightSightQuickMode.AUTO -> "Foto Notturna: Auto"
                NightSightQuickMode.OFF -> "Foto Notturna disattivata"
            }
            showModeBanner(banner, durationMs = 1500L)
        } else if (activeRecording == null) {
            val targetSub = when (mode) {
                NightSightQuickMode.ON -> VideoSubMode.NIGHT
                NightSightQuickMode.AUTO, NightSightQuickMode.OFF ->
                    if (currentVideoSubMode == VideoSubMode.NIGHT) VideoSubMode.STANDARD else currentVideoSubMode
            }
            if (targetSub != currentVideoSubMode) {
                val wasNight = currentVideoSubMode == VideoSubMode.NIGHT
                currentVideoSubMode = targetSub
                updateVideoSubModeButtonsUi()
                updateNightVideoControlsUi()
                if (wasNight != (targetSub == VideoSubMode.NIGHT)) {
                    bindCameraUseCases(animateTransition = true)
                } else {
                    applyCamera2ProControls()
                }
            }
        }
        updateStylesPanelUi()
    }

    private fun resetActiveDockSliderTool() {
        when (selectedDockTool) {
            DockTool.SHADOWS -> {
                styleShadowsOffset = 0
                savePreferences()
                applyLiveStylePreview()
            }
            DockTool.EXPOSURE -> {
                evCompensation = 0
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
            }
            DockTool.WB -> {
                wbModeIndex = 0
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
            }
            DockTool.FOCUS -> {
                manualFocusDist = null
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
            }
            DockTool.SHUTTER -> {
                manualShutterNs = null
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
            }
            DockTool.ISO -> {
                manualIso = null
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
            }
            else -> {}
        }
        updateStylesPanelUi()
    }

    private fun resetAllStylesAndDockControls() {
        val wasMono = selectedPhotoStyle.isMonochrome
        selectedPhotoStyle = PhotoStyle.ORIGINAL
        styleBrightnessOffset = 0
        styleShadowsOffset = 0
        styleContrastOffset = 0
        styleSaturationOffset = 0
        styleWarmthOffset = 0
        activeStyleTuneTab = null
        isDockControlExpanded = false
        nightSightQuickMode = NightSightQuickMode.AUTO
        manualIso = null
        manualShutterNs = null
        manualFocusDist = null
        evCompensation = 0
        wbModeIndex = 0
        val needRebindNight = if (!isVideoMode && currentPhotoMode == PhotoMode.NIGHT) {
            val prevExt = activeExtensionMode
            currentPhotoMode = PhotoMode.STANDARD
            updatePhotoModeButtonsUi()
            resolveExtensionForCurrentPhotoMode() != prevExt
        } else if (isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT && activeRecording == null) {
            currentVideoSubMode = VideoSubMode.STANDARD
            updateVideoSubModeButtonsUi()
            updateNightVideoControlsUi()
            true
        } else {
            resolveExtensionForCurrentPhotoMode() != activeExtensionMode
        }
        savePreferences()
        updateProTabLabels()
        syncSeekBarToCurrentTab()
        applyLiveStylePreview()
        if (needRebindNight) {
            bindCameraUseCases(animateTransition = true)
        } else if (wasMono || true) {
            applyCamera2ProControls()
        }
        updateSettingsPanelUi()
        updateStylesPanelUi()
        syncModalPanelChrome()
        showModeBanner("Stili e controlli reimpostati su Auto", durationMs = 1600L)
    }

    private fun applyDockSliderProgress(progress: Int) {
        when (selectedDockTool) {
            DockTool.SHADOWS -> {
                styleShadowsOffset = (progress - 50).coerceIn(-50, 50)
                binding.pixelStylesOverlay.btnPixelFloatValue.text = "Ombre ${formatSignedStyleOffset(styleShadowsOffset)}"
                applyLiveStylePreview()
                updateDockTilesUi()
            }
            DockTool.EXPOSURE -> {
                evCompensation = (evRange.lower + progress).coerceIn(evRange.lower, evRange.upper)
                binding.pixelStylesOverlay.btnPixelFloatValue.text = String.format(Locale.US, "%+.1f EV", evCompensation * evStep)
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
                updateDockTilesUi()
                updateStylesToggleButtonUi()
            }
            DockTool.WB -> {
                wbModeIndex = progress.coerceIn(0, wbModes.lastIndex)
                binding.pixelStylesOverlay.btnPixelFloatValue.text = wbModes[wbModeIndex].first
                updateDockWbChipsUi()
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
                updateDockTilesUi()
                updateStylesToggleButtonUi()
            }
            DockTool.FOCUS -> {
                if (progress == 0 || minFocusDistance <= 0f) {
                    manualFocusDist = null
                    binding.pixelStylesOverlay.btnPixelFloatValue.text = "Fuoco Auto"
                } else {
                    val ratio = (progress - 1) / 99f
                    manualFocusDist = ratio * minFocusDistance
                    val label = if (manualFocusDist!! <= 0.05f) "Infinito" else String.format(Locale.US, "%.2f D", manualFocusDist!!)
                    binding.pixelStylesOverlay.btnPixelFloatValue.text = label
                }
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
                updateDockTilesUi()
                updateStylesToggleButtonUi()
            }
            DockTool.SHUTTER -> {
                val validShutters = getValidShutterValues()
                manualShutterNs = if (progress == 0 || validShutters.isEmpty() || manualExposureMissing()) {
                    null
                } else {
                    validShutters[(progress - 1).coerceIn(0, validShutters.lastIndex)]
                }
                binding.pixelStylesOverlay.btnPixelFloatValue.text = manualShutterNs?.let { formatShutter(it) }
                    ?: if (manualExposureMissing()) "Tempo solo Auto qui" else "Tempo Auto"
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
                updateDockTilesUi()
                updateStylesToggleButtonUi()
            }
            DockTool.ISO -> {
                manualIso = if (progress == 0 || manualExposureMissing()) {
                    null
                } else {
                    val ratio = (progress - 1) / 99f
                    val curved = ratio * ratio
                    val rawVal = isoRange.lower + ((isoRange.upper - isoRange.lower) * curved).roundToInt()
                    ((rawVal + 25) / 50 * 50).coerceIn(isoRange.lower, isoRange.upper)
                }
                binding.pixelStylesOverlay.btnPixelFloatValue.text = manualIso?.let { "ISO $it" }
                    ?: if (manualExposureMissing()) "ISO solo Auto qui" else "ISO Auto"
                updateProTabLabels()
                syncSeekBarToCurrentTab()
                applyCamera2ProControls()
                updateDockTilesUi()
                updateStylesToggleButtonUi()
            }
            else -> {}
        }
    }

    private fun updateDockWbChipsUi() {
        val btns = listOf(
            binding.pixelStylesOverlay.btnDockWb0,
            binding.pixelStylesOverlay.btnDockWb1,
            binding.pixelStylesOverlay.btnDockWb2,
            binding.pixelStylesOverlay.btnDockWb3,
            binding.pixelStylesOverlay.btnDockWb4,
            binding.pixelStylesOverlay.btnDockWb5
        )
        btns.forEachIndexed { idx, tv ->
            setPillStyle(tv, wbModeIndex == idx)
        }
    }

    private fun syncDockSliderUi() {
        binding.pixelStylesOverlay.dockWbChipsScroll.visibility = if (!isInStylesSubDock && selectedDockTool == DockTool.WB) View.VISIBLE else View.GONE
        binding.pixelStylesOverlay.dockParamSeekBar.isEnabled = true
        binding.pixelStylesOverlay.dockParamSeekBar.alpha = 1.0f

        when (selectedDockTool) {
            DockTool.SHADOWS -> {
                binding.pixelStylesOverlay.dockParamSeekBar.max = 100
                binding.pixelStylesOverlay.dockParamSeekBar.progress = (styleShadowsOffset + 50).coerceIn(0, 100)
                binding.pixelStylesOverlay.btnPixelFloatValue.text = "Ombre ${formatSignedStyleOffset(styleShadowsOffset)}"
            }
            DockTool.EXPOSURE -> {
                val span = (evRange.upper - evRange.lower).coerceAtLeast(1)
                binding.pixelStylesOverlay.dockParamSeekBar.max = span
                binding.pixelStylesOverlay.dockParamSeekBar.progress = (evCompensation - evRange.lower).coerceIn(0, span)
                binding.pixelStylesOverlay.btnPixelFloatValue.text = String.format(Locale.US, "%+.1f EV", evCompensation * evStep)
            }
            DockTool.WB -> {
                binding.pixelStylesOverlay.dockParamSeekBar.max = wbModes.lastIndex
                binding.pixelStylesOverlay.dockParamSeekBar.progress = wbModeIndex.coerceIn(0, wbModes.lastIndex)
                binding.pixelStylesOverlay.btnPixelFloatValue.text = wbModes[wbModeIndex].first
                updateDockWbChipsUi()
            }
            DockTool.FOCUS -> {
                binding.pixelStylesOverlay.dockParamSeekBar.max = 100
                val progress = if (manualFocusDist == null || minFocusDistance <= 0f) {
                    0
                } else {
                    (1 + ((manualFocusDist!! / minFocusDistance).coerceIn(0f, 1f) * 99f).roundToInt()).coerceIn(1, 100)
                }
                binding.pixelStylesOverlay.dockParamSeekBar.progress = progress
                val focusText = when {
                    manualFocusDist == null -> "Fuoco Auto"
                    manualFocusDist!! <= 0.05f -> "Infinito"
                    else -> String.format(Locale.US, "%.2f D", manualFocusDist!!)
                }
                binding.pixelStylesOverlay.btnPixelFloatValue.text = focusText
                if (minFocusDistance <= 0f) {
                    binding.pixelStylesOverlay.dockParamSeekBar.isEnabled = false
                    binding.pixelStylesOverlay.dockParamSeekBar.alpha = 0.38f
                }
            }
            DockTool.SHUTTER -> {
                val validShutters = getValidShutterValues()
                binding.pixelStylesOverlay.dockParamSeekBar.max = validShutters.size
                val idx = if (manualShutterNs == null) 0 else {
                    val closest = validShutters.indices.minByOrNull { abs(validShutters[it] - manualShutterNs!!) } ?: 0
                    closest + 1
                }
                binding.pixelStylesOverlay.dockParamSeekBar.progress = idx
                binding.pixelStylesOverlay.btnPixelFloatValue.text = manualShutterNs?.let { formatShutter(it) } ?: "Tempo Auto"
            }
            DockTool.ISO -> {
                binding.pixelStylesOverlay.dockParamSeekBar.max = 100
                val progress = if (manualIso == null) {
                    0
                } else {
                    val norm = ((manualIso!! - isoRange.lower).toFloat() / (isoRange.upper - isoRange.lower).coerceAtLeast(1)).coerceIn(0f, 1f)
                    (1 + (sqrt(norm) * 99f).roundToInt()).coerceIn(1, 100)
                }
                binding.pixelStylesOverlay.dockParamSeekBar.progress = progress
                binding.pixelStylesOverlay.btnPixelFloatValue.text = manualIso?.let { "ISO $it" } ?: "ISO Auto"
            }
            else -> {}
        }
    }

    private fun styleDockTile(tile: View, icon: ImageView, selected: Boolean, modified: Boolean, isStylesTile: Boolean = false) {
        val darkTint = ContextCompat.getColor(this, R.color.ink_dark)
        val whiteTint = ContextCompat.getColor(this, R.color.white)
        when {
            selected -> {
                tile.setBackgroundResource(R.drawable.bg_dock_tile_active)
                icon.setColorFilter(darkTint)
            }
            isStylesTile -> {
                tile.setBackgroundResource(if (modified) R.drawable.bg_dock_tile_modified else R.drawable.bg_dock_tile_styles)
                icon.setColorFilter(whiteTint)
            }
            modified -> {
                tile.setBackgroundResource(R.drawable.bg_dock_tile_modified)
                icon.setColorFilter(whiteTint)
            }
            else -> {
                tile.setBackgroundResource(R.drawable.bg_dock_tile)
                icon.setColorFilter(whiteTint)
            }
        }
    }

    private fun updatePixelStyleTopBarUi(syncPresetStripVisibility: Boolean = true) {
        val showTopAndArrows = isStylesPanelVisible && isInStylesSubDock
        binding.pixelStylesOverlay.pixelStyleTopBar.visibility = if (showTopAndArrows) View.VISIBLE else View.GONE
        binding.pixelStylesOverlay.btnStylePrevArrow.visibility = if (showTopAndArrows) View.VISIBLE else View.GONE
        binding.pixelStylesOverlay.btnStyleNextArrow.visibility = if (showTopAndArrows) View.VISIBLE else View.GONE
        binding.pixelStylesOverlay.tvPixelStyleSubtitleBadge.visibility = if (selectedPhotoStyle == PhotoStyle.ORIGINAL) View.VISIBLE else View.GONE
        val arrowGlyph = if (isStylesPresetStripOpen) "⌃" else "⌄"
        binding.pixelStylesOverlay.tvPixelStyleActivePill.text = "${selectedPhotoStyle.label} $arrowGlyph"
        if (syncPresetStripVisibility || !showTopAndArrows) {
            binding.pixelStylesOverlay.stylesPresetScroll.visibility = if (showTopAndArrows && isStylesPresetStripOpen) View.VISIBLE else View.GONE
        }
    }

    private fun updateDockTilesUi() {
        val isNightModeNow = (!isVideoMode && currentPhotoMode == PhotoMode.NIGHT) ||
            (isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT)
        val effectiveNight = if (isNightModeNow) NightSightQuickMode.ON else nightSightQuickMode

        // Livello 1: Sotto-barra STILI
        binding.stylesPanelInclude.tvDockActiveStyleName.text = selectedPhotoStyle.label
        styleDockTile(
            binding.stylesPanelInclude.dockTileSubBack,
            binding.stylesPanelInclude.ivDockSubBack,
            selected = false,
            modified = false
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileSubPreset,
            binding.stylesPanelInclude.ivDockSubPreset,
            selected = activeStyleTuneTab == null,
            modified = selectedPhotoStyle != PhotoStyle.ORIGINAL,
            isStylesTile = true
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileSubBrightness,
            binding.stylesPanelInclude.ivDockSubBrightness,
            selected = activeStyleTuneTab == StyleTab.BRIGHTNESS,
            modified = styleBrightnessOffset != 0
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileSubContrast,
            binding.stylesPanelInclude.ivDockSubContrast,
            selected = activeStyleTuneTab == StyleTab.CONTRAST,
            modified = styleContrastOffset != 0
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileSubSaturation,
            binding.stylesPanelInclude.ivDockSubSaturation,
            selected = activeStyleTuneTab == StyleTab.SATURATION,
            modified = !selectedPhotoStyle.isMonochrome && styleSaturationOffset != 0
        )
        binding.stylesPanelInclude.dockSubSaturation.alpha = if (selectedPhotoStyle.isMonochrome) 0.42f else 1.0f
        styleDockTile(
            binding.stylesPanelInclude.dockTileSubWarmth,
            binding.stylesPanelInclude.ivDockSubWarmth,
            selected = activeStyleTuneTab == StyleTab.WARMTH,
            modified = styleWarmthOffset != 0
        )
        binding.stylesPanelInclude.dockSubReset.alpha = if (isCustomStyleActive()) 1.0f else 0.45f

        // Livello 2: Barra Controlli Rapidi Pro
        binding.stylesPanelInclude.ivDockNight.setImageResource(
            when (effectiveNight) {
                NightSightQuickMode.ON -> R.drawable.ic_dock_night_on
                NightSightQuickMode.OFF -> R.drawable.ic_dock_night_off
                NightSightQuickMode.AUTO -> R.drawable.ic_dock_night_auto
            }
        )
        val stylesModified = isCustomStyleActive()
        styleDockTile(
            binding.stylesPanelInclude.dockTileStyles,
            binding.stylesPanelInclude.ivDockStyles,
            selected = false,
            modified = stylesModified,
            isStylesTile = true
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileNight,
            binding.stylesPanelInclude.ivDockNight,
            selected = (isDockControlExpanded && selectedDockTool == DockTool.NIGHT_SIGHT) || effectiveNight == NightSightQuickMode.ON,
            modified = effectiveNight == NightSightQuickMode.OFF
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileShadows,
            binding.stylesPanelInclude.ivDockShadows,
            selected = isDockControlExpanded && selectedDockTool == DockTool.SHADOWS,
            modified = styleShadowsOffset != 0
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileExposure,
            binding.stylesPanelInclude.ivDockExposure,
            selected = isDockControlExpanded && selectedDockTool == DockTool.EXPOSURE,
            modified = evCompensation != 0
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileWb,
            binding.stylesPanelInclude.ivDockWb,
            selected = isDockControlExpanded && selectedDockTool == DockTool.WB,
            modified = wbModeIndex != 0
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileFocus,
            binding.stylesPanelInclude.ivDockFocus,
            selected = isDockControlExpanded && selectedDockTool == DockTool.FOCUS,
            modified = manualFocusDist != null
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileShutter,
            binding.stylesPanelInclude.ivDockShutter,
            selected = isDockControlExpanded && selectedDockTool == DockTool.SHUTTER,
            modified = manualShutterNs != null
        )
        styleDockTile(
            binding.stylesPanelInclude.dockTileIso,
            binding.stylesPanelInclude.ivDockIso,
            selected = isDockControlExpanded && selectedDockTool == DockTool.ISO,
            modified = manualIso != null
        )

        val anyModified = isCustomStyleActive() || hasAnyDockManualOverride() || effectiveNight != NightSightQuickMode.AUTO
        binding.stylesPanelInclude.dockItemReset.alpha = if (anyModified) 1.0f else 0.45f
    }

    private fun updateStylesPanelUi() {
        binding.stylesPanelInclude.stylesSubDockScroll.visibility = if (isInStylesSubDock) View.VISIBLE else View.GONE
        binding.stylesPanelInclude.stylesDockScroll.visibility = if (!isInStylesSubDock) View.VISIBLE else View.GONE

        updatePixelStyleTopBarUi()

        setPillStyle(binding.pixelStylesOverlay.btnStyleOriginal, selectedPhotoStyle == PhotoStyle.ORIGINAL)
        setPillStyle(binding.pixelStylesOverlay.btnStyleVivid, selectedPhotoStyle == PhotoStyle.VIVID)
        setPillStyle(binding.pixelStylesOverlay.btnStyleWarm, selectedPhotoStyle == PhotoStyle.WARM)
        setPillStyle(binding.pixelStylesOverlay.btnStyleCool, selectedPhotoStyle == PhotoStyle.COOL)
        setPillStyle(binding.pixelStylesOverlay.btnStyleContrast, selectedPhotoStyle == PhotoStyle.CONTRAST)
        setPillStyle(binding.pixelStylesOverlay.btnStyleCinema, selectedPhotoStyle == PhotoStyle.CINEMA)
        setPillStyle(binding.pixelStylesOverlay.btnStyleFilm, selectedPhotoStyle == PhotoStyle.FILM)
        setPillStyle(binding.pixelStylesOverlay.btnStyleBw, selectedPhotoStyle == PhotoStyle.BW)
        setPillStyle(binding.pixelStylesOverlay.btnStyleBwDramatic, selectedPhotoStyle == PhotoStyle.BW_DRAMATIC)

        val isNightModeNow = (!isVideoMode && currentPhotoMode == PhotoMode.NIGHT) ||
            (isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT)
        val effectiveNight = if (isNightModeNow) NightSightQuickMode.ON else nightSightQuickMode
        setSegmentStyle(binding.pixelStylesOverlay.btnDockNightOff, effectiveNight == NightSightQuickMode.OFF)
        setSegmentStyle(binding.pixelStylesOverlay.btnDockNightAuto, effectiveNight == NightSightQuickMode.AUTO)
        setSegmentStyle(binding.pixelStylesOverlay.btnDockNightOn, effectiveNight == NightSightQuickMode.ON)
        // Sulla frontale la Foto Notturna non c'è: resta la scelta tra automatica e spenta
        binding.pixelStylesOverlay.btnDockNightOn.visibility = if (isFrontCamera && !isVideoMode) View.GONE else View.VISIBLE

        val showFloating = isPixelFloatingControlActive()
        binding.pixelStylesOverlay.pixelFloatingControlBox.visibility = if (showFloating) View.VISIBLE else View.GONE
        if (showFloating) {
            if (isInStylesSubDock && activeStyleTuneTab != null) {
                binding.pixelStylesOverlay.dockNightSubPanel.visibility = View.GONE
                binding.pixelStylesOverlay.dockWbChipsScroll.visibility = View.GONE
                binding.pixelStylesOverlay.pixelSliderCapsule.visibility = View.VISIBLE
                binding.pixelStylesOverlay.btnPixelFloatValue.visibility = View.VISIBLE
                syncStyleSeekBar()
            } else if (selectedDockTool == DockTool.NIGHT_SIGHT) {
                binding.pixelStylesOverlay.dockNightSubPanel.visibility = View.VISIBLE
                binding.pixelStylesOverlay.dockWbChipsScroll.visibility = View.GONE
                binding.pixelStylesOverlay.pixelSliderCapsule.visibility = View.GONE
                binding.pixelStylesOverlay.btnPixelFloatValue.visibility = View.VISIBLE
                binding.pixelStylesOverlay.btnPixelFloatValue.text = when (effectiveNight) {
                    NightSightQuickMode.ON -> if (isVideoMode) "Video Notturno: Sì" else "Foto Notturna: Sì"
                    NightSightQuickMode.OFF -> "Foto Notturna: No"
                    NightSightQuickMode.AUTO -> "Foto Notturna: Auto"
                }
            } else {
                binding.pixelStylesOverlay.dockNightSubPanel.visibility = View.GONE
                binding.pixelStylesOverlay.pixelSliderCapsule.visibility = View.VISIBLE
                binding.pixelStylesOverlay.btnPixelFloatValue.visibility = View.VISIBLE
                syncDockSliderUi()
            }
        }

        updateDockTilesUi()
        updateStylesToggleButtonUi()
    }

    // --- Suite Completa Magic Capture (Pixel 11 / 11 Pro / 11 Pro XL) ---
    private fun toggleMagicCaptureMode() {
        val next = !isMagicCaptureMode
        isMagicCaptureMode = next
        setQuickShareDockVisible(false)
        setZoomWheelVisible(false)
        setSettingsPanelVisible(false)
        setStylesPanelVisible(false)
        setMagicPanelVisible(false)
        if (isProPanelVisible) {
            isProPanelVisible = false
            binding.proPanel.visibility = View.GONE
            updatePhotoModeButtonsUi()
            updateVideoSubModeButtonsUi()
        }
        if (next) {
            if (addMeStep == 2) resetAddMeSession(showFeedback = false)
            isVideoMode = false
            if (isFrontCamera) {
                isFrontCamera = false
                desiredZoomRatio = if (selectedRearSensor == RearSensorSlot.AUTO) 1.0f else selectedRearSensor.defaultZoom
            }
            startCameraTransition()
            updatePrimaryModeUi(animate = false)
            updateMagicCaptureUi()
            showModeBanner("✦ Magic Capture attiva • Registra video + scatti AI migliori", durationMs = 2400L)
            scheduleCameraRebind()
        } else {
            startCameraTransition()
            updatePrimaryModeUi(animate = false)
            updateMagicCaptureUi()
            showModeBanner("Magic Capture disattivata • Modalità Foto", durationMs = 1500L)
            scheduleCameraRebind()
        }
    }

    private fun setMagicVideoBoostEnabled(enable: Boolean) {
        activeFacts?.readVideo()
        if (enable && !supportsHevc10Bit) {
            showModeBanner("Video Boost 4K HDR 10-bit usa la massima qualità disponibile su questo sensore", durationMs = 2000L)
        }
        magicVideoBoostEnabled = enable
        savePreferences()
        updateMagicCaptureUi()
        updateMagicPanelUi()
        showModeBanner(
            if (enable) "Magic Capture • Video Boost 4K 10-bit HDR attivo"
            else "Magic Capture • Acquisizione rapida on-device",
            durationMs = 1700L
        )
        if (isMagicCaptureMode && activeRecording == null) {
            bindCameraUseCases(animateTransition = true)
        }
    }

    private fun setMagicProStableEnabled(enable: Boolean) {
        magicProStableEnabled = enable
        savePreferences()
        updateMagicCaptureUi()
        updateMagicPanelUi()
        applyCamera2ProControls()
        showModeBanner(
            if (enable) "Magic Capture • Pro Stable Video attivo (OIS + EIS)"
            else "Magic Capture • Pro Stable Video disattivato",
            durationMs = 1600L
        )
        if (isMagicCaptureMode && activeRecording == null) {
            bindCameraUseCases(animateTransition = false)
        }
    }

    private fun updateMagicStatusChip(elapsedSec: Long = 0L) {
        if (activeRecording != null && isMagicCaptureMode) {
            val total = magicAutoShotCount + magicManualShotCount
            val mm = elapsedSec / 60
            val ss = elapsedSec % 60
            binding.tvMagicStatusChip.text = String.format(Locale.US, "✦ %02d:%02d · %d foto", mm, ss, total)
        } else {
            binding.tvMagicStatusChip.text = "✦ Magic"
        }
    }

    private fun updateMagicCaptureUi() {
        binding.btnMagicCapture.visibility = View.GONE
        val active = isMagicCaptureMode
        binding.btnMagicCapture.setBackgroundResource(
            if (active || isMagicPanelVisible) R.drawable.bg_magic_button_active else R.drawable.bg_circle_button
        )
        binding.ivMagicCaptureIcon.setImageResource(
            if (active || isMagicPanelVisible) R.drawable.ic_magic_capture_dark else R.drawable.ic_magic_capture
        )

        binding.magicShutterRing.visibility = if (active) View.VISIBLE else View.GONE
        if (!active) {
            binding.magicShutterRing.isRecordingAnimation = false
        }

        val showControls = active && !isZoomWheelVisible
        binding.magicCaptureControls.visibility = if (showControls) View.VISIBLE else View.GONE
        if (showControls) {
            setPillStyle(binding.btnMagicBoostToggle, magicVideoBoostEnabled)
            setPillStyle(binding.btnMagicStableToggle, magicProStableEnabled)
            setPillStyle(binding.btnMagicAutoEditToggle, magicAutoEditEnabled)
            setPillStyle(binding.btnMagicSuiteSheet, isMagicPanelVisible)
            updateMagicStatusChip(0L)
        }

        binding.modeBarHost.alpha = if (active) 0.42f else 1.0f
    }

    private fun setMagicPanelVisible(visible: Boolean) {
        if (isMagicPanelVisible == visible) return
        isMagicPanelVisible = visible
        syncBackGesture()
        if (visible) {
            if (isShareDockVisible) setQuickShareDockVisible(false)
            if (isZoomWheelVisible) setZoomWheelVisible(false)
            if (isSettingsPanelVisible) setSettingsPanelVisible(false)
            if (isStylesPanelVisible) setStylesPanelVisible(false)
            if (isProPanelVisible) {
                isProPanelVisible = false
                binding.proPanel.visibility = View.GONE
                updatePhotoModeButtonsUi()
                updateVideoSubModeButtonsUi()
            }
            updateMagicPanelUi()
            binding.magicPanelInclude.magicPanelScroll.scrollTo(0, 0)
            binding.magicPanelInclude.root.apply {
                alpha = 0f
                translationY = dp(26).toFloat()
                scaleX = 0.96f
                scaleY = 0.96f
                visibility = View.VISIBLE
                animate().cancel()
                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(320L)
                    .setInterpolator(iosInterpolator)
                    .start()
            }
        } else {
            binding.magicPanelInclude.root.animate().cancel()
            binding.magicPanelInclude.root.animate()
                .alpha(0f)
                .translationY(dp(18).toFloat())
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(190L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    binding.magicPanelInclude.root.visibility = View.GONE
                    binding.magicPanelInclude.root.scaleX = 1f
                    binding.magicPanelInclude.root.scaleY = 1f
                }
                .start()
        }
        updateMagicCaptureUi()
    }

    private fun updateMagicPanelUi() {
        setSegmentStyle(binding.magicPanelInclude.btnMagicBoostOff, !magicVideoBoostEnabled)
        setSegmentStyle(binding.magicPanelInclude.btnMagicBoostOn, magicVideoBoostEnabled)
        binding.magicPanelInclude.tvMagicBoostSub.text = if (magicVideoBoostEnabled) {
            if (supportsHevc10Bit) "Attivo • Video 4K 10-bit HDR (HLG)" else "Attivo • Video 4K alta qualità"
        } else {
            "Massima gamma dinamica HLG 10-bit (Pro / Pro XL)"
        }

        setSegmentStyle(binding.magicPanelInclude.btnMagicStableOff, !magicProStableEnabled)
        setSegmentStyle(binding.magicPanelInclude.btnMagicStableOn, magicProStableEnabled)
        binding.magicPanelInclude.tvMagicStableSub.text = if (magicProStableEnabled) {
            "OIS + EIS + Preview Stabilization attiva"
        } else {
            "Stabilizzazione standard"
        }

        setSegmentStyle(binding.magicPanelInclude.btnMagicAutoManual, magicAutoShotsLevel == MagicAutoShotsLevel.MANUAL)
        setSegmentStyle(binding.magicPanelInclude.btnMagicAutoBalanced, magicAutoShotsLevel == MagicAutoShotsLevel.AUTO)
        setSegmentStyle(binding.magicPanelInclude.btnMagicAutoMax, magicAutoShotsLevel == MagicAutoShotsLevel.MAX)
        binding.magicPanelInclude.tvMagicAutoShotsSub.text = magicAutoShotsLevel.label

        setSegmentStyle(binding.magicPanelInclude.btnMagicAutoEditOff, !magicAutoEditEnabled)
        setSegmentStyle(binding.magicPanelInclude.btnMagicAutoEditOn, magicAutoEditEnabled)
        binding.magicPanelInclude.tvMagicAutoEditSub.text = if (magicAutoEditEnabled) {
            "Ottimizza nitidezza, colore e luce sugli scatti AI"
        } else {
            "Salva gli scatti originali senza ritocco"
        }

        setSegmentStyle(binding.magicPanelInclude.btnMagicLimit2m, magicLimit2MinEnabled)
        setSegmentStyle(binding.magicPanelInclude.btnMagicLimitUnl, !magicLimit2MinEnabled)
        binding.magicPanelInclude.tvMagicLimitSub.text = if (magicLimit2MinEnabled) {
            "2 minuti • Standard Pixel 11 con avviso finale"
        } else {
            "Illimitata • Nessun blocco automatico a 2 minuti"
        }

        setSegmentStyle(binding.magicPanelInclude.btnLaunchPhoto, appLaunchMode == AppLaunchMode.PHOTO)
        setSegmentStyle(binding.magicPanelInclude.btnLaunchVideo, appLaunchMode == AppLaunchMode.VIDEO)
        setSegmentStyle(binding.magicPanelInclude.btnLaunchMagic, appLaunchMode == AppLaunchMode.MAGIC_CAPTURE)
        binding.magicPanelInclude.tvMagicLaunchSub.text = appLaunchMode.label

        val hasClip = lastMagicVideoUri != null && lastMagicVideoDurationMs >= 300L
        binding.magicPanelInclude.magicFramePickerSection.visibility = if (hasClip) View.VISIBLE else View.GONE
        if (hasClip) {
            loadMagicFramePreviewAtProgress(binding.magicPanelInclude.magicFrameSeekBar.progress)
        }
    }

    private fun evaluateMagicLiveMoment() {
        if (!isMagicCaptureMode || activeRecording == null || isMagicStillCapturing) return
        val maxShots = magicAutoShotsLevel.maxShots
        if (maxShots <= 0 || magicAutoShotCount >= maxShots) return
        val bmp = binding.previewView.bitmap ?: return
        val angVel = smoothedAngVelDegPerSec
        val intervalMs = magicAutoShotsLevel.minIntervalMs
        runPhotoJob {
            val decision = try {
                magicCaptureEngine.evaluateLiveFrame(bmp, angVel, maxShots, intervalMs)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
            if (decision.shouldCapture) {
                runOnUiThread {
                    if (isMagicCaptureMode && activeRecording != null) {
                        captureMagicStillPhoto(isManual = false)
                    }
                }
            }
        }
    }

    private fun captureMagicStillPhoto(isManual: Boolean) {
        if (!isMagicCaptureMode || activeRecording == null) return
        if (isMagicStillCapturing) return

        val capture = imageCapture
        val doAutoEdit = magicAutoEditEnabled
        val extraCrop = currentDigitalExtraScale
        val activeStyleMatrix = if (shouldApplyColorPipeline()) buildEffectiveColorMatrix() else null

        if (capture != null && magicImageCaptureAvailable) {
            isMagicStillCapturing = true
            if (isManual) {
                val previewSnap = binding.previewView.bitmap
                runPhotoJob {
                    magicCaptureEngine.registerManualCapture(previewSnap)
                    previewSnap?.recycle()
                }
            }
            val fileName = "GCAMPRO_MAGIC_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}.jpg"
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

            capture.takePicture(
                outputOptions,
                ioExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        val savedUri = outputFileResults.savedUri
                        if (savedUri != null) {
                            if (doAutoEdit) {
                                applyMagicAutoEditToUri(savedUri, extraCrop, activeStyleMatrix)
                            } else if (extraCrop > 1.03f || activeStyleMatrix != null) {
                                applyPostCaptureProcessing(savedUri, extraCrop, activeStyleMatrix)
                            }
                        }
                        isMagicStillCapturing = false
                        runOnUiThread {
                            if (isManual) magicManualShotCount++ else magicAutoShotCount++
                            binding.magicShutterRing.triggerCapturePulse()
                            if (isManual) {
                                showModeBanner("✦ Istantanea Magic salvata (${magicAutoShotCount + magicManualShotCount})", durationMs = 1100L)
                            } else {
                                haptics.tick(binding.magicShutterRing)
                            }
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        isMagicStillCapturing = false
                    }
                }
            )
        } else if (isManual) {
            val rawBmp = binding.previewView.bitmap ?: return
            isMagicStillCapturing = true
            runPhotoJob {
                try {
                    magicCaptureEngine.registerManualCapture(rawBmp)
                    val outBmp = when {
                        doAutoEdit -> MagicCaptureEngine.applyAutoEdit(rawBmp, activeStyleMatrix).also { rawBmp.recycle() }
                        activeStyleMatrix != null -> {
                            val styled = Bitmap.createBitmap(rawBmp.width, rawBmp.height, Bitmap.Config.ARGB_8888)
                            val c = Canvas(styled)
                            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                colorFilter = ColorMatrixColorFilter(activeStyleMatrix)
                            }
                            c.drawBitmap(rawBmp, 0f, 0f, p)
                            rawBmp.recycle()
                            styled
                        }
                        else -> rawBmp
                    }
                    val fileName = "GCAMPRO_MAGIC_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}.jpg"
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
                        }
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            outBmp.compress(Bitmap.CompressFormat.JPEG, 96, out)
                        }
                    }
                    outBmp.recycle()
                    runOnUiThread {
                        magicManualShotCount++
                        binding.magicShutterRing.triggerCapturePulse()
                        showModeBanner("✦ Istantanea Magic salvata (${magicAutoShotCount + magicManualShotCount})", durationMs = 1100L)
                    }
                } catch (_: Exception) {
                } finally {
                    isMagicStillCapturing = false
                }
            }
        }
    }

    private fun applyMagicAutoEditToUri(uri: Uri, scaleFactor: Float, styleMatrix: ColorMatrix?) {
        try {
            val rawBmp = contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: return
            var rotation = 0f
            contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                rotation = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
            var working = if (rotation != 0f) {
                val m = Matrix().apply { postRotate(rotation) }
                Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, m, true).also { rawBmp.recycle() }
            } else {
                rawBmp
            }
            if (scaleFactor > 1.03f) {
                val cropW = (working.width / scaleFactor).roundToInt().coerceIn(64, working.width)
                val cropH = (working.height / scaleFactor).roundToInt().coerceIn(64, working.height)
                val left = ((working.width - cropW) / 2).coerceAtLeast(0)
                val top = ((working.height - cropH) / 2).coerceAtLeast(0)
                val cropped = Bitmap.createBitmap(working, left, top, cropW, cropH)
                working.recycle()
                working = cropped
            }
            val edited = MagicCaptureEngine.applyAutoEdit(working, styleMatrix)
            working.recycle()
            contentResolver.openOutputStream(uri, "wt")?.use { out ->
                edited.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            edited.recycle()
        } catch (_: Exception) {
        }
    }

    private fun loadMagicFramePreviewAtProgress(progress: Int) {
        val uri = lastMagicVideoUri ?: return
        val durMs = lastMagicVideoDurationMs
        if (durMs < 300L) return
        val targetMs = ((progress / 100.0) * durMs).toLong().coerceIn(0L, durMs)
        val mm = (targetMs / 1000L) / 60L
        val ss = (targetMs / 1000L) % 60L
        val tenths = (targetMs % 1000L) / 100L
        binding.magicPanelInclude.tvMagicFrameTime.text = String.format(Locale.US, "%02d:%02d.%d", mm, ss, tenths)

        val seq = ++magicFramePreviewSeq
        runPhotoJob {
            val ret = MediaMetadataRetriever()
            try {
                ret.setDataSource(this@MainActivity, uri)
                val raw = ret.getFrameAtTime(targetMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return@runPhotoJob
                val thumb = Bitmap.createScaledBitmap(raw, 288, 168, true)
                if (thumb !== raw) raw.recycle()
                runOnUiThread {
                    if (seq == magicFramePreviewSeq) {
                        binding.magicPanelInclude.ivMagicFramePreview.setImageBitmap(thumb)
                    } else {
                        thumb.recycle()
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { ret.release() } catch (_: Exception) {}
            }
        }
    }

    private fun saveSelectedMagicFrameHd() {
        val uri = lastMagicVideoUri ?: return
        val durMs = lastMagicVideoDurationMs
        if (durMs < 300L) return
        val targetMs = ((binding.magicPanelInclude.magicFrameSeekBar.progress / 100.0) * durMs).toLong().coerceIn(0L, durMs)
        val doAutoEdit = magicAutoEditEnabled
        val styleMat = if (shouldApplyColorPipeline()) buildEffectiveColorMatrix() else null
        showModeBanner("Estrazione fotogramma HD...", durationMs = 1500L)
        runPhotoJob {
            val savedPhotoUri = MagicCaptureEngine.extractAndSaveFrameAtUs(
                context = this@MainActivity,
                videoUri = uri,
                timeUs = targetMs * 1000L,
                autoEdit = doAutoEdit,
                styleMatrix = styleMat
            )
            runOnUiThread {
                if (savedPhotoUri != null) {
                    lastSavedUri = savedPhotoUri
                    lastSavedMimeType = "image/jpeg"
                    loadPhotoThumbnail(savedPhotoUri)
                    updateQuickShareButtonState()
                    showModeBanner("✦ Fotogramma HD salvato in DCIM/GcamPro!", durationMs = 2000L)
                } else {
                    showModeBanner("Impossibile estrarre il fotogramma", durationMs = 1800L)
                }
            }
        }
    }

    private fun setSettingsPanelVisible(visible: Boolean) {
        if (isSettingsPanelVisible == visible) return
        isSettingsPanelVisible = visible
        syncBackGesture()
        updateOneHandZoomVisibility()

        binding.btnCameraSettings.setBackgroundResource(
            if (visible) R.drawable.bg_circle_button_active else R.drawable.bg_circle_button
        )
        binding.ivSettingsIcon.setImageResource(
            if (visible) R.drawable.ic_settings_dark else R.drawable.ic_settings
        )
        // Micro-animazione ingranaggio in alto a destra (rotazione fluida 90° in apertura, 0° in chiusura)
        binding.ivSettingsIcon.animate().cancel()
        binding.ivSettingsIcon.animate()
            .rotation(if (visible) 90f else 0f)
            .setDuration(340L)
            .setInterpolator(iosSpringTactile)
            .start()

        if (visible) {
            if (isShareDockVisible) setQuickShareDockVisible(false)
            if (isZoomWheelVisible) setZoomWheelVisible(false)
            if (isStylesPanelVisible) setStylesPanelVisible(false)
            if (isMagicPanelVisible) setMagicPanelVisible(false)
            if (isProPanelVisible) {
                isProPanelVisible = false
                binding.proPanel.visibility = View.GONE
                updatePhotoModeButtonsUi()
                updateVideoSubModeButtonsUi()
            }
            updateSettingsPanelUi()
            syncModalPanelChrome()
            binding.settingsPanelInclude.settingsScrollView.scrollTo(0, 0)
            binding.settingsPanelInclude.root.apply {
                alpha = 0f
                translationY = dp(12).toFloat()
                scaleX = 0.90f
                scaleY = 0.90f
                visibility = View.VISIBLE
                animate().cancel()
                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(340L)
                    .setInterpolator(panelSpringInterpolator)
                    .start()
            }
            binding.settingsPanelInclude.settingsScrollView.apply {
                animate().cancel()
                alpha = 0f
                translationY = dp(12).toFloat()
                scaleX = 0.96f
                scaleY = 0.96f
                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(45L)
                    .setDuration(260L)
                    .setInterpolator(panelSpringInterpolator)
                    .start()
            }
        } else {
            syncModalPanelChrome()
            binding.settingsPanelInclude.settingsScrollView.animate().cancel()
            binding.settingsPanelInclude.root.animate().cancel()
            binding.settingsPanelInclude.root.animate()
                .alpha(0f)
                .translationY(dp(10).toFloat())
                .scaleX(0.92f)
                .scaleY(0.92f)
                .setDuration(210L)
                .setInterpolator(iosExitInterpolator)
                .withEndAction {
                    if (!isSettingsPanelVisible) {
                        binding.settingsPanelInclude.root.visibility = View.GONE
                        binding.settingsPanelInclude.root.scaleX = 1f
                        binding.settingsPanelInclude.root.scaleY = 1f
                        binding.settingsPanelInclude.root.translationY = 0f
                    }
                }
                .start()
        }
    }

    private fun selectRearSensor(slot: RearSensorSlot) {
        if (isFrontCamera || activeRecording != null) return
        if (slot == RearSensorSlot.TELEPHOTO && !hasPhysicalTelephoto()) return
        if (slot == RearSensorSlot.ULTRAWIDE && RearSensorSlot.ULTRAWIDE !in discoveredRearSensors && minZoomRatio > 0.78f) {
            // Prima la voce si accendeva lo stesso, ma si continuava a usare la principale
            showModeBanner("Questo telefono non ha un grandangolare utilizzabile dalle app")
            return
        }
        if (slot == RearSensorSlot.MACRO) {
            if (!hasPhysicalMacro()) return
            if (discoveredRearSensors[RearSensorSlot.MACRO]?.openableCameraId == null) {
                showModeBanner("Macro 2 MP protetta dal sistema • Usa modalità Macro sul Grandangolo 1x")
                return
            }
        }
        if (selectedRearSensor == slot) {
            if (slot != RearSensorSlot.AUTO) {
                smoothAnimateZoomTo(if (slot == RearSensorSlot.ULTRAWIDE) getEffectiveMinDisplayZoom() else getSensorOpticalZoom(slot))
            }
            return
        }

        val prevWasDirect = isBoundDirectlyToPhysicalSensor
        selectedRearSensor = slot
        savePreferences()

        val uwZoom = getUltrawideOpticalZoom()
        val teleZoom = getTelephotoOpticalZoom()
        val targetZoom = when (slot) {
            RearSensorSlot.AUTO -> desiredZoomRatio
            RearSensorSlot.ULTRAWIDE -> uwZoom
            RearSensorSlot.MAIN -> 1.0f
            RearSensorSlot.TELEPHOTO -> teleZoom
            RearSensorSlot.MACRO -> 1.0f
        }
        desiredZoomRatio = targetZoom

        val nextHasDirectId = slot != RearSensorSlot.AUTO && discoveredRearSensors[slot]?.openableCameraId != null
        val sensorInfo = discoveredRearSensors[slot]
        val lensSpecSuffix = sensorInfo?.let { info ->
            val ap = info.aperture?.let { a -> String.format(Locale.US, " • f/%.1f", a) } ?: ""
            val ois = if (info.supportsOis) " • OIS" else ""
            " • ${info.focal35mmEq}mm$ap$ois"
        } ?: ""

        if (slot == RearSensorSlot.AUTO) {
            val lensesList = buildList {
                if (discoveredRearSensors.containsKey(RearSensorSlot.ULTRAWIDE) || minZoomRatio <= 0.75f) {
                    add(Pixel11LensCatalog.formatZoomPillLabel(uwZoom, true))
                }
                add("1x")
                if (hasPhysicalTelephoto()) add(Pixel11LensCatalog.formatZoomPillLabel(teleZoom, true))
                if (hasPhysicalMacro()) add("Macro 2MP")
            }.joinToString(" / ")
            showModeBanner("${activePixelLensProfile.modelDisplayName} • Auto ($lensesList)")
        } else {
            val spec = when (slot) {
                RearSensorSlot.ULTRAWIDE -> activePixelLensProfile.ultrawide
                RearSensorSlot.MAIN -> activePixelLensProfile.wide
                RearSensorSlot.TELEPHOTO -> activePixelLensProfile.telephoto
                RearSensorSlot.MACRO -> activePixelLensProfile.macroSpec
                RearSensorSlot.AUTO -> null
            }
            val slotTitle = spec?.displayName ?: slot.displayName
            val sensorSuffix = spec?.sensorName?.takeIf { it.isNotEmpty() }?.let { " • $it" } ?: ""
            showModeBanner("$slotTitle$sensorSuffix$lensSpecSuffix")
        }

        if (prevWasDirect || nextHasDirectId) {
            // Rebind completo su sensore fisico dedicato (o ritorno al multi-camera logico)
            bindCameraUseCases(animateTransition = true)
        } else {
            // Stesso multi-camera logico: riaggancia caratteristiche del sensore fisico e porta allo zoom nativo
            camera?.let { inspectCameraCapabilities(it) }
            val effMin = getEffectiveMinDisplayZoom()
            val effMax = getEffectiveMaxDisplayZoom()
            binding.zoomWheelView.minZoom = effMin
            binding.zoomWheelView.maxZoom = effMax
            binding.verticalZoomTrack.minZoom = effMin
            binding.verticalZoomTrack.maxZoom = effMax
            smoothAnimateZoomTo(targetZoom)
            applyCamera2ProControls()
            updateSettingsPanelUi()
            updateLensButtonsUi()
        }
    }

    private fun handleLensPresetTap(targetZoom: Float, targetSlot: RearSensorSlot) {
        if (isFrontCamera) return
        if (selectedRearSensor == RearSensorSlot.AUTO) {
            val z = if (targetSlot == RearSensorSlot.ULTRAWIDE) minZoomRatio else targetZoom
            smoothAnimateZoomTo(z)
            return
        }

        // Se l'utente aveva bloccato un sensore specifico e tocca un'altra lente:
        if (activeRecording != null) {
            // Durante la registrazione restiamo sullo zoom consentito senza interrompere il video
            smoothAnimateZoomTo(targetZoom)
            return
        }

        if (selectedRearSensor != targetSlot) {
            // Passa subito al nuovo sensore fisico richiesto mantenendo tutte le impostazioni (4K60 / 50MP / AF / Pro)
            selectedRearSensor = targetSlot
            desiredZoomRatio = targetZoom
            val nextHasDirectId = discoveredRearSensors[targetSlot]?.openableCameraId != null
            if (isBoundDirectlyToPhysicalSensor || nextHasDirectId) {
                bindCameraUseCases(animateTransition = true)
            } else {
                camera?.let { inspectCameraCapabilities(it) }
                val effMin = getEffectiveMinDisplayZoom()
                val effMax = getEffectiveMaxDisplayZoom()
                binding.zoomWheelView.minZoom = effMin
                binding.zoomWheelView.maxZoom = effMax
                binding.verticalZoomTrack.minZoom = effMin
                binding.verticalZoomTrack.maxZoom = effMax
                smoothAnimateZoomTo(if (targetSlot == RearSensorSlot.ULTRAWIDE) minZoomRatio else targetZoom)
                applyCamera2ProControls()
                updateSettingsPanelUi()
                updateLensButtonsUi()
            }
            val targetLabel = when (targetSlot) {
                RearSensorSlot.ULTRAWIDE -> activePixelLensProfile.ultrawide.displayName
                RearSensorSlot.MAIN -> activePixelLensProfile.wide.displayName
                RearSensorSlot.TELEPHOTO -> activePixelLensProfile.telephoto?.displayName ?: targetSlot.displayName
                RearSensorSlot.MACRO -> activePixelLensProfile.macroSpec?.displayName ?: targetSlot.displayName
                RearSensorSlot.AUTO -> targetSlot.displayName
            }
            showModeBanner("Sensore $targetLabel")
        } else {
            val z = if (targetSlot == RearSensorSlot.ULTRAWIDE) getEffectiveMinDisplayZoom() else targetZoom
            smoothAnimateZoomTo(z)
        }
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
        val magicForceStable = isMagicCaptureMode && magicProStableEnabled && !isFrontCamera
        if (supportsOis) {
            val enableOis = opticalStabilizationEnabled || magicForceStable || (isZoomStabilizationActive && !isFrontCamera)
            builder.setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (enableOis) {
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                } else {
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                }
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && supportsPreviewStabilization) {
            // Oltre 15x solo se la si chiede con il suo pulsante: accenderla da sé a metà zoom fermerebbe l'immagine
            val steadyZoom = isZoomStabilizationActive && (isZoomStabilizationLocked || zoomFollower == null)
            if (isVideoMode || isQuickVideoRebindSession || (!isFrontCamera && (steadyZoom || magicForceStable))) {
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
            requestedFps = if (isVideoMode) videoFps else 60,
            isPixelProProfile = isPixelProLowLightDevice()
        )
        val photoFps = activePhotoPreviewFpsRange
        val videoFpsLocked = activeVideoLockedFpsRange
        if ((isVideoMode || isQuickVideoRebindSession) && !isNightVideo && !isManualExposureNow && videoFpsLocked != null) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, videoFpsLocked)
        } else if (!isVideoMode && !isMagicCaptureMode && !isQuickVideoRebindSession && activeExtensionMode == ExtensionMode.NONE &&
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
        val isVideoLikeSession = isVideoMode || isMagicCaptureMode || isQuickVideoRebindSession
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

        // Ponte AWB hardware nei cambi lente + Blocco WB automatico in registrazione video low-light
        if (supportsAwbLock && wbModeIndex == 0) {
            val autoLowLightVideoAwbLock = (isVideoMode || isQuickVideoRecording) && activeRecording != null && lowLightTuning.shouldLockVideoAwb
            val lockAwbNow = (lensColorHarmonyMode != LensColorHarmonyMode.OFF && isTransientAwbLockActive) ||
                (lensColorHarmonyMode == LensColorHarmonyMode.LOCK_VIDEO_WB && activeRecording != null) ||
                autoLowLightVideoAwbLock
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, lockAwbNow)
        }
    }

    private fun setVideoResolution(targetRes: VideoResolution) {
        if (activeRecording != null) return
        if (targetRes == VideoResolution.UHD_8K) {
            // Il motore video (CameraX) si ferma a 4K: prima questa voce registrava in 4K chiamandolo 8K
            val msg = "8K non disponibile • il motore video arriva a 4K"
            showModeBanner(msg)
            showStatus(msg)
            return
        }
        if (targetRes == VideoResolution.UHD_4K && !activeCameraRecords4k()) {
            val msg = "Questa fotocamera non registra in 4K • resta in 1080p"
            showModeBanner(msg)
            showStatus(msg)
            return
        }
        if (isFrontCamera && !activePixelLensProfile.frontSupports4kVideo && targetRes != VideoResolution.FHD_1080P) {
            val msg = "Su ${activePixelLensProfile.modelDisplayName} Frontale max 1080p 30 fps"
            showModeBanner(msg)
            showStatus(msg)
            return
        }
        val resChanged = videoResolution != targetRes
        videoResolution = targetRes

        val allowedFps = getEffectiveSupportedFpsForCurrentCamera()
        var fpsAdjusted = false
        if (videoFps !in allowedFps) {
            videoFps = if (videoFps == 24 && 30 in allowedFps) 30 else if (60 in allowedFps) 60 else allowedFps.last()
            fpsAdjusted = true
        }

        if (!resChanged && !fpsAdjusted) return

        savePreferences()
        updateQualityButtonUi()
        updateResolutionUi()
        updateSettingsPanelUi()

        val banner = if (targetRes == VideoResolution.UHD_8K && fpsAdjusted) {
            "Video 8K • ${videoFps} fps (massimo in 8K)"
        } else {
            "Video ${videoResolution.shortLabel} • ${videoFps} fps"
        }
        showModeBanner(banner)

        if (isVideoMode) {
            bindCameraUseCases(animateTransition = true)
        }
    }

    private fun setVideoFps(targetFps: Int) {
        if (activeRecording != null) return
        val allowedFps = getEffectiveSupportedFpsForCurrentCamera()
        if (targetFps !in allowedFps) {
            val msg = when {
                targetFps == 24 && !isFrontCamera && !activeCameraHolds24() ->
                    "Questa fotocamera non offre i 24 fps alle app • resta a 30"
                isFrontCamera && !activePixelLensProfile.frontSupports4kVideo ->
                    "Su ${activePixelLensProfile.modelDisplayName} Frontale max 1080p 30 fps"
                isFrontCamera && !currentCameraSupports60Fps() ->
                    "Su ${activePixelLensProfile.modelDisplayName} Frontale max 30 fps (fino a 4K 30 fps)"
                isFrontCamera ->
                    "Sulla fotocamera anteriore sono disponibili 30 fps e 60 fps"
                !currentRearLensSupports60Fps() ->
                    "Max 30 fps su questa lente in ${videoResolution.shortLabel}"
                videoResolution == VideoResolution.UHD_8K &&
                    activePixelLensProfile.family == Pixel11DeviceFamily.XIAOMI_13T_PRO ->
                    "In 8K su Xiaomi 13T Pro sono supportati 24 fps"
                else ->
                    "In 8K sono disponibili 24 fps e 30 fps"
            }
            showModeBanner(msg)
            showStatus(msg)
            return
        }
        if (videoFps == targetFps) return
        videoFps = targetFps
        savePreferences()

        updateQualityButtonUi()
        updateResolutionUi()
        updateSettingsPanelUi()

        val fpsHint = when (videoFps) {
            24 -> "Stile cinema"
            60 -> "Massima fluidità"
            else -> "Standard"
        }
        showModeBanner("Video ${videoResolution.shortLabel} • ${videoFps} fps ($fpsHint)")

        if (isVideoMode) {
            bindCameraUseCases(animateTransition = true)
        }
    }

    private fun setHevcVideoEnabled(enableHevc: Boolean) {
        if (activeRecording != null) return
        activeFacts?.readVideo()
        if (enableHevc && !supportsHevc10Bit) {
            showModeBanner("H.265/HEVC 10-bit non supportato su questa lente")
            showStatus("H.265/HEVC non supportato su questa lente")
            return
        }
        if (hevcVideoEnabled == enableHevc) return
        hevcVideoEnabled = enableHevc
        savePreferences()
        updateResolutionUi()
        updateSettingsPanelUi()
        val msg = if (enableHevc) {
            "Codec Video: H.265 / HEVC (10-bit HDR)"
        } else {
            "Codec Video: H.264 (Massima compatibilità)"
        }
        showModeBanner(msg)
        if (isVideoMode) {
            bindCameraUseCases(animateTransition = true)
        } else {
            showStatus(msg)
        }
    }

    private fun setFlashModeSetting(target: FlashMode) {
        val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        if (target != FlashMode.OFF && !hasFlash) {
            showStatus("Flash non disponibile su questa fotocamera")
            return
        }
        if (isVideoMode && (target == FlashMode.AUTO || target == FlashMode.ON)) {
            showStatus("In Video usa Torcia o No")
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
        updateSettingsPanelUi()
        showStatus(flashMode.label)
    }

    private fun setTimerSetting(seconds: Int) {
        timerSeconds = seconds
        savePreferences()
        updateSettingsPanelUi()
        showStatus(if (seconds == 0) "Timer disattivato" else "Timer autoscatto: ${seconds}s")
    }

    private fun setGridModeSetting(mode: GridMode) {
        gridMode = mode
        savePreferences()
        binding.gridOverlay.showGrid = gridMode.showGrid
        binding.gridOverlay.showLevel = gridMode.showLevel
        updateSettingsPanelUi()
        showStatus(gridMode.label)
    }

    private fun updateResolutionUi() {
        if (isSettingsPanelVisible) {
            updateSettingsPanelUi()
        }
    }

    private fun updateSettingsPanelUi() {
        val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        val photoFlashAllowed = hasFlash && !isVideoMode
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsFlashOff, flashMode == FlashMode.OFF || !hasFlash)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsFlashAuto, flashMode == FlashMode.AUTO && photoFlashAllowed)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsFlashOn, flashMode == FlashMode.ON && photoFlashAllowed)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsFlashTorch, flashMode == FlashMode.TORCH && hasFlash)
        binding.settingsPanelInclude.btnSettingsFlashAuto.alpha = if (photoFlashAllowed) 1.0f else 0.32f
        binding.settingsPanelInclude.btnSettingsFlashOn.alpha = if (photoFlashAllowed) 1.0f else 0.32f
        binding.settingsPanelInclude.btnSettingsFlashTorch.alpha = if (hasFlash) 1.0f else 0.32f
        binding.settingsPanelInclude.tvSettingsFlashSub.text = when {
            !hasFlash -> "Non disponibile su questa fotocamera"
            !isVideoMode && !flashAllowed() && (flashMode == FlashMode.AUTO || flashMode == FlashMode.ON) ->
                "In pausa finché ISO o Tempo sono manuali"
            isVideoMode && flashMode == FlashMode.TORCH -> "Torcia continua attiva"
            isVideoMode -> "Disattivato (in Video usa Torcia)"
            flashMode == FlashMode.AUTO -> "Automatico al buio"
            flashMode == FlashMode.ON -> "Sempre attivo allo scatto"
            flashMode == FlashMode.TORCH -> "Torcia continua attiva"
            else -> "Disattivato"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsTimer0, timerSeconds == 0)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsTimer3, timerSeconds == 3)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsTimer10, timerSeconds == 10)
        binding.settingsPanelInclude.tvSettingsTimerSub.text = when {
            timerSeconds == 0 -> "Disattivato"
            isVideoMode -> "${timerSeconds}s (attivo in modalità Foto)"
            else -> "Autoscatto ${timerSeconds} secondi"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsGridOff, gridMode == GridMode.OFF)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsGridLevel, gridMode == GridMode.LEVEL_ONLY)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsGridAll, gridMode == GridMode.GRID_AND_LEVEL)
        binding.settingsPanelInclude.tvSettingsGridSub.text = when (gridMode) {
            GridMode.OFF -> "Disattivata"
            GridMode.LEVEL_ONLY -> "Solo livella elettronica"
            GridMode.GRID_AND_LEVEL -> "Griglia 3×3 + livella attiva"
        }

        val sensorRowVis = if (isFrontCamera) View.GONE else View.VISIBLE
        binding.settingsPanelInclude.rowSettingsSensor.visibility = sensorRowVis
        binding.settingsPanelInclude.dividerSettingsSensor.visibility = sensorRowVis
        if (!isFrontCamera) {
            val uwZoom = getUltrawideOpticalZoom()
            val uwChipLabel = Pixel11LensCatalog.formatZoomPillLabel(uwZoom, includeX = true)
            val teleChipLabel = getTelephotoShortLabel()
            val hasTele = hasPhysicalTelephoto()
            val hasMacro = hasPhysicalMacro()
            val macroOpenable = discoveredRearSensors[RearSensorSlot.MACRO]?.openableCameraId != null
            binding.settingsPanelInclude.btnSensorUw.text = uwChipLabel
            binding.settingsPanelInclude.btnSensorTele.text = teleChipLabel
            binding.settingsPanelInclude.btnSensorTele.visibility = if (hasTele) View.VISIBLE else View.GONE
            binding.settingsPanelInclude.btnSensorMacro.visibility = if (hasMacro) View.VISIBLE else View.GONE
            binding.settingsPanelInclude.btnSensorMacro.alpha = if (macroOpenable) 1.0f else 0.50f
            setSegmentStyle(binding.settingsPanelInclude.btnSensorAuto, selectedRearSensor == RearSensorSlot.AUTO)
            setSegmentStyle(binding.settingsPanelInclude.btnSensorUw, selectedRearSensor == RearSensorSlot.ULTRAWIDE)
            setSegmentStyle(binding.settingsPanelInclude.btnSensorMain, selectedRearSensor == RearSensorSlot.MAIN)
            setSegmentStyle(binding.settingsPanelInclude.btnSensorTele, hasTele && selectedRearSensor == RearSensorSlot.TELEPHOTO)
            setSegmentStyle(binding.settingsPanelInclude.btnSensorMacro, hasMacro && selectedRearSensor == RearSensorSlot.MACRO)

            val activeInfo = discoveredRearSensors[selectedRearSensor]
            binding.settingsPanelInclude.tvSettingsSensorSub.text = when (selectedRearSensor) {
                RearSensorSlot.AUTO -> {
                    val count = discoveredRearSensors.size.coerceAtLeast(activePixelLensProfile.rearLensCount)
                    val lensesList = buildList {
                        add(uwChipLabel)
                        add("1x")
                        if (hasTele) add(teleChipLabel)
                        if (hasMacro) add("Mac")
                    }.joinToString("/")
                    "${activePixelLensProfile.modelDisplayName} • $count lenti ($lensesList • attiva: $activeSensorHudTag)"
                }
                else -> {
                    val specName = when (selectedRearSensor) {
                        RearSensorSlot.ULTRAWIDE -> activePixelLensProfile.ultrawide.sensorName
                        RearSensorSlot.MAIN -> activePixelLensProfile.wide.sensorName
                        RearSensorSlot.TELEPHOTO -> activePixelLensProfile.telephoto?.sensorName.orEmpty()
                        RearSensorSlot.MACRO -> activePixelLensProfile.macroSpec?.sensorName ?: "Macro"
                        RearSensorSlot.AUTO -> ""
                    }
                    val eqLabel = activeInfo?.let { "${it.focal35mmEq}mm" } ?: ""
                    val apLabel = activeInfo?.aperture?.let { String.format(Locale.US, "f/%.1f", it) } ?: ""
                    val mpLabel = activeInfo?.let { "${it.maxMegapixels}MP" } ?: ""
                    val oisLabel = if (activeInfo?.supportsOis == true) "OIS" else if (activeInfo?.supportsAutofocus == false) "FF" else ""
                    val details = listOf(specName, eqLabel, apLabel, mpLabel, oisLabel).filter { it.isNotEmpty() }.joinToString(" • ")
                    val modeKind = if (activeInfo?.openableCameraId != null) "Diretto" else "Ottico"
                    if (details.isNotEmpty()) "$details ($modeKind)" else "${selectedRearSensor.displayName} ($modeKind)"
                }
            }
        }

        setSegmentStyle(binding.settingsPanelInclude.btnRatio43, photoAspectRatio == PhotoAspectRatio.RATIO_4_3)
        setSegmentStyle(binding.settingsPanelInclude.btnRatio169, photoAspectRatio == PhotoAspectRatio.RATIO_16_9)
        binding.settingsPanelInclude.tvSettingsRatioSub.text = "Foto ${photoAspectRatio.label} (${if (isLandscapeUi) "Orizzontale" else "Verticale"}) • Video 16:9 fisso"

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsOneHandOff, !oneHandZoomEnabled)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsOneHandOn, oneHandZoomEnabled)
        binding.settingsPanelInclude.tvSettingsOneHandSub.text = if (oneHandZoomEnabled) {
            "Tra scatto e cambio camera"
        } else {
            "Disattivato"
        }

        if (isFrontCamera) {
            val frontMpText = activePixelLensProfile.frontMpLabel
            binding.settingsPanelInclude.btnRes12Mp.visibility = View.GONE
            binding.settingsPanelInclude.btnRes50Mp.visibility = View.VISIBLE
            binding.settingsPanelInclude.btnRes50Mp.alpha = 1.0f
            binding.settingsPanelInclude.btnRes50Mp.text = frontMpText
            setSegmentStyle(binding.settingsPanelInclude.btnRes50Mp, true)
            val frontFocusTag = if (activePixelLensProfile.front.hasAutofocus) "AF" else "FF"
            binding.settingsPanelInclude.tvSettingsResSub.text = if (actualCaptureResolutionText.isNotEmpty()) {
                "${activePixelLensProfile.modelDisplayName} Front • $frontMpText $frontFocusTag ($actualCaptureResolutionText)"
            } else {
                "${activePixelLensProfile.modelDisplayName} Front • $frontMpText $frontFocusTag"
            }
        } else {
            val rearStdLabel = activePixelLensProfile.rearStandardLabel
            val rearHiLabel = activePixelLensProfile.rearHighResLabel
            val hiSupported = activePixelLensProfile.family != Pixel11DeviceFamily.PIXEL_8A || isRearHighResAvailableOnHardware()
            val effHiActive = rearHighRes50Mp && hiSupported
            binding.settingsPanelInclude.btnRes12Mp.visibility = View.VISIBLE
            binding.settingsPanelInclude.btnRes12Mp.text = rearStdLabel
            binding.settingsPanelInclude.btnRes50Mp.visibility = View.VISIBLE
            binding.settingsPanelInclude.btnRes50Mp.text = rearHiLabel
            binding.settingsPanelInclude.btnRes50Mp.alpha = if (hiSupported) 1.0f else 0.35f
            setSegmentStyle(binding.settingsPanelInclude.btnRes12Mp, !effHiActive)
            setSegmentStyle(binding.settingsPanelInclude.btnRes50Mp, effHiActive)
            binding.settingsPanelInclude.tvSettingsResSub.text = when {
                effHiActive && actualCaptureResolutionText.isNotEmpty() ->
                    "$rearHiLabel (${activePixelLensProfile.modelDisplayName}) • $actualCaptureResolutionText"
                effHiActive ->
                    "$rearHiLabel • Massima definizione (${activePixelLensProfile.modelDisplayName})"
                !hiSupported && actualCaptureResolutionText.isNotEmpty() ->
                    "$rearStdLabel Quad Bayer (${activePixelLensProfile.modelDisplayName}) • $actualCaptureResolutionText"
                !hiSupported ->
                    "$rearStdLabel Quad Bayer HDR+ (${activePixelLensProfile.modelDisplayName})"
                actualCaptureResolutionText.isNotEmpty() ->
                    "$rearStdLabel (${activePixelLensProfile.modelDisplayName}) • $actualCaptureResolutionText"
                else ->
                    "$rearStdLabel • Scatto rapido (${activePixelLensProfile.modelDisplayName})"
            }
        }

        val show50MpLowLightRow = !isFrontCamera && shouldUseHighResPhotoCapture()
        val lowLightRowVis = if (show50MpLowLightRow) View.VISIBLE else View.GONE
        binding.settingsPanelInclude.rowSettings50MpLowLight.visibility = lowLightRowVis
        binding.settingsPanelInclude.dividerSettings50MpLowLight.visibility = lowLightRowVis
        if (show50MpLowLightRow) {
            val rearStdLabel = activePixelLensProfile.rearStandardLabel
            val rearHiLabel = activePixelLensProfile.rearHighResLabel
            binding.settingsPanelInclude.btn50MpLowLightForce.text = rearHiLabel
            setSegmentStyle(binding.settingsPanelInclude.btn50MpLowLightAuto, smart50MpLowLightHdrPlus)
            setSegmentStyle(binding.settingsPanelInclude.btn50MpLowLightForce, !smart50MpLowLightHdrPlus)
            binding.settingsPanelInclude.tvSettings50MpLowLightSub.text = if (smart50MpLowLightHdrPlus) {
                "Auto • Passa a $rearStdLabel HDR+ multi-frame con poca luce"
            } else {
                "Sempre $rearHiLabel HI RES (> 8000 px) anche di notte"
            }
        }

        val rawActive = rawDngEnabled && currentSensorSupportsRaw
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsRawOff, !rawActive)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsRawOn, rawActive)
        binding.settingsPanelInclude.btnSettingsRawOn.alpha = if (currentSensorSupportsRaw) 1.0f else 0.35f
        binding.settingsPanelInclude.tvSettingsRawSub.text = when {
            !currentSensorSupportsRaw -> "Non esposto da questo sensore"
            rawActive -> "Salva .DNG non compresso + JPEG"
            else -> "Solo JPEG • Salvataggio istantaneo"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsAfCont, continuousAutoFocusEnabled && manualFocusDist == null)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsAfTouch, !continuousAutoFocusEnabled && manualFocusDist == null)
        binding.settingsPanelInclude.tvSettingsAfSub.text = when {
            manualFocusDist != null -> "Manuale attivo (pannello Pro)"
            continuousAutoFocusEnabled -> "Continua • Sempre attiva"
            else -> "Solo al tocco sul mirino"
        }

        val uhdrActive = ultraHdrEnabled && supportsUltraHdr && (isVideoMode || currentPhotoMode == PhotoMode.STANDARD || currentPhotoMode == PhotoMode.PORTRAIT)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsUhdrOff, !uhdrActive)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsUhdrOn, uhdrActive)
        binding.settingsPanelInclude.tvSettingsUhdrSub.text = when {
            !supportsUltraHdr && !isVideoMode -> "Non disponibile su questa lente"
            uhdrActive && shouldUseHighResPhotoCapture() && supportsMaxResUltraHdr ->
                "Attivo (10-bit HW • ${activePixelLensProfile.rearStandardLabel} & ${activePixelLensProfile.rearHighResLabel})"
            uhdrActive && shouldUseHighResPhotoCapture() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                "Attivo (10-bit • ${activePixelLensProfile.rearStandardLabel} HW & ${activePixelLensProfile.rearHighResLabel} GainMap)"
            uhdrActive && shouldUseHighResPhotoCapture() && !supportsMaxResUltraHdr ->
                "Attivo su ${activePixelLensProfile.rearStandardLabel} • ${activePixelLensProfile.rearHighResLabel} solo SDR su questo sensore"
            uhdrActive && activePhotoUsingUltraHdr -> "Attivo (10-bit • Gain Map reale)"
            uhdrActive -> "Attivo (10-bit)"
            else -> "Disattivato"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsShadowBoostOff, !pixelShadowBoostEnabled)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsShadowBoostOn, pixelShadowBoostEnabled)
        binding.settingsPanelInclude.tvSettingsShadowBoostSub.text = if (pixelShadowBoostEnabled) {
            "Attivo • Apre ombre scure e micro-contrasto stile Pixel"
        } else {
            "Disattivato • Scatto ISP puro"
        }

        val records4k = activeCameraRecords4k()
        val uiVideoRes = if (records4k) videoResolution else VideoResolution.FHD_1080P
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsVidFhd, uiVideoRes == VideoResolution.FHD_1080P)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsVid4k, uiVideoRes == VideoResolution.UHD_4K)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsVid8k, uiVideoRes == VideoResolution.UHD_8K)
        binding.settingsPanelInclude.btnSettingsVid4k.alpha = if (records4k) 1.0f else 0.32f
        binding.settingsPanelInclude.btnSettingsVid8k.alpha = 0.32f
        binding.settingsPanelInclude.tvSettingsVideoSub.text = if (isFrontCamera && !activePixelLensProfile.frontSupports4kVideo) {
            "Full HD (1080p) • Max 1080p 30 fps su ${activePixelLensProfile.modelDisplayName} Front"
        } else {
            "${uiVideoRes.fullLabel} • 16:9 fisso • ${realVideoFps()} fps" + if (records4k) "" else " • 4K non disponibile qui"
        }

        val allowedFps = getEffectiveSupportedFpsForCurrentCamera()
        val supports24 = 24 in allowedFps
        val supports60 = 60 in allowedFps
        val realFps = realVideoFps()
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsFps24, realFps == 24 && supports24)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsFps30, realFps == 30)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsFps60, realFps == 60 && supports60)
        binding.settingsPanelInclude.btnSettingsFps24.alpha = if (supports24) 1.0f else 0.32f
        binding.settingsPanelInclude.btnSettingsFps60.alpha = if (supports60) 1.0f else 0.32f
        binding.settingsPanelInclude.tvSettingsFpsSub.text = when {
            isFrontCamera && !currentCameraSupports60Fps() -> "30 fps • Max 30 fps su ${activePixelLensProfile.modelDisplayName} Front"
            isFrontCamera -> "$realFps fps • Sempre stabilizzato (30 / 60 fps)"
            !currentRearLensSupports60Fps() && selectedRearSensor == RearSensorSlot.MACRO ->
                "$realFps fps • Max 30 fps su Macro 2 MP"
            !currentRearLensSupports60Fps() && selectedRearSensor == RearSensorSlot.TELEPHOTO ->
                "$realFps fps • Max 30 fps su Teleobiettivo"
            !currentRearLensSupports60Fps() && selectedRearSensor == RearSensorSlot.ULTRAWIDE ->
                "$realFps fps • Max 30 fps su Ultra-grandangolare"
            !currentRearLensSupports60Fps() -> "$realFps fps • Max 30 fps in ${uiVideoRes.shortLabel} su questa lente"
            realFps == 24 -> "24 fps • Stile cinema"
            realFps == 60 -> "60 fps • Massima fluidità"
            !supports24 -> "30 fps • Standard (24 fps non offerti da questa fotocamera)"
            else -> "30 fps • Standard"
        }

        val hevcActive = hevcVideoEnabled && supportsHevc10Bit
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsCodecH264, !hevcActive)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsCodecHevc, hevcActive)
        binding.settingsPanelInclude.btnSettingsCodecHevc.alpha = if (supportsHevc10Bit) 1.0f else 0.35f
        binding.settingsPanelInclude.tvSettingsCodecSub.text = when {
            !supportsHevc10Bit -> "H.264 • HEVC 10-bit non esposto su questa lente"
            hevcActive -> "H.265 / HEVC • 10-bit HDR (file più leggeri)"
            else -> "H.264 • Massima compatibilità"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsQualityStd, !maxMediaQualityEnabled)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsQualityMax, maxMediaQualityEnabled)
        binding.settingsPanelInclude.tvSettingsMaxQualitySub.text = if (maxMediaQualityEnabled) {
            val vMbps = getTargetVideoBitrateBps(isMagic = false) / 1_000_000
            "ISP HQ • JPEG 100 • Video ${videoResolution.shortLabel} a ${vMbps} Mbps"
        } else {
            "Standard • File più leggeri"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsColorHarmonyOff, lensColorHarmonyMode == LensColorHarmonyMode.OFF)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsColorHarmonyAuto, lensColorHarmonyMode == LensColorHarmonyMode.AUTO)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsColorHarmonyLock, lensColorHarmonyMode == LensColorHarmonyMode.LOCK_VIDEO_WB)
        binding.settingsPanelInclude.tvSettingsColorHarmonySub.text = lensColorHarmonyMode.subtitle

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsOisOff, !opticalStabilizationEnabled)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsOisOn, opticalStabilizationEnabled)
        val rearOisLabels = if (!isFrontCamera) {
            getRearSensorsSupportingOis().joinToString("/") { it.shortLabel }
        } else {
            ""
        }
        binding.settingsPanelInclude.tvSettingsOisSub.text = when {
            !supportsOis -> "EIS attiva (OIS non esposta su questa lente)"
            opticalStabilizationEnabled && rearOisLabels.isNotEmpty() -> "OIS attiva su sensori $rearOisLabels"
            opticalStabilizationEnabled -> "OIS hardware attiva"
            else -> "Disattivata"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsHapticOff, !haptics.enabled)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsHapticOn, haptics.enabled)
        binding.settingsPanelInclude.tvSettingsHapticSub.text = if (haptics.enabled) "Attivo su tasti e zoom" else "Disattivato"

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsBurstOff, !burstFusionEnabled)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsBurstOn, burstFusionEnabled)
        binding.settingsPanelInclude.tvSettingsBurstSub.text = when {
            !burstFusionEnabled -> "Spenta: sempre uno scatto solo"
            activeExtensionMode != ExtensionMode.NONE -> "Ora ci pensa la fusione di Google"
            else -> "Più scatti con poca luce o zoom spinto: meno grana, più dettaglio"
        }
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsZoomSyncOff, !zoomSyncEnabled)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsZoomSyncOn, zoomSyncEnabled)
        binding.settingsPanelInclude.tvSettingsZoomSyncSub.text = when {
            !zoomSyncEnabled -> "Disattivato • Mirino classico"
            zoomSyncFailedThisSession -> "Non disponibile su questa lente • Mirino classico"
            isZoomSyncActive -> "Attivo • Il mirino segue il dito alla frequenza dello schermo"
            else -> "Attivo in Foto, Ritratto e Macro"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsMiniatureFluid, !secondCameraMiniature)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsMiniatureLive, secondCameraMiniature)
        binding.settingsPanelInclude.tvSettingsMiniatureSub.text = if (secondCameraMiniature) {
            "Contorno dal vivo, ma a 15× il mirino si ferma un attimo"
        } else {
            "Senza pause: dal vivo al centro, attorno l'ultima vista ampia"
        }

        setSegmentStyle(binding.settingsPanelInclude.btnSettingsVolShutter, volumeKeyAction == VolumeKeyAction.SHUTTER)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsVolZoom, volumeKeyAction == VolumeKeyAction.ZOOM)
        setSegmentStyle(binding.settingsPanelInclude.btnSettingsVolSystem, volumeKeyAction == VolumeKeyAction.VOLUME)
        binding.settingsPanelInclude.tvSettingsVolSub.text = volumeKeyAction.subtitle
    }

    private fun setZoomSyncEnabled(enable: Boolean) {
        if (activeRecording != null || isCapturing) return
        val changed = zoomSyncEnabled != enable
        zoomSyncEnabled = enable
        if (enable) {
            zoomSyncFailedThisSession = false
            zoomSyncRefused.clear()
        }
        savePreferences()
        if (changed && !isVideoMode && !isMagicCaptureMode) {
            bindCameraUseCases(animateTransition = false)
        }
        updateSettingsPanelUi()
        showStatus(if (enable) "Zoom sincronizzato attivo" else "Zoom sincronizzato disattivato")
    }

    private fun setSecondCameraMiniature(enable: Boolean) {
        if (secondCameraMiniature == enable || activeRecording != null || isCapturing) return
        secondCameraMiniature = enable
        savePreferences()
        updateSettingsPanelUi()
        if (isZoomMinimapVisible) updateZoomMinimapUi(1f)
        exitDualStreamZoomImmediate(rebindCameraX = true)
        tuneZoomFollower()
        applyHybridZoom(desiredZoomRatio, allowMicroCrossfade = false)
        showStatus(if (enable) "Miniatura dal vivo: a 15× il mirino si ferma un attimo" else "Miniatura fluida attiva")
    }

    private fun setBurstFusionEnabled(enable: Boolean) {
        if (burstFusionEnabled == enable) return
        burstFusionEnabled = enable
        savePreferences()
        updateSettingsPanelUi()
        showStatus(if (enable) "Fusione multi-scatto attiva" else "Fusione multi-scatto disattivata")
    }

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
            "Intervallo fps mirino" to (activePhotoPreviewFpsRange?.let { "${it.lower}-${it.upper}" } ?: "-"),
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
            "Lenti imparate" to (follower?.lensMemory?.save()?.ifEmpty { null } ?: "-"),
            "Ultima esposizione" to String.format(Locale.US, "ISO %d, %.1f ms", lastAutoIso, lastAutoExposureNs / 1_000_000.0),
            "Buio stimato (0-1)" to String.format(Locale.US, "%.2f", lowLightFluidityEngine.getLowLightBlend()),
            "Indicatore notte del telefono" to when (nightIndicator) {
                CameraMetadata.EXTENSION_NIGHT_MODE_INDICATOR_ON -> "sì"
                CameraMetadata.EXTENSION_NIGHT_MODE_INDICATOR_OFF -> "no"
                else -> "non disponibile"
            },
            "Fusione multi-scatto" to (if (burstFusionEnabled) "attiva" else "spenta"),
            "Memoria app" to "${Runtime.getRuntime().maxMemory() / 1_048_576} MB"
        ) + shotLog.eventLines().map { "Evento" to it } +
            shotLog.lines().mapIndexed { i, line -> "Scatto ${i + 1}" to line }
        runPhotoJob {
            val uri = try {
                val report = CameraDiagnostics.buildReport(this, session)
                CameraDiagnostics.saveToDownloads(this, report)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (uri == null) {
                    showStatus("Diagnostica non riuscita")
                } else {
                    showStatus("Diagnostica salvata in Download/GcamPro")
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

    private fun setSegmentStyle(view: TextView, active: Boolean) {
        if (active) {
            view.setBackgroundResource(R.drawable.bg_pill_active)
            view.setTextColor(ContextCompat.getColor(this, R.color.ink_dark))
        } else {
            view.background = null
            view.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
    }

    private fun updateQualityButtonUi() {
        if (isSettingsPanelVisible) {
            updateSettingsPanelUi()
        }
    }

    /** Notturna e Macro servono alle lenti posteriori: sulla frontale restano Foto e Ritratto. */
    private fun isRearOnly(mode: PhotoMode): Boolean = mode == PhotoMode.NIGHT || mode == PhotoMode.MACRO

    /**
     * Si passa da una fotocamera all'altra: sulla frontale Notturna e Macro diventano Foto; tornando indietro si ritrova la
     * modalità di prima, a meno che nel frattempo se ne sia scelta un'altra.
     */
    private fun carryPhotoModeAcross(toFront: Boolean) {
        val back = rearModeToRestore
        rearModeToRestore = null
        val mode = when {
            toFront && isRearOnly(currentPhotoMode) -> {
                rearModeToRestore = currentPhotoMode
                PhotoMode.STANDARD
            }
            !toFront && back != null && currentPhotoMode == PhotoMode.STANDARD -> back
            else -> return
        }
        currentPhotoMode = mode
        if (!isVideoMode) nightSightQuickMode = if (mode == PhotoMode.NIGHT) NightSightQuickMode.ON else NightSightQuickMode.AUTO
    }

    /** I pulsanti che sulla frontale non servono spariscono, gli altri scivolano al centro. */
    private fun syncModesForCamera(animate: Boolean) {
        val wanted = if (isFrontCamera) View.GONE else View.VISIBLE
        if (binding.btnModeNight.visibility == wanted && binding.btnModeMacro.visibility == wanted) return
        if (animate && !isVideoMode) {
            val slide = AutoTransition().apply {
                ordering = TransitionSet.ORDERING_TOGETHER
                duration = 260L
                interpolator = iosInterpolator
            }
            TransitionManager.beginDelayedTransition(binding.modeBarHost, slide)
        }
        binding.btnModeNight.visibility = wanted
        binding.btnModeMacro.visibility = wanted
    }

    private fun updatePhotoModeButtonsUi() {
        if (currentPhotoMode == PhotoMode.ADD_ME ||
            currentPhotoMode == PhotoMode.LONG_EXPOSURE ||
            currentPhotoMode == PhotoMode.HDR ||
            currentPhotoMode == PhotoMode.PRO ||
            (isFrontCamera && isRearOnly(currentPhotoMode))
        ) {
            currentPhotoMode = PhotoMode.STANDARD
        }
        syncModesForCamera(animate = false)
        setPillStyle(binding.btnModeNight, currentPhotoMode == PhotoMode.NIGHT)
        setPillStyle(binding.btnModePortrait, currentPhotoMode == PhotoMode.PORTRAIT)
        setPillStyle(binding.btnModePhotoStd, currentPhotoMode == PhotoMode.STANDARD)
        setPillStyle(binding.btnModeMacro, currentPhotoMode == PhotoMode.MACRO)
        updateOneHandZoomVisibility()
        updatePortraitBokehControlsUi()
        binding.addMeOverlay.visibility = View.GONE
        binding.addMeControls.visibility = View.GONE
        if (!isVideoMode) centerActiveModePill()
    }

    private fun updateVideoSubModeButtonsUi() {
        if (currentVideoSubMode == VideoSubMode.MACRO ||
            currentVideoSubMode == VideoSubMode.PAN ||
            currentVideoSubMode == VideoSubMode.PRO
        ) {
            currentVideoSubMode = VideoSubMode.STANDARD
        }
        setPillStyle(binding.btnVideoStd, currentVideoSubMode == VideoSubMode.STANDARD)
        setPillStyle(binding.btnVideoNight, currentVideoSubMode == VideoSubMode.NIGHT)
        updateOneHandZoomVisibility()
        if (isVideoMode) centerActiveModePill()
    }

    private fun syncAllLensTextColorsImmediate(activeBtn: View?) {
        val darkColor = ContextCompat.getColor(this, R.color.ink_dark)
        val whiteColor = ContextCompat.getColor(this, R.color.white)
        getLensStepPillViews().forEach { pill ->
            val isActive = (pill === activeBtn)
            pillActiveState[pill] = isActive
            pill.background = null
            pill.setTextColor(if (isActive) darkColor else whiteColor)
        }
        pillSlideFromView = null
        pillSlideToView = null
    }

    private fun snapLensIndicatorToActiveButton() {
        if (!::lensCapsuleDrawable.isInitialized) return
        val target = activeLensButtonView ?: return
        if (target.visibility != View.VISIBLE || target.width <= 0 || target.height <= 0) return
        lensCapsuleDrawable.setIndicatorRect(
            target.left.toFloat(),
            target.top.toFloat(),
            target.right.toFloat(),
            target.bottom.toFloat()
        )
        syncAllLensTextColorsImmediate(target)
        binding.lensCapsule.postInvalidateOnAnimation()
    }

    private fun setupSlidingLensCapsule() {
        lensCapsuleDrawable = SlidingLensCapsuleDrawable(resources.displayMetrics.density)
        binding.lensCapsule.background = lensCapsuleDrawable
        getLensStepPillViews().forEach { pill ->
            pill.background = null
            // Traccia QUALSIASI spostamento di coordinate del singolo tasto (es. 0,5/10 nascosti in Ritratto <-> Foto):
            // impedisce matematicamente alla pillola bianca di restare ferma sul pulsante sbagliato!
            pill.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val movedOrResized = left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom
                if (movedOrResized && v === activeLensButtonView && v.visibility == View.VISIBLE &&
                    v.width > 0 && v.height > 0 &&
                    lensPillIndicatorAnimator?.isRunning != true &&
                    !isLensCapsuleMorphRunning
                ) {
                    snapLensIndicatorToActiveButton()
                }
            }
        }
        binding.lensCapsule.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val boundsChanged = left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom
            val target = activeLensButtonView
            if (target != null && target.visibility == View.VISIBLE && target.width > 0 && target.height > 0) {
                if (!isLensCapsuleMorphRunning && (!lensCapsuleDrawable.hasIndicator || (boundsChanged && lensPillIndicatorAnimator?.isRunning != true))) {
                    snapLensIndicatorToActiveButton()
                }
            }
        }
    }

    private fun setLensTextStyle(view: TextView, active: Boolean) {
        val desiredColor = ContextCompat.getColor(this, if (active) R.color.ink_dark else R.color.white)
        if (pillActiveState[view] == active && view.currentTextColor == desiredColor) return
        pillActiveState[view] = active
        view.background = null
        view.setTextColor(desiredColor)
    }

    private fun moveLensPillIndicatorTo(targetView: View, animate: Boolean) {
        if (!::lensCapsuleDrawable.isInitialized) return
        if (isLensCapsuleMorphRunning) {
            if (activeLensButtonView === targetView) {
                // Il morph della capsula sta già guidando fluidamente la pillola bianca fino a questo tasto!
                return
            }
            cancelLensCapsuleMorphImmediate()
        }
        val prevView = activeLensButtonView
        activeLensButtonView = targetView

        val shouldAnimate = animate &&
            !suppressNextLensPillAnim &&
            prevView != null &&
            prevView !== targetView &&
            !isZoomWheelVisible &&
            binding.lensCapsule.visibility == View.VISIBLE &&
            targetView.width > 0 &&
            targetView.height > 0

        suppressNextLensPillAnim = false

        if (targetView.width <= 0 || targetView.height <= 0) {
            lensPillIndicatorAnimator?.cancel()
            lensPillIndicatorAnimator = null
            syncAllLensTextColorsImmediate(targetView)
            targetView.post {
                if (activeLensButtonView === targetView && targetView.width > 0 && targetView.height > 0) {
                    snapLensIndicatorToActiveButton()
                }
            }
            return
        }

        val endLeft = targetView.left.toFloat()
        val endTop = targetView.top.toFloat()
        val endRight = targetView.right.toFloat()
        val endBottom = targetView.bottom.toFloat()

        // Se stiamo già scivolando fluidamente verso QUESTO stesso pulsante (e non è cambiato layout), lascia correre!
        if (prevView === targetView && lensPillIndicatorAnimator?.isRunning == true && animate) {
            return
        }

        val startRect = RectF()
        val hasStart = lensCapsuleDrawable.copyCurrentRect(startRect)
        if (prevView === targetView && hasStart &&
            abs(startRect.left - endLeft) < 0.5f &&
            abs(startRect.top - endTop) < 0.5f &&
            abs(startRect.right - endRight) < 0.5f &&
            abs(startRect.bottom - endBottom) < 0.5f
        ) {
            if (lensPillIndicatorAnimator?.isRunning != true) {
                syncAllLensTextColorsImmediate(targetView)
            }
            return
        }

        if (!shouldAnimate || !hasStart) {
            lensPillIndicatorAnimator?.cancel()
            lensPillIndicatorAnimator = null
            lensCapsuleDrawable.setIndicatorRect(endLeft, endTop, endRight, endBottom)
            syncAllLensTextColorsImmediate(targetView)
            binding.lensCapsule.postInvalidateOnAnimation()
            return
        }

        lensPillIndicatorAnimator?.cancel()
        val sL = startRect.left
        val sT = startRect.top
        val sR = startRect.right
        val sB = startRect.bottom

        val capsule = binding.lensCapsule
        val horizontal = (capsule.orientation == LinearLayout.HORIZONTAL)
        val deltaPrimary = if (horizontal) (endLeft - sL) else (endTop - sT)
        val movingForward = deltaPrimary >= 0f
        val distPx = abs(deltaPrimary)
        val distFactor = (distPx / dp(140).toFloat()).coerceIn(0.35f, 1.35f)

        val animDur = (nextLensPillAnimDurationMs.coerceIn(240L, 360L) + (distFactor * 40f).toLong()).coerceIn(280L, 390L)
        val animDelay = nextLensPillAnimStartDelayMs.coerceIn(0L, 40L)
        nextLensPillAnimDurationMs = 310L
        nextLensPillAnimStartDelayMs = 0L

        val darkColor = ContextCompat.getColor(this, R.color.ink_dark)
        val whiteColor = ContextCompat.getColor(this, R.color.white)
        val colorEval = ArgbEvaluator()
        val fromTv = prevView as? TextView
        val toTv = targetView as? TextView
        getLensStepPillViews().forEach { pill ->
            if (pill !== fromTv && pill !== toTv) {
                pill.setTextColor(whiteColor)
                pillActiveState[pill] = false
            }
        }
        pillSlideFromView = fromTv
        pillSlideToView = toTv
        fromTv?.setTextColor(darkColor)
        toTv?.setTextColor(whiteColor)

        // Micro-pop elastico sul testo della pillola di destinazione (stile Fotocamera Pixel)
        toTv?.apply {
            animate().cancel()
            scaleX = 0.86f
            scaleY = 0.86f
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(animDelay + 45L)
                .setDuration(280L)
                .setInterpolator(iosSpringTactile)
                .start()
        }

        // Micro-rinculo tattile elastico dell'intera capsula nella direzione dello scatto (solo se non è in morph di larghezza)
        if (lensCapsuleMorphAnimator?.isRunning != true && distPx > dp(12)) {
            val kickPx = (if (movingForward) 1f else -1f) * dp(4).toFloat() * distFactor.coerceIn(0.6f, 1.25f)
            capsule.animate().cancel()
            if (horizontal) {
                capsule.animate()
                    .translationX(kickPx)
                    .setDuration(110L)
                    .setInterpolator(iosPressInInterpolator)
                    .withEndAction {
                        capsule.animate()
                            .translationX(0f)
                            .setDuration(330L)
                            .setInterpolator(iosSpringTactile)
                            .start()
                    }
                    .start()
            } else {
                capsule.animate()
                    .translationY(kickPx)
                    .setDuration(110L)
                    .setInterpolator(iosPressInInterpolator)
                    .withEndAction {
                        capsule.animate()
                            .translationY(0f)
                            .setDuration(330L)
                            .setInterpolator(iosSpringTactile)
                            .start()
                    }
                    .start()
            }
        }

        val padInset = dp(3).toFloat()
        val maxSquashPx = dp(2).toFloat() * distFactor.coerceIn(0.45f, 1.1f)
        val pills = getLensStepPillViews()
        val textReach = dp(8).toFloat()

        lensPillIndicatorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = animDur
            startDelay = animDelay
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                val fLead = lensPillLeadSpring.getInterpolation(t)
                val fTrail = lensPillTrailSpring.getInterpolation(t)
                val fColor = fLead.coerceIn(0f, 1f)
                val stretchEnvelope = sin(t.toDouble() * Math.PI).toFloat().coerceAtLeast(0f)
                val perpSquash = maxSquashPx * stretchEnvelope

                val curL: Float
                val curT: Float
                val curR: Float
                val curB: Float
                if (horizontal) {
                    val leftF = if (movingForward) fTrail else fLead
                    val rightF = if (movingForward) fLead else fTrail
                    val rawL = sL + (endLeft - sL) * leftF
                    val rawR = sR + (endRight - sR) * rightF
                    val minBound = padInset
                    val maxBound = (capsule.width.toFloat() - padInset).coerceAtLeast(minBound + 4f)
                    curL = rawL.coerceIn(minBound, maxBound - 4f)
                    curR = rawR.coerceIn(curL + 4f, maxBound)
                    curT = (sT + (endTop - sT) * fColor) + perpSquash
                    curB = (sB + (endBottom - sB) * fColor) - perpSquash
                } else {
                    val topF = if (movingForward) fTrail else fLead
                    val bottomF = if (movingForward) fLead else fTrail
                    val rawT = sT + (endTop - sT) * topF
                    val rawB = sB + (endBottom - sB) * bottomF
                    val minBound = padInset
                    val maxBound = (capsule.height.toFloat() - padInset).coerceAtLeast(minBound + 4f)
                    curT = rawT.coerceIn(minBound, maxBound - 4f)
                    curB = rawB.coerceIn(curT + 4f, maxBound)
                    curL = (sL + (endLeft - sL) * fColor) + perpSquash
                    curR = (sR + (endRight - sR) * fColor) - perpSquash
                }
                lensCapsuleDrawable.setIndicatorRect(curL, curT, curR, curB)
                // Ogni numero diventa scuro mentre la pillola bianca gli passa sotto: bianco su bianco spariva
                val from = if (horizontal) curL else curT
                val to = if (horizontal) curR else curB
                for (pill in pills) {
                    val middle = if (horizontal) (pill.left + pill.right) / 2f else (pill.top + pill.bottom) / 2f
                    val under = ((min(middle - from, to - middle) + textReach) / (2f * textReach)).coerceIn(0f, 1f)
                    pill.setTextColor(colorEval.evaluate(under, whiteColor, darkColor) as Int)
                }
                capsule.postInvalidateOnAnimation()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    if (lensPillIndicatorAnimator === animation) {
                        lensPillIndicatorAnimator = null
                        syncAllLensTextColorsImmediate(activeLensButtonView)
                    }
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (lensPillIndicatorAnimator === animation) {
                        lensPillIndicatorAnimator = null
                        snapLensIndicatorToActiveButton()
                    }
                }
            })
            start()
        }
    }

    private data class LensPillSnap(
        val cx: Float,
        val cy: Float,
        val text: String,
        val textSizePx: Float,
        val alpha: Float
    )

    private data class LensMorphSnapshot(
        val horizontal: Boolean,
        val bgScreenRect: RectF,
        val indScreenRect: RectF?,
        val prevActiveBtn: View?,
        val visiblePills: Map<View, LensPillSnap>
    )

    private fun captureLensMorphSnapshot(): LensMorphSnapshot? {
        val capsule = binding.lensCapsule
        if (!::lensCapsuleDrawable.isInitialized) return null
        if (capsule.visibility != View.VISIBLE || capsule.width <= 0 || capsule.height <= 0) return null
        if (isZoomWheelVisible || lastLensUiActiveStateKey == Int.MIN_VALUE) return null
        // La barra sta ricomparendo dopo la ghiera: i pulsanti nuovi compaiono con lei, senza scivolare da quelli di prima
        if (capsule.alpha < 0.5f) return null

        val loc = IntArray(2)
        capsule.getLocationInWindow(loc)
        val localBg = RectF()
        if (!lensCapsuleDrawable.copyCurrentBgRect(localBg)) return null
        val bgScreen = RectF(
            loc[0] + localBg.left,
            loc[1] + localBg.top,
            loc[0] + localBg.right,
            loc[1] + localBg.bottom
        )
        val localInd = RectF()
        val indScreen = if (lensCapsuleDrawable.copyCurrentRect(localInd)) {
            RectF(
                loc[0] + localInd.left,
                loc[1] + localInd.top,
                loc[0] + localInd.right,
                loc[1] + localInd.bottom
            )
        } else {
            null
        }
        val pillMap = mutableMapOf<View, LensPillSnap>()
        getLensStepPillViews().forEach { pill ->
            if (pill.visibility == View.VISIBLE && pill.width > 0 && pill.height > 0) {
                pillMap[pill] = LensPillSnap(
                    cx = loc[0] + (pill.left + pill.right) * 0.5f + pill.translationX,
                    cy = loc[1] + (pill.top + pill.bottom) * 0.5f + pill.translationY,
                    text = pill.text.toString(),
                    textSizePx = pill.textSize,
                    alpha = pill.alpha
                )
            }
        }
        if (pillMap.isEmpty()) return null
        return LensMorphSnapshot(
            horizontal = (capsule.orientation == LinearLayout.HORIZONTAL),
            bgScreenRect = bgScreen,
            indScreenRect = indScreen,
            prevActiveBtn = activeLensButtonView,
            visiblePills = pillMap
        )
    }

    /**
     * Transizione FLIP pura a 120Hz stile Fotocamera Pixel per la barra zoom (ZERO requestLayout per frame,
     * ZERO testo tagliato su 0,5 / 10, ZERO scatti della pillola bianca nei cambi Foto <-> Video <-> Ritratto <-> Macro):
     * - Anima lo sfondo vetroso direttamente in SlidingLensCapsuleDrawable;
     * - Trasla dolcemente tutti i tasti rimasti + pillola bianca dalle esatte coordinate precedenti a schermo;
     * - Fa comparire con pop/fade morbido i nuovi tasti e svanire i tasti uscenti (GhostLabel) dentro il vetro.
     */
    private fun startSmoothLensCapsuleMorph(
        snapshot: LensMorphSnapshot,
        targetActiveBtn: View
    ) {
        val capsule = binding.lensCapsule
        if (!::lensCapsuleDrawable.isInitialized || capsule.visibility != View.VISIBLE || isZoomWheelVisible) return
        val horizontal = (capsule.orientation == LinearLayout.HORIZONTAL)
        if (snapshot.horizontal != horizontal) return

        // Ferma eventuali morph/preDraw precedenti senza fare snap intermedio (supporta tap rapidi Foto <-> Video!)
        pendingLensMorphPreDraw?.let { oldListener ->
            if (capsule.viewTreeObserver.isAlive) {
                capsule.viewTreeObserver.removeOnPreDrawListener(oldListener)
            }
        }
        pendingLensMorphPreDraw = null
        isLensCapsuleMorphRunning = false
        lensPillIndicatorAnimator?.cancel()
        lensPillIndicatorAnimator = null
        lensCapsuleMorphAnimator?.cancel()
        lensCapsuleMorphAnimator = null
        capsule.animate().cancel()
        capsule.translationX = 0f
        capsule.translationY = 0f
        capsule.scaleX = 1f
        capsule.scaleY = 1f
        getLensStepPillViews().forEach { p ->
            p.animate().cancel()
            p.translationX = 0f
            p.translationY = 0f
            p.alpha = 1f
            p.scaleX = 1f
            p.scaleY = 1f
        }

        // Misura la dimensione naturale del nuovo layout e, se la capsula si STRINGE, mantiene minimumWidth/Height
        // pari alla larghezza di partenza solo per i 300ms dell'animazione (così bgRect non viene mai tagliato dal bordo!)
        capsule.minimumWidth = 0
        capsule.minimumHeight = 0
        val lp = capsule.layoutParams
        if (lp != null) {
            lp.width = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
            capsule.layoutParams = lp
        }
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        capsule.measure(spec, spec)
        val naturalSpan = if (horizontal) capsule.measuredWidth else capsule.measuredHeight
        val oldSpan = (if (horizontal) snapshot.bgScreenRect.width() else snapshot.bgScreenRect.height()).roundToInt()
        if (horizontal) {
            capsule.minimumWidth = if (oldSpan > naturalSpan) oldSpan else 0
            capsule.minimumHeight = 0
        } else {
            capsule.minimumWidth = 0
            capsule.minimumHeight = if (oldSpan > naturalSpan) oldSpan else 0
        }

        activeLensButtonView = targetActiveBtn
        isLensCapsuleMorphRunning = true
        syncZoomBarRowSymmetry()

        val preDrawListener = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (capsule.viewTreeObserver.isAlive) {
                    capsule.viewTreeObserver.removeOnPreDrawListener(this)
                }
                if (pendingLensMorphPreDraw === this) {
                    pendingLensMorphPreDraw = null
                }
                if (!isLensCapsuleMorphRunning || capsule.width <= 0 || capsule.height <= 0) {
                    return true
                }

                val visibleNow = getLensStepPillViews().filter {
                    it.visibility == View.VISIBLE && it.width > 0 && it.height > 0
                }
                if (visibleNow.isEmpty()) {
                    cancelLensCapsuleMorphImmediate()
                    return true
                }

                val newLoc = IntArray(2)
                capsule.getLocationInWindow(newLoc)

                // Calcola i bordi naturali esatti della nuova capsula dentro `capsule`
                val endBgRect = if (horizontal) {
                    val first = visibleNow.minByOrNull { it.left } ?: visibleNow.first()
                    val last = visibleNow.maxByOrNull { it.right } ?: visibleNow.last()
                    val firstM = (first.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart ?: 0
                    val lastM = (last.layoutParams as? ViewGroup.MarginLayoutParams)?.marginEnd ?: 0
                    val l = (first.left - firstM - capsule.paddingLeft).toFloat().coerceIn(0f, capsule.width.toFloat())
                    val r = (last.right + lastM + capsule.paddingRight).toFloat().coerceIn(l + 4f, capsule.width.toFloat())
                    RectF(l, 0f, r, capsule.height.toFloat())
                } else {
                    val first = visibleNow.minByOrNull { it.top } ?: visibleNow.first()
                    val last = visibleNow.maxByOrNull { it.bottom } ?: visibleNow.last()
                    val firstM = (first.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
                    val lastM = (last.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
                    val t = (first.top - firstM - capsule.paddingTop).toFloat().coerceIn(0f, capsule.height.toFloat())
                    val b = (last.bottom + lastM + capsule.paddingBottom).toFloat().coerceIn(t + 4f, capsule.height.toFloat())
                    RectF(0f, t, capsule.width.toFloat(), b)
                }

                val startBgRect = RectF(
                    (snapshot.bgScreenRect.left - newLoc[0]).coerceIn(0f, capsule.width.toFloat()),
                    (snapshot.bgScreenRect.top - newLoc[1]).coerceIn(0f, capsule.height.toFloat()),
                    (snapshot.bgScreenRect.right - newLoc[0]).coerceIn(4f, capsule.width.toFloat()),
                    (snapshot.bgScreenRect.bottom - newLoc[1]).coerceIn(4f, capsule.height.toFloat())
                )
                if (startBgRect.width() < 8f || startBgRect.height() < 8f) {
                    startBgRect.set(endBgRect)
                }

                val endIndRect = RectF(
                    targetActiveBtn.left.toFloat(),
                    targetActiveBtn.top.toFloat(),
                    targetActiveBtn.right.toFloat(),
                    targetActiveBtn.bottom.toFloat()
                )
                val startIndRect = snapshot.indScreenRect?.let { r ->
                    RectF(
                        r.left - newLoc[0],
                        r.top - newLoc[1],
                        r.right - newLoc[0],
                        r.bottom - newLoc[1]
                    )
                } ?: RectF(endIndRect)

                val endCenterX = endBgRect.centerX()
                val endCenterY = endBgRect.centerY()
                val driftPx = dp(10).toFloat()

                // 1. Tasti sopravvissuti: partono dalle esatte coordinate a schermo precedenti (0 px di salto!)
                val survivingMoves = mutableListOf<Triple<View, Float, Float>>()
                // 2. Nuovi tasti entranti: partono leggermente rientrati + trasparenti e compaiono morbidamente
                val enteringMoves = mutableListOf<Triple<View, Float, Float>>()
                visibleNow.forEach { pill ->
                    val oldSnap = snapshot.visiblePills[pill]
                    if (oldSnap != null) {
                        val newCx = newLoc[0] + (pill.left + pill.right) * 0.5f
                        val newCy = newLoc[1] + (pill.top + pill.bottom) * 0.5f
                        val dx = oldSnap.cx - newCx
                        val dy = oldSnap.cy - newCy
                        survivingMoves.add(Triple(pill, dx, dy))
                        pill.translationX = dx
                        pill.translationY = dy
                        pill.alpha = 1f
                        pill.scaleX = 1f
                        pill.scaleY = 1f
                    } else {
                        val localCx = (pill.left + pill.right) * 0.5f
                        val localCy = (pill.top + pill.bottom) * 0.5f
                        val dxIn = if (horizontal) (if (localCx >= endCenterX) -driftPx else driftPx) else 0f
                        val dyIn = if (!horizontal) (if (localCy >= endCenterY) -driftPx else driftPx) else 0f
                        enteringMoves.add(Triple(pill, dxIn, dyIn))
                        pill.translationX = dxIn
                        pill.translationY = dyIn
                        pill.alpha = 0f
                        pill.scaleX = 0.80f
                        pill.scaleY = 0.80f
                    }
                }

                // 3. Tasti uscenti (es. "10" passando da Foto a Video): ghost label morbida che svanisce dentro il vetro
                data class GhostMotion(
                    val label: SlidingLensCapsuleDrawable.GhostLabel,
                    val startX: Float,
                    val startY: Float,
                    val endX: Float,
                    val endY: Float,
                    val startAlpha: Int
                )
                val ghostMotions = mutableListOf<GhostMotion>()
                val visibleNowSet = visibleNow.toSet()
                snapshot.visiblePills.forEach { (pill, oldSnap) ->
                    if (pill !in visibleNowSet && oldSnap.alpha > 0.05f) {
                        val sx = oldSnap.cx - newLoc[0]
                        val sy = oldSnap.cy - newLoc[1]
                        val ex = if (horizontal) sx + (if (sx >= endCenterX) -driftPx else driftPx) else sx
                        val ey = if (!horizontal) sy + (if (sy >= endCenterY) -driftPx else driftPx) else sy
                        val gl = SlidingLensCapsuleDrawable.GhostLabel(
                            text = oldSnap.text,
                            cx = sx,
                            cy = sy,
                            textSizePx = oldSnap.textSizePx,
                            alpha = (oldSnap.alpha * 255f).roundToInt().coerceIn(0, 255)
                        )
                        ghostMotions.add(GhostMotion(gl, sx, sy, ex, ey, gl.alpha))
                    }
                }

                // Applica lo stato esatto del Frame 0 prima del primo disegno -> ZERO flash / ZERO salto!
                lensCapsuleDrawable.setAnimatedBgRect(
                    startBgRect.left, startBgRect.top, startBgRect.right, startBgRect.bottom
                )
                lensCapsuleDrawable.setIndicatorRect(
                    startIndRect.left, startIndRect.top, startIndRect.right, startIndRect.bottom
                )
                lensCapsuleDrawable.setGhostLabels(ghostMotions.map { it.label })
                syncAllLensTextColorsImmediate(targetActiveBtn)

                val sameActiveBtn = (snapshot.prevActiveBtn === targetActiveBtn)
                val movingForward = if (horizontal) {
                    endIndRect.left >= startIndRect.left
                } else {
                    endIndRect.top >= startIndRect.top
                }

                lensCapsuleMorphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 310L
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { va ->
                        val t = va.animatedValue as Float
                        val fBg = lensCapsuleMorphSpring.getInterpolation(t)
                        val fPos = iosInterpolator.getInterpolation(t)

                        // 1. Sfondo sottovetro con espansione/contrazione elastica fluida (0 requestLayout!)
                        val bgL = (startBgRect.left + (endBgRect.left - startBgRect.left) * fBg)
                            .coerceIn(0f, capsule.width.toFloat() - 8f)
                        val bgT = (startBgRect.top + (endBgRect.top - startBgRect.top) * fBg)
                            .coerceIn(0f, capsule.height.toFloat() - 8f)
                        val bgR = (startBgRect.right + (endBgRect.right - startBgRect.right) * fBg)
                            .coerceIn(bgL + 8f, capsule.width.toFloat())
                        val bgB = (startBgRect.bottom + (endBgRect.bottom - startBgRect.bottom) * fBg)
                            .coerceIn(bgT + 8f, capsule.height.toFloat())
                        lensCapsuleDrawable.setAnimatedBgRect(bgL, bgT, bgR, bgB)

                        // 2. Pillola bianca attiva: incollata al testo (stessa fPos) se resta sullo stesso step,
                        //    altrimenti scivola elastica a goccia verso la nuova focale!
                        if (sameActiveBtn) {
                            lensCapsuleDrawable.setIndicatorRect(
                                startIndRect.left + (endIndRect.left - startIndRect.left) * fPos,
                                startIndRect.top + (endIndRect.top - startIndRect.top) * fPos,
                                startIndRect.right + (endIndRect.right - startIndRect.right) * fPos,
                                startIndRect.bottom + (endIndRect.bottom - startIndRect.bottom) * fPos
                            )
                        } else {
                            val fLead = lensPillLeadSpring.getInterpolation(t)
                            val fTrail = lensPillTrailSpring.getInterpolation(t)
                            val indL: Float
                            val indT: Float
                            val indR: Float
                            val indB: Float
                            if (horizontal) {
                                val lf = if (movingForward) fTrail else fLead
                                val rf = if (movingForward) fLead else fTrail
                                indL = startIndRect.left + (endIndRect.left - startIndRect.left) * lf
                                indR = startIndRect.right + (endIndRect.right - startIndRect.right) * rf
                                indT = startIndRect.top + (endIndRect.top - startIndRect.top) * fPos
                                indB = startIndRect.bottom + (endIndRect.bottom - startIndRect.bottom) * fPos
                            } else {
                                val tf = if (movingForward) fTrail else fLead
                                val bf = if (movingForward) fLead else fTrail
                                indT = startIndRect.top + (endIndRect.top - startIndRect.top) * tf
                                indB = startIndRect.bottom + (endIndRect.bottom - startIndRect.bottom) * bf
                                indL = startIndRect.left + (endIndRect.left - startIndRect.left) * fPos
                                indR = startIndRect.right + (endIndRect.right - startIndRect.right) * fPos
                            }
                            if (indR > indL + 2f && indB > indT + 2f) {
                                lensCapsuleDrawable.setIndicatorRect(indL, indT, indR, indB)
                            }
                        }

                        // 3. Tasti sopravvissuti: scivolano dolcemente verso la nuova posizione centrata
                        val remain = 1f - fPos
                        for ((pill, dx, dy) in survivingMoves) {
                            pill.translationX = dx * remain
                            pill.translationY = dy * remain
                        }

                        // 4. Nuovi tasti entranti: fade + micro-pop morbido mentre il vetro li abbraccia
                        if (enteringMoves.isNotEmpty()) {
                            val rawIn = ((t - 0.12f) / 0.72f).coerceIn(0f, 1f)
                            val easedIn = iosSpringTactile.getInterpolation(rawIn)
                            val alphaIn = rawIn.coerceIn(0f, 1f)
                            val scaleIn = 0.80f + 0.20f * easedIn
                            val remIn = 1f - easedIn
                            for ((pill, dxIn, dyIn) in enteringMoves) {
                                pill.alpha = alphaIn
                                pill.scaleX = scaleIn
                                pill.scaleY = scaleIn
                                pill.translationX = dxIn * remIn
                                pill.translationY = dyIn * remIn
                            }
                        }

                        // 5. Ghost labels uscenti: svaniscono morbidamente nella prima metà del restringimento
                        if (ghostMotions.isNotEmpty()) {
                            val outT = (t / 0.42f).coerceIn(0f, 1f)
                            val fadeOut = (1f - outT) * (1f - outT)
                            for (gm in ghostMotions) {
                                gm.label.cx = gm.startX + (gm.endX - gm.startX) * outT
                                gm.label.cy = gm.startY + (gm.endY - gm.startY) * outT
                                gm.label.alpha = (gm.startAlpha * fadeOut).roundToInt().coerceIn(0, 255)
                            }
                        }

                        capsule.postInvalidateOnAnimation()
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (lensCapsuleMorphAnimator !== animation) return
                            lensCapsuleMorphAnimator = null
                            isLensCapsuleMorphRunning = false
                            for ((pill, _, _) in survivingMoves) {
                                pill.translationX = 0f
                                pill.translationY = 0f
                            }
                            for ((pill, _, _) in enteringMoves) {
                                pill.alpha = 1f
                                pill.scaleX = 1f
                                pill.scaleY = 1f
                                pill.translationX = 0f
                                pill.translationY = 0f
                            }
                            lensCapsuleDrawable.clearAnimatedOverlay()
                            val hadMinConstraint = (capsule.minimumWidth != 0 || capsule.minimumHeight != 0)
                            capsule.minimumWidth = 0
                            capsule.minimumHeight = 0
                            if (hadMinConstraint) {
                                capsule.requestLayout()
                            }
                            capsule.post {
                                syncZoomBarRowSymmetry()
                                syncZoomWheelLengthToCapsule()
                                if (lensPillIndicatorAnimator?.isRunning != true && !isLensCapsuleMorphRunning) {
                                    snapLensIndicatorToActiveButton()
                                }
                            }
                        }
                    })
                    start()
                }
                return true
            }
        }
        pendingLensMorphPreDraw = preDrawListener
        capsule.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        capsule.requestLayout()
    }

    private fun updateLensButtonsUi() {
        val lockLensInAddMe = !isVideoMode && currentPhotoMode == PhotoMode.ADD_ME && addMeStep == 2
        binding.zoomIntegratedGroup.visibility = zoomGroupVisibility(lensLocked = lockLensInAddMe)
        syncLensBar()
        updateOneHandZoomVisibility()

        if (isFrontCamera) {
            val frontLayoutChanged = binding.btnLens05x.visibility != View.VISIBLE ||
                binding.btnLens1x.visibility != View.VISIBLE ||
                binding.btnLens2x.visibility != View.GONE ||
                binding.btnLens5x.visibility != View.GONE ||
                binding.btnLens10x.visibility != View.GONE
            val morphSnap = if (frontLayoutChanged) captureLensMorphSnapshot() else null

            if (binding.btnLens05x.visibility != View.VISIBLE) binding.btnLens05x.visibility = View.VISIBLE
            if (binding.btnLens1x.visibility != View.VISIBLE) binding.btnLens1x.visibility = View.VISIBLE
            if (binding.btnLens2x.visibility != View.GONE) binding.btnLens2x.visibility = View.GONE
            if (binding.btnLens5x.visibility != View.GONE) binding.btnLens5x.visibility = View.GONE
            if (binding.btnLens10x.visibility != View.GONE) binding.btnLens10x.visibility = View.GONE
            if (binding.btnZoomWheelToggle.visibility != View.GONE) binding.btnZoomWheelToggle.visibility = View.GONE

            val primaryStop = getFrontWideZoomRatio()
            val secondaryStop = getFrontSecondaryZoomRatio()
            val splitPoint = (primaryStop + secondaryStop) * 0.5f
            val frontTarget = when {
                presetTapTargetDisplayZoom != null -> presetTapTargetDisplayZoom!!
                isSmoothZoomLoopRunning && !isUserActivelyScrubbingZoom -> smoothZoomTarget
                else -> desiredZoomRatio
            }
            val isWideFront = frontTarget < splitPoint
            val wideLabel = when {
                !isWideFront -> "0,7"
                abs(frontTarget - 0.7f) >= 0.05f -> String.format(Locale.ITALY, "%.1f×", frontTarget)
                else -> "0,7×"
            }
            val stdLabel = when {
                isWideFront -> "1"
                abs(frontTarget - 1.0f) >= 0.05f -> String.format(Locale.ITALY, "%.1f×", frontTarget)
                else -> "1×"
            }
            if (binding.btnLens05x.text != wideLabel) binding.btnLens05x.text = wideLabel
            if (binding.btnLens1x.text != stdLabel) binding.btnLens1x.text = stdLabel

            setLensTextStyle(binding.btnLens05x, isWideFront)
            setLensTextStyle(binding.btnLens1x, !isWideFront)

            val activeFrontBtn = if (isWideFront) binding.btnLens05x else binding.btnLens1x
            val frontChanged = lastFrontWidePillState != null && lastFrontWidePillState != isWideFront
            if (morphSnap != null) {
                startSmoothLensCapsuleMorph(morphSnap, activeFrontBtn)
            } else {
                if (frontLayoutChanged) syncZoomBarRowSymmetry()
                moveLensPillIndicatorTo(activeFrontBtn, animate = frontChanged)
            }
            lastFrontWidePillState = isWideFront
            return
        }
        lastFrontWidePillState = null

        binding.btnZoomWheelToggle.visibility = View.GONE

        val hasUw = minZoomRatio <= 0.75f || discoveredRearSensors.containsKey(RearSensorSlot.ULTRAWIDE)
        val hasTele = hasPhysicalTelephoto()
        val rearPortrait = isRearPortraitMode()
        val rearMacro = isRearMacroMode()
        // Stile Fotocamera Pixel:
        // - Macro posteriore: 0,5 | 1 | 2 tutti sull'Ultrawide bloccata (o 1 | 2 se senza AF sull'UW)
        // - Ritratto posteriore: 1 | 2 | 5 (senza 0,5 e senza 10)
        // - Video posteriore: 0,5 | 1 | 2 | 5 (senza 10)
        // - Foto posteriore: 0,5 | 1 | 2 | 5 | 10
        val show05xPill = hasUw && !rearPortrait && !(rearMacro && isMacroOnWideLens())
        val show5xPill = hasTele && !rearMacro
        val show10xPill = hasTele && !isVideoMode && !rearPortrait && !rearMacro

        val was05Vis = binding.btnLens05x.visibility == View.VISIBLE
        val was2Vis = binding.btnLens2x.visibility == View.VISIBLE
        val was5Vis = binding.btnLens5x.visibility == View.VISIBLE
        val was10Vis = binding.btnLens10x.visibility == View.VISIBLE
        val pillLayoutChanged = (was10Vis != show10xPill) ||
            (was05Vis != show05xPill) ||
            (was5Vis != show5xPill) ||
            !was2Vis
        val morphSnap = if (pillLayoutChanged) captureLensMorphSnapshot() else null

        binding.btnLens05x.visibility = if (show05xPill) View.VISIBLE else View.GONE
        binding.btnLens1x.visibility = View.VISIBLE
        binding.btnLens2x.visibility = View.VISIBLE
        binding.btnLens5x.visibility = if (show5xPill) View.VISIBLE else View.GONE
        binding.btnLens10x.visibility = if (show10xPill) View.VISIBLE else View.GONE

        val z = when {
            presetTapTargetDisplayZoom != null -> presetTapTargetDisplayZoom!!
            isSmoothZoomLoopRunning && !isUserActivelyScrubbingZoom -> smoothZoomTarget
            else -> desiredZoomRatio
        }.coerceIn(minZoomRatio, getEffectiveMaxContinuousZoom())
        val has10xPill = binding.btnLens10x.visibility == View.VISIBLE
        val has5xPill = binding.btnLens5x.visibility == View.VISIBLE
        val has05xPill = binding.btnLens05x.visibility == View.VISIBLE

        val midTelePreset = getMidTelePresetZoom()
        val isShortTele = hasTele && getTelephotoOpticalZoom() <= 2.4f
        val activeLens = when {
            has05xPill && z < (if (isShortTele) 0.82f else 0.85f) -> ActiveLensPill.Z05
            z < (if (isShortTele) 1.55f else 1.65f) -> ActiveLensPill.Z1
            !has5xPill || z < (if (isShortTele) 3.1f else 4.2f) -> ActiveLensPill.Z2
            z < (if (isShortTele) 7.2f else 8.5f) -> ActiveLensPill.Z5
            has10xPill -> ActiveLensPill.Z10
            else -> ActiveLensPill.Z5
        }

        // Stile esatto Google Camera: "×" solo sulla pillola attiva, numeri puliti (Pixel: 0,5|1|2|5|10 • OnePlus 13R: 0,6|1|2|4|10)
        val uwBase = String.format(Locale.ITALY, "%.1f", ((getUltrawideOpticalZoom() * 10f).roundToInt() / 10f))
        val lens05Label = if (activeLens == ActiveLensPill.Z05) "${uwBase}×" else uwBase
        if (binding.btnLens05x.text != lens05Label) binding.btnLens05x.text = lens05Label

        val lens1Label = if (activeLens == ActiveLensPill.Z1) {
            if (abs(z - 1.0f) >= 0.08f) String.format(Locale.ITALY, "%.1f×", z) else "1×"
        } else {
            "1"
        }
        if (binding.btnLens1x.text != lens1Label) binding.btnLens1x.text = lens1Label

        val lens2Label = when {
            activeLens != ActiveLensPill.Z2 -> "2"
            !hasTele && z >= 2.5f -> "${z.roundToInt()}×"
            abs(z - 2.0f) >= 0.15f -> String.format(Locale.ITALY, "%.1f×", z)
            else -> "2×"
        }
        if (binding.btnLens2x.text != lens2Label) binding.btnLens2x.text = lens2Label

        val midTeleInt = midTelePreset.roundToInt()
        val lens5Label = when {
            activeLens != ActiveLensPill.Z5 -> "$midTeleInt"
            !has10xPill && z >= 9.95f -> "${z.roundToInt()}×"
            abs(z - midTelePreset) >= 0.25f -> String.format(Locale.ITALY, "%.1f×", z)
            else -> "${midTeleInt}×"
        }
        if (binding.btnLens5x.text != lens5Label) binding.btnLens5x.text = lens5Label

        val lens10Label = when {
            activeLens != ActiveLensPill.Z10 -> "10"
            z >= 10.5f -> "${z.roundToInt()}×"
            else -> "10×"
        }
        if (binding.btnLens10x.text != lens10Label) binding.btnLens10x.text = lens10Label

        // Testo scuro solo sulla pillola attiva, bianco sulle inattive; la pillola bianca scorre sotto via SlidingLensCapsuleDrawable
        setLensTextStyle(binding.btnLens05x, activeLens == ActiveLensPill.Z05)
        setLensTextStyle(binding.btnLens1x, activeLens == ActiveLensPill.Z1)
        setLensTextStyle(binding.btnLens2x, activeLens == ActiveLensPill.Z2)
        setLensTextStyle(binding.btnLens5x, activeLens == ActiveLensPill.Z5)
        setLensTextStyle(binding.btnLens10x, activeLens == ActiveLensPill.Z10)

        val activeRearBtn = when (activeLens) {
            ActiveLensPill.Z05 -> binding.btnLens05x
            ActiveLensPill.Z1 -> binding.btnLens1x
            ActiveLensPill.Z2 -> binding.btnLens2x
            ActiveLensPill.Z5 -> binding.btnLens5x
            ActiveLensPill.Z10, ActiveLensPill.Z120 -> binding.btnLens10x
        }
        val stateKey = (activeLens.ordinal * 31) +
            (if (has05xPill) 1 else 0) +
            (if (has5xPill) 2 else 0) +
            (if (has10xPill) 4 else 0)
        val stateChanged = stateKey != lastLensUiActiveStateKey

        if (pillLayoutChanged && morphSnap != null) {
            suppressNextLensPillAnim = false
            startSmoothLensCapsuleMorph(morphSnap, activeRearBtn)
        } else {
            if (pillLayoutChanged) {
                lensPillIndicatorAnimator?.cancel()
                lensPillIndicatorAnimator = null
                suppressNextLensPillAnim = true
                syncZoomBarRowSymmetry()
            }
            moveLensPillIndicatorTo(
                activeRearBtn,
                animate = stateChanged && !pillLayoutChanged && lastLensUiActiveStateKey != Int.MIN_VALUE
            )
            if (pillLayoutChanged) {
                val capsuleView = binding.lensCapsule
                capsuleView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        if (capsuleView.viewTreeObserver.isAlive) {
                            capsuleView.viewTreeObserver.removeOnPreDrawListener(this)
                        }
                        syncZoomBarRowSymmetry()
                        syncZoomWheelLengthToCapsule()
                        if (lensPillIndicatorAnimator?.isRunning != true && !isLensCapsuleMorphRunning) {
                            snapLensIndicatorToActiveButton()
                        }
                        return true
                    }
                })
                capsuleView.requestLayout()
            }
        }

        if (stateChanged) {
            lastLensUiActiveStateKey = stateKey
            if (binding.zoomWheelView.visibility == View.VISIBLE) {
                syncZoomWheelLengthToCapsule()
            }
            if (!isVideoMode && isSettingsPanelVisible) {
                updateSettingsPanelUi()
            }
        }
    }

    private fun setPillStyle(view: TextView, active: Boolean) {
        if (pillActiveState[view] == active) return
        pillActiveState[view] = active
        if (active) {
            view.setBackgroundResource(R.drawable.bg_pill_active)
            view.setTextColor(ContextCompat.getColor(this, R.color.ink_dark))
        } else {
            view.setBackgroundResource(R.drawable.bg_pill)
            view.setTextColor(ContextCompat.getColor(this, R.color.white))
        }
    }

    private fun selectProTab(tab: ProTab) {
        selectedProTab = tab
        updateProTabStyles()
        syncSeekBarToCurrentTab()
    }

    private fun updateProTabStyles() {
        setPillStyle(binding.tabIso, selectedProTab == ProTab.ISO)
        setPillStyle(binding.tabShutter, selectedProTab == ProTab.SHUTTER)
        setPillStyle(binding.tabFocus, selectedProTab == ProTab.FOCUS)
        setPillStyle(binding.tabEv, selectedProTab == ProTab.EV)
        setPillStyle(binding.tabWb, selectedProTab == ProTab.WB)
    }

    private fun updateProTabLabels() {
        binding.tabIso.text = "ISO\n${manualIso?.toString() ?: "Auto"}"
        binding.tabShutter.text = "Tempo\n${manualShutterNs?.let { formatShutter(it) } ?: "Auto"}"
        binding.tabFocus.text = "Fuoco\n${manualFocusDist?.let { String.format(Locale.US, "%.1f", it) } ?: "Auto"}"
        val evVal = evCompensation * evStep
        binding.tabEv.text = String.format(Locale.US, "Luce\n%+.1f", evVal)
        binding.tabWb.text = "Bianco\n${wbModes[wbModeIndex].first}"
    }

    private fun syncSeekBarToCurrentTab() {
        when (selectedProTab) {
            ProTab.ISO -> {
                binding.proSeekBar.max = 100
                val progress = if (manualIso == null) {
                    0
                } else {
                    val ratio = (manualIso!! - isoRange.lower).toFloat() / max(1, isoRange.upper - isoRange.lower)
                    (1 + (ratio * 99f).roundToInt()).coerceIn(1, 100)
                }
                binding.proSeekBar.progress = progress
                binding.tvProParamLabel.text = "ISO: ${manualIso?.toString() ?: "Auto"}"
            }
            ProTab.SHUTTER -> {
                val validShutters = getValidShutterValues()
                binding.proSeekBar.max = validShutters.size
                val idx = manualShutterNs?.let { ns ->
                    validShutters.indexOfFirst { it >= ns }.takeIf { it >= 0 }?.plus(1) ?: 0
                } ?: 0
                binding.proSeekBar.progress = idx
                binding.tvProParamLabel.text = "Tempo: ${manualShutterNs?.let { formatShutter(it) } ?: "Auto"}"
            }
            ProTab.FOCUS -> {
                binding.proSeekBar.max = 100
                val progress = if (manualFocusDist == null || minFocusDistance <= 0f) {
                    0
                } else {
                    val ratio = (manualFocusDist!! / minFocusDistance).coerceIn(0f, 1f)
                    (1 + (ratio * 99f).roundToInt()).coerceIn(1, 100)
                }
                binding.proSeekBar.progress = progress
                val focusText = manualFocusDist?.let {
                    if (it <= 0.05f) "Infinito" else String.format(Locale.US, "%.2f D", it)
                } ?: "Auto"
                binding.tvProParamLabel.text = "Fuoco: $focusText"
            }
            ProTab.EV -> {
                val span = max(1, evRange.upper - evRange.lower)
                binding.proSeekBar.max = span
                binding.proSeekBar.progress = (evCompensation - evRange.lower).coerceIn(0, span)
                binding.tvProParamLabel.text = String.format(Locale.US, "Luminosità: %+.1f EV", evCompensation * evStep)
            }
            ProTab.WB -> {
                binding.proSeekBar.max = wbModes.size - 1
                binding.proSeekBar.progress = wbModeIndex
                binding.tvProParamLabel.text = "Bilanciamento bianco: ${wbModes[wbModeIndex].first}"
            }
        }
    }

    private fun applySeekBarProgress(progress: Int) {
        when (selectedProTab) {
            ProTab.ISO -> {
                manualIso = if (progress == 0) {
                    null
                } else {
                    val ratio = (progress - 1) / 99f
                    val curved = ratio * ratio
                    val rawVal = isoRange.lower + ((isoRange.upper - isoRange.lower) * curved).roundToInt()
                    ((rawVal + 25) / 50 * 50).coerceIn(isoRange.lower, isoRange.upper)
                }
                binding.tvProParamLabel.text = "ISO: ${manualIso?.toString() ?: "Auto"}"
            }
            ProTab.SHUTTER -> {
                val validShutters = getValidShutterValues()
                manualShutterNs = if (progress == 0 || validShutters.isEmpty()) {
                    null
                } else {
                    validShutters[(progress - 1).coerceIn(0, validShutters.lastIndex)]
                }
                binding.tvProParamLabel.text = "Tempo: ${manualShutterNs?.let { formatShutter(it) } ?: "Auto"}"
            }
            ProTab.FOCUS -> {
                if (progress == 0 || minFocusDistance <= 0f) {
                    manualFocusDist = null
                    binding.tvProParamLabel.text = "Fuoco: Auto"
                } else {
                    val ratio = (progress - 1) / 99f
                    manualFocusDist = ratio * minFocusDistance
                    val label = if (manualFocusDist!! <= 0.05f) "Infinito" else String.format(Locale.US, "%.2f D", manualFocusDist!!)
                    binding.tvProParamLabel.text = "Fuoco: $label"
                }
            }
            ProTab.EV -> {
                evCompensation = (evRange.lower + progress).coerceIn(evRange.lower, evRange.upper)
                binding.tvProParamLabel.text = String.format(Locale.US, "Luminosità: %+.1f EV", evCompensation * evStep)
            }
            ProTab.WB -> {
                wbModeIndex = progress.coerceIn(0, wbModes.lastIndex)
                binding.tvProParamLabel.text = "Bilanciamento bianco: ${wbModes[wbModeIndex].first}"
            }
        }
        updateProTabLabels()
        applyCamera2ProControls()
        if (isStylesPanelVisible) {
            updateStylesPanelUi()
        } else {
            updateStylesToggleButtonUi()
        }
    }

    private fun getValidShutterValues(): List<Long> {
        return shutterValuesNs.filter { it in exposureTimeRange.lower..exposureTimeRange.upper }
    }

    /** Il flash misura da solo la scena: con ISO, tempo o posa lunga decisi a mano resta spento. */
    private fun flashAllowed(): Boolean = manualExposureNow() == null && currentPhotoMode != PhotoMode.LONG_EXPOSURE

    private fun mapImageCaptureFlashMode(): Int = if (!flashAllowed()) ImageCapture.FLASH_MODE_OFF else when (flashMode) {
        FlashMode.OFF, FlashMode.TORCH -> ImageCapture.FLASH_MODE_OFF
        FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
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

    private fun buildDefaultStatusText(
        usedVideoFpsFallback: Boolean = false,
        isNightVideoActive: Boolean = (isVideoMode && currentVideoSubMode == VideoSubMode.NIGHT),
        effectiveVideoFps: Int = videoFps
    ): String {
        val sensorTag = if (!isFrontCamera && selectedRearSensor != RearSensorSlot.AUTO) {
            " • Sensore ${selectedRearSensor.shortLabel}"
        } else {
            ""
        }
        val oisTag = if (supportsOis && opticalStabilizationEnabled) " • OIS" else ""
        val codecTag = if (isVideoMode && activeVideoUsingHevc) " • H.265" else ""
        return if (isMagicCaptureMode) {
            val boostTag = if (magicVideoBoostEnabled) " • Boost 4K HDR" else ""
            val stableTag = if (magicProStableEnabled) " • Pro Stable" else ""
            "GcamPro • ✦ Magic Capture$boostTag$stableTag$sensorTag"
        } else if (isVideoMode) {
            // Risoluzione e fps veri della sessione, non quelli scelti nel menu
            val res = when (videoCapture?.selectedQuality) {
                Quality.UHD -> "4K"
                Quality.FHD -> "1080p"
                Quality.HD -> "720p"
                Quality.SD -> "480p"
                else -> if (videoTargetSize().first >= 3840) "4K" else "1080p"
            }
            val lockedFps = activeVideoLockedFpsRange?.upper
            if (usedVideoFpsFallback) {
                "GcamPro • ${currentVideoSubMode.label} $res$codecTag$sensorTag$oisTag"
            } else if (isNightVideoActive) {
                "GcamPro • Video Notturno $res ${effectiveVideoFps}fps$codecTag$sensorTag$oisTag"
            } else {
                val possibleFps = realVideoFps()
                val why = if (lockedFps != null && lockedFps < possibleFps) " (poca luce)" else ""
                "GcamPro • ${currentVideoSubMode.label} $res ${lockedFps ?: possibleFps}fps$why$codecTag$sensorTag$oisTag"
            }
        } else {
            val highRes = shouldUseHighResPhotoCapture() && currentPhotoMode != PhotoMode.PORTRAIT && currentPhotoMode != PhotoMode.MACRO
            val resLabel = (if (highRes) null else realPhotoMpLabel())
                ?: if (!isFrontCamera && (currentPhotoMode == PhotoMode.PORTRAIT || currentPhotoMode == PhotoMode.MACRO)) activePixelLensProfile.rearStandardLabel else getCurrentPhotoMpLabel()
            val rawLabel = if (rawDngEnabled && currentSensorSupportsRaw) " • RAW+JPG" else ""
            val hdrPlusLabel = when {
                currentPhotoMode == PhotoMode.NIGHT && activeExtensionMode == ExtensionMode.NIGHT -> " • Night Sight"
                currentPhotoMode == PhotoMode.NIGHT -> " • OIS+"
                (activeExtensionMode == ExtensionMode.AUTO || activeExtensionMode == ExtensionMode.HDR) && currentPhotoMode == PhotoMode.STANDARD -> " • HDR+"
                else -> ""
            }
            val portraitLabel = when {
                currentPhotoMode == PhotoMode.PORTRAIT -> " • Sfocato ${portraitBlurLevel.apertureLabel}"
                isRearUwMacroMode() -> " • UW"
                else -> ""
            }
            val uhdrActiveNow = !rawDngEnabled && ultraHdrEnabled && supportsUltraHdr && (currentPhotoMode == PhotoMode.STANDARD || currentPhotoMode == PhotoMode.PORTRAIT) && (
                (currentPhotoMode == PhotoMode.STANDARD && shouldUseHighResPhotoCapture() && (supportsMaxResUltraHdr || activePhotoUsingUltraHdr || Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)) ||
                ((currentPhotoMode == PhotoMode.PORTRAIT || !shouldUseHighResPhotoCapture()) && (activePhotoUsingUltraHdr || Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
            )
            val uhdrLabel = if (uhdrActiveNow) " • Ultra HDR" else ""
            val shadowLabel = if (pixelShadowBoostEnabled && !rawDngEnabled && currentPhotoMode != PhotoMode.LONG_EXPOSURE) " • Ombre+" else ""
            "GcamPro • ${currentPhotoMode.label}$portraitLabel • $resLabel$hdrPlusLabel$uhdrLabel$shadowLabel$rawLabel$sensorTag$oisTag"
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
        binding.tvGalleryPlaceholder.visibility = View.VISIBLE
        setQuickShareDockVisible(false)
        updateQuickShareButtonState()
        val curStatus = binding.tvStatus.text?.toString().orEmpty()
        if (curStatus.contains("condividere", ignoreCase = true) ||
            curStatus.contains("salvat", ignoreCase = true)
        ) {
            showStatus(buildDefaultStatusText())
        }
    }

    private fun verifyOrRefreshLastSavedMedia() {
        val currentUri = lastSavedUri ?: return
        runPhotoJob {
            if (isMediaUriValidAndNotTrashed(currentUri)) return@runPhotoJob
            val fallback = queryLatestValidAppMedia()
            runOnUiThread {
                if (lastSavedUri != currentUri) return@runOnUiThread
                if (fallback != null) {
                    val (nextUri, nextMime) = fallback
                    lastSavedUri = nextUri
                    lastSavedMimeType = nextMime
                    setQuickShareDockVisible(false)
                    updateQuickShareButtonState()
                    if (nextMime.startsWith("video/")) {
                        loadVideoThumbnail(nextUri)
                    } else {
                        loadPhotoThumbnail(nextUri)
                    }
                    val curStatus = binding.tvStatus.text?.toString().orEmpty()
                    if (curStatus.contains("condividere", ignoreCase = true) ||
                        curStatus.contains("salvat", ignoreCase = true)
                    ) {
                        showStatus(buildDefaultStatusText())
                    }
                } else {
                    clearGalleryThumbnailAndResetUi()
                }
            }
        }
    }

    private fun showStatus(msg: String) {
        runOnUiThread {
            binding.tvStatus.text = msg
        }
    }
}
