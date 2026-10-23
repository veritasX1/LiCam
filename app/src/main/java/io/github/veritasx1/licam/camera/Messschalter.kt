package io.github.veritasx1.licam.camera

import android.content.Intent

/**
 * Messschalter für die Bindung im Fotomodus (Michelle 0.8.10: Foto ruckelt auch ohne Glas, Video nicht). Gesetzt per
 * `adb shell am start -n io.github.veritasx1.licam/.MainActivity --ez zsl true --ez glaseffekt false --ez hochaufloesend false
 * --ei sucherbreite 1440 --ei bildrate 30`; ohne Angabe gelten die Werte der App.
 */
object Messschalter {
    /** Zero Shutter Lag aus (Michelle 0.8.11: an 36 % zu späte Sucherbilder, aus 2,8 %; Foto 4080 × 3060, 1,5 statt 1,8 s). */
    var zsl = false
    /** Brechung des Livebilds unter dem Glas. */
    var glaseffekt = true
    var hochaufloesend = true
    var sucherBreite = 0
    var bildrate = 0

    fun lesen(intent: Intent?) {
        val e = intent?.extras ?: return
        if (e.containsKey("zsl")) zsl = e.getBoolean("zsl")
        if (e.containsKey("glaseffekt")) glaseffekt = e.getBoolean("glaseffekt")
        if (e.containsKey("hochaufloesend")) hochaufloesend = e.getBoolean("hochaufloesend")
        if (e.containsKey("sucherbreite")) sucherBreite = e.getInt("sucherbreite")
        if (e.containsKey("bildrate")) bildrate = e.getInt("bildrate")
    }

    override fun toString() = "Messschalter(zsl=$zsl, glaseffekt=$glaseffekt, hochaufloesend=$hochaufloesend, sucherbreite=$sucherBreite, bildrate=$bildrate)"
}
