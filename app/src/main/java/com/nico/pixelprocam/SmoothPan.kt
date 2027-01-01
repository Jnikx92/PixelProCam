package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Il mirino scorre a 120 Hz anche quando la fotocamera manda 30 immagini al secondo, o 24 al buio (Kotlin puro).
 *
 * Spostando il telefono, tra un'immagine e l'altra lo schermo si aggiornerebbe quattro volte con la stessa: si vede andare a scatti.
 * Di quanto il telefono sta girando lo dice il sensore, duecento volte al secondo: l'immagine si sposta di altrettanto, metà prima e
 * metà dopo il momento in cui è stata ripresa, e quando arriva la prossima si trova già al suo posto.
 *
 * Solo quando ci si sposta davvero: il tremolio lo compensa già lo stabilizzatore della lente, e il sensore lo sentirebbe lo stesso.
 */
class SmoothPan {

    private companion object {
        /** Strada fatta nell'ultimo istante ([SPAN_NS]), in schermi: da qui si comincia, e da qui lo spostamento è intero. */
        private const val FROM = 0.025
        private const val WHOLE = 0.075
        private const val WEIGHT_S = 0.09
        private const val LAG_S = 0.25
        /** Oltre il bordo dell'immagine, in schermi: una striscia così sottile, specchiata, scorrendo non si nota. */
        private const val OVER = 0.022
        private const val OLDEST_NS = 260_000_000L
    }

    /** Di quanto la scena si è spostata da quando l'immagine sullo schermo è stata ripresa, in campi a 1x. */
    var x = 0.0
        private set
    var y = 0.0
        private set
    private var weight = 0.0
    private var way = 0.0
    /** Ci si sta spostando, che il sensore sia già affidabile o no. */
    val travelling: Boolean get() = way > FROM
    private var lagNs = 0.0
    private var ages = 0
    private var lastNs = 0L
    private val move = DoubleArray(2)

    /** C'è da ridisegnare a ogni aggiornamento dello schermo, non solo quando arriva un'immagine. */
    val active: Boolean get() = weight > 0.0

    fun rest() {
        x = 0.0
        y = 0.0
        weight = 0.0
        way = 0.0
        lastNs = 0L
        lagNs = 0.0
        ages = 0
    }

    /**
     * Aggiornamento dello schermo [nowNs], con l'immagine ripresa all'ora [frameNs]. [unit] = ingrandimento mostrato; [spareX], [spareY] =
     * quanto ci si può spostare restando dentro l'immagine (campi a 1x); [trust] = quanto sensore e immagini vanno d'accordo, e [gain] =
     * di quanto si sposta l'immagine per ogni spostamento sentito.
     */
    fun update(
        nowNs: Long, frameNs: Long, motion: MotionTrack, unit: Double, spareX: Double, spareY: Double, trust: Double, gain: Double, allowed: Boolean
    ) {
        val dt = if (lastNs == 0L) 0.0 else ((nowNs - lastNs) / 1e9).coerceIn(0.0, 0.05)
        lastNs = nowNs
        val age = (nowNs - frameNs).toDouble()
        // Quanto sono vecchie, in media, le immagini sullo schermo: la scena si mostra sempre con quel ritardo, che così non si nota
        if (abs(age - lagNs) > 200e6) ages = 0
        lagNs += (age - lagNs) * (if (ages == 0) 1.0 else max(1.0 - exp(-dt / LAG_S), 1.0 / (ages + 1)))
        if (ages < 1000) ages++
        way = if (allowed && age < OLDEST_NS) motion.travel(nowNs, SPAN_NS) * unit else 0.0
        val wanted = smooth((way - FROM) / (WHOLE - FROM)) * ((trust - 0.1) / 0.3).coerceIn(0.0, 1.0)
        weight += (wanted - weight) * (1.0 - exp(-dt / WEIGHT_S))
        if (weight < 0.02 && wanted == 0.0) weight = 0.0
        if (weight == 0.0 || !motion.moved(frameNs, nowNs - lagNs.toLong(), move)) {
            x = 0.0
            y = 0.0
            return
        }
        val over = OVER / unit
        x = (move[0] * gain * weight).coerceIn(-spareX - over, spareX + over)
        y = (move[1] * gain * weight).coerceIn(-spareY - over, spareY + over)
    }

    private fun smooth(v: Double): Double = v.coerceIn(0.0, 1.0).let { it * it * (3.0 - 2.0 * it) }
}

/** In quanto tempo si guarda se ci si sta spostando: abbastanza perché il tremolio, che va e viene, si annulli. */
private const val SPAN_NS = 220_000_000L
