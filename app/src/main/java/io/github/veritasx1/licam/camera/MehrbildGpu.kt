package io.github.veritasx1.licam.camera

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Das Zusammenführen von [Mehrbild] in voller Auflösung auf der GPU (f0faeb77, Michelle 0.8.21: auf der CPU 12–13 s
 * je HDR-Foto). Ausrichtung und Gewichte bleiben wie bisher in kleiner Auflösung auf der CPU; hier wird nur noch je
 * Bildpunkt gewichtet gemischt – in einem Durchgang auf einem eigenen EGL-Kontext, ohne den Sucher zu berühren.
 * Gibt null zurück, wenn etwas nicht geht (zu große Bilder, Treiber); dann rechnet die CPU wie vorher.
 */
internal object MehrbildGpu {
    fun mischen(
        bilder: List<Bitmap>,
        versatz: List<Pair<Int, Int>>,
        gewichte: List<FloatArray>?,
        kb: Int,
        kh: Int,
        faktor: Float,
        nacht: Boolean,
    ): Bitmap? {
        if (bilder.isEmpty() || bilder.size > 4) return null
        val b = bilder[0].width
        val h = bilder[0].height
        if (bilder.any { it.width != b || it.height != h }) return null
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
            val maxTex = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, it, 0) }[0]
            if (b > maxTex || h > maxTex) return null
            val programm = programm() ?: return null
            GLES20.glUseProgram(programm)

            // Bilder als Texturen (Zeile 0 = t 0); Gewichte aller Bilder in einer kleinen RGBA-Textur, Kanal i = Bild i
            val texturen = IntArray(5)
            GLES20.glGenTextures(5, texturen, 0)
            bilder.forEachIndexed { i, bild ->
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texturen[i])
                filter(GLES20.GL_NEAREST)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bild, 0)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(programm, "uBild$i"), i)
            }
            val gw = ByteBuffer.allocateDirect(kb * kh * 4).order(ByteOrder.nativeOrder())
            for (j in 0 until kb * kh) for (i in 0 until 4) {
                val w = if (gewichte == null) (if (i < bilder.size) 1f / bilder.size else 0f) else gewichte.getOrNull(i)?.get(j) ?: 0f
                gw.put((w * 255f).toInt().coerceIn(0, 255).toByte())
            }
            gw.position(0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texturen[4])
            filter(GLES20.GL_LINEAR)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, kb, kh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, gw)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programm, "uGewichte"), 4)

            val ziel = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
            GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ziel)
            filter(GLES20.GL_NEAREST)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, b, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            val fbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, ziel, 0)
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) return null

            val off = FloatArray(8)
            versatz.forEachIndexed { i, (dx, dy) -> if (i < 4) { off[i * 2] = dx.toFloat(); off[i * 2 + 1] = dy.toFloat() } }
            GLES20.glUniform2fv(GLES20.glGetUniformLocation(programm, "uVersatz"), 4, off, 0)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(programm, "uGroesse"), b.toFloat(), h.toFloat())
            // Gewichtskarte: Bildpunkt x liegt bei x / faktor im kleinen Raster (wie Mehrbild.bilinear)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(programm, "uKlein"), faktor * kb, faktor * kh)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(programm, "uKleinMitte"), 0.5f / kb, 0.5f / kh)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programm, "uAnzahl"), bilder.size)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programm, "uNacht"), if (nacht) 1f else 0f)

            val ecken: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
            val ort = GLES20.glGetAttribLocation(programm, "aOrt")
            GLES20.glEnableVertexAttribArray(ort)
            GLES20.glVertexAttribPointer(ort, 2, GLES20.GL_FLOAT, false, 0, ecken)
            GLES20.glViewport(0, 0, b, h)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            val puffer = ByteBuffer.allocateDirect(b * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, b, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, puffer)
            val fehler = GLES20.glGetError()
            if (fehler != GLES20.GL_NO_ERROR) {
                Log.w("LiCam", "Mehrbild GPU: GL-Fehler $fehler")
                return null
            }
            puffer.position(0)
            // ARGB_8888 liegt im Speicher als RGBA – wie glReadPixels
            return Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(puffer) }
        } catch (e: Throwable) {
            Log.w("LiCam", "Mehrbild GPU", e)
            return null
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, flaeche)
            EGL14.eglDestroyContext(display, kontext)
        }
    }

    private fun filter(art: Int) {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, art)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, art)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun programm(): Int? {
        fun shader(art: Int, quelle: String): Int? {
            val s = GLES20.glCreateShader(art)
            GLES20.glShaderSource(s, quelle)
            GLES20.glCompileShader(s)
            val ok = IntArray(1).also { GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, it, 0) }
            if (ok[0] == 0) { Log.w("LiCam", "Mehrbild-Shader: " + GLES20.glGetShaderInfoLog(s)); return null }
            return s
        }
        val e = shader(GLES20.GL_VERTEX_SHADER, ECKEN) ?: return null
        val f = shader(GLES20.GL_FRAGMENT_SHADER, MISCHEN) ?: return null
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, e)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1).also { GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, it, 0) }
        return if (ok[0] == 0) null else p
    }

    private const val ECKEN = """
        attribute vec2 aOrt;
        void main() { gl_Position = vec4(aOrt, 0.0, 1.0); }
    """

    /** Wie die CPU-Schleife in [Mehrbild]: verschobene Bildpunkte, Gewichte bilinear aus der kleinen Karte, Nachtkurve. */
    private const val MISCHEN = """
        precision highp float;
        uniform sampler2D uBild0;
        uniform sampler2D uBild1;
        uniform sampler2D uBild2;
        uniform sampler2D uBild3;
        uniform sampler2D uGewichte;
        uniform vec2 uVersatz[4];
        uniform vec2 uGroesse;
        uniform vec2 uKlein;
        uniform vec2 uKleinMitte;
        uniform int uAnzahl;
        uniform float uNacht;

        vec3 hol(sampler2D s, vec2 px) {
            return texture2D(s, (clamp(floor(px), vec2(0.0), uGroesse - 1.0) + 0.5) / uGroesse).rgb;
        }

        void main() {
            vec2 px = floor(gl_FragCoord.xy);
            vec4 w = texture2D(uGewichte, px / uKlein + uKleinMitte);
            vec3 c = hol(uBild0, px + uVersatz[0]) * w.r + hol(uBild1, px + uVersatz[1]) * w.g;
            float summe = w.r + w.g;
            if (uAnzahl > 2) { c += hol(uBild2, px + uVersatz[2]) * w.b; summe += w.b; }
            if (uAnzahl > 3) { c += hol(uBild3, px + uVersatz[3]) * w.a; summe += w.a; }
            c /= max(summe, 1e-4);
            if (uNacht > 0.5) {
                vec3 g = pow(clamp(c, 0.0, 1.0), vec3(1.0 / 1.35));
                c = g - 0.08 * g * g * (1.0 - g);
            }
            gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
        }
    """
}
