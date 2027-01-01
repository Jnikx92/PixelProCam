package com.nico.pixelprocam

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

class HapticHelper(context: Context) {

    var enabled: Boolean = true

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun tick(view: View? = null) = feel(view, HapticFeedbackConstants.CLOCK_TICK, VibrationEffect.EFFECT_TICK)

    fun click(view: View? = null) = feel(view, HapticFeedbackConstants.VIRTUAL_KEY, VibrationEffect.EFFECT_CLICK)

    fun shutter(view: View? = null) = feel(view, HapticFeedbackConstants.LONG_PRESS, VibrationEffect.EFFECT_HEAVY_CLICK)

    fun confirm(view: View? = null) = feel(
        view,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
        VibrationEffect.EFFECT_DOUBLE_CLICK
    )

    /** Una tacca: passando su un numero dello zoom, o da uno stile al prossimo. È quella dei cursori del Pixel. */
    fun notch(view: View) = feel(view, newer(HapticFeedbackConstants.CLOCK_TICK) { HapticFeedbackConstants.SEGMENT_TICK }, VibrationEffect.EFFECT_TICK)

    /** Tacche fitte, più leggere: un cursore che scorre di poco alla volta. */
    fun grain(view: View) =
        feel(view, newer(HapticFeedbackConstants.CLOCK_TICK) { HapticFeedbackConstants.SEGMENT_FREQUENT_TICK }, VibrationEffect.EFFECT_TICK)

    /** Un interruttore: acceso e spento si sentono diversi, come nelle impostazioni del telefono. */
    fun flip(view: View, on: Boolean) = feel(
        view, newer(HapticFeedbackConstants.VIRTUAL_KEY) { if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF },
        VibrationEffect.EFFECT_CLICK
    )

    /** Quelle nate con Android 14, dove ci sono. */
    private inline fun newer(before: Int, tuned: () -> Int): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) tuned() else before

    /**
     * Una vibrazione sola: quella che il telefono ha accordato per quel gesto, o l'effetto semplice dove non c'è una vista a cui chiederla.
     * Prima partivano tutte e due insieme, e la seconda troncava la prima: ogni tacca dello zoom si sentiva sporca.
     */
    private fun feel(view: View?, tuned: Int, plain: Int) {
        if (!enabled) return
        if (view?.performHapticFeedback(tuned, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING) == true) return
        vibrateEffect(VibrationEffect.createPredefined(plain))
    }

    private fun vibrateEffect(effect: VibrationEffect) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build()
                v.vibrate(effect, attrs)
            } else {
                v.vibrate(effect)
            }
        } catch (_: Exception) {
        }
    }
}
