package com.nico.pixelprocam

import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Registro degli ultimi scatti, solo in memoria: tempi, esposizione e fusione, senza immagini né posizione.
 * Finisce nel rapporto di diagnostica quando l'utente lo chiede.
 */
class ShotLog {

    class Shot internal constructor(val label: String) {
        internal val pressedMs = SystemClock.elapsedRealtime()
        internal val pressedBootNs = SystemClock.elapsedRealtimeNanos()
        internal val pressedMonoNs = System.nanoTime()
        internal var sentMs = 0L
        internal var savedMs = 0L
        internal var readyMs = 0L
        internal var details = ""
        internal val lagsMs = ArrayList<Float>()

        @Volatile var fusion: String = ""
        /** Nel Ritratto: lo sfocato c'è, o perché non c'è. */
        @Volatile var blur: String = ""

        fun sent() {
            sentMs = SystemClock.elapsedRealtime()
        }

        fun saved() {
            savedMs = SystemClock.elapsedRealtime()
        }

        fun ready() {
            readyMs = SystemClock.elapsedRealtime()
        }

        /** Quanto è durata ogni parte della lavorazione, in fila: la prima si conta da quando la foto era salvata. */
        internal val steps = StringBuilder()
        private var stepMs = 0L

        fun step(name: String) {
            val now = SystemClock.elapsedRealtime()
            val from = if (stepMs != 0L) stepMs else if (savedMs != 0L) savedMs else now
            steps.append(' ').append(name).append(' ').append(now - from)
            stepMs = now
        }
    }

    /** Solo nell'app di prova: ogni fatto appena succede, con di che si tratta. */
    @Volatile var tell: ((String, String) -> Unit)? = null

    private val shots = ArrayDeque<Shot>()
    private val events = ArrayDeque<String>()

    /** Problemi e ripieghi della fotocamera, per capire dopo cosa è successo. */
    fun event(text: String) {
        tell?.invoke("fotocamera", text)
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(events) {
            events.addLast("$stamp $text")
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
    }

    fun eventLines(): List<String> = synchronized(events) { events.toList() }

    @Synchronized
    fun begin(label: String): Shot {
        val shot = Shot(label)
        shots.addLast(shot)
        while (shots.size > MAX_SHOTS) shots.removeFirst()
        tell?.invoke("foto", "scatto $label")
        return shot
    }

    /** La foto è finita del tutto: nel registro va la sua riga intera. */
    fun done(shot: Shot) {
        shot.ready()
        tell?.invoke("foto", "pronta ${synchronized(this) { describe(shot) }}")
    }

    /** Metadati di ogni foto a piena risoluzione, compresi gli scatti extra della fusione. */
    @Synchronized
    fun onStillResult(result: TotalCaptureResult) {
        val shot = shots.lastOrNull() ?: return
        val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
        if (timestamp != null) {
            // Secondo il telefono l'orologio del sensore conta o no il tempo in standby: vale quello più vicino
            val boot = timestamp - shot.pressedBootNs
            val mono = timestamp - shot.pressedMonoNs
            shot.lagsMs.add((if (abs(boot) < abs(mono)) boot else mono) / 1_000_000f)
        }
        if (shot.details.isEmpty()) {
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val boost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
            val exposure = (result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L) / 1_000_000f
            shot.details = String.format(
                Locale.US,
                "ISO %s%s %.1fms NR%s EDGE%s TONE%s ZSL%s lente %s",
                iso ?: "?",
                if (boost != null && boost != 100) "x${boost / 100f}" else "",
                exposure,
                result.get(CaptureResult.NOISE_REDUCTION_MODE) ?: "-",
                result.get(CaptureResult.EDGE_MODE) ?: "-",
                result.get(CaptureResult.TONEMAP_MODE) ?: "-",
                result.get(CaptureResult.CONTROL_ENABLE_ZSL) ?: "-",
                result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: "-"
            )
        }
    }

    /**
     * Una riga per scatto. "sensore" è il ritardo tra il tocco e l'immagine: negativo vuol dire che il telefono ha usato
     * fotogrammi precedenti al tocco.
     */
    @Synchronized
    fun lines(): List<String> = shots.map { describe(it) }

    private fun describe(s: Shot): String {
        val sensor = if (s.lagsMs.isEmpty()) "?" else s.lagsMs.joinToString("/") { String.format(Locale.US, "%.0f", it) }
        return buildString {
            append(s.label)
            append(" | invio ").append(delta(s, s.sentMs))
            append(" sensore ").append(sensor)
            append(" salvata ").append(delta(s, s.savedMs))
            append(" pronta ").append(delta(s, s.readyMs)).append(" ms")
            if (s.details.isNotEmpty()) append(" | ").append(s.details)
            if (s.fusion.isNotEmpty()) append(" | ").append(s.fusion)
            if (s.blur.isNotEmpty()) append(" | ").append(s.blur)
            if (s.steps.isNotEmpty()) append(" | tappe").append(s.steps).append(" ms")
        }
    }

    private fun delta(shot: Shot, whenMs: Long): String = if (whenMs == 0L) "-" else (whenMs - shot.pressedMs).toString()

    companion object {
        private const val MAX_SHOTS = 24
        private const val MAX_EVENTS = 40
    }
}
