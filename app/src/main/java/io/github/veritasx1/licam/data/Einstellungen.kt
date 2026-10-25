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
    // Einstellungen beibehalten wie am iPhone, ab Werk an, je Bereich abschaltbar (Olaf 25.10.: „einstellungen sollen
    // erhalten bleiben aber das soll der benutzer in den einstellungen abschalten können“)
    var modusBehalten by pref("modus_behalten", true)
    var belichtungBehalten by pref("belichtung_behalten", true)
    var stileBehalten by pref("stile_behalten", true)
    var formatBehalten by pref("format_behalten", true)
    var hdrBehalten by pref("hdr_behalten", true)
    var doppeltBehalten by pref("doppelt_behalten", true)
    var makroBehalten by pref("makro_behalten", true)
    /** Optionale KI-Tiefe fürs Porträt (9a5a9c6a), ab Werk aus; wirkt nur mit einem selbst geladenen Modell. */
    var kiTiefe by pref("ki_tiefe", false)
    /** Optionale Personen-/Vordergrundmaske fürs Porträt (Olaf 25.10. „ja, macht das mit der Personenmaske“), ab Werk aus. */
    var kiMaske by pref("ki_maske", false)
    var qrScannen by pref("qr_scannen", true)
    /** Makrosteuerung (K13): Blume im Sucher, wenn LiCam nah dran aufs Ultraweitwinkel wechselt; ab Werk an wie iOS. */
    var makroSteuerung by pref("makro_steuerung", true)
    var lauterFuerSerie by pref("lauter_serie", false)
    // Ort wie bei anderen Kamera-Apps über die Standortberechtigung des Systems (Olaf 25.10.: „jede kamera app fragt nach
    // dem standort um diese daten zu schreiben“) – abgefragt beim ersten Start, Schalter bleibt zum Abschalten
    var ortsangabe by pref("ortsangabe", true)
    var ausloeserton by pref("ausloeserton", true)
    /** Video mit 60 statt 30 Bildern je Sekunde, wo das Gerät es kann (d71a4216, iPhone: „HD · 60“). */
    var video60 by pref("video_60", false)

    var letzterModus: Modus
        get() = runCatching { Modus.valueOf(prefs.getString("letzter_modus", null) ?: "") }.getOrDefault(Modus.FOTO)
        set(value) = prefs.edit().putString("letzter_modus", value.name).apply()

    var letzteBelichtung: Int
        get() = prefs.getInt("letzte_belichtung", 0)
        set(value) = prefs.edit().putInt("letzte_belichtung", value).apply()

    // als Compose-Zustand: die Formatkapsel zeigte nach dem Tipp weiter „HD RES“ (Michelle 0.8.47)
    private val videoQualitaetZustand = mutableStateOf(runCatching { VideoQualitaet.valueOf(prefs.getString("video_qualitaet", null) ?: "") }.getOrDefault(VideoQualitaet.FHD))
    var videoQualitaet: VideoQualitaet
        get() = videoQualitaetZustand.value
        set(value) { videoQualitaetZustand.value = value; prefs.edit().putString("video_qualitaet", value.name).apply() }

    private val leisten = mutableStateOf(mapOf<Modus, List<Werkzeug>>())

    /** Werkzeuge über dem Rahmen je Modus (iOS 27 „Essentials“); ab Werk nur der Blitz (Live Photo kommt mit K9). */
    fun leiste(modus: Modus): List<Werkzeug> = leisten.value[modus] ?: (prefs.getString("leiste_${modus.name}", null)
        ?.split(',')?.mapNotNull { n -> Werkzeug.entries.firstOrNull { it.name == n } }
        // Video ab Werk mit „Doppelt“ in der Leiste (b1587de4, Olaf: „ich finde "doppel" nicht“)
        ?: if (modus == Modus.VIDEO) GRUND_LEISTE + Werkzeug.DOPPELT else GRUND_LEISTE)

    fun setzeLeiste(modus: Modus, werkzeuge: List<Werkzeug>) {
        leisten.value = leisten.value + (modus to werkzeuge)
        prefs.edit().putString("leiste_${modus.name}", werkzeuge.joinToString(",") { it.name }).apply()
    }

    // Werkzeug-Zustände der Kamera über einen Neustart hinweg (Olaf über Michelle 25.10.: „ja, einstellungen sollen
    // erhalten bleiben“) – HDR, Nacht, Doppelt, Blitz, Format, Stil
    fun wahr(key: String, werk: Boolean) = prefs.getBoolean(key, werk)
    fun setzeWahr(key: String, wert: Boolean) = prefs.edit().putBoolean(key, wert).apply()
    fun zahl(key: String, werk: Float) = prefs.getFloat(key, werk)
    fun setzeZahl(key: String, wert: Float) = prefs.edit().putFloat(key, wert).apply()
    fun text(key: String): String? = prefs.getString(key, null)
    fun setzeText(key: String, wert: String) = prefs.edit().putString(key, wert).apply()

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
