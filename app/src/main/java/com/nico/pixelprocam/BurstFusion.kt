package com.nico.pixelprocam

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

    private val pool = FusionPool(threads)
    private val moves = BurstAligner(width, height, pool)

    private val fullWeight: Int = min(32, 255 / maxFrames.coerceAtLeast(1))

    // Per ogni pixel quattro somme a 16 bit in un Long: rosso | verde | blu | peso
    private val acc = LongArray(width * height)

    private val halfW = width / 2
    private val halfH = height / 2
    private val refHalf = IntArray(halfW * halfH)
    private val altHalf = IntArray(halfW * halfH)
    private val refSoft = BurstAligner.Plane(halfW, halfH)
    private val altSoft = BurstAligner.Plane(halfW, halfH)

    private val diffLuma = ByteArray(halfW * halfH)
    private val diffChroma = ByteArray(halfW * halfH)
    private val diffTexture = ByteArray(halfW * halfH)
    private val weightRaw = ByteArray(halfW * halfH)
    private val weight = ByteArray(halfW * halfH)

    var framesMerged = 1
        private set

    /** Rumore tipico (livelli su 255) della differenza tra due scatti, misurato sulla scena. */
    var measuredNoise = 0f
        private set

    init {
        require(width >= 256 && height >= 256) { "Immagine troppo piccola per la fusione" }
    }

    fun setReference(source: PixelSource) {
        val w = width
        pool.rows(height, BAND) { top, rows ->
            val buffer = IntArray(rows * w)
            source.readRows(top, rows, buffer)
            val base = top * w
            val full = fullWeight.toLong()
            for (i in 0 until rows * w) {
                acc[base + i] = expand16(buffer[i]) * full
            }
            fillHalf(buffer, top, rows, refHalf, refSoft)
        }
        moves.halve(refSoft, moves.refLevels[0])
        moves.shrink(moves.refLevels)
        framesMerged = 1
    }

    /** Allinea [source] alla foto di riferimento e la somma dove coincide. */
    fun addFrame(source: PixelSource): FrameReport {
        val w = width
        pool.rows(height, BAND) { top, rows ->
            val buffer = IntArray(rows * w)
            source.readRows(top, rows, buffer)
            fillHalf(buffer, top, rows, altHalf, altSoft)
        }
        moves.halve(altSoft, moves.altLevels[0])
        moves.shrink(moves.altLevels)
        moves.align()

        val shiftX = moves.affine[0]
        val shiftY = moves.affine[3]
        val rotation = moves.rotationDeg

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
        pool.rows(height, BAND) { top, rows ->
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
        return grainTable(hist)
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
        pool.close()
    }

    // ---------------------------------------------------------------- piramide

    private fun fillHalf(rgb: IntArray, top: Int, rows: Int, half: IntArray, luma: BurstAligner.Plane) {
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
                moves.motionAt(x * 2f + 0.5f, y * 2f + 0.5f, m)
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
        val bands = pool.bands(hh, 48)
        val histLuma = Array(bands.size) { IntArray(NOISE_BINS * 256) }
        val histChroma = Array(bands.size) { IntArray(NOISE_BINS * 256) }
        val histTexture = Array(bands.size) { IntArray(NOISE_BINS * 256) }
        val blocksX = hw / 8
        val blocks = FloatArray(blocksX * (hh / 8 + 1))

        // 1. Differenze su 3x3 (6x6 pixel veri): media con segno per luminosità e colore, media senza segno per la trama
        //    (una scritta spostata di un pixel ha media quasi nulla, ma le singole differenze sono grandi)
        pool.run(bands) { index, first, count ->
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
        if (!moves.sameScene(blocks, fullBlocks)) return 0f

        // 2. Rumore per fascia di luminosità: la mediana ignora ciò che si muove
        val noiseLuma = noisePerBin(histLuma)
        val noiseChroma = noisePerBin(histChroma)
        val noiseTexture = noisePerBin(histTexture)
        measuredNoise = max(measuredNoise, noiseLuma[4] / DIFF_SCALE)

        // 3. Peso grezzo, poi margine di sicurezza attorno a ciò che si muove e bordo sfumato
        val full = fullWeight
        val refLuma = refSoft.data
        pool.run(bands) { _, first, count ->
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
        pool.run(bands) { index, first, count ->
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
            moves.motionAt((x + 1.5f) * 2f + 0.5f, y * 2f + 0.5f, m)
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

    // ------------------------------------------------------------------- media

    private fun accumulate(source: PixelSource, gains: FloatArray) {
        val w = width
        val lutR = gainLut(gains[0], 42)
        val lutG = gainLut(gains[1], 21)
        val lutB = gainLut(gains[2], 0)
        pool.rows(height, BAND) { top, rows ->
            val m = FloatArray(2)
            // Quali righe dell'altro scatto servono per questa fascia
            var low = Float.MAX_VALUE
            var high = -Float.MAX_VALUE
            for (row in intArrayOf(0, rows / 2, rows - 1)) {
                var x = 0
                while (x < w) {
                    moves.motionAt(x.toFloat(), (top + row).toFloat(), m)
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
                moves.motionAt(x + (n - 1) * 0.5f, y.toFloat(), m)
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

    companion object {
        private const val BAND = 64             // righe per lavoro, sempre pari
        private const val RUN = 8               // pixel che condividono lo stesso spostamento
        private const val NEIGHBOR_RADIUS = 6   // a 1/2: 13x13 punti attorno, circa 26 pixel veri
        internal const val NOISE_BINS = 16
        private const val TEXTURE_LIMIT = 1.35f // rispetto alla mediana moltiplicata per 1,48, come le altre fasce
        internal const val DIFF_SCALE = 4f       // differenze salvate a quarti di livello
        private const val DIFF_SCALE_9 = DIFF_SCALE / 9f
        internal const val MIN_STATIC_FRACTION = 0.28f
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

        /** Scarto tipico per ogni fascia di luminosità, nelle unità di [diffLuma]. Quelle con meno di [enough] punti prendono dai vicini. */
        internal fun noisePerBin(parts: Array<IntArray>, enough: Int = 400): FloatArray {
            val out = FloatArray(NOISE_BINS + 1) { -1f }
            for (bin in 0 until NOISE_BINS) {
                var total = 0L
                for (p in parts) for (v in 0 until 256) total += p[bin * 256 + v]
                if (total < enough) continue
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

        /** Grana per ogni livello di luminosità (0..255) da quanto ogni punto si scosta dai vicini, contato per fascia di luminosità. */
        internal fun grainTable(hist: IntArray): FloatArray {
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

        /** Memoria Java necessaria, per rinunciare prima invece di esaurirla. */
        fun requiredBytes(width: Int, height: Int): Long {
            val pixels = width.toLong() * height
            // somme (8 byte) + metà risoluzione (2 immagini, 2 piramidi, 5 mappe) + fasce di lavoro
            return pixels * 8 + pixels / 4 * (4 + 4 + 6 + 6 + 5) + 24_000_000L
        }
    }
}
