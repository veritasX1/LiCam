package io.github.veritasx1.licam.camera

import android.content.Intent

/**
 * Messschalter für die Bindung im Fotomodus (Michelle 0.8.10: Foto ruckelt auch ohne Glas, Video nicht). Gesetzt per
 * `adb shell am start -n io.github.veritasx1.licam/.MainActivity --ez zsl false --ez hochaufloesend false
 * --ei sucherbreite 1440 --ei bildrate 30`; ohne Angabe gelten die Werte der App.
 */
object Messschalter {
    var zsl = true
    var hochaufloesend = true
    var sucherBreite = 0
    var bildrate = 0

    fun lesen(intent: Intent?) {
        val e = intent?.extras ?: return
        if (e.containsKey("zsl")) zsl = e.getBoolean("zsl")
        if (e.containsKey("hochaufloesend")) hochaufloesend = e.getBoolean("hochaufloesend")
        if (e.containsKey("sucherbreite")) sucherBreite = e.getInt("sucherbreite")
        if (e.containsKey("bildrate")) bildrate = e.getInt("bildrate")
    }

    override fun toString() = "Messschalter(zsl=$zsl, hochaufloesend=$hochaufloesend, sucherbreite=$sucherBreite, bildrate=$bildrate)"
}
