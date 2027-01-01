package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lo zoom dentro il filmato registrato (Kotlin puro).
 *
 * Il mirino segue il dito all'istante: finché la fotocamera non si è allargata davvero, i bordi li presta un'immagine larga vista
 * poco fa. Nel filmato, che si riguarda, quei bordi non devono esserci. Il filmato però non ha fretta: ripete lo stesso movimento
 * un paio di decimi di secondo dopo, quando l'immagine larga vera è arrivata. Così non si ferma mai a metà strada.
 *
 * - in avanti va insieme al mirino: per stringere basta ingrandire;
 * - indietro parte in ritardo quanto basta (di più se c'è una lente da accendere), poi corre come correva il dito;
 * - se la lente cambia quando è già partito, rallenta in anticipo invece di correre e fermarsi.
 *
 * Gli zoom sono in ln e veri, uguali per tutte le lenti; solo quelli chiesti alla fotocamera sono come li dichiara lei. Le ore sono
 * quelle dello schermo. Si può chiamare da thread diversi.
 */
class FilmZoom {

    private companion object {
        private const val SHOWN = 192
        private const val ASKED = 64
        /** Differenze più piccole di così non si vedono. */
        private const val SAME = 0.004
        private const val LAG_NS = 170e6
        private const val LENS_LAG_NS = 290e6
        private const val LEAST_LAG_NS = 40e6
        private const val MOST_LAG_NS = 650e6
        /** La fotocamera può tardare un po' più del solito: meglio partire un attimo dopo che fermarsi. */
        private const val SPARE_NS = 14e6
        private const val LATE_NS = 9e6
        /** In quanto tempo prende velocità, e in quanto la perde. */
        private const val PICK_UP_S = 0.07
        private const val SLOW_DOWN_S = 0.05
        private const val AHEAD_NS = 20_000_000L
        private const val STEP_NS = 50_000_000L
    }

    private val shownNs = LongArray(SHOWN)
    private val shownLog = DoubleArray(SHOWN)
    private var shownCount = 0

    private val askedNs = LongArray(ASKED)
    private val askedLog = DoubleArray(ASKED)
    private var askedCount = 0

    /** Zoom (ln, dichiarato) in cui comincia ogni lente dopo la prima. */
    @Volatile var lensStarts = DoubleArray(0)

    /** Dal comando all'immagine, di solito: stessa lente, oppure lente da accendere. Si impara guardando. */
    private var lagNs = LAG_NS
    private var lensLagNs = LENS_LAG_NS

    /** A che punto del movimento è arrivato il filmato: l'ora in cui il mirino era lì. 0 = insieme al mirino. */
    private var playedNs = 0L
    private var rate = 0.0
    private var started = false
    private var lastNs = 0L
    private var lastAsked = Double.NaN

    /** Il filmato sta ancora ripetendo ciò che il mirino ha già fatto. */
    @get:Synchronized
    var behind = false
        private set

    /** Nuova sessione della fotocamera: i ritardi imparati restano buoni. */
    @Synchronized
    fun reset() {
        shownCount = 0
        askedCount = 0
        rest()
        lastAsked = Double.NaN
    }

    private fun rest() {
        behind = false
        playedNs = 0L
        rate = 0.0
        started = false
        lastNs = 0L
    }

    /** Ciò che il mirino mostra adesso. */
    @Synchronized
    fun onShown(timeNs: Long, log: Double) {
        if (shownCount > 0 && timeNs <= shownNs[(shownCount - 1) % SHOWN]) {
            shownLog[(shownCount - 1) % SHOWN] = log
            return
        }
        shownNs[shownCount % SHOWN] = timeNs
        shownLog[shownCount % SHOWN] = log
        shownCount++
    }

    /** Zoom (dichiarato) appena chiesto alla fotocamera. */
    @Synchronized
    fun onAsked(timeNs: Long, log: Double) {
        askedNs[askedCount % ASKED] = timeNs
        askedLog[askedCount % ASKED] = log
        askedCount++
    }

    /** La scala vera riparte da quella dichiarata: vedi [ZoomSyncModel.settle]. */
    @Synchronized
    fun rebase(shift: Double) {
        for (i in 0 until min(shownCount, SHOWN)) shownLog[i] -= shift
    }

    /**
     * Zoom da dare nel filmato al fotogramma che va sullo schermo all'ora [timeNs]. [wall] = il campo che inquadra davvero, e più in
     * là di lì non si può andare; [shift] = di quanto si scosta dal dichiarato; [cover] = quanto più in là si può andare lo stesso,
     * perché il bordo lo copre l'immagine della lente di prima.
     */
    @Synchronized
    fun next(timeNs: Long, wall: Double, shift: Double, cover: Double = 0.0): Double {
        learn(timeNs, wall - shift)
        val now = valueAt(timeNs)
        if (now.isNaN()) return wall
        val dt = if (lastNs == 0L) 0L else (timeNs - lastNs).coerceIn(0L, STEP_NS)
        lastNs = timeNs
        if (!behind) {
            // Si comincia ad allargare: da qui in poi il filmato va per conto suo
            val from = timeNs - max(dt, 1L)
            if (highest(from, timeNs) <= now + 0.0008) return max(now, wall - cover)
            behind = true
            playedNs = from
            rate = 0.0
            started = false
        }
        plan(timeNs, wall, shift, dt)
        // Dove il mirino mostrava proprio questo campo: oltre non si può ancora andare
        playedNs = min(playedNs, reach(timeNs, wall - cover))
        val shown = highest(playedNs, timeNs)
        if (shown <= now + 0.0008) {
            rest()
            lastNs = timeNs
            return max(now, wall - cover)
        }
        return max(shown, wall - cover)
    }

    /** Di quanto avanza il filmato in questo fotogramma. */
    private fun plan(timeNs: Long, wall: Double, shift: Double, dt: Long) {
        var least = Double.POSITIVE_INFINITY
        var ready = true
        val zone = zoneOf(wall - shift)
        var top = Double.NEGATIVE_INFINITY
        var k = shownCount - 1
        val oldest = max(0, shownCount - SHOWN)
        // Dal momento più recente all'indietro: [top] è il campo che servirà quando il filmato arriverà a quel punto
        while (k >= oldest && shownNs[k % SHOWN] > playedNs) {
            val at = shownNs[k % SHOWN]
            val v = shownLog[k % SHOWN]
            k--
            if (v <= top + 1e-6) continue
            top = v
            if (wall <= top + SAME) break
            val due = max(arrival(top - shift, zone, timeNs), timeNs + LATE_NS)
            if (due - at > timeNs - playedNs) ready = false
            least = min(least, (at - playedNs) / max(1.0, due - timeNs))
        }
        if (!started) {
            // Fermo è più bello che lento: parte quando può arrivare in fondo senza fermarsi
            if (!ready) return
            started = true
        }
        val s = dt / 1e9
        val wanted = min(1.0, least)
        rate = if (wanted > rate) min(wanted, rate + s / PICK_UP_S) else max(wanted, rate - s / SLOW_DOWN_S)
        playedNs += (dt * rate).toLong()
    }

    /**
     * Quando sarà pronta, di solito, un'immagine larga almeno quanto [log] (dichiarato). [zone] = la lente in uso: se ne serve una
     * più larga deve anche accendersi, e comincia a farlo appena le si chiede qualcosa di suo.
     */
    private fun arrival(log: Double, zone: Int, nowNs: Long): Double {
        val at = askedAt(log + SAME)
        val due = (if (at == 0L) nowNs else at) + lagNs
        if (zoneOf(log) >= zone) return due + SPARE_NS
        val woken = askedAt(lensStarts[zone - 1] - SAME)
        return max(due, (if (woken == 0L) nowNs else woken) + lensLagNs) + SPARE_NS
    }

    /** Da quando, senza più ripensamenti, si chiede alla fotocamera un campo largo almeno quanto [log]. 0 = non ancora. */
    private fun askedAt(log: Double): Long {
        var at = 0L
        for (k in askedCount - 1 downTo max(0, askedCount - ASKED)) {
            if (askedLog[k % ASKED] > log) {
                if (at != 0L) break else continue
            }
            at = askedNs[k % ASKED]
        }
        return at
    }

    private fun zoneOf(log: Double): Int = lensStarts.count { it <= log + 0.003 }

    /** È arrivato un campo più largo: quanto tempo prima era stato chiesto? */
    private fun learn(timeNs: Long, asked: Double) {
        val before = lastAsked
        lastAsked = asked
        if (before.isNaN() || asked > before - 0.012) return
        val zone = zoneOf(before)
        val lens = zoneOf(asked) < zone
        val at = askedAt(if (lens) lensStarts[zone - 1] - SAME else asked + 0.01)
        val sample = (timeNs - at).toDouble()
        if (at == 0L || sample !in LEAST_LAG_NS..MOST_LAG_NS) return
        // Un'attesa più lunga del previsto conta di più: meglio partire un po' dopo che fermarsi
        if (lens) lensLagNs += (sample - lensLagNs) * (if (sample > lensLagNs) 0.6 else 0.2)
        else lagNs += (sample - lagNs) * (if (sample > lagNs) 0.4 else 0.1)
    }

    /** Che cosa mostrava il mirino all'ora [t]. Poco più avanti dell'ultimo valore si prosegue alla velocità che c'era. */
    private fun valueAt(t: Long): Double {
        if (shownCount == 0) return Double.NaN
        val last = (shownCount - 1) % SHOWN
        if (t >= shownNs[last]) {
            val p = (shownCount - 2) % SHOWN
            if (shownCount < 2 || shownNs[last] - shownNs[p] > 40_000_000L) return shownLog[last]
            val step = shownLog[last] - shownLog[p]
            return shownLog[last] + step * min(t - shownNs[last], AHEAD_NS).toDouble() / (shownNs[last] - shownNs[p])
        }
        for (k in shownCount - 1 downTo max(0, shownCount - SHOWN) + 1) {
            val a = (k - 1) % SHOWN
            val b = k % SHOWN
            if (t >= shownNs[a]) return shownLog[a] + (shownLog[b] - shownLog[a]) * (t - shownNs[a]) / max(1L, shownNs[b] - shownNs[a])
        }
        return shownLog[max(0, shownCount - SHOWN) % SHOWN]
    }

    /** Lo zoom più stretto mostrato tra [from] e [to]: se nel frattempo il dito è tornato avanti conta quello. */
    private fun highest(from: Long, to: Long): Double {
        var best = max(valueAt(from), valueAt(to))
        for (k in shownCount - 1 downTo max(0, shownCount - SHOWN)) {
            val at = shownNs[k % SHOWN]
            if (at <= from) break
            if (at < to) best = max(best, shownLog[k % SHOWN])
        }
        return best
    }

    /** L'ultima ora in cui da lì in poi il mirino ha mostrato almeno una volta un campo stretto quanto [limit]. */
    private fun reach(now: Long, limit: Double): Long {
        var laterNs = now
        var later = valueAt(now)
        if (later >= limit) return now
        for (k in shownCount - 1 downTo max(0, shownCount - SHOWN)) {
            val at = shownNs[k % SHOWN]
            if (at >= now) continue
            val v = shownLog[k % SHOWN]
            if (v >= limit) {
                val f = if (abs(v - later) < 1e-9) 0.0 else (v - limit) / (v - later)
                return at + ((laterNs - at) * f.coerceIn(0.0, 1.0)).toLong()
            }
            laterNs = at
            later = v
        }
        return laterNs
    }
}
