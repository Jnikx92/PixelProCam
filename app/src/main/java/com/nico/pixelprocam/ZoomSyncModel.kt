package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Logica dello zoom del mirino (Kotlin puro, nessuna dipendenza Android: si prova anche senza telefono).
 *
 * Problema: tra la richiesta di zoom e il primo fotogramma ripreso con quello zoom passano 150-260 ms, di più quando
 * si deve accendere un'altra lente. Mostrando i fotogrammi come arrivano, il mirino sta fermo e poi salta.
 *
 * Soluzione: ogni CaptureResult dice con quale zoom ESATTO è stato ripreso ogni fotogramma. A ogni aggiornamento dello
 * schermo si decide quale zoom mostrare, su una curva continua, e si ingrandisce il fotogramma più adatto quanto serve:
 * - non si mostra mai un campo più largo di quello ripreso (bordi neri): se il campo largo non c'è ancora lo prestano le
 *   immagini larghe viste poco fa ([backLog]); se non ce ne sono si aspetta e poi si parte piano, invece di saltarci sopra;
 * - i fotogrammi già più stretti del dovuto restano in coda finché la curva non li raggiunge;
 * - tra due fotogrammi validi vince il più recente, a meno che non sia molto più sgranato.
 *
 * Lo zoom dichiarato non basta: una lente può inquadrare l'8% in più o in meno del dovuto. Chi confronta le immagini
 * ([ZoomCompositor]) dice di quanto ogni fotogramma è davvero ingrandito rispetto al dichiarato; qui la differenza si
 * spalma sul movimento ([drift]), così lo zoom arriva dritto sull'immagine vera invece di arrivare e poi assestarsi.
 */
class ZoomSyncModel {

    companion object {
        private const val FRAME_RING = 48
        private const val WANT_RING = 12
        private const val CMD_RING = 64

        private const val MATCH_TOLERANCE_NS = 2_000_000L
        private const val STALE_RESULT_NS = 450_000_000L
        private const val MAX_PREDICT_NS = 140_000_000L
        // Oltre questa attesa i dati di un fotogramma si stimano da quelli vicini. A zoom fermo non cambiano: se il
        // telefono li manda sempre in ritardo non si trattiene il mirino per aspettarli
        private const val RESULT_WAIT_NS = 55_000_000L
        private const val LATE_RESULTS_NS = 12_000_000.0
        private const val LENS_STEADY = 4
        // Tornando indietro piano si anticipa al massimo di tanto; di corsa molto di più, o l'immagine resta ferma ad aspettare
        private const val AHEAD_CALM = 0.85
        private const val AHEAD_RUSH = 2.0
        private const val CALM_SPEED = 3.0
        private const val RUSH_SPEED = 7.0
        // Uscendo di corsa da una lente le si chiede per un attimo tutto il suo campo: è pronto prima di quello della prossima
        private const val WIDEST_FIRST_NS = 36_000_000L
        // Con 30 immagini al secondo un attimo così può cadere tra una ripresa e l'altra, e nessuna avrebbe quel campo
        private const val WIDEST_FRAMES = 1.6
        // Col dito che va e viene: un po' di campo in più, e non si stringe finché non serve parecchio meno
        private const val SWING_SPARE = 0.04
        private const val SWING_LOOSE = 0.35
        // Quanto campo in più tenere pronto mentre il dito corre: al massimo il 22%, in proporzione alla velocità
        private const val SPARE_MOST = 0.20
        private const val SPARE_PER_SPEED = 0.10
        // Dito appoggiato, anche fermo: il campo di riserva c'è già, se la lente in uso ce l'ha (1,25x, non si nota)
        private const val SPARE_HELD = 0.22
        private const val NEW_LENS_MARGIN = 0.33
        private const val STEP_AHEAD = 0.45
        /** Tra quanto il dito deve passare su un'altra lente perché la si accenda. */
        private const val LENS_SOON_S = 0.060
        private const val LATCHED_RING = 15
        /** Una lente nuova va in scena un attimo dopo che il mirino ci è arrivato, mai prima: prima dovrebbe aspettare. */
        private const val WAKE_SPARE_NS = 9_000_000.0
        private const val MOST_WAKE_NS = 260_000_000.0
        private const val RECORD_MARGIN_NS = 10_000_000L

        // I campioni UI vengono riletti con ~1 vsync di ritardo: elimina il tremolio tra thread UI e thread GL
        private const val RESAMPLE_DELAY_NS = 8_500_000L
        private const val SAMPLE_GAP_NS = 40_000_000L
        private const val SAMPLE_STEP_NS = 16_600_000L

        private const val CATCH_UP_RATE = 19.0      // 1/s, molla senza rimbalzo
        private const val BIAS_TAU_S = 0.150
        private const val STEADY_NS = 350_000_000L
        private const val STUCK_NS = 1_300_000_000L
        private const val ROUNDING = 0.06
        private const val PAUSE_NS = 120_000_000L
        // Appena aperta la fotocamera i primi fotogrammi possono avere lo zoom di prima: niente animazione
        private const val OPENING_NS = 500_000_000L

        // Freno della transizione: rallenta quando sta per finire il campo già ripreso o l'immagine è troppo sgranata
        private const val BRAKE_S = 0.055
        private const val PACE_MARGIN_S = 0.035
        private const val PACE = 1.8
        private const val PACE_LEAST = 1.2          // ln/s: più piano di così sembrerebbe ferma
        private const val RESTART_S = 0.070
        private const val MAX_SPEED = 9.0           // ln/s: oltre è un salto di valore, non un movimento
        private const val SOFT_UPSCALE = 1.45       // ~4,3x
        private const val UPSCALE_RANGE = 1.0

        private const val FIT_TOLERANCE = 0.0015
        private const val FREE_UPSCALE = 0.25       // fino a 1,28x la perdita di dettaglio non si nota
        private const val UPSCALE_COST_MS = 230.0   // quanto può essere più vecchio un fotogramma per ogni 2,7x in meno
        // Con il telefono in movimento un'immagine vecchia è un'immagine ferma: conta solo la più recente
        private const val UPSCALE_COST_RUSH_MS = 12.0
        // Un fotogramma più stretto di ciò che si mostra. Fin qui (ln) si accetta e basta: il gradino non si vede, mentre
        // aspettare che lo zoom lo raggiunga vuol dire un mirino fermo per due decimi di secondo
        private const val SNAP = 0.012
        // Una lente che ingrandisce più del dichiarato: il bordo che manca lo copre l'immagine di prima
        private const val COVER_MOST = 0.15
        private const val COVER_COST_MS = 260.0
        // In corsa si accetta anche un gradino così: si vede meno di un'immagine ferma
        private const val RUSH_REACH = 0.14

        // Dal comando all'immagine più ampia pronta da mostrare: stessa lente, oppure lente da accendere
        private const val DEFAULT_WIDE_NS = 170_000_000.0
        private const val DEFAULT_WIDE_LENS_NS = 250_000_000.0
        private const val DEFAULT_LATENCY_NS = 170_000_000.0
        private const val MIN_LATENCY_NS = 45_000_000.0
        private const val MAX_LATENCY_NS = 320_000_000.0

        // In quanto tempo si assorbe la differenza tra zoom dichiarato e vero scoperta a metà corsa, oppure da fermi
        private const val DRIFT_RAMP_S = 0.20
        private const val DRIFT_S = 0.32
        private const val MAX_DRIFT = 0.40
        private const val BACKED_NEAR = 0.12
    }

    /** Cosa disegnare in questo istante. */
    class Plan {
        /** Posizione, nell'elenco passato a [plan], del fotogramma da mostrare (-1 = nessuno). */
        var index = -1
        /** Ingrandimento vero di ciò che si mostra e del fotogramma, nella stessa scala per tutte le lenti. */
        var shownLog = 0.0
        var frameLog = 0.0
        /** Gli stessi due come li dichiara il telefono: quelli scritti sui pulsanti. */
        var shownZoom = 0.0
        var frameZoom = 0.0
        /** Punto di arrivo del movimento in corso, e secondi che mancano (0 = fermo). */
        var targetLog = 0.0
        var remainingS = 0.0
        /** True se si sta andando a un punto preciso (tocco su un pulsante); false con il dito, che può cambiare idea. */
        var toTarget = false
        /** Velocità dello zoom mostrato, in ln al secondo. */
        var velocity = 0.0
        /** False finché non sono arrivati i dati della fotocamera: il fotogramma va mostrato così com'è. */
        var known = false
    }

    private val lock = Any()

    private val frameTs = LongArray(FRAME_RING)
    private val frameLog = DoubleArray(FRAME_RING)
    private val frameLens = arrayOfNulls<String>(FRAME_RING)
    private val frameWhite = arrayOfNulls<DoubleArray>(FRAME_RING)
    private var frameCount = 0

    private val wantTs = LongArray(WANT_RING)
    private val wantLog = DoubleArray(WANT_RING)
    private var wantCount = 0

    private val cmdTs = LongArray(CMD_RING)
    private val cmdLog = DoubleArray(CMD_RING)
    private var cmdCount = 0

    private var slotLog = DoubleArray(12)

    private var ramp: ZoomRamp? = null
    private var rampClock = 0.0
    private var rampRate = 1.0
    private var wideMissing = false
    private var wideNs = DEFAULT_WIDE_NS
    private var wideLensNs = DEFAULT_WIDE_LENS_NS
    /** Zoom (ln) a cui il telefono passa alla lente successiva, in ordine crescente. */
    @Volatile var lensStarts = DoubleArray(0)
        set(value) {
            field = value
            film.lensStarts = value
        }

    /** Lo zoom del filmato registrato, che va per conto suo: vedi [FilmZoom]. */
    val film = FilmZoom()
    /** Di quanto l'ora dello schermo è avanti rispetto a quella dello scatto, in media. Possono essere due orologi diversi. */
    private var latchAheadNs = 0L

    /**
     * Zoom massimo (ln) della fotocamera: oltre, l'immagine si ingrandisce soltanto. Infinito = ci pensa qualcun altro.
     */
    @Volatile var topLog = Double.POSITIVE_INFINITY

    /**
     * Su una barra con due numeri soli il dito passa dall'uno all'altro in mezzo decimo di secondo: ripetuto tale e quale
     * sarebbe un salto in tre gradini. Con un valore maggiore di 0 (1/s) l'immagine gli va dietro scivolando, senza mai
     * superarlo; con 0 gli sta attaccata.
     */
    @Volatile var glide = 0.0

    /** Il telefono si sta muovendo in fretta: meglio un'immagine morbida e nuova di una nitida e vecchia. */
    @Volatile var rushing = false

    /** Chi disegna sa coprire con l'immagine di prima il bordo lasciato da un fotogramma un po' più stretto. */
    @Volatile var covers = false

    /**
     * Fin dove (zoom vero, ln) chi disegna sa riempire lo schermo da sé, mettendo attorno al fotogramma un'immagine larga vista
     * poco fa: l'immagine si allarga subito, senza aspettare la fotocamera. Infinito = non ce n'è una adatta.
     */
    @Volatile var backLog = Double.POSITIVE_INFINITY

    /** Un dito è appoggiato sui comandi dello zoom: può partire da un momento all'altro, in un verso o nell'altro. */
    @Volatile var held = false

    /** Si sta registrando: nel filmato lo sfondo non c'è, e il campo largo deve arrivare dal vivo. */
    @Volatile var filming = false
    private val swing = ZoomSwing()
    private var swingHold = Double.NaN
    private var glided = Double.NaN
    private var glideSpeed = 0.0

    // Differenza tra ingrandimento vero e dichiarato di ciò che si mostra, e valore verso cui sta andando. Durante una
    // corsa avanza in proporzione a lei: tutto il movimento ha una forma sola, dall'inizio alla fine
    private var driftLog = 0.0
    private var driftGoal = 0.0
    private var driftFrom = 0.0
    private var driftAim = 0.0
    private var driftAimSpeed = 0.0
    private var driftExpected = false
    private var shown = Double.NaN
    /** Quanto il fotogramma più ampio è davvero più ingrandito di ciò che dichiara. */
    private var wallShift = 0.0
    /** Lo sfondo arriva più in là di ogni fotogramma: il limite è lui. */
    private var backed = false
    private var shownVelocity = 0.0
    private var residual = 0.0
    private var residualVelocity = 0.0

    /**
     * Lo zoom come andrebbe se la fotocamera rispondesse all'istante: lo ripete il filmato, che ha le sue attese ([FilmZoom]) e
     * non deve ereditare quelle del mirino.
     */
    private var ideal = Double.NaN
    private var idealRest = 0.0
    private var idealSpeed = 0.0
    private var idealClock = 0.0
    private var lastWant = Double.NaN
    private var biasLog = 0.0
    private var lastVsyncNs = 0L
    private var lastScaleLog = 0.0
    private var lastShownTs = 0L
    private var hasWaiting = false
    private var lastWantChangeNs = 0L
    private var frameIntervalNs = 33_300_000.0
    private var latencyNs = DEFAULT_LATENCY_NS
    private var latencySamples = 0
    private var lastLatchedTs = 0L
    private var lastLatchedNs = 0L

    private var latencyPending = false
    private val latchedTs = LongArray(LATCHED_RING)
    private var latchedCount = 0
    private var resultDelayNs = 0.0
    private var startedNs = 0L

    /** Da chiamare a ogni nuovo bind: la latenza misurata resta valida, il resto riparte pulito. */
    fun reset() = synchronized(lock) {
        frameCount = 0
        wantCount = 0
        cmdCount = 0
        ramp = null
        shown = Double.NaN
        shownVelocity = 0.0
        residual = 0.0
        residualVelocity = 0.0
        ideal = Double.NaN
        idealRest = 0.0
        idealSpeed = 0.0
        lastWant = Double.NaN
        biasLog = 0.0
        lastVsyncNs = 0L
        lastScaleLog = 0.0
        lastShownTs = 0L
        hasWaiting = false
        lastWantChangeNs = 0L
        lastLatchedTs = 0L
        latencyPending = false
        latchedCount = 0
        startedNs = 0L
        glided = Double.NaN
        held = false
        swing.clear()
        swingHold = Double.NaN
        backLog = Double.POSITIVE_INFINITY
        latchAheadNs = 0L
        film.reset()
        stillDrift()
    }

    private fun stillDrift() {
        driftLog = 0.0
        driftGoal = 0.0
        driftFrom = 0.0
        driftAim = 0.0
        driftAimSpeed = 0.0
        driftExpected = false
    }

    /** La fotocamera si è riaperta: gli orari dei fotogrammi di prima non valgono più, lo zoom desiderato sì. */
    fun onNewSession() = synchronized(lock) {
        frameCount = 0
        ramp = null
        shown = Double.NaN
        shownVelocity = 0.0
        residual = 0.0
        residualVelocity = 0.0
        ideal = Double.NaN
        idealRest = 0.0
        idealSpeed = 0.0
        lastWant = Double.NaN
        biasLog = 0.0
        lastScaleLog = 0.0
        lastShownTs = 0L
        hasWaiting = false
        lastLatchedTs = 0L
        latencyPending = false
        latchedCount = 0
        startedNs = 0L
        glided = Double.NaN
        latchAheadNs = 0L
        film.reset()
        stillDrift()
    }

    /** Differenza, adesso, tra ingrandimento vero e dichiarato. */
    val drift: Double get() = synchronized(lock) { driftLog }
    /** La stessa differenza per il fotogramma più recente: è lì che [drift] sta andando. */
    val driftTarget: Double get() = synchronized(lock) { driftGoal }

    /**
     * Il fotogramma più recente, ripreso con lo zoom dichiarato [zoomLog], è davvero ingrandito [shift] in più (ln). Se
     * all'inizio della corsa la differenza finale era già nota si aspetta di vedere un'immagine all'arrivo. A zoom fermo
     * contano solo le immagini di quello zoom: con il dito appoggiato su un pulsante la fotocamera può già essersi
     * allargata in anticipo, e il mirino non deve muoversi.
     */
    fun onMeasured(zoomLog: Double, shift: Double) = synchronized(lock) {
        val r = ramp
        if (driftExpected && r != null && abs(zoomLog - r.to) > 0.012) return@synchronized
        if (r == null && !lastWant.isNaN() && abs(zoomLog - min(lastWant, topLog)) > 0.06 &&
            lastVsyncNs - lastWantChangeNs > PAUSE_NS
        ) return@synchronized
        // Lo sfondo ha già portato il mirino ben oltre questo fotogramma: conta solo l'immagine di dove si arriva
        if (r == null && backed && !lastWant.isNaN() && abs(zoomLog - min(lastWant, topLog)) > BACKED_NEAR) return@synchronized
        driftExpected = false
        driftGoal = shift
    }

    /**
     * Con lo sfondo il mirino arriva prima della fotocamera: se le altre volte, a questo zoom, l'immagine era [shift] più
     * ingrandita del dichiarato ci si va subito, invece di assestarsi dopo.
     */
    fun expect(shift: Double) = synchronized(lock) {
        if (ramp == null && backed) driftGoal = shift.coerceIn(-MAX_DRIFT, MAX_DRIFT)
    }

    /** Non c'è un fotogramma precedente con cui confrontarsi: la differenza resta quella di adesso, che viene restituita. */
    fun holdDrift(): Double = synchronized(lock) {
        driftGoal = driftLog
        driftFrom = driftLog
        driftAim = driftLog
        driftAimSpeed = 0.0
        driftExpected = false
        driftLog
    }

    /** Tutto fermo: la scala vera riparte da quella dichiarata. Ritorna quanto togliere ai fotogrammi in memoria. */
    fun settle(): Double = synchronized(lock) {
        val d = driftLog
        driftGoal -= d
        driftFrom -= d
        driftAim -= d
        driftLog = 0.0
        film.rebase(d)
        d
    }

    /** Zoom che l'utente deve vedere in questo istante (thread UI, a ogni passo di pinch e slider). */
    fun onDesiredZoom(zoom: Float, timeNs: Long) {
        if (zoom <= 0f) return
        val v = ln(zoom.toDouble())
        synchronized(lock) {
            ramp?.let {
                // La conferma del punto di arrivo non interrompe la transizione in corso
                if (abs(it.to - v) < 0.002) return
                ramp = null
                driftAim = driftLog
                driftAimSpeed = 0.0
                carryOver(v)
            }
            if (wantCount > 0) {
                val last = (wantCount - 1) % WANT_RING
                if (abs(wantLog[last] - v) < 1e-5) return
                lastWantChangeNs = max(lastWantChangeNs, timeNs)
                swing.move(v, timeNs)
                if (timeNs <= wantTs[last]) {
                    wantLog[last] = v
                    return
                }
            } else {
                lastWantChangeNs = timeNs
                swing.move(v, timeNs)
            }
            pushWant(v, timeNs)
        }
    }

    /**
     * Transizione verso [zoom] in [seconds]: riparte da ciò che si vede adesso, alla velocità che c'è adesso. [shift] =
     * di quanto, le altre volte, l'immagine di arrivo era più ingrandita del dichiarato rispetto a questa (0 = non si sa).
     */
    fun startRamp(zoom: Float, seconds: Double, nowNs: Long, shift: Double = 0.0) {
        if (zoom <= 0f || seconds <= 0.0) return
        val target = ln(zoom.toDouble())
        synchronized(lock) {
            swing.clear()
            val from = when {
                !shown.isNaN() -> shown
                wantCount > 0 -> wantLog[(wantCount - 1) % WANT_RING]
                else -> target
            }
            // Il valore da seguire a transizione finita è già quello di arrivo
            wantCount = 0
            pushWant(target, nowNs)
            lastWant = target
            glided = target
            glideSpeed = 0.0
            lastWantChangeNs = nowNs
            residual = 0.0
            residualVelocity = 0.0
            biasLog = 0.0
            idealRest = if (ideal.isNaN()) 0.0 else ideal - from
            idealSpeed = 0.0
            idealClock = 0.0
            ramp = if (abs(target - from) < 0.002) null else ZoomRamp(from, target, seconds, shownVelocity.coerceIn(-MAX_SPEED, MAX_SPEED))
            rampClock = 0.0
            rampRate = 1.0
            wideMissing = false
            driftExpected = shift != 0.0
            if (driftExpected) driftGoal = (driftGoal + shift).coerceIn(-MAX_DRIFT, MAX_DRIFT)
            driftFrom = driftLog
            driftAim = driftGoal
            driftAimSpeed = 0.0
        }
    }

    fun isRamping(): Boolean = synchronized(lock) { ramp != null }

    /** Zoom mostrato adesso, o [fallback] se il mirino non ha ancora disegnato nulla. */
    fun shownZoom(fallback: Float): Float = synchronized(lock) { if (shown.isNaN()) fallback else exp(shown).toFloat() }

    /** Zoom appena inviato alla fotocamera: serve solo a misurare la latenza reale di questo telefono. */
    fun onCameraCommand(zoom: Float, timeNs: Long) {
        if (zoom <= 0f) return
        synchronized(lock) {
            val i = cmdCount % CMD_RING
            cmdTs[i] = timeNs
            cmdLog[i] = ln(zoom.toDouble())
            cmdCount++
            film.onAsked(timeNs, cmdLog[i])
        }
    }

    /** Zoom reale e lente con cui è stato ripreso un fotogramma (thread Camera2). [white] = la ricetta dei suoi colori: vedi [SteadyWhite]. */
    fun onFrameResult(sensorTimestampNs: Long, zoom: Float, lens: String? = null, nowNs: Long = 0L, white: DoubleArray? = null) {
        if (zoom <= 0f) return
        synchronized(lock) {
            // Lo stesso fotogramma una seconda volta: la ricetta può arrivare dopo lo zoom
            val same = if (white != null && frameCount > 0) exactIndex(sensorTimestampNs) else -1
            if (same >= 0) {
                if (frameWhite[same] == null) frameWhite[same] = white
                return
            }
            if (frameCount > 0) {
                val prevTs = frameTs[(frameCount - 1) % FRAME_RING]
                val dt = sensorTimestampNs - prevTs
                if (dt <= 0L) return
                if (dt < 200_000_000L) frameIntervalNs += (dt - frameIntervalNs) * 0.12
            }
            val i = frameCount % FRAME_RING
            frameTs[i] = sensorTimestampNs
            frameLog[i] = ln(zoom.toDouble())
            frameLens[i] = lens
            frameWhite[i] = white
            frameCount++
            // Su alcuni telefoni i dati arrivano dopo l'immagine
            if (latencyPending && abs(sensorTimestampNs - lastLatchedTs) <= MATCH_TOLERANCE_NS) {
                if (nowNs > 0L) resultDelayNs += ((nowNs - lastLatchedNs).toDouble().coerceIn(0.0, 1e8) - resultDelayNs) * 0.1
                measureWake(i)
                measureLatency(i)
            }
        }
    }

    /** True quando sono arrivati i dati di quel fotogramma. */
    fun isResolved(ts: Long): Boolean = synchronized(lock) { exactIndex(ts) >= 0 }

    /** Lente che ha ripreso il fotogramma, o null se non si sa. */
    fun lensOf(ts: Long): String? = synchronized(lock) {
        val i = exactIndex(ts)
        if (i >= 0) frameLens[i] else null
    }

    /** Da quali guadagni vengono i suoi colori, o null se non si sa (ancora): vedi [SteadyWhite]. */
    fun whiteOf(ts: Long): DoubleArray? = synchronized(lock) {
        val i = exactIndex(ts)
        if (i >= 0) frameWhite[i] else null
    }

    fun zoomLogOf(ts: Long): Double = synchronized(lock) {
        val i = exactIndex(ts)
        if (i >= 0) frameLog[i] else Double.NaN
    }

    /** Avvisa che la GPU ha appena agganciato un nuovo fotogramma: aggiorna la stima di latenza. */
    fun onFrameLatched(frameTimestampNs: Long, nowNs: Long) = synchronized(lock) {
        if (frameTimestampNs == lastLatchedTs) return@synchronized
        lastLatchedTs = frameTimestampNs
        lastLatchedNs = nowNs
        latencyPending = true
        latchedTs[latchedCount++ % LATCHED_RING] = frameTimestampNs
        // I fotogrammi arrivano un po' prima o un po' dopo: conta il ritardo medio, così nel filmato lo zoom avanza regolare
        val ahead = nowNs - frameTimestampNs
        latchAheadNs = if (latchAheadNs == 0L || abs(ahead - latchAheadNs) > 200_000_000L) ahead else latchAheadNs + ((ahead - latchAheadNs) * 0.06).toLong()
        val at = exactIndex(frameTimestampNs)
        if (at >= 0) {
            resultDelayNs *= 0.9
            measureWake(at)
            measureLatency(at)
        }
    }

    /** Di quanto il primo fotogramma oltre l'inizio di ogni lente tarda in più del solito (ns); NaN = mai misurato. */
    private val wakeNs = DoubleArray(4) { Double.NaN }

    /** Con quanto anticipo, oltre al ritardo normale, chiedere ogni lente (secondi, uno per [lensStarts]). */
    fun lensWakes(): DoubleArray = synchronized(lock) {
        DoubleArray(lensStarts.size) { k ->
            val w = wakeNs.getOrElse(k) { Double.NaN }
            if (w.isNaN()) ZoomRamp.LENS_WAKE_S else ((w - WAKE_SPARE_NS) / 1e9).coerceIn(-0.05, 0.26)
        }
    }

    /** Gli stessi, da ricordare per la prossima volta (ns). */
    var usualWakes: DoubleArray
        get() = synchronized(lock) { wakeNs.copyOf() }
        set(value) = synchronized(lock) { for (k in wakeNs.indices) if (wakeNs[k].isNaN()) wakeNs[k] = value.getOrElse(k) { Double.NaN } }

    /** È arrivato il primo fotogramma di una lente più stretta: quanto tempo dopo che la si era chiesta? */
    private fun measureWake(frame: Int) {
        if (frameCount < 2 || frame != (frameCount - 1) % FRAME_RING) return
        val before = frameLog[(frameCount - 2) % FRAME_RING]
        val now = frameLog[frame]
        for (k in lensStarts.indices.reversed()) {
            if (k >= wakeNs.size || before >= lensStarts[k] - 0.003 || now < lensStarts[k] - 0.003) continue
            var at = 0L
            for (c in cmdCount - 1 downTo max(0, cmdCount - CMD_RING)) {
                if (cmdLog[c % CMD_RING] < lensStarts[k] - 0.003) break
                at = cmdTs[c % CMD_RING]
            }
            if (at == 0L) return
            val sample = lastLatchedNs - at - latencyNs
            if (sample in -60_000_000.0..MOST_WAKE_NS) {
                wakeNs[k] = if (wakeNs[k].isNaN()) sample else wakeNs[k] + (sample - wakeNs[k]) * (if (sample > wakeNs[k]) 0.5 else 0.3)
            }
            return
        }
    }

    private fun measureLatency(frame: Int) {
        latencyPending = false
        // Appena cambiata lente il ritardo comprende l'accensione della nuova: qui serve quello normale
        if (cmdCount < 2 || frameCount < LENS_STEADY || frame != (frameCount - 1) % FRAME_RING) return
        for (k in 2..LENS_STEADY) if (frameLens[(frameCount - k) % FRAME_RING] != frameLens[frame]) return
        val actual = frameLog[frame]
        // Conta solo il primo fotogramma con lo zoom nuovo: i successivi, uguali, arrivano sempre più tardi del comando
        val previous = frameLog[(frameCount - 2) % FRAME_RING]
        if (abs(previous - actual) < 0.002 || lensStarts.any { (it <= previous + 0.003) != (it <= actual + 0.003) }) return
        val oldest = max(1, cmdCount - CMD_RING + 1)
        var k = cmdCount - 1
        while (k >= oldest) {
            val i = k % CMD_RING
            val p = (k - 1) % CMD_RING
            if (abs(cmdLog[i] - cmdLog[p]) > 0.004 && abs(cmdLog[i] - actual) < 0.004) {
                val sample = (lastLatchedNs - cmdTs[i]).toDouble()
                if (sample in 15_000_000.0..450_000_000.0) {
                    latencySamples++
                    latencyNs = (latencyNs + (sample - latencyNs) * max(0.15, 1.0 / (latencySamples + 1)))
                        .coerceIn(MIN_LATENCY_NS, MAX_LATENCY_NS)
                }
                return
            }
            k--
        }
    }

    /** Ritardo della fotocamera misurato nelle aperture precedenti dell'app: si parte da lì. */
    var usualLatencyNs: Long
        get() = synchronized(lock) { if (latencySamples > 2) latencyNs.toLong() else 0L }
        set(value) = synchronized(lock) {
            if (value > 0L && latencySamples == 0) {
                latencyNs = value.toDouble().coerceIn(MIN_LATENCY_NS, MAX_LATENCY_NS)
                latencySamples = 2
            }
        }

    /**
     * Decide zoom e fotogramma per l'aggiornamento dello schermo [nowNs]. [ts] e [arrivedNs] descrivono i primi [count]
     * fotogrammi disponibili in memoria video, in qualsiasi ordine; [shift] = quanto ognuno è davvero più ingrandito
     * (ln) di ciò che dichiara.
     */
    fun plan(
        nowNs: Long, ts: LongArray, arrivedNs: LongArray, count: Int, out: Plan, shift: DoubleArray? = null
    ): Plan = synchronized(lock) {
        // Il tempo non torna mai indietro, anche se chi chiama alterna l'ora esatta e quella dell'ultimo aggiornamento
        val dt = if (lastVsyncNs == 0L) 0.0 else ((nowNs - lastVsyncNs) / 1e9).coerceIn(0.0, 0.050)
        lastVsyncNs = max(lastVsyncNs, nowNs)
        if (slotLog.size < count) slotLog = DoubleArray(count)
        followDrift(dt)

        val patience = if (resultDelayNs > LATE_RESULTS_NS && ramp == null && nowNs - lastWantChangeNs > STEADY_NS) 0L else RESULT_WAIT_NS
        var newest = -1
        var wall = Double.POSITIVE_INFINITY
        var last = -1
        for (i in 0 until count) {
            if (last < 0 || ts[i] > ts[last]) last = i
            val v = if (ts[i] < lastShownTs) Double.NaN else
                resolve(ts[i], arrivedNs[i], nowNs, patience) + (if (shift != null) shift[i] - driftLog else 0.0)
            slotLog[i] = v
            if (v.isNaN()) continue
            if (v < wall) {
                wall = v
                wallShift = if (shift != null) shift[i] - driftLog else 0.0
            }
            if (newest < 0 || ts[i] > ts[newest]) newest = i
        }
        if (newest < 0 || wantCount == 0) return@synchronized neutral(out, last, ts)
        if (startedNs == 0L) startedNs = nowNs
        // Si va più in là di ogni fotogramma: da lì in poi, se c'è, comincia lo sfondo. E resta finché ci si è dentro, anche se intanto si
        // torna indietro: toccando in fretta 10 e 0,5 spariva di colpo, e per un attimo si vedeva l'immagine a 5x (Pixel di Nico, 2/1/2027)
        val widest = (ramp?.to ?: desiredLogAt(nowNs - RESAMPLE_DELAY_NS)).let { if (shown.isNaN()) it else min(it, shown) }
        backed = backLog - driftLog < wall - SNAP && widest < wall - SNAP
        if (backed) wall = backLog - driftLog

        val before = shown
        val moving = ramp?.let { advanceRamp(it, dt, wall, count, nowNs) } ?: false
        if (!moving) followWant(nowNs, dt, wall)
        shownVelocity = if (before.isNaN() || dt < 0.001) shownVelocity else (shown - before) / dt

        var pick = -1
        var cheapest = Double.POSITIVE_INFINITY
        hasWaiting = false
        fun choose(small: Boolean) {
            for (i in 0 until count) {
                val v = slotLog[i]
                if (v.isNaN()) continue
                val tight = v - shown
                if (tight > FIT_TOLERANCE) {
                    hasWaiting = true
                    val lens = if (shift != null) max(0.0, shift[i] - driftLog) else 0.0
                    if (!small && tight > (if (rushing) RUSH_REACH else if (covers) min(COVER_MOST, SNAP + lens) else SNAP)) continue
                }
                val age = (ts[newest] - ts[i]) / 1e6
                val cost = age + (if (rushing) UPSCALE_COST_RUSH_MS else UPSCALE_COST_MS) * max(0.0, -tight - FREE_UPSCALE) +
                    (if (rushing && !small) UPSCALE_COST_RUSH_MS else COVER_COST_MS) * max(0.0, tight - SNAP)
                if (cost < cheapest) {
                    cheapest = cost
                    pick = i
                }
            }
        }
        choose(small = false)
        // Nessuno riempie lo schermo: il più largo sta in mezzo, e attorno c'è lo sfondo
        val inside = pick < 0 && backed
        if (inside) choose(small = true)
        if (pick < 0) return@synchronized neutral(out, last, ts)

        // Un fotogramma appena più stretto riempie lo schermo così com'è; uno più stretto ancora si mostra alla sua misura
        val tight = slotLog[pick] - shown
        val seen = if (tight > 0.0 && !inside && (rushing || tight <= SNAP || !covers)) slotLog[pick] else shown

        lastShownTs = ts[pick]
        lastScaleLog = max(0.0, seen - slotLog[pick])
        out.index = pick
        out.shownZoom = seen
        out.frameZoom = slotLog[pick] - (if (shift != null) shift[pick] - driftLog else 0.0)
        out.shownLog = seen + driftLog
        out.frameLog = (if (abs(seen - slotLog[pick]) < 0.0004) seen else slotLog[pick]) + driftLog
        val r = ramp
        out.targetLog = r?.to ?: if (abs(residual) > 0.02) lastWant - biasLog else shown
        out.remainingS = if (r != null) max(0.02, r.seconds - rampClock) else if (abs(residual) > 0.02) 0.20 else 0.0
        out.toTarget = r != null
        out.velocity = shownVelocity
        out.known = true
        film.onShown(nowNs, (if (ideal.isNaN()) seen else min(seen, ideal)) + driftLog)
        out
    }

    /** Quando va sullo schermo, di solito, il fotogramma ripreso all'ora [ts]: l'ora da dare a [FilmZoom.next]. */
    fun screenTime(ts: Long): Long = synchronized(lock) { ts + latchAheadNs - RECORD_MARGIN_NS }

    /**
     * Quanti dei fotogrammi arrivati da poco (0-1) hanno i loro dati, cioè lo stesso orario. Meno di uno se il telefono non
     * li manda o usa per le immagini un altro orologio. NaN = ancora troppo presto per dirlo.
     */
    fun knownShare(): Float = synchronized(lock) {
        if (latchedCount < LATCHED_RING) return@synchronized Float.NaN
        // Gli ultimissimi possono essere solo in ritardo
        val from = latchedCount - LATCHED_RING
        val until = latchedCount - 3
        (from until until).count { exactIndex(latchedTs[it % LATCHED_RING]) >= 0 } / (until - from).toFloat()
    }

    /** I dati ricevuti finora non valgono: da qui in poi li ricava il mirino dalle immagini. */
    fun forgetFrames() = synchronized(lock) { frameCount = 0 }

    /** True se qualcuno comunica zoom desiderato e dati dei fotogrammi: altrimenti non c'è niente da seguire. */
    fun isFed(): Boolean = synchronized(lock) { wantCount > 0 && frameCount > 0 }

    /** Nessuno sta cambiando zoom, né l'ha fatto nell'ultimo istante. */
    fun isSteady(nowNs: Long): Boolean = synchronized(lock) {
        ramp == null && residual == 0.0 && nowNs - lastWantChangeNs > STEADY_NS && !held && !gliding()
    }

    /** True quando non serve più ridisegnare a ogni vsync. */
    fun isIdle(nowNs: Long): Boolean = synchronized(lock) {
        ramp == null && residual == 0.0 && lastScaleLog < 0.0008 + beyondTop() && !hasWaiting &&
            abs(driftGoal - driftLog) < 0.0003 && nowNs - lastWantChangeNs > STEADY_NS && !gliding()
    }

    private fun gliding(): Boolean =
        !glided.isNaN() && wantCount > 0 && abs(wantLog[(wantCount - 1) % WANT_RING] - glided) > 1e-5

    /** Quanto del valore richiesto supera ciò che si è chiesto alla fotocamera, o che lei sa fare: è solo ingrandimento. */
    private fun beyondTop(): Double {
        if (lastWant.isNaN()) return 0.0
        val asked = if (cmdCount == 0) topLog else min(topLog, cmdLog[(cmdCount - 1) % CMD_RING])
        return max(0.0, lastWant - asked)
    }

    /** Avvicina [driftLog] al valore misurato: durante una corsa ci arriva insieme a lei, da fermo in un attimo. */
    private fun followDrift(dt: Double) {
        val r = ramp
        if (r == null) driftExpected = false
        if (dt > 0.0 && (driftAim != driftGoal || driftAimSpeed != 0.0)) {
            // Molla senza rimbalzo: parte dalla velocità che c'è, arriva piano
            val w = 5.2 / (if (r == null) DRIFT_S else DRIFT_RAMP_S)
            val e = exp(-w * dt)
            val a = driftAim - driftGoal
            val k = driftAimSpeed + w * a
            driftAim = driftGoal + (a + k * dt) * e
            driftAimSpeed = (k - w * (a + k * dt)) * e
            if (abs(driftAim - driftGoal) < 0.0002 && abs(driftAimSpeed) < 0.004) {
                driftAim = driftGoal
                driftAimSpeed = 0.0
            }
        }
        driftLog = if (r == null) driftAim else
            driftFrom + (driftAim - driftFrom) * ((r.at(rampClock) - r.from) / (r.to - r.from)).coerceIn(0.0, 1.0)
    }

    /** Di quanto i dati di un fotogramma arrivano dopo la sua immagine, in media (millisecondi). */
    fun resultDelayMs(): Float = synchronized(lock) { (resultDelayNs / 1e6).toFloat() }

    /** Latenza misurata richiesta -> schermo, in millisecondi. */
    fun latencyMs(): Float = synchronized(lock) {
        (max(latencyNs, frameIntervalNs * 2.4).coerceIn(MIN_LATENCY_NS, MAX_LATENCY_NS) / 1e6).toFloat()
    }

    /** Tempo tra due fotogrammi della fotocamera, in media. */
    fun frameNs(): Long = synchronized(lock) { frameIntervalNs.toLong() }

    /** Fotogrammi al secondo reali del mirino misurati dai CaptureResult. */
    fun measuredFps(): Float = synchronized(lock) { (1e9 / frameIntervalNs).toFloat() }

    /**
     * Zoom da chiedere alla fotocamera durante pinch e slider. In avanti è quello desiderato (la GPU ingrandisce il
     * fotogramma più ampio); indietro anticipa di una latenza, così il campo largo è già pronto. Finché il dito corre si
     * chiede sempre un campo un po' più largo del necessario: se torna indietro di colpo c'è già qualcosa da mostrare,
     * invece di un'immagine ferma che aspetta la fotocamera. Con il dito fermo il valore è esatto e il dettaglio torna.
     * [stepwise] = si può chiedere uno zoom alla volta ([ZoomSteps]): tornando indietro si anticipa il doppio, e subito.
     */
    fun cameraZoomForScrub(desired: Float, nowNs: Long, stepwise: Boolean = false): Float = synchronized(lock) {
        if (desired <= 0f) return@synchronized desired
        if (!stepwise) swingField(nowNs).let { if (!it.isNaN()) return@synchronized exp(it).toFloat() }
        val still = if (stepwise) desired else roomWhileHeld(desired)
        if (wantCount < 3) return@synchronized still
        val a = (wantCount - 1) % WANT_RING
        val b = (wantCount - 3) % WANT_RING
        if (nowNs - wantTs[a] > SAMPLE_GAP_NS) return@synchronized still
        val span = (wantTs[a] - wantTs[b]) / 1e9
        if (span <= 0.004 || span > 0.120) return@synchronized still
        val finger = (wantLog[a] - wantLog[b]) / span
        val velocity = finger.coerceIn(-9.0, 9.0)
        val spare = if (stepwise) 0.0 else min(SPARE_MOST, abs(velocity) * SPARE_PER_SPEED)
        if (velocity >= -0.05) return@synchronized min(still, (desired * exp(-spare)).toFloat())
        val leadS = max(latencyNs, frameIntervalNs * 2.4).coerceIn(MIN_LATENCY_NS, MAX_LATENCY_NS) / 1e9 * 1.15
        val here = ln(desired.toDouble())
        val rush = ((-velocity - CALM_SPEED) / (RUSH_SPEED - CALM_SPEED)).coerceIn(0.0, 1.0)
        val most = if (rush > 0.0) max(AHEAD_CALM, min(AHEAD_CALM + (AHEAD_RUSH - AHEAD_CALM) * rush, landsAfter(-finger))) else AHEAD_CALM
        val ahead = if (stepwise) (velocity * leadS * 2.2).coerceIn(-1.1, -STEP_AHEAD) else max(velocity * leadS, -most) - spare
        var ask = here + ahead
        if (!stepwise && cmdCount > 0) {
            // Una lente più larga si chiede solo quando il dito ci sta arrivando davvero. Di solito ci si ferma proprio sul numero dove
            // ne comincia una (1x, 5x): chiedendola prima si accendeva e si spegneva per niente, e intanto l'altra tardava
            val lens = lensStarts.indexOfLast { it <= min(here, topLog) + 0.003 }
            if (lens >= 0 && here + velocity * LENS_SOON_S >= lensStarts[lens]) ask = max(ask, lensStarts[lens] + 0.004)
            if (lens > 0) ask = max(ask, lensStarts[lens - 1] + 0.004)
            // La lente in uso, se le si chiede subito la prossima, resta con il suo zoom finché l'altra non è accesa: prima
            // deve riprendere almeno un fotogramma con tutto il suo campo
            val edge = lensStarts.lastOrNull { it <= cmdLog[(cmdCount - 1) % CMD_RING] + 0.003 }
            if (edge != null && ask < edge - 0.003) {
                val since = askedAt(edge + 0.09)
                if (since == 0L || nowNs - since < max(WIDEST_FIRST_NS, (frameIntervalNs * WIDEST_FRAMES).toLong())) {
                    return@synchronized exp(edge + 0.004).toFloat()
                }
            }
        }
        // Appena si passa alla lente più larga conviene che inquadri un po' di più del necessario: con quel margine lo
        // spostamento tra le due lenti può rientrare piano, invece che tutto in un colpo
        for (start in lensStarts) if (ask < start && ask > start - NEW_LENS_MARGIN) ask = start - NEW_LENS_MARGIN
        min(exp(ask).toFloat(), still)
    }

    /**
     * Il campo (ln) da chiedere mentre il dito va e viene: sempre lo stesso, così la fotocamera non insegue più nessuno. Se più in
     * basso della lente principale c'è già lo sfondo si resta su di lei, che ingrandita è più nitida; se no, e mentre si registra,
     * serve la grandangolare dal vivo. NaN = il dito va in un verso solo. Vedi [ZoomSwing].
     */
    private fun swingField(nowNs: Long): Double {
        val low = swing.lowest(nowNs)
        if (low.isNaN()) {
            swingHold = Double.NaN
            return Double.NaN
        }
        val own = lensStarts.lastOrNull { it <= low + 0.003 }
        val next = lensStarts.firstOrNull { it > low + 0.003 }
        val goal = when {
            own == null && next != null && !filming && backLog - driftLog <= low + 0.06 -> next + 0.004
            own != null -> max(own + 0.004, low - SWING_SPARE)
            else -> low - SWING_SPARE
        }
        val widest = own == null && !swingHold.isNaN() && next != null && swingHold < next
        if (swingHold.isNaN() || goal < swingHold - 0.002 || (!widest && goal > swingHold + SWING_LOOSE)) swingHold = goal
        return swingHold
    }

    /** Tra quanta strada (ln) si fermerà il dito, se continua a rallentare come sta facendo: infinita se non rallenta. */
    private fun landsAfter(speed: Double): Double {
        if (wantCount < 5) return Double.POSITIVE_INFINITY
        val b = (wantCount - 3) % WANT_RING
        val c = (wantCount - 5) % WANT_RING
        val span = (wantTs[b] - wantTs[c]) / 1e9
        val apart = (wantTs[(wantCount - 1) % WANT_RING] - wantTs[c]) / 2e9
        if (span <= 0.004 || span > 0.120) return Double.POSITIVE_INFINITY
        val braking = ((wantLog[c] - wantLog[b]) / span - speed) / apart
        return if (braking <= 1.0) Double.POSITIVE_INFINITY else speed * speed / (2 * braking)
    }

    /** [desired] con la riserva di chi ha il dito appoggiato: mai tanto da far cambiare lente per un semplice tocco. */
    private fun roomWhileHeld(desired: Float): Float {
        if (!held) return desired
        val top = min(ln(desired.toDouble()), topLog)
        val edge = lensStarts.lastOrNull { it <= top + 0.003 }?.let { it + 0.004 } ?: Double.NEGATIVE_INFINITY
        return if (edge >= top) desired else exp(max(edge, top - SPARE_HELD)).toFloat()
    }

    private fun pushWant(v: Double, timeNs: Long) {
        val i = wantCount % WANT_RING
        wantTs[i] = timeNs
        wantLog[i] = v
        wantCount++
    }

    /** Il mirino passa a seguire un nuovo valore: la distanza che resta si recupera con la molla, non con un salto. */
    private fun carryOver(newWant: Double) {
        if (shown.isNaN()) return
        residual = shown - newWant
        residualVelocity = shownVelocity.coerceIn(-MAX_SPEED, MAX_SPEED)
        idealRest = (if (ideal.isNaN()) shown else ideal) - newWant
        idealSpeed = residualVelocity
        lastWant = newWant
        glided = newWant
        glideSpeed = 0.0
        // Il valore di partenza deve essere quello nuovo, non il punto di arrivo della transizione interrotta
        wantCount = 0
    }

    /** Fa avanzare la transizione. Ritorna false se è finita proprio adesso. */
    private fun advanceRamp(r: ZoomRamp, dt: Double, wall: Double, count: Int, nowNs: Long): Boolean {
        val here = r.at(rampClock)
        // Il campo più largo pronto, contato come sarà quando la differenza tra le lenti sarà assorbita
        val widest = wall + driftLog - driftGoal
        var goal = 1.0
        if (r.zoomingIn) {
            var best = Double.NEGATIVE_INFINITY
            for (i in 0 until count) if (!slotLog[i].isNaN() && slotLog[i] <= here + FIT_TOLERANCE) best = max(best, slotLog[i])
            val upscale = here - best
            // Nessun fotogramma così largo: è la fotocamera a essere avanti, e rallentare vorrebbe dire restare ancora più indietro
            if (best > Double.NEGATIVE_INFINITY && upscale > SOFT_UPSCALE) goal = (1.0 - (upscale - SOFT_UPSCALE) / UPSCALE_RANGE).coerceIn(0.25, 1.0)
        } else if (widest > r.to + 0.004) {
            wideMissing = true
            val room = here - wall
            // Lo spazio che resta deve bastare finché arriva il campo più largo: un passo costante, invece di una corsa e
            // una fermata. Se il campo largo tarda, la velocità cala in proporzione allo spazio: una frenata morbida
            val seconds = max(BRAKE_S, secondsToWide(r.to, nowNs) + PACE_MARGIN_S)
            goal = if (rampClock == 0.0) (if (room > 0.02) 1.0 else 0.0)
            else (room / max(1e-3, abs(r.velocityAt(rampClock)) * seconds)).coerceIn(0.0, 1.0)
        } else if (wideMissing) {
            wideMissing = false
            learnWide(r.to, nowNs)
        }
        rampRate = when {
            rampClock == 0.0 -> goal
            goal > rampRate -> min(goal, rampRate + dt / RESTART_S)
            else -> goal
        }
        var next = rampClock + dt * rampRate
        if (!r.zoomingIn && widest > r.to + 0.004) {
            // Un passo può coprire al massimo una parte di ciò che resta: il muro si sfiora, non si urta
            var tries = 0
            while (r.at(next) < wall + (here - wall) * 0.55 && next > rampClock + 1e-6 && tries++ < 6) next = rampClock + (next - rampClock) * 0.5
        }
        rampClock = next
        shown = max(r.at(next), min(wall, max(r.from, r.to)))
        idealClock = min(idealClock + dt, r.seconds)
        ideal = if (r.zoomingIn) shown else r.at(idealClock) + idealRest * (1.0 - idealClock / r.seconds)
        if (next < r.seconds) return true
        ramp = null
        residual = 0.0
        residualVelocity = 0.0
        biasLog = 0.0
        lastWant = r.to
        lastWantChangeNs = nowNs
        return shown == r.to
    }

    /** Quando è stato chiesto alla fotocamera, senza più ripensamenti, un campo largo almeno quanto [log]. 0 = non ancora. */
    private fun askedAt(log: Double): Long {
        var since = 0L
        for (k in cmdCount - 1 downTo max(0, cmdCount - CMD_RING)) {
            if (cmdLog[k % CMD_RING] > log + 0.01) break
            since = cmdTs[k % CMD_RING]
        }
        return since
    }

    private fun changesLens(to: Double): Boolean {
        val from = frameLog[(frameCount - 1) % FRAME_RING]
        return lensStarts.any { it > to + 0.003 && (it <= from + 0.003 || it <= shown + 0.003) }
    }

    /** Secondi che mancano, di solito, all'immagine larga fino a [to]. */
    private fun secondsToWide(to: Double, nowNs: Long): Double {
        val usual = if (changesLens(to)) wideLensNs else wideNs
        val asked = askedAt(to)
        return max(0.0, if (asked == 0L) usual else usual - (nowNs - asked)) / 1e9
    }

    private fun learnWide(to: Double, nowNs: Long) {
        val asked = askedAt(to)
        val sample = (nowNs - asked).toDouble()
        if (asked == 0L || sample !in 60_000_000.0..600_000_000.0) return
        // Meglio aspettarsela un po' tardi che trovarsi fermi: le attese lunghe contano di più
        val lens = shown.isNaN().not() && lensStarts.any { it > to + 0.003 && it <= shown + 0.003 }
        val known = if (lens) wideLensNs else wideNs
        val next = known + (sample - known) * (if (sample > known) 0.5 else 0.2)
        if (lens) wideLensNs = next else wideNs = next
    }

    /** [want] con lo scivolo di [glide]: una molla senza rimbalzo, che non può superare il dito. */
    private fun eased(want: Double, dt: Double): Double {
        val w = glide
        if (w <= 0.0 || glided.isNaN()) {
            glided = want
            glideSpeed = 0.0
            return want
        }
        val e = exp(-w * dt)
        val a = glided - want
        val k = glideSpeed + w * a
        glided = want + (a + k * dt) * e
        glideSpeed = (k - w * (a + k * dt)) * e
        if (abs(glided - want) < 0.0003 && abs(glideSpeed) < 0.01) {
            glided = want
            glideSpeed = 0.0
        }
        return glided
    }

    private fun followWant(nowNs: Long, dt: Double, wall: Double) {
        val aim = desiredLogAt(nowNs - RESAMPLE_DELAY_NS)
        val want = eased(aim, dt)
        // Se alla fotocamera si è chiesto un campo più largo apposta, la differenza la fa l'ingrandimento: non va riassorbita
        val asked = cmdCount == 0 || abs(cmdLog[(cmdCount - 1) % CMD_RING] - min(want, topLog)) < 0.004
        // Si conta anche da quando la fotocamera ha ricevuto l'ultimo comando: fino ad allora poteva essersi allargata apposta
        val still = nowNs - max(lastWantChangeNs, if (cmdCount == 0) 0L else cmdTs[(cmdCount - 1) % CMD_RING])
        val off = if (still > STEADY_NS && want == aim && asked && isFrameZoomSteady()) min(want, topLog) - frameLog[(frameCount - 1) % FRAME_RING] else Double.NaN
        if (abs(off) < ROUNDING || still > STUCK_NS && !off.isNaN()) {
            // A zoom fermo il mirino deve coincidere con la foto: riassorbe eventuali arrotondamenti dell'HAL. Una differenza
            // grande invece di solito è la lente giusta che si sta ancora accendendo: ci si crede solo se dura
            biasLog += (off - biasLog) * (1.0 - exp(-dt / BIAS_TAU_S))
        } else if (abs(want - lastWant) > 1e-6) {
            biasLog *= exp(-dt / 0.08)
        }
        val goal = want - biasLog
        if (residual != 0.0 || residualVelocity != 0.0) {
            val k = residualVelocity + CATCH_UP_RATE * residual
            val e = exp(-CATCH_UP_RATE * dt)
            val r = (residual + k * dt) * e
            residualVelocity = (k - CATCH_UP_RATE * (residual + k * dt)) * e
            residual = r
            if (abs(residual) < 0.0006 && abs(residualVelocity) < 0.02) {
                residual = 0.0
                residualVelocity = 0.0
            }
        }
        if (idealRest != 0.0 || idealSpeed != 0.0) {
            val k = idealSpeed + CATCH_UP_RATE * idealRest
            val e = exp(-CATCH_UP_RATE * dt)
            idealSpeed = (k - CATCH_UP_RATE * (idealRest + k * dt)) * e
            idealRest = (idealRest + k * dt) * e
            if (abs(idealRest) < 0.0006 && abs(idealSpeed) < 0.02) {
                idealRest = 0.0
                idealSpeed = 0.0
            }
        }
        var v = goal + residual
        val speed = if (lastWant.isNaN() || dt < 0.001) 0.0 else (want - lastWant) / dt
        if (!shown.isNaN() && dt > 0.001 && v < shown && nowNs - startedNs >= OPENING_NS) {
            val paced = softFloor(goal, speed, wall, nowNs, dt)
            if (v < paced) {
                v = paced
                residual = v - goal
                residualVelocity = if (abs(speed) > MAX_SPEED) 0.0 else (v - shown) / dt - speed
            }
        }
        if (v < wall) {
            // Il campo largo non è ancora arrivato: resta dov'è, poi ripartirà da fermo
            v = if (shown.isNaN() || shown - wall < 0.001 || nowNs - startedNs < OPENING_NS) wall else shown
            residual = max(0.0, v - goal)
            residualVelocity = if (abs(speed) > MAX_SPEED) 0.0 else -speed
        }
        lastWant = want
        shown = v
        // A zoom fermo, e finché il mirino è al passo, le due cose sono la stessa
        ideal = if (residual == 0.0) v else min(v, goal + idealRest)
        if (residual == 0.0) {
            idealRest = 0.0
            idealSpeed = 0.0
        }
    }

    /**
     * Fin dove può scendere lo zoom in questo passo. Il campo già ripreso si consuma piano, contando quanto manca a quello più
     * largo: così l'immagine rallenta, invece di correre e poi fermarsi ad aspettare la fotocamera.
     */
    private fun softFloor(goal: Double, speed: Double, wall: Double, nowNs: Long, dt: Double): Double {
        var floor = Double.NEGATIVE_INFINITY
        fun pace(limit: Double, seconds: Double) {
            val part = 1.0 - exp(-PACE * dt / max(BRAKE_S, seconds + PACE_MARGIN_S))
            floor = max(floor, shown - max(max(0.0, shown - limit) * part, PACE_LEAST * dt))
        }
        if (goal < wall - 0.004) pace(wall, secondsToWide(goal, nowNs))
        // Se oltre i fotogrammi c'è lo sfondo non c'è niente da risparmiare
        if (backed || backLog - driftLog < wall - SNAP) return floor
        // Una lente nuova ci mette di più ad accendersi, e intanto quella vecchia resta ferma sull'ultimo campo che le è stato
        // chiesto: se il dito ci passerà sopra prima, conviene cominciare a rallentare da subito
        val start = lensStarts.lastOrNull { it <= frameLog[(frameCount - 1) % FRAME_RING] + 0.003 } ?: return floor
        var asked = 0L
        for (k in cmdCount - 1 downTo max(0, cmdCount - CMD_RING)) {
            val c = cmdLog[k % CMD_RING]
            if (c < start - 0.003) {
                asked = cmdTs[k % CMD_RING]
                continue
            }
            if (asked == 0L) return floor
            val wait = max(0.0, wideLensNs - (nowNs - asked)) / 1e9
            val last = c + wallShift
            if (goal + speed * wait < last) pace(last, wait)
            return floor
        }
        return floor
    }

    private fun neutral(out: Plan, index: Int, ts: LongArray): Plan {
        residual = 0.0
        residualVelocity = 0.0
        lastScaleLog = 0.0
        hasWaiting = false
        glided = Double.NaN
        out.index = index
        if (index >= 0) lastShownTs = max(lastShownTs, ts[index])
        out.shownLog = if (shown.isNaN()) 0.0 else shown
        out.frameLog = out.shownLog
        out.shownZoom = out.shownLog
        out.frameZoom = out.shownLog
        out.targetLog = out.shownLog
        out.remainingS = 0.0
        out.toTarget = false
        out.velocity = 0.0
        out.known = false
        return out
    }

    /** Zoom con cui è stato ripreso il fotogramma; NaN = conviene aspettare ancora un attimo i suoi dati. */
    private fun resolve(ts: Long, arrivedNs: Long, nowNs: Long, patienceNs: Long): Double {
        val exact = exactIndex(ts)
        if (exact >= 0) return frameLog[exact]
        if (frameCount == 0) return Double.NaN
        val newestTs = frameTs[(frameCount - 1) % FRAME_RING]
        if (abs(ts - newestTs) > STALE_RESULT_NS) return Double.NaN
        if (ts > newestTs && nowNs - arrivedNs < patienceNs) return Double.NaN
        return estimate(ts)
    }

    private fun isFrameZoomSteady(): Boolean {
        if (frameCount < 6) return false
        val ref = frameLog[(frameCount - 1) % FRAME_RING]
        for (k in 2..6) {
            if (abs(frameLog[(frameCount - k) % FRAME_RING] - ref) > 0.0008) return false
        }
        return true
    }

    private fun exactIndex(ts: Long): Int {
        val oldest = max(0, frameCount - FRAME_RING)
        var k = frameCount - 1
        while (k >= oldest) {
            val i = k % FRAME_RING
            if (abs(frameTs[i] - ts) <= MATCH_TOLERANCE_NS) return i
            if (frameTs[i] < ts - MATCH_TOLERANCE_NS) return -1
            k--
        }
        return -1
    }

    private fun estimate(ts: Long): Double {
        val n = (frameCount - 1) % FRAME_RING
        if (ts > frameTs[n]) {
            // I metadati di questo fotogramma non sono arrivati: prosegue la tendenza degli ultimi due
            if (ts - frameTs[n] > MAX_PREDICT_NS || frameCount < 2) return frameLog[n]
            val p = (frameCount - 2) % FRAME_RING
            val dt = (frameTs[n] - frameTs[p]).toDouble()
            if (dt <= 0.0) return frameLog[n]
            val slope = (frameLog[n] - frameLog[p]) / dt
            val predicted = frameLog[n] + slope * (ts - frameTs[n])
            if (cmdCount == 0) return predicted
            // Un fotogramma non può superare ciò che è stato chiesto alla fotocamera
            val target = cmdLog[(cmdCount - 1) % CMD_RING]
            return predicted.coerceIn(min(frameLog[n], target), max(frameLog[n], target))
        }
        // Risultato mancante in mezzo alla sequenza: interpola tra i due vicini
        val oldest = max(0, frameCount - FRAME_RING)
        for (k in frameCount - 1 downTo oldest + 1) {
            val i = k % FRAME_RING
            val p = (k - 1) % FRAME_RING
            if (ts in frameTs[p]..frameTs[i]) {
                val f = (ts - frameTs[p]).toDouble() / max(1L, frameTs[i] - frameTs[p]).toDouble()
                return frameLog[p] + (frameLog[i] - frameLog[p]) * f
            }
        }
        return Double.NaN
    }

    private fun desiredLogAt(t: Long): Double {
        val oldest = max(0, wantCount - WANT_RING)
        val newest = (wantCount - 1) % WANT_RING
        if (t >= wantTs[newest]) return wantLog[newest]
        for (k in wantCount - 1 downTo oldest + 1) {
            val i = k % WANT_RING
            val p = (k - 1) % WANT_RING
            // Dopo una pausa il movimento parte adesso, non dall'ultimo tocco di qualche secondo fa
            val from = if (wantTs[i] - wantTs[p] > SAMPLE_GAP_NS) wantTs[i] - SAMPLE_STEP_NS else wantTs[p]
            if (t >= from) {
                val f = (t - from).toDouble() / max(1L, wantTs[i] - from).toDouble()
                return wantLog[p] + (wantLog[i] - wantLog[p]) * f.coerceIn(0.0, 1.0)
            }
            if (t >= wantTs[p]) return wantLog[p]
        }
        return wantLog[oldest % WANT_RING]
    }
}
