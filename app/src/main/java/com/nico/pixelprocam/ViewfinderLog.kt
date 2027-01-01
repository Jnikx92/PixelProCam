package com.nico.pixelprocam

import java.util.Locale
import kotlin.math.max

/**
 * Registro delle misure del mirino, solo nell'app di prova (Kotlin puro): modalità per modalità, quante immagini manda la
 * fotocamera, quante se ne mostrano, quanto durano le fermate e di chi è la colpa. Sono gli stessi numeri presi a mano dalle
 * registrazioni dello schermo: così una prova sul telefono si legge invece di riguardarla.
 */
class ViewfinderLog(private val clock: () -> String = { "" }, private val say: (String) -> Unit = {}) {

    private companion object {
        private const val HOLD_MS = 70.0
        private const val BREAK_MS = 1_500.0
        private const val BIN_MS = 5
        private const val BINS = 60
        private const val MAX_HOLDS = 60
    }

    private class Row {
        var ms = 0.0
        var arrived = 0
        var shown = 0
        var ours = 0
        var oursWorst = 0.0
        var camera = 0
        var cameraWorst = 0.0
        var lostMs = 0.0
        var rushMs = 0.0
        var wideMs = 0.0
        val ages = IntArray(BINS)
    }

    private val rows = LinkedHashMap<String, Row>()
    private val holds = ArrayDeque<String>()
    /** Modalità e fotocamera in uso, come si leggono sullo schermo. */
    @Volatile var mode = ""
    private var shownTs = 0L
    private var shownNs = 0L
    private var arrivedNs = 0L
    private var since = 0

    /** La fotocamera ha consegnato un'immagine. */
    @Synchronized
    fun arrived(nowNs: Long) {
        arrivedNs = nowNs
        since++
    }

    /**
     * Sullo schermo c'è l'immagine [ts]. [speed] = schermi al secondo che la scena sta attraversando, [rushing] e [wide] =
     * mirino in corsa, sguardo largo per il riquadro.
     */
    @Synchronized
    fun shown(ts: Long, nowNs: Long, zoom: Double, speed: Double, rushing: Boolean, wide: Boolean) {
        if (ts == shownTs) return
        val gap = (nowNs - shownNs) / 1e6
        val fresh = shownNs == 0L || gap > BREAK_MS || ts < shownTs
        shownTs = ts
        shownNs = nowNs
        val came = since
        since = 0
        if (fresh) return
        val row = rows.getOrPut("$mode ${zone(zoom)}") { Row() }
        row.ms += gap
        row.arrived += came
        row.shown++
        if (rushing) row.rushMs += gap
        if (wide) row.wideMs += gap
        row.ages[((nowNs - arrivedNs) / 1e6 / BIN_MS).toInt().coerceIn(0, BINS - 1)]++
        if (gap <= HOLD_MS) return
        // Se intanto sono arrivate due immagini o più l'attesa è nostra, altrimenti è la fotocamera che non ne mandava
        val mine = came >= 3
        if (mine) {
            row.ours++
            row.oursWorst = max(row.oursWorst, gap)
        } else {
            row.camera++
            row.cameraWorst = max(row.cameraWorst, gap)
        }
        row.lostMs += gap
        note(
            "%s %s %.1fx: ferma %.0f ms, %s, %d arrivate, %.1f schermi/s%s%s".format(
                Locale.US, clock(), mode, zoom, gap, if (mine) "nostra" else "della fotocamera", came, speed,
                if (rushing) ", in corsa" else "", if (wide) ", sguardo largo" else ""
            )
        )
    }

    /** Un fatto da ricordare insieme alle fermate: per esempio quanto è durato un cambio di modalità. */
    @Synchronized
    fun note(text: String) {
        holds.addLast(text)
        while (holds.size > MAX_HOLDS) holds.removeFirst()
        say(text)
    }

    @Synchronized
    fun lines(): List<String> = rows.map { (name, r) ->
        val s = max(0.001, r.ms / 1000)
        "%s: %.0f s, arrivate %.1f/s, mostrate %.1f/s, fermate nostre %d (max %.0f ms), della fotocamera %d (max %.0f ms), tempo perso %.1f%%, attesa %d ms (95%% %d), in corsa %.0f%%, sguardo largo %.0f%%".format(
            Locale.US, name, s, r.arrived / s, r.shown / s, r.ours, r.oursWorst, r.camera, r.cameraWorst, r.lostMs / max(1.0, r.ms) * 100,
            share(r.ages, 0.5), share(r.ages, 0.95), r.rushMs / max(1.0, r.ms) * 100, r.wideMs / max(1.0, r.ms) * 100
        )
    } + holds

    private fun share(bins: IntArray, part: Double): Int {
        val goal = bins.sum() * part
        var sum = 0
        for (i in bins.indices) {
            sum += bins[i]
            if (sum >= goal) return (i + 1) * BIN_MS
        }
        return BINS * BIN_MS
    }

    private fun zone(zoom: Double): String = when {
        zoom < 0.97 -> "sotto 1x"
        zoom < 1.97 -> "1-2x"
        zoom < 4.9 -> "2-5x"
        zoom < 15 -> "5-15x"
        else -> "oltre 15x"
    }
}
