package com.nico.pixelprocam

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.view.Surface
import android.view.TextureView
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Prove dentro il telefono delle parti che parlano direttamente con la fotocamera, senza CameraX: RAW, scatto alla massima
 * risoluzione e zoom oltre 15x. Provano ogni fotocamera che offre quella funzione, anche se l'app di solito ne usa
 * un'altra: così vanno anche su un telefono emulato, dove la fotocamera "a più lenti" è quella frontale.
 */
@RunWith(AndroidJUnit4::class)
class DirectCameraTest {

    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(CameraManager::class.java)
    private val helper = RawCaptureHelper(context)

    private fun chars(id: String) = manager.getCameraCharacteristics(id)
    private fun isFront(id: String) = chars(id).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT
    private fun note(text: String) = Log.i("GcamProTest", text)

    private fun config(id: String, iso: Int? = null, ns: Long? = null, flash: Int = 0) = RawCaptureHelper.CaptureConfig(
        cameraId = id, targetRotation = Surface.ROTATION_0, isFrontCamera = isFront(id), zoomRatio = 1f,
        preferHighResJpeg = false, manualIso = iso, manualShutterNs = ns, manualFocusDist = null, evCompensation = 0,
        awbMode = CameraMetadata.CONTROL_AWB_MODE_AUTO, flashMode = flash
    )

    private fun bytes(uri: Uri): ByteArray = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    private fun size(uri: Uri): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val b = bytes(uri)
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        return o.outWidth to o.outHeight
    }

    /** Nessun file lasciato "in arrivo" dall'app: in galleria sarebbero voci vuote. */
    private fun pendingFiles(): Int {
        val uri = MediaStore.setIncludePending(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        return context.contentResolver.query(uri, arrayOf("_id"), "is_pending=1", null, null)!!.use { it.count }
    }

    // ------------------------------------------------------------------------------------------------ RAW

    @Test
    fun rawAndJpegFromEveryCameraThatOffersIt() {
        val ids = manager.cameraIdList.filter { helper.supportsRaw(it) }
        assumeTrue("nessuna fotocamera offre il RAW", ids.isNotEmpty())
        for (id in ids) repeat(2) { round ->
            val t = SystemClock.elapsedRealtime()
            val out = helper.captureRawAndJpegSync(config(id))
            val ms = SystemClock.elapsedRealtime() - t
            assertTrue("fotocamera $id, scatto ${round + 1}: ${out.errorMessage}", out.success)
            assertNotNull("manca il JPEG", out.jpegUri)
            assertNotNull("manca il DNG: ${out.errorMessage}", out.dngUri)
            val dng = bytes(out.dngUri!!)
            assertTrue("il DNG non è un TIFF", dng[0] == dng[1] && (dng[0] == 'I'.code.toByte() || dng[0] == 'M'.code.toByte()))
            val raw = chars(id).get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)!!
            assertTrue("DNG incompleto: ${dng.size} byte", dng.size > raw.width * raw.height)
            note("RAW fotocamera $id: ${raw.width}x${raw.height}, ${dng.size / 1024} KB, JPEG ${size(out.jpegUri!!)}, $ms ms")
        }
        assertEquals("file incompleti in galleria", 0, pendingFiles())
    }

    @Test
    fun rawUsesTheIsoAndTimeChosenByHand() {
        val id = manager.cameraIdList.firstOrNull { helper.supportsRaw(it) }
        assumeTrue(id != null)
        val isoRange = chars(id!!).get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)!!
        val iso = (isoRange.lower * 4).coerceAtMost(isoRange.upper)
        val out = helper.captureRawAndJpegSync(config(id, iso = iso, ns = 8_000_000L))
        assertTrue(out.errorMessage, out.success)
        val exif = context.contentResolver.openInputStream(out.jpegUri!!)!!.use { ExifInterface(it) }
        val gotIso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
        val gotTime = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
        note("RAW manuale: chiesti ISO $iso e 1/125, nel file ISO $gotIso e $gotTime s")
        assertTrue("ISO chiesto $iso, usato $gotIso", abs(gotIso - iso) <= iso / 10)
        assertTrue("tempo chiesto 0.008, usato $gotTime", abs(gotTime - 0.008) < 0.001)
    }

    @Test
    fun rawOnCameraThatLacksItFailsQuicklyAndLeavesNothing() {
        val t = SystemClock.elapsedRealtime()
        val out = helper.captureRawAndJpegSync(config(manager.cameraIdList.first()).copy(cameraId = "fotocamera-inesistente-99"))
        assertTrue(!out.success && out.errorMessage != null)
        assertTrue("troppa attesa", SystemClock.elapsedRealtime() - t < 2_000)
        assertEquals(0, pendingFiles())
    }

    // ------------------------------------------------------------------------------------------------ massima risoluzione

    @Test
    fun fullSensorPhotoFromEveryCameraThatOffersIt() {
        val ids = manager.cameraIdList.filter { helper.probeHighResJpegSpec(it, false) != null }
        assumeTrue("nessuna fotocamera dichiara una foto da almeno 20 MP", ids.isNotEmpty())
        for (id in ids) {
            val spec = helper.probeHighResJpegSpec(id, false)!!
            val t = SystemClock.elapsedRealtime()
            val out = helper.captureUltraHighResJpegSync(config(id).copy(preferHighResJpeg = true))
            val ms = SystemClock.elapsedRealtime() - t
            assertTrue("fotocamera $id: ${out.errorMessage}", out.success)
            val (w, h) = size(out.jpegUri!!)
            note("massima risoluzione fotocamera $id: dichiarata ${spec.size}, salvata ${w}x$h, ISO ${out.capturedIso}, $ms ms")
            assertEquals("risoluzione diversa da quella promessa", spec.size.width.toLong() * spec.size.height, w.toLong() * h)
        }
        assertEquals(0, pendingFiles())
    }

    @Test
    fun fullSensorPhotoIsRefusedAtOnceWhereMissing() {
        val id = manager.cameraIdList.firstOrNull { helper.probeHighResJpegSpec(it, false) == null }
        assumeTrue("tutte le fotocamere hanno la massima risoluzione", id != null)
        val t = SystemClock.elapsedRealtime()
        val out = helper.captureUltraHighResJpegSync(config(id!!))
        assertTrue(!out.success)
        assertTrue("troppa attesa", SystemClock.elapsedRealtime() - t < 2_000)
    }

    // ------------------------------------------------------------------------------------------------ oltre 15x

    private class Events : DualStreamZoomController.Callbacks {
        val ready = LinkedBlockingQueue<String>()
        val firstFrame = LinkedBlockingQueue<Long>()
        val photos = LinkedBlockingQueue<Pair<Uri?, String?>>()
        val videoStarted = LinkedBlockingQueue<Long>()
        val videos = LinkedBlockingQueue<Pair<Uri?, String?>>()
        @Volatile var telemetry = 0

        override fun onDualStreamReady(pipOpticalZoom: Float, pipSensorTag: String) { ready.add("$pipSensorTag a $pipOpticalZoom") }
        override fun onFirstMainFrameRendered() { firstFrame.add(SystemClock.elapsedRealtime()) }
        override fun onDualStreamUnavailable(reason: String) { ready.add("!$reason") }
        override fun onTelemetryFrame(
            iso: Int?, exposureNs: Long?, aperture: Float?, physicalId: String?,
            wbGains: android.hardware.camera2.params.RggbChannelVector?, frameDurationNs: Long?, reportedFpsRange: Range<Int>?
        ) { telemetry++ }
        override fun onPhotoCaptured(uri: Uri?, errorMessage: String?) { photos.add(uri to errorMessage) }
        override fun onVideoRecordingStarted() { videoStarted.add(SystemClock.elapsedRealtime()) }
        override fun onVideoRecordingFinalized(uri: Uri?, errorMessage: String?) { videos.add(uri to errorMessage) }
    }

    /** Fotocamera a più lenti e i suoi due sensori, oppure null. */
    private fun multiLens(): Triple<String, String, String>? = manager.cameraIdList.firstNotNullOfOrNull { id ->
        val lenses = chars(id).physicalCameraIds.toList()
        if (lenses.size >= 2 && DualStreamZoomController.isDevicePotentiallySupported(context, id, lenses[0], lenses[1])) {
            Triple(id, lenses[0], lenses[1])
        } else null
    }

    private fun params(cam: Triple<String, String, String>, video: Boolean) = DualStreamZoomController.SessionParams(
        logicalCameraId = cam.first, mainPhysicalId = cam.second, telePhysicalId = cam.third, teleOpticalZoom = 5f,
        isVideoMode = video, prefer16x9 = video, preferHighResPhoto = false, initialHwZoom = 4f,
        displayRotation = Surface.ROTATION_0, videoWidth = 1280, videoHeight = 720, videoFps = 30,
        videoBitrateBps = 12_000_000, useHevcVideo = false, maxMediaQuality = true
    )

    private val controls = DualStreamZoomController.ControlState(
        hwZoom = 4f, evCompensation = 0, manualIso = null, manualShutterNs = null, manualFocusDist = null,
        wbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO, continuousAf = true, oisEnabled = true, previewStabEnabled = true,
        monochromeEffect = false, targetFpsRange = null, disablePreviewEdge = false, lockAwb = false, torchEnabled = false,
        flashModeOrdinal = 0
    )

    private fun onScreen(video: Boolean, body: (DualStreamZoomController, Events, () -> Unit) -> Unit) {
        val cam = multiLens()
        assumeTrue("nessuna fotocamera a più lenti", cam != null)
        val events = Events()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var controller: DualStreamZoomController
            lateinit var main: TextureView
            lateinit var pip: TextureView
            scenario.onActivity { a ->
                main = TextureView(a)
                pip = TextureView(a)
                a.setContentView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(main, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 3f))
                    addView(pip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                })
                controller = DualStreamZoomController(a, events)
            }
            val start = { scenario.onActivity { controller.start(main, pip, params(cam!!, video), controls) }; Unit }
            try {
                start()
                val state = events.ready.poll(20, TimeUnit.SECONDS)
                assertTrue("mirino oltre 15x non partito: $state", state != null && !state.startsWith("!"))
                assertNotNull("nessuna immagine nel mirino oltre 15x", events.firstFrame.poll(20, TimeUnit.SECONDS))
                note("oltre 15x sulla fotocamera ${cam!!.first}: riquadro $state")
                body(controller, events, start)
            } finally {
                scenario.onActivity { controller.closeSync() }
            }
        }
    }

    @Test
    fun beyond15xTakesPhotosWhileZooming() = onScreen(video = false) { controller, events, _ ->
        repeat(3) { k ->
            controller.setZoomRatio(4f + 2f * k)
            controller.captureJpeg(Surface.ROTATION_0)
            val (uri, error) = events.photos.poll(25, TimeUnit.SECONDS) ?: (null to "nessuna risposta")
            assertNotNull("foto ${k + 1}: $error", uri)
            val (w, h) = size(uri!!)
            assertTrue("foto vuota", w > 600 && h > 400)
            note("foto oltre 15x n. ${k + 1}: ${w}x$h")
        }
        assertTrue("nessun dato dalla fotocamera", events.telemetry > 0)
        assertTrue("una foto ha risposto due volte", events.photos.isEmpty())
    }

    private fun durationMs(uri: Uri): Long = MediaMetadataRetriever().run {
        setDataSource(context, uri)
        val ms = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        release()
        ms
    }

    @Test
    fun beyond15xVideoIsSavedWhenStopped() = onScreen(video = true) { controller, events, _ ->
        repeat(2) { k ->
            controller.startVideoRecording(withAudio = true, displayRotation = Surface.ROTATION_0)
            assertNotNull("registrazione ${k + 1} non partita: ${events.videos.peek()}", events.videoStarted.poll(20, TimeUnit.SECONDS))
            SystemClock.sleep(4_000)
            controller.stopVideoRecording()
            val (uri, error) = events.videos.poll(20, TimeUnit.SECONDS) ?: (null to "nessuna risposta")
            assertNotNull("video ${k + 1}: $error", uri)
            note("video oltre 15x n. ${k + 1}: ${durationMs(uri!!)} ms")
            assertTrue("video vuoto", durationMs(uri) > 1_000)
            // La sessione torna al solo mirino prima della registrazione seguente
            assertNotNull(events.ready.poll(20, TimeUnit.SECONDS))
        }
    }

    @Test
    fun beyond15xVideoSurvivesLeavingTheApp() = onScreen(video = true) { controller, events, _ ->
        controller.startVideoRecording(withAudio = true, displayRotation = Surface.ROTATION_0)
        assertNotNull(events.videoStarted.poll(20, TimeUnit.SECONDS))
        SystemClock.sleep(4_000)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { controller.closeSync() }
        val (uri, error) = events.videos.poll(20, TimeUnit.SECONDS) ?: (null to "nessuna risposta")
        assertNotNull("uscendo dall'app il video va perso: $error", uri)
        assertTrue("video vuoto", durationMs(uri!!) > 1_000)
    }

    @Test
    fun beyond15xOpensAndClosesQuicklyWithoutLeavingTheCameraBusy() {
        onScreen(video = false) { controller, events, start ->
            repeat(5) {
                InstrumentationRegistry.getInstrumentation().runOnMainSync { controller.closeSync() }
                start()
                SystemClock.sleep(if (it % 2 == 0) 60L else 700L)
            }
            events.photos.clear()
            var state: String? = null
            val end = SystemClock.elapsedRealtime() + 20_000
            while (SystemClock.elapsedRealtime() < end && !controller.isActive) state = events.ready.poll(500, TimeUnit.MILLISECONDS) ?: state
            assertTrue("dopo aperture ravvicinate il mirino non torna: $state", controller.isActive)
            controller.captureJpeg(Surface.ROTATION_0)
            assertNotNull(events.photos.poll(25, TimeUnit.SECONDS)?.first)
        }
        // La fotocamera dev'essere libera per il RAW, che la apre da capo
        val raw = manager.cameraIdList.firstOrNull { helper.supportsRaw(it) } ?: return
        assertTrue(helper.captureRawAndJpegSync(config(raw)).success)
    }

    // ------------------------------------------------------------------------------------------------ limiti dichiarati

    @Test
    fun declaredLimitsAreCoherentOnEveryCamera() {
        val provider = ProcessCameraProvider.getInstance(context).get(20, TimeUnit.SECONDS)
        for (selector in listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)) {
            if (!provider.hasCamera(selector)) continue
            val facts = CameraFacts.of(provider, selector)
            assertNotNull(facts)
            val video = facts!!.readVideo()
            val photo = facts.photoSize(wide = false)
            assertNotNull("nessuna misura di foto 4:3", photo)
            for (want in listOf(24, 30, 60)) {
                val fps = facts.videoFps(want, 1920, 1080)
                // Dove i 24 fps mancano si registra a 30, mai a 60
                assertTrue("chiesti $want fps, promessi $fps", fps in listOf(24, 30, 60) && fps <= maxOf(want, 30))
                val range = facts.videoRange(fps)
                assertTrue("$fps fps senza un intervallo dichiarato: $range", range != null && facts.fps.any { it.low == range.lower && it.high == range.upper })
            }
            note(
                "fotocamera ${facts.cameraId}: foto $photo, 60 fps in 1080p=${facts.videoFps(60, 1920, 1080) == 60}, " +
                    "4K=${video.records4k}, 10 bit=${video.hlg10}, stabilizzazione video=${video.stabilization}, " +
                    "manuale=${facts.manualSensor}, fps ${facts.fps}"
            )
        }
    }
}
