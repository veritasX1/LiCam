package io.github.veritasx1.licam.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Eine Aufnahme von LiCam in der Mediathek des Geräts. */
data class Aufnahme(val uri: Uri, val video: Boolean, val datum: Long)

/**
 * Wo LiCam ablegt: DCIM/LiCam in der Mediathek des Geräts, damit jede Galerie die Aufnahmen findet. Gelesen werden
 * nur die eigenen Einträge – dafür braucht Android ab 11 keine Speicherrechte.
 */
object Ablage {
    const val ORDNER = "LiCam"
    private val relativ = "${Environment.DIRECTORY_DCIM}/$ORDNER"

    /** Name nach dem Augenblick des Auslösens [zeit] – nicht nach dem Speichern (3579c4a5: HDR lag 17 s daneben). */
    fun name(video: Boolean, zeit: Long = System.currentTimeMillis()): String =
        (if (video) "VID_" else "IMG_") + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(Date(zeit))

    /** [zeit]: wann ausgelöst wurde – Dateiname und MediaStore DATE_TAKEN (sonst NULL, Galerien raten dann ein Datum). */
    fun fotoWerte(zeit: Long = System.currentTimeMillis()): ContentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name(false, zeit))
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativ)
        put(MediaStore.MediaColumns.DATE_TAKEN, zeit)
    }

    fun videoWerte(zeit: Long = System.currentTimeMillis()): ContentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DATE_TAKEN, zeit)
        put(MediaStore.MediaColumns.DISPLAY_NAME, name(true, zeit))
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativ)
    }

    /** Alle eigenen Aufnahmen, neueste zuerst. */
    fun alle(context: Context): List<Aufnahme> {
        val liste = ArrayList<Aufnahme>()
        fun lies(tabelle: Uri, video: Boolean) {
            context.contentResolver.query(
                tabelle,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_TAKEN),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$relativ%"),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val datum = c.getLong(2).takeIf { it > 0 } ?: (c.getLong(1) * 1000)
                    liste += Aufnahme(ContentUris.withAppendedId(tabelle, id), video, datum)
                }
            }
        }
        runCatching { lies(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false) }
        runCatching { lies(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true) }
        return liste.sortedByDescending { it.datum }
    }

    fun vorschau(context: Context, aufnahme: Aufnahme, groesse: Int): Bitmap? =
        runCatching { context.contentResolver.loadThumbnail(aufnahme.uri, Size(groesse, groesse), null) }.getOrNull()

    fun loeschen(context: Context, aufnahme: Aufnahme): Boolean =
        runCatching { context.contentResolver.delete(aufnahme.uri, null, null) > 0 }.getOrDefault(false)
}
