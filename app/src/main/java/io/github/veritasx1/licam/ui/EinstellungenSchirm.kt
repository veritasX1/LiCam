package io.github.veritasx1.licam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.veritasx1.licam.R
import io.github.veritasx1.licam.data.Einstellungen
import io.github.veritasx1.licam.data.VideoQualitaet
import li.ui.LiFarben
import li.ui.LiNavigationLayout
import li.ui.LiSchalter
import li.ui.rememberLiNavigationState

/**
 * Einstellungen › Kamera, so weit 0.1 sie hat (Recherche Abschnitt 4, K5). Aufbau wie iOS: gruppierte Listen mit
 * Fußnoten, Kopfzeile aus LiUI. Ortsangabe ab Werk aus; beim Einschalten fragt [ortErlauben] Android um Erlaubnis.
 */
@Composable
fun EinstellungenSchirm(einstellungen: Einstellungen, zurueck: () -> Unit, ortErlauben: () -> Unit, neuBinden: () -> Unit) {
    val dunkel = isSystemInDarkTheme()
    val state = rememberLiNavigationState()
    val scroll = rememberScrollState()
    LiNavigationLayout(
        titel = stringResource(R.string.settings),
        state = state,
        // Seitengrund selbst malen (#F2F2F7 bzw. Schwarz): LiNavigationLayout hat keinen, der große Titel stand
        // schwarz auf dem schwarzen Fenster (Michelle 0.1.1, K5)
        modifier = Modifier.fillMaxSize().background(LiFarben.gruppiert(dunkel)).nestedScroll(state.nestedScrollConnection),
        onZurueck = zurueck,
        zurueckBeschreibung = stringResource(R.string.back),
        dunkel = dunkel,
    ) { oben ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(top = oben)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Gruppe(stringResource(R.string.settings_formats), stringResource(R.string.format_compatible_footer), dunkel) {
                Zeile(stringResource(R.string.settings_photo_format), dunkel, wert = stringResource(R.string.format_compatible))
            }
            Gruppe(stringResource(R.string.settings_video), null, dunkel) {
                VideoQualitaet.entries.forEachIndexed { i, q ->
                    if (i > 0) Trenner(dunkel)
                    Zeile(q.text + " · 30 fps", dunkel, haken = einstellungen.videoQualitaet == q) {
                        einstellungen.videoQualitaet = q
                        neuBinden()
                    }
                }
            }
            Gruppe(stringResource(R.string.settings_composition), null, dunkel) {
                SchalterZeile(stringResource(R.string.settings_grid), einstellungen.raster, dunkel) { einstellungen.raster = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_level), einstellungen.wasserwaage, dunkel) { einstellungen.wasserwaage = it }
                SchalterZeile(stringResource(R.string.settings_spatial), einstellungen.raeumlich, dunkel) { einstellungen.raeumlich = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_mirror), einstellungen.frontSpiegeln, dunkel) { einstellungen.frontSpiegeln = it }
            }
            Gruppe(stringResource(R.string.settings_preserve), stringResource(R.string.settings_preserve_mode_footer), dunkel) {
                SchalterZeile(stringResource(R.string.settings_preserve_mode), einstellungen.modusBehalten, dunkel) { einstellungen.modusBehalten = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_preserve_exposure), einstellungen.belichtungBehalten, dunkel) {
                    einstellungen.belichtungBehalten = it
                }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_preserve_styles), einstellungen.stileBehalten, dunkel) { einstellungen.stileBehalten = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_preserve_format), einstellungen.formatBehalten, dunkel) { einstellungen.formatBehalten = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_preserve_hdr), einstellungen.hdrBehalten, dunkel) { einstellungen.hdrBehalten = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_preserve_dual), einstellungen.doppeltBehalten, dunkel) { einstellungen.doppeltBehalten = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_preserve_macro), einstellungen.makroBehalten, dunkel) { einstellungen.makroBehalten = it }
            }
            Gruppe(null, null, dunkel) {
                SchalterZeile(stringResource(R.string.settings_scan), einstellungen.qrScannen, dunkel) {
                    einstellungen.qrScannen = it
                    neuBinden()
                }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_volume), einstellungen.lauterFuerSerie, dunkel) { einstellungen.lauterFuerSerie = it }
                Trenner(dunkel)
                SchalterZeile(stringResource(R.string.settings_sound), einstellungen.ausloeserton, dunkel) { einstellungen.ausloeserton = it }
            }
            Gruppe(null, stringResource(R.string.settings_macro_footer), dunkel) {
                SchalterZeile(stringResource(R.string.settings_macro), einstellungen.makroSteuerung, dunkel) { einstellungen.makroSteuerung = it }
            }
            Gruppe(null, stringResource(R.string.settings_location_footer), dunkel) {
                SchalterZeile(stringResource(R.string.settings_location), einstellungen.ortsangabe, dunkel) {
                    einstellungen.ortsangabe = it
                    if (it) ortErlauben()
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Gruppe(kopf: String?, fuss: String?, dunkel: Boolean, inhalt: @Composable () -> Unit) {
    Column(Modifier.padding(bottom = 20.dp)) {
        if (kopf != null) {
            BasicText(
                kopf.uppercase(),
                Modifier.padding(start = 16.dp, bottom = 6.dp),
                style = TextStyle(color = LiFarben.zweitText(dunkel), fontSize = 13.sp),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(if (dunkel) Color(0xFF1C1C1E) else Color.White),
        ) { inhalt() }
        if (fuss != null) {
            BasicText(
                fuss,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
                style = TextStyle(color = LiFarben.zweitText(dunkel), fontSize = 13.sp, lineHeight = 18.sp),
            )
        }
    }
}

@Composable
private fun Zeile(titel: String, dunkel: Boolean, wert: String? = null, haken: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(titel, Modifier.weight(1f), style = TextStyle(color = LiFarben.label(dunkel), fontSize = 17.sp))
        if (wert != null) BasicText(wert, style = TextStyle(color = LiFarben.zweitText(dunkel), fontSize = 17.sp))
        if (haken) SymbolBild(Symbol.HAKEN, groesse = 18.dp, farbe = LiFarben.blau(dunkel))
    }
}

@Composable
private fun SchalterZeile(titel: String, an: Boolean, dunkel: Boolean, aendern: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(start = 16.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        BasicText(titel, Modifier.weight(1f), style = TextStyle(color = LiFarben.label(dunkel), fontSize = 17.sp))
        LiSchalter(an = an, onAendern = aendern, dunkel = dunkel)
    }
}

@Composable
private fun Trenner(dunkel: Boolean) {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(if (dunkel) Color(0xFF38383A) else Color(0xFFC6C6C8)))
}
