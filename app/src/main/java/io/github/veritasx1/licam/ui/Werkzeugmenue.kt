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
    offen: Boolean,
    kamera: Kamera,
    timer: Int,
    setzeTimer: (Int) -> Unit,
    schliessen: () -> Unit,
    zuEinstellungen: () -> Unit,
    einstellungen: Einstellungen,
    bearbeitenStart: Boolean,
) {
    var gewaehlt by remember { mutableStateOf<Werkzeug?>(null) }
    // iOS 27 (K8): „Bearbeiten“ – Werkzeug antippen = über dem Rahmen hinzufügen, „–“ = entfernen, je Modus getrennt
    var bearbeiten by remember(offen, bearbeitenStart) { mutableStateOf(offen && bearbeitenStart) }
    if (!offen && gewaehlt != null) gewaehlt = null
    val leiste = einstellungen.leiste(kamera.modus)
    AnimatedVisibility(offen, enter = fadeIn(tween(160)), exit = fadeOut(tween(160))) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x33000000))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { schliessen() },
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            offen,
            enter = slideInVertically(tween(220)) { it / 3 } + fadeIn(tween(220)),
            exit = slideOutVertically(tween(180)) { it / 3 } + fadeOut(tween(180)),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .glas(RoundedCornerShape(34.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                    .pointerInput(Unit) {
                        var summe = 0f
                        detectVerticalDragGestures(onDragStart = { summe = 0f }, onDragEnd = { if (summe > 50.dp.toPx()) schliessen() }) { c, d ->
                            summe += d; c.consume()
                        }
                    }
                    .padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (bearbeiten) {
                        Spacer(Modifier.weight(1f))
                        TextKnopf(stringResource(R.string.tool_done), hell = true) { bearbeiten = false }
                    } else {
                        RundKnopf(Symbol.SCHLIESSEN, stringResource(R.string.tool_close)) { if (gewaehlt != null) gewaehlt = null else schliessen() }
                        Spacer(Modifier.width(8.dp))
                        if (gewaehlt == null) TextKnopf(stringResource(R.string.tool_edit)) { bearbeiten = true }
                        Spacer(Modifier.weight(1f))
                        RundKnopf(Symbol.ZAHNRAD, stringResource(R.string.settings), zuEinstellungen)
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
                            Kacheln(kamera, timer, if (bearbeiten) leiste else null) { w ->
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
                    }
                }
            }
        }
    }
}

@Composable
private fun Kacheln(kamera: Kamera, timer: Int, inLeiste: List<Werkzeug>?, waehlen: (Werkzeug) -> Unit) {
    val werkzeuge = buildList {
        if (kamera.hatBlitz) add(Werkzeug.BLITZ)
        if (kamera.modus == Modus.FOTO) { add(Werkzeug.TIMER); add(Werkzeug.FORMAT); add(Werkzeug.STILE) }
        if (kamera.belichtungMax > kamera.belichtungMin) add(Werkzeug.BELICHTUNG)
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        werkzeuge.chunked(3).forEach { reihe ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                reihe.forEach { w ->
                    val (symbol, name, wert) = when (w) {
                        Werkzeug.BLITZ -> Triple(
                            when (kamera.blitz) { Blitz.AUTO -> Symbol.BLITZ_AUTO; Blitz.EIN -> Symbol.BLITZ; Blitz.AUS -> Symbol.BLITZ_AUS },
                            stringResource(R.string.tool_flash),
                            stringResource(when (kamera.blitz) { Blitz.AUTO -> R.string.flash_auto; Blitz.EIN -> R.string.flash_on; Blitz.AUS -> R.string.flash_off }),
                        )
                        Werkzeug.TIMER -> Triple(Symbol.TIMER, stringResource(R.string.tool_timer), if (timer == 0) stringResource(R.string.timer_off) else "$timer s")
                        Werkzeug.FORMAT -> Triple(Symbol.FORMAT, stringResource(R.string.tool_ratio), kamera.format.text)
                        Werkzeug.BELICHTUNG -> Triple(Symbol.SONNE, stringResource(R.string.tool_exposure), ev(kamera))
                        Werkzeug.STILE -> Triple(Symbol.STILE, stringResource(R.string.tool_styles), stringResource(kamera.stil.titel))
                    }
                    Box(Modifier.weight(1f)) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .glas(RoundedCornerShape(22.dp))
                                .clickable { waehlen(w) }
                                .padding(vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            SymbolBild(symbol, groesse = 24.dp)
                            Spacer(Modifier.height(6.dp))
                            BasicText(name, style = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
                            BasicText(wert, style = TextStyle(color = Color(0xB3FFFFFF), fontSize = 12.sp))
                        }
                        if (inLeiste != null) {
                            // „–“ = steht über dem Rahmen, „+“ = hinzufügen
                            val drin = w in inLeiste
                            Box(
                                Modifier
                                    .align(Alignment.TopStart)
                                    .size(22.dp)
                                    .background(if (drin) Color(0xFF8E8E93) else Color(0xFF34C759), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { BasicText(if (drin) "–" else "+", style = TextStyle(color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)) }
                        }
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
    ) { SymbolBild(symbol, groesse = 16.dp) }
}

/** Stile (K11): Looks zum Antippen, darunter „Ton“ und „Wärme“ wie das iOS-Pad als zwei Regler. */
@Composable
private fun Stile(kamera: Kamera) {
    Column {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            io.github.veritasx1.licam.data.Stil.entries.forEach { s ->
                val gewaehlt = s == kamera.stil
                BasicText(
                    stringResource(s.titel),
                    Modifier
                        .background(if (gewaehlt) Color(0xE6FFFFFF) else Color(0x26FFFFFF), RoundedCornerShape(50))
                        .clickable { kamera.stil = s; kamera.stilTon = 0f; kamera.stilWaerme = 0f }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    style = TextStyle(color = if (gewaehlt) Color.Black else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Regler(stringResource(R.string.style_tone), kamera.stilTon) { kamera.stilTon = it }
        if (!kamera.stil.mono) Regler(stringResource(R.string.style_warmth), kamera.stilWaerme) { kamera.stilWaerme = it }
    }
}

@Composable
private fun Regler(name: String, wert: Float, aendern: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        BasicText(name, Modifier.width(64.dp), style = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
        li.ui.LiRegler(
            wert = (wert + 1f) / 2f,
            onAendern = { aendern(it * 2f - 1f) },
            modifier = Modifier.weight(1f),
            dunkel = true,
        )
    }
}
