package com.nico.pixelprocam

import android.os.Handler
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * Quanto resta accesa la fotocamera: quanto la schermata, tranne quando si esce con uno scatto appena partito. Chiuderla subito lo
 * annullava e la foto si perdeva; così resta accesa il tempo di finirlo, mai più di [MOST_MS].
 */
class CameraStay(private val screen: LifecycleOwner, private val handler: Handler, private val shooting: () -> Boolean) : LifecycleOwner {

    private companion object {
        private const val MOST_MS = 3_000L
        private const val LOOK_MS = 40L
    }

    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private var leftAtMs = 0L

    private val leave: Runnable = object : Runnable {
        override fun run() {
            if (shooting() && SystemClock.elapsedRealtime() - leftAtMs < MOST_MS) handler.postDelayed(this, LOOK_MS) else settle()
        }
    }

    init {
        screen.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            handler.removeCallbacks(leave)
            if (event == Lifecycle.Event.ON_STOP && shooting()) {
                leftAtMs = SystemClock.elapsedRealtime()
                handler.postDelayed(leave, LOOK_MS)
            } else {
                settle()
            }
        })
        settle()
    }

    private fun settle() {
        val goal = screen.lifecycle.currentState
        if (registry.currentState == Lifecycle.State.DESTROYED || (goal == Lifecycle.State.DESTROYED && registry.currentState == Lifecycle.State.INITIALIZED)) return
        registry.currentState = goal
    }
}
