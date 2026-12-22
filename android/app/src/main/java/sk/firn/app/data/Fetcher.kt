package sk.firn.app.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ConcurrentHashMap

/** Zámerne bez osobných údajov. */
const val USER_AGENT = "ski-status-reader/0.1 (nekomercny osobny projekt)"
private const val AGENT_TOKEN = "ski-status-reader"
private const val MAX_BYTES = 2_000_000
private const val MAX_REDIRECTS = 3
private const val ROBOTS_TTL_MS = 24 * 3_600_000L

class FetchError(reason: String, val retryAfterMs: Long = 0) : Exception(reason)

class Reply(val status: Int, val body: String = "", val location: String? = null, val retryAfter: String? = null)

/** Jedna požiadavka bez presmerovaní. V testoch ju nahradí falošná sieť. */
fun interface Http { @Throws(IOException::class) fun get(url: String): Reply }

val realHttp = Http { url ->
    val c = URI(url).toURL().openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.setRequestProperty("User-Agent", USER_AGENT)
        val status = c.responseCode
        val body = if (status == 200) c.inputStream.use { it.readLimited() } else ""
        Reply(status, body, c.getHeaderField("Location"), c.getHeaderField("Retry-After"))
    } finally {
        c.disconnect()
    }
}

private class TooLarge : IOException()

private fun InputStream.readLimited(): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16_384)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toString("UTF-8")
        out.write(buffer, 0, n)
        if (out.size() > MAX_BYTES) throw TooLarge()
    }
}

/**
 * Slušné sťahovanie: adresy sú pevné v kóde, iba https, iba povolený hostiteľ (aj po presmerovaní),
 * limit veľkosti, timeout a robots.txt. Odmietnutie neobchádzame.
 */
class Fetcher(private val http: Http = realHttp, private val now: () -> Long = System::currentTimeMillis) {
    private val robots = ConcurrentHashMap<String, Pair<Long, Robots>>()

    fun get(url: String, hosts: Set<String>, checkRobots: Boolean = true): String {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            val host = allowedHost(current, hosts)
            if (checkRobots && !robotsAllow(host, current)) throw FetchError("robots.txt sťahovanie nepovoľuje alebo je nedostupný")
            val reply = request(current)
            if (reply.status in REDIRECTS) current = resolve(current, reply.location)
            else if (reply.status == 200) return reply.body
            else throw FetchError("server odpovedal HTTP ${reply.status}", if (reply.status in BUSY) seconds(reply.retryAfter) else 0)
        }
        throw FetchError("priveľa presmerovaní")
    }

    private fun allowedHost(url: String, hosts: Set<String>): String {
        val uri = try { URI(url) } catch (_: URISyntaxException) { null }
        val ok = uri != null && uri.scheme == "https" && uri.host in hosts && uri.port in setOf(-1, 443) && uri.userInfo == null
        return if (ok) uri.host else throw FetchError("adresa nie je v zozname povolených")
    }

    private fun resolve(from: String, location: String?): String =
        try { URI(from).resolve(location.orEmpty()).toString() } catch (_: IllegalArgumentException) { throw FetchError("chybné presmerovanie") }

    private fun request(url: String): Reply = try {
        http.get(url)
    } catch (_: SocketTimeoutException) {
        throw FetchError("vypršal časový limit")
    } catch (_: TooLarge) {
        throw FetchError("odpoveď je príliš veľká")
    } catch (e: IOException) {
        throw FetchError("chyba spojenia (${e.javaClass.simpleName})")
    }

    /** RFC 9309: 4xx = bez obmedzení, chyba siete alebo 5xx = nesťahovať. */
    private fun robotsAllow(host: String, url: String): Boolean {
        val saved = robots[host]?.takeIf { now() - it.first < ROBOTS_TTL_MS }?.second
        val rules = saved ?: run {
            var address = "https://$host/robots.txt"
            var reply: Reply
            var hops = 0
            while (true) {
                reply = try { allowedHost(address, setOf(host)); request(address) } catch (_: FetchError) { return false }
                if (reply.status !in REDIRECTS) break
                if (hops++ == MAX_REDIRECTS) return false
                address = try { resolve(address, reply.location) } catch (_: FetchError) { return false }
            }
            val parsed = when (reply.status) {
                200 -> Robots.parse(reply.body)
                in 400..499 -> if (reply.status == 429) return false else Robots(emptyList())
                else -> return false
            }
            robots[host] = now() to parsed
            parsed
        }
        val uri = URI(url)
        return rules.allows((uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: ""))
    }

    private fun seconds(value: String?): Long = (value?.toLongOrNull()?.coerceIn(0, 86_400) ?: 0) * 1000

    private companion object {
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        val BUSY = setOf(429, 503)
    }
}

/** Pravidlá, ktoré sa nás týkajú. Vyhráva najdlhšie pravidlo, pri zhode Allow. */
class Robots(private val rules: List<Pair<Boolean, String>>) {
    fun allows(path: String): Boolean = rules
        .filter { (_, pattern) -> matches(pattern, path) }
        .maxWithOrNull(compareBy({ it.second.length }, { it.first }))?.first ?: true

    private fun matches(pattern: String, path: String): Boolean {
        val end = pattern.endsWith("$")
        val body = pattern.removeSuffix("$").split("*").joinToString(".*") { Regex.escape(it) }
        return Regex(if (end) "^$body$" else "^$body").containsMatchIn(path)
    }

    companion object {
        fun parse(text: String): Robots {
            val mine = mutableListOf<Pair<Boolean, String>>()
            val all = mutableListOf<Pair<Boolean, String>>()
            var hasMine = false
            var agents = mutableListOf<String>()
            var inRules = false
            for (line in text.lineSequence()) {
                val (key, value) = line.substringBefore('#').split(":", limit = 2).map { it.trim() }.takeIf { it.size == 2 } ?: continue
                when (key.lowercase()) {
                    "user-agent" -> {
                        if (inRules) { agents = mutableListOf(); inRules = false }
                        agents += value.lowercase()
                        if (AGENT_TOKEN in agents) hasMine = true
                    }
                    "allow", "disallow" -> {
                        inRules = true
                        if (value.isEmpty()) continue
                        val rule = (key.lowercase() == "allow") to value
                        if (AGENT_TOKEN in agents) mine += rule
                        if ("*" in agents) all += rule
                    }
                }
            }
            return Robots(if (hasMine) mine else all)
        }
    }
}
