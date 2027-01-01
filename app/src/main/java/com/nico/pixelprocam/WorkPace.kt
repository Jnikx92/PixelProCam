package com.nico.pixelprocam

import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import androidx.annotation.RequiresApi

/**
 * Dice ad Android, immagine per immagine, quanto ci mette il mirino e quanto tempo ha: con questi due numeri il telefono sceglie i
 * core e la loro velocità. Durante uno zoom servono quelli veloci, subito; a mirino fermo bastano i piccoli, e non si scalda.
 * Dove Android non lo sa fare (prima del 12, o telefoni che non lo offrono) non succede niente.
 */
class WorkPace(private val manager: PerformanceHintManager?) {

    private val threads = LinkedHashSet<Int>()
    private var session: PerformanceHintManager.Session? = null
    private var targetNs = 0L
    private var closed = false

    /** Quanto ci ha messo di solito, e al massimo, un'immagine (millisecondi): per la diagnostica. */
    @Volatile var usualMs = 0.0
        private set
    @Volatile var longestMs = 0.0
        private set
    @Volatile var active = false
        private set

    /** Il thread che chiama lavora per il mirino. */
    fun join() {
        if (manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        synchronized(threads) {
            if (threads.add(Process.myTid())) {
                closeSession()
                targetNs = 0L
            }
        }
    }

    /** Un'immagine ha richiesto [workNs]; ne arriva una ogni [periodNs]. */
    fun report(workNs: Long, periodNs: Long) {
        if (workNs <= 0L) return
        val ms = workNs / 1e6
        usualMs += (ms - usualMs) * 0.05
        if (ms > longestMs) longestMs = ms
        if (manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        synchronized(threads) { tell(workNs, periodNs) }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun tell(workNs: Long, periodNs: Long) {
        // Il resto del tempo serve alla scheda grafica e allo schermo
        val goal = (periodNs * 0.55).toLong().coerceIn(2_000_000L, 20_000_000L)
        try {
            if (session == null && !closed && threads.isNotEmpty()) {
                session = manager?.createHintSession(threads.toIntArray(), goal)
                targetNs = goal
                active = session != null
                if (session == null) closed = true
            }
            val s = session ?: return
            if (kotlin.math.abs(goal - targetNs) > targetNs / 8) {
                s.updateTargetWorkDuration(goal)
                targetNs = goal
            }
            s.reportActualWorkDuration(workNs)
        } catch (_: Throwable) {
            closed = true
            closeSession()
        }
    }

    private fun closeSession() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            session?.close()
        } catch (_: Throwable) {
        }
        session = null
        active = false
    }

    fun close() = synchronized(threads) {
        closed = true
        closeSession()
    }

    fun restartPeak() {
        longestMs = 0.0
    }
}
