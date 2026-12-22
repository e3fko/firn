package sk.firn.app

import java.io.File
import java.util.Random
import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sk.firn.app.track.GpsPoint
import sk.firn.app.track.Kind
import sk.firn.app.track.Level
import sk.firn.app.track.Pistes
import sk.firn.app.track.TrackAnalyzer
import sk.firn.app.track.levels
import sk.firn.app.track.trackLine

/** Umelá mapa v metroch: x na východ, y na juh. */
class PistesTest {
    private fun lon(x: Double) = 19.6 + x / (111_195 * cos(Math.toRadians(49.0)))
    private fun lat(y: Double) = 49.0 - y / 111_195
    private fun coordinates(vararg p: Pair<Int, Int>) = p.joinToString(",", "[", "]") { (x, y) -> "[${lon(x.toDouble())},${lat(y.toDouble())}]" }
    private fun slope(level: String, vararg p: Pair<Int, Int>) = feature("LineString", coordinates(*p), "slope", level)
    private fun feature(type: String, c: String, kind: String, level: String) =
        """{"type":"Feature","properties":{"kind":"$kind","difficulty":"$level"},"geometry":{"type":"$type","coordinates":$c}}"""
    private fun pistes(vararg f: String) = Pistes(listOf(f.joinToString(",", """{"type":"FeatureCollection","features":[""", "]}")))

    /** Jazda cez dané body rýchlosťou [speed] so šumom polohy, klesá 1 m na 5 m cesty. */
    private fun ride(speed: Double, vararg p: Pair<Int, Int>, every: Int = 1, noise: Double = 3.0): List<GpsPoint> {
        val random = Random(5)
        var t = 0
        var altitude = 1500.0
        return buildList {
            for ((a, b) in p.toList().zipWithNext()) {
                val length = Math.hypot((b.first - a.first).toDouble(), (b.second - a.second).toDouble())
                val steps = (length / speed).toInt()
                for (i in 0 until steps) {
                    val f = i.toDouble() / steps
                    altitude -= speed / 5
                    if (t++ % every == 0) add(GpsPoint(t * 1000L, lat(a.second + (b.second - a.second) * f + random.nextGaussian() * noise), lon(a.first + (b.first - a.first) * f + random.nextGaussian() * noise), altitude))
                }
            }
        }
    }
    private fun List<Level>.parts() = fold(listOf<Level>()) { l, x -> if (l.lastOrNull() == x) l else l + x }

    @Test fun colorFollowsThePisteAndIgnoresCrossings() {
        val p = pistes(
            slope("easy", 0 to 0, 0 to 500), slope("intermediate", 0 to 500, 300 to 1000), slope("advanced", 300 to 1000, 300 to 1500),
            slope("intermediate", -200 to 250, 200 to 250), // iba križuje modrú
        )
        for (every in listOf(1, 5)) {
            val run = ride(12.0, 0 to 0, 0 to 500, 300 to 1000, 300 to 1500, every = every)
            val levels = p.match(run)
            assertEquals("po $every s", listOf(Level.EASY, Level.MEDIUM, Level.HARD), levels.parts())
            assertEquals("po $every s", 500.0, (run[levels.indexOf(Level.MEDIUM)].lat - 49.0) * -111_195, 70.0)
        }
    }

    @Test fun nearbyParallelPisteDoesNotFlicker() {
        val p = pistes(slope("easy", 0 to 0, 0 to 1000), slope("advanced", 40 to 0, 40 to 1000))
        assertEquals(listOf(Level.HARD), p.match(ride(10.0, 35 to 0, 35 to 1000, noise = 6.0)).parts())
    }

    @Test fun widePisteCountsByItsAreaAndOpenTerrainIsNotGuessed() {
        val area = feature("Polygon", "[" + coordinates(-100 to 0, 100 to 0, 100 to 1000, -100 to 1000, -100 to 0) + "]", "area", "intermediate")
        val p = pistes(slope("intermediate", -90 to 0, -90 to 1000), area)
        assertEquals(listOf(Level.MEDIUM), p.match(ride(10.0, 80 to 0, 80 to 1000)).parts())
        assertEquals(listOf(Level.OFF), p.match(ride(10.0, 400 to 0, 400 to 1000)).parts())
        assertEquals(emptyList<Level>(), p.match(emptyList()))
    }

    @Test fun rideDownByLiftIsNotARun() {
        val lift = """{"type":"Feature","properties":{"kind":"lift"},"geometry":{"type":"LineString","coordinates":${coordinates(0 to 0, 0 to 1200)}}}"""
        val p = pistes(lift, slope("advanced", 60 to 0, 60 to 1200))
        val down = ride(5.0, 0 to 0, 0 to 1200, noise = 1.0)
        val s = p.correct(TrackAnalyzer.analyze(down), down)
        assertEquals(listOf(Kind.LIFT), s.segments.map { it.kind })
        assertEquals(0.0, s.runDistanceM + s.descentM, 0.0)
        assertTrue(levels(trackLine(down), s.segments, p).all { it == null })
        // Vedľa lanovky po zjazdovke, aj pod ňou, ale premenlivou rýchlosťou, ide stále o jazdu.
        for (run in listOf(ride(10.0, 60 to 0, 60 to 1200), ride(6.0, 0 to 0, 0 to 600) + ride(15.0, 0 to 600, 0 to 1200).map { it.copy(timeMs = it.timeMs + 101_000, altitude = it.altitude!! - 120) })) {
            assertEquals(1, p.correct(TrackAnalyzer.analyze(run), run).runs)
        }
    }

    @Test fun slowLiftIsRecognisedByTheMap() {
        val lift = """{"type":"Feature","properties":{"kind":"lift"},"geometry":{"type":"LineString","coordinates":${coordinates(0 to 0, 0 to 1200)}}}"""
        // Hore 1200 m za 600 s so stúpaním 240 m (0,4 m/s), potom zjazd vedľa.
        val up = ride(2.0, 0 to 1200, 0 to 0, noise = 1.0).map { it.copy(altitude = 3000 - it.altitude!!) }
        val down = ride(10.0, 80 to 0, 80 to 1200, noise = 1.0).map { it.copy(timeMs = it.timeMs + 610_000, altitude = it.altitude!! + 240) }
        val withLift = pistes(lift)
        assertTrue(withLift.isSkiing(withLift.day(up + down, 30_000)))
        val without = pistes()
        assertEquals(false, without.isSkiing(without.day(up + down, 30_000)))
    }

    @Test fun busOnTheRoadIsLeftOut() {
        fun plain(kind: String, vararg p: Pair<Int, Int>) = """{"type":"Feature","properties":{"kind":"$kind"},"geometry":{"type":"LineString","coordinates":${coordinates(*p)}}}"""
        // Zjazdovka križuje cestu, končí pri nej a ďalej sa ide busom.
        val p = pistes(slope("easy", 0 to 0, 0 to 1000), plain("road", -500 to 500, 500 to 500), plain("road", 0 to 1000, 1500 to 1000, 1500 to 2000))
        val points = ride(10.0, 0 to 0, 0 to 1000, 1500 to 1000, 1500 to 2000)
        val day = p.day(points, 30_000)
        assertEquals(1, day.summary.runs)
        assertEquals(1000.0, day.summary.distanceM, 100.0) // šum polohy a prvých 25 m cesty
        assertEquals(200.0, day.summary.descentM, 20.0)
        assertEquals(2500.0, day.transferM, 150.0)
        assertEquals(0, day.summary.gaps)
        assertTrue(day.parts.flatten().size < points.size / 2)
        assertEquals(1, p.day(points.take(100), 30_000).parts.size) // samotné križovanie cesty nič nevynechá
        // Keď pri ceste vedie zjazdovka, nie je to jednoznačné a nič sa nevynechá.
        val both = pistes(slope("easy", 0 to 0, 0 to 1000), plain("road", 10 to 0, 10 to 1000))
        assertEquals(0.0, both.day(points.take(100), 30_000).transferM, 0.0)
    }

    @Test fun realMapsLoad() {
        for (r in sk.firn.app.data.SOURCES) for (name in listOf("${r.id}.geojson", "${r.id}-roads.geojson")) assertTrue(name, File("../../web/maps/$name").length() > 200)
        val p = Pistes(File("../../web/maps").listFiles()!!.filter { it.extension == "geojson" }.map { it.readText() })
        assertEquals(Level.OFF, p.match(listOf(GpsPoint(0, 48.15, 17.1))).single())
    }
}
