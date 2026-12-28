package com.nico.pixelprocam

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Rapporto di testo su cosa la fotocamera di QUESTO telefono espone davvero alle app: serve a tarare il codice sui
 * dati reali invece che sulle schede tecniche. Contiene solo caratteristiche hardware, nessuna foto né posizione.
 */
object CameraDiagnostics {

    fun buildReport(context: Context, session: List<Pair<String, String>>): String {
        val sb = StringBuilder(16_384)
        sb.appendLine("GcamPro - diagnostica fotocamera")
        sb.appendLine("Data: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}")
        val appVersion = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        } catch (_: Exception) {
            "?"
        }
        sb.appendLine("App: $appVersion")
        sb.appendLine("Telefono: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}, build ${Build.DISPLAY}")
        sb.appendLine()
        sb.appendLine("== Sessione ==")
        for ((name, value) in session) sb.appendLine("$name: $value")

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            sb.appendLine("CameraManager non disponibile")
            return sb.toString()
        }
        val ids = try {
            manager.cameraIdList.toList()
        } catch (_: Exception) {
            emptyList()
        }
        sb.appendLine()
        sb.appendLine("ID apribili: ${ids.joinToString()}")
        val described = HashSet<String>()
        for (id in ids) {
            describeCamera(sb, manager, id, "camera $id")
            described.add(id)
            val physical = try {
                manager.getCameraCharacteristics(id).physicalCameraIds.toList()
            } catch (_: Exception) {
                emptyList()
            }
            for (physId in physical) {
                if (described.add(physId)) describeCamera(sb, manager, physId, "sensore fisico $physId (dentro $id)")
            }
        }
        return sb.toString()
    }

    fun saveToDownloads(context: Context, report: String): Uri? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "GcamPro_diagnostica_$stamp.txt")
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GcamPro")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.use { it.write(report.toByteArray(Charsets.UTF_8)) } ?: return null
        return uri
    }

    private fun describeCamera(sb: StringBuilder, manager: CameraManager, id: String, title: String) {
        sb.appendLine()
        sb.appendLine("== $title ==")
        val c = try {
            manager.getCameraCharacteristics(id)
        } catch (e: Exception) {
            sb.appendLine("non leggibile: ${e.message}")
            return
        }
        // Ogni voce è protetta: un valore anomalo del produttore non deve far saltare tutto il rapporto
        fun line(name: String, value: () -> Any?) {
            val text = try {
                value()?.toString()
            } catch (e: Exception) {
                "errore ${e.javaClass.simpleName}"
            }
            if (!text.isNullOrEmpty()) sb.appendLine("$name: $text")
        }

        line("lato") {
            when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraMetadata.LENS_FACING_FRONT -> "frontale"
                CameraMetadata.LENS_FACING_BACK -> "posteriore"
                else -> "altro"
            }
        }
        line("livello hw") { c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) }
        line("capacità") { c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.sorted()?.joinToString() }
        line("sensori fisici") { c.physicalCameraIds.joinToString() }
        line("focale mm") { c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString() }
        line("diaframma") { c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.joinToString() }
        line("sensore mm") {
            c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { "${it.width} x ${it.height}" }
        }
        line("fuoco minimo (diottrie)") { c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) }
        line("ISO") { c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { "${it.lower}-${it.upper}" } }
        line("ISO analogico max") { c.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY) }
        line("tempi (ms)") {
            c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let {
                String.format(Locale.US, "%.4f-%.0f", it.lower / 1e6, it.upper / 1e6)
            }
        }
        line("base tempi") { c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            line("zoom") { c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { "${it.lower}-${it.upper}" } }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            line("override (1=zoom rapido)") {
                c.get(CameraCharacteristics.CONTROL_AVAILABLE_SETTINGS_OVERRIDES)?.joinToString()
            }
        }
        line("OIS") { c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.joinToString() }
        line("stabilizzazione video") {
            c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.joinToString()
        }
        line("modi esposizione (6=low light boost)") {
            c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.joinToString()
        }
        line("intervalli fps") {
            c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.joinToString { "${it.lower}-${it.upper}" }
        }
        line("ZSL richiedibile") {
            c.availableCaptureRequestKeys.any { it.name == CaptureRequest.CONTROL_ENABLE_ZSL.name }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            line("profili HDR video") {
                c.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles?.joinToString()
            }
        }

        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map != null) {
            line("mirino") { topSizes(map.getOutputSizes(SurfaceTexture::class.java), 6) }
            line("mirino 1440x1080 fps max") {
                val ns = map.getOutputMinFrameDuration(SurfaceTexture::class.java, Size(1440, 1080))
                if (ns > 0L) String.format(Locale.US, "%.1f", 1e9 / ns) else null
            }
            line("JPEG") { topSizes(map.getOutputSizes(ImageFormat.JPEG), 5) }
            line("YUV") { topSizes(map.getOutputSizes(ImageFormat.YUV_420_888), 4) }
            line("RAW sensore") { topSizes(map.getOutputSizes(ImageFormat.RAW_SENSOR), 3) }
            line("RAW10") { topSizes(map.getOutputSizes(ImageFormat.RAW10), 3) }
            line("RAW fps max") {
                val size = map.getOutputSizes(ImageFormat.RAW_SENSOR)
                    ?.maxByOrNull { it.width.toLong() * it.height } ?: return@line null
                val ns = map.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, size)
                if (ns > 0L) String.format(Locale.US, "%.1f", 1e9 / ns) else null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                line("Ultra HDR") { topSizes(map.getOutputSizes(ImageFormat.JPEG_R), 3) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val maxMap = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            if (maxMap != null) {
                line("JPEG piena risoluzione") { topSizes(maxMap.getOutputSizes(ImageFormat.JPEG), 3) }
                line("RAW piena risoluzione") { topSizes(maxMap.getOutputSizes(ImageFormat.RAW_SENSOR), 2) }
            }
            line("estensioni Camera2") {
                manager.getCameraExtensionCharacteristics(id).supportedExtensions
                    .joinToString { extensionName(it) }
                    .ifEmpty { "nessuna" }
            }
        }
    }

    private fun extensionName(type: Int): String = when (type) {
        CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> "AUTO"
        CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> "VOLTO"
        CameraExtensionCharacteristics.EXTENSION_BOKEH -> "BOKEH"
        CameraExtensionCharacteristics.EXTENSION_HDR -> "HDR"
        CameraExtensionCharacteristics.EXTENSION_NIGHT -> "NOTTURNA"
        else -> "tipo $type"
    }

    private fun topSizes(sizes: Array<Size>?, count: Int): String? =
        sizes?.sortedByDescending { it.width.toLong() * it.height }
            ?.take(count)
            ?.joinToString { "${it.width}x${it.height}" }
}
