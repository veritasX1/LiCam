package io.github.veritasx1.licam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * Optionale KI fürs Porträt (9a5a9c6a; Olaf 25.10.: ncnn, nur lokal, ab Werk aus, das Modell lädt der Nutzer selbst
 * aus einer eigenen Datei, Bilder verlassen nie das Gerät, LiCam hat kein INTERNET). Zwei Modelle, je ein ncnn-Paar
 * *.ncnn.param + *.ncnn.bin mit fester Eingangsgröße im Dateinamen:
 *  - [tiefe]: Depth Anything V2 Small (Apache-2.0), quadratisch (da2s_364); relative Disparität, groß = nah, die
 *    [Portraet] an die Stereo-Versätze anpasst. Michelle am g84: 364² 486 ms auf den großen Kernen.
 *  - [maske]: MODNet (Apache-2.0, Xenova/modnet), Breite × Höhe (modnet_384x512); Vordergrundmaske 0…1. Olaf 25.10.:
 *    „ja, macht das mit der Personenmaske“ – wie Apples Portrait Effects Matte über der Stereo-Tiefe (WWDC19 260).
 */
object KiTiefe {
    private const val TAG = "LiCam-Tempo"
    private val geladen = runCatching {
        // OpenMP (in ncnn) bindet sich beim ersten parallelen Abschnitt an Kerne; aus einem Pool-Faden von LiCam heraus
        // brach das mit SIGABRT ab (Michelle 0.8.81: __kmp_affinity_initialize → __kmp_fatal). Die Kernwahl macht ncnn
        // selbst (set_cpu_powersave), OpenMP soll sich nicht einmischen
        android.system.Os.setenv("KMP_AFFINITY", "disabled", true)
        android.system.Os.setenv("KMP_WARNINGS", "0", true)
        System.loadLibrary("licamki")
    }.onFailure { Log.w(TAG, "KI: keine native Bibliothek", it) }.isSuccess

    /** Alles Native der KI auf genau einem eigenen Faden – nie im ForkJoinPool (siehe oben). */
    val faden: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "LiCam-KI") }
    private fun <T> aufFaden(arbeit: () -> T): T =
        if (Thread.currentThread().name == "LiCam-KI") arbeit() else faden.submit(java.util.concurrent.Callable { arbeit() }).get()

    @JvmStatic private external fun laden(param: String, bin: String): Long
    @JvmStatic private external fun rechnen(zeiger: Long, rgb: FloatArray, breite: Int, hoehe: Int, aus: FloatArray, kerne: Int, faeden: Int): Boolean
    @JvmStatic private external fun freigeben(zeiger: Long)

    val tiefe = Modell("tiefe", maske = false)
    val maske = Modell("maske", maske = true)

    class Modell internal constructor(private val kennung: String, private val maske: Boolean) {
        private var netz = 0L

        private fun ordner(context: Context) = File(context.filesDir, "modelle").apply { mkdirs() }
        private fun param(context: Context) = File(ordner(context), "$kennung.ncnn.param")
        private fun bin(context: Context) = File(ordner(context), "$kennung.ncnn.bin")
        /** „breite hoehe stamm“ */
        private fun groesseDatei(context: Context) = File(ordner(context), "$kennung.groesse")

        /** Ein Modell liegt bereit (unabhängig davon, ob der Schalter an ist). */
        fun vorhanden(context: Context) = geladen && param(context).exists() && bin(context).exists()

        /** Name und Größe für die Einstellungen, z. B. „da2s_364 · 49 MB“. */
        fun beschreibung(context: Context): String? = if (!vorhanden(context)) null else
            "${runCatching { groesseDatei(context).readText().trim().split(' ').last() }.getOrDefault("Modell")} · ${bin(context).length() / 1_000_000} MB"

        /**
         * Übernimmt die vom Nutzer gewählten Dateien (je eine *.param und *.bin) in den privaten Ordner. Größe aus dem
         * Dateinamen: Tiefe „…_364“ (quadratisch, Vielfaches von 14), Maske „…_384x512“ (Breite × Höhe, Vielfache von
         * 32). Gibt eine Fehlermeldung zurück oder null.
         */
        fun uebernehmen(context: Context, uris: List<Uri>): String? {
            val r = context.contentResolver
            fun name(u: Uri) = runCatching {
                r.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: u.lastPathSegment ?: ""
            val p = uris.firstOrNull { name(it).endsWith(".param") } ?: return "Keine .param-Datei gewählt"
            val b = uris.firstOrNull { name(it).endsWith(".bin") } ?: return "Keine .bin-Datei gewählt"
            val stamm = name(p).removeSuffix(".param").removeSuffix(".ncnn")
            val (breite, hoehe) = if (maske) {
                val m = Regex("(\\d{3,4})x(\\d{3,4})").findAll(stamm).lastOrNull() ?: return "Größe nicht im Dateinamen (z. B. modnet_384x512)"
                val bw = m.groupValues[1].toInt(); val bh = m.groupValues[2].toInt()
                if (bw % 32 != 0 || bh % 32 != 0) return "Größe ${bw}x$bh ist kein Vielfaches von 32"
                bw to bh
            } else {
                val g = Regex("(\\d{3,4})").findAll(stamm).lastOrNull()?.value?.toIntOrNull() ?: return "Größe nicht im Dateinamen (z. B. da2s_364)"
                if (g % 14 != 0) return "Größe $g ist kein Vielfaches von 14"
                g to g
            }
            entfernen(context)
            runCatching {
                r.openInputStream(p)!!.use { i -> param(context).outputStream().use { i.copyTo(it) } }
                r.openInputStream(b)!!.use { i -> bin(context).outputStream().use { i.copyTo(it) } }
                groesseDatei(context).writeText("$breite $hoehe $stamm")
            }.onFailure { entfernen(context); return "Kopieren fehlgeschlagen: ${it.message}" }
            // Probe: lädt ncnn das Paar? (auf dem KI-Faden)
            val z = aufFaden { laden(param(context).path, bin(context).path) }
            if (z == 0L) { entfernen(context); return "Modell lässt sich nicht laden (ncnn)" }
            aufFaden { freigeben(z) }
            return null
        }

        fun entfernen(context: Context) {
            synchronized(this) { if (netz != 0L) { val z = netz; netz = 0L; aufFaden { freigeben(z) } } }
            param(context).delete(); bin(context).delete(); groesseDatei(context).delete()
        }

        /**
         * Ergebnis zum Hauptbild [jpeg] (Sensorlage) – aufrecht ins Modell (Michelle: die Modelle erwarten aufrechte
         * Bilder), zurück in die Sensorlage gedreht, als Karte in Breite [Portraet.TIEFE_BREITE] bzw. [kartenBreite].
         * Liefert (Werte, Breite, Höhe) oder null.
         */
        fun schaetzen(context: Context, jpeg: ByteArray, drehungBild: Int, kartenBreite: Int = Portraet.TIEFE_BREITE): Triple<FloatArray, Int, Int>? =
            aufFaden { schaetzen0(context, jpeg, drehungBild, kartenBreite) }

        private fun schaetzen0(context: Context, jpeg: ByteArray, drehungBild: Int, kartenBreite: Int): Triple<FloatArray, Int, Int>? = synchronized(this) {
            if (!vorhanden(context)) return null
            val teile = runCatching { groesseDatei(context).readText().trim().split(' ') }.getOrNull() ?: return null
            // bis 0.8.84 „364 da2s_364“ (nur quadratisch)
            val mb = teile[0].toIntOrNull() ?: return null
            val mh = teile.getOrNull(1)?.toIntOrNull() ?: mb
            if (netz == 0L) {
                netz = laden(param(context).path, bin(context).path)
                if (netz == 0L) return null
            }
            val t0 = android.os.SystemClock.elapsedRealtime()
            val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, grenzen)
            val probe = Integer.highestOneBit(maxOf(1, minOf(grenzen.outWidth, grenzen.outHeight) / minOf(mb, mh)))
            val roh = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = probe }) ?: return null
            // aufrecht drehen und auf mb × mh strecken (wie die Vorlagen: ohne Ränder)
            val m = Matrix().apply { postRotate(drehungBild.toFloat()) }
            val aufrecht = Bitmap.createBitmap(roh, 0, 0, roh.width, roh.height, m, true)
            if (aufrecht !== roh) roh.recycle()
            val klein = Bitmap.createScaledBitmap(aufrecht, mb, mh, true)
            val aw = aufrecht.width; val ah = aufrecht.height
            if (klein !== aufrecht) aufrecht.recycle()
            val n = mb * mh
            val px = IntArray(n).also { klein.getPixels(it, 0, mb, 0, 0, mb, mh) }
            klein.recycle()
            // Tiefe: ImageNet-Mittel/Streuung; MODNet: (x − 0,5) / 0,5
            val mittel = if (maske) floatArrayOf(0.5f, 0.5f, 0.5f) else floatArrayOf(0.485f, 0.456f, 0.406f)
            val streu = if (maske) floatArrayOf(0.5f, 0.5f, 0.5f) else floatArrayOf(0.229f, 0.224f, 0.225f)
            val rgb = FloatArray(3 * n) { i -> val c = i / n; ((((px[i % n] shr (16 - 8 * c)) and 0xFF) / 255f) - mittel[c]) / streu[c] }
            val aus = FloatArray(n)
            val t1 = android.os.SystemClock.elapsedRealtime()
            val kerne = if (maske) Messschalter.maskeKerne else Messschalter.kiKerne
            val faeden = if (maske) Messschalter.maskeFaeden else Messschalter.kiFaeden
            if (!rechnen(netz, rgb, mb, mh, aus, kerne, faeden)) return null
            Log.i(TAG, "KI-${if (maske) "Maske" else "Tiefe"}: ${mb}×$mh in ${android.os.SystemClock.elapsedRealtime() - t1} ms (Vorbereiten ${t1 - t0} ms, Kerne $kerne, Fäden $faeden)")
            // zurück in die Sensorlage: aufrechtes Bild aw × ah, Sensorbild entsprechend gedreht
            val (sw, sh) = if (drehungBild == 90 || drehungBild == 270) ah to aw else aw to ah
            val w = kartenBreite
            val h = maxOf(8, Math.round(w * sh / sw.toFloat()))
            return Triple(zurueckDrehen(aus, mb, mh, w, h, drehungBild), w, h)
        }
    }

    /**
     * Die Ausgabe ([mb] × [mh] über das aufrechte Bild gestreckt) als Karte [w] × [h] in Sensorlage, damit [Portraet]
     * sie mit seinem Raster abtasten kann.
     */
    private fun zurueckDrehen(aus: FloatArray, mb: Int, mh: Int, w: Int, h: Int, drehung: Int): FloatArray {
        return FloatArray(w * h) { i ->
            // Sensorpunkt als Anteil 0…1
            val sx = (i % w + 0.5f) / w; val sy = (i / w + 0.5f) / h
            // → aufrechter Anteil (Drehung im Uhrzeigersinn um [drehung] Grad)
            val (ux, uy) = when (drehung) {
                90 -> 1f - sy to sx
                180 -> 1f - sx to 1f - sy
                270 -> sy to 1f - sx
                else -> sx to sy
            }
            val fx = (ux * mb - 0.5f).coerceIn(0f, mb - 1.001f); val fy = (uy * mh - 0.5f).coerceIn(0f, mh - 1.001f)
            val ix = fx.toInt(); val iy = fy.toInt(); val ax = fx - ix; val ay = fy - iy
            val o = iy * mb + ix
            (aus[o] * (1 - ax) + aus[o + 1] * ax) * (1 - ay) + (aus[o + mb] * (1 - ax) + aus[o + mb + 1] * ax) * ay
        }
    }
}
