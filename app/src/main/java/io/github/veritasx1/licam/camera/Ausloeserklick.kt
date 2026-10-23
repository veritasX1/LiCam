package io.github.veritasx1.licam.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaActionSound

/**
 * Eigener Auslöserklick (Olaf 23.10., bda9d7f7: „ja, eigenen klick nachbauen“): kein aufgenommener Apple-Ton, sondern
 * hier aus Rauschen erzeugt – Nr. [nummer] der Auswahlseite (KlickSynthese). Im Lautlos-/Vibrationsmodus still, außer
 * wo das Land den Ton vorschreibt.
 */
class Ausloeserklick(private val context: Context) {
    /** Olafs Wahl auf der Auswahlseite (23.10.: „nehmen wir erstmal 19“), vorläufig. */
    private val nummer = 19
    private val rate = KlickSynthese.RATE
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
        val pcm = KlickSynthese.pcm(nummer)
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

}
