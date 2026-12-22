package sk.firn.app.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable data class ResortList(val resorts: List<Resort>)

@Serializable data class Place(val name: String, @SerialName("elevation_m") val elevation: Int)

@Serializable
data class Resort(
    val id: String,
    val name: String,
    val region: String,
    val bottom: Place,
    val top: Place,
    val sections: Map<String, Section>,
) {
    fun section(name: String) = sections[name] ?: Section(known = false, reason = "server údaj neposlal")
}

@Serializable
data class Section(
    val known: Boolean,
    val reason: String? = null,
    @SerialName("source_time") val sourceTime: String? = null,
    @SerialName("fetched_at") val fetchedAt: String? = null,
    val stale: Boolean? = null,
    val data: SectionData? = null,
    @SerialName("last_known") val lastKnown: Section? = null,
)

@Serializable
data class SectionData(
    val state: String? = null,
    val notice: String? = null,
    val hours: String? = null,
    val open: Int? = null,
    val total: Int? = null,
    @SerialName("min_cm") val minCm: Int? = null,
    @SerialName("max_cm") val maxCm: Int? = null,
    @SerialName("temperature_c") val temperature: Double? = null,
    val items: List<Item> = emptyList(),
)

@Serializable
data class Item(
    val code: String? = null,
    val name: String? = null,
    val status: String? = null,
    @SerialName("length_m") val length: Int? = null,
    @SerialName("depth_cm") val depth: Int? = null,
    val condition: String? = null,
)

@Serializable data class Forecast(val known: Boolean, val reason: String? = null, val data: ForecastData? = null)

@Serializable data class ForecastData(val bottom: StationDays, val top: StationDays)

@Serializable
data class StationDays(val name: String, @SerialName("elevation_m") val elevation: Int, val days: List<Day>)

@Serializable
data class Day(
    val date: String,
    @SerialName("temp_min_c") val min: Double? = null,
    @SerialName("temp_max_c") val max: Double? = null,
    @SerialName("snowfall_cm") val snow: Double? = null,
    @SerialName("gusts_kmh") val gusts: Double? = null,
    @SerialName("weather_code") val code: Int? = null,
)

val firnJson = Json { ignoreUnknownKeys = true }

enum class Age { FRESH, UNVERIFIED, STALE, UNKNOWN }

private const val HOUR = 3_600_000L
private val maxSourceAge = mapOf("snow" to 36 * HOUR, "weather" to 3 * HOUR)

/** Rovnaké pravidlá ako server, ale podľa času v telefóne: uložený údaj offline ďalej starne. */
fun Section.age(name: String, nowMs: Long): Age {
    if (!known) return Age.UNKNOWN
    val fetched = fetchedAt?.toMillis() ?: return Age.UNKNOWN
    if (stale == true || nowMs - fetched > 3 * HOUR) return Age.STALE
    val source = sourceTime?.toMillis() ?: return Age.UNVERIFIED
    return if (nowMs - source > (maxSourceAge[name] ?: (24 * HOUR))) Age.STALE else Age.FRESH
}

fun String.toMillis(): Long? = runCatching { OffsetDateTime.parse(this).toInstant().toEpochMilli() }.getOrNull()

/** Skontroluje adresu servera. HTTP dovolí iba debug verzia. */
fun normalizeServer(input: String, allowHttp: Boolean): String? {
    val uri = try { URI(input.trim().trimEnd('/')) } catch (_: URISyntaxException) { return null }
    val okScheme = uri.scheme == "https" || (allowHttp && uri.scheme == "http")
    val plain = uri.userInfo == null && uri.path.isNullOrEmpty() && uri.query == null && uri.fragment == null
    return uri.toString().takeIf { okScheme && plain && !uri.host.isNullOrEmpty() }
}

/** [savedAt] nie je null, keď sme offline a ide o uloženú odpoveď. */
data class Loaded<T>(val value: T, val savedAt: Long? = null)

class ResortRepository(private val dao: FirnDao, private val server: () -> String) {
    suspend fun resorts(): Loaded<ResortList> = load("/api/resorts") { firnJson.decodeFromString(it) }
    suspend fun resort(id: String): Loaded<Resort> = load("/api/resorts/$id") { firnJson.decodeFromString(it) }
    suspend fun forecast(id: String): Loaded<Forecast> = load("/api/resorts/$id/forecast") { firnJson.decodeFromString(it) }

    private suspend fun <T> load(path: String, decode: (String) -> T): Loaded<T> = withContext(Dispatchers.IO) {
        try {
            val body = download(server() + path)
            val value = decode(body)
            dao.save(SavedResponse(path, body, System.currentTimeMillis()))
            Loaded(value)
        } catch (e: IOException) {
            fallback(path, decode, e)
        } catch (e: SerializationException) {
            fallback(path, decode, IOException("Server poslal nečakanú odpoveď", e))
        }
    }

    private suspend fun <T> fallback(path: String, decode: (String) -> T, cause: IOException): Loaded<T> {
        val saved = dao.saved(path) ?: throw cause
        return Loaded(decode(saved.body), saved.savedAt)
    }

    private fun download(url: String): String {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            if (connection.responseCode != 200) throw IOException("Server odpovedal HTTP ${connection.responseCode}")
            val bytes = connection.inputStream.use { it.readNBytesCompat(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) throw IOException("Odpoveď je príliš veľká")
            return bytes.decodeToString()
        } finally {
            connection.disconnect()
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private companion object { const val MAX_BYTES = 2_000_000 }
}
