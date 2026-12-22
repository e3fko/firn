package sk.firn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import sk.firn.app.data.Age
import sk.firn.app.data.Resort
import sk.firn.app.data.Section
import sk.firn.app.data.age
import sk.firn.app.data.firnJson
import sk.firn.app.data.normalizeServer
import sk.firn.app.data.toMillis

class ApiTest {
    private val now = "2026-12-22T19:00:00+01:00".toMillis()!!
    private fun section(source: String?, fetched: String = "2026-12-22T18:50:00+01:00", stale: Boolean? = null) =
        Section(known = true, sourceTime = source, fetchedAt = fetched, stale = stale)

    @Test fun ageKeepsGrowingOffline() {
        assertEquals(Age.FRESH, section("2026-12-22T07:30:00+01:00").age("slopes", now))
        assertEquals(Age.UNVERIFIED, section(null).age("snow", now))
        assertEquals(Age.STALE, section("2026-12-16T08:32:00+01:00").age("snow", now))
        assertEquals(Age.STALE, section("2026-12-22T07:30:00+01:00", "2026-12-22T10:00:00+01:00", false).age("slopes", now))
        assertEquals(Age.UNKNOWN, Section(known = false, reason = "HTTP 500").age("snow", now))
    }

    @Test fun parsesUnknownSectionAndIgnoresNewFields() {
        val json = """{"id":"x","name":"X","region":"R","nove":1,
            "bottom":{"name":"a","elevation_m":1},"top":{"name":"b","elevation_m":2},
            "sections":{"snow":{"known":false,"reason":"HTTP 500","data":null,"last_known":{"known":true,"data":{"max_cm":30}}}}}"""
        val r = firnJson.decodeFromString<Resort>(json)
        assertNull(r.section("snow").data)
        assertEquals(30, r.section("snow").lastKnown?.data?.maxCm)
        assertEquals(false, r.section("lifts").known)
    }

    @Test fun serverAddress() {
        assertEquals("http://127.0.0.1:8000", normalizeServer(" http://127.0.0.1:8000/ ", allowHttp = true))
        assertNull(normalizeServer("http://127.0.0.1:8000", allowHttp = false))
        assertEquals("https://firn.example", normalizeServer("https://firn.example", allowHttp = false))
        for (bad in listOf("", "firn", "ftp://a", "https://", "https://a/b", "https://u:p@a", "https://a b", "file:///x")) {
            assertNull(bad, normalizeServer(bad, allowHttp = true))
        }
    }
}
