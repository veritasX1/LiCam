package io.github.veritasx1.licam

import io.github.veritasx1.licam.camera.Portraet
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** SGM glättet verrauschte Kosten entlang von Flächen, lässt Tiefensprünge an Bildkanten stehen und füllt glatte Stellen. */
class PortraetSgmTest {
    @Test
    fun sgmFindetStufeTrotzRauschen() {
        val w = 64; val h = 48; val n = 21
        val zufall = Random(7)
        // links Versatz 5, rechts 12, Kante im Bild bei x = 32; Streifen y 20…27 ohne Struktur (Kosten flach)
        fun wahr(x: Int) = if (x < 32) 5 else 12
        val bild = FloatArray(w * h) { i -> if (i % w < 32) -1f else 1f }
        fun wuerfel() = Array(n) { d -> FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (y in 20..27) 0.5f + zufall.nextFloat() * 0.05f
            else kotlin.math.abs(d - wahr(x)) * 0.1f + zufall.nextFloat() * 0.6f
        } }
        fun fehler(c: Array<FloatArray>): Float {
            var f = 0
            for (i in 0 until w * h) {
                var bi = 0
                for (d in 0 until n) if (c[d][i] < c[bi][i]) bi = d
                if (kotlin.math.abs(bi - wahr(i % w)) > 1) f++
            }
            return f.toFloat() / (w * h)
        }
        val roh = wuerfel()
        val vorher = fehler(roh)
        Portraet.sgm(roh, n, w, h, bild)
        val nachher = fehler(roh)
        println("SGM: Fehlerquote $vorher → $nachher")
        assertTrue("vorher $vorher, nachher $nachher", nachher < 0.05f && nachher < vorher / 3)
    }
}
