package io.github.veritasx1.licam.ui

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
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
import io.github.veritasx1.licam.camera.Messschalter
import li.material.LiGlas
import li.material.LiMaterialRegel
import li.material.liDruecken

/**
 * Liquid Glass über dem Livebild (Olaf 23.10.: „bitte denkt an das liquid glass“, dann „wirkt die reflexion wie mit
 * 5 fps“ und „auf schwarzem hintergrund … gibt es nichts zu reflektieren“). Die Brechung läuft als RenderEffect
 * direkt auf der Vorschau und damit in jedem Kamerabild, ohne Kopie zur CPU: Ein Shader kennt alle Glasflächen (bis
 * 12 abgerundete Rechtecke) und holt im Randband jeder Fläche das Bild von innen heran wie LiLaunch. Über dem
 * schwarzen Rand gibt es nichts zu brechen; dort bleibt nur dunkles Glas mit Lichtkante und Rand (LiGlas).
 */
class LiveGlas {
    private val flaechen = LinkedHashMap<Any, Pair<RectF, Float>>()
    private var vorschau: PreviewView? = null
    private val lage = IntArray(2)
    private var shader: Any? = null
    private val umbau = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> anwenden() }
    // Bildwechsel (Foto 4:3 ↔ Video 16:9) setzt die Transformation der TextureView neu, sobald der Strom läuft
    private val strom = androidx.lifecycle.Observer<PreviewView.StreamState> {
        if (it == PreviewView.StreamState.STREAMING) vorschau?.post { anwenden() }
    }
    private val tvMatrix = android.graphics.Matrix()
    private val bildRect = RectF()

    fun verbinden(v: PreviewView) {
        vorschau = v
        v.addOnLayoutChangeListener(umbau)
        v.previewStreamState.observeForever(strom)
        anwenden()
    }

    fun trennen(v: PreviewView) {
        v.removeOnLayoutChangeListener(umbau)
        v.previewStreamState.removeObserver(strom)
        v.setRenderEffect(null)
        if (vorschau === v) vorschau = null
    }

    fun setze(schluessel: Any, fensterRect: RectF, eckePx: Float) {
        val alt = flaechen[schluessel]
        if (alt != null && alt.first == fensterRect && alt.second == eckePx) return
        flaechen[schluessel] = RectF(fensterRect) to eckePx
        anwenden()
    }

    fun entferne(schluessel: Any) {
        if (flaechen.remove(schluessel) != null) anwenden()
    }

    private fun anwenden() {
        val v = vorschau ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !LiGlas.moeglich() ||
            !LiMaterialRegel.unschaerfeMoeglich(v.context)
        ) {
            v.setRenderEffect(null)
            return
        }
        effekt(v)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun effekt(v: PreviewView) {
        v.getLocationInWindow(lage)
        // Wo liegt das Livebild in der Vorschau? Glas über dem schwarzen Rand bricht nichts (Olaf 23.10.: „auch da
        // stehen die kapseln auf schwarzem grund“); liegt keine Fläche über dem Bild, bleibt der Effekt ganz aus –
        // er kostet sonst in jedem Kamerabild eine eigene Ebene (Michelle 0.8.9: 88–94 % zu späte Bilder)
        val tv = (0 until v.childCount).map { v.getChildAt(it) }.firstOrNull { it is android.view.TextureView }
            as? android.view.TextureView
        if (tv == null || tv.width <= 0) {
            v.setRenderEffect(null)
            return
        }
        tv.getTransform(tvMatrix)
        bildRect.set(0f, 0f, tv.width.toFloat(), tv.height.toFloat())
        tvMatrix.mapRect(bildRect)
        bildRect.offset(tv.left.toFloat(), tv.top.toFloat())
        if (!bildRect.intersect(0f, 0f, v.width.toFloat(), v.height.toFloat())) {
            v.setRenderEffect(null)
            return
        }
        // Shader-Fehler (anderer GPU-Treiber) dürfen die Kamera nicht beenden: dann bleibt die Vorschau ungebrochen
        val s = (shader as? RuntimeShader) ?: runCatching { RuntimeShader(LINSE) }
            .onFailure { android.util.Log.w("LiCam", "Glas-Shader", it) }.getOrNull()?.also { shader = it } ?: return
        val rects = FloatArray(MAX * 4)
        val radien = FloatArray(MAX)
        var n = 0
        for ((r, ecke) in flaechen.values) {
            if (n >= MAX) break
            if (!RectF.intersects(bildRect, RectF(r.left - lage[0], r.top - lage[1], r.right - lage[0], r.bottom - lage[1]))) continue
            rects[n * 4] = r.left - lage[0]
            rects[n * 4 + 1] = r.top - lage[1]
            rects[n * 4 + 2] = r.right - lage[0]
            rects[n * 4 + 3] = r.bottom - lage[1]
            radien[n] = ecke
            n++
        }
        val dichte = v.resources.displayMetrics.density
        if (n == 0) {
            v.setRenderEffect(null)
            return
        }
        s.setFloatUniform("rects", rects)
        s.setFloatUniform("radien", radien)
        s.setFloatUniform("anzahl", n.toFloat())
        s.setFloatUniform("band", BAND_DP * dichte)
        s.setFloatUniform("staerke", STAERKE_DP * dichte)
        v.setRenderEffect(RenderEffect.createRuntimeShaderEffect(s, "inhalt"))
    }

    companion object {
        private const val MAX = 12
        /** Randband wie LiGlas (11,6 pt), höchstens die halbe kürzere Seite. */
        private const val BAND_DP = 11.6f
        /** Größter Versatz am äußersten Rand. */
        private const val STAERKE_DP = 7f

        private const val LINSE = """
            uniform shader inhalt;
            uniform float4 rects[12];
            uniform float radien[12];
            uniform float anzahl;
            uniform float band;
            uniform float staerke;

            float kasten(float2 p, float2 h, float r) {
                float2 q = abs(p) - h + r;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            half4 main(float2 xy) {
                for (int i = 0; i < 12; i++) {
                    if (float(i) >= anzahl) break;
                    float4 R = rects[i];
                    // Ausschnitt: nur Bildpunkte im Randband der Fläche kosten Rechnung (Michelle 0.8.10: offenes
                    // Werkzeugmenü 87 % zu spät, weil jeder Punkt der Vorschau alle Flächen durchrechnete)
                    if (xy.x < R.x || xy.y < R.y || xy.x > R.z || xy.y > R.w) continue;
                    float2 h = (R.zw - R.xy) * 0.5;
                    float2 p = xy - (R.xy + h);
                    float b = min(band, min(h.x, h.y));
                    float2 innen = h - abs(p);
                    // weiter als das Band vom Rand: unverändert (Ecken: Abstand zum Rundbogen ist größer als zur Seite)
                    if (min(innen.x, innen.y) >= b) return inhalt.eval(xy);
                    float r = min(radien[i], min(h.x, h.y));
                    float d = kasten(p, h, r);
                    if (d >= 0.0) continue;
                    float t = clamp(-d / b, 0.0, 1.0);
                    float2 g = float2(
                        kasten(p + float2(1.0, 0.0), h, r) - kasten(p - float2(1.0, 0.0), h, r),
                        kasten(p + float2(0.0, 1.0), h, r) - kasten(p - float2(0.0, 1.0), h, r));
                    float2 n = g / max(length(g), 1e-4);
                    float k = (1.0 - t) * (1.0 - t);
                    // Rand holt von innen: weiter innen abtasten, am äußersten Rand am stärksten
                    return inhalt.eval(xy - n * staerke * k);
                }
                return inhalt.eval(xy);
            }
        """
    }
}

val LocalLiveGlas = staticCompositionLocalOf<LiveGlas?> { null }

/** Hängt die Brechung an die Vorschau, solange der Bildschirm sichtbar ist. */
@Composable
fun LiveGlasQuelle(glas: LiveGlas, vorschau: PreviewView) {
    DisposableEffect(glas, vorschau) {
        glas.verbinden(vorschau)
        onDispose { glas.trennen(vorschau) }
    }
}

/**
 * Glasfläche: meldet ihre Lage an [LiveGlas] (die Brechung zeichnet die Vorschau in jedem Bild selbst) und zeichnet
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
    val stand = remember { FloatArray(2) }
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
        .onGloballyPositioned { val p = it.positionInWindow(); stand[0] = p.x; stand[1] = p.y }
        .drawWithContent {
            rect.set(0f, 0f, size.width, size.height)
            val outline = form.createOutline(size, layoutDirection, this)
            val ecke = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: (size.minDimension / 2)
            fenster.set(stand[0], stand[1], stand[0] + size.width, stand[1] + size.height)
            if (brechen && Messschalter.glaseffekt) quelle.setze(schluessel, fenster, ecke)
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
