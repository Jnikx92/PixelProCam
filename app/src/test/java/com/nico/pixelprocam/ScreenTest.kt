package com.nico.pixelprocam

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schermata, barra dello zoom e stili: la parte che non ha bisogno di un telefono. */
class ScreenTest {

    // larghezza, altezza, spazio in alto, spazio in basso, fascia dei gesti (dp). Il secondo è il Pixel 11 Pro XL di Nico
    private val screens = listOf(
        floatArrayOf(412f, 916f, 46f, 24f, 32f), floatArrayOf(443.1f, 986.3f, 52f, 24f, 32f), floatArrayOf(448f, 998f, 52f, 24f, 32f),
        floatArrayOf(411f, 891f, 24f, 48f, 48f), floatArrayOf(393f, 851f, 40f, 24f, 32f), floatArrayOf(360f, 800f, 32f, 16f, 32f),
        floatArrayOf(360f, 640f, 24f, 48f, 48f), floatArrayOf(384f, 832f, 30f, 0f, 0f), floatArrayOf(600f, 960f, 24f, 24f, 32f)
    )

    private fun stage(s: FloatArray) = StageGeometry(s[0], s[1], s[2], s[3], s[4])

    @Test
    fun `anche in una finestra minuscola l'immagine ha una larghezza e un'altezza`() {
        val rnd = java.util.Random(7)
        val now = FloatArray(4)
        val sheet = SheetShape()
        repeat(60_000) {
            val w = 180f + rnd.nextFloat() * 1300f
            val h = 180f + rnd.nextFloat() * 1300f
            val g = StageGeometry(w, h, rnd.nextFloat() * 60f, rnd.nextFloat() * 48f, rnd.nextFloat() * 48f)
            val name = "finestra $w x $h"
            for (box in listOf(g.photo, g.wide)) {
                assertTrue("$name: larghezza ${box[2] - box[0]}", box[2] - box[0] > 20f)
                assertTrue("$name: altezza ${box[3] - box[1]}", box[3] - box[1] > 20f)
            }
            // Anche a metà di un cambio di formato, rimbalzo compreso
            g.viewfinder(-0.06f + rnd.nextFloat() * 1.12f, -0.06f + rnd.nextFloat() * 1.12f, now)
            assertTrue("$name: ${now.joinToString()}", now.all { it.isFinite() } && now[2] - now[0] > 10f && now[3] - now[1] > 10f)
            sheet.at(rnd.nextFloat() * 1.1f, 60f + rnd.nextFloat() * 700f, now, BarShape(w, 5, 5f, true).let { floatArrayOf(it.left(0f), g.barTop, it.right(0f), g.barTop + g.bar) })
            assertTrue("$name: vetro", sheet.right > sheet.left && sheet.bottom > sheet.top && sheet.corner >= 0f)
        }
    }

    @Test
    fun `su ogni schermo l'immagine sta sopra i tasti e i tasti non si toccano`() {
        for (s in screens) {
            val g = stage(s)
            val name = "schermo ${s[0].toInt()}x${s[1].toInt()}"
            for (box in listOf(g.photo, g.wide)) {
                assertTrue("$name: immagine dentro lo schermo", box[0] >= 0f && box[1] >= 0f && box[2] <= s[0] && box[3] > box[1])
                assertTrue("$name: immagine sopra lo scatto", box[3] <= g.shutterY - g.shutter / 2f)
            }
            assertTrue("$name: in 4:3 l'immagine finisce sopra le modalità", g.photo[3] <= g.slotY - g.slotRow / 2f)
            assertEquals("$name: proporzioni 4:3", 4f / 3f, (g.photo[3] - g.photo[1]) / (g.photo[2] - g.photo[0]), 0.01f)
            assertEquals("$name: proporzioni 16:9", 16f / 9f, (g.wide[3] - g.wide[1]) / (g.wide[2] - g.wide[0]), 0.11f)
            assertTrue("$name: lo scatto sta sopra l'ultima riga", g.shutterY + g.shutter / 2f <= g.lowTop + 1f)
            assertTrue("$name: l'ultima riga sta sopra la barra di navigazione", g.lowTop + g.lowRow <= s[1] - s[3])
            val row = listOf(g.sideX[0] to g.round, g.sideX[1] to g.round, g.middle to g.shutter, g.sideX[2] to g.round, g.sideX[3] to g.round)
            for (i in 1 until row.size) {
                val space = row[i].first - row[i].second / 2f - (row[i - 1].first + row[i - 1].second / 2f)
                assertTrue("$name: tasti accanto allo scatto troppo vicini ($space)", space >= 4f)
            }
            assertTrue("$name: primo e ultimo tasto dentro lo schermo", g.sideX[0] - g.round / 2f >= 4f && g.sideX[3] + g.round / 2f <= s[0] - 4f)
        }
    }

    @Test
    fun `da 4-3 a 16-9 l'immagine cresce soprattutto verso l'alto`() {
        val out = FloatArray(4)
        for (s in screens.filter { it[1] / it[0] > 2f }) {
            val g = stage(s)
            val up = g.photo[1] - g.wide[1]
            val down = g.wide[3] - g.photo[3]
            assertTrue("in alto $up, in basso $down", up > 0f && (up > down * 0.98f || s[1] < 910f))
            // A metà strada, rimbalzo della molla compreso, non si esce mai dallo schermo e non si copre lo scatto
            for (step in 0..24) {
                val t = -0.05f + step * 0.0475f
                g.viewfinder(t, t * 0.9f, out)
                assertTrue(out[1] >= 0f && out[3] <= g.shutterY - g.shutter / 2f && out[3] - out[1] > 100f)
            }
        }
    }

    /** Sotto Foto e Video non c'è più niente: l'ultima riga scende, ma resta fuori dalla fascia dove lo striscio in su torna alla schermata principale. */
    @Test
    fun `l'ultima riga sta appena sopra la zona dei gesti`() {
        for (s in screens) {
            val g = stage(s)
            val name = "schermo ${s[0].toInt()}x${s[1].toInt()}"
            val under = s[1] - max(s[3], s[4]) - (g.lowTop + g.lowRow)
            assertTrue("$name: l'ultima riga finisce nella zona dei gesti ($under)", under >= 10f)
            assertTrue("$name: sotto l'ultima riga avanza troppo spazio ($under)", under <= 30f)
            // Zoom+ premuto si allunga, ma non arriva mai alle righe vicine
            val half = g.zoomTall / 2f
            assertTrue("$name: Zoom+ non riesce ad allungarsi (${g.zoomTall})", g.zoomTall >= g.round + 24f)
            assertTrue("$name: Zoom+ allungato copre le modalità", g.shutterY - half >= g.slotY + g.slotRow / 2f - 1f)
            assertTrue("$name: Zoom+ allungato copre l'ultima riga", g.shutterY + half <= g.lowTop + 0.01f)
        }
    }

    /** La barra dello zoom e la mano, su ogni schermo e a ogni zoom: mai una sull'altra, mai fuori dall'immagine. */
    @Test
    fun `la barra dello zoom non arriva mai alla mano`() {
        val scales = listOf(
            ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f, 10f), 120f), ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f, 10f), 30f),
            ZoomScale(floatArrayOf(1f, 2f, 5f, 10f), 30f), ZoomScale(floatArrayOf(1f, 2f), 20f), ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f), 20f)
        )
        for (wide in listOf(320f, 360f, 384f, 393f, 411.43f, 412f, 448f, 600f, 840f)) for (scale in scales) for (hand in listOf(true, false)) {
            val b = BarShape(wide, scale.stops.size, scale.length, hand)
            val name = "schermo largo $wide, ${scale.stops.size} numeri, mano $hand"
            val left = b.handX - BarShape.HAND / 2f
            var before = Float.NaN
            var zoom = scale.first
            while (zoom <= scale.last * 1.0001f) {
                val p = scale.positionOf(min(zoom, scale.last))
                assertTrue("$name: a ${zoom}x la barra esce a sinistra (${b.left(p)})", b.left(p) >= StageGeometry.MARGIN + 5.9f)
                assertTrue("$name: a ${zoom}x la barra esce a destra (${b.right(p)})", b.right(p) <= wide - StageGeometry.MARGIN - 5.9f)
                if (hand) assertTrue("$name: a ${zoom}x la barra tocca la mano (${left - b.right(p)})", left - b.right(p) >= (if (wide < 340f) 0f else 4f))
                val pill = b.zero(p) + p * b.step
                assertTrue("$name: la pillola esce dalla barra", pill + 26f <= b.right(p) + 0.01f && pill - 26f >= b.left(p) - 0.01f)
                // Ingrandendo la pillola non torna mai indietro, se non di un niente
                if (!before.isNaN()) assertTrue("$name: la pillola torna indietro a ${zoom}x", pill >= before - 0.35f)
                before = pill
                zoom *= 1.01f
            }
            if (hand) assertTrue("$name: la mano esce dall'immagine", b.handX + BarShape.HAND / 2f <= wide - StageGeometry.MARGIN - 5.9f)
            val calm = (b.left(0f) + b.right(0f)) / 2f
            assertEquals("$name: fino all'ultimo numero la barra sta in mezzo", wide / 2f, calm, 0.01f)
            val most = scale.length
            val end = if (hand) b.handX + BarShape.HAND / 2f else b.right(most)
            assertEquals("$name: allungata, barra e mano stanno in mezzo", wide / 2f, (b.left(most) + end) / 2f, 0.01f)
        }
        // Sul Pixel 11 Pro XL i numeri restano alla distanza di sempre, e accanto alla mano c'è lo spazio giusto
        val pixel = BarShape(411.43f, 5, 5f, true)
        assertEquals(BarShape.STEP, pixel.step, 0f)
        assertEquals(8f, pixel.handX - 22f - pixel.right(5f), 0.01f)
        assertEquals(9f, pixel.handX - 22f - pixel.right(4f), 0.01f)
    }

    /** Il dito sulla barra: da fermo o dopo averla già fatta scorrere, lo zoom parte da dov'è e non salta. */
    @Test
    fun `trascinando la barra lo zoom non salta`() {
        val scale = ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f, 10f), 120f)
        val b = BarShape(411.43f, 5, 5f, true)
        for (zoom in listOf(0.5f, 1f, 3f, 10f, 15f, 40f, 120f)) {
            val from = scale.positionOf(zoom)
            val lent = b.slid(from)
            val pill = b.zero(from) + from * b.step
            assertEquals("a ${zoom}x il dito sulla pillola trova lo zoom che c'è", from, b.positionAt(pill, lent), 1e-3f)
            // Verso sinistra si torna fino a 0,5x, senza scatti
            var gone = 0f
            var before = from
            var x = pill
            while (x > 20f) {
                x -= 1f
                gone = max(gone, abs(x - pill) / b.step)
                val p = b.positionAt(x, lent * max(0f, 1f - gone / BarShape.CATCH)).coerceIn(0f, 5f)
                assertTrue("a $x torna indietro o salta (${before - p})", before - p in -1e-4f..0.05f)
                before = p
            }
            assertEquals("si arriva a 0,5x", 0f, before, 1e-4f)
            // Verso destra si arriva in fondo prima che finisca lo schermo
            gone = 0f
            x = pill
            while (x < 400f) {
                x += 1f
                gone = max(gone, abs(x - pill) / b.step)
                before = b.positionAt(x, lent * max(0f, 1f - gone / BarShape.CATCH)).coerceIn(0f, 5f)
            }
            assertEquals("si arriva a 120x", 5f, before, 1e-4f)
        }
    }

    /** Il vetro delle impostazioni combacia con l'immagine in ogni formato, anche mentre lo si apre o si cambia formato. */
    @Test
    fun `il vetro delle impostazioni sta dentro la cornice dell'immagine`() {
        val frame = FloatArray(4)
        val shape = SheetShape()
        for (s in screens) {
            val g = stage(s)
            val cap = BarShape(s[0], 5, 5f, true)
            val bar = floatArrayOf(cap.left(0f), g.barTop, cap.right(0f), g.barTop + g.bar)
            for (format in listOf(0f, 0.37f, 0.8f, 1f)) for (rows in 1..6) {
                g.viewfinder(format, format, frame)
                val name = "schermo ${s[0].toInt()}x${s[1].toInt()}, formato $format, $rows righe"
                val all = frame[3] - frame[1]
                val row = ((g.lowFrame - SheetShape.listTall(0f, 0f)) / rows).coerceIn(34f, SheetShape.ROW)
                val rise = min(all, SheetShape.listTall(rows.toFloat(), row))
                assertEquals("$name: le righe non ci stanno tutte", SheetShape.listTall(rows.toFloat(), row), rise, 0.01f)

                shape.at(1f, rise, frame, bar)
                assertEquals("$name: lato sinistro", frame[0], shape.left, 0.01f)
                assertEquals("$name: lato destro", frame[2], shape.right, 0.01f)
                assertEquals("$name: fondo", frame[3], shape.bottom, 0.01f)
                assertEquals("$name: angoli", SheetShape.CORNER, shape.corner, 0.01f)
                // La pagina Altro prende tutta l'immagine, precisa
                shape.at(1f, all, frame, bar)
                assertEquals("$name: Altro, bordo alto", frame[1], shape.top, 0.01f)

                // Chiuso è la barra dello zoom, precisa
                shape.at(0f, rise, frame, bar)
                assertEquals("$name: nasce dalla barra, a sinistra", bar[0], shape.left, 0.01f)
                assertEquals("$name: nasce dalla barra, in alto", bar[1], shape.top, 0.01f)
                assertEquals("$name: nasce dalla barra, a destra", bar[2], shape.right, 0.01f)
                assertEquals("$name: nasce dalla barra, in basso", bar[3], shape.bottom, 0.01f)
                assertEquals("$name: angoli della barra", g.bar / 2f, shape.corner, 0.01f)
                val climbs = frame[3] - rise <= bar[1]
                var before = floatArrayOf(Float.NaN, 0f, 0f, 0f)
                for (k in 0..220) {
                    shape.at(k / 200f, rise, frame, bar)
                    val now = floatArrayOf(shape.left, shape.top, shape.right, shape.bottom)
                    assertTrue("$name: esce dall'immagine a ${k / 200f}", now[0] >= frame[0] - 0.01f && now[2] <= frame[2] + 0.01f && now[1] >= frame[1] - 0.01f && now[3] <= frame[3] + 0.01f)
                    assertTrue("$name: angoli troppo grandi a ${k / 200f}", shape.corner <= min(now[2] - now[0], now[3] - now[1]) / 2f + 0.01f)
                    assertTrue("$name: si schiaccia a ${k / 200f}", now[3] - now[1] > 40f)
                    if (!before[0].isNaN()) for (i in 0..3) assertTrue("$name: scatto di ${now[i] - before[i]} a ${k / 200f}", abs(now[i] - before[i]) < 6f)
                    if (!before[0].isNaN() && climbs) assertTrue("$name: il bordo alto torna indietro", now[1] <= before[1] + 0.001f)
                    before = now
                }
            }
        }
    }

    /** I nomi degli stili: in 4:3 sotto l'immagine; in 16:9 e nei video dentro il vetro, a metà tra la barra dello zoom e il bordo. */
    @Test
    fun `i nomi degli stili non toccano il bordo del vetro`() {
        for (s in screens) {
            val g = stage(s)
            val name = "schermo ${s[0].toInt()}x${s[1].toInt()}"
            assertEquals("$name: in 4:3 i nomi stanno al posto delle modalità", g.slotY, g.namesY(0f), 0.01f)
            assertTrue("$name: in 4:3 i nomi toccano l'immagine", g.namesY(0f) - 20f >= g.photo[3])

            val y = g.namesY(1f)
            val above = y - 20f - (g.barTop - StageGeometry.LIFT + g.bar)
            val below = g.wide[3] - StageGeometry.INSET - (y + 20f)
            assertEquals("$name: i nomi non sono centrati", above, below, 0.01f)
            assertTrue("$name: i nomi sono a filo del vetro ($below)", below >= 9f)
            assertTrue("$name: in 16:9 i nomi devono salire", y < g.slotY)
            // Mentre l'immagine cambia forma la riga sale senza tornare indietro, rimbalzo della molla compreso
            var before = Float.MAX_VALUE
            for (step in 0..22) { val now = g.namesY(-0.05f + step * 0.05f); assertTrue(now <= before + 0.001f && now in y - 0.01f..g.slotY + 0.01f); before = now }
        }
        val pixel = stage(screens[1])
        assertEquals("Pixel 11 Pro XL: quanto salgono", 22f, pixel.slotY - pixel.namesY(1f), 0.5f)
    }

    /** Con gli stili aperti si nascondono le targhette che finirebbero sul vetro (Flash, Timer, 50 MP...), e solo quelle. */
    @Test
    fun `le targhette sull'immagine si riconoscono, quelle sopra restano`() {
        for (s in screens) {
            val g = stage(s)
            assertTrue("in 16:9 stanno sull'immagine", g.badgeOver(true))
            assertEquals("in 4:3 solo se in alto manca il posto", g.badgeTop(0f) >= g.photo[1], g.badgeOver(false))
            if (!g.badgeOver(false)) assertTrue("sopra l'immagine non la toccano", g.badgeTop(0f) + g.badge <= g.photo[1])
        }
        assertFalse("sul Pixel 11 Pro XL in 4:3 stanno sopra", stage(screens[1]).badgeOver(false))
    }

    /**
     * La pagina Altro: ci sta tutta senza scorrere, con la riga Diagnostica dell'app di prova e senza, come nella versione finale.
     * In 16:9 e nei video il vetro arriva in cima allo schermo, ma le scritte cominciano sotto il foro della fotocamera.
     */
    @Test
    fun `la pagina Altro sta sotto la fotocamera e non lascia vuoti in fondo`() {
        for (s in screens) {
            val g = stage(s)
            for (box in listOf(g.photo, g.wide)) for (last in 1..2) {
                val name = "schermo ${s[0].toInt()}x${s[1].toInt()}, bordo alto ${box[1].toInt()}, $last righe in fondo"
                val start = max(box[1], g.hole)
                val tall = box[3] - start
                val row = SheetShape.pageRow(tall, 8, last)
                val air = SheetShape.pageAir(tall, 8, last)
                val page = SheetShape.pageTall(row, 8, last)
                assertTrue("$name: le scritte finiscono sotto la fotocamera", start + air >= g.hole)
                // Solo sugli schermi molto bassi le righe sono già al minimo e la pagina scorre
                if (row <= SheetShape.PAGE_LEAST) continue
                assertTrue("$name: esce di ${page + air - tall}", air + page + SheetShape.PAGE_END <= tall + 0.01f)
                assertEquals("$name: più vuoto sotto che sopra", air + SheetShape.PAGE_END, tall - air - page, 0.01f)
                if (s[1] / s[0] < 2.3f && s[0] < 500f) assertTrue("$name: troppo vuoto ($air)", air <= 40f)
            }
        }
        // Il Pixel 11 Pro XL di Nico, nei video: prima avanzavano 110 dp tutti in fondo
        val pixel = stage(screens[1])
        val tall = pixel.wide[3] - pixel.hole
        assertEquals("righe nei video", 66f, SheetShape.pageRow(tall, 8, 1), 0.01f)
        assertTrue("aria nei video (${SheetShape.pageAir(tall, 8, 1)})", SheetShape.pageAir(tall, 8, 1) in 8f..24f)
        assertEquals("righe in 4:3", 52.4f, SheetShape.pageRow(pixel.photo[3] - pixel.photo[1], 8, 1), 1f)
        assertEquals("in 4:3 niente aria in più", 0f, SheetShape.pageAir(pixel.photo[3] - pixel.photo[1], 8, 1), 0.01f)
    }

    @Test
    fun `la barra dello zoom porta ogni punto allo zoom giusto e ritorno`() {
        val rear = ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f, 10f), 120f)
        var z = 0.5f
        while (z <= 120f) {
            assertEquals(z, rear.zoomAt(rear.positionOf(z)), z * 0.002f)
            z *= 1.07f
        }
        rear.stops.forEachIndexed { i, stop -> assertEquals(i.toFloat(), rear.positionOf(stop), 0.001f) }
        assertEquals(120f, rear.zoomAt(99f), 0.01f)
        assertEquals(0.5f, rear.zoomAt(-3f), 0.001f)
        assertTrue(rear.crosses(0.9f, 1.1f) && rear.crosses(1.9f, 2f) && !rear.crosses(1.1f, 1.9f) && !rear.crosses(2f, 2.3f))
        // Zoom+: un tocco per numero, poi si ricomincia da 1
        assertEquals(listOf(2f, 5f, 10f, 1f), generateSequence(rear.after(1f)) { rear.after(it) }.take(4).toList())

        val front = ZoomScale(floatArrayOf(1f, 1.4f), 1.4f)
        assertEquals(1.4f, front.last, 0f)
        assertEquals(1.4f, front.after(1f), 0f)
        assertEquals(1f, front.after(1.4f), 0f)
        assertEquals(1.4f, front.zoomAt(front.positionOf(1.4f)), 0.001f)
        // Davanti in Foto 1x è l'ultimo numero: Zoom+ deve tornare al più largo, non restare fermo
        val selfie = ZoomScale(floatArrayOf(0.7f, 1f), 1f)
        assertEquals(1f, selfie.after(0.7f), 0f)
        assertEquals(0.7f, selfie.after(1f), 0f)
        // Una fotocamera senza zoom non deve far cadere la barra
        val fixed = ZoomScale(floatArrayOf(1f), 1f)
        assertEquals(1f, fixed.zoomAt(fixed.positionOf(1f)), 0f)
        assertEquals(1f, fixed.after(1f), 0f)
    }

    /** Trascinando fino a 120x nessun puntino esce dal vetro e niente resta sotto la pillola ingrandita. */
    @Test
    fun zoomBarKeepsItsDotsInside() {
        val scale = ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f, 10f), 120f)
        val step = 54f
        val swollen = ZoomScale.PILL_HALF * 1.19f
        var dots = 0
        for (k in 0..1000) {
            val zoom = scale.first * Math.pow((scale.last / scale.first).toDouble(), k / 1000.0).toFloat()
            val pill = scale.positionOf(zoom) * step
            val edge = max((scale.stops.size - 1) * step, pill) + ZoomScale.EDGE
            for (i in 0 until scale.length.toInt()) for (f in floatArrayOf(0.36f, 0.5f, 0.64f)) {
                val at = (i + f) * step
                if (ZoomScale.dotSeen(at, pill, edge) == 0f) continue
                dots++
                assertTrue("a $zoom un puntino è a ${edge - at} dal bordo", at + 1.5f < edge - 10f)
                assertTrue("a $zoom un puntino tocca la pillola", abs(at - pill) - 1.5f > swollen)
            }
            scale.stops.forEachIndexed { i, z ->
                val half = if (z == 0.5f) 11.5f else if (z == 10f) 10f else 5f
                val gap = abs(i * step - pill) - half - swollen
                assertTrue("a $zoom il numero $z è sotto la pillola", gap > 0f || ZoomScale.numberSeen(i * step, pill, half) < 0.1f)
            }
        }
        assertTrue("trascinando i puntini tra i numeri ci devono essere", dots > 2000)
        // Da fermi sul numero accanto un numero si legge per intero
        assertEquals(1f, ZoomScale.numberSeen(step, 0f, 11.5f), 0f)
    }

    @Test
    fun `lo zoom si scrive in un modo solo`() {
        assertEquals("0,5×", ZoomScale.label(0.5f))
        assertEquals("1×", ZoomScale.label(1f))
        assertEquals("1×", ZoomScale.label(1.04f))
        assertEquals("1,4×", ZoomScale.label(1.4f))
        assertEquals("4,6×", ZoomScale.label(4.62f))
        assertEquals("10×", ZoomScale.label(9.96f))
        assertEquals("23×", ZoomScale.label(23.4f))
    }

    @Test
    fun `ogni stile colora la foto come il mirino`() {
        val table = Look.screenTable()
        val c = FloatArray(3)
        for (look in Look.entries) {
            val painter = look.Painter()
            for (r in 0..15 step 3) for (g in 0..15 step 3) for (b in 0..15 step 3) {
                look.shade(r / 15f, g / 15f, b / 15f, c)
                val inTable = table[((look.ordinal * 16 + g) * 16 + b) * 16 + r]
                val px = intArrayOf((0xFF shl 24) or (r * 17 shl 16) or (g * 17 shl 8) or b * 17)
                if (look.grain == 0f) painter.paintRow(px, 0, 1, 0, 1f)
                for (k in 0..2) {
                    val want = c[k] * 255f
                    assertEquals("${look.label}: tabella del mirino", want, (inTable shr (16 - k * 8) and 0xFF).toFloat(), 0.6f)
                    if (look.grain == 0f) assertEquals("${look.label}: foto", want, (px[0] shr (16 - k * 8) and 0xFF).toFloat(), 4f)
                }
            }
        }
    }

    @Test
    fun `Originale non tocca un pixel, gli altri si vedono e restano credibili`() {
        assertEquals(0f, Look.ORIGINAL.changes(0.3f, 0.5f, 0.7f), 0f)
        val c = FloatArray(3)
        for (look in Look.entries.filter { it != Look.ORIGINAL }) {
            val most = listOf(Triple(0.78f, 0.58f, 0.48f), Triple(0.35f, 0.55f, 0.85f), Triple(0.3f, 0.5f, 0.25f)).maxOf { (r, g, b) -> look.changes(r, g, b) }
            assertTrue("${look.label} non si nota", most > 0.02f)
            // Più luce in ingresso, mai meno in uscita: niente bande nei cieli
            var before = -1f
            for (i in 0..64) {
                look.shade(i / 64f, i / 64f, i / 64f, c)
                val l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
                assertTrue("${look.label}: grigi non in ordine a $i", l >= before - 0.004f)
                before = l
            }
            if (look.isMonochrome) {
                look.shade(0.9f, 0.2f, 0.4f, c)
                assertTrue(abs(c[0] - c[1]) < 0.001f && abs(c[1] - c[2]) < 0.001f)
            }
        }
        assertEquals("i dieci nomi della Fotocamera Pixel", 10, Look.entries.size)
        assertEquals(Look.ORIGINAL, Look.named("stile che non c'è più"))
    }

    @Test
    fun `la grana e' fine, senza media e uguale a ogni passaggio`() {
        val w = 512
        val painter = Look.CLASSIC.Painter()
        fun paint() = IntArray(w * 64) { 0xFF808080.toInt() }.also { px -> for (y in 0 until 64) painter.paintRow(px, y * w, w, y, 1.6f) }
        val a = paint()
        assertTrue(a.contentEquals(paint()))
        val flat = FloatArray(3).also { Look.CLASSIC.shade(128 / 255f, 128 / 255f, 128 / 255f, it) }
        val greens = a.map { (it shr 8 and 0xFF).toFloat() }
        assertEquals("la grana non schiarisce né scurisce", flat[1] * 255f, greens.average().toFloat(), 1.2f)
        val far = greens.maxOf { abs(it - flat[1] * 255f) }
        assertTrue("grana troppo forte o assente: $far", far in 3f..20f)
    }

    @Test
    fun `il selfie a specchio gira solo l'indicazione e due volte torna com'era`() {
        fun photo(orientation: Int, little: Boolean): ByteArray {
            val t = ArrayList<Int>()
            fun n16(v: Int) { if (little) { t += v and 255; t += v shr 8 } else { t += v shr 8; t += v and 255 } }
            fun n32(v: Int) { if (little) { n16(v and 0xFFFF); n16(v ushr 16) } else { n16(v ushr 16); n16(v and 0xFFFF) } }
            "Exif".forEach { t += it.code }; t += 0; t += 0
            (if (little) "II" else "MM").forEach { t += it.code }; n16(42); n32(8)
            n16(1); n16(0x0112); n16(3); n32(1); n16(orientation); n16(0); n32(0)
            val len = t.size + 2
            return (listOf(0xFF, 0xD8, 0xFF, 0xE1, len shr 8, len and 255) + t + listOf(0xFF, 0xDA, 0, 4, 1, 2, 7, 7, 0xFF, 0xD9)).map { it.toByte() }.toByteArray()
        }
        val pairs = mapOf(1 to 2, 2 to 1, 3 to 4, 4 to 3, 5 to 6, 6 to 5, 7 to 8, 8 to 7)
        for (little in listOf(true, false)) for ((from, to) in pairs) {
            val file = photo(from, little)
            val same = file.copyOf()
            assertTrue(JpegMetadataTools.mirror(file))
            assertTrue("da $from a $to", file.contentEquals(photo(to, little)))
            assertTrue(JpegMetadataTools.mirror(file))
            assertTrue(file.contentEquals(same))
        }
        val bare = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2, 0xFF.toByte(), 0xD9.toByte())
        assertFalse("senza indicazione resta com'è", JpegMetadataTools.mirror(bare))
        val cut = photo(6, true)
        for (n in 0..cut.size) JpegMetadataTools.mirror(cut.copyOf(max(0, n)))
    }

    @Test
    fun `l'icona con il cappello dura fino all'Epifania compresa`() {
        for (day in listOf("2026-12-30", "2027-01-01", "2027-01-06")) assertTrue(day, SeasonIcon.festive(java.time.LocalDate.parse(day)))
        for (day in listOf("2027-01-07", "2027-03-01", "2027-12-25", "2030-01-02")) assertFalse(day, SeasonIcon.festive(java.time.LocalDate.parse(day)))
        assertEquals(60_000L, SeasonIcon.waitFrom(java.time.LocalDateTime.parse("2027-01-06T23:59:00")))
        assertEquals(0L, SeasonIcon.waitFrom(java.time.LocalDateTime.parse("2027-02-10T12:00:00")))
    }

    // ---- la barra che ne diventa un'altra

    private class Bar(var scale: ZoomScale, var hand: Boolean, var zoom: Float, val wide: Float) {
        val morph = BarMorph()
        private val look = BarMorph.Look()
        private fun anchor() = scale.stops.indexOfFirst { abs(it - 1f) < 0.01f }
        private fun words() = scale.stops.map { ZoomScale.label(it).dropLast(1) }
        init { morph.rename(words(), FloatArray(scale.stops.size) { 9f }, anchor(), false) }

        fun goal() = BarMorph.Look().also {
            val shape = BarShape(wide, scale.stops.size, scale.length, hand)
            val at = scale.positionOf(zoom.coerceIn(scale.first, scale.last))
            it.step = shape.step
            it.one = shape.zero(at) + anchor() * shape.step
            it.left = shape.left(at); it.right = shape.right(at)
            it.pill = shape.zero(at) + at * shape.step
            it.zoom = ln(zoom)
        }

        fun turn(next: ZoomScale, hand: Boolean, zoom: Float) {
            val was = goal()
            scale = next; this.hand = hand; this.zoom = zoom
            morph.rename(words(), FloatArray(next.stops.size) { 9f }, anchor(), true)
            morph.turn(was, goal())
        }

        /** Bordi, pillola, zoom e, per ogni scritta, dove sta, quanto si legge e quanto c'è. */
        fun seen(): Pair<FloatArray, Map<String, FloatArray>> {
            morph.seen(goal(), look)
            return floatArrayOf(look.left, look.right, look.pill, look.zoom) to
                morph.names.associate { "${it.word}/${it.slot}" to floatArrayOf(look.one + it.slot * look.step, morph.seenOf(it, look), it.here.value) }
        }
    }

    private val photoScale = ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f, 10f), 120f)
    private val nightScale = ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f, 10f), 30f)
    private val portraitScale = ZoomScale(floatArrayOf(1f, 2f, 5f), 15f)
    private val videoScale = ZoomScale(floatArrayOf(0.5f, 1f, 2f, 5f), 20f)
    private val selfieScale = ZoomScale(floatArrayOf(0.7f, 1f), 2.9f)

    /** Cambiando modalità o fotocamera, anche a metà di un altro cambio, niente sulla barra fa un salto. */
    @Test
    fun `la barra dello zoom diventa un'altra senza salti`() {
        val hz = 120
        val turns = listOf(
            Triple(nightScale, true, 1f), Triple(portraitScale, false, 2f), Triple(photoScale, true, 2f), Triple(videoScale, false, 0.5f),
            Triple(selfieScale, false, 1f), Triple(photoScale, true, 1f), Triple(portraitScale, false, 2f), Triple(videoScale, false, 5f)
        )
        for (s in screens) for (frames in intArrayOf(3, 11, 25, 90)) {
            val bar = Bar(photoScale, true, 1f, s[0])
            val name = "schermo ${s[0].toInt()}, un cambio ogni $frames immagini"
            var before = bar.seen()
            for ((scale, hand, zoom) in turns) {
                bar.turn(scale, hand, zoom)
                val turned = bar.seen()
                for (i in 0..3) assertEquals("$name: al cambio si sposta", before.first[i], turned.first[i], 0.02f)
                repeat(frames) {
                    bar.morph.step(1f / hz)
                    val now = bar.seen()
                    for (i in 0..2) assertTrue("$name: salto di ${now.first[i] - before.first[i]} dp", abs(now.first[i] - before.first[i]) < 7f)
                    for ((word, at) in now.second) {
                        val was = before.second[word] ?: floatArrayOf(at[0], 0f, 0f)
                        assertTrue("$name: $word salta di ${at[0] - was[0]} dp", at[1] < 0.02f || was[1] < 0.02f || abs(at[0] - was[0]) < 7f)
                        assertTrue("$name: $word compare di colpo (${was[2]} -> ${at[2]})", abs(at[2] - was[2]) < 0.12f)
                        // Mai una scritta fuori dal vetro
                        if (at[1] > 0.02f) assertTrue("$name: $word fuori dal vetro", at[0] - 9f >= now.first[0] && at[0] + 9f <= now.first[1])
                    }
                    before = now
                }
            }
            // Aspettando, è precisa come se fosse nata così
            repeat(hz) { bar.morph.step(1f / hz) }
            assertTrue("$name: non si ferma", bar.morph.still)
            val rest = bar.seen()
            val goal = bar.goal()
            assertEquals(goal.left, rest.first[0], 0f); assertEquals(goal.right, rest.first[1], 0f); assertEquals(goal.pill, rest.first[2], 0f)
            assertEquals("$name: numeri rimasti", setOf("0,5/-1", "1/0", "2/1", "5/2"), rest.second.keys)
        }
    }

    /** I numeri che le due barre hanno in comune sono sempre gli stessi, e si legge tutto come prima quando è ferma. */
    @Test
    fun `i numeri in comune scivolano, non si rifanno`() {
        val bar = Bar(photoScale, true, 2f, 443f)
        val two = bar.morph.names.first { it.word == "2" }
        bar.turn(portraitScale, false, 2f)
        assertTrue("il 2 è un altro", bar.morph.names.first { it.word == "2" } === two)
        assertEquals("il 2 si vede sempre", 1f, two.here.value, 0f)
        repeat(120) { bar.morph.step(1f / 120) }
        assertEquals(listOf("1", "2", "5"), bar.morph.names.map { it.word })
        // Da ferma l'1 e il 5 si leggono per intero, e il 2 sta sotto la pillola
        val seen = bar.seen().second
        assertEquals(1f, seen["1/0"]!![1], 0f); assertEquals(1f, seen["5/2"]!![1], 0f); assertEquals(0f, seen["2/1"]!![1], 0f)
    }
}
