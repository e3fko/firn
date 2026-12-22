package sk.firn.app

import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sk.firn.app.data.Age
import sk.firn.app.data.FetchError
import sk.firn.app.data.Fetcher
import sk.firn.app.data.Http
import sk.firn.app.data.Reply
import sk.firn.app.data.ResortRepository
import sk.firn.app.data.Robots
import sk.firn.app.data.SECTIONS
import sk.firn.app.data.SOURCES
import sk.firn.app.data.Section
import sk.firn.app.data.Storage
import sk.firn.app.data.age
import sk.firn.app.data.clean
import sk.firn.app.data.fetchInterval
import sk.firn.app.data.integer
import sk.firn.app.data.localTime
import sk.firn.app.data.status
import sk.firn.app.data.toMillis

/** Tie isté skrátené ukážky, na ktorých sa testuje backend. Žiadny test nejde na živý web. */
private fun page(name: String) = File("../../backend/tests/fixtures/$name.html").readText()
private const val FETCHED = "2026-12-22T19:00:00+01:00"
private fun source(id: String) = SOURCES.first { it.id == id }
private val PAGES = mapOf(
    "jasna" to mapOf("lifts" to page("jasna_lifts"), "slopes" to page("jasna_slopes")),
    "kubinska" to mapOf("lifts" to page("kubinska_lifts"), "slopes" to page("kubinska_slopes")),
    "velka-raca" to mapOf("main" to page("raca")),
    "kalnica" to mapOf("main" to page("kalnica")),
)
private fun parse(id: String, change: (Map<String, String>) -> Map<String, String> = { it }) =
    source(id).parse(change(PAGES.getValue(id)).mapValues { Result.success(it.value) }, FETCHED)
private fun Map<String, Section>.data(name: String) = getValue(name).data!!
private fun Section.at() = sourceTime?.toMillis()

class SourcesTest {
    @Test fun jasna() {
        val s = parse("jasna")
        assertEquals("open", s.data("status").state)
        assertEquals(1 to 2, s.data("lifts").open to s.data("lifts").total)
        assertEquals("2026-12-22T18:30:00+01:00".toMillis(), s.getValue("lifts").at())
        assertEquals("2026-12-22T18:24:00+01:00".toMillis(), s.getValue("slopes").at())
        assertEquals(listOf("open", "closed"), s.data("slopes").items.map { it.status })
        assertEquals(listOf(60, null), s.data("snow").items.map { it.depth }) // prázdne nie je 0
        assertFalse(s.getValue("weather").known)
    }

    @Test fun jasnaStatusComesFromTextNotIconNumber() {
        val s = parse("jasna") { it + ("lifts" to it.getValue("lifts").replace("alt=\"V prevádzke\" title=\"V prevádzke\"", "alt=\"Údržba\"")) }
        assertEquals("unknown", s.data("lifts").items[0].status)
        assertEquals(0, s.data("lifts").open)
    }

    @Test fun kubinska() {
        val s = parse("kubinska")
        assertEquals("open", s.data("status").state)
        assertEquals("8:30 - 15:30", s.data("status").hours)
        assertEquals(1 to 2, s.data("lifts").open to s.data("lifts").total) // zipline sa nepočíta
        assertNull(s.getValue("lifts").sourceTime)
        assertNotNull(s.getValue("slopes").sourceTime)
        val slope = s.data("slopes").items[0]
        assertEquals(Triple("1a", "Pretekárska Super G I.", 1650), Triple(slope.code, slope.name, slope.length))
        assertEquals(listOf(50, null), s.data("snow").items.map { it.depth })
        assertEquals(3.0, s.data("weather").temperature!!, 0.0)
    }

    @Test fun kubinskaConflictingIconIsUnknown() {
        val s = parse("kubinska") { it + ("lifts" to it.getValue("lifts").replace("alt=\"Tick\"", "alt=\"Cross\"")) }
        assertEquals(listOf("unknown", "closed", "unknown"), s.data("lifts").items.map { it.status })
    }

    @Test fun velkaRacaKeepsBothDates() {
        val s = parse("velka-raca")
        assertEquals("closed", s.data("status").state)
        assertEquals("Opäť otvoríme 25.12. o 8:30.", s.data("status").notice)
        assertEquals("2026-12-21T05:15:00+01:00".toMillis(), s.getValue("status").at())
        assertEquals("2026-12-16T08:32:00+01:00".toMillis(), s.getValue("snow").at())
        assertEquals(1, s.data("lifts").total)
        assertEquals("ALPHA Dedovka" to 1200, s.data("lifts").items[0].let { it.name to it.length })
        assertEquals(1300, s.data("slopes").items[0].length)
    }

    @Test fun kalnicaIgnoresOldNews() {
        val s = parse("kalnica")
        assertEquals(30, s.data("snow").maxCm) // nie 70 cm z novinky
        assertEquals("closed", s.data("status").state)
        assertEquals("09:00 - 12:00, 13:00 - 16:00", s.data("status").hours)
        assertEquals(6.5, s.data("weather").temperature!!, 0.0)
        val broken = parse("kalnica") { mapOf("main" to it.getValue("main").replace("Výška snehu", "Iné")) }
        assertTrue("Výška snehu" in broken.getValue("snow").reason!!)
    }

    @Test fun brokenPageIsUnknownWithReason() {
        for (s in SOURCES) for (html in listOf("", "<html><body>Údržba</body></html>", "\u0000<table>", "<table></table>".repeat(50))) {
            val sections = s.parse(s.pages.mapValues { Result.success(html) }, FETCHED)
            assertEquals(SECTIONS, sections.keys.toList())
            for (x in sections.values) assertTrue(s.id, !x.known && x.data == null && !x.reason.isNullOrEmpty())
        }
    }

    @Test fun emptyTableIsNotZeroLifts() {
        val s = parse("jasna") { it + ("lifts" to "<table id=\"lanovky_table\"><tbody></tbody></table>") }
        assertTrue("prázdna" in s.getValue("lifts").reason!!)
        assertTrue(s.getValue("slopes").known)
    }

    @Test fun everyResortHasAMapAroundItsStations() {
        for (s in SOURCES) {
            val features = Json.parseToJsonElement(File("../../web/maps/${s.id}.geojson").readText()).jsonObject.getValue("features").jsonArray
            val kinds = features.map { it.jsonObject.getValue("properties").jsonObject.getValue("kind").jsonPrimitive.content }
            assertTrue(s.id, "lift" in kinds && "slope" in kinds)
            fun first(e: JsonElement): JsonArray = e.jsonArray.let { if (it[0] is JsonArray) first(it[0]) else it }
            val near = features.map { first(it.jsonObject.getValue("geometry").jsonObject.getValue("coordinates")) }
            assertTrue(s.id, near.any { Math.abs(it[1].jsonPrimitive.double - s.bottom.lat) < 0.02 && Math.abs(it[0].jsonPrimitive.double - s.bottom.lon) < 0.03 })
        }
    }

    @Test fun cleaning() {
        assertEquals("abc[31m d e", clean("a\u200bb\u202ec\u001b[31m\uDB40\uDC41 d\n\te"))
        assertEquals(80, clean("x".repeat(1_000_000))!!.length)
        assertNull(clean(" \u200b "))
        assertEquals(listOf(1650, 60, 0, null, null, null), listOf("1 650 m", "60", "0", "-", "", null).map(::integer))
        assertNull(localTime("32.13.2026 25:61"))
        assertEquals("open", status(" Otvorené "))
        assertEquals("unknown", status("nie je v prevádzke"))
    }

    @Test fun ageKeepsGrowingOffline() {
        val now = FETCHED.toMillis()!!
        fun section(source: String?, fetched: String = FETCHED) = Section(known = true, sourceTime = source, fetchedAt = fetched)
        assertEquals(Age.FRESH, section("2026-12-22T07:30:00+01:00").age("slopes", now))
        assertEquals(Age.UNVERIFIED, section(null).age("snow", now))
        assertEquals(Age.STALE, section("2026-12-16T08:32:00+01:00").age("snow", now))
        assertEquals(Age.STALE, section("2026-12-22T07:30:00+01:00", "2026-12-22T10:00:00+01:00").age("slopes", now))
        assertEquals(Age.STALE, section("2026-12-24T07:30:00+01:00").age("slopes", now))
        assertEquals(Age.UNKNOWN, Section(known = false, reason = "HTTP 500").age("snow", now))
    }
}

private class FakeWeb(var reply: (String) -> Reply?) : Http {
    val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
    override fun get(url: String): Reply {
        asked += url
        return reply(url) ?: if (url.endsWith("/robots.txt")) Reply(404) else throw IOException("nečakaná adresa $url")
    }
    val pages get() = asked.filter { !it.endsWith("/robots.txt") && "open-meteo" !in it }
}

private fun live(url: String): Reply? {
    for (s in SOURCES) for ((key, address) in s.pages) if (address == url) return Reply(200, PAGES.getValue(s.id).getValue(key))
    return if ("open-meteo" in url) Reply(200, "[$DAYS,$DAYS]") else null
}
private const val DAYS = """{"daily":{"time":["2026-12-22"],"temperature_2m_min":[-8.0],"temperature_2m_max":[null],
    "snowfall_sum":[2.1],"wind_gusts_10m_max":[40],"weather_code":[3]}}"""

class RepositoryTest {
    private var now = "2026-12-22T12:00:00+01:00".toMillis()!!
    private var online = true
    private val saved = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val web = FakeWeb(::live)
    private val storage = object : Storage {
        override suspend fun read(key: String) = saved[key]
        override suspend fun write(key: String, body: String, nowMs: Long) { saved[key] = body }
    }
    private fun repository() = ResortRepository(storage, Fetcher(web, { now }), CoroutineScope(Dispatchers.Default), { online }, { now })
    private fun minutes(n: Int) { now += n * 60_000L }

    @Test fun downloadsAtMostOncePer30Minutes() = runBlocking {
        repository().refreshAll()
        assertEquals(6, web.pages.size)
        minutes(29)
        repository().refreshAll() // aj po reštarte aplikácie
        assertEquals(6, web.pages.size)
        minutes(1)
        repository().refreshAll()
        assertEquals(12, web.pages.size)
        assertEquals(1, repository().resort("jasna").section("lifts").data?.open)
    }

    @Test fun nightIntervalIsTwoHours() {
        assertEquals(30 * 60_000L, fetchInterval("2026-12-22T20:59:00+01:00".toMillis()!!))
        assertEquals(120 * 60_000L, fetchInterval("2026-12-22T21:00:00+01:00".toMillis()!!))
        assertEquals(120 * 60_000L, fetchInterval("2026-12-22T05:59:00+01:00".toMillis()!!))
    }

    @Test fun failureKeepsOldValueOnlyAsLastKnownAndBacksOff() = runBlocking {
        val r = repository()
        r.refresh("velka-raca")
        minutes(30)
        web.reply = { if (it.endsWith("robots.txt")) null else Reply(500) }
        r.refresh("velka-raca")
        val snow = r.resort("velka-raca").section("snow")
        assertFalse(snow.known)
        assertNull(snow.data)
        assertTrue("HTTP 500" in snow.reason!!)
        assertNotNull(snow.lastKnown?.data)
        val before = web.pages.size
        minutes(59)
        r.refresh("velka-raca")
        assertEquals(before, web.pages.size)
        minutes(1)
        r.refresh("velka-raca") // druhá chyba po sebe, posledný známy údaj ostáva
        assertEquals(before + 1, web.pages.size)
        assertNotNull(r.resort("velka-raca").section("snow").lastKnown?.data)
    }

    @Test fun retryAfterIsRespected() = runBlocking {
        web.reply = { if (it.endsWith("robots.txt")) null else Reply(429, retryAfter = "14400") }
        repository().refresh("kalnica")
        assertEquals(now + 4 * 3_600_000L, repository().nextAt(listOf("kalnica")))
    }

    @Test fun offlineAsksNobodyAndDoesNotUseUpTheAttempt() = runBlocking {
        online = false
        repository().refreshAll()
        assertEquals(0, web.asked.size)
        online = true
        repository().refreshAll()
        assertEquals(6, web.pages.size)
    }

    @Test fun forecastIsParsedAndMissingValueStaysMissing() = runBlocking {
        repository().refresh("jasna")
        val f = repository().forecast("jasna").data!!
        assertEquals(2004, f.top.elevation)
        assertEquals(-8.0, f.top.days[0].min!!, 0.0)
        assertNull(f.top.days[0].max)
        minutes(60)
        web.reply = { if ("open-meteo" in it) Reply(200, "<html>") else live(it) }
        repository().refresh("jasna")
        val broken = repository().forecast("jasna")
        assertEquals(f.fetchedAt, broken.data?.fetchedAt)
        assertTrue("nečakaná odpoveď" in broken.error!!)
    }
}

class FetcherTest {
    private val hosts = setOf("a.sk")
    private fun fails(web: FakeWeb, url: String) = assertThrows(url, FetchError::class.java) { Fetcher(web).get(url, hosts) }.message!!

    @Test fun onlyKnownHttpsHosts() {
        val web = FakeWeb { Reply(200, "x") }
        for (bad in listOf("http://a.sk/", "https://localhost/", "https://127.0.0.1/", "https://a.sk:8443/", "https://u@a.sk/", "https://a.sk@b.sk/", "file:///etc/passwd", "https://b.sk/", "zle"))
            fails(web, bad)
        assertEquals(0, web.asked.size)
    }

    @Test fun redirectOutsideIsNotFollowed() {
        for (target in listOf("https://b.sk/", "http://a.sk/", "https://127.0.0.1/", "//b.sk/")) {
            val web = FakeWeb { if (it == "https://a.sk/") Reply(302, location = target) else null }
            fails(web, "https://a.sk/")
            assertEquals(listOf("https://a.sk/robots.txt", "https://a.sk/"), web.asked)
        }
        assertEquals("ok", Fetcher(FakeWeb { if (it == "https://a.sk/") Reply(301, location = "/x") else if (it.endsWith("/x")) Reply(200, "ok") else null }).get("https://a.sk/", hosts))
        assertTrue("presmerovaní" in fails(FakeWeb { if (it.endsWith("robots.txt")) null else Reply(302, location = "/") }, "https://a.sk/"))
    }

    @Test fun robotsAreRespected() {
        fun allowed(robots: Reply, url: String = "https://a.sk/x") = runCatching {
            Fetcher(FakeWeb { if (it.endsWith("robots.txt")) robots else Reply(200, "ok") }).get(url, hosts)
        }.isSuccess
        assertTrue(allowed(Reply(404)))
        assertFalse(allowed(Reply(500)))
        assertFalse(allowed(Reply(200, "User-agent: *\nDisallow: /")))
        assertTrue(allowed(Reply(200, "User-agent: *\nDisallow:")))
        assertTrue(allowed(Reply(200, "User-agent: GPTBot\nDisallow: /\n\nUser-agent: *\nDisallow: /admin")))
        assertFalse(allowed(Reply(200, "User-agent: *\nAllow: /\n\nUser-agent: ski-status-reader\nDisallow: /")))
        val r = Robots.parse("User-agent: *\nDisallow: /a\nAllow: /a/b\nDisallow: /*.pdf$")
        assertFalse(r.allows("/a/c")); assertTrue(r.allows("/a/b")); assertFalse(r.allows("/z.pdf")); assertTrue(r.allows("/z.pdf?x"))
    }

    @Test fun timeoutHasAReason() {
        assertTrue("limit" in fails(FakeWeb { if (it.endsWith("robots.txt")) null else throw SocketTimeoutException() }, "https://a.sk/"))
    }
}
