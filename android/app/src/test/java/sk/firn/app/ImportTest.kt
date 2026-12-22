package sk.firn.app

import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sk.firn.app.track.GpsPoint
import sk.firn.app.track.IMPORT_GAP_MS
import sk.firn.app.track.ImportError
import sk.firn.app.track.Kind
import sk.firn.app.track.TrackAnalyzer
import sk.firn.app.track.forEachInZip
import sk.firn.app.track.looksLikeSkiing
import sk.firn.app.track.overlaps
import sk.firn.app.track.readTrack
import sk.firn.app.track.splitRides
import sk.firn.app.track.toGpx

private const val START = 1_770_000_000_000L

/** Umelý deň bez údaja o rýchlosti, ako ho exportujú iné aplikácie. [every] = sekúnd medzi bodmi. */
private fun day(every: Int, vararg parts: Triple<Int, Double, Double>, noise: Double = 1.5): List<GpsPoint> {
    val random = Random(3)
    var t = 0; var north = 0.0; var alt = 1000.0
    return buildList {
        for ((seconds, speed, vertical) in parts) repeat(seconds) {
            t++; north += speed; alt += vertical / seconds
            if (t % every == 0) add(GpsPoint(START + t * 1000L, 48.95 + (north + random.nextGaussian() * noise) / 111_195, 19.59, alt + random.nextGaussian() * noise))
        }
    }
}
private val SKI = arrayOf(Triple(300, 5.0, 450.0), Triple(60, 0.0, 0.0), Triple(200, 12.0, -450.0), Triple(60, 0.0, 0.0), Triple(300, 5.0, 450.0), Triple(200, 12.0, -450.0))

class ImportTest {
    private fun read(text: String) = readTrack(text.byteInputStream())
    private fun fails(text: String) = assertThrows(ImportError::class.java) { read(text) }.message!!

    @Test fun ownExportComesBackTheSame() {
        val points = day(1, *SKI)
        val back = read(toGpx("Deň & <x>", points))
        assertEquals(points.map { it.timeMs }, back.map { it.timeMs })
        assertTrue(points.zip(back).all { (a, b) -> abs(a.lat - b.lat) < 1e-6 && abs(a.altitude!! - b.altitude!!) < 0.06 })
    }

    @Test fun otherGpxVariants() {
        val gpx = """<?xml version="1.0"?><gpx xmlns="http://www.topografix.com/GPX/1/1" xmlns:x="urn:x"><metadata><time>2026-02-01T00:00:00Z</time></metadata>
            <wpt lat="1" lon="1"/><trk><trkseg>
            <trkpt lat="48.1" lon="19.1"><ele>900.5</ele><time>2026-02-02T10:00:02+01:00</time><extensions><x:speed>7.5</x:speed></extensions></trkpt>
            <trkpt lat="48.2" lon="19.1"><time>2026-02-02T09:00:01.500Z</time></trkpt>
            <trkpt lat="48.2" lon="19.1"><time>2026-02-02T09:00:03</time></trkpt>
            <trkpt lat="999" lon="19.1"><time>2026-02-02T09:00:04Z</time></trkpt><trkpt lat="48.2" lon="19.1"/></trkseg></trk></gpx>"""
        val p = read(gpx)
        assertEquals(listOf(500L, 1000L), p.zipWithNext { a, b -> b.timeMs - a.timeMs }) // zoradené, všetko v UTC
        assertEquals(7.5f, p[1].speed!!, 0f)
        assertEquals(900.5, p[1].altitude!!, 0.0)
        assertNull(p[0].speed)
    }

    @Test fun tcx() {
        val p = read("""<TrainingCenterDatabase xmlns="u"><Activities><Activity><Lap><Track><Trackpoint><Time>2026-02-02T09:00:00Z</Time>
            <Position><LatitudeDegrees>48.5</LatitudeDegrees><LongitudeDegrees>19.5</LongitudeDegrees></Position><AltitudeMeters>1200</AltitudeMeters>
            </Trackpoint></Track></Lap></Activity></Activities></TrainingCenterDatabase>""").single()
        assertEquals(Triple(48.5, 19.5, 1200.0), Triple(p.lat, p.lon, p.altitude))
    }

    @Test fun samsungJsonAlsoGzipped() {
        val json = """[{"start_time":1746075660000,"latitude":48.9,"longitude":19.6,"altitude":1500.5,"accuracy":4.0,"nove":{"a":1}},
            {"start_time":1746075600000,"latitude":48.8,"longitude":19.6},{"latitude":1.0,"longitude":1.0},{"start_time":1,"latitude":0.0,"longitude":0.0}]"""
        val p = read(json)
        assertEquals(listOf(1746075600000, 1746075660000), p.map { it.timeMs })
        assertNull(p[0].altitude)
        assertEquals(4f, p[1].accuracy!!, 0f)
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(json.toByteArray()) } }.toByteArray()
        assertEquals(p, readTrack(zipped.inputStream()))
    }

    @Test fun badFilesHaveAReason() {
        assertTrue("nie je to" in fails("ahoj"))
        assertTrue("nie je to" in fails(""))
        assertTrue("poškodený" in fails("<gpx><trk>"))
        assertTrue("poškodený" in fails("[{\"start_time\":"))
        assertTrue("bod" in fails("<gpx/>"))
        assertTrue("nemajú čas" in fails("<gpx><trkpt lat=\"48\" lon=\"19\"/></gpx>"))
        assertTrue("nepovolenú" in fails("<!DOCTYPE x [<!ENTITY a SYSTEM \"file:///etc/passwd\">]><gpx>&a;</gpx>"))
    }

    @Test fun skiingIsRecognisedAtAnySamplingAndCyclingIsNot() {
        for (every in listOf(1, 3, 10, 20)) {
            val s = TrackAnalyzer.analyze(day(every, *SKI), IMPORT_GAP_MS)
            assertEquals("po $every s", listOf(Kind.LIFT, Kind.RUN, Kind.LIFT, Kind.RUN), s.segments.map { it.kind })
            assertEquals("po $every s", 900.0, s.descentM, 72.0) // do 8 %
            assertEquals("po $every s", 12.0, s.maxSpeed, 2.0)
            assertTrue(looksLikeSkiing(s))
        }
        // Do kopca 15 km/h so stúpaním 0,35 m/s, potom rýchly zjazd.
        assertFalse(looksLikeSkiing(TrackAnalyzer.analyze(day(1, Triple(1200, 4.0, 420.0), Triple(300, 14.0, -420.0)), IMPORT_GAP_MS)))
    }

    @Test fun moreDaysAreSplitAndDuplicatesFound() {
        val a = day(1, *SKI)
        val b = a.map { it.copy(timeMs = it.timeMs + 86_400_000) }
        assertEquals(listOf(a.size, b.size), splitRides(a + b).map { it.size })
        assertTrue(overlaps(0L..100L, 10L..90L))
        assertTrue(overlaps(0L..100L, 40L..300L))
        assertFalse(overlaps(0L..100L, 90L..300L))
        assertFalse(overlaps(0L..100L, 200L..300L))
    }

    @Test fun zipIsSearchedOnlyForTracks() {
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                for (n in listOf("a/x.csv", "jsons/e/1.com.samsung.health.exercise.location_data.json", "jsons/e/1.live_data.json", "../b.GPX")) { z.putNextEntry(ZipEntry(n)); z.write("[]".toByteArray()) }
            }
        }.toByteArray()
        val names = mutableListOf<String>()
        forEachInZip(bytes.inputStream()) { name, _ -> names += name }
        assertEquals(2, names.size)
    }

    /** Samsung Health pri státí body nezapisuje a za trasu pridáva vlastné značky. */
    @Test fun samsungGpxWithPausesKeepsRunsWhole() {
        var t = START; var alt = 1000.0; var north = 0.0
        val xml = StringBuilder("<gpx creator=\"Samsung Health_0.2\" xmlns=\"http://www.topografix.com/GPX/1/1\"><metadate>x</metadate><trk><trkseg>")
        fun go(seconds: Int, speed: Double, vertical: Double) = repeat(seconds) {
            t += 1000; north += speed; alt += vertical / seconds
            xml.append("<trkpt lat=\"${48.95 + north / 111_195}\" lon=\"19.59\"><ele>$alt</ele><time>${java.time.Instant.ofEpochMilli(t)}</time></trkpt>")
        }
        repeat(2) { go(300, 5.0, 340.0); t += 300_000; go(100, 9.0, -170.0); t += 60_000; go(100, 9.0, -170.0); t += 90_000 }
        xml.append("</trkseg></trk><exerciseinfo><exercisetype>11007</exercisetype></exerciseinfo></gpx>")
        val s = TrackAnalyzer.analyze(read(xml.toString()), IMPORT_GAP_MS)
        assertEquals(listOf(Kind.LIFT, Kind.RUN, Kind.LIFT, Kind.RUN), s.segments.map { it.kind })
        assertEquals(2, s.gaps)
        assertTrue(looksLikeSkiing(s))
    }
}
