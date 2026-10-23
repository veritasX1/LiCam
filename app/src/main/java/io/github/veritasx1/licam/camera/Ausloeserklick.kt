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
 * hier erzeugt – zwei kurze Anschläge wie ein Verschluss, der auf- und zugeht (≈ 55 ms Abstand), jeder aus
 * bandbegrenztem Rauschen mit kurzem Resonanzton und schnellem Abklingen; der zweite kräftiger mit leisem tiefem Schlag.
 * Werte nach Gehör geschätzt, Michelle vergleicht am Gerät mit dem iPhone. Im Lautlos-/Vibrationsmodus still, außer wo
 * das Land den Ton vorschreibt.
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

    /** 130 ms Klang als 16-bit-PCM. */
    private fun klang(): ShortArray {
        val n = (rate * 0.13).toInt()
        val out = FloatArray(n)
        val zufall = Random(7)
        anschlag(out, beginn = 0.000, laut = 0.55f, resonanz = 2600.0, rauschMitte = 3400.0, abklingMs = 4.0, zufall = zufall, schlag = 0f)
        anschlag(out, beginn = 0.055, laut = 0.85f, resonanz = 1700.0, rauschMitte = 2400.0, abklingMs = 7.0, zufall = zufall, schlag = 0.3f)
        val spitze = out.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-3f)
        return ShortArray(n) { i -> (out[i] / spitze * 0.9f * Short.MAX_VALUE).toInt().toShort() }
    }

    private fun anschlag(
        out: FloatArray, beginn: Double, laut: Float, resonanz: Double, rauschMitte: Double,
        abklingMs: Double, zufall: Random, schlag: Float,
    ) {
        val start = (beginn * rate).toInt()
        // Bandpass (Biquad, RBJ) für das Rauschen
        val w0 = 2 * PI * rauschMitte / rate
        val q = 1.4
        val alpha = sin(w0) / (2 * q)
        val b0 = alpha; val b2 = -alpha
        val a0 = 1 + alpha; val a1 = -2 * kotlin.math.cos(w0); val a2 = 1 - alpha
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        val laenge = (rate * 0.06).toInt()
        for (i in 0 until laenge) {
            val k = start + i
            if (k >= out.size) break
            val t = i.toDouble() / rate
            val huelle = exp(-t * 1000 / abklingMs) * (1 - exp(-t * 1000 / 0.15))
            val x = zufall.nextDouble(-1.0, 1.0)
            val y = (b0 * x + b2 * x2 - a1 * y1 - a2 * y2) / a0
            x2 = x1; x1 = x; y2 = y1; y1 = y
            val ton = sin(2 * PI * resonanz * t) * exp(-t * 1000 / (abklingMs * 1.5))
            val tief = sin(2 * PI * 170 * t) * exp(-t * 1000 / 14.0) * schlag
            out[k] += (laut * (1.6 * y * huelle + 0.35 * ton + tief)).toFloat()
        }
    }
}
