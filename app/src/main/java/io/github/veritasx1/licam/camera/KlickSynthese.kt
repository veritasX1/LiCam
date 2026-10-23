package io.github.veritasx1.licam.camera

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Die 20 Auslöserklänge der Auswahlseite für Olaf (bda9d7f7, https://claude.ai/artifact/JpD6xGEBQFejHsLhRF3pTJ),
 * Wort für Wort aus deren render() übertragen – gleiche Parameter, gleicher Zufallsgenerator und Startwert
 * (1000 + i · 7919), 44,1 kHz. So klingt Nr. n in LiCam wie Nr. n auf der Seite.
 */
object KlickSynthese {
    const val RATE = 44_100

    /**
     * fc Bandmitte (Hz), q Güte, gap Abstand der zwei Klicks (ms, 0 = einfach), ticks Anzahl Einzelticks, tickMs Abstand,
     * bed Rauschbett, first/main Betonung, hit Lage des Hauptschlags (ms), tail Ausklang (ms), second Lautstärke des
     * zweiten Klicks, air Höhenanteil.
     */
    data class Klang(
        val fc: Double, val q: Double, val gap: Double, val ticks: Int, val tickMs: Double, val bed: Double,
        val first: Double, val main: Double, val hit: Double, val tail: Double, val second: Double, val air: Double,
    )

    val NUMMERN = listOf(
        Klang(3000.0, 1.1, 140.0, 5, 11.0, .13, .85, 1.0, 78.0, 60.0, .95, .35),  // 1 Messwerte iPhone
        Klang(2300.0, 1.1, 140.0, 5, 11.0, .13, .85, 1.0, 78.0, 60.0, .95, .2),   // 2 Etwas dunkler
        Klang(3800.0, 1.1, 140.0, 5, 11.0, .13, .85, 1.0, 78.0, 60.0, .95, .55),  // 3 Etwas heller
        Klang(3000.0, 1.2, 140.0, 8, 8.0, .18, .8, 1.0, 78.0, 70.0, .95, .35),    // 4 Mehr Rasseln
        Klang(3000.0, 1.2, 140.0, 2, 14.0, .04, .85, 1.0, 70.0, 40.0, .95, .35),  // 5 Trockener
        Klang(3000.0, 1.1, 100.0, 4, 10.0, .12, .85, 1.0, 60.0, 45.0, .9, .35),   // 6 Kürzer
        Klang(3000.0, 1.1, 180.0, 5, 12.0, .13, .85, 1.0, 85.0, 70.0, .95, .35),  // 7 Länger
        Klang(3000.0, 1.1, 140.0, 5, 11.0, .12, 1.0, .7, 78.0, 55.0, .9, .35),    // 8 Erster Schlag betont
        Klang(3000.0, 1.1, 140.0, 5, 11.0, .13, .85, 1.0, 78.0, 60.0, .6, .35),   // 9 Zweiter Klick leiser
        Klang(2700.0, .7, 140.0, 4, 12.0, .1, .6, .9, 80.0, 80.0, .9, .25),       // 10 Weicher
        Klang(3400.0, 3.0, 140.0, 5, 10.0, .12, .85, 1.0, 78.0, 65.0, .95, .4),   // 11 Metallisch
        Klang(1800.0, 1.4, 130.0, 3, 14.0, .15, .9, 1.0, 70.0, 110.0, 1.0, .15),  // 12 Spiegelreflex
        Klang(4500.0, 1.2, 60.0, 2, 9.0, .06, .7, 1.0, 30.0, 35.0, .7, .6),       // 13 Kompakt-Kamera
        Klang(3000.0, 1.1, 0.0, 5, 11.0, .13, .85, 1.0, 78.0, 60.0, 0.0, .35),    // 14 Einzelklick
        Klang(2600.0, 1.0, 140.0, 4, 12.0, .08, .7, .85, 78.0, 50.0, .85, .15),   // 15 Leise Variante
        Klang(3200.0, 1.2, 140.0, 9, 6.0, .14, .85, 1.0, 72.0, 55.0, .95, .4),    // 16 Schnelles Rasseln
        Klang(3000.0, 1.1, 140.0, 3, 11.0, .12, .85, 1.0, 45.0, 60.0, .95, .35),  // 17 Hauptschlag früh
        Klang(3000.0, 1.1, 150.0, 6, 12.0, .13, .85, 1.0, 100.0, 60.0, .95, .35), // 18 Hauptschlag spät
        Klang(4200.0, 1.3, 140.0, 3, 12.0, .03, .85, 1.0, 78.0, 40.0, .9, .7),    // 19 Hell und trocken
        Klang(2000.0, .9, 140.0, 6, 11.0, .2, .8, 1.0, 78.0, 90.0, .95, .1),      // 20 Dunkel und voll
    )

    /** Nr. 1–20 als 16-bit-PCM bei [RATE]. */
    fun pcm(nummer: Int): ShortArray {
        val i = (nummer - 1).coerceIn(0, NUMMERN.lastIndex)
        val y = render(NUMMERN[i], 1000L + i * 7919L)
        return ShortArray(y.size) { k -> (y[k] * Short.MAX_VALUE).roundToInt().coerceIn(-32768, 32767).toShort() }
    }

    /** Zufallsfolge wie die Seite: seed = (seed · 1664525 + 1013904223) mod 2³², Wert seed / 2³² · 2 − 1. */
    private class Zufall(var seed: Long) {
        fun naechste(): Double {
            seed = (seed * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return seed / 4294967296.0 * 2 - 1
        }
    }

    private fun render(p: Klang, seed: Long): FloatArray {
        val len = (RATE * ((p.gap + p.hit + p.tail + 60) / 1000)).roundToInt()
        val out = DoubleArray(len)
        val r = Zufall(seed)
        fun add(t0: Double, amp: Double, tauMs: Double, durMs: Double) {
            val s = (t0 * RATE / 1000).roundToInt()
            val n = (durMs * RATE / 1000).roundToInt()
            val tau = tauMs * RATE / 1000
            var i = 0
            while (i < n && s + i < len) { out[s + i] += amp * r.naechste() * exp(-i / tau); i++ }
        }
        fun one(t0: Double, g: Double) {
            if (g <= 0) return
            add(t0, p.first * g, 2.2, 14.0)
            for (k in 1..p.ticks) {
                val t = t0 + 6 + k * p.tickMs + (r.naechste() * 2)
                if (t < t0 + p.hit - 4) add(t, (.28 + .18 * abs(r.naechste())) * g, 1.4, 8.0)
            }
            add(t0 + p.hit, p.main * g, 3.5, 22.0)
            add(t0 + p.hit + 5, .6 * p.main * g, 2.5, 12.0)
            // Rauschbett von Anschlag bis Ausklang
            val s = (t0 * RATE / 1000).roundToInt()
            val e = ((t0 + p.hit + p.tail) * RATE / 1000).roundToInt()
            var i = s
            while (i < e && i < len) {
                val f = (i - s).toDouble() / (e - s)
                out[i] += p.bed * g * r.naechste() * (if (f < .85) 1.0 else (1 - f) / .15)
                i++
            }
        }
        one(0.0, 1.0)
        if (p.gap > 0) one(p.gap, p.second)
        val bp = biquad(out, bandpass = true, f = p.fc, q = p.q)
        val hp = biquad(out, bandpass = false, f = 6000.0, q = .7)
        val y = FloatArray(len)
        var mx = 0.0
        for (i in 0 until len) { val v = bp[i] + p.air * hp[i]; y[i] = v.toFloat(); mx = maxOf(mx, abs(v)) }
        if (mx > 0) for (i in 0 until len) y[i] = (y[i] / mx * .85).toFloat()
        return y
    }

    private fun biquad(x: DoubleArray, bandpass: Boolean, f: Double, q: Double): DoubleArray {
        val w = 2 * PI * f / RATE
        val a = sin(w) / (2 * q)
        val c = cos(w)
        val (b0, b1, b2) = if (bandpass) Triple(a, 0.0, -a) else Triple((1 + c) / 2, -(1 + c), (1 + c) / 2)
        val a0 = 1 + a; val a1 = -2 * c; val a2 = 1 - a
        val y = DoubleArray(x.size)
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in x.indices) {
            val v = (b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v; y[i] = v
        }
        return y
    }
}
