package io.github.veritasx1.licam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.veritasx1.licam.camera.Kamera
import io.github.veritasx1.licam.data.Einstellungen
import io.github.veritasx1.licam.ui.AnsichtSchirm
import io.github.veritasx1.licam.ui.AusloeserSignal
import io.github.veritasx1.licam.ui.EinstellungenSchirm
import io.github.veritasx1.licam.ui.KameraSchirm

/** Ein Fenster, drei Bildschirme: Kamera, Einstellungen, Ansicht der Aufnahmen. */
class MainActivity : ComponentActivity() {
    private enum class Schirm { KAMERA, EINSTELLUNGEN, ANSICHT }

    private lateinit var einstellungen: Einstellungen
    private var kamera by mutableStateOf<Kamera?>(null)
    private val ausloeser = AusloeserSignal()
    private var schirm by mutableStateOf(Schirm.KAMERA)
    private var erlaubt by mutableStateOf(false)
    private var abgelehnt by mutableStateOf(false)

    private val rechte = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ergebnis ->
        erlaubt = ergebnis[Manifest.permission.CAMERA] == true || darf(Manifest.permission.CAMERA)
        abgelehnt = !erlaubt
        if (erlaubt) kameraStarten()
    }

    private val ortRecht = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ergebnis ->
        // Ohne Erlaubnis bleibt die Ortsangabe aus
        if (ergebnis.values.none { it }) einstellungen.ortsangabe = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Höchste Bildwiederholrate wie am iPhone (ProMotion): die 30-fps-Sucheroberfläche zog das Display sonst auf 60 Hz
        // (Michelle 0.8.21), Bedienung und Glas sollen mit 120 Hz laufen
        android.util.Log.i("LiCam-Neu", "Anzeige: display ${display?.mode?.refreshRate} Hz")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) display?.let { d ->
            val jetzt = d.mode
            d.supportedModes
                .filter { it.physicalWidth == jetzt.physicalWidth && it.physicalHeight == jetzt.physicalHeight }
                .maxByOrNull { it.refreshRate }
                ?.let { m ->
                    hoechsterModus = m
                    window.attributes = window.attributes.apply { preferredDisplayModeId = m.modeId }
                    bildrateFestlegen()
                    android.util.Log.i("LiCam-Neu", "Anzeige: jetzt ${jetzt.refreshRate} Hz (Modus ${jetzt.modeId}), gewünscht ${m.refreshRate} Hz (Modus ${m.modeId}), " +
                        "Modi ${d.supportedModes.joinToString { "${it.modeId}:${it.physicalWidth}×${it.physicalHeight}@${it.refreshRate}" }}")
                }
        }
        // Ab Android 15 wählt das System die Bildrate nach der Kategorie der Views; die 30-fps-Sucheroberfläche zog sonst
        // auf 60 Hz (Michelle 0.8.26, obwohl der Fenstermodus 120 Hz wünscht)
        // (Bildratenkategorie HIGH am ganzen Fenster nahm 0.8.28 zurück: Ruhe 15 → 57 % ruckelnd; nur noch am Sucher)
        einstellungen = Einstellungen(this)
        erlaubt = darf(Manifest.permission.CAMERA)
        setContent {
            // erstes Bild billig: nur das Startbild, die Kameraoberfläche ein Bild später (Mitschnitt Kaltstart 0.8.52: das
            // erste Bild kostete 166 ms, so lange stand das schwarze Startfenster des Systems)
            var ersteBild by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
            androidx.compose.runtime.LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; ersteBild = false }
            if (ersteBild) return@setContent
            val k = kamera
            when {
                !erlaubt -> Erlaubnis()
                k == null -> Unit
                schirm == Schirm.EINSTELLUNGEN -> {
                    BackHandler { schirm = Schirm.KAMERA }
                    EinstellungenSchirm(
                        einstellungen,
                        zurueck = { schirm = Schirm.KAMERA },
                        ortErlauben = {
                            ortRecht.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        },
                        neuBinden = { k.neuBinden() },
                    )
                }
                schirm == Schirm.ANSICHT -> {
                    BackHandler { schirm = Schirm.KAMERA }
                    AnsichtSchirm(zurueck = { schirm = Schirm.KAMERA }, geaendert = { k.ladeLetzte() })
                }
                else -> KameraSchirm(
                    k,
                    einstellungen,
                    zuEinstellungen = { schirm = Schirm.EINSTELLUNGEN },
                    zurAnsicht = { schirm = Schirm.ANSICHT },
                    ausloeser = ausloeser,
                )
            }
        }
        // Sucher als eigene View UNTER der (durchsichtigen) Compose-Oberfläche (e0ea79a3, Michelle 0.8.31: in der
        // AndroidView wurde seine Halterung weiter 16-mal/s ungültig und zog alles mit). Compose meldet nur den Rahmen.
        findViewById<android.view.ViewGroup>(android.R.id.content).apply {
            // bis der erste Strom läuft, scheint das gesicherte Startbild als Fenstergrund durch (kein Schwarz beim Start)
            if (!startbildAlsGrund()) setBackgroundColor(android.graphics.Color.BLACK)
            addView(sucherHalter, 0, android.widget.FrameLayout.LayoutParams(0, 0))
        }
        sucherHalter.visibility = android.view.View.GONE
        if (erlaubt) kameraStarten() else rechte.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private var hoechsterModus: android.view.Display.Mode? = null

    /**
     * Renderrate nicht unter der Höchstrate: Michelle sah in DisplayModeDirector bei offener LiCam die App-Stimme
     * „RENDER_FRAME_RATE_RANGE 60 … 60“ neben dem 120-Hz-Grundmodus. Die Fensterfelder dafür sind nicht öffentlich;
     * ab Android 15 begrenzt die Stromspar-Abstimmung Fenster mit „normaler“ Kategorie auf 60 Hz – für die Kamera aus,
     * dazu Anheben bei Berührung. Auch nach onResume.
     */
    private fun bildrateFestlegen() {
        if (android.os.Build.VERSION.SDK_INT < 35) return
        runCatching {
            window.setFrameRatePowerSavingsBalanced(false)
            window.setFrameRateBoostOnTouchEnabled(true)
            android.util.Log.i("LiCam-Neu", "Fenster: Bildraten-Stromsparen aus, Anheben bei Berührung an (Modus ${hoechsterModus?.refreshRate} Hz)")
        }.onFailure { android.util.Log.w("LiCam-Neu", "Fenster-Bildrate", it) }
    }

    /**
     * App-Start ohne Schwarz (09f7ef20): das zuletzt gesicherte, winzige Sucherbild auf das Bildschirmformat zugeschnitten
     * als Fenstergrund – so erscheint es schon vor dem ersten Compose-Bild, hochskaliert von selbst weich.
     */
    private fun startbildAlsGrund(): Boolean = runCatching {
        val b = android.graphics.BitmapFactory.decodeFile(java.io.File(cacheDir, "startbild.jpg").path) ?: return false
        val m = resources.displayMetrics
        val ziel = m.heightPixels.toFloat() / m.widthPixels
        val h = (b.width * ziel).toInt().coerceAtMost(b.height).coerceAtLeast(1)
        val zuschnitt = android.graphics.Bitmap.createBitmap(b, 0, ((b.height - h) / 2).coerceAtLeast(0), b.width, h)
        window.setBackgroundDrawable(android.graphics.drawable.BitmapDrawable(resources, zuschnitt).apply { isFilterBitmap = true })
        true
    }.getOrDefault(false)

    override fun onStart() {
        super.onStart()
        // Rückkehr aus dem Hintergrund: Übergang aus dem gesicherten Startbild, bis der Sucher wieder läuft
        if (kamera?.startLaeuft == false) kamera?.startUebergang()
    }

    private val sucherHalter by lazy { android.widget.FrameLayout(this) }
    private var sucherRahmen: android.graphics.Rect? = null

    /** Lage des Sucherrahmens im Fenster (von Compose); null = kein Sucher (Einstellungen, Ansicht). Nur bei Änderung. */
    private fun sucherSetzen(r: android.graphics.Rect?) {
        if (r == sucherRahmen) return
        sucherRahmen = r?.let { android.graphics.Rect(it) }
        if (r == null || r.width() <= 0 || r.height() <= 0) {
            sucherHalter.visibility = android.view.View.GONE
            return
        }
        sucherHalter.layoutParams = (sucherHalter.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
            width = r.width(); height = r.height(); leftMargin = r.left; topMargin = r.top
        }
        sucherHalter.visibility = android.view.View.VISIBLE
    }

    private fun kameraStarten() {
        if (kamera != null) return
        // Probe für zwei Kameras zugleich (K16/K17): statt CameraX zwei Camera2-Geräte, Ergebnis in LiCam-Doppel
        intent?.getStringExtra("kameraprobe")?.let { probe ->
            io.github.veritasx1.licam.camera.Doppelprobe.starten(this, probe.split("+").map { it.trim() }.filter { it.isNotEmpty() })
            return
        }
        io.github.veritasx1.licam.camera.Messschalter.lesen(intent)
        kamera = Kamera(this, this, einstellungen).also { k ->
            (k.vorschau.parent as? android.view.ViewGroup)?.removeView(k.vorschau)
            sucherHalter.addView(k.vorschau, android.widget.FrameLayout.LayoutParams(-1, -1))
            k.sucherLage = ::sucherSetzen
            k.ersterStrom = {
                findViewById<android.view.ViewGroup>(android.R.id.content).setBackgroundColor(android.graphics.Color.BLACK)
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
            }
            k.starten()
        }
    }

    override fun onResume() {
        super.onResume()
        // Kamera erst nach dem Layout binden, wenn die Sucherfläche neu angelegt ist – eine Sitzung statt zwei
        window.decorView.post { kamera?.fortsetzen() }
        bildrateFestlegen()
        // Vollbild wie die iOS-Kamera: Leisten nur auf Wisch
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.navigationBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (!erlaubt && darf(Manifest.permission.CAMERA)) {
            erlaubt = true
            kameraStarten()
        }
        kamera?.ladeLetzte()
    }

    override fun onPause() {
        // Startbild sichern, solange die Fläche des Suchers noch gültig ist – in onStop lieferte PreviewView.bitmap oft
        // nichts mehr, dann wurde nie ein Startbild gespeichert (Michelle: Kaltstart zeigte nur Schwarz)
        kamera?.startbildSichern()
        super.onPause()
    }

    override fun onStop() {
        kamera?.beenden()
        super.onStop()
    }

    override fun onDestroy() {
        kamera?.schliessen()
        super.onDestroy()
    }

    // ---------- Lautstärketasten als Auslöser (H-Grund, H-Video, H-Serie) ----------
    private var tasteGehalten = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (schirm != Schirm.KAMERA || kamera == null || !istLautstaerke(keyCode)) return super.onKeyDown(keyCode, event)
        if (event.repeatCount > 0 && !tasteGehalten && event.eventTime - event.downTime > HALTEN_MS) {
            tasteGehalten = true
            ausloeser.halten(keyCode == KeyEvent.KEYCODE_VOLUME_UP && einstellungen.lauterFuerSerie)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (schirm != Schirm.KAMERA || kamera == null || !istLautstaerke(keyCode)) return super.onKeyUp(keyCode, event)
        if (tasteGehalten) ausloeser.loslassen() else ausloeser.tippen()
        tasteGehalten = false
        return true
    }

    private fun istLautstaerke(code: Int) = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN

    private fun darf(recht: String) = ContextCompat.checkSelfPermission(this, recht) == PackageManager.PERMISSION_GRANTED

    @androidx.compose.runtime.Composable
    private fun Erlaubnis() {
        Column(
            Modifier.fillMaxSize().background(Color.Black).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(stringResource(R.string.permission_title), style = TextStyle(color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold))
            BasicText(
                stringResource(R.string.permission_text),
                style = TextStyle(color = Color(0xB3FFFFFF), fontSize = 16.sp, textAlign = TextAlign.Center),
            )
            BasicText(
                stringResource(if (abgelehnt) R.string.permission_settings else R.string.permission_button),
                Modifier
                    .background(Color(0xFF0088FF), RoundedCornerShape(50))
                    .clickable {
                        if (abgelehnt) {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                        } else {
                            rechte.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }
                    }
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                style = TextStyle(color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
            )
        }
    }

    companion object {
        private const val HALTEN_MS = 400L
    }
}
