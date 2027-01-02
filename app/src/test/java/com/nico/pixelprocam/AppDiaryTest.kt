package com.nico.pixelprocam

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Il registro dell'app di prova: racconta tutto, una volta sola, e non cresce all'infinito. */
class AppDiaryTest {

    @Test
    fun `le righe uguali si contano, quelle prese non tornano`() {
        var n = 0
        val diary = AppDiary { "ora${n++}" }
        diary.note("dito", "tocco")
        repeat(3) { diary.note("avviso", "aspetta\nun attimo") }
        diary.note("dito", "tocco")
        assertEquals("ora0  dito: tocco\nora1  avviso: aspetta un attimo\nora2    (altre 2 volte)\nora3  dito: tocco\n", diary.take())
        assertEquals("", diary.take())
        diary.note("dito", "tocco")
        assertTrue("una ripetizione dopo aver salvato si è persa", diary.take().contains("un'altra volta"))
    }

    @Test
    fun `delle scelte si scrive solo ciò che cambia davvero`() {
        val diary = AppDiary { "" }
        fun now(mode: String, iso: Int) = listOf(AppDiary.Fact("modalità", mode), AppDiary.Fact("luce", "ISO $iso", (iso / 100).toString()))
        diary.state("scelte", now("Foto", 110))
        assertEquals("  scelte: modalità Foto, luce ISO 110\n", diary.take())
        diary.state("scelte", now("Foto", 150))
        assertEquals("", diary.take())
        diary.state("scelte", now("Notturna", 190))
        assertEquals("  scelte: modalità da Foto a Notturna\n", diary.take())
        diary.state("scelte", now("Notturna", 420))
        // Il confronto è con l'ultimo valore scritto, non con quelli intermedi
        assertEquals("  scelte: luce da ISO 110 a ISO 420\n", diary.take())
    }

    @Test
    fun `senza nessuno che salva non riempie la memoria`() {
        val diary = AppDiary { "12:00:00.000" }
        repeat(30_000) { diary.note("prova", "riga numero $it con un po' di testo") }
        val all = diary.take()
        assertTrue("${all.length}", all.length <= 201_000)
        assertTrue("manca l'ultima", all.trimEnd().endsWith("29999 con un po' di testo"))
        assertTrue("comincia a metà di una riga: ${all.take(40)}", all.startsWith("12:00:00.000  prova: riga"))
    }

    @Test
    fun `il file tiene le righe più recenti, intere`() {
        val file = File.createTempFile("registro", ".txt").apply { delete() }
        val keeper = DiaryFile(file, 10_000)
        assertEquals("", keeper.read())
        for (i in 0 until 2_000) keeper.saveNow("riga $i\n")
        val all = keeper.read()
        assertTrue("${all.length}", all.length in 5_000..10_020)
        assertTrue(all.endsWith("riga 1999\n"))
        assertTrue(all.lines().dropLast(1).all { it.matches(Regex("riga \\d+")) })
        file.delete()
    }

    @Test
    fun `i gesti si raccontano per quello che sono`() {
        val f = FingerNotes()
        f.down("\"Ritratto\"", 200f, 800f, 1000L, 4L)
        f.move(203f, 801f, 1, 0f)
        assertEquals("tocco su \"Ritratto\" (200, 800), 84 ms", f.up(203f, 801f, 1084L, false))

        f.down("barra", 100f, 700f, 2000L, 46L)
        f.move(160f, 704f, 1, 0f)
        assertEquals("trascinato da barra: 120 dp a destra, 640 ms, visto dopo 46 ms", f.up(220f, 702f, 2640L, false))

        f.down("immagine", 100f, 300f, 0L, 0L)
        f.move(100f, 300f, 2, 100f)
        f.move(90f, 300f, 2, 180f)
        assertEquals("2 dita su immagine, allargate x1.80, 500 ms", f.up(90f, 300f, 500L, false))

        f.down("Zoom+", 300f, 800f, 0L, 0L)
        assertEquals("tenuto premuto su Zoom+ 1240 ms, interrotto", f.up(300f, 800f, 1240L, true))

        f.down("immagine", 100f, 300f, 0L, 0L)
        f.move(100f, 200f, 1, 0f)
        assertEquals("trascinato da immagine: e ritorno, 300 ms", f.up(101f, 301f, 300L, false))
        f.down("immagine", 100f, 300f, 0L, 0L)
        f.move(100f, 200f, 1, 0f)
        assertEquals("trascinato da immagine: 20 dp a sinistra e 100 dp in su, 300 ms", f.up(80f, 200f, 300L, false))
    }
}
