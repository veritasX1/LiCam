package io.github.veritasx1.licam.camera

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * QR-Codes im Fotomodus (Recherche K6, H-QR): klassische Bildverarbeitung mit ZXing, offline. Meldet den Inhalt, solange
 * ein Code im Bild ist, und null, wenn er eine Weile nicht mehr gesehen wurde. Öffnet nichts selbst.
 */
class QrLeser(private val melden: (String?) -> Unit) : ImageAnalysis.Analyzer {
    private val leser = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to false))
    }
    private var zuletzt: String? = null
    private var zuletztGesehen = 0L
    private var naechste = 0L

    override fun analyze(bild: ImageProxy) {
        bild.use { image ->
            val jetzt = System.currentTimeMillis()
            if (jetzt < naechste) return
            naechste = jetzt + PAUSE_MS
            val ebene = image.planes[0]
            val puffer = ebene.buffer
            val breite = image.width
            val hoehe = image.height
            val zeile = ebene.rowStride
            val daten = ByteArray(puffer.remaining()).also { puffer.get(it) }
            val text = try {
                val quelle = PlanarYUVLuminanceSource(daten, zeile, hoehe, 0, 0, breite, hoehe, false)
                leser.decodeWithState(BinaryBitmap(HybridBinarizer(quelle))).text
            } catch (e: NotFoundException) {
                null
            } catch (e: RuntimeException) {
                null
            } finally {
                leser.reset()
            }
            if (text != null) {
                zuletztGesehen = jetzt
                if (text != zuletzt) {
                    zuletzt = text
                    melden(text)
                }
            } else if (zuletzt != null && jetzt - zuletztGesehen > VERSCHWINDEN_MS) {
                zuletzt = null
                melden(null)
            }
        }
    }

    companion object {
        private const val PAUSE_MS = 250L
        private const val VERSCHWINDEN_MS = 1500L
    }
}
