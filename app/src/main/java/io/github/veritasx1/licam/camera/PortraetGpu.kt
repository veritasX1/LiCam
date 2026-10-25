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
 * Abstand der Nähe zum Fokus wächst ([staerke] = „Tiefe anpassen“, 0 … 1). Gesammelt wird über eine Scheibe aus 48
 * Punkten; ein Punkt zählt nur, wenn sein eigener Kreis bis zur Mitte reicht – so verschmiert das scharfe Motiv
 * nicht in den Hintergrund. Gibt null zurück, wenn die GPU nicht mitspielt.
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
            val maxTex = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, it, 0) }[0]
            if (b > maxTex || h > maxTex) return null
            val p = programm() ?: return null
            GLES20.glUseProgram(p)
            val tex = IntArray(3).also { GLES20.glGenTextures(3, it, 0) }
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            filter(GLES20.GL_LINEAR)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bild, 0)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uBild"), 0)
            // Nähe als Graustufe, bilinear vergrößert
            val t = ByteBuffer.allocateDirect(tiefe.breite * tiefe.hoehe * 4).order(ByteOrder.nativeOrder())
            for (v in tiefe.naehe) { val g = (v * 255f).toInt().coerceIn(0, 255).toByte(); t.put(g); t.put(g); t.put(g); t.put(-1) }
            t.position(0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[1])
            filter(GLES20.GL_LINEAR)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tiefe.breite, tiefe.hoehe, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, t)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTiefe"), 1)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[2])
            filter(GLES20.GL_NEAREST)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, b, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            val fbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[2], 0)
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) return null

            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uGroesse"), b.toFloat(), h.toFloat())
            GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uFokus"), tiefe.fokus)
            // größter Kreis ≈ 1,6 % der langen Kante (Blende ≈ f/2,8 am iPhone), mit „Tiefe anpassen“ 0 … 2,2 %
            GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uMaxR"), maxOf(b, h) * (0.004f + 0.018f * staerke.coerceIn(0f, 1f)))
            val ecken = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
            val ort = GLES20.glGetAttribLocation(p, "aOrt")
            GLES20.glEnableVertexAttribArray(ort)
            GLES20.glVertexAttribPointer(ort, 2, GLES20.GL_FLOAT, false, 0, ecken)
            GLES20.glViewport(0, 0, b, h)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            val puffer = ByteBuffer.allocateDirect(b * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, b, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, puffer)
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return null
            puffer.position(0)
            return Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(puffer) }
        } catch (e: Throwable) {
            Log.w("LiCam", "Porträt GPU", e)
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
            if (ok[0] == 0) { Log.w("LiCam", "Porträt-Shader: " + GLES20.glGetShaderInfoLog(s)); return null }
            return s
        }
        val e = shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 aOrt; void main() { gl_Position = vec4(aOrt, 0.0, 1.0); }") ?: return null
        val f = shader(GLES20.GL_FRAGMENT_SHADER, UNSCHAERFE) ?: return null
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, e)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1).also { GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, it, 0) }
        return if (ok[0] == 0) null else p
    }

    private const val UNSCHAERFE = """
        precision highp float;
        uniform sampler2D uBild;
        uniform sampler2D uTiefe;
        uniform vec2 uGroesse;
        uniform float uFokus;
        uniform float uMaxR;

        float kreis(vec2 uv) {
            float d = abs(texture2D(uTiefe, uv).r - uFokus);
            // kleine Abweichungen bleiben scharf (Motiv), dann weich ansteigend
            return uMaxR * smoothstep(0.06, 0.45, d);
        }

        void main() {
            vec2 uv = gl_FragCoord.xy / uGroesse;
            float r = kreis(uv);
            vec4 mitte = texture2D(uBild, uv);
            if (r < 0.75) { gl_FragColor = mitte; return; }
            vec3 summe = mitte.rgb;
            float gewicht = 1.0;
            // Vogel-Scheibe, 48 Punkte, Goldener Winkel
            for (int i = 1; i < 48; i++) {
                float fi = float(i);
                float rr = sqrt(fi / 48.0) * r;
                float a = fi * 2.39996;
                vec2 o = vec2(cos(a), sin(a)) * rr;
                vec2 q = uv + o / uGroesse;
                float rq = kreis(q);
                // nur Punkte, deren eigener Kreis bis hierher reicht
                float w = smoothstep(rr - 1.5, rr + 0.5, rq);
                vec3 c = texture2D(uBild, q).rgb;
                // Lichter etwas betonen (Bokeh)
                float l = dot(c, vec3(0.299, 0.587, 0.114));
                w *= 1.0 + 3.0 * max(l - 0.85, 0.0);
                summe += c * w;
                gewicht += w;
            }
            gl_FragColor = vec4(summe / gewicht, 1.0);
        }
    """
}
