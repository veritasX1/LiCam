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
}
