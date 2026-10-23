package io.github.veritasx1.licam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Glasfläche über dem laufenden Sucher (Recherche 1.1: Liquid Glass, „schwebende“ runde Knöpfe). Über einem Livebild
 * gibt es keine vorab unscharfe Fassung wie bei LiLaunch; deshalb durchscheinendes Dunkel mit heller Lichtkante oben
 * links, die zur Gegenseite ausläuft. Maße und Werte sind geschätzt, bis Michelle am iPhone misst (Recherche 8.1).
 */
fun Modifier.glasFlach(form: Shape, hell: Boolean = false): Modifier = this
    .clip(form)
    .background(if (hell) Color(0x59FFFFFF) else Color(0x47000000), form)
    .background(
        Brush.linearGradient(
            0f to Color(0x24FFFFFF),
            0.5f to Color(0x08FFFFFF),
            1f to Color(0x14FFFFFF),
            start = Offset.Zero,
            end = Offset.Infinite,
        ),
        form,
    )
    .border(
        0.75.dp,
        Brush.linearGradient(
            0f to Color(0x99FFFFFF),
            0.45f to Color(0x1AFFFFFF),
            1f to Color(0x59FFFFFF),
            start = Offset.Zero,
            end = Offset.Infinite,
        ),
        form,
    )

/** Gelb der iOS-Kamera für Fokusrahmen, Sperre und gewählte Zoomstufe. */
val KameraGelb = Color(0xFFFFD60A)

/** Rot der Aufnahmetaste und der Laufzeit. */
val KameraRot = Color(0xFFEB4B46) // Aufnahmeknopf am iPhone SE 2 (Michelle 18:30)

/** Gewählter Modus in der Moduskapsel (iPhone SE 2, iOS 26.5, Michelle gemessen). */
val ModusGelb = Color(0xFFFEF657)
