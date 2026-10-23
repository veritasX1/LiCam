package io.github.veritasx1.licam

import io.github.veritasx1.licam.camera.KlickSynthese
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Der Klick der App ist derselbe wie die Hörprobe (vorlage_nachbau.py): Samples als Text für den Vergleich. */
class KlickSyntheseTest {
    @Test
    fun vorlageLaengeUndSamples() {
        val pcm = KlickSynthese.vorlage()
        assertTrue(pcm.size == (KlickSynthese.RATE * 0.43).toInt())
        File(System.getProperty("java.io.tmpdir"), "licam-klick-vorlage.txt").writeText(pcm.joinToString("\n"))
    }
}
