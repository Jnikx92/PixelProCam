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
     * Scatta un JPEG reale a piena risoluzione nativa (50 MP / 48 MP / 42 MP) usando Camera2 API 31+
     * SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION e pipeline ISP HIGH_QUALITY completa.
     * Su Android 14+ (API 34+), se preferUltraHdr è attivo e il sensore espone ImageFormat.JPEG_R
     * a massima risoluzione, prova prima Ultra HDR 10-bit con fallback trasparente a JPEG 50 MP standard.
     */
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

        try {
            // Retry controllato (fino a 4 tentativi) nel caso CameraX ExtensionMode.AUTO impieghi ~60-120ms a rilasciare l'HAL
            var lastOpenError: String? = null
            for (attempt in 0 until 4) {
                if (attempt > 0) {
                    try { Thread.sleep(120L) } catch (_: InterruptedException) {}
                }
                val openLatch = CountDownLatch(1)
                val openError = AtomicReference<String?>(null)
                val errorCodeRef = AtomicReference<Int?>(null)
                val deviceRef = AtomicReference<CameraDevice?>(null)

                try {
                    camManager.openCamera(config.cameraId, handlerExecutor, object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            deviceRef.set(camera)
                            openLatch.countDown()
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            camera.close()
                            openError.set("Sensore disconnesso")
                            openLatch.countDown()
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            camera.close()
                            errorCodeRef.set(error)
                            openError.set("Errore apertura sensore ($error)")
                            openLatch.countDown()
                        }
                    })
                } catch (e: Exception) {
                    lastOpenError = e.message
                    continue
                }

                if (!openLatch.await(4, TimeUnit.SECONDS)) {
                    lastOpenError = "Timeout apertura sensore 50 MP"
                    break
                }
                val openedDev = deviceRef.get()
                if (openedDev != null) {
                    cameraDevice = openedDev
                    break
                }
                lastOpenError = openError.get()
                val errCode = errorCodeRef.get()
                if (errCode != CameraDevice.StateCallback.ERROR_CAMERA_IN_USE &&
                    errCode != CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE
                ) {
                    break
                }
            }
            val safeCameraDevice = cameraDevice
                ?: return CaptureOutcome(false, errorMessage = lastOpenError ?: "Impossibile aprire sensore 50 MP")

            yuvReader = ImageReader.newInstance(yuvSize.width, yuvSize.height, ImageFormat.YUV_420_888, 2)
            yuvReader.setOnImageAvailableListener({ reader ->
                reader.acquireLatestImage()?.close()
            }, handler)

            val jpegLatch = CountDownLatch(1)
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

                val sLatch = CountDownLatch(1)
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

            val resultLatch = CountDownLatch(1)
            val capturedIsoRef = AtomicReference(0)
            session.capture(stillReq.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { capturedIsoRef.set(it) }
                    resultLatch.countDown()
                }
            }, handler)

            resultLatch.await(7, TimeUnit.SECONDS)
            val gotJpeg = jpegLatch.await(7, TimeUnit.SECONDS)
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
            val jpgValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, jpgName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
                }
            }
            val jpegUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, jpgValues)
                ?: return CaptureOutcome(false, errorMessage = "Impossibile salvare JPEG 50 MP")
            context.contentResolver.openOutputStream(jpegUri)?.use { out ->
                out.write(bytes)
                out.flush()
            }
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
        } catch (e: Exception) {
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

        val rawSize = streamMap.getOutputSizes(ImageFormat.RAW_SENSOR)
            ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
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

        try {
            // 1. Apri il sensore Camera2
            val openLatch = CountDownLatch(1)
            val openError = AtomicReference<String?>(null)
            val deviceRef = AtomicReference<CameraDevice?>(null)

            camManager.openCamera(config.cameraId, handlerExecutor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    deviceRef.set(camera)
                    openLatch.countDown()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    openError.set("Sensore disconnesso")
                    openLatch.countDown()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    openError.set("Errore apertura sensore ($error)")
                    openLatch.countDown()
                }
            })

            if (!openLatch.await(4, TimeUnit.SECONDS)) {
                return CaptureOutcome(false, errorMessage = "Timeout apertura sensore RAW")
            }
            cameraDevice = deviceRef.get()
            if (cameraDevice == null) {
                return CaptureOutcome(false, errorMessage = openError.get() ?: "Impossibile aprire sensore RAW")
            }

            // 2. Prepara i 3 ImageReader (warm-up YUV + RAW_SENSOR + JPEG)
            yuvReader = ImageReader.newInstance(yuvSize.width, yuvSize.height, ImageFormat.YUV_420_888, 2)
            rawReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
            jpegReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)

            yuvReader.setOnImageAvailableListener({ reader ->
                reader.acquireLatestImage()?.close()
            }, handler)

            val rawLatch = CountDownLatch(1)
            val jpegLatch = CountDownLatch(1)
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
            val sessionLatch = CountDownLatch(1)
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
            session.setRepeatingRequest(previewReq.build(), null, handler)
            Thread.sleep(320L)

            // 5. Scatto sincronizzato RAW_SENSOR + JPEG
            val jpegOrientation = computeJpegOrientation(chars, config.targetRotation, config.isFrontCamera)
            val stillReq = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(rawReader.surface)
                addTarget(jpegReader.surface)
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
                set(CaptureRequest.JPEG_QUALITY, 100.toByte())
                applyCommonRequestControls(this, chars, config)
            }

            val resultLatch = CountDownLatch(1)
            val resultRef = AtomicReference<TotalCaptureResult?>(null)

            session.capture(stillReq.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    resultRef.set(result)
                    resultLatch.countDown()
                }
            }, handler)

            val gotResult = resultLatch.await(6, TimeUnit.SECONDS)
            val gotRaw = rawLatch.await(6, TimeUnit.SECONDS)
            val gotJpeg = jpegLatch.await(6, TimeUnit.SECONDS)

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
            val dngValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, dngName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/x-adobe-dng")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
                }
            }
            val dngUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, dngValues)
            if (dngUri != null) {
                DngCreator(chars, totalResult).use { dngCreator ->
                    dngCreator.setOrientation(degreesToExifOrientation(jpegOrientation))
                    context.contentResolver.openOutputStream(dngUri)?.use { out ->
                        dngCreator.writeImage(out, rawImage)
                    }
                }
            }

            // 7. Salva la copia JPEG abbinata per galleria e condivisione rapida social
            var jpegUri: Uri? = null
            if (gotJpeg && jpegImage != null) {
                val buf = jpegImage.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)

                val jpgValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, jpgName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
                    }
                }
                jpegUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, jpgValues)
                if (jpegUri != null) {
                    context.contentResolver.openOutputStream(jpegUri)?.use { out ->
                        out.write(bytes)
                    }
                }
            }

            return CaptureOutcome(success = true, jpegUri = jpegUri, dngUri = dngUri)
        } catch (e: Exception) {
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

    private fun applyCommonRequestControls(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        config: CaptureConfig
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, config.awbMode)

        if (config.manualFocusDist != null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, config.manualFocusDist)
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        if (config.manualIso != null || config.manualShutterNs != null) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            config.manualIso?.let { builder.set(CaptureRequest.SENSOR_SENSITIVITY, it) }
            config.manualShutterNs?.let { builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
        } else {
            val aeMode = when (config.flashMode) {
                1 -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                2 -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            if (config.flashMode == 3) {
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
        val abBand = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES) ?: IntArray(0)
        if (abBand.contains(CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_50HZ)) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_50HZ)
        } else if (abBand.contains(CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO)) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        }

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
