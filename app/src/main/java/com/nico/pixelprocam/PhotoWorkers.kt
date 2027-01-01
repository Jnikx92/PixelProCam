package com.nico.pixelprocam

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Pochi thread condivisi per i calcoli sulle foto: due core restano sempre liberi per il mirino. */
object PhotoWorkers {

    val threads: Int = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)

    private val pool: ExecutorService by lazy {
        Executors.newFixedThreadPool(threads) { task ->
            Thread({
                // Un gradino sotto il mirino: mentre si fondono gli scatti di prima la fotocamera non deve rallentare. Non di più, o il
                // telefono li sposterebbe sui core piccoli e la foto sarebbe pronta molto dopo
                try { android.os.Process.setThreadPriority(5) } catch (_: Throwable) { }
                task.run()
            }, "gcampro-foto").apply { isDaemon = true }
        }
    }

    /** Divide [total] righe in fasce da [band] e aspetta che siano finite tutte. */
    fun rows(total: Int, band: Int, body: (top: Int, rows: Int) -> Unit) {
        val jobs = ArrayList<Callable<Unit>>()
        var top = 0
        while (top < total) {
            val first = top
            val count = minOf(band, total - top)
            jobs.add(Callable { body(first, count) })
            top += count
        }
        for (f in pool.invokeAll(jobs)) f.get()
    }

    fun <T> each(items: List<T>, body: (T) -> Unit) {
        for (f in pool.invokeAll(items.map { Callable { body(it) } })) f.get()
    }
}
