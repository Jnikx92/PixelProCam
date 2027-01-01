package com.nico.pixelprocam

import kotlin.math.roundToInt

/**
 * Che cosa ritagliare da una foto perché inquadri ciò che si vedeva (Kotlin puro).
 *
 * Oltre lo zoom massimo della fotocamera, o con la mano accesa, lo scatto è più largo del mirino. Il punto che stava al
 * centro dello schermo è dato in parti di fotogramma così come esce dal sensore; i pixel della foto invece possono essere già
 * stati girati dal telefono, o dall'app.
 */
object StillCrop {

    /** Il punto ([x], [y]), da 0 a 1, dopo aver girato l'immagine di [degrees] in senso orario. */
    fun turned(x: Float, y: Float, degrees: Int): FloatArray = when (((degrees % 360) + 360) % 360) {
        90 -> floatArrayOf(1f - y, x)
        180 -> floatArrayOf(1f - x, 1f - y)
        270 -> floatArrayOf(y, 1f - x)
        else -> floatArrayOf(x, y)
    }

    /**
     * Sinistra, alto, destra, basso in una foto [w] x [h], larga 1/[scale] della foto intera, con il centro in ([x], [y]). Se
     * il centro è troppo vicino al bordo il riquadro si ferma lì, senza rimpicciolirsi.
     */
    fun rect(w: Int, h: Int, scale: Float, x: Float, y: Float): IntArray {
        val cw = (w / scale).roundToInt().coerceIn(1, w)
        val ch = (h / scale).roundToInt().coerceIn(1, h)
        val left = (w * x - cw / 2f).roundToInt().coerceIn(0, w - cw)
        val top = (h * y - ch / 2f).roundToInt().coerceIn(0, h - ch)
        return intArrayOf(left, top, left + cw, top + ch)
    }

    /** Di quanto i pixel della foto sono già girati rispetto al sensore: [sensor] gradi in tutto, [exif] ancora da girare. */
    fun alreadyTurned(sensor: Int, exif: Int): Int = (((sensor - exif) % 360) + 360) % 360
}
