package io.github.veritasx1.licam

import io.github.veritasx1.licam.camera.Portraet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.math.sin

/**
 * Der Querausgleich findet den Maßstabsfehler senkrecht zur Basislinie, auch wenn ein nahes Motiv die Mitte füllt und
 * entlang der Basislinie stark versetzt ist (Michelle 0.8.75, Bildpaar 88792).
 */
class PortraetQuerTest {
    private fun muster(x: Float, y: Float) =
        sin(x * 0.31f) * sin(y * 0.27f) + 0.6f * sin(x * 0.113f + y * 0.171f) + 0.4f * sin(x * 0.53f - y * 0.07f) + 0.3f * sin(y * 0.61f + 1f)

    @Test
    fun findetQuerMassstabTrotzMotiv() {
        val w = 256; val h = 144
        val c2 = 0.03f   // quer = c2·v (halbe Breiten), Basislinie waagrecht
        val a = FloatArray(w * h) { i -> muster(i % w + 0.5f, i / w + 0.5f) }
        val q = Portraet.querAusgleich(a, w, h, 1f, 0f) { bw, bh ->
            val halb = bw / 2f
            FloatArray(bw * bh) { i ->
                val px = i % bw + 0.5f; val py = i / bw + 0.5f
                val v = (py - bh / 2f) / halb
                // Motiv in der Mitte: 3 Halbbild-Punkte entlang der Basislinie versetzt
                val nah = px in bw * 0.3f..bw * 0.7f && py in bh * 0.2f..bh * 0.8f
                val dx = if (nah) 3f else 0f
                val dy = c2 * v * halb
                muster((px - dx) * 2f, (py - dy) * 2f)
            }
        }
        assertNotNull(q)
        assertEquals(0f, q!![0], 0.004f)
        assertEquals(0f, q[1], 0.006f)
        assertEquals(c2, q[2], 0.006f)
    }
}
