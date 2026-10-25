package io.github.veritasx1.licam.ui

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import io.github.veritasx1.licam.camera.GlasProzessor
import io.github.veritasx1.licam.camera.Messschalter
import li.material.LiGlas
import li.material.LiMaterialRegel
import li.material.liDruecken

/**
 * Liquid Glass über dem Livebild (Olaf 23.10.: „bitte denkt an das liquid glass“, 25.10.: „die glaselemente in licam
 * sind noch auf dem alten stand“). Sammelt die Glasflächen des Bildschirms in Pixeln der Vorschau und gibt sie mit der
 * Abbildung Sensor → Vorschau an den [GlasProzessor] im Kamerastrom; der bricht und unschärft dort mit jedem Bild.
 * Vorher (0.8.14) lief die Brechung als RenderEffect auf der Vorschau und kostete je Kamerabild eine eigene Ebene.
 */
class LiveGlas(private val prozessor: GlasProzessor) {
    private val flaechen = LinkedHashMap<Any, Triple<RectF, Float, Boolean>>()
    private var vorschau: PreviewView? = null
    private val lage = IntArray(2)
    private var rateRueckruf = false
    private val umbau = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> anwenden() }
    // Bildwechsel (Foto 4:3 ↔ Video 16:9, Kamerawechsel) ändert die Abbildung Sensor → Vorschau, sobald der Strom läuft
    private val strom = androidx.lifecycle.Observer<PreviewView.StreamState> {
        if (it == PreviewView.StreamState.STREAMING) vorschau?.post { anwenden(); bildrateWuenschen() }
    }

    /**
     * Die Sucheroberfläche liefert 30 Bilder/s und zog das Display auf 60 Hz (Michelle 0.8.21/0.8.22, der Fensterwunsch
     * allein griff nicht): an der Surface die höchste Rate des Displays wünschen. Loggt dazu die Art der Ansicht.
     */
    private fun bildrateWuenschen() {
        val v = vorschau ?: return
        val kind = (0 until v.childCount).map { v.getChildAt(it) }.firstOrNull()
        val hz = v.display?.supportedModes?.maxOfOrNull { it.refreshRate }
        android.util.Log.i("LiCam-Neu", "Sucher: ${kind?.javaClass?.simpleName}, Anzeige ${v.display?.mode?.refreshRate} Hz, wünsche $hz Hz")
        if (hz == null) return
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            v.setRequestedFrameRate(android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
            kind?.setRequestedFrameRate(android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
        }
        val sv = kind as? android.view.SurfaceView ?: return
        // Wunsch über SurfaceControl, jedes Mal wenn die Fläche (neu) entsteht – vorher lief setFrameRate, wirkte aber
        // nicht (Michelle 0.8.35: weiter 60 Hz), vermutlich war die Fläche noch nicht gültig oder wurde neu angelegt
        fun wuenschen() = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 31 && sv.holder.surface.isValid) {
                // Michelles Gegenprobe (0.8.36: 120 kam nicht an): die Fläche meldet ehrlich 30 fps als feste Quelle und
                // erlaubt nur nahtloses Umschalten – dann muss das System für sie nicht auf 60 Hz gehen, der Fenstermodus
                // (120 Hz, MainActivity) kann gelten
                android.view.SurfaceControl.Transaction()
                    .setFrameRate(sv.surfaceControl, 30f, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
                    .apply()
                android.util.Log.i("LiCam-Neu", "Sucheroberfläche: 30 fps feste Quelle, nur nahtlos (Display kann $hz)")
            }
        }.onFailure { android.util.Log.w("LiCam-Neu", "setFrameRate", it) }
        wuenschen()
        if (!rateRueckruf) {
            rateRueckruf = true
            sv.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(h: android.view.SurfaceHolder) { wuenschen() }
                override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, b: Int, ht: Int) { wuenschen() }
                override fun surfaceDestroyed(h: android.view.SurfaceHolder) = Unit
            })
        }
    }

    fun verbinden(v: PreviewView) {
        vorschau = v
        v.addOnLayoutChangeListener(umbau)
        v.previewStreamState.observeForever(strom)
        anwenden()
    }

    fun trennen(v: PreviewView) {
        v.removeOnLayoutChangeListener(umbau)
        v.previewStreamState.removeObserver(strom)
        if (vorschau === v) vorschau = null
        prozessor.setze(FloatArray(0), null, 0f, 0f, 0f, 1f)
    }

    fun setze(schluessel: Any, fensterRect: RectF, eckePx: Float, blatt: Boolean = false) {
        val alt = flaechen[schluessel]
        if (alt != null && alt.first == fensterRect && alt.second == eckePx && alt.third == blatt) return
        flaechen[schluessel] = Triple(RectF(fensterRect), eckePx, blatt)
        anwenden()
    }

    fun entferne(schluessel: Any) {
        if (flaechen.remove(schluessel) != null) anwenden()
    }

    @androidx.annotation.OptIn(androidx.camera.view.TransformExperimental::class)
    private fun anwenden() {
        val v = vorschau ?: return
        if (!Messschalter.glaseffekt || !LiMaterialRegel.unschaerfeMoeglich(v.context)) {
            prozessor.setze(FloatArray(0), null, 0f, 0f, 0f, 1f)
            return
        }
        v.getLocationInWindow(lage)
        val werte = FloatArray(flaechen.size.coerceAtMost(MAX) * 6)
        var n = 0
        // Blätter zuerst: Knöpfe, die darüber liegen, sieht man durch das Blatt ohnehin nicht
        for ((r, ecke, blatt) in flaechen.values.sortedByDescending { it.third }) {
            if (n >= MAX) break
            werte[n * 6] = r.left - lage[0]
            werte[n * 6 + 1] = r.top - lage[1]
            werte[n * 6 + 2] = r.right - lage[0]
            werte[n * 6 + 3] = r.bottom - lage[1]
            werte[n * 6 + 4] = ecke
            werte[n * 6 + 5] = if (blatt) 1f else 0f
            n++
        }
        val dichte = v.resources.displayMetrics.density
        prozessor.setze(
            werte, v.sensorToViewTransform, BAND_DP * dichte, STAERKE_DP * dichte,
            Messschalter.glasSigma * dichte, Messschalter.glasSaettigung,
        )
    }

    companion object {
        private const val MAX = 12
        /** Randband wie LiGlas (11,6 pt), höchstens die halbe kürzere Seite. */
        private const val BAND_DP = 11.6f
        /** Größter Versatz am äußersten Rand. */
        private const val STAERKE_DP = 7f
    }
}

val LocalLiveGlas = staticCompositionLocalOf<LiveGlas?> { null }

/** Meldet die Glasflächen an den Kamerastrom, solange der Bildschirm sichtbar ist. */
@Composable
fun LiveGlasQuelle(glas: LiveGlas, vorschau: PreviewView) {
    DisposableEffect(glas, vorschau) {
        glas.verbinden(vorschau)
        onDispose { glas.trennen(vorschau) }
    }
}

/**
 * Glasfläche: meldet ihre Lage an [LiveGlas] (Brechung und Unschärfe zeichnet der Kamerastrom in jedem Bild, [GlasProzessor]) und zeichnet
 * darüber Tönung, Lichtkante und Rand aus LiGlas. Ohne Quelle, unter Android 13 oder mit abgeschalteter Unschärfe
 * bleibt die flache Fläche ([glasFlach]). [brechen] = false für Glas auf deckendem Grund (Werkzeugmenü): dort ist
 * das Livebild nicht zu sehen, die Brechung kostete nur Bildzeit (Michelle 0.8.11: Menü offen 86 % zu spät).
 * [druecken] = false für Flächen, die man nicht antippt (Menüfeld, Regler-Pad).
 */
fun Modifier.glas(
    form: Shape,
    hell: Boolean = false,
    art: LiGlas = LiGlas.KLEIN,
    brechen: Boolean = true,
    druecken: Boolean = true,
    blatt: Boolean = false,
): Modifier = composed {
    val quelle = LocalLiveGlas.current
    val context = LocalContext.current
    // Berührung wie Apple .interactive(): anschwellen und Licht unter dem Finger (LiBewegung, e6d0ae72)
    val basis = if (druecken) liDruecken(form) else this
    if (quelle == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !LiGlas.moeglich() ||
        !LiMaterialRegel.unschaerfeMoeglich(context)
    ) {
        return@composed basis.glasFlach(form, hell)
    }
    val schluessel = remember { Any() }
    DisposableEffect(quelle) { onDispose { quelle.entferne(schluessel) } }
    val stand = remember { floatArrayOf(0f, 0f, -1f) }   // x, y im Fenster, Eckenradius (−1 = noch nicht gezeichnet)
    val pinsel = remember(art) { LiGlas.Pinsel(art) }
    val rect = remember { RectF() }
    val fenster = remember { RectF() }
    val pfad = remember { Path() }
    val toenung = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    basis
        // Eigene Ebene: Lichtkante und Rand (AGSL) werden nur bei Änderung neu gerechnet. Ohne sie zeichnet HWUI mit
        // jedem Kamerabild alle Glasflächen neu (Michelle 0.8.12: Menü offen 78 %, auch ohne Brechung)
        .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .clip(form)
        .onGloballyPositioned {
            val p = it.positionInWindow()
            stand[0] = p.x; stand[1] = p.y
            // Gleitet die Fläche per graphicsLayer (Menüblatt), zeichnet sie nicht neu – die Lage kommt dann von hier
            if (stand[2] >= 0f && brechen && Messschalter.glaseffekt) {
                fenster.set(p.x, p.y, p.x + it.size.width, p.y + it.size.height)
                quelle.setze(schluessel, fenster, stand[2], blatt)
            }
        }
        .drawWithContent {
            Zaehler.zaehle("D:glas")
            rect.set(0f, 0f, size.width, size.height)
            val outline = form.createOutline(size, layoutDirection, this)
            val ecke = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: (size.minDimension / 2)
            stand[2] = ecke
            fenster.set(stand[0], stand[1], stand[0] + size.width, stand[1] + size.height)
            if (brechen && Messschalter.glaseffekt) quelle.setze(schluessel, fenster, ecke, blatt)
            pfad.reset()
            pfad.addRoundRect(rect, ecke, ecke, Path.Direction.CW)
            drawIntoCanvas { canvas ->
                val n = canvas.nativeCanvas
                // dunkles Glas wie am iPhone (hell: QR-Kapsel); über Schwarz bleibt nur das
                toenung.color = if (hell) 0x66FFFFFF else 0x38000000
                n.drawPath(pfad, toenung)
                if (n.isHardwareAccelerated) {
                    n.drawPath(pfad, pinsel.kante(context, rect, ecke, 1f, true))
                    n.drawPath(pfad, pinsel.rand(context, 1f, true))
                }
            }
            drawContent()
        }
}
