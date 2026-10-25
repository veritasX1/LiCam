package io.github.veritasx1.licam.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * HDR und Nachtmodus ohne KI (K12, Recherche 6 „Exposure Fusion (Mertens)“, „Mehrbild-Stapeln + Ausrichten“).
 * Eingabe sind JPEG-Bilder derselben Szene kurz nacheinander. Erst wird jedes Bild auf das mittlere ausgerichtet:
 * eine ganzzahlige Verschiebung, gesucht auf verkleinerten Kantenbildern, damit verschiedene Belichtungen vergleichbar
 * sind. Dann wird zusammengeführt.
 * - HDR: Gewichte aus guter Belichtung, Sättigung und Kontrast (Mertens) in kleiner Auflösung, weichgezeichnet und beim
 *   vollen Bild bilinear vergrößert – so entstehen keine Kanten zwischen den Belichtungen.
 * - Nacht: Mittelwert der ausgerichteten Bilder (weniger Rauschen), danach eine sanfte Kurve, die Schatten hebt.
 */
object Mehrbild {
    private const val KLEIN = 512

    fun hdr(jpegs: List<ByteArray>): Bitmap? = zusammen(jpegs, nacht = false)

    fun nacht(jpegs: List<ByteArray>): Bitmap? = zusammen(jpegs, nacht = true)

    /**
     * HDR aus einem leicht unterbelichteten Bild (f0faeb77, Michelles Recherche: Apple/HDR+ mischen synthetische
     * Belichtungen statt einer Belichtungsreihe): aus −1 EV entstehen rechnerisch 0 und +1 EV (im Gamma-Raum ×2^(1/2,2)
     * je Blende), dann dieselbe Mertens-Mischung. So schnell wie ein Foto, ohne Geisterbilder; Lichter bleiben, Schatten
     * werden gehoben (rauschen etwas mehr als mit echter Reihe).
     */
    fun hdrAusEinem(jpeg: ByteArray): Bitmap? {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val basis = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        fun heller(blenden: Float): Bitmap {
            val k = Math.pow(2.0, blenden / 2.2).toFloat()
            val aus = Bitmap.createBitmap(basis.width, basis.height, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(aus).drawBitmap(basis, 0f, 0f, android.graphics.Paint().apply {
                colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setScale(k, k, k, 1f) })
            })
            return aus
        }
        val bilder = listOf(basis, heller(1f), heller(2f))
        android.util.Log.i("LiCam-Tempo", "HDR aus einem Bild: entpackt + 2 Belichtungen in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        return zusammenBilder(bilder, nacht = false)
    }

    private fun zusammen(jpegs: List<ByteArray>, nacht: Boolean): Bitmap? {
        if (jpegs.isEmpty()) return null
        val tStart = android.os.SystemClock.elapsedRealtime()
        val bilder = jpegs.mapNotNull { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inMutable = false }) }
        if (bilder.isEmpty()) return null
        android.util.Log.i("LiCam-Tempo", "Mehrbild: ${bilder.size} JPEG entpackt in ${android.os.SystemClock.elapsedRealtime() - tStart} ms")
        return zusammenBilder(bilder, nacht)
    }

    private fun zusammenBilder(bilder: List<Bitmap>, nacht: Boolean): Bitmap? {
        val b = bilder.minOf { it.width }
        val h = bilder.minOf { it.height }
        val referenz = bilder.size / 2
        // Verschiebungen in voller Auflösung
        val faktor = max(b, h).toFloat() / KLEIN
        val kleine = bilder.map { Bitmap.createScaledBitmap(it, (it.width / faktor).roundToInt().coerceAtLeast(8), (it.height / faktor).roundToInt().coerceAtLeast(8), true) }
        val kb = kleine[referenz].width
        val kh = kleine[referenz].height
        val kanten = kleine.map { kantenbild(it) }
        val versatz = kanten.mapIndexed { i, k -> if (i == referenz) 0 to 0 else suche(kanten[referenz], k, kb, kh) }
            .map { (dx, dy) -> (dx * faktor).roundToInt() to (dy * faktor).roundToInt() }

        val gewichte = if (nacht) null else gewichteHdr(kleine, versatz.map { (dx, dy) -> (dx / faktor).roundToInt() to (dy / faktor).roundToInt() }, kb, kh)
        kleine.forEach { it.recycle() }

        // Mischen in voller Auflösung auf der GPU (f0faeb77: auf der CPU 12–13 s); geht das nicht, wie bisher hier
        val t0 = android.os.SystemClock.elapsedRealtime()
        MehrbildGpu.mischen(bilder, versatz, gewichte, kb, kh, faktor, nacht)?.let { fertig ->
            android.util.Log.i("LiCam-Tempo", "Mehrbild GPU ${fertig.width}×${fertig.height} in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            bilder.forEach { it.recycle() }
            return fertig
        }
        android.util.Log.i("LiCam-Tempo", "Mehrbild GPU nicht möglich, CPU")

        val aus = Bitmap.createBitmap(b, h, Bitmap.Config.ARGB_8888)
        val zeilen = bilder.map { IntArray(it.width) }
        val ziel = IntArray(b)
        val n = bilder.size
        for (y in 0 until h) {
            for (i in 0 until n) {
                val sy = (y + versatz[i].second).coerceIn(0, bilder[i].height - 1)
                bilder[i].getPixels(zeilen[i], 0, bilder[i].width, 0, sy, bilder[i].width, 1)
            }
            val ky = y / faktor
            for (x in 0 until b) {
                var r = 0f; var g = 0f; var bl = 0f; var summe = 0f
                val kx = x / faktor
                for (i in 0 until n) {
                    val sx = (x + versatz[i].first).coerceIn(0, bilder[i].width - 1)
                    val p = zeilen[i][sx]
                    val w = if (gewichte == null) 1f else bilinear(gewichte[i], kb, kh, kx, ky)
                    r += w * ((p shr 16) and 0xFF)
                    g += w * ((p shr 8) and 0xFF)
                    bl += w * (p and 0xFF)
                    summe += w
                }
                if (summe <= 0f) summe = 1f
                var rr = r / summe / 255f
                var gg = g / summe / 255f
                var bb = bl / summe / 255f
                if (nacht) { rr = kurve(rr); gg = kurve(gg); bb = kurve(bb) }
                ziel[x] = (0xFF shl 24) or ((rr * 255f).roundToInt().coerceIn(0, 255) shl 16) or
                    ((gg * 255f).roundToInt().coerceIn(0, 255) shl 8) or (bb * 255f).roundToInt().coerceIn(0, 255)
            }
            aus.setPixels(ziel, 0, b, 0, y, b, 1)
        }
        bilder.forEach { it.recycle() }
        return aus
    }

    /** Nacht: Schatten heben, Lichter schonen (Gamma 1/1,35 mit sanfter Schulter). */
    private fun kurve(v: Float): Float {
        val g = v.coerceIn(0f, 1f).pow(1f / 1.35f)
        return g - 0.08f * g * g * (1f - g)
    }

    /** Betrag des Gradienten der Helligkeit – vergleichbar über Belichtungen hinweg. */
    private fun kantenbild(bild: Bitmap): FloatArray {
        val w = bild.width
        val h = bild.height
        val px = IntArray(w * h).also { bild.getPixels(it, 0, w, 0, 0, w, h) }
        val l = FloatArray(w * h) { i -> val p = px[i]; (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)) }
        val mittel = l.average().toFloat().coerceAtLeast(1f)
        val k = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            k[i] = (abs(l[i + 1] - l[i - 1]) + abs(l[i + w] - l[i - w])) / mittel
        }
        return k
    }

    /** Ganzzahlige Verschiebung von [b] gegenüber [a] im Bereich ±12 Pixel (kleine Auflösung), kleinste Abweichung. */
    private fun suche(a: FloatArray, b: FloatArray, w: Int, h: Int): Pair<Int, Int> {
        var best = Float.MAX_VALUE
        var bx = 0; var by = 0
        val r = 12
        for (dy in -r..r) for (dx in -r..r) {
            var s = 0f
            var y = r
            while (y < h - r) {
                var x = r
                while (x < w - r) {
                    s += abs(a[y * w + x] - b[(y + dy) * w + x + dx])
                    x += 2
                }
                y += 2
            }
            if (s < best) { best = s; bx = dx; by = dy }
        }
        return bx to by
    }

    /** Mertens-Gewichte je Bild in kleiner Auflösung, normiert und weichgezeichnet. */
    private fun gewichteHdr(kleine: List<Bitmap>, versatz: List<Pair<Int, Int>>, w: Int, h: Int): List<FloatArray> {
        val roh = kleine.mapIndexed { i, bild ->
            val px = IntArray(bild.width * bild.height).also { bild.getPixels(it, 0, bild.width, 0, 0, bild.width, bild.height) }
            FloatArray(w * h) { j ->
                val x = (j % w + versatz[i].first).coerceIn(0, bild.width - 1)
                val y = (j / w + versatz[i].second).coerceIn(0, bild.height - 1)
                val p = px[y * bild.width + x]
                val r = ((p shr 16) and 0xFF) / 255f
                val g = ((p shr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                fun gut(v: Float) = exp(-((v - 0.5f) * (v - 0.5f)) / (2f * 0.2f * 0.2f))
                val belichtung = gut(r) * gut(g) * gut(b)
                val m = (r + g + b) / 3f
                val saettigung = kotlin.math.sqrt(((r - m) * (r - m) + (g - m) * (g - m) + (b - m) * (b - m)) / 3f)
                belichtung * (0.2f + saettigung) + 1e-4f
            }
        }
        val summe = FloatArray(w * h) { j -> roh.sumOf { it[j].toDouble() }.toFloat() }
        return roh.map { gw ->
            val norm = FloatArray(w * h) { j -> gw[j] / summe[j] }
            weich(norm, w, h, max(2, min(w, h) / 40))
        }
    }

    /** Dreifacher Kastenfilter ≈ Gaußfilter. */
    private fun weich(f: FloatArray, w: Int, h: Int, r: Int): FloatArray {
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

    private fun bilinear(f: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val x0 = x.toInt().coerceIn(0, w - 1)
        val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val a = f[y0 * w + x0] * (1 - fx) + f[y0 * w + x1] * fx
        val c = f[y1 * w + x0] * (1 - fx) + f[y1 * w + x1] * fx
        return a * (1 - fy) + c * fy
    }
}
