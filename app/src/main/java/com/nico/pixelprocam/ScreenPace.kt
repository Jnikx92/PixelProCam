package com.nico.pixelprocam

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.RequiresApi
import java.util.Locale

/**
 * Lo schermo alla sua velocità piena finché l'app è davanti. Da Android 15 decide da sé quante immagini mostrare: corre a 120 solo per
 * ciò che si sposta, e tiene a 60 ciò che si ridisegna al suo posto, come lo zoom e i vetri degli stili. Sul Pixel 11 Pro XL si sono
 * provati tre modi di chiedere di più (diagnostica del 2/1/2027): dire che il contenuto corre, o chiedere 120 per nome, non basta, e
 * lo zoom resta a 60; quando è la finestra intera a rinunciare al risparmio va a 120, e nessuna immagine arriva in ritardo.
 */
object FullPace {
    /** La velocità massima di questo schermo, alla misura che sta usando. Zero: non si sa. */
    fun top(display: Display?): Float {
        val now = display?.mode ?: return 0f
        return display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxOfOrNull { it.refreshRate } ?: now.refreshRate
    }

    /** Si chiede una volta, a schermata aperta: cambiarlo a ogni zoom costerebbe un'impaginazione proprio quando parte. */
    fun ask(window: Window, display: Display?) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) window.isFrameRatePowerSavingsBalanced = false
            val top = top(display)
            if (top > 0f && window.attributes.preferredRefreshRate != top) {
                window.attributes = window.attributes.apply { preferredRefreshRate = top }
            }
        } catch (_: Exception) {
        }
    }
}

/** Misura com'è andato ogni zoom: quante immagini al secondo ha mostrato lo schermo e quanto è costato prepararle. Solo nella versione di prova. */
class ScreenPace(private val window: Window) {

    private var trips = 0
    /** Tempo tra un'immagine e la successiva: finito lo zoom se ne vedono meno, quindi conta il valore di mezzo. */
    private val gap = FloatArray(KEEP)
    private var gaps = 0
    private val total = FloatArray(KEEP)
    private val card = FloatArray(KEEP)
    private var count = 0
    private var late = 0
    private val lock = Any()
    @Volatile private var zooming = false
    /** Chi vuole sapere di ogni gruppo di immagini in ritardo, e di che cosa le ha fatte aspettare. */
    @Volatile var onLate: ((String) -> Unit)? = null
    private var shown = 0L
    private var slow = 0L
    private var slowest = 0L
    private var bunch = 0
    private var bunchWorst = 0L
    private var bunchStory = ""
    private var calm = 0
    private var lastVsync = 0L
    private var thread: HandlerThread? = null

    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) note(m) }

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || thread != null) return
        try {
            val t = HandlerThread("ritmo").also { it.start() }
            thread = t
            window.addOnFrameMetricsAvailableListener(listener, Handler(t.looper))
        } catch (_: Exception) {
            stop()
        }
    }

    fun stop() {
        val t = thread ?: return
        thread = null
        try { window.removeOnFrameMetricsAvailableListener(listener) } catch (_: Exception) { }
        t.quitSafely()
    }

    fun zoomStarts() {
        if (zooming) return
        zooming = true
        synchronized(lock) { lastVsync = 0L; trips++ }
    }

    fun zoomRests() {
        zooming = false
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun note(m: FrameMetrics) {
        if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
        watch(m)
        if (!zooming) return
        val at = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        val whole = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val drawn = m.getMetric(FrameMetrics.GPU_DURATION)
        val limit = m.getMetric(FrameMetrics.DEADLINE)
        synchronized(lock) {
            val step = (at - lastVsync) / 1e6
            if (lastVsync != 0L && step in 2.0..60.0) gap[gaps++ % KEEP] = step.toFloat()
            lastVsync = at
            val i = count % KEEP
            total[i] = whole / 1e6f
            card[i] = drawn / 1e6f
            count++
            if (limit > 0 && whole > limit) late++
        }
    }

    /** Un'immagine che arriva oltre due passi in ritardo si vede: quante di fila, quanto la peggiore e dove è andato il tempo. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun watch(m: FrameMetrics) {
        val tell = onLate ?: return
        val whole = m.getMetric(FrameMetrics.TOTAL_DURATION)
        fun ms(key: Int) = m.getMetric(key) / 1_000_000L
        synchronized(lock) {
            shown++
            if (whole > SLOW_NS) {
                slow++
                slowest = maxOf(slowest, whole)
                bunch++
                calm = 0
                if (whole > bunchWorst) {
                    bunchWorst = whole
                    bunchStory = "schermata occupata ${ms(FrameMetrics.UNKNOWN_DELAY_DURATION)}, tocchi ${ms(FrameMetrics.INPUT_HANDLING_DURATION)}, " +
                        "animazioni ${ms(FrameMetrics.ANIMATION_DURATION)}, misure ${ms(FrameMetrics.LAYOUT_MEASURE_DURATION)}, disegno ${ms(FrameMetrics.DRAW_DURATION)}, " +
                        "passaggio ${ms(FrameMetrics.SYNC_DURATION)}, comandi ${ms(FrameMetrics.COMMAND_ISSUE_DURATION)}, scheda grafica ${ms(FrameMetrics.GPU_DURATION)}"
                }
                return
            }
            if (bunch == 0 || ++calm < 3) return
            tell("${if (bunch == 1) "un'immagine" else "$bunch immagini"} in ritardo, la peggiore ${bunchWorst / 1_000_000L} ms: $bunchStory")
            bunch = 0
            bunchWorst = 0L
        }
    }

    /** Com'è andata tutta la sessione, non solo gli zoom. */
    fun whole(): String = synchronized(lock) {
        if (shown == 0L) "-" else String.format(Locale.US, "%d immagini, %d oltre 20 ms (%.2f%%), la peggiore %d ms", shown, slow, 100.0 * slow / shown, slowest / 1_000_000L)
    }

    /** Il riassunto per la diagnostica; niente se non si è ancora zoomato abbastanza. */
    fun lines(): List<String> = synchronized(lock) {
        if (gaps < 20) return emptyList()
        val n = minOf(count, KEEP)
        val whole = total.copyOf(n).apply { sort() }
        val drawn = card.copyOf(n).apply { sort() }
        val steps = gap.copyOf(minOf(gaps, KEEP)).apply { sort() }
        listOf(
            String.format(
                Locale.US, "%.0f immagini al secondo in %d zoom; prepararne una %.1f ms di solito, %.1f nel peggior 5%%; scheda grafica %.1f e %.1f; in ritardo %.0f%%",
                1000.0 / steps[steps.size / 2], trips, whole[n / 2], whole[(n * 95) / 100], drawn[n / 2], drawn[(n * 95) / 100], 100.0 * late / count
            )
        )
    }

    private companion object {
        const val KEEP = 2400
        const val SLOW_NS = 20_000_000L
    }
}
