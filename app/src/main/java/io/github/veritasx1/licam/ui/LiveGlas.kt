package io.github.veritasx1.licam.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.view.TextureView
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import li.material.LiGlas
import li.material.LiMaterialRegel

/**
 * Liquid Glass über dem Livebild (Olaf 23.10.: „bitte denkt an das liquid glass“): Die Quelle ist das Sucherbild
 * selbst – etwa 15-mal je Sekunde verkleinert aus der TextureView geholt – statt einer vorab unscharfen Tapete wie in
 * LiLaunch. Jede Glasfläche bricht ihren Ausschnitt mit LiGlas (Linse, Lichtkante, Rand wie in LiLaunch).
 */
class LiveGlas {
    /** Verkleinertes Sucherbild, ohne die Anzeige-Transformation der TextureView. */
    var bild: Bitmap? = null
        private set
    /** Bildpunkte des Bilds → Fensterkoordinaten (Verkleinerung, Transformation der TextureView, Lage im Fenster). */
    val zuFenster = Matrix()
    /** Zählt jede neue Aufnahme; Glasflächen lesen ihn beim Zeichnen und zeichnen dadurch mit. */
    var takt by mutableIntStateOf(0)
        private set
    private val lage = IntArray(2)
    private val tvMatrix = Matrix()

    private var roh: Bitmap? = null
    private val zeichnen = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val abbilden = Matrix()

    /**
     * Holt das Sucherbild als Bild genau des sichtbaren Rahmens: die Transformation der TextureView (Zuschnitt,
     * Drehung) ist eingerechnet, abgeschnittene Teile fehlen (Michelle 0.8.7: Glas über dem schwarzen Rand zeigte Bild
     * von außerhalb). Außerhalb dieses Bilds tasten die Glasflächen nichts ab (DECAL).
     */
    fun holen(vorschau: PreviewView) {
        val tv = (0 until vorschau.childCount).map { vorschau.getChildAt(it) }.firstOrNull { it is TextureView } as? TextureView ?: return
        if (tv.width <= 0 || tv.height <= 0 || !tv.isAvailable) return
        val b = (tv.width / VERKLEINERUNG).coerceAtLeast(1)
        val h = (tv.height / VERKLEINERUNG).coerceAtLeast(1)
        val r = roh?.takeIf { it.width == b && it.height == h } ?: Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888).also { roh = it }
        tv.getBitmap(r)
        tv.getTransform(tvMatrix)
        // Rohbild (Ansichtsgröße/n, ohne Transformation) → sichtbarer Rahmen (Ansichtsgröße/n): S(n) · T · S(1/n)
        val n = VERKLEINERUNG.toFloat()
        abbilden.setScale(n, n)
        abbilden.postConcat(tvMatrix)
        abbilden.postScale(1f / n, 1f / n)
        val sicht = bild?.takeIf { it.width == b && it.height == h } ?: Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888)
        sicht.eraseColor(android.graphics.Color.BLACK)
        android.graphics.Canvas(sicht).drawBitmap(r, abbilden, zeichnen)
        bild = sicht
        tv.getLocationInWindow(lage)
        zuFenster.setScale(tv.width.toFloat() / b, tv.height.toFloat() / h)
        zuFenster.postTranslate(lage[0].toFloat(), lage[1].toFloat())
        takt++
    }

    companion object {
        // 1/6 und ≈ 10 Bilder/s: die Rückkopie aus der TextureView kostet sonst spürbar (Michelle 0.8.0)
        const val VERKLEINERUNG = 6
        const val TAKT_MS = 100L
    }
}

val LocalLiveGlas = staticCompositionLocalOf<LiveGlas?> { null }

/** Holt das Sucherbild im Takt, solange der Bildschirm sichtbar ist. */
@Composable
fun LiveGlasQuelle(glas: LiveGlas, vorschau: PreviewView) {
    LaunchedEffect(glas, vorschau) {
        while (true) {
            runCatching { glas.holen(vorschau) }
            delay(LiveGlas.TAKT_MS)
        }
    }
}

/**
 * Glasfläche über dem Livebild. Ohne Quelle, unter Android 13 oder mit abgeschalteter Unschärfe bleibt die bisherige
 * Fläche ([glasFlach]). [art] wählt die LiGlas-Stufe (klein für Knöpfe, regulär für große Flächen).
 */
fun Modifier.glas(form: Shape, hell: Boolean = false, art: LiGlas = LiGlas.KLEIN): Modifier = composed {
    val quelle = LocalLiveGlas.current
    val context = LocalContext.current
    if (quelle == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !LiGlas.moeglich() ||
        !LiMaterialRegel.unschaerfeMoeglich(context)
    ) {
        return@composed glasFlach(form, hell)
    }
    val stand = remember { FloatArray(2) }
    val pinsel = remember(art) { LiGlas.Pinsel(art) }
    val rect = remember { RectF() }
    val pfad = remember { Path() }
    val lokal = remember { Matrix() }
    val fuellung = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val toenung = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    this
        // Eigene Ebene: die Linse wird nur bei neuem Sucherbild neu gerechnet, sonst nur eingeblendet (Michelle 0.8.0:
        // 6–8 ms je Bild, weil die GPU das Glas mit jedem Kamerabild neu zeichnete)
        .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .clip(form)
        .onGloballyPositioned { val p = it.positionInWindow(); stand[0] = p.x; stand[1] = p.y }
        .drawWithContent {
            quelle.takt // mitzeichnen, sobald ein neues Sucherbild da ist
            val bild = quelle.bild
            rect.set(0f, 0f, size.width, size.height)
            val outline = form.createOutline(size, layoutDirection, this)
            val ecke = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: (size.minDimension / 2)
            pfad.reset()
            pfad.addRoundRect(rect, ecke, ecke, Path.Direction.CW)
            drawIntoCanvas { canvas ->
                val n = canvas.nativeCanvas
                if (bild != null && n.isHardwareAccelerated) {
                    lokal.set(quelle.zuFenster)
                    lokal.postTranslate(-stand[0], -stand[1])
                    // DECAL: außerhalb des Sucherrahmens durchsichtig statt der Randpixel (Streifen, beige Fläche)
                    val inhalt = BitmapShader(bild, Shader.TileMode.DECAL, Shader.TileMode.DECAL).apply {
                        setLocalMatrix(lokal)
                        // bilinear: sonst zeigt das Brechungsband die Pixelspalten der kleinen Fassung als Streifen
                        filterMode = BitmapShader.FILTER_MODE_LINEAR
                    }
                    // einfache Linse (ohne Rand-Frost und Farbsaum) – das Livebild ist ohnehin in Bewegung
                    fuellung.shader = pinsel.linse(context, inhalt, rect, ecke, einfach = true)
                    n.drawPath(pfad, fuellung)
                    // dunkles Glas wie am iPhone über dem Sucher (hell: QR-Kapsel)
                    toenung.color = if (hell) 0x66FFFFFF else 0x33000000
                    n.drawPath(pfad, toenung)
                    n.drawPath(pfad, pinsel.kante(context, rect, ecke, 1f, true))
                    n.drawPath(pfad, pinsel.rand(context, 1f, true))
                } else {
                    toenung.color = if (hell) 0x59FFFFFF else 0x47000000
                    n.drawPath(pfad, toenung)
                }
            }
            drawContent()
        }
}
