package io.github.veritasx1.licam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.util.concurrent.Executor

/**
 * Frontkamera für die Doppelaufnahme (K16; Olaf: „das handy kann front und rückkamera gleichzeitig betreiben“,
 * Michelles Probe 0.8.28: 0 + 1 laufen getrennt gleichzeitig). Eigenes Camera2-Gerät neben CameraX, liefert in die
 * Eingangsfläche des GlasProzessor, der sie als Bild im Bild in Sucher und Video zeichnet.
 */
class FrontStrom(private val context: Context, private val id: String, private val ziel: Surface) {
    private val faden = HandlerThread("LiCam-Front").apply { start() }
    private val handler = Handler(faden.looper)
    private val ausfuehrer = Executor { handler.post(it) }
    private var geraet: CameraDevice? = null

    @SuppressLint("MissingPermission")
    fun starten(): FrontStrom {
        runCatching {
            context.getSystemService(CameraManager::class.java).openCamera(id, ausfuehrer, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    geraet = cam
                    cam.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(ziel)), ausfuehrer,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                val anfrage = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(ziel) }.build()
                                runCatching { s.setRepeatingRequest(anfrage, null, handler) }.onFailure { Log.w(TAG, "Front $id: Wiederholung", it) }
                                Log.i(TAG, "Front $id läuft (Doppelaufnahme)")
                            }

                            override fun onConfigureFailed(s: CameraCaptureSession) { Log.w(TAG, "Front $id: Sitzung abgelehnt") }
                        }))
                }

                override fun onDisconnected(cam: CameraDevice) { Log.w(TAG, "Front $id getrennt"); cam.close(); geraet = null }
                override fun onError(cam: CameraDevice, fehler: Int) { Log.w(TAG, "Front $id Fehler $fehler"); cam.close(); geraet = null }
            })
        }.onFailure { Log.w(TAG, "Front $id öffnen", it) }
        return this
    }

    /** CameraDevice.close() blockiert – deshalb auf dem eigenen Faden, nicht auf dem UI-Faden. */
    fun stoppen() {
        handler.post {
            runCatching { geraet?.close() }
            geraet = null
            faden.quitSafely()
        }
    }

    private companion object { const val TAG = "LiCam-Tempo" }
}
