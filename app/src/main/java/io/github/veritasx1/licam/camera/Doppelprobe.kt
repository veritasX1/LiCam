package io.github.veritasx1.licam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Probe für zwei Kameras zugleich (K16 048d1a84 / K17 9a5a9c6a; Olaf: „eigentlich sollte das betreiben zweier kameras
 * gehen“). Das g84 meldet android.hardware.camera.concurrent nicht, und die logische Kamera 3 lehnt Sucher + Foto +
 * Weitwinkel ab. Hier werden zwei getrennte Camera2-Geräte geöffnet, je ein YUV-Strom 1280 × 960, 4 s lang die Bilder
 * gezählt und die Zeitstempel verglichen. Alles steht in `adb logcat -s LiCam-Doppel`.
 *
 * Start: adb shell am start -n io.github.veritasx1.licam/.MainActivity --es kameraprobe 0+2   (oder 0+1)
 */
object Doppelprobe {
    private const val TAG = "LiCam-Doppel"

    @SuppressLint("MissingPermission")
    fun starten(context: Context, ids: List<String>) {
        val manager = context.getSystemService(CameraManager::class.java)
        val faden = HandlerThread("LiCam-Doppel").apply { start() }
        val handler = Handler(faden.looper)
        val ausfuehrer = Executor { handler.post(it) }
        Log.i(TAG, "Probe ${ids.joinToString("+")}, Kameras ${manager.cameraIdList.joinToString()}, " +
            "gleichzeitig laut System: ${runCatching { manager.concurrentCameraIds.joinToString { it.joinToString("+") } }.getOrDefault("?")}")
        val geraete = ArrayList<CameraDevice>()
        val leser = ArrayList<ImageReader>()
        val zaehler = ids.associateWith { AtomicInteger() }
        val letzte = ids.associateWith { AtomicLong() }
        var abstandSumme = 0L
        var abstandAnzahl = 0
        for (id in ids) {
            val r = ImageReader.newInstance(1280, 960, ImageFormat.YUV_420_888, 4)
            r.setOnImageAvailableListener({ rd ->
                rd.acquireLatestImage()?.use { im ->
                    zaehler[id]?.incrementAndGet()
                    letzte[id]?.set(im.timestamp)
                    // Abstand der Zeitstempel beider Kameras (für Stereo mit eigener Synchronisierung)
                    if (ids.size == 2 && id == ids[1]) {
                        val anderer = letzte[ids[0]]?.get() ?: 0L
                        if (anderer > 0) { abstandSumme += kotlin.math.abs(im.timestamp - anderer); abstandAnzahl++ }
                    }
                }
            }, handler)
            leser += r
            val t0 = android.os.SystemClock.elapsedRealtime()
            runCatching {
                manager.openCamera(id, ausfuehrer, object : CameraDevice.StateCallback() {
                    override fun onOpened(cam: CameraDevice) {
                        geraete += cam
                        Log.i(TAG, "Kamera $id offen nach ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                        val ausgabe = OutputConfiguration(r.surface)
                        cam.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(ausgabe), ausfuehrer,
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    Log.i(TAG, "Kamera $id: Sitzung bereit")
                                    val anfrage = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(r.surface) }.build()
                                    runCatching { s.setRepeatingRequest(anfrage, null, handler) }.onFailure { Log.w(TAG, "Kamera $id: Wiederholung", it) }
                                }

                                override fun onConfigureFailed(s: CameraCaptureSession) {
                                    Log.w(TAG, "Kamera $id: Sitzung abgelehnt")
                                }
                            }))
                    }

                    override fun onDisconnected(cam: CameraDevice) {
                        Log.w(TAG, "Kamera $id getrennt (anderes Gerät/Programm hat sie übernommen?)")
                        cam.close()
                    }

                    override fun onError(cam: CameraDevice, fehler: Int) {
                        val name = when (fehler) {
                            ERROR_CAMERA_IN_USE -> "CAMERA_IN_USE"
                            ERROR_MAX_CAMERAS_IN_USE -> "MAX_CAMERAS_IN_USE"
                            ERROR_CAMERA_DISABLED -> "CAMERA_DISABLED"
                            ERROR_CAMERA_DEVICE -> "CAMERA_DEVICE"
                            ERROR_CAMERA_SERVICE -> "CAMERA_SERVICE"
                            else -> "$fehler"
                        }
                        Log.w(TAG, "Kamera $id Fehler $name")
                        cam.close()
                    }
                })
            }.onFailure { Log.w(TAG, "Kamera $id öffnen", it) }
        }
        handler.postDelayed({
            Log.i(TAG, "Ergebnis nach 4 s: " + ids.joinToString { "Kamera $it ${zaehler[it]?.get()} Bilder" } +
                if (abstandAnzahl > 0) ", Zeitstempel-Abstand im Mittel ${abstandSumme / abstandAnzahl / 1000} µs" else "")
            geraete.forEach { runCatching { it.close() } }
            leser.forEach { runCatching { it.close() } }
            faden.quitSafely()
        }, 4000)
    }
}
