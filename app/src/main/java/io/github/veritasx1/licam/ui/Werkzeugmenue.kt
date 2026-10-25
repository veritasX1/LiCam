package io.github.veritasx1.licam.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.veritasx1.licam.R
import io.github.veritasx1.licam.camera.Kamera
import io.github.veritasx1.licam.data.Blitz
import io.github.veritasx1.licam.data.Format
import io.github.veritasx1.licam.data.Einstellungen
import io.github.veritasx1.licam.data.Modus
import io.github.veritasx1.licam.data.Werkzeug
import kotlin.math.roundToInt


/**
 * Werkzeugmenü (H-Werkz, Recherche 1.4): Raster beschrifteter Glaskacheln über der unteren Zone; die gewählte Kachel
 * wird zu ihrem Untermenü. Öffnen per Menüknopf, Wisch nach oben oder erneutem Tipp auf den Modus; schließen per Tipp
 * daneben, „Schließen“ oder Wisch nach unten. Inhalt im Fotomodus Blitz, Timer, Format, Belichtung; im Video Blitz und
 * Belichtung.
 */
@Composable
fun Werkzeugmenue(
    offen: () -> Boolean,
    kamera: Kamera,
    timer: Int,
    setzeTimer: (Int) -> Unit,
    schliessen: () -> Unit,
    zuEinstellungen: () -> Unit,
    einstellungen: Einstellungen,
    bearbeitenStart: () -> Boolean,
) {
    var gewaehlt by remember { mutableStateOf<Werkzeug?>(null) }
    // iOS 27 (K8): „Bearbeiten“ – Werkzeug antippen = über dem Rahmen hinzufügen, „–“ = entfernen, je Modus getrennt
    var bearbeiten by remember { mutableStateOf(false) }
    // [offen] wird nur hier (snapshotFlow), in der Animation und in der Platzierung gelesen – nicht im Körper: sonst
    // setzte sich das ganze Menü bei jedem Öffnen neu zusammen (Michelles Mitschnitt 0.8.37: ≈ 21 ms je Wechsel)
    val sichtbar = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { offen() to bearbeitenStart() }.collect { (o, b) ->
            bearbeiten = o && b
            if (!o) gewaehlt = null
            launch { sichtbar.animateTo(if (o) 1f else 0f, tween(if (o) 220 else 180)) }
        }
    }
    val zu by remember { androidx.compose.runtime.derivedStateOf { !offen() && sichtbar.value == 0f } }
    val leiste = einstellungen.leiste(kamera.modus)
    val blattOben = remember { floatArrayOf(0f) }
    run {
        Box(
            Modifier
                .fillMaxSize()
                // Schleier: geschlossen außerhalb des Bildschirms (fängt keine Tipps), sonst weich eingeblendet
                .layout { messbar, grenzen ->
                    val p = messbar.measure(grenzen)
                    layout(p.width, p.height) { p.place(0, if (zu) 100_000 else 0) }
                }
                .graphicsLayer { alpha = sichtbar.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                .background(Color(0x33000000))
                .pointerInput(gewaehlt) {
                    // Bei offenen Stilen wechselt Wischen über den Sucher den Stil (iOS, Recherche 1.6)
                    if (gewaehlt != Werkzeug.STILE) return@pointerInput
                    var summe = 0f
                    detectHorizontalDragGestures(onDragStart = { summe = 0f }, onDragEnd = {
                        if (summe < -50.dp.toPx()) kamera.stilSchritt(1) else if (summe > 50.dp.toPx()) kamera.stilSchritt(-1)
                    }) { c, d -> summe += d; c.consume() }
                }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { schliessen() },
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        // Das Blatt bleibt zusammengesetzt und in voller Größe; geschlossen liegt es nur weit außerhalb des Bildschirms
        // (Michelle 0.8.35: mit Größe 0 vermaß das Öffnen alles neu und baute jede Glasebene neu auf – Menü 23 %,
        // Slow UI 27). Ein Platzierungswechsel kostet weder Messen noch Neuaufbau; draußen fängt es keine Tipps.
        Box(
            Modifier
                .layout { messbar, grenzen ->
                    val p = messbar.measure(grenzen)
                    layout(p.width, p.height) { p.place(0, if (zu) 100_000 else 0) }
                }
                // ModulateAlpha: Transparenz direkt beim Zeichnen statt Zwischenpuffer für das ganze Blatt samt Glasknöpfen
                // in jedem Animationsbild (Michelle 0.8.41: Menübilder knapp über 16,7 ms, GPU-gebunden)
                .graphicsLayer {
                    alpha = sichtbar.value
                    translationY = (1f - sichtbar.value) * size.height / 3f
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    // iPhone SE 2 (Michelle 18:29): ein Glasfeld unten, ≈ 6 pt Rand, 8 pt unten, deckt Auslöser, Modi,
                    // Miniatur und Wechsel ab. Glasart „Blatt“: dunkel, kontrastarm, stark weich (Michelle am iPhone 25.10.:
                    // Helligkeit × 0,56, Kontrast × 0,25), gerechnet im Kamerastrom
                    .padding(start = 6.dp, end = 6.dp, bottom = 8.dp)
                    .glas(RoundedCornerShape(40.dp), druecken = false, blatt = true)
                    // Unter dem Blatt endet das Kamerabild hart an der Sucherkante, darunter ist Schwarz; über die Kante der
                    // Sucheransicht kann der Kamerastrom nicht weichzeichnen – hier ein weicher Übergang (Olaf: „der schwarze
                    // Streifen im •••-Blatt ist nicht weichgezeichnet“)
                    .onGloballyPositioned { blattOben[0] = it.positionInWindow().y }
                    .drawBehind {
                        val kante = kamera.sucherUnten - blattOben[0]
                        if (kante > 0f && kante < size.height) {
                            val weich = 28.dp.toPx()
                            drawRect(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    0f to Color.Transparent, 1f to Color(0xD90B0B0D),
                                    startY = kante - weich, endY = kante + weich,
                                ),
                                topLeft = androidx.compose.ui.geometry.Offset(0f, (kante - weich).coerceAtLeast(0f)),
                                size = androidx.compose.ui.geometry.Size(size.width, size.height - (kante - weich).coerceAtLeast(0f)),
                            )
                        }
                    }
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                    .pointerInput(Unit) {
                        var summe = 0f
                        detectVerticalDragGestures(onDragStart = { summe = 0f }, onDragEnd = { if (summe > 50.dp.toPx()) schliessen() }) { c, d ->
                            summe += d; c.consume()
                        }
                    }
                    .padding(16.dp),
            ) {
                // Kein X und kein Zahnrad (iPhone): schließen per Tipp daneben oder Wisch nach unten. „Bearbeiten“/„Fertig“
                // aus iOS 27 (K8) klein oben; im Untermenü führt „‹“ zurück zu den Knöpfen
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(32.dp)) {
                    when {
                        bearbeiten -> {
                            Spacer(Modifier.weight(1f))
                            TextKnopf(stringResource(R.string.tool_done), hell = true) { bearbeiten = false }
                        }
                        gewaehlt != null -> RundKnopf(Symbol.ZURUECK, stringResource(R.string.back)) { gewaehlt = null }
                        else -> TextKnopf(stringResource(R.string.tool_edit)) { bearbeiten = true }
                    }
                }
                Spacer(Modifier.height(12.dp))
                AnimatedContent(
                    gewaehlt,
                    transitionSpec = { (fadeIn(tween(200)) + scaleIn(tween(200), 0.92f)) togetherWith (fadeOut(tween(150)) + scaleOut(tween(150), 1.04f)) },
                    label = "werkzeug",
                ) { w ->
                    when (w) {
                        null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Kacheln(kamera, timer, if (bearbeiten) leiste else null, if (bearbeiten) null else zuEinstellungen) { w ->
                                if (bearbeiten) einstellungen.setzeLeiste(kamera.modus, if (w in leiste) leiste - w else leiste + w)
                                else gewaehlt = w
                            }
                            if (bearbeiten) {
                                Spacer(Modifier.height(12.dp))
                                TextKnopf(stringResource(R.string.tool_reset_essentials)) {
                                    einstellungen.setzeLeiste(kamera.modus, Einstellungen.GRUND_LEISTE)
                                }
                            }
                        }
                        Werkzeug.BLITZ -> Auswahl(
                            listOf(stringResource(R.string.flash_auto), stringResource(R.string.flash_on), stringResource(R.string.flash_off)),
                            kamera.blitz.ordinal,
                        ) { kamera.setzeBlitz(Blitz.entries[it]); gewaehlt = null }
                        Werkzeug.TIMER -> Auswahl(
                            listOf(stringResource(R.string.timer_off), "3 s", "5 s", "10 s"),
                            listOf(0, 3, 5, 10).indexOf(timer).coerceAtLeast(0),
                        ) { setzeTimer(listOf(0, 3, 5, 10)[it]); gewaehlt = null }
                        Werkzeug.FORMAT -> Auswahl(Format.entries.map { it.text }, kamera.format.ordinal) {
                            kamera.setzeFormat(Format.entries[it]); gewaehlt = null
                        }
                        Werkzeug.BELICHTUNG -> Belichtung(kamera)
                        Werkzeug.STILE -> Stile(kamera)
                        Werkzeug.NACHT -> Auswahl(listOf(stringResource(R.string.flash_auto), stringResource(R.string.flash_off)), if (kamera.nachtAuto) 0 else 1) {
                            kamera.nachtAuto = it == 0; gewaehlt = null
                        }
                        Werkzeug.DOPPELT -> Unit
                        Werkzeug.HDR -> Auswahl(listOf(stringResource(R.string.flash_on), stringResource(R.string.flash_off)), if (kamera.hdr) 0 else 1) {
                            kamera.hdr = it == 0; gewaehlt = null
                        }
                    }
                }
            }
        }
    }
}

/**
 * Werkzeuge als runde Glasknöpfe Ø 68 mit Beschriftung darunter in Großbuchstaben (iPhone SE 2, Michelle 18:29),
 * drei Spalten. Der Zustand zeigt sich am Symbol (Blitz mit A, durchgestrichen …). Zuletzt „Einstellungen“ – am iPhone
 * stehen sie in der Einstellungen-App, LiCam braucht dafür einen eigenen Weg.
 */
@Composable
private fun Kacheln(kamera: Kamera, timer: Int, inLeiste: List<Werkzeug>?, zuEinstellungen: (() -> Unit)?, waehlen: (Werkzeug) -> Unit) {
    val werkzeuge = buildList {
        if (kamera.hatBlitz) add(Werkzeug.BLITZ)
        if (kamera.modus == Modus.FOTO) { add(Werkzeug.TIMER) }
        if (kamera.belichtungMax > kamera.belichtungMin) add(Werkzeug.BELICHTUNG)
        if (kamera.modus == Modus.FOTO) { add(Werkzeug.STILE); add(Werkzeug.FORMAT); add(Werkzeug.NACHT); add(Werkzeug.HDR) }
        if (kamera.modus == Modus.VIDEO && kamera.kannDoppelt) add(Werkzeug.DOPPELT)
    }
    data class Knopf(val symbol: Symbol, val name: String, val farbe: Color, val tippen: () -> Unit, val werkzeug: Werkzeug?)
    val knoepfe = werkzeuge.map { w ->
        when (w) {
            Werkzeug.BLITZ -> Knopf(
                when (kamera.blitz) { Blitz.AUTO -> Symbol.BLITZ_AUTO; Blitz.EIN -> Symbol.BLITZ; Blitz.AUS -> Symbol.BLITZ_AUS },
                stringResource(R.string.tool_flash), if (kamera.blitz != Blitz.AUS) KameraGelb else Color.White, { waehlen(w) }, w,
            )
            Werkzeug.TIMER -> Knopf(Symbol.TIMER, stringResource(R.string.tool_timer), if (timer > 0) KameraGelb else Color.White, { waehlen(w) }, w)
            Werkzeug.FORMAT -> Knopf(Symbol.FORMAT, stringResource(R.string.tool_ratio), Color.White, { waehlen(w) }, w)
            Werkzeug.BELICHTUNG -> Knopf(Symbol.SONNE, stringResource(R.string.tool_exposure), if (kamera.belichtung != 0) KameraGelb else Color.White, { waehlen(w) }, w)
            Werkzeug.STILE -> Knopf(Symbol.STILE, stringResource(R.string.tool_styles), if (kamera.stil != io.github.veritasx1.licam.data.Stil.STANDARD) KameraGelb else Color.White, { waehlen(w) }, w)
            // Zwei Zustände schalten direkt um wie „Live“ am iPhone, das Symbol zeigt den Zustand (bc1da438, Olaf: „wieso
            // gibt es das untermenü HDR -> ein/aus eigentlich? das symbol gelb oder weiß reicht doch eigentlich“)
            Werkzeug.NACHT -> Knopf(if (kamera.nachtAuto) Symbol.MOND else Symbol.MOND_AUS, stringResource(R.string.tool_night), if (kamera.nachtAktiv) KameraGelb else Color.White,
                { if (inLeiste != null) waehlen(w) else kamera.nachtAuto = !kamera.nachtAuto }, w)
            Werkzeug.HDR -> Knopf(Symbol.HDR, stringResource(R.string.tool_hdr), if (kamera.hdr) KameraGelb else Color.White,
                { if (inLeiste != null) waehlen(w) else kamera.hdr = !kamera.hdr }, w)
            Werkzeug.DOPPELT -> Knopf(Symbol.DOPPELT, stringResource(R.string.tool_dual), if (kamera.doppelt) KameraGelb else Color.White,
                { if (inLeiste != null) waehlen(w) else kamera.doppelt = !kamera.doppelt }, w)
        }
    } + listOfNotNull(zuEinstellungen?.let { Knopf(Symbol.ZAHNRAD, stringResource(R.string.settings), Color.White, it, null) })
    Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        knoepfe.chunked(3).forEach { reihe ->
            Row(Modifier.fillMaxWidth()) {
                reihe.forEach { k ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Box(
                                Modifier
                                    .size(68.dp)
                                    .glas(CircleShape, brechen = false)
                                    .semantics { contentDescription = k.name }
                                    .clickable { k.tippen() },
                                contentAlignment = Alignment.Center,
                            ) { Box(Modifier.mitLage()) { SymbolBild(k.symbol, groesse = 26.dp, farbe = k.farbe) } }
                            if (inLeiste != null && k.werkzeug != null) {
                                // „–“ = steht über dem Rahmen, „+“ = hinzufügen
                                val drin = k.werkzeug in inLeiste
                                Box(
                                    Modifier
                                        .align(Alignment.TopStart)
                                        .size(22.dp)
                                        .background(if (drin) Color(0xFF8E8E93) else Color(0xFF34C759), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) { BasicText(if (drin) "–" else "+", style = TextStyle(color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)) }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        BasicText(
                            k.name.uppercase(),
                            style = TextStyle(color = Color(0xFFE5E5E5), fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
                            maxLines = 1,
                        )
                    }
                }
                repeat(3 - reihe.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun ev(kamera: Kamera): String {
    val wert = kamera.belichtung * kamera.belichtungSchritt
    val r = (wert * 10).roundToInt() / 10f
    return (if (r > 0) "+" else "") + r.toString().replace('.', ',')
}

/** Untermenü mit Optionen als Glaskapseln, die gewählte hell. */
@Composable
private fun Auswahl(optionen: List<String>, gewaehlt: Int, waehlen: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        optionen.forEachIndexed { i, text ->
            BasicText(
                text,
                Modifier
                    .weight(1f)
                    .background(if (i == gewaehlt) Color(0xE6FFFFFF) else Color(0x26FFFFFF), RoundedCornerShape(50))
                    .clickable { waehlen(i) }
                    .padding(vertical = 12.dp),
                style = TextStyle(
                    color = if (i == gewaehlt) Color.Black else Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                ),
            )
        }
    }
}

/** Belichtung: Schieberegler in Drittelstufen, bleibt bis zum nächsten Öffnen; Zurücksetzen-Knopf (H-Werkz). */
@Composable
private fun Belichtung(kamera: Kamera) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(ev(kamera), style = TextStyle(color = KameraGelb, fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.height(8.dp))
        val spanne = (kamera.belichtungMax - kamera.belichtungMin).toFloat().coerceAtLeast(1f)
        li.ui.LiRegler(
            wert = (kamera.belichtung - kamera.belichtungMin) / spanne,
            onAendern = { kamera.setzeBelichtung(kamera.belichtungMin + (it * spanne).roundToInt()) },
            modifier = Modifier.fillMaxWidth(),
            dunkel = true,
        )
        Spacer(Modifier.height(8.dp))
        BasicText(
            stringResource(R.string.tool_reset),
            Modifier
                .background(Color(0x26FFFFFF), RoundedCornerShape(50))
                .clickable { kamera.setzeBelichtung(0) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            style = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun TextKnopf(text: String, hell: Boolean = false, onClick: () -> Unit) {
    BasicText(
        text,
        Modifier
            .background(if (hell) Color(0xE6FFFFFF) else Color(0x26FFFFFF), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        style = TextStyle(color = if (hell) Color.Black else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    )
}

@Composable
private fun RundKnopf(symbol: Symbol, beschreibung: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .background(Color(0x26FFFFFF), CircleShape)
            .semantics { contentDescription = beschreibung }
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.mitLage()) { SymbolBild(symbol, groesse = 16.dp) } }
}

/** Nächster bzw. vorheriger Stil (Wischen über den Sucher oder die Pfeile); Pad und Palette beginnen neu. */
private fun Kamera.stilSchritt(schritt: Int) {
    val alle = io.github.veritasx1.licam.data.Stil.entries
    stil = alle[(stil.ordinal + schritt + alle.size) % alle.size]
    stilTon = 0f
    stilFarbe = 0f
    stilPalette = 1f
}

/**
 * Stile wie iOS (Recherche 2.1, Michelle 0.3.0): Stil wechseln durch Wischen über den Sucher, der Name steht oben im
 * Feld; „Ton“ (senkrecht) und „Farbe“ (waagrecht) zugleich über ein quadratisches Pad, darunter der Regler „Palette“
 * (wie stark der Stil wirkt).
 */
@Composable
private fun Stile(kamera: Kamera) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText("‹", Modifier.clickable { kamera.stilSchritt(-1) }.padding(horizontal = 16.dp, vertical = 4.dp),
                style = TextStyle(color = Color.White, fontSize = 22.sp))
            BasicText(stringResource(kamera.stil.titel).uppercase(), Modifier.width(150.dp),
                style = TextStyle(color = ModusGelb, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center))
            BasicText("›", Modifier.clickable { kamera.stilSchritt(1) }.padding(horizontal = 16.dp, vertical = 4.dp),
                style = TextStyle(color = Color.White, fontSize = 22.sp))
        }
        // Punkte: welcher Stil von wie vielen
        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            io.github.veritasx1.licam.data.Stil.entries.forEach { s ->
                Box(Modifier.size(5.dp).background(if (s == kamera.stil) Color.White else Color(0x59FFFFFF), CircleShape))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(stringResource(R.string.style_tone), Modifier.padding(end = 10.dp),
                style = TextStyle(color = Color(0xB3FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold))
            Pad(kamera)
            Spacer(Modifier.width(10.dp))
            // Platzhalter für Symmetrie zur Beschriftung links
            BasicText(stringResource(R.string.style_tone), Modifier.alpha(0f),
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold))
        }
        BasicText(stringResource(R.string.style_color), Modifier.padding(top = 4.dp),
            style = TextStyle(color = Color(0xB3FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            BasicText(stringResource(R.string.style_palette), Modifier.width(64.dp),
                style = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
            li.ui.LiRegler(wert = kamera.stilPalette, onAendern = { kamera.stilPalette = it }, modifier = Modifier.weight(1f), dunkel = true)
        }
    }
}

/** Quadratisches Feld: senkrecht Ton (oben mehr Kontrast), waagrecht Farbe (rechts kräftiger); Doppeltipp = Mitte. */
@Composable
private fun Pad(kamera: Kamera) {
    val seite = 132.dp
    Box(
        Modifier
            .size(seite)
            .glas(RoundedCornerShape(18.dp), brechen = false, druecken = false)
            .pointerInput(Unit) {
                fun setzen(p: androidx.compose.ui.geometry.Offset) {
                    kamera.stilFarbe = (p.x / size.width * 2f - 1f).coerceIn(-1f, 1f)
                    kamera.stilTon = (1f - p.y / size.height * 2f).coerceIn(-1f, 1f)
                }
                // Ein einziger Erkenner (6a67455c): vorher verbrauchte ein zweiter (detectTapGestures für den Doppeltipp)
                // das Aufsetzen, dieser sah nie eins – kein Tipp setzte den Punkt, und ein Zug schloss das Blatt.
                var letzterTipp = 0L
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.uptimeMillis - letzterTipp < viewConfiguration.doubleTapTimeoutMillis) {
                        kamera.stilTon = 0f; kamera.stilFarbe = 0f   // Doppeltipp = Mitte
                    } else {
                        setzen(down.position)
                    }
                    down.consume()
                    var gezogen = false
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull() ?: break
                        if (!c.pressed) { c.consume(); break }
                        if (c.positionChanged()) { gezogen = true; setzen(c.position) }
                        c.consume()   // auch die Bewegung: das Blatt darf sie nicht als „nach unten wischen“ nehmen
                    }
                    letzterTipp = if (gezogen) 0L else down.uptimeMillis
                }
            },
    ) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            // Raster aus Punkten wie das iOS-Pad
            for (i in 1..5) for (j in 1..5) {
                drawCircle(Color(0x40FFFFFF), 1.2.dp.toPx(), androidx.compose.ui.geometry.Offset(size.width * i / 6, size.height * j / 6))
            }
            val x = (kamera.stilFarbe + 1f) / 2f * size.width
            val y = (1f - (kamera.stilTon + 1f) / 2f) * size.height
            drawCircle(Color.White, 9.dp.toPx(), androidx.compose.ui.geometry.Offset(x, y))
            drawCircle(Color(0x66000000), 9.dp.toPx(), androidx.compose.ui.geometry.Offset(x, y), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
        }
    }
}

