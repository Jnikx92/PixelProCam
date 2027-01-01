package com.nico.pixelprocam

/**
 * Zoom della fotocamera frontale, con i numeri della Fotocamera Pixel: 0,7x e 1x in Foto, Ritratto e Notturna, 1x e 1,4x nei
 * video; con le dita si arriva più in là. Il primo pulsante è sempre tutto il campo della lente. Niente classi Android, così
 * si prova con un test.
 */
enum class FrontZoom(
    val wide: Float,
    /** Il secondo pulsante, e quanto ingrandisce davvero rispetto al primo. */
    val second: Float,
    private val magnifies: Float,
    /** Fin dove si arriva trascinando. */
    val close: Float
) {
    // Misurato nelle registrazioni della Fotocamera Pixel: da 0,7x a 1x ingrandisce 1,26 volte, da 1x a 2,9x 2,86 volte
    PHOTO(0.7f, 1f, 1.26f, 2.9f),
    // Da 1x a 1,4x ingrandisce di 1,38-1,39 volte, fino a 4x di circa 3,8
    VIDEO(1f, 1.4f, 1.4f, 4f);

    /** I numeri scritti sulla barra: due soli, come sulla Fotocamera Pixel. */
    val stops: FloatArray = floatArrayOf(wide, second)

    /** Zoom da chiedere alla fotocamera per mostrare [display]. */
    fun toHardware(display: Float, minHardware: Float, maxHardware: Float): Float {
        val times = if (display <= second) 1f + (magnifies - 1f) * (display - wide) / (second - wide) else magnifies * display / second
        return (widest(minHardware) * times).coerceIn(minHardware, maxHardware)
    }

    /** Inverso di [toHardware]: il numero da scrivere sui pulsanti. */
    fun toDisplay(hardware: Float, minHardware: Float): Float {
        val times = hardware / widest(minHardware)
        return if (times <= magnifies) wide + (second - wide) * (times - 1f) / (magnifies - 1f) else second * times / magnifies
    }

    /** Lo zoom più alto che si può scrivere con una fotocamera che arriva a [maxHardware]. */
    fun most(minHardware: Float, maxHardware: Float): Float = minOf(close, toDisplay(maxHardware, minHardware)).coerceAtLeast(second)

    companion object {
        /** Lo zoom con cui si apre ogni modalità: l'unico numero che Foto e Video hanno in comune. */
        const val START = 1f

        /** Zoom della fotocamera che inquadra tutto il campo: quasi sempre 1, meno dove davanti c'è anche una lente più ampia. */
        fun widest(minHardware: Float): Float = if (minHardware > 0.01f && minHardware < 0.98f) minHardware else 1f
    }
}
