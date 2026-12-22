package sk.firn.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.max
import sk.firn.app.track.LinePoint
import sk.firn.app.track.speedChart
import sk.firn.app.track.speedColor

private fun gradient() = (0..4).map { Color(0xFF000000.toInt() or speedColor(it / 4.0)) }

/** Legenda k farebnej trase: zelená je najpomalšia, červená najrýchlejšia časť tejto jazdy. */
@Composable
fun SpeedLegend(maxSpeed: Double) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Muted("0 km/h")
        Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Brush.horizontalGradient(gradient())))
        Muted(kmh(maxSpeed))
    }
}

/** Rýchlosť v čase. Výpadok signálu je v grafe medzera, nie nula. */
@Composable
fun SpeedChart(line: List<LinePoint>) {
    if (line.size < 2) { Muted("Graf rýchlosti sa zobrazí po prvých bodoch GPS."); return }
    val shown = remember(line) { speedChart(line, 400) }
    val top = max(10.0, ceil(shown.maxOf { it.speed } * 3.6 / 10) * 10) // km/h, zaokrúhlené na desiatky
    val grid = MaterialTheme.colorScheme.outlineVariant
    val start = line.first().point.timeMs
    val span = max(1L, line.last().point.timeMs - start)
    Muted("Rýchlosť v čase, najviac ${kmh(shown.maxOf { it.speed })}")
    Row(Modifier.fillMaxWidth().height(180.dp), Arrangement.spacedBy(8.dp)) {
        Column(Modifier.height(180.dp), Arrangement.SpaceBetween, Alignment.End) {
            Muted("${top.toInt()}"); Muted("${(top / 2).toInt()}"); Muted("0")
        }
        Canvas(Modifier.weight(1f).height(180.dp).semantics { contentDescription = "Graf rýchlosti v km/h" }) {
            val inset = 9.dp.toPx() // stred riadku popisu
            val height = size.height - 2 * inset
            for (i in 0..2) {
                val y = inset + height * i / 2
                drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
            val path = Path()
            shown.forEachIndexed { i, p ->
                val x = ((p.point.timeMs - start).toDouble() / span * size.width).toFloat()
                val y = (inset + height * (1 - p.speed * 3.6 / top)).toFloat()
                if (i == 0 || p.afterGap) path.moveTo(x, y) else path.lineTo(x, y)
            }
            val fast = (inset + height * (1 - shown.maxOf { it.speed } * 3.6 / top)).toFloat()
            drawPath(path, Brush.verticalGradient(gradient().reversed(), fast, inset + height), style = Stroke(2.5.dp.toPx(), join = StrokeJoin.Round))
        }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Muted("0:00:00"); Muted(duration(span)) }
}
