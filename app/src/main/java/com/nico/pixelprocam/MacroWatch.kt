package com.nico.pixelprocam

/**
 * Macro automatica (Kotlin puro): capisce quando il soggetto è troppo vicino per la lente principale, e quando non lo è più.
 *
 * Le distanze sono in diottrie, come le dà il telefono: 10 = dieci centimetri, 5 = venti, 0 = lontanissimo. La lente
 * principale arriva fino a un certo punto; più vicino mette a fuoco solo la grandangolare.
 */
class MacroWatch {

    private companion object {
        private const val AT_LIMIT = 0.97f
        // Al limite e ancora sfocata: troppo vicino di sicuro. Al limite ma a fuoco può essere un attimo di passaggio
        private const val BLURRED_NS = 300_000_000L
        private const val SHARP_NS = 900_000_000L
        private const val DARK_NS = 1_600_000_000L
        private const val FAR = 0.60f
        private const val AWAY_NS = 550_000_000L
        private const val LEAST_NS = 900_000_000L
        // Entrata e uscita subito: era il fuoco che cercava, non un soggetto vicino. Per un po' non ci si ricasca
        private const val FALSE_NS = 2_500_000_000L
        private const val WARY_NS = 8_000_000_000L
    }

    /** C'è un soggetto troppo vicino per la lente principale. */
    var near = false
        private set
    /** Spenta a mano: resta spenta finché il soggetto non si allontana. */
    var dismissed = false
        private set
    private var sinceNs = 0L
    private var changedNs = 0L
    private var waryUntilNs = 0L

    /**
     * Da chiamare a ogni fotogramma. [distance] = dove è a fuoco; [limit] = il punto più vicino per la lente principale;
     * [wide] = riprende la grandangolare; [sharp] = l'autofocus dice di essere a posto; [dark] = c'è poca luce, e il fuoco
     * sbaglia più spesso. Ritorna [near].
     */
    fun update(nowNs: Long, distance: Float, limit: Float, wide: Boolean, sharp: Boolean, dark: Boolean): Boolean {
        if (limit <= 2f) return near
        if (near) {
            if (!wide || distance > limit * FAR) sinceNs = 0L
            else if (sinceNs == 0L) sinceNs = nowNs
            else if (nowNs - sinceNs >= AWAY_NS && nowNs - changedNs >= LEAST_NS) {
                if (nowNs - changedNs < FALSE_NS) waryUntilNs = nowNs + WARY_NS
                change(nowNs, false)
            }
            return near
        }
        if (distance < limit * AT_LIMIT) {
            sinceNs = 0L
            if (distance < limit * FAR) dismissed = false
            return false
        }
        if (sinceNs == 0L) sinceNs = nowNs
        val enough = if (dark) DARK_NS else if (sharp) SHARP_NS else BLURRED_NS
        if (!dismissed && nowNs >= waryUntilNs && nowNs - changedNs >= LEAST_NS && nowNs - sinceNs >= enough) change(nowNs, true)
        return near
    }

    private fun change(nowNs: Long, now: Boolean) {
        near = now
        changedNs = nowNs
        sinceNs = 0L
    }

    /** Spenta toccando il fiore. */
    fun dismiss() {
        near = false
        dismissed = true
        sinceNs = 0L
    }

    /** Altra modalità o altra fotocamera: si ricomincia da capo. */
    fun reset() {
        near = false
        dismissed = false
        sinceNs = 0L
        changedNs = 0L
        waryUntilNs = 0L
    }
}
