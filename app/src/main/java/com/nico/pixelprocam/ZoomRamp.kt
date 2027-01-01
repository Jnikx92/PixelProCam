package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.max
import kotlin.math.pow

/**
 * Curva di una transizione tra due zoom (Kotlin puro). Tutto è in logaritmo naturale dello zoom: passare da 1x a 2x e
 * da 5x a 10x è lo stesso percorso. Parte da fermo, accelera e si posa piano, senza mai uno strappo; se arriva mentre
 * un'altra transizione è ancora in corso continua dalla velocità che c'era.
 */
class ZoomRamp(
    val from: Double,
    val to: Double,
    val seconds: Double,
    private val startVelocity: Double = 0.0
) {
    val zoomingIn: Boolean = to > from

    // Indietro l'immagine larga arriva con un piccolo ritardo: la partenza è più decisa e l'arrivo più lungo
    private val shape = if (zoomingIn) 0.92 else 0.76

    fun at(t: Double): Double {
        if (t <= 0.0) return from
        if (t >= seconds) return to
        val x = t / seconds
        val w = x.pow(shape)
        val s = w * w * (3.0 - 2.0 * w)
        return from + (to - from) * s + startVelocity * seconds * x * (1.0 - x) * (1.0 - x)
    }

    fun velocityAt(t: Double): Double {
        if (t >= seconds) return 0.0
        val h = 0.002
        val a = max(0.0, t - h)
        val b = min(seconds, t + h)
        return (at(b) - at(a)) / max(1e-6, b - a)
    }

    /**
     * Zoom da chiedere alla fotocamera [t] secondi dopo il tocco. Il fotogramma arriva [latency] secondi più tardi:
     * - in avanti si chiede un punto appena prima di quello in cui sarà il mirino in quel momento: un fotogramma un po'
     *   largo si può ingrandire, uno troppo stretto deve aspettare. Ogni lente nuova va svegliata un po' prima, di quanto
     *   ci mette in più ad accendersi ([wake], in secondi): chiesta troppo presto arriva quando il mirino è ancora
     *   largo, e intanto l'immagine resta ferma (sul Pixel 11 Pro XL 0,15 s di anticipo la fermavano per 0,1);
     * - indietro si allarga subito al massimo della lente in uso, che risponde prima, e poi si va alla destinazione.
     * [lensStarts] = zoom (ln) in cui comincia ogni lente dopo la prima, in ordine crescente. [cameraFrom] = zoom che la
     * fotocamera ha adesso: se la transizione ne interrompe un'altra può essere diverso da quello mostrato.
     */
    fun cameraAt(t: Double, latency: Double, lensStarts: DoubleArray, cameraFrom: Double = from, wake: DoubleArray? = null): Double {
        if (t >= seconds) return to
        if (zoomingIn) {
            var ask = at(t + latency * 0.9)
            var crossed = 0
            for ((k, start) in lensStarts.withIndex()) {
                if (min(from, cameraFrom) >= start - EDGE || to < start - EDGE) continue
                // Se le lenti da attraversare sono due, la prima deve avere il tempo di dare qualche immagine
                if (at(t + latency + (wake?.getOrNull(k) ?: LENS_WAKE_S)) >= start - EDGE && t >= crossed * LENS_TURN_S) ask = max(ask, start + EDGE)
                else ask = min(ask, start - EDGE)
                crossed++
            }
            return min(ask, to)
        }
        val widest = lensStarts.lastOrNull { it <= cameraFrom + EDGE }
        return if (t < FIRST_STEP_S && widest != null && widest > to + 0.02 && cameraFrom - widest > 0.10) widest + EDGE else to
    }

    companion object {
        private const val EDGE = 0.004
        /** Finché non si è misurato quanto ci mette davvero. */
        const val LENS_WAKE_S = 0.040
        private const val LENS_TURN_S = 0.200
        private const val FIRST_STEP_S = 0.034

        /** Durata naturale: circa 0,33 s per un raddoppio, 0,6 s per l'intera corsa da 0,5x a 10x. */
        fun secondsFor(from: Double, to: Double): Double {
            val stops = abs(to - from) / ln(2.0)
            return if (to > from) (0.265 + 0.078 * stops).coerceIn(0.28, 0.62)
            else (0.250 + 0.056 * stops).coerceIn(0.26, 0.52)
        }
    }
}
