package com.nico.pixelprocam

/**
 * Quando chiedere alla fotocamera un campo più largo per il riquadro oltre 15x (Kotlin puro).
 *
 * Il riquadro mostra dove si sta puntando con l'ultima immagine larga vista: spostandosi se ne esce, e attorno non resta
 * niente. Ma mentre il telefono si muove l'immagine del mirino è già mossa: ripresa più larga e ingrandita non si nota, e il
 * riquadro torna pieno e dal vivo. Appena ci si ferma la fotocamera torna allo zoom scelto, con tutto il dettaglio.
 */
class WideGlance {

    companion object {
        /** Zoom chiesto per lo sguardo largo: appena più largo di ciò che il riquadro inquadra. */
        const val ZOOM = 7.6
        // Dal comando alla prima immagine larga: lo sguardo parte prima che il bordo del riquadro resti scoperto
        private const val AHEAD_S = 0.18
        // Muovendosi il contorno deve essere di adesso, non di poco fa
        private const val FRESH_NS = 900_000_000L
        private const val DRIFT = 0.12
        // Da fermi si perderebbe nitidezza per un attimo: solo se manca una bella parte del riquadro, e non subito
        private const val STILL_MISSING = 0.22
        private const val STILL_WAIT_NS = 350_000_000L
        private const val REST_NS = 450_000_000L
        private const val STILL_REST_NS = 2_500_000_000L
        private const val GIVE_UP_NS = 900_000_000L
        private const val LEAST_IMAGES = 2
    }

    /** Si è chiesto il campo largo e non ancora quello di prima. */
    var active = false
        private set
    /** Quanti sguardi dall'apertura. */
    var count = 0
        private set
    private var sinceNs = 0L
    private var restUntilNs = 0L
    private var missingSinceNs = 0L
    private var images = 0
    private var still = false

    /**
     * Da chiamare a ogni fotogramma con il riquadro sullo schermo. [margin] = quanto avanza dell'immagine larga oltre il
     * bordo del riquadro, dal lato dove ne avanza meno, in parti di riquadro (negativo = manca); [ageNs] = da quanto è stata
     * ripresa; [speed] = quanti riquadri al secondo sta attraversando la scena; [moving] = il telefono si muove in fretta;
     * [wideNow] = il fotogramma sullo schermo è già quello largo; [allowed] = si può. Ritorna [active].
     */
    fun update(nowNs: Long, margin: Double, ageNs: Long, speed: Double, moving: Boolean, wideNow: Boolean, allowed: Boolean): Boolean {
        if (!allowed) {
            stop(nowNs)
            return false
        }
        if (active) {
            if (wideNow) images++
            val done = images >= LEAST_IMAGES && !moving
            if (done || images == 0 && nowNs - sinceNs > GIVE_UP_NS) stop(nowNs)
            return active
        }
        missingSinceNs = if (margin > -STILL_MISSING) 0L else if (missingSinceNs == 0L) nowNs else missingSinceNs
        if (nowNs < restUntilNs) return false
        val leaving = moving && margin < speed * AHEAD_S
        val aged = moving && ageNs > FRESH_NS && speed > DRIFT
        val lost = missingSinceNs != 0L && nowNs - missingSinceNs > STILL_WAIT_NS
        if (leaving || aged || lost) {
            active = true
            count++
            still = !leaving && !aged
            sinceNs = nowNs
            images = 0
        }
        return active
    }

    fun stop(nowNs: Long) {
        if (!active) return
        active = false
        missingSinceNs = 0L
        restUntilNs = nowNs + if (still) STILL_REST_NS else REST_NS
    }

    fun reset() {
        active = false
        missingSinceNs = 0L
        restUntilNs = 0L
    }
}
