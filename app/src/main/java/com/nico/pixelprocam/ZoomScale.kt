package com.nico.pixelprocam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * La scala dello zoom: dove sta ogni numero sulla barra. Tra un numero e il successivo c'è sempre la stessa distanza e lo
 * zoom cresce in proporzione; oltre l'ultimo numero la barra si allunga fino a [most]. Niente classi Android.
 */
class ZoomScale(val stops: FloatArray, val most: Float) {
    private val all = if (most > stops.last() * 1.02f) stops + most else stops

    val first: Float get() = all.first()
    val last: Float get() = all.last()
    /** Quanti passi ha la scala, compreso il tratto senza numeri. */
    val length: Float get() = (all.size - 1).toFloat()

    fun positionOf(zoom: Float): Float {
        if (all.size < 2) return 0f
        var i = 0
        while (i < all.size - 2 && zoom > all[i + 1]) i++
        return i + ln(max(zoom, 0.01f) / all[i]) / ln(all[i + 1] / all[i])
    }

    fun zoomAt(position: Float): Float {
        if (all.size < 2) return all[0]
        val v = position.coerceIn(0f, length)
        val i = min(all.size - 2, v.toInt())
        return all[i] * (all[i + 1] / all[i]).pow(v - i)
    }

    /** Il numero dopo, per il tocco su Zoom+: dopo l'ultimo si ricomincia da 1, o dal più largo se 1 è l'ultimo. */
    fun after(zoom: Float): Float =
        stops.firstOrNull { it > zoom * 1.02f } ?: if (zoom > 1.02f && stops.any { abs(it - 1f) < 0.01f }) 1f else stops[0]

    /** Vero se tra i due zoom c'è un numero della barra: lì si sente uno scatto. */
    fun crosses(from: Float, to: Float): Boolean = all.any { (from - it) * (to - it) < 0f || (to == it && from != it) }

    override fun equals(other: Any?) = other is ZoomScale && other.all.contentEquals(all) && other.stops.size == stops.size
    override fun hashCode() = all.contentHashCode()

    companion object {
        /** Un modo solo di scrivere lo zoom, ovunque: "0,5×", "1×", "4,6×", "23×". */
        fun label(zoom: Float): String {
            if (zoom >= 9.95f) return "${zoom.roundToInt()}×"
            val tenths = (zoom * 10f).roundToInt()
            return if (tenths % 10 == 0) "${tenths / 10}×" else String.format(Locale.ITALY, "%.1f×", tenths / 10f)
        }
    }
}
