package com.nico.pixelprocam

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * La mano: oltre 15x tiene ferma l'immagine anche se il telefono trema (Kotlin puro).
 *
 * La fotocamera riprende un po' più largo di ciò che si vede ([room]) e il mirino ne mostra la parte in cui al centro c'è
 * sempre lo stesso punto della scena. Finché il telefono trema attorno a quel punto l'immagine non si muove; se ci si sposta
 * davvero la segue, prima piano e poi alla stessa velocità, senza arrivare di colpo al bordo. Il ritaglio si muove a ogni
 * aggiornamento dello schermo, non solo quando arriva un fotogramma: inseguendo un soggetto l'immagine scorre a 120 Hz anche
 * se la fotocamera ne dà 30.
 */
class HoldStill {

    companion object {
        /** Zoom da cui la mano c'è, come nella Fotocamera Pixel. */
        const val FROM = 15f
        private val EARLY = ln(10.0)
        private val START = ln(15.0)

        // Quanto ci si può scostare dal centro a 30x, in schermi: lo stesso angolo a 120x ne attraversa quattro volte tanti
        private const val REACH_30 = 0.25
        private const val REACH_MOST = 1.0
        /** Fin qui, in parti di quel tanto, l'immagine resta inchiodata. */
        private const val DEAD = 0.42
        /** Quanto in fretta rientra chi è arrivato al limite, in volte al secondo. */
        private const val PULL = 15.0
        private const val LET_GO_S = 0.12
        // La velocità cambia piano: a ogni fotogramma il punto salta avanti di un passo, e si vedrebbe
        private const val EASE_S = 0.045

        /**
         * Quanto più largo deve riprendere la fotocamera per mostrare [zoom]: 1 = niente margine. Comincia dopo i 10x, così
         * passando i 15x non cambia niente di colpo, e ingrandendo la fotocamera non deve mai allargarsi.
         */
        fun room(zoom: Float): Float {
            val z = ln(max(zoom, 0.1f).toDouble())
            val a = ((z - EARLY) / (START - EARLY)).coerceIn(0.0, 1.0)
            val b = ((z - START) / ln(2.0)).coerceIn(0.0, 1.0)
            return (1.0 + 0.24 * a * a * (3.0 - 2.0 * a) + 0.26 * b).toFloat()
        }

        /** Di quanto ci si scosta al massimo dal centro, in schermi, con lo zoom [shownLog] (ln, come sui pulsanti). */
        fun reach(shownLog: Double): Double = min(REACH_MOST, REACH_30 * exp(shownLog) / 30.0)
    }

    /** Il punto da mettere al centro dello schermo, misurato dal centro del fotogramma, in campi a 1x. */
    var x = 0.0
        private set
    var y = 0.0
        private set
    private var speedX = 0.0
    private var speedY = 0.0
    private var sceneX = 0.0
    private var sceneY = 0.0
    private var known = false
    private var lastNs = 0L

    /** Il ritaglio si sta spostando: il mirino va ridisegnato anche senza fotogrammi nuovi. */
    val moving: Boolean get() = speedX != 0.0 || speedY != 0.0

    /**
     * A ogni disegno. [nowX], [nowY] = dove sta un punto della scena nel fotogramma che si mostra; [shownLog] = zoom mostrato
     * e [frameLog] = zoom del fotogramma (ln); [unitLog] = zoom sui pulsanti quando la fotocamera dichiara 1x; [on] = la
     * mano è accesa. Spenta, l'immagine torna piano al centro.
     */
    fun update(nowNs: Long, nowX: Double, nowY: Double, shownLog: Double, frameLog: Double, unitLog: Double, on: Boolean) {
        val dt = if (lastNs == 0L) 0.0 else ((nowNs - lastNs) / 1e9).coerceIn(0.0, 0.05)
        lastNs = max(lastNs, nowNs)
        if (on && known) {
            x += nowX - sceneX
            y += nowY - sceneY
        }
        sceneX = nowX
        sceneY = nowY
        known = true
        val screen = exp(-shownLog)
        val slack = max(0.0, (exp(-frameLog) - screen) / 2.0)
        if (x == 0.0 && y == 0.0) {
            speedX = 0.0
            speedY = 0.0
            return
        }
        val most = min(slack, reach(shownLog + unitLog) * screen)
        val far = if (most > 1e-9) hypot(x, y) / most else 9.0
        val past = max(0.0, (far - DEAD) / (1.0 - DEAD))
        val rate = if (on) min(60.0, PULL * past * past) else 1.0 / LET_GO_S
        val k = 1.0 - exp(-dt / EASE_S)
        speedX += (-rate * x - speedX) * k
        speedY += (-rate * y - speedY) * k
        // Non si torna mai oltre il centro
        x = if (x * (x + speedX * dt) <= 0.0) 0.0 else x + speedX * dt
        y = if (y * (y + speedY * dt) <= 0.0) 0.0 else y + speedY * dt
        x = x.coerceIn(-slack, slack)
        y = y.coerceIn(-slack, slack)
        val quiet = 2e-4 * screen
        if (hypot(speedX, speedY) < quiet) {
            speedX = 0.0
            speedY = 0.0
        }
        if (!on && hypot(x, y) < quiet) {
            x = 0.0
            y = 0.0
        }
    }

    fun clear() {
        x = 0.0
        y = 0.0
        speedX = 0.0
        speedY = 0.0
        known = false
    }
}
