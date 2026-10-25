package io.github.veritasx1.licam.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Räumliche Szene ohne KI (33ba2718; Olaf: „räumliche scene unbedingt einbauen (abschaltbar bei bedarf)“): Aus der
 * beim Porträt gespeicherten Tiefe entstehen drei Schichten (fern, mitte, nah), die sich mit der Neigung des Telefons
 * gegeneinander verschieben. Der Hintergrund ist leicht vergrößert, damit die Ränder nicht frei werden (strecken statt
 * KI-Auffüllen). Ab Werk an, in den Einstellungen abschaltbar, aus bei „Animationen entfernen“ des Systems.
 *
 * Gibt false zurück, wenn es zu diesem Foto keine Tiefe gibt – dann zeigt die Ansicht das Foto wie bisher.
 */
@Composable
fun RaeumlicheSzene(uri: Uri, modifier: Modifier = Modifier): Boolean {
    val context = LocalContext.current
    val schichten by produceState<Schichten?>(null, uri) { value = withContext(Dispatchers.IO) { runCatching { laden(context, uri) }.getOrNull() } }
    val s = schichten ?: return false
    var neigung by remember { mutableStateOf(Offset.Zero) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        var start: FloatArray? = null
        val hoerer = object : SensorEventListener {
            private val r = FloatArray(9)
            private val o = FloatArray(3)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(r, e.values)
                SensorManager.getOrientation(r, o)
                val s0 = start ?: o.copyOf().also { start = it }
                // Neigung gegenüber dem Öffnen, ±15° → −1…1, weich nachgeführt
                val nx = ((o[2] - s0[2]) / 0.26f).coerceIn(-1f, 1f)
                val ny = ((o[1] - s0[1]) / 0.26f).coerceIn(-1f, 1f)
                neigung = Offset(neigung.x * 0.8f + nx * 0.2f, neigung.y * 0.8f + ny * 0.2f)
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        sensor?.let { sm.registerListener(hoerer, it, SensorManager.SENSOR_DELAY_GAME) }
        onDispose { sm?.unregisterListener(hoerer) }
    }
    Canvas(modifier.fillMaxSize()) {
        val sk = minOf(size.width / s.breite, size.height / s.hoehe)
        val w = s.breite * sk
        val h = s.hoehe * sk
        val links = (size.width - w) / 2
        val oben = (size.height - h) / 2
        val weg = w * 0.018f   // größter Versatz der nahen Schicht ≈ 1,8 % der Breite
        fun ebene(bild: ImageBitmap, faktor: Float, groesser: Float = 1f) {
            translate(links + neigung.x * weg * faktor, oben + neigung.y * weg * faktor) {
                scale(groesser, groesser, pivot = Offset(w / 2, h / 2)) {
                    drawImage(bild, IntOffset.Zero, IntSize(s.breite, s.hoehe), IntOffset.Zero, IntSize(w.roundToInt(), h.roundToInt()))
                }
            }
        }
        ebene(s.fern, -0.35f, 1.04f)
        ebene(s.mitte, 0.25f)
        ebene(s.nah, 1f)
    }
    return true
}

/** Ob die Räumliche Szene laufen soll (Einstellung und „Animationen entfernen“ des Systems). */
fun raeumlichErlaubt(context: Context, eingestellt: Boolean): Boolean {
    val animationen = android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    return eingestellt && animationen > 0f
}

private class Schichten(val breite: Int, val hoehe: Int, val fern: ImageBitmap, val mitte: ImageBitmap, val nah: ImageBitmap)

private fun laden(context: Context, uri: Uri): Schichten? {
    val id = runCatching { android.content.ContentUris.parseId(uri) }.getOrNull() ?: return null
    val ordner = java.io.File(context.filesDir, "tiefe")
    val tiefeDatei = java.io.File(ordner, "$id.tiefe").takeIf { it.exists() } ?: return null
    val original = java.io.File(ordner, "$id.jpg").takeIf { it.exists() } ?: return null
    // Bild in Bildschirmgröße, so gedreht wie es die EXIF-Lage verlangt; die Tiefe liegt in Sensorlage und wird mitgedreht
    val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(original.path, grenzen)
    val probe = Integer.highestOneBit(maxOf(1, maxOf(grenzen.outWidth, grenzen.outHeight) / 1600))
    val roh = BitmapFactory.decodeFile(original.path, BitmapFactory.Options().apply { inSampleSize = probe }) ?: return null
    val drehung = when (androidx.exifinterface.media.ExifInterface(original.path).getAttributeInt(
        androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL)) {
        androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    val (tb, th, naehe) = java.io.DataInputStream(tiefeDatei.inputStream().buffered()).use { i ->
        val b = i.readInt(); val h = i.readInt(); i.readFloat()
        Triple(b, h, FloatArray(b * h) { i.readFloat() })
    }
    // Tiefe als Graubild auf die Größe des (ungedrehten) Bilds
    val tiefeBild = Bitmap.createBitmap(IntArray(tb * th) { k -> val g = (naehe[k] * 255f).toInt().coerceIn(0, 255); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }, tb, th, Bitmap.Config.ARGB_8888)
    val tiefeGross = Bitmap.createScaledBitmap(tiefeBild, roh.width, roh.height, true)
    tiefeBild.recycle()
    val m = Matrix().apply { postRotate(drehung) }
    val bild = if (drehung != 0f) Bitmap.createBitmap(roh, 0, 0, roh.width, roh.height, m, true).also { roh.recycle() } else roh
    val tiefe = if (drehung != 0f) Bitmap.createBitmap(tiefeGross, 0, 0, tiefeGross.width, tiefeGross.height, m, true).also { tiefeGross.recycle() } else tiefeGross
    val n = bild.width * bild.height
    val px = IntArray(n).also { bild.getPixels(it, 0, bild.width, 0, 0, bild.width, bild.height) }
    val tp = IntArray(n).also { tiefe.getPixels(it, 0, tiefe.width, 0, 0, tiefe.width, tiefe.height) }
    tiefe.recycle()
    fun maske(von: Float, bis: Float): ImageBitmap {
        val aus = IntArray(n) { k ->
            val d = (tp[k] and 0xFF) / 255f
            val t = ((d - von) / (bis - von)).coerceIn(0f, 1f)
            val a = (t * t * (3 - 2 * t) * 255f).toInt()
            (a shl 24) or (px[k] and 0xFFFFFF)
        }
        return Bitmap.createBitmap(aus, bild.width, bild.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    return Schichten(bild.width, bild.height, bild.asImageBitmap(), maske(0.22f, 0.42f), maske(0.55f, 0.72f))
}
