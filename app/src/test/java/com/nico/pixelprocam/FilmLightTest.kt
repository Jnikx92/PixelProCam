package com.nico.pixelprocam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmLightTest {

    private fun FilmLight.frame(at: Long, iso: Int, ms: Double, frameMs: Double = 33.3) =
        note(at, iso, 100, (ms * 1e6).toLong(), (frameMs * 1e6).toLong(), 2f, 1.8f, 1f)

    @Test
    fun `con luce ferma bastano poche note`() {
        val log = FilmLight()
        log.start("prova", 0L)
        for (i in 0 until 300) log.frame(i * 33L, 100, 10.0)
        val line = log.lines().single()
        assertEquals("una all'inizio e una ogni quattro secondi", 3, line.split(" | ").size - 1)
        assertTrue(line, line.contains("scalino più grande +0.00 stop"))
    }

    @Test
    fun `dalla luce al buio si vede lo scalino e il rallentamento`() {
        val log = FilmLight()
        log.start("prova", 1_000L)
        for (i in 0 until 60) log.frame(1_000L + i * 33L, 100, 10.0)
        log.frame(3_000L, 400, 10.0, 66.6)
        for (i in 1 until 30) log.frame(3_000L + i * 66L, 400, 10.0, 66.6)
        val line = log.lines().single()
        assertTrue(line, line.contains("scalino più grande +2.00 stop a 2.0s"))
        assertTrue(line, line.contains("immagine più lunga 66 ms"))
        assertTrue(line, line.contains("2.0s ISO 400 10.0ms 15/s"))
    }

    @Test
    fun `fuori dalla registrazione non si annota e restano gli ultimi filmati`() {
        val log = FilmLight()
        log.frame(0L, 100, 10.0)
        assertTrue(log.lines().isEmpty())
        for (n in 0 until 9) {
            log.start("n$n", n * 1_000L)
            log.frame(n * 1_000L, 100, 10.0)
            log.stop()
            log.frame(n * 1_000L + 500L, 1_600, 10.0)
        }
        val lines = log.lines()
        assertEquals(6, lines.size)
        assertTrue(lines.first().startsWith("n3") && lines.last().startsWith("n8"))
        assertTrue(lines.all { it.split(" | ").size == 2 })
    }
}
