package sk.firn.app.data

import java.time.OffsetDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class Resort(
    val id: String,
    val name: String,
    val region: String,
    val bottom: Station,
    val top: Station,
    val sections: Map<String, Section>,
) {
    fun section(name: String) = sections[name] ?: Section(known = false, reason = "údaje sa ešte nestiahli")
}

@Serializable
data class Section(
    val known: Boolean,
    val reason: String? = null,
    @SerialName("source_time") val sourceTime: String? = null,
    @SerialName("fetched_at") val fetchedAt: String? = null,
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

@Serializable data class ForecastData(val fetchedAt: Long, val bottom: StationDays, val top: StationDays)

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

/** Rovnaké pravidlá ako backend/firn/service.py. Uložený údaj starne aj offline. */
fun Section.age(name: String, nowMs: Long): Age {
    if (!known) return Age.UNKNOWN
    val fetched = fetchedAt?.toMillis() ?: return Age.UNKNOWN
    if (nowMs - fetched > 3 * HOUR) return Age.STALE
    val source = sourceTime?.toMillis() ?: return Age.UNVERIFIED
    if (source - nowMs > HOUR) return Age.STALE // čas v budúcnosti nedáva zmysel
    return if (nowMs - source > (maxSourceAge[name] ?: (24 * HOUR))) Age.STALE else Age.FRESH
}

fun String.toMillis(): Long? = runCatching { OffsetDateTime.parse(this).toInstant().toEpochMilli() }.getOrNull()
