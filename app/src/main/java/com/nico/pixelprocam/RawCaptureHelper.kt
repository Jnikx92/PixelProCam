package com.nico.pixelprocam

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class RawCaptureHelper(private val context: Context) {

    data class HighResSpec(
        val size: Size,
        val requiresMaxResPixelMode: Boolean,
        val isUltraHdrFormat: Boolean
    )

    data class CaptureConfig(
        val cameraId: String,
        val targetRotation: Int,
        val isFrontCamera: Boolean,
        val zoomRatio: Float,
        val preferHighResJpeg: Boolean,
        val preferWide16x9Jpeg: Boolean = false,
        val opticalStabilizationEnabled: Boolean = true,
        val manualIso: Int?,
        val manualShutterNs: Long?,
        val manualFocusDist: Float?,
        val evCompensation: Int,
        val awbMode: Int,
        val flashMode: Int, // 0 = OFF, 1 = AUTO, 2 = ON, 3 = TORCH
        val preferUltraHdr: Boolean = false,
        val physicalCameraId: String? = null,
        val useMaxResPixelMode: Boolean = true
    )

    data class CaptureOutcome(
        val success: Boolean,
        val jpegUri: Uri? = null,
        val dngUri: Uri? = null,
        val errorMessage: String? = null,
        val usedUltraHdr: Boolean = false,
        val usedSyntheticUltraHdr: Boolean = false,
        val actualWidth: Int = 0,
        val actualHeight: Int = 0,
        val capturedIso: Int = 0
    )

    private fun pickBestHighResSize(sizes: List<Size>, preferWide16x9: Boolean): Size? {
        val hi = sizes.filter { it.width.toLong() * it.height.toLong() >= 20_000_000L }
        if (hi.isEmpty()) return null
        if (preferWide16x9) {
            val wide = hi.filter {
                val r = it.width.toFloat() / it.height.coerceAtLeast(1).toFloat()
                kotlin.math.abs(r - (16f / 9f)) < 0.08f
            }
            if (wide.isNotEmpty()) {
                return wide.maxByOrNull { it.width.toLong() * it.height.toLong() }
            }
        }
        // In 4:3 preferisce il formato nativo pieno 4:3 (es. 8160x6128 = 50 MP)
        val fourThree = hi.filter {
            val r = it.width.toFloat() / it.height.coerceAtLeast(1).toFloat()
            kotlin.math.abs(r - (4f / 3f)) < 0.08f
        }
        if (fourThree.isNotEmpty()) {
            return fourThree.maxByOrNull { it.width.toLong() * it.height.toLong() }
        }
        return hi.maxByOrNull { it.width.toLong() * it.height.toLong() }
    }

    /**
     * Sonda la massima risoluzione JPEG reale (>= 20 MP, es. 8160x6128 / 50 MP HI RES) su qualsiasi sensore
     * logico o fisico: controlla prima SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION (API 31+) e poi
     * la stream map standard + highResolutionOutputSizes.
     */
    fun probeHighResJpegSpec(cameraId: String, preferWide16x9: Boolean): HighResSpec? {
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        return try {
            val chars = camManager.getCameraCharacteristics(cameraId)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val maxMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                if (maxMap != null) {
                    val maxSizes = maxMap.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty() +
                        maxMap.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                    pickBestHighResSize(maxSizes, preferWide16x9)?.let {
                        return HighResSpec(size = it, requiresMaxResPixelMode = true, isUltraHdrFormat = false)
                    }
                }
            }
            val stdMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            if (stdMap != null) {
                val stdSizes = stdMap.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty() +
                    stdMap.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                pickBestHighResSize(stdSizes, preferWide16x9)?.let {
                    return HighResSpec(size = it, requiresMaxResPixelMode = false, isUltraHdrFormat = false)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Sonda la massima risoluzione Ultra HDR 10-bit nativa (ImageFormat.JPEG_R, API 34+) >= 20 MP.
     */
    fun probeHighResJpegRSpec(cameraId: String, preferWide16x9: Boolean): HighResSpec? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        return try {
            val chars = camManager.getCameraCharacteristics(cameraId)
            val maxMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            if (maxMap != null) {
                val maxSizes = maxMap.getOutputSizes(ImageFormat.JPEG_R)?.toList().orEmpty() +
                    maxMap.getHighResolutionOutputSizes(ImageFormat.JPEG_R)?.toList().orEmpty()
                pickBestHighResSize(maxSizes, preferWide16x9)?.let {
                    return HighResSpec(size = it, requiresMaxResPixelMode = true, isUltraHdrFormat = true)
                }
            }
            val stdMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            if (stdMap != null) {
                val stdSizes = stdMap.getOutputSizes(ImageFormat.JPEG_R)?.toList().orEmpty() +
                    stdMap.getHighResolutionOutputSizes(ImageFormat.JPEG_R)?.toList().orEmpty()
                pickBestHighResSize(stdSizes, preferWide16x9)?.let {
                    return HighResSpec(size = it, requiresMaxResPixelMode = false, isUltraHdrFormat = true)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun getUltraHighResJpegSize(cameraId: String, preferWide16x9: Boolean): Size? =
        probeHighResJpegSpec(cameraId, preferWide16x9)?.size

    fun getUltraHighResJpegRSize(cameraId: String, preferWide16x9: Boolean): Size? =
        probeHighResJpegRSpec(cameraId, preferWide16x9)?.size

    /**
     * Le attese di uno scatto. Se la fotocamera se ne va a metà (presa da un'altra app, o con un errore) finiscono tutte insieme:
     * prima si restava fino a 18 secondi ad aspettare una foto che non poteva più arrivare, e intanto l'otturatore era muto.
     */
    private class Waits {
        private val open = ArrayList<CountDownLatch>()
        private var over = false

        @Synchronized
        fun one(): CountDownLatch = CountDownLatch(1).also { if (over) it.countDown() else open += it }

        @Synchronized
        fun end() {
            over = true
            open.forEach { it.countDown() }
        }
    }

    /**
     * Scatta un JPEG reale a piena risoluzione nativa (50 MP / 48 MP / 42 MP) usando Camera2 API 31+
     * SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION e pipeline ISP HIGH_QUALITY completa.
     * Su Android 14+ (API 34+), se preferUltraHdr è attivo e il sensore espone ImageFormat.JPEG_R
     * a massima risoluzione, prova prima Ultra HDR 10-bit con fallback trasparente a JPEG 50 MP standard.
     */
    /**
     * Apre la fotocamera aspettando che si liberi. CameraX 1.6+ la tiene aperta ancora per un secondo dopo
     * unbindAll(): sulla stessa fotocamera Android fa vincere l'ultima apertura, ma su un sensore diverso dello stesso
     * gruppo risponde "in uso" finché quel secondo non è passato.
     */
    @SuppressLint("MissingPermission")
    private fun openCameraPatiently(camManager: CameraManager, cameraId: String, waits: Waits): Pair<CameraDevice?, String?> {
        var lastError: String? = null
        for (attempt in 0 until 13) {
            if (attempt > 0) {
                try { Thread.sleep(120L) } catch (_: InterruptedException) {}
            }
            val latch = CountDownLatch(1)
            val device = AtomicReference<CameraDevice?>(null)
            val message = AtomicReference<String?>(null)
            val code = AtomicReference<Int?>(null)
            val givenUp = AtomicBoolean(false)
            try {
                // Sul thread principale, che esiste sempre: quello dello scatto potrebbe essere già finito
                camManager.openCamera(cameraId, context.mainExecutor, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        device.set(camera)
                        // Arrivata quando nessuno la aspettava più: va chiusa, o resterebbe occupata anche per il mirino
                        if (givenUp.get()) device.getAndSet(null)?.close()
                        latch.countDown()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (device.get() != null) waits.end()
                        message.set("Sensore disconnesso")
                        latch.countDown()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (device.get() != null) waits.end()
                        code.set(error)
                        message.set("Errore apertura sensore ($error)")
                        latch.countDown()
                    }
                })
            } catch (e: Exception) {
                lastError = e.message
                continue
            }
            if (!latch.await(4, TimeUnit.SECONDS)) {
                givenUp.set(true)
                device.getAndSet(null)?.close()
                return null to "Timeout apertura sensore"
            }
            device.get()?.let { return it to null }
            lastError = message.get()
            if (code.get() != CameraDevice.StateCallback.ERROR_CAMERA_IN_USE &&
                code.get() != CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE
            ) {
                break
            }
        }
        return null to lastError
    }

    @SuppressLint("MissingPermission")
    fun captureUltraHighResJpegSync(config: CaptureConfig): CaptureOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return CaptureOutcome(false, errorMessage = "Richiede Android 12+")
        }
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return CaptureOutcome(false, errorMessage = "CameraManager non disponibile")

        val openChars = try {
            camManager.getCameraCharacteristics(config.cameraId)
        } catch (e: Exception) {
            return CaptureOutcome(false, errorMessage = "Caratteristiche sensore non leggibili: ${e.message}")
        }
        val probeId = config.physicalCameraId ?: config.cameraId
        val targetChars = try {
            if (probeId == config.cameraId) openChars else camManager.getCameraCharacteristics(probeId)
        } catch (_: Exception) {
            openChars
        }

        val maxResJpegRSpec = if (config.preferUltraHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            probeHighResJpegRSpec(probeId, config.preferWide16x9Jpeg)
        } else {
            null
        }
        val maxResJpegSpec = probeHighResJpegSpec(probeId, config.preferWide16x9Jpeg)
        if (maxResJpegRSpec == null && maxResJpegSpec == null) {
            return CaptureOutcome(false, errorMessage = "Modalità 50 MP non esposta dal sensore $probeId")
        }

        val defaultMap = openChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return CaptureOutcome(false, errorMessage = "Stream map non disponibile")
        val yuvSize = defaultMap.getOutputSizes(ImageFormat.YUV_420_888)
            ?.filter { it.width <= 640 && it.height <= 480 }
            ?.maxByOrNull { it.width * it.height }
            ?: Size(640, 480)

        val thread = HandlerThread("GcamProMaxResThread").apply { start() }
        val handler = Handler(thread.looper)
        val handlerExecutor = Executor { runnable -> handler.post(runnable) }

        var cameraDevice: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var yuvReader: ImageReader? = null
        var jpegReader: ImageReader? = null
        var jpegImage: Image? = null
        var usedUltraHdr = false
        var pendingUri: Uri? = null
        val waits = Waits()

        try {
            val (openedDevice, lastOpenError) = openCameraPatiently(camManager, config.cameraId, waits)
            cameraDevice = openedDevice
            val safeCameraDevice = cameraDevice
                ?: return CaptureOutcome(false, errorMessage = lastOpenError ?: "Impossibile aprire sensore 50 MP")

            yuvReader = ImageReader.newInstance(yuvSize.width, yuvSize.height, ImageFormat.YUV_420_888, 2)
            yuvReader.setOnImageAvailableListener({ reader ->
                reader.acquireLatestImage()?.close()
            }, handler)

            val jpegLatch = waits.one()
            val jpegImgRef = AtomicReference<Image?>(null)

            val minFocusDist = targetChars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val afModesOpen = openChars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
            val supportsAfLock = config.manualFocusDist == null &&
                minFocusDist > 0.05f &&
                afModesOpen.any { it != CameraMetadata.CONTROL_AF_MODE_OFF }

            fun runYuv3aWarmup(targetSession: CameraCaptureSession, maxWaitMs: Long) {
                val convergeLatch = CountDownLatch(1)
                val previewReq = safeCameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(yuvReader.surface)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT)
                    }
                    applyCommonRequestControls(this, openChars, config)
                }
                var warmupCount = 0
                val afFocused = AtomicBoolean(!supportsAfLock)
                val aeConverged = AtomicBoolean(false)
                targetSession.setRepeatingRequest(previewReq.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        s: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        warmupCount++
                        val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                        val afState = result.get(CaptureResult.CONTROL_AF_STATE)
                        val aeReady = aeState == null ||
                            aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                            aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                            aeState == CaptureResult.CONTROL_AE_STATE_LOCKED
                        val afReady = !supportsAfLock ||
                            afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                            afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
                        if (aeReady) aeConverged.set(true)
                        if (afReady) afFocused.set(true)
                        if (warmupCount >= 4 && aeReady && afReady) {
                            convergeLatch.countDown()
                        }
                    }
                }, handler)
                convergeLatch.await(minOf(maxWaitMs, 420L), TimeUnit.MILLISECONDS)

                // Fase 2: se AF non ha ancora agganciato nitidamente (es. INACTIVE o SCANNING di notte),
                // invia un vero trigger AF Lock + AE Pre-Capture prima dello scatto 50 MP!
                if ((!afFocused.get() || !aeConverged.get()) && supportsAfLock) {
                    val lockLatch = CountDownLatch(1)
                    try {
                        val triggerReq = safeCameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(yuvReader.surface)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT)
                            }
                            applyCommonRequestControls(this, openChars, config)
                            set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                            if (!aeConverged.get() && config.manualIso == null && config.manualShutterNs == null) {
                                set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                            }
                        }
                        targetSession.capture(triggerReq.build(), null, handler)
                        targetSession.setRepeatingRequest(previewReq.build(), object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(
                                s: CameraCaptureSession,
                                request: CaptureRequest,
                                result: TotalCaptureResult
                            ) {
                                val afState = result.get(CaptureResult.CONTROL_AF_STATE)
                                val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                                val afDone = afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                                val aeDone = aeState == null ||
                                    aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                                    aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                                    aeState == CaptureResult.CONTROL_AE_STATE_LOCKED
                                if (afDone && aeDone) {
                                    lockLatch.countDown()
                                }
                            }
                        }, handler)
                        lockLatch.await(450L, TimeUnit.MILLISECONDS)
                    } catch (_: Exception) {
                    }
                }
                try {
                    targetSession.stopRepeating()
                } catch (_: Exception) {
                }
            }

            fun runQuickStandaloneWarmup() {
                var warmSession: CameraCaptureSession? = null
                try {
                    val wLatch = CountDownLatch(1)
                    val wRef = AtomicReference<CameraCaptureSession?>(null)
                    val wConfig = SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        listOf(OutputConfiguration(yuvReader.surface)),
                        handlerExecutor,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                wRef.set(s)
                                wLatch.countDown()
                            }

                            override fun onConfigureFailed(s: CameraCaptureSession) {
                                wLatch.countDown()
                            }
                        }
                    )
                    safeCameraDevice.createCaptureSession(wConfig)
                    if (wLatch.await(2, TimeUnit.SECONDS)) {
                        warmSession = wRef.get()
                        if (warmSession != null) {
                            runYuv3aWarmup(warmSession, maxWaitMs = 420L)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try { warmSession?.close() } catch (_: Exception) {}
                }
            }

            fun tryOpenMaxResSession(targetSize: Size, format: Int, includeYuvWarmup: Boolean): CameraCaptureSession? {
                val reader = try {
                    ImageReader.newInstance(targetSize.width, targetSize.height, format, 2)
                } catch (_: Exception) {
                    return null
                }
                reader.setOnImageAvailableListener({ r ->
                    val img = r.acquireNextImage()
                    if (img != null) {
                        if (!jpegImgRef.compareAndSet(null, img)) {
                            img.close()
                        }
                        jpegLatch.countDown()
                    }
                }, handler)

                val sLatch = waits.one()
                val sRef = AtomicReference<CameraCaptureSession?>(null)
                val jpegOutConfig = OutputConfiguration(reader.surface).apply {
                    if (config.physicalCameraId != null) {
                        setPhysicalCameraId(config.physicalCameraId)
                    }
                }
                val outConfigs = if (includeYuvWarmup) {
                    listOf(
                        OutputConfiguration(yuvReader.surface),
                        jpegOutConfig
                    )
                } else {
                    listOf(jpegOutConfig)
                }
                val sConfig = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outConfigs,
                    handlerExecutor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            sRef.set(s)
                            sLatch.countDown()
                        }

                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            sLatch.countDown()
                        }
                    }
                )
                val supported = try {
                    safeCameraDevice.isSessionConfigurationSupported(sConfig)
                } catch (_: Exception) {
                    true
                }
                if (!supported) {
                    try { reader.close() } catch (_: Exception) {}
                    return null
                }
                try {
                    safeCameraDevice.createCaptureSession(sConfig)
                } catch (_: Exception) {
                    try { reader.close() } catch (_: Exception) {}
                    return null
                }
                if (!sLatch.await(4, TimeUnit.SECONDS)) {
                    try { reader.close() } catch (_: Exception) {}
                    return null
                }
                val opened = sRef.get()
                if (opened == null) {
                    try { reader.close() } catch (_: Exception) {}
                    return null
                }
                jpegReader = reader
                return opened
            }

            var sessionHasYuv = false
            var activeSpec: HighResSpec? = null
            // 1° tentativo: 50 MP Ultra HDR 10-bit hardware (2-stream YUV + JPEG_R)
            if (maxResJpegRSpec != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                session = tryOpenMaxResSession(maxResJpegRSpec.size, ImageFormat.JPEG_R, includeYuvWarmup = true)
                if (session != null) {
                    usedUltraHdr = true
                    sessionHasYuv = true
                    activeSpec = maxResJpegRSpec
                }
            }
            // 2° tentativo: 50 MP Ultra HDR 10-bit hardware dedicato single-stream JPEG_R
            if (session == null && maxResJpegRSpec != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runQuickStandaloneWarmup()
                session = tryOpenMaxResSession(maxResJpegRSpec.size, ImageFormat.JPEG_R, includeYuvWarmup = false)
                if (session != null) {
                    usedUltraHdr = true
                    sessionHasYuv = false
                    activeSpec = maxResJpegRSpec
                }
            }
            // 3° tentativo: 50 MP JPEG standard (2-stream con warmup 3A + AF Lock)
            if (session == null && maxResJpegSpec != null) {
                session = tryOpenMaxResSession(maxResJpegSpec.size, ImageFormat.JPEG, includeYuvWarmup = true)
                if (session != null) {
                    usedUltraHdr = false
                    sessionHasYuv = true
                    activeSpec = maxResJpegSpec
                }
            }
            // 4° tentativo: 50 MP JPEG single-stream
            if (session == null && maxResJpegSpec != null) {
                runQuickStandaloneWarmup()
                session = tryOpenMaxResSession(maxResJpegSpec.size, ImageFormat.JPEG, includeYuvWarmup = false)
                if (session != null) {
                    usedUltraHdr = false
                    sessionHasYuv = false
                    activeSpec = maxResJpegSpec
                }
            }
            if (session == null || jpegReader == null || activeSpec == null) {
                return CaptureOutcome(false, errorMessage = "Sessione 50 MP rifiutata dall'HAL (cam=${config.cameraId}, phys=${config.physicalCameraId})")
            }

            // Warm-up 3A + AF Lock pre-scatto se la sessione include YUV
            if (sessionHasYuv) {
                runYuv3aWarmup(session, maxWaitMs = 420L)
            }

            // Scatto a piena risoluzione nativa HI RES (es. 8160x6128 = 50 MP)
            val jpegOrientation = computeJpegOrientation(targetChars, config.targetRotation, config.isFrontCamera)
            val activeJpegReader = jpegReader ?: return CaptureOutcome(false, errorMessage = "Reader 50 MP non pronto")
            val stillConfig = if (config.physicalCameraId != null) {
                // Su stream fisico setPhysicalCameraId, zoom=1.0f cattura il 100% del sensore fisico senza ritagli!
                config.copy(zoomRatio = 1.0f)
            } else {
                config
            }
            val stillReq = safeCameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(activeJpegReader.surface)
                set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE)
                if (activeSpec.requiresMaxResPixelMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                }
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
                set(CaptureRequest.JPEG_QUALITY, 100.toByte())
                applyCommonRequestControls(this, targetChars, stillConfig)
            }

            val resultLatch = waits.one()
            val capturedIsoRef = AtomicReference(0)
            val failed = AtomicBoolean(false)
            session.capture(stillReq.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { capturedIsoRef.set(it) }
                    resultLatch.countDown()
                }

                override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    // Senza questo si resterebbe 14 secondi ad aspettare una foto che non arriverà
                    failed.set(true)
                    resultLatch.countDown()
                    jpegLatch.countDown()
                }
            }, handler)

            val waitMs = CameraChoices.shotTimeoutMs(config.manualShutterNs)
            resultLatch.await(waitMs, TimeUnit.MILLISECONDS)
            if (failed.get()) return CaptureOutcome(false, errorMessage = "Scatto rifiutato dal sensore")
            val gotJpeg = jpegLatch.await(waitMs, TimeUnit.MILLISECONDS)
            jpegImage = jpegImgRef.get()
            if (!gotJpeg || jpegImage == null) {
                return CaptureOutcome(false, errorMessage = "Frame 50 MP non ricevuto")
            }

            val buf = jpegImage.planes[0].buffer
            var bytes = ByteArray(buf.remaining())
            buf.get(bytes)

            // Fallback lossless Ultra HDR 10-bit Gain Map su Android 14+ se l'HAL pubblico ha restituito 50 MP SDR
            var usedSyntheticUltraHdr = false
            if (config.preferUltraHdr &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                (!usedUltraHdr || !UltraHdrGainmapSynthesizer.hasUltraHdrMetadata(bytes))
            ) {
                val upgraded = UltraHdrGainmapSynthesizer.attachSyntheticGainmapLossless(bytes)
                if (upgraded != null) {
                    bytes = upgraded
                    usedUltraHdr = true
                    usedSyntheticUltraHdr = true
                }
            }

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val jpgName = "GCAMPRO_50MP_${stamp}.jpg"
            val jpgValues = galleryEntry(jpgName, "image/jpeg")
            val jpegUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, jpgValues)
                ?: return CaptureOutcome(false, errorMessage = "Impossibile salvare JPEG 50 MP")
            pendingUri = jpegUri
            (context.contentResolver.openOutputStream(jpegUri) ?: throw java.io.IOException("Galleria non scrivibile")).use { out ->
                out.write(bytes)
                out.flush()
            }
            publish(jpegUri)
            pendingUri = null
            val dimOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimOpts)
            val outW = if (dimOpts.outWidth > 0) dimOpts.outWidth else activeSpec.size.width
            val outH = if (dimOpts.outHeight > 0) dimOpts.outHeight else activeSpec.size.height
            return CaptureOutcome(
                success = true,
                jpegUri = jpegUri,
                dngUri = null,
                usedUltraHdr = usedUltraHdr,
                usedSyntheticUltraHdr = usedSyntheticUltraHdr,
                actualWidth = outW,
                actualHeight = outH,
                capturedIso = capturedIsoRef.get()
            )
        } catch (e: Throwable) {
            // Anche la memoria esaurita: meglio un messaggio che l'app chiusa
            pendingUri?.let { discard(it) }
            return CaptureOutcome(false, errorMessage = e.message ?: "Errore scatto 50 MP")
        } finally {
            try { jpegImage?.close() } catch (_: Exception) {}
            try { session?.close() } catch (_: Exception) {}
            try { cameraDevice?.close() } catch (_: Exception) {}
            try { jpegReader?.close() } catch (_: Exception) {}
            try { yuvReader?.close() } catch (_: Exception) {}
            thread.quitSafely()
        }
    }

    fun supportsRaw(cameraId: String): Boolean {
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        return try {
            val chars = camManager.getCameraCharacteristics(cameraId)
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            val hasCap = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW)
            val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSizes = streamMap?.getOutputSizes(ImageFormat.RAW_SENSOR)
            hasCap && !rawSizes.isNullOrEmpty()
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun captureRawAndJpegSync(config: CaptureConfig): CaptureOutcome {
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return CaptureOutcome(false, errorMessage = "CameraManager non disponibile")

        val chars = try {
            camManager.getCameraCharacteristics(config.cameraId)
        } catch (e: Exception) {
            return CaptureOutcome(false, errorMessage = "Caratteristiche sensore non leggibili: ${e.message}")
        }

        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return CaptureOutcome(false, errorMessage = "Stream map non disponibile")

        val rawSize = pickRawSize(chars, streamMap.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty())
            ?: return CaptureOutcome(false, errorMessage = "Questo sensore non espone RAW_SENSOR")

        val rawJpegSizes = streamMap.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        if (rawJpegSizes.isEmpty()) {
            return CaptureOutcome(false, errorMessage = "Nessuna dimensione JPEG disponibile")
        }
        val jpegSizes = if (config.preferWide16x9Jpeg) {
            val wide = rawJpegSizes.filter {
                val r = it.width.toFloat() / it.height.coerceAtLeast(1).toFloat()
                kotlin.math.abs(r - (16f / 9f)) < 0.08f
            }
            if (wide.isNotEmpty()) wide else rawJpegSizes
        } else {
            rawJpegSizes
        }
        val jpegSize = if (config.preferHighResJpeg) {
            jpegSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }!!
        } else {
            jpegSizes
                .filter { it.width.toLong() * it.height.toLong() <= 14_000_000L }
                .maxByOrNull { it.width.toLong() * it.height.toLong() }
                ?: jpegSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }!!
        }

        val yuvSize = streamMap.getOutputSizes(ImageFormat.YUV_420_888)
            ?.filter { it.width <= 640 && it.height <= 480 }
            ?.maxByOrNull { it.width * it.height }
            ?: Size(640, 480)

        val thread = HandlerThread("GcamProRawThread").apply { start() }
        val handler = Handler(thread.looper)
        val handlerExecutor = Executor { runnable -> handler.post(runnable) }

        var cameraDevice: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var rawReader: ImageReader? = null
        var jpegReader: ImageReader? = null
        var yuvReader: ImageReader? = null
        var rawImage: Image? = null
        var jpegImage: Image? = null
        var pendingUri: Uri? = null
        val waits = Waits()

        try {
            // 1. Apri il sensore Camera2
            val (openedDevice, openError) = openCameraPatiently(camManager, config.cameraId, waits)
            cameraDevice = openedDevice
                ?: return CaptureOutcome(false, errorMessage = openError ?: "Impossibile aprire sensore RAW")

            // 2. Prepara i 3 ImageReader (warm-up YUV + RAW_SENSOR + JPEG)
            yuvReader = ImageReader.newInstance(yuvSize.width, yuvSize.height, ImageFormat.YUV_420_888, 2)
            rawReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
            jpegReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)

            yuvReader.setOnImageAvailableListener({ reader ->
                reader.acquireLatestImage()?.close()
            }, handler)

            val rawLatch = waits.one()
            val jpegLatch = waits.one()
            val rawImgRef = AtomicReference<Image?>(null)
            val jpegImgRef = AtomicReference<Image?>(null)

            rawReader.setOnImageAvailableListener({ reader ->
                val img = reader.acquireNextImage()
                if (img != null) {
                    if (!rawImgRef.compareAndSet(null, img)) {
                        img.close()
                    }
                    rawLatch.countDown()
                }
            }, handler)

            jpegReader.setOnImageAvailableListener({ reader ->
                val img = reader.acquireNextImage()
                if (img != null) {
                    if (!jpegImgRef.compareAndSet(null, img)) {
                        img.close()
                    }
                    jpegLatch.countDown()
                }
            }, handler)

            // 3. Crea sessione Camera2
            val sessionLatch = waits.one()
            val sessionRef = AtomicReference<CameraCaptureSession?>(null)
            val outputConfigs = listOf(
                OutputConfiguration(yuvReader.surface),
                OutputConfiguration(rawReader.surface),
                OutputConfiguration(jpegReader.surface)
            )
            val sessionConfig = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputConfigs,
                handlerExecutor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        sessionRef.set(s)
                        sessionLatch.countDown()
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        sessionLatch.countDown()
                    }
                }
            )
            cameraDevice.createCaptureSession(sessionConfig)

            if (!sessionLatch.await(4, TimeUnit.SECONDS)) {
                return CaptureOutcome(false, errorMessage = "Timeout configurazione sessione RAW")
            }
            session = sessionRef.get()
                ?: return CaptureOutcome(false, errorMessage = "Sessione RAW non supportata su questa lente")

            // 4. Warm-up AE/AWB/AF rapido (~320ms) su YUV per esposizione bilanciata
            val previewReq = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(yuvReader.surface)
                applyCommonRequestControls(this, chars, config)
            }
            awaitMetering(session, previewReq.build(), handler, manual = config.manualIso != null)

            // 5. Scatto sincronizzato RAW_SENSOR + JPEG
            val jpegOrientation = computeJpegOrientation(chars, config.targetRotation, config.isFrontCamera)
            val stillReq = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(rawReader.surface)
                addTarget(jpegReader.surface)
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
                set(CaptureRequest.JPEG_QUALITY, 100.toByte())
                applyCommonRequestControls(this, chars, config)
            }

            val resultLatch = waits.one()
            val resultRef = AtomicReference<TotalCaptureResult?>(null)
            val failed = AtomicBoolean(false)

            session.capture(stillReq.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    resultRef.set(result)
                    resultLatch.countDown()
                }

                override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    failed.set(true)
                    resultLatch.countDown()
                    rawLatch.countDown()
                    jpegLatch.countDown()
                }
            }, handler)

            val waitMs = CameraChoices.shotTimeoutMs(config.manualShutterNs)
            val gotResult = resultLatch.await(waitMs, TimeUnit.MILLISECONDS)
            if (failed.get()) return CaptureOutcome(false, errorMessage = "Scatto RAW rifiutato dal sensore")
            val gotRaw = rawLatch.await(waitMs, TimeUnit.MILLISECONDS)
            val gotJpeg = jpegLatch.await(waitMs, TimeUnit.MILLISECONDS)

            try {
                session.stopRepeating()
            } catch (_: Exception) {
            }

            rawImage = rawImgRef.get()
            jpegImage = jpegImgRef.get()
            val totalResult = resultRef.get()

            if (!gotResult || !gotRaw || totalResult == null || rawImage == null) {
                return CaptureOutcome(false, errorMessage = "Frame RAW non ricevuto dal sensore")
            }

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val dngName = "GCAMPRO_${stamp}.dng"
            val jpgName = "GCAMPRO_${stamp}.jpg"

            // 6. Salva il file Adobe DNG non compresso tramite DngCreator
            var dngUri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, galleryEntry(dngName, "image/x-adobe-dng")
            )
            var dngError: String? = null
            if (dngUri != null) {
                pendingUri = dngUri
                try {
                    val source = dngCharacteristics(camManager, chars, totalResult, rawImage)
                    DngCreator(source, totalResult).use { dngCreator ->
                        dngCreator.setOrientation(degreesToExifOrientation(jpegOrientation))
                        (context.contentResolver.openOutputStream(dngUri!!) ?: throw java.io.IOException("Galleria non scrivibile"))
                            .use { out -> dngCreator.writeImage(out, rawImage) }
                    }
                    publish(dngUri)
                } catch (e: Exception) {
                    // Il DNG non è riuscito: niente file vuoto in galleria, ma il JPEG dello stesso scatto si salva
                    discard(dngUri)
                    dngUri = null
                    dngError = e.message ?: "scrittura DNG non riuscita"
                }
                pendingUri = null
            }

            // 7. Salva la copia JPEG abbinata per galleria e condivisione rapida social
            var jpegUri: Uri? = null
            if (gotJpeg && jpegImage != null) {
                val buf = jpegImage.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)

                val entry = context.contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, galleryEntry(jpgName, "image/jpeg")
                )
                if (entry != null) {
                    pendingUri = entry
                    (context.contentResolver.openOutputStream(entry) ?: throw java.io.IOException("Galleria non scrivibile"))
                        .use { out -> out.write(bytes) }
                    publish(entry)
                    pendingUri = null
                    jpegUri = entry
                }
            }

            return CaptureOutcome(
                success = jpegUri != null || dngUri != null, jpegUri = jpegUri, dngUri = dngUri, errorMessage = dngError
            )
        } catch (e: Throwable) {
            pendingUri?.let { discard(it) }
            return CaptureOutcome(false, errorMessage = e.message ?: "Errore salvataggio DNG")
        } finally {
            try { rawImage?.close() } catch (_: Exception) {}
            try { jpegImage?.close() } catch (_: Exception) {}
            try { session?.close() } catch (_: Exception) {}
            try { cameraDevice?.close() } catch (_: Exception) {}
            try { rawReader?.close() } catch (_: Exception) {}
            try { jpegReader?.close() } catch (_: Exception) {}
            try { yuvReader?.close() } catch (_: Exception) {}
            thread.quitSafely()
        }
    }

    /** Voce di galleria "in arrivo": le altre app la vedono solo quando il file è completo. */
    private fun galleryEntry(name: String, mime: String) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }

    private fun publish(uri: Uri) {
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    private fun discard(uri: Uri) {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }

    /**
     * DngCreator accetta solo RAW grandi quanto il sensore: alcuni telefoni ne dichiarano anche di ritagliati, che
     * farebbero fallire il salvataggio.
     */
    private fun pickRawSize(chars: CameraCharacteristics, sizes: Array<out Size>): Size? {
        val pixelArray = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
        return sizes.filter { it == pixelArray || (active != null && it.width == active.width() && it.height == active.height()) }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.maxByOrNull { it.width.toLong() * it.height }
    }

    /**
     * Su una fotocamera con più lenti il RAW esce dalla lente attiva in quel momento: colori e taratura da scrivere nel
     * DNG sono i suoi, non quelli della principale.
     */
    private fun dngCharacteristics(
        camManager: CameraManager, logical: CameraCharacteristics, result: TotalCaptureResult, raw: Image
    ): CameraCharacteristics {
        val activeId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: return logical
        return try {
            val lens = camManager.getCameraCharacteristics(activeId)
            val size = lens.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val active = lens.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
            val fits = (size != null && size.width == raw.width && size.height == raw.height) ||
                (active != null && active.width() == raw.width && active.height() == raw.height)
            if (fits && lens.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) != null) lens else logical
        } catch (_: Exception) {
            logical
        }
    }

    /** Avvia il flusso di misura e aspetta che luce e fuoco siano stabili: di solito 150-400 ms, mai più di 900. */
    private fun awaitMetering(session: CameraCaptureSession, request: CaptureRequest, handler: Handler, manual: Boolean) {
        val ready = CountDownLatch(1)
        var frames = 0
        session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                frames++
                val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                val af = result.get(CaptureResult.CONTROL_AF_STATE)
                val lit = manual || ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                    ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED
                val sharp = af != CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN && af != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
                if (frames >= 4 && lit && sharp) ready.countDown()
            }
        }, handler)
        ready.await(900L, TimeUnit.MILLISECONDS)
    }

    private fun applyCommonRequestControls(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        config: CaptureConfig
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        // Solo modi dichiarati da questa lente: gli altri possono far fallire lo scatto
        CameraChoices.supported(
            chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES), config.awbMode, CameraMetadata.CONTROL_AWB_MODE_AUTO
        )?.let { builder.set(CaptureRequest.CONTROL_AWB_MODE, it) }

        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (config.manualFocusDist != null && minFocus > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, config.manualFocusDist.coerceIn(0f, minFocus))
        } else {
            CameraChoices.supported(
                chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE, CameraMetadata.CONTROL_AF_MODE_AUTO, CameraMetadata.CONTROL_AF_MODE_OFF
            )?.let { builder.set(CaptureRequest.CONTROL_AF_MODE, it) }
        }

        if (config.manualIso != null || config.manualShutterNs != null) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            // ISO e tempo arrivano sempre in coppia (vedi CameraChoices.manualExposure); i limiti sono di questa lente
            config.manualIso?.let { iso ->
                val range = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, range?.clamp(iso) ?: iso)
            }
            config.manualShutterNs?.let { ns ->
                val range = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, range?.clamp(ns) ?: ns)
            }
        } else {
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val aeMode = when {
                hasFlash && config.flashMode == 1 -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                hasFlash && config.flashMode == 2 -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            if (hasFlash && config.flashMode == 3) {
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            }
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, config.evCompensation)
        }

        // Massima qualità ISP Camera2 anche su scatto RAW + JPEG
        builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_HIGH_QUALITY)
        val abModes = chars.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES) ?: IntArray(0)
        if (abModes.contains(CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
        }
        val shadingModes = chars.get(CameraCharacteristics.SHADING_AVAILABLE_MODES) ?: IntArray(0)
        if (shadingModes.contains(CameraMetadata.SHADING_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.SHADING_MODE, CameraMetadata.SHADING_MODE_HIGH_QUALITY)
        }
        val tonemapModes = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
        if (tonemapModes.contains(CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)
        }
        val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
        if (nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        }
        val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
        if (edgeModes.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
        }
        val hpModes = chars.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES) ?: IntArray(0)
        if (hpModes.contains(CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY)
        }
        val distModes = chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES) ?: IntArray(0)
        if (distModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)
        }
        CameraFacts.antiFlicker(context, chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES))
            ?.let { builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, it) }

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
        if (config.opticalStabilizationEnabled && oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
        } else if (oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zoomRange != null) {
                val clampedZoom = config.zoomRatio.coerceIn(zoomRange.lower, zoomRange.upper)
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom)
            }
        }
    }

    private fun computeJpegOrientation(
        chars: CameraCharacteristics,
        surfaceRotation: Int,
        isFront: Boolean
    ): Int {
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val deviceDegrees = when (surfaceRotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (isFront) {
            (sensorOrientation + deviceDegrees) % 360
        } else {
            (sensorOrientation - deviceDegrees + 360) % 360
        }
    }

    private fun degreesToExifOrientation(degrees: Int): Int = when ((degrees + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
}
