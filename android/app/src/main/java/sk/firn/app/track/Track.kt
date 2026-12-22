package sk.firn.app.track

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Surový bod z GPS. Čo prístroj neuviedol, je null, nie nula. */
data class GpsPoint(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val altitude: Double? = null,
    val accuracy: Float? = null,
    val speed: Float? = null,
)

enum class Kind { RUN, LIFT, CLIMB }

/** Súvislý úsek jedným smerom: jazda dole, lanovka alebo výstup vlastnými silami. */
data class Segment(
    val kind: Kind,
    val startMs: Long,
    val endMs: Long,
    val distanceM: Double,
    val verticalM: Double,
    val maxSpeed: Double,
)

data class Summary(
    val startMs: Long? = null,
    val endMs: Long? = null,
    val distanceM: Double = 0.0,
    val runDistanceM: Double = 0.0,
    val descentM: Double = 0.0,
    val maxSpeed: Double = 0.0,
    val segments: List<Segment> = emptyList(),
    val gaps: Int = 0,
    val gapMs: Long = 0,
    val rejected: Int = 0,
    val accepted: Int = 0,
) {
    val durationMs: Long get() = if (startMs != null && endMs != null) endMs - startMs else 0
    val runs: Int get() = segments.count { it.kind == Kind.RUN }
    val lifts: Int get() = segments.count { it.kind == Kind.LIFT }
}

/**
 * Priebežný výpočet z GPS bodov. Rovnaký kód beží naživo aj pri otvorení uloženej jazdy.
 *
 * 1. Zahodí nepresné body a skoky, ktoré by znamenali nereálnu rýchlosť.
 * 2. Vzdialenosť pripočíta až po posune väčšom než šum, takže státie nepridáva metre.
 * 3. Výšku vyhladí a smer zmení až po [TURN_M] metroch, takže vlnky netvoria falošné jazdy.
 * 4. Keď prijímač hlási nulovú rýchlosť, posun polohy a výšky je len usadzovanie GPS a nepočíta sa.
 * 5. Výpadok signálu rozdelí záznam. Čo sa dialo medzitým, nevieme, preto to nepočítame.
 */
class TrackAnalyzer(private val gapMs: Long = GAP_MS) {
    private data class Mark(val timeMs: Long, val distance: Double, val altitude: Double)

    private val done = mutableListOf<Segment>()
    private var startMs: Long? = null
    private var last: GpsPoint? = null
    private var anchor: GpsPoint? = null
    private var distance = 0.0
    private var maxSpeed = 0.0
    private var gaps = 0
    private var lostMs = 0L
    private val positions = SpeedFromPosition()
    private var rejected = 0
    private var accepted = 0

    private var altitude: Double? = null
    private var altitudeMs = 0L
    private var climbRate = 0.0
    private var offset = 0.0 // rozdiel medzi počítanou a surovou výškou, nazbieraný počas státia
    private var resting: Double? = null
    private var direction = 0 // -1 dole, 1 hore, 0 zatiaľ nevieme
    private var low: Mark? = null
    private var high: Mark? = null
    private val speeds = ArrayDeque<Double>()
    private val medians = ArrayDeque<Pair<Long, Double>>() // rýchlosti od začiatku otvoreného úseku

    /** Vráti, či bol bod použitý. */
    fun add(p: GpsPoint): Boolean {
        val previous = last
        val usable = p.lat in -90.0..90.0 && p.lon in -180.0..180.0 &&
            (p.accuracy == null || p.accuracy <= MAX_ACCURACY_M) &&
            (previous == null || p.timeMs > previous.timeMs)
        if (!usable) return reject()
        if (previous != null) {
            val dt = p.timeMs - previous.timeMs
            if (dt > gapMs) {
                gaps++
                lostMs += dt
                breakTrack()
            } else if (distanceM(previous, p) / (dt / 1000.0) > MAX_SPEED) {
                return reject()
            }
        }
        accepted++
        startMs = startMs ?: p.timeMs
        move(p)
        speed(p)
        climb(p)
        last = p
        return true
    }

    fun summary(): Summary {
        val segments = done + listOfNotNull(openSegment())
        val runs = segments.filter { it.kind == Kind.RUN }
        return Summary(
            startMs, last?.timeMs, distance, runs.sumOf { it.distanceM }, runs.sumOf { it.verticalM },
            maxSpeed, segments, gaps, lostMs, rejected, accepted,
        )
    }

    private fun reject(): Boolean {
        rejected++
        return false
    }

    /** Ďalší bod nenadväzuje, lebo časť trasy sme vynechali zámerne. Nie je to výpadok signálu. */
    fun cut() {
        breakTrack()
        last = null
    }

    private fun breakTrack() {
        openSegment()?.let(done::add)
        positions.reset()
        anchor = null
        altitude = null
        climbRate = 0.0
        offset = 0.0
        resting = null
        direction = 0
        low = null
        high = null
        speeds.clear()
        medians.clear()
    }

    private fun move(p: GpsPoint) {
        val from = anchor
        if (from == null || p.standing) {
            anchor = p
            return
        }
        val moved = distanceM(from, p)
        if (moved >= max(MIN_MOVE_M, (p.accuracy ?: 0f).toDouble())) {
            distance += moved
            anchor = p
        }
    }

    /** Medián troch hodnôt: jeden chybný bod nespraví rekord. */
    private fun speed(p: GpsPoint) {
        val moved = positions.at(p)
        val v = p.speed?.toDouble() ?: moved ?: return
        if (v !in 0.0..MAX_SPEED) return
        speeds.addLast(v)
        if (speeds.size > 3) speeds.removeFirst()
        if (speeds.size == 3) {
            val median = speeds.sorted()[1]
            maxSpeed = max(maxSpeed, median)
            medians.addLast(p.timeMs to median)
        }
    }

    private fun climb(p: GpsPoint) {
        val measured = p.altitude ?: return
        val before = altitude
        if (before != null && p.standing) {
            // Výška stojí; pamätáme si iba, o koľko sa medzitým posunulo meranie.
            val average = resting ?: measured
            val level = average + (measured - average) * (1 - exp(-(p.timeMs - altitudeMs) / SMOOTH_MS))
            resting = level
            offset = before - level
            climbRate = 0.0
            altitudeMs = p.timeMs
            return
        }
        resting = null
        val raw = measured + offset
        // Filter odhaduje výšku aj rýchlosť stúpania. Obyčajný priemer by pri zjazde meškal o desiatky metrov.
        val smooth = if (before == null) raw else {
            val dt = (p.timeMs - altitudeMs) / 1000.0
            val keep = exp(-dt * 1000 / SMOOTH_MS)
            val predicted = before + climbRate * dt
            val error = raw - predicted
            climbRate += (1 - keep).pow(2) * error / dt
            predicted + (1 - keep * keep) * error
        }
        altitude = smooth
        altitudeMs = p.timeMs
        val mark = Mark(p.timeMs, distance, smooth)
        val lowest = low
        val highest = high
        if (lowest == null || highest == null) {
            low = mark
            high = mark
            return
        }
        when (direction) {
            -1 -> if (smooth <= lowest.altitude) low = mark
                else if (smooth - lowest.altitude >= TURN_M) turn(mark, 1)
            1 -> if (smooth >= highest.altitude) high = mark
                else if (highest.altitude - smooth >= TURN_M) turn(mark, -1)
            else -> {
                if (smooth <= lowest.altitude) low = mark
                if (smooth >= highest.altitude) high = mark
                if (high!!.altitude - smooth >= TURN_M) { direction = -1; low = mark }
                else if (smooth - low!!.altitude >= TURN_M) { direction = 1; high = mark }
            }
        }
    }

    private fun turn(now: Mark, next: Int) {
        openSegment()?.let(done::add)
        if (next == 1) high = now else low = now
        direction = next
        // Obrat spoznáme až po [TURN_M] metroch; rýchlosti od vrcholu už patria novému úseku.
        val from = (if (next == 1) low else high)?.timeMs ?: now.timeMs
        while (medians.isNotEmpty() && medians.first().first < from) medians.removeFirst()
    }

    private fun openSegment(): Segment? {
        val from = (if (direction == -1) high else low) ?: return null
        val to = (if (direction == -1) low else high) ?: return null
        if (direction == 0 || to.timeMs <= from.timeMs) return null
        val length = to.distance - from.distance
        val top = medians.filter { it.first in from.timeMs..to.timeMs }.maxOfOrNull { it.second } ?: 0.0
        val average = length / ((to.timeMs - from.timeMs) / 1000.0)
        val kind = if (direction == -1) Kind.RUN else if (average >= LIFT_MIN_SPEED) Kind.LIFT else Kind.CLIMB
        return Segment(kind, from.timeMs, to.timeMs, length, abs(to.altitude - from.altitude), top)
    }

    private val GpsPoint.standing: Boolean get() = speed != null && speed < STANDING_SPEED

    companion object {
        const val STANDING_SPEED = 0.5f // m/s
        const val MAX_ACCURACY_M = 25f
        const val MAX_SPEED = 45.0 // m/s, 162 km/h
        const val MIN_MOVE_M = 10.0
        const val GAP_MS = 30_000L
        const val SMOOTH_MS = 7_000.0
        const val TURN_M = 15.0
        const val LIFT_MIN_SPEED = 1.2 // m/s; pešo do kopca je to pomalšie

        fun analyze(points: Iterable<GpsPoint>, gapMs: Long = GAP_MS): Summary =
            TrackAnalyzer(gapMs).apply { points.forEach(::add) }.summary()
    }
}

/** Keď zdroj rýchlosť neuvádza: posun za posledné 4 sekundy. Medzi susednými bodmi by prevládol šum polohy. */
class SpeedFromPosition {
    private val recent = ArrayDeque<GpsPoint>()
    fun reset() = recent.clear()
    fun at(p: GpsPoint): Double? {
        while (recent.size > 1 && p.timeMs - recent[1].timeMs >= WINDOW_MS) recent.removeFirst()
        val from = recent.firstOrNull()
        recent.addLast(p)
        return from?.let { distanceM(it, p) / ((p.timeMs - it.timeMs) / 1000.0) }
    }
    private companion object { const val WINDOW_MS = 4_000L }
}

/** Vzdialenosť po povrchu Zeme (haversine). */
fun distanceM(a: GpsPoint, b: GpsPoint): Double {
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLon = Math.toRadians(b.lon - a.lon)
    val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
    return 2 * 6_371_000.0 * asin(min(1.0, sqrt(h)))
}
