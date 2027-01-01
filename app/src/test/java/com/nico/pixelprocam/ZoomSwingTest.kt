package com.nico.pixelprocam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

/** Il dito che va avanti e indietro in fretta sullo zoom: vedi [ZoomSwing]. */
class ZoomSwingTest {

    private val ms = 1_000_000L

    /** Muove il dito tra i punti (millisecondi, zoom), un campione ogni 12 ms; [each] riceve l'ora dopo ogni campione. */
    private fun move(points: List<Pair<Int, Double>>, each: (Long, Double) -> Unit) {
        for ((a, b) in points.zipWithNext()) {
            var t = a.first
            while (t < b.first) {
                val x = (t - a.first).toDouble() / (b.first - a.first)
                each(t * ms, exp(ln(a.second) + (ln(b.second) - ln(a.second)) * x * x * (3 - 2 * x)))
                t += 12
            }
        }
    }

    @Test
    fun aSingleStrokeIsNotASwing() {
        val s = ZoomSwing()
        move(listOf(0 to 0.5, 300 to 5.0, 900 to 5.0, 1200 to 0.5)) { t, z ->
            s.move(ln(z), t)
            assertTrue("a ${t / ms} ms", s.lowest(t).isNaN())
        }
    }

    @Test
    fun goingBackAndForthIsSeenAndEnds() {
        val s = ZoomSwing()
        var seen = 0
        move(listOf(0 to 0.5, 300 to 4.7, 600 to 0.55, 900 to 4.0, 1200 to 0.8, 1500 to 4.1)) { t, z ->
            s.move(ln(z), t)
            val low = s.lowest(t)
            if (!low.isNaN()) {
                seen++
                assertTrue("a ${t / ms} ms il campo è ${exp(low)}", exp(low) <= z + 0.001)
            }
        }
        assertTrue("visto $seen volte", seen > 50)
        assertTrue("fermandosi finisce", s.lowest(1500 * ms + 250 * ms).isNaN())
    }

    @Test
    fun aSlowFingerAndATremblingOneAreLeftAlone() {
        val slow = ZoomSwing()
        move(listOf(0 to 0.5, 1500 to 5.0, 3000 to 0.5, 4500 to 5.0)) { t, z ->
            slow.move(ln(z), t)
            assertTrue(slow.lowest(t).isNaN())
        }
        val shaky = ZoomSwing()
        move(listOf(0 to 2.0, 100 to 2.2, 200 to 2.0, 300 to 2.25, 400 to 2.05, 500 to 2.3)) { t, z ->
            shaky.move(ln(z), t)
            assertTrue(shaky.lowest(t).isNaN())
        }
    }

    /** La fotocamera non insegue: finché il dito va e viene le si chiede un campo solo, che copre tutto. */
    @Test
    fun theCameraIsAskedOneFieldForTheWholeSwing() {
        for (back in listOf(true, false)) {
            val m = ZoomSyncModel()
            m.lensStarts = doubleArrayOf(0.0, ln(5.0))
            m.held = true
            m.backLog = if (back) ln(0.5) else Double.POSITIVE_INFINITY
            val asked = ArrayList<Double>()
            move(listOf(0 to 0.5, 300 to 4.7, 600 to 0.55, 900 to 4.0, 1200 to 0.8, 1500 to 4.1, 1800 to 0.6)) { t, z ->
                m.onDesiredZoom(z.toFloat(), t + ms)
                val ask = m.cameraZoomForScrub(z.toFloat(), t + ms)
                m.onCameraCommand(ask, t + ms)
                if (t > 760 * ms) asked.add(ask.toDouble())
            }
            val kinds = asked.map { Math.round(it * 50) }.distinct()
            assertTrue("campi chiesti con sfondo=$back: $kinds", kinds.size <= 2)
            // Con lo sfondo si resta sulla principale; senza serve la grandangolare dal vivo
            if (back) assertEquals(1.0, asked.last(), 0.02) else assertTrue("${asked.last()}", asked.last() < 0.6)
        }
    }
}
