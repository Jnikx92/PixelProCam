package com.nico.pixelprocam

import android.content.Intent
import android.os.Bundle

/** Aperta da un'altra app che vuole una foto o un video: sta sopra a quell'app, e quando ha finito si chiude. */
class CaptureActivity : MainActivity()

/**
 * Aperta a schermo bloccato: una schermata a parte, perché quella normale resti dietro il blocco. Sta per conto suo, fuori dai recenti,
 * e uscendo si chiude: altrimenti aprendo poi l'app dall'icona ce ne sarebbero due, una sopra l'altra.
 */
class LockedActivity : MainActivity() {

    /** Da qui si è andati a guardare la foto, o a condividerla: tornando indietro si deve ritrovare la fotocamera. */
    private var visiting = false

    @Deprecated("Deprecated in Java")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        visiting = true
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onResume() {
        visiting = false
        super.onResume()
    }

    override fun onStop() {
        super.onStop()
        if (!visiting && !isChangingConfigurations) finish()
    }
}
