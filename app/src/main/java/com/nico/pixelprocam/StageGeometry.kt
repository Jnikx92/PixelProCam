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
    bottomInset: Float,
    /** Da qui in giù il dito che striscia in su è del telefono: torna alla schermata principale. */
    gestureInset: Float = 0f
) {
    /** Sugli schermi bassi le distanze tra le righe si stringono, i tasti no. */
    private val tight = (height / 916f).coerceIn(0.76f, 1f)

    /** L'ultima riga di tasti sta appena sopra la zona dei gesti del telefono: tanto spazio sotto quanto ce n'è tra l'immagine e le modalità. */
    private val floor = height - max(max(bottomInset, gestureInset) + UNDER * tight, 2f * UNDER * tight)

    val margin = MARGIN
    val middle = width / 2f

    /** Fin qui, dall'alto, c'è il foro della fotocamera frontale, allineato con l'ora: niente scritte e niente tasti. */
    val hole: Float get() = topInset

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

    /** Quanto si allunga Zoom+ mentre lo si tiene premuto: fin dove cominciano le righe vicine. */
    val zoomTall = min(92f, 2f * (58f * tight - 3f))
    private val bottom169 = shutterY - shutter / 2f - 12f * tight

    /** Bordi del mirino: sinistro, alto, destro, basso. */
    val photo: FloatArray
    val wide: FloatArray

    init {
        val full = width - margin * 2f
        val roof = max(topInset, margin)
        var w = full
        var h = w * 4f / 3f
        // In una finestra bassissima (schermo diviso 30 e 70) sopra i tasti non resta niente: l'immagine va sotto l'ora, ma c'è sempre
        val room = max(LEAST, bottom43 - roof)
        if (h > room) { h = room; w = h * 3f / 4f }
        photo = floatArrayOf(middle - w / 2f, bottom43 - h, middle + w / 2f, bottom43)

        val space = max(LEAST, bottom169 - margin)
        h = full * 16f / 9f
        wide = when {
            // Fino a un filo di differenza si riempie tutto: meglio due righe di pixel in meno che una striscia nera
            h in space * 0.94f..space * 1.04f -> floatArrayOf(margin, margin, margin + full, bottom169)
            h < space -> floatArrayOf(margin, bottom169 - h, margin + full, bottom169)
            else -> { val s = space * 9f / 16f; floatArrayOf(middle - s / 2f, bottom169 - space, middle + s / 2f, bottom169) }
        }
    }

    /** Quanto è alta l'immagine nel formato in cui è più bassa: le righe delle impostazioni devono starci tutte. */
    val lowFrame = min(photo[3] - photo[1], wide[3] - wide[1])

    /** Barra dello zoom: sempre alla stessa altezza rispetto ai tasti, così cambiando formato non si muove. */
    val bar = 48f
    val barTop = photo[3] - 58f

    /**
     * Il centro della riga con i nomi degli stili. In 4:3 sta al posto delle modalità, sul nero. In 16:9 e nei video sta dentro il
     * vetro, a metà tra la barra dello zoom e il suo bordo basso, senza toccarli. [low]: da 0 a 1, quanto è già sceso il fondo dell'immagine.
     */
    fun namesY(low: Float): Float {
        val inside = (barTop - LIFT + bar + wide[3] - INSET) / 2f
        return slotY + (inside - slotY) * low.coerceIn(0f, 1f)
    }

    /**
     * Il mirino a metà di un cambiamento. [tall] va da 0 (4:3) a 1 (16:9) per il bordo alto, [low] lo stesso per quello
     * basso. Passano un po' 0 e 1: è il rimbalzo della molla.
     */
    fun viewfinder(tall: Float, low: Float, out: FloatArray) {
        for (i in 0..3) out[i] = photo[i] + (wide[i] - photo[i]) * (if (i == 3) low else tall)
        out[1] = max(0f, out[1])
        out[3] = max(out[1] + LEAST / 2f, min(max(out[3], out[1] + 120f), shutterY - shutter / 2f))
    }

    /** Altezza a cui stanno le targhette: sotto l'ora e il foro della fotocamera in 16:9, appena sopra l'immagine in 4:3. */
    val badge = 28f
    fun badgeTop(tall: Float): Float {
        val low = photo[1] - badge - 10f
        val high = wide[1] + max(topInset - wide[1], 0f) + 12f
        val still = if (low >= topInset) low else photo[1] + 12f
        return still + (high - still) * tall
    }

    /** Vero se le targhette stanno sull'immagine, e non sopra: sempre in 16:9 e nei video, in 4:3 solo dove in alto non c'è posto. */
    fun badgeOver(tall: Boolean): Boolean = badgeTop(if (tall) 1f else 0f) >= (if (tall) wide[1] else photo[1])

    companion object {
        /** Con gli stili aperti: quanto si alza la barra dello zoom, e quanto il vetro sta dentro l'immagine. */
        const val LIFT = 10f
        const val INSET = 12f
        /** L'immagine non è mai più bassa di così, nemmeno in una finestra minuscola. */
        const val LEAST = 48f
        /** Tra l'ultima riga di tasti e la zona dei gesti. */
        const val UNDER = 14f
        /** Tra l'immagine e i lati dello schermo. */
        const val MARGIN = 8f
    }
}

/**
 * La forma del vetro delle impostazioni, in dp. Vive dentro la cornice dell'immagine: stessi lati, stesso fondo, stessi
 * angoli, in 4:3, in 16:9 e mentre si passa dall'una all'altra; così non passa mai né sopra né sotto ai tasti. Un numero
 * solo, "aperto", dice a che punto è: a 0 è la barra dello zoom, che da lì si allarga fino ai lati e sale; chiudendosi torna lei.
 */
class SheetShape {
    var left = 0f
        private set
    var top = 0f
        private set
    var right = 0f
        private set
    var bottom = 0f
        private set
    var corner = 0f
        private set

    /**
     * [frame] sono i bordi dell'immagine in questo momento, [bar] quelli della barra dello zoom (sinistro, alto, destro, basso); [rise]
     * quanto è alto il vetro quando è aperto del tutto.
     */
    fun at(open: Float, rise: Float, frame: FloatArray, bar: FloatArray) {
        val o = max(0f, open)
        val side = ease(o, 0f, 0.5f)
        left = bar[0] + (frame[0] - bar[0]) * side
        right = bar[2] + (frame[2] - bar[2]) * side
        // Il rimbalzo della molla non lo fa mai uscire dalla cornice
        top = max(frame[1], bar[1] + (frame[3] - rise - bar[1]) * o)
        // In una finestra minuscola la barra è più alta dell'immagine: il vetro c'è comunque
        bottom = max(top + 1f, bar[3] + (frame[3] - bar[3]) * ease(o, 0f, 0.42f))
        val round = (bar[3] - bar[1]) / 2f
        corner = min(round + (CORNER - round) * side, min(right - left, bottom - top) / 2f)
    }

    /** Di quanto sale il bordo alto aprendosi: il dito che lo tira lo tiene sempre sotto di sé. */
    fun travel(rise: Float, frame: FloatArray, bar: FloatArray): Float = bar[1] - (frame[3] - rise)

    private fun ease(value: Float, from: Float, to: Float): Float {
        val x = ((value - from) / (to - from)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    companion object {
        /** Gli stessi angoli dell'immagine. */
        const val CORNER = 40f

        /** Dentro il vetro: riga, spazio in cima con la maniglia, tasti in fondo e il loro margine. */
        const val ROW = 46f
        const val HEAD = 20f
        const val KEYS = 46f
        const val EDGE = 9f

        /** Altezza del vetro con [rows] righe alte [row]. Con la virgola mentre se ne aggiunge o se ne toglie una. */
        fun listTall(rows: Float, row: Float): Float = HEAD + rows * row + 6f + KEYS + EDGE

        /** La pagina "Altro": intestazione, righe (la più alta e la più bassa), quanto sono più basse le ultime, versione dell'app. */
        const val BAR = 46f
        const val PAGE_ROW = 66f
        const val PAGE_LEAST = 44f
        const val PAGE_LESS = 5f
        const val ABOUT = 26f
        /** Quanto resta almeno sotto l'ultima riga. */
        const val PAGE_END = 10f

        /** Quanto è alta una riga di "Altro" se in [tall] dp ci stanno [switches] interruttori e, sotto, [last] righe più basse. */
        fun pageRow(tall: Float, switches: Int, last: Int): Float =
            ((tall - HEAD - BAR - ABOUT - PAGE_END + last * PAGE_LESS) / (switches + last)).coerceIn(PAGE_LEAST, PAGE_ROW)

        /** Lo spazio che avanza quando le righe sono già alte abbastanza si divide in due: questo va sopra l'intestazione, altrettanto resta sotto. */
        fun pageAir(tall: Float, switches: Int, last: Int): Float =
            max(0f, (tall - PAGE_END - pageTall(pageRow(tall, switches, last), switches, last)) / 2f)

        /** Quanto è alta tutta la pagina, con le righe alte [row]. */
        fun pageTall(row: Float, switches: Int, last: Int): Float = HEAD + BAR + switches * row + last * (row - PAGE_LESS) + ABOUT
    }
}
