package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.ln

/**
 * Comanda lo zoom di una fotocamera che non dice con quale zoom riprende (Kotlin puro).
 *
 * Il mirino riconosce lo zoom delle immagini guardandole ([ZoomGuess]), e ci riesce se le possibilità sono
 * poche. Quindi un passo alla volta: finché le immagini non hanno lo zoom chiesto non se ne chiede un altro, e i ritocchi
 * troppo piccoli per vedersi aspettano la fine del movimento. Intanto ingrandisce il mirino, che non si ferma mai.
 */
class ZoomSteps {

    companion object {
        /** In movimento: sotto il 10% non vale la pena, ingrandendo di così poco non si vede la differenza. */
        private const val WORTH = 0.10
        private const val SAME = 0.002
        /** Se il mirino non dice più niente (si è fermato) non si aspetta oltre. */
        private const val GIVE_UP_NS = 1_700_000_000L
    }

    private var present = Double.NaN
    private var asked = Double.NaN
    private var askedNs = 0L

    /** Si comincia: le immagini di adesso hanno lo zoom [zoom]. */
    fun start(zoom: Float) {
        present = ln(zoom.toDouble())
        asked = Double.NaN
    }

    /** True mentre si aspetta di vedere le immagini con lo zoom chiesto. */
    val waiting: Boolean get() = !asked.isNaN()

    /**
     * Si vorrebbe la fotocamera a [zoom]: ritorna true se è il momento di chiederglielo. [last] = il movimento è finito;
     * [now] = subito e comunque (sta per partire uno scatto).
     */
    fun allows(zoom: Float, nowNs: Long, last: Boolean, now: Boolean = false): Boolean {
        val want = ln(zoom.toDouble())
        if (waiting && nowNs - askedNs > GIVE_UP_NS) asked = Double.NaN
        val from = if (waiting) asked else present
        if (now) {
            if (abs(want - from) < SAME) return false
        } else if (waiting || abs(want - from) < (if (last) SAME else WORTH)) {
            return false
        }
        asked = want
        askedNs = nowNs
        return true
    }

    /** Le immagini adesso hanno lo zoom [zoom]. */
    fun onSeen(zoom: Float) {
        present = ln(zoom.toDouble())
        if (waiting && abs(present - asked) < SAME) asked = Double.NaN
    }
}
