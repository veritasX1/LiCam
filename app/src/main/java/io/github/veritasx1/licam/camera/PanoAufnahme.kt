package io.github.veritasx1.licam.camera

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.camera.core.ImageProxy
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Panorama ohne KI (Recherche K10, H-Pano): Das Gyroskop misst, wie weit das Gerät geschwenkt ist; aus jedem Kamerabild
 * kommt der Streifen aus der Mitte, der dem Schwenk seit dem letzten Bild entspricht, und wird an seiner Stelle
 * eingesetzt (Breite = Winkel × Brennweite in Pixeln). Kippen nach oben/unten verschiebt den Streifen; am Ende wird auf
 * den Bereich zugeschnitten, den alle Streifen abdecken. Hochformat, Schwenk nach rechts oder links ([rechts]).
 */
class PanoAufnahme(
    context: Context,
    /** Brennweite in Pixeln des Analysebilds (lange Seite). */
    private val brennweitePx: Float,
    private val rechts: Boolean,
) : SensorEventListener {
    private val sensoren = context.getSystemService(SensorManager::class.java)
    @Volatile var gieren = 0f
        private set
    @Volatile var nicken = 0f
        private set
    private var letzteZeit = 0L

    private var leinwand: Bitmap? = null
    private var hoehe = 0
    private var rand = 0
    private var x = 0
    private var oben = Int.MIN_VALUE
    private var unten = Int.MAX_VALUE
    @Volatile var fertigAnteil = 0f
        private set
    @Volatile var abweichung = 0f
        private set
    @Volatile var voll = false
        private set
    /** Kleine Vorschau des bisherigen Panoramas (wird beim Einsetzen erneuert). */
    @Volatile var vorschau: Bitmap? = null
        private set
    private var vorschauZaehler = 0

    fun starten() {
        sensoren?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensoren.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (letzteZeit != 0L) {
            val dt = (e.timestamp - letzteZeit) / 1e9f
            // Hochformat: Schwenk um die Längsachse (y), Kippen um die Querachse (x)
            gieren += e.values[1] * dt
            nicken += e.values[0] * dt
        }
        letzteZeit = e.timestamp
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    /** Ein Analysebild (YUV, sensorgedreht). Läuft auf dem Analyse-Faden. */
    fun bild(image: ImageProxy) {
        if (voll) return
        val drehung = image.imageInfo.rotationDegrees
        // Hochformat-Abmessungen des angezeigten Bilds
        val dBreite = if (drehung % 180 == 0) image.width else image.height
        val dHoehe = if (drehung % 180 == 0) image.height else image.width
        if (leinwand == null) {
            hoehe = dHoehe
            rand = (dHoehe * 0.12f).roundToInt()
            val breite = (brennweitePx * MAX_WINKEL).roundToInt().coerceAtMost(MAX_BREITE)
            leinwand = Bitmap.createBitmap(breite, hoehe + 2 * rand, Bitmap.Config.ARGB_8888)
        }
        val l = leinwand!!
        // Betrag des Schwenks: das Vorzeichen des Gyroskops hängt vom Gerät ab, die Richtung gibt der Pfeil vor;
        // zurückschwenken fügt nichts hinzu
        val winkel = abs(gieren)
        val ziel = (winkel * brennweitePx).roundToInt()
        // bis zur halben Bildbreite je Bild: mit höchstens 160 Spalten blieb die Leinwand bei zügigem Schwenk hinter dem
        // Winkel zurück und das Bild wurde gestaucht (Olaf: „hängt die vorschau gestaucht hinterher“)
        val breite = (ziel - x).coerceAtMost(maxOf(MAX_STREIFEN, dBreite / 2))
        abweichung = nicken
        if (breite <= 0) return
        if (x + breite > l.width) { voll = true; return }
        val versatz = (-nicken * brennweitePx).roundToInt().coerceIn(-rand, rand)
        val mitte = dBreite / 2
        // Beim Schwenk nach links wächst das Bild nach links, die Spalten bleiben in Bildrichtung
        val streifen = streifen(image, drehung, mitte - breite / 2, breite, dBreite, dHoehe)
        val zielX = if (rechts) x else l.width - x - breite
        l.setPixels(streifen, 0, breite, zielX, rand + versatz, breite, dHoehe)
        oben = maxOf(oben, rand + versatz)
        unten = minOf(unten, rand + versatz + dHoehe)
        x += breite
        fertigAnteil = x.toFloat() / l.width
        if (++vorschauZaehler % 2 == 0) vorschau = verkleinert()
    }

    /** Senkrechter Streifen [breite] Spalten ab Spalte [von] des angezeigten Bilds als ARGB, zeilenweise. */
    private fun streifen(image: ImageProxy, drehung: Int, von: Int, breite: Int, dBreite: Int, dHoehe: Int): IntArray {
        val y = image.planes[0]
        val u = image.planes[1]
        val v = image.planes[2]
        val yb = y.buffer
        val ub = u.buffer
        val vb = v.buffer
        val out = IntArray(breite * dHoehe)
        for (zeile in 0 until dHoehe) for (s in 0 until breite) {
            val du = von + s
            // angezeigt (du, zeile) → Sensor (sx, sy)
            val (sx, sy) = when (drehung) {
                90 -> zeile to (image.height - 1 - du)
                270 -> (image.width - 1 - zeile) to du
                180 -> (image.width - 1 - du) to (image.height - 1 - zeile)
                else -> du to zeile
            }
            val yy = (yb.get(sy * y.rowStride + sx * y.pixelStride).toInt() and 0xFF).toFloat()
            val ci = (sy / 2) * u.rowStride + (sx / 2) * u.pixelStride
            val cu = (ub.get(ci).toInt() and 0xFF) - 128f
            val cv = (vb.get((sy / 2) * v.rowStride + (sx / 2) * v.pixelStride).toInt() and 0xFF) - 128f
            val r = (yy + 1.402f * cv).toInt().coerceIn(0, 255)
            val g = (yy - 0.344f * cu - 0.714f * cv).toInt().coerceIn(0, 255)
            val b = (yy + 1.772f * cu).toInt().coerceIn(0, 255)
            out[zeile * breite + s] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    /** Kleine Vorschau direkt aus dem genutzten Teil der Leinwand gezeichnet (ohne Zwischenkopie der ganzen Höhe). */
    private fun verkleinert(): Bitmap? {
        val l = leinwand ?: return null
        val genutzt = x.coerceAtLeast(1)
        val h = 120
        val b = (genutzt * h / l.height).coerceAtLeast(1)
        val aus = Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888)
        val links = if (rechts) 0 else l.width - genutzt
        android.graphics.Canvas(aus).drawBitmap(l, android.graphics.Rect(links, 0, links + genutzt, l.height), android.graphics.Rect(0, 0, b, h),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return aus
    }

    /** Fertiges Panorama (zugeschnitten) oder null, wenn kaum geschwenkt wurde. */
    fun beenden(): Bitmap? {
        sensoren?.unregisterListener(this)
        val l = leinwand ?: return null
        if (x < hoehe / 2 || oben >= unten) return null
        val links = if (rechts) 0 else l.width - x
        return Bitmap.createBitmap(l, links, oben, x, unten - oben)
    }

    fun abbrechen() {
        sensoren?.unregisterListener(this)
        leinwand = null
    }

    val abweichungGross get() = abs(abweichung) > 0.06f

    companion object {
        /** Höchstens ≈ 240° wie iOS. */
        private const val MAX_WINKEL = 4.2f
        private const val MAX_BREITE = 12000
        /** Ein zu schneller Schwenk lässt keine Lücke, er wird gedehnt. */
        private const val MAX_STREIFEN = 160
    }
}
