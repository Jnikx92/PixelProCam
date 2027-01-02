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
        if (!zooming || m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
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
    }
}
