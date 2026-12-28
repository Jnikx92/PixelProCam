package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Logica dello zoom a latenza compensata (Kotlin puro, nessuna dipendenza Android: si può provare anche su PC).
 *
 * Problema: tra la richiesta di zoom e il primo fotogramma a schermo con quello zoom passano circa 100 ms, e in
 * penombra il mirino scende a 15-30 fps. Il dito va avanti e l'immagine insegue a scatti.
 *
 * Soluzione: ogni CaptureResult dice con quale zoom ESATTO è stato esposto ogni fotogramma, con lo stesso timestamp
 * del SurfaceTexture. A ogni vsync del display il fotogramma viene scalato in GPU di (zoom desiderato / zoom reale):
 * il mirino segue il dito alla frequenza del display anche se il sensore va a 15 fps, e appena la fotocamera
 * raggiunge il valore richiesto la scala torna da sola a 1.
 */
class ZoomSyncModel {

    companion object {
        private const val FRAME_RING = 48
        private const val WANT_RING = 12
        private const val CMD_RING = 48

        private const val MATCH_TOLERANCE_NS = 2_000_000L
        private const val STALE_RESULT_NS = 450_000_000L
        private const val MAX_PREDICT_NS = 140_000_000L

        // I campioni UI vengono riletti con ~1 vsync di ritardo: elimina il tremolio tra thread UI e thread GL
        private const val RESAMPLE_DELAY_NS = 8_500_000L
        private const val SAMPLE_GAP_NS = 40_000_000L
        private const val SAMPLE_STEP_NS = 16_600_000L

        private const val CATCH_UP_TAU_S = 0.050
        private const val BIAS_TAU_S = 0.150
        private const val STEADY_NS = 350_000_000L
        private const val MAX_SCALE_LOG = 1.45 // ~4,2x

        private const val DEFAULT_LATENCY_NS = 105_000_000.0
        private const val MIN_LATENCY_NS = 45_000_000.0
        private const val MAX_LATENCY_NS = 300_000_000.0
    }

    private val lock = Any()

    private val frameTs = LongArray(FRAME_RING)
    private val frameLog = DoubleArray(FRAME_RING)
    private var frameCount = 0

    private val wantTs = LongArray(WANT_RING)
    private val wantLog = DoubleArray(WANT_RING)
    private var wantCount = 0

    private val cmdTs = LongArray(CMD_RING)
    private val cmdLog = DoubleArray(CMD_RING)
    private var cmdCount = 0

    private var residualLog = 0.0
    private var biasLog = 0.0
    private var lastVsyncNs = 0L
    private var lastScaleLog = 0.0
    private var lastWantChangeNs = 0L
    private var frameIntervalNs = 16_700_000.0
    private var latencyNs = DEFAULT_LATENCY_NS
    private var lastLatchedTs = 0L

    /** Da chiamare a ogni nuovo bind: la latenza misurata resta valida, il resto riparte pulito. */
    fun reset() = synchronized(lock) {
        frameCount = 0
        wantCount = 0
        cmdCount = 0
        residualLog = 0.0
        biasLog = 0.0
        lastVsyncNs = 0L
        lastScaleLog = 0.0
        lastWantChangeNs = 0L
        lastLatchedTs = 0L
    }

    /** Zoom che l'utente deve vedere in questo istante (thread UI, a ogni frame dell'animazione o del pinch). */
    fun onDesiredZoom(zoom: Float, timeNs: Long) {
        if (zoom <= 0f) return
        val v = ln(zoom.toDouble())
        synchronized(lock) {
            if (wantCount > 0) {
                val last = (wantCount - 1) % WANT_RING
                if (abs(wantLog[last] - v) < 1e-5) return
                lastWantChangeNs = max(lastWantChangeNs, timeNs)
                if (timeNs <= wantTs[last]) {
                    wantLog[last] = v
                    return
                }
            } else {
                lastWantChangeNs = timeNs
            }
            val i = wantCount % WANT_RING
            wantTs[i] = timeNs
            wantLog[i] = v
            wantCount++
        }
    }

    /** Zoom appena inviato alla fotocamera: serve solo a misurare la latenza reale di questo telefono. */
    fun onCameraCommand(zoom: Float, timeNs: Long) {
        if (zoom <= 0f) return
        synchronized(lock) {
            val i = cmdCount % CMD_RING
            cmdTs[i] = timeNs
            cmdLog[i] = ln(zoom.toDouble())
            cmdCount++
        }
    }

    /** Zoom reale con cui è stato esposto un fotogramma (thread Camera2). */
    fun onFrameResult(sensorTimestampNs: Long, zoom: Float) {
        if (zoom <= 0f) return
        synchronized(lock) {
            if (frameCount > 0) {
                val prevTs = frameTs[(frameCount - 1) % FRAME_RING]
                val dt = sensorTimestampNs - prevTs
                if (dt <= 0L) return
                if (dt < 200_000_000L) frameIntervalNs += (dt - frameIntervalNs) * 0.12
            }
            val i = frameCount % FRAME_RING
            frameTs[i] = sensorTimestampNs
            frameLog[i] = ln(zoom.toDouble())
            frameCount++
        }
    }

    /** Avvisa che la GPU ha appena agganciato un nuovo fotogramma: aggiorna la stima di latenza. */
    fun onFrameLatched(frameTimestampNs: Long, nowNs: Long) = synchronized(lock) {
        if (frameTimestampNs == lastLatchedTs) return@synchronized
        lastLatchedTs = frameTimestampNs
        if (cmdCount < 2 || frameCount == 0) return@synchronized
        val actual = exactZoomLog(frameTimestampNs) ?: return@synchronized
        val oldest = max(1, cmdCount - CMD_RING + 1)
        var k = cmdCount - 1
        while (k >= oldest) {
            val i = k % CMD_RING
            val p = (k - 1) % CMD_RING
            val moving = abs(cmdLog[i] - cmdLog[p]) > 0.004
            if (moving && abs(cmdLog[i] - actual) < 0.004) {
                val sample = (nowNs - cmdTs[i]).toDouble()
                if (sample in 15_000_000.0..450_000_000.0) {
                    latencyNs = (latencyNs + (sample - latencyNs) * 0.18).coerceIn(MIN_LATENCY_NS, MAX_LATENCY_NS)
                }
                return@synchronized
            }
            k--
        }
    }

    /**
     * Scala GPU da applicare al fotogramma [frameTimestampNs] nel vsync [vsyncNs].
     * È sempre >= 1: sotto 1 mostrerebbe bordi neri, quindi in zoom indietro si aspetta il fotogramma più ampio
     * e poi si recupera il ritardo in modo morbido.
     */
    fun resolveScale(frameTimestampNs: Long, vsyncNs: Long): Float = synchronized(lock) {
        val dt = if (lastVsyncNs == 0L) 0.0 else ((vsyncNs - lastVsyncNs) / 1e9).coerceIn(0.0, 0.050)
        lastVsyncNs = vsyncNs
        if (wantCount == 0 || frameCount == 0) return@synchronized neutral()

        val newestTs = frameTs[(frameCount - 1) % FRAME_RING]
        if (abs(frameTimestampNs - newestTs) > STALE_RESULT_NS) return@synchronized neutral()
        val actual = zoomLogOfFrame(frameTimestampNs) ?: return@synchronized neutral()

        val want = desiredLogAt(vsyncNs - RESAMPLE_DELAY_NS)
        val steady = vsyncNs - lastWantChangeNs > STEADY_NS
        if (steady && isFrameZoomSteady()) {
            // A zoom fermo il mirino deve coincidere con la foto: riassorbe eventuali arrotondamenti dell'HAL
            biasLog += ((want - actual) - biasLog) * (1.0 - exp(-dt / BIAS_TAU_S))
        }

        residualLog *= exp(-dt / CATCH_UP_TAU_S)
        if (residualLog < 0.0006) residualLog = 0.0
        var shown = want - biasLog + residualLog
        if (actual > shown) {
            residualLog = max(0.0, actual - (want - biasLog))
            shown = actual
        }
        lastScaleLog = (shown - actual).coerceIn(0.0, MAX_SCALE_LOG)
        if (lastScaleLog < 0.0004) 1.0f else exp(lastScaleLog).toFloat()
    }

    /** True quando non serve più ridisegnare a ogni vsync. */
    fun isIdle(nowNs: Long): Boolean = synchronized(lock) {
        residualLog == 0.0 && lastScaleLog < 0.0008 && nowNs - lastWantChangeNs > STEADY_NS
    }

    /** Latenza misurata richiesta -> schermo, in millisecondi. */
    fun latencyMs(): Float = synchronized(lock) {
        (max(latencyNs, frameIntervalNs * 2.4).coerceIn(MIN_LATENCY_NS, MAX_LATENCY_NS) / 1e6).toFloat()
    }

    /** Fotogrammi al secondo reali del mirino misurati dai CaptureResult. */
    fun measuredFps(): Float = synchronized(lock) { (1e9 / frameIntervalNs).toFloat() }

    /**
     * Zoom da chiedere alla fotocamera durante pinch e slider. In avanti coincide con quello desiderato (la GPU
     * ingrandisce il fotogramma più ampio); indietro anticipa di una latenza, così il campo largo è già pronto.
     */
    fun cameraZoomForScrub(desired: Float, nowNs: Long): Float = synchronized(lock) {
        if (wantCount < 3 || desired <= 0f) return@synchronized desired
        val a = (wantCount - 1) % WANT_RING
        val b = (wantCount - 3) % WANT_RING
        if (nowNs - wantTs[a] > SAMPLE_GAP_NS) return@synchronized desired
        val span = (wantTs[a] - wantTs[b]) / 1e9
        if (span <= 0.004 || span > 0.120) return@synchronized desired
        val velocity = ((wantLog[a] - wantLog[b]) / span).coerceIn(-9.0, 9.0)
        if (velocity >= -0.05) return@synchronized desired
        val leadS = max(latencyNs, frameIntervalNs * 2.4).coerceIn(MIN_LATENCY_NS, MAX_LATENCY_NS) / 1e9 * 1.15
        val lead = max(velocity * leadS, -0.85)
        (desired * exp(lead)).toFloat()
    }

    private fun neutral(): Float {
        residualLog = 0.0
        lastScaleLog = 0.0
        return 1.0f
    }

    private fun isFrameZoomSteady(): Boolean {
        if (frameCount < 6) return false
        val ref = frameLog[(frameCount - 1) % FRAME_RING]
        for (k in 2..6) {
            if (abs(frameLog[(frameCount - k) % FRAME_RING] - ref) > 0.0008) return false
        }
        return true
    }

    private fun exactZoomLog(ts: Long): Double? {
        val oldest = max(0, frameCount - FRAME_RING)
        var k = frameCount - 1
        while (k >= oldest) {
            val i = k % FRAME_RING
            if (abs(frameTs[i] - ts) <= MATCH_TOLERANCE_NS) return frameLog[i]
            if (frameTs[i] < ts - MATCH_TOLERANCE_NS) return null
            k--
        }
        return null
    }

    private fun zoomLogOfFrame(ts: Long): Double? {
        exactZoomLog(ts)?.let { return it }
        val n = (frameCount - 1) % FRAME_RING
        if (ts > frameTs[n]) {
            // I metadati di questo fotogramma non sono ancora arrivati: prosegue la tendenza degli ultimi due
            if (ts - frameTs[n] > MAX_PREDICT_NS || frameCount < 2) return frameLog[n]
            val p = (frameCount - 2) % FRAME_RING
            val dt = (frameTs[n] - frameTs[p]).toDouble()
            if (dt <= 0.0) return frameLog[n]
            val slope = (frameLog[n] - frameLog[p]) / dt
            val predicted = frameLog[n] + slope * (ts - frameTs[n])
            if (cmdCount == 0) return predicted
            // Un fotogramma non può superare ciò che è stato chiesto alla fotocamera
            val target = cmdLog[(cmdCount - 1) % CMD_RING]
            return predicted.coerceIn(min(frameLog[n], target), max(frameLog[n], target))
        }
        // Risultato mancante in mezzo alla sequenza: interpola tra i due vicini
        val oldest = max(0, frameCount - FRAME_RING)
        for (k in frameCount - 1 downTo oldest + 1) {
            val i = k % FRAME_RING
            val p = (k - 1) % FRAME_RING
            if (ts in frameTs[p]..frameTs[i]) {
                val f = (ts - frameTs[p]).toDouble() / max(1L, frameTs[i] - frameTs[p]).toDouble()
                return frameLog[p] + (frameLog[i] - frameLog[p]) * f
            }
        }
        return null
    }

    private fun desiredLogAt(t: Long): Double {
        val oldest = max(0, wantCount - WANT_RING)
        val newest = (wantCount - 1) % WANT_RING
        if (t >= wantTs[newest]) return wantLog[newest]
        for (k in wantCount - 1 downTo oldest + 1) {
            val i = k % WANT_RING
            val p = (k - 1) % WANT_RING
            // Dopo una pausa il movimento parte adesso, non dall'ultimo tocco di qualche secondo fa
            val from = if (wantTs[i] - wantTs[p] > SAMPLE_GAP_NS) wantTs[i] - SAMPLE_STEP_NS else wantTs[p]
            if (t >= from) {
                val f = (t - from).toDouble() / max(1L, wantTs[i] - from).toDouble()
                return wantLog[p] + (wantLog[i] - wantLog[p]) * f.coerceIn(0.0, 1.0)
            }
            if (t >= wantTs[p]) return wantLog[p]
        }
        return wantLog[oldest % WANT_RING]
    }
}
