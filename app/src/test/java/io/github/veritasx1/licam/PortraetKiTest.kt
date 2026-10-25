package io.github.veritasx1.licam

import io.github.veritasx1.licam.camera.Portraet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Die KI-Karte wird robust auf die Stereo-Versätze abgebildet; Ausreißer der Stereo-Suche stören nicht. */
class PortraetKiTest {
    @Test
    fun maßstabUndVersatzAusStereo() {
        val w = 64; val h = 36
        // KI: relative Disparität 0…1 (Motiv rechts nah); Stereo = 12·ki − 1 mit 10 % groben Fehlvergleichen
        val ki = FloatArray(w * h) { i -> (i % w) / 63f }
        val versatz = FloatArray(w * h) { i -> if (i % 10 == 0) 15f else 12f * ki[i] - 1f }
        val verl = BooleanArray(w * h) { true }
        assertTrue(Portraet.kiAnpassen(Triple(ki, w, h), versatz, w, h, verl, 1f))
        assertEquals(-1f, versatz[0], 0.05f)
        assertEquals(11f, versatz[w - 1], 0.05f)
    }

    @Test
    fun falscheRichtungWirdVerworfen() {
        val w = 32; val h = 18
        val ki = FloatArray(w * h) { i -> (i % w) / 31f }
        val versatz = FloatArray(w * h) { i -> -5f * ki[i] }
        val vorher = versatz.copyOf()
        assertFalse(Portraet.kiAnpassen(Triple(ki, w, h), versatz, w, h, BooleanArray(w * h) { true }, 1f))
        assertEquals(vorher.toList(), versatz.toList())
    }

    @Test
    fun deckeWirdVonStereoKorrigiert() {
        // Michelle 0.8.82: KI hält die Decke (obere 12 Zeilen) für nah (0,8), Stereo misst dort fern (0 px)
        val w = 64; val h = 36
        val ki = FloatArray(w * h) { i -> if (i / w < 12) 0.8f else (i % w) / 63f }
        val versatz = FloatArray(w * h) { i -> if (i / w < 12) 0f else 10f * (i % w) / 63f }
        io.github.veritasx1.licam.camera.Messschalter.kiRest = true
        Portraet.kiAnpassen(Triple(ki, w, h), versatz, w, h, BooleanArray(w * h) { true }, 1f)
        io.github.veritasx1.licam.camera.Messschalter.kiRest = false
        // Mitte der Decke deutlich fern statt ≈ 8 px nah
        assertTrue("Decke ${versatz[3 * w + 32]}", versatz[3 * w + 32] < 2f)
        // unten rechts bleibt nah
        assertTrue("unten ${versatz[30 * w + 60]}", versatz[30 * w + 60] > 7f)
    }

    @Test
    fun maskeHoltPersonNachVornUndSchiebtSchrankNachHinten() {
        val w = 64; val h = 36
        val fokus = 0.7f
        // Maske: Person in der Mitte (x 24…40), Rest 0
        val m = FloatArray(w * h) { i -> if (i % w in 24..40) 1f else 0f }
        // Stereo: Haare in der Maske knapp dahinter (0,6), Schrank außen knapp dahinter (0,62), Karton vorn außen (0,9)
        val n = FloatArray(w * h) { i -> val x = i % w; when { x in 24..40 -> 0.6f; x < 10 -> 0.9f; else -> 0.62f } }
        assertTrue(Portraet.maskeAnwenden(Triple(m, w, h), n, w, h, 32, 18, fokus) != null)
        assertEquals("Haare auf der Fokusebene", fokus, n[18 * w + 30], 1e-4f)
        assertEquals("Schrank hinter der Zone", fokus - 0.30f, n[18 * w + 50], 1e-4f)
        assertEquals("Karton vorn unverändert", 0.9f, n[18 * w + 5], 1e-4f)
    }

    @Test
    fun ohneTippWirdDasMaskenmotivZumFokus() {
        // Michelle 0.8.85: Bildmitte neben dem Einhorn → Maske wirkungslos. Motiv links (x 4…20, Nähe 0,8), Mitte Hintergrund
        val w = 64; val h = 36
        val m = FloatArray(w * h) { i -> if (i % w in 4..20) 1f else 0f }
        val n = FloatArray(w * h) { i -> if (i % w in 4..20) 0.8f else 0.3f }
        val ohneTipp = Portraet.maskeAnwenden(Triple(m, w, h), n.copyOf(), w, h, 32, 18, 0.3f, getippt = false)
        assertEquals(0.8f, ohneTipp!!.first, 1e-4f)
        assertTrue(ohneTipp.second in 4..20)
        // getippt: der Tipp gilt, die Maske tut nichts
        assertEquals(null, Portraet.maskeAnwenden(Triple(m, w, h), n.copyOf(), w, h, 32, 18, 0.3f, getippt = true))
    }
}
