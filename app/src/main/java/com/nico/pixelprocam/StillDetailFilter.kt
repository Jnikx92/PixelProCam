package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Micro-nitidezza sulla sola luminanza per gli scatti ingranditi (2x, 5x, 10x, Macro). Kotlin puro, aritmetica intera
 * con luminanza precalcolata per riga: la versione precedente la ricalcolava 9 volte per ogni pixel.
 * La soglia [Params.deadzone] lascia intatta la grana: si rinforzano solo i contorni veri.
 */
object StillDetailFilter {

    data class Params(val amount: Float, val deadzone: Float, val maxBoost: Int)

    fun paramsFor(zoomRatio: Float, usedVendorExtension: Boolean): Params? {
        val amount = when {
            zoomRatio >= 8.0f -> if (usedVendorExtension) 0.28f else 0.44f
            zoomRatio >= 3.8f -> if (usedVendorExtension) 0.22f else 0.36f
            zoomRatio >= 1.8f -> if (usedVendorExtension) 0.16f else 0.28f
            else -> if (usedVendorExtension) 0.0f else 0.20f
        }
        if (amount <= 0.01f) return null
        return Params(
            amount = amount,
            deadzone = if (zoomRatio >= 4.5f) 3.0f else 2.8f,
            maxBoost = if (zoomRatio >= 8.0f) 18 else 14
        )
    }

    /** [readRow] e [writeRow] ricevono (buffer, riga). In memoria restano solo tre righe. */
    fun process(
        width: Int,
        height: Int,
        params: Params,
        readRow: (IntArray, Int) -> Unit,
        writeRow: (IntArray, Int) -> Unit
    ) {
        if (width < 8 || height < 8) return
        var currPx = IntArray(width)
        var nextPx = IntArray(width)
        val outPx = IntArray(width)
        var prevY = IntArray(width)
        var currY = IntArray(width)
        var nextY = IntArray(width)

        // Luminanza in 1/256; il dettaglio (16*centro - somma pesata) è in 1/4096 di livello
        val dead = (params.deadzone * 4096f).roundToInt()
        val gain = params.amount / 4096f
        val maxBoost = params.maxBoost

        readRow(currPx, 0)
        lumaRow(currPx, currY, width)
        System.arraycopy(currY, 0, prevY, 0, width)
        readRow(nextPx, 1)
        lumaRow(nextPx, nextY, width)

        for (y in 0 until height) {
            outPx[0] = currPx[0]
            outPx[width - 1] = currPx[width - 1]
            for (x in 1 until width - 1) {
                val c = currY[x]
                val blur = prevY[x - 1] + 2 * prevY[x] + prevY[x + 1] +
                    2 * currY[x - 1] + 4 * c + 2 * currY[x + 1] +
                    nextY[x - 1] + 2 * nextY[x] + nextY[x + 1]
                val detail = 16 * c - blur
                val size = abs(detail)
                val px = currPx[x]
                if (size <= dead) {
                    outPx[x] = px
                } else {
                    val magnitude = min(((size - dead) * gain).roundToInt(), maxBoost)
                    val boost = if (detail >= 0) magnitude else -magnitude
                    val r = clamp8(((px shr 16) and 0xFF) + boost)
                    val g = clamp8(((px shr 8) and 0xFF) + boost)
                    val b = clamp8((px and 0xFF) + boost)
                    outPx[x] = (px and -0x1000000) or (r shl 16) or (g shl 8) or b
                }
            }
            writeRow(outPx, y)

            val freeY = prevY
            prevY = currY
            currY = nextY
            nextY = freeY
            val freePx = currPx
            currPx = nextPx
            nextPx = freePx
            if (y + 2 < height) {
                readRow(nextPx, y + 2)
                lumaRow(nextPx, nextY, width)
            } else {
                System.arraycopy(currPx, 0, nextPx, 0, width)
                System.arraycopy(currY, 0, nextY, 0, width)
            }
        }
    }

    private fun lumaRow(px: IntArray, out: IntArray, width: Int) {
        for (x in 0 until width) {
            val p = px[x]
            out[x] = 77 * ((p shr 16) and 0xFF) + 150 * ((p shr 8) and 0xFF) + 29 * (p and 0xFF)
        }
    }

    private fun clamp8(v: Int): Int = max(0, min(255, v))
}
