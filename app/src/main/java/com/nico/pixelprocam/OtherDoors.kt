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
 */
class LockedActivity : MainActivity() {

    /** Da qui si è andati a guardare la foto, o a condividerla: tornando indietro si deve ritrovare la fotocamera. */
    private var visiting = false
    /** È rimasta ferma dietro a un'altra almeno una volta, e da quando è di nuovo davanti. */
    private var stopped = false
    private var resumedMs = 0L

    /**
     * Spento lo schermo sopra il blocco non deve restare niente. Riaccendendolo subito Android può non aver ancora fermato la schermata,
     * e la fotocamera ricompariva. Con uno scatto a metà no: prima la foto, poi ci pensa [onStop].
     */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (isShooting) return
            // Ad app ferma l'avviso arriva solo quando la si riapre, a schermo già acceso, un attimo prima o un attimo dopo che la schermata
            // torna davanti: ascoltandolo subito si chiuderebbe la fotocamera appena aperta. Si aspetta di vedere se davanti c'è lei
            val lit = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true
            val late = lit && stopped && (!isFront || SystemClock.elapsedRealtime() - resumedMs < 5_000L)
            if (late) Handler(Looper.getMainLooper()).postDelayed({ if (!isFront) finish() }, 4_000L) else finish()
        }
    }

    private val isFront: Boolean get() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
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
    }

    override fun onStop() {
        super.onStop()
        stopped = true
        if (!visiting && !isChangingConfigurations) finish()
    }
}
