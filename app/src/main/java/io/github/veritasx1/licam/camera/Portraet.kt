package io.github.veritasx1.licam.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Porträt über Stereo-Tiefe ohne KI (K17, Beta; Olaf 25.10.: „ja, macht beides, erst stereo“). Hauptkamera und
 * Ultraweitwinkel sehen dieselbe Szene aus wenigen Millimetern Abstand; was nah ist, verschiebt sich zwischen beiden
 * Bildern stärker als der Hintergrund. Daraus entsteht eine grobe Tiefenkarte (Blockvergleich in kleiner Auflösung),
 * die am Hauptbild entlang seiner Kanten geglättet wird (geführter Filter). Die Unschärfe rechnet [PortraetGpu].
 *
 * Grenzen (Hilfe, Michelle 9a5a9c6a): Haare und feine Ränder, Bewegung zwischen den Bildern (Synchronisierung nur
 * ungefähr), gut zwischen 0,5 und 2 m.
 */
object Portraet {
    /** Breite der Tiefenkarte; die Höhe folgt dem Seitenverhältnis des Hauptbilds. */
    const val TIEFE_BREITE = 256
    // vorn bis 0,30: das Motiv begrenzt seit 0.8.77 die Vordergrund-Schwelle (Michelle 0.8.79: Spanne bis 1,00, untere
    // Kartonfront bei Deckel 0,20 voll weich)
    private const val ZONE_VORN_MAX = 0.30f

    /**
     * Ergebnis: Nähe 0 (Hintergrund) … 1 (am nächsten) je Punkt der kleinen Karte, dazu die Nähe am Fokuspunkt und die
     * Schärfezone um ihn (Nähe-Abstand, der noch ganz scharf bleibt) nach vorn und nach hinten.
     */
    class Tiefe(val breite: Int, val hoehe: Int, val naehe: FloatArray, val fokus: Float, val zoneVorn: Float = 0.10f, val zoneHinten: Float = 0.06f)

    /**
     * Geometrie aus den Kameradaten: welcher Mittelausschnitt des Weitwinkelbilds dem Hauptbild entspricht (Anteil der
     * Breite/Höhe) und in welche Richtung die Basislinie im Bild zeigt (Einheitsvektor, Sensorkoordinaten).
     */
    class Geometrie(val anteil: Float, val richtungX: Float, val richtungY: Float, val quer: Int = 2, val nahSeite: Int = 0)

    /**
     * [haupt]: JPEG der Hauptkamera (Sensorlage, unrotiert). [weit]: Helligkeit eines Ausschnitts des Weitwinkelbilds
     * (Zeile für Zeile, [weitBreite] × [weitHoehe], ab [ox]/[oy] in einem Bild von [vollBreite] × [vollHoehe], gleiche
     * Sensorlage). [fokusX]/[fokusY]: Fokuspunkt als Anteil 0…1 im Hauptbild.
     */
    fun tiefe(
        haupt: ByteArray, weit: ByteArray, weitBreite: Int, weitHoehe: Int, weitZeile: Int, g: Geometrie, fokusX: Float, fokusY: Float,
        ox: Int = 0, oy: Int = 0, vollBreite: Int = weitBreite, vollHoehe: Int = weitHoehe,
        // läuft parallel ([KiTiefe] auf eigenem Faden); erst kurz vor der Fusion abgewartet (0.8.82 wartete schon beim
        // Aufruf – Michelle: Tiefe +527 ms bei 585 ms KI)
        ki: java.util.concurrent.Future<Triple<FloatArray, Int, Int>?>? = null,
        // Vordergrundmaske (MODNet, [KiTiefe.maske]), ebenfalls parallel
        maske: java.util.concurrent.Future<Triple<FloatArray, Int, Int>?>? = null,
        // Fokus selbst gesetzt (Tipp)? Sonst darf die Maske den Fokus aufs freigestellte Motiv legen (iPhone: Porträt
        // stellt auf die erkannte Person scharf; Michelle 0.8.85: Bildmitte lag neben dem Einhorn, Maske wirkungslos)
        fokusGetippt: Boolean = false,
    ): Tiefe? {
        // Hauptbild klein entpacken (8–16-fach), dann auf die Kartenbreite
        val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(haupt, 0, haupt.size, grenzen)
        if (grenzen.outWidth <= 0) return null
        val probe = Integer.highestOneBit(max(1, grenzen.outWidth / (TIEFE_BREITE * 2)))
        val roh = BitmapFactory.decodeByteArray(haupt, 0, haupt.size, BitmapFactory.Options().apply { inSampleSize = probe }) ?: return null
        val w = TIEFE_BREITE
        val h = (TIEFE_BREITE * roh.height / roh.width.toFloat()).roundToInt().coerceAtLeast(8)
        fun helligkeit(bw: Int, bh: Int): FloatArray {
            val klein = Bitmap.createScaledBitmap(roh, bw, bh, true)
            val px = IntArray(bw * bh).also { klein.getPixels(it, 0, bw, 0, 0, bw, bh) }
            if (klein !== roh) klein.recycle()
            return FloatArray(bw * bh) { i -> val p = px[i]; (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)) / 255f }
        }
        val a = helligkeit(w, h)
        // Feinstufe in doppelter Größe, wenn das Weitwinkel dort noch echte Bildpunkte liefert (≥ 1,5 je Feinpunkt)
        val mitFein = Messschalter.portraetFein && vollBreite * g.anteil >= 2 * w * 1.5f && roh.width >= 2 * w
        val aFein = if (mitFein) helligkeit(2 * w, 2 * h).also { normieren(it) } else null
        roh.recycle()

        // Weitwinkel: Mittelausschnitt auf das Bildfeld der Hauptkamera, bilinear auf dieselbe Größe. [korr] entzerrt
        // dabei Maßstab und Verzeichnung (siehe [entzerrung]), in halben Bildbreiten je Bildpunkt des Hauptbilds
        // Höhe aus dem Seitenverhältnis des HAUPTbilds: bei 16:9-Fotos (4080 × 2296) aus dem 4:3-Weitwinkel war sie um
        // ein Drittel zu groß (Michelles Bildpaar 88783: senkrechter Maßstab 0,277 statt 0,202) – Fehler wachsend zu
        // beiden Rändern, im Hochformat links und rechts
        val ausB = vollBreite * g.anteil
        val ausH = ausB * h / w
        // Lage des Mittelausschnitts im gespeicherten Teilbild
        val x0 = (vollBreite - ausB) / 2f - ox
        val y0 = (vollHoehe - ausH) / 2f - oy
        // [quer]: Querausgleich c0 + c1·u + c2·v senkrecht zur Basislinie (siehe [querAusgleich])
        fun weitAbtasten(bw: Int, bh: Int, korr: FloatArray?, quer: FloatArray? = null): FloatArray {
            val b = FloatArray(bw * bh)
            val halb = bw / 2f
            for (y in 0 until bh) for (x in 0 until bw) {
                var px = x + 0.5f; var py = y + 0.5f
                val u = (px - bw / 2f) / halb; val v = (py - bh / 2f) / halb
                if (korr != null) {
                    val f = korr[2] + korr[3] * (u * u + v * v)
                    px += (korr[0] + f * u) * halb; py += (korr[1] + f * v) * halb
                }
                if (quer != null) {
                    val q = (quer[0] + quer[1] * u + quer[2] * v) * halb
                    px += -g.richtungY * q; py += g.richtungX * q
                }
                val sx = (x0 + px * ausB / bw - 0.5f).coerceIn(0f, weitBreite - 1.001f)
                val sy = (y0 + py * ausH / bh - 0.5f).coerceIn(0f, weitHoehe - 1.001f)
                val ix = sx.toInt(); val iy = sy.toInt()
                val fx = sx - ix; val fy = sy - iy
                fun l(xx: Int, yy: Int) = (weit[yy * weitZeile + xx].toInt() and 0xFF) / 255f
                b[y * bw + x] = (l(ix, iy) * (1 - fx) + l(ix + 1, iy) * fx) * (1 - fy) + (l(ix, iy + 1) * (1 - fx) + l(ix + 1, iy + 1) * fx) * fy
            }
            return b
        }
        // Helligkeit angleichen (andere Belichtung/Optik): beide auf Mittelwert 0, Streuung 1
        normieren(a)
        // Vorlauf in halber Größe: Verzeichnung und Maßstab des Weitwinkels schätzen (das g84 meldet keine Verzeichnung;
        // Michelle 0.8.65: linkes Viertel über die volle Höhe als „nah“ scharf – der Scheinversatz der Tonnenverzeichnung
        // zeigt links in die eine, rechts in die andere Richtung)
        val t0 = android.os.SystemClock.elapsedRealtime()
        val korr = if (Messschalter.portraetEntzerren) entzerrung(a, w, h) { bw, bh -> weitAbtasten(bw, bh, null).also { normieren(it) } } else null
        // Querausgleich (Michelle 0.8.75, Bildpaar 88792: quer zur Basislinie 2,6 % Maßstab daneben → unten ≈ 4 px,
        // Suche quer nur ±2, Kartonfront nie getroffen); quer gibt es keine Parallaxe, also schätzbar trotz Motiv
        val querKorr = if (Messschalter.portraetQuer) querAusgleich(a, w, h, g.richtungX, g.richtungY) { bw, bh -> weitAbtasten(bw, bh, korr).also { normieren(it) } } else null
        val b = weitAbtasten(w, h, korr, querKorr)
        normieren(b)
        android.util.Log.i("LiCam-Tempo", "Porträt: Entzerrung ${korr?.joinToString(" / ") { "%.4f".format(it) } ?: "aus"}, Querausgleich ${querKorr?.joinToString(" / ") { "%.4f".format(it) } ?: "aus"} in ${android.os.SystemClock.elapsedRealtime() - t0} ms")

        // Blockvergleich entlang der Basislinie, dazu ±quer (Ausrichtung nur ungefähr bekannt); ±20 (Tasse in ≈ 40 cm
        // hat am Bildpaar 88783 schon 12–13)
        val reichweite = (w * 0.08f).roundToInt().coerceAtLeast(6)
        val quer = g.quer
        val block = 3   // Fenster 7 × 7
        // Blockvergleich entlang einer Achse (±quer), auf 4 Fäden verteilt (Michelle 0.8.31: 10 s); liefert Bestkosten und
        // Versatz. Die Kosten je Versatz (bestes quer) bleiben als Würfel stehen: daraus der Versatz auf Bruchteile eines
        // Bildpunkts (Parabel durch die Nachbarn, wie Pixel 2) – bei 256 px Breite trennen 1 m und unendlich nur ≈ 2 px
        // Ist die Seite der Nähe bekannt (g84: immer +, alle Logs seit 0.8.71), reicht −4 … +reichweite statt ±reichweite
        // (25 statt 41 Stufen für Suche und SGM; Michelle 0.8.77: bis zur Gegenprüfung 0,6 s); die Gegenprüfung spiegelt
        fun suche(ref: FloatArray, ziel: FloatArray, rx: Float, ry: Float, quer: Int, mitSgm: Boolean = true, seite: Int = 0): Pair<FloatArray, FloatArray> {
            val dMin = if (seite > 0) -4 else -reichweite
            val dMax = if (seite < 0) 4 else reichweite
            val anzahl = dMax - dMin + 1
            val wuerfel = Array(anzahl) { FloatArray(w * h) { Float.MAX_VALUE } }
            (0 until anzahl).chunked((anzahl + 3) / 4).map { teil ->
                java.util.concurrent.CompletableFuture.runAsync {
                    val kosten = FloatArray(w * h)
                    val zeile = FloatArray(w * h)
                    for (di in teil) for (q in -quer..quer) {
                        val d = di + dMin
                        val dx = (d * rx - q * ry).roundToInt()
                        val dy = (d * ry + q * rx).roundToInt()
                        for (y in 0 until h) {
                            val yy = (y + dy).coerceIn(0, h - 1)
                            for (x in 0 until w) {
                                val xx = (x + dx).coerceIn(0, w - 1)
                                kosten[y * w + x] = abs(ref[y * w + x] - ziel[yy * w + xx])
                            }
                        }
                        kasten(kosten, zeile, w, h, block)
                        val c = wuerfel[di]
                        for (i in 0 until w * h) if (kosten[i] < c[i]) c[i] = kosten[i]
                    }
                }
            }.forEach { it.get() }
            if (mitSgm && Messschalter.portraetSgm) sgm(wuerfel, anzahl, w, h, ref)
            val best = FloatArray(w * h) { Float.MAX_VALUE }
            val versatz = FloatArray(w * h)
            for (i in 0 until w * h) {
                var bi = 0
                for (di in 0 until anzahl) if (wuerfel[di][i] < wuerfel[bi][i]) bi = di
                val c0 = wuerfel[bi][i]
                var fein = 0f
                if (bi in 1 until anzahl - 1) {
                    val cm = wuerfel[bi - 1][i]; val cp = wuerfel[bi + 1][i]
                    val nenner = cm - 2 * c0 + cp
                    if (nenner > 1e-6f) fein = ((cm - cp) / (2 * nenner)).coerceIn(-0.5f, 0.5f)
                }
                best[i] = c0
                versatz[i] = bi + dMin + fein
            }
            return best to versatz
        }
        // Welche Achse ist die Basislinie? Mit Kalibrierung (g84, Michelles Dump 25.10.: 12,8 mm, 6,6° schräg, gleiche
        // Drehung, Hauptpunkte mittig) gilt sie; ohne (quer > 4) beide Achsen rechnen, die mit den geringeren Kosten gilt
        // (Michelle 0.8.55: entlang der falschen Achse entstehen waagerechte Streifen).
        // mit KI ohne SGM: die Kanten kommen von der KI, die Stereo-Suche liefert nur Maßstab und Lage (≈ 0,3 s)
        val (bestA, versA) = suche(a, b, g.richtungX, g.richtungY, quer, mitSgm = ki == null, seite = g.nahSeite)
        val achseA = if (quer <= 4) true else {
            val (bestB, _) = suche(a, b, -g.richtungY, g.richtungX, quer)
            bestA.average() <= bestB.average()
        }
        val (rx, ry) = if (achseA) g.richtungX to g.richtungY else -g.richtungY to g.richtungX
        val versatz = if (achseA) versA else suche(a, b, rx, ry, quer).second
        // Feinstufe: in doppelter Größe nur ±2 um den groben Versatz (×2) suchen, Ergebnis je 2 × 2 gemittelt zurück –
        // doppelte Auflösung der Disparität für einen Bruchteil der Zeit einer vollen Suche
        if (aFein != null) {
            val t1 = android.os.SystemClock.elapsedRealtime()
            val bFein = weitAbtasten(2 * w, 2 * h, korr, querKorr).also { normieren(it) }
            verfeinern(aFein, bFein, versatz, w, h, rx, ry)
            android.util.Log.i("LiCam-Tempo", "Porträt: Feinstufe ${2 * w} px in ${android.os.SystemClock.elapsedRealtime() - t1} ms")
        }
        // Links-rechts-Prüfung: dieselbe Suche vom Weitwinkel aus. Wo beide Richtungen nicht zusammenpassen, sieht nur
        // eine Kamera die Stelle (Verdeckungsrand neben dem Motiv) oder der Vergleich hat sich verlaufen (Michelle,
        // Tassentest 0.8.59: rechtes Tassendrittel weich, Schatten über die Kante)
        // Gegenprüfung ohne SGM: sie soll nur Fehlvergleiche und Verdeckung erkennen (Michelle 0.8.74: Tiefe 1,45 s, SGM
        // je Suche ≈ 0,3 s)
        val tSuche = android.os.SystemClock.elapsedRealtime()
        val zurueck = suche(b, a, rx, ry, quer, mitSgm = false, seite = if (achseA) -g.nahSeite else 0).second
        android.util.Log.i("LiCam-Tempo", "Porträt: Gegenprüfung ${android.os.SystemClock.elapsedRealtime() - tSuche} ms, bis hier ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        val stimmig = BooleanArray(w * h) { i ->
            val x = i % w; val y = i / w
            val d = versatz[i]
            val xx = (x + d * rx).roundToInt().coerceIn(0, w - 1); val yy = (y + d * ry).roundToInt().coerceIn(0, h - 1)
            abs(d + zurueck[yy * w + xx]) <= 1f
        }
        android.util.Log.i("LiCam-Tempo", "Porträt: Achse ${if (achseA) "laut Kalibrierung" else "quer dazu"}, stimmig ${"%.0f".format(stimmig.count { it } * 100f / (w * h))} %")

        // Hintergrund = typischer Versatz am Bildrand (oben und seitlich). Nähe = BETRAG des Abstands davon: ein nahes
        // Objekt liegt physikalisch immer auf derselben Seite der Unendlich-Verschiebung; die frühere Ausrichtung nach der
        // Bildmitte kippte die ganze Tiefe, wenn das Motiv klein oder nicht mittig war (Michelle: „falsch herum“)
        val rand = ArrayList<Float>()
        for (y in 0 until h) for (x in 0 until w) if (x < w / 8 || x > w * 7 / 8 || y < h / 8) rand += versatz[y * w + x]
        rand.sort()
        var fern = rand.getOrElse(rand.size / 2) { 0f }
        // Verlässlichkeit: der Blockvergleich ist nur dort eindeutig, wo das Bild ENTLANG der Suchrichtung Struktur hat.
        // Auf glatten Flächen und an Kanten parallel zur Suchrichtung (Aperturproblem) liefert er Zufall bzw. Streifen
        // (Michelle, Tassentest 0.8.57: waagerechte Zeilen an senkrechten Kanten). Solche Stellen sind UNBEKANNT – nicht
        // Hintergrund (sonst wurden die glatten Kleckse auf der Tasse weich) – und werden aus den Nachbarn gefüllt.
        val gradient = FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            val xa = (x + rx * 1.5f).roundToInt().coerceIn(0, w - 1); val ya = (y + ry * 1.5f).roundToInt().coerceIn(0, h - 1)
            val xb = (x - rx * 1.5f).roundToInt().coerceIn(0, w - 1); val yb = (y - ry * 1.5f).roundToInt().coerceIn(0, h - 1)
            abs(a[ya * w + xa] - a[yb * w + xb])
        }
        val tmp = FloatArray(w * h)
        kasten(gradient, tmp, w, h, block)
        // Vorzeichen: ein nahes Ding verschiebt sich physikalisch immer zur selben Seite der Unendlich-Verschiebung. Die
        // Seite ergibt sich aus der Mehrheit der verlässlichen, deutlich versetzten Stellen; Treffer auf der falschen Seite
        // sind Fehlvergleiche (Wiederholmuster, Verdeckung) und zählen als unbekannt.
        var plus = 0; var minus = 0
        for (i in 0 until w * h) if (stimmig[i] && gradient[i] > 0.35f) {
            val d = versatz[i] - fern
            if (d >= 2f) plus++ else if (d <= -2f) minus++
        }
        val seite = if (g.nahSeite != 0) g.nahSeite.toFloat() else if (plus >= minus) 1f else -1f
        // Ist die Seite bekannt, ist der Hintergrund das ferne Ende der verlässlichen Versätze (10. Perzentil zur fernen
        // Seite) statt des Rand-Medians: der zog sich auf nahe Dinge am Rand (Michelle, Einhorn-Paar 88813: rechts der
        // Tisch +8, links das Regal −1, Median +3 bzw. 7,4 nach der Feinstufe → das Einhorn galt als Hintergrund)
        if (g.nahSeite != 0) {
            val verl = ArrayList<Float>()
            for (i in 0 until w * h) if (stimmig[i] && gradient[i] > 0.35f) verl += versatz[i] * seite
            if (verl.size > w * h / 50) {
                verl.sort()
                fern = verl[verl.size / 10] * seite
            }
        }
        android.util.Log.i("LiCam-Tempo", "Porträt: nah = ${if (seite > 0) "+" else "−"} ($plus / $minus), fern ${"%.2f".format(fern)} px")
        // Optionale KI-Tiefe ([KiTiefe], Olaf 25.10. Weg 2): relative Disparität mit sauberen Kanten, aber unbekanntem
        // Maßstab. Robust an die verlässlichen Stereo-Versätze angepasst (versatz ≈ s·ki + t), gilt sie dann überall –
        // Kopf und Schrank in 70 cm / 1–2 m liegen in der Stereo-Karte nur ≈ 0,8 px auseinander (Michelle, Personentest)
        val kiKarte = ki?.let { val tk = android.os.SystemClock.elapsedRealtime(); it.get().also { _ -> android.util.Log.i("LiCam-Tempo", "KI-Tiefe: auf sie gewartet ${android.os.SystemClock.elapsedRealtime() - tk} ms") } }
        val mitKi = kiKarte != null && kiAnpassen(kiKarte, versatz, w, h, BooleanArray(w * h) { stimmig[it] && gradient[it] > 0.35f }, seite)
        val rohNaehe = FloatArray(w * h) { i -> maxOf(0f, (versatz[i] - fern) * seite) }
        val gewicht = FloatArray(w * h) { i ->
            if (mitKi || gradient[i] > 0.35f && stimmig[i] && (versatz[i] - fern) * seite > -1.5f) 1f else 0f
        }
        // Auffüllen per normierter Faltung mit wachsendem Radius, geführt von der Helligkeit des Hauptbilds: Wert =
        // Σ(Nähe · Gewicht · Ähnlichkeit) / Σ(Gewicht · Ähnlichkeit). Nur ähnlich helle Nachbarn füllen – die weiße Tasse
        // also von ihren eigenen Kanten her, nicht vom Hintergrund daneben (Michelle 0.8.59: Radius 15 zog Hintergrund rein)
        val naehe = rohNaehe.copyOf()
        val aehnlich = FloatArray(256) { k -> val d = k / 64f; kotlin.math.exp(-d * d / (2 * 0.25f * 0.25f)) }
        // zuletzt (60) ohne Helligkeitsführung, damit keine Stelle leer bleibt
        for ((r, gefuehrt) in listOf(3 to true, 7 to true, 15 to true, 30 to true, 60 to false)) {
            val schritt = max(1, r / 4)
            val altN = naehe.copyOf()
            val altG = gewicht.copyOf()
            // Zeilen auf 4 Fäden (Michelle 0.8.62: Tiefe 722 ms); jeder Bildpunkt schreibt nur sich, gelesen wird altN/altG
            (0 until 4).map { teil -> java.util.concurrent.CompletableFuture.runAsync {
            for (y in teil until h step 4) for (x in 0 until w) {
                val i = y * w + x
                if (altG[i] >= 1f) continue
                var z = 0f; var n = 0f
                var j = -r
                while (j <= r) {
                    val yy = y + j
                    if (yy in 0 until h) {
                        var k = -r
                        while (k <= r) {
                            val xx = x + k
                            if (xx in 0 until w) {
                                val q = yy * w + xx
                                val gq = altG[q]
                                if (gq > 0f) {
                                    val wq = if (gefuehrt) gq * aehnlich[(abs(a[i] - a[q]) * 64f).toInt().coerceAtMost(255)] else gq
                                    z += altN[q] * wq; n += wq
                                }
                            }
                            k += schritt
                        }
                    }
                    j += schritt
                }
                if (n > 0.05f) {
                    naehe[i] = z / n
                    gewicht[i] = maxOf(altG[i], (n / 8f).coerceAtMost(0.99f))
                }
            }
            } }.forEach { it.get() }
        }
        android.util.Log.i("LiCam-Tempo", "Porträt: Auffüllen fertig nach ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        val hoechst = naehe.copyOf().also { it.sort() }.let { it[(it.size * 0.98f).toInt().coerceAtMost(it.size - 1)] }.coerceAtLeast(1f)
        for (i in naehe.indices) naehe[i] = (naehe[i] / hoechst).coerceIn(0f, 1f)

        // Ausreißer weg (Median 5 × 5), dann an den Kanten des Hauptbilds ausrichten (geführter Filter)
        val ruhig = median5(naehe, w, h)
        val fein = gefuehrt(a, ruhig, w, h, 6, 1e-3f)
        for (i in fein.indices) fein[i] = fein[i].coerceIn(0f, 1f)
        var fx = (fokusX * w).roundToInt().coerceIn(0, w - 1)
        var fy = (fokusY * h).roundToInt().coerceIn(0, h - 1)
        var fokus = median(fein, w, h, fx, fy, max(2, w / 24))
        maske?.let { f ->
            val tm = android.os.SystemClock.elapsedRealtime()
            f.get()?.let { m -> maskeAnwenden(m, fein, w, h, fx, fy, fokus, fokusGetippt)?.let { (nf, nx, ny) -> fokus = nf; fx = nx; fy = ny } }
            android.util.Log.i("LiCam-Tempo", "KI-Maske: auf sie gewartet ${android.os.SystemClock.elapsedRealtime() - tm} ms")
        }
        val (vorn, hinten) = motivSpanne(fein, w, h, fx, fy, fokus)
        android.util.Log.i("LiCam-Tempo", "Porträt: Schärfezone vorn ${"%.2f".format(vorn)}, hinten ${"%.2f".format(hinten)} (Fokus ${"%.2f".format(fokus)})")
        return Tiefe(w, h, fein, fokus, vorn, hinten)
    }

    /**
     * Schärfezone aus der Tiefenspanne des Motivs (Michelles Recherche Punkt 3). Motiv = zusammenhängender Vordergrund
     * am Fokuspunkt: Schwelle bei 40 % zwischen den beiden Otsu-Mitteln der Nähe (Otsu selbst schnitt am Bildpaar 88800
     * die Tasse mittendurch). Zone vorn/hinten = 2.–98. Perzentil des Motivs mit Rand, hinten nie bis zur Schwelle,
     * also nie in den Hintergrund (0.8.72: über die flache Rampe bis ins Regal; 0.8.76: hinten 0,06, Tassenrand weich).
     * Liegt der Fokuspunkt selbst im Hintergrund, gilt die feste Zone.
     */
    internal fun motivSpanne(n: FloatArray, w: Int, h: Int, fx: Int, fy: Int, fokus: Float): Pair<Float, Float> {
        val bins = 64
        val hist = IntArray(bins)
        for (v in n) hist[(v * bins).toInt().coerceIn(0, bins - 1)]++
        var bestVar = -1.0; var m0 = 0.0; var m1 = 1.0
        for (t in 1 until bins) {
            var w0 = 0.0; var w1 = 0.0; var s0 = 0.0; var s1 = 0.0
            for (b in 0 until bins) { val m = (b + 0.5) / bins; if (b < t) { w0 += hist[b]; s0 += hist[b] * m } else { w1 += hist[b]; s1 += hist[b] * m } }
            if (w0 == 0.0 || w1 == 0.0) continue
            val v = w0 * w1 * (s0 / w0 - s1 / w1) * (s0 / w0 - s1 / w1)
            if (v > bestVar) { bestVar = v; m0 = s0 / w0; m1 = s1 / w1 }
        }
        val schwelle = (m0 + 0.4 * (m1 - m0)).toFloat()
        val start = fy * w + fx
        if (n[start] < schwelle) return 0.10f to 0.06f
        val drin = BooleanArray(w * h)
        val stapel = IntArray(w * h)
        var oben = 0
        drin[start] = true; stapel[oben++] = start
        val werte = ArrayList<Float>()
        while (oben > 0) {
            val i = stapel[--oben]
            werte += n[i]
            val x = i % w; val y = i / w
            for (k in 0 until 4) {
                val xx = x + intArrayOf(1, -1, 0, 0)[k]; val yy = y + intArrayOf(0, 0, 1, -1)[k]
                if (xx !in 0 until w || yy !in 0 until h) continue
                val j = yy * w + xx
                if (drin[j] || n[j] < schwelle) continue
                drin[j] = true; stapel[oben++] = j
            }
        }
        werte.sort()
        val lo = werte[(werte.size * 0.02f).toInt().coerceAtMost(werte.size - 1)]
        val hi = werte[(werte.size * 0.98f).toInt().coerceAtMost(werte.size - 1)]
        val vorn = (hi - fokus + 0.04f).coerceIn(0.10f, ZONE_VORN_MAX)
        val hinten = (fokus - lo + 0.03f).coerceIn(0.06f, maxOf(0.06f, fokus - schwelle))
        android.util.Log.i("LiCam-Tempo", "Porträt: Motiv ${"%.0f".format(werte.size * 100f / (w * h))} % des Bilds, Schwelle ${"%.2f".format(schwelle)}, Spanne ${"%.2f".format(lo)} … ${"%.2f".format(hi)}")
        return vorn to hinten
    }

    /**
     * Verfeinert [versatz] (grobe Karte w × h, in groben Bildpunkten) mit der doppelt so großen Bildpaarung [af]/[bf]:
     * je Feinpunkt Kosten (9 × 9-Fenster) für 2·grob + k, k = −2 … 2, das Weitwinkel bilinear entlang (rx, ry) abgetastet;
     * Minimum mit Parabel auf Bruchteile, dann je 2 × 2 Feinpunkte gemittelt (halbe Werte = grobe Bildpunkte).
     */
    internal fun verfeinern(af: FloatArray, bf: FloatArray, versatz: FloatArray, w: Int, h: Int, rx: Float, ry: Float) {
        val fw = 2 * w; val fh = 2 * h
        val n = 5
        val kosten = Array(n) { FloatArray(fw * fh) }
        (0 until n).map { ki ->
            java.util.concurrent.CompletableFuture.runAsync {
                val c = kosten[ki]
                val k = ki - n / 2
                for (y in 0 until fh) for (x in 0 until fw) {
                    val d = 2f * versatz[(y / 2) * w + x / 2] + k
                    val sx = (x + d * rx).coerceIn(0f, fw - 1.001f); val sy = (y + d * ry).coerceIn(0f, fh - 1.001f)
                    val ix = sx.toInt(); val iy = sy.toInt(); val fx = sx - ix; val fy = sy - iy
                    val o = iy * fw + ix
                    val wert = (bf[o] * (1 - fx) + bf[o + 1] * fx) * (1 - fy) + (bf[o + fw] * (1 - fx) + bf[o + fw + 1] * fx) * fy
                    c[y * fw + x] = abs(af[y * fw + x] - wert)
                }
                kasten(c, FloatArray(fw * fh), fw, fh, 4)
            }
        }.forEach { it.get() }
        val neu = FloatArray(w * h)
        for (y in 0 until fh) for (x in 0 until fw) {
            val i = y * fw + x
            var bi = 0
            for (ki in 1 until n) if (kosten[ki][i] < kosten[bi][i]) bi = ki
            val c0 = kosten[bi][i]
            var f = 0f
            if (bi in 1 until n - 1) {
                val cm = kosten[bi - 1][i]; val cp = kosten[bi + 1][i]
                val nenner = cm - 2 * c0 + cp
                if (nenner > 1e-6f) f = ((cm - cp) / (2 * nenner)).coerceIn(-0.5f, 0.5f)
            }
            neu[(y / 2) * w + x / 2] += (2f * versatz[(y / 2) * w + x / 2] + bi - n / 2 + f) / 2f / 4f
        }
        neu.copyInto(versatz)
    }

    /**
     * Schätzt die Abbildung Hauptbild → Weitwinkel-Ausschnitt jenseits des reinen Mittelausschnitts: Verschiebung
     * (tx, ty), Maßstab s und radiale Verzeichnung k, in halben Bildbreiten: Versatz = t + (s + k·r²)·(u, v). Dazu ein
     * 2-D-Blockvergleich in halber Größe an gut strukturierten Stellen, dann robust (Ausreißer und nahe Dinge werden
     * schrittweise ausgeschlossen) per kleinster Quadrate. Null, wenn zu wenig verlässliche Punkte oder unplausible Werte.
     */
    internal fun entzerrung(a: FloatArray, w: Int, h: Int, weit: (Int, Int) -> FloatArray): FloatArray? {
        val (us, vs, dxs, dys) = vorlaufPaare(a, w, h, 7, weit)
        val halb = w / 4f
        val anzahl = us.size
        if (anzahl < 150) { android.util.Log.i("LiCam-Tempo", "Porträt: Entzerrung – nur $anzahl Punkte"); return null }
        // robuste Anpassung: erst alle, dann nur Punkte nahe am Modell (Grenze schrumpft von 3 auf 1 Bildpunkt)
        var p = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        val dabei = BooleanArray(anzahl) { true }
        for (grenze in floatArrayOf(Float.MAX_VALUE, 3f, 2f, 1.2f, 1.2f)) {
            if (grenze < Float.MAX_VALUE) for (q in 0 until anzahl) {
                val f = p[2] + p[3] * (us[q] * us[q] + vs[q] * vs[q])
                val ex = dxs[q] - (p[0] + f * us[q]); val ey = dys[q] - (p[1] + f * vs[q])
                dabei[q] = sqrt(ex * ex + ey * ey) * halb <= grenze
            }
            // Normalgleichungen für (tx, ty, s, k): x-Gleichung [1, 0, u, u·r²], y-Gleichung [0, 1, v, v·r²]
            val m = Array(4) { DoubleArray(5) }
            for (q in 0 until anzahl) if (dabei[q]) {
                val u = us[q].toDouble(); val v = vs[q].toDouble(); val rr = u * u + v * v
                for ((zeile, ziel) in listOf(doubleArrayOf(1.0, 0.0, u, u * rr) to dxs[q].toDouble(), doubleArrayOf(0.0, 1.0, v, v * rr) to dys[q].toDouble())) {
                    for (i in 0 until 4) { for (j in 0 until 4) m[i][j] += zeile[i] * zeile[j]; m[i][4] += zeile[i] * ziel }
                }
            }
            p = loesen(m) ?: return null
        }
        val genutzt = dabei.count { it }
        android.util.Log.i("LiCam-Tempo", "Porträt: Entzerrung aus $genutzt von $anzahl Punkten")
        if (genutzt < 100 || abs(p[2]) > 0.15 || abs(p[3]) > 0.25 || abs(p[0]) > 0.1 || abs(p[1]) > 0.1) {
            android.util.Log.i("LiCam-Tempo", "Porträt: Entzerrung verworfen: ${p.joinToString(" / ") { "%.4f".format(it) }}")
            return null
        }
        return floatArrayOf(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat())
    }

    /**
     * Querausgleich: die Komponente des Versatzes SENKRECHT zur Basislinie (rx, ry) hängt nicht von der Tiefe ab – sie
     * kommt nur aus Geometrie (Maßstab, Drehung, Lage). Deshalb lässt sie sich bei jedem Foto schätzen, auch wenn das
     * Motiv den größten Teil der Punkte stellt (der Fehler der alten [entzerrung]). Modell c0 + c1·u + c2·v in halben
     * Bildbreiten, robust angepasst. Null bei zu wenig Punkten oder unplausiblen Werten.
     */
    internal fun querAusgleich(a: FloatArray, w: Int, h: Int, rx: Float, ry: Float, weit: (Int, Int) -> FloatArray): FloatArray? {
        val (us, vs, dxs, dys) = vorlaufPaare(a, w, h, 10, weit)
        val halb = w / 4f
        val anzahl = us.size
        if (anzahl < 80) { android.util.Log.i("LiCam-Tempo", "Porträt: Querausgleich – nur $anzahl Punkte"); return null }
        val quer = FloatArray(anzahl) { -ry * dxs[it] + rx * dys[it] }
        var p = doubleArrayOf(0.0, 0.0, 0.0)
        val dabei = BooleanArray(anzahl) { true }
        for (grenze in floatArrayOf(Float.MAX_VALUE, 2f, 1f, 0.7f, 0.7f)) {
            if (grenze < Float.MAX_VALUE) for (q in 0 until anzahl) dabei[q] = abs(quer[q] - (p[0] + p[1] * us[q] + p[2] * vs[q])) * halb <= grenze
            val m = Array(3) { DoubleArray(4) }
            for (q in 0 until anzahl) if (dabei[q]) {
                val zeile = doubleArrayOf(1.0, us[q].toDouble(), vs[q].toDouble())
                for (i in 0 until 3) { for (j in 0 until 3) m[i][j] += zeile[i] * zeile[j]; m[i][3] += zeile[i] * quer[q] }
            }
            p = loesen(m) ?: return null
        }
        val genutzt = dabei.count { it }
        android.util.Log.i("LiCam-Tempo", "Porträt: Querausgleich aus $genutzt von $anzahl Punkten: ${p.joinToString(" / ") { "%.4f".format(it) }}")
        if (genutzt < 50 || abs(p[0]) > 0.15 || abs(p[1]) > 0.15 || abs(p[2]) > 0.15) return null
        return floatArrayOf(p[0].toFloat(), p[1].toFloat(), p[2].toFloat())
    }

    private data class Paare(val us: List<Float>, val vs: List<Float>, val dxs: List<Float>, val dys: List<Float>)

    /**
     * 2-D-Blockvergleich in halber Größe (±[r], 5 × 5-Fenster) an Stellen mit Struktur in beiden Richtungen; liefert je
     * verlässlichem Punkt Lage (u, v) und Versatz (dx, dy), alles in halben Bildbreiten.
     */
    private fun vorlaufPaare(a: FloatArray, w: Int, h: Int, r: Int, weit: (Int, Int) -> FloatArray): Paare {
        val bw = w / 2; val bh = h / 2
        val ak = FloatArray(bw * bh) { i ->
            val x = (i % bw) * 2; val y = (i / bw) * 2
            (a[y * w + x] + a[y * w + x + 1] + a[(y + 1) * w + x] + a[(y + 1) * w + x + 1]) / 4f
        }
        val bk = weit(bw, bh)
        val n = 2 * r + 1
        val tmp = FloatArray(bw * bh)
        // Kosten je Verschiebung (dx, dy), 5 × 5-Fenster; auf 4 Fäden nach dy
        val kosten = Array(n * n) { FloatArray(0) }
        (0 until n).chunked((n + 3) / 4).map { teil ->
            java.util.concurrent.CompletableFuture.runAsync {
                val t = FloatArray(bw * bh)
                for (j in teil) for (k in 0 until n) {
                    val dy = j - r; val dx = k - r
                    val c = FloatArray(bw * bh)
                    for (y in 0 until bh) {
                        val yy = (y + dy).coerceIn(0, bh - 1)
                        for (x in 0 until bw) c[y * bw + x] = abs(ak[y * bw + x] - bk[yy * bw + (x + dx).coerceIn(0, bw - 1)])
                    }
                    kasten(c, t, bw, bh, 2)
                    kosten[j * n + k] = c
                }
            }
        }.forEach { it.get() }
        // Struktur in beiden Richtungen (sonst ist die Verschiebung längs der Kante unbestimmt)
        val gx = FloatArray(bw * bh) { i -> val x = i % bw; val y = i / bw; abs(ak[y * bw + (x + 1).coerceAtMost(bw - 1)] - ak[y * bw + (x - 1).coerceAtLeast(0)]) }
        val gy = FloatArray(bw * bh) { i -> val x = i % bw; val y = i / bw; abs(ak[(y + 1).coerceAtMost(bh - 1) * bw + x] - ak[(y - 1).coerceAtLeast(0) * bw + x]) }
        kasten(gx, tmp, bw, bh, 2); kasten(gy, tmp, bw, bh, 2)
        val us = ArrayList<Float>(); val vs = ArrayList<Float>(); val dxs = ArrayList<Float>(); val dys = ArrayList<Float>()
        val halb = bw / 2f
        for (y in r until bh - r) for (x in r until bw - r) {
            val i = y * bw + x
            if (gx[i] < 0.3f || gy[i] < 0.3f) continue
            var best = 0
            for (m in 1 until n * n) if (kosten[m][i] < kosten[best][i]) best = m
            val j = best / n; val k = best % n
            // am Rand der Suche = verlaufen
            if (j == 0 || j == n - 1 || k == 0 || k == n - 1) continue
            // eindeutig: das Minimum muss sich deutlich vom Durchschnitt abheben
            var summe = 0f
            for (m in 0 until n * n) summe += kosten[m][i]
            val c0 = kosten[best][i]
            if (c0 > 0.6f * summe / (n * n)) continue
            fun fein(cm: Float, cp: Float): Float { val d = cm - 2 * c0 + cp; return if (d > 1e-6f) ((cm - cp) / (2 * d)).coerceIn(-0.5f, 0.5f) else 0f }
            val fx = fein(kosten[j * n + k - 1][i], kosten[j * n + k + 1][i])
            val fy = fein(kosten[(j - 1) * n + k][i], kosten[(j + 1) * n + k][i])
            us += (x + 0.5f - bw / 2f) / halb; vs += (y + 0.5f - bh / 2f) / halb
            dxs += (k - r + fx) / halb; dys += (j - r + fy) / halb
        }
        return Paare(us, vs, dxs, dys)
    }

    /** Gauß mit Pivotsuche für ein n × n-System (letzte Spalte = rechte Seite). */
    private fun loesen(m: Array<DoubleArray>): DoubleArray? {
        val n = m.size
        for (c in 0 until n) {
            val piv = (c until n).maxByOrNull { abs(m[it][c]) }!!
            if (abs(m[piv][c]) < 1e-9) return null
            val t = m[c]; m[c] = m[piv]; m[piv] = t
            for (rr in 0 until n) if (rr != c) {
                val f = m[rr][c] / m[c][c]
                for (k in c..n) m[rr][k] -= f * m[c][k]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }

    /**
     * Passt die KI-Karte ([ki]: Werte, Breite, Höhe in Sensorlage) per kleinster Quadrate an die Stereo-Versätze an den
     * Stellen [verlaesslich] an, schließt Ausreißer schrittweise aus (3 → 1,5 → 1 px) und schreibt s·ki + t nach
     * [versatz]. Nur wenn genug Punkte bleiben und die KI zur richtigen Seite zeigt (nah = groß); sonst unverändert.
     */
    internal fun kiAnpassen(ki: Triple<FloatArray, Int, Int>, versatz: FloatArray, w: Int, h: Int, verlaesslich: BooleanArray, seite: Float): Boolean {
        val (werte, kw, kh) = ki
        val k = FloatArray(w * h) { i ->
            val fx = ((i % w + 0.5f) / w * kw - 0.5f).coerceIn(0f, kw - 1.001f)
            val fy = ((i / w + 0.5f) / h * kh - 0.5f).coerceIn(0f, kh - 1.001f)
            val ix = fx.toInt(); val iy = fy.toInt(); val ax = fx - ix; val ay = fy - iy
            val o = iy * kw + ix
            (werte[o] * (1 - ax) + werte[o + 1] * ax) * (1 - ay) + (werte[o + kw] * (1 - ax) + werte[o + kw + 1] * ax) * ay
        }
        val dabei = verlaesslich.copyOf()
        var sA = 0.0; var tA = 0.0
        for (grenze in floatArrayOf(Float.MAX_VALUE, 3f, 1.5f, 1f)) {
            if (grenze < Float.MAX_VALUE) for (i in 0 until w * h) if (verlaesslich[i]) dabei[i] = abs(versatz[i] - (sA * k[i] + tA)) <= grenze
            var n = 0.0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
            for (i in 0 until w * h) if (dabei[i]) { val x = k[i].toDouble(); val y = versatz[i].toDouble(); n++; sx += x; sy += y; sxx += x * x; sxy += x * y }
            val nenner = n * sxx - sx * sx
            if (n < w * h / 50 || abs(nenner) < 1e-9) { android.util.Log.i("LiCam-Tempo", "KI-Tiefe: zu wenig Stereopunkte (${n.toInt()})"); return false }
            sA = (n * sxy - sx * sy) / nenner
            tA = (sy - sA * sx) / n
        }
        val genutzt = dabei.count { it }
        android.util.Log.i("LiCam-Tempo", "KI-Tiefe angepasst: s ${"%.4f".format(sA)}, t ${"%.2f".format(tA)} aus $genutzt von ${verlaesslich.count { it }} Punkten")
        if (sA * seite <= 0) { android.util.Log.i("LiCam-Tempo", "KI-Tiefe verworfen: falsche Richtung"); return false }
        // Restkorrektur: die KI ist nur ungefähr linear zur echten Disparität (Michelle 0.8.82: Decke samt Leuchte scharf,
        // Kartonfront weich). Abweichung Stereo − Gerade an den verlässlichen Stellen (ohne grobe Ausreißer), weich
        // übers Bild verteilt (normierte Faltung, Radius ≈ w/20) und aufaddiert: Kanten von der KI, Lage aus Stereo
        // Einzelne Fehlvergleiche fängt ein 5 × 5-Median über die verlässlichen Reste ab; zusammenhängende Abweichungen
        // (Decke, ganze Fläche) bleiben stehen
        if (!Messschalter.kiRest) {
            for (i in 0 until w * h) versatz[i] = (sA * k[i] + tA).toFloat()
            return true
        }
        val rohRest = FloatArray(w * h) { i -> if (verlaesslich[i]) (versatz[i] - (sA * k[i] + tA)).toFloat() else Float.NaN }
        val zaehler = FloatArray(w * h); val nenner = FloatArray(w * h); val tmp = FloatArray(w * h)
        val fenster = FloatArray(25)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (rohRest[i].isNaN()) continue
            var m = 0
            for (j in -2..2) for (q in -2..2) {
                val yy = y + j; val xx = x + q
                if (yy in 0 until h && xx in 0 until w) { val v = rohRest[yy * w + xx]; if (!v.isNaN()) fenster[m++] = v }
            }
            java.util.Arrays.sort(fenster, 0, m)
            zaehler[i] = fenster[m / 2].coerceIn(-15f, 15f); nenner[i] = 1f
        }
        val r = max(4, w / 20)
        kasten(zaehler, tmp, w, h, r); kasten(nenner, tmp, w, h, r)
        kasten(zaehler, tmp, w, h, r); kasten(nenner, tmp, w, h, r)
        var restMax = 0f
        for (i in 0 until w * h) {
            val rest = if (nenner[i] > 0.02f) zaehler[i] / nenner[i] else 0f
            restMax = maxOf(restMax, abs(rest))
            versatz[i] = (sA * k[i] + tA).toFloat() + rest
        }
        android.util.Log.i("LiCam-Tempo", "KI-Tiefe: Restkorrektur bis ${"%.2f".format(restMax)} px")
        return true
    }

    /** Karte ([karte]: Werte, Breite, Höhe) bilinear auf das Raster w × h. */
    private fun abtasten(karte: Triple<FloatArray, Int, Int>, w: Int, h: Int): FloatArray {
        val (werte, kw, kh) = karte
        return FloatArray(w * h) { i ->
            val fx = ((i % w + 0.5f) / w * kw - 0.5f).coerceIn(0f, kw - 1.001f)
            val fy = ((i / w + 0.5f) / h * kh - 0.5f).coerceIn(0f, kh - 1.001f)
            val ix = fx.toInt(); val iy = fy.toInt(); val ax = fx - ix; val ay = fy - iy
            val o = iy * kw + ix
            (werte[o] * (1 - ax) + werte[o + 1] * ax) * (1 - ay) + (werte[o + kw] * (1 - ax) + werte[o + kw + 1] * ax) * ay
        }
    }

    /**
     * Vordergrundmaske über der Stereo-Nähe [n] (wie Apples Portrait Effects Matte, WWDC19 260: die Kante aus der
     * Maske, die Tiefe grob aus Stereo). Nur wenn der Fokuspunkt in der Maske liegt; MODNet stellt auch Dinge frei
     * (Einhorn ja, Tasse nein), deshalb nimmt die Maske nie etwas weg, das laut Stereo VOR dem Motiv liegt:
     *  - in der Maske: was hinter dem Fokus liegt, kommt auf die Fokusebene (Haare, Hände, Ohren)
     *  - außerhalb: was laut Stereo nur knapp hinter dem Motiv liegt (Schrank in 1–2 m hinter dem Kopf in 70 cm,
     *    Michelle: in der Stereo-Karte nur ≈ 0,8 px auseinander), kommt hinter die Schärfezone
     * Übergänge weich nach dem Maskenwert. Liegt der Fokus nicht in der Maske und wurde nicht getippt, wird das
     * freigestellte Motiv (≥ 3 % des Bilds) zum Fokus: Nähe = Median in der Maske, Startpunkt = Maskenpunkt nahe ihrem
     * Schwerpunkt. Gibt (Fokus, x, y) zurück, wenn die Maske gewirkt hat, sonst null.
     */
    internal fun maskeAnwenden(karte: Triple<FloatArray, Int, Int>, n: FloatArray, w: Int, h: Int, fx0: Int, fy0: Int, fokus0: Float, getippt: Boolean = false): Triple<Float, Int, Int>? {
        val m = abtasten(karte, w, h)
        val mFokus = median(m, w, h, fx0, fy0, max(2, w / 24))
        val anteil = m.count { it > 0.5f } * 100f / (w * h)
        android.util.Log.i("LiCam-Tempo", "KI-Maske: am Fokus ${"%.2f".format(mFokus)}, ${"%.0f".format(anteil)} % des Bilds${if (getippt) ", getippt" else ""}")
        if (!Messschalter.kiMaskeAn) return null
        var fokus = fokus0; var fx = fx0; var fy = fy0
        if (mFokus < 0.5f) {
            if (getippt || anteil < 3f) return null
            val werte = ArrayList<Float>()
            var sx = 0.0; var sy = 0.0
            for (i in n.indices) if (m[i] > 0.5f) { werte += n[i]; sx += i % w; sy += i / w }
            werte.sort()
            fokus = werte[werte.size / 2]
            val cx = (sx / werte.size).toFloat(); val cy = (sy / werte.size).toFloat()
            var best = -1; var bestD = Float.MAX_VALUE
            for (i in n.indices) if (m[i] > 0.8f) { val d = (i % w - cx) * (i % w - cx) + (i / w - cy) * (i / w - cy); if (d < bestD) { bestD = d; best = i } }
            if (best < 0) return null
            fx = best % w; fy = best / w
            android.util.Log.i("LiCam-Tempo", "KI-Maske: Fokus aufs freigestellte Motiv ($fx, $fy), Nähe ${"%.2f".format(fokus)}")
        }
        for (i in n.indices) {
            val v = n[i]
            val innen = if (v < fokus) fokus else v
            val aussen = if (v <= fokus && v > fokus - MASKE_HINTEN) minOf(v, fokus - MASKE_HINTEN) else v
            n[i] = m[i] * innen + (1 - m[i]) * aussen
        }
        return Triple(fokus, fx, fy)
    }

    /** Wie weit hinter dem Fokus außerhalb der Maske noch „am Motiv“ gilt und dorthin geschoben wird. */
    private const val MASKE_HINTEN = 0.30f

    @Volatile private var vorgewaermt = false

    /**
     * Einmal je Prozess eine Tiefe aus Testdaten rechnen, damit die erste echte Aufnahme nicht den JIT und das Anlegen
     * der Puffer bezahlt (Michelle 0.8.75: 1. Aufnahme Tiefe 1223 ms, 2. Aufnahme 775 ms). Auf dem Rechenfaden aufrufen.
     */
    fun vorwaermen() {
        if (vorgewaermt) return
        vorgewaermt = true
        val t0 = android.os.SystemClock.elapsedRealtime()
        val zufall = java.util.Random(1)
        val bild = Bitmap.createBitmap(1024, 576, Bitmap.Config.ARGB_8888)
        val px = IntArray(1024 * 576) { val g = zufall.nextInt(256); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
        bild.setPixels(px, 0, 1024, 0, 0, 1024, 576)
        val jpeg = java.io.ByteArrayOutputStream().also { bild.compress(Bitmap.CompressFormat.JPEG, 80, it); bild.recycle() }.toByteArray()
        val weit = ByteArray(972 * 728).also { zufall.nextBytes(it) }
        runCatching { tiefe(jpeg, weit, 972, 728, 972, Geometrie(0.6632f, 1f, 0f, quer = 2), 0.5f, 0.5f, 154, 116, 1280, 960) }
        android.util.Log.i("LiCam-Tempo", "Porträt: vorgewärmt in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
    }

    /**
     * Semi-Global Matching (Hirschmüller 2008, Michelles Recherche): Kosten je Versatz entlang 8 Richtungen aufsummiert,
     * kleine Versatzsprünge kosten [P1], große [P2] – an Helligkeitskanten des Hauptbilds weniger, dort dürfen Tiefen
     * springen. Glättet entlang von Flächen statt nur im 7 × 7-Fenster (Michelle 0.8.63: Schlieren und Doppelkanten an
     * den Regalpfosten, blaue Flasche scharf zwischen weichen Nachbarn). Schreibt das Ergebnis in [c] zurück.
     */
    internal fun sgm(c: Array<FloatArray>, n: Int, w: Int, h: Int, bild: FloatArray) {
        // P2 ≈ Kosten eines Fehlvergleichs bei normierter Helligkeit (Hirschmüller); Unit-Test PortraetSgmTest: verrauschte
        // Stufe 29 % → 3 % Fehler, Kante bleibt, glatter Streifen wird gefüllt
        val p1 = 0.06f
        val p2 = 0.5f
        val richtungen = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, -1 to -1, 1 to -1, -1 to 1)
        val summen = richtungen.chunked(2).map { paar ->
            java.util.concurrent.CompletableFuture.supplyAsync {
                val s = FloatArray(w * h * n)
                // nur zwei Zeilen Pfadkosten: der Vorgänger liegt in derselben oder der vorigen Zeile
                var vorher = FloatArray(w * n)
                var jetzt = FloatArray(w * n)
                for ((dx, dy) in paar) {
                    val ys = if (dy >= 0) 0 until h else h - 1 downTo 0
                    for (y in ys) {
                        val xs = if (dx >= 0) 0 until w else w - 1 downTo 0
                        for (x in xs) {
                            val i = y * w + x
                            val o = x * n
                            val px = x - dx
                            val py = y - dy
                            if (px !in 0 until w || py !in 0 until h) {
                                for (d in 0 until n) jetzt[o + d] = c[d][i]
                            } else {
                                val zeile = if (dy == 0) jetzt else vorher
                                val po = px * n
                                var minVor = Float.MAX_VALUE
                                for (d in 0 until n) if (zeile[po + d] < minVor) minVor = zeile[po + d]
                                val sprung = maxOf(p1 * 1.5f, p2 / (1f + 4f * abs(bild[i] - bild[py * w + px])))
                                for (d in 0 until n) {
                                    var v = zeile[po + d]
                                    if (d > 0) v = minOf(v, zeile[po + d - 1] + p1)
                                    if (d < n - 1) v = minOf(v, zeile[po + d + 1] + p1)
                                    v = minOf(v, minVor + sprung)
                                    jetzt[o + d] = c[d][i] + v - minVor
                                }
                            }
                            val so = i * n
                            for (d in 0 until n) s[so + d] += jetzt[o + d]
                        }
                        val t = vorher; vorher = jetzt; jetzt = t
                    }
                }
                s
            }
        }.map { it.get() }
        for (i in 0 until w * h) {
            val so = i * n
            for (d in 0 until n) {
                var v = 0f
                for (s in summen) v += s[so + d]
                c[d][i] = v
            }
        }
    }

    private fun normieren(f: FloatArray) {
        val m = f.average().toFloat()
        var s = 0f
        for (v in f) s += (v - m) * (v - m)
        val sd = sqrt(s / f.size).coerceAtLeast(1e-3f)
        for (i in f.indices) f[i] = (f[i] - m) / sd
    }

    private fun median(f: FloatArray, w: Int, h: Int, cx: Int, cy: Int, r: Int): Float {
        val l = ArrayList<Float>()
        for (y in max(0, cy - r)..min(h - 1, cy + r)) for (x in max(0, cx - r)..min(w - 1, cx + r)) l += f[y * w + x]
        l.sort()
        return l.getOrElse(l.size / 2) { 0f }
    }

    private fun median5(f: FloatArray, w: Int, h: Int): FloatArray {
        val aus = FloatArray(w * h)
        val fenster = FloatArray(25)
        for (y in 0 until h) for (x in 0 until w) {
            var n = 0
            for (j in -2..2) for (i in -2..2) fenster[n++] = f[(y + j).coerceIn(0, h - 1) * w + (x + i).coerceIn(0, w - 1)]
            fenster.sort()
            aus[y * w + x] = fenster[12]
        }
        return aus
    }

    /** Mittelwert im Fenster (2r+1)² an Ort und Stelle; [tmp] gleich groß. */
    private fun kasten(f: FloatArray, tmp: FloatArray, w: Int, h: Int, r: Int) {
        for (y in 0 until h) {
            var s = 0f
            for (x in -r..r) s += f[y * w + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[y * w + x] = s / (2 * r + 1)
                s += f[y * w + (x + r + 1).coerceAtMost(w - 1)] - f[y * w + (x - r).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (y in -r..r) s += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                f[y * w + x] = s / (2 * r + 1)
                s += tmp[(y + r + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - r).coerceAtLeast(0) * w + x]
            }
        }
    }

    /** Geführter Filter (He et al.): glättet [p], behält aber die Kanten von [i]. */
    private fun gefuehrt(i: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = w * h
        val tmp = FloatArray(n)
        fun mittel(f: FloatArray) = f.copyOf().also { kasten(it, tmp, w, h, r) }
        val mi = mittel(i)
        val mp = mittel(p)
        val mii = mittel(FloatArray(n) { i[it] * i[it] })
        val mip = mittel(FloatArray(n) { i[it] * p[it] })
        val a = FloatArray(n) { k -> (mip[k] - mi[k] * mp[k]) / (mii[k] - mi[k] * mi[k] + eps) }
        val b = FloatArray(n) { k -> mp[k] - a[k] * mi[k] }
        val ma = mittel(a)
        val mb = mittel(b)
        return FloatArray(n) { k -> ma[k] * i[k] + mb[k] }
    }
}
