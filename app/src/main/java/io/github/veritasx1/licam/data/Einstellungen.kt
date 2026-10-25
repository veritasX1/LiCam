package io.github.veritasx1.licam.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Aufnahmeart unter dem Auslöser (Recherche 1.2: ab Werk sichtbar „Foto“ und „Video“). */
enum class Modus(val video: Boolean, val titel: Int) {
    // Reihenfolge im Rad von links nach rechts wie iOS (Recherche 2: Zeitlupe/Zeitraffer „nach rechts“ von Foto aus)
    ZEITRAFFER(true, io.github.veritasx1.licam.R.string.mode_timelapse),
    ZEITLUPE(true, io.github.veritasx1.licam.R.string.mode_slomo),
    VIDEO(true, io.github.veritasx1.licam.R.string.mode_video),
    FOTO(false, io.github.veritasx1.licam.R.string.mode_photo),
    // K17: Porträt über Stereo-Tiefe (Beta), nur mit logischer Mehrfachkamera auf der Rückseite
    PORTRAET(false, io.github.veritasx1.licam.R.string.mode_portrait),
    PANO(false, io.github.veritasx1.licam.R.string.mode_pano),
}

/** Blitz wie iOS: Automatisch → Ein → Aus (H-Werkz). */
enum class Blitz { AUTO, EIN, AUS }

/** Seitenverhältnis der Fotos (H-Werkz: 1:1 / 4:3 / 16:9). Breite : Höhe im Hochformat umgekehrt. */
enum class Format(val text: String, val hoch: Float) { QUADRAT("1:1", 1f), VIER_DREI("4:3", 4f / 3f), SECHZEHN_NEUN("16:9", 16f / 9f) }

/** Werkzeuge des Menüs, die auch in der Leiste über dem Rahmen stehen können (iOS 27, K8). */
enum class Werkzeug { BLITZ, TIMER, FORMAT, BELICHTUNG, STILE, NACHT, HDR, DOPPELT }

/** Videoformate, die das Gerät kann, wählt die Kamera; hier nur die Wahl (Recherche 1.6 „Videoformat“). */
enum class VideoQualitaet(val text: String) { HD("HD"), FHD("1080p"), UHD("4K") }

/**
 * Einstellungen › Kamera, soweit 0.1 sie kennt (Recherche Abschnitt 4 und K5). Ab Werk wie iOS, Ortsangabe aus
 * (Wertekompass). Gespeichert in SharedPreferences; Compose liest die Werte als State.
 */
class Einstellungen(context: Context) {
    companion object {
        val GRUND_LEISTE = listOf(Werkzeug.BLITZ)
    }

    private val prefs = context.getSharedPreferences("einstellungen", Context.MODE_PRIVATE)

    var raster by pref("raster", false)
    var wasserwaage by pref("wasserwaage", false)
    /** Räumliche Szene für Fotos mit Tiefe (33ba2718), ab Werk an. */
    var raeumlich by pref("raeumlich", true)
    var frontSpiegeln by pref("front_spiegeln", true)
    var modusBehalten by pref("modus_behalten", false)
    var belichtungBehalten by pref("belichtung_behalten", false)
    var qrScannen by pref("qr_scannen", true)
    var lauterFuerSerie by pref("lauter_serie", false)
    var ortsangabe by pref("ortsangabe", false)
    var ausloeserton by pref("ausloeserton", true)
    /** Video mit 60 statt 30 Bildern je Sekunde, wo das Gerät es kann (d71a4216, iPhone: „HD · 60“). */
    var video60 by pref("video_60", false)

    var letzterModus: Modus
        get() = runCatching { Modus.valueOf(prefs.getString("letzter_modus", null) ?: "") }.getOrDefault(Modus.FOTO)
        set(value) = prefs.edit().putString("letzter_modus", value.name).apply()

    var letzteBelichtung: Int
        get() = prefs.getInt("letzte_belichtung", 0)
        set(value) = prefs.edit().putInt("letzte_belichtung", value).apply()

    var videoQualitaet: VideoQualitaet
        get() = runCatching { VideoQualitaet.valueOf(prefs.getString("video_qualitaet", null) ?: "") }.getOrDefault(VideoQualitaet.FHD)
        set(value) = prefs.edit().putString("video_qualitaet", value.name).apply()

    private val leisten = mutableStateOf(mapOf<Modus, List<Werkzeug>>())

    /** Werkzeuge über dem Rahmen je Modus (iOS 27 „Essentials“); ab Werk nur der Blitz (Live Photo kommt mit K9). */
    fun leiste(modus: Modus): List<Werkzeug> = leisten.value[modus] ?: (prefs.getString("leiste_${modus.name}", null)
        ?.split(',')?.mapNotNull { n -> Werkzeug.entries.firstOrNull { it.name == n } } ?: GRUND_LEISTE)

    fun setzeLeiste(modus: Modus, werkzeuge: List<Werkzeug>) {
        leisten.value = leisten.value + (modus to werkzeuge)
        prefs.edit().putString("leiste_${modus.name}", werkzeuge.joinToString(",") { it.name }).apply()
    }

    /** Ein Wahrheitswert als Compose-State, der sich selbst speichert. */
    private fun pref(key: String, werk: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        private var state = mutableStateOf(prefs.getBoolean(key, werk))
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = state.value
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) {
            state.value = value
            prefs.edit().putBoolean(key, value).apply()
        }
    }
}
