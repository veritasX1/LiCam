package io.github.veritasx1.licam.camera

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.util.ArrayDeque

/**
 * Ringpuffer gleich belichteter Bilder für HDR+ (f0faeb77, Olaf: „ok, so umsetzen“; Michelles Recherche nach Hasinoff
 * 2016 und Apple US 9262684). Der Analysestrom liefert YUV in voller Auflösung; die letzten [tiefe] Bilder werden ohne
 * Kopie gehalten, ältere sofort freigegeben. Beim Auslösen nimmt [nehmen] den Puffer an sich – der Auslöser ist damit
 * gleich wieder frei, gerechnet wird danach.
 *
 * Die Warteschlange der Analyse muss größer als [tiefe] sein (ImageAnalysis.Builder.setImageQueueDepth), sonst
 * blockiert der Strom, solange Bilder gehalten werden.
 */
class HdrPuffer(private val tiefe: Int = 4) : ImageAnalysis.Analyzer {
    private val bilder = ArrayDeque<ImageProxy>()
    @Volatile var aktiv = true

    override fun analyze(image: ImageProxy) {
        synchronized(bilder) {
            if (!aktiv) { image.close(); return }
            bilder.addLast(image)
            while (bilder.size > tiefe) bilder.removeFirst().close()
        }
    }

    /** Alle gehaltenen Bilder, neuestes zuletzt; der Aufrufer schließt sie. */
    fun nehmen(): List<ImageProxy> = synchronized(bilder) {
        val l = bilder.toList()
        bilder.clear()
        l
    }

    fun leeren() = synchronized(bilder) {
        while (bilder.isNotEmpty()) bilder.removeFirst().close()
    }
}
