package com.nico.pixelprocam

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Chi riconosce in una foto piccola le persone, o il soggetto nel punto a fuoco: una maschera grande quanto la foto, da 0 a 1, o null. */
fun interface Sight {
    fun look(people: Boolean, small: Bitmap, focusX: Float, focusY: Float, tapped: Boolean): FloatArray?
}

/**
 * Il riconoscimento per i ritratti gira qui, in un processo tutto suo: è codice nativo di Google, e quando cade porta con sé il processo
 * in cui sta. Il 1/1/2027 sul Pixel 11 Pro XL chiudeva l'app appena si apriva Ritratto. Ora, se cade, cade da solo: la foto si fa con la
 * sola profondità ottica e l'app resta aperta.
 */
class PortraitSight : Service() {

    private var eyes: SubjectEyes? = null

    override fun onCreate() {
        super.onCreate()
        // Nel processo principale lo fa ML Kit da sé; negli altri bisogna chiederglielo
        try { MlKit.initialize(applicationContext) } catch (_: Throwable) { }
        val ready = SubjectEyes()
        eyes = ready
        // La prima volta deve caricare il modello: lo fa subito, mentre si inquadra, e non quando c'è già una foto che aspetta
        Thread({ ready.people(Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888), 256, 256) }, "gcampro-prepara").start()
    }

    override fun onBind(intent: Intent?): IBinder = door

    override fun onDestroy() {
        eyes?.close()
        eyes = null
        super.onDestroy()
    }

    private val door = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != LOOK) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(NAME)
            val people = data.readInt() != 0
            val focusX = data.readFloat()
            val focusY = data.readFloat()
            val tapped = data.readInt() != 0
            val small = Bitmap.CREATOR.createFromParcel(data)
            val seen = eyes
            val mask = if (seen == null) null else if (people) seen.people(small, small.width, small.height)
            else seen.subject(small, small.width, small.height, focusX, focusY, tapped)
            if (reply == null) return true
            reply.writeInt(mask?.size ?: 0)
            if (mask != null) reply.writeByteArray(ByteArray(mask.size) { (mask[it] * 255f + 0.5f).toInt().toByte() })
            return true
        }
    }

    companion object {
        internal const val LOOK = IBinder.FIRST_CALL_TRANSACTION
        internal const val NAME = "com.nico.pixelprocam.PortraitSight"
    }
}

/** Il filo tra la schermata e [PortraitSight]: acceso finché si usa il Ritratto. */
class PortraitSightLink(private val context: Context, private val onTrouble: (String) -> Unit) : Sight {

    @Volatile private var door: IBinder? = null
    private var bound = false
    /** Quante volte è caduto: dopo la seconda si smette di chiederglielo, fino alla prossima apertura dell'app. */
    @Volatile private var falls = 0
    private val asking by lazy { Executors.newCachedThreadPool { Thread(it, "gcampro-riconosce").apply { isDaemon = true } } }

    private val link = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            door = service
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // Android lo riapre da sé, e richiama onServiceConnected
            door = null
            falls++
            onTrouble("riconoscimento dei ritratti caduto ($falls)")
        }
    }

    /** Si entra in Ritratto: l'altro processo si sveglia intanto. Dal thread principale. */
    fun open() {
        if (bound) return
        bound = try {
            context.bindService(Intent(context, PortraitSight::class.java), link, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            onTrouble("riconoscimento dei ritratti non avviato: ${e.javaClass.simpleName}")
            false
        }
    }

    fun close() {
        if (!bound) return
        bound = false
        door = null
        try { context.unbindService(link) } catch (_: Exception) { }
    }

    /** Chi risponde, aspettando che si svegli. [fallen] = quello di prima, caduto: ne serve uno nuovo. */
    private fun awake(fallen: IBinder?, mostMs: Long): IBinder? {
        val deadline = SystemClock.elapsedRealtime() + mostMs
        while (true) {
            door?.let { if (it !== fallen) return it }
            if (SystemClock.elapsedRealtime() > deadline) return null
            SystemClock.sleep(15L)
        }
    }

    /** Aspetta la risposta qualche secondo al massimo; se l'altro processo cade, riprova una volta. Mai dal thread principale. */
    override fun look(people: Boolean, small: Bitmap, focusX: Float, focusY: Float, tapped: Boolean): FloatArray? {
        var fallen: IBinder? = null
        repeat(2) {
            if (falls >= 2) return null
            val started = SystemClock.elapsedRealtime()
            val to = awake(fallen, if (fallen == null) 2_000L else 4_000L)
            if (to == null) {
                onTrouble("riconoscimento dei ritratti: nessuna risposta")
                return null
            }
            try {
                return asking.submit(Callable { ask(to, people, small, focusX, focusY, tapped) }).get(5_000L, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                val cause = e.cause ?: e
                onTrouble("riconoscimento dei ritratti: ${cause.javaClass.simpleName} dopo ${SystemClock.elapsedRealtime() - started} ms")
                if (cause !is DeadObjectException) return null
                fallen = to
            }
        }
        return null
    }

    private fun ask(to: IBinder, people: Boolean, small: Bitmap, focusX: Float, focusY: Float, tapped: Boolean): FloatArray? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(PortraitSight.NAME)
            data.writeInt(if (people) 1 else 0)
            data.writeFloat(focusX)
            data.writeFloat(focusY)
            data.writeInt(if (tapped) 1 else 0)
            small.writeToParcel(data, 0)
            to.transact(PortraitSight.LOOK, data, reply, 0)
            val size = reply.readInt()
            if (size != small.width * small.height) return null
            val bytes = reply.createByteArray() ?: return null
            return FloatArray(size) { (bytes[it].toInt() and 0xFF) / 255f }
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

/** I due riconoscitori di Google: persone (ML Kit Selfie) e soggetti qualsiasi (ML Kit Subject Segmentation). */
internal class SubjectEyes {

    private val segmenterLock = Any()
    @Volatile
    private var selfieSegmenter: Segmenter? = null
    @Volatile
    private var subjectSegmenter: SubjectSegmenter? = null

    private fun getOrCreateSelfieSegmenter(): Segmenter? {
        selfieSegmenter?.let { return it }
        synchronized(segmenterLock) {
            selfieSegmenter?.let { return it }
            return try {
                val opts = SelfieSegmenterOptions.Builder()
                    .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                    .build()
                Segmentation.getClient(opts).also { selfieSegmenter = it }
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun getOrCreateSubjectSegmenter(): SubjectSegmenter? {
        subjectSegmenter?.let { return it }
        synchronized(segmenterLock) {
            subjectSegmenter?.let { return it }
            return try {
                val subjectOpts = SubjectSegmenterOptions.SubjectResultOptions.Builder()
                    .enableConfidenceMask()
                    .build()
                val opts = SubjectSegmenterOptions.Builder()
                    .enableForegroundConfidenceMask()
                    .enableMultipleSubjects(subjectOpts)
                    .build()
                SubjectSegmentation.getClient(opts).also { subjectSegmenter = it }
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun close() {
        synchronized(segmenterLock) {
            try { selfieSegmenter?.close() } catch (_: Throwable) { }
            try { subjectSegmenter?.close() } catch (_: Throwable) { }
            selfieSegmenter = null
            subjectSegmenter = null
        }
    }

    fun people(smallBmp: Bitmap, targetW: Int, targetH: Int): FloatArray? {
        val seg = getOrCreateSelfieSegmenter() ?: return null
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<FloatArray?>(null)
        try {
            val image = InputImage.fromBitmap(smallBmp, 0)
            seg.process(image)
                .addOnSuccessListener { mask ->
                    try {
                        val maskW = mask.width
                        val maskH = mask.height
                        val buf = mask.buffer
                        buf.rewind()
                        val raw = FloatArray(maskW * maskH)
                        val count = min(raw.size, buf.remaining() / 4)
                        for (i in 0 until count) {
                            raw[i] = buf.float.coerceIn(0f, 1f)
                        }
                        if (maskW == targetW && maskH == targetH) {
                            resultRef.set(raw)
                        } else if (maskW > 1 && maskH > 1) {
                            resultRef.set(resampleMaskBilinear(raw, maskW, maskH, targetW, targetH))
                        }
                    } catch (_: Throwable) {
                    } finally {
                        latch.countDown()
                    }
                }
                .addOnFailureListener {
                    latch.countDown()
                }
            latch.await(3200L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return null
        }
        return resultRef.get()
    }

    /**
     * Segmentazione neurale generica on-device (Google ML Kit Subject Segmentation):
     * se sono rilevati più soggetti, privilegia quello toccato o centrato sul punto di fuoco!
     */
    fun subject(
        smallBmp: Bitmap,
        targetW: Int,
        targetH: Int,
        focusNormX: Float,
        focusNormY: Float,
        preferTappedSubject: Boolean
    ): FloatArray? {
        val seg = getOrCreateSubjectSegmenter() ?: return null
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<FloatArray?>(null)
        try {
            val image = InputImage.fromBitmap(smallBmp, 0)
            seg.process(image)
                .addOnSuccessListener { res ->
                    try {
                        val tapX = (focusNormX * (targetW - 1)).roundToInt()
                        val tapY = (focusNormY * (targetH - 1)).roundToInt()
                        val subjects = res.subjects

                        fun extractSubjectMask(subj: com.google.mlkit.vision.segmentation.subject.Subject): FloatArray? {
                            val sBuf = subj.confidenceMask ?: return null
                            sBuf.rewind()
                            val out = FloatArray(targetW * targetH)
                            val sw = subj.width
                            val sh = subj.height
                            val sx0 = subj.startX
                            val sy0 = subj.startY
                            for (sy in 0 until sh) {
                                val dstY = sy0 + sy
                                if (dstY !in 0 until targetH) {
                                    val skip = min(sw, sBuf.remaining())
                                    sBuf.position(sBuf.position() + skip)
                                    continue
                                }
                                val dstRow = dstY * targetW
                                for (sx in 0 until sw) {
                                    val v = if (sBuf.hasRemaining()) sBuf.get().coerceIn(0f, 1f) else 0f
                                    val dstX = sx0 + sx
                                    if (dstX in 0 until targetW) {
                                        out[dstRow + dstX] = v
                                    }
                                }
                            }
                            return out
                        }

                        // Se ci sono più oggetti e l'utente ha toccato un punto preciso, scegliamo il soggetto sul tap
                        if (preferTappedSubject && subjects.size > 1) {
                            val tappedSubj = subjects.firstOrNull { subj ->
                                tapX in subj.startX until (subj.startX + subj.width) &&
                                    tapY in subj.startY until (subj.startY + subj.height)
                            } ?: subjects.minByOrNull { subj ->
                                val cx = subj.startX + subj.width * 0.5f
                                val cy = subj.startY + subj.height * 0.5f
                                val dx = cx - tapX
                                val dy = cy - tapY
                                dx * dx + dy * dy
                            }
                            if (tappedSubj != null) {
                                extractSubjectMask(tappedSubj)?.let {
                                    resultRef.set(it)
                                    return@addOnSuccessListener
                                }
                            }
                        }

                        // Leggi la maschera foreground completa
                        val fgBuf = res.foregroundConfidenceMask
                        val fullFg = if (fgBuf != null) {
                            fgBuf.rewind()
                            val raw = FloatArray(targetW * targetH)
                            val count = min(raw.size, fgBuf.remaining())
                            for (i in 0 until count) {
                                raw[i] = fgBuf.get().coerceIn(0f, 1f)
                            }
                            raw
                        } else {
                            null
                        }

                        // Se la maschera globale manca il punto di fuoco ma un singolo soggetto lo copre, usa quel soggetto
                        if (subjects.isNotEmpty() && fullFg != null) {
                            val fgStats = PortraitBokehEngine.analyzeMaskStats(fullFg, targetW, targetH, focusNormX, focusNormY)
                            if (fgStats.focusHitScore < 0.22f) {
                                val focusedSubj = subjects.firstOrNull { subj ->
                                    tapX in subj.startX until (subj.startX + subj.width) &&
                                        tapY in subj.startY until (subj.startY + subj.height)
                                }
                                if (focusedSubj != null) {
                                    extractSubjectMask(focusedSubj)?.let {
                                        resultRef.set(it)
                                        return@addOnSuccessListener
                                    }
                                }
                            }
                        }

                        if (fullFg != null) {
                            resultRef.set(fullFg)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        latch.countDown()
                    }
                }
                .addOnFailureListener {
                    latch.countDown()
                }
            latch.await(3600L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return null
        }
        return resultRef.get()
    }

    private fun resampleMaskBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val dst = FloatArray(dw * dh)
        val scaleX = (sw - 1).toFloat() / max(1, dw - 1).toFloat()
        val scaleY = (sh - 1).toFloat() / max(1, dh - 1).toFloat()
        for (y in 0 until dh) {
            val sy = y * scaleY
            val y0 = sy.toInt().coerceIn(0, sh - 1)
            val y1 = (y0 + 1).coerceAtMost(sh - 1)
            val wy = sy - y0
            val r0 = y0 * sw
            val r1 = y1 * sw
            val outRow = y * dw
            for (x in 0 until dw) {
                val sx = x * scaleX
                val x0 = sx.toInt().coerceIn(0, sw - 1)
                val x1 = (x0 + 1).coerceAtMost(sw - 1)
                val wx = sx - x0
                val v00 = src[r0 + x0]
                val v10 = src[r0 + x1]
                val v01 = src[r1 + x0]
                val v11 = src[r1 + x1]
                val top = v00 + (v10 - v00) * wx
                val bot = v01 + (v11 - v01) * wx
                dst[outRow + x] = (top + (bot - top) * wy).coerceIn(0f, 1f)
            }
        }
        return dst
    }
}
