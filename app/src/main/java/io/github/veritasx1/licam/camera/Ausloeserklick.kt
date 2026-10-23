package io.github.veritasx1.licam.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaActionSound
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Eigener Auslöserklick (Olaf 23.10., bda9d7f7: „ja, eigenen klick nachbauen“): kein aufgenommener Apple-Ton, sondern
 * hier aus Rauschen erzeugt, nach Michelles Zeit- und Klangmessung am Vergleichston (siehe [klang]). Im
 * Lautlos-/Vibrationsmodus still, außer wo das Land den Ton vorschreibt.
 */
class Ausloeserklick(private val context: Context) {
    private val rate = 48_000
    private val spur: AudioTrack by lazy { erzeugen() }

    fun spielen() {
        val audio = context.getSystemService(AudioManager::class.java)
        val still = audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL
        if (still && !MediaActionSound.mustPlayShutterSound()) return
        runCatching {
            spur.stop()
            spur.reloadStaticData()
            spur.play()
        }
    }

    fun freigeben() = runCatching { spur.release() }

    private fun erzeugen(): AudioTrack {
        val pcm = klang()
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        return track
    }

    /**
     * ≈ 330 ms nach Michelles Messung am Vergleichston (bda9d7f7, 18:54): zwei Ereignisse 140 ms versetzt („tschk-tschk“),
     * je harter Anschlag (< 2 ms), Rasseln aus Einzelticks im Abstand 8–15 ms, stärkster Schlag nach 78 ms, leiser
     * Rauschausklang. Klang: Rauschen durch drei Bandpässe – 1,7–2,9 kHz, 4,3 kHz und der Schwerpunkt des Ereignisses
     * (4,4 bzw. 6,1 kHz) –, also metallisch-hell.
     */
    private fun klang(): ShortArray {
        val n = (rate * 0.33).toInt()
        val anregung = FloatArray(n)
        val zufall = Random(11)
        ereignis(anregung, 0.000, zufall)
        ereignis(anregung, 0.140, zufall)
        // Klangfarbe getrennt je Ereignis wäre genauer; gemeinsame Bänder plus je eigener Schwerpunkt reichen fürs Ohr
        val tief = bandpass(anregung, 2300.0, 1.1)
        val mitte = bandpass(anregung, 4300.0, 2.0)
        val hoch1 = bandpass(anregung, 4400.0, 1.4)
        val hoch2 = bandpass(anregung, 6100.0, 1.4)
        val grenze = (0.14 * rate).toInt()
        // Michelle 0.8.1: Schwerpunkt lag bei 7,2 statt 4,4 kHz → mehr 1,7–3 kHz, weniger Höhen, Tiefpass 5 kHz
        // Klick 2 heller als Klick 1 (gemessen 6,1 gegen 4,4 kHz): eigene Mischung und höherer Tiefpass
        val eins = tiefpass(FloatArray(n) { i -> 0.95f * tief[i] + 0.4f * mitte[i] + 0.2f * hoch1[i] }, 5000.0)
        val zwei = tiefpass(FloatArray(n) { i -> 0.6f * tief[i] + 0.5f * mitte[i] + 0.55f * hoch2[i] }, 8000.0)
        val out = FloatArray(n) { i -> if (i < grenze) eins[i] else zwei[i] }
        val spitze = out.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-3f)
        return ShortArray(n) { i -> (out[i] / spitze * 0.9f * Short.MAX_VALUE).toInt().toShort() }
    }

    /** Hüllkurve eines Verschlussereignisses als Rauschimpulse in [out] ab [beginn] s. */
    private fun ereignis(out: FloatArray, beginn: Double, zufall: Random) {
        fun stoss(t: Double, laut: Float, abklingMs: Double, laengeMs: Double = 6.0) {
            val start = ((beginn + t) * rate).toInt()
            val laenge = (laengeMs / 1000 * rate).toInt()
            for (i in 0 until laenge) {
                val k = start + i
                if (k !in out.indices) break
                val ms = i * 1000.0 / rate
                val huelle = (1 - exp(-ms / 0.3)) * exp(-ms / abklingMs)
                out[k] += (laut * huelle * zufall.nextDouble(-1.0, 1.0)).toFloat()
            }
        }
        // Rauschbett ≈ 0,12 der Spitze unter den Ticks (Michelle 0.8.1: dort war Stille)
        run {
            val start = (beginn * rate).toInt()
            val ende = ((beginn + 0.095) * rate).toInt()
            for (k in start until ende.coerceAtMost(out.size)) out[k] += (0.12f * zufall.nextDouble(-1.0, 1.0)).toFloat()
        }
        // harter Anschlag – schwächer als der Schlag bei 78 ms (gemessen 0,85 : 1,00)
        stoss(0.0, 0.7f, 1.6, 8.0)
        // Rasseln: Einzelticks alle 8–15 ms, langsam lauter bis zum zweiten Schlag
        var t = 0.010
        while (t < 0.074) {
            val anteil = (t / 0.078).toFloat()
            stoss(t, 0.35f + 0.3f * anteil, 0.9, 4.0)
            t += 0.008 + zufall.nextDouble() * 0.007
        }
        // stärkster Schlag nach 78 ms, zwei Nachschläge
        stoss(0.078, 1.0f, 2.2, 10.0)
        stoss(0.084, 0.6f, 1.2, 5.0)
        stoss(0.090, 0.45f, 1.0, 5.0)
        // leiser Rauschausklang
        val start = ((beginn + 0.095) * rate).toInt()
        val laenge = (0.03 * rate).toInt()
        for (i in 0 until laenge) {
            val k = start + i
            if (k !in out.indices) break
            out[k] += (0.13f * exp(-i * 1000.0 / rate / 12.0) * zufall.nextDouble(-1.0, 1.0)).toFloat()
        }
    }

    /** Einpoliger Tiefpass. */
    private fun tiefpass(ein: FloatArray, grenzeHz: Double): FloatArray {
        val a = (1 - exp(-2 * PI * grenzeHz / rate)).toFloat()
        var y = 0f
        return FloatArray(ein.size) { i -> y += a * (ein[i] - y); y }
    }

    /** Bandpass (Biquad nach RBJ, konstante Spitze 0 dB). */
    private fun bandpass(ein: FloatArray, mitteHz: Double, q: Double): FloatArray {
        val w0 = 2 * PI * mitteHz / rate
        val alpha = sin(w0) / (2 * q)
        val b0 = alpha; val b2 = -alpha
        val a0 = 1 + alpha; val a1 = -2 * kotlin.math.cos(w0); val a2 = 1 - alpha
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        return FloatArray(ein.size) { i ->
            val x = ein[i].toDouble()
            val y = (b0 * x + b2 * x2 - a1 * y1 - a2 * y2) / a0
            x2 = x1; x1 = x; y2 = y1; y1 = y
            y.toFloat()
        }
    }
}
