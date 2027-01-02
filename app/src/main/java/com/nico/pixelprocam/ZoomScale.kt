package com.nico.pixelprocam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * La scala dello zoom: dove sta ogni numero sulla barra. Tra un numero e il successivo c'è sempre la stessa distanza e lo
 * zoom cresce in proporzione; oltre l'ultimo numero la barra si allunga fino a [most]. Niente classi Android.
 */
class ZoomScale(val stops: FloatArray, val most: Float) {
    private val all = if (most > stops.last() * 1.02f) stops + most else stops

    val first: Float get() = all.first()
    val last: Float get() = all.last()
    /** Quanti passi ha la scala, compreso il tratto senza numeri. */
    val length: Float get() = (all.size - 1).toFloat()

    fun positionOf(zoom: Float): Float {
        if (all.size < 2) return 0f
        var i = 0
        while (i < all.size - 2 && zoom > all[i + 1]) i++
        return i + ln(max(zoom, 0.01f) / all[i]) / ln(all[i + 1] / all[i])
    }

    fun zoomAt(position: Float): Float {
        if (all.size < 2) return all[0]
        val v = position.coerceIn(0f, length)
        val i = min(all.size - 2, v.toInt())
        return all[i] * (all[i + 1] / all[i]).pow(v - i)
    }

    /** Il numero dopo, per il tocco su Zoom+: dopo l'ultimo si ricomincia da 1, o dal più largo se 1 è l'ultimo. */
    fun after(zoom: Float): Float =
        stops.firstOrNull { it > zoom * 1.02f } ?: if (zoom > 1.02f && stops.any { abs(it - 1f) < 0.01f }) 1f else stops[0]

    /** Vero se tra i due zoom c'è un numero della barra: lì si sente uno scatto. */
    fun crosses(from: Float, to: Float): Boolean = all.any { (from - it) * (to - it) < 0f || (to == it && from != it) }

    override fun equals(other: Any?) = other is ZoomScale && other.all.contentEquals(all) && other.stops.size == stops.size
    override fun hashCode() = all.contentHashCode()

    companion object {
        /** Mezza larghezza della pillola ferma, e quanto il vetro sporge oltre il primo e l'ultimo numero, in dp. */
        const val PILL_HALF = 26f
        const val EDGE = 30f

        /**
         * Quanto si vede un puntino in [at] (misure in dp): svanisce prima che la pillola, in [pill], lo tocchi e prima del
         * bordo destro del vetro, in [edge]. Oltre l'ultimo numero, verso lo zoom massimo, non ne esce nessuno.
         */
        fun dotSeen(at: Float, pill: Float, edge: Float): Float =
            min((abs(at - pill) - 34f) / 8f, (edge - at - 14f) / 6f).coerceIn(0f, 1f)

        /** Lo stesso per un numero largo il doppio di [half]: finché la pillola non gli arriva addosso si legge per intero. */
        fun numberSeen(at: Float, pill: Float, half: Float): Float = ((abs(at - pill) - 31.5f - half) / 8f).coerceIn(0f, 1f)

        /** Un modo solo di scrivere lo zoom, ovunque: "0,5×", "1×", "4,6×", "23×". */
        fun label(zoom: Float): String {
            if (zoom >= 9.95f) return "${zoom.roundToInt()}×"
            val tenths = (zoom * 10f).roundToInt()
            return if (tenths % 10 == 0) "${tenths / 10}×" else String.format(Locale.ITALY, "%.1f×", tenths / 10f)
        }
    }
}

/**
 * Dove sta la barra dello zoom, e accanto la mano, in dp. Fino all'ultimo numero la barra sta in mezzo allo schermo. Oltre, la
 * pillola resta dov'è e la barra si allunga verso sinistra, con i numeri che le scorrono sotto: a destra il posto della mano è
 * sempre libero, e la mano non si sposta mai. Allungata del tutto, la barra e la mano insieme stanno di nuovo in mezzo.
 *
 * [wide] = larghezza dello schermo; [stops] = quanti numeri ci sono; [length] = quanti passi, compreso il tratto senza numeri.
 */
class BarShape(wide: Float, stops: Int, length: Float, hand: Boolean) {
    private val middle = wide / 2f
    private val last = max(0f, stops - 1f)
    private val extra = max(0f, length - last)
    /** La mano c'è solo dove la barra va oltre l'ultimo numero. */
    private val beside = if (hand && extra > 0f) GAP + HAND else 0f

    /** Tra un numero e il successivo: sugli schermi stretti si stringe, e ci sta tutto. */
    val step: Float = min(STEP, (wide - 2f * (StageGeometry.MARGIN + SIDE) - 2f * ZoomScale.EDGE - beside) / max(1f, last + extra))

    private val calm = middle - last * step / 2f
    private val full = if (extra == 0f) calm else middle - ((last + extra) * step + beside) / 2f

    /** Il centro della mano. */
    val handX: Float = middle + (2f * ZoomScale.EDGE + (last + extra) * step + beside - HAND) / 2f

    /** Dove sta il primo numero con lo zoom in [position] (vedi [ZoomScale.positionOf]). */
    fun zero(position: Float): Float =
        if (extra == 0f) calm else calm + (full - calm) * ((position - last) / extra).coerceIn(0f, 1f)

    fun left(position: Float): Float = zero(position) - ZoomScale.EDGE
    fun right(position: Float): Float = zero(position) + max(last, position) * step + ZoomScale.EDGE

    /** Il punto della scala sotto al dito in [x]. [lent] = di quanti passi la barra era già scorsa quando il dito si è appoggiato. */
    fun positionAt(x: Float, lent: Float): Float = (x - calm) / step + lent

    /** Di quanti passi la barra è scorsa a sinistra. */
    fun slid(position: Float): Float = (calm - zero(position)) / step

    override fun equals(other: Any?) = other is BarShape && other.calm == calm && other.full == full && other.step == step && other.handX == handX
    override fun hashCode() = (calm * 31f + full * 17f + step).hashCode()

    companion object {
        const val STEP = 54f
        /** La mano, e quanto spazio la separa dalla barra. */
        const val HAND = 44f
        const val GAP = 8f
        /** Almeno tanto tra la barra, o la mano, e il bordo dell'immagine. */
        const val SIDE = 6f
        /** Dopo quanti passi fatti dal dito la pillola l'ha raggiunto, se si è partiti con la barra già scorsa. */
        const val CATCH = 3f
    }
}

/**
 * La barra mentre ne diventa un'altra. Cambiando modalità o fotocamera non si cancella e non si rifà: il vetro, la pillola e i numeri in
 * comune scivolano dal posto in cui si vedono a quello nuovo, e gli altri compaiono o svaniscono insieme al bordo del vetro. Qui c'è solo
 * quanto manca al posto giusto, che cala fino a zero: se si cambia ancora a metà si riparte da lì, con la velocità che si ha. Misure in dp.
 */
class BarMorph {
    /** Come sta la barra: dove cade il numero 1, quanto sono distanti i numeri, i bordi del vetro, il centro della pillola e lo zoom (in logaritmo). */
    class Look {
        var one = 0f
        var step = 0f
        var left = 0f
        var right = 0f
        var pill = 0f
        var zoom = 0f
    }

    /** Un numero che si vede, o che sta svanendo: [slot] = a quanti passi dall'1, [half] = metà della sua larghezza. */
    class Name(val word: String, val slot: Int, val half: Float, shown: Float) {
        val here = Spring(shown, Spring.PASS_K, Spring.PASS_C, 0.004f)
    }

    private val lacks = Array(6) { Spring(0f, Spring.PASS_K, Spring.PASS_C, if (it == 5) 0.002f else 0.05f) }
    private val kept = ArrayList<Name>()
    val names: List<Name> get() = kept

    val still: Boolean get() = lacks.all { it.still } && kept.all { it.here.still }

    /** Ciò che si vede adesso, se il posto giusto è [goal]. */
    fun seen(goal: Look, out: Look) {
        out.one = goal.one + lacks[0].value
        out.step = goal.step + lacks[1].value
        out.left = goal.left + lacks[2].value
        out.right = goal.right + lacks[3].value
        out.pill = goal.pill + lacks[4].value
        out.zoom = goal.zoom + lacks[5].value
    }

    /** Il posto giusto passa da [was] a [now]: ciò che si vede non si sposta, e da lì comincia ad andarci. */
    fun turn(was: Look, now: Look) {
        lacks[0].value += was.one - now.one
        lacks[1].value += was.step - now.step
        lacks[2].value += was.left - now.left
        lacks[3].value += was.right - now.right
        lacks[4].value += was.pill - now.pill
        lacks[5].value += was.zoom - now.zoom
    }

    /** I numeri della barra nuova. [at] = la posizione dell'1 nell'elenco. */
    fun rename(words: List<String>, halves: FloatArray, at: Int, slowly: Boolean) {
        for (n in kept) n.here.target = 0f
        words.forEachIndexed { i, word ->
            val known = kept.firstOrNull { it.word == word && it.slot == i - at }
            val name = known ?: Name(word, i - at, halves[i], if (slowly) 0f else 1f).also { kept.add(it) }
            name.here.target = 1f
        }
        if (!slowly) settle()
    }

    /** Un passo di [dt] secondi. Vero se qualcosa si muove ancora. */
    fun step(dt: Float): Boolean {
        var moving = false
        for (l in lacks) moving = l.step(dt) or moving
        for (n in kept) moving = n.here.step(dt) or moving
        kept.removeAll { it.here.target == 0f && it.here.still }
        return moving
    }

    /** Tutto al suo posto, subito. */
    fun settle() {
        for (l in lacks) l.jump(0f)
        kept.removeAll { it.here.target == 0f }
        for (n in kept) n.here.jump(1f)
    }

    /** Quanto si legge [name] con la barra che si vede come in [look]: svanisce sotto la pillola e prima dei bordi del vetro. */
    fun seenOf(name: Name, look: Look): Float {
        val x = look.one + name.slot * look.step
        val inside = ((min(x - look.left, look.right - x) - name.half - 4f) / 10f).coerceIn(0f, 1f)
        // Dove un numero lascia il posto a un altro (0,5 e 0,7) il primo se ne va, poi arriva il secondo: insieme non si leggerebbero
        val here = ((name.here.value - 0.45f) / 0.55f).coerceIn(0f, 1f)
        return here * inside * ZoomScale.numberSeen(x, look.pill, name.half)
    }
}
