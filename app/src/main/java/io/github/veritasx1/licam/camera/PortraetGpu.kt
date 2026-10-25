package io.github.veritasx1.licam.camera

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Unschärfe nach Tiefe für [Portraet] in voller Auflösung auf der GPU. Je Bildpunkt ein Unschärfekreis, der mit dem
 * Abstand der Nähe zum Fokus wächst ([staerke] = „Tiefe anpassen“, 0 … 1). Gesammelt wird in halber Auflösung über eine je Bildpunkt
 * gedrehte Scheibe aus 96 Punkten im linearen Farbraum (Michelles Recherche: Pixel 2/Wadhwa 2018, Schichten von hinten nach vorn) in zwei
 * Schichten: dahinter zählt ein Punkt nur so weit, wie sein Kreis UND der eigene reichen – so verschmiert das scharfe
 * Motiv nicht in den Hintergrund und der Hintergrund nicht über das Motiv; davor liegende Punkte (näher als der
 * eigene) legen sich mit ihrem Flächenanteil darüber – ein unscharfer Vordergrund deckt die scharfe Kante ab, statt
 * an ihr abgeschnitten zu werden. Gibt null zurück, wenn die GPU nicht mitspielt.
 */
internal object PortraetGpu {
    fun unschaerfen(bild: Bitmap, tiefe: Portraet.Tiefe, staerke: Float): Bitmap? {
        val b = bild.width
        val h = bild.height
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (!EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)) return null
        val konfigs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
            ),
            0, konfigs, 0, 1, IntArray(1), 0,
        )
        val konfig = konfigs[0] ?: return null
        val kontext = EGL14.eglCreateContext(display, konfig, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val flaeche = EGL14.eglCreatePbufferSurface(display, konfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        try {
            if (!EGL14.eglMakeCurrent(display, flaeche, flaeche, kontext)) return null
            // Zeiten je Schritt (Michelle 0.8.78: GPU + Auslesen ≈ 0,55–0,6 s, JPEG nur 0,12 s); glFinish nur zum Messen
            val zeiten = ArrayList<Pair<String, Long>>()
            var tz = android.os.SystemClock.elapsedRealtime()
            fun mark(name: String) { GLES20.glFinish(); val j = android.os.SystemClock.elapsedRealtime(); zeiten += name to (j - tz); tz = j }
            val maxTex = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, it, 0) }[0]
            if (b > maxTex || h > maxTex) return null
            val p = programm(UNSCHAERFE) ?: return null
            val pz = programm(ZUSAMMEN) ?: return null
            GLES20.glUseProgram(p)
            val tex = IntArray(4).also { GLES20.glGenTextures(4, it, 0) }
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            filter(GLES20.GL_LINEAR)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bild, 0)
            mark("Start+Hochladen")
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uBild"), 0)
            // Nähe in Rot, in Grün der größte Vordergrund-Kreis der Umgebung (wie weit ein unscharfer Vordergrund
            // hier hereinreichen kann) – bestimmt, ob ein scharfer Punkt trotzdem sammeln muss
            val tb = tiefe.breite
            val th = tiefe.hoehe
            // Michelle 0.8.62: „eher schwach, verkleinert wirkt das Regal fast scharf“ → größter Kreis bei 0,6 ≈ 2,4 % (vorher 1,5 %)
            val maxR = maxOf(b, h) * (0.006f + 0.03f * staerke.coerceIn(0f, 1f))
            val vorne = FloatArray(tb * th) { i -> radiusAnteil(tiefe.naehe[i] - tiefe.fokus, tiefe.zoneVorn) }
            val weite = (maxR * tb / b).toInt() + 1
            val vorneMax = maxFilter(vorne, tb, th, weite)
            val t = ByteBuffer.allocateDirect(tb * th * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until tb * th) {
                t.put((tiefe.naehe[i] * 255f).toInt().coerceIn(0, 255).toByte())
                t.put((vorneMax[i] * 255f).toInt().coerceIn(0, 255).toByte()); t.put(0); t.put(-1)
            }
            t.position(0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[1])
            filter(GLES20.GL_LINEAR)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tb, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, t)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTiefe"), 1)

            val ecken = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
            fun flaecheZeichnen(prog: Int) {
                val ort = GLES20.glGetAttribLocation(prog, "aOrt")
                GLES20.glEnableVertexAttribArray(ort)
                GLES20.glVertexAttribPointer(ort, 2, GLES20.GL_FLOAT, false, 0, ecken)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }
            val fbo = IntArray(2).also { GLES20.glGenFramebuffers(2, it, 0) }
            fun ziel(einheit: Int, t: Int, zb: Int, zh: Int, rahmen: Int): Boolean {
                GLES20.glActiveTexture(einheit)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
                filter(GLES20.GL_LINEAR)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, zb, zh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, rahmen)
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t, 0)
                GLES20.glViewport(0, 0, zb, zh)
                return GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            }

            // 1. Unschärfe in halber Auflösung (Michelle 0.8.63: Wabenmuster aus sichtbaren Einzelscheiben, Unschärfe +
            // JPEG 864 ms): ein Viertel der Bildpunkte, dafür 96 Punkte je Scheibe, je Bildpunkt gedreht
            val hb = (b + 1) / 2
            val hh = (h + 1) / 2
            if (!ziel(GLES20.GL_TEXTURE2, tex[2], hb, hh, fbo[0])) return null
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uGroesse"), hb.toFloat(), hh.toFloat())
            GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uFokus"), tiefe.fokus)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uZoneVorn"), tiefe.zoneVorn)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uZoneHinten"), tiefe.zoneHinten)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uMaxR"), maxR / 2f)
            flaecheZeichnen(p)
            mark("Unschärfe halb")

            // 2. Zusammensetzen in voller Auflösung: scharfe Stellen aus dem Original, weiche aus Schritt 1
            if (!ziel(GLES20.GL_TEXTURE3, tex[3], b, h, fbo[1])) return null
            GLES20.glUseProgram(pz)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(pz, "uBild"), 0)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(pz, "uWeich"), 2)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[2])
            GLES20.glUniform2f(GLES20.glGetUniformLocation(pz, "uGroesse"), b.toFloat(), h.toFloat())
            flaecheZeichnen(pz)
            mark("Zusammensetzen")
            val puffer = ByteBuffer.allocateDirect(b * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, b, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, puffer)
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return null
            mark("Auslesen")
            puffer.position(0)
            return Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888).also {
                it.copyPixelsFromBuffer(puffer)
                mark("Bitmap")
                Log.i("LiCam-Tempo", "Porträt-GPU: " + zeiten.joinToString(", ") { (n, ms) -> "$n $ms ms" })
            }
        } catch (e: Throwable) {
            Log.w("LiCam", "Porträt GPU", e)
            return null
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, flaeche)
            EGL14.eglDestroyContext(display, kontext)
        }
    }

    /** Anteil am größten Kreis für einen Nähe-Abstand zum Fokus nach vorn – wie kreis() im Shader. */
    private fun radiusAnteil(d: Float, zone: Float): Float = ((d - zone) / VORN_RAMPE).coerceIn(0f, 1f)

    /**
     * Nach vorn wächst der Kreis linear mit dem Abstand zur Schärfezone (Physik: Radius ∝ Disparitätsabstand) und erst
     * nach 0,7 ganz – vorher smoothstep über 0,45: was wenige cm vor dem Motiv liegt (Kartonfront, Tisch), war schon
     * fast voll weich (Michelle 0.8.74: Kartonfront 0,15–0,2).
     */
    private const val VORN_RAMPE = 0.7f

    /** Größter Wert im Quadrat ±[r], getrennt nach Zeilen und Spalten. */
    private fun maxFilter(q: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val zw = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (xx in maxOf(0, x - r)..minOf(w - 1, x + r)) m = maxOf(m, q[y * w + xx])
            zw[y * w + x] = m
        }
        val aus = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (yy in maxOf(0, y - r)..minOf(h - 1, y + r)) m = maxOf(m, zw[yy * w + x])
            aus[y * w + x] = m
        }
        return aus
    }

    private fun filter(art: Int) {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, art)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, art)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun programm(quelle: String): Int? {
        fun shader(art: Int, quelle: String): Int? {
            val s = GLES20.glCreateShader(art)
            GLES20.glShaderSource(s, quelle)
            GLES20.glCompileShader(s)
            val ok = IntArray(1).also { GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, it, 0) }
            if (ok[0] == 0) { Log.w("LiCam", "Porträt-Shader: " + GLES20.glGetShaderInfoLog(s)); return null }
            return s
        }
        val e = shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 aOrt; void main() { gl_Position = vec4(aOrt, 0.0, 1.0); }") ?: return null
        val f = shader(GLES20.GL_FRAGMENT_SHADER, quelle) ?: return null
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, e)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1).also { GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, it, 0) }
        return if (ok[0] == 0) null else p
    }

    // Rampe: nach hinten voll ab Nähe-Abstand 0,35, nach vorn flacher (Michelle 0.8.63: Kartonfront, nur wenig näher als
    // die Tasse, zu weich) – wie Wadhwa r = κ·max(0, |d − d_fokus| − d∅); d∅ = Schärfezone aus der Motivspanne
    // (Portraet.motivSpanne), mindestens 0,10 vorn / 0,06 hinten wie bisher
    private const val KREIS = """
        uniform float uZoneVorn;
        uniform float uZoneHinten;
        float kreis(float naehe) {
            float d = naehe - uFokus;
            return uMaxR * (d > 0.0 ? clamp((d - uZoneVorn) / 0.7, 0.0, 1.0) : smoothstep(uZoneHinten, uZoneHinten + 0.29, -d));
        }
    """

    private const val UNSCHAERFE = """
        precision highp float;
        uniform sampler2D uBild;
        uniform sampler2D uTiefe;
        uniform vec2 uGroesse;
        uniform float uFokus;
        uniform float uMaxR;
    """ + KREIS + """
        vec3 linear(vec3 c) { return c * c; }   // Näherung für Gamma 2: billig und für Bokeh ausreichend

        void main() {
            vec2 uv = gl_FragCoord.xy / uGroesse;
            vec4 t = texture2D(uTiefe, uv);
            float n = t.r;
            float r = kreis(n);
            float rVorne = t.g * uMaxR;
            vec4 mitte = texture2D(uBild, uv);
            if (r < 0.375 && rVorne < 0.375) { gl_FragColor = vec4(mitte.rgb, 0.0); return; }
            float R = max(r, rVorne);
            vec3 hinten = linear(mitte.rgb);
            float hintenW = 1.0;
            vec3 vorne = vec3(0.0);
            float vorneA = 0.0;
            float flaeche = R * R / 96.0;
            // je Bildpunkt gedreht: aus dem Wabenmuster wird feines Rauschen
            float dreh = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) * 6.2832;
            // Vogel-Scheibe, 96 Punkte, Goldener Winkel
            for (int i = 1; i < 96; i++) {
                float fi = float(i);
                float rr = sqrt(fi / 96.0) * R;
                float a = fi * 2.39996 + dreh;
                vec2 q = uv + vec2(cos(a), sin(a)) * rr / uGroesse;
                float nq = texture2D(uTiefe, q).r;
                float rq = kreis(nq);
                vec3 c = linear(texture2D(uBild, q).rgb);
                if (nq > n + 0.04 && nq > uFokus + uZoneVorn) {
                    // davor: Flächenanteil seines Kreises, der hier ankommt
                    float w = smoothstep(rr - 1.0, rr + 0.5, rq) * flaeche / max(rq * rq, 0.25);
                    vorne += c * w;
                    vorneA += w;
                } else {
                    // daneben/dahinter: nur so weit, wie sein Kreis und der eigene reichen
                    float w = smoothstep(rr - 1.0, rr + 0.5, min(rq, r));
                    float l = dot(c, vec3(0.299, 0.587, 0.114));
                    w *= 1.0 + 2.0 * max(l - 0.7, 0.0);   // Lichter (linear) etwas betonen
                    hinten += c * w;
                    hintenW += w;
                }
            }
            hinten /= hintenW;
            float A = clamp(vorneA, 0.0, 1.0);
            // s: wie weit dieser Punkt selbst weich ist (in voller Auflösung 0,75 … 2,5 px)
            float s = smoothstep(0.375, 1.25, r);
            vec3 farbe = hinten;
            if (vorneA > 0.0) farbe = mix(hinten, vorne / vorneA, max(A, 1.0 - s));
            gl_FragColor = vec4(sqrt(farbe), max(s, A));
        }
    """

    // Weich (halbe Auflösung, Alpha = Deckung) über das scharfe Original
    private const val ZUSAMMEN = """
        precision highp float;
        uniform sampler2D uBild;
        uniform sampler2D uWeich;
        uniform vec2 uGroesse;
        void main() {
            vec2 uv = gl_FragCoord.xy / uGroesse;
            vec4 w = texture2D(uWeich, uv);
            gl_FragColor = vec4(mix(texture2D(uBild, uv).rgb, w.rgb, w.a), 1.0);
        }
    """
}
