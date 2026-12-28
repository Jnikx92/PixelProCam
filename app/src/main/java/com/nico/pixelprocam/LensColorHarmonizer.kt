package com.nico.pixelprocam

import android.graphics.ColorMatrix
import android.hardware.camera2.params.RggbChannelVector
import kotlin.math.abs
import kotlin.math.max

/**
 * Motore di uniformazione cromatica multi-lente (Foto + Video + Anteprima live):
 * - Allinea Ultra-grandangolare (0.5x/0.6x), Teleobiettivo periscopico (5x+) e Frontale (0.7x/1x)
 *   al profilo cromatico Master del sensore Principale (1x).
 * - Calibrazione adattiva giorno/notte (stile Apple) per i 4 sensori del Pixel 11 Pro XL:
 *   elimina dominanti verdi/fredde su frontale 42 MP e secondarie al buio e mantiene neri puliti.
 * - Legge in tempo reale i guadagni AWB del sensore (RggbChannelVector) dalla telemetria Camera2
 *   per neutralizzare istantaneamente gli sbalzi di tinta/temperatura al cambio fisico di obiettivo.
 */
class LensColorHarmonizer {

    enum class LensSlot {
        MAIN,
        ULTRAWIDE,
        TELEPHOTO,
        FRONT
    }

    enum class CalibrationPreset {
        PIXEL_PERISCOPE,
        PIXEL_8A,
        ONEPLUS_13R,
        ONEPLUS_ACE_5,
        XIAOMI_13T_PRO
    }

    data class LensCalibration(
        val rScale: Float,
        val gScale: Float,
        val bScale: Float,
        val saturation: Float,
        val contrast: Float,
        val lift: Float
    )

    @Volatile private var activePreset: CalibrationPreset = CalibrationPreset.PIXEL_PERISCOPE
    @Volatile private var lowLightBlend: Float = 0f

    // Profili ottici calibrati (Diurno / Luce naturale) per i sensori Pixel rispetto al 1x Master
    private val pixelProfiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 1.000f, gScale = 1.000f, bScale = 1.000f,
            saturation = 1.000f, contrast = 1.000f, lift = 0.0f
        ),
        // Ultra-wide: tende leggermente al freddo/magenta con micro-contrasto leggermente inferiore
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.016f, gScale = 1.005f, bScale = 0.980f,
            saturation = 1.028f, contrast = 1.032f, lift = -1.0f
        ),
        // Teleobiettivo periscopico 5x+: il prisma introduce leggera dominante fredda/verde e lieve velo sui neri
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 1.026f, gScale = 0.991f, bScale = 0.976f,
            saturation = 1.040f, contrast = 1.050f, lift = -2.8f
        ),
        // Frontale selfie 42 MP: tono caldo-neutro naturale coerente con la 1x posteriore (evita viraggi freddi)
        LensSlot.FRONT to LensCalibration(
            rScale = 1.006f, gScale = 0.998f, bScale = 0.994f,
            saturation = 1.014f, contrast = 1.024f, lift = -0.8f
        )
    )

    // Calibrazione Apple-grade in bassa luce per i 4 sensori Pixel 11 Pro XL (interpolata via lowLightBlend)
    private val pixelLowLightProfiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 1.015f, gScale = 1.000f, bScale = 0.985f,
            saturation = 1.018f, contrast = 1.036f, lift = -2.2f
        ),
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.028f, gScale = 0.994f, bScale = 0.972f,
            saturation = 1.026f, contrast = 1.048f, lift = -3.0f
        ),
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 1.032f, gScale = 0.988f, bScale = 0.970f,
            saturation = 1.032f, contrast = 1.056f, lift = -3.6f
        ),
        LensSlot.FRONT to LensCalibration(
            rScale = 1.024f, gScale = 0.992f, bScale = 0.976f,
            saturation = 1.016f, contrast = 1.036f, lift = -2.0f
        )
    )

    // Calibrazione dedicata Google Pixel 8a (akita): Master Sony IMX787 64 MP (1x) + Sony IMX712 13 MP (UW 0.5x & Front)
    // Neutralizza la leggera dominante fredda e il micro-contrasto più morbido dell'IMX712 rispetto all'IMX787.
    private val pixel8aProfiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 1.000f, gScale = 1.000f, bScale = 1.000f,
            saturation = 1.000f, contrast = 1.000f, lift = 0.0f
        ),
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.020f, gScale = 1.003f, bScale = 0.976f,
            saturation = 1.032f, contrast = 1.038f, lift = -1.4f
        ),
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 1.000f, gScale = 1.000f, bScale = 1.000f,
            saturation = 1.000f, contrast = 1.000f, lift = 0.0f
        ),
        LensSlot.FRONT to LensCalibration(
            rScale = 1.016f, gScale = 0.998f, bScale = 0.984f,
            saturation = 1.022f, contrast = 1.028f, lift = -1.0f
        )
    )

    // Calibrazione low-light dedicata Google Pixel 8a (IMX787 + IMX712) per video e anteprima notturna
    private val pixel8aLowLightProfiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 1.012f, gScale = 1.000f, bScale = 0.988f,
            saturation = 1.016f, contrast = 1.034f, lift = -2.0f
        ),
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.030f, gScale = 0.994f, bScale = 0.968f,
            saturation = 1.028f, contrast = 1.050f, lift = -3.2f
        ),
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 1.012f, gScale = 1.000f, bScale = 0.988f,
            saturation = 1.016f, contrast = 1.034f, lift = -2.0f
        ),
        LensSlot.FRONT to LensCalibration(
            rScale = 1.024f, gScale = 0.994f, bScale = 0.974f,
            saturation = 1.020f, contrast = 1.038f, lift = -2.2f
        )
    )

    // Calibrazione dedicata OnePlus 13R: Master Sony LYT-700 (1x) + Samsung JN5 diretto 2x (niente prisma periscopico) + UW 8MP + Front 16MP
    private val onePlus13RProfiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 1.000f, gScale = 1.000f, bScale = 1.000f,
            saturation = 1.000f, contrast = 1.000f, lift = 0.0f
        ),
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.012f, gScale = 1.002f, bScale = 0.986f,
            saturation = 1.022f, contrast = 1.024f, lift = -0.6f
        ),
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 1.008f, gScale = 0.996f, bScale = 0.992f,
            saturation = 1.018f, contrast = 1.016f, lift = -0.5f
        ),
        LensSlot.FRONT to LensCalibration(
            rScale = 0.996f, gScale = 1.000f, bScale = 1.008f,
            saturation = 1.010f, contrast = 1.018f, lift = -0.4f
        )
    )

    // Calibrazione dedicata OnePlus Ace 5 (PKG110 / FW 13R OxygenOS 16): Master Sony IMX906 (1x) + UW 8MP + Front 16MP (no tele)
    private val onePlusAce5Profiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 1.000f, gScale = 1.000f, bScale = 1.000f,
            saturation = 1.000f, contrast = 1.000f, lift = 0.0f
        ),
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.012f, gScale = 1.002f, bScale = 0.986f,
            saturation = 1.022f, contrast = 1.024f, lift = -0.6f
        ),
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 1.000f, gScale = 1.000f, bScale = 1.000f,
            saturation = 1.000f, contrast = 1.000f, lift = 0.0f
        ),
        LensSlot.FRONT to LensCalibration(
            rScale = 0.996f, gScale = 1.000f, bScale = 1.008f,
            saturation = 1.010f, contrast = 1.018f, lift = -0.4f
        )
    )

    // Calibrazione dedicata Xiaomi 13T Pro (Leica Vario-Summicron):
    // Master Sony IMX707 (1x) + OmniVision OV13B (0.6x UW) + OmniVision OV50D (2x Tele) + Sony IMX596 (Front 20MP)
    private val xiaomi13TProProfiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 1.000f, gScale = 1.000f, bScale = 1.000f,
            saturation = 1.000f, contrast = 1.000f, lift = 0.0f
        ),
        // OV13B Ultra-wide: compensa la leggera deriva fredda/verde e uniforma il micro-contrasto all'IMX707
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.018f, gScale = 0.996f, bScale = 0.982f,
            saturation = 1.026f, contrast = 1.030f, lift = -1.0f
        ),
        // OV50D Tele 2x (50mm f/1.9, diretto senza prisma): attenua la lieve dominante rossastra sugli incarnati
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 0.994f, gScale = 1.002f, bScale = 1.006f,
            saturation = 1.014f, contrast = 1.022f, lift = -0.8f
        ),
        // IMX596 Front 20 MP: toni pelle puliti e micro-contrasto naturale coerente con la 1x
        LensSlot.FRONT to LensCalibration(
            rScale = 0.996f, gScale = 1.000f, bScale = 1.006f,
            saturation = 1.012f, contrast = 1.020f, lift = -0.5f
        )
    )

    // Calibrazione adattiva bassa luce per Xiaomi 13T Pro (riduce viraggi caldi/rossastri notturni e pulisce le ombre)
    private val xiaomi13TProLowLightProfiles = mapOf(
        LensSlot.MAIN to LensCalibration(
            rScale = 0.996f, gScale = 1.002f, bScale = 1.004f,
            saturation = 1.014f, contrast = 1.032f, lift = -2.0f
        ),
        LensSlot.ULTRAWIDE to LensCalibration(
            rScale = 1.024f, gScale = 0.994f, bScale = 0.978f,
            saturation = 1.022f, contrast = 1.044f, lift = -2.8f
        ),
        LensSlot.TELEPHOTO to LensCalibration(
            rScale = 0.992f, gScale = 1.002f, bScale = 1.008f,
            saturation = 1.016f, contrast = 1.038f, lift = -2.4f
        ),
        LensSlot.FRONT to LensCalibration(
            rScale = 1.002f, gScale = 0.998f, bScale = 0.996f,
            saturation = 1.014f, contrast = 1.028f, lift = -1.6f
        )
    )

    fun setCalibrationPreset(preset: CalibrationPreset) {
        if (activePreset != preset) {
            activePreset = preset
            reset()
        }
    }

    @Synchronized
    fun setLowLightBlend(blend: Float): Boolean {
        val clamped = blend.coerceIn(0f, 1f)
        val changed = abs(clamped - lowLightBlend) >= 0.045f
        lowLightBlend = clamped
        return changed
    }

    private var activePhysicalId: String? = null
    private var steadyRg: Float = 1.0f
    private var steadyBg: Float = 1.0f
    private var hasSteadySample: Boolean = false

    private var anchorRg: Float = 1.0f
    private var anchorBg: Float = 1.0f
    private var switchTimestampMs: Long = 0L
    private var settleFramesRemaining: Int = 0

    // Guadagni dinamici smorzati (1.0 = neutro)
    @Volatile private var dynamicR: Float = 1.0f
    @Volatile private var dynamicB: Float = 1.0f
    private var targetDynamicR: Float = 1.0f
    private var targetDynamicB: Float = 1.0f

    @Synchronized
    fun reset() {
        activePhysicalId = null
        hasSteadySample = false
        steadyRg = 1.0f
        steadyBg = 1.0f
        settleFramesRemaining = 0
        dynamicR = 1.0f
        dynamicB = 1.0f
        targetDynamicR = 1.0f
        targetDynamicB = 1.0f
        switchTimestampMs = 0L
        lowLightBlend = 0f
    }

    /**
     * Ingerisce i guadagni AWB reali del frame appena completato dal sensore.
     * Ritorna true se la matrice di correzione dinamica è cambiata in modo visibile e richiede refresh GPU.
     */
    @Synchronized
    fun ingestTelemetry(physicalId: String?, gains: RggbChannelVector?): Boolean {
        if (gains == null) return false
        val gAvg = max(0.05f, (gains.greenEven + gains.greenOdd) * 0.5f)
        val rg = (gains.red / gAvg).coerceIn(0.45f, 4.0f)
        val bg = (gains.blue / gAvg).coerceIn(0.45f, 4.0f)
        val nowMs = System.currentTimeMillis()

        val prevId = activePhysicalId
        if (physicalId != null && prevId != null && physicalId != prevId && hasSteadySample) {
            anchorRg = steadyRg
            anchorBg = steadyBg
            switchTimestampMs = nowMs
            settleFramesRemaining = 4
        }
        if (physicalId != null) {
            activePhysicalId = physicalId
        }

        if (!hasSteadySample) {
            steadyRg = rg
            steadyBg = bg
            hasSteadySample = true
            return false
        }

        if (settleFramesRemaining > 0) {
            settleFramesRemaining--
            val rawRatioR = (anchorRg / rg).coerceIn(0.89f, 1.13f)
            val rawRatioB = (anchorBg / bg).coerceIn(0.89f, 1.13f)
            targetDynamicR = 1.0f + (rawRatioR - 1.0f) * 0.65f
            targetDynamicB = 1.0f + (rawRatioB - 1.0f) * 0.65f
            steadyRg = rg
            steadyBg = bg
        } else {
            steadyRg = steadyRg * 0.84f + rg * 0.16f
            steadyBg = steadyBg * 0.84f + bg * 0.16f

            if (nowMs - switchTimestampMs > 1600L) {
                targetDynamicR += (1.0f - targetDynamicR) * 0.045f
                targetDynamicB += (1.0f - targetDynamicB) * 0.045f
                if (abs(targetDynamicR - 1.0f) < 0.003f) targetDynamicR = 1.0f
                if (abs(targetDynamicB - 1.0f) < 0.003f) targetDynamicB = 1.0f
            }
        }

        val prevDynR = dynamicR
        val prevDynB = dynamicB
        dynamicR += (targetDynamicR - dynamicR) * 0.34f
        dynamicB += (targetDynamicB - dynamicB) * 0.34f
        if (abs(dynamicR - 1.0f) < 0.002f && targetDynamicR == 1.0f) dynamicR = 1.0f
        if (abs(dynamicB - 1.0f) < 0.002f && targetDynamicB == 1.0f) dynamicB = 1.0f

        return abs(dynamicR - prevDynR) >= 0.0035f || abs(dynamicB - prevDynB) >= 0.0035f
    }

    fun isNonIdentity(slot: LensSlot, includeLowLight: Boolean = true): Boolean {
        if (slot != LensSlot.MAIN) return true
        if (includeLowLight) {
            val hasLowLightMap = activePreset == CalibrationPreset.PIXEL_PERISCOPE ||
                activePreset == CalibrationPreset.PIXEL_8A ||
                activePreset == CalibrationPreset.XIAOMI_13T_PRO
            if (hasLowLightMap && lowLightBlend >= 0.08f) return true
        }
        return abs(dynamicR - 1.0f) >= 0.004f || abs(dynamicB - 1.0f) >= 0.004f
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    fun buildLensMatrix(slot: LensSlot, includeLowLight: Boolean = true): ColorMatrix {
        val activeMap = when (activePreset) {
            CalibrationPreset.PIXEL_8A -> pixel8aProfiles
            CalibrationPreset.ONEPLUS_13R -> onePlus13RProfiles
            CalibrationPreset.ONEPLUS_ACE_5 -> onePlusAce5Profiles
            CalibrationPreset.XIAOMI_13T_PRO -> xiaomi13TProProfiles
            CalibrationPreset.PIXEL_PERISCOPE -> pixelProfiles
        }
        val baseCal = activeMap[slot] ?: activeMap.getValue(LensSlot.MAIN)
        val blend = if (includeLowLight) lowLightBlend else 0f
        val darkMap = if (includeLowLight) {
            when (activePreset) {
                CalibrationPreset.PIXEL_PERISCOPE -> pixelLowLightProfiles
                CalibrationPreset.PIXEL_8A -> pixel8aLowLightProfiles
                CalibrationPreset.XIAOMI_13T_PRO -> xiaomi13TProLowLightProfiles
                else -> null
            }
        } else {
            null
        }
        val cal = if (darkMap != null && blend > 0.01f) {
            val darkCal = darkMap[slot] ?: baseCal
            LensCalibration(
                rScale = lerp(baseCal.rScale, darkCal.rScale, blend),
                gScale = lerp(baseCal.gScale, darkCal.gScale, blend),
                bScale = lerp(baseCal.bScale, darkCal.bScale, blend),
                saturation = lerp(baseCal.saturation, darkCal.saturation, blend),
                contrast = lerp(baseCal.contrast, darkCal.contrast, blend),
                lift = lerp(baseCal.lift, darkCal.lift, blend)
            )
        } else {
            baseCal
        }

        val r = (cal.rScale * dynamicR).coerceIn(0.84f, 1.18f)
        val g = cal.gScale.coerceIn(0.90f, 1.10f)
        val b = (cal.bScale * dynamicB).coerceIn(0.84f, 1.18f)

        val cm = ColorMatrix()

        if (abs(cal.saturation - 1.0f) > 0.001f) {
            val satM = ColorMatrix()
            satM.setSaturation(cal.saturation)
            cm.postConcat(satM)
        }

        if (abs(r - 1.0f) > 0.001f || abs(g - 1.0f) > 0.001f || abs(b - 1.0f) > 0.001f) {
            val wbM = ColorMatrix(
                floatArrayOf(
                    r, 0f, 0f, 0f, 0f,
                    0f, g, 0f, 0f, 0f,
                    0f, 0f, b, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(wbM)
        }

        if (abs(cal.contrast - 1.0f) > 0.001f || abs(cal.lift) > 0.05f) {
            val translate = (1f - cal.contrast) * 128f + cal.lift
            val toneM = ColorMatrix(
                floatArrayOf(
                    cal.contrast, 0f, 0f, 0f, translate,
                    0f, cal.contrast, 0f, 0f, translate,
                    0f, 0f, cal.contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(toneM)
        }

        return cm
    }
}
