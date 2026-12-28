package com.nico.pixelprocam

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Fusione multi-scatto: allinea più foto della stessa scena e ne fa la media solo dove coincidono.
 *
 * 1. Movimento globale (traslazione, rotazione, scala) cercato su miniature e rifinito a 1/4 di risoluzione.
 * 2. Correzione locale su una griglia di riquadri (prospettiva, stabilizzatore, rolling shutter).
 * 3. Il rumore si misura dalle foto stesse: dove la differenza è più grande del rumore qualcosa si è mosso e
 *    quello scatto lì non conta, così non nascono fantasmi.
 * 4. Media con interpolazione bicubica: il rumore cala con la radice del numero di scatti, il dettaglio resta.
 *
 * Kotlin puro, senza classi Android: si può provare anche fuori dal telefono.
 */
class BurstFusion(
    private val width: Int,
    private val height: Int,
    maxFrames: Int,
    private val threads: Int
) : AutoCloseable {

    /** Pixel ARGB letti a gruppi di righe intere: sul telefono è una Bitmap, nelle prove un array. */
    fun interface PixelSource {
        fun readRows(top: Int, rows: Int, out: IntArray)
    }

    fun interface PixelSink {
        fun writeRows(top: Int, rows: Int, pixels: IntArray)
    }

    /** Corregge la luminosità del risultato lavorando sulla media a precisione piena (vedi [NightToneMap]). */
    interface ToneCurve {
        fun gainAt(x: Int, y: Int, luma: Float): Float
    }

    data class FrameReport(
        val accepted: Boolean,
        val shiftX: Float,
        val shiftY: Float,
        val rotationDeg: Float,
        val staticFraction: Float
    )

    private val pool: ExecutorService = Executors.newFixedThreadPool(threads.coerceAtLeast(1)) { task ->
        Thread(task, "gcampro-fusione").apply { isDaemon = true }
    }

    private val fullWeight: Int = min(32, 255 / maxFrames.coerceAtLeast(1))

    // Per ogni pixel quattro somme a 16 bit in un Long: rosso | verde | blu | peso
    private val acc = LongArray(width * height)

    private val halfW = width / 2
    private val halfH = height / 2
    private val refHalf = IntArray(halfW * halfH)
    private val altHalf = IntArray(halfW * halfH)
    private val refLevels = ArrayList<Plane>()
    private val altLevels = ArrayList<Plane>()

    private val diffLuma = ByteArray(halfW * halfH)
    private val diffChroma = ByteArray(halfW * halfH)
    private val diffTexture = ByteArray(halfW * halfH)
    private val weightRaw = ByteArray(halfW * halfH)
    private val weight = ByteArray(halfW * halfH)

    private val gridW = max(2, (width + TILE_FULL - 1) / TILE_FULL + 1)
    private val gridH = max(2, (height + TILE_FULL - 1) / TILE_FULL + 1)
    private var gridDx = FloatArray(gridW * gridH)
    private var gridDy = FloatArray(gridW * gridH)

    // Movimento globale in pixel a piena risoluzione, con coordinate centrate e normalizzate
    private val centerX = (width - 1) * 0.5f
    private val centerY = (height - 1) * 0.5f
    private val norm = 1f / max(width, height).toFloat()
    private var affine = FloatArray(6)

    var framesMerged = 1
        private set

    /** Rumore tipico (livelli su 255) della differenza tra due scatti, misurato sulla scena. */
    var measuredNoise = 0f
        private set

    private class Plane(val w: Int, val h: Int) {
        val data = FloatArray(w * h)
    }

    init {
        require(width >= 256 && height >= 256) { "Immagine troppo piccola per la fusione" }
        var w = halfW
        var h = halfH
        for (level in 1..LEVELS) {
            refLevels.add(Plane(w, h))
            altLevels.add(Plane(w, h))
            w /= 2
            h /= 2
        }
    }

    fun setReference(source: PixelSource) {
        val w = width
        parallelRows(height, BAND) { top, rows ->
            val buffer = IntArray(rows * w)
            source.readRows(top, rows, buffer)
            val base = top * w
            val full = fullWeight.toLong()
            for (i in 0 until rows * w) {
                acc[base + i] = expand16(buffer[i]) * full
            }
            fillHalf(buffer, top, rows, refHalf, refLevels[0])
        }
        buildPyramid(refLevels)
        framesMerged = 1
    }

    /** Allinea [source] alla foto di riferimento e la somma dove coincide. */
    fun addFrame(source: PixelSource): FrameReport {
        val w = width
        parallelRows(height, BAND) { top, rows ->
            val buffer = IntArray(rows * w)
            source.readRows(top, rows, buffer)
            fillHalf(buffer, top, rows, altHalf, altLevels[0])
        }
        buildPyramid(altLevels)

        val brightness = brightnessRatio()
        estimateGlobalMotion(brightness)
        refineTiles(brightness)

        val shiftX = affine[0]
        val shiftY = affine[3]
        val rotation = Math.toDegrees(((affine[4] - affine[2]) * 0.5f * norm).toDouble()).toFloat()

        val gains = channelGains()
        val staticFraction = buildWeights(gains)
        if (staticFraction < MIN_STATIC_FRACTION) {
            return FrameReport(false, shiftX, shiftY, rotation, staticFraction)
        }
        accumulate(source, gains)
        framesMerged++
        return FrameReport(true, shiftX, shiftY, rotation, staticFraction)
    }

    /**
     * Scrive il risultato. Con [tone] la luminosità si corregge prima di tornare a 8 bit: niente bande nei neri.
     * [cleanup] (0..1) toglie la grana rimasta: poca dove si sono sommati tutti gli scatti, di più dove qualcosa si
     * muoveva e ne è rimasto uno solo. [sharpen] recupera la nitidezza che l'ingrandimento digitale aveva ammorbidito.
     */
    fun writeResult(sink: PixelSink, tone: ToneCurve? = null, cleanup: Float = 0f, sharpen: Float = 0f) {
        val w = width
        val grain = if (cleanup > 0f || sharpen > 0f) remainingGrain() else null
        val fewFrames = FloatArray(256) { sqrt(fullWeight * framesMerged / max(fullWeight, it).toFloat()) }
        parallelRows(height, BAND) { top, rows ->
            val out = IntArray(rows * w)
            val first = max(0, top - CLEAN_RADIUS)
            val last = min(height, top + rows + CLEAN_RADIUS)
            val planes = Planes((last - first) * w)
            unpackRows(first, last - first, planes)
            val soft = if (sharpen > 0f) softLuma(planes, first, last, top, rows) else null
            val pixel = FloatArray(3)
            for (row in 0 until rows) {
                val y = top + row
                val base = (y - first) * w
                val outBase = row * w
                for (x in 0 until w) {
                    val i = base + x
                    var luma = planes.luma[i]
                    var cr = planes.red[i]
                    var cb = planes.blue[i]
                    val gain = tone?.gainAt(x, y, luma) ?: 1f
                    if (grain != null) {
                        val sigma = grain[luma.toInt() and 0xFF] *
                            fewFrames[(acc[y * w + x] and 0xFF).toInt()]
                        // La grana che darebbe fastidio è quella che si vede dopo aver schiarito
                        val visible = sigma * gain
                        if (cleanup > 0f && visible > 0.7f) {
                            smoothPixel(planes, first, last, x, y, sigma * 2.3f, pixel)
                            val k = min(0.9f, (visible - 0.7f) * 0.45f) * cleanup
                            luma += (pixel[0] - luma) * k
                            val kc = min(1f, (visible - 0.4f) * 0.9f) * cleanup
                            cr += (pixel[1] - cr) * kc
                            cb += (pixel[2] - cb) * kc
                        }
                        if (soft != null) {
                            // Si rinforza solo ciò che supera la grana, con un tetto contro gli aloni
                            val detail = planes.luma[i] - soft[outBase + x]
                            val core = sigma * 0.9f
                            val clean = if (detail > core) detail - core else if (detail < -core) detail + core else 0f
                            luma += min(20f, max(-20f, clean * sharpen))
                        }
                    }
                    // Il verde si ricava da luminosità, rosso e blu
                    var r = (luma + cr) * gain
                    var b = (luma + cb) * gain
                    var g = (luma - (0.299f * cr + 0.114f * cb) * (1f / 0.587f)) * gain
                    // Se un canale satura si schiarisce verso il bianco invece di cambiare tinta
                    val peak = max(r, max(g, b))
                    if (peak > 255f && gain > 1.001f) {
                        val l = luma * gain
                        if (l >= 255f) {
                            r = 255f
                            g = 255f
                            b = 255f
                        } else {
                            val t = (255f - l) / (peak - l)
                            r = l + (r - l) * t
                            g = l + (g - l) * t
                            b = l + (b - l) * t
                        }
                    }
                    // Retino finissimo al posto dell'arrotondamento secco
                    val noise = 0.06711056f * x + 0.00583715f * y
                    val n1 = 52.9829189f * (noise - noise.toInt())
                    val dither = n1 - n1.toInt()
                    out[outBase + x] = OPAQUE or (toByte(r + dither) shl 16) or (toByte(g + dither) shl 8) or
                        toByte(b + dither)
                }
            }
            sink.writeRows(top, rows, out)
        }
    }

    private class Planes(size: Int) {
        val luma = FloatArray(size)
        val red = FloatArray(size)
        val blue = FloatArray(size)
    }

    private fun toByte(v: Float): Int = if (v <= 0f) 0 else if (v >= 255f) 255 else v.toInt()

    /** Luminosità, rosso - luminosità e blu - luminosità della media, con i decimali. */
    private fun unpackRows(top: Int, rows: Int, out: Planes) {
        val base = top * width
        for (i in 0 until rows * width) {
            val packed = acc[base + i]
            val inv = INV_WEIGHT[(packed and 0xFFFF).toInt()]
            val r = (packed ushr 48).toFloat() * inv
            val g = ((packed ushr 32) and 0xFFFF).toFloat() * inv
            val b = ((packed ushr 16) and 0xFFFF).toFloat() * inv
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            out.luma[i] = luma
            out.red[i] = r - luma
            out.blue[i] = b - luma
        }
    }

    /** Luminosità sfocata (binomiale 5x5) delle righe da [top], per la maschera di contrasto. */
    private fun softLuma(p: Planes, first: Int, last: Int, top: Int, rows: Int): FloatArray {
        val w = width
        val out = FloatArray(rows * w)
        val column = FloatArray(w)
        for (row in 0 until rows) {
            val y = top + row
            val a = (max(first, y - 2) - first) * w
            val b = (max(first, y - 1) - first) * w
            val c = (y - first) * w
            val d = (min(last - 1, y + 1) - first) * w
            val e = (min(last - 1, y + 2) - first) * w
            val l = p.luma
            for (x in 0 until w) column[x] = l[a + x] + l[e + x] + 4f * (l[b + x] + l[d + x]) + 6f * l[c + x]
            val o = row * w
            for (x in 2 until w - 2) {
                out[o + x] = (column[x - 2] + column[x + 2] + 4f * (column[x - 1] + column[x + 1]) + 6f * column[x]) *
                    (1f / 256f)
            }
            for (x in intArrayOf(0, 1, w - 2, w - 1)) out[o + x] = l[c + x]
        }
        return out
    }

    /** Media dei vicini che differiscono meno di [limit]: i contorni non si toccano. */
    private fun smoothPixel(p: Planes, first: Int, last: Int, x: Int, y: Int, limit: Float, out: FloatArray) {
        val w = width
        val center = p.luma[(y - first) * w + x]
        val x0 = if (x >= CLEAN_RADIUS) x - CLEAN_RADIUS else 0
        val x1 = if (x + CLEAN_RADIUS < w) x + CLEAN_RADIUS else w - 1
        val y0 = if (y - CLEAN_RADIUS > first) y - CLEAN_RADIUS else first
        val y1 = if (y + CLEAN_RADIUS < last) y + CLEAN_RADIUS else last - 1
        var sl = 0f
        var sr = 0f
        var sb = 0f
        var n = 0
        for (yy in y0..y1) {
            val o = (yy - first) * w
            for (i in o + x0..o + x1) {
                val l = p.luma[i]
                val d = l - center
                if (d < limit && d > -limit) {
                    sl += l
                    sr += p.red[i]
                    sb += p.blue[i]
                    n++
                }
            }
        }
        val inv = 1f / n
        out[0] = sl * inv
        out[1] = sr * inv
        out[2] = sb * inv
    }

    /** Grana rimasta per ogni livello di luminosità (0..255), stimata sulla media dalle zone lisce. */
    private fun remainingGrain(): FloatArray {
        val w = width
        val hist = IntArray(NOISE_BINS * 256)
        val step = max(1, height / 400)
        val planes = Planes(3 * w)
        var y = 2
        while (y < height - 2) {
            unpackRows(y - 1, 3, planes)
            val l = planes.luma
            var x = 2
            while (x < w - 2) {
                val c = w + x
                // Solo dove hanno contribuito tutti gli scatti
                if ((acc[y * w + x] and 0xFFFF) >= (fullWeight * framesMerged * 9) / 10) {
                    val lap = abs(4f * l[c] - l[c - 1] - l[c + 1] - l[x] - l[2 * w + x]) * 8f
                    hist[(l[c].toInt() shr 4) * 256 + min(255, lap.toInt())]++
                }
                x += 3
            }
            y += step
        }
        val bins = FloatArray(NOISE_BINS) { -1f }
        for (bin in 0 until NOISE_BINS) {
            var total = 0
            for (v in 0 until 256) total += hist[bin * 256 + v]
            if (total < 200) continue
            // Il 40° percentile invece della mediana: le zone con trama non devono sembrare grana
            var run = 0
            for (v in 0 until 256) {
                run += hist[bin * 256 + v]
                if (run * 10 >= total * 4) {
                    bins[bin] = (v + 0.5f) / 8f / 0.524f / 4.472f
                    break
                }
            }
        }
        var lastValue = bins.firstOrNull { it >= 0f } ?: 0f
        for (i in bins.indices) if (bins[i] < 0f) bins[i] = lastValue else lastValue = bins[i]
        return FloatArray(256) { v ->
            val pos = ((v - 8) / 16f).coerceIn(0f, NOISE_BINS - 1.001f)
            val i = pos.toInt()
            min(9f, bins[i] + (bins[i + 1] - bins[i]) * (pos - i))
        }
    }

    /** Media attuale di un pixel (0..255 con decimali), usata per calcolare la curva notturna. */
    fun lumaAt(x: Int, y: Int): Float {
        val packed = acc[y * width + x]
        val inv = INV_WEIGHT[(packed and 0xFFFF).toInt()]
        return (0.299f * (packed ushr 48).toFloat() +
            0.587f * ((packed ushr 32) and 0xFFFF).toFloat() +
            0.114f * ((packed ushr 16) and 0xFFFF).toFloat()) * inv
    }

    override fun close() {
        pool.shutdownNow()
    }

    // ---------------------------------------------------------------- piramide

    private fun fillHalf(rgb: IntArray, top: Int, rows: Int, half: IntArray, luma: Plane) {
        val w = width
        val hw = halfW
        var row = 0
        while (row + 1 < rows) {
            val hy = (top + row) / 2
            if (hy >= halfH) break
            val a = row * w
            val b = a + w
            val o = hy * hw
            for (hx in 0 until hw) {
                val x = hx * 2
                val p0 = rgb[a + x]
                val p1 = rgb[a + x + 1]
                val p2 = rgb[b + x]
                val p3 = rgb[b + x + 1]
                val rb = (p0 and 0xFF00FF) + (p1 and 0xFF00FF) + (p2 and 0xFF00FF) + (p3 and 0xFF00FF)
                val g = ((p0 shr 8) and 0xFF) + ((p1 shr 8) and 0xFF) + ((p2 shr 8) and 0xFF) + ((p3 shr 8) and 0xFF)
                val r = (rb shr 16) and 0x3FF
                val bl = rb and 0x3FF
                luma.data[o + hx] = 0.07475f * r + 0.14675f * g + 0.0285f * bl
                half[o + hx] = (((r + 2) shr 2) shl 16) or (((g + 2) shr 2) shl 8) or ((bl + 2) shr 2)
            }
            row += 2
        }
    }

    private fun buildPyramid(levels: List<Plane>) {
        for (i in 1 until levels.size) {
            val src = levels[i - 1]
            val dst = levels[i]
            parallelRows(dst.h, 64) { top, rows ->
                for (y in top until top + rows) {
                    val a = y * 2 * src.w
                    val b = a + src.w
                    val o = y * dst.w
                    for (x in 0 until dst.w) {
                        val sx = x * 2
                        dst.data[o + x] = 0.25f *
                            (src.data[a + sx] + src.data[a + sx + 1] + src.data[b + sx] + src.data[b + sx + 1])
                    }
                }
            }
        }
    }

    private fun brightnessRatio(): Float {
        val r = refLevels[LEVELS - 1].data
        val a = altLevels[LEVELS - 1].data
        var sr = 0.0
        var sa = 0.0
        for (i in r.indices) {
            sr += r[i]
            sa += a[i]
        }
        return if (sa > 1.0) (sr / sa).toFloat().coerceIn(0.5f, 2f) else 1f
    }

    // ------------------------------------------------------- movimento globale

    /** Toglie la luminosità di fondo: restano solo i contorni, confrontabili anche se l'esposizione cambia. */
    private fun highPass(p: Plane): FloatArray {
        val w = p.w
        val h = p.h
        val out = FloatArray(w * h)
        val radius = 2
        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            for (x in 0 until w) {
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                var s = 0f
                for (yy in y0..y1) for (xx in x0..x1) s += p.data[yy * w + xx]
                out[y * w + x] = p.data[y * w + x] - s / ((y1 - y0 + 1) * (x1 - x0 + 1))
            }
        }
        return out
    }

    private fun estimateGlobalMotion(brightness: Float) {
        // 1. Ricerca esaustiva della traslazione sulla miniatura più piccola
        val top = LEVELS - 1
        val ref = refLevels[top]
        val alt = altLevels[top]
        val hpRef = highPass(ref)
        val hpAlt = highPass(alt)
        val w = ref.w
        val h = ref.h
        val radiusX = min(SEARCH_RADIUS, w / 4)
        val radiusY = min(SEARCH_RADIUS, h / 4)
        val columns = radiusX * 2 + 1
        val costs = FloatArray(columns * (radiusY * 2 + 1))
        parallelRows(radiusY * 2 + 1, 4) { first, count ->
            for (iy in first until first + count) {
                val dy = iy - radiusY
                for (ix in 0 until columns) {
                    val dx = ix - radiusX
                    var sum = 0f
                    var n = 0
                    for (y in max(0, -dy) until min(h, h - dy)) {
                        val rRow = y * w
                        val aRow = (y + dy) * w
                        for (x in max(0, -dx) until min(w, w - dx)) {
                            sum += abs(hpRef[rRow + x] - hpAlt[aRow + x + dx] * brightness)
                            n++
                        }
                    }
                    // A parità di somiglianza vince lo spostamento più piccolo
                    costs[iy * columns + ix] = sum / n * (1f + 0.0008f * (abs(dx) + abs(dy)))
                }
            }
        }
        // 2. Rifinitura intera fino a 1/8, per ogni spostamento plausibile
        val scale3 = 8f
        val refined = ArrayList<FloatArray>() // spostamento x, y e differenza rimasta
        for (start in plausibleShifts(costs, columns)) {
            var cx = (start % columns - radiusX).toFloat()
            var cy = (start / columns - radiusY).toFloat()
            var reached = Float.MAX_VALUE
            for (level in top - 1 downTo 2) {
                cx *= 2f
                cy *= 2f
                val r = refLevels[level]
                val a = altLevels[level]
                reached = Float.MAX_VALUE
                var bx = cx
                var by = cy
                for (dy in -2..2) for (dx in -2..2) {
                    val cost = shiftedCost(r, a, (cx + dx).toInt(), (cy + dy).toInt(), brightness)
                    if (cost < reached) {
                        reached = cost
                        bx = cx + dx
                        by = cy + dy
                    }
                }
                cx = bx
                cy = by
            }
            if (reached < Float.MAX_VALUE) refined.add(floatArrayOf(cx, cy, reached * (1f + 0.0015f * (abs(cx) + abs(cy)))))
        }
        // A mano libera tra due scatti ci si sposta di poco: il migliore entro 16 pixel va sempre in finale
        val nearby = floatArrayOf(0f, 0f, Float.MAX_VALUE)
        for (dy in -2..2) for (dx in -2..2) {
            val cost = shiftedCost(refLevels[2], altLevels[2], dx, dy, brightness)
            if (cost < nearby[2]) {
                nearby[0] = dx.toFloat()
                nearby[1] = dy.toFloat()
                nearby[2] = cost
            }
        }
        refined.sortBy { it[2] }

        // Finestre, piastrelle e mattoni si somigliano: in miniatura il motivo accanto può sembrare persino migliore di
        // quello giusto. Se restano più possibilità alla pari si allineano tutte per bene e vince chi combacia meglio.
        val finalists = ArrayList<FloatArray>()
        for (c in refined) {
            if (finalists.size == 5 || c[2] > refined[0][2] * 1.6f) break
            if (finalists.none { abs(it[0] - c[0]) <= 2f && abs(it[1] - c[1]) <= 2f }) finalists.add(c)
        }
        if (finalists.none { abs(it[0] - nearby[0]) <= 1f && abs(it[1] - nearby[1]) <= 1f }) finalists.add(nearby)
        var chosen = finalists.firstOrNull() ?: floatArrayOf(0f, 0f, 0f)
        if (finalists.size > 1) {
            var least = Float.MAX_VALUE
            for (c in finalists) {
                affine = floatArrayOf(c[0] * scale3, 0f, 0f, c[1] * scale3, 0f, 0f)
                lucasKanadeAffine(2, scale3, 5, 2, brightness)
                val left = lucasKanadeAffine(1, 4f, 3, 3, brightness) * (1f + 0.002f * (abs(c[0]) + abs(c[1])))
                if (left < least) {
                    least = left
                    chosen = c
                }
            }
        }

        // 3. Traslazione + rotazione + scala con precisione sotto il pixel, a 1/8 e poi a 1/4
        affine = floatArrayOf(chosen[0] * scale3, 0f, 0f, chosen[1] * scale3, 0f, 0f)
        lucasKanadeAffine(2, scale3, 10, 1, brightness)
        lucasKanadeAffine(1, 4f, 5, 2, brightness)
    }

    /** I minimi della ricerca in miniatura quasi buoni quanto il migliore (al massimo otto). */
    private fun plausibleShifts(costs: FloatArray, columns: Int): List<Int> {
        val rows = costs.size / columns
        val limit = costs.min() * 1.5f
        val minima = ArrayList<Int>()
        for (iy in 0 until rows) for (ix in 0 until columns) {
            val i = iy * columns + ix
            val c = costs[i]
            if (c > limit) continue
            var lowest = true
            for (y in max(0, iy - 1)..min(rows - 1, iy + 1)) for (x in max(0, ix - 1)..min(columns - 1, ix + 1)) {
                if (costs[y * columns + x] < c) lowest = false
            }
            if (lowest) minima.add(i)
        }
        minima.sortBy { costs[it] }
        return minima.take(8)
    }

    private fun shiftedCost(r: Plane, a: Plane, dx: Int, dy: Int, brightness: Float): Float {
        val w = r.w
        val h = r.h
        var sum = 0f
        var n = 0
        var y = max(1, 1 - dy)
        val yEnd = min(h - 1, h - 1 - dy)
        while (y < yEnd) {
            val rRow = y * w
            val aRow = (y + dy) * w + dx
            var x = max(1, 1 - dx)
            val xEnd = min(w - 1, w - 1 - dx)
            while (x < xEnd) {
                // Confronta le pendenze, non i livelli: insensibile a piccoli cambi di esposizione
                val gr = r.data[rRow + x + 1] - r.data[rRow + x - 1]
                val ga = (a.data[aRow + x + 1] - a.data[aRow + x - 1]) * brightness
                val vr = r.data[rRow + x + w] - r.data[rRow + x - w]
                val va = (a.data[aRow + x + w] - a.data[aRow + x - w]) * brightness
                sum += abs(gr - ga) + abs(vr - va)
                n++
                x += 2
            }
            y += 2
        }
        return if (n > 200) sum / n else Float.MAX_VALUE
    }

    /**
     * Lucas-Kanade robusto sui sei parametri di [affine]. [level] è l'indice della miniatura e [scale] quanti pixel
     * a piena risoluzione vale un suo pixel. Ritorna la differenza media rimasta, in livelli di luce.
     */
    private fun lucasKanadeAffine(level: Int, scale: Float, iterations: Int, step: Int, brightness: Float): Float {
        val r = refLevels[level]
        val a = altLevels[level]
        val w = r.w
        val h = r.h
        val offset = (scale - 1f) * 0.5f
        var robust = 24f
        var residual = 255f
        for (iteration in 0 until iterations) {
            val bands = parallelBands(h - 2, 32)
            val partial = Array(bands.size) { DoubleArray(30) }
            runBands(bands) { index, first, count ->
                val sum = partial[index]
                val jx = FloatArray(3)
                var y = first + 1
                y += (step - (y % step)) % step
                while (y < first + 1 + count) {
                    val fullY = y * scale + offset
                    val ny = (fullY - centerY) * norm
                    val row = y * w
                    var x = 1 + (step - 1)
                    while (x < w - 1) {
                        val fullX = x * scale + offset
                        val nx = (fullX - centerX) * norm
                        val u = (affine[0] + affine[1] * nx + affine[2] * ny) / scale
                        val v = (affine[3] + affine[4] * nx + affine[5] * ny) / scale
                        val sx = x + u
                        val sy = y + v
                        if (sx >= 0f && sy >= 0f && sx < w - 1 && sy < h - 1) {
                            val gx = (r.data[row + x + 1] - r.data[row + x - 1]) * 0.5f
                            val gy = (r.data[row + x + w] - r.data[row + x - w]) * 0.5f
                            val e = r.data[row + x] - bilinear(a, sx, sy) * brightness
                            val ae = abs(e)
                            // Oltre 3 volte lo scarto tipico è un oggetto in movimento: non deve guidare l'allineamento
                            if (ae < robust * 3f) {
                                val weight = if (ae < robust) 1f else robust / ae
                                jx[0] = 1f
                                jx[1] = nx
                                jx[2] = ny
                                val wxx = weight * gx * gx
                                val wxy = weight * gx * gy
                                val wyy = weight * gy * gy
                                var k = 0
                                for (i in 0 until 3) for (j in i until 3) {
                                    val m = jx[i] * jx[j]
                                    sum[k] += (wxx * m).toDouble()
                                    sum[k + 6] += (wyy * m).toDouble()
                                    k++
                                }
                                for (i in 0 until 3) for (j in 0 until 3) {
                                    sum[12 + i * 3 + j] += (wxy * jx[i] * jx[j]).toDouble()
                                }
                                for (i in 0 until 3) {
                                    sum[21 + i] += (weight * gx * e * jx[i]).toDouble()
                                    sum[24 + i] += (weight * gy * e * jx[i]).toDouble()
                                }
                            }
                            sum[27] += min(ae, 40f).toDouble()
                            sum[28] += 1.0
                        }
                        x += step
                    }
                    y += step
                }
            }
            val s = DoubleArray(30)
            for (p in partial) for (i in s.indices) s[i] += p[i]
            if (s[28] < 200.0) return residual
            residual = (s[27] / s[28]).toFloat()
            robust = max(1.2f, 1.6f * residual)

            val m = Array(6) { DoubleArray(7) }
            var k = 0
            for (i in 0 until 3) for (j in i until 3) {
                m[i][j] = s[k]
                m[j][i] = s[k]
                m[i + 3][j + 3] = s[k + 6]
                m[j + 3][i + 3] = s[k + 6]
                k++
            }
            for (i in 0 until 3) for (j in 0 until 3) {
                m[i][j + 3] = s[12 + i * 3 + j]
                m[j + 3][i] = s[12 + i * 3 + j]
            }
            for (i in 0 until 3) {
                m[i][6] = s[21 + i]
                m[i + 3][6] = s[24 + i]
            }
            // Un filo di freno: su scene senza dettaglio i parametri restano dove sono
            for (i in 0 until 6) m[i][i] += 1e-3 * s[28] * (if (i % 3 == 0) 1.0 else 0.2)
            val d = solve6(m) ?: return residual
            for (i in 0 until 6) affine[i] += d[i].toFloat() * scale
            if (iteration >= 2 && abs(d[0]) < 0.004 && abs(d[3]) < 0.004 && abs(d[4]) < 0.01 && abs(d[2]) < 0.01) return residual
        }
        return residual
    }

    private fun solve6(m: Array<DoubleArray>): DoubleArray? {
        val n = 6
        for (c in 0 until n) {
            var pivot = c
            for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[pivot][c])) pivot = r
            if (abs(m[pivot][c]) < 1e-9) return null
            val t = m[c]
            m[c] = m[pivot]
            m[pivot] = t
            for (r in 0 until n) {
                if (r == c) continue
                val f = m[r][c] / m[c][c]
                if (f == 0.0) continue
                for (k in c..n) m[r][k] -= f * m[c][k]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }

    private fun bilinear(p: Plane, x: Float, y: Float): Float {
        val x0 = x.toInt()
        val y0 = y.toInt()
        val fx = x - x0
        val fy = y - y0
        val o = y0 * p.w + x0
        val d = p.data
        val a = d[o] + (d[o + 1] - d[o]) * fx
        val b = d[o + p.w] + (d[o + p.w + 1] - d[o + p.w]) * fx
        return a + (b - a) * fy
    }

    // ------------------------------------------------------- correzione locale

    private fun refineTiles(brightness: Float) {
        val level = 1 // 1/4 di risoluzione
        val scale = 4f
        val offset = 1.5f
        val r = refLevels[level]
        val a = altLevels[level]
        val dx = FloatArray(gridW * gridH)
        val dy = FloatArray(gridW * gridH)
        val confidence = FloatArray(gridW * gridH)
        parallelRows(gridH, 2) { first, count ->
            for (gy in first until first + count) for (gx in 0 until gridW) {
                solveTile(r, a, gx, gy, scale, offset, brightness, dx, dy, confidence)
            }
        }
        smoothGrid(dx, dy, confidence)
    }

    private fun solveTile(
        r: Plane, a: Plane, gx: Int, gy: Int, scale: Float, offset: Float, brightness: Float,
        outX: FloatArray, outY: FloatArray, outConfidence: FloatArray
    ) {
        val w = r.w
        val h = r.h
        val cx = ((gx * TILE_FULL - offset) / scale).roundToInt()
        val cy = ((gy * TILE_FULL - offset) / scale).roundToInt()
        val x0 = max(1, cx - TILE_WINDOW)
        val x1 = min(w - 2, cx + TILE_WINDOW)
        val y0 = max(1, cy - TILE_WINDOW)
        val y1 = min(h - 2, cy + TILE_WINDOW)
        if (x1 - x0 < 8 || y1 - y0 < 8) return
        val fx = ((x0 + x1) * 0.5f * scale + offset - centerX) * norm
        val fy = ((y0 + y1) * 0.5f * scale + offset - centerY) * norm
        // Nel riquadro il movimento globale si considera costante, più la sua pendenza
        val u0 = (affine[0] + affine[1] * fx + affine[2] * fy) / scale
        val v0 = (affine[3] + affine[4] * fx + affine[5] * fy) / scale
        val ux = affine[1] * norm
        val uy = affine[2] * norm
        val vx = affine[4] * norm
        val vy = affine[5] * norm
        val mx = (x0 + x1) * 0.5f
        val my = (y0 + y1) * 0.5f
        // Punto di partenza: cerca il riquadro anche se il soggetto si è spostato rispetto allo sfondo
        val seed = searchTile(mx, my, u0, v0, brightness)
        var du = (seed / 100 - 50) * 2f
        var dv = (seed % 100 - 50) * 2f
        val startU = du
        val startV = dv
        var firstError = 0f
        var lastError = 0f
        var hxx = 0f
        var hyy = 0f
        var robust = 12f
        for (iteration in 0 until 4) {
            var sxx = 0f
            var sxy = 0f
            var syy = 0f
            var bx = 0f
            var by = 0f
            var err = 0f
            var n = 0
            for (y in y0..y1) {
                val row = y * w
                for (x in x0..x1) {
                    val sx = x + u0 + ux * (x - mx) + uy * (y - my) + du
                    val sy = y + v0 + vx * (x - mx) + vy * (y - my) + dv
                    if (sx < 0f || sy < 0f || sx >= w - 1 || sy >= h - 1) continue
                    val e = r.data[row + x] - bilinear(a, sx, sy) * brightness
                    val ae = abs(e)
                    err += min(ae, 30f)
                    n++
                    if (ae > robust * 3f) continue
                    val k = if (ae < robust) 1f else robust / ae
                    val ix = (r.data[row + x + 1] - r.data[row + x - 1]) * 0.5f
                    val iy = (r.data[row + x + w] - r.data[row + x - w]) * 0.5f
                    sxx += k * ix * ix
                    sxy += k * ix * iy
                    syy += k * iy * iy
                    bx += k * ix * e
                    by += k * iy * e
                }
            }
            if (n < 60) return
            err /= n
            if (iteration == 0) firstError = err
            lastError = err
            robust = max(1f, err * 1.6f)
            hxx = sxx / n
            hyy = syy / n
            // Il freno cresce col rumore: dove non c'è dettaglio vince il movimento globale
            val brake = n * (0.35f + err * err * 0.12f)
            val axx = sxx + brake
            val ayy = syy + brake
            val det = axx * ayy - sxy * sxy
            if (det <= 1e-6f) return
            du += (ayy * bx - sxy * by) / det
            dv += (axx * by - sxy * bx) / det
            if (abs(du - startU) > 5f || abs(dv - startV) > 5f) return
        }
        if (lastError > firstError * 1.02f) return
        val index = gy * gridW + gx
        outX[index] = du * scale
        outY[index] = dv * scale
        outConfidence[index] = min(hxx, hyy) / (0.35f + lastError * lastError * 0.12f)
    }

    /**
     * Ricerca a 1/8 di risoluzione attorno al movimento globale, fino a circa 32 pixel veri in ogni direzione.
     * Ritorna lo spostamento migliore impacchettato in un intero: (dx + 50) * 100 + (dy + 50).
     */
    private fun searchTile(mx: Float, my: Float, u0: Float, v0: Float, brightness: Float): Int {
        val r = refLevels[2]
        val a = altLevels[2]
        val w = r.w
        val h = r.h
        val cx = (mx * 0.5f - 0.25f).roundToInt()
        val cy = (my * 0.5f - 0.25f).roundToInt()
        val ux = (u0 * 0.5f).roundToInt()
        val uy = (v0 * 0.5f).roundToInt()
        val x0 = max(1, cx - SEARCH_WINDOW)
        val x1 = min(w - 2, cx + SEARCH_WINDOW)
        val y0 = max(1, cy - SEARCH_WINDOW)
        val y1 = min(h - 2, cy + SEARCH_WINDOW)
        var best = 5050
        var bestCost = Float.MAX_VALUE
        var still = Float.MAX_VALUE
        for (ring in 0..SEARCH_STEPS) for (dy in -ring..ring) for (dx in -ring..ring) {
            if (max(abs(dx), abs(dy)) != ring) continue
            var sum = 0f
            var n = 0
            for (y in y0..y1) {
                val yy = y + uy + dy
                if (yy < 1 || yy >= h - 1) continue
                val rRow = y * w
                val aRow = yy * w + ux + dx
                for (x in x0..x1) {
                    val xx = x + ux + dx
                    if (xx < 1 || xx >= w - 1) continue
                    sum += abs(r.data[rRow + x] - a.data[aRow + x] * brightness)
                    n++
                }
            }
            if (n < 60) continue
            val cost = sum / n
            if (ring == 0) still = cost
            if (cost < bestCost) {
                bestCost = cost
                best = (dx + 50) * 100 + (dy + 50)
            }
        }
        // Ci si sposta solo se il guadagno è netto: col rumore il minimo cade sempre un po' a caso
        return if (bestCost < still * 0.72f - 0.15f) best else 5050
    }

    /**
     * I riquadri senza dettaglio seguono i vicini affidabili. Quelli affidabili si mediano solo con i vicini che si
     * muovono come loro, così il bordo tra una persona che cammina e lo sfondo resta netto.
     */
    private fun smoothGrid(dx: FloatArray, dy: FloatArray, confidence: FloatArray) {
        val outX = FloatArray(dx.size)
        val outY = FloatArray(dy.size)
        for (gy in 0 until gridH) for (gx in 0 until gridW) {
            val own = gy * gridW + gx
            val trusted = confidence[own] > 1f
            var sx = 0f
            var sy = 0f
            var sw = 0f
            var friends = 0
            for (j in -1..1) for (i in -1..1) {
                val x = gx + i
                val y = gy + j
                if (x < 0 || y < 0 || x >= gridW || y >= gridH) continue
                val k = y * gridW + x
                val near = abs(dx[k] - dx[own]) < 2.5f && abs(dy[k] - dy[own]) < 2.5f
                if (near && k != own && confidence[k] > 0.4f) friends++
                if (trusted && !near) continue
                val kernel = (if (i == 0) 2f else 1f) * (if (j == 0) 2f else 1f)
                val c = kernel * (0.05f + min(confidence[k], 6f))
                sx += dx[k] * c
                sy += dy[k] * c
                sw += c
            }
            // Un riquadro che nessun vicino conferma, con uno spostamento vistoso, quasi sempre è un abbaglio
            val alone = friends == 0 && (abs(dx[own]) > 4f || abs(dy[own]) > 4f)
            outX[own] = if (alone) 0f else sx / sw
            outY[own] = if (alone) 0f else sy / sw
        }
        gridDx = outX
        gridDy = outY
    }

    /** Spostamento a piena risoluzione nel punto (x, y): globale più griglia. Il risultato va in [out]. */
    private fun motionAt(x: Float, y: Float, out: FloatArray) {
        val nx = (x - centerX) * norm
        val ny = (y - centerY) * norm
        val gx = x * (1f / TILE_FULL)
        val gy = y * (1f / TILE_FULL)
        val ix = min(gx.toInt(), gridW - 2)
        val iy = min(gy.toInt(), gridH - 2)
        val fx = gx - ix
        val fy = gy - iy
        val o = iy * gridW + ix
        val w00 = (1f - fx) * (1f - fy)
        val w10 = fx * (1f - fy)
        val w01 = (1f - fx) * fy
        val w11 = fx * fy
        out[0] = affine[0] + affine[1] * nx + affine[2] * ny +
            gridDx[o] * w00 + gridDx[o + 1] * w10 + gridDx[o + gridW] * w01 + gridDx[o + gridW + 1] * w11
        out[1] = affine[3] + affine[4] * nx + affine[5] * ny +
            gridDy[o] * w00 + gridDy[o + 1] * w10 + gridDy[o + gridW] * w01 + gridDy[o + gridW + 1] * w11
    }

    /**
     * Prova del nove dopo l'allineamento, su blocchi di 16x16 pixel dove la grana sparisce: se le due foto non si
     * somigliano nemmeno lì (inquadratura cambiata, dito sull'obiettivo) lo scatto si butta intero.
     */
    private fun sameScene(blocks: FloatArray, used: Int): Boolean {
        val coarse = refLevels[3].data
        val mean = coarse.average()
        var contrast = 0.0
        for (v in coarse) contrast += abs(v - mean)
        contrast /= coarse.size
        val hist = IntArray(2048)
        for (i in 0 until used) hist[min(2047, (abs(blocks[i]) * 8f).toInt())]++
        var run = 0
        for (i in hist.indices) {
            run += hist[i]
            if (run * 2 >= used) return i / 8f <= 1.2f + 0.05f * contrast.toFloat()
        }
        return false
    }

    // ------------------------------------------- differenze di luce e di rumore

    /** Piccole differenze di esposizione o bilanciamento tra uno scatto e l'altro, canale per canale. */
    private fun channelGains(): FloatArray {
        val sumRef = DoubleArray(3)
        val sumAlt = DoubleArray(3)
        val m = FloatArray(2)
        var y = 8
        while (y < halfH - 8) {
            var x = 8
            while (x < halfW - 8) {
                motionAt(x * 2f + 0.5f, y * 2f + 0.5f, m)
                val ax = (x + m[0] * 0.5f).roundToInt()
                val ay = (y + m[1] * 0.5f).roundToInt()
                if (ax in 0 until halfW && ay in 0 until halfH) {
                    val p = refHalf[y * halfW + x]
                    val q = altHalf[ay * halfW + ax]
                    val lumaP = luma8(p)
                    // Fuori le luci bruciate e ciò che si è mosso
                    if (lumaP in 6..235 && abs(lumaP - luma8(q)) < 28) {
                        sumRef[0] += ((p shr 16) and 0xFF).toDouble()
                        sumRef[1] += ((p shr 8) and 0xFF).toDouble()
                        sumRef[2] += (p and 0xFF).toDouble()
                        sumAlt[0] += ((q shr 16) and 0xFF).toDouble()
                        sumAlt[1] += ((q shr 8) and 0xFF).toDouble()
                        sumAlt[2] += (q and 0xFF).toDouble()
                    }
                }
                x += 7
            }
            y += 7
        }
        return FloatArray(3) { c ->
            if (sumAlt[c] > 500.0) (sumRef[c] / sumAlt[c]).toFloat().coerceIn(0.8f, 1.25f) else 1f
        }
    }

    private fun luma8(p: Int): Int = (77 * ((p shr 16) and 0xFF) + 150 * ((p shr 8) and 0xFF) + 29 * (p and 0xFF)) shr 8

    /** Quanto conta il nuovo scatto in ogni punto. Ritorna la parte di foto rimasta ferma (0..1). */
    private fun buildWeights(gains: FloatArray): Float {
        val hw = halfW
        val hh = halfH
        val bands = parallelBands(hh, 48)
        val histLuma = Array(bands.size) { IntArray(NOISE_BINS * 256) }
        val histChroma = Array(bands.size) { IntArray(NOISE_BINS * 256) }
        val histTexture = Array(bands.size) { IntArray(NOISE_BINS * 256) }
        val blocksX = hw / 8
        val blocks = FloatArray(blocksX * (hh / 8 + 1))

        // 1. Differenze su 3x3 (6x6 pixel veri): media con segno per luminosità e colore, media senza segno per la trama
        //    (una scritta spostata di un pixel ha media quasi nulla, ma le singole differenze sono grandi)
        runBands(bands) { index, first, count ->
            val hl = histLuma[index]
            val hc = histChroma[index]
            val ht = histTexture[index]
            val rowsY = Array(3) { FloatArray(hw) }
            val rowsR = Array(3) { FloatArray(hw) }
            val rowsB = Array(3) { FloatArray(hw) }
            val order = intArrayOf(0, 1, 2)
            val m = FloatArray(2)
            differenceRow(max(0, first - 1), gains, rowsY[0], rowsR[0], rowsB[0], m)
            differenceRow(first, gains, rowsY[1], rowsR[1], rowsB[1], m)
            for (y in first until first + count) {
                val next = order[2]
                differenceRow(min(hh - 1, y + 1), gains, rowsY[next], rowsR[next], rowsB[next], m)
                val y0 = rowsY[order[0]]; val y1 = rowsY[order[1]]; val y2 = rowsY[order[2]]
                val r0 = rowsR[order[0]]; val r1 = rowsR[order[1]]; val r2 = rowsR[order[2]]
                val b0 = rowsB[order[0]]; val b1 = rowsB[order[1]]; val b2 = rowsB[order[2]]
                val blockRow = (y shr 3) * blocksX
                for (x in 0 until blocksX * 8) blocks[blockRow + (x shr 3)] += y1[x]
                val o = y * hw
                for (x in 0 until hw) {
                    val xl = if (x > 0) x - 1 else 0
                    val xr = if (x < hw - 1) x + 1 else hw - 1
                    val dl = abs(
                        y0[xl] + y0[x] + y0[xr] + y1[xl] + y1[x] + y1[xr] + y2[xl] + y2[x] + y2[xr]
                    ) * DIFF_SCALE_9
                    val dr = abs(
                        r0[xl] + r0[x] + r0[xr] + r1[xl] + r1[x] + r1[xr] + r2[xl] + r2[x] + r2[xr]
                    ) * DIFF_SCALE_9
                    val db = abs(
                        b0[xl] + b0[x] + b0[xr] + b1[xl] + b1[x] + b1[xr] + b2[xl] + b2[x] + b2[xr]
                    ) * DIFF_SCALE_9
                    val dt = (abs(y0[xl]) + abs(y0[x]) + abs(y0[xr]) + abs(y1[xl]) + abs(y1[x]) + abs(y1[xr]) +
                        abs(y2[xl]) + abs(y2[x]) + abs(y2[xr])) * DIFF_SCALE_9
                    val ql = min(255f, dl).toInt()
                    val qt = min(255f, dt).toInt()
                    val qc = min(255f, max(dr, db)).toInt()
                    diffLuma[o + x] = ql.toByte()
                    diffChroma[o + x] = qc.toByte()
                    diffTexture[o + x] = qt.toByte()
                    val bin = luma8(refHalf[o + x]) shr 4
                    hl[bin * 256 + ql]++
                    hc[bin * 256 + qc]++
                    ht[bin * 256 + qt]++
                }
                val first0 = order[0]
                order[0] = order[1]
                order[1] = order[2]
                order[2] = first0
            }
        }

        val fullBlocks = blocksX * (hh / 8)
        for (i in 0 until fullBlocks) blocks[i] /= 64f
        if (!sameScene(blocks, fullBlocks)) return 0f

        // 2. Rumore per fascia di luminosità: la mediana ignora ciò che si muove
        val noiseLuma = noisePerBin(histLuma)
        val noiseChroma = noisePerBin(histChroma)
        val noiseTexture = noisePerBin(histTexture)
        measuredNoise = max(measuredNoise, noiseLuma[4] / DIFF_SCALE)

        // 3. Peso grezzo, poi margine di sicurezza attorno a ciò che si muove e bordo sfumato
        val full = fullWeight
        val refLuma = refLevels[0].data
        runBands(bands) { _, first, count ->
            for (y in first until first + count) {
                val o = y * hw
                val up = if (y > 0) o - hw else o
                val down = if (y < hh - 1) o + hw else o
                for (x in 0 until hw) {
                    val i = o + x
                    val luma = refLuma[i]
                    val pos = min(NOISE_BINS - 1.001f, max(0f, luma * (1f / 16f) - 0.5f))
                    val b = pos.toInt()
                    val f = pos - b
                    val xl = if (x > 0) -1 else 0
                    val xr = if (x < hw - 1) 1 else 0
                    // Tolleranza ai contorni: un decimo di pixel di errore non deve sembrare movimento
                    val edge = (abs(refLuma[i + xr] - refLuma[i + xl]) + abs(refLuma[down + x] - refLuma[up + x])) *
                        (0.06f * DIFF_SCALE)
                    val sl = noiseLuma[b] + (noiseLuma[b + 1] - noiseLuma[b]) * f
                    val sc = noiseChroma[b] + (noiseChroma[b + 1] - noiseChroma[b]) * f
                    val dl = (diffLuma[i].toInt() and 0xFF) / (sl * 2.4f + edge)
                    val dc = (diffChroma[i].toInt() and 0xFF) / (sc * 2.6f + edge)
                    val st = noiseTexture[b] + (noiseTexture[b + 1] - noiseTexture[b]) * f
                    val dt = (diffTexture[i].toInt() and 0xFF) / (st * TEXTURE_LIMIT + edge * 1.5f)
                    val d = max(max(dl, dc), dt)
                    val k = if (d <= 1f) 1f else if (d >= 2f) 0f else 2f - d
                    weightRaw[i] = (k * full + 0.5f).toInt().toByte()
                }
            }
        }
        // Dentro un oggetto che si muove capita che qualche punto somigli per caso: se attorno quasi tutto è cambiato,
        // quel punto si scarta lo stesso. Altrimenti resterebbero macchie dello scatto sbagliato.
        val static = LongArray(bands.size)
        val area = (2 * NEIGHBOR_RADIUS + 1) * (2 * NEIGHBOR_RADIUS + 1)
        val fadeStart = (area * full * 0.05f).toInt()
        val fadeRange = (area * full * 0.17f).toInt().coerceAtLeast(1)
        runBands(bands) { index, first, count ->
            val columns = IntArray(hw)
            for (j in -NEIGHBOR_RADIUS..NEIGHBOR_RADIUS) {
                val row = clampIndex(first + j, hh) * hw
                for (x in 0 until hw) columns[x] += full - weightRaw[row + x]
            }
            var kept = 0L
            for (y in first until first + count) {
                if (y > first) {
                    val add = clampIndex(y + NEIGHBOR_RADIUS, hh) * hw
                    val drop = clampIndex(y - NEIGHBOR_RADIUS - 1, hh) * hw
                    for (x in 0 until hw) columns[x] += weightRaw[drop + x] - weightRaw[add + x]
                }
                var changed = 0
                for (i in -NEIGHBOR_RADIUS..NEIGHBOR_RADIUS) changed += columns[clampIndex(i, hw)]
                val o = y * hw
                val up = clampIndex(y - 1, hh) * hw
                val down = clampIndex(y + 1, hh) * hw
                for (x in 0 until hw) {
                    if (x > 0) {
                        changed += columns[clampIndex(x + NEIGHBOR_RADIUS, hw)] -
                            columns[clampIndex(x - NEIGHBOR_RADIUS - 1, hw)]
                    }
                    var v = 0
                    val excess = changed - fadeStart
                    if (excess < fadeRange) {
                        val xl = if (x > 0) x - 1 else 0
                        val xr = if (x < hw - 1) x + 1 else x
                        val c = weightRaw[o + x].toInt()
                        val n1 = weightRaw[up + x].toInt()
                        val n2 = weightRaw[down + x].toInt()
                        val n3 = weightRaw[o + xl].toInt()
                        val n4 = weightRaw[o + xr].toInt()
                        val d1 = weightRaw[up + xl].toInt()
                        val d2 = weightRaw[up + xr].toInt()
                        val d3 = weightRaw[down + xl].toInt()
                        val d4 = weightRaw[down + xr].toInt()
                        val low = min(min(min(c, n1), min(n2, n3)), min(min(n4, d1), min(d2, min(d3, d4))))
                        val mean = (c * 4 + (n1 + n2 + n3 + n4) * 2 + d1 + d2 + d3 + d4 + 8) shr 4
                        // Metà minimo e metà media: allarga la zona esclusa senza creare un gradino
                        v = (low + mean + 1) shr 1
                        if (excess > 0) v = v * (fadeRange - excess) / fadeRange
                    }
                    weight[o + x] = v.toByte()
                    if (v * 2 >= full) kept++
                }
            }
            static[index] = kept
        }
        return static.sum().toFloat() / (hw * hh).toFloat()
    }

    private fun differenceRow(
        y: Int, gains: FloatArray, outY: FloatArray, outR: FloatArray, outB: FloatArray, m: FloatArray
    ) {
        val hw = halfW
        val hh = halfH
        val o = y * hw
        val gr = gains[0]
        val gg = gains[1]
        val gb = gains[2]
        var x = 0
        while (x < hw) {
            val end = min(hw, x + 4)
            motionAt((x + 1.5f) * 2f + 0.5f, y * 2f + 0.5f, m)
            val sx = x + m[0] * 0.5f
            val sy = y + m[1] * 0.5f
            val fx0 = floor(sx)
            val fy0 = floor(sy)
            val fx = sx - fx0
            val fy = sy - fy0
            val ix = fx0.toInt()
            val iy = fy0.toInt()
            val rowA = clampIndex(iy, hh) * hw
            val rowB = clampIndex(iy + 1, hh) * hw
            val w00 = (1f - fx) * (1f - fy)
            val w10 = fx * (1f - fy)
            val w01 = (1f - fx) * fy
            val w11 = fx * fy
            for (k in x until end) {
                val xa = clampIndex(ix + k - x, hw)
                val xb = clampIndex(ix + k - x + 1, hw)
                val p00 = altHalf[rowA + xa]
                val p10 = altHalf[rowA + xb]
                val p01 = altHalf[rowB + xa]
                val p11 = altHalf[rowB + xb]
                val r = (((p00 shr 16) and 0xFF) * w00 + ((p10 shr 16) and 0xFF) * w10 +
                    ((p01 shr 16) and 0xFF) * w01 + ((p11 shr 16) and 0xFF) * w11) * gr
                val g = (((p00 shr 8) and 0xFF) * w00 + ((p10 shr 8) and 0xFF) * w10 +
                    ((p01 shr 8) and 0xFF) * w01 + ((p11 shr 8) and 0xFF) * w11) * gg
                val b = ((p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 +
                    (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11) * gb
                val p = refHalf[o + k]
                val dr = ((p shr 16) and 0xFF) - r
                val dg = ((p shr 8) and 0xFF) - g
                val db = (p and 0xFF) - b
                outY[k] = 0.299f * dr + 0.587f * dg + 0.114f * db
                outR[k] = dr - dg
                outB[k] = db - dg
            }
            x = end
        }
    }

    /** Scarto tipico per ogni fascia di luminosità, nelle unità di [diffLuma]. Le fasce vuote prendono dai vicini. */
    private fun noisePerBin(parts: Array<IntArray>): FloatArray {
        val out = FloatArray(NOISE_BINS + 1) { -1f }
        for (bin in 0 until NOISE_BINS) {
            var total = 0L
            for (p in parts) for (v in 0 until 256) total += p[bin * 256 + v]
            if (total < 400) continue
            var run = 0L
            var median = 0f
            for (v in 0 until 256) {
                var here = 0L
                for (p in parts) here += p[bin * 256 + v]
                if ((run + here) * 2 >= total) {
                    median = v + (total * 0.5f - run) / max(1L, here)
                    break
                }
                run += here
            }
            out[bin] = (median * 1.4826f).coerceIn(0.45f * DIFF_SCALE, 5f * DIFF_SCALE)
        }
        var last = out.firstOrNull { it > 0f } ?: DIFF_SCALE
        for (i in out.indices) {
            if (out[i] < 0f) out[i] = last else last = out[i]
        }
        return out
    }

    // ------------------------------------------------------------------- media

    private fun accumulate(source: PixelSource, gains: FloatArray) {
        val w = width
        val lutR = gainLut(gains[0], 42)
        val lutG = gainLut(gains[1], 21)
        val lutB = gainLut(gains[2], 0)
        parallelRows(height, BAND) { top, rows ->
            val m = FloatArray(2)
            // Quali righe dell'altro scatto servono per questa fascia
            var low = Float.MAX_VALUE
            var high = -Float.MAX_VALUE
            for (row in intArrayOf(0, rows / 2, rows - 1)) {
                var x = 0
                while (x < w) {
                    motionAt(x.toFloat(), (top + row).toFloat(), m)
                    val sy = top + row + m[1]
                    if (sy < low) low = sy
                    if (sy > high) high = sy
                    x += 24
                }
            }
            val readTop = max(0, floor(low).toInt() - 4)
            val readBottom = min(height - 1, floor(high).toInt() + 6)
            val readRows = readBottom - readTop + 1
            if (readRows >= 4) {
                val argb = IntArray(readRows * w)
                source.readRows(readTop, readRows, argb)
                val wide = LongArray(readRows * w)
                for (i in wide.indices) {
                    val p = argb[i]
                    wide[i] = lutR[(p shr 16) and 0xFF] or lutG[(p shr 8) and 0xFF] or lutB[p and 0xFF]
                }
                val column = LongArray(RUN + 3)
                for (y in top until top + rows) mergeRow(y, wide, readTop, readRows, column, m)
            }
        }
    }

    private fun mergeRow(y: Int, wide: LongArray, readTop: Int, readRows: Int, column: LongArray, m: FloatArray) {
        val w = width
        val base = y * w
        val weightRow = min(y shr 1, halfH - 1) * halfW
        var x = 0
        while (x < w) {
            val n = min(RUN, w - x)
            var any = 0
            for (k in 0 until n) any = any or weight[weightRow + min((x + k) shr 1, halfW - 1)].toInt()
            if (any != 0) {
                motionAt(x + (n - 1) * 0.5f, y.toFloat(), m)
                val sx = x + m[0]
                val sy = y + m[1]
                var ix = floor(sx).toInt()
                var iy = floor(sy).toInt()
                var px = ((sx - ix) * PHASES + 0.5f).toInt()
                var py = ((sy - iy) * PHASES + 0.5f).toInt()
                if (px == PHASES) {
                    px = 0
                    ix++
                }
                if (py == PHASES) {
                    py = 0
                    iy++
                }
                val c0 = CUBIC[py * 4]
                val c1 = CUBIC[py * 4 + 1]
                val c2 = CUBIC[py * 4 + 2]
                val c3 = CUBIC[py * 4 + 3]
                val r0 = clampIndex(iy - 1 - readTop, readRows) * w
                val r1 = clampIndex(iy - readTop, readRows) * w
                val r2 = clampIndex(iy + 1 - readTop, readRows) * w
                val r3 = clampIndex(iy + 2 - readTop, readRows) * w
                if (ix >= 1 && ix + n + 2 <= w) {
                    val s = ix - 1
                    for (k in 0 until n + 3) {
                        column[k] = wide[r0 + s + k] * c0 + wide[r1 + s + k] * c1 +
                            wide[r2 + s + k] * c2 + wide[r3 + s + k] * c3
                    }
                } else {
                    for (k in 0 until n + 3) {
                        val xx = clampIndex(ix - 1 + k, w)
                        column[k] = wide[r0 + xx] * c0 + wide[r1 + xx] * c1 + wide[r2 + xx] * c2 + wide[r3 + xx] * c3
                    }
                }
                val d0 = CUBIC[px * 4]
                val d1 = CUBIC[px * 4 + 1]
                val d2 = CUBIC[px * 4 + 2]
                val d3 = CUBIC[px * 4 + 3]
                for (k in 0 until n) {
                    val s = column[k] * d0 + column[k + 1] * d1 + column[k + 2] * d2 + column[k + 3] * d3 + LANE_BIAS
                    val packed = (CLAMP[(s ushr 54).toInt() and 0x1FF] shl 48) or
                        (CLAMP[(s ushr 33).toInt() and 0x1FF] shl 32) or
                        (CLAMP[(s ushr 12).toInt() and 0x1FF] shl 16) or 1L
                    acc[base + x + k] += packed * weight[weightRow + min((x + k) shr 1, halfW - 1)]
                }
            }
            x += n
        }
    }

    private fun gainLut(gain: Float, shift: Int): LongArray =
        LongArray(256) { (it * gain).roundToInt().coerceIn(0, 255).toLong() shl shift }

    // ---------------------------------------------------------------- utilità

    private fun clampIndex(i: Int, size: Int): Int = if (i < 0) 0 else if (i >= size) size - 1 else i

    private fun expand16(p: Int): Long =
        (((p shr 16) and 0xFF).toLong() shl 48) or (((p shr 8) and 0xFF).toLong() shl 32) or
            ((p and 0xFF).toLong() shl 16) or 1L

    private fun parallelBands(total: Int, band: Int): List<IntArray> {
        val out = ArrayList<IntArray>()
        var top = 0
        while (top < total) {
            val rows = min(band, total - top)
            out.add(intArrayOf(top, rows))
            top += rows
        }
        return out
    }

    private inline fun runBands(bands: List<IntArray>, crossinline body: (index: Int, first: Int, count: Int) -> Unit) {
        val futures = bands.mapIndexed { i, b -> pool.submit(Callable { body(i, b[0], b[1]) }) }
        for (f in futures) f.get()
    }

    private inline fun parallelRows(total: Int, band: Int, crossinline body: (top: Int, rows: Int) -> Unit) {
        runBands(parallelBands(total, band)) { _, first, count -> body(first, count) }
    }

    companion object {
        private const val LEVELS = 5            // da 1/2 a 1/32
        private const val BAND = 64             // righe per lavoro, sempre pari
        private const val RUN = 8               // pixel che condividono lo stesso spostamento
        private const val TILE_FULL = 64        // passo della griglia locale, a piena risoluzione
        private const val TILE_WINDOW = 13      // mezza finestra di ricerca, a 1/4
        private const val SEARCH_RADIUS = 16    // a 1/32: fino a 512 pixel di spostamento
        private const val SEARCH_WINDOW = 6     // mezza finestra della ricerca locale, a 1/8
        private const val SEARCH_STEPS = 4      // passi della ricerca locale, a 1/8
        private const val NEIGHBOR_RADIUS = 6   // a 1/2: 13x13 punti attorno, circa 26 pixel veri
        private const val NOISE_BINS = 16
        private const val TEXTURE_LIMIT = 1.35f // rispetto alla mediana moltiplicata per 1,48, come le altre fasce
        private const val DIFF_SCALE = 4f       // differenze salvate a quarti di livello
        private const val DIFF_SCALE_9 = DIFF_SCALE / 9f
        private const val MIN_STATIC_FRACTION = 0.28f
        private const val PHASES = 64
        private const val CLEAN_RADIUS = 2      // 5x5 pixel
        private const val OPAQUE = 0xFF shl 24

        private val INV_WEIGHT = FloatArray(65536) { if (it == 0) 0f else 1f / it }

        // Interpolazione Catmull-Rom con somma dei coefficienti sempre uguale a 64
        private val CUBIC = LongArray((PHASES + 1) * 4).also { table ->
            for (p in 0..PHASES) {
                val t = p / PHASES.toDouble()
                val c = doubleArrayOf(
                    -0.5 * t + t * t - 0.5 * t * t * t,
                    1.0 - 2.5 * t * t + 1.5 * t * t * t,
                    0.5 * t + 2.0 * t * t - 1.5 * t * t * t,
                    -0.5 * t * t + 0.5 * t * t * t
                )
                val q = LongArray(4) { Math.round(c[it] * 64.0) }
                val largest = if (q[1] >= q[2]) 1 else 2
                q[largest] += 64L - q.sum()
                for (i in 0 until 4) table[p * 4 + i] = q[i]
            }
        }

        // Tre canali da 21 bit in un Long: lo scarto tiene positivi i valori che l'interpolazione manda sotto zero
        private const val LANE_OFFSET = 73L
        private const val LANE = LANE_OFFSET * 4096L + 2048L
        private const val LANE_BIAS = (LANE shl 42) or (LANE shl 21) or LANE
        private val CLAMP = LongArray(512) { (it - LANE_OFFSET).coerceIn(0L, 255L) }

        /** Memoria Java necessaria, per rinunciare prima invece di esaurirla. */
        fun requiredBytes(width: Int, height: Int): Long {
            val pixels = width.toLong() * height
            // somme (8 byte) + metà risoluzione (2 immagini, 2 piramidi, 5 mappe) + fasce di lavoro
            return pixels * 8 + pixels / 4 * (4 + 4 + 6 + 6 + 5) + 24_000_000L
        }
    }
}
