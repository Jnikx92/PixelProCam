package com.nico.pixelprocam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * Appunti sugli ultimi zoom, per la Diagnostica (Kotlin puro): quanto tardano a partire, quanto è grande il passo più
 * lungo tra due immagini, se si fermano a metà. Così gli scatti si vedono dai numeri, senza dover girare un video.
 */
class ZoomDiary {

    private class Trip(val from: Double, val startedNs: Long, val delayMs: Double) {
        var to = from
        var endedNs = startedNs
        var step = 0.0
        var stillMs = 0.0
        var upscale = 1.0
        var draws = 0
        /** Per quanto si è corso con l'immagine larga attorno, e per quanto si è vista. */
        var rushMs = 0.0
        var backMs = 0.0
        val lenses = ArrayList<String>()
    }

    /** Solo nell'app di prova: ogni zoom appena finito. */
    @Volatile var onTrip: ((String) -> Unit)? = null

    private val past = ArrayDeque<Trip>()
    private var trip: Trip? = null
    private var prevLog = Double.NaN
    private var prevNs = 0L
    private var troubles = 0
    private val screens = java.util.TreeMap<Int, Int>()
    private var lastTrouble = ""

    /**
     * Una nuova immagine sullo schermo: [askedNs] = momento dell'ultimo tocco sullo zoom; [rushing] = il mirino crede che il telefono
     * si muova in fretta; [backed] = attorno all'immagine dal vivo si vede quella larga tenuta da parte.
     */
    @Synchronized
    fun frame(nowNs: Long, shownLog: Double, askedNs: Long, upscale: Double, rushing: Boolean = false, backed: Boolean = false) {
        if (!prevLog.isNaN()) {
            val ms = (nowNs - prevNs) / 1e6
            val stops = abs(shownLog - prevLog) / ln(2.0)
            var t = trip
            if (t != null && ms < 500.0) {
                if (rushing) t.rushMs += ms
                if (backed) t.backMs += ms
            }
            if (stops > 0.003) {
                if (t == null) {
                    val delay = (nowNs - askedNs) / 1e6
                    t = Trip(prevLog, nowNs, if (delay in 0.0..1500.0) delay else -1.0)
                    trip = t
                } else {
                    t.stillMs = max(t.stillMs, (nowNs - t.endedNs) / 1e6)
                }
                // Riferito a uno schermo da 60 Hz: a 120 Hz lo stesso movimento si divide in due passi
                t.step = max(t.step, stops * 16.7 / ms.coerceIn(8.0, 16.7))
                t.endedNs = nowNs
                t.draws++
                t.to = shownLog
                t.upscale = max(t.upscale, upscale)
            } else if (t != null && nowNs - t.endedNs > 200_000_000L) {
                close(t)
            }
        }
        prevLog = shownLog
        prevNs = nowNs
    }

    @Synchronized
    fun lens(text: String) {
        (trip ?: past.lastOrNull())?.let { if (it.lenses.size < 4) it.lenses.add(text) }
    }

    /** Un errore imprevisto del disegno: il mirino è ripartito da solo, ma va raccontato. */
    @Synchronized
    fun trouble(text: String) {
        troubles++
        lastTrouble = text.take(160)
    }

    /** A quante immagini al secondo lavorava lo schermo subito dopo uno zoom, quando gli si chiede il massimo. */
    @Synchronized
    fun screen(hz: Float) {
        if (hz > 1f) screens.merge(Math.round(hz), 1, Int::plus)
    }

    @Synchronized
    fun lines(): List<String> = trips() +
        (if (screens.isNotEmpty()) listOf("schermo durante gli zoom: " + screens.entries.joinToString(", ") { "${it.key} Hz (${it.value})" }) else emptyList()) +
        (if (troubles > 0) listOf("errori del disegno: $troubles, ultimo $lastTrouble") else emptyList())

    private fun trips(): List<String> = (past + listOfNotNull(trip)).map { tell(it) }

    private fun tell(t: Trip): String =
        String.format(
            Locale.US, "%.1fx → %.1fx: parte dopo %s, dura %.0f ms (%.0f disegni/s), passo %.2f, fermata %.0f ms, sgranato %.1fx%s",
            exp(t.from), exp(t.to), if (t.delayMs < 0) "?" else "%.0f ms".format(Locale.US, t.delayMs),
            (t.endedNs - t.startedNs) / 1e6, max(0, t.draws - 1) * 1e9 / max(1L, t.endedNs - t.startedNs), t.step, t.stillMs, t.upscale,
            (if (t.rushMs > 0) ", in corsa %.0f ms".format(Locale.US, t.rushMs) else "") +
                (if (t.backMs > 0) ", sullo sfondo %.0f ms".format(Locale.US, t.backMs) else "") +
                (if (t.lenses.isEmpty()) "" else ", lenti: " + t.lenses.joinToString("; "))
        )

    private fun close(t: Trip) {
        trip = null
        // I ritocchi minuscoli non interessano
        if (abs(t.to - t.from) < 0.05) return
        past.addLast(t)
        while (past.size > 18) past.removeFirst()
        onTrip?.invoke(tell(t))
    }
}
