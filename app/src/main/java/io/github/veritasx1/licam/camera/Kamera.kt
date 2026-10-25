package io.github.veritasx1.licam.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationManager
import android.media.MediaActionSound
import android.net.Uri
import android.util.Log
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import io.github.veritasx1.licam.data.Ablage
import io.github.veritasx1.licam.data.Blitz
import io.github.veritasx1.licam.data.Einstellungen
import io.github.veritasx1.licam.data.Format
import io.github.veritasx1.licam.data.Modus
import io.github.veritasx1.licam.data.VideoQualitaet
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Die Kamera hinter dem Sucher (CameraX). Hält ihren Zustand als Compose-State, damit die Oberfläche ihn direkt zeigt.
 * Im Fotomodus laufen Vorschau, Foto, Video (QuickTake ohne Neustart) und – wenn das Gerät vier gleichzeitige Ströme
 * schafft – die QR-Analyse; im Videomodus Vorschau, Video und Foto (Standbild während der Aufnahme, H-Video).
 */
class Kamera(private val context: Context, private val owner: LifecycleOwner, private val einstellungen: Einstellungen) {
    val vorschau = PreviewView(context).apply {
        scaleType = PreviewView.ScaleType.FILL_CENTER
        // SurfaceView (Michelle 0.8.20: mit TextureView zeichnete jedes Kamerabild die ganze Oberfläche neu, 14 % Ruckler
        // in Ruhe). Glas und Stil rechnet der GlasProzessor im Strom; ohne Glas-Effekt bleibt es bei der TextureView.
        implementationMode = if (Messschalter.glaseffekt) PreviewView.ImplementationMode.PERFORMANCE else PreviewView.ImplementationMode.COMPATIBLE
    }

    /** Meldet der Activity, wo der Sucher liegt (Fenster-Pixel); die PreviewView ist eine eigene View unter Compose. */
    var sucherLage: ((android.graphics.Rect?) -> Unit)? = null
    /** Unterkante des Sucherbilds im Fenster (px) – das Werkzeugblatt blendet dort weich über (e0ea79a3). */
    var sucherUnten = 0f

    /**
     * App-Start ohne schwarze Pause (Michelle: ≈ 0,3 s Schwarz, dann sprang das Bild herein; Olaf: „jedes laden … muss
     * irgendwie verschleiert werden“): bis der Sucher nach dem Start bzw. der Rückkehr Bilder liefert, zeigt die
     * Oberfläche das zuletzt gesicherte Sucherbild weichgezeichnet und blendet dann über.
     */
    /** Liquid Glass im Kamerastrom (e0ea79a3): Brechung und Unschärfe zeichnet die GPU mit jedem Sucherbild. */
    val glasProzessor = GlasProzessor()

    var startLaeuft by mutableStateOf(true)
        private set

    /**
     * Übergang über dem Sucher, gezeichnet von Compose (nicht im Kamerastrom: die SurfaceView zeigte die Puffer des
     * GL-Schritts erst, als der neue Strom lief – Michelle 0.8.50: 1 s kein neues Bild auf dem Bildschirm). [bild] ist
     * das letzte Sucherbild bzw. beim Start das gesicherte Startbild; [drehen] = Kartendrehung beim Kamerawechsel.
     */
    class Uebergang(val bild: androidx.compose.ui.graphics.ImageBitmap, val drehen: Boolean, val seit: Long)
    var uebergang by mutableStateOf<Uebergang?>(null)
        private set
    var uebergangAktiv by mutableStateOf(false)
        private set
    /** Wird gerufen, sobald nach dem Start der erste Strom läuft (MainActivity: Fenstergrund wieder schwarz). */
    var ersterStrom: (() -> Unit)? = null
    private val uebergangHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val uebergangSicherung = Runnable { uebergangAktiv = false }

    init {
        vorschau.previewStreamState.observe(owner) {
            if (it == PreviewView.StreamState.STREAMING) {
                if (startLaeuft) { startLaeuft = false; ersterStrom?.invoke() }
                // kurz warten, bis die Belichtung eingeschwungen ist (Michelle 0.8.47: das neue Bild kam zu hell)
                // ohne Glas-Effekt (kein GL-Schritt) ist STREAMING das Zeichen, sonst das erste gezeichnete Bild (s. u.)
                if (uebergangAktiv && !Messschalter.glaseffekt) uebergangHandler.postDelayed({ uebergangAktiv = false }, 150)
            }
        }
        // erstes tatsächlich gezeichnetes Bild des neuen Stroms: dann ausblenden (+ 120 ms Einschwingen der Belichtung)
        // 350 ms: PreviewView setzt Größe/Transformation der Fläche erst nach den ersten Bildern (Michelle 0.8.52: Sprung am Ende)
        glasProzessor.neuerStromBild = { uebergangHandler.post { if (uebergangAktiv) uebergangHandler.postDelayed({ uebergangAktiv = false }, 350) } }
        startUebergang()
    }

    private fun uebergangZeigen(bild: androidx.compose.ui.graphics.ImageBitmap, drehen: Boolean) {
        uebergang = Uebergang(bild, drehen, android.os.SystemClock.uptimeMillis())
        uebergangAktiv = true
        uebergangHandler.removeCallbacks(uebergangSicherung)
        uebergangHandler.postDelayed(uebergangSicherung, 3000)   // Sicherung, falls kein neuer Strom kommt
    }

    /** Start bzw. Rückkehr: das gesicherte Startbild als Übergang, bis der Sucher läuft. */
    fun startUebergang() {
        startLaeuft = true
        val bmp = runCatching { android.graphics.BitmapFactory.decodeFile(java.io.File(context.cacheDir, "startbild.jpg").path) }.getOrNull() ?: return
        uebergangZeigen(bmp.asImageBitmap(), drehen = false)
    }

    /** Letztes Sucherbild winzig im Cache sichern (beim Verlassen): hochskaliert ist es von selbst weich. */
    fun startbildSichern() {
        val b = runCatching { vorschau.bitmap }.getOrNull() ?: return
        rechenArbeiter.execute {
            runCatching {
                val k = Bitmap.createScaledBitmap(b, 64, (64f * b.height / b.width).roundToInt().coerceAtLeast(1), true)
                java.io.File(context.cacheDir, "startbild.jpg").outputStream().use { k.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            }
        }
    }

    private val glasEffekt = GlasEffekt(glasProzessor)
    /** Doppelaufnahme (K16): derselbe GL-Schritt auch für die Videoausgabe, damit das Bild im Bild mit aufgenommen wird. */
    private val doppelEffekt = GlasEffekt(glasProzessor, androidx.camera.core.CameraEffect.PREVIEW or androidx.camera.core.CameraEffect.VIDEO_CAPTURE)
    /** Frontkamera neben der Rückkamera (Michelles Probe: 0 + 1 laufen gleichzeitig). */
    var kannDoppelt by mutableStateOf(false)
        private set
    var doppelt: Boolean
        get() = doppeltZustand
        set(v) { if (v != doppeltZustand && !nimmtAuf) { doppeltZustand = v; einstellungen.setzeWahr("doppelt", v); binden() } }
    private var doppeltZustand by mutableStateOf(einstellungen.doppeltBehalten && einstellungen.wahr("doppelt", false))
    private val doppeltAktiv get() = doppeltZustand && modus == Modus.VIDEO && !front && frontId != null
    @Volatile private var frontId: String? = null

    /** Frontkamera über den CameraManager (ohne CameraX), einmal beim Start auf einem Hintergrundfaden. */
    private fun frontSuchen() = rechenArbeiter.execute {
        runCatching {
            val m = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
            val id = m.cameraIdList.firstOrNull { i ->
                val c = m.getCameraCharacteristics(i)
                c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT &&
                    android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA !in
                    (c.get(android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf())
            } ?: return@runCatching
            frontLage = m.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
            frontId = id
            haupt.execute { kannDoppelt = true; if (doppeltAktiv) binden() }
        }
    }
    private var frontLage = 270
    private var frontStrom: FrontStrom? = null

    var modus by mutableStateOf(einstellungen.let { if (it.modusBehalten) it.letzterModus else Modus.FOTO })
        private set
    var front by mutableStateOf(false)
        private set
    // Blitz und Format bleiben über einen Neustart (Olaf: „einstellungen sollen erhalten bleiben“)
    var blitz by mutableStateOf(runCatching { Blitz.valueOf((if (einstellungen.formatBehalten) einstellungen.text("blitz") else null) ?: "") }.getOrDefault(Blitz.AUTO))
        private set
    var format by mutableStateOf(runCatching { Format.valueOf((if (einstellungen.formatBehalten) einstellungen.text("format") else null) ?: "") }.getOrDefault(Format.VIER_DREI))
        private set
    var hatBlitz by mutableStateOf(false)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    var zoomMin by mutableFloatStateOf(1f)
        private set
    var zoomMax by mutableFloatStateOf(1f)
        private set
    var belichtung by mutableIntStateOf(if (einstellungen.belichtungBehalten) einstellungen.letzteBelichtung else 0)
        private set
    var belichtungMin by mutableIntStateOf(0)
        private set
    var belichtungMax by mutableIntStateOf(0)
        private set
    /** Schritt der Belichtungskorrektur in Blendenstufen (EV) je Index. */
    var belichtungSchritt by mutableFloatStateOf(0f)
        private set
    var gesperrt by mutableStateOf(false)
        private set
    var nimmtAuf by mutableStateOf(false)
        private set
    var pausiert by mutableStateOf(false)
        private set
    var dauerMs by mutableLongStateOf(0L)
        private set
    var qrText by mutableStateOf<String?>(null)
        private set
    var letzte by mutableStateOf<Bitmap?>(null)
        private set
    var serienZahl by mutableIntStateOf(0)
        private set
    /** Drehung des Geräts für Bilder und Symbole (Surface.ROTATION_*), die Oberfläche selbst bleibt hochkant. */
    var drehung by mutableIntStateOf(Surface.ROTATION_0)
        private set
    /** Blitzt kurz schwarz beim Auslösen (iOS-Rückmeldung). */
    var ausloeseZaehler by mutableIntStateOf(0)
        private set
    var fehler by mutableStateOf<String?>(null)
    /** Rückkamera mit eigenem Ultraweitwinkel (Android meldet es oft als getrennte Kamera, nicht als Zoom < 1). */
    var ultraweit by mutableStateOf(false)
        private set
    /** Brennweite des Ultraweitwinkels relativ zur Hauptkamera (z. B. 0,5), null = keins gefunden. */
    var ultraweitFaktor by mutableStateOf<Float?>(null)
        private set
    private var ultraweitSelektor: CameraSelector? = null
    // ---------- Makro (K13) ----------
    /** Nah dran (unter der Nahgrenze der Hauptkamera) läuft der Sucher über das Ultraweitwinkel mit 1×-Ausschnitt. */
    var makro by mutableStateOf(false)
        private set
    /** Motiv ist nah genug für Makro – dann zeigt sich die Blume (mit Makrosteuerung). */
    var makroNah by mutableStateOf(false)
        private set
    /**
     * Blume angetippt: kein automatischer Wechsel bis zum nächsten Öffnen der App (wie iOS); mit „Einstellungen
     * beibehalten › Makrosteuerung“ auch über einen Neustart (Olaf 25.10.: „man muss diese automatik abschalten können“).
     */
    var makroAus by mutableStateOf(einstellungen.makroBehalten && einstellungen.wahr("makro_aus", false))
        private set
    /** Nahgrenzen in Dioptrien (g84: Haupt 10 = 10 cm, Ultraweit 40 = 2,5 cm), 0 = unbekannt bzw. Fixfokus. */
    private var hauptNahgrenze = 0f
    private var weitNahgrenze = 0f
    @Volatile private var makroErlaubt = false
    @Volatile private var makroGebunden = false
    @Volatile private var makroSeit = 0L
    private var nahSeit = 0L
    private var fernSeit = 0L
    private var nahGemeldet: Boolean? = null
    /**
     * Fokuswert des Ultraweitwinkels kurz nach dem Wechsel (Motiv ≈ an der Nahgrenze der Hauptkamera). Seine Dioptrien
     * sind am g84 nur grob (APPROXIMATE; Michelle: bei 46 mm 6,7–7,5 statt ≈ 22 dpt), deshalb gilt zurück relativ dazu.
     */
    private var weitBezug = 0f
    private val weitProben = ArrayList<Float>()
    private var makroBilder = 0
    /** Liest den Fokusabstand aus jedem Sucherbild (Kamerafaden) und meldet nur Wechsel an die Oberfläche. */
    private val makroBeobachter = object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: android.hardware.camera2.CameraCaptureSession,
            request: android.hardware.camera2.CaptureRequest,
            result: android.hardware.camera2.TotalCaptureResult,
        ) {
            val fd = result.get(android.hardware.camera2.CaptureResult.LENS_FOCUS_DISTANCE) ?: return
            val jetzt = android.os.SystemClock.elapsedRealtime()
            // nach einem Wechsel erst die neue Kamera scharfstellen lassen
            // Pendelsperre 2 s nach jedem Wechsel (Michelle 0.8.69: an/aus alle 2,5 s bei 3 cm)
            if (!makroErlaubt || jetzt - makroSeit < 2000) { nahSeit = 0; fernSeit = 0; nahGemeldet = null; weitBezug = 0f; weitProben.clear(); return }
            if (makroGebunden && weitBezug == 0f) {
                // Bezug erst, wenn das Ultraweit scharfgestellt hat – vorher steht es noch bei ≈ 0 dpt (Michelle 0.8.69:
                // Bezug 0,3 statt ≈ 7); mindestens 3 dpt (gemeldet), sonst gilt 3
                val af = result.get(android.hardware.camera2.CaptureResult.CONTROL_AF_STATE)
                val scharf = af == android.hardware.camera2.CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                    af == android.hardware.camera2.CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
                if (!scharf && jetzt - makroSeit < 5000) return
                weitProben += fd
                if (weitProben.size < 8) return
                weitBezug = weitProben.sorted()[4].coerceAtLeast(3f)
                Log.i(TAG, "Makro: Bezug Ultraweit $weitBezug dpt (gemeldet, AF $af), zurück unter ${weitBezug * Messschalter.makroAus}")
            }
            if (makroGebunden && ++makroBilder % 30 == 0) Log.i(TAG, "Makro: Ultraweit-Fokus $fd dpt")
            // Hauptkamera: am Anschlag ihrer Nahgrenze = Motiv zu nah; Ultraweit: unter der Hälfte des Bezugs (≈ doppelter
            // Abstand, ≈ 20 cm) = zurück
            val nah = if (makroGebunden) fd > weitBezug * Messschalter.makroAus else fd >= hauptNahgrenze * Messschalter.makroEin
            if (nah) { fernSeit = 0; if (nahSeit == 0L) nahSeit = jetzt } else { nahSeit = 0; if (fernSeit == 0L) fernSeit = jetzt }
            val melden = when {
                nah && jetzt - nahSeit >= 500 -> true
                // zurück erst nach 1 s durchgehend unter der Schwelle
                !nah && jetzt - fernSeit >= 1000 -> false
                else -> return
            }
            if (melden == nahGemeldet) return
            nahGemeldet = melden
            Log.i(TAG, "Makro: ${if (melden) "nah" else "fern"}, Fokus $fd dpt (${if (makroGebunden) "Ultraweit" else "Haupt"})")
            haupt.execute { makroMelden(melden) }
        }
    }
    // ---------- HDR und Nachtmodus (K12) ----------
    /** HDR (ab Werk aus); seit HDR+ (f0faeb77) aus dem Bildpuffer, deshalb bindet ein Wechsel die Kamera neu. */
    var hdr: Boolean
        get() = hdrZustand
        set(v) { if (v != hdrZustand) { hdrZustand = v; einstellungen.setzeWahr("hdr", v); binden() } }
    private var hdrZustand by mutableStateOf(einstellungen.hdrBehalten && einstellungen.wahr("hdr", false))
    /** HDR+ läuft: Sucher und YUV-Puffer statt ImageCapture (die Reihe gibt es per Messschalter hdrreihe). */
    private val hdrPlusAktiv get() = hdrZustand && modus == Modus.FOTO && !Messschalter.hdrReihe && !mitVideo
    private val hdrPuffer = HdrPuffer(4)
    /** Nachtmodus automatisch bei wenig Licht (iOS: „schaltet sich automatisch ein“), abschaltbar per Mond. */
    var nachtAuto: Boolean
        get() = nachtAutoZustand
        set(v) { nachtAutoZustand = v; einstellungen.setzeWahr("nacht_auto", v) }
    private var nachtAutoZustand by mutableStateOf(!einstellungen.hdrBehalten || einstellungen.wahr("nacht_auto", true))
    /** Die Oberfläche misst die Helligkeit des Suchers und meldet, ob es dunkel ist. */
    var dunkel by mutableStateOf(false)
    val nachtAktiv get() = modus == Modus.FOTO && nachtAuto && dunkel && !front
    /** Mehrbild-Aufnahme läuft: Anzahl fertiger Bilder von [mehrbildGesamt], dann Verrechnen. */
    var mehrbildFertig by mutableIntStateOf(-1)
        private set
    var mehrbildGesamt by mutableIntStateOf(0)
    /** Tipps während einer laufenden Reihe; jede wird danach aufgenommen (f0faeb77). */
    private var vorgemerkt = 0
        private set
    /** Wie viele HDR-/Nachtbilder noch im Hintergrund verrechnet werden (drehender Bogen auf der Miniatur). */
    var rechnet by mutableIntStateOf(0)
        private set

    /** Fotografischer Stil (K11): bleibt wie am iPhone erhalten, auch über einen Neustart (Olaf 25.10.). */
    var stil: io.github.veritasx1.licam.data.Stil
        get() = stilZustand
        set(v) { stilZustand = v; einstellungen.setzeText("stil", v.name) }
    private var stilZustand by mutableStateOf(runCatching { io.github.veritasx1.licam.data.Stil.valueOf((if (einstellungen.stileBehalten) einstellungen.text("stil") else null) ?: "") }.getOrDefault(io.github.veritasx1.licam.data.Stil.STANDARD))
    var stilTon: Float
        get() = stilTonZustand
        set(v) { stilTonZustand = v; einstellungen.setzeZahl("stil_ton", v) }
    private var stilTonZustand by mutableFloatStateOf(if (einstellungen.stileBehalten) einstellungen.zahl("stil_ton", 0f) else 0f)
    var stilFarbe: Float
        get() = stilFarbeZustand
        set(v) { stilFarbeZustand = v; einstellungen.setzeZahl("stil_farbe", v) }
    private var stilFarbeZustand by mutableFloatStateOf(if (einstellungen.stileBehalten) einstellungen.zahl("stil_farbe", 0f) else 0f)
    var stilPalette: Float
        get() = stilPaletteZustand
        set(v) { stilPaletteZustand = v; einstellungen.setzeZahl("stil_palette", v) }
    private var stilPaletteZustand by mutableFloatStateOf(if (einstellungen.stileBehalten) einstellungen.zahl("stil_palette", 1f) else 1f)
    private var ultraweitGesucht = false

    /** K17: logische Rückkamera aus Haupt- und Weitwinkel (Kamera 3 am g84) mit den physischen Ids und der Geometrie. */
    private class PortraetKamera(val selektor: CameraSelector, val hauptId: String, val weitId: String, val geometrie: Portraet.Geometrie)
    private var portraetKamera: PortraetKamera? = null
    /** Weitwinkel als eigenes Gerät (Porträt), läuft nur im Porträt-Modus. */
    private var weitStrom: WeitStrom? = null
    /** Rückfall, wenn die logische Kamera mit Weitwinkelstrom keine Fotos liefert. */
    private var portraetOhneWeit = false
    /** Fokuspunkt als Anteil im Sucher (für die Schärfeebene des Porträts). */
    private var fokusAnteil = 0.5f to 0.5f
    /** Fokus selbst getippt (bis zum nächsten Moduswechsel) – sonst darf die Personenmaske den Fokus setzen. */
    private var fokusGetippt = false
    /** „Tiefe anpassen“ (0 … 1), ab Werk wie f/2,8 am iPhone. */
    var portraetStaerke by mutableFloatStateOf(0.6f)
    /** Zoom, mit dem die nächste Bindung beginnt (Wechsel zwischen Ultraweitwinkel und Hauptkamera). */
    private var zielZoom = 1f

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var foto: ImageCapture? = null
    private var video: VideoCapture<Recorder>? = null
    private var analyse: ImageAnalysis? = null
    private var aufnahme: Recording? = null
    private val arbeiter = Executors.newSingleThreadExecutor()
    /** Die QR-Analyse läuft für sich, damit Speichern und Vorschaubilder nicht hinter ihr warten. */
    private val analyseArbeiter = Executors.newSingleThreadExecutor()
    /** HDR-/Nachtbilder werden für sich verrechnet, normale Fotos warten nicht dahinter. */
    private val rechenArbeiter = Executors.newSingleThreadExecutor()
    private val haupt = ContextCompat.getMainExecutor(context)
    private val ton = MediaActionSound().apply { load(MediaActionSound.START_VIDEO_RECORDING) }
    private val klick = Ausloeserklick(context)
    private val qr = QrLeser { text -> haupt.execute { qrText = text } }

    private val lage = object : OrientationEventListener(context) {
        override fun onOrientationChanged(grad: Int) {
            if (grad == ORIENTATION_UNKNOWN) return
            val neu = when (grad) {
                in 45 until 135 -> Surface.ROTATION_270
                in 135 until 225 -> Surface.ROTATION_180
                in 225 until 315 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
            if (neu != drehung) {
                drehung = neu
                foto?.targetRotation = neu
                video?.targetRotation = neu
                // Messung 785cf80c (Michelle am g84): kommt die Lage an, und erreicht sie ImageCapture?
                Log.i("LiCam-Lage", "Lage $grad° → Drehung $neu, ImageCapture ${foto?.targetRotation}")
            }
        }
    }

    fun starten() {
        frontSuchen()
        lage.enable()
        ProcessCameraProvider.getInstance(context).also { future ->
            future.addListener({
                provider = future.get()
                binden()
            }, haupt)
        }
        ladeLetzte()
    }

    fun beenden() {
        lage.disable()
        aufnahme?.stop()
        // selbst abbinden: sonst startete CameraX in onStart mit der alten, zerstörten Sucherfläche und baute die Sitzung
        // kurz darauf ein zweites Mal auf (Michelles Mitschnitt: 0,13 s + 1,95 s, 2 s Schwarz bei der Rückkehr)
        runCatching { provider?.unbindAll() }
        camera = null
        abgebunden = true
    }

    private var abgebunden = false

    /** Nach der Rückkehr: einmal binden, wenn die Oberfläche steht (MainActivity.onResume → nach dem nächsten Layout). */
    fun fortsetzen() {
        if (!abgebunden) return
        abgebunden = false
        // Blume aus gilt bis zum Verlassen der Kamera (iOS)
        if (!einstellungen.makroBehalten) makroAus = false
        lage.enable()
        binden()
    }

    fun schliessen() {
        arbeiter.shutdown()
        analyseArbeiter.shutdown()
        rechenArbeiter.shutdown()
        ton.release()
        klick.freigeben()
    }

    /** Höchste Bildrate für die Zeitlupe (0 = das Gerät kann keine ≥ 60 Bilder/s, Modus fehlt dann im Rad). */
    var zeitlupeFps by mutableIntStateOf(0)
        private set
    /** Kann die Kamera Video mit 60 Bildern je Sekunde (eine Bildrate 60 in ihrer Liste, d71a4216)? */
    var kann60 by mutableStateOf(false)
        private set

    /** Die Bildrate des Videos jetzt: 60, wenn gewählt, möglich und nicht 4K (das g84 hat 4K nur mit 30). */
    val videoFps: Int get() = if (einstellungen.video60 && kann60 && einstellungen.videoQualitaet != VideoQualitaet.UHD) 60 else 30
    /** Zeitlupe oder Zeitraffer wird nach der Aufnahme umgerechnet. */
    var verarbeitet by mutableStateOf(false)
        private set

    /** Modi, die dieses Gerät kann, in Rad-Reihenfolge. */
    fun modi(): List<Modus> = Modus.entries.filter {
        (it != Modus.ZEITLUPE || zeitlupeFps >= 60) && (it != Modus.PORTRAET || (portraetKamera != null && !front))
    }

    /** Ein Schritt im Modusrad: −1 = nach links (Richtung Zeitraffer), +1 = nach rechts (Richtung Foto). */
    fun modusSchritt(schritt: Int) {
        val liste = modi()
        val i = liste.indexOf(modus)
        liste.getOrNull(i + schritt)?.let { setzeModus(it) }
    }

    fun setzeModus(neu: Modus) {
        if (neu == modus || nimmtAuf) return
        modus = neu
        einstellungen.letzterModus = neu
        fokusAnteil = 0.5f to 0.5f; fokusGetippt = false
        qrText = null
        // Makro gibt es nur in Foto und Video (iOS); sonst zurück auf die Hauptkamera bei 1×
        if (makro && neu != Modus.FOTO && neu != Modus.VIDEO) { makro = false; ultraweit = false; zielZoom = 1f }
        spotBeenden(zuruecksetzen = true)
        // Neubinden nicht im Wisch: der Modus wechselt sofort und die Kapsel federt, gebunden wird danach (Michelles
        // Mitschnitt 0.8.39: ein Moduswechsel blockierte den UI-Faden 473 ms im Touch-Handler); schnelles Weiterwischen
        // ergibt eine Bindung
        bindAufschub?.let { aufschubHandler.removeCallbacks(it) }
        // 450 ms: erst wenn die Feder der Kapsel ausgelaufen ist (Michelle 0.8.43: Pille hinkte, Band ruckte)
        bindAufschub = Runnable { bindAufschub = null; binden() }.also { aufschubHandler.postDelayed(it, 450) }
    }

    private val aufschubHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var bindAufschub: Runnable? = null
    private var abschnittOffen = false

    /** Trace-Abschnitt „LiCam:…“ (sichtbar im Perfetto-Mitschnitt); schließt den vorigen. */
    private fun abschnitt(name: String?) {
        if (abschnittOffen) android.os.Trace.endSection()
        abschnittOffen = name != null
        if (name != null) android.os.Trace.beginSection("LiCam:$name")
    }

    private var wechselLaeuft = false

    fun wechseln() {
        if (nimmtAuf) return
        wechselLaeuft = true
        front = !front
        ultraweit = false
        makro = false
        zielZoom = 1f
        binden()
    }

    private fun makroMelden(nah: Boolean) {
        makroNah = nah
        if (nah && !makro && !makroAus && makroErlaubt && !nimmtAuf) makroWechsel(true)
        else if (!nah && makro && !nimmtAuf) makroWechsel(false)
    }

    /** Blume: Makro aus (zurück auf die Hauptkamera) bzw. wieder an. */
    fun makroUmschalten() {
        if (nimmtAuf) return
        makroAus = !makroAus
        einstellungen.setzeWahr("makro_aus", makroAus)
        if (makroAus && makro) makroWechsel(false)
        else if (!makroAus && makroNah && !makro && makroErlaubt) makroWechsel(true)
    }

    /** Kamera tauschen, Bildausschnitt bleibt (Ultraweit 0,5 → Zoom 2 dort = 1× der Hauptkamera). */
    private fun makroWechsel(an: Boolean) {
        val uw = ultraweitFaktor ?: return
        val wirksam = if (ultraweit) uw * zoom else zoom
        makro = an
        ultraweit = an
        zielZoom = if (an) wirksam / uw else wirksam
        makroSeit = android.os.SystemClock.elapsedRealtime()
        binden()
    }

    /** Zoomstufe antippen: die Stufe des eigenen Ultraweitwinkels wechselt die Kamera, alle anderen zoomen. */
    fun waehleStufe(stufe: Float) {
        // Makro zeigt schon 1×; jede andere Stufe verlässt Makro
        if (makro && kotlin.math.abs(stufe - 1f) < 0.01f) return
        makro = false
        val uw = ultraweitFaktor
        if (uw != null && zoomMin >= 0.95f && kotlin.math.abs(stufe - uw) < 0.01f) {
            if (!ultraweit && !nimmtAuf) {
                ultraweit = true
                zielZoom = 1f
                binden()
            }
            return
        }
        if (ultraweit && !nimmtAuf) {
            ultraweit = false
            zielZoom = stufe
            binden()
            return
        }
        setzeZoom(stufe)
    }

    fun setzeBlitz(neu: Blitz) {
        blitz = neu
        einstellungen.setzeText("blitz", neu.name)
        foto?.flashMode = blitzModus()
        // Video: „Blitz“ ist Dauerlicht (wie iOS im Videomodus)
        camera?.cameraControl?.enableTorch(modus.video && neu == Blitz.EIN)
    }

    fun naechsterBlitz() = setzeBlitz(
        when (blitz) {
            Blitz.AUTO -> Blitz.EIN
            Blitz.EIN -> Blitz.AUS
            Blitz.AUS -> Blitz.AUTO
        },
    )

    fun setzeFormat(neu: Format) {
        if (neu == format) return
        format = neu
        einstellungen.setzeText("format", neu.name)
        binden()
    }

    fun setzeZoom(wert: Float) {
        val z = wert.coerceIn(zoomMin, zoomMax)
        zoom = z
        makroPruefen()
        camera?.cameraControl?.setZoomRatio(z)
    }

    fun setzeBelichtung(index: Int) {
        val i = index.coerceIn(belichtungMin, belichtungMax)
        if (i == belichtung) return
        belichtung = i
        einstellungen.letzteBelichtung = i
        belichtungAnwenden()
    }

    // ---------- Belichtung beim Antippen, fortlaufend (dff314f9) ----------
    /** Ausgleich aus der Punktmessung (Stufen), kommt zur Belichtung des Nutzers (Sonne) hinzu. */
    private var spotAusgleich = 0
    /** HDR+: der Puffer liegt so viele Stufen unter der Belichtung. */
    private var hdrMinusJetzt = 0
    private var spotAktiv = false
    private val spotHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Belichtungskorrektur = Nutzer (Sonne) + Punktausgleich − HDR-Unterbelichtung. */
    private fun belichtungAnwenden() {
        val cam = camera ?: return
        if (!cam.cameraInfo.exposureState.isExposureCompensationSupported) return
        cam.cameraControl.setExposureCompensationIndex((belichtung + spotAusgleich - hdrMinusJetzt).coerceIn(belichtungMin, belichtungMax))
    }

    /**
     * Wie am iPhone: nach dem Tipp gleicht die Kamera fortlaufend weich an, damit die angetippte Stelle mittelhell bleibt
     * (Olaf: „beim tippen wird die helligkeit nicht angepasst (wir brauchen hier kontinuierlichen angleich, wie bei
     * apple“). Gemessen wird im GL-Schritt um den Punkt; je 250 ms höchstens zwei Stufen, Totzone 0,3 Blenden.
     */
    private val spotSchritt = object : Runnable {
        override fun run() {
            if (!spotAktiv) return
            val l = glasProzessor.spotHelligkeit
            val schritt = belichtungSchritt.takeIf { it > 0f }
            if (l > 0.01f && schritt != null) {
                // Anzeige ist gammakodiert: 2,2 · log2(Ziel/Ist) Blenden bis Mittelgrau (0,46)
                val blenden = (2.2f * (kotlin.math.ln(0.46f / l) / kotlin.math.ln(2f))).coerceIn(-3f, 3f)
                if (kotlin.math.abs(blenden) > 0.3f) {
                    val stufen = (blenden / schritt * 0.5f).roundToInt().coerceIn(-2, 2).let { if (it == 0) kotlin.math.sign(blenden).toInt() else it }
                    val neu = (spotAusgleich + stufen).coerceIn(belichtungMin - belichtung, belichtungMax - belichtung)
                    if (neu != spotAusgleich) { spotAusgleich = neu; belichtungAnwenden() }
                }
            }
            spotHandler.postDelayed(this, 250)
        }
    }

    private fun spotStarten(x: Float, y: Float) {
        glasProzessor.messPunkt = floatArrayOf(x, y, 40f * context.resources.displayMetrics.density)
        spotAktiv = true
        spotHandler.removeCallbacks(spotSchritt)
        spotHandler.postDelayed(spotSchritt, 150)
    }

    private fun spotBeenden(zuruecksetzen: Boolean) {
        spotAktiv = false
        spotHandler.removeCallbacks(spotSchritt)
        glasProzessor.messPunkt = null
        if (zuruecksetzen && spotAusgleich != 0) { spotAusgleich = 0; belichtungAnwenden() }
    }

    /** AE-Sperre (Gedrückthalten) über Camera2: Belichtung bleibt stehen, bis die Sperre gelöst wird. */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun aeSperre(an: Boolean) {
        val cam = camera ?: return
        runCatching {
            androidx.camera.camera2.interop.Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(
                androidx.camera.camera2.interop.CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(android.hardware.camera2.CaptureRequest.CONTROL_AE_LOCK, an)
                    .build(),
            )
        }.onFailure { Log.w(TAG, "AE-Sperre", it) }
    }

    /** Tippen = Fokus und Belichtung auf diese Stelle; [sperren] (gedrückt halten) = AE/AF-Sperre. */
    fun fokus(x: Float, y: Float, sperren: Boolean) {
        val cam = camera ?: return
        val punkt = vorschau.meteringPointFactory.createPoint(x, y)
        if (vorschau.width > 0 && vorschau.height > 0) { fokusAnteil = (x / vorschau.width).coerceIn(0f, 1f) to (y / vorschau.height).coerceIn(0f, 1f); fokusGetippt = true }
        val aktion = FocusMeteringAction.Builder(punkt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .apply { if (sperren) disableAutoCancel() }
            .build()
        gesperrt = sperren
        cam.cameraControl.startFocusAndMetering(aktion)
        // fortlaufender Angleich auf die Stelle; Gedrückthalten = AE/AF-Sperre, die Belichtung bleibt stehen
        if (sperren) { spotBeenden(zuruecksetzen = false); aeSperre(true) } else { aeSperre(false); spotStarten(x, y) }
    }

    fun sperreLoesen() {
        if (!gesperrt) return
        gesperrt = false
        aeSperre(false)
        camera?.cameraControl?.cancelFocusAndMetering()
    }

    /** Foto mit Auslöser, Lautstärketaste oder Timer. */
    fun foto(fertig: (Uri?) -> Unit = {}) {
        Log.i(TEMPO, "Auslöser: $modus, Foto ${foto != null}, Reihe $mehrbildFertig, Porträt ${portraetKamera != null}")
        if (hdrPlusAktiv && mehrbildFertig < 0) { hdrPlusFoto(); return }
        val capture = foto ?: return
        if (modus == Modus.PORTRAET && portraetKamera != null && mehrbildFertig < 0) { portraetFoto(capture); return }
        // f0faeb77 (Michelle: „3 Tipps → 2 Fotos“): läuft noch eine Reihe, wird der Tipp vorgemerkt statt verworfen
        if (mehrbildFertig >= 0) { vorgemerkt++; return }
        if (modus == Modus.FOTO && (nachtAktiv || hdr)) {
            mehrbild(capture, nacht = nachtAktiv)
            return
        }
        rueckmeldung()
        // Miniatur sofort aus dem Sucherbild, die Datei braucht länger (Michelle 0.1.0: ≈ 3 s)
        vorschau.bitmap?.let { b ->
            val kante = 192
            val s = kante.toFloat() / minOf(b.width, b.height)
            letzte = Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        }
        Log.i("LiCam-Lage", "Foto: Drehung $drehung, ImageCapture ${capture.targetRotation}")
        val tFoto = android.os.SystemClock.elapsedRealtime()
        capture.takePicture(ausgabe(), arbeiter, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                val tGesichert = android.os.SystemClock.elapsedRealtime()
                gestalten(output.savedUri)
                Log.i(TEMPO, "Foto: gesichert nach ${tGesichert - tFoto} ms, Stil ${android.os.SystemClock.elapsedRealtime() - tGesichert} ms")
                output.savedUri?.let { uri -> runCatching {
                    context.contentResolver.openInputStream(uri)?.use { s ->
                        val e = androidx.exifinterface.media.ExifInterface(s)
                        Log.i("LiCam-Lage", "gespeichert: ${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_WIDTH)}×" +
                            "${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_LENGTH)}, EXIF-Orientation " +
                            "${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION)}")
                    }
                } }
                ladeLetzte()
                haupt.execute { fertig(output.savedUri) }
            }

            override fun onError(e: ImageCaptureException) {
                Log.w(TAG, "Foto nicht gesichert", e)
                haupt.execute { fehler = e.message; fertig(null) }
            }
        })
    }

    /**
     * Mehrere Bilder in den Speicher (K12): HDR −2/0/+2 EV, Nacht vier gleiche. Danach auf dem Arbeitsfaden
     * zusammenführen (Mehrbild) und als JPEG mit Drehung, Ort und Stil sichern.
     */
    private fun mehrbild(capture: ImageCapture, nacht: Boolean) {
        val schritt = belichtungSchritt.takeIf { it > 0f } ?: return foto0(capture)
        val zweiEv = (2f / schritt).roundToInt()
        // f0faeb77: zuerst das normal belichtete Bild ohne Umstellen (der Augenblick des Tipps), dann −2 und +2 EV.
        // Verrechnet wird in der Reihenfolge −2/0/+2 (Mehrbild richtet auf das mittlere aus).
        val einEv = (1f / schritt).roundToInt()
        val reihe: List<Int?> = when {
            nacht -> List(4) { null }
            Messschalter.hdrReihe -> listOf(null, -zweiEv, zweiEv).map { e -> e?.let { (belichtung + it).coerceIn(belichtungMin, belichtungMax) } }
            // ab Werk ein Bild bei −1 EV, Rest rechnerisch (Mehrbild.hdrAusEinem)
            else -> listOf((belichtung - einEv).coerceIn(belichtungMin, belichtungMax))
        }
        val vorher = belichtung
        // Ohne Blitz: mit „Automatisch“ lief vor jeder Einzelaufnahme die Vorblitz-Messung (AE-Precapture)
        val blitzVorher = capture.flashMode
        if (!nacht) capture.flashMode = ImageCapture.FLASH_MODE_OFF
        val t0 = android.os.SystemClock.elapsedRealtime()
        val bilder = ArrayList<ByteArray>()
        var drehungBild = 0
        var zuschnitt: android.graphics.RectF? = null   // Anteil des Bilds im eingestellten Format (16:9 …)
        val ausgeloest = System.currentTimeMillis()   // 3579c4a5: Name und Datum vom Auslösen, nicht vom Speichern
        mehrbildGesamt = reihe.size
        mehrbildFertig = 0
        rueckmeldung()
        // Miniatur sofort aus dem Sucher; das fertige Bild ersetzt sie nach dem Verrechnen
        vorschau.bitmap?.let { b ->
            val s = 192f / minOf(b.width, b.height)
            letzte = Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        }
        fun weiter(i: Int) {
            if (i >= reihe.size) {
                camera?.cameraControl?.setExposureCompensationIndex(vorher)
                capture.flashMode = blitzVorher
                Log.i(TEMPO, "Reihe ${reihe.size} Bilder in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                // Aufnahme fertig: gleich weiter fotografieren, verrechnet wird im Hintergrund (Michelle 0.6.0)
                mehrbildFertig = -1
                rechnet++
                val geordnet = if (!nacht && bilder.size == 3) listOf(bilder[1], bilder[0], bilder[2]) else bilder
                mehrbildGesamt = 0
                verrechnen(geordnet, nacht, drehungBild, ausgeloest, zuschnitt)
                if (vorgemerkt > 0) { vorgemerkt--; haupt.execute { foto() } }
                return
            }
            val ev = reihe[i]
            val aufnehmen = {
                val tBild = android.os.SystemClock.elapsedRealtime()
                capture.takePicture(arbeiter, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: androidx.camera.core.ImageProxy) {
                        Log.i(TEMPO, "Mehrbild $i (EV ${ev ?: "±0"}): ${android.os.SystemClock.elapsedRealtime() - tBild} ms, ${image.width}×${image.height}")
                        val puffer = image.planes[0].buffer
                        bilder += ByteArray(puffer.remaining()).also { puffer.get(it) }
                        drehungBild = image.imageInfo.rotationDegrees
                        // Der Speicherweg liefert das volle 4:3-Sensorbild, das Format steht nur im cropRect (Michelle 0.8.17)
                        val c = image.cropRect
                        if (c.width() < image.width || c.height() < image.height) zuschnitt = android.graphics.RectF(
                            c.left / image.width.toFloat(), c.top / image.height.toFloat(),
                            c.right / image.width.toFloat(), c.bottom / image.height.toFloat(),
                        )
                        Log.i("LiCam-Lage", "Mehrbild $i: rotationDegrees $drehungBild, Drehung $drehung")
                        image.close()
                        haupt.execute { mehrbildFertig = i + 1; weiter(i + 1) }
                    }

                    override fun onError(e: ImageCaptureException) {
                        Log.w(TAG, "Mehrbild: Aufnahme $i", e)
                        haupt.execute { weiter(i + 1) }
                    }
                })
            }
            if (ev != null) {
                // Belichtung umstellen; aufnehmen, sobald die Kamera sie übernommen hat (höchstens 350 ms wie bisher)
                val zukunft = camera?.cameraControl?.setExposureCompensationIndex(ev)
                var los = false
                val einmal = Runnable { if (!los) { los = true; aufnehmen() } }
                zukunft?.addListener(einmal, haupt)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(einmal, 350)
            } else {
                aufnehmen()
            }
        }
        weiter(0)
    }

    private fun foto0(capture: ImageCapture) {
        capture.takePicture(ausgabe(), arbeiter, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) { gestalten(output.savedUri); ladeLetzte() }
            override fun onError(e: ImageCaptureException) = Unit
        })
    }

    private fun verrechnen(bilder: List<ByteArray>, nacht: Boolean, drehungBild: Int, ausgeloest: Long, zuschnitt: android.graphics.RectF?) {
        rechenArbeiter.execute {
            val tRechnen = android.os.SystemClock.elapsedRealtime()
            val bild = runCatching {
                when {
                    nacht -> Mehrbild.nacht(bilder)
                    bilder.size == 1 -> Mehrbild.hdrAusEinem(bilder[0])
                    else -> Mehrbild.hdr(bilder)
                }
            }
                .onFailure { Log.w(TAG, "Mehrbild nicht verrechnet", it) }.getOrNull()
                ?.let { b -> zuschneiden(b, zuschnitt) }
            // Notfalls das mittlere Bild unverändert sichern – nie eine Aufnahme verlieren
            val jpeg = bild?.let { b -> java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 95, it); b.recycle() }.toByteArray() }
                ?: bilder.getOrNull(bilder.size / 2)
            val tKodiert = android.os.SystemClock.elapsedRealtime()
            // 3579c4a5: Aufnahmedatum, Hersteller, Belichtung … aus dem mittleren Einzelbild
            if (jpeg != null) sichern(jpeg, bilder.getOrNull(bilder.size / 2) ?: jpeg, drehungBild, ausgeloest)
            Log.i(TEMPO, "Mischen+Kodieren ${tKodiert - tRechnen} ms, Sichern ${android.os.SystemClock.elapsedRealtime() - tKodiert} ms")
            Log.i(TEMPO, "Verrechnet und gesichert in ${android.os.SystemClock.elapsedRealtime() - tRechnen} ms")
            ladeLetzte()
            haupt.execute { rechnet = (rechnet - 1).coerceAtLeast(0) }
        }
    }

    /** Auf das eingestellte Format zuschneiden (Anteile von [z]), wie es takePicture in eine Datei täte. */
    private fun zuschneiden(b: Bitmap, z: android.graphics.RectF?): Bitmap {
        if (z == null) return b
        val x = (z.left * b.width).roundToInt().coerceIn(0, b.width - 1)
        val y = (z.top * b.height).roundToInt().coerceIn(0, b.height - 1)
        val w = (z.width() * b.width).roundToInt().coerceIn(1, b.width - x)
        val h = (z.height() * b.height).roundToInt().coerceIn(1, b.height - y)
        if (w == b.width && h == b.height) return b
        return Bitmap.createBitmap(b, x, y, w, h).also { if (it !== b) b.recycle() }
    }

    private var serieLaeuft = false

    /** Serienbild: so schnell das Gerät kann, solange gehalten (H-Serie: Auslöser zur Miniatur ziehen). */
    fun serieStart() {
        if (serieLaeuft) return
        serieLaeuft = true
        serienZahl = 0
        einzelnesSerienbild()
    }

    private fun einzelnesSerienbild() {
        val capture = foto ?: return
        if (!serieLaeuft) return
        rueckmeldung(ton = serienZahl % 3 == 0)
        capture.takePicture(ausgabe(), arbeiter, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                gestalten(output.savedUri)
                haupt.execute {
                    serienZahl++
                    if (serieLaeuft && serienZahl < SERIE_MAX) einzelnesSerienbild() else serieStopp()
                }
            }

            override fun onError(e: ImageCaptureException) {
                haupt.execute { serieStopp() }
            }
        })
    }

    fun serieStopp() {
        if (!serieLaeuft) return
        serieLaeuft = false
        ladeLetzte()
    }

    @Volatile private var zeitraffer: ZeitrafferAufnahme? = null

    // ---------- Panorama (K10) ----------
    @Volatile var pano: PanoAufnahme? = null
        private set
    var panoRechts by mutableStateOf(true)
    private var panoKamera: Camera? = null

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    fun panoStart() {
        if (pano != null || verarbeitet) return
        val cam = panoKamera ?: return
        // Brennweite in Pixeln der langen Seite des Analysebilds: Brennweite / Sensorbreite × Bildbreite
        val breitePx = analyse?.resolutionInfo?.resolution?.width ?: 1920
        val fPx = runCatching {
            val c = androidx.camera.camera2.interop.Camera2CameraInfo.from(cam.cameraInfo)
            val f = c.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!!.min()
            val sensor = c.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)!!
            f / sensor.width * breitePx
        }.getOrDefault(breitePx * 0.8f)
        pano = PanoAufnahme(context, fPx, panoRechts).also { it.starten() }
        nimmtAuf = true
        rueckmeldung()
    }

    fun panoStopp() {
        val p = pano ?: return
        nimmtAuf = false
        verarbeitet = true
        analyseArbeiter.execute {
            pano = null
            val bild = runCatching { p.beenden() }.getOrNull()
            if (bild != null) {
                val resolver = context.contentResolver
                resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Ablage.fotoWerte())?.let { uri ->
                    resolver.openOutputStream(uri)?.use { bild.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                }
                bild.recycle()
            } else {
                haupt.execute { fehler = context.getString(io.github.veritasx1.licam.R.string.pano_too_short) }
            }
            ladeLetzte()
            haupt.execute { verarbeitet = false }
        }
    }

    private fun zeitrafferStart() {
        val datei = java.io.File(context.cacheDir, "zeitraffer_${System.currentTimeMillis()}.mp4")
        zeitraffer = ZeitrafferAufnahme(datei)
        nimmtAuf = true
        pausiert = false
        dauerMs = 0
        val beginn = android.os.SystemClock.elapsedRealtime()
        if (einstellungen.ausloeserton) ton.play(MediaActionSound.START_VIDEO_RECORDING)
        val uhr = android.os.Handler(android.os.Looper.getMainLooper())
        uhr.post(object : Runnable {
            override fun run() {
                if (!nimmtAuf) return
                dauerMs = android.os.SystemClock.elapsedRealtime() - beginn
                uhr.postDelayed(this, 500)
            }
        })
        zeitrafferDatei = datei
    }

    private var zeitrafferDatei: java.io.File? = null

    /** Stopp: auf dem Analyse-Faden abschließen (dort schreibt die Aufnahme), dann sofort in die Mediathek. */
    private fun zeitrafferStopp() {
        val aufnahme = zeitraffer ?: return
        val datei = zeitrafferDatei ?: return
        nimmtAuf = false
        verarbeitet = true
        if (einstellungen.ausloeserton) ton.play(MediaActionSound.STOP_VIDEO_RECORDING)
        analyseArbeiter.execute {
            runCatching { aufnahme.beenden() }.onFailure { Log.w(TAG, "Zeitraffer nicht abgeschlossen", it) }
            zeitraffer = null
            if (aufnahme.hatBilder) speichereVideo(datei)
            datei.delete()
            ladeLetzte()
            haupt.execute { verarbeitet = false }
        }
    }

    @SuppressLint("MissingPermission")
    /**
     * HD ↔ 4K und 30 ↔ 60 betreffen nur die Aufnahme, der Sucher bleibt gleich: nicht sofort neu binden (der Treiber
     * brauchte dafür bis 2 s, Olaf: „überlegt euch, wie wir die 2s verschleiern können“), sondern beim Start der
     * Aufnahme – dort verdeckt die Startbewegung das Neubinden. Zeitraffer nutzt die Größe im Sucherstrom: sofort.
     */
    fun videoFormatGeaendert() {
        if (modus == Modus.VIDEO && !nimmtAuf) videoVeraltet = true else neuBinden()
    }
    private var videoVeraltet = false

    fun videoStart() {
        if (modus == Modus.ZEITRAFFER) {
            if (!nimmtAuf && !verarbeitet) zeitrafferStart()
            return
        }
        if (videoVeraltet && !nimmtAuf) { videoVeraltet = false; binden() }
        val capture = video ?: return
        if (nimmtAuf || verarbeitet) return
        if (modus == Modus.ZEITRAFFER) {
            zeitrafferStart()
            return
        }
        if (modus == Modus.ZEITLUPE) {
            sonderStart(capture)
            return
        }
        val optionen = MediaStoreOutputOptions.Builder(context.contentResolver, android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(Ablage.videoWerte())
            .apply { if (einstellungen.ortsangabe) ort()?.let { setLocation(it) } }
            .build()
        val vorbereitet = capture.output.prepareRecording(context, optionen)
            .apply { if (darf(Manifest.permission.RECORD_AUDIO)) withAudioEnabled() }
        if (modus.video && blitz == Blitz.EIN) camera?.cameraControl?.enableTorch(true)
        nimmtAuf = true
        pausiert = false
        dauerMs = 0
        if (einstellungen.ausloeserton) ton.play(MediaActionSound.START_VIDEO_RECORDING)
        aufnahme = vorbereitet.start(haupt) { ereignis ->
            when (ereignis) {
                is VideoRecordEvent.Status -> dauerMs = ereignis.recordingStats.recordedDurationNanos / 1_000_000
                is VideoRecordEvent.Pause -> pausiert = true
                is VideoRecordEvent.Resume -> pausiert = false
                is VideoRecordEvent.Finalize -> {
                    nimmtAuf = false
                    pausiert = false
                    aufnahme = null
                    if (mitVideo) { mitVideo = false; if (modus == Modus.FOTO) binden() }
                    if (ereignis.hasError() && ereignis.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                        Log.w(TAG, "Video: Fehler ${ereignis.error}", ereignis.cause)
                    }
                    ladeLetzte()
                }
            }
        }
    }

    /** Slo-Mo: ohne Ton in eine Zwischendatei, danach die Zeitstempel strecken und in die Mediathek. */
    private fun sonderStart(capture: VideoCapture<Recorder>) {
        val roh = java.io.File(context.cacheDir, "roh_${System.currentTimeMillis()}.mp4")
        nimmtAuf = true
        pausiert = false
        dauerMs = 0
        if (einstellungen.ausloeserton) ton.play(MediaActionSound.START_VIDEO_RECORDING)
        aufnahme = capture.output.prepareRecording(context, androidx.camera.video.FileOutputOptions.Builder(roh).build())
            .start(haupt) { ereignis ->
                when (ereignis) {
                    is VideoRecordEvent.Status -> dauerMs = ereignis.recordingStats.recordedDurationNanos / 1_000_000
                    is VideoRecordEvent.Finalize -> {
                        nimmtAuf = false
                        aufnahme = null
                        if (ereignis.hasError() && ereignis.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA || !roh.exists()) {
                            roh.delete()
                        } else {
                            zeitlupe(roh, zeitlupeFps.coerceAtLeast(60) / 30f)
                        }
                    }
                    else -> Unit
                }
            }
    }

    /**
     * Slo-Mo ohne Umkodieren (Michelle 0.4.0: der Transformer fand keinen freien Decoder, solange die Kamera ihre
     * Encoder hält): dieselben Bilder, nur die Zeitstempel um [dehnung] gestreckt – 60 Bilder/s laufen dann mit 30.
     */
    private fun zeitlupe(roh: java.io.File, dehnung: Float) {
        verarbeitet = true
        arbeiter.execute {
            val aus = java.io.File(context.cacheDir, "zeitlupe_${System.currentTimeMillis()}.mp4")
            val ok = runCatching { zeitstempelStrecken(roh, aus, dehnung) }.onFailure { Log.w(TAG, "Slo-Mo nicht umgeschrieben", it) }.isSuccess
            speichereVideo(if (ok) aus else roh)
            if (!ok) haupt.execute { fehler = context.getString(io.github.veritasx1.licam.R.string.slowmo_fallback) }
            roh.delete()
            aus.delete()
            ladeLetzte()
            haupt.execute { verarbeitet = false }
        }
    }

    private fun zeitstempelStrecken(roh: java.io.File, aus: java.io.File, dehnung: Float) {
        val extractor = android.media.MediaExtractor()
        extractor.setDataSource(roh.absolutePath)
        val spur = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        extractor.selectTrack(spur)
        val format = extractor.getTrackFormat(spur)
        val drehung = android.media.MediaMetadataRetriever().use { m ->
            m.setDataSource(roh.absolutePath)
            m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        }
        val muxer = android.media.MediaMuxer(aus.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            muxer.setOrientationHint(drehung)
            val ziel = muxer.addTrack(format)
            muxer.start()
            val groesse = if (format.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE) else 4 shl 20
            val puffer = java.nio.ByteBuffer.allocate(groesse)
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                info.size = extractor.readSampleData(puffer, 0)
                if (info.size < 0) break
                info.offset = 0
                info.presentationTimeUs = (extractor.sampleTime * dehnung).toLong()
                info.flags = if (extractor.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC != 0) android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(ziel, puffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            muxer.release()
            extractor.release()
        }
    }

    private fun speichereVideo(datei: java.io.File) {
        val resolver = context.contentResolver
        val uri = resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Ablage.videoWerte()) ?: return
        resolver.openOutputStream(uri)?.use { out -> datei.inputStream().use { it.copyTo(out) } }
    }

    fun videoStopp() {
        if (zeitraffer != null) {
            zeitrafferStopp()
            return
        }
        aufnahme?.stop()
        if (einstellungen.ausloeserton) ton.play(MediaActionSound.STOP_VIDEO_RECORDING)
        if (!modus.video || blitz != Blitz.EIN) camera?.cameraControl?.enableTorch(false)
    }

    fun pauseUmschalten() {
        val r = aufnahme ?: return
        if (pausiert) r.resume() else r.pause()
    }

    /** Fotomodus: Videoaufnahme für QuickTake vorübergehend mit gebunden. */
    private var mitVideo = false

    /** QuickTake (Foto gedrückt halten): Video zuschalten und gleich aufnehmen; danach wieder in voller Fotoauflösung. */
    fun quickTakeStart() {
        if (nimmtAuf) return
        if (video == null) {
            mitVideo = true
            binden()
        }
        videoStart()
    }

    /** Nach geänderten Einstellungen (Videoqualität, QR) neu verbinden. */
    fun neuBinden() {
        if (!nimmtAuf) binden()
    }

    private fun binden() {
        try {
            abschnitt("binden-anfang")
            // letztes Sucherbild weichgezeichnet stehen lassen, bis der neue Strom läuft (21eee3a7)
            // Wechselbewegung über dem Sucher (Compose), bis der neue Strom läuft (21eee3a7, Olaf: „kurzer weichzeichner …“)
            if (camera != null) runCatching { vorschau.bitmap }.getOrNull()?.let { b ->
                val k = Bitmap.createScaledBitmap(b, (b.width / 4).coerceAtLeast(1), (b.height / 4).coerceAtLeast(1), true)
                uebergangZeigen(k.asImageBitmap(), drehen = wechselLaeuft)
            }
            wechselLaeuft = false
            binden0()
        } finally {
            abschnitt(null)
        }
    }

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun binden0() {
        val p = provider ?: return
        sucheUltraweit(p)
        // K17: Porträt bindet die logische Rückkamera (Haupt + Weit); Sucher und Foto kommen von der Hauptkamera
        val pk = portraetKamera.takeIf { modus == Modus.PORTRAET && !front }
        val selektor = when {
            pk != null -> pk.selektor
            front -> CameraSelector.DEFAULT_FRONT_CAMERA
            ultraweit -> ultraweitSelektor ?: CameraSelector.DEFAULT_BACK_CAMERA
            else -> CameraSelector.DEFAULT_BACK_CAMERA
        }
        if (!p.hasCamera(selektor)) {
            if (front) front = false
            return
        }
        val video = modus.video
        // QuickTake schaltet wie am iPhone auf 16:9 – ein 4:3-Sucher (1600 × 1200) drückte das Video auf 1280 × 720 (Michelle 0.8.3)
        val verhaeltnis = if (video || mitVideo || format == Format.SECHZEHN_NEUN) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
        val aufloesung = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy(verhaeltnis, AspectRatioStrategy.FALLBACK_RULE_AUTO))
            .build()
        val sucherAufloesung = Messschalter.sucherBreite.takeIf { it > 0 }?.let { b ->
            val h = if (verhaeltnis == AspectRatio.RATIO_16_9) b * 9 / 16 else b * 3 / 4
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy(verhaeltnis, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                .setResolutionStrategy(
                    androidx.camera.core.resolutionselector.ResolutionStrategy(
                        android.util.Size(b, h), androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    ),
                )
                .build()
        } ?: aufloesung
        abschnitt("preview")
        val preview = Preview.Builder().setResolutionSelector(sucherAufloesung).apply {
            Messschalter.bildrate.takeIf { it > 0 }?.let { setTargetFrameRate(android.util.Range(it, it)) }
            // Makro (K13): Fokusabstand jedes Sucherbilds
            androidx.camera.camera2.interop.Camera2Interop.Extender(this).setSessionCaptureCallback(makroBeobachter)
        }.build().also { it.surfaceProvider = vorschau.surfaceProvider }
        // Fotos in der höchsten Auflösung des Seitenverhältnisses (Michelle 0.6.0: 8 statt 12,5 MP am g84)
        val fotoAufloesung = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy(verhaeltnis, AspectRatioStrategy.FALLBACK_RULE_AUTO))
            .setResolutionStrategy(androidx.camera.core.resolutionselector.ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            // Hohe Sensorauflösungen (z. B. 4080 × 3072) gibt CameraX nur frei, wenn sie vor der Bildrate stehen dürfen
            .apply { if (Messschalter.hochaufloesend) setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE) }
            .build()
        abschnitt("capture")
        val capture = ImageCapture.Builder()
            // Während QuickTake das Foto (Standbild) in normaler Größe, sonst drückt es die Videogröße (Michelle 0.7.2:
            // QuickTake nur 720 × 960)
            .setResolutionSelector(if (mitVideo) aufloesung else fotoAufloesung)
            // „Schnellere Aufnahmen priorisieren“ ist bei iOS ab Werk an; Zero Shutter Lag, wo das Gerät es kann
            .setCaptureMode(
                if (Messschalter.zsl && runCatching { p.getCameraInfo(selektor).isZslSupported }.getOrDefault(false)) ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
                else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY,
            )
            .setFlashMode(blitzModus())
            .setTargetRotation(drehung)
            .apply {
                // Porträt-Variante 1: Foto auf die physische Hauptkamera statt die logische
                if (pk != null && Messschalter.portraetStroeme == 1) androidx.camera.camera2.interop.Camera2Interop.Extender(this).setPhysicalCameraId(pk.hauptId)
            }
            .build()
        // QuickTake nimmt immer 1080p wie am iPhone, unabhängig von der Videoeinstellung (Michelle 0.8.4: dort stand 720p)
        val qualitaet = if (mitVideo) Quality.FHD else when (einstellungen.videoQualitaet) {
            VideoQualitaet.HD -> Quality.HD
            VideoQualitaet.FHD -> Quality.FHD
            VideoQualitaet.UHD -> Quality.UHD
        }
        abschnitt("recorder")
        val recorder = Recorder.Builder()
            // Videos immer 16:9: ein 4:3-Videoprofil in 1080p hat das g84 nicht, dann fiel es auf 960 × 720 zurück
            .setAspectRatio(AspectRatio.RATIO_16_9)
            .setQualitySelector(QualitySelector.from(qualitaet, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
            .build()
        abschnitt("videoCapture")
        val videoCapture = VideoCapture.Builder(recorder).setTargetRotation(drehung).apply {
            // Zeitlupe: höchste Bildrate, die das Gerät in einer normalen Sitzung anbietet (K10)
            if (modus == Modus.ZEITLUPE && zeitlupeFps >= 60) setTargetFrameRate(android.util.Range(zeitlupeFps, zeitlupeFps))
            else if (modus == Modus.VIDEO && !mitVideo && videoFps == 60) setTargetFrameRate(android.util.Range(60, 60))
        }.build()
        abschnitt("analyse")
        hdrPuffer.leeren()
        doppeltSteuern(p)
        // Porträt: Weitwinkel als eigenes Gerät neben CameraX (WeitStrom), sonst aus
        if (pk != null && !portraetOhneWeit) {
            // im Hintergrund entzogen (5fd168ac) → neu öffnen
            if (weitStrom?.tot == true) { weitStrom?.stoppen(); weitStrom = null }
            if (weitStrom == null) weitStrom = WeitStrom(context, pk.weitId).also { it.starten() }
        } else {
            weitStrom?.stoppen(); weitStrom = null
        }
        val analyse = if (hdrPlusAktiv && pk == null) {
            // HDR+: YUV-Puffer gleich belichteter Bilder; 3264 × 2448 statt voller Größe (Michelle: 4080 × 3072 nur 15 fps)
            val breite = Messschalter.hdrBreite.takeIf { it > 0 } ?: 3264
            val hoehe = if (verhaeltnis == AspectRatio.RATIO_16_9) breite * 9 / 16 else breite * 3 / 4
            ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_BLOCK_PRODUCER)
                .setImageQueueDepth(10)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy(verhaeltnis, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                        .setResolutionStrategy(
                            androidx.camera.core.resolutionselector.ResolutionStrategy(
                                android.util.Size(breite, hoehe), androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                            ),
                        )
                        .build(),
                )
                .setTargetRotation(drehung)
                .build().also { it.setAnalyzer(analyseArbeiter, hdrPuffer) }
        } else if (modus == Modus.PANO) {
            // Panorama: Analysebilder 4:3, groß genug für ein scharfes Ergebnis (PanoAufnahme)
            ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                        .setResolutionStrategy(
                            androidx.camera.core.resolutionselector.ResolutionStrategy(
                                android.util.Size(1920, 1440), androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                            ),
                        )
                        .build(),
                )
                .build().also { it.setAnalyzer(analyseArbeiter) { bild -> bild.use { pano?.bild(it) } } }
        } else if (modus == Modus.ZEITRAFFER) {
            // Zeitraffer schreibt Bilder der Analyse selbst (ZeitrafferAufnahme) – kein Video-Encoder der Kamera
            // in der eingestellten Videoqualität (Michelle 0.4.2: die Analyse lieferte ab Werk nur 960 × 540)
            val groesse = when (einstellungen.videoQualitaet) {
                VideoQualitaet.HD -> android.util.Size(1280, 720)
                VideoQualitaet.FHD -> android.util.Size(1920, 1080)
                VideoQualitaet.UHD -> android.util.Size(3840, 2160)
            }
            ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                        .setResolutionStrategy(
                            androidx.camera.core.resolutionselector.ResolutionStrategy(
                                groesse, androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                            ),
                        )
                        .build(),
                )
                .setTargetRotation(drehung)
                .build().also { it.setAnalyzer(analyseArbeiter) { bild -> bild.use { zeitraffer?.bild(it) } } }
        } else if (!video && !mitVideo && einstellungen.qrScannen) {
            ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(aufloesung)
                .build().also { it.setAnalyzer(analyseArbeiter, qr) }
        } else {
            null
        }
        abschnitt("bind")
        p.unbindAll()
        val cam = try {
            // Zeitraffer: nur Sucher und Analyse, damit die Kamera die volle Videoauflösung liefern kann
            if (modus == Modus.ZEITRAFFER || modus == Modus.PANO || hdrPlusAktiv) p.bindToLifecycle(owner, selektor, gruppe(preview, null, null, analyse))
            // Fotomodus ohne Videoaufnahme: mit ihr begrenzt der Kameratreiber das JPEG auf Videogröße (Michelle 0.6.1:
            // 3264 × 2448 statt 4080 × 3072). QuickTake schaltet sie erst beim Gedrückthalten zu (mitVideo)
            // QuickTake: nur Sucher und Video, sonst gibt der Treiber dem Video nur 960 × 720 (Michelle 0.8.0)
            else if (mitVideo) p.bindToLifecycle(owner, selektor, gruppe(preview, null, videoCapture, null, ausschnitt = false))
            // Porträt-Variante 2: nur Sucher + Weitwinkel (prüft, ob Kamera 3 überhaupt zwei Ströme annimmt)
            else if (pk != null && Messschalter.portraetStroeme == 2) p.bindToLifecycle(owner, selektor, gruppe(preview, null, null, analyse))
            else p.bindToLifecycle(owner, selektor, gruppe(preview, capture, if (video) videoCapture else null, analyse))
        } catch (e: IllegalArgumentException) {
            // Das Gerät schafft nicht alle Ströme zugleich: ohne QR-Analyse
            Log.i(TAG, "Ohne QR-Analyse gebunden: ${e.message}")
            p.unbindAll()
            try {
                p.bindToLifecycle(owner, selektor, gruppe(preview, capture, if (video || mitVideo) videoCapture else null, null))
            } catch (e2: IllegalArgumentException) {
                p.unbindAll()
                p.bindToLifecycle(owner, selektor, gruppe(preview, capture, null, null))
            }
        }
        camera = cam
        abschnitt("nach-bind")
        if (pk != null) {
            portraetWaechter(cam)
            rechenArbeiter.execute { Portraet.vorwaermen() }
        }
        foto = if (modus == Modus.ZEITRAFFER || modus == Modus.PANO || mitVideo || hdrPlusAktiv) null else capture
        panoKamera = cam
        this.video = if (video || mitVideo) videoCapture else null
        this.analyse = analyse
        hatBlitz = cam.cameraInfo.hasFlashUnit()
        Log.i(TAG, "Gebunden: $modus${if (mitVideo) " + QuickTake" else ""}, Foto ${foto?.resolutionInfo?.resolution}, " +
            "Video ${this.video?.resolutionInfo?.resolution}, Sucher ${preview.resolutionInfo?.resolution}, Analyse ${analyse?.resolutionInfo?.resolution}, " +
            "ZSL ${capture.captureMode == ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG}, Bildrate ${preview.targetFrameRate}, $Messschalter")
        cam.cameraInfo.zoomState.value?.let {
            zoomMin = it.minZoomRatio
            zoomMax = it.maxZoomRatio
        }
        cam.cameraInfo.zoomState.observe(owner) { z ->
            zoom = z.zoomRatio
            zoomMin = z.minZoomRatio
            zoomMax = z.maxZoomRatio
        }
        if (!front) {
            zeitlupeFps = runCatching { cam.cameraInfo.supportedFrameRateRanges.filter { it.upper >= 60 }.maxOfOrNull { it.upper } }
                .getOrNull() ?: 0
            kann60 = runCatching { cam.cameraInfo.supportedFrameRateRanges.any { it.lower <= 60 && it.upper >= 60 } }.getOrDefault(false)
        }
        val ev = cam.cameraInfo.exposureState
        belichtungMin = ev.exposureCompensationRange.lower
        belichtungMax = ev.exposureCompensationRange.upper
        belichtungSchritt = ev.exposureCompensationStep.toFloat()
        // HDR+: der Puffer liegt 1 EV unter der Belichtung (Lichter bleiben), der Sucher hellt im GL-Schritt um 1 EV auf
        val hdrMinus = if (hdrPlusAktiv && belichtungSchritt > 0f) (1f / belichtungSchritt).roundToInt() else 0
        glasProzessor.verstaerkung = if (hdrMinus > 0) 1.3703f else 1f
        hdrMinusJetzt = hdrMinus
        if ((belichtung != 0 || hdrMinus != 0 || spotAusgleich != 0) && ev.isExposureCompensationSupported) belichtungAnwenden()
        Log.i(TEMPO, "HDR+: ${if (hdrPlusAktiv) "an, Puffer ${analyse?.resolutionInfo?.resolution}, −$hdrMinus Stufen" else "aus"}")
        zoom = zielZoom.coerceIn(zoomMin, zoomMax)
        cam.cameraControl.setZoomRatio(zoom)
        zielZoom = 1f
        if (makro && !ultraweit) makro = false
        makroGebunden = makro
        makroPruefen()
        gesperrt = false
        if (video && blitz == Blitz.EIN) cam.cameraControl.enableTorch(true)
    }

    /**
     * Makro nur, wo das iPhone es auch macht: Foto und Video auf der Rückseite um 1× (24–35 mm), nicht während einer
     * Aufnahme, und nur wenn das Ultraweitwinkel deutlich näher scharfstellt als die Hauptkamera.
     */
    private fun makroPruefen() {
        val uw = ultraweitFaktor
        val wirksam = if (ultraweit && uw != null) uw * zoom else zoom
        if (makro && wirksam !in 0.95f..1.7f) makro = false
        makroErlaubt = uw != null && hauptNahgrenze > 0f && weitNahgrenze > hauptNahgrenze * 1.5f &&
            (modus == Modus.FOTO || modus == Modus.VIDEO) && !front && !mitVideo && !nimmtAuf &&
            (makro || (!ultraweit && wirksam in 0.95f..1.7f))
        if (!makroErlaubt && !makro) makroNah = false
    }

    /**
     * Sucht unter den Rückkameras eine mit deutlich weiterem Blickwinkel als die Hauptkamera (Sensorbreite durch
     * Brennweite) – auf Geräten wie dem moto g84 ist das Ultraweitwinkel eine eigene Kamera (Michelle 0.1.0).
     */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun sucheUltraweit(p: ProcessCameraProvider) {
        if (ultraweitGesucht) return
        ultraweitGesucht = true
        portraetKamera = runCatching { suchePortraet(p) }.onFailure { Log.w(TAG, "Porträt-Kamera", it) }.getOrNull()
        Log.i(TAG, "Porträt-Kamera: ${portraetKamera?.let { "Haupt ${it.hauptId}, Weit ${it.weitId}, Anteil ${it.geometrie.anteil}, Richtung ${it.geometrie.richtungX}/${it.geometrie.richtungY}, quer ${it.geometrie.quer}" } ?: "keine"}")
        fun weite(info: androidx.camera.core.CameraInfo): Float? = runCatching {
            val c = androidx.camera.camera2.interop.Camera2CameraInfo.from(info)
            val brennweite = c.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()
            val sensor = c.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (brennweite == null || sensor == null || brennweite <= 0f) null else sensor.width / brennweite
        }.getOrNull()
        val haupt = runCatching { p.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrNull() ?: return
        val hauptWeite = weite(haupt) ?: return
        val kandidat = p.availableCameraInfos
            .filter { it.lensFacing == CameraSelector.LENS_FACING_BACK && it != haupt }
            .mapNotNull { info -> weite(info)?.let { info to it } }
            .maxByOrNull { it.second } ?: return
        if (kandidat.second < hauptWeite * 1.3f) return
        ultraweitSelektor = kandidat.first.cameraSelector
        ultraweitFaktor = ((hauptWeite / kandidat.second) * 10).roundToInt() / 10f
        fun nahgrenze(info: androidx.camera.core.CameraInfo) = runCatching {
            androidx.camera.camera2.interop.Camera2CameraInfo.from(info)
                .getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
        }.getOrNull() ?: 0f
        hauptNahgrenze = nahgrenze(haupt)
        weitNahgrenze = nahgrenze(kandidat.first)
        Log.i(TAG, "Makro: Nahgrenze Haupt $hauptNahgrenze dpt, Ultraweit $weitNahgrenze dpt")
    }

    /**
     * K17: logische Rückkamera mit mindestens zwei physischen Kameras (Michelle am g84: Kamera 3 = 0 Haupt + 2 Weit).
     * Haupt = längste Brennweite, Weit = kürzeste. Dazu der Mittelausschnitt des Weitwinkels, der dem Hauptbild
     * entspricht, und die Richtung der Basislinie im Sensorbild.
     */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun suchePortraet(p: ProcessCameraProvider): PortraetKamera? {
        // Getrennte Geräte statt der logischen Kamera (Michelle 0.8.27/0.8.28: Kamera 3 lehnt jede Kombination ab,
        // 0 + 2 laufen einzeln gleichzeitig). Haupt = Rückkamera von CameraX, Weit = weiteste andere Rückkamera.
        val manager = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
        val hauptId = runCatching { androidx.camera.camera2.interop.Camera2CameraInfo.from(p.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)).cameraId }.getOrNull() ?: return null
        data class Phys(val id: String, val brennweite: Float, val breite: Float, val pose: FloatArray?, val lage: Int)
        val phys = manager.cameraIdList.mapNotNull { id ->
            val c = manager.getCameraCharacteristics(id)
            if (c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) != android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) return@mapNotNull null
            val faehig = c.get(android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            if (android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in faehig) return@mapNotNull null
            val f = c.get(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return@mapNotNull null
            val s = c.get(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@mapNotNull null
            Phys(id, f, s.width, c.get(android.hardware.camera2.CameraCharacteristics.LENS_POSE_TRANSLATION),
                c.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
        }
        val haupt = phys.firstOrNull { it.id == hauptId } ?: return null
        val weit = phys.filter { it.id != hauptId }.minByOrNull { it.brennweite / it.breite } ?: return null
        if (weit.brennweite / weit.breite >= haupt.brennweite / haupt.breite) return null
        // Bildfeld der Hauptkamera als Anteil des Weitwinkels (tan der halben Bildwinkel = Sensorbreite / 2f)
        val anteil = ((haupt.breite / haupt.brennweite) / (weit.breite / weit.brennweite)).coerceIn(0.1f, 1f)
        // Basislinie aus LENS_POSE_TRANSLATION. Am g84 (Sensorlage 90) liegt die Parallaxe entlang (tx, −ty) im
        // Sensorbild – gemessen an Michelles Bildpaaren 88783/88784 mit SIFT: Tasse 12,7 px (256er Karte) quer zur
        // früher angenommenen Achse (ty, tx), entlang ihr ≈ 0; die alte Vertauschung suchte also senkrecht zur Parallaxe
        // (beide Ränder scharf, „stimmig“ nur 31 %). Für 0/180 ist die Lage nicht gemessen: dann beide Achsen rechnen.
        val ph = haupt.pose
        val pw = weit.pose
        val geometrie = if (ph != null && pw != null && ph.size >= 2 && pw.size >= 2) {
            val tx = pw[0] - ph[0]
            val ty = pw[1] - ph[1]
            val gemessen = haupt.lage == 90 || haupt.lage == 270
            val (rx, ry) = tx to -ty
            val l = kotlin.math.sqrt(rx * rx + ry * ry)
            // quer ±2: die Richtung aus LENS_POSE_TRANSLATION ist nur so gut wie die Werkskalibrierung (g84: 6,6°
            // laut Pose, ≈ 3,4° laut Bildpaar → bei 13 px Versatz ≈ 0,7 px daneben)
            // Nähe liegt am g84 entlang (tx, −ty) immer auf der Plusseite (alle Logs seit 0.8.71: „nah = +“)
            if (l > 1e-5f) Portraet.Geometrie(anteil, rx / l, ry / l, quer = if (gemessen) 2 else 20, nahSeite = if (gemessen) 1 else 0) else Portraet.Geometrie(anteil, 1f, 0f, quer = 20)
        } else Portraet.Geometrie(anteil, 1f, 0f, quer = 20)
        return PortraetKamera(CameraSelector.DEFAULT_BACK_CAMERA, haupt.id, weit.id, geometrie)
    }

    /** K17: Haupt-JPEG und gleichzeitiges Weitwinkelbild, Tiefe, Unschärfe, Sichern; Original und Tiefe privat. */
    private fun portraetFoto(capture: ImageCapture) {
        val pk = portraetKamera ?: return foto0(capture)
        val ausgeloest = System.currentTimeMillis()
        rueckmeldung()
        vorschau.bitmap?.let { b ->
            val s = 192f / minOf(b.width, b.height)
            letzte = Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        }
        val (fx, fy) = fokusAnteil
        val getippt = fokusGetippt
        val staerke = portraetStaerke
        Log.i(TEMPO, "Porträt: takePicture, Weitwinkelbilder bisher ${weitStrom?.anzahl}")
        // Wächter (Michelle 0.8.24: im Porträt kam auf den Tipp gar nichts): ohne Antwort binnen 6 s ohne Weitwinkel neu
        var beantwortet = false
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (!beantwortet) {
                Log.w(TEMPO, "Porträt: keine Antwort auf takePicture nach 6 s – binde ohne Weitwinkelstrom")
                portraetOhneWeit = true
                fehler = context.getString(io.github.veritasx1.licam.R.string.portrait_failed)
                binden()
            }
        }, 6000)
        capture.takePicture(arbeiter, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: androidx.camera.core.ImageProxy) {
                beantwortet = true
                Log.i(TEMPO, "Porträt: Bild da ${image.width}×${image.height}")
                val puffer = image.planes[0].buffer
                val jpeg = ByteArray(puffer.remaining()).also { puffer.get(it) }
                val drehungBild = image.imageInfo.rotationDegrees
                image.close()
                // Weitwinkelbild vom selben Augenblick: Zeitstempel am nächsten am Foto
                // Beide Sensoruhren auf die Systemuhr umgerechnet (5fd168ac: nach dem Fortsetzen liefen sie um die
                // Pausendauer auseinander); mehr als 100 ms daneben = kein passendes Bild – lieber ohne Tiefe als falsch
                val zeit = glasProzessor.uhr.echt(image.imageInfo.timestamp)
                val kandidat = weitStrom?.naechstes(zeit)
                val wb = kandidat?.takeIf { kotlin.math.abs(it.zeit - zeit) <= 100_000_000L }
                Log.i(TEMPO, "Porträt: Weitwinkel ${kandidat?.let { "${(it.zeit - zeit) / 1000} µs neben dem Foto${if (wb == null) " – zu weit, verworfen" else ""}" } ?: "fehlt"} (Uhr Haupt ${if (glasProzessor.uhr.bekannt) "abgeglichen" else "roh"})")
                val weit = wb?.y
                val masse = intArrayOf(wb?.breite ?: 0, wb?.hoehe ?: 0, wb?.zeile ?: 0, wb?.ox ?: 0, wb?.oy ?: 0, wb?.vollBreite ?: 0, wb?.vollHoehe ?: 0)
                haupt.execute { rechnet++ }
                rechenArbeiter.execute {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    // Fokus aus dem Sucher (hochkant) in die Sensorlage des Bilds
                    val (sx, sy) = when (drehungBild) {
                        90 -> fy to 1f - fx
                        180 -> 1f - fx to 1f - fy
                        270 -> 1f - fy to fx
                        else -> fx to fy
                    }
                    // Vollbild schon parallel zur Tiefe entpacken (sonst danach ≈ 0,15–0,2 s auf dem Rechenfaden)
                    val vollbild = java.util.concurrent.CompletableFuture.supplyAsync {
                        if (weit == null) null else runCatching { android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) }.getOrNull()
                    }
                    // optionale KI-Tiefe parallel zur Stereorechnung (eigener Faden, ncnn auf den großen Kernen)
                    val kiTiefe = if (weit != null && einstellungen.kiTiefe && KiTiefe.tiefe.vorhanden(context)) java.util.concurrent.CompletableFuture.supplyAsync({
                        runCatching { KiTiefe.tiefe.schaetzen(context, jpeg, drehungBild) }.onFailure { Log.w(TAG, "KI-Tiefe", it) }.getOrNull()
                    }, KiTiefe.faden) else null
                    val kiMaske = if (weit != null && einstellungen.kiMaske && KiTiefe.maske.vorhanden(context)) java.util.concurrent.CompletableFuture.supplyAsync({
                        runCatching { KiTiefe.maske.schaetzen(context, jpeg, drehungBild) }.onFailure { Log.w(TAG, "KI-Maske", it) }.getOrNull()
                    }, KiTiefe.faden) else null
                    val tiefe = if (weit == null) null else runCatching {
                        Portraet.tiefe(jpeg, weit, masse[0], masse[1], masse[2], pk.geometrie, sx, sy, masse[3], masse[4], masse[5], masse[6], ki = kiTiefe, maske = kiMaske, fokusGetippt = getippt)
                    }.onFailure { Log.w(TAG, "Porträt-Tiefe", it) }.getOrNull()
                    val t1 = android.os.SystemClock.elapsedRealtime()
                    var fertig: ByteArray = jpeg
                    if (tiefe != null) {
                        val bild = vollbild.get()
                        val t2 = android.os.SystemClock.elapsedRealtime()
                        val weich = bild?.let { PortraetGpu.unschaerfen(it, tiefe, staerke) }
                        bild?.recycle()
                        val t3 = android.os.SystemClock.elapsedRealtime()
                        if (weich != null) {
                            fertig = java.io.ByteArrayOutputStream().also { weich.compress(Bitmap.CompressFormat.JPEG, 95, it); weich.recycle() }.toByteArray()
                        }
                        Log.i(TEMPO, "Porträt: Vollbild wartete ${t2 - t1} ms, Unschärfe (GPU + Auslesen) ${t3 - t2} ms, JPEG ${android.os.SystemClock.elapsedRealtime() - t3} ms")
                    } else {
                        vollbild.get()?.recycle()
                        haupt.execute { fehler = context.getString(io.github.veritasx1.licam.R.string.portrait_failed) }
                    }
                    Log.i(TEMPO, "Porträt: Tiefe ${t1 - t0} ms (${if (tiefe == null) "keine" else "Fokus ${"%.2f".format(tiefe.fokus)}"}), Unschärfe+JPEG ${android.os.SystemClock.elapsedRealtime() - t1} ms, Weit ${masse[0]}×${masse[1]}")
                    val uri = sichern(fertig, jpeg, drehungBild, ausgeloest)
                    // Original und Tiefe privat für „Tiefe anpassen“ und Räumliche Szene (33ba2718)
                    if (uri != null && tiefe != null) runCatching {
                        val ordner = java.io.File(context.filesDir, "tiefe").apply { mkdirs() }
                        val id = android.content.ContentUris.parseId(uri)
                        java.io.File(ordner, "$id.jpg").writeBytes(jpeg)
                        java.io.DataOutputStream(java.io.File(ordner, "$id.tiefe").outputStream().buffered()).use { o ->
                            o.writeInt(tiefe.breite); o.writeInt(tiefe.hoehe); o.writeFloat(tiefe.fokus)
                            tiefe.naehe.forEach { o.writeFloat(it) }
                            // seit 0.8.72: Schärfezone (ältere Dateien enden hier)
                            o.writeFloat(tiefe.zoneVorn); o.writeFloat(tiefe.zoneHinten)
                        }
                        // Debug: Weitwinkel-Rohbild und Geometrie zum Auswerten am Rechner (adb exec-out run-as … cat files/tiefe/…)
                        if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 && weit != null) {
                            java.io.DataOutputStream(java.io.File(ordner, "$id.weit").outputStream().buffered()).use { o ->
                                masse.forEach { o.writeInt(it) }
                                o.writeFloat(pk.geometrie.anteil); o.writeFloat(pk.geometrie.richtungX); o.writeFloat(pk.geometrie.richtungY)
                                o.writeInt(pk.geometrie.quer); o.writeFloat(sx); o.writeFloat(sy)
                                o.write(weit)
                            }
                        }
                    }.onFailure { Log.w(TAG, "Porträt-Tiefe sichern", it) }
                    ladeLetzte()
                    haupt.execute { rechnet = (rechnet - 1).coerceAtLeast(0) }
                }
            }

            override fun onError(e: ImageCaptureException) {
                beantwortet = true
                Log.w(TEMPO, "Porträt-Aufnahme: Fehler", e)
                haupt.execute { fehler = e.message }
            }
        })
    }

    /**
     * Doppelaufnahme (K16): im Videomodus die Frontkamera als eigenes Camera2-Gerät starten und als Bild im Bild oben
     * links in Sucher und Video zeichnen lassen; sonst anhalten.
     */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun doppeltSteuern(p: ProcessCameraProvider) {
        // Frontkamera wird beim Start im Hintergrund gesucht (frontSuchen) – hier im ersten Moduswechsel kostete das
        // 821 ms auf dem UI-Faden (Michelles Mitschnitt 0.8.40)
        kannDoppelt = frontId != null
        if (doppeltAktiv) {
            if (frontStrom == null) {
                val id = frontId ?: return
                glasProzessor.frontStarten(1280, 960, frontLage) { flaeche -> haupt.execute { if (doppeltAktiv && frontStrom == null) frontStrom = FrontStrom(context, id, flaeche).starten() } }
            }
            // Bild im Bild wie am iPhone oben links, ≈ 28 % der Breite, 3 : 4, runde Ecken
            vorschau.post {
                val d = context.resources.displayMetrics.density
                val b = vorschau.width.toFloat()
                if (b <= 0f) return@post
                val w = b * 0.28f
                glasProzessor.bildImBild = floatArrayOf(16 * d, 16 * d, 16 * d + w, 16 * d + w * 4f / 3f, 18 * d)
            }
        } else {
            glasProzessor.bildImBild = null
            frontStrom?.stoppen(); frontStrom = null
            glasProzessor.frontStoppen()
        }
    }

    /**
     * HDR+ (f0faeb77): nimmt den Bildpuffer beim Tipp an sich – der Auslöser ist sofort frei –, verrechnet im
     * Hintergrund (HdrPlus) und sichert. Ist der Puffer gerade leer (eben gebunden, eben ausgelöst), wird kurz gewartet.
     */
    private fun hdrPlusFoto(versuch: Int = 0) {
        val ausgeloest = System.currentTimeMillis()
        val bilder = hdrPuffer.nehmen()
        if (bilder.size < 2 && versuch < 6) {
            bilder.forEach { it.close() }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ hdrPlusFoto(versuch + 1) }, 60)
            return
        }
        if (bilder.isEmpty()) { Log.w(TEMPO, "HDR+: Puffer leer"); return }
        Log.i(TEMPO, "HDR+: Auslöser, ${bilder.size} Bilder (Versuch $versuch)")
        rueckmeldung()
        vorschau.bitmap?.let { b ->
            val s = 192f / minOf(b.width, b.height)
            letzte = Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        }
        val zuschnitt = bilder.last().cropRect.takeIf { it.width() < bilder.last().width || it.height() < bilder.last().height }
        rechnet++
        rechenArbeiter.execute {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val ergebnis = runCatching { HdrPlus.verrechnen(bilder, zuschnitt) }.onFailure { Log.w(TAG, "HDR+", it) }.getOrNull()
            if (ergebnis != null) {
                val jpeg = java.io.ByteArrayOutputStream().also { ergebnis.bild.compress(Bitmap.CompressFormat.JPEG, 95, it); ergebnis.bild.recycle() }.toByteArray()
                val t1 = android.os.SystemClock.elapsedRealtime()
                sichern(jpeg, jpeg, ergebnis.drehung, ausgeloest)
                Log.i(TEMPO, "HDR+: Datei nach ${android.os.SystemClock.elapsedRealtime() - t0} ms (Kodieren bis ${t1 - t0} ms)")
            } else {
                haupt.execute { fehler = "HDR+ nicht verrechnet" }
            }
            ladeLetzte()
            haupt.execute { rechnet = (rechnet - 1).coerceAtLeast(0) }
        }
    }

    /**
     * Porträt liefert auf manchen Geräten mit dem Weitwinkelstrom keine Bilder (Olaf am g84, 0.8.24: „als du die
     * tiefe offen hattest wurde das kamerabild nicht mehr aktualisiert“). Kommen 3 s nach dem Binden keine Sucherbilder
     * an, erst ohne Weitwinkel neu binden, dann Porträt ganz abschalten und zurück zu Foto.
     */
    private fun portraetWaechter(gebunden: Camera) {
        val vorher = glasProzessor.bildNr
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (camera !== gebunden || modus != Modus.PORTRAET) return@postDelayed
            val bilder = glasProzessor.bildNr - vorher
            Log.i(TEMPO, "Porträt-Wächter: $bilder Sucherbilder in 3 s (ohne Weitwinkel: $portraetOhneWeit)")
            if (bilder > 5 || !Messschalter.glaseffekt) return@postDelayed
            if (!portraetOhneWeit) {
                portraetOhneWeit = true
            } else {
                portraetKamera = null
                modus = Modus.FOTO
            }
            fehler = context.getString(io.github.veritasx1.licam.R.string.portrait_failed)
            binden()
        }, 3000)
    }

    /**
     * Sichert ein fertiges JPEG mit Datum vom Auslösen, EXIF aus [quelle], Drehung und Ort; gibt die Uri zurück. Die
     * EXIF-Felder kommen in einer Cache-Datei dazu, nach MediaStore wird nur einmal geschrieben (f0faeb77: vorher
     * schrieb saveAttributes die Datei über FUSE ein zweites Mal ganz neu).
     */
    private fun sichern(jpeg: ByteArray, quelle: ByteArray, drehungBild: Int, ausgeloest: Long): Uri? {
        val zwischen = java.io.File(context.cacheDir, "sichern-${android.os.SystemClock.elapsedRealtimeNanos()}.jpg")
        val fertig = runCatching {
            zwischen.writeBytes(jpeg)
            val exif = androidx.exifinterface.media.ExifInterface(zwischen)
            runCatching {
                val q = androidx.exifinterface.media.ExifInterface(java.io.ByteArrayInputStream(quelle))
                io.github.veritasx1.licam.data.Stil.EXIF_FELDER.forEach { f -> q.getAttribute(f)?.let { exif.setAttribute(f, it) } }
            }
            // Datum vom Auslösen wie Dateiname und DATE_TAKEN (Apple; Michelle 0.8.17: mittleres Bild lag 3 s später)
            val stempel = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(ausgeloest))
            exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL, stempel)
            exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_DIGITIZED, stempel)
            exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME, stempel)
            if (exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_OFFSET_TIME_ORIGINAL) == null) {
                val versatz = java.text.SimpleDateFormat("XXX", java.util.Locale.ROOT).format(java.util.Date(ausgeloest))
                exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_OFFSET_TIME_ORIGINAL, versatz)
            }
            exif.setAttribute(
                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                when (drehungBild) {
                    90 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90
                    180 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180
                    270 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270
                    else -> androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
                }.toString(),
            )
            if (einstellungen.ortsangabe) ort()?.let { exif.setGpsInfo(it) }
            // Aus dem YUV-Puffer (HDR+) gibt es kein Kamera-EXIF: wenigstens Hersteller und Modell wie bei Fotos
            if (exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_MAKE) == null) {
                exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_MAKE, android.os.Build.MANUFACTURER)
                exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_MODEL, android.os.Build.MODEL)
            }
            exif.saveAttributes()
            zwischen.readBytes()
        }.onFailure { Log.w(TAG, "EXIF", it) }.getOrNull() ?: jpeg
        zwischen.delete()
        val resolver = context.contentResolver
        // IS_PENDING, bis die Datei vollständig ist (Michelle: andere Apps sahen sonst kurz eine leere Datei)
        val werte = Ablage.fotoWerte(ausgeloest).apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, werte) ?: return null
        resolver.openOutputStream(uri)?.use { it.write(fertig) }
        resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        gestalten(uri)
        return uri
    }

    /** [ausschnitt]: Sucherrahmen auf alle Ströme anwenden; QuickTake nicht, sonst schneidet er das Video auf 4:3. */
    private fun gruppe(
        preview: Preview, capture: ImageCapture?, video: VideoCapture<Recorder>?, analyse: ImageAnalysis?, ausschnitt: Boolean = true,
    ): UseCaseGroup =
        UseCaseGroup.Builder().apply {
            // Was im Sucherrahmen zu sehen ist, ist auch auf dem Bild (1:1 schneidet aus 4:3)
            if (ausschnitt) vorschau.viewPort?.let { setViewPort(it) }
            addUseCase(preview)
            if (doppeltAktiv) addEffect(doppelEffekt) else if (Messschalter.glaseffekt) addEffect(glasEffekt)
            capture?.let { addUseCase(it) }
            video?.let { addUseCase(it) }
            analyse?.let { addUseCase(it) }
        }.build()

    private fun blitzModus() = when (blitz) {
        Blitz.AUTO -> ImageCapture.FLASH_MODE_AUTO
        Blitz.EIN -> ImageCapture.FLASH_MODE_ON
        Blitz.AUS -> ImageCapture.FLASH_MODE_OFF
    }

    private fun ausgabe(): ImageCapture.OutputFileOptions {
        val metadaten = ImageCapture.Metadata().apply {
            // „Frontkamera spiegeln“: so speichern, wie man es in der Vorschau sieht (H-Selfie)
            isReversedHorizontal = front && einstellungen.frontSpiegeln
            if (einstellungen.ortsangabe) location = ort()
        }
        return ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            Ablage.fotoWerte(),
        ).setMetadata(metadaten).build()
    }

    /** Stil aufs gespeicherte Foto (läuft auf dem Arbeitsfaden, auf dem auch der Rückruf kommt). */
    private fun gestalten(uri: Uri?) {
        val s = stil
        val t = stilTon
        val w = stilFarbe
        val pal = stilPalette
        if (uri == null || s.neutral(t, w, pal)) return
        io.github.veritasx1.licam.data.Stil.anwenden(context, uri, s, t, w, pal)
    }

    private var vorabGeklickt = 0L

    /** Klick sofort beim Drücken des Auslösers (Olaf 23.10.), die Rückmeldung der Aufnahme schweigt dann. */
    fun klickBeimDruecken() {
        if (einstellungen.ausloeserton || MediaActionSound.mustPlayShutterSound()) {
            klick.spielen()
            vorabGeklickt = android.os.SystemClock.uptimeMillis()
        }
    }

    /** Auslöserton (abschaltbar, außer wo das Land ihn verlangt) und das kurze Abdunkeln. */
    private fun rueckmeldung(ton: Boolean = true) {
        ausloeseZaehler++
        // eigener Klick statt des Systemtons (bda9d7f7)
        val schonGeklickt = android.os.SystemClock.uptimeMillis() - vorabGeklickt < 700
        if (ton && !schonGeklickt && (einstellungen.ausloeserton || MediaActionSound.mustPlayShutterSound())) klick.spielen()
    }

    /** Ort nur auf ausdrücklichen Wunsch und nur der zuletzt bekannte – LiCam fragt keinen Dienst. */
    @SuppressLint("MissingPermission")
    private fun ort(): Location? {
        if (!darf(Manifest.permission.ACCESS_FINE_LOCATION) && !darf(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    private fun darf(recht: String) = ContextCompat.checkSelfPermission(context, recht) == PackageManager.PERMISSION_GRANTED

    fun ladeLetzte() {
        arbeiter.execute {
            val neueste = Ablage.alle(context).firstOrNull()
            val bild = neueste?.let { Ablage.vorschau(context, it, 192) }
            haupt.execute { letzte = bild }
        }
    }

    companion object {
        private const val TAG = "LiCam"
        /** Zeitmessung der Aufnahme (f0faeb77): adb logcat -s LiCam-Tempo */
        private const val TEMPO = "LiCam-Tempo"
        /** Obergrenze einer Serie, damit ein vergessener Finger nicht den Speicher füllt. */
        const val SERIE_MAX = 999
    }
}
