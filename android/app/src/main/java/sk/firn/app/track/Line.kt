package sk.firn.app.track

import kotlin.math.roundToInt

/** Použitý bod trasy s vyhladenou rýchlosťou v m/s. [afterGap] = pred ním chýbal signál, čiara sa preruší. */
data class LinePoint(val point: GpsPoint, val speed: Double, val afterGap: Boolean)

/** Z bodov, ktoré prešli filtrom, spraví čiaru. Rýchlosť je medián troch susedných hodnôt, ako pri maxime. */
fun trackLine(accepted: List<GpsPoint>, gapMs: Long = TrackAnalyzer.GAP_MS): List<LinePoint> {
    val gap = BooleanArray(accepted.size) {
        it == 0 || accepted[it].timeMs - accepted[it - 1].timeMs > gapMs
    }
    val positions = SpeedFromPosition()
    val raw = accepted.mapIndexed { i, p ->
        if (gap[i]) positions.reset()
        val moved = positions.at(p)
        p.speed?.toDouble() ?: moved ?: 0.0
    }
    return accepted.mapIndexed { i, p ->
        val before = if (gap[i]) raw[i] else raw[i - 1]
        val after = if (i + 1 >= raw.size || gap[i + 1]) raw[i] else raw[i + 1]
        LinePoint(p, listOf(before, raw[i], after).sorted()[1], gap[i])
    }
}

fun acceptedPoints(points: List<GpsPoint>, gapMs: Long = TrackAnalyzer.GAP_MS): List<GpsPoint> {
    val filter = TrackAnalyzer(gapMs)
    return points.filter(filter::add)
}

private const val STEPS = 16
private val STOPS = listOf(Triple(0x2E, 0xA0, 0x4F), Triple(0xF2, 0xC2, 0x30), Triple(0xD7, 0x26, 0x3D))

/** 0 = zelená (najpomalšie), 0,5 = žltá, 1 = červená (najrýchlejšie). */
fun speedColor(fraction: Double): Int {
    val f = fraction.coerceIn(0.0, 1.0) * 2
    val i = if (f < 1) 0 else 1
    fun mix(a: Int, b: Int) = (a + (b - a) * (f - i)).roundToInt()
    val (from, to) = STOPS[i] to STOPS[i + 1]
    return (mix(from.first, to.first) shl 16) or (mix(from.second, to.second) shl 8) or mix(from.third, to.third)
}

fun hex(rgb: Int): String = "#" + (rgb and 0xFFFFFF).toString(16).padStart(6, '0')

/** Trasa ako GeoJSON. Susedné úseky rovnakej farby sa spoja, takže aj celodenná jazda má málo prvkov. */
fun trackGeoJson(line: List<LinePoint>, color: (Int) -> String): String = buildString {
    append("""{"type":"FeatureCollection","features":[""")
    var current: String? = null
    var first = true
    fun close() { if (current != null) append("]}}"); current = null }
    for (i in 1 until line.size) {
        if (line[i].afterGap) { close(); continue }
        val next = color(i)
        if (next != current) {
            close()
            if (!first) append(',')
            first = false
            append("""{"type":"Feature","properties":{"color":"$next"},"geometry":{"type":"LineString","coordinates":[""")
            coordinate(line[i - 1].point)
            current = next
        }
        append(',')
        coordinate(line[i].point)
    }
    close()
    append("]}")
}

private fun StringBuilder.coordinate(p: GpsPoint) { append('[').append(p.lon).append(',').append(p.lat).append(']') }

fun colorBySpeed(line: List<LinePoint>): (Int) -> String {
    val max = line.maxOfOrNull { it.speed }?.takeIf { it > 0 } ?: 1.0
    return { i -> hex(speedColor((line[i].speed / max * STEPS).roundToInt() / STEPS.toDouble())) }
}

fun colorByKind(line: List<LinePoint>, segments: List<Segment>, run: String, other: String): (Int) -> String {
    val runs = segments.filter { it.kind == Kind.RUN }
    var at = 0
    return { i -> // body aj úseky idú podľa času, stačí jeden prechod
        val t = line[i].point.timeMs
        while (at < runs.size && runs[at].endMs < t) at++
        if (at < runs.size && t >= runs[at].startMs) run else other
    }
}

/** Najviac [columns] bodov do grafu. Z každého stĺpca ostane najvyššia rýchlosť, aby sa špička nestratila. */
fun speedChart(line: List<LinePoint>, columns: Int): List<LinePoint> {
    if (line.size <= columns) return line
    val start = line.first().point.timeMs
    val span = line.last().point.timeMs - start + 1
    return line.groupBy { (it.point.timeMs - start) * columns / span }.values
        .map { group -> group.maxBy { it.speed }.copy(afterGap = group.any { it.afterGap }) }
}
