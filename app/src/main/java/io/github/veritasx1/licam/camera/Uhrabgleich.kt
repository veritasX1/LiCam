package io.github.veritasx1.licam.camera

import android.os.SystemClock

/**
 * Rechnet Sensorzeitstempel einer Kamera auf die Systemuhr (elapsedRealtimeNanos) um. Die Uhren zweier getrennt
 * geöffneter Kameras laufen nach dem Fortsetzen auseinander (Michelle, 5fd168ac: Weitwinkel nach 4 min Pause
 * „-278418347 µs neben dem Foto“, der Abstand wuchs genau um die Pausendauer). Versatz = kleinster Abstand Ankunft −
 * Zeitstempel der letzten Bilder (die Verarbeitungszeit schwankt nur nach oben).
 */
class Uhrabgleich(private val fenster: Int = 30) {
    private val werte = LongArray(fenster) { Long.MAX_VALUE }
    private var pos = 0
    @Volatile var versatz: Long = Long.MIN_VALUE
        private set

    /** Bei Ankunft eines Bilds mit Sensorzeit [zeit] aufrufen. */
    @Synchronized
    fun bild(zeit: Long) {
        val v = SystemClock.elapsedRealtimeNanos() - zeit
        // Sprung der Sensoruhr (neue Sitzung): alte Messungen gelten nicht mehr
        if (bekannt && kotlin.math.abs(v - versatz) > 50_000_000L) werte.fill(Long.MAX_VALUE)
        werte[pos] = v
        pos = (pos + 1) % fenster
        versatz = werte.min()
    }

    @Synchronized
    fun zuruecksetzen() {
        werte.fill(Long.MAX_VALUE)
        versatz = Long.MIN_VALUE
    }

    val bekannt get() = versatz != Long.MIN_VALUE && versatz != Long.MAX_VALUE

    /** Sensorzeit → Systemuhr; ohne Messung unverändert. */
    fun echt(zeit: Long) = if (bekannt) zeit + versatz else zeit
}
