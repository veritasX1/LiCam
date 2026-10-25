package io.github.veritasx1.licam

import io.github.veritasx1.licam.camera.Portraet
import org.junit.Assert.assertEquals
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
