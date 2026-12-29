package com.nico.pixelprocam

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Motore Camera2 Logical Multi-Camera Dual-Stream stile Google Camera (Strada 1):
 * apre in parallelo nella stessa sessione hardware due stream reali:
 *  1) Stream logico principale (15x..30x hardware + GPU 30x..120x) su mainTextureView (+ JPEG/Video).
 *  2) Stream fisico ampio dedicato (Tele 5x nativo oppure Principale 1x con crop pulito ~2.6x)
 *     inviato direttamente su pipTextureView nel riquadro PiP -> video live nitido e fluido, ZERO scie!
 *
 * Include auto-verifica runtime via CaptureResult (se un HAL ignorasse il physical zoom key sul tele,
 * passa automaticamente al sensore Principale 1x) e fallback automatico verso CameraX se non supportato.
 */
class DualStreamZoomController(
    private val context: Context,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onDualStreamReady(pipOpticalZoom: Float, pipSensorTag: String)
        fun onFirstMainFrameRendered()
        fun onDualStreamUnavailable(reason: String)
        fun onTelemetryFrame(
            iso: Int?,
            exposureNs: Long?,
            aperture: Float?,
            physicalId: String?,
            wbGains: RggbChannelVector?,
            frameDurationNs: Long?,
            reportedFpsRange: Range<Int>?
        )
        fun onPhotoCaptured(uri: Uri?, errorMessage: String?)
        fun onVideoRecordingStarted()
        fun onVideoRecordingFinalized(uri: Uri?, errorMessage: String?)
    }

    data class SessionParams(
        val logicalCameraId: String,
        val mainPhysicalId: String?,
        val telePhysicalId: String?,
        val teleOpticalZoom: Float,
        val isVideoMode: Boolean,
        val prefer16x9: Boolean,
        val preferHighResPhoto: Boolean,
        val initialHwZoom: Float,
        val displayRotation: Int,
        val videoWidth: Int,
        val videoHeight: Int,
        val videoFps: Int,
        val videoBitrateBps: Int,
        val useHevcVideo: Boolean,
        val maxMediaQuality: Boolean
    )

    data class ControlState(
        val hwZoom: Float,
        val evCompensation: Int,
        val manualIso: Int?,
        val manualShutterNs: Long?,
        val manualFocusDist: Float?,
        val wbMode: Int,
        val continuousAf: Boolean,
        val oisEnabled: Boolean,
        val previewStabEnabled: Boolean,
        val monochromeEffect: Boolean,
        val targetFpsRange: Range<Int>?,
        val disablePreviewEdge: Boolean,
        val lockAwb: Boolean,
        val torchEnabled: Boolean,
        val flashModeOrdinal: Int // 0=OFF, 1=AUTO, 2=ON, 3=TORCH
    )

    private data class PipCandidate(
        val physicalId: String,
        val tag: String,
        val physicalZoomToRequest: Float,
        val viewExtraCropScale: Float,
        val effectiveDisplayZoom: Float,
        val isTeleSensor: Boolean,
        val activeArray: Rect?
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val cameraOpenCloseLock = Semaphore(1)

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var stillImageReader: ImageReader? = null

    private var mainTextureView: TextureView? = null
    private var pipTextureView: TextureView? = null
    private var mainSurface: Surface? = null
    private var pipSurface: Surface? = null

    private var activeParams: SessionParams? = null
    private var activeControlState: ControlState? = null
    private var logicalChars: CameraCharacteristics? = null
    private var candidates: List<PipCandidate> = emptyList()
    private var candidateIndex: Int = 0
    private var activeCandidate: PipCandidate? = null

    private var mainPreviewSize: Size = Size(1440, 1080)
    private var pipPreviewSize: Size = Size(640, 480)
    private var sensorOrientationDeg: Int = 90
    private var maxLogicalZoom: Float = 30.0f
    private var minLogicalZoom: Float = 0.5f
    private var logicalActiveArray: Rect = Rect(0, 0, 4000, 3000)

    private var supportsPhysicalZoomKey: Boolean = false
    private var supportsPhysicalCropKey: Boolean = false
    private var antiFlickerMode: Int? = null
    private var supportsFastNr: Boolean = false
    private var supportsHqNr: Boolean = false
    private var supportsFastEdge: Boolean = false
    private var supportsEdgeOff: Boolean = false
    private var supportsOis: Boolean = false
    private var supportsPreviewStab: Boolean = false
    private var supportsAwbLock: Boolean = false
    private var supportsFlash: Boolean = false
    private var afRegionWeight: MeteringRectangle? = null
    private var aeRegionWeight: MeteringRectangle? = null
    private var afLockedByUser: Boolean = false
    private var aeLockedByUser: Boolean = false

    @Volatile var isActive: Boolean = false
        private set
    @Volatile var isOpening: Boolean = false
        private set
    @Volatile var isRecordingVideo: Boolean = false
        private set
    @Volatile var activePipOpticalZoom: Float = 5.0f
        private set

    private var firstMainFrameNotified: Boolean = false
    private var teleZoomVerifyCount: Int = 0
    private var teleZoomBadHits: Int = 0
    private var sessionGeneration: Int = 0

    // Registrazione video MediaRecorder opzionale dentro la sessione dual-stream
    private var mediaRecorder: MediaRecorder? = null
    private var recorderSurface: Surface? = null
    private var recordingPfd: ParcelFileDescriptor? = null
    private var recordingUri: Uri? = null

    // Se il thread è già stato chiuso l'evento si gestisce sul posto: una fotocamera aperta in ritardo va richiusa
    private val bgExecutor: Executor = Executor { cmd ->
        if (bgHandler?.post(cmd) != true) cmd.run()
    }

    companion object {
        /** Motivo passeggero: la fotocamera è stata presa da un'altra app o dal blocco dello schermo. */
        const val DISCONNECTED = "Fotocamera disconnessa"

        /**
         * Controllo rapido prima di provare ad aprire il dual-stream:
         * richiede LOGICAL_MULTI_CAMERA con almeno 2 physicalCameraIds esposti (es. Pixel 8/9/10/11 Pro/XL).
         */
        fun isDevicePotentiallySupported(
            context: Context,
            logicalCameraId: String?,
            mainPhysicalId: String?,
            telePhysicalId: String?
        ): Boolean {
            if (logicalCameraId == null) return false
            val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            return try {
                val chars = camManager.getCameraCharacteristics(logicalCameraId)
                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                if (!caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) {
                    return false
                }
                val physIds = chars.physicalCameraIds
                if (physIds.size < 2) return false
                val hasKnown = (telePhysicalId != null && telePhysicalId in physIds) ||
                    (mainPhysicalId != null && mainPhysicalId in physIds)
                hasKnown || physIds.isNotEmpty()
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun startBackgroundThread() {
        if (bgThread == null) {
            val t = HandlerThread("GcamPro-DualStream").apply { start() }
            bgThread = t
            bgHandler = Handler(t.looper)
        }
    }

    private fun stopBackgroundThread() {
        val t = bgThread
        bgThread = null
        bgHandler = null
        if (t != null) {
            t.quitSafely()
            try {
                t.join(500L)
            } catch (_: InterruptedException) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(
        mainView: TextureView,
        pipView: TextureView,
        params: SessionParams,
        initialControls: ControlState
    ) {
        closeSync()
        startBackgroundThread()

        val gen = ++sessionGeneration
        isOpening = true
        isActive = false
        firstMainFrameNotified = false
        teleZoomVerifyCount = 0
        teleZoomBadHits = 0
        mainTextureView = mainView
        pipTextureView = pipView
        activeParams = params
        activeControlState = initialControls
        afRegionWeight = null
        aeRegionWeight = null
        afLockedByUser = false
        aeLockedByUser = false

        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (camManager == null) {
            failStart(gen, "CameraManager non disponibile")
            return
        }

        val chars = try {
            camManager.getCameraCharacteristics(params.logicalCameraId)
        } catch (e: Exception) {
            failStart(gen, "Caratteristiche camera non leggibili: ${e.message}")
            return
        }
        logicalChars = chars
        inspectLogicalCharacteristics(chars, camManager, params)

        if (candidates.isEmpty()) {
            failStart(gen, "Nessun sensore fisico PiP disponibile")
            return
        }
        candidateIndex = 0

        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val mainTarget = if (params.isVideoMode || params.prefer16x9) Size(1920, 1080) else Size(1440, 1080)
        val availableMainSizes = streamMap?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        mainPreviewSize = pickBestSize(availableMainSizes, mainTarget, params.isVideoMode || params.prefer16x9)

        installTextureListeners(mainView, pipView, gen)
        tryOpenWhenSurfacesReady(gen)
    }

    private fun inspectLogicalCharacteristics(
        chars: CameraCharacteristics,
        camManager: CameraManager,
        params: SessionParams
    ) {
        sensorOrientationDeg = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        logicalActiveArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            minLogicalZoom = zRange?.lower ?: 0.5f
            maxLogicalZoom = zRange?.upper ?: 30.0f
        } else {
            minLogicalZoom = 1.0f
            maxLogicalZoom = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 20.0f
        }

        val physKeys = chars.availablePhysicalCameraRequestKeys.orEmpty()
        supportsPhysicalZoomKey = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            physKeys.any { it == CaptureRequest.CONTROL_ZOOM_RATIO }
        supportsPhysicalCropKey = physKeys.any { it == CaptureRequest.SCALER_CROP_REGION }

        antiFlickerMode = CameraFacts.antiFlicker(
            context, chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
        )

        val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
        supportsFastNr = nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST)
        supportsHqNr = nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)

        val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
        supportsFastEdge = edgeModes.contains(CameraMetadata.EDGE_MODE_FAST)
        supportsEdgeOff = edgeModes.contains(CameraMetadata.EDGE_MODE_OFF)

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
        supportsOis = oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)

        val stabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
        supportsPreviewStab = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            stabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)

        supportsAwbLock = chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
        supportsFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

        // Costruisce la lista ordinata di candidati fisici per il PiP live:
        // 1) Tele 5x nativo (zero parallasse, FOV ~5x esatto come Google Camera) se supporta physical key zoom/crop
        // 2) Main 1x fisico (sempre indipendente dal tele 15x-30x!) con crop pulito ~2.6x
        // 3) Tele 5x anche senza physical key (verificato poi via CaptureResult)
        val physIds = chars.physicalCameraIds
        val list = mutableListOf<PipCandidate>()

        val teleId = params.telePhysicalId?.takeIf { it in physIds }
        val mainId = params.mainPhysicalId?.takeIf { it in physIds }

        val teleActiveArray = teleId?.let {
            try { camManager.getCameraCharacteristics(it).get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) } catch (_: Exception) { null }
        }
        val mainActiveArray = mainId?.let {
            try { camManager.getCameraCharacteristics(it).get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) } catch (_: Exception) { null }
        }

        val teleZoomVal = params.teleOpticalZoom.coerceIn(2.0f, 6.0f)

        if (teleId != null && (supportsPhysicalZoomKey || supportsPhysicalCropKey)) {
            list.add(
                PipCandidate(
                    physicalId = teleId,
                    tag = "Tele ${teleZoomVal.roundToInt()}x",
                    physicalZoomToRequest = 1.0f,
                    viewExtraCropScale = 1.0f,
                    effectiveDisplayZoom = teleZoomVal,
                    isTeleSensor = true,
                    activeArray = teleActiveArray
                )
            )
        }

        if (mainId != null) {
            val useHwMainCrop = supportsPhysicalZoomKey
            val desiredMainZoom = 2.6f
            list.add(
                PipCandidate(
                    physicalId = mainId,
                    tag = "Wide 1x",
                    physicalZoomToRequest = if (useHwMainCrop) desiredMainZoom else 1.0f,
                    viewExtraCropScale = if (useHwMainCrop) 1.0f else desiredMainZoom,
                    effectiveDisplayZoom = desiredMainZoom,
                    isTeleSensor = false,
                    activeArray = mainActiveArray
                )
            )
        }

        if (teleId != null && !supportsPhysicalZoomKey && !supportsPhysicalCropKey) {
            list.add(
                PipCandidate(
                    physicalId = teleId,
                    tag = "Tele ${teleZoomVal.roundToInt()}x",
                    physicalZoomToRequest = 1.0f,
                    viewExtraCropScale = 1.0f,
                    effectiveDisplayZoom = teleZoomVal,
                    isTeleSensor = true,
                    activeArray = teleActiveArray
                )
            )
        }

        candidates = list
    }

    private fun installTextureListeners(mainView: TextureView, pipView: TextureView, gen: Int) {
        mainView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                if (gen != sessionGeneration) return
                applyMainTextureTransform()
                tryOpenWhenSurfacesReady(gen)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                if (gen != sessionGeneration) return
                applyMainTextureTransform()
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                if (gen != sessionGeneration) return
                if (!firstMainFrameNotified && isActive) {
                    firstMainFrameNotified = true
                    mainHandler.post {
                        if (gen == sessionGeneration) {
                            callbacks.onFirstMainFrameRendered()
                        }
                    }
                }
            }
        }

        // Il riquadro conserva l'ultima immagine della volta prima: si mostra solo quando arriva quella nuova
        pipView.alpha = 0f
        pipView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                if (gen != sessionGeneration) return
                applyPipTextureTransform()
                tryOpenWhenSurfacesReady(gen)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                if (gen != sessionGeneration) return
                applyPipTextureTransform()
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                if (gen == sessionGeneration && isActive && pipView.alpha < 1f) pipView.alpha = 1f
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryOpenWhenSurfacesReady(gen: Int) {
        if (gen != sessionGeneration || !isOpening) return
        val mView = mainTextureView ?: return
        val pView = pipTextureView ?: return
        if (!mView.isAvailable || !pView.isAvailable) return
        if (cameraDevice != null) return

        val params = activeParams ?: return
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return

        bgHandler?.post {
            if (gen != sessionGeneration || !isOpening || cameraDevice != null) return@post
            try {
                if (!cameraOpenCloseLock.tryAcquire(1200L, TimeUnit.MILLISECONDS)) {
                    failStart(gen, "Timeout acquisizione lock camera")
                    return@post
                }
                camManager.openCamera(
                    params.logicalCameraId,
                    bgExecutor,
                    object : CameraDevice.StateCallback() {
                        private var opening = true

                        /** Il permesso si restituisce una volta sola, anche se dopo l'apertura arriva una disconnessione. */
                        private fun openingDone() {
                            if (opening) {
                                opening = false
                                cameraOpenCloseLock.release()
                            }
                        }

                        override fun onOpened(camera: CameraDevice) {
                            openingDone()
                            if (gen != sessionGeneration) {
                                try { camera.close() } catch (_: Exception) {}
                                return
                            }
                            cameraDevice = camera
                            configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            openingDone()
                            try { camera.close() } catch (_: Exception) {}
                            if (cameraDevice === camera) cameraDevice = null
                            failStart(gen, DISCONNECTED)
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            openingDone()
                            try { camera.close() } catch (_: Exception) {}
                            if (cameraDevice === camera) cameraDevice = null
                            failStart(gen, "Errore apertura Camera2 ($error)")
                        }
                    }
                )
            } catch (e: Exception) {
                cameraOpenCloseLock.release()
                failStart(gen, "Eccezione apertura Camera2: ${e.message}")
            }
        }
    }

    private fun configureDualSessionForCurrentCandidate(gen: Int, includeRecorderSurface: Boolean) {
        try {
            configureDualSession(gen, includeRecorderSurface)
        } catch (e: Exception) {
            // Es. mirino distrutto o fotocamera persa a metà strada
            if (includeRecorderSurface) cleanupMediaRecorder(deleteEmptyFile = true)
            failStart(gen, "Configurazione oltre 15x non riuscita: ${e.message}")
        }
    }

    private fun configureDualSession(gen: Int, includeRecorderSurface: Boolean) {
        if (gen != sessionGeneration) return
        val dev = cameraDevice ?: return
        val params = activeParams ?: return
        val chars = logicalChars ?: return
        val mView = mainTextureView ?: return
        val pView = pipTextureView ?: return

        if (candidateIndex >= candidates.size) {
            failStart(gen, "Nessuna configurazione dual-stream supportata dall'HAL")
            return
        }

        val candidate = candidates[candidateIndex]
        activeCandidate = candidate
        teleZoomVerifyCount = 0
        teleZoomBadHits = 0

        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val physChars = try {
            camManager?.getCameraCharacteristics(candidate.physicalId)
        } catch (_: Exception) {
            null
        }
        val pipStreamMap = physChars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val pipTarget = if (params.isVideoMode || params.prefer16x9) Size(640, 360) else Size(640, 480)
        val pipSizes = pipStreamMap?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        pipPreviewSize = pickBestSize(pipSizes, pipTarget, params.isVideoMode || params.prefer16x9)

        val mainSt = mView.surfaceTexture
        val pipSt = pView.surfaceTexture
        if (mainSt == null || pipSt == null) {
            failStart(gen, "SurfaceTexture non pronte")
            return
        }

        mainSt.setDefaultBufferSize(mainPreviewSize.width, mainPreviewSize.height)
        pipSt.setDefaultBufferSize(pipPreviewSize.width, pipPreviewSize.height)

        mainSurface?.release()
        pipSurface?.release()
        val mSurf = Surface(mainSt)
        val pSurf = Surface(pipSt)
        mainSurface = mSurf
        pipSurface = pSurf

        val outputs = mutableListOf<OutputConfiguration>()
        outputs.add(OutputConfiguration(mSurf))
        outputs.add(OutputConfiguration(pSurf).apply {
            setPhysicalCameraId(candidate.physicalId)
        })

        // In Foto aggiungiamo un ImageReader JPEG logico per scatti diretti senza chiudere il dual-stream
        stillImageReader?.close()
        stillImageReader = null
        if (!params.isVideoMode) {
            val logicalStreamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = logicalStreamMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            val targetJpeg = when {
                params.preferHighResPhoto -> jpegSizes.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(4080, 3072)
                params.prefer16x9 -> pickBestSize(jpegSizes, Size(4032, 2268), prefer16x9 = true)
                else -> pickBestSize(jpegSizes, Size(4080, 3072), prefer16x9 = false)
            }
            val reader = ImageReader.newInstance(targetJpeg.width, targetJpeg.height, ImageFormat.JPEG, 2)
            stillImageReader = reader
            outputs.add(OutputConfiguration(reader.surface))
        } else if (includeRecorderSurface) {
            val recSurf = recorderSurface
            if (recSurf != null && recSurf.isValid) {
                outputs.add(OutputConfiguration(recSurf))
            }
        }

        val sessionCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (gen != sessionGeneration) {
                    try { session.close() } catch (_: Exception) {}
                    return
                }
                captureSession = session
                isOpening = false
                isActive = true
                activePipOpticalZoom = candidate.effectiveDisplayZoom

                mainHandler.post {
                    applyMainTextureTransform()
                    applyPipTextureTransform()
                    if (gen == sessionGeneration) {
                        callbacks.onDualStreamReady(candidate.effectiveDisplayZoom, candidate.tag)
                    }
                }

                updateRepeatingRequestInternal(includeRecorder = includeRecorderSurface)

                if (includeRecorderSurface) {
                    try {
                        mediaRecorder?.start()
                        isRecordingVideo = true
                        mainHandler.post {
                            if (gen == sessionGeneration) {
                                callbacks.onVideoRecordingStarted()
                            }
                        }
                    } catch (e: Exception) {
                        cleanupMediaRecorder(deleteEmptyFile = true)
                        mainHandler.post {
                            if (gen == sessionGeneration) {
                                callbacks.onVideoRecordingFinalized(null, "Errore avvio MediaRecorder: ${e.message}")
                            }
                        }
                        configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
                    }
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (gen != sessionGeneration) return
                if (includeRecorderSurface) {
                    cleanupMediaRecorder(deleteEmptyFile = true)
                    mainHandler.post {
                        callbacks.onVideoRecordingFinalized(null, "Sessione video dual-stream non supportata")
                    }
                    configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
                    return
                }
                candidateIndex++
                if (candidateIndex < candidates.size) {
                    configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
                } else {
                    failStart(gen, "Configurazione sessione dual-stream rifiutata dall'HAL")
                }
            }
        }

        val sessionConfig = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            bgExecutor,
            sessionCallback
        )

        // Pre-verifica nativa CameraDevice API 29+: salta subito candidati non accettati dall'HAL
        val supported = try {
            dev.isSessionConfigurationSupported(sessionConfig)
        } catch (_: Exception) {
            true
        }
        if (!supported) {
            if (includeRecorderSurface) {
                cleanupMediaRecorder(deleteEmptyFile = true)
                mainHandler.post {
                    callbacks.onVideoRecordingFinalized(null, "Registrazione dual-stream non supportata")
                }
                configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
                return
            }
            candidateIndex++
            if (candidateIndex < candidates.size) {
                configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
            } else {
                failStart(gen, "SessionConfiguration dual-stream non supportata")
            }
            return
        }

        try {
            captureSession?.close()
            captureSession = null
            dev.createCaptureSession(sessionConfig)
        } catch (e: Exception) {
            if (includeRecorderSurface) {
                cleanupMediaRecorder(deleteEmptyFile = true)
                mainHandler.post {
                    callbacks.onVideoRecordingFinalized(null, "Errore sessione video: ${e.message}")
                }
                configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
                return
            }
            candidateIndex++
            if (candidateIndex < candidates.size) {
                configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
            } else {
                failStart(gen, "createCaptureSession fallito: ${e.message}")
            }
        }
    }

    private fun buildPreviewOrRecordRequest(
        dev: CameraDevice,
        includeRecorder: Boolean
    ): CaptureRequest? {
        val mSurf = mainSurface ?: return null
        val pSurf = pipSurface ?: return null
        val candidate = activeCandidate ?: return null
        val ctrl = activeControlState ?: return null
        val params = activeParams ?: return null

        val template = if (includeRecorder || params.isVideoMode) {
            CameraDevice.TEMPLATE_RECORD
        } else {
            CameraDevice.TEMPLATE_PREVIEW
        }

        val builder = try {
            dev.createCaptureRequest(template, setOf(candidate.physicalId))
        } catch (_: Exception) {
            dev.createCaptureRequest(template)
        }

        builder.addTarget(mSurf)
        builder.addTarget(pSurf)
        if (includeRecorder) {
            val recSurf = recorderSurface
            if (recSurf != null && recSurf.isValid) {
                builder.addTarget(recSurf)
            }
        }

        applyControlStateToBuilder(builder, ctrl, candidate, forStillCapture = false)
        return builder.build()
    }

    private fun applyControlStateToBuilder(
        builder: CaptureRequest.Builder,
        ctrl: ControlState,
        candidate: PipCandidate,
        forStillCapture: Boolean
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)

        // Zoom logico principale (15x..30x hardware)
        val clampedZoom = ctrl.hwZoom.coerceIn(minLogicalZoom, maxLogicalZoom)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom)
        } else {
            builder.set(CaptureRequest.SCALER_CROP_REGION, computeCropRect(logicalActiveArray, clampedZoom))
        }

        // Mantieni lo stream fisico PiP sul suo campo visivo ampio nativo (indipendente dallo zoom logico!)
        if (!forStillCapture) {
            try {
                if (supportsPhysicalZoomKey && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    builder.setPhysicalCameraKey(
                        CaptureRequest.CONTROL_ZOOM_RATIO,
                        candidate.physicalZoomToRequest,
                        candidate.physicalId
                    )
                }
                if (supportsPhysicalCropKey && candidate.activeArray != null) {
                    val physCrop = if (!supportsPhysicalZoomKey && candidate.physicalZoomToRequest > 1.05f) {
                        computeCropRect(candidate.activeArray, candidate.physicalZoomToRequest)
                    } else {
                        candidate.activeArray
                    }
                    builder.setPhysicalCameraKey(
                        CaptureRequest.SCALER_CROP_REGION,
                        physCrop,
                        candidate.physicalId
                    )
                }
            } catch (_: Exception) {
            }
        }

        // Esposizione Auto o Manuale
        val isManualExp = ctrl.manualIso != null || ctrl.manualShutterNs != null
        if (isManualExp) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            ctrl.manualIso?.let { builder.set(CaptureRequest.SENSOR_SENSITIVITY, it) }
            ctrl.manualShutterNs?.let { builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
        } else {
            val aeMode = when {
                forStillCapture && supportsFlash && ctrl.flashModeOrdinal == 2 -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                forStillCapture && supportsFlash && ctrl.flashModeOrdinal == 1 -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ctrl.evCompensation)
            if (aeLockedByUser) {
                builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
            }
        }

        // Torcia / Flash
        if (supportsFlash) {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (ctrl.torchEnabled || ctrl.flashModeOrdinal == 3) {
                    CaptureRequest.FLASH_MODE_TORCH
                } else {
                    CaptureRequest.FLASH_MODE_OFF
                }
            )
        }

        // Range FPS rigido (solo sul flusso live)
        if (!forStillCapture && !isManualExp && ctrl.targetFpsRange != null) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, ctrl.targetFpsRange)
        }

        antiFlickerMode?.let { builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, it) }

        // Bilanciamento bianco + blocco AWB, solo con i modi che questa fotocamera dichiara
        CameraChoices.supported(
            logicalChars?.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES), ctrl.wbMode, CameraMetadata.CONTROL_AWB_MODE_AUTO
        )?.let { builder.set(CaptureRequest.CONTROL_AWB_MODE, it) }
        if (supportsAwbLock && ctrl.wbMode == CaptureRequest.CONTROL_AWB_MODE_AUTO) {
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, ctrl.lockAwb)
        }

        // Focus manuale o continuo
        if (ctrl.manualFocusDist != null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, ctrl.manualFocusDist)
        } else {
            val afMode = when {
                !ctrl.continuousAf -> CaptureRequest.CONTROL_AF_MODE_AUTO
                activeParams?.isVideoMode == true -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            CameraChoices.supported(
                logicalChars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES), afMode,
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE, CameraMetadata.CONTROL_AF_MODE_AUTO
            )?.let { builder.set(CaptureRequest.CONTROL_AF_MODE, it) }
            afRegionWeight?.let { builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it)) }
            aeRegionWeight?.let { builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it)) }
        }

        // OIS + Preview Stabilization
        if (supportsOis) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (ctrl.oisEnabled) CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            )
        }
        if (!forStillCapture && supportsPreviewStab && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                if (ctrl.previewStabEnabled) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
        }

        // Effetto B&N hardware se attivo
        builder.set(
            CaptureRequest.CONTROL_EFFECT_MODE,
            if (ctrl.monochromeEffect) CaptureRequest.CONTROL_EFFECT_MODE_MONO else CaptureRequest.CONTROL_EFFECT_MODE_OFF
        )

        // ISP NR & Edge calibrati (FAST/OFF sul flusso live anti-impastamento, HQ sullo scatto foto)
        if (forStillCapture) {
            if (supportsHqNr) builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            if (supportsFastEdge) builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
        } else {
            if (supportsFastNr) builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
            if (ctrl.disablePreviewEdge && supportsEdgeOff) {
                builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
            } else if (supportsFastEdge) {
                builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
            }
        }
    }

    private fun updateRepeatingRequestInternal(includeRecorder: Boolean = isRecordingVideo) {
        val dev = cameraDevice ?: return
        val session = captureSession ?: return
        val gen = sessionGeneration
        val request = try {
            buildPreviewOrRecordRequest(dev, includeRecorder)
        } catch (_: Exception) {
            null
        } ?: return

        try {
            session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    if (gen != sessionGeneration) return

                    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                    val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                    val ap = result.get(CaptureResult.LENS_APERTURE)
                    val physId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                    val wb = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
                    val dur = result.get(CaptureResult.SENSOR_FRAME_DURATION)
                    val fpsR = result.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)

                    callbacks.onTelemetryFrame(iso, exp, ap, physId, wb, dur, fpsR)

                    // Auto-verifica del PiP Tele: se un HAL ignorasse il physical zoom key e zoomasse anche il PiP,
                    // passa automaticamente al candidato successivo (Main 1x indipendente)!
                    verifyTelePipWideFov(gen, result)
                }
            }, bgHandler)
        } catch (_: Exception) {
        }
    }

    private fun verifyTelePipWideFov(gen: Int, result: TotalCaptureResult) {
        val cand = activeCandidate ?: return
        if (!cand.isTeleSensor || isRecordingVideo) return
        if (teleZoomVerifyCount >= 12) return

        val physResult: CaptureResult? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            result.physicalCameraTotalResults[cand.physicalId]
        } else {
            @Suppress("DEPRECATION")
            result.physicalCameraResults[cand.physicalId]
        }
        if (physResult == null) return

        teleZoomVerifyCount++
        var appearsCropped = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val reportedZoom = physResult.get(CaptureResult.CONTROL_ZOOM_RATIO)
            if (reportedZoom != null && reportedZoom > 2.2f) {
                appearsCropped = true
            }
        }
        val activeArr = cand.activeArray
        val crop = physResult.get(CaptureResult.SCALER_CROP_REGION)
        if (!appearsCropped && activeArr != null && crop != null && activeArr.width() > 0) {
            val cropRatio = activeArr.width().toFloat() / crop.width().coerceAtLeast(1).toFloat()
            if (cropRatio > 2.2f) {
                appearsCropped = true
            }
        }
        if (appearsCropped) {
            teleZoomBadHits++
        }

        if (teleZoomVerifyCount >= 8 && teleZoomBadHits >= 5 && (candidateIndex + 1) < candidates.size) {
            teleZoomVerifyCount = 99
            candidateIndex++
            bgHandler?.post {
                if (gen == sessionGeneration && isActive && !isRecordingVideo) {
                    configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
                }
            }
        }
    }

    fun setZoomRatio(hwZoom: Float) {
        val cur = activeControlState ?: return
        val clamped = hwZoom.coerceIn(minLogicalZoom, maxLogicalZoom)
        if (abs(cur.hwZoom - clamped) < 0.002f) return
        activeControlState = cur.copy(hwZoom = clamped)
        if (!isActive) return
        bgHandler?.post {
            if (isActive) updateRepeatingRequestInternal()
        }
    }

    fun updateControls(newState: ControlState) {
        activeControlState = newState
        if (!isActive) return
        bgHandler?.post {
            if (isActive) updateRepeatingRequestInternal()
        }
    }

    fun triggerAfAe(normX: Float, normY: Float, lockAfAe: Boolean) {
        if (!isActive) return
        val clampedX = normX.coerceIn(0.05f, 0.95f)
        val clampedY = normY.coerceIn(0.05f, 0.95f)

        val dispRot = activeParams?.displayRotation ?: Surface.ROTATION_0
        val (sx, sy) = when (dispRot) {
            Surface.ROTATION_90 -> Pair(clampedX, clampedY)
            Surface.ROTATION_270 -> Pair(1f - clampedX, 1f - clampedY)
            Surface.ROTATION_180 -> Pair(1f - clampedY, clampedX)
            else -> Pair(clampedY, 1f - clampedX)
        }
        val arr = logicalActiveArray
        val cx = (arr.left + sx * arr.width()).roundToInt()
        val cy = (arr.top + sy * arr.height()).roundToInt()
        val halfW = (arr.width() * 0.09f).roundToInt().coerceAtLeast(32)
        val halfH = (arr.height() * 0.09f).roundToInt().coerceAtLeast(32)
        val rect = Rect(
            (cx - halfW).coerceIn(arr.left, arr.right - 2),
            (cy - halfH).coerceIn(arr.top, arr.bottom - 2),
            (cx + halfW).coerceIn(arr.left + 2, arr.right),
            (cy + halfH).coerceIn(arr.top + 2, arr.bottom)
        )
        val metering = MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 100)
        afRegionWeight = metering
        aeRegionWeight = metering
        afLockedByUser = lockAfAe
        aeLockedByUser = lockAfAe

        bgHandler?.post {
            val dev = cameraDevice ?: return@post
            val session = captureSession ?: return@post
            val mSurf = mainSurface ?: return@post
            val pSurf = pipSurface ?: return@post
            val cand = activeCandidate ?: return@post
            val ctrl = activeControlState ?: return@post

            try {
                val trigBuilder = try {
                    dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW, setOf(cand.physicalId))
                } catch (_: Exception) {
                    dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                }
                trigBuilder.addTarget(mSurf)
                trigBuilder.addTarget(pSurf)
                applyControlStateToBuilder(trigBuilder, ctrl, cand, forStillCapture = false)
                trigBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                session.capture(trigBuilder.build(), null, bgHandler)
                updateRepeatingRequestInternal()
            } catch (_: Exception) {
            }
        }
    }

    fun cancelAfAeLock() {
        afRegionWeight = null
        aeRegionWeight = null
        afLockedByUser = false
        aeLockedByUser = false
        if (!isActive) return
        bgHandler?.post {
            if (isActive) updateRepeatingRequestInternal()
        }
    }

    fun computeOutputOrientationDegrees(displayRotation: Int): Int {
        val deviceDegrees = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return (sensorOrientationDeg - deviceDegrees + 360) % 360
    }

    fun captureJpeg(displayRotation: Int) {
        if (!isActive) {
            callbacks.onPhotoCaptured(null, "Sessione dual-stream non attiva")
            return
        }
        val gen = sessionGeneration
        val jpegOrientationDeg = computeOutputOrientationDegrees(displayRotation)
        bgHandler?.post {
            val dev = cameraDevice
            val session = captureSession
            val reader = stillImageReader
            val cand = activeCandidate
            val ctrl = activeControlState
            val params = activeParams
            if (dev == null || session == null || reader == null || cand == null || ctrl == null || params == null) {
                mainHandler.post { callbacks.onPhotoCaptured(null, "Pipeline scatto non pronta") }
                return@post
            }

            // Una sola risposta per scatto: foto, rifiuto del sensore o attesa scaduta
            val answered = AtomicBoolean(false)
            fun answer(uri: Uri?, error: String?) {
                if (answered.compareAndSet(false, true)) mainHandler.post { callbacks.onPhotoCaptured(uri, error) }
            }
            mainHandler.postDelayed(
                { if (gen == sessionGeneration) answer(null, "la fotocamera non ha risposto") },
                CameraChoices.shotTimeoutMs(ctrl.manualShutterNs) + 2_000L
            )
            reader.setOnImageAvailableListener({ r ->
                val image = try { r.acquireLatestImage() } catch (_: Exception) { null }
                if (image == null) {
                    answer(null, "Immagine JPEG nulla")
                    return@setOnImageAvailableListener
                }
                val bytes = try {
                    val buf = image.planes[0].buffer
                    ByteArray(buf.remaining()).also { buf.get(it) }
                } catch (_: Exception) {
                    null
                } finally {
                    image.close()
                }
                if (bytes == null) {
                    answer(null, "Errore lettura buffer JPEG")
                    return@setOnImageAvailableListener
                }
                val savedUri = saveJpegBytesToMediaStore(bytes)
                // Anche se intanto si è tornati sotto 15x: la foto c'è e va mostrata
                answer(savedUri, if (savedUri == null) "Errore salvataggio MediaStore" else null)
            }, bgHandler)

            try {
                val stillBuilder = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                stillBuilder.addTarget(reader.surface)
                applyControlStateToBuilder(stillBuilder, ctrl, cand, forStillCapture = true)
                stillBuilder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientationDeg)
                stillBuilder.set(
                    CaptureRequest.JPEG_QUALITY,
                    (if (params.maxMediaQuality) 100 else 98).toByte()
                )
                session.capture(stillBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                        answer(null, "scatto rifiutato dal sensore")
                    }
                }, bgHandler)
            } catch (e: Exception) {
                answer(null, "Errore scatto Camera2: ${e.message}")
            }
        }
    }

    private fun saveJpegBytesToMediaStore(bytes: ByteArray): Uri? {
        val fileName = "GCAMPRO_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            }
            uri
        } catch (_: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            null
        }
    }

    fun startVideoRecording(withAudio: Boolean, displayRotation: Int) {
        if (!isActive || isRecordingVideo) return
        val params = activeParams ?: return
        if (!params.isVideoMode) return
        val gen = sessionGeneration
        val orientationHintDeg = computeOutputOrientationDegrees(displayRotation)

        bgHandler?.post {
            if (gen != sessionGeneration || !isActive || isRecordingVideo) return@post
            try {
                val fileName = "GCAMPRO_VID_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
                    }
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                    ?: throw IllegalStateException("Impossibile creare file MP4")
                // Annotati subito: se la preparazione fallisce, cleanupMediaRecorder toglie il file vuoto e libera tutto
                recordingUri = uri
                val pfd = resolver.openFileDescriptor(uri, "rw")
                    ?: throw IllegalStateException("Impossibile aprire file descriptor MP4")
                recordingPfd = pfd

                val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(context)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                mediaRecorder = rec
                if (withAudio) {
                    rec.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                }
                rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setOutputFile(pfd.fileDescriptor)
                rec.setVideoEncodingBitRate(params.videoBitrateBps.coerceIn(12_000_000, 90_000_000))
                rec.setVideoFrameRate(params.videoFps.coerceIn(24, 60))
                rec.setVideoSize(params.videoWidth, params.videoHeight)
                rec.setVideoEncoder(
                    if (params.useHevcVideo) MediaRecorder.VideoEncoder.HEVC
                    else MediaRecorder.VideoEncoder.H264
                )
                if (withAudio) {
                    rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    rec.setAudioEncodingBitRate(192_000)
                    rec.setAudioSamplingRate(48_000)
                }
                rec.setOrientationHint(orientationHintDeg)
                rec.prepare()

                recorderSurface = rec.surface

                configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = true)
            } catch (e: Exception) {
                cleanupMediaRecorder(deleteEmptyFile = true)
                mainHandler.post {
                    callbacks.onVideoRecordingFinalized(null, "Errore preparazione video: ${e.message}")
                }
            }
        }
    }

    fun stopVideoRecording() {
        if (!isRecordingVideo) return
        val gen = sessionGeneration
        isRecordingVideo = false

        bgHandler?.post {
            val savedUri = recordingUri
            var errorMsg: String? = null
            try {
                captureSession?.stopRepeating()
            } catch (_: Exception) {
            }
            try {
                mediaRecorder?.stop()
            } catch (e: Exception) {
                errorMsg = e.message
            }
            cleanupMediaRecorder(deleteEmptyFile = (errorMsg != null))

            val finalUri = if (errorMsg == null) savedUri else null
            mainHandler.post {
                callbacks.onVideoRecordingFinalized(finalUri, errorMsg)
            }

            if (gen == sessionGeneration && cameraDevice != null) {
                configureDualSessionForCurrentCandidate(gen, includeRecorderSurface = false)
            }
        }
    }

    private fun cleanupMediaRecorder(deleteEmptyFile: Boolean) {
        isRecordingVideo = false
        try { mediaRecorder?.reset() } catch (_: Exception) {}
        try { mediaRecorder?.release() } catch (_: Exception) {}
        mediaRecorder = null
        try { recorderSurface?.release() } catch (_: Exception) {}
        recorderSurface = null
        try { recordingPfd?.close() } catch (_: Exception) {}
        recordingPfd = null
        if (deleteEmptyFile) {
            recordingUri?.let { uri ->
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
        }
        recordingUri = null
    }

    fun updateDisplayRotation(newRotation: Int) {
        val cur = activeParams ?: return
        activeParams = cur.copy(displayRotation = newRotation)
        applyMainTextureTransform()
        applyPipTextureTransform()
    }

    fun applyMainTextureTransform() {
        val view = mainTextureView ?: return
        val params = activeParams ?: return
        configureTextureTransform(
            textureView = view,
            bufferW = mainPreviewSize.width,
            bufferH = mainPreviewSize.height,
            displayRotation = params.displayRotation,
            extraCropScale = 1.0f
        )
    }

    fun applyPipTextureTransform() {
        val view = pipTextureView ?: return
        val params = activeParams ?: return
        val cand = activeCandidate
        configureTextureTransform(
            textureView = view,
            bufferW = pipPreviewSize.width,
            bufferH = pipPreviewSize.height,
            displayRotation = params.displayRotation,
            extraCropScale = cand?.viewExtraCropScale ?: 1.0f
        )
    }

    private fun configureTextureTransform(
        textureView: TextureView,
        bufferW: Int,
        bufferH: Int,
        displayRotation: Int,
        extraCropScale: Float
    ) {
        val viewW = textureView.width
        val viewH = textureView.height
        if (viewW <= 0 || viewH <= 0 || bufferW <= 0 || bufferH <= 0) return

        val matrix = Matrix()
        val cx = viewW * 0.5f
        val cy = viewH * 0.5f

        if (displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270) {
            val viewRect = RectF(0f, 0f, viewW.toFloat(), viewH.toFloat())
            val bufferRect = RectF(0f, 0f, bufferH.toFloat(), bufferW.toFloat())
            bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(viewW.toFloat() / bufferW.toFloat(), viewH.toFloat() / bufferH.toFloat()) * extraCropScale
            matrix.postScale(scale, scale, cx, cy)
            matrix.postRotate((90 * (displayRotation - 2)).toFloat(), cx, cy)
        } else {
            val uprightW = bufferH.toFloat()
            val uprightH = bufferW.toFloat()
            val bufferAspect = uprightW / uprightH
            val viewAspect = viewW.toFloat() / viewH.toFloat()
            var scaleX = 1f
            var scaleY = 1f
            if (bufferAspect > viewAspect) {
                scaleX = bufferAspect / viewAspect
            } else {
                scaleY = viewAspect / bufferAspect
            }
            scaleX *= extraCropScale
            scaleY *= extraCropScale
            matrix.setScale(scaleX, scaleY, cx, cy)
            if (displayRotation == Surface.ROTATION_180) {
                matrix.postRotate(180f, cx, cy)
            }
        }
        textureView.setTransform(matrix)
    }

    private fun computeCropRect(activeArray: Rect, zoom: Float): Rect {
        val z = zoom.coerceAtLeast(1.0f)
        val cropW = (activeArray.width() / z).roundToInt().coerceIn(2, activeArray.width())
        val cropH = (activeArray.height() / z).roundToInt().coerceIn(2, activeArray.height())
        val left = activeArray.centerX() - cropW / 2
        val top = activeArray.centerY() - cropH / 2
        return Rect(left, top, left + cropW, top + cropH)
    }

    private fun pickBestSize(sizes: List<Size>, target: Size, prefer16x9: Boolean): Size {
        if (sizes.isEmpty()) return target
        val targetRatio = if (prefer16x9) (16f / 9f) else (4f / 3f)
        val sameAspect = sizes.filter {
            val r = it.width.toFloat() / it.height.coerceAtLeast(1).toFloat()
            abs(r - targetRatio) < 0.12f
        }
        val pool = if (sameAspect.isNotEmpty()) sameAspect else sizes
        return pool.minByOrNull {
            abs(it.width - target.width) + abs(it.height - target.height)
        } ?: target
    }

    private fun failStart(gen: Int, reason: String) {
        if (gen != sessionGeneration) return
        isOpening = false
        isActive = false
        closeInternalResources()
        mainHandler.post {
            if (gen == sessionGeneration) {
                callbacks.onDualStreamUnavailable(reason)
            }
        }
    }

    fun closeSync() {
        sessionGeneration++
        isOpening = false
        isActive = false
        firstMainFrameNotified = false
        if (isRecordingVideo) {
            // Uscita dall'app durante la registrazione: il filmato si chiude e si tiene. Si cancella solo se non contiene
            // ancora niente (stop() fallisce quando non è arrivato nemmeno un fotogramma).
            val uri = recordingUri
            val complete = try {
                mediaRecorder?.stop()
                mediaRecorder != null
            } catch (_: Exception) {
                false
            }
            cleanupMediaRecorder(deleteEmptyFile = !complete)
            if (complete && uri != null) mainHandler.post { callbacks.onVideoRecordingFinalized(uri, null) }
        }
        closeInternalResources()
        stopBackgroundThread()
        mainTextureView?.surfaceTextureListener = null
        pipTextureView?.surfaceTextureListener = null
        mainTextureView = null
        pipTextureView = null
    }

    private fun closeInternalResources() {
        try {
            if (cameraOpenCloseLock.tryAcquire(1200L, TimeUnit.MILLISECONDS)) {
                try {
                    try { captureSession?.close() } catch (_: Exception) {}
                    captureSession = null
                    try { cameraDevice?.close() } catch (_: Exception) {}
                    cameraDevice = null
                    try { stillImageReader?.close() } catch (_: Exception) {}
                    stillImageReader = null
                    try { mainSurface?.release() } catch (_: Exception) {}
                    mainSurface = null
                    try { pipSurface?.release() } catch (_: Exception) {}
                    pipSurface = null
                } finally {
                    cameraOpenCloseLock.release()
                }
            }
        } catch (_: Exception) {
        }
    }
}
