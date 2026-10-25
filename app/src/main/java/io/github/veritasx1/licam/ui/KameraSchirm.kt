package io.github.veritasx1.licam.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import li.material.spec
import androidx.compose.ui.composed
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.veritasx1.licam.R
import io.github.veritasx1.licam.camera.Kamera
import io.github.veritasx1.licam.data.Blitz
import io.github.veritasx1.licam.data.Einstellungen
import io.github.veritasx1.licam.data.Format
import io.github.veritasx1.licam.data.Modus
import io.github.veritasx1.licam.data.VideoQualitaet
import io.github.veritasx1.licam.data.Werkzeug
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private val weiss = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)

/** Was der Bildschirm gerade zusätzlich zeigt (Fokus, Menü, Timer). */
private class Zustand {
    var fokus by mutableStateOf<Offset?>(null)
    var fokusZeit by mutableIntStateOf(0)
    private val menueZustand = mutableStateOf(false)
    // Spur für Michelles Nebenbefund 0.8.62 (nach Neuinstallation ist beim ersten Start das Menü offen): wer öffnet es?
    var menue: Boolean
        get() = menueZustand.value
        set(v) {
            if (v && !menueZustand.value) android.util.Log.i("LiCam-Menue", "Menü geöffnet", Throwable("Herkunft"))
            menueZustand.value = v
        }
    var timer by mutableIntStateOf(0)
    var countdown by mutableIntStateOf(0)
    var quickTake by mutableStateOf(false)
    var quickTakeGesperrt by mutableStateOf(false)
    var zoomRad by mutableStateOf(false)
    var bearbeiten by mutableStateOf(false)
}

/**
 * Hauptbildschirm wie die iOS-26/27-Kamera (Recherche 1.2/1.3, K1–K4): Sucher, oben links Videoformat, oben rechts Blitz
 * und Menüknopf, unten Zoomstufen über dem Auslöser, Miniatur links, Kamerawechsel rechts, Moduskapsel darunter.
 */
/**
 * Wie die iPhone-Kamera (785cf80c, Olaf 25.10.: „wenn ich das telefon quer halte drehen auch die elemente nicht“): der
 * Bildschirm bleibt im Hochformat, Symbole, Zoomstufen und Miniatur drehen sich weich um 90° mit der Lage des Telefons.
 */
internal val LokalDrehung = androidx.compose.runtime.compositionLocalOf { 0f }

/** Dreht ein Bedienelement mit der Lage (aufrecht für den, der das Telefon quer hält). */
internal fun Modifier.mitLage(): Modifier = composed {
    val winkel = LokalDrehung.current
    graphicsLayer { rotationZ = winkel }
}

@Composable
fun KameraSchirm(
    kamera: Kamera,
    einstellungen: Einstellungen,
    zuEinstellungen: () -> Unit,
    zurAnsicht: () -> Unit,
    ausloeser: AusloeserSignal,
) {
    // Liquid Glass bricht das Livebild (Olaf 23.10.): eine Quelle für alle Glasflächen dieses Bildschirms
    val liveGlas = remember { LiveGlas(kamera.glasProzessor) }
    LiveGlasQuelle(liveGlas, kamera.vorschau)
    // Lage → Winkel der Bedienelemente: links gedreht (ROTATION_90) +90°, rechts gedreht (ROTATION_270) −90°; kopfüber
    // bleibt aufrecht wie am iPhone. Weich mit der Feder aus LiMaterial.
    val ziel = when (kamera.drehung) {
        android.view.Surface.ROTATION_90 -> 90f
        android.view.Surface.ROTATION_270 -> -90f
        else -> 0f
    }
    val winkel by animateFloatAsState(ziel, li.material.LiBewegung.KNAPP.spec(), label = "lage")
    androidx.compose.runtime.CompositionLocalProvider(LocalLiveGlas provides liveGlas, LokalDrehung provides winkel) {
        KameraInhalt(kamera, einstellungen, zuEinstellungen, zurAnsicht, ausloeser)
    }
}

@Composable
private fun KameraInhalt(
    kamera: Kamera,
    einstellungen: Einstellungen,
    zuEinstellungen: () -> Unit,
    zurAnsicht: () -> Unit,
    ausloeser: AusloeserSignal,
) {
    val z = remember { Zustand() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val dichte = LocalDensity.current
    var timerJob by remember { mutableStateOf<Job?>(null) }

    fun ausloesen() {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        when {
            kamera.modus.video -> if (kamera.nimmtAuf) kamera.videoStopp() else kamera.videoStart()
            kamera.modus == Modus.PANO -> if (kamera.pano != null) kamera.panoStopp() else kamera.panoStart()
            z.quickTake -> { kamera.videoStopp(); z.quickTake = false; z.quickTakeGesperrt = false }
            z.countdown > 0 -> { timerJob?.cancel(); z.countdown = 0 }
            z.timer > 0 -> timerJob = scope.launch {
                for (s in z.timer downTo 1) { z.countdown = s; delay(1000) }
                z.countdown = 0
                kamera.foto()
            }
            else -> kamera.foto()
        }
    }
    // Lautstärketasten (MainActivity) lösen wie der Auslöser aus; lang gehalten = QuickTake bzw. Serie
    ausloeser.tippen = { ausloesen() }
    ausloeser.halten = { serie ->
        if (kamera.modus == Modus.FOTO) {
            if (serie) kamera.serieStart() else { z.quickTake = true; kamera.quickTakeStart() }
        }
    }
    ausloeser.loslassen = {
        kamera.serieStopp()
        if (z.quickTake && !z.quickTakeGesperrt) { kamera.videoStopp(); z.quickTake = false }
    }

    val aufnahmeLaeuft = kamera.nimmtAuf
    // Video-Bedienung (Laufzeit, Pause, Standfoto) nur bei Videoaufnahmen – Pano zeigt nur Pfeil und Stopp (iOS)
    val videoLaeuft = aufnahmeLaeuft && kamera.modus != Modus.PANO
    // Langdruck auf die Leiste oder einen ihrer Knöpfe: Menü gleich im Bearbeiten (iOS 27, Michelle 0.2.1)
    val bearbeitenOeffnen = {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        z.bearbeiten = true
        z.menue = true
    }
    // Zurück schließt zuerst das Menü, nicht die App (Michelle 0.1.0, K3)
    // z.menue wird nur in kleinen eigenen Bereichen gelesen: im Körper von KameraInhalt setzte jedes Öffnen die ganze
    // Kameraoberfläche neu zusammen (Michelles Mitschnitt 0.8.35: 25–41 ms je Menüwechsel)
    Lesen({ z.menue }) { offen -> androidx.activity.compose.BackHandler(enabled = offen) { z.menue = false } }
    // Kein schwarzer Grund hier: darunter liegt der Sucher als eigene View, schwarz ist der Fenstergrund (MainActivity)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val breite = maxWidth
        val video = kamera.modus.video || z.quickTake
        // Sucherrahmen: Foto im gewählten Format, Video 16:9; unter der oberen Leiste, leicht über der Mitte
        val verhaeltnis = if (video) 16f / 9f else kamera.format.hoch
        val rahmenHoehe = (breite * verhaeltnis).coerceAtMost(maxHeight)
        // Video 16:9 mittig über die ganze Breite, die Bedienung liegt als Glas über dem Bild (iPhone, Michelle 18:30)
        val oben = if (video) (maxHeight - rahmenHoehe) / 2
        else ((maxHeight - rahmenHoehe) / 2 - 36.dp).coerceAtLeast(if (verhaeltnis > 1.5f) 0.dp else 96.dp)
            .coerceAtMost(maxHeight - rahmenHoehe)
        // Der Sucher in einer eigenen Box: ändert sich ein Overlay (Raster, Wasserwaage, Fokus …), platziert die Box
        // ihre Kinder neu, und die PreviewView bekam dabei einen neuen Rahmen – ≈ 16-mal/s ungültig, die ganze Kette
        // hinauf (Michelle 0.8.24, Stacktrace in nachweise/licam-0.8.21)
        Box(
            Modifier
                .offset(y = oben)
                .width(breite)
                .height(rahmenHoehe)
                .clip(RoundedCornerShape(if (verhaeltnis > 1.5f) 0.dp else 2.dp)),
        ) {
            // Stil live im Sucher (K11): Farbmatrix im Kamerastrom (GlasProzessor); nur ohne Glas-Effekt (TextureView)
            // als RenderEffect auf der Vorschau
            val stilMatrix = remember(kamera.stil, kamera.stilTon, kamera.stilFarbe, kamera.stilPalette) {
                if (kamera.stil.neutral(kamera.stilTon, kamera.stilFarbe, kamera.stilPalette)) null
                else kamera.stil.matrix(kamera.stilTon, kamera.stilFarbe, kamera.stilPalette)
            }
            androidx.compose.runtime.SideEffect { kamera.glasProzessor.setzeStil(stilMatrix?.array) }
            val stilEffekt = remember(stilMatrix) {
                stilMatrix?.takeIf { !io.github.veritasx1.licam.camera.Messschalter.glaseffekt }?.let {
                    android.graphics.RenderEffect.createColorFilterEffect(android.graphics.ColorMatrixColorFilter(it))
                }
            }
            // Platzhalter: die PreviewView liegt als eigene View unter Compose (MainActivity), hier nur ihr Rahmen
            DisposableEffect(Unit) { onDispose { kamera.sucherLage?.invoke(null) } }
            androidx.compose.runtime.SideEffect { kamera.vorschau.setRenderEffect(stilEffekt) }
            Box(
                Modifier.fillMaxSize().onGloballyPositioned { c ->
                    val p = c.positionInWindow()
                    val x = p.x.roundToInt(); val y = p.y.roundToInt()
                    kamera.sucherLage?.invoke(android.graphics.Rect(x, y, x + c.size.width, y + c.size.height))
                    kamera.sucherUnten = (y + c.size.height).toFloat()
                },
            )
            // Übergang (Start, Neubinden, Kamerawechsel): letztes Sucherbild mit wachsender Unschärfe und leichtem Zoom, beim
            // Kamerawechsel als Kartendrehung – Bild für Bild, bis der neue Strom läuft (Olaf: „jedes laden … verschleiern“)
            Uebergang(kamera)
        }
        Box(
            Modifier
                .offset(y = oben)
                .width(breite)
                .height(rahmenHoehe)
                .clip(RoundedCornerShape(if (verhaeltnis > 1.5f) 0.dp else 2.dp))
                .pointerInput(kamera.modus) {
                    detectTapGestures(
                        onTap = { pos ->
                            if (z.menue) { z.menue = false; return@detectTapGestures }
                            kamera.sperreLoesen()
                            kamera.fokus(pos.x, pos.y, sperren = false)
                            z.fokus = pos
                            z.fokusZeit++
                        },
                        onLongPress = { pos ->
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            kamera.fokus(pos.x, pos.y, sperren = true)
                            z.fokus = pos
                            z.fokusZeit++
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, faktor, _ ->
                        if (faktor != 1f) kamera.setzeZoom(kamera.zoom * faktor)
                    }
                }
                .pointerInput(kamera.modus, aufnahmeLaeuft) {
                    // Wischen: waagrecht = Modus wie ein Drehrad (Recherche 1.2), nach oben = Werkzeugmenü (H-Werkz)
                    var summe = Offset.Zero
                    // Ein Zug, der die Belichtung verschoben hat, öffnet weder das Menü noch wechselt er den Modus
                    // (Michelle 0.1.1, K2: Sonne nach oben gezogen öffnete auch das Werkzeugmenü)
                    var belichtungGezogen = false
                    detectDragGestures(
                        onDragStart = { summe = Offset.Zero; belichtungGezogen = false },
                        onDragEnd = {
                            val schwelle = 60.dp.toPx()
                            if (belichtungGezogen) return@detectDragGestures
                            when {
                                abs(summe.x) > schwelle && abs(summe.x) > abs(summe.y) * 1.5f && !aufnahmeLaeuft ->
                                    // Drehrad: Finger nach rechts holt den linken Nachbarn in die Mitte
                                    kamera.modusSchritt(if (summe.x > 0) -1 else 1)
                                -summe.y > schwelle && abs(summe.y) > abs(summe.x) * 1.5f -> z.menue = true
                                summe.y > schwelle && abs(summe.y) > abs(summe.x) * 1.5f -> z.menue = false
                            }
                        },
                    ) { change, drag ->
                        // Nach einem Fokustipp verschiebt senkrechtes Ziehen die Belichtung (die Sonne am Rahmen)
                        val f = z.fokus
                        if (f != null && (belichtungGezogen || abs(drag.y) > abs(drag.x))) {
                            belichtungGezogen = true
                            val schritte = -drag.y / 6.dp.toPx()
                            belichtungsRest += schritte
                            val ganz = belichtungsRest.toInt()
                            if (ganz != 0) {
                                belichtungsRest -= ganz
                                kamera.setzeBelichtung(kamera.belichtung + ganz)
                                z.fokusZeit++
                            }
                        }
                        summe += drag
                        change.consume()
                    }
                },
        ) {
            if (einstellungen.raster) Raster()
            if (einstellungen.wasserwaage) Wasserwaage()
            z.fokus?.let { Fokusrahmen(it, z.fokusZeit, kamera, onAus = { if (!kamera.gesperrt) z.fokus = null }) }
            AusloeseBlitz(kamera.ausloeseZaehler)
            if (kamera.modus == Modus.PANO) PanoFuehrung(kamera)
            if (kamera.mehrbildFertig >= 0) {
                // Mehrbild läuft (HDR/Nacht): ruhig halten, Fortschritt
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    BasicText(stringResource(R.string.hold_still), style = TextStyle(color = KameraGelb, fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
                    BasicText(
                        if (kamera.mehrbildFertig < kamera.mehrbildGesamt) "${kamera.mehrbildFertig + 1} / ${kamera.mehrbildGesamt}" else "…",
                        style = TextStyle(color = Color.White, fontSize = 15.sp),
                    )
                }
            }
            if (z.countdown > 0) {
                BasicText(
                    z.countdown.toString(),
                    Modifier.align(Alignment.Center),
                    style = TextStyle(color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Light),
                )
            }
        }

        // ---------- oben ----------
        Box(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .height(36.dp),
        ) {
            if (kamera.modus == Modus.PANO) {
                // Pano: oben nichts (iPhone, Michelle 18:32)
            } else if (videoLaeuft) {
                Laufzeit(kamera.dauerMs, kamera.pausiert, Modifier.align(Alignment.Center).mitLage())
            } else {
                if (kamera.modus.video) {
                    // Videoformat oben links antippen (H-Video); hier wechselt ein Tipp durch die Auflösungen
                    // „HD ᴿᴱˢ · 30 ᶠᴾˢ“ wie am iPhone: Einheiten klein und hochgestellt
                    val klein = androidx.compose.ui.text.SpanStyle(fontSize = 8.sp, baselineShift = androidx.compose.ui.text.style.BaselineShift.Superscript)
                    // Wie am iPhone: Tipp auf die Auflösung = HD ↔ 4K, Tipp auf die Bildrate = 30 ↔ 60 (d71a4216)
                    Row(
                        Modifier.align(Alignment.CenterStart).glas(RoundedCornerShape(50)).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            androidx.compose.ui.text.buildAnnotatedString {
                                append(when (einstellungen.videoQualitaet) { VideoQualitaet.HD -> "720"; VideoQualitaet.FHD -> "HD"; VideoQualitaet.UHD -> "4K" })
                                withStyle(klein) { append(" RES") }
                            },
                            // 785cf80c: auch im Videomodus dreht die Beschriftung im Querformat mit
                            Modifier.mitLage().clickable {
                                // wie am iPhone nur HD (1080p) ↔ 4K; 720p gibt es in den Einstellungen (Michelle 0.7.0)
                                einstellungen.videoQualitaet = if (einstellungen.videoQualitaet == VideoQualitaet.UHD) VideoQualitaet.FHD else VideoQualitaet.UHD
                                kamera.videoFormatGeaendert()
                            }.padding(start = 8.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                            style = weiss,
                        )
                        BasicText("·", style = weiss)
                        BasicText(
                            androidx.compose.ui.text.buildAnnotatedString {
                                append((if (kamera.modus == Modus.ZEITLUPE) kamera.zeitlupeFps else kamera.videoFps).toString())
                                withStyle(klein) { append(" FPS") }
                            },
                            Modifier.mitLage().clickable(enabled = kamera.modus == Modus.VIDEO && kamera.kann60) {
                                einstellungen.video60 = !einstellungen.video60
                                if (einstellungen.video60 && einstellungen.videoQualitaet == VideoQualitaet.UHD) einstellungen.videoQualitaet = VideoQualitaet.FHD
                                kamera.videoFormatGeaendert()
                            }.padding(start = 4.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                            style = weiss,
                        )
                    }
                }
                // Werkzeuge über dem Rahmen (iOS 27, K8): je Modus anpassbar; lang drücken = bearbeiten
                Row(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .glas(RoundedCornerShape(50))
                        .pointerInput(Unit) {
                            detectTapGestures(onLongPress = {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                z.bearbeiten = true
                                z.menue = true
                            })
                        }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Nachtmodus erscheint von selbst, sobald es dunkel ist (iOS), auch wenn er nicht in der Leiste steht
                    if (kamera.modus == Modus.FOTO && kamera.dunkel && Werkzeug.NACHT !in einstellungen.leiste(kamera.modus)) {
                        Knopf(
                            if (kamera.nachtAuto) Symbol.MOND else Symbol.MOND_AUS, stringResource(R.string.tool_night),
                            farbe = if (kamera.nachtAktiv) KameraGelb else Color.White, onLang = bearbeitenOeffnen,
                        ) { kamera.nachtAuto = !kamera.nachtAuto }
                    }
                    for (w in einstellungen.leiste(kamera.modus)) {
                        when (w) {
                            Werkzeug.BLITZ -> if (kamera.hatBlitz) Knopf(
                                when (kamera.blitz) { Blitz.AUTO -> Symbol.BLITZ_AUTO; Blitz.EIN -> Symbol.BLITZ; Blitz.AUS -> Symbol.BLITZ_AUS },
                                stringResource(R.string.tool_flash),
                                farbe = if (kamera.blitz != Blitz.AUS) KameraGelb else Color.White, // iPhone: Auto und Ein gelb (Michelle 0.1.1)
                                onLang = bearbeitenOeffnen,
                            ) { kamera.naechsterBlitz() }
                            Werkzeug.TIMER -> if (kamera.modus == Modus.FOTO) Knopf(
                                Symbol.TIMER, stringResource(R.string.tool_timer), farbe = if (z.timer > 0) KameraGelb else Color.White,
                                onLang = bearbeitenOeffnen,
                            ) { z.timer = when (z.timer) { 0 -> 3; 3 -> 10; else -> 0 } }
                            Werkzeug.FORMAT -> if (kamera.modus == Modus.FOTO) Knopf(Symbol.FORMAT, stringResource(R.string.tool_ratio), onLang = bearbeitenOeffnen) {
                                kamera.setzeFormat(Format.entries[(kamera.format.ordinal + 1) % Format.entries.size])
                            }
                            Werkzeug.STILE -> if (kamera.modus == Modus.FOTO) Knopf(
                                Symbol.STILE, stringResource(R.string.tool_styles),
                                farbe = if (kamera.stil != io.github.veritasx1.licam.data.Stil.STANDARD) KameraGelb else Color.White,
                                onLang = bearbeitenOeffnen,
                            ) { z.menue = true }
                            Werkzeug.NACHT -> if (kamera.modus == Modus.FOTO) Knopf(
                                if (kamera.nachtAuto) Symbol.MOND else Symbol.MOND_AUS, stringResource(R.string.tool_night),
                                farbe = if (kamera.nachtAktiv) KameraGelb else Color.White, onLang = bearbeitenOeffnen,
                            ) { kamera.nachtAuto = !kamera.nachtAuto }
                            Werkzeug.DOPPELT -> if (kamera.modus == Modus.VIDEO && kamera.kannDoppelt) Knopf(
                                Symbol.DOPPELT, stringResource(R.string.tool_dual),
                                farbe = if (kamera.doppelt) KameraGelb else Color.White, onLang = bearbeitenOeffnen,
                            ) { kamera.doppelt = !kamera.doppelt }
                            Werkzeug.HDR -> if (kamera.modus == Modus.FOTO) Knopf(
                                Symbol.HDR, stringResource(R.string.tool_hdr),
                                farbe = if (kamera.hdr) KameraGelb else Color.White, onLang = bearbeitenOeffnen,
                            ) { kamera.hdr = !kamera.hdr }
                            Werkzeug.BELICHTUNG -> Knopf(
                                Symbol.SONNE, stringResource(R.string.tool_exposure), farbe = if (kamera.belichtung != 0) KameraGelb else Color.White,
                                onLang = bearbeitenOeffnen,
                            ) { z.menue = true }
                        }
                    }
                    Knopf(Symbol.MEHR, stringResource(R.string.menu), onLang = bearbeitenOeffnen) { z.bearbeiten = false; z.menue = !z.menue }
                }
            }
            if (kamera.gesperrt) {
                BasicText(
                    stringResource(R.string.aeaf_lock),
                    Modifier
                        .align(Alignment.Center)
                        .background(KameraGelb, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    style = TextStyle(color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )
            }
        }

        // Hinweis (z. B. Umrechnen misslungen, Original gesichert), verschwindet nach 5 s
        kamera.fehler?.let { text ->
            BasicText(
                text,
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 56.dp, start = 24.dp, end = 24.dp)
                    .glas(RoundedCornerShape(18.dp))
                    .clickable { kamera.fehler = null }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                style = TextStyle(color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center),
            )
            LaunchedEffect(text) { delay(5000); if (kamera.fehler == text) kamera.fehler = null }
        }

        // ---------- unten ----------
        // Unter dem offenen Werkzeugblatt ist am iPhone nichts zu sehen (Michelle 0.8.20: Auslöser, Moduskapsel und
        // Miniatur schienen scharf durch das Blatt)
        val unten = remember { Animatable(1f) }
        LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { z.menue }.collect { unten.animateTo(if (it) 0f else 1f, tween(160)) } }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                // ModulateAlpha: kein Zwischenpuffer für die ganze Spalte samt Glasknöpfen je Animationsbild
                .graphicsLayer { alpha = unten.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                .navigationBarsPadding()
                .padding(bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Lesen({ z.menue }) { offen -> kamera.qrText?.takeIf { kamera.modus == Modus.FOTO && !offen }?.let { QrKapsel(it) } }
            if (kamera.modus == Modus.PORTRAET && !aufnahmeLaeuft) {
                // K17 Beta (Michelle 9a5a9c6a): Grenzen stehen in der Hilfe; hier nur der Hinweis
                BasicText(
                    stringResource(R.string.portrait_beta),
                    Modifier
                        .padding(bottom = 10.dp)
                        .glas(RoundedCornerShape(50), druecken = false)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    style = TextStyle(color = KameraGelb, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (!(aufnahmeLaeuft && kamera.modus == Modus.PANO)) Zoomstufen(kamera, z) else Spacer(Modifier.height(38.dp))
                // K13 Makro: Blume links neben den Zoomstufen, sobald das Motiv nah genug ist; gelb = Makro an
                val makroSicht by androidx.compose.animation.core.animateFloatAsState(
                    if (einstellungen.makroSteuerung && (kamera.makroNah || kamera.makro) && !aufnahmeLaeuft) 1f else 0f, tween(200), label = "makro",
                )
                if (makroSicht > 0f) {
                    val an = kamera.makro && !kamera.makroAus
                    Knopf(
                        if (an || !kamera.makroAus) Symbol.MAKRO else Symbol.MAKRO_AUS,
                        stringResource(if (an) R.string.macro_on else R.string.macro_off),
                        Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 16.dp)
                            .graphicsLayer { alpha = makroSicht; scaleX = 0.8f + 0.2f * makroSicht; scaleY = scaleX }
                            .size(36.dp)
                            .glas(CircleShape),
                        farbe = if (an) KameraGelb else Color.White,
                    ) { kamera.makroUmschalten() }
                }
            }
            Spacer(Modifier.height(14.dp))
            // iOS 27 (027ad315, Michelle am iPhone SE 2): Der Auslöser (Ø 55 im Glasring Ø 66) schwebt allein; darunter
            // eine Reihe aus Miniatur (Ø 48 bei 16), breiter Moduskapsel und Kamerawechsel (Ø 44 bei 18,5)
            Box(Modifier.fillMaxWidth().height(76.dp).padding(start = 16.dp, end = 18.5.dp)) {
                // während des Videos links Pause, rechts Standfoto neben dem Auslöser
                if (videoLaeuft && !z.quickTake) {
                    Knopf(Symbol.PAUSE, stringResource(if (kamera.pausiert) R.string.record_resume else R.string.record_pause),
                        Modifier.align(Alignment.CenterStart).size(44.dp).glas(CircleShape)) { kamera.pauseUmschalten() }
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .size(44.dp)
                            .glas(CircleShape)
                            .semantics { contentDescription = context.getString(R.string.still_photo) }
                            .clickable { kamera.foto() },
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.size(30.dp).background(Color.White, CircleShape)) }
                }
                Ausloeser(kamera, z, Modifier.align(Alignment.Center), ::ausloesen)
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 18.5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(48.dp)) {
                    if (!(aufnahmeLaeuft && kamera.modus == Modus.PANO) && !(videoLaeuft && !z.quickTake)) {
                        Miniatur(kamera, Modifier, zurAnsicht)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Moduskapsel(kamera, Modifier.weight(1f).alpha(if (aufnahmeLaeuft) 0f else 1f)) { z.menue = true }
                Spacer(Modifier.width(10.dp))
                Box(Modifier.size(44.dp)) {
                    if (kamera.modus != Modus.PANO && !aufnahmeLaeuft) {
                        Knopf(Symbol.WECHSELN, stringResource(R.string.switch_camera),
                            Modifier.size(44.dp).glas(CircleShape), groesse = 24.dp) { kamera.wechseln() }
                    }
                }
            }
        }

        // offen/bearbeiten als Lambdas: das Menü liest sie nur in Animation und Platzierung (kein Neuzusammensetzen)
        Lesen({ z.timer }) { timer ->
            Werkzeugmenue(
                offen = { z.menue },
                kamera = kamera,
                timer = timer,
                setzeTimer = { z.timer = it },
                schliessen = { z.menue = false; z.bearbeiten = false },
                zuEinstellungen = { z.menue = false; zuEinstellungen() },
                einstellungen = einstellungen,
                bearbeitenStart = { z.bearbeiten },
            )
        }
    }

    // Helligkeit des Suchers alle 1,5 s: dunkel → Nachtmodus wird angeboten (mit Abstand gegen Flackern)
    LaunchedEffect(kamera.modus) {
        while (kamera.modus == Modus.FOTO) {
            delay(1500)
            // aus dem Kamerastrom (GlasProzessor, 16 × 16); nur ohne Glas-Effekt wie bisher über das Sucherbild
            val hell = kamera.glasProzessor.helligkeit.takeIf { it >= 0f } ?: run {
                val bild = kamera.vorschau.bitmap ?: return@run null
                val klein = android.graphics.Bitmap.createScaledBitmap(bild, 16, 16, true)
                var summe = 0f
                for (y in 0 until 16) for (x in 0 until 16) {
                    val p = klein.getPixel(x, y)
                    summe += (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)) / 255f
                }
                summe / 256f
            } ?: continue
            kamera.dunkel = if (kamera.dunkel) hell < 0.22f else hell < 0.14f
        }
    }

    LaunchedEffect(z.fokusZeit) {
        if (z.fokus != null && !kamera.gesperrt) {
            delay(2500)
            if (!kamera.gesperrt) z.fokus = null
        }
    }
}

private var belichtungsRest = 0f

/** Lautstärketasten und andere Auslöser von außen. */
class AusloeserSignal {
    var tippen: () -> Unit = {}
    var halten: (serie: Boolean) -> Unit = {}
    var loslassen: () -> Unit = {}
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Knopf(
    symbol: Symbol,
    beschreibung: String,
    modifier: Modifier = Modifier.size(36.dp),
    groesse: androidx.compose.ui.unit.Dp = 20.dp,
    farbe: Color = Color.White,
    onLang: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .semantics { contentDescription = beschreibung }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClick = onLang,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.mitLage()) { SymbolBild(symbol, groesse = groesse, farbe = farbe) } }
}

@Composable
private fun Laufzeit(ms: Long, pausiert: Boolean, modifier: Modifier) {
    val s = ms / 1000
    BasicText(
        "%02d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60),
        modifier
            .background(if (pausiert) Color(0x99000000) else KameraRot, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        style = TextStyle(color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium),
    )
}

/** Miniatur der letzten Aufnahme unten links, rund (iOS 26, Recherche 1.2). */
@Composable
private fun Miniatur(kamera: Kamera, modifier: Modifier, zurAnsicht: () -> Unit) {
    val beschreibung = stringResource(R.string.last_capture)
    Box(
        modifier
            .size(48.dp)
            .mitLage()
            .clip(CircleShape)
            .background(Color(0x33FFFFFF))
            .border(1.dp, Color(0x66FFFFFF), CircleShape)
            .semantics { contentDescription = beschreibung }
            .clickable { zurAnsicht() },
    ) {
        kamera.letzte?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (kamera.verarbeitet || kamera.rechnet > 0) {
            // Zeitlupe/Zeitraffer wird umgerechnet: drehender Bogen über der Miniatur
            val drehen = androidx.compose.animation.core.rememberInfiniteTransition(label = "sichern")
            val w by drehen.animateFloat(
                0f, 360f,
                androidx.compose.animation.core.infiniteRepeatable(tween(900, easing = androidx.compose.animation.core.LinearEasing)),
                label = "winkel",
            )
            Canvas(Modifier.fillMaxSize().background(Color(0x66000000)).padding(10.dp)) {
                drawArc(Color.White, w, 270f, false, style = Stroke(2.dp.toPx()))
            }
        }
        if (kamera.serienZahl > 0) {
            BasicText(kamera.serienZahl.toString(), Modifier.align(Alignment.Center), style = weiss.copy(fontSize = 15.sp))
        }
    }
}

/**
 * Auslöser: Tippen = Foto bzw. Video Start/Stopp. Im Fotomodus gedrückt halten = QuickTake (Video, solange gehalten),
 * dabei nach rechts zum Schloss ziehen = weiter freihändig; nach links zur Miniatur ziehen = Serienbild (H-Video, H-Serie).
 */
@Composable
private fun Ausloeser(kamera: Kamera, z: Zustand, modifier: Modifier, ausloesen: () -> Unit) {
    val view = LocalView.current
    val videoRing = kamera.modus.video || z.quickTake
    var versatz by remember { mutableFloatStateOf(0f) }
    var serie by remember { mutableStateOf(false) }
    val laeuft = kamera.nimmtAuf
    // weiße Scheibe Ø 55 im Ring Ø 66 (0,83); während der Aufnahme das kleinere rote Quadrat
    val innen by animateFloatAsState(if (laeuft) 0.45f else 55f / 66f, tween(200), label = "innen")
    val beschreibung = stringResource(
        if (kamera.modus.video || z.quickTake) (if (laeuft) R.string.record_stop else R.string.record_start) else R.string.shutter,
    )
    Box(
        modifier
            .offset { IntOffset(versatz.roundToInt(), 0) }
            .size(66.dp)
            .semantics { contentDescription = beschreibung }
            .pointerInput(kamera.modus, laeuft, z.quickTake) {
                awaitEachGesture {
                    val start = awaitFirstDown()
                    // Ton sofort beim Aufsetzen (Fotomodus ohne Timer), nicht erst bei der Aufnahme
                    if (kamera.modus == Modus.FOTO && !laeuft && z.timer == 0 && z.countdown == 0) kamera.klickBeimDruecken()
                    val lang = 400L
                    var gehalten = false
                    var bewegt = 0f
                    val beginn = start.uptimeMillis
                    val fotoBeiStart = kamera.modus == Modus.FOTO && !laeuft
                    var jetzt = beginn
                    while (true) {
                        // Ein ruhiger Finger liefert keine Ereignisse: das Halten über eine Zeitgrenze erkennen, nicht erst
                        // beim nächsten Ereignis (Michelle 0.7.1: 3,5 s halten ergab ein Foto)
                        val warten = if (fotoBeiStart && !gehalten && !serie) (lang - (jetzt - beginn)).coerceAtLeast(1L) else null
                        val event = if (warten == null) awaitPointerEvent() else withTimeoutOrNull(warten) { awaitPointerEvent() }
                        if (event == null) {
                            jetzt = beginn + lang
                            gehalten = true
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            z.quickTake = true
                            kamera.quickTakeStart()
                            continue
                        }
                        val c = event.changes.firstOrNull { it.id == start.id } ?: break
                        jetzt = c.uptimeMillis
                        if (!c.pressed) break
                        bewegt += c.positionChange().x
                        c.consume()
                        if (kamera.modus == Modus.FOTO && !laeuft) {
                            if (!gehalten && !serie && bewegt < -40.dp.toPx()) {
                                // zur Miniatur gezogen: Serie, solange gehalten
                                serie = true
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                kamera.serieStart()
                            }
                            if (!gehalten && !serie && c.uptimeMillis - beginn > lang) {
                                gehalten = true
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                z.quickTake = true
                                kamera.quickTakeStart()
                            }
                            if (gehalten) {
                                versatz = bewegt.coerceIn(0f, 90.dp.toPx())
                                if (versatz > 70.dp.toPx() && !z.quickTakeGesperrt) {
                                    z.quickTakeGesperrt = true
                                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                }
                            }
                        } else if (z.quickTake && c.uptimeMillis - beginn > lang) {
                            gehalten = true
                        }
                    }
                    versatz = 0f
                    when {
                        serie -> { serie = false; kamera.serieStopp() }
                        gehalten && z.quickTake && !z.quickTakeGesperrt -> { kamera.videoStopp(); z.quickTake = false }
                        gehalten -> Unit
                        else -> ausloesen()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Glasring statt des weißen Rings (iOS 26, Recherche 1.2)
        Box(Modifier.fillMaxSize().glas(CircleShape))
        val farbe = if (videoRing) KameraRot else Color.White
        val form = if (laeuft) RoundedCornerShape(8.dp) else CircleShape
        Box(Modifier.size(66.dp * innen).background(farbe, form))
    }
    if (z.quickTake && !z.quickTakeGesperrt) {
        // Schloss rechts vom Auslöser, solange QuickTake gehalten wird
        Box(modifier.offset(x = 84.dp).size(36.dp).glas(CircleShape), contentAlignment = Alignment.Center) {
            SymbolBild(Symbol.SCHLOSS, groesse = 18.dp)
        }
    }
}

/** Zoomstufen über dem Auslöser (0,5× nur mit Ultraweitwinkel, 2× digital); halten und ziehen = Zoomrad. */
@Composable
private fun Zoomstufen(kamera: Kamera, z: Zustand) {
    val stufen = buildList {
        if (kamera.zoomMin < 0.95f) add(kamera.zoomMin.coerceAtLeast(0.5f))
        else if (kamera.ultraweitFaktor != null) add(kamera.ultraweitFaktor!!)
        add(1f)
        if (kamera.zoomMax >= 2f) add(2f)
        if (kamera.zoomMax >= 5f) add(5f)
    }
    if (stufen.size < 2 && kamera.zoom <= 1.01f) {
        Spacer(Modifier.height(38.dp))
        return
    }
    // Auf dem eigenen Ultraweitwinkel zählt dessen Faktor (z. B. 0,5) mal dem Zoom dort
    val wirksam = if (kamera.ultraweit) (kamera.ultraweitFaktor ?: 1f) * kamera.zoom else kamera.zoom
    // 24/28/35 mm (K13) gehören zur 1×-Stufe, auch wenn 35 mm (1,46×) rechnerisch näher an 2× läge
    val aktiv = if (wirksam in 0.99f..1.6f && 1f in stufen) 1f else stufen.minByOrNull { abs(ln(it) - ln(wirksam)) } ?: 1f
    var startZoom by remember { mutableFloatStateOf(1f) }
    val messer = rememberTextMeasurer()
    Row(
        Modifier
            // Zoomrad (Michelle 0.2.2): beim Ziehen eine halbrunde Skala über dem Auslöser, die Stufen blenden aus
            .drawWithContent {
                if (!z.zoomRad) drawContent() else zeichneZoomrad(messer, wirksam, stufen, kamera)
            }
            .glas(RoundedCornerShape(50))
            .padding(horizontal = 3.dp, vertical = 3.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { startZoom = kamera.zoom; z.zoomRad = true },
                    onDragEnd = { z.zoomRad = false },
                    onDragCancel = { z.zoomRad = false },
                ) { change, _ ->
                    change.consume()
                    // waagrecht ziehen: 120 dp je Verdopplung, wie ein Drehrad unter dem Finger
                    val dx = change.position.x - change.previousPosition.x
                    startZoom *= 2f.pow(-dx / 120.dp.toPx())
                    // Zoomrad auf dem Ultraweitwinkel: unter 1 bleibt es dort, darüber zurück zur Hauptkamera
                    kamera.setzeZoom(startZoom)
                }
            },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (s in stufen) {
            val gewaehlt = s == aktiv
            // K13 (iPhone 15 Pro und neuer): erneuter Tipp auf 1× schaltet 24 → 28 → 35 mm, die Stufe zeigt dann die Brennweite
            val mm = if (s == 1f && gewaehlt) BRENNWEITEN.firstOrNull { abs(it.first - wirksam) < 0.02f }?.second else null
            val text = when {
                mm != null && mm != 24 -> "$mm"
                gewaehlt -> formatZoom(wirksam) + "×"
                else -> formatZoom(s)
            }
            Box(
                Modifier
                    .size(if (gewaehlt) 36.dp else 30.dp)
                    .background(Color(0x40000000), CircleShape)
                    .clickable {
                        if (s == 1f && gewaehlt && !kamera.ultraweit) {
                            val i = BRENNWEITEN.indexOfFirst { abs(it.first - wirksam) < 0.02f }
                            kamera.setzeZoom(BRENNWEITEN[(i + 1).mod(BRENNWEITEN.size)].first)
                        } else kamera.waehleStufe(s)
                    },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(text, Modifier.mitLage(), style = weiss.copy(color = if (gewaehlt) KameraGelb else Color.White, fontSize = if (gewaehlt) 12.sp else 11.sp))
            }
        }
    }
}

/** Halbrunde Skala: Striche im Logarithmus des Zooms, beschriftete Stufen, oben in der Mitte der Wert in Gelb. */
private fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.zeichneZoomrad(
    messer: androidx.compose.ui.text.TextMeasurer,
    wert: Float,
    stufen: List<Float>,
    kamera: Kamera,
) {
    val r = 190.dp.toPx()
    val mitte = Offset(size.width / 2, size.height + r - 46.dp.toPx())
    val gradJeVerdopplung = 34f
    val bereich = 62f
    // dunkles Band hinter der Skala
    drawArc(
        Color(0x66000000), -90f - bereich, 2 * bereich, false,
        topLeft = Offset(mitte.x - r, mitte.y - r), size = Size(2 * r, 2 * r),
        style = Stroke(64.dp.toPx()),
    )
    val untere = (kamera.ultraweitFaktor ?: kamera.zoomMin).coerceAtMost(kamera.zoomMin).coerceAtLeast(0.5f)
    val obere = kamera.zoomMax * (if (kamera.ultraweit) (kamera.ultraweitFaktor ?: 1f) else 1f).let { if (it < 1f) 1f / it else 1f }
    fun winkel(v: Float) = -90f + (ln(v / wert) / ln(2f)) * gradJeVerdopplung
    fun punkt(grad: Float, abstand: Float): Offset {
        val rad = Math.toRadians(grad.toDouble())
        return Offset(mitte.x + abstand * kotlin.math.cos(rad).toFloat(), mitte.y + abstand * kotlin.math.sin(rad).toFloat())
    }
    var v = untere
    while (v <= obere * 1.001f) {
        val g = winkel(v)
        if (abs(g + 90f) <= bereich) {
            val gross = stufen.any { abs(it - v) < 0.01f }
            val laenge = if (gross) 12.dp.toPx() else 6.dp.toPx()
            drawLine(Color.White.copy(alpha = if (gross) 1f else 0.7f), punkt(g, r - 14.dp.toPx()), punkt(g, r - 14.dp.toPx() - laenge), 1.dp.toPx())
            if (gross) {
                val text = messer.measure(formatZoom(v), TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold))
                val p = punkt(g, r - 36.dp.toPx())
                drawText(text, topLeft = Offset(p.x - text.size.width / 2, p.y - text.size.height / 2))
            }
        }
        v *= 2f.pow(0.1f)
        stufen.firstOrNull { it > v / 2f.pow(0.1f) && it < v }?.let { v = it }
    }
    // Zeiger und Wert oben in der Mitte
    drawLine(KameraGelb, punkt(-90f, r - 10.dp.toPx()), punkt(-90f, r - 30.dp.toPx()), 2.dp.toPx())
    val wertText = messer.measure(formatZoom(wert) + "×", TextStyle(color = KameraGelb, fontSize = 15.sp, fontWeight = FontWeight.Bold))
    val oben = punkt(-90f, r + 14.dp.toPx())
    drawText(wertText, topLeft = Offset(oben.x - wertText.size.width / 2, oben.y - wertText.size.height))
}

private fun formatZoom(z: Float): String {
    val r = (z * 10).roundToInt() / 10f
    return if (r % 1f == 0f) r.toInt().toString() else r.toString().replace('.', ',').removePrefix("0")
}

/**
 * Moduskapsel wie iOS 27 (027ad315, Olaf: „die auswahl zu den kameramodis gefällt mir in licam noch nicht“): eine
 * breite Glaskapsel mit allen Modi als Text in einer Reihe, am Rand angeschnitten. Die helle, erhabene Pille steht fest
 * in der Mitte, die Namen gleiten darunter durch; der gewählte steht gelb darin. Wischen oder Tippen wechselt den
 * Modus, Tipp auf den gewählten oder Wisch nach oben öffnet das Menü.
 */
@Composable
private fun Moduskapsel(kamera: Kamera, modifier: Modifier, menue: () -> Unit) {
    val modi = kamera.modi()
    val dichte = LocalDensity.current
    val mitten = remember { androidx.compose.runtime.mutableStateMapOf<Modus, Float>() }
    val breiten = remember { androidx.compose.runtime.mutableStateMapOf<Modus, Float>() }
    var kapselBreite by remember { mutableFloatStateOf(0f) }
    var zug by remember { mutableFloatStateOf(0f) }
    val ziel = kapselBreite / 2 - (mitten[kamera.modus] ?: 0f)
    // Wie am iPhone (Michelles Aufnahme 0.8.43): das Band gleitet sofort, die Pille bleibt in der Mitte, das Gelb blendet
    // über, wenn das Wort dort ankommt. Stellung, Pillenbreite und Gelb werden nur in Layout- und Zeichen-Lambdas gelesen.
    val verschiebung = animateFloatAsState(ziel, li.material.LiBewegung.KNAPP.spec(), label = "modi")
    /** Inhaltsstelle unter der Kapselmitte. */
    fun mitteJetzt() = kapselBreite / 2 - (verschiebung.value + zug)
    /** Pillenbreite: zwischen den Breiten der Namen links und rechts der Mitte gemittelt. */
    fun pillenBreite(): Float {
        val p = mitteJetzt()
        val liste = modi.mapNotNull { m -> mitten[m]?.let { it to (breiten[m] ?: 0f) } }.sortedBy { it.first }
        if (liste.isEmpty()) return 0f
        val rechts = liste.indexOfFirst { it.first >= p }
        return when {
            rechts <= 0 -> liste.first().second
            else -> {
                val (xa, wa) = liste[rechts - 1]
                val (xb, wb) = liste[rechts]
                val t = ((p - xa) / (xb - xa).coerceAtLeast(1f)).coerceIn(0f, 1f)
                wa + (wb - wa) * t
            }
        }.let { if (rechts < 0) liste.last().second else it }
    }
    Box(
        modifier
            .height(44.dp)
            .glas(RoundedCornerShape(50), druecken = false)
            .onSizeChanged { kapselBreite = it.width.toFloat() }
            .pointerInput(modi) {
                // Ziehen schiebt das Band mit dem Finger, Loslassen rastet auf den nächsten Modus ein
                var summe = Offset.Zero
                detectDragGestures(
                    onDragStart = { summe = Offset.Zero },
                    onDragEnd = {
                        val schritt = 56.dp.toPx()
                        when {
                            summe.y < -40.dp.toPx() && kotlin.math.abs(summe.y) > kotlin.math.abs(summe.x) -> menue()
                            kotlin.math.abs(summe.x) > 24.dp.toPx() -> kamera.modusSchritt(
                                -kotlin.math.sign(summe.x).toInt() * (1 + ((kotlin.math.abs(summe.x) - 24.dp.toPx()) / schritt).toInt()),
                            )
                        }
                        zug = 0f
                    },
                    onDragCancel = { zug = 0f },
                ) { c, d -> summe += d; zug = summe.x; c.consume() }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // Pille: fest in der Mitte, Breite folgt dem Namen, der gerade unter ihr steht
        Box(
            Modifier
                .align(Alignment.Center)
                .layout { messbar, grenzen ->
                    // etwas Luft um den Namen (Olaf: „ZEITRAFFER rutscht aus der Pille“)
                    val w = (pillenBreite() + 8.dp.toPx()).roundToInt().coerceAtLeast(0)
                    val pl = messbar.measure(androidx.compose.ui.unit.Constraints.fixed(w, 33.dp.roundToPx()))
                    layout(pl.width, pl.height) { pl.place(0, 0) }
                }
                .background(Color(0x40FFFFFF), RoundedCornerShape(50))
                .border(0.75.dp, Color(0x59FFFFFF), RoundedCornerShape(50)),
        )
        // Ränder weich ausblenden statt hart abschneiden (027ad315): Verlaufsmaske über das Band, 18 dp je Seite
        Row(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val rand = 18.dp.toPx() / size.width
                    drawRect(
                        Brush.horizontalGradient(0f to Color.Transparent, rand to Color.Black, 1f - rand to Color.Black, 1f to Color.Transparent),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                    )
                }
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .offset { IntOffset((verschiebung.value + zug).roundToInt(), 0) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (m in modi) {
                val gewaehlt = kamera.modus == m
                Box(
                    Modifier
                        .height(33.dp)
                        .onGloballyPositioned { k ->
                            val x = k.positionInParent().x
                            mitten[m] = x + k.size.width / 2f
                            breiten[m] = k.size.width.toFloat()
                        }
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            if (gewaehlt) menue() else kamera.setzeModus(m)
                        }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        stringResource(m.titel).uppercase(),
                        style = weiss.copy(fontSize = 15.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        // gelb, je näher das Wort der Mitte ist (beim Zeichnen gelesen, ohne Neuzusammensetzen)
                        color = {
                            val x = mitten[m] ?: Float.MAX_VALUE
                            val halb = ((breiten[m] ?: 1f) / 2f).coerceAtLeast(1f)
                            val naehe = (1f - kotlin.math.abs(x - mitteJetzt()) / halb).coerceIn(0f, 1f)
                            androidx.compose.ui.graphics.lerp(Color.White, ModusGelb, naehe)
                        },
                    )
                }
            }
        }
    }
}

/** Gelber Fokusrahmen mit Sonne für die Belichtung (H-Werkz); bleibt bei AE/AF-Sperre stehen. */
@Composable
private fun Fokusrahmen(pos: Offset, zeit: Int, kamera: Kamera, onAus: () -> Unit) {
    val dichte = LocalDensity.current
    val groesse = 74.dp
    val px = with(dichte) { groesse.toPx() }
    val skala = remember(zeit) { Animatable(1.25f) }
    LaunchedEffect(zeit) { skala.animateTo(1f, tween(220)) }
    Box(
        Modifier
            .offset { IntOffset((pos.x - px / 2).roundToInt(), (pos.y - px / 2).roundToInt()) }
            .size(groesse),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = skala.value
            val w = size.width * s
            val o = Offset((size.width - w) / 2, (size.height - w) / 2)
            drawRect(KameraGelb, o, Size(w, w), style = Stroke(1.2.dp.toPx()))
            val m = 5.dp.toPx()
            for ((x, y, dx, dy) in listOf(
                listOf(o.x + w / 2, o.y, 0f, m), listOf(o.x + w / 2, o.y + w, 0f, -m),
                listOf(o.x, o.y + w / 2, m, 0f), listOf(o.x + w, o.y + w / 2, -m, 0f),
            )) drawLine(KameraGelb, Offset(x, y), Offset(x + dx, y + dy), 1.2.dp.toPx())
        }
        // Sonne rechts am Rahmen; ihr Abstand zeigt die Korrektur
        val spanne = (kamera.belichtungMax - kamera.belichtungMin).coerceAtLeast(1)
        val anteil = (kamera.belichtung - kamera.belichtungMin).toFloat() / spanne
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset(x = 22.dp, y = (groesse - 18.dp) * (1f - anteil)),
        ) { SymbolBild(Symbol.SONNE, groesse = 18.dp, farbe = KameraGelb) }
    }
}

/** Kurzes Abdunkeln beim Auslösen. */
@Composable
private fun AusloeseBlitz(zaehler: Int) {
    val a = remember { Animatable(0f) }
    LaunchedEffect(zaehler) {
        if (zaehler == 0) return@LaunchedEffect
        a.snapTo(0.85f)
        a.animateTo(0f, tween(180))
    }
    if (a.value > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = a.value)))
}

/** Drittelraster (Einstellungen › Raster). */
@Composable
private fun Raster() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color(0x66FFFFFF)
        val w = 0.6.dp.toPx()
        for (i in 1..2) {
            drawLine(c, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), w)
            drawLine(c, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), w)
        }
    }
}

/**
 * Wasserwaage: Linie in der Mitte, gelb und durchgehend, sobald das Gerät gerade ist (Einstellungen › Wasserwaage).
 * Liegt das Telefon flach (Blick nach unten oder oben), zeigt sie wie das iPhone ein Fadenkreuz: ein festes in der
 * Mitte und ein zweites, das der Neigung folgt; deckungsgleich werden beide zu einem gelben (Michelle 0.8.20).
 */
@Composable
private fun Wasserwaage() {
    val context = LocalContext.current
    var winkel by remember { mutableFloatStateOf(0f) }
    var roh by remember { mutableFloatStateOf(0f) }
    var neigung by remember { mutableStateOf(Offset.Zero) }   // Grad um x/y, nur flach liegend
    var flach by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val hoerer = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                // Hochformat: Neigung um die Blickachse; im Querformat zählt die andere Achse
                val (x, y, zz) = Triple(e.values[0], e.values[1], e.values[2])
                val g = kotlin.math.sqrt(x * x + y * y + zz * zz).coerceAtLeast(0.1f)
                // flach: Schwerkraft fast ganz auf z (mit Abstand gegen Springen um 70°/60°)
                val zAnteil = abs(zz) / g
                flach = if (flach) zAnteil > 0.87f else zAnteil > 0.94f
                // Nur ab 0,5° Änderung schreiben (Michelle 0.8.34: jedes Sensorereignis schrieb zwei Zustände, 15-mal/s,
                // und ließ den Sucher-Teilbaum neu anordnen – 55 % Ruckler in Ruhe)
                if (flach) {
                    val n = Offset(
                        Math.toDegrees(kotlin.math.asin((x / g).toDouble())).toFloat(),
                        Math.toDegrees(kotlin.math.asin((y / g).toDouble())).toFloat(),
                    )
                    if ((n - neigung).getDistance() >= 0.5f) neigung = n
                    return
                }
                val r = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
                if (abs(r - roh) < 0.5f) return
                roh = r
                winkel = if (abs(r) > 45f && abs(r) < 135f) r - 90f * kotlin.math.sign(r) else if (abs(r) >= 135f) r - 180f * kotlin.math.sign(r) else r
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        sensor?.let { sm.registerListener(hoerer, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { sm?.unregisterListener(hoerer) }
    }
    // Gelesen wird nur in der Zeichenphase (Canvas, graphicsLayer-Lambda): eine Änderung zeichnet nur diese Ebene neu
    if (flach) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(120.dp)) {
                val gerade = neigung.getDistance() < 1f
                val mitte = Offset(size.width / 2, size.height / 2)
                val arm = 9.dp.toPx()
                val strich = 1.5.dp.toPx()
                fun kreuz(m: Offset, c: Color) {
                    drawLine(c, m - Offset(arm, 0f), m + Offset(arm, 0f), strich)
                    drawLine(c, m - Offset(0f, arm), m + Offset(0f, arm), strich)
                }
                if (gerade) {
                    kreuz(mitte, KameraGelb)
                } else {
                    // 2,5 dp je Grad, höchstens bis an den Rand
                    val schub = Offset(-neigung.x, neigung.y) * 2.5.dp.toPx()
                    val m = mitte + Offset(
                        schub.x.coerceIn(-size.width / 2, size.width / 2),
                        schub.y.coerceIn(-size.height / 2, size.height / 2),
                    )
                    kreuz(mitte, Color.White.copy(alpha = 0.6f))
                    kreuz(m, Color.White)
                }
            }
        }
        return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // 785cf80c (Olaf: „die wasserwaage bleibt im portrait modus“): die Linie folgt dem Horizont, im Querformat also
        // längs des Bildschirms; gerade rastet sie auf die Geräteachse ein
        Canvas(Modifier.width(140.dp).height(2.dp).graphicsLayer { rotationZ = if (abs(winkel) < 1f) roh - winkel else roh }) {
            val gerade = abs(winkel) < 1f
            val c = if (gerade) KameraGelb else Color.White
            if (gerade) {
                drawLine(c, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.5.dp.toPx())
            } else {
                drawLine(c, Offset(0f, size.height / 2), Offset(size.width * 0.4f, size.height / 2), 1.5.dp.toPx())
                drawLine(c, Offset(size.width * 0.6f, size.height / 2), Offset(size.width, size.height / 2), 1.5.dp.toPx())
            }
        }
    }
}

/** QR-Code erkannt: Kapsel über den Zoomstufen; nichts wird von selbst geöffnet (Recherche K6). */
@Composable
private fun QrKapsel(text: String) {
    val context = LocalContext.current
    val link = text.trim().takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    val anzeige = link?.let { Uri.parse(it).host ?: it } ?: text.take(40)
    AnimatedVisibility(true, enter = fadeIn(), exit = fadeOut()) {
        Row(
            Modifier
                .padding(bottom = 12.dp)
                .glas(RoundedCornerShape(50), hell = true)
                .clickable {
                    if (link != null) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    } else {
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("QR", text))
                    }
                }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SymbolBild(Symbol.QR, groesse = 18.dp, farbe = Color.Black)
            Spacer(Modifier.width(8.dp))
            BasicText(
                if (link != null) stringResource(R.string.qr_open, anzeige) else stringResource(R.string.qr_text, anzeige),
                style = TextStyle(color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
            )
        }
    }
}

/**
 * Panorama-Führung (H-Pano): Mittellinie mit Pfeil; vor dem Start dreht ein Tipp auf den Pfeil die Richtung um. Während
 * der Aufnahme wächst das Panorama als Band auf der Linie, der Pfeil zeigt das Kippen, ein Hinweis mahnt die Linie an.
 */
@Composable
private fun PanoFuehrung(kamera: Kamera) {
    var vorschau by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var anteil by remember { mutableFloatStateOf(0f) }
    var kippen by remember { mutableFloatStateOf(0f) }
    val laeuft = kamera.nimmtAuf
    LaunchedEffect(laeuft) {
        if (!laeuft) { vorschau = null; anteil = 0f; kippen = 0f; return@LaunchedEffect }
        while (true) {
            val p = kamera.pano ?: break
            vorschau = p.vorschau
            anteil = p.fertigAnteil
            kippen = p.abweichung
            if (p.voll) { kamera.panoStopp(); break }
            delay(33)   // im Bildtakt statt alle 80 ms (die Vorschau hing hinterher)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val bandHoehe = 64.dp
        val mitteY = maxHeight / 2
        Box(Modifier.offset(y = mitteY).fillMaxWidth().height(1.dp).background(Color(0x99FFFFFF)))
        // Band mit dem bisherigen Panorama
        Box(
            Modifier
                .offset(x = 16.dp, y = mitteY - bandHoehe / 2)
                .width(maxWidth - 32.dp)
                .height(bandHoehe)
                .border(1.dp, Color(0x99FFFFFF)),
            contentAlignment = if (kamera.panoRechts) Alignment.CenterStart else Alignment.CenterEnd,
        ) {
            vorschau?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillHeight, alignment = if (kamera.panoRechts) Alignment.CenterStart else Alignment.CenterEnd) }
        }
        // Pfeil an der Spitze des Bands, nach dem Kippen versetzt
        val spitze = (maxWidth - 32.dp) * anteil.coerceIn(0f, 1f)
        val pfeilX = if (kamera.panoRechts) 16.dp + spitze else maxWidth - 16.dp - spitze - 28.dp
        Box(
            Modifier
                .offset(x = pfeilX.coerceIn(0.dp, maxWidth - 28.dp), y = mitteY - 14.dp + (kippen * 400).dp.coerceIn(-60.dp, 60.dp))
                .size(28.dp)
                .clickable(enabled = !laeuft) { kamera.panoRechts = !kamera.panoRechts },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val p = androidx.compose.ui.graphics.Path().apply {
                    if (kamera.panoRechts) { moveTo(4f, 4f); lineTo(size.width - 4f, size.height / 2); lineTo(4f, size.height - 4f) }
                    else { moveTo(size.width - 4f, 4f); lineTo(4f, size.height / 2); lineTo(size.width - 4f, size.height - 4f) }
                    close()
                }
                drawPath(p, if (laeuft) KameraGelb else Color.White)
            }
        }
        // Hinweis nur vor dem Start; während der Aufnahme nur bei zu starkem Kippen (iPhone zeigt dann nur Streifen und Stopp)
        if (!laeuft || kotlin.math.abs(kippen) > 0.06f) BasicText(
            stringResource(if (laeuft) R.string.pano_line else R.string.pano_hint),
            Modifier.align(Alignment.Center).offset(y = -(bandHoehe / 2 + 28.dp)).padding(horizontal = 24.dp),
            style = TextStyle(color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
        )
    }
}

/** Hauptobjektiv als 24, 28 und 35 mm (K13, Michelle: digitaler Ausschnitt 1,0 / 1,17 / 1,46). */
private val BRENNWEITEN = listOf(1f to 24, 1.17f to 28, 1.46f to 35)

/** Liest [wert] in einem eigenen Neuzusammensetz-Bereich: ändert er sich, wird nur [inhalt] neu zusammengesetzt. */
@Composable
private fun <T> Lesen(wert: () -> T, inhalt: @Composable (T) -> Unit) {
    inhalt(wert())
}

/**
 * Übergang über dem Sucher: Compose zeichnet ihn, weil die SurfaceView neue Puffer erst zeigt, wenn der neue Strom läuft.
 * Die Bewegung läuft im Bildtakt (withFrameMillis) und wird nur in der graphicsLayer-Lambda gelesen.
 */
@Composable
private fun Uebergang(kamera: Kamera) {
    val ue = kamera.uebergang ?: return
    val deckung = remember { Animatable(0f) }
    val jetzt = remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(kamera.uebergangAktiv, ue) {
        if (kamera.uebergangAktiv) {
            deckung.snapTo(1f)
            while (true) androidx.compose.runtime.withFrameMillis { jetzt.longValue = android.os.SystemClock.uptimeMillis() }
        } else {
            launch { while (deckung.value > 0f) androidx.compose.runtime.withFrameMillis { jetzt.longValue = android.os.SystemClock.uptimeMillis() } }
            deckung.animateTo(0f, tween(300))
        }
    }
    if (deckung.value <= 0f && !kamera.uebergangAktiv) return
    // Kartendrehung: dahinter derselbe Grund ungedreht und weich – sonst sah man gegen Ende (Karte fast auf der Kante) den
    // eingefrorenen, scharfen letzten Puffer der SurfaceView und danach den Sprung (Michelle 0.8.51/0.8.52)
    if (ue.drehen) Image(
        ue.bild, null,
        Modifier.fillMaxSize().graphicsLayer {
            alpha = deckung.value
            scaleX = 1.08f; scaleY = 1.08f
            val r = 22.dp.toPx()
            renderEffect = androidx.compose.ui.graphics.BlurEffect(r, r, androidx.compose.ui.graphics.TileMode.Clamp)
        },
        contentScale = ContentScale.Crop,
        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color(0x66000000), androidx.compose.ui.graphics.BlendMode.SrcAtop),
    )
    Image(
        ue.bild, null,
        Modifier.fillMaxSize().graphicsLayer {
            val ms = (jetzt.longValue - ue.seit).coerceAtLeast(0L).toFloat()
            val t = (ms / 400f).coerceIn(0f, 1f)
            // in 400 ms auf 1, danach langsam weiter – nie ein starres Bild
            val b = 1f - (1f - t) * (1f - t) + ((ms - 400f).coerceAtLeast(0f) / 1000f) * 0.6f
            alpha = deckung.value
            val zoom = 1f + 0.05f * b.coerceAtMost(2.5f)
            scaleX = zoom; scaleY = zoom
            if (ue.drehen) {
                rotationY = 75f * b.coerceAtMost(1f) + 10f * (b - 1f).coerceIn(0f, 1f)
                cameraDistance = 14f * density
            }
            val r = (6f + 16f * b.coerceAtMost(1.5f)).dp.toPx()
            renderEffect = androidx.compose.ui.graphics.BlurEffect(r, r, androidx.compose.ui.graphics.TileMode.Clamp)
        },
        contentScale = ContentScale.Crop,
    )
}
