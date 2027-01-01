package com.nico.pixelprocam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/**
 * Come cambiano luce, colore e ritmo mentre si registra, per la diagnostica: passando dalla luce al buio si vede se l'esposizione arriva
 * piano o a scalini, e se la fotocamera rallenta. Una nota quando qualcosa cambia davvero, e comunque ogni pochi secondi.
 */
class FilmLight {

    private class Film(val title: String, val from: Long) {
        val points = ArrayList<String>()
        var light = 0.0
        var at = Long.MIN_VALUE
        var before = 0.0
        var jump = 0.0
        var jumpAt = 0L
        var slowest = 0L
    }

    private val films = ArrayDeque<Film>()
    private var open: Film? = null

    @Synchronized
    fun start(title: String, nowMs: Long) {
        val film = Film(title, nowMs)
        films.addLast(film)
        while (films.size > MOST) films.removeFirst()
        open = film
    }

    @Synchronized
    fun stop() {
        open = null
    }

    /** I valori di un'immagine registrata. [boost] = guadagno aggiunto dopo il sensore (100 = nessuno). */
    @Synchronized
    fun note(nowMs: Long, iso: Int, boost: Int, exposureNs: Long, frameNs: Long, red: Float, blue: Float, zoom: Float) {
        val film = open ?: return
        if (iso <= 0 || exposureNs <= 0L) return
        val light = ln(iso.toDouble() * boost / 100.0 * exposureNs) / LN2
        if (film.before != 0.0 && abs(light - film.before) > abs(film.jump)) {
            film.jump = light - film.before
            film.jumpAt = nowMs - film.from
        }
        film.before = light
        if (frameNs > film.slowest) film.slowest = frameNs
        val quiet = nowMs - film.at
        val due = film.at == Long.MIN_VALUE || quiet >= CALM_MS || (quiet >= STEP_MS && abs(light - film.light) >= CHANGE)
        if (!due || film.points.size >= POINTS) return
        film.light = light
        film.at = nowMs
        film.points.add(
            String.format(
                Locale.US, "%.1fs ISO %d%s %.1fms %s r%.2f b%.2f %.1fx", (nowMs - film.from) / 1000f, iso,
                if (boost != 100) String.format(Locale.US, "x%.2f", boost / 100f) else "", exposureNs / 1e6,
                if (frameNs > 0L) "${(1e9 / frameNs + 0.5).toInt()}/s" else "-", red, blue, zoom
            )
        )
    }

    @Synchronized
    fun lines(): List<String> = films.map { f ->
        val step = String.format(Locale.US, "scalino più grande %+.2f stop a %.1fs", f.jump, f.jumpAt / 1000f)
        val slow = if (f.slowest > 0L) ", immagine più lunga ${f.slowest / 1_000_000} ms" else ""
        "${f.title}: $step$slow | ${f.points.joinToString(" | ")}"
    }

    private companion object {
        const val MOST = 6
        const val POINTS = 24
        const val STEP_MS = 400L
        const val CALM_MS = 4_000L
        const val CHANGE = 0.20
        val LN2 = ln(2.0)
    }
}
