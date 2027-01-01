package com.nico.pixelprocam

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.AttributeSet
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import androidx.annotation.RequiresApi
import java.util.Locale

/**
 * Il metronomo delle animazioni. Da Android 15 lo schermo decide da sé quante immagini mostrare: corre a 120 solo per ciò che si
 * sposta, e tiene a 60 ciò che si ridisegna al suo posto, come lo zoom e i vetri degli stili (nel video del 1/1/2027 la schermata
 * Home andava a 120 e il nostro zoom a 60). Questo punto invisibile si ridisegna a ogni passo di un'animazione e chiede lui la
 * velocità piena; finita l'animazione non si ridisegna più, e lo schermo torna a risparmiare.
 */
class PaceView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    /** La velocità massima dello schermo, in immagini al secondo. Zero: ancora da chiedere. */
    var top = 0f
        private set

    /** Il modo di chiederla: vedi [ScreenPace.Way]. */
    var way = ScreenPace.Way.SCROLL
        set(value) {
            field = value
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && value != ScreenPace.Way.RATE) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Un passo di un'animazione. */
    fun beat() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || !isAttachedToWindow) return
        if (top == 0f) learn()
        // Uno alla volta: due richieste diverse insieme Android le considera in conflitto
        when (way) {
            ScreenPace.Way.SCROLL -> setFrameContentVelocity(FAST)
            ScreenPace.Way.RATE -> requestedFrameRate = top
            ScreenPace.Way.WINDOW -> return
        }
        invalidate()
    }

    private fun learn() {
        val now = display ?: return
        val mode = now.mode
        top = now.supportedModes.filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
            .maxOfOrNull { it.refreshRate } ?: now.refreshRate
    }

    private companion object {
        const val FAST = 24_000f
    }
}

/**
 * Misura com'è andato ogni zoom: quante immagini al secondo ha mostrato lo schermo e quanto è costato prepararle. I tre modi di
 * chiedere la velocità piena si alternano da soli ogni qualche zoom, a mirino fermo: la diagnostica dice quale di loro il
 * telefono ascolta, e resterà quello. Solo nella versione di prova.
 */
class ScreenPace(private val window: Window, private val beat: PaceView) {

    enum class Way(val label: String) {
        /** Come Android quando si scorre una pagina: "qui dentro il contenuto corre". */
        SCROLL("come scorrendo"),
        /** La velocità chiesta per nome, 120. */
        RATE("velocità chiesta"),
        /** La finestra intera rinuncia al risparmio. */
        WINDOW("tutta la finestra")
    }

    private class Log {
        var trips = 0
        /** Tempo tra un'immagine e la successiva: finito lo zoom se ne vedono meno, quindi conta il valore di mezzo. */
        val gap = FloatArray(KEEP)
        var gaps = 0
        val total = FloatArray(KEEP)
        val card = FloatArray(KEEP)
        var count = 0
        var late = 0
    }

    private val logs = Array(Way.entries.size) { Log() }
    private var way = Way.SCROLL
    private var tripsInRow = 0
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

    /** Ritorna il modo in uso, da scrivere accanto allo zoom negli appunti. */
    val now: String get() = way.label

    fun zoomStarts() {
        if (zooming) return
        zooming = true
        synchronized(logs) { lastVsync = 0L; logs[way.ordinal].trips++ }
    }

    /** Lo zoom è finito da un po': è il momento di provare l'altro modo, se tocca a lui. */
    fun zoomRests() {
        if (!zooming) return
        zooming = false
        if (++tripsInRow < IN_A_ROW || Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        tripsInRow = 0
        try { change() } catch (_: Exception) { }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun change() {
        val next = Way.entries[(way.ordinal + 1) % Way.entries.size]
        beat.way = next
        if (next == Way.WINDOW || way == Way.WINDOW) {
            window.isFrameRatePowerSavingsBalanced = next != Way.WINDOW
            window.attributes = window.attributes.apply { preferredRefreshRate = if (next == Way.WINDOW) beat.top else 0f }
        }
        synchronized(logs) { way = next }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun note(m: FrameMetrics) {
        if (!zooming || m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
        val at = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val card = m.getMetric(FrameMetrics.GPU_DURATION)
        val limit = m.getMetric(FrameMetrics.DEADLINE)
        synchronized(logs) {
            val l = logs[way.ordinal]
            val gap = (at - lastVsync) / 1e6
            if (lastVsync != 0L && gap in 2.0..60.0) l.gap[l.gaps++ % KEEP] = gap.toFloat()
            lastVsync = at
            val i = l.count % KEEP
            l.total[i] = total / 1e6f
            l.card[i] = card / 1e6f
            l.count++
            if (limit > 0 && total > limit) l.late++
        }
    }

    fun lines(): List<String> = synchronized(logs) {
        Way.entries.mapNotNull { w ->
            val l = logs[w.ordinal]
            if (l.gaps < 20) return@mapNotNull null
            val n = minOf(l.count, KEEP)
            val total = l.total.copyOf(n).apply { sort() }
            val card = l.card.copyOf(n).apply { sort() }
            val gap = l.gap.copyOf(minOf(l.gaps, KEEP)).apply { sort() }
            String.format(
                Locale.US, "%s: %.0f immagini al secondo in %d zoom; prepararne una %.1f ms di solito, %.1f nel peggior 5%%; scheda grafica %.1f e %.1f; in ritardo %.0f%%",
                w.label, 1000.0 / gap[gap.size / 2], l.trips, total[n / 2], total[(n * 95) / 100], card[n / 2], card[(n * 95) / 100], 100.0 * l.late / l.count
            )
        }
    }

    private companion object {
        const val KEEP = 2400
        const val IN_A_ROW = 3
    }
}
