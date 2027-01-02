package com.nico.pixelprocam

import kotlin.math.abs

/** Un valore attaccato a una molla: quello che dà ai movimenti di Material 3 Expressive il loro piccolo rimbalzo. */
class Spring(var value: Float, private var stiffness: Float, private var damping: Float, private val close: Float = 0.0015f) {
    var target = value
    var speed = 0f

    val still: Boolean get() = value == target && speed == 0f

    fun jump(to: Float) { target = to; value = to; speed = 0f }

    /** Verso [to] con un'altra molla: chi si apre rimbalza un filo, chi si chiude no. */
    fun aim(to: Float, stiffness: Float, damping: Float) {
        this.stiffness = stiffness
        this.damping = damping
        target = to
    }

    /** Un passo di [dt] secondi. Vero se si è mosso. */
    fun step(dt: Float): Boolean {
        if (still) return false
        // Passi corti: con uno solo, lungo, una molla rigida scapperebbe
        var left = dt
        while (left > 0f) {
            val t = minOf(left, 0.008f)
            speed += ((target - value) * stiffness - speed * damping) * t
            value += speed * t
            left -= t
        }
        if (abs(target - value) < close && abs(speed) < close * 14f) { value = target; speed = 0f }
        return true
    }

    companion object {
        /** Cambio di forma e di posto dei tasti. */
        fun quick(value: Float = 0f) = Spring(value, 420f, 24f)

        /**
         * Il passo di tutto ciò che cambia passando da una modalità o da una fotocamera all'altra: barra dello zoom, scritte, scatto. Uguale
         * per tutti, così si muovono insieme; non rimbalza, e dura circa tre decimi.
         */
        const val PASS_K = 300f
        const val PASS_C = 34f
    }
}
