package com.scenacam.app

import android.annotation.TargetApi
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraExtensionSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.ExtensionSessionConfiguration
import android.hardware.camera2.params.OutputConfiguration
import android.os.Build
import android.os.Handler
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor
import kotlin.math.abs

/** O extensie a producătorului (Night Sight, Bokeh) și dimensiunile cu care lucrează. */
data class ExtensionInfo(
    /** Una dintre valorile CameraExtensionCharacteristics.EXTENSION_*. */
    val type: Int,
    val title: String,
    val previewSize: Size,
    val jpegSize: Size,
    /** Extensia acceptă compensarea de expunere (bara de luminozitate). */
    val evSupported: Boolean,
    /** Extensia acceptă zoomul. */
    val zoomSupported: Boolean
)

@TargetApi(31)
object ExtensionSupport {

    const val BOKEH = CameraExtensionCharacteristics.EXTENSION_BOKEH
    const val NIGHT = CameraExtensionCharacteristics.EXTENSION_NIGHT

    /** Întoarce null dacă telefonul nu oferă extensia [type] aplicațiilor terțe. */
    fun query(manager: CameraManager, cameraId: String, type: Int, title: String): ExtensionInfo? {
        if (Build.VERSION.SDK_INT < 31) return null
        return try {
            val ext = manager.getCameraExtensionCharacteristics(cameraId)
            if (!ext.supportedExtensions.contains(type)) return null
            val previews = ext.getExtensionSupportedSizes(type, SurfaceTexture::class.java)
            val jpegs = ext.getExtensionSupportedSizes(type, ImageFormat.JPEG)
            if (previews.isEmpty() || jpegs.isEmpty()) return null

            val fourThree = jpegs.filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f }
            val jpeg = (fourThree.ifEmpty { jpegs }).maxByOrNull { it.width.toLong() * it.height } ?: return null
            val aspect = jpeg.width.toFloat() / jpeg.height
            val preview = previews
                .filter { abs(it.width.toFloat() / it.height - aspect) < 0.02f && it.width <= 1920 && it.height <= 1440 }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: previews.filter { it.width <= 1920 }.maxByOrNull { it.width.toLong() * it.height }
                ?: previews.minByOrNull { it.width.toLong() * it.height }
                ?: return null
            val keys: Set<CaptureRequest.Key<*>> = if (Build.VERSION.SDK_INT >= 33) {
                try {
                    ext.getAvailableCaptureRequestKeys(type)
                } catch (e: Exception) {
                    emptySet()
                }
            } else {
                emptySet()
            }
            ExtensionInfo(
                type,
                title,
                preview,
                jpeg,
                keys.contains(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION),
                keys.contains(CaptureRequest.CONTROL_ZOOM_RATIO)
            )
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Sesiune de cameră care folosește procesarea producătorului (Camera2 Extensions): fotografia
 * iese prelucrată de telefon (Night Sight, fundal estompat), nu de aplicație.
 *
 * Toate metodele se apelează de pe firul camerei.
 */
@TargetApi(31)
class ExtensionSession(
    manager: CameraManager,
    cameraId: String,
    private val info: ExtensionInfo,
    private val handler: Handler,
    private val events: Events
) {

    interface Events {
        fun onExtensionReady()
        fun onExtensionFailed(message: String)

        /** Fotografia nu a putut fi făcută. Reușita se vede prin sosirea imaginii JPEG. */
        fun onExtensionCaptureFailed()

        /** Cadrele au fost făcute și telefonul le prelucrează: poate fi mișcat. */
        fun onExtensionProcessing()
    }

    private val executor = Executor { handler.post(it) }
    private var session: CameraExtensionSession? = null

    /** Setările pe care extensia le acceptă; restul sunt hotărâte de telefon. */
    private val keys: Set<CaptureRequest.Key<*>> = try {
        if (Build.VERSION.SDK_INT >= 33) {
            manager.getCameraExtensionCharacteristics(cameraId).getAvailableCaptureRequestKeys(info.type)
        } else {
            emptySet()
        }
    } catch (e: Exception) {
        emptySet()
    }

    fun open(device: CameraDevice, preview: Surface, jpeg: Surface) {
        try {
            val config = ExtensionSessionConfiguration(
                info.type,
                listOf(OutputConfiguration(preview), OutputConfiguration(jpeg)),
                executor,
                object : CameraExtensionSession.StateCallback() {
                    override fun onConfigured(s: CameraExtensionSession) {
                        session = s
                        events.onExtensionReady()
                    }

                    override fun onConfigureFailed(s: CameraExtensionSession) {
                        events.onExtensionFailed("Modul ${info.title} nu a putut fi pornit")
                    }
                }
            )
            device.createExtensionSession(config)
        } catch (e: Exception) {
            events.onExtensionFailed("Modul ${info.title} nu a putut fi pornit: ${e.message}")
        }
    }

    fun applyPreview(device: CameraDevice, preview: Surface, zoom: Float, evSteps: Int) {
        val s = session ?: return
        try {
            val b = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(preview)
            setZoom(b, zoom)
            setEv(b, evSteps)
            s.setRepeatingRequest(b.build(), executor, object : CameraExtensionSession.ExtensionCaptureCallback() {})
        } catch (e: Exception) {
            // sesiunea a fost închisă între timp
        }
    }

    fun capture(device: CameraDevice, jpeg: Surface, zoom: Float, jpegOrientation: Int, evSteps: Int) {
        val s = session ?: throw IllegalStateException("camera încă pornește")
        val b = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        b.addTarget(jpeg)
        b.set(CaptureRequest.JPEG_QUALITY, 97.toByte())
        b.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
        setZoom(b, zoom)
        setEv(b, evSteps)
        s.capture(b.build(), executor, object : CameraExtensionSession.ExtensionCaptureCallback() {
            override fun onCaptureProcessStarted(session: CameraExtensionSession, request: CaptureRequest) {
                events.onExtensionProcessing()
            }

            override fun onCaptureFailed(session: CameraExtensionSession, request: CaptureRequest) {
                events.onExtensionCaptureFailed()
            }

            override fun onCaptureSequenceAborted(session: CameraExtensionSession, sequenceId: Int) {
                events.onExtensionCaptureFailed()
            }
        })
    }

    fun close() {
        try {
            session?.close()
        } catch (ignored: Exception) {
        }
        session = null
    }

    private fun setEv(b: CaptureRequest.Builder, evSteps: Int) {
        if (evSteps != 0 && keys.contains(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION)) {
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evSteps)
        }
    }

    private fun setZoom(b: CaptureRequest.Builder, zoom: Float) {
        if (Build.VERSION.SDK_INT >= 30 && keys.contains(CaptureRequest.CONTROL_ZOOM_RATIO)) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        }
    }
}
