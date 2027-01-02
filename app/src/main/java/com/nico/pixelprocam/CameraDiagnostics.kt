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

    /** CameraExtensionCharacteristics.EXTENSION_EYES_FREE_VIDEOGRAPHY, da Android 15: un video tenuto fermo dal telefono. */
    private const val STEADY_VIDEO = 5

    fun buildReport(context: Context, session: List<Pair<String, String>>): String {
        val sb = StringBuilder(16_384)
        sb.appendLine("GcamPro - diagnostica fotocamera")
        sb.appendLine("Data: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}")
        val appVersion = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val since = java.text.SimpleDateFormat("dd/MM HH:mm", Locale.US).format(java.util.Date(info.lastUpdateTime))
            "${info.versionName} (${info.longVersionCode}), installata il $since"
        } catch (_: Exception) {
            "?"
        }
        sb.appendLine("App: $appVersion")
        sb.appendLine("Telefono: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}, build ${Build.DISPLAY}")
        sb.appendLine()
        sb.appendLine(CloseNotes.report(context).trimEnd())
        sb.appendLine()
        sb.appendLine("== Ultimi filmati ==")
        for (line in lastFilms(context)) sb.appendLine(line)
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

    /** Processore, memoria e temperatura in questo momento. Ogni voce è protetta: non tutti i telefoni le lasciano leggere. */
    fun describePhone(context: Context): List<Pair<String, String>> {
        fun read(block: () -> String): String = try {
            block()
        } catch (_: Exception) {
            "non leggibile"
        }
        return listOf(
            "Processore" to read {
                val cores = Runtime.getRuntime().availableProcessors()
                val speeds = (0 until cores).mapNotNull {
                    java.io.File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").takeIf { f -> f.canRead() }?.readText()?.trim()?.toLongOrNull()
                }
                "$cores core" + (if (speeds.isEmpty()) "" else speeds.groupingBy { it }.eachCount().entries.sortedByDescending { it.key }
                    .joinToString(prefix = ": ") { (hz, n) -> String.format(Locale.US, "%d da %.2f GHz", n, hz / 1e6) }) +
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ", ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else "")
            },
            "Memoria del telefono" to read {
                val info = android.app.ActivityManager.MemoryInfo()
                (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(info)
                String.format(Locale.US, "%.1f GB, liberi %.1f GB", info.totalMem / 1e9, info.availMem / 1e9)
            },
            "Memoria usata dall'app" to read {
                val m = android.os.Debug.MemoryInfo()
                android.os.Debug.getMemoryInfo(m)
                "${m.totalPss / 1024} MB, grafica ${m.getMemoryStat("summary.graphics")?.toLongOrNull()?.div(1024) ?: "?"} MB"
            },
            // Appena installata l'app gira a freddo finché il telefono non ne prepara il codice: i primi gesti sono meno fluidi
            "Codice dell'app" to read {
                val state = androidx.profileinstaller.ProfileVerifier.getCompilationStatusAsync()
                if (!state.isDone) "non si sa ancora" else state.get().let {
                    when {
                        it.isCompiledWithProfile -> "già preparato dal telefono"
                        it.hasProfileEnqueuedForCompilation() -> "a freddo, il telefono lo prepara quando è in carica"
                        else -> "a freddo (${it.profileInstallResultCode})"
                    }
                }
            },
            "Ritmo dello schermo" to read {
                val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                val display = (context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
                val now = display.mode
                val offered = display.supportedModes.filter { it.physicalWidth == now.physicalWidth }.map { it.refreshRate }.distinct().sorted()
                String.format(Locale.US, "adesso %.0f Hz, offerti %s", display.refreshRate, offered.joinToString("/") { "%.0f".format(Locale.US, it) }) +
                    (if (power.isPowerSaveMode) ", RISPARMIO ENERGETICO ACCESO" else "")
            },
            "Temperatura" to read {
                val room = warmth(context)
                heat(context) + if (room.isNaN()) "" else String.format(Locale.US, ", %.0f%% del limite", room * 100)
            }
        )
    }

    private fun heat(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "?"
        val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        return when (power.currentThermalStatus) {
            android.os.PowerManager.THERMAL_STATUS_NONE -> "normale"
            android.os.PowerManager.THERMAL_STATUS_LIGHT -> "tiepido"
            android.os.PowerManager.THERMAL_STATUS_MODERATE -> "caldo, il telefono comincia a rallentare"
            else -> "molto caldo (${power.currentThermalStatus})"
        }
    }

    /** Quanto manca al punto in cui il telefono rallenta per il calore: 1 = ci siamo. */
    private fun warmth(context: Context): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) (context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).getThermalHeadroom(0) else Float.NaN

    /** Batteria, calore, memoria e spazio: nel registro dell'app di prova si riscrivono solo quando cambiano davvero. */
    fun vitals(context: Context): List<AppDiary.Fact> {
        val out = ArrayList<AppDiary.Fact>()
        fun add(name: String, read: () -> AppDiary.Fact?) { try { read()?.let { out.add(it) } } catch (_: Exception) { } }
        val battery = try { context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null }
        if (battery != null) {
            val level = battery.getIntExtra("level", -1)
            val full = battery.getIntExtra("scale", 100).coerceAtLeast(1)
            out.add(AppDiary.Fact("batteria", "${level * 100 / full}%"))
            val warm = battery.getIntExtra("temperature", 0) / 10f
            out.add(AppDiary.Fact("batteria a", String.format(Locale.US, "%.1f gradi", warm), (warm / 1.5f).toInt().toString()))
            out.add(AppDiary.Fact("in carica", if (battery.getIntExtra("plugged", 0) != 0) "sì" else "no"))
        }
        add("calore") { AppDiary.Fact("telefono", heat(context)) }
        add("limite") {
            warmth(context).takeIf { !it.isNaN() }?.let { AppDiary.Fact("calore", String.format(Locale.US, "%.0f%% del limite", it * 100), (it * 10f).toInt().toString()) }
        }
        add("memoria") {
            val run = Runtime.getRuntime()
            val used = (run.totalMemory() - run.freeMemory() + android.os.Debug.getNativeHeapAllocatedSize()) / 1_048_576L
            AppDiary.Fact("memoria usata", "$used MB", (used / 120L).toString())
        }
        add("libera") {
            val info = android.app.ActivityManager.MemoryInfo()
            context.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(info)
            AppDiary.Fact("memoria libera del telefono", "${info.availMem / 1_048_576L} MB${if (info.lowMemory) " (SCARSA)" else ""}", "${info.availMem / 1_073_741_824L}${info.lowMemory}")
        }
        add("spazio") {
            val free = android.os.StatFs(Environment.getDataDirectory().path).availableBytes / 1_073_741_824L
            AppDiary.Fact("spazio libero", "$free GB", (free / 5L).toString())
        }
        return out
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
        line("punti del sensore") {
            val size = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) ?: return@line null
            val mm = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val whole = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION) else null
            fun pitch(w: Int) = if (mm == null) "" else String.format(Locale.US, " da %.2f micron", mm.width * 1000 / w)
            "${size.width}x${size.height}${pitch(size.width)}" + (whole?.let { ", interi ${it.width}x${it.height}${pitch(it.width)}" } ?: "")
        }
        line("punti uniti insieme") { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) c.get(CameraCharacteristics.SENSOR_INFO_BINNING_FACTOR) else null }
        line("filtro colore") { c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) }
        line("versione del produttore") { c.get(CameraCharacteristics.INFO_VERSION) }
        line("voci del produttore") { c.keys.map { it.name }.filterNot { it.startsWith("android.") }.take(80).joinToString() }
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
            line("mirino, immagini al secondo") {
                val all = map.getOutputSizes(SurfaceTexture::class.java).orEmpty().map { it to map.getOutputMinFrameDuration(SurfaceTexture::class.java, it) }
                fun names(list: List<Pair<Size, Long>>) = list.sortedByDescending { it.first.width * it.first.height }.joinToString { "${it.first.width}x${it.first.height}" }
                val fast = all.filter { it.second in 1L..17_200_000L }
                "60: ${names(fast).ifEmpty { "nessuna" }}; 30: ${names(all.filter { it.second > 17_200_000L && it.first.width >= 1200 })}"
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) for (type in listOf(CameraExtensionCharacteristics.EXTENSION_NIGHT, STEADY_VIDEO)) {
                line("estensione ${extensionName(type)}") {
                    val ext = manager.getCameraExtensionCharacteristics(id)
                    if (type !in ext.supportedExtensions) return@line null
                    val live = topSizes(ext.getExtensionSupportedSizes(type, SurfaceTexture::class.java).toTypedArray(), 4)
                    val stills = topSizes(ext.getExtensionSupportedSizes(type, ImageFormat.JPEG).toTypedArray(), 2)
                    val keys = ext.getAvailableCaptureRequestKeys(type).map { it.name.removePrefix("android.") }.sorted()
                    "mirino $live; foto $stills; comandi ${keys.joinToString()}"
                }
            }
        }
    }

    /** Come sono davvero gli ultimi video salvati: misura, immagini al secondo, peso. */
    private fun lastFilms(context: Context): List<String> = try {
        val out = ArrayList<String>()
        val video = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        context.contentResolver.query(
            video, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("GCAMPRO_VID_%"), "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        )?.use { c ->
            while (c.moveToNext() && out.size < 4) out.add("${c.getString(1)}: ${describeFilm(context, android.content.ContentUris.withAppendedId(video, c.getLong(0)))}")
        }
        out.ifEmpty { listOf("nessuno") }
    } catch (e: Exception) {
        listOf("non leggibili: ${e.javaClass.simpleName}")
    }

    /** Misura, ritmo, durata, peso e codifica di un filmato. */
    fun describeFilm(context: Context, film: Uri): String {
        val reader = android.media.MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, film)
            fun get(key: Int): Long = reader.extractMetadata(key)?.toLongOrNull() ?: 0L
            val ms = get(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION).coerceAtLeast(1L)
            val frames = get(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
            val bytes = context.contentResolver.openAssetFileDescriptor(film, "r")?.use { it.length } ?: 0L
            String.format(
                Locale.US, "%dx%d, %.1f immagini al secondo, %.1f s, %.0f Mbit/s, %.1f MB%s",
                get(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), get(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                frames * 1000.0 / ms, ms / 1000.0, bytes * 8.0 / ms / 1000.0, bytes / 1_048_576.0,
                if (reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes") ", con audio" else ", senza audio"
            )
        } catch (e: Exception) {
            "non leggibile (${e.javaClass.simpleName})"
        } finally {
            try { reader.release() } catch (_: Exception) { }
        }
    }

    /** Misura e peso di una foto appena salvata. */
    fun describePhoto(context: Context, photo: Uri): String = try {
        val bytes = context.contentResolver.openAssetFileDescriptor(photo, "r")?.use { it.length } ?: 0L
        val size = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(photo)?.use { android.graphics.BitmapFactory.decodeStream(it, null, size) }
        String.format(Locale.US, "%dx%d, %.1f MB", size.outWidth, size.outHeight, bytes / 1_048_576.0)
    } catch (e: Exception) {
        "non leggibile (${e.javaClass.simpleName})"
    }

    private fun extensionName(type: Int): String = when (type) {
        CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> "AUTO"
        CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> "VOLTO"
        CameraExtensionCharacteristics.EXTENSION_BOKEH -> "BOKEH"
        CameraExtensionCharacteristics.EXTENSION_HDR -> "HDR"
        CameraExtensionCharacteristics.EXTENSION_NIGHT -> "NOTTURNA"
        STEADY_VIDEO -> "VIDEO STABILE"
        else -> "tipo $type"
    }

    private fun topSizes(sizes: Array<Size>?, count: Int): String? =
        sizes?.sortedByDescending { it.width.toLong() * it.height }
            ?.take(count)
            ?.joinToString { "${it.width}x${it.height}" }
}
