package com.nico.pixelprocam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** La luce tra due lenti si pareggia senza toccare il bianco: la stessa formula di lit() nel programma grafico. */
class LightMatchTest {

    private fun lit(c: Double, g: Double) = c * g / (1.0 + (g - 1.0) * c)

    @Test
    fun `un'immagine media diventa chiara quanto chiesto`() {
        for (level in listOf(0.02, 0.1, 0.3, 0.5, 0.7)) for (ratio in listOf(0.55, 0.7, 0.9, 1.0, 1.1, 1.3)) {
            val g = ZoomCompositor.gainFor(ratio, level).toDouble()
            assertEquals("$level x$ratio", (level * ratio).coerceAtMost(0.96), lit(level, g), 0.01)
        }
        assertEquals("niente da correggere, niente cambia", 1f, ZoomCompositor.gainFor(1.0, 0.4), 1e-6f)
    }

    @Test
    fun `il bianco resta bianco e il nero nero, e l'ordine non cambia mai`() {
        for (ratio in listOf(0.5, 0.8, 1.25, 1.8)) for (level in listOf(0.01, 0.2, 0.45, 0.8, 1.0)) {
            val g = ZoomCompositor.gainFor(ratio, level).toDouble()
            assertEquals(1.0, lit(1.0, g), 1e-9)
            assertEquals(0.0, lit(0.0, g), 1e-9)
            val curve = (0..255).map { lit(it / 255.0, g) }
            assertTrue("$ratio $level", curve.zipWithNext().all { (a, b) -> b > a })
        }
    }
}
