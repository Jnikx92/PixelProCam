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
 * Finché è davanti non si fida dell'avviso "schermo spento": Android può consegnarlo con mezzo minuto di ritardo (visto il 2/1/2027), e
 * ascoltandolo si chiudeva la fotocamera appena aperta con il tasto di accensione. Guarda invece lo schermo nel momento in cui si ferma.
 */
class LockedActivity : MainActivity() {

    private companion object {
        /** Appena aperta, mentre lo schermo si accende, Android può fermarla e farla ripartire: non è uno spegnimento. */
        const val SETTLED_MS = 1_500L
        const val LOOK_MS = 300L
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

    /**
     * Serve solo quando è rimasta dietro alla galleria: spento lo schermo se ne va anche lei. Ad app ferma l'avviso arriva quando la si
     * riapre, un attimo prima che torni davanti: perciò si guarda dopo un po' se davanti c'è lei.
     */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isFront) main.postDelayed({ leaveLock() }, 4_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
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
    override fun leaveLock() = leaveLock(MOST_LOOKS)

    private fun leaveLock(looks: Int) {
        if (isFinishing || isFront) return
        if (isShooting && looks > 0) main.postDelayed({ leaveLock(looks - 1) }, LOOK_MS) else finish()
    }
}
