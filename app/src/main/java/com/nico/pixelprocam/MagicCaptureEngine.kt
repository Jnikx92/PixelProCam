package com.nico.pixelprocam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Motore on-device Magic Capture (stile Pixel 11 / 11 Pro / 11 Pro XL):
 * - Analisi in tempo reale di nitidezza (gradiente Laplaciano), bilanciamento esposizione,
 *   picco di azione/movimento, novita rispetto agli scatti gia salvati e stabilita giroscopica.
 * - Modifica automatica (Auto Edit): migliora nitidezza, contrasto dinamico e brillantezza colore.
 * - Estrattore fotogrammi HD dal video registrato (fallback garantito + Selettore Fotogrammi HD).
 */
class MagicCaptureEngine {

    data class FrameDecision(
        val shouldCapture: Boolean,
        val score: Float,
        val sharpness: Float,
        val novelty: Float
    )

    data class ExtractedStill(
        val uri: Uri,
        val timeMs: Long
    )

    private var prevLuma: IntArray? = null
    private val capturedThumbLumas = mutableListOf<IntArray>()
    private var lastCaptureTimeMs: Long = 0L
    private var sessionStartMs: Long = 0L

    fun resetSession() {
        prevLuma = null
        capturedThumbLumas.clear()
        lastCaptureTimeMs = 0L
        sessionStartMs = System.currentTimeMillis()
    }

    /**
     * Valuta un frame live dal mirino durante la registrazione Magic Capture.
     * @param maxShots Numero massimo di scatti AI automatici nella sessione
     * @param minIntervalMs Intervallo minimo tra due scatti automatici
     */
    fun evaluateLiveFrame(
        bmp: Bitmap,
        gyroAngVelDegPerSec: Float,
        maxShots: Int,
        minIntervalMs: Long = 2300L
    ): FrameDecision {
        if (maxShots <= 0 || capturedThumbLumas.size >= maxShots) {
            return FrameDecision(false, 0f, 0f, 0f)
        }
        val now = System.currentTimeMillis()
        val elapsedSinceStart = now - sessionStartMs
        val elapsedSinceLast = now - lastCaptureTimeMs

        val (w, h, luma) = toSmallLuma(bmp, 96, 72)
        val sharpness = computeSharpness(luma, w, h)
        val exposure = computeExposureBalance(luma)
        val motion = prevLuma?.let { computeMeanDiff(luma, it) } ?: 0f
        prevLuma = luma

        val novelty = if (capturedThumbLumas.isEmpty()) {
            42f
        } else {
            capturedThumbLumas.minOf { computeMeanDiff(luma, it) }
        }

        // Evita di scattare mentre lo smartphone ruota velocemente (sfocatura da mosso)
        val isSteady = gyroAngVelDegPerSec < 16f
        val score = (sharpness * 1.45f) + (exposure * 18f) + min(motion, 24f) * 0.7f + min(novelty, 35f) * 0.5f

        val readyByTime = if (capturedThumbLumas.isEmpty()) {
            elapsedSinceStart >= 1100L
        } else {
            elapsedSinceLast >= minIntervalMs
        }

        val noveltyThreshold = if (capturedThumbLumas.isEmpty()) 0f else 11.5f
        val isPeakAction = motion in 3.5f..26f && sharpness >= 8.0f
        val isCleanStill = sharpness >= 9.5f && exposure >= 0.45f
        val longWaitFallback = capturedThumbLumas.isEmpty() && elapsedSinceStart >= 2800L && sharpness >= 4.5f

        val shouldCapture = readyByTime && isSteady &&
            (novelty >= noveltyThreshold || longWaitFallback) &&
            (isPeakAction || isCleanStill || longWaitFallback)

        if (shouldCapture) {
            lastCaptureTimeMs = now
            capturedThumbLumas.add(luma.copyOf())
        }

        return FrameDecision(shouldCapture, score, sharpness, novelty)
    }

    fun registerManualCapture(bmp: Bitmap?) {
        lastCaptureTimeMs = System.currentTimeMillis()
        if (bmp != null) {
            val (_, _, luma) = toSmallLuma(bmp, 96, 72)
            capturedThumbLumas.add(luma)
        }
    }

    companion object {
        private fun toSmallLuma(bmp: Bitmap, targetW: Int, targetH: Int): Triple<Int, Int, IntArray> {
            val scaled = Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
            val pix = IntArray(targetW * targetH)
            scaled.getPixels(pix, 0, targetW, 0, 0, targetW, targetH)
            if (scaled !== bmp) scaled.recycle()
            val luma = IntArray(pix.size)
            for (i in pix.indices) {
                val c = pix[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                luma[i] = (r * 77 + g * 150 + b * 29) shr 8
            }
            return Triple(targetW, targetH, luma)
        }

        private fun computeSharpness(luma: IntArray, w: Int, h: Int): Float {
            var sum = 0L
            var cnt = 0
            for (y in 1 until (h - 1)) {
                val row = y * w
                for (x in 1 until (w - 1)) {
                    val c = luma[row + x]
                    val lap = abs(4 * c - luma[row + x - 1] - luma[row + x + 1] - luma[row - w + x] - luma[row + w + x])
                    sum += lap
                    cnt++
                }
            }
            return if (cnt > 0) sum.toFloat() / cnt.toFloat() else 0f
        }

        private fun computeExposureBalance(luma: IntArray): Float {
            if (luma.isEmpty()) return 0f
            var meanSum = 0L
            var clipped = 0
            for (v in luma) {
                meanSum += v
                if (v < 10 || v > 246) clipped++
            }
            val mean = meanSum.toFloat() / luma.size.toFloat()
            val centerScore = 1f - (abs(mean - 124f) / 124f).coerceIn(0f, 1f)
            val clipPenalty = (clipped.toFloat() / luma.size.toFloat()).coerceIn(0f, 1f)
            return (centerScore * (1f - clipPenalty * 0.8f)).coerceIn(0f, 1f)
        }

        private fun computeMeanDiff(a: IntArray, b: IntArray): Float {
            val n = min(a.size, b.size)
            if (n == 0) return 0f
            var sum = 0L
            for (i in 0 until n) {
                sum += abs(a[i] - b[i])
            }
            return sum.toFloat() / n.toFloat()
        }

        /**
         * Modifica automatica Magic Capture (Auto Edit):
         * - Bilancia contrasto dinamico e brillantezza colore (look Pixel HDR+)
         * - Applica un leggero unsharp-mask nitido per ridurre il micro-mosso dei frame in movimento
         */
        fun applyAutoEdit(src: Bitmap, extraStyleMatrix: ColorMatrix? = null): Bitmap {
            val w = src.width
            val h = src.height
            val base = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(base)

            val cm = ColorMatrix()
            val sat = ColorMatrix().apply { setSaturation(1.14f) }
            cm.postConcat(sat)

            val contrast = 1.09f
            val lift = 5.5f
            val translate = (1f - contrast) * 128f + lift
            val tone = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(tone)

            if (extraStyleMatrix != null) {
                cm.postConcat(extraStyleMatrix)
            }

            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(cm)
            }
            canvas.drawBitmap(src, 0f, 0f, paint)

            // Nitidezza adattiva leggera (unsharp mask veloce riga-per-riga solo se <= 14 MP per restare istantaneo)
            if (w.toLong() * h.toLong() <= 14_500_000L && w >= 64 && h >= 64) {
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val rowPrev = IntArray(w)
                val rowCurr = IntArray(w)
                val rowNext = IntArray(w)
                val rowOut = IntArray(w)

                base.getPixels(rowPrev, 0, w, 0, 0, w, 1)
                out.setPixels(rowPrev, 0, w, 0, 0, w, 1)

                for (y in 1 until (h - 1)) {
                    base.getPixels(rowCurr, 0, w, 0, y, w, 1)
                    base.getPixels(rowNext, 0, w, 0, y + 1, w, 1)
                    rowOut[0] = rowCurr[0]
                    rowOut[w - 1] = rowCurr[w - 1]
                    for (x in 1 until (w - 1)) {
                        val c = rowCurr[x]
                        val cr = (c shr 16) and 0xFF
                        val cg = (c shr 8) and 0xFF
                        val cb = c and 0xFF

                        val n1 = rowPrev[x]
                        val n2 = rowNext[x]
                        val n3 = rowCurr[x - 1]
                        val n4 = rowCurr[x + 1]

                        val avgR = (((n1 shr 16) and 0xFF) + ((n2 shr 16) and 0xFF) + ((n3 shr 16) and 0xFF) + ((n4 shr 16) and 0xFF)) shr 2
                        val avgG = (((n1 shr 8) and 0xFF) + ((n2 shr 8) and 0xFF) + ((n3 shr 8) and 0xFF) + ((n4 shr 8) and 0xFF)) shr 2
                        val avgB = ((n1 and 0xFF) + (n2 and 0xFF) + (n3 and 0xFF) + (n4 and 0xFF)) shr 2

                        // Amount ~0.35: nitido senza introdurre aloni o rumore
                        val nr = (cr + ((cr - avgR) * 90 shr 8)).coerceIn(0, 255)
                        val ng = (cg + ((cg - avgG) * 90 shr 8)).coerceIn(0, 255)
                        val nb = (cb + ((cb - avgB) * 90 shr 8)).coerceIn(0, 255)
                        rowOut[x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                    out.setPixels(rowOut, 0, w, 0, y, w, 1)
                    System.arraycopy(rowCurr, 0, rowPrev, 0, w)
                }
                base.getPixels(rowNext, 0, w, 0, h - 1, w, 1)
                out.setPixels(rowNext, 0, w, 0, h - 1, w, 1)
                base.recycle()
                return out
            }
            return base
        }

        fun extractBestStillsFromVideo(
            context: Context,
            videoUri: Uri,
            maxCount: Int,
            autoEdit: Boolean,
            styleMatrix: ColorMatrix?
        ): List<ExtractedStill> {
            if (maxCount <= 0) return emptyList()
            val retriever = MediaMetadataRetriever()
            val saved = mutableListOf<ExtractedStill>()
            try {
                retriever.setDataSource(context, videoUri)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                if (durationMs < 300L) return emptyList()

                val sampleCount = max(maxCount * 3, 6).coerceAtMost(14)
                val stepMs = durationMs / (sampleCount + 1)

                data class Candidate(val timeMs: Long, val score: Float, val luma: IntArray)
                val candidates = mutableListOf<Candidate>()

                for (i in 1..sampleCount) {
                    val tMs = (i * stepMs).coerceIn(150L, max(150L, durationMs - 150L))
                    val frame = retriever.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: continue
                    val (w, h, luma) = toSmallLuma(frame, 96, 72)
                    val score = computeSharpness(luma, w, h) * 1.4f + computeExposureBalance(luma) * 20f
                    candidates.add(Candidate(tMs, score, luma))
                    frame.recycle()
                }

                val picked = mutableListOf<Candidate>()
                for (cand in candidates.sortedByDescending { it.score }) {
                    if (picked.size >= maxCount) break
                    val distinctEnough = picked.all { prev ->
                        abs(cand.timeMs - prev.timeMs) >= 900L && computeMeanDiff(cand.luma, prev.luma) >= 8.5f
                    }
                    if (distinctEnough || picked.isEmpty()) {
                        picked.add(cand)
                    }
                }

                for (cand in picked.sortedBy { it.timeMs }) {
                    val uri = extractAndSaveFrameAtUs(
                        context = context,
                        videoUri = videoUri,
                        timeUs = cand.timeMs * 1000L,
                        autoEdit = autoEdit,
                        styleMatrix = styleMatrix,
                        retrieverOverride = retriever
                    )
                    if (uri != null) {
                        saved.add(ExtractedStill(uri, cand.timeMs))
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }
            return saved
        }

        fun extractAndSaveFrameAtUs(
            context: Context,
            videoUri: Uri,
            timeUs: Long,
            autoEdit: Boolean,
            styleMatrix: ColorMatrix?,
            retrieverOverride: MediaMetadataRetriever? = null
        ): Uri? {
            val ownRetriever = retrieverOverride == null
            val retriever = retrieverOverride ?: MediaMetadataRetriever()
            try {
                if (ownRetriever) {
                    retriever.setDataSource(context, videoUri)
                }
                val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return null

                val processed = when {
                    autoEdit -> applyAutoEdit(raw, styleMatrix).also { raw.recycle() }
                    styleMatrix != null -> {
                        val out = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888)
                        val c = Canvas(out)
                        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                            colorFilter = ColorMatrixColorFilter(styleMatrix)
                        }
                        c.drawBitmap(raw, 0f, 0f, p)
                        raw.recycle()
                        out
                    }
                    else -> raw
                }

                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "GCAMPRO_MAGIC_${stamp}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/GcamPro")
                    }
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        processed.compress(Bitmap.CompressFormat.JPEG, 96, out)
                    }
                }
                processed.recycle()
                return uri
            } catch (_: Exception) {
                return null
            } finally {
                if (ownRetriever) {
                    try { retriever.release() } catch (_: Exception) {}
                }
            }
        }
    }
}
