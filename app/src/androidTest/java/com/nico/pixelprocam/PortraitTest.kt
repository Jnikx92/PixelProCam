package com.nico.pixelprocam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Il Ritratto dall'inizio alla fine, come dopo uno scatto: riconoscimento nell'altro processo, contorno, sfocato. Lo sfondo deve
 * ammorbidirsi e il viso restare com'era, con la posteriore e con la frontale.
 *
 * La foto è un ritratto ufficiale della NASA (l'astronauta Eileen Collins), di pubblico dominio.
 */
@RunWith(AndroidJUnit4::class)
class PortraitTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val troubles = ArrayList<String>()
    private lateinit var link: PortraitSightLink

    private val behind = RectF(0.80f, 0.10f, 0.99f, 0.50f)
    private val face = RectF(0.34f, 0.18f, 0.52f, 0.33f)

    @Before
    fun open() = instrumentation.runOnMainSync {
        link = PortraitSightLink(instrumentation.targetContext) { synchronized(troubles) { troubles.add(it) } }
        link.open()
    }

    @After
    fun close() = instrumentation.runOnMainSync { link.close() }

    private fun photo(): Bitmap {
        val small = instrumentation.context.assets.open("persona.jpg").use { BitmapFactory.decodeStream(it) }
        return Bitmap.createScaledBitmap(small, 1536, 2048, true).copy(Bitmap.Config.ARGB_8888, true)
    }

    private fun lumaOf(b: Bitmap, where: RectF): Triple<FloatArray, Int, Int> {
        val x = (where.left * b.width).toInt()
        val y = (where.top * b.height).toInt()
        val w = (where.width() * b.width).toInt()
        val h = (where.height() * b.height).toInt()
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, x, y, w, h)
        return Triple(FloatArray(px.size) { val c = px[it]; 0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255) }, w, h)
    }

    /** Quanto cambia la luce da un punto a quelli a 6 pixel: scende quando si sfoca. */
    private fun detail(b: Bitmap, where: RectF): Float {
        val (l, w, h) = lumaOf(b, where)
        var sum = 0.0
        var n = 0
        for (y in 0 until h - 6 step 2) for (x in 0 until w - 6 step 2) {
            sum += abs(l[y * w + x] - l[y * w + x + 6]) + abs(l[y * w + x] - l[(y + 6) * w + x])
            n++
        }
        return (sum / n).toFloat()
    }

    private fun difference(a: Bitmap, b: Bitmap, where: RectF): Float {
        val (p, _, _) = lumaOf(a, where)
        val (q, _, _) = lumaOf(b, where)
        return p.indices.sumOf { abs(p[it] - q[it]).toDouble() }.toFloat() / p.size
    }

    /** [x], [y] = il punto a fuoco: senza toccare niente, l'app dà quello al centro. */
    private fun check(name: String, zoom: Float, front: Boolean, x: Float = 0.5f, y: Float = 0.46f, tapped: Boolean = false) {
        val before = photo()
        val after = before.copy(Bitmap.Config.ARGB_8888, true)
        val started = SystemClock.elapsedRealtime()
        val result = PortraitBokehEngine(link).applyPortraitBokehInPlace(
            after, PortraitBokehEngine.BlurLevel.AUTO, zoomRatio = zoom, focusNormX = x, focusNormY = y, hasExplicitTapFocus = tapped,
            isFrontCamera = front
        )
        val ms = SystemClock.elapsedRealtime() - started
        val soft = detail(after, behind) / detail(before, behind)
        val moved = difference(before, after, face)
        Log.i("GcamProTest", "Ritratto $name: ${result.story}, in $ms ms; sfondo al ${(soft * 100).toInt()}% del dettaglio, viso cambiato di $moved; $troubles")
        try {
            val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "prove").apply { mkdirs() }
            FileOutputStream(File(dir, "ritratto_$name.jpg")).use { after.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        } catch (_: Exception) {
        }
        assertTrue("sfocato non messo: ${result.story} $troubles", result.applied)
        assertEquals(result.story, PortraitBokehEngine.SubjectType.PERSON, result.subjectType)
        assertTrue("lo sfondo è rimasto nitido: $soft", soft < 0.72f)
        assertTrue("il viso è cambiato: $moved", moved < 6f)
        assertTrue("$troubles", troubles.isEmpty())
    }

    @Test
    fun theRearPortraitBlursOnlyWhatIsBehind() = check("dietro", 2f, front = false)

    @Test
    fun theFrontPortraitDoesTheSame() = check("davanti", 1f, front = true)

    /** A fuoco il viso, in alto, di un busto che riempie l'immagine: il suo centro è lontano, ma è sempre lui. */
    @Test
    fun aCloseUpFocusedOnTheFaceIsStillAPerson() {
        check("viso_toccato", 1f, front = false, x = 0.43f, y = 0.26f, tapped = true)
        check("viso", 1f, front = true, x = 0.43f, y = 0.26f)
    }
}
