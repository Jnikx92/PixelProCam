package com.nico.pixelprocam

/**
 * Zoom della fotocamera frontale, con i numeri della Fotocamera Pixel: 0,7x e 1x in Foto e Ritratto, 1x e 1,4x nei video.
 * Il primo pulsante è sempre tutto il campo della lente. Niente classi Android, così si prova con un test.
 */
enum class FrontZoom(
    val wide: Float,
    val close: Float,
    /** Quanto il secondo pulsante ingrandisce davvero rispetto al primo. */
    private val magnifies: Float,
    /** I numeri scritti sulla barra: due soli, come sulla Fotocamera Pixel. */
    val stops: FloatArray
) {
    PHOTO(0.7f, 1f, 1.26f, floatArrayOf(0.7f, 1f)),
    // Misurato in una registrazione della Fotocamera Pixel: da 1x a 1,4x ingrandisce di 1,38-1,39 volte
    VIDEO(1f, 1.4f, 1.4f, floatArrayOf(1f, 1.4f));

    /** Zoom da chiedere alla fotocamera per mostrare [display]. */
    fun toHardware(display: Float, minHardware: Float, maxHardware: Float): Float =
        (widest(minHardware) * (1f + (magnifies - 1f) * (display - wide) / (close - wide))).coerceIn(minHardware, maxHardware)

    /** Inverso di [toHardware]: il numero da scrivere sui pulsanti. */
    fun toDisplay(hardware: Float, minHardware: Float): Float =
        wide + (close - wide) * (hardware / widest(minHardware) - 1f) / (magnifies - 1f)

    companion object {
        /** Lo zoom con cui si apre ogni modalità: l'unico numero che Foto e Video hanno in comune. */
        const val START = 1f

        /** Zoom della fotocamera che inquadra tutto il campo: quasi sempre 1, meno dove davanti c'è anche una lente più ampia. */
        fun widest(minHardware: Float): Float = if (minHardware > 0.01f && minHardware < 0.98f) minHardware else 1f
    }
}
