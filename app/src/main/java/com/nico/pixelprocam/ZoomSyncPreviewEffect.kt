package com.nico.pixelprocam

import android.util.Log
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.core.util.Consumer
import java.util.concurrent.Executor

/**
 * Effetto CameraX SOLO sul mirino Foto: a ogni aggiornamento dello schermo mostra il fotogramma e l'ingrandimento decisi
 * da [ZoomSyncModel], e nasconde i cambi di lente. Non tocca ImageCapture: la foto salvata resta quella della fotocamera.
 */
class ZoomSyncPreviewEffect(processor: ZoomSyncPreviewProcessor) : CameraEffect(
    PREVIEW,
    processor.executor,
    processor,
    Consumer { }
)

/** Porta a [ZoomViewfinder] le superfici che CameraX apre e chiude. */
open class ZoomSurfaces(final override val viewfinder: ZoomViewfinder) : SurfaceProcessor, ZoomFollower {

    // Solo thread GL: CameraX chiama tutto qui dentro sull'executor dell'effetto
    private val outputs = HashMap<SurfaceOutput, ZoomViewfinder.Output>()

    val executor: Executor get() = viewfinder.executor
    /** Fotogrammi disegnati: se dopo l'aggancio non cresce, MainActivity passa a una sessione senza effetto. */
    val framesRendered: Long get() = viewfinder.framesRendered

    override fun onInputSurface(request: SurfaceRequest) {
        val size = request.resolution
        val input = viewfinder.openInput(size.width, size.height)
        if (input == null) {
            request.willNotProvideSurface()
            return
        }
        request.provideSurface(input.surface, executor) { viewfinder.closeInput(input) }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        val output = try {
            val recording = (surfaceOutput.targets and CameraEffect.VIDEO_CAPTURE) != 0
            val surface = surfaceOutput.getSurface(executor) {
                if (recording) Log.i("GcamPro", "filmato: CameraX richiede la superficie ${surfaceOutput.hashCode()}")
                closeOutput(surfaceOutput)
                if (recording) Log.i("GcamPro", "filmato: superficie ${surfaceOutput.hashCode()} restituita")
            }
            if (recording) Log.i("GcamPro", "filmato: superficie ${surfaceOutput.hashCode()} ricevuta")
            val size = surfaceOutput.size
            viewfinder.openOutput(surface, size.width, size.height, recording) { out, input ->
                surfaceOutput.updateTransformMatrix(out, input)
            }
        } catch (_: Throwable) {
            null
        }
        if (output == null) surfaceOutput.close() else outputs[surfaceOutput] = output
    }

    open fun release() {
        executor.execute { for (key in outputs.keys.toList()) closeOutput(key) }
        viewfinder.release()
    }

    private fun closeOutput(surfaceOutput: SurfaceOutput) {
        outputs.remove(surfaceOutput)?.let { viewfinder.closeOutput(it) }
        try {
            surfaceOutput.close()
        } catch (_: Throwable) {
        }
    }
}

class ZoomSyncPreviewProcessor : ZoomSurfaces(ZoomViewfinder("GcamPro-ZoomSync"))
