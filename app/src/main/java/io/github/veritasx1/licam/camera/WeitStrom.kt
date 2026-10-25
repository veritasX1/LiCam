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

/**
 * Zweites Auge fürs Porträt (K17): die Weitwinkelkamera als eigenes Camera2-Gerät neben CameraX (Michelles Probe
 * 0.8.28: 0 + 2 laufen getrennt gleichzeitig, Zeitstempel im Mittel 9,8 ms auseinander; die logische Kamera 3 lehnt
 * jede Kombination ab). Hält die Helligkeit der letzten [tiefe] Bilder mit Zeitstempel (auf der Systemuhr, [Uhrabgleich]); [naechstes] sucht das Bild,
 * das dem Foto am nächsten liegt.
 */
class WeitStrom(private val context: Context, private val id: String, private val tiefe: Int = 45) {
    class Bild(val y: ByteArray, val breite: Int, val hoehe: Int, val zeile: Int, val zeit: Long)

    private val faden = HandlerThread("LiCam-Weit").apply { start() }
    private val handler = Handler(faden.looper)
    private val ausfuehrer = Executor { handler.post(it) }
    private var geraet: CameraDevice? = null
    private var leser: ImageReader? = null
    private val bilder = ArrayDeque<Bild>()
    @Volatile var anzahl = 0
        private set
    private val uhr = Uhrabgleich()
    /** Gerät getrennt oder Fehler (z. B. im Hintergrund entzogen) – dann neu starten statt alte Bilder zu liefern. */
    @Volatile var tot = false
        private set

    @SuppressLint("MissingPermission")
    fun starten() {
        val manager = context.getSystemService(CameraManager::class.java)
        val r = ImageReader.newInstance(1280, 960, ImageFormat.YUV_420_888, 3)
        leser = r
        r.setOnImageAvailableListener({ rd ->
            rd.acquireLatestImage()?.use { im ->
                // halbiert (640 × 480) und 1,5 s lang: das Foto-JPEG kommt erst ≈ 0,8 s nach der Aufnahme an, der
                // passende Zeitstempel muss dann noch im Puffer sein (Michelle 0.8.31: Paar lag 0,79 s auseinander)
                val p = im.planes[0]
                val buf = p.buffer
                val b = im.width / 2
                val h = im.height / 2
                val y = ByteArray(b * h)
                val zeile = ByteArray(p.rowStride)
                for (r in 0 until h) {
                    buf.position(r * 2 * p.rowStride)
                    buf.get(zeile, 0, minOf(p.rowStride, buf.remaining()))
                    for (c in 0 until b) y[r * b + c] = zeile[c * 2]
                }
                uhr.bild(im.timestamp)
                synchronized(bilder) {
                    bilder.addLast(Bild(y, b, h, b, uhr.echt(im.timestamp)))
                    while (bilder.size > tiefe) bilder.removeFirst()
                }
                anzahl++
            }
        }, handler)
        runCatching {
            manager.openCamera(id, ausfuehrer, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    geraet = cam
                    cam.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(r.surface)), ausfuehrer,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                val anfrage = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(r.surface) }.build()
                                runCatching { s.setRepeatingRequest(anfrage, null, handler) }.onFailure { Log.w(TAG, "Weit $id: Wiederholung", it) }
                                Log.i(TAG, "Weit $id läuft")
                            }

                            override fun onConfigureFailed(s: CameraCaptureSession) { Log.w(TAG, "Weit $id: Sitzung abgelehnt") }
                        }))
                }

                override fun onDisconnected(cam: CameraDevice) { Log.w(TAG, "Weit $id getrennt"); cam.close(); geraet = null; tot = true }
                override fun onError(cam: CameraDevice, fehler: Int) { Log.w(TAG, "Weit $id Fehler $fehler"); cam.close(); geraet = null; tot = true }
            })
        }.onFailure { Log.w(TAG, "Weit $id öffnen", it) }
    }

    /** Das Bild mit dem Zeitstempel am nächsten an [zeit] (Foto auf der Systemuhr, ns; Bilder sind schon umgerechnet). */
    fun naechstes(zeit: Long): Bild? = synchronized(bilder) { bilder.minByOrNull { kotlin.math.abs(it.zeit - zeit) } }

    /** CameraDevice.close() blockiert – deshalb auf dem eigenen Faden, nicht auf dem UI-Faden. */
    fun stoppen() {
        handler.post {
            runCatching { geraet?.close() }
            geraet = null
            runCatching { leser?.close() }
            leser = null
            faden.quitSafely()
        }
        synchronized(bilder) { bilder.clear() }
    }

    private companion object { const val TAG = "LiCam-Tempo" }
}
