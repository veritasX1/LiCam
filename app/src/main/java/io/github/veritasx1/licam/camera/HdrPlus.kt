package io.github.veritasx1.licam.camera

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.util.Log
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * HDR+ ohne KI (f0faeb77; Hasinoff et al. 2016, Apple US 9262684/9491360, Michelles Recherche): mehrere gleich und
 * leicht unterbelichtete Bilder aus dem [HdrPuffer] werden zu einem rauscharmen Bild verrechnet und danach aus
 * synthetischen Belichtungen fusioniert.
 * 1. Referenz = das schärfste Bild (US 9491360), die anderen per globaler Verschiebung darauf ausgerichtet.
 * 2. Robuster Merge je Bildpunkt: ein anderes Bild zählt nur, wo es zur Referenz passt (Abweichung im Rahmen des
 *    Rauschens), sonst gilt die Referenz allein – bewegte Hände erzeugen so keine Geister (US 9262684).
 * 3. Fusion (Mertens) aus 1×, 2^(1/2,2)× und 2^(2/2,2)× der Unterbelichtung; Gewichte in kleiner Auflösung.
 * Rechnet in einem GPU-Durchgang direkt aus YUV; gibt null zurück, wenn etwas nicht geht.
 */
object HdrPlus {
    /** Kleine Auflösung für Ausrichtung, Schärfe und Gewichte (Michelle 0.8.27: mit 512 dauerte das Ausrichten 1,8–4,9 s). */
    private const val KLEIN = 256

    class Ergebnis(val bild: Bitmap, val drehung: Int)

    private class Rahmen(val b: Int, val h: Int, val y: ByteBuffer, val uv: ByteBuffer, val klein: FloatArray)

    fun verrechnen(eingang: List<ImageProxy>, zuschnitt: android.graphics.Rect?): Ergebnis? {
        if (eingang.isEmpty()) return null
        val t0 = android.os.SystemClock.elapsedRealtime()
        val drehung = eingang.last().imageInfo.rotationDegrees
        val b = eingang[0].width
        val h = eingang[0].height
        val faktor = max(b, h).toFloat() / KLEIN
        val kb = (b / faktor).roundToInt().coerceAtLeast(8)
        val kh = (h / faktor).roundToInt().coerceAtLeast(8)
        // Ebenen dicht kopieren (GLES 2 kennt keine Zeilenlänge) und die Kamerapuffer sofort freigeben
        val rahmen = eingang.mapNotNull { im ->
            try {
                if (im.width != b || im.height != h) null else rahmen(im, kb, kh)
            } finally {
                im.close()
            }
        }
        if (rahmen.isEmpty()) return null
        val t1 = android.os.SystemClock.elapsedRealtime()
        // Referenz: das schärfste Bild (Summe der Gradienten im kleinen Bild)
        val ref = rahmen.indices.maxByOrNull { schaerfe(rahmen[it].klein, kb, kh) } ?: 0
        // je Bild parallel
        val versatz = rahmen.indices.map { i ->
            java.util.concurrent.CompletableFuture.supplyAsync {
                if (i == ref) 0 to 0 else suche(rahmen[ref].klein, rahmen[i].klein, kb, kh).let { (dx, dy) -> (dx * faktor).roundToInt() to (dy * faktor).roundToInt() }
            }
        }.map { it.get() }
        val gewichte = gewichte(rahmen[ref].klein, kb, kh)
        val t2 = android.os.SystemClock.elapsedRealtime()
        // Rauschen grob aus der Referenz (Median der Absolutdifferenz benachbarter Punkte)
        val rauschen = rauschen(rahmen[ref].klein, kb, kh)
        val reihenfolge = listOf(ref) + rahmen.indices.filter { it != ref }
        // Kachelvergleich gegen Geister (Michelle 0.8.29, Olafs Hand: blasse Umrisse, Doppelkanten)
        val kleinVersatz = rahmen.indices.map { i -> (versatz[i].first / faktor).roundToInt() to (versatz[i].second / faktor).roundToInt() }
        val (tb, th, kacheln) = kacheln(rahmen[ref].klein, reihenfolge.drop(1).map { rahmen[it].klein to kleinVersatz[it] }, kb, kh, rauschen)
        val bild = gpu(reihenfolge.map { rahmen[it] }, reihenfolge.map { versatz[it] }, gewichte, kb, kh, faktor, rauschen, kacheln, tb, th) ?: return null
        val t3 = android.os.SystemClock.elapsedRealtime()
        Log.i("LiCam-Tempo", "HDR+: ${rahmen.size} Bilder ${b}×$h, kopieren ${t1 - t0} ms, ausrichten ${t2 - t1} ms, GPU ${t3 - t2} ms, Referenz $ref, Versatz $versatz, Rauschen ${"%.3f".format(rauschen)}")
        val fertig = zuschnitt?.takeIf { it.width() in 1 until b || it.height() in 1 until h }?.let { z ->
            Bitmap.createBitmap(bild, z.left.coerceIn(0, b - 1), z.top.coerceIn(0, h - 1),
                z.width().coerceAtMost(b - z.left), z.height().coerceAtMost(h - z.top)).also { if (it !== bild) bild.recycle() }
        } ?: bild
        return Ergebnis(fertig, drehung)
    }

    private fun rahmen(im: ImageProxy, kb: Int, kh: Int): Rahmen {
        val b = im.width
        val h = im.height
        val py = im.planes[0]
        val y = ByteBuffer.allocateDirect(b * h)
        val quelleY = py.buffer
        val zeile = ByteArray(b)
        for (r in 0 until h) {
            quelleY.position(r * py.rowStride)
            quelleY.get(zeile, 0, min(b, quelleY.remaining()))
            y.put(zeile)
        }
        y.position(0)
        // UV verschränkt (U, V) in halber Auflösung, gleich ob die Kamera NV12/NV21 oder planar liefert
        val pu = im.planes[1]
        val pv = im.planes[2]
        val ub = b / 2
        val uh = h / 2
        val uv = ByteBuffer.allocateDirect(ub * uh * 2)
        val u = pu.buffer
        val v = pv.buffer
        val verschraenkt = pu.pixelStride == 2 && pv.pixelStride == 2 && pu.rowStride == pv.rowStride
        if (verschraenkt && pu.buffer.limit() >= 2) {
            // NV12-artig: U V U V … liegt schon so im U-Puffer – je Zeile ein Block (Michelle 0.8.27: Punkt für Punkt 0,65–1,3 s)
            val zeileUV = ByteArray(ub * 2)
            for (r in 0 until uh) {
                u.position(r * pu.rowStride)
                val n = min(ub * 2, u.remaining())
                u.get(zeileUV, 0, n)
                if (n < ub * 2) { zeileUV[ub * 2 - 1] = v.get(min(v.limit() - 1, r * pv.rowStride + (ub - 1) * 2)) }
                uv.put(zeileUV)
            }
        } else {
            for (r in 0 until uh) for (c in 0 until ub) {
                val iu = r * pu.rowStride + c * pu.pixelStride
                val iv = r * pv.rowStride + c * pv.pixelStride
                uv.put(if (iu < u.limit()) u.get(iu) else 128.toByte())
                uv.put(if (iv < v.limit()) v.get(iv) else 128.toByte())
            }
        }
        uv.position(0)
        // kleine Helligkeit für Ausrichtung, Schärfe und Gewichte
        val klein = FloatArray(kb * kh)
        for (j in 0 until kh) for (i in 0 until kb) {
            val sx = (i * b / kb).coerceIn(0, b - 1)
            val sy = (j * h / kh).coerceIn(0, h - 1)
            klein[j * kb + i] = (y.get(sy * b + sx).toInt() and 0xFF) / 255f
        }
        return Rahmen(b, h, y, uv, klein)
    }

    /** Kantenlänge einer Kachel im kleinen Bild (256 breit → ≈ 50 Punkte im vollen Bild). */
    private const val KACHEL = 4

    /**
     * Kachelweise: Wie gut passt jedes andere Bild zur Referenz? Mittlere Absolutabweichung der Helligkeit je Kachel
     * gegen das, was Rauschen allein ergäbe (√2·σ·0,8). Ab 1,3-fach weich auf 0, ab 2-fach ganz die Referenz; danach
     * auf die Nachbarkacheln ausgedehnt (lieber zu oft die Referenz) und weichgezeichnet. RGB = Bild 1…3.
     */
    private fun kacheln(ref: FloatArray, andere: List<Pair<FloatArray, Pair<Int, Int>>>, w: Int, h: Int, rauschen: Float): Triple<Int, Int, ByteBuffer> {
        val tb = (w + KACHEL - 1) / KACHEL
        val th = (h + KACHEL - 1) / KACHEL
        val erwartet = 1.13f * rauschen
        val gewichte = andere.map { (bild, v) ->
            val (dx, dy) = v
            val roh = FloatArray(tb * th) { k ->
                val kx = k % tb; val ky = k / tb
                var s = 0f; var n = 0
                for (y in ky * KACHEL until min(h, ky * KACHEL + KACHEL)) for (x in kx * KACHEL until min(w, kx * KACHEL + KACHEL)) {
                    val xx = (x + dx).coerceIn(0, w - 1); val yy = (y + dy).coerceIn(0, h - 1)
                    s += abs(ref[y * w + x] - bild[yy * w + xx]); n++
                }
                val mad = if (n > 0) s / n else 0f
                val t = ((mad - 1.3f * erwartet) / (0.7f * erwartet)).coerceIn(0f, 1f)
                1f - t * t * (3 - 2 * t)
            }
            // Nachbarn: das kleinste Gewicht im 3 × 3-Umfeld, dann 3 × 3 gemittelt
            val eng = FloatArray(tb * th) { k ->
                val kx = k % tb; val ky = k / tb
                var m = 1f
                for (j in -1..1) for (i in -1..1) m = min(m, roh[(ky + j).coerceIn(0, th - 1) * tb + (kx + i).coerceIn(0, tb - 1)])
                m
            }
            FloatArray(tb * th) { k ->
                val kx = k % tb; val ky = k / tb
                var s = 0f
                for (j in -1..1) for (i in -1..1) s += eng[(ky + j).coerceIn(0, th - 1) * tb + (kx + i).coerceIn(0, tb - 1)]
                s / 9f
            }
        }
        val buf = ByteBuffer.allocateDirect(tb * th * 4).order(ByteOrder.nativeOrder())
        for (k in 0 until tb * th) {
            for (c in 0 until 3) buf.put(((gewichte.getOrNull(c)?.get(k) ?: 0f) * 255f).toInt().coerceIn(0, 255).toByte())
            buf.put(-1)
        }
        buf.position(0)
        android.util.Log.i("LiCam-Tempo", "HDR+: Kacheln ${tb}×$th, auf Referenz zurück: " + gewichte.joinToString { g -> "${(g.count { it < 0.5f } * 100 / g.size)} %" })
        return Triple(tb, th, buf)
    }

    private fun schaerfe(f: FloatArray, w: Int, h: Int): Float {
        var s = 0f
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            s += abs(f[i + 1] - f[i - 1]) + abs(f[i + w] - f[i - w])
        }
        return s
    }

    private fun rauschen(f: FloatArray, w: Int, h: Int): Float {
        val d = ArrayList<Float>((w - 1) * h / 4)
        var y = 0
        while (y < h) { var x = 0; while (x < w - 1) { d += abs(f[y * w + x + 1] - f[y * w + x]); x += 2 }; y += 2 }
        d.sort()
        return (d.getOrElse(d.size / 2) { 0.01f } * 1.48f).coerceIn(0.004f, 0.06f)
    }

    /** Ganzzahlige Verschiebung von [b] gegen [a] (±12 im kleinen Bild), auf Kantenbildern. */
    private fun suche(a: FloatArray, b: FloatArray, w: Int, h: Int): Pair<Int, Int> {
        fun kanten(f: FloatArray) = FloatArray(w * h).also { k ->
            for (y in 1 until h - 1) for (x in 1 until w - 1) { val i = y * w + x; k[i] = abs(f[i + 1] - f[i - 1]) + abs(f[i + w] - f[i - w]) }
        }
        val ka = kanten(a)
        val kb2 = kanten(b)
        val r = 8
        fun kosten(dx: Int, dy: Int, schritt: Int): Float {
            var s = 0f
            var y = r
            while (y < h - r) { var x = r; while (x < w - r) { s += abs(ka[y * w + x] - kb2[(y + dy) * w + x + dx]); x += schritt }; y += schritt }
            return s
        }
        // grob (jeder 2. Versatz, jeder 4. Punkt), dann fein um den besten
        var best = Float.MAX_VALUE
        var bx = 0; var by = 0
        var dy = -r
        while (dy <= r) { var dx = -r; while (dx <= r) { val s = kosten(dx, dy, 4); if (s < best) { best = s; bx = dx; by = dy }; dx += 2 }; dy += 2 }
        best = Float.MAX_VALUE
        val gx = bx; val gy = by
        for (fy in (gy - 1).coerceAtLeast(-r)..(gy + 1).coerceAtMost(r)) for (fx in (gx - 1).coerceAtLeast(-r)..(gx + 1).coerceAtMost(r)) {
            val s = kosten(fx, fy, 2)
            if (s < best) { best = s; bx = fx; by = fy }
        }
        return bx to by
    }

    /** Mertens-Gewichte der drei synthetischen Belichtungen (gute Belichtung + Kontrast), weich, normiert; RGB = 1×/1,37×/1,88×. */
    private fun gewichte(y: FloatArray, w: Int, h: Int): ByteBuffer {
        val faktoren = floatArrayOf(1f, Math.pow(2.0, 1 / 2.2).toFloat(), Math.pow(2.0, 2 / 2.2).toFloat())
        val roh = faktoren.map { g ->
            FloatArray(w * h) { i ->
                val v = (y[i] * g).coerceIn(0f, 1f)
                val x = i % w; val yy = i / w
                val kontrast = if (x in 1 until w - 1 && yy in 1 until h - 1)
                    abs(4 * y[i] - y[i - 1] - y[i + 1] - y[i - w] - y[i + w]) * g else 0f
                exp(-((v - 0.5f) * (v - 0.5f)) / (2f * 0.2f * 0.2f)) * (0.3f + kontrast) + 1e-4f
            }
        }
        val weich = roh.map { kastenDreifach(it, w, h, max(2, min(w, h) / 40)) }
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until w * h) {
            val s = weich[0][i] + weich[1][i] + weich[2][i]
            for (k in 0 until 3) buf.put((weich[k][i] / s * 255f).toInt().coerceIn(0, 255).toByte())
            buf.put(-1)
        }
        buf.position(0)
        return buf
    }

    private fun kastenDreifach(f: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        var a = f
        repeat(3) {
            val t = FloatArray(w * h)
            for (y in 0 until h) {
                var s = 0f
                for (x in -r..r) s += a[y * w + x.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    t[y * w + x] = s / (2 * r + 1)
                    s += a[y * w + (x + r + 1).coerceAtMost(w - 1)] - a[y * w + (x - r).coerceAtLeast(0)]
                }
            }
            val u = FloatArray(w * h)
            for (x in 0 until w) {
                var s = 0f
                for (y in -r..r) s += t[y.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    u[y * w + x] = s / (2 * r + 1)
                    s += t[(y + r + 1).coerceAtMost(h - 1) * w + x] - t[(y - r).coerceAtLeast(0) * w + x]
                }
            }
            a = u
        }
        return a
    }

    private fun gpu(rahmen: List<Rahmen>, versatz: List<Pair<Int, Int>>, gewichte: ByteBuffer, kb: Int, kh: Int, faktor: Float, rauschen: Float,
                    kacheln: ByteBuffer, tb: Int, th: Int): Bitmap? {
        val n = min(rahmen.size, 4)
        val b = rahmen[0].b
        val h = rahmen[0].h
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
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            val tex = IntArray(11).also { GLES20.glGenTextures(11, it, 0) }
            for (i in 0 until 4) {
                val r = rahmen[min(i, n - 1)]
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i * 2)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[i * 2])
                filter(GLES20.GL_NEAREST)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, b, h, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, r.y)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uY$i"), i * 2)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i * 2 + 1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[i * 2 + 1])
                filter(GLES20.GL_LINEAR)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, b / 2, h / 2, 0, GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, r.uv)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uUV$i"), i * 2 + 1)
            }
            GLES20.glActiveTexture(GLES20.GL_TEXTURE8)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[8])
            filter(GLES20.GL_LINEAR)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, kb, kh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, gewichte)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uGewichte"), 8)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE10)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[10])
            filter(GLES20.GL_LINEAR)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tb, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, kacheln)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uKacheln"), 10)
            // Kachelraster liegt über dem kleinen Bild: Bildpunkt x → x / (faktor · KACHEL) Kacheln
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uKachelRaster"), faktor * KACHEL * tb, faktor * KACHEL * th)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE9)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[9])
            filter(GLES20.GL_NEAREST)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, b, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            val fbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[9], 0)
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) return null

            val off = FloatArray(8)
            for (i in 0 until 4) { val (dx, dy) = versatz[min(i, n - 1)]; off[i * 2] = dx.toFloat(); off[i * 2 + 1] = dy.toFloat() }
            GLES20.glUniform2fv(GLES20.glGetUniformLocation(p, "uVersatz"), 4, off, 0)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uGroesse"), b.toFloat(), h.toFloat())
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uKlein"), faktor * kb, faktor * kh)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uKleinMitte"), 0.5f / kb, 0.5f / kh)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uAnzahl"), n)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uRauschen"), rauschen)
            val ecken = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
            val ort = GLES20.glGetAttribLocation(p, "aOrt")
            GLES20.glEnableVertexAttribArray(ort)
            GLES20.glVertexAttribPointer(ort, 2, GLES20.GL_FLOAT, false, 0, ecken)
            GLES20.glViewport(0, 0, b, h)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            val puffer = ByteBuffer.allocateDirect(b * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, b, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, puffer)
            val fehler = GLES20.glGetError()
            if (fehler != GLES20.GL_NO_ERROR) { Log.w("LiCam", "HDR+ GPU: GL-Fehler $fehler"); return null }
            puffer.position(0)
            return Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(puffer) }
        } catch (e: Throwable) {
            Log.w("LiCam", "HDR+ GPU", e)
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
            if (ok[0] == 0) { Log.w("LiCam", "HDR+-Shader: " + GLES20.glGetShaderInfoLog(s)); return null }
            return s
        }
        val e = shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 aOrt; void main() { gl_Position = vec4(aOrt, 0.0, 1.0); }") ?: return null
        val f = shader(GLES20.GL_FRAGMENT_SHADER, MISCHEN) ?: return null
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, e)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1).also { GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, it, 0) }
        return if (ok[0] == 0) null else p
    }

    /**
     * Bild 0 ist die Referenz. Je weiteres Bild: Gewicht 1, solange seine Helligkeit (2 × 2 gemittelt) höchstens zwei
     * Rauschbreiten von der Referenz abweicht, bis sechs Breiten weich auf 0. Dann YUV (voller Bereich, BT.601) →
     * RGB und Fusion der drei synthetischen Belichtungen mit den Gewichten aus der kleinen Karte.
     */
    private const val MISCHEN = """
        precision highp float;
        uniform sampler2D uY0; uniform sampler2D uUV0;
        uniform sampler2D uY1; uniform sampler2D uUV1;
        uniform sampler2D uY2; uniform sampler2D uUV2;
        uniform sampler2D uY3; uniform sampler2D uUV3;
        uniform sampler2D uGewichte;
        uniform sampler2D uKacheln;
        uniform vec2 uKachelRaster;
        uniform vec2 uVersatz[4];
        uniform vec2 uGroesse;
        uniform vec2 uKlein;
        uniform vec2 uKleinMitte;
        uniform int uAnzahl;
        uniform float uRauschen;

        vec2 st(vec2 px) { return (clamp(px, vec2(0.0), uGroesse - 1.0) + 0.5) / uGroesse; }
        float y2(sampler2D s, vec2 px) {
            return 0.25 * (texture2D(s, st(px)).r + texture2D(s, st(px + vec2(1.0, 0.0))).r
                + texture2D(s, st(px + vec2(0.0, 1.0))).r + texture2D(s, st(px + vec2(1.0, 1.0))).r);
        }
        void dazu(sampler2D sy, sampler2D suv, vec2 px, float yRef, float kachel, inout vec3 summe, inout float gewicht) {
            float d = abs(y2(sy, px) - yRef);
            // Kachel entscheidet (Bewegung → Referenz), der Punktvergleich fängt Reste ab
            float w = kachel * (1.0 - smoothstep(1.5 * uRauschen, 4.0 * uRauschen, d));
            vec2 uv = texture2D(suv, st(px)).ra;
            summe += vec3(texture2D(sy, st(px)).r, uv) * w;
            gewicht += w;
        }

        void main() {
            vec2 px = floor(gl_FragCoord.xy) + uVersatz[0];
            float yRef = y2(uY0, px);
            vec3 summe = vec3(texture2D(uY0, st(px)).r, texture2D(uUV0, st(px)).ra);
            float gewicht = 1.0;
            vec2 basis = floor(gl_FragCoord.xy);
            vec3 k = texture2D(uKacheln, (basis + uVersatz[0] + 0.5) / uKachelRaster).rgb;
            if (uAnzahl > 1) dazu(uY1, uUV1, basis + uVersatz[1], yRef, k.r, summe, gewicht);
            if (uAnzahl > 2) dazu(uY2, uUV2, basis + uVersatz[2], yRef, k.g, summe, gewicht);
            if (uAnzahl > 3) dazu(uY3, uUV3, basis + uVersatz[3], yRef, k.b, summe, gewicht);
            vec3 yuv = summe / gewicht;
            float y = yuv.x;
            float u = yuv.y - 0.5;
            float v = yuv.z - 0.5;
            vec3 rgb = clamp(vec3(y + 1.402 * v, y - 0.344136 * u - 0.714136 * v, y + 1.772 * u), 0.0, 1.0);
            vec3 w = texture2D(uGewichte, basis / uKlein + uKleinMitte).rgb;
            w /= max(w.r + w.g + w.b, 1e-4);
            vec3 c = clamp(rgb, 0.0, 1.0) * w.r + clamp(rgb * 1.3703, 0.0, 1.0) * w.g + clamp(rgb * 1.8778, 0.0, 1.0) * w.b;
            gl_FragColor = vec4(c, 1.0);
        }
    """
}
