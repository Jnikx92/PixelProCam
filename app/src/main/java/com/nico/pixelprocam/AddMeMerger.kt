package com.nico.pixelprocam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Motore computazionale "Aggiungimi" (stile Pixel Camera):
 * 1. Decodifica & orienta entrambi gli scatti via EXIF
 * 2. Auto-allineamento piramidale robusto (compensa piccoli movimenti del 2° fotografo)
 * 3. Rilevamento automatico lato soggetto (in modalità Auto)
 * 4. Bilanciamento luce/colore sullo sfondo comune
 * 5. Ricerca cucitura ottimale a errore minimo (Dynamic Programming min-cut) + feathering coseno largo
 */
object AddMeMerger {

    enum class MergeSide { AUTO, SECOND_ON_LEFT, SECOND_ON_RIGHT }

    data class MergeResult(
        val success: Boolean,
        val savedUri: Uri? = null,
        val shiftDx: Int = 0,
        val shiftDy: Int = 0,
        val resolvedSecondOnLeft: Boolean = false,
        val errorMessage: String? = null
    )

    fun mergeAndSave(
        context: Context,
        shot1File: File,
        shot2File: File,
        side: MergeSide,
        splitFraction: Float,
        extraDigitalCrop: Float,
        styleMatrix: ColorMatrix?
    ): MergeResult {
        var bmp1: Bitmap? = null
        var bmp2: Bitmap? = null
        var alignedBmp2: Bitmap? = null
        var merged: Bitmap? = null
        try {
            val savedExif = readExifTags(shot1File)

            bmp1 = decodeOrientedAndCropped(shot1File, extraDigitalCrop)
                ?: return MergeResult(false, errorMessage = "Impossibile leggere il 1° scatto")
            bmp2 = decodeOrientedAndCropped(shot2File, extraDigitalCrop)
                ?: return MergeResult(false, errorMessage = "Impossibile leggere il 2° scatto")

            // Garantisce identiche dimensioni tra i due scatti
            val w = bmp1.width
            val h = bmp1.height
            if (bmp2.width != w || bmp2.height != h) {
                val scaled2 = Bitmap.createScaledBitmap(bmp2, w, h, true)
                if (scaled2 !== bmp2) bmp2.recycle()
                bmp2 = scaled2
            }

            // Limita la dimensione di lavoro solo se > 4200px sul lato lungo per evitare OOM su 50 MP
            val maxDim = max(w, h)
            if (maxDim > 4200) {
                val ratio = 4200f / maxDim
                val tw = (w * ratio).roundToInt().coerceAtLeast(64)
                val th = (h * ratio).roundToInt().coerceAtLeast(64)
                val s1 = Bitmap.createScaledBitmap(bmp1, tw, th, true)
                if (s1 !== bmp1) bmp1.recycle()
                bmp1 = s1
                val s2 = Bitmap.createScaledBitmap(bmp2, tw, th, true)
                if (s2 !== bmp2) bmp2.recycle()
                bmp2 = s2
            }

            val workW = bmp1.width
            val workH = bmp1.height

            // 1. Allineamento piramidale multi-scala (trova traslazione ottimale dx, dy di bmp2 su bmp1)
            val (dx, dy) = estimateTranslationPyramid(bmp1, bmp2)

            // 2. Crea bmp2 allineato su bmp1 (riempiendo eventuali bordi scoperti con bmp1)
            alignedBmp2 = Bitmap.createBitmap(workW, workH, Bitmap.Config.ARGB_8888)
            val alignCanvas = Canvas(alignedBmp2)
            alignCanvas.drawBitmap(bmp1, 0f, 0f, null)
            alignCanvas.drawBitmap(bmp2, dx.toFloat(), dy.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
            bmp2.recycle()
            bmp2 = null

            // 3. Risolvi il lato su cui entra il 2° scatto (Auto o manuale)
            val clampedSplit = splitFraction.coerceIn(0.22f, 0.78f)
            val secondOnLeft = when (side) {
                MergeSide.SECOND_ON_LEFT -> true
                MergeSide.SECOND_ON_RIGHT -> false
                MergeSide.AUTO -> detectSecondSubjectOnLeft(bmp1, alignedBmp2, clampedSplit)
            }

            // 4. Calcola compensazione esposizione/colore sullo sfondo statico vicino alla zona di fusione
            val gains = estimateColorGains(bmp1, alignedBmp2, clampedSplit)

            // 5. Trova la cucitura ottimale a errore minimo (DP seam) attorno a splitFraction
            val fullSeamX = computeOptimalSeamX(bmp1, alignedBmp2, clampedSplit, workW, workH)

            // 6. Fusione riga per riga con gradiente coseno morbido (evita picchi di RAM usando 1 riga per volta)
            merged = blendWithOptimalSeam(
                bmp1 = bmp1,
                bmp2 = alignedBmp2,
                seamX = fullSeamX,
                secondOnLeft = secondOnLeft,
                gainR = gains[0],
                gainG = gains[1],
                gainB = gains[2],
                styleMatrix = styleMatrix
            )

            bmp1.recycle()
            bmp1 = null
            alignedBmp2.recycle()
            alignedBmp2 = null

            // 7. Salva in MediaStore (DCIM/GcamPro) e ripristina i metadati EXIF
            val savedUri = saveBitmapToGallery(context, merged, savedExif)
                ?: return MergeResult(false, errorMessage = "Salvataggio in galleria fallito")

            return MergeResult(
                success = true,
                savedUri = savedUri,
                shiftDx = dx,
                shiftDy = dy,
                resolvedSecondOnLeft = secondOnLeft
            )
        } catch (e: Throwable) {
            return MergeResult(false, errorMessage = e.message ?: "Errore fusione")
        } finally {
            try { bmp1?.recycle() } catch (_: Exception) {}
            try { bmp2?.recycle() } catch (_: Exception) {}
            try { alignedBmp2?.recycle() } catch (_: Exception) {}
            try { merged?.recycle() } catch (_: Exception) {}
        }
    }

    private fun decodeOrientedAndCropped(file: File, extraDigitalCrop: Float): Bitmap? {
        val rotation = try {
            val exif = ExifInterface(file.absolutePath)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (_: Exception) {
            0f
        }

        val raw = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        var working = if (rotation != 0f) {
            val m = Matrix().apply { postRotate(rotation) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { raw.recycle() }
        } else {
            raw
        }

        if (extraDigitalCrop > 1.03f) {
            val cropW = (working.width / extraDigitalCrop).roundToInt().coerceIn(64, working.width)
            val cropH = (working.height / extraDigitalCrop).roundToInt().coerceIn(64, working.height)
            val left = ((working.width - cropW) / 2).coerceAtLeast(0)
            val top = ((working.height - cropH) / 2).coerceAtLeast(0)
            val cropped = Bitmap.createBitmap(working, left, top, cropW, cropH)
            working.recycle()
            val targetW = max(cropW, 1440)
            val targetH = (targetW.toFloat() * cropH / cropW).roundToInt().coerceAtLeast(cropH)
            val upscaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
            if (upscaled !== cropped) cropped.recycle()
            working = upscaled
        }
        return working
    }

    private fun toLumaArray(bmp: Bitmap, targetLongSide: Int): Triple<Int, Int, IntArray> {
        val scale = targetLongSide.toFloat() / max(bmp.width, bmp.height).coerceAtLeast(1)
        val sw = (bmp.width * scale).roundToInt().coerceAtLeast(16)
        val sh = (bmp.height * scale).roundToInt().coerceAtLeast(16)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        if (small !== bmp) small.recycle()
        val luma = IntArray(sw * sh)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = (r * 77 + g * 150 + b * 29) shr 8
        }
        return Triple(sw, sh, luma)
    }

    /**
     * Allineamento piramidale robusto con errore troncato (Huber/clamped SAD):
     * ignora i pixel dove è comparsa la nuova persona e aggancia lo sfondo statico.
     */
    private fun estimateTranslationPyramid(bmp1: Bitmap, bmp2: Bitmap): Pair<Int, Int> {
        val fullLong = max(bmp1.width, bmp1.height).toFloat()

        // Livello 1: ricerca ampia a 160px (±10% della dimensione)
        val (w1, h1, l1a) = toLumaArray(bmp1, 160)
        val (_, _, l1b) = toLumaArray(bmp2, 160)
        val maxShift1 = (min(w1, h1) * 0.10f).roundToInt().coerceIn(4, 16)
        val (dx1, dy1) = searchBestShift(l1a, l1b, w1, h1, 0, 0, maxShift1, step = 2)
        val (dx1f, dy1f) = searchBestShift(l1a, l1b, w1, h1, dx1, dy1, 2, step = 1)

        // Livello 2: rifinitura a 480px
        val (w2, h2, l2a) = toLumaArray(bmp1, 480)
        val (_, _, l2b) = toLumaArray(bmp2, 480)
        val scale12 = w2.toFloat() / w1.toFloat()
        val guessDx2 = (dx1f * scale12).roundToInt()
        val guessDy2 = (dy1f * scale12).roundToInt()
        val (dx2, dy2) = searchBestShift(l2a, l2b, w2, h2, guessDx2, guessDy2, 4, step = 1)

        // Scala alla risoluzione piena e verifica che lo shift sia ragionevole
        val toFull = fullLong / max(w2, h2).toFloat()
        val fullDx = (dx2 * toFull).roundToInt().coerceIn(-(bmp1.width / 8), bmp1.width / 8)
        val fullDy = (dy2 * toFull).roundToInt().coerceIn(-(bmp1.height / 8), bmp1.height / 8)
        return Pair(fullDx, fullDy)
    }

    private fun searchBestShift(
        luma1: IntArray,
        luma2: IntArray,
        w: Int,
        h: Int,
        centerDx: Int,
        centerDy: Int,
        radius: Int,
        step: Int
    ): Pair<Int, Int> {
        var bestDx = centerDx
        var bestDy = centerDy
        var bestScore = Long.MAX_VALUE

        val marginX = max(8, (w * 0.12f).roundToInt())
        val marginY = max(8, (h * 0.12f).roundToInt())
        val sampleStride = max(1, min(w, h) / 72)
        val robustCap = 32 // Clamping robusto: ignora grandi differenze dovute a persone nuove

        var dy = centerDy - radius
        while (dy <= centerDy + radius) {
            var dx = centerDx - radius
            while (dx <= centerDx + radius) {
                var sum = 0L
                var count = 0
                var y = marginY
                while (y < h - marginY) {
                    val y2 = y - dy
                    if (y2 in 0 until h) {
                        val row1 = y * w
                        val row2 = y2 * w
                        var x = marginX
                        while (x < w - marginX) {
                            val x2 = x - dx
                            if (x2 in 0 until w) {
                                val diff = abs(luma1[row1 + x] - luma2[row2 + x2])
                                sum += min(diff, robustCap)
                                count++
                            }
                            x += sampleStride
                        }
                    }
                    y += sampleStride
                }
                if (count > 32) {
                    // Normalizza per numero campioni + lieve regolarizzazione verso (0,0) in caso di parità
                    val avg = (sum * 1000L) / count + (abs(dx) + abs(dy)) * 2L
                    if (avg < bestScore) {
                        bestScore = avg
                        bestDx = dx
                        bestDy = dy
                    }
                }
                dx += step
            }
            dy += step
        }
        return Pair(bestDx, bestDy)
    }

    private fun detectSecondSubjectOnLeft(bmp1: Bitmap, alignedBmp2: Bitmap, splitFraction: Float): Boolean {
        val (w, h, l1) = toLumaArray(bmp1, 240)
        val (_, _, l2) = toLumaArray(alignedBmp2, 240)
        val splitX = (w * splitFraction).roundToInt().coerceIn(1, w - 1)
        val marginY = (h * 0.10f).roundToInt()
        val marginX = (w * 0.06f).roundToInt()

        var leftDiffSum = 0L
        var leftCount = 0
        var rightDiffSum = 0L
        var rightCount = 0

        for (y in marginY until (h - marginY)) {
            val row = y * w
            for (x in marginX until (w - marginX)) {
                val d = abs(l1[row + x] - l2[row + x])
                val energy = if (d > 16) d - 16 else 0
                if (x < splitX) {
                    leftDiffSum += energy
                    leftCount++
                } else {
                    rightDiffSum += energy
                    rightCount++
                }
            }
        }
        val leftMean = if (leftCount > 0) leftDiffSum.toDouble() / leftCount else 0.0
        val rightMean = if (rightCount > 0) rightDiffSum.toDouble() / rightCount else 0.0
        return leftMean > rightMean
    }

    private fun estimateColorGains(bmp1: Bitmap, alignedBmp2: Bitmap, splitFraction: Float): FloatArray {
        val sw = 200
        val sh = (sw.toFloat() * bmp1.height / bmp1.width.coerceAtLeast(1)).roundToInt().coerceAtLeast(32)
        val s1 = Bitmap.createScaledBitmap(bmp1, sw, sh, true)
        val s2 = Bitmap.createScaledBitmap(alignedBmp2, sw, sh, true)
        val p1 = IntArray(sw * sh)
        val p2 = IntArray(sw * sh)
        s1.getPixels(p1, 0, sw, 0, 0, sw, sh)
        s2.getPixels(p2, 0, sw, 0, 0, sw, sh)
        if (s1 !== bmp1) s1.recycle()
        if (s2 !== alignedBmp2) s2.recycle()

        val center = (sw * splitFraction).roundToInt()
        val band = max(12, (sw * 0.16f).roundToInt())
        val xStart = (center - band).coerceIn(4, sw - 5)
        val xEnd = (center + band).coerceIn(xStart + 1, sw - 4)

        var r1Sum = 0.0
        var g1Sum = 0.0
        var b1Sum = 0.0
        var r2Sum = 0.0
        var g2Sum = 0.0
        var b2Sum = 0.0
        var count = 0

        for (y in 4 until (sh - 4)) {
            val row = y * sw
            for (x in xStart until xEnd) {
                val c1 = p1[row + x]
                val c2 = p2[row + x]
                val r1 = (c1 shr 16) and 0xFF
                val g1 = (c1 shr 8) and 0xFF
                val b1 = c1 and 0xFF
                val r2 = (c2 shr 16) and 0xFF
                val g2 = (c2 shr 8) and 0xFF
                val b2 = c2 and 0xFF
                // Usa solo pixel di sfondo simile (scarta soggetti nuovi o zone bruciate)
                val diff = abs(r1 - r2) + abs(g1 - g2) + abs(b1 - b2)
                if (diff < 65 && r2 in 18..242 && g2 in 18..242 && b2 in 18..242) {
                    r1Sum += r1
                    g1Sum += g1
                    b1Sum += b1
                    r2Sum += r2
                    g2Sum += g2
                    b2Sum += b2
                    count++
                }
            }
        }

        if (count < 40) return floatArrayOf(1f, 1f, 1f)
        val gainR = (r1Sum / max(1.0, r2Sum)).toFloat().coerceIn(0.86f, 1.16f)
        val gainG = (g1Sum / max(1.0, g2Sum)).toFloat().coerceIn(0.86f, 1.16f)
        val gainB = (b1Sum / max(1.0, b2Sum)).toFloat().coerceIn(0.86f, 1.16f)
        return floatArrayOf(gainR, gainG, gainB)
    }

    /**
     * Ricerca cucitura ottimale (Dynamic Programming min-cut) in una fascia ±13% attorno a splitFraction:
     * aggira automaticamente braccia, teste o oggetti e attraversa solo lo sfondo comune.
     */
    private fun computeOptimalSeamX(
        bmp1: Bitmap,
        alignedBmp2: Bitmap,
        splitFraction: Float,
        fullW: Int,
        fullH: Int
    ): IntArray {
        val sw = 280
        val sh = (sw.toFloat() * fullH / fullW.coerceAtLeast(1)).roundToInt().coerceAtLeast(48)
        val s1 = Bitmap.createScaledBitmap(bmp1, sw, sh, true)
        val s2 = Bitmap.createScaledBitmap(alignedBmp2, sw, sh, true)
        val p1 = IntArray(sw * sh)
        val p2 = IntArray(sw * sh)
        s1.getPixels(p1, 0, sw, 0, 0, sw, sh)
        s2.getPixels(p2, 0, sw, 0, 0, sw, sh)
        if (s1 !== bmp1) s1.recycle()
        if (s2 !== alignedBmp2) s2.recycle()

        val centerX = (sw * splitFraction).roundToInt().coerceIn(10, sw - 11)
        val halfBand = max(12, (sw * 0.13f).roundToInt())
        val minX = (centerX - halfBand).coerceIn(6, sw - 7)
        val maxX = (centerX + halfBand).coerceIn(minX + 2, sw - 6)
        val bandW = maxX - minX + 1

        val dp = FloatArray(bandW)
        val nextDp = FloatArray(bandW)
        val back = ByteArray(sh * bandW)

        fun pixelError(rowIdx: Int, x: Int): Float {
            val c1 = p1[rowIdx + x]
            val c2 = p2[rowIdx + x]
            val dr = abs(((c1 shr 16) and 0xFF) - ((c2 shr 16) and 0xFF))
            val dg = abs(((c1 shr 8) and 0xFF) - ((c2 shr 8) and 0xFF))
            val db = abs((c1 and 0xFF) - (c2 and 0xFF))
            val distPenalty = abs(x - centerX) * 0.45f
            return (dr + dg + db).toFloat() + distPenalty
        }

        // Riga 0
        for (i in 0 until bandW) {
            dp[i] = pixelError(0, minX + i)
        }

        // Programmazione dinamica dall'alto verso il basso
        for (y in 1 until sh) {
            val rowIdx = y * sw
            val backRow = y * bandW
            for (i in 0 until bandW) {
                var bestPrev = dp[i]
                var bestDir = 0
                if (i > 0 && dp[i - 1] + 6f < bestPrev) {
                    bestPrev = dp[i - 1] + 6f
                    bestDir = -1
                }
                if (i + 1 < bandW && dp[i + 1] + 6f < bestPrev) {
                    bestPrev = dp[i + 1] + 6f
                    bestDir = 1
                }
                nextDp[i] = bestPrev + pixelError(rowIdx, minX + i)
                back[backRow + i] = bestDir.toByte()
            }
            System.arraycopy(nextDp, 0, dp, 0, bandW)
        }

        // Backtrack del percorso minimo
        var bestEnd = 0
        var minCost = dp[0]
        for (i in 1 until bandW) {
            if (dp[i] < minCost) {
                minCost = dp[i]
                bestEnd = i
            }
        }
        val smallSeam = FloatArray(sh)
        var cur = bestEnd
        for (y in (sh - 1) downTo 0) {
            smallSeam[y] = (minX + cur).toFloat()
            if (y > 0) {
                cur = (cur + back[y * bandW + cur].toInt()).coerceIn(0, bandW - 1)
            }
        }

        // Smoothing 1D della curva per rendere la cucitura perfettamente organica
        val smoothSeam = FloatArray(sh)
        val smoothR = 6
        for (y in 0 until sh) {
            var sum = 0f
            var cnt = 0
            for (k in -smoothR..smoothR) {
                val yy = (y + k).coerceIn(0, sh - 1)
                sum += smallSeam[yy]
                cnt++
            }
            smoothSeam[y] = sum / cnt
        }

        // Upsampling alla risoluzione verticale piena
        val fullSeam = IntArray(fullH)
        val scaleX = fullW.toFloat() / sw.toFloat()
        val scaleY = (sh - 1).toFloat() / max(1, fullH - 1).toFloat()
        for (y in 0 until fullH) {
            val fy = y * scaleY
            val y0 = fy.toInt().coerceIn(0, sh - 1)
            val y1 = min(sh - 1, y0 + 1)
            val frac = fy - y0
            val sx = smoothSeam[y0] * (1f - frac) + smoothSeam[y1] * frac
            fullSeam[y] = (sx * scaleX).roundToInt().coerceIn(0, fullW - 1)
        }
        return fullSeam
    }

    private fun blendWithOptimalSeam(
        bmp1: Bitmap,
        bmp2: Bitmap,
        seamX: IntArray,
        secondOnLeft: Boolean,
        gainR: Float,
        gainG: Float,
        gainB: Float,
        styleMatrix: ColorMatrix?
    ): Bitmap {
        val w = bmp1.width
        val h = bmp1.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        val row1 = IntArray(w)
        val row2 = IntArray(w)
        val rowOut = IntArray(w)

        // Fascia di sfumatura morbida (~4.5% della larghezza) con curva coseno
        val featherHalf = max(18, (w * 0.024f).roundToInt())
        val featherSpan = (featherHalf * 2).toFloat()

        // Pre-calcola LUT colore per bmp2 (velocissimo su 12+ MP)
        val lutR = IntArray(256) { (it * gainR).roundToInt().coerceIn(0, 255) }
        val lutG = IntArray(256) { (it * gainG).roundToInt().coerceIn(0, 255) }
        val lutB = IntArray(256) { (it * gainB).roundToInt().coerceIn(0, 255) }

        for (y in 0 until h) {
            bmp1.getPixels(row1, 0, w, 0, y, w, 1)
            bmp2.getPixels(row2, 0, w, 0, y, w, 1)
            val sx = seamX[y]
            val blendStart = sx - featherHalf
            val blendEnd = sx + featherHalf

            for (x in 0 until w) {
                val c1 = row1[x]
                val c2 = row2[x]
                val r2 = lutR[(c2 shr 16) and 0xFF]
                val g2 = lutG[(c2 shr 8) and 0xFF]
                val b2 = lutB[c2 and 0xFF]
                val c2Adj = (0xFF shl 24) or (r2 shl 16) or (g2 shl 8) or b2

                if (x <= blendStart) {
                    rowOut[x] = if (secondOnLeft) c2Adj else c1
                } else if (x >= blendEnd) {
                    rowOut[x] = if (secondOnLeft) c1 else c2Adj
                } else {
                    val t = (x - blendStart) / featherSpan
                    val smooth = (0.5 * (1.0 - cos(PI * t))).toFloat()
                    // weight2 = peso di bmp2
                    val w2 = if (secondOnLeft) (1f - smooth) else smooth
                    val w1 = 1f - w2
                    val r1 = (c1 shr 16) and 0xFF
                    val g1 = (c1 shr 8) and 0xFF
                    val b1 = c1 and 0xFF
                    val r = (r1 * w1 + r2 * w2).roundToInt().coerceIn(0, 255)
                    val g = (g1 * w1 + g2 * w2).roundToInt().coerceIn(0, 255)
                    val b = (b1 * w1 + b2 * w2).roundToInt().coerceIn(0, 255)
                    rowOut[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            out.setPixels(rowOut, 0, w, 0, y, w, 1)
        }

        if (styleMatrix != null) {
            val styled = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(styled)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(styleMatrix)
            }
            canvas.drawBitmap(out, 0f, 0f, paint)
            out.recycle()
            return styled
        }
        return out
    }

    private fun readExifTags(file: File): Map<String, String> {
        val tags = arrayOf(
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF
        )
        val out = mutableMapOf<String, String>()
        try {
            val exif = ExifInterface(file.absolutePath)
            for (tag in tags) {
                exif.getAttribute(tag)?.let { out[tag] = it }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun saveBitmapToGallery(
        context: Context,
        bmp: Bitmap,
        savedExif: Map<String, String>
    ): Uri? {
        val fileName = "GCAMPRO_ADDME_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 97, out)
        }
        try {
            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val outExif = ExifInterface(pfd.fileDescriptor)
                for ((k, v) in savedExif) {
                    outExif.setAttribute(k, v)
                }
                outExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                outExif.saveAttributes()
            }
        } catch (_: Exception) {
        }
        return uri
    }
}
