package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cambiando modalità l'immagine di prima lascia il posto a quella nuova, che inquadra di più o di meno: i video usano solo tre
 * quarti della larghezza del sensore e la stabilizzazione si tiene un margine. Messe una sull'altra così come sono, per un attimo
 * ogni bordo si vede doppio (video del 1/1/2027, a 5,6, 7,1 e 8,1 secondi). Qui si trova come metterle perché combacino, e come si
 * muovono insieme mentre la vecchia svanisce (Kotlin puro).
 */
class ModeMatch {

    /** Un'immagine piccola, ARGB, dritta come sullo schermo. */
    class Small(val w: Int, val h: Int, val argb: IntArray) {
        val aspect: Float get() = w.toFloat() / h
    }

    /**
     * Quanto le due immagini si scostano da ciò che dicono le loro misure: la vecchia va ingrandita ancora di [extra] e spostata di
     * [x], [y] (parti della cornice). [seen]: lo dicono le immagini, non solo i conti.
     */
    class Fit(val extra: Float, val x: Float, val y: Float, val seen: Boolean)

    private var aligner: LensAligner? = null
    private val learned = java.util.concurrent.ConcurrentHashMap<String, Float>()

    private fun usual(oldAspect: Float, newAspect: Float): Float = when {
        oldAspect < 0.66f && newAspect > 0.7f -> 1f / MARGIN
        oldAspect > 0.7f && newAspect < 0.66f -> MARGIN
        else -> 1f
    }

    /**
     * Quanto andrà ingrandita la vecchia quando la cornice avrà la forma nuova, per quel che se ne sa prima di vedere: se va
     * avvicinata può cominciare subito, insieme alla cornice, mentre la fotocamera si apre.
     */
    fun foresee(key: String, oldAspect: Float, newAspect: Float, zooms: Float): Float =
        (learned[key] ?: usual(oldAspect, newAspect)) / ratio(oldAspect, newAspect, newAspect, 1f, zooms)

    /** Quando non c'è tempo di guardare: l'ultima misura, o ciò che si sa di solito. */
    fun byNumbers(key: String, oldAspect: Float, newAspect: Float): Fit = Fit(learned[key] ?: usual(oldAspect, newAspect), 0f, 0f, false)

    /**
     * [frame]: larghezza della cornice diviso l'altezza. [zooms]: lo zoom della vecchia diviso quello della nuova. [key]: da quale
     * modalità a quale. La stabilizzazione dei video si tiene un margine che il telefono non dichiara (sul Pixel 11 Pro XL il 17%):
     * si parte da quello, o da ciò che si è misurato l'ultima volta, e se non torna si prova senza.
     */
    fun find(old: Small, new: Small, frame: Float, zooms: Float, key: String = ""): Fit {
        val usual = usual(old.aspect, new.aspect)
        val tries = listOfNotNull(learned[key], usual, 1f).fold(ArrayList<Float>()) { all, g -> if (all.none { abs(ln(it / g)) < 0.06f }) all.add(g); all }
        for (guess in tries) {
            val fit = find(old, new, frame, zooms, guess)
            if (!fit.seen) continue
            learned[key] = fit.extra
            return fit
        }
        // Niente da riconoscere (buio, un muro): vale l'ultima misura
        return Fit(learned[key] ?: usual, 0f, 0f, false)
    }

    private fun find(old: Small, new: Small, frame: Float, zooms: Float, guess: Float): Fit {
        val high = ((WIDE / frame) / 12f).roundToInt().coerceAtLeast(4) * 12
        val a = aligner?.takeIf { it.windowW == WIDE && it.windowH == high } ?: LensAligner(WIDE, high).also { aligner = it }
        val ratio = ratio(old.aspect, new.aspect, frame, 1f, zooms) / guess
        val oldInside = ratio >= 1f
        val narrow = if (oldInside) old else new
        val wide = if (oldInside) new else old
        val m = a.match(
            view(narrow, frame, 1f, 1f, a.windowW, a.windowH),
            view(wide, frame, if (oldInside) ratio else 1f / ratio, LensAligner.CANVAS, a.canvasW, a.canvasH),
            far = false
        )
        if (!m.found || abs(ln(m.scale)) > 0.16f || max(abs(m.shiftX), abs(m.shiftY)) > 0.2f) return Fit(1f, 0f, 0f, false)
        // Un punto della stretta in x sta nell'ampia in x * scale + shift
        return if (oldInside) Fit(guess * m.scale, m.shiftX / ratio, m.shiftY / ratio, true)
        else Fit(guess / m.scale, -m.shiftX / m.scale, -m.shiftY / m.scale, true)
    }

    /** [src] come si vede in una cornice, ingrandita ancora di [zoom]; [span] = 1,5 vuol dire metà cornice in più tutto attorno. */
    private fun view(src: Small, frame: Float, zoom: Float, span: Float, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h * 4)
        // La cornice è larga "frame" e alta 1: l'immagine la riempie, centrata
        val fill = max(frame / src.aspect, 1f) * zoom
        val wide = fill * src.aspect
        for (y in 0 until h) {
            val v = (((y + 0.5f) / h - 0.5f) * span / fill + 0.5f) * src.h - 0.5f
            if (v < -0.5f || v > src.h - 0.5f) continue
            val y0 = v.toInt().coerceIn(0, src.h - 1)
            val y1 = min(y0 + 1, src.h - 1)
            val fy = (v - y0).coerceIn(0f, 1f)
            for (x in 0 until w) {
                val u = (((x + 0.5f) / w - 0.5f) * span * frame / wide + 0.5f) * src.w - 0.5f
                if (u < -0.5f || u > src.w - 0.5f) continue
                val x0 = u.toInt().coerceIn(0, src.w - 1)
                val x1 = min(x0 + 1, src.w - 1)
                val fx = (u - x0).coerceIn(0f, 1f)
                val a = src.argb[y0 * src.w + x0]; val b = src.argb[y0 * src.w + x1]
                val c = src.argb[y1 * src.w + x0]; val d = src.argb[y1 * src.w + x1]
                val i = (y * w + x) * 4
                for (k in 0..2) {
                    val s = 16 - 8 * k
                    val high = ((a shr s) and 255) * (1f - fx) + ((b shr s) and 255) * fx
                    val low = ((c shr s) and 255) * (1f - fx) + ((d shr s) and 255) * fx
                    out[i + k] = (high + (low - high) * fy + 0.5f).toInt().toByte()
                }
                out[i + 3] = -1
            }
        }
        return out
    }

    /**
     * Il passaggio dalla vecchia alla nuova. Se la nuova inquadra di più parte ingrandita quanto basta per combaciare con la
     * vecchia, e mentre quella svanisce si apre; se inquadra di meno è la vecchia ad avvicinarsi. Tutte e due le misure sono
     * (ingrandimento, spostamento in parti della cornice), dal centro. Quanto si vede ognuna lo dice [Veil].
     */
    class Passage(
        private val fit: Fit, private val oldAspect: Float, private val newAspect: Float, private val zooms: Float,
        /** Com'è messa la vecchia quando si comincia. */
        private val startScale: Float, private val startX: Float, private val startY: Float
    ) {
        var newScale = 1f; private set
        var newX = 0f; private set
        var newY = 0f; private set
        var oldScale = startScale; private set
        var oldX = startX; private set
        var oldY = startY; private set

        private var time = 0f
        private var wait = -1f
        private var join = JOIN_S

        /** La vecchia è arrivata addosso alla nuova: da qui può cominciare a sciogliersi. */
        val joined: Boolean get() = wait >= 0f && time >= wait

        /** In quanti secondi. Se la nuova si apre, prima che la vecchia, rimpicciolendo con lei, mostri i propri bordi. */
        var fade = LIFT_S; private set

        /** Un passo di [dt] secondi in una cornice [w] per [h]. Falso quando è finito. */
        fun step(dt: Float, w: Float, h: Float): Boolean {
            time += dt
            val k = fit.extra / ratio(oldAspect, newAspect, w, h, zooms)
            val from = max(1f, startScale / k)
            val opens = from > 1.02f
            if (opens) fade = QUICK_S
            val p = if (opens) ease((time - HOLD_S) / OPEN_S) else 1f
            newScale = exp(ln(from) * (1f - p))
            // La nuova non deve scoprire il nero attorno a sé: oltre il suo margine si sposta la vecchia
            val room = (newScale - 1f) / 2f
            newX = ((startX - from * fit.x) * (1f - p)).coerceIn(-room, room)
            newY = ((startY - from * fit.y) * (1f - p)).coerceIn(-room, room)
            val goalScale = newScale * k
            val goalX = newScale * fit.x + newX
            val goalY = newScale * fit.y + newY
            if (wait < 0f) {
                val grows = abs(ln(goalScale / startScale))
                val far = max(grows / 2f, max(abs(goalX - startX), abs(goalY - startY)))
                // Da 1x a 5x c'è più strada che per il solo margine dei video
                join = min(JOIN_MOST_S, JOIN_S + 0.1f * grows)
                wait = if (far > 0.004f) join * 0.6f else 0f
            }
            val q = ease(time / join)
            oldScale = startScale + (goalScale - startScale) * q
            oldX = startX + (goalX - startX) * q
            oldY = startY + (goalY - startY) * q
            return q < 1f || p < 1f
        }
    }

    /**
     * La luce mentre una modalità lascia il posto a un'altra. L'ultima immagine si scurisce piano per tutto il tempo che la fotocamera
     * nuova si prende, sempre meno e senza mai una fermata; poi si scioglie in quella nuova, e la luce risale dal punto in cui era. Se si
     * cambia ancora a metà si copre con ciò che si vede in quel momento, e si continua da lì: mai uno scalino. Lo stesso passo della
     * Fotocamera Pixel nella registrazione del 2/1/2027, dove nell'attesa l'immagine cala per tutto il tempo e poi sfuma in due decimi e mezzo.
     *
     * Il velo scuro sta davanti a tutte e due le immagini: così, quando la vecchia rimpicciolisce sopra alla nuova, attorno a lei non si vede
     * una cornice più scura (prova sul Pixel del 2/1/2027, da Video a Foto).
     */
    class Veil {
        /** Quanto si vede la vecchia sopra a quella dal vivo, e quanto è scuro il velo davanti a tutte e due. */
        var old = 0f; private set
        var dim = 0f; private set
        /** Quanta luce c'è sullo schermo, da 0 a 1. */
        var light = 1f; private set

        /** La luce che la copertura aveva già perso quando è stata presa. */
        private var base = 1f
        private var time = -1f
        private var span = LIFT_S
        private var from = 1f

        val lifting: Boolean get() = time >= 0f

        /** Si copre con l'immagine di adesso, che ha [light] di luce: 1, o meno se un altro passaggio era a metà. */
        fun cover(light: Float = 1f) {
            base = light.coerceIn(0.05f, 1f)
            this.light = base
            time = -1f
            old = 1f
            dim = 0f
        }

        /** La nuova c'è: comincia a sciogliersi, in [span] secondi. Dirglielo due volte non la fa ricominciare. */
        fun lift(span: Float = LIFT_S) {
            if (lifting) return
            this.span = span
            time = 0f
            from = light
        }

        /** Un passo di [dt] secondi. Falso quando resta solo l'immagine dal vivo. */
        fun step(dt: Float): Boolean {
            if (!lifting) {
                val floor = min(base, DIM)
                light = floor + (light - floor) * exp(-dt / DIM_S)
                dim = 1f - light / base
                return true
            }
            time += dt
            val g = ease(time / span)
            light = from + (1f - from) * g
            old = 1f - g
            dim = (1f - light / ((1f - g) * base + g)).coerceIn(0f, 1f)
            return g < 1f
        }
    }

    companion object {
        private fun ease(t: Float): Float { val x = t.coerceIn(0f, 1f); return x * x * (3f - 2f * x) }

        private const val WIDE = 120
        private const val MARGIN = 1.17f
        /** Secondi: la nuova che si apre, la vecchia che la raggiunge. */
        private const val OPEN_S = 0.34f
        private const val JOIN_S = 0.09f
        private const val JOIN_MOST_S = 0.24f
        /** Quanta luce resta aspettando a lungo, in quanti secondi ci si avvicina, e quanto ci mette la vecchia a sciogliersi. */
        const val DIM = 0.68f
        private const val DIM_S = 0.2f
        private const val LIFT_S = 0.28f
        /** Lo stesso quando la nuova si apre, e quanto questa aspetta prima di muoversi: un attimo di vantaggio a chi se ne va. */
        private const val QUICK_S = 0.16f
        private const val HOLD_S = 0.05f

        /** Quante volte la vecchia ingrandisce più della nuova, riempiendo tutte e due una cornice [w] per [h]. */
        fun ratio(oldAspect: Float, newAspect: Float, w: Float, h: Float, zooms: Float): Float =
            size(oldAspect, w, h) / size(newAspect, w, h) * zooms

        /** In verticale la larghezza è il lato corto del sensore: il 4:3 lo usa tutto, il 16:9 tre quarti. Le misure possono non essere esatte. */
        private fun size(aspect: Float, w: Float, h: Float): Float = max(w, h * aspect) / (if (aspect < 0.66f) 0.75f else 1f)
    }
}
