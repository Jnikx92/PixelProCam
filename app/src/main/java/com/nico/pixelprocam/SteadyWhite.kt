package com.nico.pixelprocam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Il bianco del mirino, che durante uno zoom resta fermo (Kotlin puro).
 *
 * Al buio, o davanti a un muro colorato, il bilanciamento automatico del telefono cambia idea appena cambia ciò che si inquadra:
 * tornando da 5x a 0,5x lo stesso muro passava in mezzo secondo dal giallo al grigio all'arancio, a scalini da un fotogramma
 * all'altro (video di Nico, 2/1/2027, 8:57). Nella Fotocamera Pixel resta uguale.
 *
 * Ogni fotogramma dice la sua "ricetta": con quali guadagni e con quale matrice i colori sono stati ricavati dal sensore. Sapendo
 * quella di prima e quella di adesso si calcola come riportare i colori di adesso a quelli che si stavano mostrando ([turn]); poi,
 * piano, si va verso ciò che dice il telefono, perché la foto userà quello. Cambiando lente la ricetta cambia anche se il bianco è lo
 * stesso: lì non si corregge niente di nuovo, e si continua con la correzione che c'era.
 *
 * Si comincia senza toccare niente: le immagini confrontate durante gli zoom dicono se su questo telefono le ricette spiegano davvero
 * i colori che si vedono ([judge]), e solo allora si corregge.
 */
class SteadyWhite {

    companion object {
        /** Finito uno zoom si tiene tutto ancora per un po', poi si va piano verso il telefono. */
        private const val KEEP_NS = 600_000_000L
        private const val AFTER_NS = 5_000_000_000L
        private const val AFTER_S = 1.5
        /** Da fermi si toglie solo il tremolio. */
        private const val REST_S = 0.35
        /** Il dito che resta sulla barra non tiene il bianco per sempre. */
        private const val MOST_HELD_NS = 4_000_000_000L
        /** Di quanto si corregge al massimo un grigio, in luce lineare. */
        private const val MOST = 2.2
        private const val MOST_MIX = 1.6
        private const val STILL = 0.002
        /** Dalla luce lineare a ciò che si vede sullo schermo, e viceversa. */
        private const val GAMMA = 2.2
        /** Appena aperta la fotocamera il telefono sta ancora cercando il bianco: frenarlo terrebbe quello sbagliato. */
        private const val YOUNG_NS = 1_500_000_000L
        /** Spostandosi di tanto (schermi) dopo uno zoom si guarda un'altra cosa: il bianco di prima non serve più. */
        private const val ELSEWHERE = 0.8
        /**
         * Quanti confronti servono per fidarsi delle ricette, e quanto devono andare d'accordo con i colori che si vedono. Finché non lo si sa
         * non si tocca niente: una correzione sbagliata tinge tutto, ed è peggio del difetto.
         */
        private const val ENOUGH = 8
        private const val AGREES = 0.45
        /** Oltre tanti confronti i vecchi pesano meno: un telefono aggiornato può cambiare modo di fare i colori. */
        private const val MOST_PAIRS = 200

        private val SAME = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

        /**
         * La ricetta di un fotogramma: 3 righe per 3 colonne, dai colori del sensore a quelli lineari dello schermo. [turn] = la matrice del
         * telefono, per righe; se manca o non ha senso bastano i guadagni. Null = il telefono non l'ha detta.
         */
        fun recipe(red: Float, green: Float, blue: Float, turn: FloatArray?): DoubleArray? {
            if (!(red > 0.05f && red < 30f && green > 0.05f && green < 30f && blue > 0.05f && blue < 30f)) return null
            val gains = doubleArrayOf((red / green).toDouble(), 1.0, (blue / green).toDouble())
            val m = if (turn != null && turn.size == 9 && makesSense(turn)) turn else null
            return DoubleArray(9) { i -> (m?.get(i)?.toDouble() ?: SAME[i]) * gains[i % 3] }
        }

        private fun makesSense(m: FloatArray): Boolean {
            if (m.any { !it.isFinite() || abs(it) > 8f }) return false
            for (r in 0..2) if (m[r * 3] + m[r * 3 + 1] + m[r * 3 + 2] !in 0.4f..2.5f) return false
            return abs(det(DoubleArray(9) { m[it].toDouble() })) > 0.05
        }

        private fun det(m: DoubleArray): Double = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])

        private fun inverse(m: DoubleArray): DoubleArray? {
            val d = det(m)
            if (!d.isFinite() || abs(d) < 1e-4) return null
            return doubleArrayOf(
                (m[4] * m[8] - m[5] * m[7]) / d, (m[2] * m[7] - m[1] * m[8]) / d, (m[1] * m[5] - m[2] * m[4]) / d,
                (m[5] * m[6] - m[3] * m[8]) / d, (m[0] * m[8] - m[2] * m[6]) / d, (m[2] * m[3] - m[0] * m[5]) / d,
                (m[3] * m[7] - m[4] * m[6]) / d, (m[1] * m[6] - m[0] * m[7]) / d, (m[0] * m[4] - m[1] * m[3]) / d
            )
        }

        private fun times(a: DoubleArray, b: DoubleArray): DoubleArray =
            DoubleArray(9) { i -> a[i / 3 * 3] * b[i % 3] + a[i / 3 * 3 + 1] * b[i % 3 + 3] + a[i / 3 * 3 + 2] * b[i % 3 + 6] }

        /** Solo il colore: un grigio resta chiaro uguale, e non si esagera mai. */
        private fun tame(m: DoubleArray): DoubleArray {
            fun grey(r: Int) = m[r * 3] + m[r * 3 + 1] + m[r * 3 + 2]
            val light = 0.2126 * grey(0) + 0.7152 * grey(1) + 0.0722 * grey(2)
            if (!light.isFinite() || light < 0.1 || light > 10.0) return SAME.copyOf()
            for (i in 0..8) m[i] /= light
            var tries = 0
            while (tries++ < 40 && !((0..2).all { grey(it) in 1.0 / MOST..MOST } && m.indices.all { abs(m[it] - SAME[it]) <= MOST_MIX })) {
                for (i in 0..8) m[i] = SAME[i] + (m[i] - SAME[i]) * 0.88
            }
            return m
        }

        /** Che tinta prende, secondo le ricette, un colore (0-255) ripreso prima con [from] e poi con [to]: rosso e blu rispetto al verde (ln). */
        internal fun foresee(from: DoubleArray, to: DoubleArray, rgb: FloatArray): DoubleArray? {
            val back = inverse(from) ?: return null
            val m = times(to, back)
            val lit = DoubleArray(3) { (rgb[it] / 255.0).coerceIn(0.0, 1.0).pow(GAMMA) }
            val seen = DoubleArray(3) { r -> max(1e-9, m[r * 3] * lit[0] + m[r * 3 + 1] * lit[1] + m[r * 3 + 2] * lit[2]).pow(1.0 / GAMMA) * 255.0 }
            val step = DoubleArray(3) { ln((seen[it] + 4.0) / (rgb[it] + 4.0)) }
            return doubleArrayOf(step[0] - step[1], step[2] - step[1])
        }
    }

    /** Dai colori del fotogramma di adesso a quelli che si mostrano, per righe, in luce lineare. */
    @Volatile private var turn = SAME.copyOf()
    @Volatile private var now: DoubleArray? = null
    @Volatile private var lens: String? = null
    @Volatile private var lastNs = 0L
    /** L'ultima volta che lo zoom si muoveva, e da quando si muove. */
    private var zoomNs = 0L
    private var sinceNs = 0L
    private var bornNs = 0L
    private var way = 0.0
    /** Come si mostravano, l'ultima volta, i colori di ogni lente: serve alle immagini messe da parte. */
    private val shown = HashMap<String, DoubleArray>()

    /** C'è una correzione da applicare. */
    val active: Boolean get() = turn.let { t -> t.indices.any { abs(t[it] - SAME[it]) > 1e-9 } }

    /** Nuova sessione della fotocamera: dei colori di prima non si sa più niente. Ciò che si è imparato sulle ricette resta. */
    fun restart() {
        turn = SAME.copyOf()
        now = null
        lens = null
        lastNs = 0L
        zoomNs = 0L
        sinceNs = 0L
        shown.clear()
        bornNs = 0L
        way = 0.0
    }

    /**
     * Si sta per mostrare un fotogramma ripreso da [lens] con la ricetta [recipe] (null = non si sa, o non ancora). [zooming]: lo zoom si sta
     * muovendo, e i colori non devono cambiare. [pace] = quanti schermi al secondo sta attraversando la scena.
     */
    fun show(recipe: DoubleArray?, lens: String?, nowNs: Long, zooming: Boolean, pace: Double = 0.0) {
        val dt = if (lastNs == 0L) 0.0 else ((nowNs - lastNs) / 1e9).coerceIn(0.0, 0.1)
        lastNs = max(lastNs, nowNs)
        if (bornNs == 0L) bornNs = nowNs
        if (!trusted) {
            if (active) turn = SAME.copyOf()
            return
        }
        val before = turn
        val fresh = recipe != null && recipe !== now
        if (recipe != null && lens != null) follow(recipe, lens)
        if (zooming) {
            if (sinceNs == 0L) sinceNs = nowNs
            zoomNs = nowNs
            way = 0.0
        } else {
            sinceNs = 0L
            if (zoomNs != 0L) {
                way += pace * dt
                if (way > ELSEWHERE) zoomNs = 0L
            }
        }
        val still = nowNs - zoomNs
        val tau = when {
            zoomNs == 0L || still > AFTER_NS -> REST_S
            still <= KEEP_NS && (sinceNs == 0L || nowNs - sinceNs < MOST_HELD_NS) -> 0.0
            else -> AFTER_S
        }
        if (nowNs - bornNs < YOUNG_NS && !zooming && zoomNs == 0L) {
            if (active) turn = SAME.copyOf()
        } else if (tau > 0.0 && active) {
            val left = exp(-dt / tau)
            val next = DoubleArray(9) { SAME[it] + (turn[it] - SAME[it]) * left }
            turn = if (next.indices.all { abs(next[it] - SAME[it]) < STILL }) SAME.copyOf() else next
        }
        if (recipe != null && lens != null && (fresh || turn !== before || shown[lens] == null)) shown[lens] = times(turn, recipe)
    }

    /** Nei video i colori restano quelli del telefono: si tiene solo nota, per chi viene dopo. */
    fun watch(recipe: DoubleArray?, lens: String?, nowNs: Long) {
        if (recipe == null || lens == null) return
        now = recipe
        this.lens = lens
        lastNs = max(lastNs, nowNs)
    }

    private fun follow(recipe: DoubleArray, lens: String) {
        val before = now
        if (before != null && lens == this.lens && before !== recipe && !before.contentEquals(recipe)) {
            inverse(recipe)?.let {
                val step = times(before, it)
                note(step)
                turn = tame(times(turn, step))
            }
        } else if (before != null && lens != this.lens) crossings++
        now = recipe
        this.lens = lens
    }

    /** La correzione del fotogramma che si sta mostrando, per la scheda grafica: nove numeri, per colonne. */
    fun write(out: FloatArray) = write(turn, out)

    /** Lo stesso per un'immagine messa da parte, ripresa da [lens] con [recipe]. False se non c'è niente da correggere. */
    fun write(recipe: DoubleArray?, lens: String?, out: FloatArray): Boolean {
        val goal = if (recipe == null || lens == null || !trusted) null else shown[lens]
        val m = if (goal == null) null else inverse(recipe!!)?.let { tame(times(goal, it)) }
        write(m ?: turn, out)
        return m != null || active
    }

    private fun write(m: DoubleArray, out: FloatArray) {
        for (r in 0..2) for (c in 0..2) out[c * 3 + r] = m[r * 3 + c].toFloat()
    }

    // ---- le ricette spiegano davvero i colori? Lo dicono le immagini confrontate durante gli zoom

    private var pairs = 0
    private var sumPP = 0.0
    private var sumSS = 0.0
    private var sumPS = 0.0
    private var steps = 0
    private var biggest = 0.0
    private var biggestText = ""
    private var crossings = 0

    /** Quanto vanno d'accordo la tinta prevista e quella vista: 1 = sempre, 0 = non c'entrano. */
    private val agreement: Double get() = if (sumPP <= 0.0 || sumSS <= 0.0) 0.0 else sumPS / sqrt(sumPP * sumSS)

    /** I colori che si vedono seguono davvero le ricette dichiarate: solo allora si corregge. */
    val trusted: Boolean get() = pairs >= ENOUGH && agreement > AGREES

    val hasLearned: Boolean get() = pairs > 0

    /** Ciò che si è imparato sulle ricette, da ricordare tra un'apertura e l'altra. Null = ancora niente. */
    fun learned(): DoubleArray? = if (pairs == 0) null else doubleArrayOf(pairs.toDouble(), sumPP, sumSS, sumPS)

    fun remember(values: DoubleArray) {
        if (values.size != 4 || values.any { !it.isFinite() } || values[0] !in 1.0..(MOST_PAIRS + 1.0) || values[1] < 0.0 || values[2] < 0.0) return
        pairs = values[0].toInt()
        sumPP = values[1]
        sumSS = values[2]
        sumPS = values[3]
    }

    /**
     * Due immagini della stessa scena e della stessa lente: [rgb] = colore medio nella prima (0-255), [red] e [blue] = di quanto è cambiata la
     * tinta nella seconda, rispetto al verde (ln). Contano solo quelle in cui è cambiato qualcosa.
     */
    fun judge(from: DoubleArray, to: DoubleArray, rgb: FloatArray, red: Double, blue: Double) {
        if (from.contentEquals(to)) return
        val p = foresee(from, to, rgb) ?: return
        if (max(max(abs(p[0]), abs(p[1])), max(abs(red), abs(blue))) < 0.02) return
        if (pairs >= MOST_PAIRS) {
            pairs /= 2
            sumPP /= 2.0
            sumSS /= 2.0
            sumPS /= 2.0
        }
        pairs++
        sumPP += p[0] * p[0] + p[1] * p[1]
        sumSS += red * red + blue * blue
        sumPS += p[0] * red + p[1] * blue
    }

    private fun note(step: DoubleArray) {
        // Da "prima" a "adesso", su un grigio: step fa il contrario
        val grey = DoubleArray(3) { step[it * 3] + step[it * 3 + 1] + step[it * 3 + 2] }
        if (grey.any { it <= 0.0 }) return
        val red = ln(grey[1] / grey[0])
        val blue = ln(grey[1] / grey[2])
        val size = max(abs(red), abs(blue))
        if (size < 0.03) return
        steps++
        if (size <= biggest) return
        biggest = size
        biggestText = String.format(Locale.US, "rosso %+.0f%% blu %+.0f%%", (exp(red) - 1) * 100, (exp(blue) - 1) * 100)
    }

    /** Per la diagnostica. */
    fun describe(): String {
        if (now == null && steps == 0 && pairs == 0) return "il telefono non lo dice"
        val grey = DoubleArray(3) { turn[it * 3] + turn[it * 3 + 1] + turn[it * 3 + 2] }
        return String.format(
            Locale.US, "%d scalini%s, lenti cambiate %d, correzione adesso rosso %+.0f%% blu %+.0f%%%s%s", steps,
            if (biggestText.isEmpty()) "" else " (il più grande $biggestText)", crossings, (grey[0] / max(0.01, grey[1]) - 1) * 100,
            (grey[2] / max(0.01, grey[1]) - 1) * 100,
            if (pairs == 0) "" else String.format(Locale.US, ", previsto e visto d'accordo %.2f su %d confronti, pendenza %.2f", agreement, pairs, min(9.9, sumPS / max(1e-9, sumPP))),
            if (trusted) "" else ", non usato"
        )
    }
}
