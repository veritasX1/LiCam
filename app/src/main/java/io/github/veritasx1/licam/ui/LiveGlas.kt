package io.github.veritasx1.licam.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Shape
import io.github.veritasx1.licam.camera.Messschalter
import li.material.LiGlas
import li.material.LiGlasQuelle
import li.material.liDruecken
import li.material.liGlasFlaeche

/**
 * Liquid Glass über dem Livebild (Olaf 23.10.: „bitte denkt an das liquid glass“, „wirkt die reflexion wie mit
 * 5 fps“). Seit 0.8.15 über LiMaterial [LiGlasQuelle]: Der Sucher zeichnet sich in eine Ebene, jede Glasfläche
 * bricht nur ihren Ausschnitt davon mit der LiGlas-Linse wie in LiLaunch – in jedem Kamerabild, ohne Pixelkopie.
 * Über dem schwarzen Rand ist im Ausschnitt nur Schwarz: dunkles Glas mit Lichtkante (oben links) und Rand.
 */
val LocalLiveGlas = staticCompositionLocalOf<LiGlasQuelle?> { null }

/**
 * Glasfläche über dem Sucher. [brechen] = false für Glas auf deckendem Grund; [druecken] = false für Flächen, die
 * man nicht antippt (Menüfeld, Regler-Pad). [hell]: helle Kapsel (QR).
 */
fun Modifier.glas(
    form: Shape,
    hell: Boolean = false,
    art: LiGlas = LiGlas.KLEIN,
    brechen: Boolean = true,
    druecken: Boolean = true,
): Modifier = composed {
    val quelle = LocalLiveGlas.current
    // Berührung wie Apple .interactive(): anschwellen und Licht unter dem Finger (LiBewegung, e6d0ae72)
    (if (druecken) liDruecken(form) else this).liGlasFlaeche(
        quelle = quelle,
        form = form,
        art = art,
        toenung = if (hell) 0x66FFFFFF else 0x38000000,
        dunkel = !hell,
        brechen = brechen && Messschalter.glaseffekt,
    )
}
