package com.nico.pixelprocam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Le scelte che dipendono da ciò che la fotocamera dichiara di saper fare: fps, dimensione della foto, esposizione
 * manuale. Niente classi Android, così ogni regola si prova con un test (vedi CameraChoicesTest).
 */
object CameraChoices {

    /** Intervallo di fotogrammi al secondo, come lo dichiara la fotocamera. */
    data class Fps(val low: Int, val high: Int)

    data class Dim(val w: Int, val h: Int) {
        val area: Long get() = w.toLong() * h
        val megapixels: Double get() = area / 1_000_000.0
        val ratio: Float get() = maxOf(w, h).toFloat() / minOf(w, h).coerceAtLeast(1)
    }

    data class Exposure(val iso: Int, val ns: Long)

    /** Frequenze offerte dall'app nei video. */
    val VIDEO_FPS = listOf(24, 30, 60)

    // ---------------------------------------------------------------------------------------------- fps

    /** True se uno stream con questo tempo minimo tra due fotogrammi regge [fps]. 0 = non dichiarato, si presume sì. */
    fun streamReaches(minFrameNs: Long, fps: Int): Boolean =
        minFrameNs <= 0L || minFrameNs <= 1_050_000_000L / fps

    /**
     * True se la fotocamera può restare ferma a [fps]: ci vuole un intervallo dichiarato che finisca proprio lì. Alcuni
     * telefoni scrivono 58 o 59 al posto di 60.
     */
    fun sensorHolds(ranges: Collection<Fps>, fps: Int): Boolean = ranges.any { it.high in (fps - fps / 30)..fps }

    /**
     * La frequenza video più vicina a quella voluta che sensore e risoluzione reggono davvero insieme.
     * Meglio 30 fps veri che 60 promessi: una richiesta impossibile su alcuni telefoni lascia il mirino nero. Per lo stesso
     * motivo i 24 fps, dove mancano, diventano 30.
     */
    fun videoFps(ranges: Collection<Fps>, want: Int, minFrameNs: Long): Int {
        val possible = VIDEO_FPS.filter { sensorHolds(ranges, it) && streamReaches(minFrameNs, it) }
        return possible.filter { it <= want }.maxOrNull() ?: possible.minOrNull() ?: minOf(want, 30)
    }

    /**
     * L'intervallo da chiedere per un video a [fps]: sempre uno di quelli dichiarati, il più stretto possibile.
     * Null = nessuno adatto, si lascia decidere al telefono.
     */
    fun videoRange(ranges: Collection<Fps>, fps: Int): Fps? =
        ranges.firstOrNull { it.low == fps && it.high == fps }
            ?: ranges.filter { it.high == fps }.maxByOrNull { it.low }
            ?: ranges.filter { it.high in (fps - fps / 30)..fps }.maxByOrNull { it.low }

    /** Per il video notturno: tetto a [cap] ma libertà di rallentare, così entra più luce. Chi chiede 60 non scende sotto 24. */
    fun nightVideoRange(ranges: Collection<Fps>, cap: Int): Fps? =
        ranges.filter { it.high == cap && it.low < cap && (cap <= 30 || it.low >= 24) }.minByOrNull { it.low } ?: videoRange(ranges, cap)

    // ---------------------------------------------------------------------------------------------- foto

    /**
     * Dimensione della foto normale: la più grande nel formato chiesto, fino a [maxMp].
     *
     * I 48/50/200 MP hanno un percorso a parte, quindi qui si resta sulla risoluzione "piena veloce" del sensore, che
     * cambia da telefono a telefono: 4080x3072 sui Pixel, 4096x3072 su molti Xiaomi e OnePlus, 4000x3000 sui Samsung.
     * Se entro il limite c'è solo qualcosa di molto piccolo si accetta la prima misura più grande.
     */
    fun photoSize(sizes: Collection<Dim>, wide: Boolean, maxMp: Double = 17.0): Dim? {
        val wanted = if (wide) 16f / 9f else 4f / 3f
        val shaped = sizes.filter { abs(it.ratio - wanted) < 0.045f }
        if (shaped.isEmpty()) return null
        val best = shaped.filter { it.megapixels <= maxMp }.maxByOrNull { it.area }
        val enough = if (wide) 6.0 else 8.0
        if (best != null && best.megapixels >= enough) return best
        val above = shaped.filter { it.megapixels > maxMp && it.megapixels <= 26.0 }.minByOrNull { it.area }
        return above ?: best ?: shaped.minByOrNull { it.area }
    }

    // ---------------------------------------------------------------------------------------------- esposizione

    /**
     * Esposizione completa quando l'utente sceglie a mano ISO, tempo o tutti e due. Null = tutto automatico.
     *
     * Con uno solo dei due valori manuale, l'altro si calcola in modo che la foto resti luminosa come la vedeva
     * l'automatismo ([autoIso] e [autoNs]): "ISO 800, Tempo Auto" cambia la grana, non la luce. Lo stesso calcolo vale
     * per mirino, foto, RAW e 50 MP: quello che si vede è quello che si salva.
     */
    fun manualExposure(
        iso: Int?,
        ns: Long?,
        autoIso: Int,
        autoNs: Long,
        isoLow: Int,
        isoHigh: Int,
        nsLow: Long,
        nsHigh: Long,
        evStops: Float = 0f
    ): Exposure? {
        if (iso == null && ns == null) return null
        val light = autoIso.coerceAtLeast(1).toDouble() * autoNs.coerceAtLeast(1L).toDouble() *
            2.0.pow(evStops.coerceIn(-6f, 6f).toDouble())
        val finalIso = (iso ?: (light / ns!!.coerceAtLeast(1L)).coerceIn(1.0, 1e7).roundToInt())
            .coerceIn(isoLow, maxOf(isoLow, isoHigh))
        val finalNs = (ns ?: (light / finalIso.coerceAtLeast(1)).coerceIn(1.0, 1e12).roundToLong())
            .coerceIn(nsLow, maxOf(nsLow, nsHigh))
        return Exposure(finalIso, finalNs)
    }

    /** Quanto aspettare al massimo uno scatto singolo: la posa, più il tempo di lettura ed elaborazione. */
    fun shotTimeoutMs(exposureNs: Long?): Long = 6_000L + 2L * ((exposureNs ?: 0L) / 1_000_000L)

    // ---------------------------------------------------------------------------------------------- luci artificiali

    private const val FLICKER_50HZ = 1
    private const val FLICKER_60HZ = 2
    private const val FLICKER_AUTO = 3

    /** Paesi con la rete elettrica a 60 Hz. In Giappone è mista, quindi decide il telefono. */
    private val GRID_60HZ = setOf(
        "US", "CA", "MX", "GT", "BZ", "HN", "SV", "NI", "CR", "PA", "CU", "DO", "HT", "PR", "VI", "BS", "KY", "TT", "AW",
        "CO", "VE", "EC", "PE", "BR", "GY", "SR", "KR", "TW", "PH", "SA", "GU", "AS", "MP", "FM", "MH", "PW", "LR"
    )

    /**
     * Modo antisfarfallio adatto alle luci del paese in cui si trova il telefono (codice della rete mobile, es. "it").
     * Con quello sbagliato nei video al chiuso scorrono bande scure. Paese sconosciuto = automatico.
     */
    fun antiFlicker(available: IntArray?, networkCountry: String?): Int? {
        val country = networkCountry.orEmpty().uppercase(Locale.ROOT)
        val wanted = when {
            country.length != 2 || country == "JP" -> FLICKER_AUTO
            country in GRID_60HZ -> FLICKER_60HZ
            else -> FLICKER_50HZ
        }
        return supported(available, wanted, FLICKER_AUTO, FLICKER_50HZ)
    }

    /** [wanted] se la fotocamera lo dichiara, altrimenti il primo dei ripieghi che c'è. Null = non toccare niente. */
    fun supported(available: IntArray?, vararg wanted: Int): Int? =
        if (available == null) null else wanted.firstOrNull { it in available }
}
