package com.nico.pixelprocam

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Perché l'app si è chiusa, e che cosa stava facendo: finisce nella diagnostica, niente esce dal telefono da solo.
 *
 * Un errore del nostro codice lo si scrive in un file un attimo prima che l'app muoia. Per tutto il resto (grafica, memoria, app che non
 * risponde) Android tiene un registro delle chiusure, anche di quelle vecchie, e per quelle del codice nativo conserva il punto esatto.
 */
object CloseNotes {

    private const val ERRORS = "chiusure.txt"
    private const val SESSIONS = "sessioni.txt"
    private const val MAX_ERRORS = 24_000
    private const val MAX_SESSIONS = 40_000
    private const val BREAK = "\u0001"

    @Volatile private var before: Thread.UncaughtExceptionHandler? = null
    /** Che cosa scrivere della sessione in corso se l'app muore di colpo. */
    @Volatile var story: (() -> String)? = null

    fun listen(context: Context) {
        if (before != null) return
        val dir = context.applicationContext.filesDir
        before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val text = StringBuilder("${now()} thread ${thread.name}\n").append(error.stackTraceToString().take(9_000))
                append(File(dir, ERRORS), text.toString(), MAX_ERRORS)
                story?.invoke()?.let { append(File(dir, SESSIONS), "${now()} chiusa da un errore\n$it", MAX_SESSIONS) }
            } catch (_: Throwable) {
            }
            before?.uncaughtException(thread, error)
        }
    }

    /** Uscendo dall'app si mette da parte il registro di questa sessione: la prossima diagnostica lo riporta. */
    fun keep(context: Context, text: String) {
        try {
            append(File(context.filesDir, SESSIONS), "${now()}\n$text", MAX_SESSIONS)
        } catch (_: Throwable) {
        }
    }

    /** Le righe per la diagnostica: chiusure secondo Android, errori nostri, sessioni precedenti. */
    fun report(context: Context): String = buildString {
        appendLine("== Chiusure ==")
        val exits = try { exits(context) } catch (e: Throwable) { listOf("registro di Android non leggibile: ${e.javaClass.simpleName}") }
        if (exits.isEmpty()) appendLine("nessuna")
        for (line in exits) appendLine(line)
        val errors = read(File(context.filesDir, ERRORS))
        if (errors.isNotEmpty()) {
            appendLine()
            appendLine("== Errori nostri ==")
            for (e in errors.takeLast(4)) appendLine(e.trim())
        }
        val sessions = read(File(context.filesDir, SESSIONS))
        if (sessions.isNotEmpty()) {
            appendLine()
            appendLine("== Sessioni precedenti ==")
            for (s in sessions.takeLast(8)) appendLine(s.trim())
        }
    }

    /** L'ultima volta l'app è caduta per un errore, suo o del telefono? Sulle versioni che non lo dicono si pensa di sì. */
    fun lastWasCrash(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        return try {
            val manager = context.getSystemService(ActivityManager::class.java)
            val last = manager.getHistoricalProcessExitReasons(context.packageName, 0, 6).firstOrNull { it.processName == context.packageName }
            last == null || last.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || last.reason == ApplicationExitInfo.REASON_CRASH ||
                last.reason == ApplicationExitInfo.REASON_ANR || last.reason == ApplicationExitInfo.REASON_SIGNALED
        } catch (_: Exception) {
            true
        }
    }

    private fun exits(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return listOf("registro non disponibile su questa versione di Android")
        val manager = context.getSystemService(ActivityManager::class.java)
        val out = ArrayList<String>()
        var traces = 0
        for (info in manager.getHistoricalProcessExitReasons(context.packageName, 0, 16)) {
            val process = if (info.processName == context.packageName) "" else " [${info.processName.substringAfterLast(':')}]"
            out.add(
                "${SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date(info.timestamp))}$process ${reason(info)}" +
                    (if (info.description.isNullOrBlank()) "" else ": ${info.description}") +
                    " (stato ${info.status}, importanza ${info.importance}, memoria ${info.pss / 1024} MB)"
            )
            val telling = info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || info.reason == ApplicationExitInfo.REASON_ANR
            if (!telling || traces >= 4) continue
            val bytes = try { info.traceInputStream?.use { it.readBytes() } } catch (_: Throwable) { null } ?: continue
            traces++
            val text = if (info.reason == ApplicationExitInfo.REASON_ANR) mainThread(String(bytes)) else try { Tombstone.tell(bytes) } catch (_: Throwable) { "" }
            for (line in text.lines()) if (line.isNotBlank()) out.add("    $line")
        }
        return out
    }

    private fun reason(info: ApplicationExitInfo): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return when (info.reason) {
            ApplicationExitInfo.REASON_CRASH -> "ERRORE DEL CODICE"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "ERRORE NATIVO"
            ApplicationExitInfo.REASON_ANR -> "APP BLOCCATA"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "memoria del telefono finita"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "troppe risorse"
            ApplicationExitInfo.REASON_SIGNALED -> "fermata dal sistema"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "chiusa da te o aggiornata"
            ApplicationExitInfo.REASON_USER_STOPPED -> "utente cambiato"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "morto un servizio che usava"
            ApplicationExitInfo.REASON_EXIT_SELF -> "uscita da sé"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "non partita"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permesso cambiato"
            ApplicationExitInfo.REASON_OTHER -> "altro"
            else -> "motivo ${info.reason}"
        }
    }

    /** Di un blocco serve ciò che stava facendo il thread della schermata. */
    private fun mainThread(text: String): String {
        val from = text.indexOf("\"main\" ")
        if (from < 0) return ""
        val to = text.indexOf("\n\n", from).let { if (it < 0) text.length else it }
        return text.substring(from, to).lines().take(34).joinToString("\n") { it.trim() }
    }

    private fun now(): String = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())

    private fun read(file: File): List<String> = try { file.readText().split(BREAK).filter { it.isNotBlank() } } catch (_: Exception) { emptyList() }

    /** In fondo al file, e dall'inizio si tolgono le note più vecchie. */
    @Synchronized
    private fun append(file: File, note: String, most: Int) {
        val notes = ArrayDeque(read(file))
        notes.addLast(note)
        while (notes.size > 1 && notes.sumOf { it.length } > most) notes.removeFirst()
        file.writeText(notes.joinToString(BREAK))
    }
}

/**
 * Legge il rapporto che Android fa di un errore nativo (formato "tombstone", protocol buffer): segnale, messaggio e le chiamate del thread
 * che è caduto. Solo ciò che serve, senza librerie.
 */
internal object Tombstone {

    private class Field(val number: Int, val wire: Int, val value: Long, val from: Int, val to: Int)

    private fun fields(b: ByteArray, from: Int, to: Int): List<Field> {
        val out = ArrayList<Field>()
        var at = from
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (at < to) {
                val x = b[at++].toInt()
                v = v or ((x and 0x7F).toLong() shl shift)
                if (x and 0x80 == 0) break
                shift += 7
            }
            return v
        }
        while (at < to) {
            val tag = varint().toInt()
            when (tag and 7) {
                0 -> out.add(Field(tag ushr 3, 0, varint(), 0, 0))
                1 -> { out.add(Field(tag ushr 3, 1, 0L, at, at + 8)); at += 8 }
                2 -> {
                    val n = varint().toInt()
                    if (n < 0 || at + n > to) return out
                    out.add(Field(tag ushr 3, 2, 0L, at, at + n))
                    at += n
                }
                5 -> { out.add(Field(tag ushr 3, 5, 0L, at, at + 4)); at += 4 }
                else -> return out
            }
        }
        return out
    }

    private fun text(b: ByteArray, f: Field?): String = if (f == null || f.wire != 2) "" else String(b, f.from, f.to - f.from)

    fun tell(b: ByteArray): String {
        val all = fields(b, 0, b.size)
        val tid = all.firstOrNull { it.number == 6 }?.value ?: -1L
        val out = StringBuilder()
        all.firstOrNull { it.number == 10 }?.let { s ->
            val f = fields(b, s.from, s.to)
            out.append(text(b, f.firstOrNull { it.number == 2 })).append(' ').append(text(b, f.firstOrNull { it.number == 4 })).append('\n')
        }
        text(b, all.firstOrNull { it.number == 14 }).let { if (it.isNotBlank()) out.append("messaggio: ").append(it.take(600)).append('\n') }
        for (c in all.filter { it.number == 15 }) text(b, fields(b, c.from, c.to).firstOrNull { it.number == 1 }).let { if (it.isNotBlank()) out.append("causa: ").append(it).append('\n') }
        // I thread sono una mappa: numero del thread, poi il thread
        for (entry in all.filter { it.number == 16 }) {
            val pair = fields(b, entry.from, entry.to)
            if (pair.firstOrNull { it.number == 1 }?.value != tid) continue
            val t = pair.firstOrNull { it.number == 2 } ?: continue
            val thread = fields(b, t.from, t.to)
            out.append("thread ").append(text(b, thread.firstOrNull { it.number == 2 })).append('\n')
            for ((n, frame) in thread.filter { it.number == 4 }.take(28).withIndex()) {
                val f = fields(b, frame.from, frame.to)
                val name = text(b, f.firstOrNull { it.number == 4 }).ifEmpty { "0x" + java.lang.Long.toHexString(f.firstOrNull { it.number == 1 }?.value ?: 0L) }
                out.append('#').append(n).append(' ').append(name.take(150)).append("  ").append(text(b, f.firstOrNull { it.number == 6 }).substringAfterLast('/')).append('\n')
            }
        }
        return out.toString()
    }
}
