package io.github.veritasx1.licam.ui

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Messzähler fürs Ruckeln (e0ea79a3, Michelle 0.8.21: in Ruhe ≈ 30 Bilder/s im Kameratakt neu gezeichnet): je Sekunde
 * in logcat (`adb logcat -s LiCam-Neu`), welche Composables neu zusammengesetzt wurden (C:) und wie oft gezeichnet (D:).
 * Schreibt nur, wenn etwas gezählt wurde; ruhig ist es, wenn in Ruhe nichts erscheint.
 */
object Zaehler {
    private val werte = ConcurrentHashMap<String, AtomicInteger>()
    private val haupt = Handler(Looper.getMainLooper())
    private var laeuft = false

    fun zaehle(name: String) {
        werte.getOrPut(name) { AtomicInteger() }.incrementAndGet()
        if (!laeuft) {
            laeuft = true
            haupt.postDelayed(::ausgeben, 1000)
        }
    }

    private fun ausgeben() {
        val stand = werte.entries.map { it.key to it.value.getAndSet(0) }.filter { it.second > 0 }.sortedByDescending { it.second }
        laeuft = false
        if (stand.isNotEmpty()) Log.i("LiCam-Neu", stand.joinToString("  ") { "${it.first}=${it.second}" })
    }
}

/**
 * Zählt vor jedem Zeichnen des Fensters, welche Views sich geändert haben (V:Klasse, View.isDirty) – findet Bilder,
 * die nicht aus Compose kommen (Michelle 0.8.22: in Ruhe ≈ 15 Bilder/s ohne eine C:- oder D:-Zeile).
 */
fun beobachteFenster(wurzel: android.view.View) {
    wurzel.viewTreeObserver.addOnDrawListener {
        Zaehler.zaehle("F:Bild")
        fun gehe(v: android.view.View) {
            if (v.isDirty) Zaehler.zaehle("V:" + v.javaClass.simpleName)
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) gehe(v.getChildAt(i))
        }
        gehe(wurzel)
    }
}

/**
 * Rahmen um den Sucher: schreibt mit, welche View darin ungültig wird (I:Klasse) und alle 5 s, wer das auslöst
 * (Stacktrace). Michelle 0.8.23: ≈ 16-mal/s wird die AndroidView des Suchers ungültig, ohne Compose und ohne Glas.
 */
class Sucherrahmen(context: android.content.Context) : android.widget.FrameLayout(context) {
    private var zuletzt = 0L

    override fun onDescendantInvalidated(child: android.view.View, target: android.view.View) {
        Zaehler.zaehle("I:" + target.javaClass.simpleName)
        val jetzt = android.os.SystemClock.uptimeMillis()
        if (jetzt - zuletzt > 5000) {
            zuletzt = jetzt
            Log.i("LiCam-Neu", "ungültig durch ${target.javaClass.name}", Throwable("Aufrufer"))
        }
        super.onDescendantInvalidated(child, target)
    }

    override fun invalidate() {
        Zaehler.zaehle("I:Sucherrahmen")
        super.invalidate()
    }

    private var zuletztLayout = 0L

    /** Wer verlangt ein neues Layout des Suchers? (Kind → Eltern, alle 5 s ein Stacktrace) */
    override fun requestLayout() {
        Zaehler.zaehle("L:Sucherrahmen")
        val jetzt = android.os.SystemClock.uptimeMillis()
        if (jetzt - zuletztLayout > 5000 && isAttachedToWindow) {
            zuletztLayout = jetzt
            Log.i("LiCam-Neu", "requestLayout", Throwable("Aufrufer"))
        }
        super.requestLayout()
    }
}

/**
 * Welche Compose-Zustände ändern sich? (S:Zustand=Anzahl) Michelle 0.8.32: 16 Bilder/s ohne Neuzusammensetzen und
 * ohne Glas – irgendein Zustand wird in einer Zeichen-Lambda gelesen und ändert sich im Sensortakt.
 */
fun beobachteZustaende() {
    androidx.compose.runtime.snapshots.Snapshot.registerApplyObserver { geaendert, _ ->
        for (z in geaendert) {
            val text = z.toString()
            // „MutableState(value=0.0)@1234“ → Typ des Werts und Kennung, nicht der Wert selbst (sonst je Wert eine Zeile)
            val art = Regex("value=([^)]{0,24})").find(text)?.groupValues?.get(1)?.let { w ->
                when {
                    w.toFloatOrNull() != null -> "Zahl"
                    w == "true" || w == "false" -> "Wahr"
                    else -> w.substringBefore('@').substringBefore('(').take(18)
                }
            } ?: z.javaClass.simpleName
            Zaehler.zaehle("S:$art@" + Integer.toHexString(System.identityHashCode(z)))
        }
    }
}

/**
 * Wer schreibt den Zustand, der sich am häufigsten ändert? Zählt Schreibzugriffe je Zustand und Sekunde; für den
 * häufigsten der Vorsekunde (ab 10/s) alle 3 s ein Stacktrace „schreibt …“ in LiCam-Neu.
 */
object Schreiber {
    private val jetzt = java.util.concurrent.ConcurrentHashMap<Int, AtomicInteger>()
    @Volatile private var heiss = 0
    @Volatile private var sekunde = 0L
    @Volatile private var zuletztStapel = 0L

    fun starten() {
        androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver { z ->
            val id = System.identityHashCode(z)
            val t = android.os.SystemClock.uptimeMillis()
            if (t / 1000 != sekunde) {
                sekunde = t / 1000
                heiss = jetzt.entries.filter { it.value.get() >= 10 }.maxByOrNull { it.value.get() }?.key ?: 0
                jetzt.clear()
            }
            jetzt.getOrPut(id) { AtomicInteger() }.incrementAndGet()
            if (id == heiss && t - zuletztStapel > 3000) {
                zuletztStapel = t
                Log.i("LiCam-Neu", "schreibt ${z.toString().take(60)} @${Integer.toHexString(id)}", Throwable("Schreiber"))
            }
        }
    }
}

/** Zählt jedes Neuzusammensetzen der umgebenden Composable. */
@Composable
fun Neu(name: String) {
    SideEffect { Zaehler.zaehle("C:$name") }
}
