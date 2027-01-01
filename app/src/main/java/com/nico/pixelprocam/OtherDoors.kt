package com.nico.pixelprocam

/** Aperta da un'altra app che vuole una foto o un video: sta sopra a quell'app, e quando ha finito si chiude. */
class CaptureActivity : MainActivity()

/** Aperta a schermo bloccato: una schermata a parte, perché quella normale resti dietro il blocco. */
class LockedActivity : MainActivity()
