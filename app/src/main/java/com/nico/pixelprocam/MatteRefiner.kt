package com.nico.pixelprocam

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Contorno del soggetto a piena risoluzione, capelli compresi.
 *
 * La rete che riconosce il soggetto lavora in piccolo: ingrandire la sua maschera dà un bordo a gradini largo 8-16
 * pixel. Qui si impara in ogni zona quale combinazione di colori separa il soggetto dallo sfondo (guided filter a tre
 * canali, due passaggi) e la si applica ai pixel veri della foto.
 */
class MatteRefiner private constructor(
    private val w: Int,
    private val h: Int,
    private val coefR: FloatArray,
    private val coefG: FloatArray,
    private val coefB: FloatArray,
    private val offset: FloatArray,
    private val small: Array<FloatArray>
) {

    /**
     * Riquadri dove il colore non conta più: [BACKGROUND] e [SUBJECT] sono certi qualunque pixel ci cada dentro, e sono quasi tutta la foto.
     * Il conto vero serve solo a capelli e bordi.
     */
    private val sure: ByteArray by lazy {
        val low = FloatArray(w * h) { offset[it] + min(0f, coefR[it]) + min(0f, coefG[it]) + min(0f, coefB[it]) }
        val high = FloatArray(w * h) { offset[it] + max(0f, coefR[it]) + max(0f, coefG[it]) + max(0f, coefB[it]) }
        val out = ByteArray(w * h)
        for (y in 0 until h - 1) for (x in 0 until w - 1) {
            val i = y * w + x
            val j = i + w
            out[i] = when {
                max(max(high[i], high[i + 1]), max(high[j], high[j + 1])) <= LAST_LOW -> BACKGROUND
                min(min(low[i], low[i + 1]), min(low[j], low[j + 1])) >= LAST_HIGH -> SUBJECT
                else -> MIXED
            }
        }
        out
    }

    /** Lo spazio che serve ad [alphaRow], da tenere da una riga all'altra. */
    fun rowWork(): FloatArray = FloatArray(4 * w)

    /** Trasparenza (1 = soggetto, 0 = sfondo) di una riga della foto. */
    fun alphaRow(argb: IntArray, argbOffset: Int, y: Int, fullW: Int, fullH: Int, out: FloatArray, work: FloatArray = rowWork()) {
        val fy = ((y + 0.5f) * h / fullH - 0.5f).coerceIn(0f, h - 1f)
        val y0 = min(fy.toInt(), h - 2)
        val ty = fy - y0
        val a = y0 * w
        val b = a + w
        for (i in 0 until w) {
            work[i] = coefR[a + i] + (coefR[b + i] - coefR[a + i]) * ty
            work[w + i] = coefG[a + i] + (coefG[b + i] - coefG[a + i]) * ty
            work[2 * w + i] = coefB[a + i] + (coefB[b + i] - coefB[a + i]) * ty
            work[3 * w + i] = offset[a + i] + (offset[b + i] - offset[a + i]) * ty
        }
        val scaleX = w / fullW.toFloat()
        var x = 0
        for (cell in 0 until w - 1) {
            // I pixel della foto fino alla colonna dopo
            val end = if (cell == w - 2) fullW else min(fullW, ceil((cell + 1.5f) / scaleX - 0.5f).toInt())
            when (sure[a + cell]) {
                BACKGROUND -> while (x < end) out[x++] = 0f
                SUBJECT -> while (x < end) out[x++] = 1f
                else -> {
                    val r0 = work[cell]
                    val g0 = work[w + cell]
                    val b0 = work[2 * w + cell]
                    val c0 = work[3 * w + cell]
                    val dr = work[cell + 1] - r0
                    val dg = work[w + cell + 1] - g0
                    val db = work[2 * w + cell + 1] - b0
                    val dc = work[3 * w + cell + 1] - c0
                    while (x < end) {
                        val tx = ((x + 0.5f) * scaleX - 0.5f - cell).coerceIn(0f, 1f)
                        val p = argb[argbOffset + x]
                        val v = ((r0 + dr * tx) * ((p shr 16) and 0xFF) + (g0 + dg * tx) * ((p shr 8) and 0xFF) +
                            (b0 + db * tx) * (p and 0xFF)) * (1f / 255f) + c0 + dc * tx
                        out[x++] = stretch(v, LAST_LOW, LAST_HIGH)
                    }
                }
            }
        }
    }

    /** La stessa trasparenza in piccolo, per sapere quali zone dello sfondo sono sporche di soggetto. */
    fun alphaMap(targetW: Int, targetH: Int): FloatArray {
        val out = FloatArray(targetW * targetH)
        for (y in 0 until targetH) {
            val fy = ((y + 0.5f) * h / targetH - 0.5f).coerceIn(0f, h - 1f)
            val y0 = min(fy.toInt(), h - 2)
            val ty = fy - y0
            for (x in 0 until targetW) {
                val fx = ((x + 0.5f) * w / targetW - 0.5f).coerceIn(0f, w - 1f)
                val x0 = min(fx.toInt(), w - 2)
                val tx = fx - x0
                val top = at(y0 * w + x0) * (1f - tx) + at(y0 * w + x0 + 1) * tx
                val bottom = at((y0 + 1) * w + x0) * (1f - tx) + at((y0 + 1) * w + x0 + 1) * tx
                out[y * targetW + x] = top * (1f - ty) + bottom * ty
            }
        }
        return out
    }

    private fun at(i: Int): Float = stretch(
        coefR[i] * small[0][i] + coefG[i] * small[1][i] + coefB[i] * small[2][i] + offset[i], LAST_LOW, LAST_HIGH
    )

    companion object {
        private const val WORK_SIZE = 768
        private const val LAST_LOW = 0.05f
        private const val LAST_HIGH = 0.90f
        private const val BACKGROUND: Byte = 0
        private const val SUBJECT: Byte = 1
        private const val MIXED: Byte = 2

        /**
         * [mask] è la maschera della rete ([maskW] x [maskH], 1 = soggetto) e [source] la foto intera, letta a fasce.
         */
        fun build(
            fullW: Int, fullH: Int, source: BurstFusion.PixelSource, mask: FloatArray, maskW: Int, maskH: Int
        ): MatteRefiner {
            val scale = min(1f, WORK_SIZE / max(fullW, fullH).toFloat())
            val w = (fullW * scale).roundToInt().coerceAtLeast(8)
            val h = (fullH * scale).roundToInt().coerceAtLeast(8)
            val small = shrink(fullW, fullH, w, h, source)
            var p = resize(mask, maskW, maskH, w, h)
            // Primo passaggio largo per raggiungere i ciuffi che la rete non vede, secondo stretto per il bordo
            val wide = guided(small, p, w, h, 24, 1e-4f)
            p = FloatArray(w * h) { i ->
                stretch(
                    wide[0][i] * small[0][i] + wide[1][i] * small[1][i] + wide[2][i] * small[2][i] + wide[3][i],
                    0.05f, 0.85f
                )
            }
            val fine = guided(small, p, w, h, 10, 5e-5f)
            return MatteRefiner(w, h, fine[0], fine[1], fine[2], fine[3], small)
        }

        private fun stretch(v: Float, low: Float, high: Float): Float {
            val t = (v - low) / (high - low)
            return if (t <= 0f) 0f else if (t >= 1f) 1f else t
        }

        /** Riduzione con media di area: niente scalettature, i colori sono la vera media dei pixel sottostanti. */
        private fun shrink(
            fullW: Int, fullH: Int, w: Int, h: Int, source: BurstFusion.PixelSource
        ): Array<FloatArray> {
            val out = Array(3) { FloatArray(w * h) }
            PhotoWorkers.rows(h, 32) { top, rows ->
                val first = (top.toLong() * fullH / h).toInt()
                val last = ((top + rows).toLong() * fullH / h).toInt().coerceAtLeast(first + 1)
                val pixels = IntArray((last - first) * fullW)
                source.readRows(first, last - first, pixels)
                for (y in top until top + rows) {
                    val y0 = (y.toLong() * fullH / h).toInt()
                    val y1 = ((y + 1).toLong() * fullH / h).toInt().coerceAtLeast(y0 + 1)
                    for (x in 0 until w) {
                        val x0 = (x.toLong() * fullW / w).toInt()
                        val x1 = ((x + 1).toLong() * fullW / w).toInt().coerceAtLeast(x0 + 1)
                        var r = 0
                        var g = 0
                        var b = 0
                        for (yy in y0 until y1) {
                            val o = (yy - first) * fullW
                            for (xx in x0 until x1) {
                                val px = pixels[o + xx]
                                r += (px shr 16) and 0xFF
                                g += (px shr 8) and 0xFF
                                b += px and 0xFF
                            }
                        }
                        val k = 1f / (255f * (y1 - y0) * (x1 - x0))
                        out[0][y * w + x] = r * k
                        out[1][y * w + x] = g * k
                        out[2][y * w + x] = b * k
                    }
                }
            }
            return out
        }

        private fun resize(src: FloatArray, sw: Int, sh: Int, w: Int, h: Int): FloatArray {
            if (sw == w && sh == h) return src.copyOf()
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                val fy = ((y + 0.5f) * sh / h - 0.5f).coerceIn(0f, sh - 1f)
                val y0 = min(fy.toInt(), sh - 2)
                val ty = fy - y0
                for (x in 0 until w) {
                    val fx = ((x + 0.5f) * sw / w - 0.5f).coerceIn(0f, sw - 1f)
                    val x0 = min(fx.toInt(), sw - 2)
                    val tx = fx - x0
                    val i = y0 * sw + x0
                    val top = src[i] + (src[i + 1] - src[i]) * tx
                    val bottom = src[i + sw] + (src[i + sw + 1] - src[i + sw]) * tx
                    out[y * w + x] = top + (bottom - top) * ty
                }
            }
            return out
        }

        /** Guided filter a colori (He et al.): ritorna i coefficienti per rosso, verde e blu e il termine noto. */
        private fun guided(rgb: Array<FloatArray>, p: FloatArray, w: Int, h: Int, radius: Int, eps: Float): Array<FloatArray> {
            val n = w * h
            val r = rgb[0]
            val g = rgb[1]
            val b = rgb[2]
            val mr = r.copyOf()
            val mg = g.copyOf()
            val mb = b.copyOf()
            val mp = p.copyOf()
            val rp = FloatArray(n) { r[it] * p[it] }
            val gp = FloatArray(n) { g[it] * p[it] }
            val bp = FloatArray(n) { b[it] * p[it] }
            val rr = FloatArray(n) { r[it] * r[it] }
            val rg = FloatArray(n) { r[it] * g[it] }
            val rb = FloatArray(n) { r[it] * b[it] }
            val gg = FloatArray(n) { g[it] * g[it] }
            val gb = FloatArray(n) { g[it] * b[it] }
            val bb = FloatArray(n) { b[it] * b[it] }
            PhotoWorkers.each(listOf(mr, mg, mb, mp, rp, gp, bp, rr, rg, rb, gg, gb, bb)) { a ->
                PortraitDepthMapEngine.boxFilterInPlace(a, FloatArray(n), w, h, radius)
            }
            val ar = FloatArray(n)
            val ag = FloatArray(n)
            val ab = FloatArray(n)
            val c = FloatArray(n)
            PhotoWorkers.rows(h, 64) { top, rows ->
                for (i in top * w until (top + rows) * w) {
                    val covR = (rp[i] - mr[i] * mp[i]).toDouble()
                    val covG = (gp[i] - mg[i] * mp[i]).toDouble()
                    val covB = (bp[i] - mb[i] * mp[i]).toDouble()
                    val s00 = (rr[i] - mr[i] * mr[i] + eps).toDouble()
                    val s01 = (rg[i] - mr[i] * mg[i]).toDouble()
                    val s02 = (rb[i] - mr[i] * mb[i]).toDouble()
                    val s11 = (gg[i] - mg[i] * mg[i] + eps).toDouble()
                    val s12 = (gb[i] - mg[i] * mb[i]).toDouble()
                    val s22 = (bb[i] - mb[i] * mb[i] + eps).toDouble()
                    val i00 = s11 * s22 - s12 * s12
                    val i01 = s02 * s12 - s01 * s22
                    val i02 = s01 * s12 - s02 * s11
                    val det = s00 * i00 + s01 * i01 + s02 * i02
                    if (det > 1e-18) {
                        val inv = 1.0 / det
                        val i11 = s00 * s22 - s02 * s02
                        val i12 = s01 * s02 - s00 * s12
                        val i22 = s00 * s11 - s01 * s01
                        ar[i] = ((i00 * covR + i01 * covG + i02 * covB) * inv).toFloat()
                        ag[i] = ((i01 * covR + i11 * covG + i12 * covB) * inv).toFloat()
                        ab[i] = ((i02 * covR + i12 * covG + i22 * covB) * inv).toFloat()
                    }
                    c[i] = mp[i] - ar[i] * mr[i] - ag[i] * mg[i] - ab[i] * mb[i]
                }
            }
            PhotoWorkers.each(listOf(ar, ag, ab, c)) { a ->
                PortraitDepthMapEngine.boxFilterInPlace(a, FloatArray(n), w, h, radius)
            }
            return arrayOf(ar, ag, ab, c)
        }
    }
}
