package com.nico.pixelprocam

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Oltre 15x tiene ferma l'immagine anche se il telefono trema (Kotlin puro).
 *
 * La fotocamera riprende un po' più largo di ciò che si vede ([room]) e il mirino ne mostra la parte in cui al centro c'è
 * sempre lo stesso punto della scena. Finché il telefono trema attorno a quel punto l'immagine non si muove; se ci si sposta
 * davvero la segue, prima piano e poi alla stessa velocità, senza arrivare di colpo al bordo. Il ritaglio si muove a ogni
 * aggiornamento dello schermo, non solo quando arriva un fotogramma: inseguendo un soggetto l'immagine scorre a 120 Hz anche
 * se la fotocamera ne dà 30.
 *
 * Succede sempre, da 15x in su, come legare l'immagine al telefono con una corda corta: a 120x un decimo di grado è mezzo
 * schermo, e senza il mirino balla (video del 2/1/2027). Con la mano accesa la corda è tre volte più lunga, e finché ci si resta
 * dentro l'immagine è inchiodata.
 */
class HoldStill {

    companion object {
        /** Zoom da cui l'immagine si tiene ferma, e da cui c'è la mano: come nella Fotocamera Pixel. */
        const val FROM = 15f
        private val EARLY = ln(10.0)
        private val START = ln(15.0)

        // Quanto ci si può scostare dal centro a 30x, in schermi: lo stesso angolo a 120x ne attraversa quattro volte tanti
        private const val REACH_30 = 0.25
        private const val REACH_MOST = 1.0
        private const val LET_GO_S = 0.12

        /**
         * Una presa: [dead] = fin qui, in parti di quel tanto, l'immagine resta inchiodata; [pull] = quanto in fretta rientra chi è
         * arrivato al limite, in volte al secondo; [ease] = in quanto tempo cambia la velocità (s): a ogni fotogramma il punto salta
         * avanti di un passo, e si vedrebbe.
         */
        private class Grip(val dead: Double, val pull: Double, val ease: Double)

        /** La mano accesa, e quando non lo è. */
        private val HAND = Grip(0.42, 15.0, 0.045)
        private val LOOSE = Grip(0.15, 30.0, 0.060)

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
     * e [frameLog] = zoom del fotogramma (ln); [unitLog] = zoom sui pulsanti quando la fotocamera dichiara 1x; [on] = si tiene
     * ferma, se no l'immagine torna piano al centro; [hand] = la mano è accesa: si tiene più forte.
     */
    fun update(
        nowNs: Long, nowX: Double, nowY: Double, shownLog: Double, frameLog: Double, unitLog: Double, on: Boolean, hand: Boolean = true
    ) {
        val grip = if (hand) HAND else LOOSE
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
        val past = max(0.0, (far - grip.dead) / (1.0 - grip.dead))
        val rate = if (on) min(60.0, grip.pull * past * past) else 1.0 / LET_GO_S
        val k = 1.0 - exp(-dt / grip.ease)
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

/**
 * Quanto balla l'immagine da 15x in su, senza contare gli spostamenti voluti: ciò che va e viene più di una volta e mezza al secondo.
 * Due numeri, in centesimi di schermo: com'è ciò che riprende la fotocamera e com'è ciò che si vede. Kotlin puro.
 */
class ShakeMeter {
    private companion object {
        private const val SLOW_S = 0.106
        /** Appena si comincia i conti non valgono ancora. */
        private const val WARM_S = 0.35
    }

    private val at = DoubleArray(4)
    private val slow = DoubleArray(4)
    private var lastNs = 0L
    private var ran = 0.0
    private var phone = 0.0
    private var screen = 0.0
    /** Per quanti secondi si è misurato. */
    @Volatile var seconds = 0.0
        private set

    /** Dove sta un punto della scena in ciò che riprende la fotocamera e in ciò che si vede, in schermi. [steady] = zoom fermo. */
    fun feel(nowNs: Long, takenX: Double, takenY: Double, shownX: Double, shownY: Double, steady: Boolean) {
        val dt = (nowNs - lastNs) / 1e9
        at[0] = takenX; at[1] = takenY; at[2] = shownX; at[3] = shownY
        if (!steady || lastNs == 0L || dt !in 0.0..0.1) {
            at.copyInto(slow)
            ran = 0.0
            lastNs = if (steady) nowNs else 0L
            return
        }
        lastNs = nowNs
        val k = 1.0 - exp(-dt / SLOW_S)
        for (i in 0..3) slow[i] += (at[i] - slow[i]) * k
        ran += dt
        if (ran < WARM_S) return
        phone += ((at[0] - slow[0]) * (at[0] - slow[0]) + (at[1] - slow[1]) * (at[1] - slow[1])) * dt
        screen += ((at[2] - slow[2]) * (at[2] - slow[2]) + (at[3] - slow[3]) * (at[3] - slow[3])) * dt
        seconds += dt
    }

    /** Centesimi di schermo: nella fotocamera e sullo schermo. */
    val taken: Double get() = if (seconds > 0.0) 100.0 * sqrt(phone / seconds) else 0.0
    val shown: Double get() = if (seconds > 0.0) 100.0 * sqrt(screen / seconds) else 0.0
}
