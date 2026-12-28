package com.nico.pixelprocam

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Motore Ritratto 3D On-Device v4 per GcamPro (stile Fotocamera Pixel):
 * 1. Validazione spaziale anti-falsi positivi su ML Kit Selfie Segmentation + priorità intelligente a
 *    ML Kit Subject Segmentation (se un lembo color incarnato sul bordo inganna SelfieSegmenter,
 *    vince sempre il vero soggetto centrale/toccato!).
 * 2. Guardia di sicurezza sul punto di messa a fuoco: verifica che il soggetto al centro/tap sia davvero
 *    sul piano nitido prima di applicare il bokeh (mai più soggetto principale sfocato!).
 * 3. Taratura ottica realistica per focale (1x grandangolo morbido e graduale su pavimento/sfondo,
 *    2x 50mm bilanciato, 5x teleobiettivo compresso con supporto oggetti traforati via Defocus Ottico).
 * 4. Bokeh DSLR 48-tap IGN in luce lineare con guardia occlusione 3D e compositing a fasce su più core.
 * 5. Contorno del soggetto a piena risoluzione (MatteRefiner): capelli e bordi non passano più dalla maschera piccola.
 */
class PortraitBokehEngine {

    enum class BlurLevel(
        val label: String,
        val apertureLabel: String,
        val blurRadiusFraction: Float,
        val bloomBoost: Float
    ) {
        AUTO("Auto", "Auto", 0.025f, 0.44f),
        LIGHT("Leggera", "f/2.8", 0.015f, 0.24f),
        MEDIUM("Media", "f/2.0", 0.025f, 0.44f),
        STRONG("Intensa", "f/1.4", 0.038f, 0.64f)
    }

    enum class SubjectType {
        PERSON,
        NEURAL_OBJECT,
        OPTICAL_DEPTH,
        OBJECT,
        NONE
    }

    data class BokehResult(
        val applied: Boolean,
        val subjectType: SubjectType,
        val effectiveApertureLabel: String,
        val subjectCoverage: Float = 0f,
        val usedDepthMap: Boolean = false
    )

    private data class ObjectMaskAnalysis(
        val mask: FloatArray,
        val confidence: Float,
        val coverage: Float
    )

    private data class MaskStats(
        val usable: Boolean,
        val coverage: Float,
        val strongRatio: Float,
        val verticalSpan: Float,
        val focusHitScore: Float,
        val centerHitScore: Float,
        val edgeOnlyFraction: Float,
        val centroidDistFromFocus: Float
    )

    companion object {
        private const val VOGEL_TAPS = 48
        private const val GOLDEN_ANGLE = 2.3999632297286533
        private const val TWO_PI = (2.0 * PI).toFloat()
        private const val LIN_LUT_SIZE = 16384

        private val vogelDx = FloatArray(VOGEL_TAPS)
        private val vogelDy = FloatArray(VOGEL_TAPS)
        private val vogelWeight = FloatArray(VOGEL_TAPS)

        private val srgbToLin = FloatArray(256)
        private val linToSrgb = IntArray(LIN_LUT_SIZE + 1)

        init {
            for (i in 0 until VOGEL_TAPS) {
                val r = sqrt((i + 0.5) / VOGEL_TAPS.toDouble()).toFloat()
                val theta = i * GOLDEN_ANGLE
                vogelDx[i] = r * cos(theta).toFloat()
                vogelDy[i] = r * sin(theta).toFloat()
                vogelWeight[i] = 1.0f + 0.20f * (r * r)
            }
            for (i in 0..255) {
                srgbToLin[i] = (i / 255.0).pow(2.2).toFloat()
            }
            for (i in 0..LIN_LUT_SIZE) {
                val v = i.toDouble() / LIN_LUT_SIZE.toDouble()
                linToSrgb[i] = (v.pow(1.0 / 2.2) * 255.0).roundToInt().coerceIn(0, 255)
            }
        }

        private fun linearToByte(v: Float): Int {
            val idx = (v.coerceIn(0f, 1f) * LIN_LUT_SIZE).roundToInt().coerceIn(0, LIN_LUT_SIZE)
            return linToSrgb[idx]
        }

        private fun ignJitter01(x: Int, y: Int): Float {
            val v = (0.06711056f * x + 0.00583715f * y)
            val frac1 = v - v.toInt().toFloat()
            val v2 = 52.9829189f * frac1
            return (v2 - v2.toInt().toFloat()).coerceIn(0f, 1f)
        }
    }

    private val segmenterLock = Any()
    @Volatile
    private var selfieSegmenter: Segmenter? = null
    @Volatile
    private var subjectSegmenter: SubjectSegmenter? = null
    private val warmupTriggered = AtomicBoolean(false)

    private fun getOrCreateSelfieSegmenter(): Segmenter? {
        selfieSegmenter?.let { return it }
        synchronized(segmenterLock) {
            selfieSegmenter?.let { return it }
            return try {
                val opts = SelfieSegmenterOptions.Builder()
                    .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                    .build()
                Segmentation.getClient(opts).also { selfieSegmenter = it }
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun getOrCreateSubjectSegmenter(): SubjectSegmenter? {
        subjectSegmenter?.let { return it }
        synchronized(segmenterLock) {
            subjectSegmenter?.let { return it }
            return try {
                val subjectOpts = SubjectSegmenterOptions.SubjectResultOptions.Builder()
                    .enableConfidenceMask()
                    .build()
                val opts = SubjectSegmenterOptions.Builder()
                    .enableForegroundConfidenceMask()
                    .enableMultipleSubjects(subjectOpts)
                    .build()
                SubjectSegmentation.getClient(opts).also { subjectSegmenter = it }
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun warmupNeuralModels() {
        if (!warmupTriggered.compareAndSet(false, true)) return
        try {
            val tiny = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                val img = InputImage.fromBitmap(tiny, 0)
                getOrCreateSelfieSegmenter()?.process(img)
                getOrCreateSubjectSegmenter()?.process(img)
            } finally {
                if (!tiny.isRecycled) tiny.recycle()
            }
        } catch (_: Throwable) {
        }
    }

    fun close() {
        synchronized(segmenterLock) {
            try {
                selfieSegmenter?.close()
            } catch (_: Throwable) {
            }
            try {
                subjectSegmenter?.close()
            } catch (_: Throwable) {
            }
            selfieSegmenter = null
            subjectSegmenter = null
        }
    }

    /**
     * Applica lo sfocato Ritratto 3D on-device in-place su [bitmap] (già ruotata dritta e mutabile).
     */
    fun applyPortraitBokehInPlace(
        bitmap: Bitmap,
        blurLevel: BlurLevel,
        zoomRatio: Float = 2.0f,
        focusNormX: Float = 0.5f,
        focusNormY: Float = 0.46f,
        hasExplicitTapFocus: Boolean = false,
        isFrontCamera: Boolean = false
    ): BokehResult {
        val fullW = bitmap.width
        val fullH = bitmap.height
        if (fullW < 64 || fullH < 64 || !bitmap.isMutable) {
            return BokehResult(false, SubjectType.NONE, blurLevel.apertureLabel)
        }

        val clampedFocusX = focusNormX.coerceIn(0.10f, 0.90f)
        val clampedFocusY = focusNormY.coerceIn(0.10f, 0.90f)
        val isAuto = (blurLevel == BlurLevel.AUTO)

        // Taratura ottica 1:1 Fotocamera Pixel:
        // - 1x grandangolo: bokeh Auto sobrio e naturale (quadri/mobili riconoscibili, manuale f/1.4 resta spinto)
        // - 2x ritratto classico: bilanciamento naturale stile Pixel (credenza morbida ma non completamente fusa)
        // - 5x periscopio: bokeh computazionale leggero in Auto perché la lente 5x genera già PdC ottica reale!
        val focalFactor = when {
            isFrontCamera -> if (isAuto) 0.68f else 0.85f
            zoomRatio <= 1.28f -> if (isAuto) 0.50f else 0.72f
            zoomRatio <= 3.1f -> if (isAuto) 0.92f else 1.00f
            else -> if (isAuto) 0.74f else 1.05f
        }
        val minAutoRadius = if (isFrontCamera || zoomRatio <= 1.28f) 0.0075f else 0.0105f

        // 1. Copia ad alta definizione per segmentazione neurale + mappa di profondità 3D (max 512 px -> < 1 MB RAM)
        val maskScale = 512f / max(fullW, fullH).toFloat()
        val mw = (fullW * maskScale).roundToInt().coerceIn(64, 512)
        val mh = (fullH * maskScale).roundToInt().coerceIn(64, 512)
        val smallBmp = Bitmap.createScaledBitmap(bitmap, mw, mh, true)

        val depthResult: PortraitDepthMapEngine.DepthMapResult
        val subjectMask: FloatArray
        val subjectType: SubjectType
        val subjectCoverage: Float
        val effectiveRadiusFrac: Float
        val effectiveBloom: Float
        val effectiveApertureLabel: String

        try {
            val smallPixels = IntArray(mw * mh)
            smallBmp.getPixels(smallPixels, 0, mw, 0, 0, mw, mh)
            val guideLuma = FloatArray(mw * mh)
            val guideChromaRG = FloatArray(mw * mh)
            val guideChromaBY = FloatArray(mw * mh)
            for (i in smallPixels.indices) {
                val px = smallPixels[i]
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                guideLuma[i] = 0.299f * r + 0.587f * g + 0.114f * b
                guideChromaRG[i] = (r - g) * 0.5f + 0.5f
                guideChromaBY[i] = (b - 0.5f * (r + g)) * 0.5f + 0.5f
            }

            // Pre-calcola una sola volta la mappa di defocus ottico reale (riutilizzata sia per 5x traforati che per la mappa Z 3D)
            val precomputedDefocus = PortraitDepthMapEngine.computeOpticalDefocusMap(guideLuma, mw, mh)

            // 2A. Segmentazione neurale persone (ML Kit Selfie) con VALIDAZIONE SPAZIALE anti-falsi positivi!
            val personMask = runMlKitPersonSegmentation(smallBmp, mw, mh)
            val personStats = if (personMask != null) {
                analyzeMaskStats(personMask, mw, mh, clampedFocusX, clampedFocusY)
            } else {
                null
            }
            val personValid = personStats != null && isTrustworthyPersonMask(personStats, hasExplicitTapFocus)
            val personClearlyDominant = personValid &&
                personStats != null &&
                personStats.focusHitScore >= 0.48f &&
                personStats.centerHitScore >= 0.24f &&
                personStats.edgeOnlyFraction < 0.38f &&
                personStats.coverage >= 0.08f

            // 2B. Segmentazione neurale oggetti (ML Kit Subject Segmentation):
            //     gira SEMPRE quando la maschera persona non è dominante al 100% sul punto di fuoco!
            val neuralObjMask = if (!personClearlyDominant) {
                runMlKitSubjectSegmentation(
                    smallBmp = smallBmp,
                    targetW = mw,
                    targetH = mh,
                    focusNormX = clampedFocusX,
                    focusNormY = clampedFocusY,
                    preferTappedSubject = hasExplicitTapFocus
                )
            } else {
                null
            }
            val neuralObjStats = if (neuralObjMask != null) {
                analyzeMaskStats(neuralObjMask, mw, mh, clampedFocusX, clampedFocusY)
            } else {
                null
            }
            val neuralObjValid = neuralObjStats != null && isTrustworthySubjectMask(neuralObjStats, hasExplicitTapFocus)

            // Scelta intelligente tra Persona vs Soggetto AI: vince chi copre davvero il punto di fuoco/centro!
            val choosePerson = personValid && (!neuralObjValid || (
                personStats != null && neuralObjStats != null &&
                personStats.focusHitScore + 0.10f >= neuralObjStats.focusHitScore &&
                personStats.edgeOnlyFraction <= neuralObjStats.edgeOnlyFraction + 0.15f
            ))

            val rawSubjectMask: FloatArray
            if (choosePerson && personMask != null && personStats != null) {
                val cleanedPerson = cleanMaskMorphology(personMask, mw, mh)
                rawSubjectMask = if (isFrontCamera) cleanUpperHeadSpikes(cleanedPerson, mw, mh) else cleanedPerson
                subjectType = SubjectType.PERSON
                subjectCoverage = personStats.coverage
                if (isAuto) {
                    // Calibrazione 1:1 Pixel Camera sui primi piani / mezzo busto / figura intera
                    val baseRad = when {
                        personStats.coverage >= 0.27f || personStats.verticalSpan >= 0.72f -> 0.0225f
                        personStats.coverage >= 0.11f || personStats.verticalSpan >= 0.48f -> 0.0185f
                        else -> 0.0135f
                    }
                    val baseBloom = when {
                        personStats.coverage >= 0.27f || personStats.verticalSpan >= 0.72f -> 0.38f
                        personStats.coverage >= 0.11f || personStats.verticalSpan >= 0.48f -> 0.30f
                        else -> 0.20f
                    }
                    effectiveRadiusFrac = (baseRad * focalFactor).coerceIn(minAutoRadius, 0.034f)
                    effectiveBloom = (baseBloom * focalFactor).coerceIn(0.14f, 0.56f)
                    effectiveApertureLabel = radiusToApertureLabel(effectiveRadiusFrac)
                } else {
                    effectiveRadiusFrac = (blurLevel.blurRadiusFraction * focalFactor).coerceIn(0.010f, 0.042f)
                    effectiveBloom = blurLevel.bloomBoost
                    effectiveApertureLabel = blurLevel.apertureLabel
                }
            } else if (neuralObjValid && neuralObjMask != null && neuralObjStats != null) {
                rawSubjectMask = cleanMaskMorphology(neuralObjMask, mw, mh)
                subjectType = SubjectType.NEURAL_OBJECT
                subjectCoverage = neuralObjStats.coverage
                if (isAuto) {
                    val baseRad = when {
                        neuralObjStats.coverage >= 0.30f -> 0.0220f
                        neuralObjStats.coverage >= 0.12f -> 0.0185f
                        else -> 0.0145f
                    }
                    val baseBloom = when {
                        neuralObjStats.coverage >= 0.30f -> 0.38f
                        neuralObjStats.coverage >= 0.12f -> 0.30f
                        else -> 0.22f
                    }
                    effectiveRadiusFrac = (baseRad * focalFactor).coerceIn(minAutoRadius, 0.034f)
                    effectiveBloom = (baseBloom * focalFactor).coerceIn(0.14f, 0.54f)
                    effectiveApertureLabel = radiusToApertureLabel(effectiveRadiusFrac)
                } else {
                    effectiveRadiusFrac = (blurLevel.blurRadiusFraction * focalFactor).coerceIn(0.010f, 0.042f)
                    effectiveBloom = blurLevel.bloomBoost
                    effectiveApertureLabel = blurLevel.apertureLabel
                }
            } else {
                // 2C. Modalità dedicata Defocus Ottico Reale (eccelle su 5x ravvicinati e soggetti traforati come stecche/foglie!)
                val opticalFg = PortraitDepthMapEngine.buildOpticalDefocusForegroundMask(
                    luma = guideLuma,
                    chromaRG = guideChromaRG,
                    chromaBY = guideChromaBY,
                    w = mw,
                    h = mh,
                    focusNormX = clampedFocusX,
                    focusNormY = clampedFocusY,
                    zoomRatio = zoomRatio,
                    precomputedDefocus = precomputedDefocus
                )
                if (opticalFg.usable) {
                    rawSubjectMask = opticalFg.mask
                    subjectType = SubjectType.OPTICAL_DEPTH
                    subjectCoverage = opticalFg.coverage
                    if (isAuto) {
                        val confScale = (0.65f + 0.35f * opticalFg.confidence).coerceIn(0.55f, 1.0f)
                        val baseRad = if (zoomRatio >= 3.0f) 0.0245f else 0.021f
                        effectiveRadiusFrac = (baseRad * confScale * focalFactor).coerceIn(minAutoRadius, 0.036f)
                        effectiveBloom = (0.34f * confScale).coerceIn(0.16f, 0.48f)
                        effectiveApertureLabel = radiusToApertureLabel(effectiveRadiusFrac)
                    } else {
                        effectiveRadiusFrac = (blurLevel.blurRadiusFraction * focalFactor).coerceIn(0.010f, 0.042f)
                        effectiveBloom = blurLevel.bloomBoost
                        effectiveApertureLabel = blurLevel.apertureLabel
                    }
                } else {
                    // 2D. Fallback percettivo geodetico sul punto di fuoco (solo se il soggetto è ben distinto)
                    val objAnalysis = buildGeodesicObjectMask(
                        pixels = smallPixels,
                        luma = guideLuma,
                        w = mw,
                        h = mh,
                        focusNormX = clampedFocusX,
                        focusNormY = clampedFocusY
                    )
                    if (isAuto && objAnalysis.confidence < 0.34f) {
                        return BokehResult(
                            applied = false,
                            subjectType = SubjectType.NONE,
                            effectiveApertureLabel = "Auto",
                            subjectCoverage = 0f,
                            usedDepthMap = false
                        )
                    }
                    rawSubjectMask = objAnalysis.mask
                    subjectType = SubjectType.OBJECT
                    subjectCoverage = objAnalysis.coverage
                    if (isAuto) {
                        val confScale = ((objAnalysis.confidence - 0.26f) / 0.56f).coerceIn(0.38f, 1.0f)
                        val sizeScale = when {
                            objAnalysis.coverage >= 0.24f -> 1.05f
                            objAnalysis.coverage >= 0.10f -> 0.94f
                            else -> 0.85f
                        }
                        effectiveRadiusFrac = (0.0235f * confScale * sizeScale * focalFactor).coerceIn(minAutoRadius, 0.036f)
                        effectiveBloom = (0.34f * confScale).coerceIn(0.16f, 0.48f)
                        effectiveApertureLabel = radiusToApertureLabel(effectiveRadiusFrac)
                    } else {
                        effectiveRadiusFrac = (blurLevel.blurRadiusFraction * focalFactor).coerceIn(0.010f, 0.042f)
                        effectiveBloom = blurLevel.bloomBoost
                        effectiveApertureLabel = blurLevel.apertureLabel
                    }
                }
            }

            subjectMask = rawSubjectMask

            // 3. Genera la Mappa di Profondità 3D Continua Z(x, y) calibrata sulla focale (1x / 2x / 5x)
            depthResult = PortraitDepthMapEngine.buildContinuous3DDepthMap(
                rawSubjectMask = rawSubjectMask,
                luma = guideLuma,
                chromaRG = guideChromaRG,
                chromaBY = guideChromaBY,
                w = mw,
                h = mh,
                isPerson = (subjectType == SubjectType.PERSON),
                isOpticalDefocusMode = (subjectType == SubjectType.OPTICAL_DEPTH),
                zoomRatio = zoomRatio,
                focusNormX = clampedFocusX,
                focusNormY = clampedFocusY,
                precomputedDefocus = precomputedDefocus
            )

            // 3B. GUARDIA ANTI-ERRORE FINALE SUL PUNTO DI FUOCO:
            //     se la mappa Z lascia comunque fuori fuoco il punto mirato/toccato, in Auto annulla lo sfocato
            //     lasciando lo scatto originale nitido (zero foto rovinate!).
            val focusCheck = PortraitDepthMapEngine.computeFocusPlaneDepthCheck(
                depthMap = depthResult.depthMap,
                w = mw,
                h = mh,
                focusNormX = clampedFocusX,
                focusNormY = clampedFocusY
            )
            val focusBlurredByMistake = if (hasExplicitTapFocus) {
                focusCheck.avgFocusZ > 0.34f && focusCheck.minFocusZ > 0.22f
            } else {
                focusCheck.avgFocusZ > 0.44f && focusCheck.minFocusZ > 0.28f
            }
            if (isAuto && focusBlurredByMistake) {
                return BokehResult(
                    applied = false,
                    subjectType = SubjectType.NONE,
                    effectiveApertureLabel = "Auto",
                    subjectCoverage = 0f,
                    usedDepthMap = false
                )
            }
        } finally {
            if (smallBmp !== bitmap && !smallBmp.isRecycled) {
                smallBmp.recycle()
            }
        }

        // 4. Contorno a piena risoluzione: solo quando è la rete a riconoscere il soggetto. Le maschere ricavate dalla
        //    sfocatura ottica non hanno un bordo preciso da inseguire e restano come sono.
        val source = BurstFusion.PixelSource { top, rows, out -> bitmap.getPixels(out, 0, fullW, 0, top, fullW, rows) }
        val matte = if (subjectType == SubjectType.PERSON || subjectType == SubjectType.NEURAL_OBJECT) {
            MatteRefiner.build(fullW, fullH, source, subjectMask, mw, mh)
        } else {
            null
        }
        val layers = splitDepthLayers(depthResult, matte, mw, mh, isPerson = subjectType == SubjectType.PERSON)

        // 5. Sfondo sfocato in LUCE LINEARE (disco a 48 campioni) guidato dalla mappa 3D Z(x, y)
        val blurScale = min(1f, 840f / max(fullW, fullH).toFloat())
        val bw = (fullW * blurScale).roundToInt().coerceIn(96, fullW)
        val bh = (fullH * blurScale).roundToInt().coerceIn(96, fullH)
        val blurSrcBmp = if (bw == fullW && bh == fullH) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, bw, bh, true)
        }

        val bgBlurredPixels: IntArray
        val nearBackground: IntArray?
        try {
            val blurPixels = IntArray(bw * bh)
            blurSrcBmp.getPixels(blurPixels, 0, bw, 0, 0, bw, bh)
            bgBlurredPixels = renderLinear3DDepthDiscBokeh(
                pixels = blurPixels,
                bw = bw,
                bh = bh,
                depthMap = layers.background,
                occluderMask = layers.occluder,
                mw = mw,
                mh = mh,
                radiusFraction = effectiveRadiusFrac,
                bloomBoost = effectiveBloom
            )
            nearBackground = matte?.let { localBackground(blurPixels, it.alphaMap(bw, bh), bgBlurredPixels, bw, bh) }
        } finally {
            if (blurSrcBmp !== bitmap && !blurSrcBmp.isRecycled) {
                blurSrcBmp.recycle()
            }
        }

        composite(
            bitmap = bitmap,
            layers = layers,
            mw = mw,
            mh = mh,
            matte = matte,
            blurred = bgBlurredPixels,
            nearBackground = nearBackground,
            bw = bw,
            bh = bh,
            popGain = when {
                isFrontCamera -> 0.024f
                zoomRatio >= 3.0f -> 0.028f
                else -> 0.022f
            },
            sharpAmount = when {
                isFrontCamera -> 0.44f
                zoomRatio >= 3.0f -> 0.46f
                else -> 0.38f
            },
            sharpDeadzone = if (isFrontCamera) 2.2f else 2.6f
        )

        return BokehResult(
            applied = true,
            subjectType = subjectType,
            effectiveApertureLabel = effectiveApertureLabel,
            subjectCoverage = subjectCoverage,
            usedDepthMap = true
        )
    }

    /** Profondità separate per soggetto e sfondo: lungo il contorno non si mescolano più. */
    private class DepthLayers(val background: FloatArray, val subject: FloatArray, val occluder: FloatArray)

    private fun splitDepthLayers(
        depth: PortraitDepthMapEngine.DepthMapResult, matte: MatteRefiner?, mw: Int, mh: Int, isPerson: Boolean
    ): DepthLayers {
        val z = depth.depthMap
        if (matte == null) return DepthLayers(z, z, depth.occluderMask)
        val n = mw * mh
        val alpha = matte.alphaMap(mw, mh)
        val scratch = FloatArray(n)

        // Profondità dello sfondo prolungata sotto il bordo del soggetto. La media pesa di più i valori alti, così non
        // si trascina dietro la fascia intermedia che la vecchia maschera morbida lasciava attorno alla sagoma.
        fun spread(radius: Int): Pair<FloatArray, FloatArray> {
            val num = FloatArray(n) { val w = (1f - alpha[it]) * (1f - alpha[it]) * (z[it] + 0.02f); w * z[it] }
            val den = FloatArray(n) { val w = (1f - alpha[it]) * (1f - alpha[it]) * (z[it] + 0.02f); w }
            PortraitDepthMapEngine.boxFilterInPlace(num, scratch, mw, mh, radius)
            PortraitDepthMapEngine.boxFilterInPlace(den, scratch, mw, mh, radius)
            return num to den
        }
        val (nearNum, nearDen) = spread(6)
        val (farNum, farDen) = spread(22)
        val background = FloatArray(n) { i ->
            val extended = when {
                nearDen[i] > 0.004f -> nearNum[i] / nearDen[i]
                farDen[i] > 0.0005f -> farNum[i] / farDen[i]
                else -> 0.6f
            }
            val k = (alpha[i] * 8f).coerceIn(0f, 1f)
            (z[i] + (extended - z[i]) * k).coerceIn(0f, 1f)
        }
        val subject = if (isPerson) FloatArray(n) else FloatArray(n) { if (alpha[it] > 0.85f) z[it] else 0f }
        // Anche i ciuffi semitrasparenti vanno esclusi dallo sfondo sfocato, o attorno alla testa resta un alone scuro
        val occluder = FloatArray(n) { max(depth.occluderMask[it], min(1f, alpha[it] * 1.7f)) }
        return DepthLayers(background, subject, occluder)
    }

    /** Colore dello sfondo appena fuori dal soggetto: serve a toglierlo da sotto i capelli semitrasparenti. */
    private fun localBackground(pixels: IntArray, alpha: FloatArray, blurred: IntArray, bw: Int, bh: Int): IntArray {
        val n = bw * bh
        val weight = FloatArray(n) { (1f - alpha[it]) * (1f - alpha[it]) }
        val r = FloatArray(n) { ((pixels[it] shr 16) and 0xFF) * weight[it] }
        val g = FloatArray(n) { ((pixels[it] shr 8) and 0xFF) * weight[it] }
        val b = FloatArray(n) { (pixels[it] and 0xFF) * weight[it] }
        PhotoWorkers.each(listOf(r, g, b, weight)) { a ->
            PortraitDepthMapEngine.boxFilterInPlace(a, FloatArray(n), bw, bh, 2)
        }
        return IntArray(n) { i ->
            val inv = 1f / (weight[i] + 0.03f)
            val p = blurred[i]
            val nr = ((r[i] + 0.03f * ((p shr 16) and 0xFF)) * inv).roundToInt().coerceIn(0, 255)
            val ng = ((g[i] + 0.03f * ((p shr 8) and 0xFF)) * inv).roundToInt().coerceIn(0, 255)
            val nb = ((b[i] + 0.03f * (p and 0xFF)) * inv).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }

    /**
     * Unisce soggetto nitido e sfondo sfocato a piena risoluzione, a fasce su più core (pochi MB di memoria).
     * Sul soggetto a fuoco applica anche una micro-nitidezza che ignora la grana.
     */
    private fun composite(
        bitmap: Bitmap, layers: DepthLayers, mw: Int, mh: Int, matte: MatteRefiner?,
        blurred: IntArray, nearBackground: IntArray?, bw: Int, bh: Int,
        popGain: Float, sharpAmount: Float, sharpDeadzone: Float
    ) {
        val fullW = bitmap.width
        val fullH = bitmap.height
        val bandRows = 64
        // Ogni fascia legge anche una riga sopra e una sotto: si salvano prima che i vicini le riscrivano
        val bands = (fullH + bandRows - 1) / bandRows
        val above = Array(bands) { i ->
            IntArray(fullW).also { bitmap.getPixels(it, 0, fullW, 0, max(0, i * bandRows - 1), fullW, 1) }
        }
        val below = Array(bands) { i ->
            IntArray(fullW).also { bitmap.getPixels(it, 0, fullW, 0, min(fullH - 1, (i + 1) * bandRows), fullW, 1) }
        }
        val invW = 1f / max(1, fullW - 1).toFloat()
        val invH = 1f / max(1, fullH - 1).toFloat()

        PhotoWorkers.rows(fullH, bandRows) { top, rows ->
            val band = top / bandRows
            // Riga 0 = quella sopra la fascia, ultima = quella sotto
            val pixels = IntArray((rows + 2) * fullW)
            System.arraycopy(above[band], 0, pixels, 0, fullW)
            bitmap.getPixels(pixels, fullW, fullW, 0, top, fullW, rows)
            System.arraycopy(below[band], 0, pixels, (rows + 1) * fullW, fullW)
            val out = IntArray(rows * fullW)
            val alphaRow = FloatArray(fullW)

            for (row in 0 until rows) {
                val y = top + row
                val v = y * invH
                val fyM = v * (mh - 1)
                val my0 = fyM.toInt().coerceIn(0, mh - 1)
                val my1 = (my0 + 1).coerceAtMost(mh - 1)
                val wyM = fyM - my0
                val mRow0 = my0 * mw
                val mRow1 = my1 * mw
                val fyB = v * (bh - 1)
                val by0 = fyB.toInt().coerceIn(0, bh - 1)
                val by1 = (by0 + 1).coerceAtMost(bh - 1)
                val wyB = fyB - by0
                val bRow0 = by0 * bw
                val bRow1 = by1 * bw
                val dyCenter = (v - 0.5f) * 2f
                val center = (row + 1) * fullW
                matte?.alphaRow(pixels, center, y, fullW, fullH, alphaRow)

                for (x in 0 until fullW) {
                    val u = x * invW
                    val fxM = u * (mw - 1)
                    val mx0 = fxM.toInt().coerceIn(0, mw - 1)
                    val mx1 = (mx0 + 1).coerceAtMost(mw - 1)
                    val wxM = fxM - mx0
                    val a = alphaRow[x]
                    val zBack = if (a >= 1f) {
                        0f
                    } else {
                        val z = layers.background
                        val up = z[mRow0 + mx0] + (z[mRow0 + mx1] - z[mRow0 + mx0]) * wxM
                        val down = z[mRow1 + mx0] + (z[mRow1 + mx1] - z[mRow1 + mx0]) * wxM
                        (up + (down - up) * wyM).coerceIn(0f, 1f)
                    }
                    val zSubject = if (a <= 0f) {
                        0f
                    } else {
                        val z = layers.subject
                        val up = z[mRow0 + mx0] + (z[mRow0 + mx1] - z[mRow0 + mx0]) * wxM
                        val down = z[mRow1 + mx0] + (z[mRow1 + mx1] - z[mRow1 + mx0]) * wxM
                        (up + (down - up) * wyM).coerceIn(0f, 1f)
                    }

                    val i = center + x
                    val px = pixels[i]
                    var r = ((px shr 16) and 0xFF).toFloat()
                    var g = ((px shr 8) and 0xFF).toFloat()
                    var b = (px and 0xFF).toFloat()

                    // Quanto questo pixel è a fuoco (1 = piano nitido)
                    val focus = a * (1f - zSubject / 0.12f).coerceIn(0f, 1f) +
                        (1f - a) * (1f - zBack / 0.12f).coerceIn(0f, 1f)
                    if (focus > 0f) {
                        val xl = if (x > 0) -1 else 0
                        val xr = if (x + 1 < fullW) 1 else 0
                        val luma = lumaOf(px)
                        val soft = (
                            lumaOf(pixels[i - fullW + xl]) + lumaOf(pixels[i - fullW]) * 2f + lumaOf(pixels[i - fullW + xr]) +
                            lumaOf(pixels[i + xl]) * 2f + luma * 4f + lumaOf(pixels[i + xr]) * 2f +
                            lumaOf(pixels[i + fullW + xl]) + lumaOf(pixels[i + fullW]) * 2f + lumaOf(pixels[i + fullW + xr])
                        ) * 0.0625f
                        val detail = luma - soft
                        // Zona morta: la pelle liscia non si granula, occhi, capelli e tessuti diventano incisivi
                        val gated = if (detail > sharpDeadzone) {
                            detail - sharpDeadzone
                        } else if (detail < -sharpDeadzone) {
                            detail + sharpDeadzone
                        } else {
                            0f
                        }
                        val boost = (gated * sharpAmount * focus).coerceIn(-16f, 16f)
                        val pop = popGain * ((focus - 0.40f) / 0.20f).coerceIn(0f, 1f)
                        r = (r + boost + (r - 128f) * pop).coerceIn(0f, 255f)
                        g = (g + boost + (g - 128f) * pop).coerceIn(0f, 255f)
                        b = (b + boost + (b - 128f) * pop).coerceIn(0f, 255f)
                    }

                    val blurBack = blurAmount(zBack)
                    val blurSubject = blurAmount(zSubject)
                    val total = a * blurSubject + (1f - a) * blurBack
                    if (total <= 0.002f) {
                        out[row * fullW + x] = pack(px, r, g, b)
                        continue
                    }

                    val fxB = u * (bw - 1)
                    val bx0 = fxB.toInt().coerceIn(0, bw - 1)
                    val bx1 = (bx0 + 1).coerceAtMost(bw - 1)
                    val wxB = fxB - bx0
                    val w00 = (1f - wxB) * (1f - wyB)
                    val w10 = wxB * (1f - wyB)
                    val w01 = (1f - wxB) * wyB
                    val w11 = wxB * wyB
                    val p00 = blurred[bRow0 + bx0]
                    val p10 = blurred[bRow0 + bx1]
                    val p01 = blurred[bRow1 + bx0]
                    val p11 = blurred[bRow1 + bx1]
                    var bgR = ((p00 shr 16) and 0xFF) * w00 + ((p10 shr 16) and 0xFF) * w10 +
                        ((p01 shr 16) and 0xFF) * w01 + ((p11 shr 16) and 0xFF) * w11
                    var bgG = ((p00 shr 8) and 0xFF) * w00 + ((p10 shr 8) and 0xFF) * w10 +
                        ((p01 shr 8) and 0xFF) * w01 + ((p11 shr 8) and 0xFF) * w11
                    var bgB = (p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11
                    if (zBack > 0.35f) {
                        val dxCenter = (u - 0.5f) * 2f
                        val r2 = (dxCenter * dxCenter + dyCenter * dyCenter).coerceIn(0f, 2f)
                        val strength = ((zBack - 0.35f) / 0.65f).coerceIn(0f, 1f)
                        val vignette = (1f - 0.028f * r2 * strength).coerceIn(0.93f, 1f)
                        bgR *= vignette
                        bgG *= vignette
                        bgB *= vignette
                    }

                    if (a <= 0f || a >= 1f || nearBackground == null) {
                        r += (bgR - r) * total
                        g += (bgG - g) * total
                        b += (bgB - b) * total
                    } else {
                        // Pixel misto (capelli, bordo): si separa la parte del soggetto da quella dello sfondo che ci
                        // traspare dentro, e si sfoca solo la seconda
                        val q00 = nearBackground[bRow0 + bx0]
                        val q10 = nearBackground[bRow0 + bx1]
                        val q01 = nearBackground[bRow1 + bx0]
                        val q11 = nearBackground[bRow1 + bx1]
                        val nR = ((q00 shr 16) and 0xFF) * w00 + ((q10 shr 16) and 0xFF) * w10 +
                            ((q01 shr 16) and 0xFF) * w01 + ((q11 shr 16) and 0xFF) * w11
                        val nG = ((q00 shr 8) and 0xFF) * w00 + ((q10 shr 8) and 0xFF) * w10 +
                            ((q01 shr 8) and 0xFF) * w01 + ((q11 shr 8) and 0xFF) * w11
                        val nB = (q00 and 0xFF) * w00 + (q10 and 0xFF) * w10 + (q01 and 0xFF) * w01 + (q11 and 0xFF) * w11
                        val rest = 1f - a
                        val cap = 255f * a
                        val sR = (r - rest * nR).coerceIn(0f, cap)
                        val sG = (g - rest * nG).coerceIn(0f, cap)
                        val sB = (b - rest * nB).coerceIn(0f, cap)
                        r = sR + (r - sR) * (1f - blurBack) + rest * bgR * blurBack
                        g = sG + (g - sG) * (1f - blurBack) + rest * bgG * blurBack
                        b = sB + (b - sB) * (1f - blurBack) + rest * bgB * blurBack
                    }
                    out[row * fullW + x] = pack(px, r, g, b)
                }
            }
            bitmap.setPixels(out, 0, fullW, 0, top, fullW, rows)
        }
    }

    private fun blurAmount(z: Float): Float {
        val t = ((z - 0.065f) / 0.175f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun lumaOf(px: Int): Float =
        0.299f * ((px shr 16) and 0xFF) + 0.587f * ((px shr 8) and 0xFF) + 0.114f * (px and 0xFF)

    private fun pack(original: Int, r: Float, g: Float, b: Float): Int =
        (original and (0xFF shl 24)) or (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)

    /**
     * Scarta i falsi positivi di SelfieSegmenter sui bordi (es. tovaglie o tende color pesca/incarnato
     * sui margini laterali mentre il vero soggetto è una sedia o un oggetto al centro!).
     */
    private fun isTrustworthyPersonMask(stats: MaskStats, hasExplicitTap: Boolean): Boolean {
        if (!stats.usable) return false
        if (stats.coverage < 0.032f || stats.strongRatio < 0.020f) return false
        // Rifiuta subito lembi schiacciati sui margini destro/sinistro che non coprono il centro!
        if (stats.edgeOnlyFraction >= 0.54f) return false
        if (stats.centerHitScore < 0.14f) return false
        if (hasExplicitTap) {
            if (stats.focusHitScore < 0.28f) return false
        } else {
            if (max(stats.focusHitScore, stats.centerHitScore) < 0.24f) return false
            if (stats.centroidDistFromFocus > 0.36f) return false
        }
        return true
    }

    /**
     * Valida la maschera di ML Kit Subject Segmentation verificando che includa realmente il punto di fuoco/centro.
     */
    private fun isTrustworthySubjectMask(stats: MaskStats, hasExplicitTap: Boolean): Boolean {
        if (!stats.usable) return false
        if (stats.edgeOnlyFraction >= 0.65f && stats.focusHitScore < 0.25f) return false
        return if (hasExplicitTap) {
            stats.focusHitScore >= 0.22f
        } else {
            max(stats.focusHitScore, stats.centerHitScore) >= 0.20f && stats.centroidDistFromFocus <= 0.42f
        }
    }

    private fun radiusToApertureLabel(rad: Float): String = when {
        rad >= 0.030f -> "f/1.4"
        rad >= 0.023f -> "f/1.8"
        rad >= 0.017f -> "f/2.0"
        rad >= 0.0125f -> "f/2.4"
        else -> "f/2.8"
    }

    private fun runMlKitPersonSegmentation(smallBmp: Bitmap, targetW: Int, targetH: Int): FloatArray? {
        val seg = getOrCreateSelfieSegmenter() ?: return null
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<FloatArray?>(null)
        try {
            val image = InputImage.fromBitmap(smallBmp, 0)
            seg.process(image)
                .addOnSuccessListener { mask ->
                    try {
                        val maskW = mask.width
                        val maskH = mask.height
                        val buf = mask.buffer
                        buf.rewind()
                        val raw = FloatArray(maskW * maskH)
                        val count = min(raw.size, buf.remaining() / 4)
                        for (i in 0 until count) {
                            raw[i] = buf.float.coerceIn(0f, 1f)
                        }
                        if (maskW == targetW && maskH == targetH) {
                            resultRef.set(raw)
                        } else if (maskW > 1 && maskH > 1) {
                            resultRef.set(resampleMaskBilinear(raw, maskW, maskH, targetW, targetH))
                        }
                    } catch (_: Throwable) {
                    } finally {
                        latch.countDown()
                    }
                }
                .addOnFailureListener {
                    latch.countDown()
                }
            latch.await(3200L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return null
        }
        return resultRef.get()
    }

    /**
     * Segmentazione neurale generica on-device (Google ML Kit Subject Segmentation):
     * se sono rilevati più soggetti, privilegia quello toccato o centrato sul punto di fuoco!
     */
    private fun runMlKitSubjectSegmentation(
        smallBmp: Bitmap,
        targetW: Int,
        targetH: Int,
        focusNormX: Float,
        focusNormY: Float,
        preferTappedSubject: Boolean
    ): FloatArray? {
        val seg = getOrCreateSubjectSegmenter() ?: return null
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<FloatArray?>(null)
        try {
            val image = InputImage.fromBitmap(smallBmp, 0)
            seg.process(image)
                .addOnSuccessListener { res ->
                    try {
                        val tapX = (focusNormX * (targetW - 1)).roundToInt()
                        val tapY = (focusNormY * (targetH - 1)).roundToInt()
                        val subjects = res.subjects

                        fun extractSubjectMask(subj: com.google.mlkit.vision.segmentation.subject.Subject): FloatArray? {
                            val sBuf = subj.confidenceMask ?: return null
                            sBuf.rewind()
                            val out = FloatArray(targetW * targetH)
                            val sw = subj.width
                            val sh = subj.height
                            val sx0 = subj.startX
                            val sy0 = subj.startY
                            for (sy in 0 until sh) {
                                val dstY = sy0 + sy
                                if (dstY !in 0 until targetH) {
                                    val skip = min(sw, sBuf.remaining())
                                    sBuf.position(sBuf.position() + skip)
                                    continue
                                }
                                val dstRow = dstY * targetW
                                for (sx in 0 until sw) {
                                    val v = if (sBuf.hasRemaining()) sBuf.get().coerceIn(0f, 1f) else 0f
                                    val dstX = sx0 + sx
                                    if (dstX in 0 until targetW) {
                                        out[dstRow + dstX] = v
                                    }
                                }
                            }
                            return out
                        }

                        // Se ci sono più oggetti e l'utente ha toccato un punto preciso, scegliamo il soggetto sul tap
                        if (preferTappedSubject && subjects.size > 1) {
                            val tappedSubj = subjects.firstOrNull { subj ->
                                tapX in subj.startX until (subj.startX + subj.width) &&
                                    tapY in subj.startY until (subj.startY + subj.height)
                            } ?: subjects.minByOrNull { subj ->
                                val cx = subj.startX + subj.width * 0.5f
                                val cy = subj.startY + subj.height * 0.5f
                                val dx = cx - tapX
                                val dy = cy - tapY
                                dx * dx + dy * dy
                            }
                            if (tappedSubj != null) {
                                extractSubjectMask(tappedSubj)?.let {
                                    resultRef.set(it)
                                    return@addOnSuccessListener
                                }
                            }
                        }

                        // Leggi la maschera foreground completa
                        val fgBuf = res.foregroundConfidenceMask
                        val fullFg = if (fgBuf != null) {
                            fgBuf.rewind()
                            val raw = FloatArray(targetW * targetH)
                            val count = min(raw.size, fgBuf.remaining())
                            for (i in 0 until count) {
                                raw[i] = fgBuf.get().coerceIn(0f, 1f)
                            }
                            raw
                        } else {
                            null
                        }

                        // Se la maschera globale manca il punto di fuoco ma un singolo soggetto lo copre, usa quel soggetto
                        if (subjects.isNotEmpty() && fullFg != null) {
                            val fgStats = analyzeMaskStats(fullFg, targetW, targetH, focusNormX, focusNormY)
                            if (fgStats.focusHitScore < 0.22f) {
                                val focusedSubj = subjects.firstOrNull { subj ->
                                    tapX in subj.startX until (subj.startX + subj.width) &&
                                        tapY in subj.startY until (subj.startY + subj.height)
                                }
                                if (focusedSubj != null) {
                                    extractSubjectMask(focusedSubj)?.let {
                                        resultRef.set(it)
                                        return@addOnSuccessListener
                                    }
                                }
                            }
                        }

                        if (fullFg != null) {
                            resultRef.set(fullFg)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        latch.countDown()
                    }
                }
                .addOnFailureListener {
                    latch.countDown()
                }
            latch.await(3600L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return null
        }
        return resultRef.get()
    }

    /**
     * Elimina eventuali micro-spigoli/protrusioni rettangolari residue lungo il profilo superiore della testa
     * nei selfie frontali (es. angoli scuri dietro le tempie), applicando una pulizia morfologica mirata
     * solo sulla fascia superiore della testa senza intaccare orecchie, auricolari o spalle.
     */
    private fun cleanUpperHeadSpikes(src: FloatArray, w: Int, h: Int): FloatArray {
        val out = src.copyOf()
        var minY = h
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                if (src[rowOff + x] >= 0.55f) {
                    minY = y
                    break
                }
            }
            if (minY < h) break
        }
        if (minY >= h - 4) return out
        val bandEndY = (minY + (h * 0.22f).roundToInt()).coerceAtMost(h - 2)
        val startY = (minY - 2).coerceAtLeast(1)
        val tmp = src.copyOf()
        // Piccolo opening 3x3 (erosione -> dilatazione) sulla sola corona superiore della testa
        for (y in startY until bandEndY) {
            val rowOff = y * w
            for (x in 2 until w - 2) {
                var mn = src[rowOff + x]
                mn = min(mn, src[(y - 1) * w + x])
                mn = min(mn, src[(y + 1) * w + x])
                mn = min(mn, src[rowOff + x - 1])
                mn = min(mn, src[rowOff + x + 1])
                mn = min(mn, src[(y - 1) * w + x - 1])
                mn = min(mn, src[(y - 1) * w + x + 1])
                tmp[rowOff + x] = mn
            }
        }
        for (y in startY until bandEndY) {
            val rowOff = y * w
            for (x in 2 until w - 2) {
                var mx = tmp[rowOff + x]
                mx = max(mx, tmp[(y - 1) * w + x])
                mx = max(mx, tmp[(y + 1) * w + x])
                mx = max(mx, tmp[rowOff + x - 1])
                mx = max(mx, tmp[rowOff + x + 1])
                out[rowOff + x] = (mx * 0.72f + src[rowOff + x] * 0.28f).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun cleanMaskMorphology(src: FloatArray, w: Int, h: Int): FloatArray {
        val n = w * h
        val closed = FloatArray(n)
        val opened = FloatArray(n)
        val dilated = FloatArray(n)
        for (y in 0 until h) {
            val y0 = (y - 1).coerceAtLeast(0)
            val y1 = (y + 1).coerceAtMost(h - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val x0 = (x - 1).coerceAtLeast(0)
                val x1 = (x + 1).coerceAtMost(w - 1)
                var mx = src[rowOff + x]
                mx = max(mx, src[y0 * w + x])
                mx = max(mx, src[y1 * w + x])
                mx = max(mx, src[rowOff + x0])
                mx = max(mx, src[rowOff + x1])
                dilated[rowOff + x] = mx
            }
        }
        for (y in 0 until h) {
            val y0 = (y - 1).coerceAtLeast(0)
            val y1 = (y + 1).coerceAtMost(h - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val x0 = (x - 1).coerceAtLeast(0)
                val x1 = (x + 1).coerceAtMost(w - 1)
                var mn = dilated[rowOff + x]
                mn = min(mn, dilated[y0 * w + x])
                mn = min(mn, dilated[y1 * w + x])
                mn = min(mn, dilated[rowOff + x0])
                mn = min(mn, dilated[rowOff + x1])
                closed[rowOff + x] = mn * 0.65f + src[rowOff + x] * 0.35f
            }
        }
        val eroded = FloatArray(n)
        for (y in 0 until h) {
            val y0 = (y - 1).coerceAtLeast(0)
            val y1 = (y + 1).coerceAtMost(h - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val x0 = (x - 1).coerceAtLeast(0)
                val x1 = (x + 1).coerceAtMost(w - 1)
                var mn = closed[rowOff + x]
                mn = min(mn, closed[y0 * w + x])
                mn = min(mn, closed[y1 * w + x])
                mn = min(mn, closed[rowOff + x0])
                mn = min(mn, closed[rowOff + x1])
                eroded[rowOff + x] = mn
            }
        }
        for (y in 0 until h) {
            val y0 = (y - 1).coerceAtLeast(0)
            val y1 = (y + 1).coerceAtMost(h - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val x0 = (x - 1).coerceAtLeast(0)
                val x1 = (x + 1).coerceAtMost(w - 1)
                var mx = eroded[rowOff + x]
                mx = max(mx, eroded[y0 * w + x])
                mx = max(mx, eroded[y1 * w + x])
                mx = max(mx, eroded[rowOff + x0])
                mx = max(mx, eroded[rowOff + x1])
                opened[rowOff + x] = (mx * 0.60f + closed[rowOff + x] * 0.40f).coerceIn(0f, 1f)
            }
        }
        return opened
    }

    private fun analyzeMaskStats(
        mask: FloatArray,
        w: Int,
        h: Int,
        focusNormX: Float,
        focusNormY: Float
    ): MaskStats {
        if (mask.isEmpty() || w <= 0 || h <= 0) {
            return MaskStats(false, 0f, 0f, 0f, 0f, 0f, 1f, 1f)
        }
        val fx = (focusNormX * (w - 1)).roundToInt().coerceIn(0, w - 1)
        val fy = (focusNormY * (h - 1)).roundToInt().coerceIn(0, h - 1)
        val focusRad = (min(w, h) * 0.12f).roundToInt().coerceAtLeast(8)
        val focusRad2 = focusRad * focusRad

        val cX0 = (w * 0.28f).toInt()
        val cX1 = (w * 0.72f).toInt()
        val cY0 = (h * 0.24f).toInt()
        val cY1 = (h * 0.76f).toInt()
        val edgeLeft = (w * 0.16f).toInt()
        val edgeRight = (w * 0.84f).toInt()

        var fgPixels = 0
        var strongFgPixels = 0
        var edgeFgPixels = 0
        var minY = h
        var maxY = -1
        var sumX = 0.0
        var sumY = 0.0

        var focusSum = 0f
        var focusCnt = 0
        var centerSum = 0f
        var centerCnt = 0

        for (y in 0 until h) {
            val rowOff = y * w
            val dy = y - fy
            val inCenterY = (y in cY0..cY1)
            for (x in 0 until w) {
                val v = mask[rowOff + x]
                if (v >= 0.48f) {
                    fgPixels++
                    sumX += x
                    sumY += y
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    if (x < edgeLeft || x > edgeRight) edgeFgPixels++
                }
                if (v >= 0.76f) strongFgPixels++

                val dx = x - fx
                if (dx * dx + dy * dy <= focusRad2) {
                    focusSum += v
                    focusCnt++
                }
                if (inCenterY && x in cX0..cX1) {
                    centerSum += v
                    centerCnt++
                }
            }
        }

        val ratio = fgPixels.toFloat() / mask.size.toFloat()
        val strongRatio = strongFgPixels.toFloat() / mask.size.toFloat()
        val vSpan = if (maxY >= minY) (maxY - minY + 1).toFloat() / h.toFloat() else 0f
        val focusHit = if (focusCnt > 0) focusSum / focusCnt else 0f
        val centerHit = if (centerCnt > 0) centerSum / centerCnt else 0f
        val edgeFrac = if (fgPixels > 0) edgeFgPixels.toFloat() / fgPixels.toFloat() else 1f
        val centroidDist = if (fgPixels > 0) {
            val cxNorm = (sumX / fgPixels).toFloat() / max(1, w - 1).toFloat()
            val cyNorm = (sumY / fgPixels).toFloat() / max(1, h - 1).toFloat()
            val ddx = cxNorm - focusNormX
            val ddy = cyNorm - focusNormY
            sqrt(ddx * ddx + ddy * ddy)
        } else {
            1f
        }
        val usable = ratio in 0.022f..0.89f && strongRatio >= 0.014f
        return MaskStats(
            usable = usable,
            coverage = ratio,
            strongRatio = strongRatio,
            verticalSpan = vSpan,
            focusHitScore = focusHit,
            centerHitScore = centerHit,
            edgeOnlyFraction = edgeFrac,
            centroidDistFromFocus = centroidDist
        )
    }

    private fun resampleMaskBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val dst = FloatArray(dw * dh)
        val scaleX = (sw - 1).toFloat() / max(1, dw - 1).toFloat()
        val scaleY = (sh - 1).toFloat() / max(1, dh - 1).toFloat()
        for (y in 0 until dh) {
            val sy = y * scaleY
            val y0 = sy.toInt().coerceIn(0, sh - 1)
            val y1 = (y0 + 1).coerceAtMost(sh - 1)
            val wy = sy - y0
            val r0 = y0 * sw
            val r1 = y1 * sw
            val outRow = y * dw
            for (x in 0 until dw) {
                val sx = x * scaleX
                val x0 = sx.toInt().coerceIn(0, sw - 1)
                val x1 = (x0 + 1).coerceAtMost(sw - 1)
                val wx = sx - x0
                val v00 = src[r0 + x0]
                val v10 = src[r0 + x1]
                val v01 = src[r1 + x0]
                val v11 = src[r1 + x1]
                val top = v00 + (v10 - v00) * wx
                val bot = v01 + (v11 - v01) * wx
                dst[outRow + x] = (top + (bot - top) * wy).coerceIn(0f, 1f)
            }
        }
        return dst
    }

    private fun buildGeodesicObjectMask(
        pixels: IntArray,
        luma: FloatArray,
        w: Int,
        h: Int,
        focusNormX: Float,
        focusNormY: Float
    ): ObjectMaskAnalysis {
        val n = w * h
        val cx = (focusNormX * (w - 1)).roundToInt().coerceIn(4, w - 5)
        val cy = (focusNormY * (h - 1)).roundToInt().coerceIn(4, h - 5)
        val minDim = min(w, h).toFloat()
        val seedR = (minDim * 0.085f).coerceAtLeast(10f)
        val seedR2 = seedR * seedR

        var fgR = 0f; var fgG = 0f; var fgB = 0f; var fgCnt = 0
        var bgR = 0f; var bgG = 0f; var bgB = 0f; var bgCnt = 0
        val borderX = max(5, (w * 0.08f).roundToInt())
        val borderY = max(5, (h * 0.08f).roundToInt())

        for (y in 0 until h) {
            val dy = (y - cy).toFloat()
            val rowOff = y * w
            for (x in 0 until w) {
                val px = pixels[rowOff + x]
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                val dx = (x - cx).toFloat()
                if (dx * dx + dy * dy <= seedR2) {
                    fgR += r; fgG += g; fgB += b; fgCnt++
                }
                if (x < borderX || x >= w - borderX || y < borderY) {
                    bgR += r; bgG += g; bgB += b; bgCnt++
                }
            }
        }
        if (fgCnt > 0) { fgR /= fgCnt; fgG /= fgCnt; fgB /= fgCnt }
        if (bgCnt > 0) { bgR /= bgCnt; bgG /= bgCnt; bgB /= bgCnt }

        val edgeMap = FloatArray(n)
        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val gx = abs(luma[rowOff + x + 1] - luma[rowOff + x - 1])
                val gy = abs(luma[rowOff + w + x] - luma[rowOff - w + x])
                edgeMap[rowOff + x] = (gx + gy).coerceIn(0f, 1.5f)
            }
        }

        val dist = FloatArray(n) { 10f }
        for (y in 0 until h) {
            val dy = (y - cy).toFloat()
            val rowOff = y * w
            for (x in 0 until w) {
                val dx = (x - cx).toFloat()
                if (dx * dx + dy * dy <= seedR2) {
                    dist[rowOff + x] = 0f
                }
            }
        }

        fun stepCost(i0: Int, i1: Int, diag: Boolean): Float {
            val p0 = pixels[i0]
            val p1 = pixels[i1]
            val dr = abs(((p0 shr 16) and 0xFF) - ((p1 shr 16) and 0xFF)) / 255f
            val dg = abs(((p0 shr 8) and 0xFF) - ((p1 shr 8) and 0xFF)) / 255f
            val db = abs((p0 and 0xFF) - (p1 and 0xFF)) / 255f
            val colorDiff = (dr * 0.28f + dg * 0.48f + db * 0.24f)
            val baseStep = if (diag) 0.0085f else 0.0062f
            return baseStep + colorDiff * 2.15f + edgeMap[i1] * 1.05f
        }

        repeat(2) {
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    var best = dist[idx]
                    val cLeft = dist[idx - 1] + stepCost(idx - 1, idx, false)
                    if (cLeft < best) best = cLeft
                    val cUp = dist[idx - w] + stepCost(idx - w, idx, false)
                    if (cUp < best) best = cUp
                    val cUL = dist[idx - w - 1] + stepCost(idx - w - 1, idx, true)
                    if (cUL < best) best = cUL
                    val cUR = dist[idx - w + 1] + stepCost(idx - w + 1, idx, true)
                    if (cUR < best) best = cUR
                    dist[idx] = best
                }
            }
            for (y in h - 2 downTo 1) {
                val row = y * w
                for (x in w - 2 downTo 1) {
                    val idx = row + x
                    var best = dist[idx]
                    val cRight = dist[idx + 1] + stepCost(idx + 1, idx, false)
                    if (cRight < best) best = cRight
                    val cDown = dist[idx + w] + stepCost(idx + w, idx, false)
                    if (cDown < best) best = cDown
                    val cDR = dist[idx + w + 1] + stepCost(idx + w + 1, idx, true)
                    if (cDR < best) best = cDR
                    val cDL = dist[idx + w - 1] + stepCost(idx + w - 1, idx, true)
                    if (cDL < best) best = cDL
                    dist[idx] = best
                }
            }
        }

        val mask = FloatArray(n)
        val invRadX = 1f / (w * 0.36f).coerceAtLeast(16f)
        val invRadY = 1f / (h * 0.38f).coerceAtLeast(16f)
        var fgEdgeSum = 0f; var fgEdgeCnt = 0
        var bgEdgeSum = 0f; var bgEdgeCnt = 0
        var objCount = 0
        var borderLeakCount = 0
        var borderTotal = 0

        for (y in 0 until h) {
            val ny = (y - cy) * invRadY
            val rowOff = y * w
            val isBorderY = (y < borderY || y >= h - borderY)
            for (x in 0 until w) {
                val idx = rowOff + x
                val nx = (x - cx) * invRadX
                val radial = sqrt(nx * nx + ny * ny)
                val radialPrior = exp((-radial * radial * 0.85f).toDouble()).toFloat()
                val geoScore = exp((-dist[idx] * 2.15f).toDouble()).toFloat()

                val px = pixels[idx]
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                val dFg = abs(r - fgR) * 0.28f + abs(g - fgG) * 0.48f + abs(b - fgB) * 0.24f
                val dBg = abs(r - bgR) * 0.28f + abs(g - bgG) * 0.48f + abs(b - bgB) * 0.24f
                val colorPrior = ((dBg - dFg) * 1.65f + 0.5f).coerceIn(0f, 1f)

                val combined = (geoScore * 0.62f + radialPrior * 0.21f + colorPrior * 0.17f)
                val edgeFade = if (radial > 1.35f) (1f - (radial - 1.35f) * 0.65f).coerceIn(0f, 1f) else 1f
                val m = (combined * edgeFade).coerceIn(0f, 1f)
                mask[idx] = m

                if (m >= 0.50f) {
                    objCount++
                    fgEdgeSum += edgeMap[idx]
                    fgEdgeCnt++
                } else {
                    bgEdgeSum += edgeMap[idx]
                    bgEdgeCnt++
                }
                if (isBorderY || x < borderX || x >= w - borderX) {
                    borderTotal++
                    if (geoScore >= 0.45f) borderLeakCount++
                }
            }
        }

        val coverage = objCount.toFloat() / n.toFloat()
        val fgBgColorDist = abs(fgR - bgR) * 0.28f + abs(fgG - bgG) * 0.48f + abs(fgB - bgB) * 0.24f
        val colorSepScore = ((fgBgColorDist - 0.050f) / 0.21f).coerceIn(0f, 1f)
        val fgSharp = if (fgEdgeCnt > 0) fgEdgeSum / fgEdgeCnt else 0f
        val bgSharp = if (bgEdgeCnt > 0) bgEdgeSum / bgEdgeCnt else 0f
        val sharpRatio = (fgSharp / (bgSharp + 0.015f))
        val sharpScore = ((sharpRatio - 0.88f) / 1.12f).coerceIn(0f, 1f)
        val leakFrac = if (borderTotal > 0) borderLeakCount.toFloat() / borderTotal.toFloat() else 1f
        val containmentScore = (1f - leakFrac * 1.85f).coerceIn(0f, 1f)
        val covOk = if (coverage in 0.035f..0.68f) 1f else 0.25f

        val confidence = ((colorSepScore * 0.44f + sharpScore * 0.31f + containmentScore * 0.25f) * covOk)
            .coerceIn(0f, 1f)

        return ObjectMaskAnalysis(mask = mask, confidence = confidence, coverage = coverage)
    }

    private fun renderLinear3DDepthDiscBokeh(
        pixels: IntArray,
        bw: Int,
        bh: Int,
        depthMap: FloatArray,
        occluderMask: FloatArray,
        mw: Int,
        mh: Int,
        radiusFraction: Float,
        bloomBoost: Float
    ): IntArray {
        val n = bw * bh
        val linR = FloatArray(n)
        val linG = FloatArray(n)
        val linB = FloatArray(n)
        val bgWArr = FloatArray(n)
        val depthB = FloatArray(n)

        val scaleX = (mw - 1).toFloat() / max(1, bw - 1).toFloat()
        val scaleY = (mh - 1).toFloat() / max(1, bh - 1).toFloat()

        for (y in 0 until bh) {
            val sy = y * scaleY
            val y0 = sy.toInt().coerceIn(0, mh - 1)
            val y1 = (y0 + 1).coerceAtMost(mh - 1)
            val wy = sy - y0
            val mRow0 = y0 * mw
            val mRow1 = y1 * mw
            val rowOff = y * bw

            for (x in 0 until bw) {
                val sx = x * scaleX
                val x0 = sx.toInt().coerceIn(0, mw - 1)
                val x1 = (x0 + 1).coerceAtMost(mw - 1)
                val wx = sx - x0

                val z00 = depthMap[mRow0 + x0]; val z10 = depthMap[mRow0 + x1]
                val z01 = depthMap[mRow1 + x0]; val z11 = depthMap[mRow1 + x1]
                val zTop = z00 + (z10 - z00) * wx
                val zBot = z01 + (z11 - z01) * wx
                val zVal = (zTop + (zBot - zTop) * wy).coerceIn(0f, 1f)

                val o00 = occluderMask[mRow0 + x0]; val o10 = occluderMask[mRow0 + x1]
                val o01 = occluderMask[mRow1 + x0]; val o11 = occluderMask[mRow1 + x1]
                val oTop = o00 + (o10 - o00) * wx
                val oBot = o01 + (o11 - o01) * wx
                val occ = (oTop + (oBot - oTop) * wy).coerceIn(0f, 1f)

                val px = pixels[rowOff + x]
                val r = srgbToLin[(px shr 16) and 0xFF]
                val g = srgbToLin[(px shr 8) and 0xFF]
                val b = srgbToLin[px and 0xFF]

                val bgWeight = (1f - occ).pow(1.90f)

                val linLuma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val specularBoost = if (linLuma > 0.56f) {
                    val hi = ((linLuma - 0.56f) / 0.44f).coerceIn(0f, 1f)
                    1f + bloomBoost * hi * hi * 2.15f
                } else {
                    1f
                }

                val effW = bgWeight * specularBoost
                val idx = rowOff + x
                linR[idx] = r * effW
                linG[idx] = g * effW
                linB[idx] = b * effW
                bgWArr[idx] = effW
                depthB[idx] = zVal
            }
        }

        val scratch = FloatArray(n)
        PortraitDepthMapEngine.boxFilterInPlace(linR, scratch, bw, bh, 1)
        PortraitDepthMapEngine.boxFilterInPlace(linG, scratch, bw, bh, 1)
        PortraitDepthMapEngine.boxFilterInPlace(linB, scratch, bw, bh, 1)
        PortraitDepthMapEngine.boxFilterInPlace(bgWArr, scratch, bw, bh, 1)

        val maxRadiusPx = (max(bw, bh) * radiusFraction).coerceIn(4f, 38f)
        val out = IntArray(n)
        val maxX = bw - 1
        val maxY = bh - 1

        PhotoWorkers.rows(bh, 24) { first, count -> for (y in first until first + count) {
            val rowOff = y * bw
            for (x in 0 until bw) {
                val idx = rowOff + x
                val centerZ = depthB[idx]
                if (centerZ <= 0.055f) {
                    out[idx] = pixels[idx]
                    continue
                }

                val cocNorm = ((centerZ - 0.055f) / 0.945f).coerceIn(0f, 1f)
                val localR = (maxRadiusPx * (0.14f + 0.86f * cocNorm.pow(1.08f))).coerceAtLeast(1.6f)

                val angle = ignJitter01(x, y) * TWO_PI
                val cosA = cos(angle.toDouble()).toFloat()
                val sinA = sin(angle.toDouble()).toFloat()

                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                var sumW = 0f

                for (t in 0 until VOGEL_TAPS) {
                    val vx = vogelDx[t]
                    val vy = vogelDy[t]
                    val rx = (vx * cosA - vy * sinA) * localR
                    val ry = (vx * sinA + vy * cosA) * localR
                    val sx = (x + rx.roundToInt()).coerceIn(0, maxX)
                    val sy = (y + ry.roundToInt()).coerceIn(0, maxY)
                    val sIdx = sy * bw + sx
                    val wSample = bgWArr[sIdx]
                    if (wSample > 0.0001f) {
                        val sampleZ = depthB[sIdx]
                        val depthGate = if (sampleZ + 0.14f < centerZ) {
                            ((sampleZ / centerZ.coerceAtLeast(0.05f)).coerceIn(0f, 1f)).pow(2f)
                        } else {
                            1f
                        }
                        val tapW = vogelWeight[t] * depthGate
                        sumR += linR[sIdx] * tapW
                        sumG += linG[sIdx] * tapW
                        sumB += linB[sIdx] * tapW
                        sumW += wSample * tapW
                    }
                }

                if (sumW > 0.0012f) {
                    val invW = 1f / sumW
                    val nr = linearToByte(sumR * invW)
                    val ng = linearToByte(sumG * invW)
                    val nb = linearToByte(sumB * invW)
                    out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                } else {
                    out[idx] = pixels[idx]
                }
            }
        } }
        return out
    }
}
