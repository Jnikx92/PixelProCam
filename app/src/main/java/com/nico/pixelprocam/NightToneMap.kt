package com.nico.pixelprocam

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Curva notturna locale: apre le zone buie guardando la luminosità della zona, non quella del singolo pixel.
 * Così un muro in ombra si schiarisce tutto insieme e conserva il contrasto, mentre lampade e insegne restano com'erano.
 *
 * La luminosità di zona è una griglia bilaterale (posizione x luminosità): niente aloni attorno ai contorni.
 */
class NightToneMap private constructor(
    internal val cellsX: Int,
    internal val cellsY: Int,
    internal val scaleX: Float,
    internal val scaleY: Float,
    /** Un guadagno per cella e per fascia di luminosità: prima scorrono le fasce, poi le colonne, poi le righe. */
    internal val gains: FloatArray,
    val strength: Float,
    val averageLuma: Float
) : BurstFusion.ToneCurve {

    override fun gainAt(x: Int, y: Int, luma: Float): Float {
        val fx = x * scaleX
        val fy = y * scaleY
        val fz = min(luma, 255f) * Z_SCALE
        val x0 = min(fx.toInt(), cellsX - 2)
        val y0 = min(fy.toInt(), cellsY - 2)
        val z0 = min(fz.toInt(), BINS - 2)
        val tx = fx - x0
        val ty = fy - y0
        val tz = fz - z0
        val o = (y0 * cellsX + x0) * BINS + z0
        val down = cellsX * BINS
        val a = gains[o] + (gains[o + 1] - gains[o]) * tz
        val b = gains[o + BINS] + (gains[o + BINS + 1] - gains[o + BINS]) * tz
        val c = gains[o + down] + (gains[o + down + 1] - gains[o + down]) * tz
        val d = gains[o + down + BINS] + (gains[o + down + BINS + 1] - gains[o + down + BINS]) * tz
        val top = a + (b - a) * tx
        val bottom = c + (d - c) * tx
        return top + (bottom - top) * ty
    }

    fun interface LumaSource {
        fun lumaAt(x: Int, y: Int): Float
    }

    companion object {
        internal const val BINS = 16
        internal const val Z_SCALE = (BINS - 1) / 255f

        /** Ogni quanti pixel si guarda la foto: il primo punto sta a metà passo. */
        internal fun step(width: Int, height: Int): Int = max(1, max(width, height) / 640)

        /**
         * [boost] regola la forza: 1 = modalità Notturna, meno per una foto normale con poca luce.
         * [frames] è il numero di scatti fusi: più sono, più si possono aprire le ombre senza tirar su grana.
         */
        fun build(width: Int, height: Int, frames: Int, boost: Float, source: LumaSource): NightToneMap {
            val cellsX = if (width >= height) 33 else 25
            val cellsY = if (width >= height) 25 else 33
            val scaleX = (cellsX - 1) / max(1, width - 1).toFloat()
            val scaleY = (cellsY - 1) / max(1, height - 1).toFloat()
            val sum = FloatArray(cellsX * cellsY * BINS)
            val count = FloatArray(sum.size)
            val step = step(width, height)
            var total = 0.0
            var samples = 0
            var y = step / 2
            while (y < height) {
                val cy = (y * scaleY + 0.5f).toInt()
                var x = step / 2
                while (x < width) {
                    val luma = source.lumaAt(x, y)
                    val cx = (x * scaleX + 0.5f).toInt()
                    val bin = (luma * Z_SCALE + 0.5f).toInt().coerceIn(0, BINS - 1)
                    val i = (cy * cellsX + cx) * BINS + bin
                    sum[i] += luma
                    count[i] += 1f
                    total += luma
                    samples++
                    x += step
                }
                y += step
            }
            val average = if (samples > 0) (total / samples).toFloat() / 255f else 0.2f

            repeat(3) {
                blur(sum, cellsX, cellsY, spatial = true)
                blur(count, cellsX, cellsY, spatial = true)
            }
            repeat(2) {
                blur(sum, cellsX, cellsY, spatial = false)
                blur(count, cellsX, cellsY, spatial = false)
            }

            val strength = (((0.40f - average) / 0.32f).coerceIn(0.10f, 1f)) * boost
            val noiseRoom = (1.7f + 0.55f * (frames - 1)).coerceAtMost(3.4f)
            val gains = FloatArray(sum.size)
            for (i in gains.indices) {
                val binLuma = (i % BINS) / Z_SCALE
                // Senza campioni in quella fascia vale la luminosità della fascia stessa
                val zone = if (count[i] > 0.05f) sum[i] / count[i] else binLuma
                gains[i] = curve(zone / 255f, strength, noiseRoom)
            }
            return NightToneMap(cellsX, cellsY, scaleX, scaleY, gains, strength, average)
        }

        /** Guadagno per una zona di luminosità [y] (0..1): forte nei toni bassi, nullo su neri veri e luci. */
        private fun curve(y: Float, strength: Float, limit: Float): Float {
            val v = y.coerceIn(0.004f, 1f)
            val lifted = v.pow(1f - 0.41f * strength)
            // I neri profondi si aprono meno: la notte deve restare notte
            val t = ((v - 0.012f) / 0.080f).coerceIn(0f, 1f)
            val floor = 0.30f + 0.70f * (t * t * (3f - 2f * t))
            return (1f + (lifted / v - 1f) * floor).coerceIn(1f, limit)
        }

        private fun blur(data: FloatArray, w: Int, h: Int, spatial: Boolean) {
            val src = data.copyOf()
            for (y in 0 until h) for (x in 0 until w) for (z in 0 until BINS) {
                val i = (y * w + x) * BINS + z
                data[i] = if (spatial) {
                    val l = if (x > 0) src[i - BINS] else src[i]
                    val r = if (x < w - 1) src[i + BINS] else src[i]
                    val u = if (y > 0) src[i - w * BINS] else src[i]
                    val d = if (y < h - 1) src[i + w * BINS] else src[i]
                    0.4f * src[i] + 0.15f * (l + r + u + d)
                } else {
                    val a = if (z > 0) src[i - 1] else 0f
                    val b = if (z < BINS - 1) src[i + 1] else 0f
                    0.5f * src[i] + 0.25f * (a + b)
                }
            }
        }
    }
}
