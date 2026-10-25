package io.github.veritasx1.licam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * Optionale KI-Tiefe fürs Porträt (9a5a9c6a; Olaf 25.10.: „ok, so machen“ – ncnn, nur lokal, ab Werk aus, das Modell
 * lädt der Nutzer selbst aus einer eigenen Datei, Bilder verlassen nie das Gerät, LiCam hat kein INTERNET). Gedacht
 * für Depth Anything V2 Small (Apache-2.0) als ncnn-Paar *.ncnn.param + *.ncnn.bin mit fester Eingangsgröße im
 * Dateinamen (z. B. da2s_364): Michelle am g84 364² 486 ms auf den großen Kernen.
 *
 * Die Ausgabe ist eine relative Disparität (groß = nah), nur bis auf Maßstab und Versatz bestimmt; [Portraet] passt sie
 * an die Stereo-Versätze an.
 */
object KiTiefe {
    private const val TAG = "LiCam-Tempo"
    private val geladen = runCatching {
        // OpenMP (in ncnn) bindet sich beim ersten parallelen Abschnitt an Kerne; aus einem Pool-Faden von LiCam heraus
        // brach das mit SIGABRT ab (Michelle 0.8.81: __kmp_affinity_initialize → __kmp_fatal). Die Bindung an die großen
        // Kerne macht ncnn selbst (set_cpu_powersave), OpenMP soll sich nicht einmischen
        android.system.Os.setenv("KMP_AFFINITY", "disabled", true)
        android.system.Os.setenv("KMP_WARNINGS", "0", true)
        System.loadLibrary("licamki")
    }.onFailure { Log.w(TAG, "KI-Tiefe: keine native Bibliothek", it) }.isSuccess

    /** Alles Native der KI auf genau einem eigenen Faden – nie im ForkJoinPool (siehe oben). */
    val faden: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "LiCam-KI") }
    private fun <T> aufFaden(arbeit: () -> T): T =
        if (Thread.currentThread().name == "LiCam-KI") arbeit() else faden.submit(java.util.concurrent.Callable { arbeit() }).get()

    @JvmStatic private external fun laden(param: String, bin: String): Long
    @JvmStatic private external fun rechnen(zeiger: Long, rgb: FloatArray, groesse: Int, aus: FloatArray, kerne: Int, faeden: Int): Boolean
    @JvmStatic private external fun freigeben(zeiger: Long)

    private var netz = 0L
    private var netzGroesse = 0

    private fun ordner(context: Context) = File(context.filesDir, "modelle").apply { mkdirs() }
    private fun param(context: Context) = File(ordner(context), "tiefe.ncnn.param")
    private fun bin(context: Context) = File(ordner(context), "tiefe.ncnn.bin")
    private fun groesseDatei(context: Context) = File(ordner(context), "tiefe.groesse")

    /** Ein Modell liegt bereit (unabhängig davon, ob der Schalter an ist). */
    fun vorhanden(context: Context) = geladen && param(context).exists() && bin(context).exists()

    /** Name und Größe für die Einstellungen, z. B. „da2s_364 · 49 MB“. */
    fun beschreibung(context: Context): String? = if (!vorhanden(context)) null else
        "${runCatching { groesseDatei(context).readText().substringAfter(' ') }.getOrDefault("Modell")} · ${bin(context).length() / 1_000_000} MB"

    /**
     * Übernimmt die vom Nutzer gewählten Dateien (je eine *.param und *.bin) in den privaten Ordner. Die Eingangsgröße
     * steht im Dateinamen (letzte drei- oder vierstellige Zahl). Gibt eine Fehlermeldung zurück oder null.
     */
    fun uebernehmen(context: Context, uris: List<Uri>): String? {
        val r = context.contentResolver
        fun name(u: Uri) = runCatching {
            r.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: u.lastPathSegment ?: ""
        val p = uris.firstOrNull { name(it).endsWith(".param") } ?: return "Keine .param-Datei gewählt"
        val b = uris.firstOrNull { name(it).endsWith(".bin") } ?: return "Keine .bin-Datei gewählt"
        val stamm = name(p).removeSuffix(".param").removeSuffix(".ncnn")
        val groesse = Regex("(\\d{3,4})").findAll(stamm).lastOrNull()?.value?.toIntOrNull() ?: return "Größe nicht im Dateinamen (z. B. da2s_364)"
        if (groesse % 14 != 0) return "Größe $groesse ist kein Vielfaches von 14"
        entfernen(context)
        runCatching {
            r.openInputStream(p)!!.use { i -> param(context).outputStream().use { i.copyTo(it) } }
            r.openInputStream(b)!!.use { i -> bin(context).outputStream().use { i.copyTo(it) } }
            groesseDatei(context).writeText("$groesse $stamm")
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
     * Tiefe zum Hauptbild [jpeg] (Sensorlage) – aufrecht ins Modell (Michelle: das Modell erwartet aufrechte Bilder),
     * Ergebnis zurück in die Sensorlage gedreht, als Karte in Breite [Portraet.TIEFE_BREITE]. Liefert (Werte, Breite,
     * Höhe) oder null. Auf einem Hintergrundfaden.
     */
    fun schaetzen(context: Context, jpeg: ByteArray, drehungBild: Int): Triple<FloatArray, Int, Int>? = aufFaden { schaetzen0(context, jpeg, drehungBild) }

    private fun schaetzen0(context: Context, jpeg: ByteArray, drehungBild: Int): Triple<FloatArray, Int, Int>? = synchronized(this) {
        if (!vorhanden(context)) return null
        val groesse = runCatching { groesseDatei(context).readText().substringBefore(' ').toInt() }.getOrNull() ?: return null
        if (netz == 0L || netzGroesse != groesse) {
            if (netz != 0L) freigeben(netz)
            netz = laden(param(context).path, bin(context).path)
            netzGroesse = groesse
            if (netz == 0L) return null
        }
        val t0 = android.os.SystemClock.elapsedRealtime()
        val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, grenzen)
        val probe = Integer.highestOneBit(maxOf(1, minOf(grenzen.outWidth, grenzen.outHeight) / groesse))
        val roh = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = probe }) ?: return null
        // aufrecht drehen und auf groesse² strecken (wie die Vorlage: ohne Ränder)
        val m = Matrix().apply { postRotate(drehungBild.toFloat()) }
        val aufrecht = Bitmap.createBitmap(roh, 0, 0, roh.width, roh.height, m, true)
        if (aufrecht !== roh) roh.recycle()
        val klein = Bitmap.createScaledBitmap(aufrecht, groesse, groesse, true)
        val aw = aufrecht.width; val ah = aufrecht.height
        if (klein !== aufrecht) aufrecht.recycle()
        val n = groesse * groesse
        val px = IntArray(n).also { klein.getPixels(it, 0, groesse, 0, 0, groesse, groesse) }
        klein.recycle()
        val mittel = floatArrayOf(0.485f, 0.456f, 0.406f)
        val streu = floatArrayOf(0.229f, 0.224f, 0.225f)
        val rgb = FloatArray(3 * n) { i -> val c = i / n; ((((px[i % n] shr (16 - 8 * c)) and 0xFF) / 255f) - mittel[c]) / streu[c] }
        val aus = FloatArray(n)
        val t1 = android.os.SystemClock.elapsedRealtime()
        if (!rechnen(netz, rgb, groesse, aus, Messschalter.kiKerne, Messschalter.kiFaeden)) return null
        Log.i(TAG, "KI-Tiefe: ${groesse}² in ${android.os.SystemClock.elapsedRealtime() - t1} ms (Vorbereiten ${t1 - t0} ms, Kerne ${Messschalter.kiKerne}, Fäden ${Messschalter.kiFaeden})")
        // zurück in die Sensorlage: aufrechtes Bild aw × ah, Sensorbild entsprechend gedreht
        val (sw, sh) = if (drehungBild == 90 || drehungBild == 270) ah to aw else aw to ah
        val w = Portraet.TIEFE_BREITE
        val h = maxOf(8, Math.round(w * sh / sw.toFloat()))
        return Triple(zurueckDrehen(aus, groesse, w, h, drehungBild), w, h)
    }

    /**
     * Die Ausgabe (groesse² über das aufrechte Bild gestreckt) als Karte [w] × [h] in Sensorlage (grobe Auflösung wie
     * die Stereo-Karte), damit [Portraet] sie mit seinem Raster abtasten kann.
     */
    private fun zurueckDrehen(aus: FloatArray, groesse: Int, w: Int, h: Int, drehung: Int): FloatArray {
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
            val fx = (ux * groesse - 0.5f).coerceIn(0f, groesse - 1.001f); val fy = (uy * groesse - 0.5f).coerceIn(0f, groesse - 1.001f)
            val ix = fx.toInt(); val iy = fy.toInt(); val ax = fx - ix; val ay = fy - iy
            val o = iy * groesse + ix
            (aus[o] * (1 - ax) + aus[o + 1] * ax) * (1 - ay) + (aus[o + groesse] * (1 - ax) + aus[o + groesse + 1] * ax) * ay
        }
    }
}
