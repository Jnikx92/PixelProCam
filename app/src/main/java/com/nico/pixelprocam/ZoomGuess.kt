package com.nico.pixelprocam

import kotlin.math.abs

/**
 * Con quale zoom riprende una fotocamera che non lo dice, come può succedere nella Notturna gestita dal telefono (Kotlin
 * puro). Zoom in logaritmo, ore in nanosecondi.
 *
 * Gli zoom possibili sono pochi: quello di prima o quello appena chiesto. Basta vedere con quale dei due un'immagine
 * combacia con la precedente: i confronti li fa [ZoomCompositor], qui si decide.
 */
class ZoomGuess {

    companion object {
        // Dal comando alla prima immagine con quello zoom: di solito, e il minimo possibile
        private const val USUAL_NS = 230_000_000.0
        private const val SOONEST_NS = 45_000_000L
        /** Dopo tanto la fotocamera ha di certo obbedito, anche se dalle immagini non si è capito. */
        private const val SURELY_NS = 1_300_000_000L
        /** Due zoom più vicini di così non si distinguono, neanche a occhio. */
        private const val ALIKE = 0.06
    }

    private class Ask(val zoom: Double, val atNs: Long)

    /** Un confronto già fatto: lo zoom supposto e quanto le due immagini si somigliavano, da -2 a 1. */
    class Try(val zoom: Double, val likeness: Float)

    /** Zoom delle immagini in arrivo. NaN = la fotocamera lo dice da sé, non c'è niente da indovinare. */
    var present = Double.NaN
        private set
    private val asks = ArrayList<Ask>()
    private var usualNs = USUAL_NS
    /** Quanto si somigliano di solito, in questa scena, due immagini di fila con lo stesso zoom. */
    private var usualLikeness = 0f

    val active: Boolean get() = !present.isNaN()
    /** True mentre si aspetta di vedere uno zoom chiesto. */
    val waiting: Boolean get() = asks.isNotEmpty()

    fun start(zoom: Double) {
        present = zoom
        usualLikeness = 0f
        asks.clear()
    }

    fun stop() {
        present = Double.NaN
        asks.clear()
    }

    /** Si è chiesto alla fotocamera un altro zoom. */
    fun ask(zoom: Double, nowNs: Long) {
        if (!active || abs(zoom - (asks.lastOrNull()?.zoom ?: present)) < 0.0005) return
        asks.add(Ask(zoom, nowNs))
        while (asks.size > 3) asks.removeAt(0)
    }

    /** Zoom che può avere un'immagine arrivata a [arrivedNs], dal più probabile. Se è uno solo è certo. */
    fun candidates(arrivedNs: Long): List<Double> {
        val last = asks.lastOrNull()
        if (last != null && arrivedNs - last.atNs > SURELY_NS) return listOf(last.zoom)
        val possible = asks.filter { arrivedNs - it.atNs >= SOONEST_NS }
        // All'inizio è più facile che ci sia ancora lo zoom di prima, passato il ritardo solito quello nuovo
        val due = possible.lastOrNull { arrivedNs - it.atNs > usualNs * 0.85 }?.zoom ?: present
        return (listOf(due, present) + possible.map { it.zoom }).distinct()
    }

    /**
     * Nessuno degli zoom provati è certo. Ritorna il più probabile, o null se non si può sapere: allora è meglio saltare
     * l'immagine, tanto quella prima si sta ancora ingrandendo, che mostrarla sbagliata.
     */
    fun decide(arrivedNs: Long, tries: List<Try>): Double? {
        val last = asks.lastOrNull() ?: return present
        val same = tries.firstOrNull { it.zoom == present }?.likeness ?: -2f
        val other = tries.filter { it.zoom != present }.maxByOrNull { it.likeness }
        val otherLikeness = other?.likeness ?: -2f
        if (other != null && otherLikeness > 0.5f && otherLikeness > same + 0.15f) return other.zoom
        if (same > 0.5f && same > usualLikeness - 0.2f && same > otherLikeness + 0.1f) return present
        // Fino a un attimo fa due immagini di fila si somigliavano e queste no: lo zoom è cambiato proprio adesso. Dirlo
        // uguale sarebbe un errore da cui non si esce, perché le immagini dopo combaciano con questa
        if (usualLikeness > 0.5f && same < usualLikeness - 0.25f) {
            asks.lastOrNull { arrivedNs - it.atNs > usualNs * 0.5 }?.let { return it.zoom }
        }
        // Buio, un muro: decide il tempo passato dalla richiesta. Chi guarda, del resto, lì non ci vede niente
        val waited = arrivedNs - last.atNs
        return when {
            abs(last.zoom - present) < ALIKE -> if (waited < usualNs) present else last.zoom
            waited < usualNs * 0.6 -> present
            waited < usualNs * 1.6 -> null
            else -> last.zoom
        }
    }

    /**
     * Deciso: l'immagine arrivata a [arrivedNs] ha lo zoom [zoom]. [sure] = lo dice l'immagine e non l'orologio, [likeness]
     * = quanto somigliava alla precedente, se si è guardato. Ritorna true se uno zoom chiesto è finalmente arrivato.
     */
    fun settle(arrivedNs: Long, zoom: Double, sure: Boolean, likeness: Float = Float.NaN): Boolean {
        if (zoom == present && !likeness.isNaN()) {
            usualLikeness = if (usualLikeness == 0f) likeness else usualLikeness + (likeness - usualLikeness) * 0.5f
        }
        val at = asks.indexOfLast { it.zoom == zoom }
        if (at < 0) return false
        val took = arrivedNs - asks[at].atNs
        // Richiamati indietro prima che si vedesse altro: da un'immagine uguale a quelle di prima non si capisce se è finita
        if (zoom == present && (at < asks.size - 1 || took < usualNs * 1.5)) return false
        if (sure && zoom != present && took < 700_000_000L) usualNs += (took - usualNs) * 0.3
        repeat(at + 1) { asks.removeAt(0) }
        present = zoom
        return true
    }
}
