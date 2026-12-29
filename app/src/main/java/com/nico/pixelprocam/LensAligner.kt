package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Misura di quanto si sposta l'inquadratura quando il telefono passa da una lente all'altra (Kotlin puro).
 *
 * Le lenti guardano la scena da punti diversi: nel video girato sul Pixel 11 Pro XL il cambio sposta l'immagine
 * fino al 44% della larghezza in un solo fotogramma. Qui si confrontano due miniature della stessa scena e si trova lo
 * spostamento che le fa combaciare, così il mirino può partire allineato e scivolare piano nella posizione vera.
 */
class LensAligner(val windowW: Int, val windowH: Int) {

    companion object {
        /** L'immagine più ampia viene letta con un margine del 25% per lato, se la lente lo copre. */
        const val CANVAS = 1.5f
        private const val MID = 3
        private const val COARSE = 2 // rispetto al livello medio: in tutto 1/6 della finestra
        private const val MAX_SHIFT = 0.46f
        private const val MIN_OVERLAP = 0.40f
        private const val MIN_TEXTURE = 2.2f
    }

    /**
     * Risultato: il punto che nella finestra stretta sta in x si trova, nell'immagine ampia, in x + shift
     * (frazioni della finestra). [scale] > 1 = la lente ampia ingrandisce un po' più del dichiarato.
     */
    class Match(
        val found: Boolean,
        val shiftX: Float,
        val shiftY: Float,
        val scale: Float,
        val score: Float,
        val second: Float,
        /** Luminosità media rosso, verde, blu della zona in comune: finestra stretta e immagine ampia. */
        val narrowRgb: FloatArray,
        val wideRgb: FloatArray
    )

    val canvasW: Int = (windowW * CANVAS).toInt()
    val canvasH: Int = (windowH * CANVAS).toInt()
    private val padX = (canvasW - windowW) / 2
    private val padY = (canvasH - windowH) / 2

    private class Plane(val w: Int, val h: Int) {
        val v = FloatArray(w * h)
        val ok = FloatArray(w * h)
    }

    private val narrow = Plane(windowW, windowH)
    private val wide = Plane(canvasW, canvasH)
    private val narrowMid = Plane(windowW / MID, windowH / MID)
    private val wideMid = Plane(canvasW / MID, canvasH / MID)
    private val narrowLow = Plane(narrowMid.w / COARSE, narrowMid.h / COARSE)
    private val wideLow = Plane(wideMid.w / COARSE, wideMid.h / COARSE)

    /** Miniature RGBA. Nell'immagine ampia alfa = 0 vuol dire "fuori da ciò che la lente vede". */
    fun match(narrowRgba: ByteArray, wideRgba: ByteArray): Match {
        load(narrowRgba, narrow)
        load(wideRgba, wide)
        shrink(narrow, narrowMid, MID)
        shrink(wide, wideMid, MID)
        shrink(narrowMid, narrowLow, COARSE)
        shrink(wideMid, wideLow, COARSE)

        val texture = deviation(narrowMid)
        val rx = (narrowLow.w * MAX_SHIFT).toInt()
        val ry = (narrowLow.h * MAX_SHIFT).toInt()
        val pxLow = (wideLow.w - narrowLow.w) / 2
        val pyLow = (wideLow.h - narrowLow.h) / 2
        val cols = 2 * rx + 1
        val scores = FloatArray(cols * (2 * ry + 1))
        for (dy in -ry..ry) for (dx in -rx..rx) {
            scores[(dy + ry) * cols + dx + rx] = ncc(narrowLow, wideLow, 0, 0, narrowLow.w, narrowLow.h, pxLow + dx, pyLow + dy)
        }

        // Le tre posizioni migliori e lontane tra loro si ricontrollano a risoluzione doppia
        val pxMid = (wideMid.w - narrowMid.w) / 2
        val pyMid = (wideMid.h - narrowMid.h) / 2
        var best = -2f
        var second = -2f
        var bx = 0
        var by = 0
        val apart = max(2, narrowLow.w / 8)
        repeat(3) {
            var top = -2f
            var tx = 0
            var ty = 0
            for (dy in -ry..ry) for (dx in -rx..rx) {
                val s = scores[(dy + ry) * cols + dx + rx]
                if (s > top) {
                    top = s
                    tx = dx
                    ty = dy
                }
            }
            if (top <= -1.5f) return@repeat
            for (dy in max(-ry, ty - apart)..min(ry, ty + apart)) for (dx in max(-rx, tx - apart)..min(rx, tx + apart)) {
                scores[(dy + ry) * cols + dx + rx] = -2f
            }
            var s2 = -2f
            var x2 = 0
            var y2 = 0
            for (dy in ty * COARSE - 2..ty * COARSE + 2) for (dx in tx * COARSE - 2..tx * COARSE + 2) {
                val s = ncc(narrowMid, wideMid, 0, 0, narrowMid.w, narrowMid.h, pxMid + dx, pyMid + dy)
                if (s > s2) {
                    s2 = s
                    x2 = dx
                    y2 = dy
                }
            }
            if (s2 > best) {
                second = best
                best = s2
                bx = x2
                by = y2
            } else if (s2 > second) {
                second = s2
            }
        }

        // Rifinitura a piena risoluzione, con la frazione di pixel ricavata dalla curva dei punteggi
        val fine = refine(bx * MID, by * MID, 3, 0, 0, windowW, windowH)
        val halfW = windowW / 2
        val halfH = windowH / 2
        var scale = 1f
        if (fine[2] > 0.5f) {
            // Metà sinistra contro metà destra, sopra contro sotto: se si spostano in modo diverso cambia l'ingrandimento
            val cx = fine[0].toInt()
            val cy = fine[1].toInt()
            val l = refine(cx, cy, 3, 0, 0, halfW, windowH)
            val r = refine(cx, cy, 3, halfW, 0, windowW, windowH)
            val t = refine(cx, cy, 3, 0, 0, windowW, halfH)
            val b = refine(cx, cy, 3, 0, halfH, windowW, windowH)
            var sum = 0f
            var n = 0
            if (l[2] > 0.6f && r[2] > 0.6f) {
                sum += (r[0] - l[0]) / halfW
                n++
            }
            if (t[2] > 0.6f && b[2] > 0.6f) {
                sum += (b[1] - t[1]) / halfH
                n++
            }
            if (n > 0) scale = (1f + sum / n).coerceIn(0.94f, 1.06f)
        }

        val narrowRgb = FloatArray(3)
        val wideRgb = FloatArray(3)
        averages(narrowRgba, wideRgba, Math.round(fine[0]), Math.round(fine[1]), narrowRgb, wideRgb)
        val sx = fine[0] / windowW
        val sy = fine[1] / windowH
        val far = max(abs(sx), abs(sy)) > 0.20f
        val found = texture >= MIN_TEXTURE && fine[2] >= (if (far) 0.84f else 0.78f) &&
            best - second >= (if (far) 0.05f else 0.03f)
        return Match(found, sx, sy, if (found) scale else 1f, fine[2], second, narrowRgb, wideRgb)
    }

    private fun load(rgba: ByteArray, p: Plane) {
        var q = 0
        for (i in p.v.indices) {
            val r = rgba[q].toInt() and 255
            val g = rgba[q + 1].toInt() and 255
            val b = rgba[q + 2].toInt() and 255
            p.ok[i] = if ((rgba[q + 3].toInt() and 255) > 127) 1f else 0f
            p.v[i] = 0.299f * r + 0.587f * g + 0.114f * b
            q += 4
        }
    }

    private fun shrink(from: Plane, to: Plane, k: Int) {
        for (y in 0 until to.h) for (x in 0 until to.w) {
            var s = 0f
            var ok = 0f
            for (j in 0 until k) {
                var i = (y * k + j) * from.w + x * k
                repeat(k) {
                    s += from.v[i]
                    ok += from.ok[i]
                    i++
                }
            }
            to.v[y * to.w + x] = s / (k * k)
            to.ok[y * to.w + x] = if (ok >= k * k - 0.5f) 1f else 0f
        }
    }

    private fun deviation(p: Plane): Float {
        var s = 0.0
        var s2 = 0.0
        for (v in p.v) {
            s += v
            s2 += v * v
        }
        val n = p.v.size
        return sqrt(max(0.0, s2 / n - (s / n) * (s / n))).toFloat()
    }

    /** Somiglianza (-1..1) tra il riquadro [x0,x1)x[y0,y1) di [a] e [b] spostata di (ox, oy). */
    private fun ncc(a: Plane, b: Plane, x0: Int, y0: Int, x1: Int, y1: Int, ox: Int, oy: Int): Float {
        val fromX = max(x0, -ox)
        val toX = min(x1, b.w - ox)
        val fromY = max(y0, -oy)
        val toY = min(y1, b.h - oy)
        if (toX - fromX < 3 || toY - fromY < 3) return -2f
        var n = 0f
        var sa = 0f
        var sb = 0f
        var saa = 0f
        var sbb = 0f
        var sab = 0f
        val av = a.v
        val bv = b.v
        val bo = b.ok
        for (y in fromY until toY) {
            var i = y * a.w + fromX
            var j = (y + oy) * b.w + fromX + ox
            for (x in fromX until toX) {
                val w = bo[j]
                val p = av[i] - 110f
                val q = (bv[j] - 110f) * w
                val pw = p * w
                n += w
                sa += pw
                sb += q
                saa += p * pw
                sbb += q * q
                sab += p * q
                i++
                j++
            }
        }
        if (n < MIN_OVERLAP * (x1 - x0) * (y1 - y0)) return -2f
        val va = saa - sa * sa / n
        val vb = sbb - sb * sb / n
        if (va < n * 0.6f || vb < n * 0.6f) return -1.2f
        return (sab - sa * sb / n) / sqrt(va * vb)
    }

    private fun refine(cx: Int, cy: Int, radius: Int, x0: Int, y0: Int, x1: Int, y1: Int): FloatArray {
        fun at(dx: Int, dy: Int) = ncc(narrow, wide, x0, y0, x1, y1, padX + dx, padY + dy)
        var best = -2f
        var bx = cx
        var by = cy
        // Prima a passi di due, poi i vicini: un terzo dei confronti di una ricerca completa
        for (dy in -radius - 1..radius + 1 step 2) for (dx in -radius - 1..radius + 1 step 2) {
            val s = at(cx + dx, cy + dy)
            if (s > best) {
                best = s
                bx = cx + dx
                by = cy + dy
            }
        }
        val mx = bx
        val my = by
        for (dy in -1..1) for (dx in -1..1) {
            if (dx == 0 && dy == 0) continue
            val s = at(mx + dx, my + dy)
            if (s > best) {
                best = s
                bx = mx + dx
                by = my + dy
            }
        }
        fun peak(l: Float, c: Float, r: Float): Float {
            val d = l - 2f * c + r
            return if (l <= -1f || r <= -1f || d > -1e-6f) 0f else (0.5f * (l - r) / d).coerceIn(-0.5f, 0.5f)
        }
        val fx = peak(at(bx - 1, by), best, at(bx + 1, by))
        val fy = peak(at(bx, by - 1), best, at(bx, by + 1))
        return floatArrayOf(bx + fx, by + fy, best)
    }

    private fun averages(a: ByteArray, b: ByteArray, dx: Int, dy: Int, outA: FloatArray, outB: FloatArray) {
        var n = 0
        val sa = LongArray(3)
        val sb = LongArray(3)
        for (y in 0 until windowH step 2) for (x in 0 until windowW step 2) {
            val u = x + padX + dx
            val v = y + padY + dy
            if (u < 0 || v < 0 || u >= canvasW || v >= canvasH) continue
            val i = (y * windowW + x) * 4
            val j = (v * canvasW + u) * 4
            if ((b[j + 3].toInt() and 255) < 128) continue
            for (c in 0..2) {
                sa[c] += (a[i + c].toInt() and 255).toLong()
                sb[c] += (b[j + c].toInt() and 255).toLong()
            }
            n++
        }
        for (c in 0..2) {
            outA[c] = if (n > 0) sa[c].toFloat() / n else 0f
            outB[c] = if (n > 0) sb[c].toFloat() / n else 0f
        }
    }
}
