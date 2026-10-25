package io.github.veritasx1.licam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** Eigene Linienzeichnungen im Stil der SF Symbols (nichts von Apple übernommen), auf ein 24er-Raster gezeichnet. */
enum class Symbol { MOND, MOND_AUS, HDR, STILE, BLITZ, BLITZ_AUS, BLITZ_AUTO, MEHR, WECHSELN, SCHLOSS, TIMER, FORMAT, SONNE, ZAHNRAD, QR, PAUSE, TEILEN, PAPIERKORB, ZURUECK, SCHLIESSEN, HAKEN,
    HERZ, HERZ_VOLL, INFO, MEDIATHEK, BEARBEITEN, DOPPELT, MAKRO, MAKRO_AUS }

/** Strichgewicht je Symbol: Bedienelemente der Kamera Medium, Leisten der Fotoansicht Regular (Michelle, iOS 27). */
private fun gewicht(symbol: Symbol): li.material.LiSymbolStrich.Gewicht = when (symbol) {
    Symbol.ZURUECK -> li.material.LiSymbolStrich.Gewicht.SEMIBOLD
    Symbol.SCHLIESSEN -> li.material.LiSymbolStrich.Gewicht.FETT
    Symbol.TEILEN, Symbol.PAPIERKORB, Symbol.HERZ, Symbol.HERZ_VOLL, Symbol.INFO, Symbol.MEDIATHEK, Symbol.BEARBEITEN,
    Symbol.ZAHNRAD, Symbol.PAUSE, Symbol.SCHLOSS -> li.material.LiSymbolStrich.Gewicht.REGULAR
    else -> li.material.LiSymbolStrich.Gewicht.MEDIUM
}

@Composable
fun SymbolBild(symbol: Symbol, modifier: Modifier = Modifier, groesse: Dp = 22.dp, farbe: Color = Color.White) {
    Canvas(modifier.size(groesse)) { zeichne(symbol, farbe) }
}

fun DrawScope.zeichne(symbol: Symbol, farbe: Color) {
    val e = size.minDimension / 24f
    fun p(x: Float, y: Float) = Offset(x * e, y * e)
    // Strich aus LiMaterial wie SF Symbols in iOS 27 (LiMail e0005801), statt überall 1,8/24; die Zeichnungen sind auf
    // 1,8 als Grundstrich gebaut (× auf 2,2), [k] rechnet ihre Werte darauf um
    val gewicht = gewicht(symbol)
    val strichPx = maxOf(li.material.LiSymbolStrich.MIN_DP * density, size.minDimension * gewicht.anteil)
    val k = strichPx / if (symbol == Symbol.SCHLIESSEN) 2.2f else 1.8f
    val strich = Stroke(width = 1.8f * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun pfad(vararg punkte: Pair<Float, Float>, zu: Boolean = false) = Path().apply {
        punkte.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * e, y * e) else lineTo(x * e, y * e) }
        if (zu) close()
    }
    when (symbol) {
        Symbol.BLITZ, Symbol.BLITZ_AUS, Symbol.BLITZ_AUTO -> {
            val blitz = pfad(13.5f to 2f, 5f to 13.5f, 11f to 13.5f, 10f to 22f, 19f to 10f, 13f to 10f, zu = true)
            if (symbol == Symbol.BLITZ) drawPath(blitz, farbe, style = Fill) else drawPath(blitz, farbe, style = strich)
            if (symbol == Symbol.BLITZ_AUS) drawLine(farbe, p(4f, 3f), p(20f, 21f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
            if (symbol == Symbol.BLITZ_AUTO) {
                // kleines „A“ unten rechts wie das Symbol für Auto-Blitz (Michelle 0.1.0)
                val a = Stroke(width = 1.6f * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
                drawPath(pfad(17f to 23f, 20f to 15f, 23f to 23f), farbe, style = a)
                drawLine(farbe, p(18.2f, 20f), p(21.8f, 20f), strokeWidth = 1.4f * k)
            }
        }
        Symbol.MOND, Symbol.MOND_AUS -> {
            // Sichel: großer Kreis, ein versetzter Kreis schneidet heraus
            val sichel = Path().apply {
                addOval(androidx.compose.ui.geometry.Rect(p(3f, 3f), Size(18f * e, 18f * e)))
                val aus = Path().apply { addOval(androidx.compose.ui.geometry.Rect(p(9f, 0f), Size(16f * e, 16f * e))) }
                op(this, aus, androidx.compose.ui.graphics.PathOperation.Difference)
            }
            drawPath(sichel, farbe, style = if (symbol == Symbol.MOND) Fill else strich)
            if (symbol == Symbol.MOND_AUS) drawLine(farbe, p(4f, 3f), p(20f, 21f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
        }
        Symbol.DOPPELT -> {
            // Doppelaufnahme: großes Bild, kleines Bild oben links darüber
            drawRoundRect(farbe, p(3f, 6f), Size(18f * e, 14f * e), CornerRadius(3f * e), style = strich)
            drawRoundRect(farbe, p(5.5f, 3.5f), Size(7f * e, 9f * e), CornerRadius(2f * e))
        }
        Symbol.MAKRO, Symbol.MAKRO_AUS -> {
            // Makro: Tulpe mit Stiel und Blatt; aus = durchgestrichen
            val bluete = Path().apply {
                moveTo(7f * e, 4.5f * e)
                lineTo(9.5f * e, 7f * e)
                lineTo(12f * e, 3.5f * e)
                lineTo(14.5f * e, 7f * e)
                lineTo(17f * e, 4.5f * e)
                cubicTo(17.5f * e, 10f * e, 15f * e, 13f * e, 12f * e, 13f * e)
                cubicTo(9f * e, 13f * e, 6.5f * e, 10f * e, 7f * e, 4.5f * e)
                close()
            }
            drawPath(bluete, farbe, style = strich)
            drawLine(farbe, p(12f, 13f), p(12f, 21f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
            val blatt = Path().apply {
                moveTo(12f * e, 19.5f * e)
                cubicTo(10.5f * e, 16.5f * e, 8f * e, 15.5f * e, 5.5f * e, 15.5f * e)
                cubicTo(6f * e, 18.5f * e, 9f * e, 19.8f * e, 12f * e, 19.5f * e)
            }
            drawPath(blatt, farbe, style = strich)
            if (symbol == Symbol.MAKRO_AUS) drawLine(farbe, p(4f, 3f), p(20f, 21f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
        }
        Symbol.HDR -> {
            // Kreis halb gefüllt: Helligkeitsumfang
            drawCircle(farbe, 8.5f * e, p(12f, 12f), style = strich)
            drawArc(farbe, 90f, 180f, true, p(3.5f, 3.5f), Size(17f * e, 17f * e), style = Fill)
        }
        Symbol.STILE -> {
            // drei versetzte Rahmen wie ein Stapel Looks
            drawRoundRect(farbe, p(3f, 7f), Size(12f * e, 12f * e), CornerRadius(3f * e), style = strich)
            drawRoundRect(farbe, p(6f, 5f), Size(12f * e, 12f * e), CornerRadius(3f * e), style = strich)
            drawRoundRect(farbe, p(9f, 3f), Size(12f * e, 12f * e), CornerRadius(3f * e), style = Fill)
        }
        Symbol.MEHR -> for (r in 0..1) for (c in 0..2) drawCircle(farbe, 1.6f * e, p(6f + 6f * c, 9f + 6f * r))
        Symbol.WECHSELN -> {
            drawArc(farbe, 200f, 140f, false, p(4f, 4f), Size(16f * e, 16f * e), style = strich)
            drawArc(farbe, 20f, 140f, false, p(4f, 4f), Size(16f * e, 16f * e), style = strich)
            drawPath(pfad(17.5f to 3.5f, 19.5f to 7.5f, 15.2f to 8.2f), farbe, style = strich)
            drawPath(pfad(6.5f to 20.5f, 4.5f to 16.5f, 8.8f to 15.8f), farbe, style = strich)
        }
        Symbol.SCHLOSS -> {
            drawRoundRect(farbe, p(5f, 11f), Size(14f * e, 10f * e), CornerRadius(2.5f * e), style = Fill)
            drawArc(farbe, 180f, 180f, false, p(8f, 4f), Size(8f * e, 10f * e), style = strich)
            drawLine(farbe, p(8f, 9f), p(8f, 11f), strokeWidth = 1.8f * k)
            drawLine(farbe, p(16f, 9f), p(16f, 11f), strokeWidth = 1.8f * k)
        }
        Symbol.TIMER -> {
            drawCircle(farbe, 8.5f * e, p(12f, 13f), style = strich)
            drawLine(farbe, p(12f, 13f), p(12f, 8.5f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
            drawLine(farbe, p(10f, 2.5f), p(14f, 2.5f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
        }
        Symbol.FORMAT -> {
            drawRoundRect(farbe, p(4f, 6f), Size(16f * e, 12f * e), CornerRadius(2f * e), style = strich)
            drawPath(pfad(7f to 11f, 7f to 9f, 9f to 9f), farbe, style = strich)
            drawPath(pfad(17f to 13f, 17f to 15f, 15f to 15f), farbe, style = strich)
        }
        Symbol.SONNE -> {
            drawCircle(farbe, 4f * e, p(12f, 12f), style = Fill)
            for (i in 0 until 8) {
                val w = Math.toRadians(i * 45.0)
                drawLine(farbe, p(12f + 6.5f * cos(w).toFloat(), 12f + 6.5f * sin(w).toFloat()),
                    p(12f + 9f * cos(w).toFloat(), 12f + 9f * sin(w).toFloat()), strokeWidth = 1.6f * k, cap = StrokeCap.Round)
            }
        }
        Symbol.ZAHNRAD -> {
            drawCircle(farbe, 6.5f * e, p(12f, 12f), style = strich)
            drawCircle(farbe, 2.5f * e, p(12f, 12f), style = strich)
            for (i in 0 until 8) rotate(i * 45f, p(12f, 12f)) {
                drawLine(farbe, p(12f, 2.5f), p(12f, 5.5f), strokeWidth = 2.6f * k, cap = StrokeCap.Round)
            }
        }
        Symbol.QR -> {
            for ((x, y) in listOf(3f to 3f, 14f to 3f, 3f to 14f)) {
                drawRoundRect(farbe, p(x, y), Size(7f * e, 7f * e), CornerRadius(1.2f * e), style = strich)
                drawRect(farbe, p(x + 2.5f, y + 2.5f), Size(2f * e, 2f * e))
            }
            drawRect(farbe, p(14f, 14f), Size(2.5f * e, 2.5f * e))
            drawRect(farbe, p(18.5f, 18.5f), Size(2.5f * e, 2.5f * e))
            drawRect(farbe, p(14f, 18.5f), Size(2.5f * e, 2.5f * e))
        }
        Symbol.PAUSE -> {
            drawRoundRect(farbe, p(6f, 5f), Size(4f * e, 14f * e), CornerRadius(1f * e))
            drawRoundRect(farbe, p(14f, 5f), Size(4f * e, 14f * e), CornerRadius(1f * e))
        }
        Symbol.TEILEN -> {
            drawPath(pfad(8f to 9f, 5f to 9f, 5f to 21f, 19f to 21f, 19f to 9f, 16f to 9f), farbe, style = strich)
            drawLine(farbe, p(12f, 2.5f), p(12f, 14f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
            drawPath(pfad(8.5f to 6f, 12f to 2.5f, 15.5f to 6f), farbe, style = strich)
        }
        Symbol.PAPIERKORB -> {
            drawLine(farbe, p(4f, 6f), p(20f, 6f), strokeWidth = 1.8f * k, cap = StrokeCap.Round)
            drawPath(pfad(9f to 6f, 9.5f to 3.5f, 14.5f to 3.5f, 15f to 6f), farbe, style = strich)
            drawPath(pfad(6f to 6f, 7f to 21f, 17f to 21f, 18f to 6f), farbe, style = strich)
        }
        Symbol.ZURUECK -> drawPath(pfad(15f to 4f, 7f to 12f, 15f to 20f), farbe, style = Stroke(2.4f * e, cap = StrokeCap.Round, join = StrokeJoin.Round))
        Symbol.SCHLIESSEN -> {
            drawLine(farbe, p(6f, 6f), p(18f, 18f), strokeWidth = 2.2f * k, cap = StrokeCap.Round)
            drawLine(farbe, p(18f, 6f), p(6f, 18f), strokeWidth = 2.2f * k, cap = StrokeCap.Round)
        }
        Symbol.HAKEN -> drawPath(pfad(5f to 12.5f, 10f to 17.5f, 19f to 6.5f), farbe, style = Stroke(2.4f * e, cap = StrokeCap.Round, join = StrokeJoin.Round))
        // Fotoansicht wie iOS 27 (6612d395): Favorit, Info, Mediathek, Bearbeiten
        Symbol.HERZ, Symbol.HERZ_VOLL -> {
            val herz = Path().apply {
                moveTo(12f * e, 20.5f * e)
                cubicTo(4f * e, 15f * e, 2.5f * e, 11f * e, 2.5f * e, 8.5f * e)
                cubicTo(2.5f * e, 5.5f * e, 4.8f * e, 3.5f * e, 7.3f * e, 3.5f * e)
                cubicTo(9.3f * e, 3.5f * e, 11f * e, 4.7f * e, 12f * e, 6.5f * e)
                cubicTo(13f * e, 4.7f * e, 14.7f * e, 3.5f * e, 16.7f * e, 3.5f * e)
                cubicTo(19.2f * e, 3.5f * e, 21.5f * e, 5.5f * e, 21.5f * e, 8.5f * e)
                cubicTo(21.5f * e, 11f * e, 20f * e, 15f * e, 12f * e, 20.5f * e)
                close()
            }
            if (symbol == Symbol.HERZ_VOLL) drawPath(herz, farbe) else drawPath(herz, farbe, style = strich)
        }
        Symbol.INFO -> {
            drawCircle(farbe, 9.5f * e, p(12f, 12f), style = strich)
            drawLine(farbe, p(12f, 11f), p(12f, 17f), strokeWidth = strich.width, cap = StrokeCap.Round)
            drawCircle(farbe, 1.2f * e, p(12f, 7.5f))
        }
        Symbol.MEDIATHEK -> {   // zwei Bilder übereinander
            drawRoundRect(farbe, p(3f, 7f), Size(15f * e, 13f * e), CornerRadius(2.5f * e), style = strich)
            drawPath(pfad(7f to 4f, 18.5f to 4f, 21f to 6.5f, 21f to 16f), farbe, style = strich)
            drawPath(pfad(3.5f to 17f, 8f to 12.5f, 11f to 15.5f, 13.5f to 13f, 17.5f to 17f), farbe, style = strich)
        }
        Symbol.BEARBEITEN -> {   // drei Regler
            listOf(6f to 9f, 12f to 15f, 18f to 7f).forEach { (y, knopf) ->
                drawLine(farbe, p(3.5f, y), p(20.5f, y), strokeWidth = strich.width, cap = StrokeCap.Round)
                drawCircle(farbe, 2.2f * e, p(knopf, y))
            }
        }
    }
}
