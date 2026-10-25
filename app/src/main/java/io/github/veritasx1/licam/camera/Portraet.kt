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

    /** Ergebnis: Nähe 0 (Hintergrund) … 1 (am nächsten) je Punkt der kleinen Karte, dazu die Nähe am Fokuspunkt. */
    class Tiefe(val breite: Int, val hoehe: Int, val naehe: FloatArray, val fokus: Float)

    /**
     * Geometrie aus den Kameradaten: welcher Mittelausschnitt des Weitwinkelbilds dem Hauptbild entspricht (Anteil der
     * Breite/Höhe) und in welche Richtung die Basislinie im Bild zeigt (Einheitsvektor, Sensorkoordinaten).
     */
    class Geometrie(val anteil: Float, val richtungX: Float, val richtungY: Float, val quer: Int = 2)

    /**
     * [haupt]: JPEG der Hauptkamera (Sensorlage, unrotiert). [weit]: Helligkeit des Weitwinkelbilds (Zeile für Zeile,
     * [weitBreite] × [weitHoehe], gleiche Sensorlage). [fokusX]/[fokusY]: Fokuspunkt als Anteil 0…1 im Hauptbild.
     */
    fun tiefe(haupt: ByteArray, weit: ByteArray, weitBreite: Int, weitHoehe: Int, weitZeile: Int, g: Geometrie, fokusX: Float, fokusY: Float): Tiefe? {
        // Hauptbild klein entpacken (8–16-fach), dann auf die Kartenbreite
        val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(haupt, 0, haupt.size, grenzen)
        if (grenzen.outWidth <= 0) return null
        val probe = Integer.highestOneBit(max(1, grenzen.outWidth / (TIEFE_BREITE * 2)))
        val roh = BitmapFactory.decodeByteArray(haupt, 0, haupt.size, BitmapFactory.Options().apply { inSampleSize = probe }) ?: return null
        val w = TIEFE_BREITE
        val h = (TIEFE_BREITE * roh.height / roh.width.toFloat()).roundToInt().coerceAtLeast(8)
        val klein = Bitmap.createScaledBitmap(roh, w, h, true)
        roh.recycle()
        val px = IntArray(w * h).also { klein.getPixels(it, 0, w, 0, 0, w, h) }
        klein.recycle()
        val a = FloatArray(w * h) { i -> val p = px[i]; (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)) / 255f }

        // Weitwinkel: Mittelausschnitt auf das Bildfeld der Hauptkamera, bilinear auf dieselbe Größe
        val b = FloatArray(w * h)
        val ausB = weitBreite * g.anteil
        val ausH = weitHoehe * g.anteil
        val x0 = (weitBreite - ausB) / 2f
        val y0 = (weitHoehe - ausH) / 2f
        for (y in 0 until h) for (x in 0 until w) {
            val sx = (x0 + (x + 0.5f) * ausB / w - 0.5f).coerceIn(0f, weitBreite - 1.001f)
            val sy = (y0 + (y + 0.5f) * ausH / h - 0.5f).coerceIn(0f, weitHoehe - 1.001f)
            val ix = sx.toInt(); val iy = sy.toInt()
            val fx = sx - ix; val fy = sy - iy
            fun l(xx: Int, yy: Int) = (weit[yy * weitZeile + xx].toInt() and 0xFF) / 255f
            b[y * w + x] = (l(ix, iy) * (1 - fx) + l(ix + 1, iy) * fx) * (1 - fy) + (l(ix, iy + 1) * (1 - fx) + l(ix + 1, iy + 1) * fx) * fy
        }
        // Helligkeit angleichen (andere Belichtung/Optik): beide auf Mittelwert 0, Streuung 1
        normieren(a); normieren(b)

        // Blockvergleich entlang der Basislinie, dazu ±2 quer (Ausrichtung nur ungefähr bekannt)
        val reichweite = (w * 0.08f).roundToInt().coerceAtLeast(6)
        val quer = g.quer
        val block = 3   // Fenster 7 × 7
        // Blockvergleich entlang einer Achse (±quer), auf 4 Fäden verteilt (Michelle 0.8.31: 10 s); liefert Bestkosten und Versatz
        fun suche(rx: Float, ry: Float, quer: Int): Pair<FloatArray, FloatArray> {
            val verschiebungen = (-reichweite..reichweite).flatMap { d -> (-quer..quer).map { q -> d to q } }
            val teile = verschiebungen.chunked((verschiebungen.size + 3) / 4).map { teil ->
                java.util.concurrent.CompletableFuture.supplyAsync {
                    val best = FloatArray(w * h) { Float.MAX_VALUE }
                    val vers = FloatArray(w * h)
                    val kosten = FloatArray(w * h)
                    val zeile = FloatArray(w * h)
                    for ((d, q) in teil) {
                        val dx = (d * rx - q * ry).roundToInt()
                        val dy = (d * ry + q * rx).roundToInt()
                        for (y in 0 until h) {
                            val yy = (y + dy).coerceIn(0, h - 1)
                            for (x in 0 until w) {
                                val xx = (x + dx).coerceIn(0, w - 1)
                                kosten[y * w + x] = abs(a[y * w + x] - b[yy * w + xx])
                            }
                        }
                        kasten(kosten, zeile, w, h, block)
                        for (i in 0 until w * h) if (kosten[i] < best[i]) { best[i] = kosten[i]; vers[i] = d.toFloat() }
                    }
                    best to vers
                }
            }.map { it.get() }
            val best = FloatArray(w * h) { Float.MAX_VALUE }
            val versatz = FloatArray(w * h)
            for ((bt, vt) in teile) for (i in 0 until w * h) if (bt[i] < best[i]) { best[i] = bt[i]; versatz[i] = vt[i] }
            return best to versatz
        }
        // Welche Achse ist die Basislinie? Die Kalibrierung (LENS_POSE_TRANSLATION) samt Achsenumrechnung ist am Gerät
        // nicht belegt – entlang der falschen Achse entstehen Streifen (Michelle 0.8.55: Unschärfe in waagerechten Streifen).
        // Beide Achsen rechnen, die mit den geringeren mittleren Bestkosten gilt.
        val (bestA, versA) = suche(g.richtungX, g.richtungY, quer)
        val (bestB, versB) = suche(-g.richtungY, g.richtungX, quer)
        val achseA = bestA.average() <= bestB.average()
        val versatz = if (achseA) versA else versB
        android.util.Log.i("LiCam-Tempo", "Porträt: Achse ${if (achseA) "laut Kalibrierung" else "quer dazu"} (Kosten ${"%.3f".format(bestA.average())} / ${"%.3f".format(bestB.average())})")

        // Hintergrund = typischer Versatz am Bildrand (oben und seitlich). Nähe = BETRAG des Abstands davon: ein nahes
        // Objekt liegt physikalisch immer auf derselben Seite der Unendlich-Verschiebung; die frühere Ausrichtung nach der
        // Bildmitte kippte die ganze Tiefe, wenn das Motiv klein oder nicht mittig war (Michelle: „falsch herum“)
        val rand = ArrayList<Float>()
        for (y in 0 until h) for (x in 0 until w) if (x < w / 8 || x > w * 7 / 8 || y < h / 8) rand += versatz[y * w + x]
        rand.sort()
        val fern = rand.getOrElse(rand.size / 2) { 0f }
        // Verlässlichkeit: der Blockvergleich ist nur dort eindeutig, wo das Bild ENTLANG der Suchrichtung Struktur hat.
        // Auf glatten Flächen und an Kanten parallel zur Suchrichtung (Aperturproblem) liefert er Zufall bzw. Streifen
        // (Michelle, Tassentest 0.8.57: waagerechte Zeilen an senkrechten Kanten). Solche Stellen sind UNBEKANNT – nicht
        // Hintergrund (sonst wurden die glatten Kleckse auf der Tasse weich) – und werden aus den Nachbarn gefüllt.
        val (rx, ry) = if (achseA) g.richtungX to g.richtungY else -g.richtungY to g.richtungX
        val gradient = FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            val xa = (x + rx * 1.5f).roundToInt().coerceIn(0, w - 1); val ya = (y + ry * 1.5f).roundToInt().coerceIn(0, h - 1)
            val xb = (x - rx * 1.5f).roundToInt().coerceIn(0, w - 1); val yb = (y - ry * 1.5f).roundToInt().coerceIn(0, h - 1)
            abs(a[ya * w + xa] - a[yb * w + xb])
        }
        val tmp = FloatArray(w * h)
        kasten(gradient, tmp, w, h, block)
        val rohNaehe = FloatArray(w * h) { i -> abs(versatz[i] - fern) }
        val gewicht = FloatArray(w * h) { i -> if (gradient[i] > 0.35f) 1f else 0f }
        // Auffüllen per normierter Faltung mit wachsendem Radius: Wert = Σ(Nähe · Gewicht) / Σ Gewicht
        val naehe = rohNaehe.copyOf()
        for (r in intArrayOf(3, 7, 15)) {
            val zaehler = FloatArray(w * h) { naehe[it] * gewicht[it] }
            val nenner = gewicht.copyOf()
            kasten(zaehler, tmp, w, h, r); kasten(nenner, tmp, w, h, r)
            for (i in 0 until w * h) if (gewicht[i] < 1f && nenner[i] > 0.02f) {
                naehe[i] = zaehler[i] / nenner[i]
                gewicht[i] = maxOf(gewicht[i], (nenner[i] * 4f).coerceAtMost(0.99f))
            }
        }
        val hoechst = naehe.copyOf().also { it.sort() }.let { it[(it.size * 0.98f).toInt().coerceAtMost(it.size - 1)] }.coerceAtLeast(1f)
        for (i in naehe.indices) naehe[i] = (naehe[i] / hoechst).coerceIn(0f, 1f)

        // Ausreißer weg (Median 5 × 5), dann an den Kanten des Hauptbilds ausrichten (geführter Filter)
        val ruhig = median5(naehe, w, h)
        val fein = gefuehrt(a, ruhig, w, h, 6, 1e-3f)
        for (i in fein.indices) fein[i] = fein[i].coerceIn(0f, 1f)
        val fx = (fokusX * w).roundToInt().coerceIn(0, w - 1)
        val fy = (fokusY * h).roundToInt().coerceIn(0, h - 1)
        val fokus = median(fein, w, h, fx, fy, max(2, w / 24))
        return Tiefe(w, h, fein, fokus)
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
