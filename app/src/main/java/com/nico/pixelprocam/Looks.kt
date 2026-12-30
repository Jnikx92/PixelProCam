package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Gli stili: gli stessi dieci nomi della Fotocamera Pixel, rifatti da noi. Ognuno è una ricetta di colore da cui si
 * ricava una tabella; la stessa tabella serve il vetro nel mirino, la foto salvata e il video, così quello che si vede è
 * quello che resta. Niente classi Android, così si prova con un test.
 */
enum class Look(val label: String, /** Quanta grana, da 0 a circa 0,1. */ val grain: Float) {
    ORIGINAL("Originale", 0f),
    NATURAL("Naturale", 0f),
    SHADOWS("Ombre", 0f),
    VANILLA("Vaniglia", 0f),
    EDITORIAL("Editorial", 0.012f),
    VELVET("Velvet", 0f),
    CLASSIC("Classic", 0.10f),
    DIGI("Digi", 0.025f),
    BLACK_TIE("Black Tie", 0.03f),
    MINIMAL("Minimal", 0.04f);

    val isMonochrome: Boolean get() = this == BLACK_TIE

    /** Colore finale (0..1) di un colore di partenza (0..1). */
    fun shade(r: Float, g: Float, b: Float, out: FloatArray) {
        out[0] = r; out[1] = g; out[2] = b
        when (this) {
            ORIGINAL -> Unit
            NATURAL -> {
                add(out, 0.022f, 0.006f, -0.02f, 1f); saturate(out, 0.86f); contrast(out, 0.92f, 0.52f)
                for (i in 0..2) out[i] = out[i] * 0.985f + 0.012f
            }
            SHADOWS -> {
                for (i in 0..2) out[i] *= 0.86f
                contrast(out, 1.26f, 0.4f); saturate(out, 1.03f)
            }
            VANILLA -> {
                val l = luma(out)
                add(out, 0.075f, 0.026f, -0.085f, 0.5f + l * 0.8f); saturate(out, 1.14f)
                for (i in 0..2) out[i] = out[i] * 0.955f + 0.035f
            }
            EDITORIAL -> {
                val l = luma(out)
                contrast(out, 1.27f, 0.47f); add(out, -0.022f, 0.004f, 0.05f, 1f - smooth(l * 1.3f)); saturate(out, 0.9f)
            }
            VELVET -> {
                val green = max(0f, out[1] - max(out[0], out[2]))
                out[1] -= green * 0.28f; out[2] += green * 0.5f
                contrast(out, 1.13f, 0.46f); add(out, 0.02f, -0.004f, 0.012f, 1f); saturate(out, 1.36f)
            }
            CLASSIC -> {
                contrast(out, 0.84f, 0.52f); saturate(out, 0.84f)
                for (i in 0..2) out[i] = out[i] * 0.9f + 0.072f
                add(out, 0.05f, 0.012f, -0.034f, 1f)
            }
            DIGI -> {
                val l = luma(out)
                for (i in 0..2) out[i] *= 1.1f
                contrast(out, 1.24f, 0.48f); saturate(out, 0.62f); add(out, -0.012f, 0.006f, 0.02f, 1f - l)
            }
            BLACK_TIE -> {
                val l = 0.34f * r + 0.52f * g + 0.14f * b
                val v = l + (smooth((l * 1.1f - 0.03f) * 1.02f) - l) * 0.92f
                out[0] = v; out[1] = v; out[2] = v
            }
            MINIMAL -> {
                for (i in 0..2) out[i] = 1f - (1f - min(1f, out[i])).pow(1.12f)
                saturate(out, 0.88f)
                for (i in 0..2) out[i] = (out[i] - 0.02f) * 0.985f
                add(out, 0.008f, 0.01f, -0.012f, 1f)
            }
        }
        for (i in 0..2) out[i] = out[i].coerceIn(0f, 1f)
    }

    private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]

    private fun saturate(c: FloatArray, s: Float) {
        val l = luma(c)
        for (i in 0..2) c[i] = l + (c[i] - l) * s
    }

    private fun contrast(c: FloatArray, k: Float, pivot: Float) {
        for (i in 0..2) c[i] = max(0f, (c[i] - pivot) * k + pivot)
    }

    private fun add(c: FloatArray, r: Float, g: Float, b: Float, w: Float) {
        c[0] += r * w; c[1] += g * w; c[2] += b * w
    }

    private fun smooth(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    companion object {
        /** Lati della tabella per la scheda grafica (mirino e video) e di quella, più fitta, per le foto. */
        const val SCREEN_SIDE = 16
        private const val PHOTO_SIDE = 33
        private const val GRAIN_SIDE = 256

        fun named(name: String?): Look = entries.firstOrNull { it.name == name } ?: ORIGINAL

        /**
         * Tutti gli stili in un'immagine sola: [SCREEN_SIDE] quadri affiancati (uno per ogni blu) e uno stile sotto
         * l'altro. Dentro un quadro il rosso va verso destra e il verde verso il basso.
         */
        fun screenTable(): IntArray {
            val n = SCREEN_SIDE
            val out = IntArray(n * n * n * entries.size)
            val c = FloatArray(3)
            for (look in entries) for (g in 0 until n) for (b in 0 until n) for (r in 0 until n) {
                look.shade(r / (n - 1f), g / (n - 1f), b / (n - 1f), c)
                out[((look.ordinal * n + g) * n + b) * n + r] = (0xFF shl 24) or
                    ((c[0] * 255f).roundToInt() shl 16) or ((c[1] * 255f).roundToInt() shl 8) or (c[2] * 255f).roundToInt()
            }
            return out
        }

        /** Grana già pronta: valori morbidi tra -0,5 e 0,5, ripetibili ai bordi. */
        private val grainTile: FloatArray by lazy {
            val n = GRAIN_SIDE
            val raw = FloatArray(n * n)
            var seed = 0x2F6E2B1L
            for (i in raw.indices) {
                seed = (seed * 0x5DEECE66DL + 0xBL) and ((1L shl 48) - 1)
                raw[i] = ((seed ushr 24) and 0xFFFFFF) / 16_777_216f - 0.5f
            }
            val soft = FloatArray(n * n)
            for (y in 0 until n) for (x in 0 until n) {
                val a = raw[y * n + x] * 2f + raw[y * n + (x + 1) % n] + raw[y * n + (x + n - 1) % n] +
                    raw[((y + 1) % n) * n + x] + raw[((y + n - 1) % n) * n + x]
                soft[y * n + x] = (a / 3.2f).coerceIn(-0.5f, 0.5f)
            }
            soft
        }
    }

    /** Colora [count] pixel ARGB a partire da [start]; [x0], [y0] e [scale] servono solo alla grana. */
    inner class Painter {
        private val side = PHOTO_SIDE
        private val table = FloatArray(side * side * side * 3)

        init {
            val c = FloatArray(3)
            for (r in 0 until side) for (g in 0 until side) for (b in 0 until side) {
                shade(r / (side - 1f), g / (side - 1f), b / (side - 1f), c)
                val o = ((r * side + g) * side + b) * 3
                table[o] = c[0] * 255f; table[o + 1] = c[1] * 255f; table[o + 2] = c[2] * 255f
            }
        }

        /** Una riga di pixel, sul posto. [cell] è il lato della grana in pixel. */
        fun paintRow(px: IntArray, offset: Int, width: Int, y: Int, cell: Float) {
            val n = side
            val k = (n - 1) / 255f
            val noise = if (grain > 0f) grainTile else null
            val gy = y / cell
            val gy0 = gy.toInt()
            val fy = gy - gy0
            for (x in 0 until width) {
                val p = px[offset + x]
                val r = ((p shr 16) and 0xFF) * k
                val g = ((p shr 8) and 0xFF) * k
                val b = (p and 0xFF) * k
                val r0 = min(r.toInt(), n - 2); val g0 = min(g.toInt(), n - 2); val b0 = min(b.toInt(), n - 2)
                val fr = r - r0; val fg = g - g0; val fb = b - b0
                val base = ((r0 * n + g0) * n + b0) * 3
                var or = 0f; var og = 0f; var ob = 0f
                for (corner in 0..7) {
                    val dr = corner shr 2; val dg = (corner shr 1) and 1; val db = corner and 1
                    val w = (if (dr == 1) fr else 1f - fr) * (if (dg == 1) fg else 1f - fg) * (if (db == 1) fb else 1f - fb)
                    if (w == 0f) continue
                    val o = base + ((dr * n + dg) * n + db) * 3
                    or += table[o] * w; og += table[o + 1] * w; ob += table[o + 2] * w
                }
                if (noise != null) {
                    val gx = x / cell
                    val gx0 = gx.toInt()
                    val fx = gx - gx0
                    val m = GRAIN_SIDE - 1
                    val a0 = noise[(gy0 and m) * GRAIN_SIDE + (gx0 and m)]
                    val a1 = noise[(gy0 and m) * GRAIN_SIDE + ((gx0 + 1) and m)]
                    val b0n = noise[((gy0 + 1) and m) * GRAIN_SIDE + (gx0 and m)]
                    val b1n = noise[((gy0 + 1) and m) * GRAIN_SIDE + ((gx0 + 1) and m)]
                    val top = a0 + (a1 - a0) * fx
                    val v = top + ((b0n + (b1n - b0n) * fx) - top) * fy
                    val light = (or + og + ob) / 765f
                    val d = v * grain * 255f * (1.2f - 0.7f * light)
                    or += d; og += d; ob += d
                }
                px[offset + x] = (p and 0xFF000000.toInt()) or
                    (byte(or) shl 16) or (byte(og) shl 8) or byte(ob)
            }
        }

        private fun byte(v: Float): Int = (v + 0.5f).toInt().coerceIn(0, 255)
    }

    /** Quanto due colori differiscono, per le prove. */
    internal fun changes(r: Float, g: Float, b: Float): Float {
        val c = FloatArray(3)
        shade(r, g, b, c)
        return max(abs(c[0] - r), max(abs(c[1] - g), abs(c[2] - b)))
    }
}
