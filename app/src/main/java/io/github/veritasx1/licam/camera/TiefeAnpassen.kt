package io.github.veritasx1.licam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log

/**
 * „Tiefe anpassen“ (K17, wie Fotos › Bearbeiten › ƒ am iPhone): Aus dem privat gesicherten Original und der Tiefe
 * wird die Unschärfe mit neuer Stärke neu gerechnet und das Foto in der Mediathek ersetzt; die EXIF-Daten bleiben.
 * Blende wie am iPhone ƒ/16 (fast scharf) … ƒ/1,4 (sehr weich).
 */
object TiefeAnpassen {
    private fun ordner(context: Context) = java.io.File(context.filesDir, "tiefe")
    private fun id(uri: Uri) = runCatching { android.content.ContentUris.parseId(uri) }.getOrNull()

    fun hatTiefe(context: Context, uri: Uri): Boolean = id(uri)?.let { java.io.File(ordner(context), "$it.tiefe").exists() } ?: false

    /** Gespeicherte Stärke 0…1 (ab Werk 0,6 ≈ ƒ/2,8). */
    fun staerke(context: Context, uri: Uri): Float =
        id(uri)?.let { runCatching { java.io.File(ordner(context), "$it.staerke").readText().toFloat() }.getOrNull() } ?: 0.6f

    /** Blendenzahl zur Stärke, wie sie die Bedienung zeigt. */
    fun blende(staerke: Float): Float = (16.0 * Math.pow(1.4 / 16.0, staerke.coerceIn(0f, 1f).toDouble())).toFloat()

    fun neuRechnen(context: Context, uri: Uri, staerke: Float): Boolean = runCatching {
        val id = id(uri) ?: return false
        val ord = ordner(context)
        val original = java.io.File(ord, "$id.jpg").readBytes()
        val tiefe = java.io.DataInputStream(java.io.File(ord, "$id.tiefe").inputStream().buffered()).use { i ->
            val b = i.readInt(); val h = i.readInt(); val f = i.readFloat()
            val naehe = FloatArray(b * h) { i.readFloat() }
            if (i.available() >= 8) Portraet.Tiefe(b, h, naehe, f, i.readFloat(), i.readFloat()) else Portraet.Tiefe(b, h, naehe, f)
        }
        val bild = BitmapFactory.decodeByteArray(original, 0, original.size) ?: return false
        val weich = PortraetGpu.unschaerfen(bild, tiefe, staerke) ?: return false
        bild.recycle()
        val jpeg = java.io.ByteArrayOutputStream().also { weich.compress(Bitmap.CompressFormat.JPEG, 95, it); weich.recycle() }.toByteArray()
        // EXIF des jetzigen Fotos (Datum vom Auslösen, Ort, Drehung …) auf das neue übertragen
        val resolver = context.contentResolver
        val alt = resolver.openInputStream(uri)?.use { androidx.exifinterface.media.ExifInterface(it) }
        val zwischen = java.io.File(context.cacheDir, "tiefe-$id.jpg")
        zwischen.writeBytes(jpeg)
        val neu = androidx.exifinterface.media.ExifInterface(zwischen)
        if (alt != null) {
            (io.github.veritasx1.licam.data.Stil.EXIF_FELDER + androidx.exifinterface.media.ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
                .forEach { f -> alt.getAttribute(f)?.let { neu.setAttribute(f, it) } }
        }
        neu.saveAttributes()
        resolver.openOutputStream(uri, "wt")?.use { it.write(zwischen.readBytes()) }
        zwischen.delete()
        java.io.File(ord, "$id.staerke").writeText(staerke.toString())
        true
    }.onFailure { Log.w("LiCam", "Tiefe anpassen", it) }.getOrDefault(false)
}
