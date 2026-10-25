package io.github.veritasx1.licam.camera

import android.content.Intent

/**
 * Messschalter für die Bindung im Fotomodus (Michelle 0.8.10: Foto ruckelt auch ohne Glas, Video nicht). Gesetzt per
 * `adb shell am start -n io.github.veritasx1.licam/.MainActivity --ez zsl true --ez glaseffekt false --ef glassigma 2 --ef glassaettigung 1 --ez hochaufloesend false
 * --ei sucherbreite 1440 --ei bildrate 30 --ez portraetsgm false --ez portraetentzerren true --ez portraetfein false --ez portraetquer false --ei kikerne 2 --ei kifaeden 2 --ez kirest true --ez kimaske false --ef makroein 0.92 --ef makroaus 0.5`; ohne Angabe gelten die Werte der App. Nur mit
 * `am start -S` (beendet die laufende App): sonst holt Android bloß die vorhandene Aufgabe nach vorn, ohne die Extras.
 */
object Messschalter {
    /** Zero Shutter Lag aus (Michelle 0.8.11: an 36 % zu späte Sucherbilder, aus 2,8 %; Foto 4080 × 3060, 1,5 statt 1,8 s). */
    var zsl = false
    /** Brechung des Livebilds unter dem Glas. */
    var glaseffekt = true
    /** Unschärfe unter dem Glas in dp (iOS 27 fast klar, LiLaunch IOS27_KLEIN) und Sättigung (Kyant). */
    var glasSigma = 1.25f
    var glasSaettigung = 1.5f
    var hochaufloesend = true
    /** HDR als echte Belichtungsreihe −2/0/+2 (langsam, für starkes Gegenlicht) statt aus einem −1-EV-Bild. */
    var hdrReihe = false
    /** Breite der HDR+-Bilder (Michelle: 4080 × 3072 nur 15 fps, das bremste den Sucher), 0 = 3264. */
    var hdrBreite = 0
    /**
     * Porträt-Ströme zum Ausprobieren (Michelle 0.8.26: Kamera 3 lehnt Sucher + Foto + Weitwinkel-Analyse ab):
     * 0 = Sucher + Foto (logisch) + Weit (physisch), 1 = Foto auf die physische Hauptkamera, 2 = nur Sucher + Weit.
     */
    var portraetStroeme = 0
    /** Porträt-Tiefe mit Semi-Global Matching über 8 Pfade (Michelles Recherche; aus = nur Blockvergleich wie 0.8.64). */
    var portraetSgm = true
    /**
     * Weitwinkel vor dem Vergleich entzerren (Maßstab + Verzeichnung je Foto geschätzt). Ab Werk aus: die Schätzung hält
     * das Motiv für Hintergrund (Michelle 0.8.71: Maßstab −10 % → rechte Tassenhälfte weich), die Geometrie stimmt laut
     * SIFT-Messung ohne sie auf 0,6 %.
     */
    var portraetEntzerren = false
    /** Querausgleich senkrecht zur Basislinie je Foto (aus = wie 0.8.75). */
    var portraetQuer = true
    /** KI-Tiefe: Kerne 0 alle / 1 kleine / 2 große, Fäden (0 = alle der Auswahl); ab Werk die 6 kleinen (s. ki.cpp). */
    var kiKerne = 1
    var kiFaeden = 6
    /** KI-Tiefe: Restkorrektur Stereo − KI (Michelle 0.8.83: zog den Papierbaum nach hinten) – ab Werk aus. */
    var kiRest = false
    /** Personen-/Vordergrundmaske anwenden (aus = nur messen und loggen). */
    var kiMaskeAn = true
    /** Maske auf den 2 großen Kernen (Michelle 0.8.85: auf den kleinen 1,6 s für 384 × 512). */
    var maskeKerne = 2
    var maskeFaeden = 2
    /** Feinstufe in doppelter Größe (512 px) um den groben Versatz (aus = nur 256 px wie 0.8.66). */
    var portraetFein = true
    /**
     * Makro (K13): ein ab diesem Anteil der Nahgrenze der Hauptkamera (0,92 × 10 dpt ≈ 11 cm am g84), zurück, wenn der
     * Fokuswert des Ultraweitwinkels unter diesen Anteil seines Werts kurz nach dem Wechsel fällt (0,5 ≈ doppelter Abstand).
     */
    var makroEin = 0.92f
    var makroAus = 0.5f
    var sucherBreite = 0
    var bildrate = 0

    fun lesen(intent: Intent?) {
        val e = intent?.extras ?: return
        if (e.containsKey("zsl")) zsl = e.getBoolean("zsl")
        if (e.containsKey("glaseffekt")) glaseffekt = e.getBoolean("glaseffekt")
        if (e.containsKey("glassigma")) glasSigma = e.getFloat("glassigma")
        if (e.containsKey("glassaettigung")) glasSaettigung = e.getFloat("glassaettigung")
        if (e.containsKey("hdrreihe")) hdrReihe = e.getBoolean("hdrreihe")
        if (e.containsKey("hdrbreite")) hdrBreite = e.getInt("hdrbreite")
        if (e.containsKey("portraetstroeme")) portraetStroeme = e.getInt("portraetstroeme")
        if (e.containsKey("portraetsgm")) portraetSgm = e.getBoolean("portraetsgm")
        if (e.containsKey("portraetfein")) portraetFein = e.getBoolean("portraetfein")
        if (e.containsKey("kikerne")) kiKerne = e.getInt("kikerne")
        if (e.containsKey("kifaeden")) kiFaeden = e.getInt("kifaeden")
        if (e.containsKey("kirest")) kiRest = e.getBoolean("kirest")
        if (e.containsKey("kimaske")) kiMaskeAn = e.getBoolean("kimaske")
        if (e.containsKey("maskekerne")) maskeKerne = e.getInt("maskekerne")
        if (e.containsKey("maskefaeden")) maskeFaeden = e.getInt("maskefaeden")
        if (e.containsKey("portraetquer")) portraetQuer = e.getBoolean("portraetquer")
        if (e.containsKey("portraetentzerren")) portraetEntzerren = e.getBoolean("portraetentzerren")
        if (e.containsKey("hochaufloesend")) hochaufloesend = e.getBoolean("hochaufloesend")
        if (e.containsKey("makroein")) makroEin = e.getFloat("makroein")
        if (e.containsKey("makroaus")) makroAus = e.getFloat("makroaus")
        if (e.containsKey("sucherbreite")) sucherBreite = e.getInt("sucherbreite")
        if (e.containsKey("bildrate")) bildrate = e.getInt("bildrate")
    }

    override fun toString() = "Messschalter(zsl=$zsl, glaseffekt=$glaseffekt, glassigma=$glasSigma, glassaettigung=$glasSaettigung, hochaufloesend=$hochaufloesend, hdrreihe=$hdrReihe, hdrbreite=$hdrBreite, portraetstroeme=$portraetStroeme, portraetsgm=$portraetSgm, portraetentzerren=$portraetEntzerren, portraetfein=$portraetFein, portraetquer=$portraetQuer, kikerne=$kiKerne, kifaeden=$kiFaeden, kirest=$kiRest, kimaske=$kiMaskeAn, maskekerne=$maskeKerne, maskefaeden=$maskeFaeden, makroein=$makroEin, makroaus=$makroAus, sucherbreite=$sucherBreite, bildrate=$bildrate)"
}
