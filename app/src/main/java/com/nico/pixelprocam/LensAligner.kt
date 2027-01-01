package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Confronta due miniature della stessa scena e misura di quanto l'una è spostata e ingrandita rispetto all'altra
 * (Kotlin puro).
 *
 * Il Pixel 11 Pro XL dichiara lo zoom di ogni fotogramma, ma non dice quando cambia lente, e l'ingrandimento vero può
 * essere diverso da quello dichiarato: nel video girato sul telefono il quadro a 1x è più largo dell'8%, quello a 5x del
 * 9%, e tra una lente e l'altra si sposta fino al 44% della larghezza. L'unico testimone affidabile è l'immagine.
 *
 * Prima si prova da vicino (due fotogrammi di fila quasi sempre combaciano già), poi si cerca lontano e a ingrandimenti
 * diversi su immagini piccolissime, infine si rifinisce fino a una frazione di pixel.
 *
 * Se la scena ha un bordo solo (un tetto contro il cielo, lo stipite di una porta) si può dire di quanto si è spostata
 * attraverso il bordo, non lungo di esso: ciò che non si vede si lascia a zero, invece di inventarlo.
 */
class LensAligner(val windowW: Int, val windowH: Int) {

    companion object {
        /** L'immagine più ampia viene letta con un margine del 25% per lato, se la lente lo copre. */
        const val CANVAS = 1.5f
        private const val MID = 3
        private const val COARSE = 2 // rispetto al livello medio: in tutto 1/6 della finestra
        private const val FAR_SHIFT = 0.46f
        private const val NEAR_SHIFT = 0.17f
        private const val SCALES = 4 // per parte
        private const val SCALE_STEP = 0.035f // in tutto ±14%
        private const val MAX_SCALE_LOG = 0.165f
        private const val MIN_OVERLAP = 0.40f
        private const val MIN_TEXTURE = 1.1f
        private const val RICH_TEXTURE = 2.2f
        private const val EASY = 0.93f
        // Quanto può essere incerta una misura, in frazioni della finestra, prima di considerarla inventata
        private const val DOUBT = 0.008f
        private const val SPREAD = 0.11
        /** Sotto questa differenza (ln) l'ingrandimento è lo stesso: è solo l'errore della misura. */
        private const val SAME_SCALE = 0.012f
        /** A parità di somiglianza (righe ripetute) vince lo spostamento più piccolo. */
        private const val DISTANCE_COST = 0.02f
    }

    /**
     * Risultato: il punto che nella finestra stretta sta in x (dal centro) si trova, nell'immagine ampia, in
     * x * scale + shift (frazioni della finestra). [scale] > 1 = la lente ampia ingrandisce più del dichiarato.
     */
    class Match(
        val found: Boolean,
        val shiftX: Float,
        val shiftY: Float,
        val scale: Float,
        val score: Float,
        val second: Float,
        /** Errore probabile dell'ingrandimento: sopra l'1% la scena non basta per misurarlo. */
        val scaleError: Float,
        /** False se lungo una direzione la scena è sempre uguale: lì lo spostamento non si conosce, ed è lasciato a zero. */
        val whole: Boolean,
        /** Se non è [whole]: la direzione (in pixel) lungo cui lo spostamento si è misurato. */
        val alongX: Float,
        val alongY: Float,
        /**
         * True se le due luminosità si possono confrontare: la posizione è nota, oppure la scena è quasi tutta di un colore
         * (un muro, il cielo, il buio) e allora non serve.
         */
        val light: Boolean,
        /** Luminosità media rosso, verde, blu della zona in comune: finestra stretta e immagine ampia. Se non è [light] sono
         * quelle della parte centrale, come se le due immagini combaciassero già: un'indicazione, non una misura. */
        val narrowRgb: FloatArray,
        val wideRgb: FloatArray,
        /** La scena ha troppo poco dettaglio per dire dove si è: nemmeno chi guarda si accorgerebbe di un piccolo scarto. */
        val weak: Boolean = false,
        /** L'immagine stretta ha dettagli quanto basta per essere riconosciuta, se nell'altra ci fosse. */
        val rich: Boolean = false
    )

    val canvasW: Int = (windowW * CANVAS).toInt()
    val canvasH: Int = (windowH * CANVAS).toInt()

    private class Plane(val w: Int, val h: Int) {
        val v = FloatArray(w * h)
        val ok = FloatArray(w * h)
        /** Luminosità senza le sfumature larghe: ombre e vignettatura cambiano da una lente all'altra, i dettagli no. */
        val d = FloatArray(w * h)
    }

    private val narrow = Plane(windowW, windowH)
    private val wide = Plane(canvasW, canvasH)
    private val narrowMid = Plane(windowW / MID, windowH / MID)
    private val wideMid = Plane(canvasW / MID, canvasH / MID)
    private val narrowLow = Plane(narrowMid.w / COARSE, narrowMid.h / COARSE)
    private val wideLow = Plane(wideMid.w / COARSE, wideMid.h / COARSE)
    private val template = FloatArray((narrowMid.w * 1.22f).toInt() * (narrowMid.h * 1.22f).toInt() + 64)
    private var templateW = 0
    private var templateH = 0

    /**
     * Posizione cercata: spostamento in pixel della finestra intera e ingrandimento in logaritmo. [score] = somiglianza;
     * [seen] = in quante direzioni la scena permette di misurare lo spostamento (0, 1 o 2).
     */
    private class Pose(
        var x: Float = 0f, var y: Float = 0f, var s: Float = 0f, var score: Float = -2f, var error: Float = 1f, var seen: Int = 0
    ) {
        var alongX = 1f
        var alongY = 0f
    }

    /**
     * Miniature RGBA. Nell'immagine ampia alfa = 0 vuol dire "fuori da ciò che la lente vede". [far] = le due immagini
     * possono venire da lenti diverse: si cerca anche molto lontano. [fine] = stessa lente e stesso zoom, e serve la misura più
     * precisa possibile dello spostamento: l'ingrandimento si guarda solo per accorgersi se non è vero.
     */
    fun match(narrowRgba: ByteArray, wideRgba: ByteArray, far: Boolean = true, fine: Boolean = false): Match {
        load(narrowRgba, narrow)
        load(wideRgba, wide)
        if (fine) {
            // A metà strada tra due punti la grana si compensa, e il conto finirebbe sempre lì: meglio toglierla prima
            soften(narrow)
            soften(wide)
        }
        shrink(narrow, narrowMid, MID)
        shrink(wide, wideMid, MID)
        detail(narrowMid, 6)
        detail(wideMid, 6)
        detail(narrow, 18)
        detail(wide, 18)

        val texture = deviation(narrowMid)
        var best = Pose()
        var second = -2f
        if (fine) {
            // Si parte già da vicino: bastano pochi giri, e il tempo conta a ogni fotogramma
            descend(narrowMid, wideMid, MID.toFloat(), 1, 4, best)
            if (best.score < EASY) best = Pose().also { polish(it) }
        } else {
            polish(best)
        }
        var easy = best.score >= EASY
        if (!easy) {
            shrink(narrowMid, narrowLow, COARSE)
            shrink(wideMid, wideLow, COARSE)
            detail(narrowLow, 3)
            detail(wideLow, 3)
            val tries = search(if (far) FAR_SHIFT else NEAR_SHIFT)
            for (p in tries) polish(p)
            tries.sortByDescending { it.score - DISTANCE_COST * max(abs(it.x) / windowW, abs(it.y) / windowH) }
            val top = tries.firstOrNull()
            if (top != null && top.score > best.score + 0.004f) {
                second = max(second, if (apart(top, best)) best.score else -2f)
                best = top
            }
            for (p in tries) if (p !== best && apart(p, best)) second = max(second, p.score)
            easy = best.score >= 0.97f
        }
        if (fine && best.score > 0.5f) {
            descend(narrow, wide, 1f, 2, 3, best)
            if (abs(best.s) < SAME_SCALE) {
                best.s = 0f
                descend(narrow, wide, 1f, 2, 3, best, scaling = false)
            }
            if (best.score > -1f) keepSeen(best)
        }

        val sx = best.x / windowW
        val sy = best.y / windowH
        val distant = max(abs(sx), abs(sy)) > 0.20f
        val found = texture >= MIN_TEXTURE && best.seen > 0 && best.score >= (if (distant) 0.70f else 0.62f) &&
            (easy || best.score - second >= (if (distant) 0.07f else 0.04f))
        val narrowRgb = FloatArray(3)
        val wideRgb = FloatArray(3)
        val light = if (found) {
            averages(narrowRgba, wideRgba, best, narrowRgb, wideRgb)
            true
        } else {
            val even = plain(narrowRgba, windowW, windowH, narrowRgb) && plain(wideRgba, canvasW, canvasH, wideRgb) && sameHue(narrowRgb, wideRgb)
            if (!even) averages(narrowRgba, wideRgba, Pose(), narrowRgb, wideRgb)
            even
        }
        return Match(
            found, sx, sy, if (found) exp(best.s) else 1f, best.score, second, best.error, best.seen == 2, best.alongX, best.alongY, light,
            narrowRgb, wideRgb, texture < MIN_TEXTURE || best.seen == 0, texture >= RICH_TEXTURE
        )
    }

    /**
     * Se la parte centrale dell'immagine, grande quanto la finestra, è quasi tutta dello stesso colore lo scrive in [out].
     * Un bordo o un oggetto che ne occupa meno di metà non lo cambia.
     */
    private fun plain(rgba: ByteArray, w: Int, h: Int, out: FloatArray): Boolean {
        val left = (w - windowW) / 2
        val top = (h - windowH) / 2
        val levels = Array(3) { IntArray(256) }
        var n = 0
        for (y in top until top + windowH step 2) for (x in left until left + windowW step 2) {
            val i = (y * w + x) * 4
            if ((rgba[i + 3].toInt() and 255) < 128) continue
            for (c in 0..2) levels[c][rgba[i + c].toInt() and 255]++
            n++
        }
        if (n < windowW * windowH / 8) return false
        val usual = IntArray(3) { c ->
            var before = 0
            var v = 0
            while (before + levels[c][v] <= n / 2) before += levels[c][v++]
            v
        }
        val sum = LongArray(3)
        var same = 0
        for (y in top until top + windowH step 2) for (x in left until left + windowW step 2) {
            val i = (y * w + x) * 4
            if ((rgba[i + 3].toInt() and 255) < 128) continue
            if ((0..2).any { c -> abs((rgba[i + c].toInt() and 255) - usual[c]) > 5 + usual[c] / 12 }) continue
            for (c in 0..2) sum[c] += (rgba[i + c].toInt() and 255).toLong()
            same++
        }
        if (same < n * 0.6f) return false
        for (c in 0..2) out[c] = sum[c].toFloat() / same
        return true
    }

    /** Un'esposizione diversa cambia i tre colori insieme; se cambiano ognuno per conto suo è un'altra superficie. */
    private fun sameHue(a: FloatArray, b: FloatArray): Boolean {
        val r = FloatArray(3) { c -> ln((a[c] + 4f) / (b[c] + 4f)) }
        return maxOf(r[0], r[1], r[2]) - minOf(r[0], r[1], r[2]) < 0.4f
    }

    private fun apart(a: Pose, b: Pose) =
        max(abs(a.x - b.x) / windowW, abs(a.y - b.y) / windowH) > 0.06f || abs(a.s - b.s) > 0.06f

    /** Le posizioni più promettenti, a risoluzione minima: per ogni ingrandimento, tutti gli spostamenti possibili. */
    private fun search(reach: Float): ArrayList<Pose> {
        val rx = max(2, (narrowLow.w * reach).toInt())
        val ry = max(2, (narrowLow.h * reach).toInt())
        val cols = 2 * rx + 1
        val rows = 2 * ry + 1
        val scores = FloatArray((2 * SCALES + 1) * cols * rows)
        for (k in -SCALES..SCALES) {
            resize(narrowLow, exp(k * SCALE_STEP))
            val left = Math.floorDiv(wideLow.w - templateW, 2)
            val top = Math.floorDiv(wideLow.h - templateH, 2)
            var i = (k + SCALES) * cols * rows
            for (dy in -ry..ry) for (dx in -rx..rx) scores[i++] = ncc(wideLow, left + dx, top + dy)
        }
        val unit = MID * COARSE
        val out = ArrayList<Pose>(4)
        val gapX = max(2, narrowLow.w / 8)
        val gapY = max(2, narrowLow.h / 8)
        repeat(4) {
            var at = -1
            var top = -1.4f
            for (i in scores.indices) if (scores[i] > top) {
                top = scores[i]
                at = i
            }
            if (at < 0) return@repeat
            val k = at / (cols * rows) - SCALES
            val dy = (at % (cols * rows)) / cols - ry
            val dx = (at % (cols * rows)) % cols - rx
            for (kk in max(-SCALES, k - 2)..min(SCALES, k + 2)) for (yy in max(-ry, dy - gapY)..min(ry, dy + gapY)) {
                val row = (kk + SCALES) * cols * rows + (yy + ry) * cols + rx
                for (xx in max(-rx, dx - gapX)..min(rx, dx + gapX)) scores[row + xx] = -2f
            }
            val tw = (narrowLow.w * exp(k * SCALE_STEP)).toInt()
            val th = (narrowLow.h * exp(k * SCALE_STEP)).toInt()
            val p = Pose(
                (Math.floorDiv(wideLow.w - tw, 2) + dx + (tw - wideLow.w) / 2f) * unit,
                (Math.floorDiv(wideLow.h - th, 2) + dy + (th - wideLow.h) / 2f) * unit, k * SCALE_STEP
            )
            closer(p)
            out.add(p)
        }
        return out
    }

    /** Ricontrolla i dintorni di una posizione a risoluzione doppia. */
    private fun closer(p: Pose) {
        val cx = p.x / MID
        val cy = p.y / MID
        val s0 = p.s
        var top = -2f
        for (k in -1..1) {
            val s = s0 + k * SCALE_STEP / 2f
            resize(narrowMid, exp(s))
            val left = (wideMid.w - templateW) / 2f
            val above = (wideMid.h - templateH) / 2f
            for (dy in -2..2) for (dx in -2..2) {
                val ox = Math.round(left + cx + dx)
                val oy = Math.round(above + cy + dy)
                val v = ncc(wideMid, ox, oy)
                if (v > top) {
                    top = v
                    p.x = (ox - left) * MID
                    p.y = (oy - above) * MID
                    p.s = s
                }
            }
        }
    }

    /** Rifinitura a passi sempre più piccoli, prima a un terzo della risoluzione e poi piena. Misura anche il punteggio. */
    private fun polish(p: Pose) {
        descend(narrowMid, wideMid, MID.toFloat(), 1, 7, p)
        descend(narrow, wide, 1f, 2, 5, p)
        if (p.score >= EASY && !scaleIsSeen()) {
            // Le immagini combaciano, ma ingrandimento e spostamento non si distinguono: tutto si spiega con lo spostamento
            p.s = 0f
            descend(narrowMid, wideMid, MID.toFloat(), 1, 5, p, scaling = false)
            descend(narrow, wide, 1f, 2, 5, p, scaling = false)
            p.error = 1f
        }
        if (p.score > -1f) keepSeen(p)
        if (abs(p.s) > MAX_SCALE_LOG || abs(p.x) > windowW * 0.5f || abs(p.y) > windowH * 0.5f) p.score = -2f
    }

    /**
     * Quanto dettaglio c'è, in comune alle due immagini, per misurare spostamento x, y e ingrandimento: xx, xy, yy, xs, ys,
     * ss. Si moltiplicano le pendenze dell'una per quelle dell'altra: la grana, diversa in ogni immagine, si annulla.
     */
    private val grip = DoubleArray(6)
    /** Sotto questo valore una direzione non si misura. */
    private var gripFloor = 0.0

    /** True se l'ingrandimento si misura per conto suo, tolto ciò che si spiega con uno spostamento. */
    private fun scaleIsSeen(): Boolean {
        val floor = gripFloor
        if (grip[5] < floor) return false
        // Direzioni in cui lo spostamento si misura: autovettori della parte x, y
        val (big, small, c, s) = axes()
        var rest = grip[5]
        val alongBig = grip[3] * c + grip[4] * s
        val alongSmall = -grip[3] * s + grip[4] * c
        if (big > floor) rest -= alongBig * alongBig / big
        if (small > floor) rest -= alongSmall * alongSmall / small
        // Un bordo solo ha un minimo di larghezza, e pare misurare qualcosa: servono dettagli distanti tra loro
        return rest > floor && rest > SPREAD * (grip[0] + grip[2])
    }

    /** Toglie dallo spostamento la parte lungo una direzione in cui la scena non cambia. */
    private fun keepSeen(p: Pose) {
        val (big, small, c, s) = axes()
        val a = if (big > gripFloor) p.x * c + p.y * s else 0.0
        val b = if (small > gripFloor) -p.x * s + p.y * c else 0.0
        p.seen = (if (big > gripFloor) 1 else 0) + (if (small > gripFloor) 1 else 0)
        p.alongX = c.toFloat()
        p.alongY = s.toFloat()
        if (p.seen == 2) return
        p.x = (a * c - b * s).toFloat()
        p.y = (a * s + b * c).toFloat()
    }

    /** Dettaglio nella direzione che ne ha di più e in quella che ne ha di meno; coseno e seno della prima. */
    private fun axes(): DoubleArray {
        val mean = (grip[0] + grip[2]) / 2
        val half = (grip[0] - grip[2]) / 2
        val r = sqrt(half * half + grip[1] * grip[1])
        val angle = if (r < 1e-9) 0.0 else 0.5 * atan2(grip[1], half)
        return doubleArrayOf(mean + r, mean - r, cos(angle), sin(angle))
    }

    // Accumulatori della rifinitura: 5 incognite = spostamento x, y, ingrandimento, contrasto, luminosità
    private val h = DoubleArray(25)
    private val g = DoubleArray(5)
    private val j = DoubleArray(5)
    private val inv = DoubleArray(50)

    /**
     * Gauss-Newton: cerca spostamento, ingrandimento, contrasto e luminosità per cui la finestra stretta coincide con
     * l'immagine ampia. I punti che non tornano (oggetti in movimento, riflessi) contano poco.
     */
    private fun descend(a: Plane, b: Plane, unit: Float, step: Int, rounds: Int, p: Pose, scaling: Boolean = true) {
        var tx = p.x / unit
        var ty = p.y / unit
        var s = p.s
        var gain = 1.0
        var bias = 0.0
        var spread = 1e9
        val cx = (a.w - 1) / 2f
        val cy = (a.h - 1) / 2f
        val dx = (b.w - 1) / 2f
        val dy = (b.h - 1) / 2f
        val arm = a.w / 4f
        for (round in 0..rounds) {
            val last = round == rounds
            if (last) grip.fill(0.0)
            // Il giudizio finale guarda ogni punto: un bordo netto è largo un punto solo
            val stride = if (last) 1 else step
            h.fill(0.0)
            g.fill(0.0)
            val k = exp(s)
            var n = 0
            var seen = 0
            var off = 0.0
            var sa = 0.0
            var sb = 0.0
            var saa = 0.0
            var sbb = 0.0
            var sab = 0.0
            var se = 0.0
            var y = 0
            while (y < a.h) {
                val ny = y - cy
                val v = ny * k + ty + dy
                val vi = floor(v)
                val fv = v - vi
                var x = 0
                while (x < a.w) {
                    seen++
                    val nx = x - cx
                    val u = nx * k + tx + dx
                    val ui = floor(u)
                    if (ui >= 0 && vi >= 0 && ui < b.w - 1 && vi < b.h - 1) {
                        val q = vi * b.w + ui
                        if (b.ok[q] + b.ok[q + 1] + b.ok[q + b.w] + b.ok[q + b.w + 1] > 3.5f) {
                            val fu = u - ui
                            val c00 = b.d[q]
                            val c10 = b.d[q + 1]
                            val c01 = b.d[q + b.w]
                            val c11 = b.d[q + b.w + 1]
                            val left = c00 + (c01 - c00) * fv
                            val right = c10 + (c11 - c10) * fv
                            val w = (left + (right - left) * fu).toDouble()
                            val m = a.d[y * a.w + x].toDouble()
                            val e = gain * m + bias - w
                            val r = e / spread
                            val weight = 1.0 / (1.0 + r * r)
                            n++
                            off += abs(e)
                            sa += weight * m
                            sb += weight * w
                            saa += weight * m * m
                            sbb += weight * w * w
                            sab += weight * m * w
                            se += weight
                            val gu = (right - left).toDouble()
                            val gv = ((c01 - c00) + ((c11 - c10) - (c01 - c00)) * fu).toDouble()
                            if (last) {
                                if (x > 0 && y > 0 && x < a.w - 1 && y < a.h - 1) {
                                    val i = y * a.w + x
                                    val au = (a.d[i + 1] - a.d[i - 1]) * 0.5 * gain / k
                                    val av = (a.d[i + a.w] - a.d[i - a.w]) * 0.5 * gain / k
                                    val bs = (gu * nx + gv * ny) * k / arm
                                    val az = (au * nx + av * ny) * k / arm
                                    grip[0] += weight * gu * au
                                    grip[1] += weight * (gu * av + gv * au) * 0.5
                                    grip[2] += weight * gv * av
                                    grip[3] += weight * (gu * az + bs * au) * 0.5
                                    grip[4] += weight * (gv * az + bs * av) * 0.5
                                    grip[5] += weight * bs * az
                                }
                            } else {
                                j[0] = gu
                                j[1] = gv
                                j[2] = if (scaling) (gu * nx + gv * ny) * k else 0.0
                                j[3] = -m
                                j[4] = -1.0
                                for (r1 in 0..4) {
                                    val wj = weight * j[r1]
                                    g[r1] += wj * e
                                    for (r2 in r1..4) h[r1 * 5 + r2] += wj * j[r2]
                                }
                            }
                        }
                    }
                    x += stride
                }
                y += stride
            }
            if (n < seen * MIN_OVERLAP) {
                p.score = -2f
                return
            }
            if (last) {
                val va = saa - sa * sa / se
                val vb = sbb - sb * sb / se
                p.score = if (va < se * 0.4 || vb < se * 0.4) -1.2f else ((sab - sa * sb / se) / sqrt(va * vb)).toFloat()
                // Grana e differenze tra le due immagini: sotto un certo dettaglio la misura è un caso
                val noise = 1.25 * off / n
                gripFloor = noise * noise * (3 * sqrt(n.toDouble()) + 9 / (DOUBT * a.w).let { it * it })
                break
            }
            // All'inizio tutti i punti contano: contrasto e luminosità non si conoscono ancora
            spread = max(1.0, 2.2 * off / n)
            for (r1 in 1..4) for (r2 in 0 until r1) h[r1 * 5 + r2] = h[r2 * 5 + r1]
            for (d in 0..4) h[d * 6] += h[d * 6] * 1e-4 + 1e-6
            if (!invert()) break
            var ux = 0.0
            var uy = 0.0
            var us = 0.0
            var ug = 0.0
            var ub = 0.0
            for (c in 0..4) {
                ux += inv[5 + c] * g[c]
                uy += inv[15 + c] * g[c]
                us += inv[25 + c] * g[c]
                ug += inv[35 + c] * g[c]
                ub += inv[45 + c] * g[c]
            }
            // Un passo alla volta: lontano dalla soluzione il conto esagera
            val reach = if (unit > 1f) 2.5 else 2.0
            tx += ux.coerceIn(-reach, reach).toFloat()
            ty += uy.coerceIn(-reach, reach).toFloat()
            s = (s + us.coerceIn(-0.04, 0.04).toFloat()).coerceIn(-0.2f, 0.2f)
            gain = (gain + ug).coerceIn(0.2, 5.0)
            bias = (bias + ub).coerceIn(-60.0, 60.0)
            // Punti vicini si somigliano: valgono meno di altrettante misure indipendenti
            p.error = (off / n * sqrt(max(0.0, inv[27])) * 3.0 / step).toFloat()
        }
        p.x = tx * unit
        p.y = ty * unit
        p.s = s
    }

    /** Inversa della matrice 5x5 [h], nella metà destra di [inv]. */
    private fun invert(): Boolean {
        for (r in 0..4) for (c in 0..9) inv[r * 10 + c] = if (c < 5) h[r * 5 + c] else if (c - 5 == r) 1.0 else 0.0
        for (c in 0..4) {
            var p = c
            for (r in c + 1..4) if (abs(inv[r * 10 + c]) > abs(inv[p * 10 + c])) p = r
            if (abs(inv[p * 10 + c]) < 1e-9) return false
            if (p != c) for (q in 0..9) {
                val t = inv[c * 10 + q]
                inv[c * 10 + q] = inv[p * 10 + q]
                inv[p * 10 + q] = t
            }
            val d = 1.0 / inv[c * 10 + c]
            for (q in 0..9) inv[c * 10 + q] *= d
            for (r in 0..4) {
                if (r == c) continue
                val f = inv[r * 10 + c]
                if (f != 0.0) for (q in 0..9) inv[r * 10 + q] -= f * inv[c * 10 + q]
            }
        }
        return true
    }

    private fun floor(v: Float): Int {
        val i = v.toInt()
        return if (v < i) i - 1 else i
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

    private val line = FloatArray(max(canvasW, canvasH) + 2)

    /** Media pesata 1-2-1 con i vicini, due volte per verso. */
    private fun soften(p: Plane) {
        fun pass(from: Int, step: Int, n: Int) {
            for (i in 0 until n) line[i + 1] = p.v[from + i * step]
            line[0] = line[1]
            line[n + 1] = line[n]
            for (i in 0 until n) p.v[from + i * step] = (line[i] + 2f * line[i + 1] + line[i + 2]) * 0.25f
        }
        repeat(2) {
            for (y in 0 until p.h) pass(y * p.w, 1, p.w)
            for (x in 0 until p.w) pass(x, p.w, p.h)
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

    // Somme cumulative per la media dei dintorni
    private val sums = FloatArray((canvasW + 1) * (canvasH + 1))
    private val counts = FloatArray((canvasW + 1) * (canvasH + 1))

    /** [Plane.d] = luminosità meno la media dei dintorni, contando solo i punti che la lente vede. */
    private fun detail(p: Plane, radius: Int) {
        val w = p.w + 1
        for (x in 0..p.w) {
            sums[x] = 0f
            counts[x] = 0f
        }
        for (y in 0 until p.h) {
            var s = 0f
            var c = 0f
            sums[(y + 1) * w] = 0f
            counts[(y + 1) * w] = 0f
            for (x in 0 until p.w) {
                val i = y * p.w + x
                // 110 = valore medio: tiene piccole le somme e quindi precisa la differenza
                s += (p.v[i] - 110f) * p.ok[i]
                c += p.ok[i]
                sums[(y + 1) * w + x + 1] = sums[y * w + x + 1] + s
                counts[(y + 1) * w + x + 1] = counts[y * w + x + 1] + c
            }
        }
        for (y in 0 until p.h) {
            val y0 = max(0, y - radius) * w
            val y1 = min(p.h, y + radius + 1) * w
            for (x in 0 until p.w) {
                val x0 = max(0, x - radius)
                val x1 = min(p.w, x + radius + 1)
                val n = counts[y1 + x1] - counts[y0 + x1] - counts[y1 + x0] + counts[y0 + x0]
                val s = sums[y1 + x1] - sums[y0 + x1] - sums[y1 + x0] + sums[y0 + x0]
                val i = y * p.w + x
                p.d[i] = if (p.ok[i] > 0.5f && n > 0.5f) p.v[i] - 110f - s / n else 0f
            }
        }
    }

    private fun deviation(p: Plane): Float {
        var s = 0.0
        var s2 = 0.0
        for (v in p.d) {
            s += v
            s2 += v * v
        }
        val n = p.d.size
        return sqrt(max(0.0, s2 / n - (s / n) * (s / n))).toFloat()
    }

    /** La finestra stretta ingrandita [k] volte, pronta per i confronti a passi interi. */
    private fun resize(p: Plane, k: Float) {
        templateW = (p.w * k).toInt()
        templateH = (p.h * k).toInt()
        var i = 0
        for (y in 0 until templateH) {
            val v = ((y - (templateH - 1) / 2f) / k + (p.h - 1) / 2f).coerceIn(0f, p.h - 1.001f)
            val y0 = v.toInt()
            val fy = v - y0
            for (x in 0 until templateW) {
                val u = ((x - (templateW - 1) / 2f) / k + (p.w - 1) / 2f).coerceIn(0f, p.w - 1.001f)
                val x0 = u.toInt()
                val fx = u - x0
                val q = y0 * p.w + x0
                val t = p.d[q] + (p.d[q + 1] - p.d[q]) * fx
                val b = p.d[q + p.w] + (p.d[q + p.w + 1] - p.d[q + p.w]) * fx
                template[i++] = t + (b - t) * fy
            }
        }
    }

    /** Somiglianza (-1..1) tra [template] e l'immagine [b], con l'angolo in (ox, oy). */
    private fun ncc(b: Plane, ox: Int, oy: Int): Float {
        val fromX = max(0, -ox)
        val toX = min(templateW, b.w - ox)
        val fromY = max(0, -oy)
        val toY = min(templateH, b.h - oy)
        if (toX - fromX < 3 || toY - fromY < 3) return -2f
        var n = 0f
        var sa = 0f
        var sb = 0f
        var saa = 0f
        var sbb = 0f
        var sab = 0f
        for (y in fromY until toY) {
            var i = y * templateW + fromX
            var j = (y + oy) * b.w + fromX + ox
            for (x in fromX until toX) {
                val w = b.ok[j]
                val p = template[i]
                val q = b.d[j]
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
        if (n < MIN_OVERLAP * templateW * templateH) return -2f
        val va = saa - sa * sa / n
        val vb = sbb - sb * sb / n
        if (va < n * 0.4f || vb < n * 0.4f) return -1.2f
        return (sab - sa * sb / n) / sqrt(va * vb)
    }

    private fun averages(a: ByteArray, b: ByteArray, p: Pose, outA: FloatArray, outB: FloatArray) {
        var n = 0
        val sa = LongArray(3)
        val sb = LongArray(3)
        val k = exp(p.s)
        for (y in 0 until windowH step 2) for (x in 0 until windowW step 2) {
            val u = Math.round((x - (windowW - 1) / 2f) * k + p.x + (canvasW - 1) / 2f)
            val v = Math.round((y - (windowH - 1) / 2f) * k + p.y + (canvasH - 1) / 2f)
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
