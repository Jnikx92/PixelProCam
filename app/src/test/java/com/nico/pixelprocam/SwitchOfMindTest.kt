package com.nico.pixelprocam

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

class SwitchOfMindTest {

    /**
     * Dal Pixel di Nico, 2/1/2027, 11:57: toccando in fretta 0,5 e poi 10, mentre attorno c'è ancora lo sfondo, per due fotogrammi si vedeva
     * tutta la schermata a 5x.
     */
    @Test
    fun `cambiando idea mentre c'è lo sfondo l'immagine non salta`() {
        val model = ZoomSyncModel()
        val plan = ZoomSyncModel.Plan()
        val ts = LongArray(3)
        val arrived = LongArray(3)
        var now = 2_000_000_000L
        model.onDesiredZoom(5f, now)
        for (i in 0..2) {
            ts[i] = now + i * 33_000_000L
            arrived[i] = ts[i] + 50_000_000L
            model.onFrameResult(ts[i], 5f, "tele", arrived[i])
        }
        now += 900_000_000L
        repeat(20) { now += 8_333_333L; model.plan(now, ts, arrived, 3, plan) }
        // La fotocamera non si è ancora mossa, ma c'è un'immagine larga da mettere attorno
        model.backLog = ln(0.5)
        model.startRamp(0.5f, 0.45, now)
        var before = plan.shownLog
        fun steps(count: Int) = repeat(count) {
            now += 8_333_333L
            model.plan(now, ts, arrived, 3, plan)
            assertTrue("salto da ${exp(before)} a ${exp(plan.shownLog)}", abs(plan.shownLog - before) < 0.12)
            before = plan.shownLog
        }
        steps(36)
        assertTrue("non si è allargata: ${exp(before)}", before < ln(1.2))
        model.startRamp(10f, 0.5, now)
        steps(40)
        assertTrue("non è tornata su: ${exp(before)}", before > ln(4.0))
    }
}
