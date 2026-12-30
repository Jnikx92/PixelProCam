package com.nico.pixelprocam

import kotlin.math.max
import kotlin.math.min

/**
 * Dove sta ogni cosa sullo schermo, in dp. I tasti hanno un posto solo, contato dal basso, e il mirino occupa quello che
 * resta sopra: in 4:3 si ferma sopra la riga delle modalità, in 16:9 e nei video si allunga verso l'alto fino in cima.
 * Disegnata su uno schermo da 412 x 916, si adatta agli altri. Niente classi Android, così si prova con un test.
 */
class StageGeometry(
    val width: Float,
    val height: Float,
    /** Spazio occupato in alto da ora, batteria e foro della fotocamera. */
    private val topInset: Float,
    /** Spazio occupato in basso dalla barra di navigazione. */
    bottomInset: Float
) {
    /** Sugli schermi bassi le distanze tra le righe si stringono, i tasti no. */
    private val tight = (height / 916f).coerceIn(0.76f, 1f)
    private val floor = height - max(bottomInset + 14f * tight, 38f * tight)

    val margin = 8f
    val middle = width / 2f

    /** Riga in fondo: Stili, Foto e Video, Impostazioni. */
    val lowRow = 52f
    val lowTop = floor - lowRow

    /** Riga dello scatto. */
    val shutter = 88f
    val round = 56f
    val shutterY = lowTop - 58f * tight
    /** Centri dei tasti ai lati dello scatto, dal bordo sinistro: galleria, Condividi, Zoom+, cambio fotocamera. */
    val sideX = floatArrayOf(43f, 117f, 295f, 369f).let { x ->
        val k = (width / 412f).coerceIn(0.86f, 1.12f)
        FloatArray(4) { middle + (x[it] - 206f) * k }
    }

    /** Riga che cambia: modalità, nomi degli stili, cursore manuale, social. */
    val slotRow = 40f
    val slotY = shutterY - 88f * tight

    private val bottom43 = slotY - 20f - 24f * tight
    private val bottom169 = shutterY - shutter / 2f - 12f * tight

    /** Bordi del mirino: sinistro, alto, destro, basso. */
    val photo: FloatArray
    val wide: FloatArray

    init {
        val full = width - margin * 2f
        val roof = max(topInset, margin)
        var w = full
        var h = w * 4f / 3f
        val room = bottom43 - roof
        if (h > room) { h = room; w = h * 3f / 4f }
        photo = floatArrayOf(middle - w / 2f, bottom43 - h, middle + w / 2f, bottom43)

        val space = bottom169 - margin
        h = full * 16f / 9f
        wide = when {
            // Fino a un filo di differenza si riempie tutto: meglio due righe di pixel in meno che una striscia nera
            h in space * 0.94f..space * 1.04f -> floatArrayOf(margin, margin, margin + full, bottom169)
            h < space -> floatArrayOf(margin, bottom169 - h, margin + full, bottom169)
            else -> { val s = space * 9f / 16f; floatArrayOf(middle - s / 2f, margin, middle + s / 2f, bottom169) }
        }
    }

    /** Aprendo le impostazioni il mirino si alza e il pannello prende il posto dei tasti. */
    val sheetTop = photo[3] - 52f * tight
    private val photoLifted = floatArrayOf(photo[0], max(min(photo[1], max(topInset, margin)), photo[1] - 56f * tight), photo[2], photo[3] - 56f * tight)
    private val wideLifted = floatArrayOf(wide[0], wide[1], wide[2], photo[3] - 56f * tight)

    /** Barra dello zoom: sempre alla stessa altezza rispetto ai tasti, così cambiando formato non si muove. */
    val bar = 48f
    val barTop = photo[3] - 58f
    val barLift = 56f * tight

    /**
     * Il mirino a metà di un cambiamento. [tall] va da 0 (4:3) a 1 (16:9) per il bordo alto, [low] lo stesso per quello
     * basso, [open] da 0 a 1 con le impostazioni aperte. Passano un po' 0 e 1: è il rimbalzo della molla.
     */
    fun viewfinder(tall: Float, low: Float, open: Float, out: FloatArray) {
        for (i in 0..3) {
            val f = if (i == 3) low else tall
            val at = photo[i] + (wide[i] - photo[i]) * f
            val up = photoLifted[i] + (wideLifted[i] - photoLifted[i]) * f
            out[i] = at + (up - at) * open
        }
        out[1] = max(0f, out[1])
        out[3] = min(max(out[3], out[1] + 120f), shutterY - shutter / 2f)
    }

    /** Altezza a cui stanno le targhette: sotto l'ora e il foro della fotocamera in 16:9, appena sopra l'immagine in 4:3. */
    val badge = 28f
    fun badgeTop(tall: Float): Float {
        val low = photo[1] - badge - 10f
        val high = wide[1] + max(topInset - wide[1], 0f) + 12f
        val still = if (low >= topInset) low else photo[1] + 12f
        return still + (high - still) * tall
    }
}
