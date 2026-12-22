package sk.firn.app.track

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Farba zjazdovky; [OFF] = v okolí žiadna známa zjazdovka nie je. */
enum class Level { EASY, MEDIUM, HARD, OFF }

/** Deň bez presunov po ceste. [parts] sú použité body rozdelené tam, kde bol presun vynechaný. */
class Day(val parts: List<List<GpsPoint>>, val summary: Summary, val transferM: Double)

/** Zjazdovky, lanovky a cesty z máp (OSM). Nájde, po akej náročnosti išla jazda. */
class Pistes(maps: List<String>) {
    private class Edge(val level: Level, val ax: Double, val ay: Double, val bx: Double, val by: Double) {
        fun distance(px: Double, py: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / length).coerceIn(0.0, 1.0)
            return hypot(px - ax - t * dx, py - ay - t * dy)
        }
    }
    private class Area(val level: Level, val x: DoubleArray, val y: DoubleArray) {
        val left = x.min(); val right = x.max(); val bottom = y.min(); val top = y.max()
        fun contains(px: Double, py: Double): Boolean {
            if (px < left || px > right || py < bottom || py > top) return false
            var inside = false
            var j = x.size - 1
            for (i in x.indices) {
                if ((y[i] > py) != (y[j] > py) && px < (x[j] - x[i]) * (py - y[i]) / (y[j] - y[i]) + x[i]) inside = !inside
                j = i
            }
            return inside
        }
    }

    private val grid = HashMap<Pair<Int, Int>, MutableList<Edge>>()
    private val roads = HashMap<Pair<Int, Int>, MutableList<Edge>>()
    private val areas = mutableListOf<Area>()
    private val lifts = mutableListOf<List<Edge>>()

    init {
        for (map in maps) for (f in Json.parseToJsonElement(map).jsonObject.getValue("features").jsonArray) {
            val properties = f.jsonObject.getValue("properties").jsonObject
            val coordinates = f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray
            val kind = properties["kind"]?.jsonPrimitive?.contentOrNull
            if (kind == "road") line(roads, Level.OFF, coordinates)
            if (kind == "lift") lifts += edges(Level.OFF, coordinates)
            val level = when (properties["difficulty"]?.jsonPrimitive?.contentOrNull) {
                "novice", "easy" -> Level.EASY
                "intermediate" -> Level.MEDIUM
                "advanced", "expert" -> Level.HARD
                else -> continue // lanovky, cesty a voľný terén
            }
            when (kind) {
                "slope" -> line(grid, level, coordinates)
                "area" -> coordinates[0].jsonArray.let { ring ->
                    areas += Area(level, DoubleArray(ring.size) { x(ring[it].jsonArray) }, DoubleArray(ring.size) { y(ring[it].jsonArray) })
                }
            }
        }
    }

    private fun x(c: JsonArray) = c[0].jsonPrimitive.double * METERS_LON
    private fun y(c: JsonArray) = c[1].jsonPrimitive.double * METERS_LAT
    private fun cell(v: Double) = floor(v / CELL_M).toInt()

    private fun edges(level: Level, points: JsonArray) = points.map { it.jsonArray }.zipWithNext { a, b -> Edge(level, x(a), y(a), x(b), y(b)) }

    private fun line(grid: HashMap<Pair<Int, Int>, MutableList<Edge>>, level: Level, points: JsonArray) {
        for (e in edges(level, points)) {
            for (cx in cell(min(e.ax, e.bx) - FAR_M)..cell(maxOf(e.ax, e.bx) + FAR_M)) {
                for (cy in cell(min(e.ay, e.by) - FAR_M)..cell(maxOf(e.ay, e.by) + FAR_M)) grid.getOrPut(cx to cy) { mutableListOf() } += e
            }
        }
    }

    /** Vzdialenosť bodu od najbližšej zjazdovky každej farby, najviac [FAR_M]. */
    private fun distances(p: GpsPoint): DoubleArray {
        val px = p.lon * METERS_LON
        val py = p.lat * METERS_LAT
        val result = DoubleArray(3) { FAR_M }
        for (e in grid[cell(px) to cell(py)].orEmpty()) {
            val i = e.level.ordinal
            result[i] = min(result[i], e.distance(px, py))
        }
        // Na širokej ploche môže byť stred zjazdovky ďaleko, stále je to však ona.
        for (a in areas) if (result[a.level.ordinal] > INSIDE_M && a.contains(px, py)) result[a.level.ordinal] = INSIDE_M
        return result
    }

    /**
     * Farba pre každý bod jednej jazdy. Najbližšia zjazdovka by na križovatkách a pri súbehu blikala, preto hľadáme
     * priebeh s najmenším súčtom odchýlok, v ktorom každá zmena farby niečo stojí (Viterbiho algoritmus).
     */
    fun match(run: List<GpsPoint>): List<Level> {
        if (run.isEmpty()) return emptyList()
        val states = Level.entries.size
        var total = DoubleArray(states)
        val from = Array(run.size) { IntArray(states) }
        run.forEachIndexed { i, p ->
            // Váha podľa prejdených metrov, aby výsledok nezávisel od hustoty bodov ani od státia.
            val weight = if (i == 0) 1.0 else distanceM(run[i - 1], p).coerceAtMost(50.0) / 10
            val near = distances(p)
            val best = total.indices.minBy { total[it] }
            total = DoubleArray(states) { s ->
                val stay = total[s] <= total[best] + CHANGE
                from[i][s] = if (stay) s else best
                val d = if (s == Level.OFF.ordinal) OFF_M else near[s]
                (if (stay) total[s] else total[best] + CHANGE) + weight * (d / SPREAD_M) * (d / SPREAD_M)
            }
        }
        var state = total.indices.minBy { total[it] }
        val result = arrayOfNulls<Level>(run.size)
        for (i in run.indices.reversed()) { result[i] = Level.entries[state]; state = from[i][state] }
        return result.map { it!! }
    }

    /** Lanovkou sa dá ísť aj dole. Prezradí ju cesta priamo pod lanom a stála rýchlosť. */
    private fun isLift(run: List<GpsPoint>): Boolean {
        if (run.size < 10) return false
        val positions = SpeedFromPosition()
        val speeds = run.mapNotNull { p -> val moved = positions.at(p); p.speed?.toDouble() ?: moved }.sorted()
        if (speeds[speeds.size * 95 / 100] > speeds[speeds.size / 2] * STEADY) return false
        return underLift(run, 0.75)
    }

    /** Vedie aspoň [share] cesty priamo pod niektorou lanovkou? */
    private fun underLift(run: List<GpsPoint>, share: Double): Boolean = lifts.any { lift ->
        var total = 0.0
        var under = 0.0
        for (i in 1 until run.size) {
            val moved = distanceM(run[i - 1], run[i])
            total += moved
            val px = run[i].lon * METERS_LON
            val py = run[i].lat * METERS_LAT
            if (lift.any { it.distance(px, py) <= UNDER_LIFT_M }) under += moved
        }
        total >= 300 && under >= total * share
    }

    /** Pomalú lanovku by samotná rýchlosť stúpania neprezradila, preto pomôže aj mapa. */
    fun isSkiing(day: Day): Boolean = looksLikeSkiing(day.summary) || day.summary.runs > 0 && day.parts.flatten().let { points ->
        day.summary.segments.any { s -> s.kind == Kind.LIFT && underLift(points.filter { it.timeMs in s.startMs..s.endMs }, 0.6) }
    }

    /** Jazda, ktorá bola v skutočnosti lanovkou dole, sa zmení na lanovku. [points] sú použité body celej trasy. */
    fun withLiftsDown(segments: List<Segment>, points: List<GpsPoint>): List<Segment> = segments.map { s ->
        if (s.kind == Kind.RUN && isLift(points.filter { it.timeMs in s.startMs..s.endMs })) s.copy(kind = Kind.LIFT) else s
    }

    /** Po ceste a zároveň ďalej od každej zjazdovky aj lanovky. */
    private fun onRoad(p: GpsPoint): Boolean {
        val px = p.lon * METERS_LON
        val py = p.lat * METERS_LAT
        return roads[cell(px) to cell(py)].orEmpty().any { it.distance(px, py) <= ROAD_M } &&
            distances(p).all { it > PISTE_CLEAR_M } && lifts.none { lift -> lift.any { it.distance(px, py) <= UNDER_LIFT_M } }
    }

    /** Presuny autobusom, autom či pešo po ceste. Krátke križovanie cesty ani státie na parkovisku sa neráta. */
    private fun transfers(points: List<GpsPoint>): List<IntRange> {
        val found = mutableListOf<IntRange>()
        for (i in points.indices) if (onRoad(points[i])) {
            val open = found.lastOrNull()
            if (open != null && points[i].timeMs - points[open.last].timeMs <= ROAD_PAUSE_MS) found[found.size - 1] = open.first..i
            else found += i..i
        }
        return found.filter { r -> r.any { distanceM(points[r.first], points[it]) >= ROAD_LENGTH_M } }
    }

    /** Celý deň: súčty, úseky a trasa bez presunov po ceste. Uložené body sa nemenia. */
    fun day(points: List<GpsPoint>, gapMs: Long): Day {
        val filter = TrackAnalyzer(gapMs)
        val accepted = points.filter(filter::add)
        val transfers = transfers(accepted)
        if (transfers.isEmpty()) return Day(listOf(accepted), correct(filter.summary(), accepted), 0.0)
        val parts = mutableListOf<List<GpsPoint>>()
        var from = 0
        for (t in transfers) { parts += accepted.subList(from, t.first); from = t.last + 1 }
        parts += accepted.subList(from, accepted.size)
        val analyzer = TrackAnalyzer(gapMs)
        for (part in parts) { part.forEach(analyzer::add); analyzer.cut() }
        val whole = filter.summary()
        val summary = analyzer.summary()
        return Day(
            parts.filter { it.isNotEmpty() },
            correct(summary.copy(startMs = whole.startMs, endMs = whole.endMs, rejected = whole.rejected, accepted = whole.accepted), accepted),
            whole.distanceM - summary.distanceM,
        )
    }

    fun correct(summary: Summary, points: List<GpsPoint>): Summary {
        val segments = withLiftsDown(summary.segments, points)
        val runs = segments.filter { it.kind == Kind.RUN }
        return summary.copy(segments = segments, runDistanceM = runs.sumOf { it.distanceM }, descentM = runs.sumOf { it.verticalM })
    }

    private companion object {
        const val METERS_LAT = 111_195.0
        val METERS_LON = METERS_LAT * cos(49.0 * PI / 180) // celé Slovensko je blízko 49. rovnobežky
        const val CELL_M = 100.0
        const val FAR_M = 80.0
        const val INSIDE_M = 12.0
        const val OFF_M = 45.0
        const val SPREAD_M = 15.0
        const val CHANGE = 20.0
        const val UNDER_LIFT_M = 15.0
        const val STEADY = 1.5
        const val ROAD_M = 15.0
        const val PISTE_CLEAR_M = 25.0
        const val ROAD_PAUSE_MS = 30_000L
        const val ROAD_LENGTH_M = 300.0
    }
}

/** Farba každého bodu čiary; null = lanovka, výstup alebo presun. */
fun levels(line: List<LinePoint>, segments: List<Segment>, pistes: Pistes): List<Level?> {
    val result = arrayOfNulls<Level>(line.size)
    var i = 0
    for (run in segments.filter { it.kind == Kind.RUN }) {
        while (i < line.size && line[i].point.timeMs < run.startMs) i++
        val start = i
        while (i < line.size && line[i].point.timeMs <= run.endMs) i++
        pistes.match(line.subList(start, i).map { it.point }).forEachIndexed { k, level -> result[start + k] = level }
    }
    return result.toList()
}

/** Zjazdovka má svoju farbu, lanovka a presun [other]. */
fun colorByLevel(levels: List<Level?>, colors: Map<Level, String>, other: String): (Int) -> String = { i -> levels[i]?.let(colors::getValue) ?: other }
