package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Motore di Mappa di Profondità 3D Continua On-Device v2 (stile Fotocamera Pixel) per GcamPro:
 * Fonde 4 segnali fisici e neurali in un campo continuo Z(x, y) ∈ [0.0 (piano focale nitido) .. 1.0 (sfondo lontano)]:
 * 1. Defocus ottico reale multi-scala (dettagli fini vs strutture medie con diffusione pesata):
 *    individua con precisione il piano nitido e gli spazi sfocati che filtrano attraverso oggetti traforati (es. stecche a 5x).
 * 2. Maschera neurale soggetto/persona (ML Kit Selfie + ML Kit Subject Segmentation).
 * 3. Geometria 3D del piano d'appoggio (calibrata per focale: ampia e naturale a 1x grandangolo su pavimento/tovaglia,
 *    più selettiva a 2x e 5x).
 * 4. Rifinitura Guided Filter a 3 canali colore (Luminanza + Cromaticità R-G / B-Y) per bordi puliti su legno, vetro e capelli.
 */
object PortraitDepthMapEngine {

    data class DepthMapResult(
        val depthMap: FloatArray,      // Z ∈ [0.0 = fuoco nitido .. 1.0 = sfondo lontano]
        val occluderMask: FloatArray,  // Maschera soggetto raffinata per anti-alone occlusione 3D
        val groundPlaneProtected: Boolean
    )

    data class OpticalDefocusMaskResult(
        val usable: Boolean,
        val mask: FloatArray,
        val opticalDefocus: FloatArray,
        val coverage: Float,
        val confidence: Float
    )

    data class FocusDepthCheck(
        val avgFocusZ: Float,
        val minFocusZ: Float
    )

    /**
     * Calcola la mappa di defocus ottico reale D_opt(x, y) ∈ [0 = nitidissimo .. 1 = otticamente sfocato]
     * direttamente dai micro-dettagli catturati dall'ottica del sensore.
     */
    fun computeOpticalDefocusMap(luma: FloatArray, w: Int, h: Int): FloatArray {
        val n = w * h
        val blur1 = luma.copyOf()
        val blur3 = luma.copyOf()
        val blur7 = luma.copyOf()
        val scratch = FloatArray(n)

        boxFilterInPlace(blur1, scratch, w, h, 1)
        boxFilterInPlace(blur3, scratch, w, h, 3)
        boxFilterInPlace(blur7, scratch, w, h, 7)

        val weightedSharp = FloatArray(n)
        val edgeConf = FloatArray(n)

        for (i in 0 until n) {
            val fineDetail = abs(luma[i] - blur1[i]) + 0.65f * abs(blur1[i] - blur3[i])
            val coarseStruct = abs(blur1[i] - blur7[i]) + 0.011f
            val sharpRatio = (fineDetail / coarseStruct).coerceIn(0f, 2.0f)
            // Affidabilità locale: fidati del rapporto di nitidezza solo dove esistono trame/bordi reali
            val conf = ((coarseStruct - 0.014f) / 0.070f).coerceIn(0f, 1f)
            weightedSharp[i] = sharpRatio * conf
            edgeConf[i] = conf
        }

        // Diffusione compatta pesata sulla confidenza (preserva anche fessure strette tra stecche/foglie!)
        val diffRadius = (min(w, h) * 0.026f).roundToInt().coerceIn(6, 14)
        boxFilterInPlace(weightedSharp, scratch, w, h, diffRadius)
        boxFilterInPlace(edgeConf, scratch, w, h, diffRadius)

        val sharpField = FloatArray(n)
        for (i in 0 until n) {
            sharpField[i] = if (edgeConf[i] > 0.004f) {
                (weightedSharp[i] / edgeConf[i]).coerceIn(0f, 2.0f)
            } else {
                0.5f
            }
        }

        // Normalizzazione robusta tramite istogramma (12° .. 88° percentile)
        val hist = IntArray(256)
        for (i in 0 until n) {
            val bin = ((sharpField[i] * 0.5f).coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            hist[bin]++
        }
        val p12Target = (n * 0.12f).toInt()
        val p88Target = (n * 0.88f).toInt()
        var acc = 0
        var p12 = 0.22f
        var p88 = 1.08f
        var found12 = false
        for (b in 0 until 256) {
            acc += hist[b]
            if (!found12 && acc >= p12Target) {
                p12 = (b / 255f) * 2.0f
                found12 = true
            }
            if (acc >= p88Target) {
                p88 = (b / 255f) * 2.0f
                break
            }
        }
        val invSpan = 1f / max(0.08f, p88 - p12)
        val defocus = FloatArray(n)
        for (i in 0 until n) {
            val normSharp = ((sharpField[i] - p12) * invSpan).coerceIn(0f, 1f)
            defocus[i] = (1f - normSharp).coerceIn(0f, 1f)
        }
        return defocus
    }

    /**
     * Genera una maschera soggetto basata direttamente sul DEFOCUS OTTICO REALE della lente
     * (perfetta per scatti ravvicinati a 5x / 2x o oggetti traforati come stecche di sedie, rami, ringhiere
     * dove il soggetto tocca i bordi del fotogramma e lo sfondo traspare negli interstizi!).
     */
    fun buildOpticalDefocusForegroundMask(
        luma: FloatArray,
        chromaRG: FloatArray,
        chromaBY: FloatArray,
        w: Int,
        h: Int,
        focusNormX: Float,
        focusNormY: Float,
        zoomRatio: Float,
        precomputedDefocus: FloatArray? = null
    ): OpticalDefocusMaskResult {
        val n = w * h
        val opticalDefocus = precomputedDefocus ?: computeOpticalDefocusMap(luma, w, h)

        val cx = (focusNormX * (w - 1)).roundToInt().coerceIn(4, w - 5)
        val cy = (focusNormY * (h - 1)).roundToInt().coerceIn(4, h - 5)
        val focusRad = (min(w, h) * 0.11f).roundToInt().coerceAtLeast(8)
        val focusRad2 = focusRad * focusRad

        var focusDefSum = 0f
        var focusDefCnt = 0
        var focusLumaSum = 0f
        var sharpCnt = 0
        var softCnt = 0

        for (y in 0 until h) {
            val dy = y - cy
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val d = opticalDefocus[idx]
                if (d <= 0.36f) sharpCnt++
                if (d >= 0.62f) softCnt++
                val dx = x - cx
                if (dx * dx + dy * dy <= focusRad2) {
                    focusDefSum += d
                    focusLumaSum += luma[idx]
                    focusDefCnt++
                }
            }
        }

        val focusDefocus = if (focusDefCnt > 0) focusDefSum / focusDefCnt else 0.5f
        val sharpRatio = sharpCnt.toFloat() / n.toFloat()
        val softRatio = softCnt.toFloat() / n.toFloat()

        // Costruisci la maschera foreground dal defocus relativo al punto di fuoco:
        // tutto ciò che è nitido almeno quanto il piano di fuoco -> 1.0; gli spazi più morbidi -> 0.0
        val sharpAnchor = min(0.42f, focusDefocus + 0.14f)
        val softAnchor = (sharpAnchor + 0.34f).coerceAtMost(0.86f)
        val invBand = 1f / max(0.14f, softAnchor - sharpAnchor)

        val rawFg = FloatArray(n)
        for (i in 0 until n) {
            val t = ((softAnchor - opticalDefocus[i]) * invBand).coerceIn(0f, 1f)
            rawFg[i] = t * t * (3f - 2f * t)
        }

        // Rifinitura edge-aware multi-canale colore: aggancia la maschera ai bordi esatti delle stecche/foglie!
        val refinedFg = guidedFilterMultiChannel(
            luma = luma,
            chromaRG = chromaRG,
            chromaBY = chromaBY,
            src = rawFg,
            w = w,
            h = h,
            radius = 5,
            eps = 0.0018f
        )

        var fgPx = 0
        var bgPx = 0
        var fgDefMean = 0f
        var bgDefMean = 0f
        for (i in 0 until n) {
            val v = refinedFg[i]
            if (v >= 0.52f) {
                fgPx++
                fgDefMean += opticalDefocus[i]
            } else {
                bgPx++
                bgDefMean += opticalDefocus[i]
            }
        }
        val cov = fgPx.toFloat() / n.toFloat()
        val avgFgD = if (fgPx > 0) fgDefMean / fgPx else 0.5f
        val avgBgD = if (bgPx > 0) bgDefMean / bgPx else 0.5f
        val separation = (avgBgD - avgFgD).coerceIn(0f, 1f)

        // Più sensibile sui teleobiettivi ravvicinati (es. 5x) dove la profondità di campo ottica è già evidente
        val minSep = if (zoomRatio >= 3.0f) 0.24f else 0.30f
        val focusIsSharp = focusDefocus <= 0.46f
        val balanceOk = cov in 0.10f..0.82f && sharpRatio >= 0.10f && softRatio >= 0.12f
        val usable = focusIsSharp && balanceOk && separation >= minSep
        val confidence = ((separation - 0.18f) / 0.42f).coerceIn(0f, 1f)

        return OpticalDefocusMaskResult(
            usable = usable,
            mask = refinedFg,
            opticalDefocus = opticalDefocus,
            coverage = cov,
            confidence = confidence
        )
    }

    /**
     * Verifica di sicurezza anti-errore: misura la profondità Z attorno al punto di messa a fuoco
     * per impedire matematicamente di sfocare il soggetto principale inquadrato/toccato.
     */
    fun computeFocusPlaneDepthCheck(
        depthMap: FloatArray,
        w: Int,
        h: Int,
        focusNormX: Float,
        focusNormY: Float
    ): FocusDepthCheck {
        val cx = (focusNormX * (w - 1)).roundToInt().coerceIn(2, w - 3)
        val cy = (focusNormY * (h - 1)).roundToInt().coerceIn(2, h - 3)
        val rTight = (min(w, h) * 0.06f).roundToInt().coerceAtLeast(5)
        val rWide = (min(w, h) * 0.11f).roundToInt().coerceAtLeast(9)
        val rTight2 = rTight * rTight
        val rWide2 = rWide * rWide

        var sumTight = 0f
        var cntTight = 0
        var minWide = 1f

        val y0 = (cy - rWide).coerceAtLeast(0)
        val y1 = (cy + rWide).coerceAtMost(h - 1)
        val x0 = (cx - rWide).coerceAtLeast(0)
        val x1 = (cx + rWide).coerceAtMost(w - 1)
        for (y in y0..y1) {
            val dy = y - cy
            val row = y * w
            for (x in x0..x1) {
                val dx = x - cx
                val d2 = dx * dx + dy * dy
                if (d2 <= rWide2) {
                    val z = depthMap[row + x]
                    if (z < minWide) minWide = z
                    if (d2 <= rTight2) {
                        sumTight += z
                        cntTight++
                    }
                }
            }
        }
        val avgTight = if (cntTight > 0) sumTight / cntTight else 0.5f
        return FocusDepthCheck(avgFocusZ = avgTight, minFocusZ = minWide)
    }

    /**
     * Costruisce la mappa di profondità 3D continua Z(x, y) ∈ [0..1] combinando:
     * - maschera soggetto/persona neurale o da defocus ottico
     * - mappa di defocus ottico reale (con punch-through sugli interstizi traforati a 5x!)
     * - geometria del piano d'appoggio calibrata sulla focale (più ampia e naturale a 1x grandangolo)
     * - rifinitura multi-canale colore (Luminanza + R-G + B-Y Guided Filter)
     */
    fun buildContinuous3DDepthMap(
        rawSubjectMask: FloatArray,
        luma: FloatArray,
        chromaRG: FloatArray,
        chromaBY: FloatArray,
        w: Int,
        h: Int,
        isPerson: Boolean,
        isOpticalDefocusMode: Boolean = false,
        zoomRatio: Float = 2.0f,
        focusNormX: Float,
        focusNormY: Float,
        precomputedDefocus: FloatArray? = null
    ): DepthMapResult {
        val n = w * h
        val isWide1x = zoomRatio <= 1.28f
        val isTele5x = zoomRatio >= 3.0f

        // 1. Rifinisci la maschera soggetto sui contorni colore reali (legno, vetro, capelli, abiti)
        val guidedSubject = if (isOpticalDefocusMode) {
            rawSubjectMask.copyOf()
        } else {
            guidedFilterMultiChannel(
                luma = luma,
                chromaRG = chromaRG,
                chromaBY = chromaBY,
                src = rawSubjectMask,
                w = w,
                h = h,
                radius = if (isPerson) 4 else 7,
                eps = if (isPerson) 0.0010f else 0.0022f
            )
        }
        val lowCut = when {
            isOpticalDefocusMode -> 0.16f
            isPerson -> 0.12f
            else -> 0.18f
        }
        val highCut = when {
            isOpticalDefocusMode -> 0.80f
            isPerson -> 0.78f
            else -> 0.80f
        }
        val invCut = 1f / (highCut - lowCut).coerceAtLeast(0.1f)
        for (i in 0 until n) {
            val t = ((guidedSubject[i] - lowCut) * invCut).coerceIn(0f, 1f)
            guidedSubject[i] = t * t * (3f - 2f * t)
        }

        // 2. Defocus ottico reale della lente (0 = nitido a fuoco, 1 = otticamente sfocato)
        val opticalDefocus = precomputedDefocus ?: computeOpticalDefocusMap(luma, w, h)

        // 3. Analizza geometria 3D del soggetto (y_top, y_base, x_min, x_max) e defocus medio sul piano focale
        var minY = h
        var maxY = -1
        var minX = w
        var maxX = -1
        var focalDefSum = 0f
        var focalDefCnt = 0

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val s = guidedSubject[rowOff + x]
                if (s >= 0.55f) {
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    focalDefSum += opticalDefocus[rowOff + x]
                    focalDefCnt++
                }
            }
        }
        val subjectFocalDefocus = if (focalDefCnt > 0) (focalDefSum / focalDefCnt) else 0.25f
        val hasValidBounds = (maxY > minY && maxX > minX)
        val subjH = if (hasValidBounds) (maxY - minY + 1).toFloat() else (h * 0.4f)
        val subjW = if (hasValidBounds) (maxX - minX + 1).toFloat() else (w * 0.4f)

        // A 1x grandangolo proteggiamo con più naturalezza il piano d'appoggio (cuscino/divano/pavimento vicino al soggetto)
        val baseThresholdFrac = if (isWide1x) 0.42f else 0.50f
        // Una persona tagliata dal bordo in basso non poggia su niente che si veda: accanto al busto non c'è un pavimento da tenere nitido
        val cutBelow = isPerson && hasValidBounds && maxY >= h * 0.965f
        val touchesBottomOrTable = !isOpticalDefocusMode && hasValidBounds && !cutBelow && (maxY >= (h * baseThresholdFrac))
        val contactBandY = if (hasValidBounds) {
            val bandRatio = if (isWide1x) 0.34f else 0.24f
            (maxY - subjH * bandRatio).coerceIn(h * 0.30f, h * 0.94f)
        } else {
            h * 0.75f
        }

        // 4. Distanza 2D chamfer dalla sagoma del soggetto
        val distFromSubj = FloatArray(n) { 1f }
        for (i in 0 until n) {
            if (guidedSubject[i] >= 0.55f) distFromSubj[i] = 0f
        }
        // Dietro una persona lo sfondo è lontano anche subito accanto a lei: sfocandolo un po' per volta le restava attorno un alone nitido
        val near = if (isPerson) 0.035f else if (isWide1x) 0.28f else 0.22f
        val stepOrtho = 1f / (min(w, h) * near).coerceAtLeast(10f)
        val stepDiag = stepOrtho * 1.414f
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                var d = distFromSubj[idx]
                d = min(d, distFromSubj[idx - 1] + stepOrtho)
                d = min(d, distFromSubj[idx - w] + stepOrtho)
                d = min(d, distFromSubj[idx - w - 1] + stepDiag)
                d = min(d, distFromSubj[idx - w + 1] + stepDiag)
                distFromSubj[idx] = d
            }
        }
        for (y in h - 2 downTo 1) {
            val row = y * w
            for (x in w - 2 downTo 1) {
                val idx = row + x
                var d = distFromSubj[idx]
                d = min(d, distFromSubj[idx + 1] + stepOrtho)
                d = min(d, distFromSubj[idx + w] + stepOrtho)
                d = min(d, distFromSubj[idx + w + 1] + stepDiag)
                d = min(d, distFromSubj[idx + w - 1] + stepDiag)
                distFromSubj[idx] = d
            }
        }

        // 5. Fusione 3D continua Z(x, y)
        val rawDepth = FloatArray(n)
        val focusY = (focusNormY * (h - 1)).coerceIn(0f, (h - 1).toFloat())
        val focusX = (focusNormX * (w - 1)).coerceIn(0f, (w - 1).toFloat())
        var groundProtectedPixels = 0

        for (y in 0 until h) {
            val rowOff = y * w
            val yF = y.toFloat()
            val yNorm = yF / max(1, h - 1).toFloat()

            val groundPlaneFactor = if (touchesBottomOrTable && hasValidBounds) {
                val tGround = ((yF - (contactBandY - subjH * 0.18f)) / (subjH * 0.44f).coerceAtLeast(24f))
                    .coerceIn(0f, 1f)
                tGround * tGround * (3f - 2f * tGround)
            } else {
                0f
            }

            val upperBgFactor = if (!isOpticalDefocusMode && hasValidBounds) {
                val topSplit = minY + subjH * 0.42f
                val tUpper = ((topSplit - yF) / (subjH * 0.45f).coerceAtLeast(24f)).coerceIn(0f, 1f)
                tUpper * tUpper * (3f - 2f * tUpper)
            } else {
                0f
            }

            for (x in 0 until w) {
                val idx = rowOff + x
                val s = guidedSubject[idx]
                val optDef = opticalDefocus[idx]
                val relDefocus = ((optDef - subjectFocalDefocus) / (1f - subjectFocalDefocus).coerceAtLeast(0.24f))
                    .coerceIn(0f, 1f)
                val d2d = distFromSubj[idx].coerceIn(0f, 1f)

                if (isOpticalDefocusMode) {
                    // Modalità dedicata oggetti traforati / macro 5x (stecche sedia, rami, foglie):
                    // lo sfondo che traspare tra le stecche ha defocus ottico alto -> Z sale pulito a 0.55..1.0,
                    // mentre le venature nitide del legno in primo piano restano a Z = 0.0!
                    val gapBoost = (0.48f + 0.52f * relDefocus).coerceIn(0.35f, 1f)
                    rawDepth[idx] = ((1f - s) * gapBoost).coerceIn(0f, 1f)
                    continue
                }

                // A) Profondità lato soggetto: 0.0 sul piano focale;
                //    su oggetti traforati ravvicinati (es. 5x) con interstizi otticamente molto morbidi dentro la sagoma,
                //    permette allo sfondo dietro le fessure di ricevere bokeh ottico naturale!
                val fgDepth = when {
                    isPerson -> 0f
                    isTele5x && relDefocus > 0.62f && s < 0.88f -> {
                        ((relDefocus - 0.62f) / 0.38f * 0.68f).coerceIn(0f, 0.68f)
                    }
                    relDefocus > 0.50f -> {
                        val dyF = abs(yF - focusY) / max(1f, h.toFloat())
                        val dxF = abs(x.toFloat() - focusX) / max(1f, w.toFloat())
                        val distFromTap = sqrt(dxF * dxF + dyF * dyF)
                        ((relDefocus - 0.50f) * 0.28f * (distFromTap * 2.2f).coerceIn(0f, 1f)).coerceIn(0f, 0.16f)
                    }
                    else -> 0f
                }

                // B) Profondità lato sfondo: a 1x grandangolo cresce più gradualmente vicino al soggetto (niente taglio a parete!)
                val baseNearBg = if (isPerson) 0.60f else if (isWide1x) 0.26f else 0.38f
                var bgDepth = (baseNearBg + (1f - baseNearBg) * (d2d * d2d * (3f - 2f * d2d)))
                bgDepth = if (isPerson) bgDepth * 0.78f + (0.45f + 0.55f * relDefocus) * 0.22f
                else (bgDepth * 0.58f + (0.26f + 0.74f * relDefocus) * 0.42f).coerceIn(0.16f, 1f)
                if (upperBgFactor > 0.01f) {
                    val upperFloor = if (isWide1x) 0.58f else 0.68f
                    val boostedUpper = max(bgDepth, upperFloor + (1f - upperFloor) * max(d2d, relDefocus))
                    bgDepth = bgDepth * (1f - upperBgFactor) + boostedUpper * upperBgFactor
                }

                // C) Protezione del piano d'appoggio (piastrelle attorno alle gambe a 1x, tovaglia attorno alla candela!)
                if (groundPlaneFactor > 0.02f) {
                    val sharpnessMatch = (1f - relDefocus * 1.15f).coerceIn(0f, 1f)
                    val lateralSpan = if (isWide1x) 1.25f else 0.85f
                    val lateralProximity = if (hasValidBounds) {
                        val cxSubj = (minX + maxX) * 0.5f
                        val latDist = (abs(x.toFloat() - cxSubj) / (subjW * lateralSpan).coerceAtLeast(24f)).coerceIn(0f, 2f)
                        exp((-latDist * latDist * 0.35f).toDouble()).toFloat()
                    } else {
                        0.72f
                    }
                    val maxProtect = if (isWide1x) 0.96f else 0.94f
                    val tableInFocusWeight = (groundPlaneFactor * (0.55f * sharpnessMatch + 0.45f * lateralProximity))
                        .coerceIn(0f, maxProtect)
                    if (tableInFocusWeight > 0.45f && s < 0.3f) groundProtectedPixels++
                    val tableResidualDepth = if (isWide1x) {
                        (d2d * 0.28f + relDefocus * 0.26f).coerceIn(0f, 0.52f)
                    } else {
                        (d2d * 0.42f + relDefocus * 0.35f).coerceIn(0f, 0.65f)
                    }
                    bgDepth = bgDepth * (1f - tableInFocusWeight) + tableResidualDepth * tableInFocusWeight
                }

                rawDepth[idx] = (fgDepth * s + bgDepth * (1f - s)).coerceIn(0f, 1f)
            }
        }

        // 6. Rifinitura edge-aware leggera della mappa Z sui contorni colore reali
        val refinedDepth = guidedFilterMultiChannel(
            luma = luma,
            chromaRG = chromaRG,
            chromaBY = chromaBY,
            src = rawDepth,
            w = w,
            h = h,
            radius = 5,
            eps = 0.0022f
        )

        for (i in 0 until n) {
            val s = guidedSubject[i]
            if (s >= 0.85f) {
                refinedDepth[i] = min(refinedDepth[i], rawDepth[i])
            }
        }

        val occluder = FloatArray(n) { i ->
            val zSharp = (1f - ((refinedDepth[i] - 0.06f) / 0.14f).coerceIn(0f, 1f))
            max(guidedSubject[i], zSharp * 0.85f).coerceIn(0f, 1f)
        }

        return DepthMapResult(
            depthMap = refinedDepth,
            occluderMask = occluder,
            groundPlaneProtected = groundProtectedPixels > (n * 0.02f)
        )
    }

    fun guidedFilterMultiChannel(
        luma: FloatArray,
        chromaRG: FloatArray,
        chromaBY: FloatArray,
        src: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        eps: Float
    ): FloatArray {
        val gL = guidedFilterSingle(luma, src, w, h, radius, eps)
        val gRG = guidedFilterSingle(chromaRG, src, w, h, radius, eps * 1.35f)
        val gBY = guidedFilterSingle(chromaBY, src, w, h, radius, eps * 1.35f)
        val out = FloatArray(w * h)
        for (i in out.indices) {
            out[i] = (gL[i] * 0.56f + gRG[i] * 0.24f + gBY[i] * 0.20f).coerceIn(0f, 1f)
        }
        return out
    }

    private fun guidedFilterSingle(
        guide: FloatArray,
        src: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        eps: Float
    ): FloatArray {
        val n = w * h
        val scratch = FloatArray(n)

        val meanI = guide.copyOf()
        boxFilterInPlace(meanI, scratch, w, h, radius)

        val meanP = src.copyOf()
        boxFilterInPlace(meanP, scratch, w, h, radius)

        val meanIp = FloatArray(n) { guide[it] * src[it] }
        boxFilterInPlace(meanIp, scratch, w, h, radius)

        val meanII = FloatArray(n) { guide[it] * guide[it] }
        boxFilterInPlace(meanII, scratch, w, h, radius)

        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val covIp = meanIp[i] - meanI[i] * meanP[i]
            val varI = (meanII[i] - meanI[i] * meanI[i]).coerceAtLeast(0f)
            val ai = covIp / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * meanI[i]
        }

        boxFilterInPlace(a, scratch, w, h, radius)
        boxFilterInPlace(b, scratch, w, h, radius)

        val out = FloatArray(n)
        for (i in 0 until n) {
            out[i] = (a[i] * guide[i] + b[i]).coerceIn(0f, 1f)
        }
        return out
    }

    fun boxFilterInPlace(data: FloatArray, scratch: FloatArray, w: Int, h: Int, radius: Int) {
        if (radius <= 0) return
        val invWin = 1f / (2 * radius + 1).toFloat()

        for (y in 0 until h) {
            val rowOff = y * w
            var acc = 0f
            for (dx in -radius..radius) {
                val sx = dx.coerceIn(0, w - 1)
                acc += data[rowOff + sx]
            }
            scratch[rowOff] = acc * invWin
            for (x in 1 until w) {
                val addX = (x + radius).coerceAtMost(w - 1)
                val remX = (x - radius - 1).coerceAtLeast(0)
                acc += data[rowOff + addX] - data[rowOff + remX]
                scratch[rowOff + x] = acc * invWin
            }
        }

        for (x in 0 until w) {
            var acc = 0f
            for (dy in -radius..radius) {
                val sy = dy.coerceIn(0, h - 1)
                acc += scratch[sy * w + x]
            }
            data[x] = acc * invWin
            for (y in 1 until h) {
                val addY = (y + radius).coerceAtMost(h - 1)
                val remY = (y - radius - 1).coerceAtLeast(0)
                acc += scratch[addY * w + x] - scratch[remY * w + x]
                data[y * w + x] = acc * invWin
            }
        }
    }
}
