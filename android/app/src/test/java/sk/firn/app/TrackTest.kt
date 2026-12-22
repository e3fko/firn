package sk.firn.app

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import sk.firn.app.track.GpsPoint
import sk.firn.app.track.Kind
import sk.firn.app.track.TrackAnalyzer
import sk.firn.app.track.toCsv
import sk.firn.app.track.toGpx

/** Umelá trasa so známym výsledkom: vieme presne, čo má vyjsť. */
private class Course(seed: Long = 7, private val noiseM: Double = 0.0, private val altNoise: Double = 0.0) {
    private val random = Random(seed)
    val points = mutableListOf<GpsPoint>()
    var time = 1_800_000_000_000L
    var north = 0.0
    var alt = 1000.0

    fun go(seconds: Int, speed: Double, vertical: Double, withSpeed: Boolean = true) = apply {
        repeat(seconds) {
            time += 1000
            north += speed
            alt += vertical / seconds
            points += GpsPoint(
                time, 48.95 + (north + random.nextGaussian() * noiseM) / 111_195, 19.59 + random.nextGaussian() * noiseM / 73_000,
                alt + random.nextGaussian() * altNoise, 6f, if (withSpeed) speed.toFloat() else null,
            )
        }
    }

    fun silence(seconds: Int) = apply { time += seconds * 1000L }
    fun summary() = TrackAnalyzer.analyze(points)
}

/** Vzdialenosť sa pripočíta až po 10 m, na konci úseku preto môže chýbať posledný krok (tu do 20 m). */
private const val LAST_STEP = 20.0

class TrackTest {
    private fun day(noise: Double, alt: Double) = Course(noiseM = noise, altNoise = alt)
        .go(60, 0.0, 0.0).go(300, 5.0, 450.0).go(60, 0.0, 0.0).go(200, 12.0, -450.0)
        .go(90, 0.0, 0.0).go(300, 5.0, 450.0).go(30, 0.0, 0.0).go(180, 15.0, -450.0).go(60, 0.0, 0.0)

    @Test fun cleanDay() {
        val s = day(0.0, 0.0).summary()
        assertEquals(listOf(Kind.LIFT, Kind.RUN, Kind.LIFT, Kind.RUN), s.segments.map { it.kind })
        assertEquals(900.0, s.descentM, 27.0) // do 3 %
        assertEquals(300 * 5.0 * 2 + 200 * 12.0 + 180 * 15.0, s.distanceM, 81.0) // do 1 %
        assertEquals(15.0, s.maxSpeed, 0.01)
        assertEquals(1279_000L, s.durationMs)
    }

    @Test fun noisyDayGivesTheSameRuns() {
        for (seed in 1L..20L) {
            val c = Course(seed, 2.0, 4.0).go(60, 0.0, 0.0).go(300, 5.0, 450.0).go(60, 0.0, 0.0).go(200, 12.0, -450.0).go(60, 0.0, 0.0)
            val s = c.summary()
            assertEquals("seed $seed", listOf(Kind.LIFT, Kind.RUN), s.segments.map { it.kind })
            assertEquals("seed $seed", 450.0, s.descentM, 22.0) // do 5 %
            assertEquals("seed $seed", 3900.0, s.distanceM, 195.0) // do 5 %
        }
    }

    /** Hrot bez prestávky a koniec záznamu uprostred svahu: vyhladenie nesmie zjesť metre. */
    @Test fun recordingEndedMidSlopeKeepsTheDescent() {
        for (seed in 1L..20L) {
            val s = Course(seed, 1.0, 2.0).go(60, 10.0, 180.0).go(60, 10.0, -180.0).summary()
            assertEquals("seed $seed", listOf(Kind.LIFT, Kind.RUN), s.segments.map { it.kind })
            assertEquals("seed $seed", 180.0, s.descentM, 14.0) // do 8 %
        }
    }

    @Test fun standingStillAddsAlmostNothing() {
        for (withSpeed in listOf(true, false)) {
            val s = Course(noiseM = 1.5, altNoise = 4.0).go(1800, 0.0, 0.0, withSpeed).summary()
            assertTrue("prešlo ${s.distanceM} m", s.distanceM < if (withSpeed) 0.1 else 100.0)
            assertEquals(0, s.segments.size)
            assertEquals(0.0, s.descentM, 0.0)
        }
    }

    /** Zistené na skutočnom tablete: po štarte GPS klesne výška o 50 m a poloha skočí, hoci zariadenie leží. */
    @Test fun gpsSettlingWhileLyingStillIsNotARun() {
        val c = Course().go(60, 0.0, 0.0)
        val drift = listOf(50.0, 55.0, 14.0, 12.0, 9.0, 9.0, 10.0, 6.0, 4.0, 2.0, 1.0)
        for ((i, up) in drift.withIndex()) {
            c.points[i] = c.points[i].copy(altitude = 1000 + up, lat = c.points[i].lat + (if (i % 3 == 0) 20 else -10) / 111_195.0)
        }
        val still = c.summary()
        assertEquals(0, still.segments.size)
        assertEquals(0.0, still.distanceM, 0.0)
        val ride = c.go(60, 10.0, -180.0).summary()
        assertEquals(listOf(Kind.RUN), ride.segments.map { it.kind })
        assertEquals(180.0, ride.descentM, 9.0)
    }

    @Test fun jumpAndInaccurateFixAreRejected() {
        val c = Course().go(60, 10.0, -100.0)
        val clean = c.summary()
        val p = c.points[30]
        c.points.add(31, p.copy(timeMs = p.timeMs + 500, lat = p.lat + 0.01))
        c.points.add(40, c.points[39].copy(timeMs = c.points[39].timeMs + 500, accuracy = 80f, lat = p.lat + 0.0005))
        val s = c.summary()
        assertEquals(2, s.rejected)
        assertEquals(clean.distanceM, s.distanceM, 1.0)
        assertEquals(clean.maxSpeed, s.maxSpeed, 0.01)
    }

    @Test fun oneBadSpeedIsNotARecord() {
        val c = Course().go(60, 10.0, -100.0)
        c.points[30] = c.points[30].copy(speed = 40f)
        assertEquals(10.0, c.summary().maxSpeed, 0.01)
    }

    @Test fun lostSignalSplitsRideAndIsNotCounted() {
        val c = Course().go(60, 10.0, -150.0).silence(120)
        c.north += 2000
        c.alt -= 300
        val s = c.go(60, 10.0, -150.0).summary()
        assertEquals(1, s.gaps)
        assertEquals(121_000L, s.gapMs)
        assertEquals(1180.0, s.distanceM, 2 * LAST_STEP) // 2 km bez signálu nevieme, nepočítame
        assertEquals(2, s.runs)
        assertTrue(s.descentM < 300)
    }

    @Test fun shortDropoutDoesNotSplit() {
        val s = Course().go(60, 10.0, -150.0).silence(20).go(60, 10.0, -150.0).summary()
        assertEquals(0, s.gaps)
        assertEquals(1, s.runs)
    }

    @Test fun walkingUpIsNotALift() {
        assertEquals(listOf(Kind.CLIMB), Course().go(900, 0.9, 200.0).summary().segments.map { it.kind })
    }

    @Test fun missingAltitudeAndSpeed() {
        val c = Course().go(100, 10.0, -100.0, withSpeed = false)
        val s = TrackAnalyzer.analyze(c.points.map { it.copy(altitude = null) })
        assertEquals(10.0, s.maxSpeed, 0.1)
        assertEquals(990.0, s.distanceM, LAST_STEP)
        assertTrue(s.segments.isEmpty())
    }

    @Test fun emptyAndSinglePoint() {
        assertEquals(0L, TrackAnalyzer.analyze(emptyList()).durationMs)
        assertEquals(0.0, Course().go(1, 0.0, 0.0).summary().distanceM, 0.0)
        assertFalse(TrackAnalyzer().add(GpsPoint(1, 95.0, 0.0)))
    }

    @Test fun timeGoingBackIsRejected() {
        val c = Course().go(10, 10.0, 0.0)
        c.points += c.points[3]
        assertEquals(1, c.summary().rejected)
    }

    @Test fun exports() {
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("sk"))
        val points = Course().go(2, 10.0, 0.0).silence(60).go(1, 10.0, 0.0).points
        val gpx = toGpx("A & <B>", points)
        javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(gpx.byteInputStream()).apply {
            assertEquals(2, getElementsByTagName("trkseg").length)
            assertEquals(3, getElementsByTagName("trkpt").length)
            assertEquals("A & <B>", getElementsByTagName("name").item(0).textContent)
        }
        val csv = toCsv(points + points.last().copy(altitude = null, accuracy = null, speed = null)).trim().lines()
        assertEquals(5, csv.size)
        assertTrue(csv.all { it.count { ch -> ch == ',' } == 5 })
        assertTrue(csv.last().endsWith(",,,"))
    }
}
