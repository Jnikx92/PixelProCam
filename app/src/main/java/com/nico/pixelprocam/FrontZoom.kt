package com.nico.pixelprocam

/**
 * Zoom della fotocamera frontale, uguale in Foto, Ritratto e Video e con i numeri della Fotocamera Pixel: 1x è tutto il
 * campo della lente, 1,4x lo ingrandisce davvero 1,4 volte. Niente classi Android, così si prova con un test.
 */
object FrontZoom {
    const val WIDE = 1f
    const val CLOSE = 1.4f

    /** Tacche del cursore. */
    val STOPS = floatArrayOf(WIDE, 1.2f, CLOSE)

    /** Zoom della fotocamera che inquadra tutto il campo: quasi sempre 1, meno dove davanti c'è anche una lente più ampia. */
    fun widest(minHardware: Float): Float = if (minHardware > 0.01f && minHardware < 0.98f) minHardware else 1f

    /** Zoom da chiedere alla fotocamera per mostrare [display]. */
    fun toHardware(display: Float, minHardware: Float, maxHardware: Float): Float =
        (widest(minHardware) * display).coerceIn(minHardware, maxHardware)

    /** Inverso di [toHardware]: il numero da scrivere sui pulsanti. */
    fun toDisplay(hardware: Float, minHardware: Float): Float = hardware / widest(minHardware)
}
