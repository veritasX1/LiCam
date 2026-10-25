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

    /**
     * Nachbau der Vorlage, die Olaf gewählt hat (23.10.: „liegt in ~/Downloads, bau ihn nach“ – Pixabay
     * kave_msri-camera-shutter, nur zum Vergleichen gehört, nicht eingebaut). Ablauf nach Michelles Messung und eigenem
     * Abgleich je 10 ms: Vorklick, ansteigendes Rauschen, Schlag mit Nachprellen, Hauptschlag, Pause, zweiter Klick,
     * zwei Ticks, Schnurren wie ein kleiner Motor (≈ 0,42 s). Jeder Schlag ist ein eigener gefilterter Rauschimpuls auf
     * seiner Spitze; dieselbe Rechnung wie ~/Team/Claude/licam/vorlage_nachbau.py (Hörprobe licam-klick-vorlage.wav).
     */
    fun vorlage(): ShortArray {
        // (Beginn ms, Spitze, Mitte Hz, Güte, Abklingen ms, Dauer ms)
        val schlaege = listOf(
            doubleArrayOf(0.0, .37, 2900.0, 1.2, 1.2, 6.0),     // Vorklick
            doubleArrayOf(52.0, .74, 4900.0, 1.5, 1.4, 8.0),    // Schlag
            doubleArrayOf(55.0, .37, 4900.0, 1.5, 0.8, 3.0),    // Nachprellen bis ≈ 68 ms
            doubleArrayOf(59.0, .30, 4900.0, 1.5, 0.8, 3.0),
            doubleArrayOf(62.0, .38, 4900.0, 1.5, 0.8, 4.0),
            doubleArrayOf(66.0, .30, 4900.0, 1.5, 0.8, 3.0),
            doubleArrayOf(72.0, 1.0, 3900.0, 1.3, 2.0, 10.0),   // Hauptschlag
            doubleArrayOf(76.0, .50, 3900.0, 1.3, 6.5, 40.0),   // Abklingen bis ≈ 0,04 bei 110 ms
            doubleArrayOf(146.0, .66, 2600.0, 1.1, 6.0, 30.0),  // zweiter Klick
            doubleArrayOf(172.0, .07, 4300.0, 1.5, 1.2, 4.0),   // zwei Ticks
            doubleArrayOf(188.0, .07, 4300.0, 1.5, 1.2, 4.0),
        )
        // (von ms, bis ms, Lautstärke am Anfang, am Ende, Mitte Hz, Güte, Flattern Hz)
        val baender = listOf(
            doubleArrayOf(4.0, 50.0, .02, .13, 4200.0, .9, 0.0),     // Anlauf
            doubleArrayOf(112.0, 144.0, .04, .06, 4200.0, .9, 0.0),  // Rest zwischen den Klicks
            doubleArrayOf(165.0, 380.0, .13, .36, 5300.0, .9, 34.0), // Schnurren
            doubleArrayOf(380.0, 400.0, .16, .13, 5300.0, .9, 34.0), // Auslaufen
            doubleArrayOf(400.0, 416.0, .12, .0, 5300.0, .9, 34.0),
        )
        val n = (RATE * 0.43).toInt()
        val out = DoubleArray(n)
        val z = Zufall(4242L)
        for (sch in schlaege) {
            val (t, amp, f, q, tau, dauer) = sch.toList().let { Sechs(it[0], it[1], it[2], it[3], it[4], it[5]) }
            val m = (dauer * RATE / 1000).toInt()
            val roh = DoubleArray(m) { i -> z.naechste() * exp(-i * 1000.0 / RATE / tau) }
            val y = biquad(roh, bandpass = true, f = f, q = q)
            val s = y.maxOf { abs(it) }.takeIf { it > 0 } ?: 1.0
            val a = (t * RATE / 1000).toInt()
            for (i in y.indices) if (a + i < n) out[a + i] += amp * y[i] / s
        }
        for (b in baender) {
            val a = (b[0] * RATE / 1000).toInt()
            val e = (b[1] * RATE / 1000).toInt()
            val roh = DoubleArray(e - a) { z.naechste() }
            val y = biquad(roh, bandpass = true, f = b[4], q = b[5])
            val s = y.maxOf { abs(it) }.takeIf { it > 0 } ?: 1.0
            for (i in y.indices) {
                val anteil = i.toDouble() / maxOf(1, e - a - 1)
                var laut = b[2] + (b[3] - b[2]) * anteil
                if (b[6] > 0) laut *= 0.8 + 0.2 * abs(sin(PI * b[6] * i / RATE))
                if (a + i < n) out[a + i] += laut * y[i] / s
            }
        }
        val s = out.maxOf { abs(it) }.takeIf { it > 0 } ?: 1.0
        return ShortArray(n) { i -> (out[i] / s * 0.89 * 32767).toInt().toShort() }
    }

    /**
     * Synthetischer Nachbau des Platzhalter-Klicks (bda9d7f7; Olaf: „aber von mir aus baut ihn nach“): nur Kennwerte
     * gemessen (Hülle je 2 ms, Schwerpunkt je Abschnitt), keine Proben übernommen. Heller, mehrteiliger Verschluss ≈ 130 ms:
     * Anschlag, Prellen bei 12/20 ms, Tick, Vorschlag und Hauptschlag bei 48–52 ms, Tick bei 74 ms, Ausklang. Gleiche
     * Rechnung wie ~/Team/Claude/licam/klick_nachbau_sfx.py (Hörprobe licam-klick-nachbau-sfx.wav): Hülle im Mittel
     * 0,029 daneben, Schwerpunkte je Abschnitt höchstens 9 %, Körper unter 2 kHz ≈ 14 % (Michelles Gegenmessung:
     * vorher 1,2 %, Platzhalter 13,6 %), zweiter Anschlag lauter als der erste, zweimal Tiefpass bei 16 kHz.
     */
    fun platzhalterNachbau(): ShortArray {
        // (Beginn ms, Spitze, Mitte Hz, Güte, Abklingen ms, Dauer ms) – Reihenfolge wie im Skript (Zufallsfolge)
        val schlaege = listOf(
            doubleArrayOf(0.0, 0.81, 10000.0, 0.8, 1.2, 8.0),
            doubleArrayOf(0.0, 0.3, 1400.0, 1.0, 2.5, 12.0),
            doubleArrayOf(1.0, 0.08, 750.0, 1.0, 4.0, 14.0),
            doubleArrayOf(1.0, 0.32, 7000.0, 1.4, 4.5, 14.0),
            doubleArrayOf(12.0, 0.45, 9500.0, 0.9, 0.9, 5.0),
            doubleArrayOf(0.0, 0.18, 600.0, 1.0, 3.0, 12.0),
            doubleArrayOf(12.0, 0.16, 700.0, 1.0, 3.0, 8.0),
            doubleArrayOf(20.0, 0.2, 700.0, 1.0, 4.0, 12.0),
            doubleArrayOf(42.0, 0.08, 700.0, 1.0, 3.0, 8.0),
            doubleArrayOf(50.0, 0.22, 600.0, 1.0, 5.0, 18.0),
            doubleArrayOf(13.0, 0.2, 6500.0, 1.4, 3.0, 8.0),
            doubleArrayOf(18.0, 0.2, 4700.0, 1.6, 0.8, 3.0),
            doubleArrayOf(20.0, 0.45, 8500.0, 0.9, 1.4, 8.0),
            doubleArrayOf(21.0, 0.22, 5500.0, 1.4, 5.0, 16.0),
            doubleArrayOf(42.0, 0.15, 10000.0, 0.9, 0.8, 4.0),
            doubleArrayOf(43.0, 0.08, 5600.0, 1.1, 3.0, 6.0),
            doubleArrayOf(48.0, 0.33, 9500.0, 0.9, 0.7, 3.0),
            doubleArrayOf(50.0, 1.0, 10500.0, 0.8, 1.6, 8.0),
            doubleArrayOf(52.0, 0.98, 9000.0, 0.8, 1.8, 8.0),
            doubleArrayOf(50.0, 0.34, 1500.0, 1.0, 3.0, 14.0),
            doubleArrayOf(51.0, 0.1, 850.0, 1.0, 5.0, 18.0),
            doubleArrayOf(54.0, 0.2, 6000.0, 1.4, 4.0, 14.0),
            doubleArrayOf(74.0, 0.15, 3600.0, 1.6, 1.0, 5.0),
            doubleArrayOf(75.0, 0.06, 5000.0, 1.4, 4.0, 10.0),
        )
        // (von ms, bis ms, Lautstärke am Anfang, am Ende, Mitte Hz, Güte)
        val baender = listOf(
            doubleArrayOf(28.0, 42.0, 0.07, 0.04, 9000.0, 0.8),
            doubleArrayOf(60.0, 74.0, 0.06, 0.04, 5500.0, 1.4),
            doubleArrayOf(80.0, 110.0, 0.025, 0.0, 3500.0, 1.6),
        )
        val n = (RATE * 0.16).toInt()
        val out = DoubleArray(n)
        val z = Zufall(2510L)
        for (sch in schlaege) {
            val m = (sch[5] * RATE / 1000).toInt()
            val roh = DoubleArray(m) { i -> z.naechste() * exp(-i * 1000.0 / RATE / sch[4]) }
            val y = biquad(roh, bandpass = true, f = sch[2], q = sch[3])
            val s = y.maxOf { abs(it) }.takeIf { it > 0 } ?: 1.0
            val a = (sch[0] * RATE / 1000).toInt()
            for (i in y.indices) if (a + i < n) out[a + i] += sch[1] * y[i] / s
        }
        for (b in baender) {
            val a = (b[0] * RATE / 1000).toInt()
            val e = (b[1] * RATE / 1000).toInt()
            val roh = DoubleArray(e - a) { z.naechste() }
            val y = biquad(roh, bandpass = true, f = b[4], q = b[5])
            val s = y.maxOf { abs(it) }.takeIf { it > 0 } ?: 1.0
            for (i in y.indices) {
                val anteil = i.toDouble() / maxOf(1, e - a - 1)
                if (a + i < n) out[a + i] += (b[2] + (b[3] - b[2]) * anteil) * y[i] / s
            }
        }
        // zweimal Tiefpass bei 16 kHz gegen Zischen darüber (Michelle: Anteil über 16 kHz)
        val glatt = tiefpass(tiefpass(out, 16000.0), 16000.0)
        val s = glatt.maxOf { abs(it) }.takeIf { it > 0 } ?: 1.0
        return ShortArray(n) { i -> (glatt[i] / s * 0.85 * 32767).toInt().toShort() }
    }

    /** Tiefpass (RBJ, Güte 0,707) wie tiefpass() im Skript. */
    private fun tiefpass(x: DoubleArray, f: Double, q: Double = 0.707): DoubleArray {
        val w = 2 * PI * f / RATE
        val a = sin(w) / (2 * q)
        val c = cos(w)
        val b0 = (1 - c) / 2; val b1 = 1 - c; val b2 = (1 - c) / 2
        val a0 = 1 + a; val a1 = -2 * c; val a2 = 1 - a
        val y = DoubleArray(x.size)
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in x.indices) {
            val v = (b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v; y[i] = v
        }
        return y
    }

    private data class Sechs(val t: Double, val amp: Double, val f: Double, val q: Double, val tau: Double, val dauer: Double)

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
