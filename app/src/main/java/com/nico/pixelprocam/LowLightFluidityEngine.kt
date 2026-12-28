package com.nico.pixelprocam

import android.util.Range
import kotlin.math.abs
import kotlin.math.ln

/**
 * Motore automatico di fluidità e calibrazione low-light (stile Apple) per Pixel 11 Pro XL
 * e dispositivi Android compatibili. Opera in background senza alcun toggle in UI:
 * - Stima EV100 reale dal sensore (ISO + Shutter + Apertura) con warmup AE (2 frame), filtro EMA e isteresi temporale.
 * - Mantiene sempre range FPS rigidi [30,30] o [60,60] evitando il crollo HAL a 12-20 fps al buio.
 * - Monitora la durata effettiva dei frame in Video (guardia anti-drop) scalando dolcemente a [30,30] se 60fps fatica.
 * - Calcola i parametri calibrati per lo shader GPU Apple Color & Chroma-Clean (posteriori + frontale).
 */
class LowLightFluidityEngine {

    enum class LightTier {
        DAYLIGHT,
        INDOOR,
        LOW_LIGHT
    }

    data class LowLightTuning(
        val tier: LightTier,
        val lowLightBlend: Float,       // 0.0 (giorno) .. 1.0 (buio profondo)
        val recommendedFps: Int,
        val evProtectionBias: Int,      // 0 o -1 step in bassa luce per neri puliti senza aloni
        val disablePreviewEdge: Boolean,
        val shouldLockVideoAwb: Boolean,
        val chromaDenoiseStrength: Float,
        val blackPointAnchor: Float,
        val highlightRolloff: Float
    )

    @Volatile private var smoothedEv100: Float? = null
    @Volatile private var currentTier: LightTier = LightTier.INDOOR
    @Volatile private var lowLightBlend: Float = 0f

    private var pendingTier: LightTier? = null
    private var pendingTierSinceMs: Long = 0L
    private var warmupFramesRemaining: Int = 0

    // Telemetria anti-drop per Video 60fps in bassa luce
    private var videoProbeSamples: Int = 0
    private var videoProbeFrameMsSum: Float = 0f
    private var videoProbeLowRangeHits: Int = 0
    @Volatile private var videoForced30ByDropGuard: Boolean = false

    private val tierHoldMs = 1350L

    @Synchronized
    fun reset() {
        smoothedEv100 = null
        currentTier = LightTier.INDOOR
        lowLightBlend = 0f
        pendingTier = null
        pendingTierSinceMs = 0L
        warmupFramesRemaining = 0
        resetVideoDropGuard()
    }

    @Synchronized
    fun resetVideoDropGuard() {
        videoProbeSamples = 0
        videoProbeFrameMsSum = 0f
        videoProbeLowRangeHits = 0
        videoForced30ByDropGuard = false
    }

    /**
     * Ingerisce ISO, tempo di esposizione (ns) e apertura del frame appena completato.
     * Ritorna true se il LightTier è cambiato stabilmente (e richiede aggiornamento Camera2).
     */
    @Synchronized
    fun ingestExposure(
        iso: Int?,
        exposureNs: Long?,
        aperture: Float,
        nowMs: Long,
        isRecording: Boolean
    ): Boolean {
        if (iso == null || exposureNs == null || iso <= 0 || exposureNs <= 0L) return false

        val safeAperture = aperture.coerceIn(1.4f, 4.0f)
        val expSec = (exposureNs / 1_000_000_000.0).coerceAtLeast(0.0001)
        val ev100 = (ln(((safeAperture * safeAperture) / expSec) * (100.0 / iso.coerceAtLeast(25))) / ln(2.0)).toFloat()

        val prev = smoothedEv100
        if (prev == null) {
            smoothedEv100 = ev100
            lowLightBlend = ((6.5f - ev100) / 5.0f).coerceIn(0f, 1f)
            warmupFramesRemaining = 2
            return false
        }

        if (warmupFramesRemaining > 0) {
            warmupFramesRemaining--
            val nextEv = prev * 0.45f + ev100 * 0.55f
            smoothedEv100 = nextEv
            lowLightBlend = ((6.5f - nextEv) / 5.0f).coerceIn(0f, 1f)
            if (warmupFramesRemaining == 0) {
                val initialTier = evaluateTierWithHysteresis(nextEv, LightTier.INDOOR)
                val changed = initialTier != currentTier
                currentTier = initialTier
                pendingTier = null
                return !isRecording && changed
            }
            return false
        }

        val nextEv = prev * 0.86f + ev100 * 0.14f
        smoothedEv100 = nextEv

        // Fattore continuo 0..1 per modulazione morbida colore/contrasto/chroma (EV100 6.5 -> 0.0, EV100 1.5 -> 1.0)
        val targetBlend = ((6.5f - nextEv) / 5.0f).coerceIn(0f, 1f)
        lowLightBlend += (targetBlend - lowLightBlend) * 0.20f
        if (abs(lowLightBlend) < 0.01f) lowLightBlend = 0f

        // Se torna luce piena, sblocca eventualmente il guard anti-drop video 60fps
        if (nextEv > 8.6f && videoForced30ByDropGuard) {
            resetVideoDropGuard()
        }

        // Durante registrazione video non cambiamo tier FPS a metà clip per evitare micro-tagli
        if (isRecording) return false

        val candidate = evaluateTierWithHysteresis(nextEv, currentTier)
        if (candidate != currentTier) {
            if (pendingTier != candidate) {
                pendingTier = candidate
                pendingTierSinceMs = nowMs
            } else if (nowMs - pendingTierSinceMs >= tierHoldMs) {
                currentTier = candidate
                pendingTier = null
                if (candidate == LightTier.DAYLIGHT) {
                    resetVideoDropGuard()
                }
                return true
            }
        } else {
            pendingTier = null
        }
        return false
    }

    /**
     * Guardia telemetrica Video 60fps: rileva se l'HAL scende silenziosamente sotto ~45fps
     * mentre siamo su [60,60] in interni/bassa luce e richiede lo switch pulito a [30,30] fissi.
     */
    @Synchronized
    fun evaluateVideoFpsHealth(
        requestedRange: Range<Int>?,
        frameDurNs: Long?,
        reportedAeRange: Range<Int>?,
        isRecording: Boolean
    ): Boolean {
        if (isRecording || videoForced30ByDropGuard) return false
        if (requestedRange == null || requestedRange.lower < 55) return false
        if (frameDurNs == null || frameDurNs !in 5_000_000L..250_000_000L) return false

        videoProbeSamples++
        videoProbeFrameMsSum += (frameDurNs / 1_000_000f)
        if (reportedAeRange != null && reportedAeRange.lower < 48) {
            videoProbeLowRangeHits++
        }

        if (videoProbeSamples < 12) return false

        val avgMs = videoProbeFrameMsSum / videoProbeSamples.toFloat()
        val lowHits = videoProbeLowRangeHits
        videoProbeSamples = 0
        videoProbeFrameMsSum = 0f
        videoProbeLowRangeHits = 0

        if (avgMs > 22.5f || lowHits >= 6) {
            videoForced30ByDropGuard = true
            return true
        }
        return false
    }

    private fun evaluateTierWithHysteresis(ev100: Float, current: LightTier): LightTier = when (current) {
        LightTier.DAYLIGHT -> when {
            ev100 < 3.4f -> LightTier.LOW_LIGHT
            ev100 < 8.2f -> LightTier.INDOOR
            else -> LightTier.DAYLIGHT
        }
        LightTier.INDOOR -> when {
            ev100 > 9.2f -> LightTier.DAYLIGHT
            ev100 < 3.6f -> LightTier.LOW_LIGHT
            else -> LightTier.INDOOR
        }
        LightTier.LOW_LIGHT -> when {
            ev100 > 9.2f -> LightTier.DAYLIGHT
            ev100 > 4.7f -> LightTier.INDOOR
            else -> LightTier.LOW_LIGHT
        }
    }

    fun getCurrentTier(): LightTier = currentTier
    fun getLowLightBlend(): Float = lowLightBlend

    fun resolveTuning(
        slot: LensColorHarmonizer.LensSlot,
        requestedFps: Int,
        isPixelProProfile: Boolean
    ): LowLightTuning {
        val tier = currentTier
        val blend = lowLightBlend
        val safeReqFps = requestedFps.coerceAtLeast(24)

        var maxFluidFps = when (slot) {
            LensColorHarmonizer.LensSlot.MAIN -> when (tier) {
                LightTier.LOW_LIGHT -> 30
                else -> safeReqFps
            }
            LensColorHarmonizer.LensSlot.ULTRAWIDE,
            LensColorHarmonizer.LensSlot.TELEPHOTO,
            LensColorHarmonizer.LensSlot.FRONT -> when (tier) {
                LightTier.DAYLIGHT -> safeReqFps
                LightTier.INDOOR -> if (isPixelProProfile && safeReqFps >= 60 && blend < 0.35f) 60 else 30
                LightTier.LOW_LIGHT -> 30
            }
        }.coerceAtMost(safeReqFps)

        if (videoForced30ByDropGuard && maxFluidFps > 30) {
            maxFluidFps = 30
        }

        val evBias = when {
            tier != LightTier.LOW_LIGHT -> 0
            slot == LensColorHarmonizer.LensSlot.ULTRAWIDE ||
                slot == LensColorHarmonizer.LensSlot.TELEPHOTO -> -1
            blend >= 0.72f -> -1
            else -> 0
        }

        // Parametri calibrati per lo shader GPU Apple Color & Chroma-Clean (per ciascuno dei 4 sensori)
        val (chromaStr, blackAnchor, hlRolloff) = when (slot) {
            LensColorHarmonizer.LensSlot.MAIN -> Triple(0.35f, 0.012f, 0.16f)
            LensColorHarmonizer.LensSlot.ULTRAWIDE -> Triple(0.50f, 0.016f, 0.19f)
            LensColorHarmonizer.LensSlot.TELEPHOTO -> Triple(0.55f, 0.018f, 0.20f)
            LensColorHarmonizer.LensSlot.FRONT -> Triple(0.45f, 0.014f, 0.15f)
        }

        return LowLightTuning(
            tier = tier,
            lowLightBlend = blend,
            recommendedFps = maxFluidFps,
            evProtectionBias = evBias,
            disablePreviewEdge = blend >= 0.45f,
            shouldLockVideoAwb = tier == LightTier.LOW_LIGHT,
            chromaDenoiseStrength = chromaStr,
            blackPointAnchor = blackAnchor,
            highlightRolloff = hlRolloff
        )
    }

    fun pickStrictFpsRange(available: List<Range<Int>>, targetFps: Int): Range<Int> {
        if (available.isEmpty()) return Range(targetFps, targetFps)
        // 1. Range fisso identico [fps, fps]
        available.firstOrNull { it.lower == targetFps && it.upper == targetFps }?.let { return it }
        // 2. Range fisso più vicino <= targetFps (es. 30..30)
        available.filter { it.lower == it.upper && it.upper <= targetFps }
            .maxByOrNull { it.upper }
            ?.let { return it }
        // 3. Fallback con lower più alto possibile (evita i range che precipitano a 7-15 fps)
        return available.filter { it.upper == targetFps }
            .maxByOrNull { it.lower }
            ?: available.filter { it.upper >= 30 }.maxByOrNull { it.lower }
            ?: Range(targetFps, targetFps)
    }
}
