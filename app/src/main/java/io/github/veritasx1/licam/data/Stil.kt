package io.github.veritasx1.licam.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import io.github.veritasx1.licam.R

/**
 * Fotografische Stile ohne KI (Recherche 2.1, K11): ein globaler Look je Stil plus „Ton“ und „Wärme“ wie das iOS-Pad.
 * Apple passt Haut und Himmel „intelligent“ an – das geht ohne Bilderkennung nicht, hier wirkt alles aufs ganze Bild.
 * Die Namen folgen den älteren iOS-Stilen und -Filtern, die Werte sind eigene Schätzungen.
 */
enum class Stil(val titel: Int, val saettigung: Float, val kontrast: Float, val waerme: Float, val mono: Boolean = false, val tonung: Float = 0f) {
    STANDARD(R.string.style_standard, 1f, 1f, 0f),
    LEBENDIG(R.string.style_vivid, 1.35f, 1.05f, 0f),
    KONTRASTREICH(R.string.style_rich, 1.1f, 1.25f, 0f),
    // Warm/Kühl als Farbton (Kanalverstärkung), nicht als Versatz: der hob auch Grau zu kräftigen Farben (Michelle 0.6.1:
    // Sättigung ×2,5)
    WARM(R.string.style_warm, 0.95f, 1f, 1f),
    KUEHL(R.string.style_cool, 0.95f, 1f, -1f),
    DRAMATISCH(R.string.style_dramatic, 0.8f, 1.35f, 0f),
    MONO(R.string.style_mono, 0f, 1.05f, 0f, mono = true),
    SILBERTON(R.string.style_silvertone, 0f, 1.15f, 0f, mono = true, tonung = 0.06f),
    NOIR(R.string.style_noir, 0f, 1.5f, 0f, mono = true),
    ;

    /**
     * Farbmatrix für Vorschau und Foto. Wie das iOS-Pad (Stile 2): [ton] senkrecht und [farbe] waagrecht je −1 … 1,
     * Mitte = Stil unverändert; [palette] 0 … 1 = wie stark der Stil wirkt (0 = Standard).
     */
    fun matrix(ton: Float, farbe: Float, palette: Float = 1f): ColorMatrix {
        val m = ColorMatrix()
        m.setSaturation((saettigung * (1f + 0.6f * farbe)).coerceAtLeast(0f))
        val k = kontrast * (1f + 0.4f * ton)
        val versatz = 128f * (1f - k)
        m.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, versatz, 0f, k, 0f, 0f, versatz, 0f, 0f, k, 0f, versatz, 0f, 0f, 0f, 1f, 0f)))
        // Farbton: Rot hoch und Blau runter (bzw. umgekehrt) als Faktor, Grau bleibt fast grau
        val rot = 1f + 0.07f * this.waerme
        val blau = 1f - 0.09f * this.waerme
        val gruen = 1f + 0.01f * this.waerme
        val t = tonung * 255f
        m.postConcat(ColorMatrix(floatArrayOf(rot, 0f, 0f, 0f, t, 0f, gruen, 0f, 0f, t * 0.6f, 0f, 0f, blau, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
        if (palette >= 1f) return m
        // Palette: zwischen unverändertem Bild und vollem Stil mischen
        val a = m.array
        val ident = ColorMatrix().array
        return ColorMatrix(FloatArray(20) { ident[it] + (a[it] - ident[it]) * palette.coerceIn(0f, 1f) })
    }

    fun neutral(ton: Float, farbe: Float, palette: Float = 1f) = palette <= 0f || (this == STANDARD && ton == 0f && farbe == 0f)

    companion object {
        /**
         * Wendet den Stil auf ein gespeichertes JPEG an (an Ort und Stelle); die EXIF-Angaben (Drehung, Zeit, Ort)
         * bleiben. Läuft im Hintergrund; bei Fehlern bleibt das ungestaltete Foto stehen.
         */
        fun anwenden(context: Context, uri: Uri, stil: Stil, ton: Float, farbe: Float, palette: Float): Boolean = runCatching {
            val resolver = context.contentResolver
            val exif = resolver.openInputStream(uri)?.use { ExifInterface(it) } ?: return false
            val merken = EXIF_FELDER.mapNotNull { f -> exif.getAttribute(f)?.let { f to it } }
            val quelle = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return false
            val ziel = Bitmap.createBitmap(quelle.width, quelle.height, Bitmap.Config.ARGB_8888)
            Canvas(ziel).drawBitmap(quelle, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(stil.matrix(ton, farbe, palette)) })
            quelle.recycle()
            resolver.openOutputStream(uri, "wt")?.use { ziel.compress(Bitmap.CompressFormat.JPEG, 95, it) } ?: return false
            ziel.recycle()
            resolver.openFileDescriptor(uri, "rw")?.use { fd ->
                val neu = ExifInterface(fd.fileDescriptor)
                merken.forEach { (f, v) -> neu.setAttribute(f, v) }
                neu.saveAttributes()
            }
            true
        }.getOrDefault(false)

        /** Was beim Neuschreiben eines Fotos erhalten bleibt (auch HDR/Nacht übernehmen es, 3579c4a5). */
        val EXIF_FELDER = listOf(
            ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FLASH,
            ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF, ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_SOFTWARE,
        )
    }
}
