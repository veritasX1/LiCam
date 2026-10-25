package io.github.veritasx1.licam.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaActionSound

/**
 * Eigener Auslöserklick (Olaf 23.10., bda9d7f7: „ja, eigenen klick nachbauen“): kein aufgenommener Apple-Ton, sondern
 * hier aus Rauschen erzeugt – Nachbau der von Olaf gewählten Vorlage (KlickSynthese.vorlage). Im Lautlos-/Vibrationsmodus still, außer
 * wo das Land den Ton vorschreibt.
 */
class Ausloeserklick(private val context: Context) {
    // Standardton ist der Nachbau – eigenes Werk, frei lizenziert (Olaf 25.10. nach Hörvergleich: „alle gut, su dir was
    // aus“, Michelle wählt den Nachbau). Der sfxengine-Platzhalter ist aus allen Builds raus.
    // Olaf 23.10.: zuerst Nr. 19 der Auswahlseite, dann „liegt in ~/Downloads, bau ihn nach“ → Nachbau der Vorlage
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

    fun freigeben() {
        runCatching { spur.release() }
    }

    private fun erzeugen(): AudioTrack {
        // synthetischer Nachbau (bda9d7f7), statt der älteren Pixabay-Vorlage
        val pcm = KlickSynthese.platzhalterNachbau()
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
