package io.github.veritasx1.licam.ui

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.provider.MediaStore
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import li.material.liBlattFlaeche
import li.material.spec
import li.material.liGlasFlaeche
import li.material.liGlasQuelle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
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
import androidx.exifinterface.media.ExifInterface
import io.github.veritasx1.licam.R
import io.github.veritasx1.licam.data.Ablage
import io.github.veritasx1.licam.data.Aufnahme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private val Schwarz = Color(0xFF1C1C1E)
private const val GROESSTER_ZOOM = 6f

/**
 * Aufnahmen ansehen über die Miniatur (K7) wie die Fotos-App in iOS 27 (6612d395, Michelle am iPhone 25.10.): oben ‹,
 * Glaskapsel „Heute / 08:56“, Mediathek und •••; unten ein Bildstreifen, darunter Teilen, Kapsel ♡ · ⓘ · Bearbeiten
 * und Papierkorb – schwarze Symbole auf hellem Glas. Zwei Finger oder Doppeltipp zoomen, ein Tipp blendet alles aus
 * (Grund schwarz). Gezeigt werden nur LiCams eigene Aufnahmen.
 */
@Composable
fun AnsichtSchirm(zurueck: () -> Unit, geaendert: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var liste by remember { mutableStateOf<List<Aufnahme>?>(null) }
    LaunchedEffect(Unit) { liste = withContext(Dispatchers.IO) { Ablage.alle(context) } }
    var bedienung by remember { mutableStateOf(true) }
    var gezoomt by remember { mutableStateOf(false) }
    var mehr by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var favoriten by remember { mutableStateOf(setOf<String>()) }
    // „Tiefe anpassen“ (K17): Regler offen, und ein Zähler, der neu gerechnete Fotos neu laden lässt
    var tiefeOffen by remember { mutableStateOf(false) }
    // Bildseiten als Glasquelle: das Infoblatt ist echtes Glas über dem Foto (b187c2e8)
    val glasQuelle = li.material.rememberLiGlasQuelle()
    // Wie Fotos am iPhone: das Bild dreht mit dem Telefon, die Leisten bleiben (Olaf: „in der vorschau von bildern nicht
    // das handy drehen um das bild drehen zu lassen“) – eigener Lagesensor, weich mit der Feder aus LiMaterial
    var lageZiel by remember { mutableStateOf(0f) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val hoerer = object : android.view.OrientationEventListener(context) {
            override fun onOrientationChanged(grad: Int) {
                if (grad == ORIENTATION_UNKNOWN) return
                val neu = when (grad) { in 60 until 120 -> -90f; in 240 until 300 -> 90f; in 0 until 30, in 330..360 -> 0f; else -> lageZiel }
                if (neu != lageZiel) lageZiel = neu
            }
        }
        hoerer.enable()
        onDispose { hoerer.disable() }
    }
    val lage by androidx.compose.animation.core.animateFloatAsState(lageZiel, li.material.LiBewegung.KNAPP.spec(), label = "lage")
    val aufnahmen = liste ?: return Box(Modifier.fillMaxSize().background(Color.Black))
    Box(Modifier.fillMaxSize().background(if (bedienung) Color.White else Color.Black)) {
        if (aufnahmen.isEmpty()) {
            BasicText(stringResource(R.string.viewer_empty), Modifier.align(Alignment.Center), style = TextStyle(color = Color.Gray, fontSize = 17.sp))
            Glasknopf(Symbol.ZURUECK, stringResource(R.string.back), Modifier.statusBarsPadding().padding(16.dp)) { zurueck() }
            return@Box
        }
        val pager = rememberPagerState { aufnahmen.size }
        LaunchedEffect(aufnahmen) {
            favoriten = withContext(Dispatchers.IO) { aufnahmen.filter { istFavorit(context, it) }.map { it.uri.toString() }.toSet() }
        }
        // Gezoomt blättert man nicht – erst wieder bei Normalgröße (wie am iPhone)
        HorizontalPager(pager, Modifier.fillMaxSize().liGlasQuelle(glasQuelle), key = { aufnahmen[it].uri.toString() }, userScrollEnabled = !gezoomt) { i ->
            Seite(aufnahmen[i], aktiv = pager.currentPage == i, lage = { lage }, umschalten = { bedienung = !bedienung },
                zoomGeaendert = { if (pager.currentPage == i) gezoomt = it })
        }
        val aktuell = aufnahmen.getOrNull(pager.currentPage)
        val hatTiefe = remember(aktuell) { aktuell?.let { !it.video && io.github.veritasx1.licam.camera.TiefeAnpassen.hatTiefe(context, it.uri) } ?: false }
        if (!hatTiefe) tiefeOffen = false
        if (bedienung && hatTiefe && aktuell != null) {
            // ƒ-Kapsel unter der oberen Leiste, darunter der Regler (Fotos › Bearbeiten › ƒ am iPhone)
            var staerke by remember(aktuell) { mutableStateOf(io.github.veritasx1.licam.camera.TiefeAnpassen.staerke(context, aktuell.uri)) }
            Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(
                    "ƒ " + "%.1f".format(io.github.veritasx1.licam.camera.TiefeAnpassen.blende(staerke)).replace('.', ','),
                    Modifier
                        .glasFlach(RoundedCornerShape(50), hell = true)
                        .semantics { contentDescription = context.getString(R.string.viewer_depth) }
                        .clickable { tiefeOffen = !tiefeOffen }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    style = TextStyle(color = if (tiefeOffen) KameraGelb else Schwarz, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                )
                if (tiefeOffen) {
                    li.ui.LiRegler(
                        wert = staerke,
                        onAendern = { staerke = it },
                        modifier = Modifier.width(260.dp).padding(top = 10.dp),
                        dunkel = false,
                    )
                    // erst rechnen, wenn der Regler kurz ruht
                    LaunchedEffect(staerke) {
                        kotlinx.coroutines.delay(450)
                        val ok = withContext(Dispatchers.IO) { io.github.veritasx1.licam.camera.TiefeAnpassen.neuRechnen(context, aktuell.uri, staerke) }
                        if (ok) { NeuGeladen.stand++; geaendert() }
                    }
                }
            }
        }
        AnimatedVisibility(bedienung, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Glasknopf(Symbol.ZURUECK, stringResource(R.string.back), Modifier.align(Alignment.CenterStart)) { zurueck() }
                val datum = aktuell?.datum ?: 0L
                Column(
                    Modifier.align(Alignment.Center).glasFlach(RoundedCornerShape(50), hell = true).padding(horizontal = 18.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BasicText(tagText(context, datum), style = TextStyle(color = Schwarz, fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
                    BasicText(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(datum)), style = TextStyle(color = Schwarz, fontSize = 12.sp))
                }
                Row(Modifier.align(Alignment.CenterEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Glasknopf(Symbol.MEDIATHEK, stringResource(R.string.viewer_library)) { mediathek(context) }
                    Glasknopf(Symbol.MEHR, stringResource(R.string.viewer_more)) { mehr = !mehr }
                }
            }
        }
        AnimatedVisibility(bedienung, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                Bildstreifen(aufnahmen, pager.currentPage) { scope.launch { pager.animateScrollToPage(it) } }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glasknopf(Symbol.TEILEN, stringResource(R.string.viewer_share)) {
                        aktuell ?: return@Glasknopf
                        val teilen = Intent(Intent.ACTION_SEND).apply {
                            type = if (aktuell.video) "video/mp4" else "image/jpeg"
                            putExtra(Intent.EXTRA_STREAM, aktuell.uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(teilen, null))
                    }
                    Spacer(Modifier.weight(1f))
                    Row(
                        Modifier.glasFlach(RoundedCornerShape(50), hell = true).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val fav = aktuell != null && aktuell.uri.toString() in favoriten
                        Kapselknopf(if (fav) Symbol.HERZ_VOLL else Symbol.HERZ, stringResource(R.string.viewer_favorite)) {
                            aktuell ?: return@Kapselknopf
                            if (setzeFavorit(context, aktuell, !fav)) {
                                favoriten = if (fav) favoriten - aktuell.uri.toString() else favoriten + aktuell.uri.toString()
                            }
                        }
                        Kapselknopf(Symbol.INFO, stringResource(R.string.viewer_info)) { info = !info }
                        Kapselknopf(Symbol.BEARBEITEN, stringResource(R.string.viewer_edit)) {
                            aktuell ?: return@Kapselknopf
                            runCatching {
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_EDIT)
                                    .setDataAndType(aktuell.uri, if (aktuell.video) "video/*" else "image/*")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION), null))
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Glasknopf(Symbol.PAPIERKORB, stringResource(R.string.viewer_delete)) {
                        aktuell ?: return@Glasknopf
                        if (Ablage.loeschen(context, aktuell)) {
                            liste = aufnahmen - aktuell
                            geaendert()
                        }
                    }
                }
            }
        }
        if (mehr && bedienung && aktuell != null) {
            // ••• – ein kleines Glasmenü oben rechts; daneben tippen schließt es
            Box(Modifier.fillMaxSize().clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { mehr = false })
            BasicText(
                stringResource(R.string.viewer_open_in),
                Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 64.dp, end = 16.dp)
                    .glasFlach(RoundedCornerShape(14.dp), hell = true)
                    .clickable {
                        mehr = false
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(aktuell.uri, if (aktuell.video) "video/*" else "image/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }
                    }
                    .padding(horizontal = 18.dp, vertical = 13.dp),
                style = TextStyle(color = Schwarz, fontSize = 16.sp),
            )
        }
        // Auftritt als Blatt mit Feder (vorher ohne Animation, Olaf: „die animation davon hängt auch“)
        // LiErscheinen legt den Inhalt in eine eigene Fläche – unten ausrichten innerhalb (Michelle 0.8.44: das Blatt lag oben
        // über Statusleiste und Kopfleiste)
        li.material.LiErscheinen(aktuell.takeIf { info && bedienung }) { a ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Infoblatt(a, glasQuelle, Modifier.liBlattFlaeche()) { info = false }
            }
        }
    }
}

/** „Heute“, „Gestern“ oder das Datum – wie die Kapsel oben in Fotos. */
private fun tagText(context: android.content.Context, datum: Long): String {
    val heute = Calendar.getInstance()
    val tag = Calendar.getInstance().apply { timeInMillis = datum }
    val gestern = (heute.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    fun gleich(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    return when {
        gleich(heute, tag) -> context.getString(R.string.viewer_today)
        gleich(gestern, tag) -> context.getString(R.string.viewer_yesterday)
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(datum))
    }
}

/** Mediathek: die Galerie des Geräts (iPhone: zur Mediathek von Fotos). */
private fun mediathek(context: android.content.Context) {
    val galerie = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(galerie) }.onFailure {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)) }
    }
}

private fun istFavorit(context: android.content.Context, a: Aufnahme): Boolean = runCatching {
    context.contentResolver.query(a.uri, arrayOf(MediaStore.MediaColumns.IS_FAVORITE), null, null, null)?.use { c ->
        c.moveToFirst() && c.getInt(0) == 1
    } ?: false
}.getOrDefault(false)

/** Favorit in der Mediathek des Geräts (MediaStore IS_FAVORITE) – andere Galerien sehen ihn auch. Eigene Aufnahmen
 *  darf LiCam ohne Rückfrage ändern. */
private fun setzeFavorit(context: android.content.Context, a: Aufnahme, an: Boolean): Boolean = runCatching {
    context.contentResolver.update(a.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_FAVORITE, if (an) 1 else 0) }, null, null) > 0
}.getOrDefault(false)

@Composable
private fun Glasknopf(symbol: Symbol, beschreibung: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(44.dp)
            .glasFlach(CircleShape, hell = true)
            .semantics { contentDescription = beschreibung }
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { SymbolBild(symbol, groesse = 20.dp, farbe = Schwarz) }
}

@Composable
private fun Kapselknopf(symbol: Symbol, beschreibung: String, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).semantics { contentDescription = beschreibung }.clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { SymbolBild(symbol, groesse = 21.dp, farbe = Schwarz) }
}

/** Bildstreifen über den Knöpfen: kleine Vorschauen, die aktuelle breiter, antippen springt hin. */
@Composable
private fun Bildstreifen(aufnahmen: List<Aufnahme>, aktuell: Int, waehlen: (Int) -> Unit) {
    val zustand = rememberLazyListState()
    LaunchedEffect(aktuell) { zustand.animateScrollToItem((aktuell - 4).coerceAtLeast(0)) }
    LazyRow(Modifier.fillMaxWidth().height(44.dp), state = zustand, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(aufnahmen, key = { _, a -> a.uri.toString() }) { i, a ->
            val context = LocalContext.current
            val bild by produceState<Bitmap?>(null, a.uri) { value = withContext(Dispatchers.IO) { Ablage.vorschau(context, a, 96) } }
            Box(
                Modifier
                    .width(if (i == aktuell) 44.dp else 30.dp)
                    .height(44.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFFE5E5EA))
                    .then(if (i == aktuell) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(3.dp)) else Modifier)
                    .clickable { waehlen(i) },
            ) { bild?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
        }
    }
}

/** ⓘ: was im Foto steht – Aufnahmezeit, Kamera, Größe, Belichtung, Ort (nur wenn gespeichert). */
@Composable
private fun Infoblatt(a: Aufnahme, quelle: li.material.LiGlasQuelle, modifier: Modifier, schliessen: () -> Unit) {
    val context = LocalContext.current
    val zeilen by produceState<List<Pair<Int, String>>?>(null, a.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(a.uri)?.use { s ->
                    val e = ExifInterface(s)
                    buildList {
                        listOfNotNull(e.getAttribute(ExifInterface.TAG_MAKE), e.getAttribute(ExifInterface.TAG_MODEL)).joinToString(" ")
                            .takeIf { it.isNotBlank() }?.let { add(R.string.viewer_info_camera to it) }
                        val b = e.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                        val h = e.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                        if (b > 0 && h > 0) add(R.string.viewer_info_size to "$b × $h · ${"%.1f".format(b * h / 1_000_000f)} MP")
                        val teile = listOfNotNull(
                            e.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" },
                            e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let { "%.1f mm".format(it) },
                            e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { "ƒ%.1f".format(it) },
                            e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let {
                                if (it < 1) "1/${(1 / it).toInt()} s" else "%.1f s".format(it)
                            },
                        )
                        if (teile.isNotEmpty()) add(R.string.viewer_info_exposure to teile.joinToString(" · "))
                        e.latLong?.let { add(R.string.viewer_info_place to "%.4f, %.4f".format(it[0], it[1])) }
                    }
                }
            }.getOrNull() ?: emptyList()
        }
    }
    Column(
        modifier
            .navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, bottom = 130.dp)
            .fillMaxWidth()
            // echtes Glas über dem Foto (helle Tönung wie Fotos › Info), statt nur durchscheinend
            // deckend getönt wie Fotos › Info am iPhone (Michelle: oben kaum getönt, Text überlagerte sich)
            .liGlasFlaeche(quelle, RoundedCornerShape(22.dp), art = li.material.LiGlas.GROSS, toenung = 0xE6F2F2F7.toInt(), dunkel = false)
            .clickable { schliessen() }
            .padding(18.dp),
    ) {
        BasicText(
            DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT).format(Date(a.datum)),
            style = TextStyle(color = Schwarz, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        )
        Spacer(Modifier.height(8.dp))
        val liste = zeilen ?: emptyList()
        if (zeilen != null && liste.isEmpty()) {
            BasicText(stringResource(R.string.viewer_info_none), style = TextStyle(color = Color.Gray, fontSize = 14.sp))
        }
        liste.forEach { (titel, wert) ->
            Row(Modifier.padding(vertical = 3.dp)) {
                BasicText(stringResource(titel), Modifier.width(96.dp), style = TextStyle(color = Color.Gray, fontSize = 14.sp))
                BasicText(wert, style = TextStyle(color = Schwarz, fontSize = 14.sp))
            }
        }
    }
}

/**
 * Eine Aufnahme. Ein Erkenner für alles (wie beim Stile-Feld 6a67455c, kein zweiter, der Berührungen verbraucht): Tipp
 * blendet die Bedienung um, Doppeltipp zoomt auf 2,5× an die Stelle bzw. zurück, zwei Finger zoomen und verschieben.
 * Ein Finger auf dem ungezoomten Bild bleibt dem Blättern.
 */
@Composable
private fun Seite(aufnahme: Aufnahme, aktiv: Boolean, lage: () -> Float, umschalten: () -> Unit, zoomGeaendert: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zoom = remember { Animatable(1f) }
    val versatz = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    LaunchedEffect(aktiv) { if (!aktiv) { zoom.snapTo(1f); versatz.snapTo(Offset.Zero) } }
    val vergroessert = zoom.value > 1.01f
    LaunchedEffect(vergroessert) { zoomGeaendert(vergroessert) }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(aufnahme.uri) {
                var letzterTipp = 0L
                var letzterOrt = Offset.Zero
                fun begrenzt(o: Offset, z: Float) = Offset(
                    o.x.coerceIn(-size.width * (z - 1) / 2, size.width * (z - 1) / 2),
                    o.y.coerceIn(-size.height * (z - 1) / 2, size.height * (z - 1) / 2),
                )
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var bewegt = false
                    var mehrfinger = false
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.changes.none { it.pressed }) break
                        if (e.changes.count { it.pressed } >= 2) mehrfinger = true
                        if (mehrfinger || zoom.value > 1.01f) {
                            val z = (zoom.value * e.calculateZoom()).coerceIn(1f, GROESSTER_ZOOM)
                            val mitte = e.calculateCentroid() - Offset(size.width / 2f, size.height / 2f)
                            // um den Fingermittelpunkt zoomen, dann verschieben
                            val faktor = z / zoom.value
                            val neu = begrenzt((versatz.value - mitte) * faktor + mitte + e.calculatePan(), z)
                            scope.launch { zoom.snapTo(z); versatz.snapTo(neu) }
                            e.changes.forEach { if (it.positionChanged()) it.consume() }
                            bewegt = true
                        } else if (e.changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) {
                            bewegt = true   // ein Finger zieht: der Pager blättert, hier nichts verbrauchen
                        }
                    }
                    if (bewegt) { letzterTipp = 0L; return@awaitEachGesture }
                    val jetzt = down.uptimeMillis
                    if (jetzt - letzterTipp < viewConfiguration.doubleTapTimeoutMillis && (down.position - letzterOrt).getDistance() < 80.dp.toPx()) {
                        letzterTipp = 0L
                        scope.launch {
                            if (zoom.value > 1.01f) {
                                launch { zoom.animateTo(1f) }; versatz.animateTo(Offset.Zero)
                            } else {
                                val z = 2.5f
                                val mitte = down.position - Offset(size.width / 2f, size.height / 2f)
                                launch { zoom.animateTo(z) }; versatz.animateTo(begrenzt(-mitte * (z - 1), z))
                            }
                        }
                    } else {
                        letzterTipp = jetzt
                        letzterOrt = down.position
                        // einfacher Tipp erst, wenn kein zweiter mehr kommt
                        scope.launch {
                            delay(viewConfiguration.doubleTapTimeoutMillis)
                            if (letzterTipp == jetzt) umschalten()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (aufnahme.video) {
            if (aktiv) {
                AndroidView(
                    factory = { ctx -> VideoView(ctx).apply { setVideoURI(aufnahme.uri); setOnPreparedListener { it.isLooping = false; start() } } },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { it.stopPlayback() },
                )
            }
        } else {
            val bild by produceState<Bitmap?>(null, aufnahme.uri, NeuGeladen.stand) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, aufnahme.uri)) { d, info, _ ->
                            // groß genug zum Hineinzoomen, ohne den Speicher zu sprengen
                            val s = maxOf(info.size.width, info.size.height) / 4096f
                            if (s > 1f) d.setTargetSize((info.size.width / s).toInt(), (info.size.height / s).toInt())
                        }
                    }.getOrNull()
                }
            }
            // Räumliche Szene für Fotos mit gespeicherter Tiefe (33ba2718), solange nicht gezoomt
            val raeumlich = remember { raeumlichErlaubt(context, io.github.veritasx1.licam.data.Einstellungen(context).raeumlich) }
            val szene = aktiv && raeumlich && !vergroessert && RaeumlicheSzene(aufnahme.uri)
            if (!szene) bild?.let {
                Image(
                    it.asImageBitmap(), null,
                    Modifier.fillMaxSize().graphicsLayer {
                        // gedreht passt das Bild in den gedrehten Bildschirm: Verhältnis der beiden Einpassungen
                        val w = size.width; val h = size.height
                        val iw = it.width.toFloat(); val ih = it.height.toFloat()
                        val gerade = minOf(w / iw, h / ih)
                        val quer = minOf(h / iw, w / ih)
                        val anteil = kotlin.math.abs(lage()) / 90f
                        val k = 1f + (quer / gerade - 1f) * anteil
                        rotationZ = lage()
                        scaleX = zoom.value * k; scaleY = zoom.value * k
                        translationX = versatz.value.x; translationY = versatz.value.y
                    },
                    contentScale = ContentScale.Fit,
                )
            }
        }
    }
}

/** Zählt neu gerechnete Fotos („Tiefe anpassen“), damit die Ansicht sie neu lädt. */
private object NeuGeladen {
    var stand by mutableStateOf(0)
}
