package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Passaggio da una lente all'altra senza che si veda (Kotlin puro).
 *
 * Al cambio la nuova immagine parte spostata e con la stessa luminosità di quella vecchia, così combaciano; la vecchia
 * si dissolve sopra la nuova, poi spostamento e luminosità rientrano piano al valore vero ([lightLeft]).
 *
 * Quando si sa già di quanto è spostata la lente di arrivo (l'ha misurato un cambio precedente), il mirino ci va
 * incontro durante lo zoom: al momento del cambio è già al posto giusto e a zoom fermo non scivola più nulla.
 *
 * Le posizioni sono in "campo a 1x": 1 = la larghezza (o l'altezza) inquadrata a 1x. Gli zoom sono quelli veri, uguali
 * per tutte le lenti: la differenza dal dichiarato la gestisce [ZoomSyncModel].
 */
class LensBridge {

    companion object {
        /** Durata della dissolvenza: verso una lente più stretta, verso una più ampia, tra due immagini della stessa. */
        const val FADE_S = 0.15
        const val FADE_WIDER_S = 0.24
        const val FADE_SHARPER_S = 0.09
        /** Quando non si sa se le due immagini combaciano. */
        const val FADE_DOUBTFUL_S = 0.08
        /** Oltre questa distanza, in schermi, due immagini non si raccordano: nessuna delle due coprirebbe il vuoto in mezzo. */
        const val TOO_FAR = 0.60
        /** Luce e colori rientrano così piano che non si vede: in mezzo secondo, come prima, sembrava un cambio di esposizione. */
        private const val LIGHT_S = 1.30
        /** Ma se la differenza (ln) è grande si fa più in fretta: fin qui è piccola, da qui in su è grande. */
        private const val LIGHT_BIG_S = 0.40
        private const val GAP_SMALL = 0.12
        private const val GAP_BIG = 0.42
        private const val GAP_S = 0.08
        private const val CLOSING = 0.03
        private const val SETTLE_S = 0.34
        private const val SETTLE_PER_SCREEN_S = 0.55
        private const val SETTLE_MAX_S = 0.80
        private const val STILL_VALID_S = 1.0
        private const val ROOM_S = 0.12
        private const val STILL = 1e-4
    }

    // Punto che il mirino mette al centro, nelle coordinate della lente in uso: 0 = il suo centro vero
    var offsetX = 0.0
        private set
    var offsetY = 0.0
        private set
    /** Quanto resta della luce di prima del cambio: 1 = tutta, 0 = quella della lente nuova. */
    var lightLeft = 0.0
        private set

    /**
     * Di quanto (ln) la luce della lente in uso si scosta da quella che si sta trattenendo. Se è tanto e non si chiude da sé non si
     * aspetta: arrivando a 120x su un angolo in ombra si restava al buio per un secondo (video del 2/1/2027). Se invece l'esposizione
     * automatica ci sta già tornando, come quando si torna di corsa al campo largo, si lascia fare a lei.
     */
    var lightGap = 0.0
    private var gapSlow = Double.NaN

    // Ultima immagine della vecchia lente, congelata al momento del cambio
    var oldValid = false
        private set
    var oldAlpha = 0f
        private set
    var oldX = 0.0
        private set
    var oldY = 0.0
        private set
    var oldZoomLog = 0.0
        private set
    /** Di quanto la scena si è spostata da quando la vecchia immagine è congelata: la si disegna spostata insieme a lei. */
    var carryX = 0.0
        private set
    var carryY = 0.0
        private set
    /** La vecchia immagine sta coprendo il bordo di un fotogramma più stretto dello schermo: non la si può togliere. */
    var covering = false

    val active: Boolean get() = oldValid || moving
    private val moving: Boolean
        get() = abs(offsetX) + abs(offsetY) > STILL || hypot(speedX, speedY) > STILL || lightClock < 1.0

    /** Parte dello spostamento che si vede davvero: vedi [fit]. */
    var visibleX = 0.0
        private set
    var visibleY = 0.0
        private set
    private var roomX = 0.0
    private var roomY = 0.0
    private var stepS = 0.0
    private var speedX = 0.0
    private var speedY = 0.0
    private var fadeS = FADE_S
    private var fade = 1.0
    private var lightClock = 1.0
    private var age = 0.0
    private var lastNs = 0L

    /**
     * Comincia il passaggio. [baseX], [baseY] = punto al centro del mirino adesso, nelle coordinate della vecchia lente;
     * [moveX], [moveY] = quanto lo stesso punto si trova più in là nella nuova; [shownLog] = zoom mostrato in questo istante;
     * [seconds] = durata della dissolvenza.
     */
    fun begin(nowNs: Long, baseX: Double, baseY: Double, moveX: Double, moveY: Double, shownLog: Double, seconds: Double) {
        offsetX = baseX + moveX
        offsetY = baseY + moveY
        oldX = offsetX
        oldY = offsetY
        carryX = 0.0
        carryY = 0.0
        oldZoomLog = shownLog
        oldAlpha = 1f
        oldValid = true
        // La vecchia immagine copre tutto lo schermo: si può mostrare l'intero spostamento
        roomX = 1.0
        roomY = 1.0
        fadeS = seconds
        fade = 0.0
        age = 0.0
        lastNs = nowNs
        light()
    }

    /** La luce riparte da quella che si vede adesso: basta questo quando il telefono corre e sovrapporre non serve. */
    fun light() {
        lightClock = 0.0
        lightLeft = 1.0
        gapSlow = Double.NaN
    }

    /** La mano ha spostato la scena di tanto: la vecchia immagine che si dissolve le va dietro, o si vedrebbe doppio. */
    fun carry(dx: Double, dy: Double) {
        if (!oldValid) return
        carryX += dx
        carryY += dy
    }

    /** Un altro cambio di vista a dissolvenza in corso: si prosegue quella, senza ricominciare da un'immagine già vecchia. */
    fun retarget(dx: Double, dy: Double) {
        offsetX += dx
        offsetY += dy
        oldX += dx
        oldY += dy
    }

    /** Il telefono corre: vecchia immagine e spostamento se ne vanno subito, solo la luce continua a rientrare piano. */
    fun rush() {
        offsetX = 0.0
        offsetY = 0.0
        speedX = 0.0
        speedY = 0.0
        visibleX = 0.0
        visibleY = 0.0
        roomX = 0.0
        roomY = 0.0
        carryX = 0.0
        carryY = 0.0
        oldValid = false
        oldAlpha = 0f
        fade = 1.0
        covering = false
    }

    /**
     * Fa avanzare il passaggio verso la posizione [restX], [restY]. [withinS] = secondi in cui arrivarci; 0 = decide da
     * sé in base a quanto manca; negativo = per ora fermo (lente di passaggio, posizione finale ancora ignota).
     * [shrink] > 0 = il margine attorno al fotogramma finirà tra così tanti secondi: lo spostamento rientra insieme a lui,
     * a passo costante, invece di aspettare e rientrare tutto alla fine.
     */
    fun update(nowNs: Long, restX: Double, restY: Double, withinS: Double, shownLog: Double, shrink: Double = 0.0) {
        val dt = if (lastNs == 0L) 0.0 else ((nowNs - lastNs) / 1e9).coerceIn(0.0, 0.05)
        lastNs = max(lastNs, nowNs)
        stepS = dt
        if (shrink > 0.0 && dt > 0.0) {
            val part = min(0.25, dt / shrink)
            speedX = -offsetX * part / dt
            speedY = -offsetY * part / dt
            offsetX += speedX * dt
            offsetY += speedY * dt
        } else if (withinS < 0.0) {
            speedX *= exp(-dt / 0.04)
            speedY *= exp(-dt / 0.04)
            offsetX += speedX * dt
            offsetY += speedY * dt
        } else {
            val far = max(abs(offsetX - restX), abs(offsetY - restY)) * exp(shownLog)
            val t = if (withinS > 0.0) withinS else (SETTLE_S + SETTLE_PER_SCREEN_S * far).coerceAtMost(SETTLE_MAX_S)
            // Molla senza rimbalzo: parte dalla velocità che c'è, arriva piano
            val w = 5.2 / t
            val e = exp(-w * dt)
            val ax = offsetX - restX
            val ay = offsetY - restY
            val kx = speedX + w * ax
            val ky = speedY + w * ay
            offsetX = restX + (ax + kx * dt) * e
            offsetY = restY + (ay + ky * dt) * e
            speedX = (kx - w * (ax + kx * dt)) * e
            speedY = (ky - w * (ay + ky * dt)) * e
            if (restX == 0.0 && restY == 0.0 && (abs(offsetX) + abs(offsetY)) * exp(shownLog) < 0.0006 && hypot(speedX, speedY) * exp(shownLog) < 0.004) {
                offsetX = 0.0
                offsetY = 0.0
                speedX = 0.0
                speedY = 0.0
            }
        }
        if (lightClock < 1.0) {
            val gap = abs(lightGap)
            if (gapSlow.isNaN()) gapSlow = gap
            val closing = ((gapSlow - gap) / CLOSING).coerceIn(0.0, 1.0)
            gapSlow += (gap - gapSlow) * (1.0 - exp(-dt / GAP_S))
            val big = smooth(((gap - GAP_SMALL) / (GAP_BIG - GAP_SMALL)).coerceIn(0.0, 1.0)) * (1.0 - closing)
            lightClock = min(1.0, lightClock + dt / (LIGHT_S + (LIGHT_BIG_S - LIGHT_S) * big))
            lightLeft = 1.0 - smooth(lightClock)
        }
        if (!oldValid) return
        age += dt
        fade = min(1.0, fade + dt / fadeS)
        oldAlpha = (1.0 - smooth(fade)).toFloat()
        // Finita la dissolvenza serve ancora a riempire il bordo che la nuova lente, spostata, lascia scoperto
        if (fade >= 1.0 && (age > STILL_VALID_S || (abs(offsetX) + abs(offsetY) < STILL && !covering))) {
            oldValid = false
            oldAlpha = 0f
        }
    }

    /**
     * Calcola lo spostamento da mostrare con il fotogramma scelto. Il margine attorno al fotogramma cambia ogni volta che
     * ne arriva uno: quando cala bisogna stringersi subito, quando cresce ci si allarga piano, o l'immagine tremerebbe.
     */
    fun fit(shownLog: Double, frameLog: Double) {
        val k = 1.0 - exp(-stepS / ROOM_S)
        val freeX = room(offsetX, oldX, shownLog, frameLog)
        val freeY = room(offsetY, oldY, shownLog, frameLog)
        roomX = if (freeX < roomX) freeX else roomX + (freeX - roomX) * k
        roomY = if (freeY < roomY) freeY else roomY + (freeY - roomY) * k
        visibleX = offsetX.coerceIn(-roomX, roomX)
        visibleY = offsetY.coerceIn(-roomY, roomY)
    }

    /**
     * Spostamento che si può mostrare senza bordi scoperti: quello coperto dal margine del fotogramma, o quello a cui il
     * bordo lo riempie la vecchia immagine, congelata in [old]. [frameLog] = zoom del fotogramma mostrato.
     *
     * Allargando, la vecchia immagine si ritira dal bordo dello schermo: più si allarga, meno spostamento copre. Contarla
     * intera lasciava strisce che nessuna delle due immagini aveva, e la scheda grafica le riempiva stirando il bordo.
     */
    fun room(offset: Double, old: Double, shownLog: Double, frameLog: Double): Double {
        val slack = max(0.0, (exp(-frameLog) - exp(-shownLog)) / 2.0)
        if (!oldValid || offset * old <= 0.0) return slack
        // Il bordo della vecchia immagine è sfumato: conta il doppio di quanto si è ritirata
        val gone = max(0.0, exp(-shownLog) - exp(-oldZoomLog))
        val fresh = ((STILL_VALID_S - age) / 0.25).coerceIn(0.0, 1.0)
        return max(slack, min(abs(offset), max(0.0, abs(old) - gone - max(abs(carryX), abs(carryY)))) * fresh)
    }

    fun clear() {
        rush()
        lightClock = 1.0
        lightLeft = 0.0
    }

    private fun smooth(x: Double): Double = x * x * (3.0 - 2.0 * x)
}

/**
 * Che cosa si è imparato delle lenti di questo telefono: quale lavora a ogni zoom, di quanto sono spostate tra loro, di
 * quanto l'ingrandimento vero si scosta dal dichiarato passando da uno zoom all'altro e quanto tarda la fotocamera.
 * Vale tra un'apertura e l'altra dell'app ([save], [restore]).
 */
class LensMemory {

    companion object {
        private const val SAME_SCENE_NS = 60_000_000_000L

        /**
         * Valori di partenza letti nella diagnostica del telefono (1/1/2027): la principale inquadra il 5% in più di quanto dichiara
         * rispetto alla grandangolare, il teleobiettivo un altro 1%. Servono solo ai primi zoom, poi contano quelli imparati sul posto.
         */
        fun measuredOn(model: String): String = if (!model.startsWith("Pixel 11 Pro") || model.contains("Fold")) "" else
            "z;0;3/2.02|z;1;2/6.9|z;2;4/19.52|" +
                "d;3/2.02>2/6.9;-0.0500|d;2/6.9>3/2.02;0.0500|d;2/6.9>4/19.52;-0.0110|d;4/19.52>2/6.9;0.0110|" +
                "d;3/2.02>4/19.52;-0.0610|d;4/19.52>3/2.02;0.0610|" +
                "s;0.5>1.0;-0.050|s;1.0>0.5;0.050|s;0.5>2.0;-0.052|s;2.0>0.5;0.052|s;0.5>5.0;-0.061|s;5.0>0.5;0.061|" +
                "s;0.5>10.0;-0.061|s;10.0>0.5;0.061|s;1.0>5.0;-0.011|s;5.0>1.0;0.011|s;2.0>5.0;-0.010|s;5.0>2.0;0.010|" +
                "s;1.0>10.0;-0.011|s;10.0>1.0;0.011|s;2.0>10.0;-0.010|s;10.0>2.0;0.010|l;102000000"
    }

    private class Move(var x: Double, var y: Double, var seen: Int, var atNs: Long = 0L)

    /**
     * Di quanto la tinta di una lente si scosta da quella di un'altra (ln, rosso verde blu, a parità di luce) sulla stessa scena, in
     * media, e da quante misure. La luce a parte: quanto ne sceglie l'esposizione dipende da che cosa inquadra ogni lente, quindi vale
     * solo per la scena di adesso.
     */
    private class Tint(val rgb: DoubleArray, var seen: Int) {
        var light = 0.0
        var lightAtNs = 0L
    }

    private val tints = HashMap<String, Tint>()

    /**
     * La stessa scena, passata da [from] a [to] e assestata, risulta [rgb] più chiara (ln). La luce dipende da che cosa inquadra
     * ogni lente, i colori quasi solo dalla lente: uno per volta si sbaglia, la media di tanti passaggi no.
     */
    @Synchronized
    fun learnTint(from: String, to: String, rgb: DoubleArray, nowNs: Long) {
        val light = rgb.average()
        if (abs(light) > 0.50 || rgb.any { abs(it - light) > 0.22 }) return
        for ((key, sign) in listOf("$from>$to" to 1.0, "$to>$from" to -1.0)) {
            val t = tints.getOrPut(key) { Tint(DoubleArray(3), 0) }
            val k = max(1.0 / (t.seen + 1), 0.12)
            for (c in 0..2) t.rgb[c] += ((rgb[c] - light) * sign - t.rgb[c]) * k
            t.seen++
            t.light += (light * sign - t.light) * (if (nowNs - t.lightAtNs > SAME_SCENE_NS || t.lightAtNs == 0L) 1.0 else 0.4)
            t.lightAtNs = nowNs
        }
    }

    /** Che cosa aggiungere (ln) all'immagine della lente [to] perché somigli a quella di [from]. Poche misure contano meno. */
    @Synchronized
    fun evenOut(from: String, to: String, nowNs: Long): DoubleArray? {
        val t = tints["$from>$to"] ?: return null
        val sure = t.seen / (t.seen + 2.0)
        // Dopo un po' la scena è un'altra: la correzione di luce se ne va piano, quella dei colori resta
        val here = if (t.lightAtNs == 0L) 0.0 else (2.0 - (nowNs - t.lightAtNs).toDouble() / SAME_SCENE_NS).coerceIn(0.0, 1.0)
        val light = (t.light * here * 0.8).coerceIn(-0.14, 0.14)
        return DoubleArray(3) { -(light + (t.rgb[it] * sure).coerceIn(-0.10, 0.10)) }
    }

    /** Quanto si sa di luce e colori, per la diagnostica. */
    @Synchronized
    fun describeTints(): String = tints.filterKeys { it.substringBefore('>') < it.substringAfter('>') }.entries.joinToString("; ") { (k, t) ->
        "%s luce %+.1f%%, tinta rosso %+.1f%% verde %+.1f%% blu %+.1f%% (%d)".format(
            java.util.Locale.US, k, (exp(t.light) - 1) * 100, (exp(t.rgb[0]) - 1) * 100, (exp(t.rgb[1]) - 1) * 100, (exp(t.rgb[2]) - 1) * 100, t.seen
        )
    }

    private val moves = HashMap<String, Move>()
    private val scales = HashMap<String, Move>()
    /** Passando da una lente all'altra: di quanto cambia la scala vera rispetto a quella dichiarata (ln). Dipende quasi solo dalle lenti. */
    private val steps = HashMap<String, Move>()
    /** Quanto i colori che si vedono seguono ciò che il telefono dichiara: vedi [SteadyWhite.learned]. */
    @Volatile var white: DoubleArray? = null
    /** Quanto tarda in più del solito ogni lente ad accendersi (ns): vedi [ZoomSyncModel.lensWakes]. */
    @Volatile var wakesNs = DoubleArray(0)
    /** Quanto vanno d'accordo sensore di movimento e immagini (-1..1), e di quanto si sposta l'immagine per ogni spostamento sentito. */
    @Volatile var motion: DoubleArray? = null
    @Volatile var latencyNs = 0L
    private val homes = HashMap<Int, String>()

    /** A zoom fermo nella fascia [zone] lavora la lente [lens]. */
    @Synchronized
    fun seen(zone: Int, lens: String) {
        homes[zone] = lens
    }

    @Synchronized
    fun home(zone: Int): String? = homes[zone]

    /** Spostamento appena misurato passando da [from] a [to]. */
    @Synchronized
    fun learn(from: String, to: String, x: Double, y: Double, nowNs: Long) {
        record("$from>$to", x, y, nowNs = nowNs)
        record("$to>$from", -x, -y, nowNs = nowNs)
    }

    @Synchronized
    fun learnStep(from: String, to: String, scale: Double) {
        if (abs(scale) > 0.17) return
        record("$from>$to", scale, 0.0, steps)
        record("$to>$from", -scale, 0.0, steps)
    }

    /**
     * Dove andrà la lente [to] venendo da [from]: scala (ln), x, y. Lo spostamento dipende dalla distanza di ciò che si inquadra: vale
     * solo se è di poco fa, se no si parte da zero e lo dirà il confronto. Null = da questa a quella non si è mai passati.
     */
    @Synchronized
    fun leap(from: String, to: String, nowNs: Long): DoubleArray? {
        val scale = steps["$from>$to"] ?: return null
        val move = expected(from, to, nowNs)
        return doubleArrayOf(scale.x, move?.get(0) ?: 0.0, move?.get(1) ?: 0.0)
    }

    /** Finita una corsa tra due zoom (ln), l'immagine è risultata ingrandita [shift] in più del dichiarato (ln). */
    @Synchronized
    fun learnScale(from: Double, to: Double, shift: Double) {
        if (abs(shift) > 0.20 || abs(to - from) < 0.05) return
        record(trip(from, to), shift, 0.0, scales)
        record(trip(to, from), -shift, 0.0, scales)
        // Zoom scelti con il dito: ce ne sono infiniti, si tengono i più usati
        if (scales.size > 60) scales.keys.minByOrNull { scales[it]?.seen ?: 0 }?.let { scales.remove(it) }
    }

    /** Lo stesso valore, previsto prima di partire. 0 = mai visto. */
    @Synchronized
    fun scale(from: Double, to: Double): Double = scales[trip(from, to)]?.x ?: 0.0

    private fun trip(from: Double, to: Double) = "%.1f>%.1f".format(java.util.Locale.US, exp(from), exp(to))

    private fun record(key: String, x: Double, y: Double, where: HashMap<String, Move> = moves, nowNs: Long = 0L) {
        val m = where.getOrPut(key) { Move(x, y, 0) }
        // Altra scena, altra distanza: si ricomincia da capo
        if (where === moves && nowNs - m.atNs > SAME_SCENE_NS) m.seen = 0
        m.atNs = nowNs
        // Le prime misure contano di più; poi segue lentamente (la distanza del soggetto cambia un po' il risultato)
        val k = if (m.seen < 3) 1.0 / (m.seen + 1) else 0.30
        m.x += (x - m.x) * k
        m.y += (y - m.y) * k
        m.seen++
    }

    /**
     * Spostamento previsto da [from] a [to], anche passando per una lente intermedia. Dipende dalla distanza del soggetto:
     * vale solo se l'ultima misura è di poco fa, cioè quasi certamente della stessa scena. Null = non si sa.
     */
    @Synchronized
    fun expected(from: String, to: String, nowNs: Long): DoubleArray? {
        fun recent(key: String) = moves[key]?.takeIf { nowNs - it.atNs <= SAME_SCENE_NS }
        recent("$from>$to")?.let { return doubleArrayOf(it.x, it.y) }
        for (key in moves.keys) {
            if (!key.startsWith("$from>")) continue
            val a = recent(key) ?: continue
            val b = recent("${key.substring(from.length + 1)}>$to") ?: continue
            return doubleArrayOf(a.x + b.x, a.y + b.y)
        }
        return null
    }

    @Synchronized
    fun save(): String =
        (homes.map { "z;${it.key};${it.value}" } +
            scales.map { "s;${it.key};${it.value.x}" } +
            steps.map { "d;${it.key};%.5f".format(java.util.Locale.US, it.value.x) } +
            wakesNs.withIndex().filter { !it.value.isNaN() }.map { "w;${it.index};${it.value.toLong()}" } +
            (motion?.let { listOf("g;%.3f;%.3f".format(java.util.Locale.US, it[0], it[1])) } ?: emptyList()) +
            (white?.let { listOf("b;" + it.joinToString(";") { v -> "%.5f".format(java.util.Locale.US, v) }) } ?: emptyList()) +
            tints.map { (k, t) -> "t;$k;${t.rgb.joinToString(";") { "%.4f".format(java.util.Locale.US, it) }};${min(t.seen, 20)}" } + (if (latencyNs > 0L) listOf("l;$latencyNs") else emptyList())).joinToString("|")

    @Synchronized
    fun restore(text: String) {
        for (part in text.split('|')) {
            val f = part.split(';')
            when {
                f.size == 3 && f[0] == "z" -> homes[f[1].toIntOrNull() ?: continue] = f[2]
                f.size == 3 && f[0] == "s" -> {
                    val x = f[2].toDoubleOrNull() ?: continue
                    if (abs(x) < 0.2) scales[f[1]] = Move(x, 0.0, 2)
                }
                f.size == 3 && f[0] == "d" -> {
                    val x = f[2].toDoubleOrNull() ?: continue
                    if (abs(x) < 0.17) steps[f[1]] = Move(x, 0.0, 2)
                }
                f.size == 3 && f[0] == "g" -> {
                    val trust = f[1].toDoubleOrNull()?.takeIf { it in -1.0..1.0 } ?: continue
                    motion = doubleArrayOf(trust, f[2].toDoubleOrNull()?.takeIf { it in 0.0..1.4 } ?: continue)
                }
                f.size == 5 && f[0] == "b" -> white = DoubleArray(4) { f[1 + it].toDoubleOrNull() ?: Double.NaN }.takeIf { w -> w.all { it.isFinite() } }
                f.size == 3 && f[0] == "w" -> {
                    val k = f[1].toIntOrNull()?.takeIf { it in 0..7 } ?: continue
                    val late = f[2].toDoubleOrNull() ?: continue
                    if (k >= wakesNs.size) wakesNs = DoubleArray(k + 1) { wakesNs.getOrElse(it) { Double.NaN } }
                    if (late in -6e7..2.6e8) wakesNs[k] = late
                }
                f.size == 6 && f[0] == "t" -> {
                    val rgb = DoubleArray(3) { f[2 + it].toDoubleOrNull() ?: Double.NaN }
                    val seen = f[5].toIntOrNull() ?: 0
                    // Una lente con nome e una senza: erano le misure dei primi istanti, prima di sapere quale riprendeva
                    if (seen <= 0 || rgb.any { it.isNaN() || abs(it) >= 0.72 } || ("fascia" in f[1] && "/" in f[1])) continue
                    val light = rgb.average()
                    tints[f[1]] = Tint(DoubleArray(3) { rgb[it] - light }, seen)
                }
                f.size == 2 && f[0] == "l" -> latencyNs = f[1].toLongOrNull() ?: continue
            }
        }
    }
}
