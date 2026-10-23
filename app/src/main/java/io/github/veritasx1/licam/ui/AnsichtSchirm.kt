package io.github.veritasx1.licam.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.veritasx1.licam.R
import io.github.veritasx1.licam.data.Ablage
import io.github.veritasx1.licam.data.Aufnahme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * Aufnahmen ansehen über die Miniatur (H-Ansehen, K7): links/rechts wischen, Tipp blendet die Bedienung ein und aus,
 * „Alle Fotos“ öffnet die Galerie des Geräts. Gezeigt werden nur LiCams eigene Aufnahmen.
 */
@Composable
fun AnsichtSchirm(zurueck: () -> Unit, geaendert: () -> Unit) {
    val context = LocalContext.current
    var liste by remember { mutableStateOf<List<Aufnahme>?>(null) }
    LaunchedEffect(Unit) { liste = withContext(Dispatchers.IO) { Ablage.alle(context) } }
    var bedienung by remember { mutableStateOf(true) }
    val aufnahmen = liste ?: return Box(Modifier.fillMaxSize().background(Color.Black))
    Box(Modifier.fillMaxSize().background(if (bedienung) Color.White else Color.Black)) {
        if (aufnahmen.isEmpty()) {
            BasicText(stringResource(R.string.viewer_empty), Modifier.align(Alignment.Center), style = TextStyle(color = Color.Gray, fontSize = 17.sp))
        } else {
            val pager = rememberPagerState { aufnahmen.size }
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { aufnahmen[it].uri.toString() }) { i ->
                Seite(aufnahmen[i], aktiv = pager.currentPage == i) { bedienung = !bedienung }
            }
            AnimatedVisibility(bedienung, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .background(Color(0x1F000000), CircleShape)
                            .semantics { contentDescription = context.getString(R.string.back) }
                            .clickable { zurueck() },
                        contentAlignment = Alignment.Center,
                    ) { SymbolBild(Symbol.ZURUECK, groesse = 18.dp, farbe = Color.Black) }
                    val datum = aufnahmen.getOrNull(pager.currentPage)?.datum ?: 0L
                    BasicText(
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(datum)),
                        Modifier.align(Alignment.Center),
                        style = TextStyle(color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
            AnimatedVisibility(bedienung, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val aktuell = aufnahmen.getOrNull(pager.currentPage)
                    Rund(Symbol.TEILEN, stringResource(R.string.viewer_share)) {
                        aktuell ?: return@Rund
                        val teilen = Intent(Intent.ACTION_SEND).apply {
                            type = if (aktuell.video) "video/mp4" else "image/jpeg"
                            putExtra(Intent.EXTRA_STREAM, aktuell.uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(teilen, null))
                    }
                    Spacer(Modifier.weight(1f))
                    BasicText(
                        stringResource(R.string.viewer_all),
                        Modifier
                            .background(Color(0x1F000000), RoundedCornerShape(50))
                            .clickable {
                                aktuell ?: return@clickable
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW).setDataAndType(aktuell.uri, if (aktuell.video) "video/*" else "image/*")
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    )
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        style = TextStyle(color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    )
                    Spacer(Modifier.weight(1f))
                    Rund(Symbol.PAPIERKORB, stringResource(R.string.viewer_delete)) {
                        aktuell ?: return@Rund
                        if (Ablage.loeschen(context, aktuell)) {
                            liste = aufnahmen - aktuell
                            geaendert()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Rund(symbol: Symbol, beschreibung: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .background(Color(0x1F000000), CircleShape)
            .semantics { contentDescription = beschreibung }
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { SymbolBild(symbol, groesse = 20.dp, farbe = Color(0xFF0088FF)) }
}

@Composable
private fun Seite(aufnahme: Aufnahme, aktiv: Boolean, umschalten: () -> Unit) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { umschalten() } }, contentAlignment = Alignment.Center) {
        if (aufnahme.video) {
            if (aktiv) {
                AndroidView(
                    factory = { ctx -> VideoView(ctx).apply { setVideoURI(aufnahme.uri); setOnPreparedListener { it.isLooping = false; start() } } },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { it.stopPlayback() },
                )
            }
        } else {
            val bild by produceState<Bitmap?>(null, aufnahme.uri) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, aufnahme.uri)) { d, info, _ ->
                            val s = maxOf(info.size.width, info.size.height) / 2400f
                            if (s > 1f) d.setTargetSize((info.size.width / s).toInt(), (info.size.height / s).toInt())
                        }
                    }.getOrNull()
                }
            }
            bild?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
    }
}
