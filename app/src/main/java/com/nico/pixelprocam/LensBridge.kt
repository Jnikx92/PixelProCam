package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Passaggio da una lente all'altra senza che si veda (Kotlin puro).
 *
 * Al cambio la nuova immagine parte spostata e con la stessa luminosità di quella vecchia, così combaciano; la vecchia
 * si dissolve sopra la nuova, poi spostamento e luminosità rientrano piano al valore vero.
 *
 * Quando si sa già di quanto è spostata la lente di arrivo (l'ha misurato un cambio precedente), il mirino ci va
 * incontro durante lo zoom: al momento del cambio è già al posto giusto e a zoom fermo non scivola più nulla.
 *
 * Le posizioni sono in "campo a 1x": 1 = la larghezza (o l'altezza) inquadrata a 1x.
 */
class LensBridge {

    companion object {
        private const val FADE_S = 0.15
        private const val FADE_WIDER_S = 0.24
        private const val GAIN_S = 0.50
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
    var scaleLog = 0.0
        private set
    val gain = floatArrayOf(1f, 1f, 1f)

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
    val oldGain = floatArrayOf(1f, 1f, 1f)

    val active: Boolean get() = oldValid || moving
    private val moving: Boolean
        get() = abs(offsetX) + abs(offsetY) > STILL || hypot(speedX, speedY) > STILL || gainClock < 1.0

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
    private var startScale = 0.0
    private val startGain = doubleArrayOf(1.0, 1.0, 1.0)
    private var fadeS = FADE_S
    private var fade = 1.0
    private var gainClock = 1.0
    private var age = 0.0
    private var lastNs = 0L

    /**
     * Comincia il passaggio. [baseX], [baseY] = punto al centro del mirino adesso, nelle coordinate della vecchia lente;
     * [moveX], [moveY] = quanto lo stesso punto si trova più in là nella nuova; [ratio] = luminosità vecchia / nuova per
     * rosso, verde, blu; [shownLog] = zoom mostrato in questo istante; [wider] = la nuova immagine inquadra di più.
     */
    fun begin(
        nowNs: Long, baseX: Double, baseY: Double, moveX: Double, moveY: Double, scale: Double,
        ratio: FloatArray?, shownLog: Double, wider: Boolean
    ) {
        offsetX = baseX + moveX
        offsetY = baseY + moveY
        startScale = (scaleLog + scale).coerceIn(-0.08, 0.08)
        scaleLog = startScale
        for (c in 0..2) {
            val r = (ratio?.get(c) ?: 1f).toDouble()
            startGain[c] = (gain[c] * (if (r.isFinite()) r else 1.0)).coerceIn(0.60, 1.70)
            gain[c] = startGain[c].toFloat()
            oldGain[c] = 1f
        }
        oldX = offsetX
        oldY = offsetY
        oldZoomLog = shownLog
        oldAlpha = 1f
        oldValid = true
        // La vecchia immagine copre tutto lo schermo: si può mostrare l'intero spostamento
        roomX = 1.0
        roomY = 1.0
        fadeS = if (wider) FADE_WIDER_S else FADE_S
        fade = 0.0
        gainClock = 0.0
        age = 0.0
        lastNs = nowNs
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
        if (gainClock < 1.0) {
            gainClock = min(1.0, gainClock + dt / GAIN_S)
            val g = 1.0 - smooth(gainClock)
            for (c in 0..2) {
                gain[c] = startGain[c].pow(g).toFloat()
                oldGain[c] = startGain[c].pow(g - 1.0).toFloat()
            }
            scaleLog = startScale * g
        }
        if (!oldValid) return
        age += dt
        fade = min(1.0, fade + dt / fadeS)
        oldAlpha = (1.0 - smooth(fade)).toFloat()
        // Finita la dissolvenza serve ancora a riempire il bordo che la nuova lente, spostata, lascia scoperto
        if (fade >= 1.0 && (age > STILL_VALID_S || abs(offsetX) + abs(offsetY) < STILL)) {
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
        val freeX = room(offsetX, shownLog, frameLog)
        val freeY = room(offsetY, shownLog, frameLog)
        roomX = if (freeX < roomX) freeX else roomX + (freeX - roomX) * k
        roomY = if (freeY < roomY) freeY else roomY + (freeY - roomY) * k
        visibleX = offsetX.coerceIn(-roomX, roomX)
        visibleY = offsetY.coerceIn(-roomY, roomY)
    }

    /** Lo stesso spostamento per un altro fotogramma (quello del filmato), senza scoprirne i bordi. */
    fun limited(visible: Double, shownLog: Double, frameLog: Double): Double {
        val free = room(visible, shownLog, frameLog)
        return visible.coerceIn(-free, free)
    }

    /**
     * Spostamento che si può mostrare senza bordi scoperti: quello coperto dal margine del fotogramma, o tutto se la
     * vecchia immagine riempie lo schermo. [frameLog] = zoom del fotogramma mostrato.
     */
    fun room(offset: Double, shownLog: Double, frameLog: Double): Double {
        val slack = max(0.0, (exp(-(frameLog + scaleLog)) - exp(-shownLog)) / 2.0)
        // La vecchia immagine smette di coprire quando lo schermo si allarga oltre, o quando diventa troppo vecchia
        val covers = if (!oldValid) 0.0 else
            (1.0 - (oldZoomLog - 0.01 - shownLog) / 0.25).coerceIn(0.0, 1.0) * ((STILL_VALID_S - age) / 0.25).coerceIn(0.0, 1.0)
        return slack + covers * abs(offset)
    }

    fun clear() {
        offsetX = 0.0
        offsetY = 0.0
        speedX = 0.0
        speedY = 0.0
        visibleX = 0.0
        visibleY = 0.0
        roomX = 0.0
        roomY = 0.0
        scaleLog = 0.0
        startScale = 0.0
        oldValid = false
        oldAlpha = 0f
        fade = 1.0
        gainClock = 1.0
        for (c in 0..2) {
            gain[c] = 1f
            oldGain[c] = 1f
        }
    }

    private fun smooth(x: Double): Double = x * x * (3.0 - 2.0 * x)
}

/**
 * Che cosa si è imparato delle lenti di questo telefono: quale lavora a ogni zoom e di quanto sono spostate tra loro.
 * Vale tra un'apertura e l'altra dell'app ([save], [restore]).
 */
class LensMemory {

    private class Move(var x: Double, var y: Double, var seen: Int)

    private val moves = HashMap<String, Move>()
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
    fun learn(from: String, to: String, x: Double, y: Double) {
        record("$from>$to", x, y)
        record("$to>$from", -x, -y)
    }

    private fun record(key: String, x: Double, y: Double) {
        val m = moves.getOrPut(key) { Move(x, y, 0) }
        // Le prime misure contano di più; poi segue lentamente (la distanza del soggetto cambia un po' il risultato)
        val k = if (m.seen < 3) 1.0 / (m.seen + 1) else 0.30
        m.x += (x - m.x) * k
        m.y += (y - m.y) * k
        m.seen++
    }

    /** Spostamento previsto da [from] a [to], anche passando per una lente intermedia. Null = mai visto. */
    @Synchronized
    fun expected(from: String, to: String): DoubleArray? {
        moves["$from>$to"]?.let { return doubleArrayOf(it.x, it.y) }
        for ((key, a) in moves) {
            if (!key.startsWith("$from>")) continue
            val b = moves["${key.substring(from.length + 1)}>$to"] ?: continue
            return doubleArrayOf(a.x + b.x, a.y + b.y)
        }
        return null
    }

    @Synchronized
    fun save(): String =
        (homes.map { "z;${it.key};${it.value}" } + moves.map { "m;${it.key};${it.value.x};${it.value.y}" }).joinToString("|")

    @Synchronized
    fun restore(text: String) {
        for (part in text.split('|')) {
            val f = part.split(';')
            when {
                f.size == 3 && f[0] == "z" -> homes[f[1].toIntOrNull() ?: continue] = f[2]
                f.size == 4 && f[0] == "m" -> {
                    val x = f[2].toDoubleOrNull() ?: continue
                    val y = f[3].toDoubleOrNull() ?: continue
                    if (abs(x) < 0.3 && abs(y) < 0.3) moves[f[1]] = Move(x, y, 2)
                }
            }
        }
    }
}
