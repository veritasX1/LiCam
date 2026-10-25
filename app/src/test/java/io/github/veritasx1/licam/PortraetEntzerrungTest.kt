package io.github.veritasx1.licam

import io.github.veritasx1.licam.camera.Portraet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.math.sin

/** Die Entzerrung findet Maßstab und Tonnenverzeichnung eines künstlich verzeichneten Weitwinkelbilds wieder. */
class PortraetEntzerrungTest {
    // Struktur in beiden Richtungen, nicht periodisch im Suchbereich
    private fun muster(x: Float, y: Float) =
        sin(x * 0.31f) * sin(y * 0.27f) + 0.6f * sin(x * 0.113f + y * 0.171f) + 0.4f * sin(x * 0.53f - y * 0.07f) + 0.3f * sin(y * 0.61f + 1f)

    @Test
    fun findetMassstabUndVerzeichnung() {
        val w = 256; val h = 192
        val wahr = floatArrayOf(0.004f, -0.003f, 0.01f, -0.035f)
        val a = FloatArray(w * h) { i -> muster(i % w + 0.5f, i / w + 0.5f) }
        val ergebnis = Portraet.entzerrung(a, w, h) { bw, bh ->
            // halbe Größe: Weitwinkelpunkt x' zeigt den Inhalt des Hauptbilds bei x' − Versatz(x')
            val halb = bw / 2f
            FloatArray(bw * bh) { i ->
                val px = i % bw + 0.5f; val py = i / bw + 0.5f
                val u = (px - bw / 2f) / halb; val v = (py - bh / 2f) / halb
                val f = wahr[2] + wahr[3] * (u * u + v * v)
                val qx = px - (wahr[0] + f * u) * halb; val qy = py - (wahr[1] + f * v) * halb
                muster(qx * 2f, qy * 2f)
            }
        }
        assertNotNull(ergebnis)
        ergebnis!!
        assertEquals(wahr[0], ergebnis[0], 0.004f)
        assertEquals(wahr[1], ergebnis[1], 0.004f)
        assertEquals(wahr[2], ergebnis[2], 0.008f)
        assertEquals(wahr[3], ergebnis[3], 0.012f)
    }
}
