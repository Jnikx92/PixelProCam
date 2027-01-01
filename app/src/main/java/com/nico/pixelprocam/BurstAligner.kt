package com.nico.pixelprocam

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** I thread di una fusione: il lavoro si divide in fasce di righe. */
internal class FusionPool(threads: Int) : AutoCloseable {
    private val pool: ExecutorService = Executors.newFixedThreadPool(threads.coerceAtLeast(1)) { task ->
        Thread(task, "gcampro-fusione").apply { isDaemon = true }
    }

    /** [total] righe in fasce da [band]: prima riga e quante. */
    fun bands(total: Int, band: Int): List<IntArray> {
        val out = ArrayList<IntArray>()
        var top = 0
        while (top < total) {
            val rows = min(band, total - top)
            out.add(intArrayOf(top, rows))
            top += rows
        }
        return out
    }

    fun run(bands: List<IntArray>, body: (index: Int, first: Int, count: Int) -> Unit) {
        val futures = bands.mapIndexed { i, b -> pool.submit(Callable { body(i, b[0], b[1]) }) }
        for (f in futures) f.get()
    }

    fun rows(total: Int, band: Int, body: (top: Int, rows: Int) -> Unit) = run(bands(total, band)) { _, first, count -> body(first, count) }

    override fun close() {
        pool.shutdownNow()
    }
}

/**
 * Di quanto si è spostato uno scatto rispetto a quello di riferimento (Kotlin puro): un movimento di tutta l'immagine, con rotazione e
 * scala, più una griglia di piccole correzioni. Lavora su miniature in bianco e nero, da un quarto della misura in giù: gliele dà la
 * fusione, che sia quella del processore ([BurstFusion]) o quella del processore grafico ([FusionGl]).
 */
internal class BurstAligner(val width: Int, val height: Int, private val pool: FusionPool) {

    class Plane(val w: Int, val h: Int) {
        val data = FloatArray(w * h)
    }

    /** La luminosità (0..255) a 1/4, 1/8, 1/16 e 1/32. Chi usa la classe riempie la prima, al resto pensa [shrink]. */
    val refLevels = ArrayList<Plane>()
    val altLevels = ArrayList<Plane>()

    val gridW = max(2, (width + TILE_FULL - 1) / TILE_FULL + 1)
    val gridH = max(2, (height + TILE_FULL - 1) / TILE_FULL + 1)
    /** Le correzioni in ogni punto della griglia, uno ogni [TILE_FULL] pixel. */
    var gridDx = FloatArray(gridW * gridH)
        private set
    var gridDy = FloatArray(gridW * gridH)
        private set

    // Movimento globale in pixel a piena risoluzione, con coordinate centrate e normalizzate
    val centerX = (width - 1) * 0.5f
    val centerY = (height - 1) * 0.5f
    val norm = 1f / max(width, height).toFloat()
    var affine = FloatArray(6)
        private set

    val rotationDeg: Float get() = Math.toDegrees(((affine[4] - affine[2]) * 0.5f * norm).toDouble()).toFloat()

    init {
        var w = width / 4
        var h = height / 4
        for (level in 1..LEVELS) {
            refLevels.add(Plane(w, h))
            altLevels.add(Plane(w, h))
            w /= 2
            h /= 2
        }
    }

    /** La prima miniatura è pronta: si fanno le altre. */
    fun shrink(levels: List<Plane>) {
        for (i in 1 until levels.size) halve(levels[i - 1], levels[i])
    }

    fun halve(src: Plane, dst: Plane) = pool.rows(dst.h, 64) { top, rows ->
        for (y in top until top + rows) {
            val a = y * 2 * src.w
            val b = a + src.w
            val o = y * dst.w
            for (x in 0 until dst.w) {
                val sx = x * 2
                dst.data[o + x] = 0.25f * (src.data[a + sx] + src.data[a + sx + 1] + src.data[b + sx] + src.data[b + sx + 1])
            }
        }
    }

    /** Trova il movimento tra le due serie di miniature. */
    fun align() {
        val brightness = brightnessRatio()
        estimateGlobalMotion(brightness)
        refineTiles(brightness)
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
        pool.rows(radiusY * 2 + 1, 4) { first, count ->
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
            for (level in top - 1 downTo 1) {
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
            val cost = shiftedCost(refLevels[1], altLevels[1], dx, dy, brightness)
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
                lucasKanadeAffine(1, scale3, 5, 2, brightness)
                val left = lucasKanadeAffine(0, 4f, 3, 3, brightness) * (1f + 0.002f * (abs(c[0]) + abs(c[1])))
                if (left < least) {
                    least = left
                    chosen = c
                }
            }
        }

        // 3. Traslazione + rotazione + scala con precisione sotto il pixel, a 1/8 e poi a 1/4
        affine = floatArrayOf(chosen[0] * scale3, 0f, 0f, chosen[1] * scale3, 0f, 0f)
        lucasKanadeAffine(1, scale3, 10, 1, brightness)
        lucasKanadeAffine(0, 4f, 5, 2, brightness)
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
            val bands = pool.bands(h - 2, 32)
            val partial = Array(bands.size) { DoubleArray(30) }
            pool.run(bands) { index, first, count ->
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
        val level = 0 // 1/4 di risoluzione
        val scale = 4f
        val offset = 1.5f
        val r = refLevels[level]
        val a = altLevels[level]
        val dx = FloatArray(gridW * gridH)
        val dy = FloatArray(gridW * gridH)
        val confidence = FloatArray(gridW * gridH)
        pool.rows(gridH, 2) { first, count ->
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
        val r = refLevels[1]
        val a = altLevels[1]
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
    fun motionAt(x: Float, y: Float, out: FloatArray) {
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
    fun sameScene(blocks: FloatArray, used: Int): Boolean {
        val coarse = refLevels[2].data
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

    companion object {
        private const val LEVELS = 4            // da 1/4 a 1/32
        const val TILE_FULL = 64                // passo della griglia locale, a piena risoluzione
        private const val TILE_WINDOW = 13      // mezza finestra di ricerca, a 1/4
        private const val SEARCH_RADIUS = 16    // a 1/32: fino a 512 pixel di spostamento
        private const val SEARCH_WINDOW = 6     // mezza finestra della ricerca locale, a 1/8
        private const val SEARCH_STEPS = 4      // passi della ricerca locale, a 1/8
    }
}
