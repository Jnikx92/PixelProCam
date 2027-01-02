package com.nico.pixelprocam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle

/** Aperta da un'altra app che vuole una foto o un video: sta sopra a quell'app, e quando ha finito si chiude. */
class CaptureActivity : MainActivity()

/**
 * Aperta a schermo bloccato: una schermata a parte, perché quella normale resti dietro il blocco. Sta per conto suo, fuori dai recenti,
 * e uscendo si chiude: altrimenti aprendo poi l'app dall'icona ce ne sarebbero due, una sopra l'altra.
 *
 * Spento lo schermo se ne va. L'avviso "schermo spento" però Android può consegnarlo con mezzo minuto di ritardo (visto il 2/1/2027), e
 * credendogli si chiudeva la fotocamera appena aperta con il tasto di accensione: vale solo se in quel momento lo schermo è spento davvero.
 */
class LockedActivity : MainActivity() {

    private companion object {
        /** Appena aperta, mentre lo schermo si accende, Android può fermarla e farla ripartire: non è uno spegnimento. */
        const val SETTLED_MS = 1_500L
        const val LOOK_MS = 300L
        /** Entro quanto arriva, al massimo, il secondo di due colpi al tasto di accensione. */
        const val TWICE_MS = 900L
        /** Uno scatto di notte può volerci qualche secondo: la foto si aspetta, ma non per sempre. */
        const val MOST_LOOKS = 30
    }

    private val main = Handler(Looper.getMainLooper())
    /** Da qui si è andati a guardare la foto, o a condividerla: tornando indietro si deve ritrovare la fotocamera. */
    private var visiting = false
    private var resumedMs = 0L
    /** Lo schermo si è spento mentre c'era lei davanti. */
    private var slept = false

    private val isFront: Boolean get() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private val isLit: Boolean get() = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false

    /** Quando la si è chiesta l'ultima volta: aperta, o richiamata con due colpi al tasto di accensione. */
    private var askedMs = 0L

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val now = SystemClock.elapsedRealtime()
            when {
                // Si aspetta un attimo: se era il primo di due colpi, la si sta richiedendo
                !isLit -> main.postDelayed({ if (askedMs < now) leaveLock(MOST_LOOKS, evenInFront = true) }, TWICE_MS)
                // Avviso vecchio. Ad app ferma arriva quando la si riapre, un attimo prima che torni davanti: si guarda dopo un po' se c'è lei
                !isFront -> main.postDelayed({ leaveLock() }, 4_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        askedMs = SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        visiting = true
        // Accanto e non sopra: con la galleria sopra, la volta dopo dal blocco la fotocamera non si apriva più. Indietro torna qui lo stesso
        if (requestCode < 0) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onResume() {
        visiting = false
        resumedMs = SystemClock.elapsedRealtime()
        super.onResume()
        // Riacceso subito, prima che Android la fermasse del tutto: davanti deve esserci il blocco, non la fotocamera
        if (slept && !isShooting) finish()
        slept = false
    }

    /** Due colpi al tasto di accensione con la fotocamera già aperta: il primo spegne, il secondo la richiede. Resta. */
    override fun onNewIntent(intent: Intent) {
        slept = false
        askedMs = SystemClock.elapsedRealtime()
        super.onNewIntent(intent)
    }

    override fun onPause() {
        slept = !isLit && SystemClock.elapsedRealtime() - resumedMs > SETTLED_MS
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!visiting && !isChangingConfigurations) leaveLock()
    }

    /** Si chiude, ma prima lascia finire lo scatto in corso: chiudendo subito la foto andrebbe persa. */
    override fun leaveLock() = leaveLock(MOST_LOOKS, evenInFront = false)

    private fun leaveLock(looks: Int, evenInFront: Boolean) {
        if (isFinishing || (isFront && !evenInFront)) return
        if (isShooting && looks > 0) main.postDelayed({ leaveLock(looks - 1, evenInFront) }, LOOK_MS) else finish()
    }
}
