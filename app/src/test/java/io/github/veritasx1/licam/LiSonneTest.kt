package io.github.veritasx1.licam

import java.time.ZoneOffset
import java.time.ZonedDateTime
import li.material.LiSonne
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prüft den Sonnenstand aus LiMaterial (LiLaunch 3db787cd) gegen Werte, die sich aus der Himmelsmechanik ergeben. */
class LiSonneTest {
    private fun utc(j: Int, mo: Int, t: Int, h: Int, mi: Int) =
        ZonedDateTime.of(j, mo, t, h, mi, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    /** Höchster Stand eines Tages (minutenweise) als (Minute UTC, Azimut, Höhe). */
    private fun mittag(breite: Double, laenge: Double, j: Int, mo: Int, t: Int): Triple<Int, Double, Double> {
        var best = Triple(0, 0.0, -90.0)
        for (minute in 0 until 1440) {
            val s = LiSonne.stand(breite, laenge, utc(j, mo, t, 0, 0) + minute * 60_000L)
            if (s[1] > best.third) best = Triple(minute, s[0], s[1])
        }
        return best
    }

    @Test
    fun berlinZurSommersonnenwende() {
        // Mittagshöhe = 90° − Breite + Neigung der Erdachse (23,44°)
        val (minute, azimut, hoehe) = mittag(52.52, 13.405, 2026, 6, 21)
        assertEquals(90 - 52.52 + 23.44, hoehe, 0.1)
        assertEquals(180.0, azimut, 1.0)
        // wahrer Mittag ≈ 12:00 − 13,4° · 4 min/° − Zeitgleichung (≈ −1,8 min) ≈ 11:08 UTC
        assertEquals((11 * 60 + 8).toDouble(), minute.toDouble(), 2.0)
    }

    @Test
    fun aequatorZurTagundnachtgleiche() {
        val (_, _, hoehe) = mittag(0.0, 0.0, 2026, 3, 20)
        assertEquals(90.0, hoehe, 0.6)
    }

    @Test
    fun morgensImOstenAbendsImWesten() {
        val morgen = LiSonne.stand(52.52, 13.405, utc(2026, 9, 23, 6, 0))
        val abend = LiSonne.stand(52.52, 13.405, utc(2026, 9, 23, 16, 0))
        assertTrue(morgen[0] in 80.0..120.0)
        assertTrue(abend[0] in 240.0..280.0)
        // Mitternacht: unter dem Horizont
        assertTrue(LiSonne.stand(52.52, 13.405, utc(2026, 9, 23, 23, 0))[1] < 0)
    }

    @Test
    fun richtungIstEinheitsvektor() {
        val v = LiSonne.richtung(90.0, 0.0)
        assertEquals(1f, v[0], 1e-5f) // Osten
        assertEquals(0f, v[1], 1e-5f)
        assertEquals(0f, v[2], 1e-5f)
        val oben = LiSonne.richtung(0.0, 90.0)
        assertEquals(1f, oben[2], 1e-5f)
    }
}
