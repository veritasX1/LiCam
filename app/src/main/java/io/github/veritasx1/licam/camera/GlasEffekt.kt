package io.github.veritasx1.licam.camera

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * Liquid Glass im Kamerastrom (e0ea79a3, Olaf 25.10.: „die glaselemente in licam sind noch auf dem alten stand“).
 * Brechung, Unschärfe und Sättigung unter den Glasflächen rechnet die GPU in demselben Durchgang, in dem sie das
 * Kamerabild für den Sucher zeichnet – einmal je Bild, ohne Nachlauf. Die Oberfläche (Compose) zeichnet nur Tönung,
 * Lichtkante und Rand und bleibt ruhig; 0.8.14 (RenderEffect auf der Vorschau) kostete je Kamerabild eine eigene
 * Ebene, 0.8.15 (Ausschnitt je Fläche) senkte die Anzeige auf 60 Hz.
 */
class GlasEffekt(prozessor: GlasProzessor, ziele: Int = PREVIEW) :
    // je Ziel eine eigene Ausgabe: mit einer gemeinsamen trug die eine Ausgabe Sucher UND Video, das Glas brannte ins
    // Video ein (Michelle, Doppelaufnahme 0.8.32)
    CameraEffect(ziele, OUTPUT_OPTION_ONE_FOR_EACH_TARGET, TRANSFORMATION_ARBITRARY, prozessor.ausfuehrer, prozessor, { Log.w("LiCam", "Glas-Effekt", it) })

class GlasProzessor : SurfaceProcessor {
    private val faden = HandlerThread("LiCam-Glas").apply { start() }
    private val handler = Handler(faden.looper)
    val ausfuehrer = Executor { handler.post(it) }

    /** Glasflächen in Pixeln der Vorschau: je sechs Werte links, oben, rechts, unten, Eckenradius, Art (0 klar, 1 Blatt). */
    @Volatile private var flaechen = FloatArray(0)
    /** Sensor → Vorschau (PreviewView), nur auf dem Hauptfaden zu holen. */
    @Volatile private var sensorZuAnsicht: Matrix? = null
    /** Randband, größter Versatz und Unschärfe (σ) in Pixeln der Vorschau, Sättigung als Faktor. */
    @Volatile private var werte = floatArrayOf(0f, 0f, 0f, 1f)

    /**
     * Mittlere Helligkeit des Suchers 0…1 (−1 = noch keine), alle 45 Bilder aus einem 16 × 16-Abbild. Ersetzt
     * PreviewView.bitmap für den Nachtmodus: das kopierte alle 1,5 s die ganze Vorschau auf dem RenderThread
     * (Michelle 0.8.21: copySurfaceInto 18–33 ms).
     */
    @Volatile var helligkeit = -1f
        private set
    @Volatile var bildNr = 0
        private set
    private var fbo = 0
    private val pixel: ByteBuffer = ByteBuffer.allocateDirect(MESS_B * MESS_H * 4).order(ByteOrder.nativeOrder())

    /**
     * Messpunkt für den fortlaufenden Belichtungsangleich (dff314f9, Olaf: „wir brauchen hier kontinuierlichen angleich,
     * wie bei apple“): x, y, Radius in Pixeln der Vorschau; null = aus. [spotHelligkeit] 0…1 dort, −1 = keine Messung.
     */
    @Volatile var messPunkt: FloatArray? = null
    @Volatile var spotHelligkeit = -1f
        private set
    private val ansichtZuPufferLetzte = Matrix()
    private var abbildungGueltig = false
    private var letzteBreite = 1
    private var letzteHoehe = 1

    /** Stil (K11) als Farbmatrix für den ganzen Sucher; vorher RenderEffect auf der TextureView. */
    @Volatile private var stil: FloatArray? = null

    // ---------- Standbild beim Neubinden (21eee3a7, Olaf: „wenn ich die auflösung ändere braucht das umschalten zu lange“) ----------
    // Der Treiber braucht für eine neue Sitzung ≈ 0,3–0,5 s. Wie am iPhone bleibt so lange das letzte Bild weichgezeichnet
    // stehen und blendet dann über das neue Livebild aus.
    private var standTex = 0
    private var standFbo = 0
    private var standB = 0
    private var standH = 0
    private var stand = 0
    /** 0 = aus, 1 = wartet auf das erste Bild des neuen Stroms, 2 = blendet aus (seit [standAusSeit]). */
    private var standPhase = 0
    private var standAusSeit = 0L
    private var standSeit = 0L

    /**
     * Meldet das erste tatsächlich gezeichnete Bild eines neuen Eingangs (nach dem Neubinden). STREAMING kam früher, die
     * SurfaceView zeigte das Bild erst danach – der Übergang blendete über dem leeren Sucher aus (Michelle 0.8.51).
     */
    @Volatile var neuerStromBild: (() -> Unit)? = null
    /** Sensoruhr der Hauptkamera → Systemuhr (5fd168ac: Porträt sucht damit das passende Weitwinkelbild). */
    val uhr = Uhrabgleich()
    private var gemeldetFuer: SurfaceTexture? = null

    /** Kartendrehung beim Kamerawechsel (wie am iPhone), sonst nur Unschärfe und Zoom. */
    @Volatile private var standDrehen = false

    /** Vor dem Neubinden: das letzte Sucherbild einfrieren; [drehen] = Kamerawechsel. */
    fun standbildMerken(drehen: Boolean = false) = handler.post {
        standDrehen = drehen
        val aus = ausgaben.entries.firstOrNull { (it.key.targets and CameraEffect.PREVIEW) != 0 } ?: return@post
        if (eingang == null || durch == 0) return@post
        if (stand == 0) stand = programm(ECKEN, STANDBILD)
        if (stand == 0) return@post
        val b = (aus.key.size.width / 4).coerceAtLeast(16)
        val h = (aus.key.size.height / 4).coerceAtLeast(16)
        if (!EGL14.eglMakeCurrent(display, leer, leer, kontext)) return@post
        if (standTex == 0 || b != standB || h != standH) {
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); standTex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, standTex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, b, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            val f = IntArray(1); GLES20.glGenFramebuffers(1, f, 0); standFbo = f[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, standFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, standTex, 0)
            standB = b; standH = h
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, standFbo)
        GLES20.glViewport(0, 0, b, h)
        GLES20.glUseProgram(durch)
        viereck(durch)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        standPhase = 1
        standSeit = android.os.SystemClock.uptimeMillis()
        handler.post(standZeigen)
    }

    /** Solange der neue Strom noch kein Bild hat: das Standbild in alle Ausgaben, alle 33 ms (auch in neu angelegte). */
    private val standZeigen: Runnable = object : Runnable {
        override fun run() {
            if (standPhase != 1) return
            // Sicherung: kommt binnen 3 s kein neuer Strom, nicht ewig das Standbild zeigen
            if (android.os.SystemClock.uptimeMillis() - standSeit > 3000) { standPhase = 0; return }
            for ((ausgabe, egl) in ausgaben) {
                if (!EGL14.eglMakeCurrent(display, egl, egl, kontext)) continue
                GLES20.glViewport(0, 0, ausgabe.size.width, ausgabe.size.height)
                standZeichnen(1f, mischen = false)
                EGL14.eglSwapBuffers(display, egl)
            }
            handler.postDelayed(this, 16)
        }
    }

    /**
     * Fortschritt der Bewegung seit dem Einfrieren: in 400 ms auf 1, danach langsam weiter (nie ein starres Bild, bis das
     * neue Bild da ist – Michelle 0.8.49: das weiche Bild stand ≈ 1 s still).
     */
    private fun standBewegung(): Float {
        val ms = (android.os.SystemClock.uptimeMillis() - standSeit).toFloat()
        val t = (ms / 400f).coerceIn(0f, 1f)
        return 1f - (1f - t) * (1f - t) + ((ms - 400f).coerceAtLeast(0f) / 1000f) * 0.6f
    }

    private fun standZeichnen(alpha: Float, mischen: Boolean) {
        GLES20.glUseProgram(stand)
        val ort = GLES20.glGetAttribLocation(stand, "aOrt")
        val tex = GLES20.glGetAttribLocation(stand, "aUv")
        GLES20.glEnableVertexAttribArray(ort)
        GLES20.glVertexAttribPointer(ort, 2, GLES20.GL_FLOAT, false, 0, ecken)
        GLES20.glEnableVertexAttribArray(tex)
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(stand, "uTex"), 1, false, EINHEIT, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, standTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(stand, "uStand"), 2)
        // Olaf: „kurzer weichzeichner und dann kommt das neue bild aus der weichzeichnung rein“ – Unschärfe 1,5 → 5 Texel,
        // Zoom bis 4 %, laufend während des Wartens
        val b = standBewegung()
        val weite = (1.5f + 3.5f * b).coerceAtMost(9f)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(stand, "uSchritt"), weite / standB, weite / standH)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(stand, "uSkala"), 1f + 0.04f * b.coerceAtMost(2.5f))
        // Kamerawechsel: Karte dreht um die senkrechte Achse, bis ≈ 75° und langsam weiter (nie ganz auf die Kante)
        val winkel = if (standDrehen) (Math.toRadians((75.0 * b.coerceAtMost(1f)) + 10.0 * (b - 1f).coerceIn(0f, 1f))).toFloat() else 0f
        GLES20.glUniform1f(GLES20.glGetUniformLocation(stand, "uDrehung"), winkel)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(stand, "uAlpha"), alpha)
        if (mischen) { GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA) }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (mischen) GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    // ---------- Doppelaufnahme (K16): Frontkamera als Bild im Bild, in Sucher und Video ----------
    /** Bild im Bild in Pixeln der Vorschau: links, oben, rechts, unten, Eckenradius; null = aus. */
    @Volatile var bildImBild: FloatArray? = null
    private var frontTex = 0
    private var frontSt: SurfaceTexture? = null
    private val frontStM = FloatArray(16)
    private var frontLage = 270
    private var frontNeu = false
    private var pip = 0

    /** Legt die Eingangsfläche für die Frontkamera an (auf dem GL-Faden) und gibt sie an [fertig]. */
    fun frontStarten(breite: Int, hoehe: Int, lage: Int, fertig: (Surface) -> Unit) = handler.post {
        if (!bereit()) return@post
        EGL14.eglMakeCurrent(display, leer, leer, kontext)
        if (frontTex == 0) {
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            frontTex = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, frontTex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        if (pip == 0) pip = programm(ECKEN, BILD_IM_BILD)
        frontLage = lage
        frontSt?.release()
        val st = SurfaceTexture(frontTex).apply {
            setDefaultBufferSize(breite, hoehe)
            setOnFrameAvailableListener({ frontNeu = true }, handler)
        }
        frontSt = st
        fertig(Surface(st))
    }

    fun frontStoppen() = handler.post {
        frontSt?.setOnFrameAvailableListener(null)
        frontSt?.release()
        frontSt = null
    }

    /** Bild-im-Bild-Koordinate (0…1, aufrecht, gespiegelt wie ein Selfie) → Texturkoordinate der Frontkamera. */
    private fun frontMatrix(): FloatArray {
        // aufrecht (u, v nach unten) → Rohbild (Sensorlage) → GL (t nach oben) → SurfaceTexture-Matrix
        fun roh(u0: Float, v0: Float): Pair<Float, Float> {
            val u = 1f - u0   // spiegeln
            return when (frontLage) {
                90 -> v0 to 1f - u
                180 -> 1f - u to 1f - v0
                270 -> 1f - v0 to u
                else -> u to v0
            }
        }
        val (x0, y0) = roh(0f, 0f)
        val (x1, y1) = roh(1f, 0f)
        val (x2, y2) = roh(0f, 1f)
        // Spalten: d/du, d/dv, 0, Ursprung – im GL-Raum (t = 1 − y)
        val a = floatArrayOf(x1 - x0, -(y1 - y0), 0f, 0f, x2 - x0, -(y2 - y0), 0f, 0f, 0f, 0f, 1f, 0f, x0, 1f - y0, 0f, 1f)
        val m = FloatArray(16)
        android.opengl.Matrix.multiplyMM(m, 0, frontStM, 0, a, 0)
        return m
    }

    /** Aufhellung des Sucherbilds (HDR+: der Strom ist unterbelichtet, der Sucher soll normal aussehen). */
    @Volatile var verstaerkung = 1f

    /** [matrix]: android.graphics.ColorMatrix (4 × 5, Versatz 0–255) oder null = unverändert. */
    fun setzeStil(matrix: FloatArray?) { stil = matrix }

    fun setze(flaechen: FloatArray, sensorZuAnsicht: Matrix?, band: Float, staerke: Float, sigma: Float, saettigung: Float) {
        this.flaechen = flaechen
        this.sensorZuAnsicht = sensorZuAnsicht
        werte = floatArrayOf(band, staerke, sigma, saettigung)
    }

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var kontext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var konfig: EGLConfig? = null
    private var leer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var durch = 0
    private var glas = 0
    private var textur = 0
    private var eingang: SurfaceTexture? = null
    private val ausgaben = LinkedHashMap<SurfaceOutput, EGLSurface>()
    private val stMatrix = FloatArray(16)
    private val texMatrix = FloatArray(16)
    private val pufferZuAnsicht = Matrix()
    private val umkehr = Matrix()
    private val m9 = FloatArray(9)
    private val rects = FloatArray(MAX * 4)
    private val radien = FloatArray(MAX)
    private val arten = FloatArray(MAX)
    private val ecken: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        // Ort (x, y) und Texturkoordinate (u, v) eines Vollbild-Vierecks als Streifen
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }
    private val uv: FloatBuffer = ByteBuffer.allocateDirect(4 * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0)
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (!bereit()) { request.willNotProvideSurface(); return }
        val st = SurfaceTexture(textur).apply {
            setDefaultBufferSize(request.resolution.width, request.resolution.height)
            setOnFrameAvailableListener({ zeichnen(it) }, handler)
        }
        val surface = Surface(st)
        eingang = st
        request.provideSurface(surface, ausfuehrer) {
            st.setOnFrameAvailableListener(null)
            if (eingang === st) eingang = null
            st.release()
            surface.release()
        }
    }

    override fun onOutputSurface(ausgabe: SurfaceOutput) {
        if (!bereit()) { ausgabe.close(); return }
        val surface = ausgabe.getSurface(ausfuehrer) {
            ausgaben.remove(ausgabe)?.let { EGL14.eglDestroySurface(display, it) }
            ausgabe.close()
        }
        val egl = EGL14.eglCreateWindowSurface(display, konfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (egl == EGL14.EGL_NO_SURFACE) { ausgabe.close(); return }
        ausgaben[ausgabe] = egl
    }

    private fun zeichnen(st: SurfaceTexture) {
        if (st !== eingang || ausgaben.isEmpty()) {
            runCatching { st.updateTexImage() }
            return
        }
        st.updateTexImage()
        uhr.bild(st.timestamp)
        st.getTransformMatrix(stMatrix)
        // erst ≈ 150 ms nach dem ersten neuen Bild ausblenden: bis dahin schwingt die Belichtung ein (Michelle 0.8.47: das
        // neue Bild kam zu hell und dunkelte sichtbar ab)
        if (standPhase == 1) { standPhase = 2; standAusSeit = android.os.SystemClock.uptimeMillis() + 150 }
        val standAlpha = if (standPhase == 2) (1f - (android.os.SystemClock.uptimeMillis() - standAusSeit) / 220f).coerceIn(0f, 1f) else 0f
        if (standPhase == 2 && standAlpha <= 0f) standPhase = 0
        val fs = frontSt
        if (fs != null && frontNeu && EGL14.eglMakeCurrent(display, leer, leer, kontext)) {
            frontNeu = false
            runCatching { fs.updateTexImage(); fs.getTransformMatrix(frontStM) }
        }
        val bib = bildImBild.takeIf { fs != null && pip != 0 }
        val f = flaechen
        val w = werte
        val s2a = sensorZuAnsicht
        for ((ausgabe, egl) in ausgaben) {
            if (!EGL14.eglMakeCurrent(display, egl, egl, kontext)) continue
            val groesse = ausgabe.size
            GLES20.glViewport(0, 0, groesse.width, groesse.height)
            ausgabe.updateTransformMatrix(texMatrix, stMatrix)
            // Puffer → Vorschau: Glasflächen kennt die Oberfläche nur in Pixeln der Vorschau
            val s2p = runCatching { ausgabe.sensorToBufferTransform }.getOrNull()
            val abgebildet = s2a != null && s2p != null && s2p.invert(umkehr)
            if (abgebildet) {
                pufferZuAnsicht.set(umkehr)
                pufferZuAnsicht.postConcat(s2a)
            }
            // Glas nur im Sucher, nie im Video (Doppelaufnahme zeichnet auch in die Videoausgabe)
            val sucher = (ausgabe.targets and CameraEffect.PREVIEW) != 0
            if (sucher && abgebildet && pufferZuAnsicht.invert(ansichtZuPufferLetzte)) {
                abbildungGueltig = true; letzteBreite = groesse.width; letzteHoehe = groesse.height
            }
            val n = if (sucher && f.isNotEmpty() && glas != 0 && abgebildet) flaechenSetzen(f) else 0
            if (n == 0) {
                GLES20.glUseProgram(durch)
                viereck(durch)
            } else {
                GLES20.glUseProgram(glas)
                viereck(glas)
                pufferZuAnsicht.getValues(m9)
                // android.graphics.Matrix ist zeilenweise, GLSL-mat3 spaltenweise (GLES 2 kennt kein transpose)
                GLES20.glUniformMatrix3fv(
                    GLES20.glGetUniformLocation(glas, "uP2A"), 1, false,
                    floatArrayOf(m9[0], m9[3], m9[6], m9[1], m9[4], m9[7], m9[2], m9[5], m9[8]), 0,
                )
                val ansichtZuPuffer = Matrix().also { pufferZuAnsicht.invert(it) }
                ansichtZuPuffer.getValues(m9)
                GLES20.glUniformMatrix2fv(
                    GLES20.glGetUniformLocation(glas, "uA2P"), 1, false, floatArrayOf(m9[0], m9[3], m9[1], m9[4]), 0,
                )
                GLES20.glUniform2f(GLES20.glGetUniformLocation(glas, "uGroesse"), groesse.width.toFloat(), groesse.height.toFloat())
                GLES20.glUniform4fv(GLES20.glGetUniformLocation(glas, "uRects"), MAX, rects, 0)
                GLES20.glUniform1fv(GLES20.glGetUniformLocation(glas, "uRadien"), MAX, radien, 0)
                GLES20.glUniform1fv(GLES20.glGetUniformLocation(glas, "uArten"), MAX, arten, 0)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(glas, "uAnzahl"), n)
                GLES20.glUniform4f(GLES20.glGetUniformLocation(glas, "uWerte"), w[0], w[1], w[2], w[3])
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            if (bib != null && abgebildet) {
                GLES20.glUseProgram(pip)
                viereck(pip)
                pufferZuAnsicht.getValues(m9)
                GLES20.glUniformMatrix3fv(
                    GLES20.glGetUniformLocation(pip, "uP2A"), 1, false,
                    floatArrayOf(m9[0], m9[3], m9[6], m9[1], m9[4], m9[7], m9[2], m9[5], m9[8]), 0,
                )
                GLES20.glUniform2f(GLES20.glGetUniformLocation(pip, "uGroesse"), groesse.width.toFloat(), groesse.height.toFloat())
                GLES20.glUniform4f(GLES20.glGetUniformLocation(pip, "uPip"), bib[0], bib[1], bib[2], bib[3])
                GLES20.glUniform1f(GLES20.glGetUniformLocation(pip, "uRadius"), bib[4])
                GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(pip, "uFrontM"), 1, false, frontMatrix(), 0)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, frontTex)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(pip, "uFront"), 1)
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GLES20.glDisable(GLES20.GL_BLEND)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            }
            if (standAlpha > 0f && stand != 0 && (ausgabe.targets and CameraEffect.PREVIEW) != 0) standZeichnen(standAlpha, mischen = true)
            EGLExt.eglPresentationTimeANDROID(display, egl, st.timestamp)
            EGL14.eglSwapBuffers(display, egl)
        }
        if (++bildNr % (if (messPunkt != null) 6 else 45) == 0) messen()
        if (gemeldetFuer !== st) { gemeldetFuer = st; neuerStromBild?.invoke() }
    }

    private fun messen() {
        if (fbo == 0) {
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, MESS_B, MESS_H, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            val f = IntArray(1)
            GLES20.glGenFramebuffers(1, f, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0)
            fbo = f[0]
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, MESS_B, MESS_H)
        GLES20.glUseProgram(durch)
        viereck(durch)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        pixel.position(0)
        GLES20.glReadPixels(0, 0, MESS_B, MESS_H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        fun hell(i: Int): Float {
            val r = pixel.get(i * 4).toInt() and 0xFF
            val g = pixel.get(i * 4 + 1).toInt() and 0xFF
            val b = pixel.get(i * 4 + 2).toInt() and 0xFF
            return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }
        var summe = 0f
        for (i in 0 until MESS_B * MESS_H) summe += hell(i)
        helligkeit = summe / (MESS_B * MESS_H)
        // Punkt: Vorschau → Puffer (Pixel, oben links) → Messbild (GL: Zeile 0 unten)
        val mp = messPunkt
        if (mp != null && abbildungGueltig) {
            val pt = floatArrayOf(mp[0], mp[1], mp[0] + mp[2], mp[1])
            ansichtZuPufferLetzte.mapPoints(pt)
            val mx = pt[0] / letzteBreite * MESS_B
            val my = (1f - pt[1] / letzteHoehe) * MESS_H
            val mr = (kotlin.math.hypot(pt[2] - pt[0], pt[3] - pt[1]) / letzteBreite * MESS_B).coerceIn(1.5f, MESS_B / 3f)
            var s = 0f; var n = 0
            for (y in (my - mr).toInt().coerceAtLeast(0)..(my + mr).toInt().coerceAtMost(MESS_H - 1))
                for (x in (mx - mr).toInt().coerceAtLeast(0)..(mx + mr).toInt().coerceAtMost(MESS_B - 1)) {
                    if ((x - mx) * (x - mx) + (y - my) * (y - my) <= mr * mr) { s += hell(y * MESS_B + x); n++ }
                }
            spotHelligkeit = if (n > 0) s / n else -1f
        } else spotHelligkeit = -1f
    }

    private fun flaechenSetzen(f: FloatArray): Int {
        var n = 0
        var i = 0
        while (i + 5 < f.size && n < MAX) {
            rects[n * 4] = f[i]; rects[n * 4 + 1] = f[i + 1]; rects[n * 4 + 2] = f[i + 2]; rects[n * 4 + 3] = f[i + 3]
            radien[n] = f[i + 4]
            arten[n] = f[i + 5]
            n++
            i += 6
        }
        return n
    }

    private fun viereck(p: Int) {
        val ort = GLES20.glGetAttribLocation(p, "aOrt")
        val tex = GLES20.glGetAttribLocation(p, "aUv")
        GLES20.glEnableVertexAttribArray(ort)
        GLES20.glVertexAttribPointer(ort, 2, GLES20.GL_FLOAT, false, 0, ecken)
        GLES20.glEnableVertexAttribArray(tex)
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "uTex"), 1, false, texMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textur)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uBild"), 0)
        val m = stil
        // ColorMatrix zeilenweise (R' = a R + b G + c B + d A + e/255) → GLSL mat4 spaltenweise + Versatz
        val farbe = if (m == null || m.size < 20) EINHEIT else floatArrayOf(
            m[0], m[5], m[10], m[15], m[1], m[6], m[11], m[16], m[2], m[7], m[12], m[17], m[3], m[8], m[13], m[18],
        )
        val k = verstaerkung
        val farbeK = if (k == 1f) farbe else FloatArray(16) { i -> if (i % 4 == 3 && i < 12) farbe[i] else farbe[i] * (if (i >= 12) 1f else k) }
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "uFarbe"), 1, false, farbeK, 0)
        if (m == null || m.size < 20) GLES20.glUniform4f(GLES20.glGetUniformLocation(p, "uVersatz"), 0f, 0f, 0f, 0f)
        else GLES20.glUniform4f(GLES20.glGetUniformLocation(p, "uVersatz"), m[4] / 255f, m[9] / 255f, m[14] / 255f, m[19] / 255f)
    }

    /** EGL und Shader beim ersten Strom; schlägt etwas fehl, bekommt die Vorschau ihr Bild ohne diesen Umweg nicht. */
    private fun bereit(): Boolean {
        if (display != EGL14.EGL_NO_DISPLAY) return durch != 0
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(display, v, 0, v, 1)
        val konfigs = arrayOfNulls<EGLConfig>(1)
        val anzahl = IntArray(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            ),
            0, konfigs, 0, 1, anzahl, 0,
        )
        konfig = konfigs[0] ?: return false
        kontext = EGL14.eglCreateContext(display, konfig, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        leer = EGL14.eglCreatePbufferSurface(display, konfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, leer, leer, kontext)
        durch = programm(ECKEN, DURCH)
        // Glas-Shader darf scheitern (anderer GPU-Treiber): dann läuft die Vorschau ungebrochen weiter
        glas = programm(ECKEN, GLAS)
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        textur = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textur)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        Log.i("LiCam", "Glas-Effekt: Durchgang $durch, Glas $glas")
        return durch != 0
    }

    private fun programm(ecken: String, flaeche: String): Int {
        fun shader(art: Int, quelle: String): Int {
            val s = GLES20.glCreateShader(art)
            GLES20.glShaderSource(s, quelle)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                Log.w("LiCam", "Glas-Shader: " + GLES20.glGetShaderInfoLog(s))
                GLES20.glDeleteShader(s)
                return 0
            }
            return s
        }
        val e = shader(GLES20.GL_VERTEX_SHADER, ecken).takeIf { it != 0 } ?: return 0
        val f = shader(GLES20.GL_FRAGMENT_SHADER, flaeche).takeIf { it != 0 } ?: return 0
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, e)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.w("LiCam", "Glas-Programm: " + GLES20.glGetProgramInfoLog(p))
            return 0
        }
        return p
    }

    companion object {
        private const val MAX = 12
        /** Größe des Messbilds (Helligkeit, Belichtungspunkt). */
        private const val MESS_B = 64
        private const val MESS_H = 48
        private val EINHEIT = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

        private const val ECKEN = """
            attribute vec2 aOrt;
            attribute vec2 aUv;
            uniform mat4 uTex;
            varying vec2 vTex;
            varying vec2 vRoh;
            void main() {
                gl_Position = vec4(aOrt, 0.0, 1.0);
                vTex = (uTex * vec4(aUv, 0.0, 1.0)).xy;
                vRoh = aUv;
            }
        """

        /** Eingefrorenes Sucherbild, weichgezeichnet (3 × 3 in weitem Abstand), mit Deckkraft zum Ausblenden. */
        private const val STANDBILD = """
            precision mediump float;
            uniform sampler2D uStand;
            uniform vec2 uSchritt;
            uniform float uAlpha;
            uniform float uSkala;
            uniform float uDrehung;
            varying vec2 vRoh;
            void main() {
                vec2 p = 0.5 + (vRoh - 0.5) / uSkala;
                // Kartendrehung um die senkrechte Achse: waagrecht gestaucht, mit etwas Perspektive; außerhalb dunkel
                float c = cos(uDrehung);
                float x = (p.x - 0.5) / max(c, 0.05);
                float tiefe = 1.0 + 0.35 * sin(uDrehung) * x;
                p = vec2(0.5 + x, 0.5 + (p.y - 0.5) * tiefe);
                if (p.x < 0.0 || p.x > 1.0 || p.y < 0.0 || p.y > 1.0) { gl_FragColor = vec4(0.0, 0.0, 0.0, uAlpha); return; }
                vec3 c = vec3(0.0);
                for (int u = -1; u <= 1; u++) for (int w = -1; w <= 1; w++)
                    c += texture2D(uStand, p + vec2(float(u), float(w)) * uSchritt).rgb;
                gl_FragColor = vec4(c / 9.0, uAlpha);
            }
        """

        /** Frontkamera im abgerundeten Rechteck mit heller Kante (Doppelaufnahme, K16). */
        private const val BILD_IM_BILD = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES uFront;
            uniform mat3 uP2A;
            uniform vec2 uGroesse;
            uniform vec4 uPip;
            uniform float uRadius;
            uniform mat4 uFrontM;
            varying vec2 vRoh;
            float kasten(vec2 p, vec2 h, float r) {
                vec2 q = abs(p) - h + r;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }
            void main() {
                vec2 a = (uP2A * vec3(vRoh.x * uGroesse.x, (1.0 - vRoh.y) * uGroesse.y, 1.0)).xy;
                vec2 h = (uPip.zw - uPip.xy) * 0.5;
                float d = kasten(a - (uPip.xy + h), h, uRadius);
                if (d > 1.0) discard;
                vec2 l = (a - uPip.xy) / (uPip.zw - uPip.xy);
                vec3 c = texture2D(uFront, (uFrontM * vec4(l, 0.0, 1.0)).xy).rgb;
                c = mix(c, vec3(1.0), smoothstep(-2.5, -0.5, d) * 0.55);
                gl_FragColor = vec4(c, 1.0 - smoothstep(0.0, 1.0, d));
            }
        """

        private const val DURCH = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uBild;
            uniform mat4 uFarbe;
            uniform vec4 uVersatz;
            varying vec2 vTex;
            void main() { gl_FragColor = clamp(uFarbe * texture2D(uBild, vTex) + uVersatz, 0.0, 1.0); }
        """

        /**
         * Je Bildpunkt: liegt er (in Pixeln der Vorschau) in einer Glasfläche, holt das Randband das Bild von innen
         * heran wie LiLaunch (Blender-Kurve, Olaf 23.10.: Band 11,6 pt, Mitte 1 : 1), darunter fast klare Unschärfe
         * nach iOS 27 (σ 1,25 pt) und Kyants Sättigung 1,5. Außerhalb unverändert.
         */
        private const val GLAS = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES uBild;
            uniform mat4 uTex;
            uniform mat3 uP2A;
            uniform mat2 uA2P;
            uniform vec2 uGroesse;
            uniform vec4 uRects[12];
            uniform float uRadien[12];
            uniform float uArten[12];
            uniform int uAnzahl;
            uniform vec4 uWerte;
            uniform mat4 uFarbe;
            uniform vec4 uVersatz;
            varying vec2 vTex;
            varying vec2 vRoh;

            float kasten(vec2 p, vec2 h, float r) {
                vec2 q = abs(p) - h + r;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            vec4 hol(vec2 roh) { return clamp(uFarbe * texture2D(uBild, (uTex * vec4(roh, 0.0, 1.0)).xy) + uVersatz, 0.0, 1.0); }

            // Versatz in Pixeln der Vorschau → Rohkoordinate des Puffers (y nach oben)
            vec2 roh(vec2 dv) {
                vec2 dp = uA2P * dv;
                return vec2(dp.x, -dp.y) / uGroesse;
            }

            void main() {
                vec2 a = (uP2A * vec3(vRoh.x * uGroesse.x, (1.0 - vRoh.y) * uGroesse.y, 1.0)).xy;
                for (int i = 0; i < 12; i++) {
                    if (i >= uAnzahl) break;
                    vec4 R = uRects[i];
                    if (a.x < R.x || a.y < R.y || a.x > R.z || a.y > R.w) continue;
                    vec2 h = (R.zw - R.xy) * 0.5;
                    vec2 p = a - (R.xy + h);
                    float r = min(uRadien[i], min(h.x, h.y));
                    float d = kasten(p, h, r);
                    if (d >= 0.0) continue;
                    float b = min(uWerte.x, min(h.x, h.y));
                    float t = clamp(-d / b, 0.0, 1.0);
                    vec2 g = vec2(
                        kasten(p + vec2(1.0, 0.0), h, r) - kasten(p - vec2(1.0, 0.0), h, r),
                        kasten(p + vec2(0.0, 1.0), h, r) - kasten(p - vec2(0.0, 1.0), h, r));
                    vec2 n = g / max(length(g), 1e-4);
                    float k = (1.0 - t) * (1.0 - t);
                    if (uArten[i] > 0.5) {
                        // Blatt (Werkzeugmenü; Michelle am iPhone, ••• › Blitz): stark weich, wie verkleinert,
                        // Kontrast × 0,25, Helligkeit 191 → 108; Kante scharf, keine Linse
                        // 3 × 3 statt 5 × 5 (Michelle 0.8.40: Menü GPU-gebunden, 90. Perz. 27 ms); bei Kontrast × 0,25
                        // ist der gröbere Weichzeichner nicht zu sehen
                        vec2 bx = roh(vec2(uWerte.z * 7.0, 0.0));
                        vec2 by = roh(vec2(0.0, uWerte.z * 7.0));
                        // 5 Abtastungen (Mitte + Diagonalen, bilinear); Michelle 0.8.41: Menü weiter knapp GPU-gebunden
                        vec4 s = hol(vRoh) + hol(vRoh + bx + by) + hol(vRoh + bx - by) + hol(vRoh - bx + by) + hol(vRoh - bx - by);
                        s /= 5.0;
                        // × 0,97: die Tönung der Oberfläche (22 % Schwarz) dunkelt danach noch auf × 0,56 (191 → 108)
                        gl_FragColor = vec4((0.5 + (s.rgb - 0.5) * 0.25) * 0.97, 1.0);
                        return;
                    }
                    vec2 mitte = vRoh + roh(-n * uWerte.y * k);
                    // 3 × 3 bilinear in 1,41 σ Abstand mit 1-2-1-Gewichten ≈ Gauß mit σ
                    vec2 sx = roh(vec2(uWerte.z * 1.41, 0.0));
                    vec2 sy = roh(vec2(0.0, uWerte.z * 1.41));
                    vec4 c = hol(mitte) * 4.0
                        + (hol(mitte + sx) + hol(mitte - sx) + hol(mitte + sy) + hol(mitte - sy)) * 2.0
                        + hol(mitte + sx + sy) + hol(mitte + sx - sy) + hol(mitte - sx + sy) + hol(mitte - sx - sy);
                    c /= 16.0;
                    float l = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
                    gl_FragColor = vec4(clamp(mix(vec3(l), c.rgb, uWerte.w), 0.0, 1.0), 1.0);
                    return;
                }
                gl_FragColor = clamp(uFarbe * texture2D(uBild, vTex) + uVersatz, 0.0, 1.0);
            }
        """
    }
}
