package io.github.veritasx1.licam

import li.material.LiBewegung
import li.material.LiGlasToenung
import li.material.LiGlasUntergrund
import li.material.LiLinse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prüft die aus Liquidum übernommenen Modelle in LiMaterial (64408216). */
class LiBewegungTest {
    @Test
    fun federErreichtZielUnabhaengigVonBildrate() {
        for (dt in listOf(1 / 60f, 1 / 120f, 1 / 30f)) {
            val f = LiBewegung.FederWert(LiBewegung.GLATT, 0f)
            f.ziel = 1f
            var t = 0f
            while (t < 2f) { f.schritt(dt); t += dt }
            assertEquals(1f, f.wert, 1e-3f)
        }
        // gleiche Lage nach 0,25 s bei 60 und 120 Hz (geschlossene Lösung)
        val a = LiBewegung.FederWert(LiBewegung.ANSCHWELLEN, 1f).apply { ziel = LiBewegung.SCHWELLEN_FAKTOR }
        val b = LiBewegung.FederWert(LiBewegung.ANSCHWELLEN, 1f).apply { ziel = LiBewegung.SCHWELLEN_FAKTOR }
        repeat(15) { a.schritt(1 / 60f) }
        repeat(30) { b.schritt(1 / 120f) }
        assertEquals(a.wert, b.wert, 1e-5f)
    }

    @Test
    fun anschwellenSchwingtUeber() {
        val f = LiBewegung.FederWert(LiBewegung.ANSCHWELLEN, 1f, 1e-6f).apply { ziel = LiBewegung.SCHWELLEN_FAKTOR }
        var hoechst = 1f
        repeat(120) { hoechst = maxOf(hoechst, f.schritt(1 / 120f)) }
        // ζ 0,625 → etwa 8 % Überschwingen der 3,55 %
        val ueber = (hoechst - LiBewegung.SCHWELLEN_FAKTOR) / (LiBewegung.SCHWELLEN_FAKTOR - 1f)
        assertTrue("Überschwingen $ueber", ueber in 0.05f..0.11f)
    }

    @Test
    fun linseRastetAufGetipptemFeldEin() {
        val l = LiLinse(4, 0)
        l.aufbauen(398f, 62f)
        var t = 0.0
        l.schritt(t)
        l.runter(l.mitte(2), 31f, t)
        repeat(6) { t += 1 / 120.0; l.schritt(t) }
        assertTrue(l.gedrueckt)
        assertTrue("schwillt an", l.schwellen > 1f)
        assertEquals(2, l.hoch(t))
        repeat(240) { t += 1 / 120.0; l.schritt(t) }
        assertFalse(l.aktiv)
        assertEquals(l.mitte(2), l.linseX, 0.05f)
        assertEquals(1f, l.schwellen, 1e-4f)
        assertEquals(0f, l.klar, 1e-3f)
    }

    @Test
    fun linseBleibtNachKurzemTippGehoben() {
        val l = LiLinse(4, 0)
        l.aufbauen(398f, 62f)
        var t = 0.0
        l.schritt(t)
        l.runter(l.mitte(1), 31f, t)
        repeat(6) { t += 1 / 120.0; l.schritt(t) }
        l.hoch(t)
        repeat(12) { t += 1 / 120.0; l.schritt(t) } // 0,1 s nach dem Loslassen
        assertTrue("noch klar: ${l.klar}", l.klar > 0.3f)
    }

    @Test
    fun untergrundSchaltetMitHysterese() {
        val u = LiGlasUntergrund(systemDunkel = false)
        u.messen(0.8f)
        assertFalse(u.dunkel)
        var t = 0.0
        u.messen(0.3f) // zwischen 0,210 und 0,492: bleibt hell
        repeat(30) { t += 1 / 60.0; u.schritt(t) }
        assertFalse(u.dunkel)
        u.messen(0.1f)
        repeat(60) { t += 1 / 60.0; u.schritt(t) }
        assertTrue(u.dunkel)
        u.messen(0.4f) // unter 0,492: bleibt dunkel
        repeat(60) { t += 1 / 60.0; u.schritt(t) }
        assertTrue(u.dunkel)
        assertEquals(LiGlasUntergrund.schwarz(0.5f), 1.032f * 0.5f - 0.15f, 1e-6f)
    }

    @Test
    fun toenungTrifftMesspunkte() {
        // reines Rot liegt auf einer Rasterecke: hell = Tönung selbst, dunkel = Tabellenwert
        val rot = LiGlasToenung.aus(0xFFFF0000.toInt(), dunklesBild = false)
        assertEquals(1f, rot.hell[0], 1e-6f)
        assertEquals(0.6f, rot.dunkel[0], 1e-3f) // tintLight-Eintrag (255, 0, 0)
        assertEquals(0f, rot.dunkel[1], 1e-3f)
        // Kanalfolge bleibt: Blau statt Rot spiegelt die Werte
        val blau = LiGlasToenung.aus(0xFF0000FF.toInt(), dunklesBild = false)
        assertEquals(rot.dunkel[0], blau.dunkel[2], 1e-6f)
        val grau = LiGlasToenung.aus(0xFF808080.toInt(), dunklesBild = true)
        assertEquals(0.95f * 128 / 255f, grau.dunkel[0], 1e-5f)
    }
}
