package com.nico.pixelprocam

import com.nico.pixelprocam.CameraChoices.Dim
import com.nico.pixelprocam.CameraChoices.Fps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class CameraChoicesTest {

    private val full = listOf(
        Fps(15, 15), Fps(15, 30), Fps(24, 24), Fps(24, 30), Fps(30, 30), Fps(15, 60), Fps(30, 60), Fps(60, 60)
    )
    private val front30 = listOf(Fps(7, 15), Fps(15, 15), Fps(7, 30), Fps(15, 30), Fps(30, 30))
    private val ns60 = 16_666_666L
    private val ns30 = 33_333_333L

    // ------------------------------------------------------------------ fps

    @Test
    fun `60 fps solo se li reggono sia il sensore sia la risoluzione`() {
        assertEquals(60, CameraChoices.videoFps(full, 60, ns60))
        assertEquals("4K a 30: non si promettono 60", 30, CameraChoices.videoFps(full, 60, ns30))
        assertEquals("frontale da 30", 30, CameraChoices.videoFps(front30, 60, ns60))
        assertEquals("durata non dichiarata: vale il sensore", 60, CameraChoices.videoFps(full, 60, 0L))
        assertEquals("nessun dato: prudenza", 30, CameraChoices.videoFps(emptyList(), 60, 0L))
    }

    @Test
    fun `30 e 24 fps restano quelli scelti`() {
        assertEquals(30, CameraChoices.videoFps(full, 30, ns60))
        assertEquals(24, CameraChoices.videoFps(full, 24, ns30))
        assertEquals("risoluzione che arriva solo a 24", 24, CameraChoices.videoFps(full, 60, 41_666_666L))
    }

    @Test
    fun `dove i 24 fps mancano si registra a 30 e lo si dice`() {
        assertEquals(30, CameraChoices.videoFps(front30, 24, ns30))
        assertEquals("24-30 non basta: la fotocamera starebbe a 30", 30, CameraChoices.videoFps(listOf(Fps(24, 30), Fps(30, 30)), 24, ns30))
        assertEquals("nessun dato: come scelto", 24, CameraChoices.videoFps(emptyList(), 24, 0L))
    }

    @Test
    fun `alcuni telefoni dichiarano 59 al posto di 60`() {
        val odd = listOf(Fps(30, 30), Fps(59, 59))
        assertEquals(60, CameraChoices.videoFps(odd, 60, 16_900_000L))
        assertEquals(Fps(59, 59), CameraChoices.videoRange(odd, 60))
    }

    @Test
    fun `l'intervallo chiesto e' sempre uno di quelli dichiarati`() {
        assertEquals(Fps(60, 60), CameraChoices.videoRange(full, 60))
        assertEquals(Fps(30, 60), CameraChoices.videoRange(listOf(Fps(15, 30), Fps(30, 30), Fps(15, 60), Fps(30, 60)), 60))
        assertNull("mai 60-60 inventato", CameraChoices.videoRange(front30, 60))
        assertNull(CameraChoices.videoRange(emptyList(), 30))
        assertEquals(Fps(15, 30), CameraChoices.nightVideoRange(full, 30))
        assertEquals("senza variabili resta il fisso", Fps(30, 30), CameraChoices.nightVideoRange(listOf(Fps(30, 30)), 30))
        val many = listOf(Fps(15, 30), Fps(30, 30), Fps(15, 60), Fps(30, 60), Fps(60, 60))
        assertEquals("a 60 non si scende fino a 15", Fps(30, 60), CameraChoices.nightVideoRange(many, 60))
    }

    @Test
    fun `con elenchi casuali non esce mai un valore non dichiarato`() {
        val rnd = Random(7)
        repeat(4_000) {
            val ranges = List(rnd.nextInt(7)) {
                val hi = listOf(10, 15, 20, 24, 25, 30, 48, 58, 59, 60, 90, 120)[rnd.nextInt(12)]
                Fps(minOf(hi, 5 + rnd.nextInt(56)), hi)
            }
            for (want in CameraChoices.VIDEO_FPS) {
                CameraChoices.videoRange(ranges, want)?.let {
                    assertTrue("$it non è in $ranges", it in ranges)
                    assertTrue("$it supera $want", it.high <= want)
                }
                CameraChoices.nightVideoRange(ranges, want)?.let { assertTrue(it in ranges) }
                val fps = CameraChoices.videoFps(ranges, want, rnd.nextInt(60_000_000).toLong())
                val held = CameraChoices.VIDEO_FPS.filter { CameraChoices.sensorHolds(ranges, it) }
                // Si sale oltre il valore voluto solo se la fotocamera non ne ha uno più basso
                assertTrue("$fps oltre $want", fps <= maxOf(want, held.minOrNull() ?: 30))
                val certain = CameraChoices.videoFps(ranges, want, 0L)
                if (held.isNotEmpty()) assertNotNull("$certain fps senza intervallo in $ranges", CameraChoices.videoRange(ranges, certain))
            }
        }
    }

    // ------------------------------------------------------------------ dimensione foto

    private fun dims(vararg s: String) = s.map { t -> t.split("x").let { Dim(it[0].toInt(), it[1].toInt()) } }

    @Test
    fun `la foto normale usa la piena risoluzione veloce di ogni telefono`() {
        val pixel = dims("4080x3072", "4000x3000", "4080x2296", "3840x2160", "3264x2448", "1920x1080")
        assertEquals(Dim(4080, 3072), CameraChoices.photoSize(pixel, wide = false))
        assertEquals(Dim(4080, 2296), CameraChoices.photoSize(pixel, wide = true))

        // Qui la misura fissa 4080x3072 faceva scendere a 3264x2448: 8 MP invece di 12,6
        val xiaomi = dims("8192x6144", "4096x3072", "4096x2304", "3840x2160", "3264x2448", "1920x1080")
        assertEquals(Dim(4096, 3072), CameraChoices.photoSize(xiaomi, wide = false))
        assertEquals(Dim(4096, 2304), CameraChoices.photoSize(xiaomi, wide = true))

        val samsung = dims("16320x12240", "8160x6120", "4000x3000", "4000x2252", "2992x2992")
        assertEquals(Dim(4000, 3000), CameraChoices.photoSize(samsung, wide = false))
        assertEquals(Dim(4000, 2252), CameraChoices.photoSize(samsung, wide = true))

        val quad16 = dims("4624x3472", "4624x2600", "4000x3000")
        assertEquals("sensore da 16 MP veri", Dim(4624, 3472), CameraChoices.photoSize(quad16, wide = false))

        val front13 = dims("4208x3120", "3264x2448", "1920x1080")
        assertEquals("frontale da 13 MP", Dim(4208, 3120), CameraChoices.photoSize(front13, wide = false))
    }

    @Test
    fun `casi limite della dimensione foto`() {
        assertNull(CameraChoices.photoSize(emptyList(), false))
        assertNull("nessuna misura 4:3", CameraChoices.photoSize(dims("1920x1080"), false))
        assertEquals("solo 20 e 5 MP: meglio 20", Dim(5184, 3888), CameraChoices.photoSize(dims("5184x3888", "2592x1944"), false))
        assertEquals("telefono piccolo", Dim(2592, 1944), CameraChoices.photoSize(dims("2592x1944", "640x480"), false))
        assertEquals("solo 50 MP", Dim(8160, 6120), CameraChoices.photoSize(dims("8160x6120"), false))
        assertEquals("misure in verticale", Dim(3072, 4096), CameraChoices.photoSize(dims("3072x4096"), false))
    }

    // ------------------------------------------------------------------ esposizione manuale

    private fun manual(iso: Int?, ns: Long?, autoIso: Int = 100, autoNs: Long = 10_000_000L, ev: Float = 0f) =
        CameraChoices.manualExposure(iso, ns, autoIso, autoNs, 50, 3200, 100_000L, 4_000_000_000L, ev)

    @Test
    fun `tutto automatico non tocca niente`() = assertNull(manual(null, null))

    @Test
    fun `scegliendo solo l'ISO il tempo compensa e la luce resta uguale`() {
        val e = manual(iso = 800, ns = null)!!
        assertEquals(800, e.iso)
        assertEquals(1_250_000L, e.ns)
    }

    @Test
    fun `scegliendo solo il tempo compensa l'ISO`() {
        val e = manual(iso = null, ns = 1_000_000L)!!
        assertEquals(1_000_000L, e.ns)
        assertEquals(1000, e.iso)
    }

    @Test
    fun `con tutti e due i valori vince l'utente`() {
        val e = manual(iso = 400, ns = 125_000_000L, ev = 2f)!!
        assertEquals(CameraChoices.Exposure(400, 125_000_000L), e)
    }

    @Test
    fun `il cursore Luce agisce sul valore lasciato su Auto`() {
        val base = manual(iso = 200, ns = null)!!.ns
        assertEquals(base * 2, manual(iso = 200, ns = null, ev = 1f)!!.ns)
        assertEquals(base / 2, manual(iso = 200, ns = null, ev = -1f)!!.ns)
    }

    @Test
    fun `i valori restano sempre nei limiti del sensore e la luce non cambia finche' c'e' spazio`() {
        val rnd = Random(3)
        repeat(20_000) {
            val autoIso = 50 + rnd.nextInt(3000)
            val autoNs = 100_000L + (rnd.nextDouble() * 200_000_000L).toLong()
            val iso = if (rnd.nextBoolean()) 50 + rnd.nextInt(3151) else null
            val ns = if (iso == null || rnd.nextInt(3) == 0) 100_000L + (rnd.nextDouble() * 4e9).toLong() else null
            val e = CameraChoices.manualExposure(iso, ns, autoIso, autoNs, 50, 3200, 100_000L, 4_000_000_000L)!!
            assertTrue(e.iso in 50..3200 && e.ns in 100_000L..4_000_000_000L)
            val inside = e.iso in 60..3190 && e.ns in 200_000L..3_900_000_000L
            if (inside && (iso == null || ns == null)) {
                val before = autoIso.toDouble() * autoNs
                val after = e.iso.toDouble() * e.ns
                assertTrue("luce cambiata: $before -> $after", abs(after / before - 1) < 0.02)
            }
        }
    }

    @Test
    fun `l'attesa di uno scatto copre sempre la posa`() {
        for (ns in listOf(null, 0L, 33_000_000L, 1_000_000_000L, 4_000_000_000L, 16_000_000_000L)) {
            assertTrue(CameraChoices.shotTimeoutMs(ns) > 5_000L + (ns ?: 0L) / 1_000_000L)
        }
    }

    // ------------------------------------------------------------------ zoom della frontale

    @Test
    fun `davanti i due pulsanti inquadrano quello che dicono`() {
        // Limiti veri di alcune frontali: la solita, una con una lente più ampia, una con poco zoom digitale
        for ((least, most) in listOf(1f to 8f, 0.7f to 7f, 1f to 1.5f)) {
            for ((zoom, ratio) in listOf(FrontZoom.PHOTO to 1.26f, FrontZoom.VIDEO to 1.4f)) {
                val wide = zoom.toHardware(zoom.wide, least, most)
                assertEquals("$zoom, primo pulsante: tutto il campo", least, wide, 0.001f)
                assertEquals("$zoom, secondo pulsante", ratio, zoom.toHardware(zoom.second, least, most) / wide, 0.001f)
                for (stop in zoom.stops) {
                    assertEquals("$zoom, andata e ritorno", stop, zoom.toDisplay(zoom.toHardware(stop, least, most), least), 0.001f)
                }
                assertTrue("si apre su uno dei due pulsanti", FrontZoom.START == zoom.wide || FrontZoom.START == zoom.second)
                assertEquals(zoom.wide, zoom.stops.first(), 0f)
                assertEquals(zoom.second, zoom.stops.last(), 0f)
            }
        }
        assertEquals("nei video 1,2x è davvero 1,2", 1.2f, FrontZoom.VIDEO.toHardware(1.2f, 1f, 8f), 0.001f)
        assertEquals("mai oltre i limiti della fotocamera", 1.2f, FrontZoom.VIDEO.toHardware(1.4f, 1f, 1.2f), 0.001f)
    }

    @Test
    fun `davanti con le dita si arriva dove arriva la Fotocamera Pixel`() {
        assertEquals("in Foto 2,9x", 2.9f, FrontZoom.PHOTO.most(1f, 8f), 0.001f)
        assertEquals("nei video 4x", 4f, FrontZoom.VIDEO.most(1f, 8f), 0.001f)
        assertEquals("da 1x a 2,9x ingrandisce davvero di 2,9", 2.9f, FrontZoom.PHOTO.toHardware(2.9f, 1f, 8f) / FrontZoom.PHOTO.toHardware(1f, 1f, 8f), 0.01f)
        for (zoom in FrontZoom.entries) {
            val limit = zoom.most(1f, 3f)
            assertTrue("$zoom: il numero più alto è raggiungibile", zoom.toHardware(limit, 1f, 3f) <= 3.0001f && limit >= zoom.second)
            var before = 0f
            var display = zoom.wide
            while (display <= zoom.close) {
                val hardware = zoom.toHardware(display, 1f, 8f)
                assertTrue("$zoom: cresce sempre ($display)", hardware > before)
                assertEquals("$zoom: andata e ritorno a $display", display, zoom.toDisplay(hardware, 1f), 0.002f)
                before = hardware
                display += 0.05f
            }
        }
    }

    // ------------------------------------------------------------------ modi supportati

    @Test
    fun `si chiedono solo modi dichiarati`() {
        assertEquals(4, CameraChoices.supported(intArrayOf(0, 1, 4), 4, 1))
        assertEquals("fuoco fisso", 0, CameraChoices.supported(intArrayOf(0), 4, 1, 0))
        assertNull(CameraChoices.supported(intArrayOf(1), 5))
        assertNull("elenco assente: non toccare", CameraChoices.supported(null, 1))
        assertNotNull(CameraChoices.supported(intArrayOf(1, 2), 2))
    }

    // ------------------------------------------------------------------ luci artificiali

    @Test
    fun `antisfarfallio secondo il paese in cui si trova il telefono`() {
        val all = intArrayOf(0, 1, 2, 3)
        assertEquals("Italia: 50 Hz", 1, CameraChoices.antiFlicker(all, "it"))
        assertEquals("Stati Uniti: 60 Hz", 2, CameraChoices.antiFlicker(all, "us"))
        assertEquals("Giappone: rete mista, decide il telefono", 3, CameraChoices.antiFlicker(all, "jp"))
        assertEquals("tablet senza rete mobile", 3, CameraChoices.antiFlicker(all, ""))
        assertEquals(3, CameraChoices.antiFlicker(all, null))
        assertEquals("solo automatico", 3, CameraChoices.antiFlicker(intArrayOf(0, 3), "it"))
        assertEquals("niente automatico, paese ignoto: come prima", 1, CameraChoices.antiFlicker(intArrayOf(1, 2), null))
        assertNull(CameraChoices.antiFlicker(null, "it"))
        assertNull(CameraChoices.antiFlicker(intArrayOf(0), "it"))
    }
}

/** Il mirino in Foto: prima di tutto fluido. */
class ViewfinderRateTest {

    private fun fps(vararg r: Pair<Int, Int>) = r.map { CameraChoices.Fps(it.first, it.second) }
    private val pixel = fps(15 to 15, 24 to 24, 15 to 30, 24 to 30, 30 to 30, 15 to 60, 60 to 60)

    @org.junit.Test
    fun `tra le misure del mirino vince quella che arriva a 60`() {
        val slow = 33_333_333L
        val quick = 16_666_666L
        fun d(w: Int, h: Int) = CameraChoices.Dim(w, h)
        val offered = listOf(d(4080, 3064) to slow, d(1920, 1440) to quick, d(1600, 1200) to quick, d(1440, 1080) to slow, d(1280, 960) to quick, d(1920, 1080) to quick, d(1024, 768) to quick)
        org.junit.Assert.assertEquals(d(1600, 1200), CameraChoices.previewSize(offered, wide = false))
        org.junit.Assert.assertEquals(d(1920, 1080), CameraChoices.previewSize(offered, wide = true))
        val none = offered.filter { it.first.ratio > 1.5f || it.second == slow }
        org.junit.Assert.assertEquals("nessuna ci arriva", d(1440, 1080), CameraChoices.previewSize(none, wide = false))
        org.junit.Assert.assertEquals("non lo dice", d(1440, 1080), CameraChoices.previewSize(listOf(d(1440, 1080) to 0L, d(1280, 960) to quick), wide = false))
        org.junit.Assert.assertEquals(d(1440, 1080), CameraChoices.previewSize(emptyList(), wide = false))
    }

    @org.junit.Test
    fun `in casa 60 con poca luce 30 al buio non meno di 24`() {
        fun range(reaches: Boolean, dim: Boolean = false, dark: Boolean = false, all: List<CameraChoices.Fps> = pixel) =
            CameraChoices.photoRange(all, reaches, dim, dark)?.let { it.low to it.high }
        org.junit.Assert.assertEquals(60 to 60, range(true))
        org.junit.Assert.assertEquals(30 to 30, range(false))
        org.junit.Assert.assertEquals(30 to 30, range(true, dim = true))
        org.junit.Assert.assertEquals(24 to 30, range(true, dim = true, dark = true))
        org.junit.Assert.assertEquals("un telefono che offre poco", 15 to 30, range(true, all = fps(15 to 30)))
        org.junit.Assert.assertNull(range(true, all = emptyList()))
    }
}

/** Ogni modalità ricorda le sue scelte, dietro e davanti. */
class ModeChoicesTest {

    private val torch = 3

    @org.junit.Test
    fun `ogni sezione ha le sue e si ritrovano riaprendo l'app`() {
        val a = ModeChoices()
        a[ModeChoices.section(false, false, "STANDARD")] = ModeChoices.Choice(flash = 1, timer = 0, wide = true)
        a[ModeChoices.section(false, false, "PORTRAIT")] = ModeChoices.Choice(flash = 2, timer = 10, wide = false)
        a[ModeChoices.section(true, false, "PORTRAIT")] = ModeChoices.Choice(flash = 0, timer = 3, wide = false)
        a[ModeChoices.section(false, true, "STANDARD")] = ModeChoices.Choice(flash = torch, uhd = false, fps = 24, hdr = true, macro = 2)
        val b = ModeChoices().also { it.restore(a.save(torch)) }
        org.junit.Assert.assertEquals(ModeChoices.Choice(flash = 1, wide = true), b["dietro foto STANDARD"])
        org.junit.Assert.assertEquals(10, b["dietro foto PORTRAIT"]?.timer)
        org.junit.Assert.assertEquals(3, b["davanti foto PORTRAIT"]?.timer)
        val video = b["dietro video STANDARD"]!!
        org.junit.Assert.assertEquals("la torcia non si riaccende da sola", 0, video.flash)
        org.junit.Assert.assertEquals("la macro torna automatica", 1, video.macro)
        org.junit.Assert.assertEquals(ModeChoices.Choice(uhd = false, fps = 24, hdr = true), video)
        org.junit.Assert.assertNull(b["davanti video NIGHT"])
    }

    @org.junit.Test
    fun `stabilizzazione e fuoco della Notturna restano, e ciò che era salvato prima vale ancora`() {
        val a = ModeChoices()
        a["dietro video STANDARD"] = ModeChoices.Choice(steady = false)
        a["dietro foto NIGHT"] = ModeChoices.Choice(far = true)
        val b = ModeChoices().also { it.restore(a.save(torch)) }
        org.junit.Assert.assertEquals(ModeChoices.Choice(steady = false), b["dietro video STANDARD"])
        org.junit.Assert.assertEquals(ModeChoices.Choice(far = true), b["dietro foto NIGHT"])
        val old = ModeChoices().also { it.restore("dietro foto NIGHT;0;10;1;1;60;0") }
        org.junit.Assert.assertEquals(ModeChoices.Choice(timer = 10, wide = true), old["dietro foto NIGHT"])
    }

    @org.junit.Test
    fun `un testo rovinato non fa danni`() {
        val b = ModeChoices()
        b.restore("x|dietro foto STANDARD;1;zz;0;1;60;0|;;;|davanti foto NIGHT;0;5;1;1;30;0|dietro video NIGHT;-4;0;0;1;30;0")
        org.junit.Assert.assertNull(b["dietro foto STANDARD"])
        org.junit.Assert.assertNull(b["dietro video NIGHT"])
        org.junit.Assert.assertEquals(ModeChoices.Choice(timer = 5, wide = true, fps = 30), b["davanti foto NIGHT"])
    }
}
