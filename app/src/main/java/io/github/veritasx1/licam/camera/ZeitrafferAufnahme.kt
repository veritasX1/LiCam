package io.github.veritasx1.licam.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.camera.core.ImageProxy
import java.io.File

/**
 * Zeitraffer ohne Umrechnen (Michelle 0.4.1: 17 s nach einer Minute): Die Bildanalyse liefert Kamerabilder, davon
 * wird im Abstand [abstandMs] eines genommen und gleich als H.264 mit 30 Bildern/s geschrieben. Nach dem Stopp ist die
 * Datei sofort fertig. Der Abstand verdoppelt sich alle zehn Minuten, damit lange Aufnahmen nicht endlos werden (iOS
 * verlängert ihn ähnlich; Apples genaue Regel ist nicht veröffentlicht, Recherche 8.5).
 */
class ZeitrafferAufnahme(private val ziel: File) {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var spur = -1
    private var gestartet = false
    private var bilder = 0L
    private var naechstes = 0L
    private var beginn = 0L
    @Volatile var laeuft = true
        private set

    /** Abstand zwischen zwei Bildern: 0,5 s (= 15-fach bei 30 Bildern/s), alle zehn Minuten doppelt so lang. */
    private fun abstandMs(jetzt: Long): Long = 500L shl ((jetzt - beginn) / 600_000L).toInt().coerceAtMost(5)

    /** Ein Bild der Analyse; nur jedes im Abstand wird geschrieben. Läuft auf dem Analyse-Faden. */
    fun bild(image: ImageProxy) {
        if (!laeuft) return
        val jetzt = System.currentTimeMillis()
        if (beginn == 0L) beginn = jetzt
        if (jetzt < naechstes) return
        naechstes = jetzt + abstandMs(jetzt)
        val c = codec ?: oeffnen(image.width, image.height, image.imageInfo.rotationDegrees)
        val index = c.dequeueInputBuffer(10_000)
        if (index < 0) return
        val eingang = c.getInputImage(index) ?: return
        kopiere(image, eingang)
        c.queueInputBuffer(index, 0, image.width * image.height * 3 / 2, bilder * 1_000_000L / 30, 0)
        bilder++
        abholen(false)
    }

    fun beenden() {
        laeuft = false
        val c = codec ?: return
        val index = c.dequeueInputBuffer(50_000)
        if (index >= 0) c.queueInputBuffer(index, 0, 0, bilder * 1_000_000L / 30, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        abholen(true)
        runCatching { c.stop() }
        c.release()
        if (gestartet) runCatching { muxer?.stop() }
        muxer?.release()
        codec = null
        muxer = null
    }

    val hatBilder get() = gestartet && bilder > 0

    /** [drehung]: wie das Kamerabild gedreht gehört – steht als Hinweis in der MP4. */
    private fun oeffnen(breite: Int, hoehe: Int, drehung: Int): MediaCodec {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, breite, hoehe).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, breite * hoehe * 6)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        codec = c
        muxer = MediaMuxer(ziel.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { setOrientationHint(drehung) }
        return c
    }

    private fun abholen(bisEnde: Boolean) {
        val c = codec ?: return
        val info = MediaCodec.BufferInfo()
        var leer = 0
        while (true) {
            val index = c.dequeueOutputBuffer(info, if (bisEnde) 20_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!bisEnde || ++leer > 50) return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    spur = muxer!!.addTrack(c.outputFormat)
                    muxer!!.start()
                    gestartet = true
                }
                index >= 0 -> {
                    val daten = c.getOutputBuffer(index)
                    if (daten != null && info.size > 0 && gestartet && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        muxer!!.writeSampleData(spur, daten, info)
                    }
                    c.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /** YUV-Ebenen mit beliebigen Zeilen- und Pixelabständen in das Eingangsbild des Encoders. */
    private fun kopiere(quelle: ImageProxy, ziel: android.media.Image) {
        for (e in 0 until 3) {
            val q = quelle.planes[e]
            val z = ziel.planes[e]
            val breite = if (e == 0) quelle.width else quelle.width / 2
            val hoehe = if (e == 0) quelle.height else quelle.height / 2
            val qb = q.buffer
            val zb = z.buffer
            if (q.pixelStride == 1 && z.pixelStride == 1) {
                val zeile = ByteArray(breite)
                for (y in 0 until hoehe) {
                    qb.position(y * q.rowStride)
                    qb.get(zeile, 0, breite)
                    zb.position(y * z.rowStride)
                    zb.put(zeile, 0, breite)
                }
            } else {
                for (y in 0 until hoehe) {
                    val qz = y * q.rowStride
                    val zz = y * z.rowStride
                    for (x in 0 until breite) zb.put(zz + x * z.pixelStride, qb.get(qz + x * q.pixelStride))
                }
            }
        }
    }
}
