package io.github.veritasx1.licam

import io.github.veritasx1.licam.camera.Portraet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/** Die Feinstufe (doppelte Größe, ±2 um den groben Versatz) findet den Versatz auf Bruchteile eines groben Bildpunkts. */
class PortraetFeinTest {
    private fun muster(x: Float, y: Float) =
        sin(x * 0.31f) * sin(y * 0.27f) + 0.6f * sin(x * 0.113f + y * 0.171f) + 0.4f * sin(x * 0.53f - y * 0.07f) + 0.3f * sin(y * 0.61f + 1f)

    @Test
    fun findetBruchteilVersatz() {
        val w = 64; val h = 48
        val fw = 2 * w; val fh = 2 * h
        // wahrer Versatz 1,65 grobe = 3,3 feine Bildpunkte entlang x; grob (ganzzahlig) gefunden: 2
        val wahr = 1.65f
        val af = FloatArray(fw * fh) { i -> muster(i % fw.toFloat(), (i / fw).toFloat()) }
        val bf = FloatArray(fw * fh) { i -> muster(i % fw - 2 * wahr, (i / fw).toFloat()) }
        val versatz = FloatArray(w * h) { 2f }
        Portraet.verfeinern(af, bf, versatz, w, h, 1f, 0f)
        // Mitte (Ränder sind durch das Abschneiden verfälscht)
        var summe = 0f; var anzahl = 0
        for (y in 8 until h - 8) for (x in 8 until w - 8) { summe += versatz[y * w + x]; anzahl++ }
        assertEquals(wahr, summe / anzahl, 0.08f)
    }
}

/** Die Schärfezone wächst über eine schräge Fläche am Motiv, nicht über einen Sprung zum Hintergrund. */
class PortraetSpanneTest {
    @Test
    fun spanneFolgtSchraegerFlaeche() {
        val w = 64; val h = 48
        // Hintergrund 0,1; Motiv x 20…44: schräg von 0,6 (links) bis 0,72 (rechts)
        val n = FloatArray(w * h) { i -> val x = i % w; if (x in 20..44) 0.6f + 0.12f * (x - 20) / 24f else 0.1f }
        val fokus = n[24 * w + 22]
        val (vorn, hinten) = Portraet.motivSpanne(n, w, h, 22, 24, fokus)
        // vorn bis 0,72 (+ Rand), hinten bis 0,6; der Hintergrund (0,1) gehört nicht dazu
        assertEquals(0.72f - fokus + 0.04f, vorn, 0.02f)
        assertEquals(0.06f, hinten, 0.02f)
    }

    @Test
    fun tassenrandHintenGehoertDazu() {
        // Bildpaar 88800 nachgebaut: Hintergrund 0,25, Motiv von 0,62 (Tassenrand) bis 0,98 (Kartonfront), Fokus 0,74
        val w = 64; val h = 48
        val n = FloatArray(w * h) { i -> val x = i % w; if (x < 28) 0.25f else 0.62f + 0.36f * (x - 28) / 35f }
        val fx = (0..63).first { n[24 * w + it] >= 0.74f }
        val (_, hinten) = Portraet.motivSpanne(n, w, h, fx, 24, n[24 * w + fx])
        // Tassenrand 0,62 liegt ≈ 0,12 hinter dem Fokus und muss in der Zone sein
        assertTrue("hinten $hinten", hinten >= 0.12f)
    }

    @Test
    fun rampeWirdBegrenzt() {
        // flache Rampe über das ganze Bild (Michelle 0.8.72): Zone darf nicht bis an den Rand wachsen
        val w = 64; val h = 48
        val n = FloatArray(w * h) { i -> 0.1f + 0.8f * (i % w) / 63f }
        val (vorn, hinten) = Portraet.motivSpanne(n, w, h, 32, 24, n[24 * w + 32])
        assertEquals(0.20f, vorn, 0.001f)
        // hinten nie bis an die Schwelle zum Hintergrund
        assertTrue(hinten <= 0.10f)
    }
}
