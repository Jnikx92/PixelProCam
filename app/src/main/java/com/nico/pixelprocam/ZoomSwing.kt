package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.min

/**
 * Si accorge che il dito va avanti e indietro in fretta sullo zoom (Kotlin puro, zoom in logaritmo).
 *
 * Una lente ci mette un quarto di secondo ad accendersi, e finché aspetta la fotocamera resta sull'ultimo campo che aveva. Se
 * intanto il dito è già tornato indietro si ricomincia da capo, e il campo largo non arriva mai: nella registrazione del 1/1/2027,
 * in Video, l'immagine restava su 4x per cinque secondi mentre il pulsante correva tra 0,5 e 5. Finché il dito va e viene conviene
 * chiedere sempre lo stesso campo, il più largo che serve ([lowest]): la corsa la fa il mirino, senza aspettare nessuno.
 */
class ZoomSwing {

    private companion object {
        /** Meno di così è il tremolio del dito, non un'inversione. */
        const val TURN = 0.12
        /** Una corsa vera è lunga almeno così: una volta e mezza. */
        const val STROKE = 0.45
        /** Una corsa più lenta di così lascia alle lenti il tempo di accendersi. */
        const val QUICK_NS = 700_000_000L
        /** Fermo da tanto: ha scelto. */
        const val REST_NS = 180_000_000L
        const val TURNS = 4
    }

    private var up = true
    /** Il punto più lontano raggiunto nel verso di adesso. */
    private var tip = Double.NaN
    private var tipNs = 0L
    private val turnLog = DoubleArray(TURNS)
    private val turnNs = LongArray(TURNS)
    private var turns = 0
    private var last = Double.NaN
    private var lastNs = 0L

    fun clear() {
        tip = Double.NaN
        last = Double.NaN
        turns = 0
        lastNs = 0L
    }

    /** Il dito è arrivato a [zoom]. */
    fun move(zoom: Double, nowNs: Long) {
        if (tip.isNaN() || nowNs - lastNs > QUICK_NS) {
            turns = 0
            tip = zoom
            tipNs = nowNs
            up = true
        } else if (abs(zoom - last) > 1e-9) {
            val further = if (up) zoom >= tip else zoom <= tip
            when {
                further -> {
                    tip = zoom
                    tipNs = nowNs
                }
                abs(zoom - tip) > TURN -> {
                    // Una corsa corta è un ripensamento: si ricomincia a contare da qui
                    if (turns > 0 && abs(tip - turnLog[(turns - 1) % TURNS]) < STROKE) turns = 0
                    turnLog[turns % TURNS] = tip
                    turnNs[turns % TURNS] = tipNs
                    turns++
                    up = !up
                    tip = zoom
                    tipNs = nowNs
                }
            }
        }
        last = zoom
        lastNs = nowNs
    }

    /** Il punto più largo toccato da un dito che va e viene; NaN = va in un verso solo, o piano, o si è fermato. */
    fun lowest(nowNs: Long): Double {
        if (turns < 2 || nowNs - lastNs > REST_NS) return Double.NaN
        val a = (turns - 1) % TURNS
        val b = (turns - 2) % TURNS
        if (nowNs - turnNs[a] > QUICK_NS || turnNs[a] - turnNs[b] > QUICK_NS) return Double.NaN
        var low = min(tip, last)
        for (k in turns - 1 downTo maxOf(0, turns - TURNS)) {
            if (nowNs - turnNs[k % TURNS] > QUICK_NS * 2) break
            low = min(low, turnLog[k % TURNS])
        }
        return low
    }
}
