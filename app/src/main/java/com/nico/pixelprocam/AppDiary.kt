package com.nico.pixelprocam

import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Il registro dell'app di prova: ogni tocco, gesto, cambio di modalità, impostazione, zoom, foto, video, ritardo dello schermo, avviso,
 * batteria e calore, una riga per fatto con l'ora al millesimo (richiesta del 2/1/2027). Serve a rileggere una prova senza doverla rifare.
 * Niente immagini e niente posizione; nella versione finale non c'è (Kotlin puro).
 */
class AppDiary(private val clock: () -> String) {

    /** Una cosa che si può scegliere, o che la fotocamera sta facendo. Si riscrive solo quando cambia [key]. */
    class Fact(val name: String, val value: String, val key: String = value)

    private val fresh = StringBuilder()
    private var last = ""
    private var again = 0
    private val known = HashMap<String, Fact>()

    @Synchronized
    fun note(kind: String, text: String) {
        val line = "$kind: ${text.replace('\n', ' ').take(LONGEST)}"
        // La stessa riga di prima si conta e basta
        if (line == last) { again++; return }
        closeRepeats()
        last = line
        write(line)
        if (fresh.length > MOST) fresh.delete(0, fresh.indexOf("\n", MOST / 4) + 1)
    }

    /** Com'è tutto adesso: si scrive solo ciò che è cambiato dall'ultima volta. */
    @Synchronized
    fun state(kind: String, now: List<Fact>) {
        val news = ArrayList<String>()
        for (fact in now) {
            val was = known.put("$kind/${fact.name}", fact)
            if (was == null) news.add("${fact.name} ${fact.value}")
            else if (was.key != fact.key) news.add("${fact.name} da ${was.value} a ${fact.value}")
            // Finché vale lo stesso si ricorda il valore da cui si era partiti
            else known["$kind/${fact.name}"] = was
        }
        if (news.isNotEmpty()) note(kind, news.joinToString(", "))
    }

    /** Le righe nuove, da mettere da parte. */
    @Synchronized
    fun take(): String {
        closeRepeats()
        return fresh.toString().also { fresh.setLength(0) }
    }

    private fun closeRepeats() {
        if (again > 0) write(if (again == 1) "  (un'altra volta)" else "  (altre $again volte)")
        again = 0
    }

    private fun write(line: String) {
        fresh.append(clock()).append("  ").append(line).append('\n')
    }

    private companion object {
        const val LONGEST = 700
        const val MOST = 200_000
    }
}

/** Le righe del registro su file, poche per volta e fuori dal filo dello schermo: se l'app si chiude di colpo ciò che è successo prima c'è. */
class DiaryFile(private val file: File, private val most: Int = 700_000) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "registro").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    fun save(text: String) {
        if (text.isEmpty()) return
        run { saveNow(text) }
    }

    /** Un lavoro qualsiasi del registro, in fila dopo gli altri. */
    fun run(work: () -> Unit) {
        try { worker.execute { try { work() } catch (_: Throwable) { } } } catch (_: RejectedExecutionException) { }
    }

    @Synchronized
    fun saveNow(text: String) {
        if (text.isEmpty()) return
        try {
            file.appendText(text)
            if (file.length() > most) {
                // Si tolgono le righe più vecchie, intere
                val all = file.readText()
                val from = all.indexOf('\n', all.length - most * 2 / 3) + 1
                file.writeText(all.substring(from))
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun read(): String = try { file.readText() } catch (_: Exception) { "" }
}

/** Che cosa ha fatto un dito, o due, da quando si appoggia a quando si alza. Misure in dp, tempi in millesimi (Kotlin puro). */
class FingerNotes {
    private var name = ""
    private var fromX = 0f
    private var fromY = 0f
    private var far = 0f
    private var fingers = 0
    private var spread = 0f
    private var nowSpread = 0f
    private var startedMs = 0L
    private var late = 0L

    /** [late]: quanto il tocco ha aspettato prima che l'app lo vedesse. */
    fun down(name: String, x: Float, y: Float, atMs: Long, late: Long) {
        this.name = name
        fromX = x
        fromY = y
        startedMs = atMs
        this.late = late
        far = 0f
        fingers = 1
        spread = 0f
        nowSpread = 0f
    }

    /** [apart]: distanza tra le prime due dita, zero se ce n'è una sola. */
    fun move(x: Float, y: Float, count: Int, apart: Float) {
        far = max(far, hypot(x - fromX, y - fromY))
        fingers = max(fingers, count)
        if (apart > 0f) {
            if (spread == 0f) spread = apart
            nowSpread = apart
        }
    }

    fun up(x: Float, y: Float, atMs: Long, lost: Boolean): String {
        val ms = atMs - startedMs
        val did = when {
            fingers >= 2 -> String.format(Locale.US, "%d dita su %s, %s, %d ms", fingers, name, if (spread > 0f) pinch(nowSpread / spread) else "ferme", ms)
            far >= 12f -> "trascinato da $name: ${way(x - fromX, y - fromY)}, $ms ms"
            ms >= 450L -> "tenuto premuto su $name $ms ms"
            else -> String.format(Locale.US, "tocco su %s (%.0f, %.0f), %d ms", name, fromX, fromY, ms)
        }
        return did + (if (lost) ", interrotto" else "") + (if (late >= 16L) ", visto dopo $late ms" else "")
    }

    private fun pinch(k: Float): String =
        if (abs(k - 1f) < 0.05f) "alla stessa distanza" else String.format(Locale.US, if (k > 1f) "allargate x%.2f" else "strette x%.2f", k)

    private fun way(dx: Float, dy: Float): String {
        val sides = ArrayList<String>()
        if (abs(dx) >= 6f) sides.add(String.format(Locale.US, "%.0f dp a %s", abs(dx), if (dx > 0f) "destra" else "sinistra"))
        if (abs(dy) >= 6f) sides.add(String.format(Locale.US, "%.0f dp in %s", abs(dy), if (dy > 0f) "giù" else "su"))
        return sides.joinToString(" e ").ifEmpty { "e ritorno" }
    }
}
