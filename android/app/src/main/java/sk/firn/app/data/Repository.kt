package sk.firn.app.data

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val MINUTE = 60_000L
private const val FORECAST_HOST = "api.open-meteo.com"

/** Kedy sa smie sťahovať znova. Cez deň po 30 minútach, v noci (21–6 h) po 2 hodinách. */
fun fetchInterval(nowMs: Long): Long {
    val hour = Instant.ofEpochMilli(nowMs).atZone(BRATISLAVA).hour
    return if (hour >= 21 || hour < 6) 120 * MINUTE else 30 * MINUTE
}

/** Po každom ďalšom zlyhaní sa čakanie zdvojnásobí, najviac na 6 hodín. */
fun backoff(nowMs: Long, failures: Int): Long =
    max(fetchInterval(nowMs), min(30 * MINUTE shl min(failures, 10), 360 * MINUTE))

@Serializable
private data class Saved<T>(val nextAt: Long = 0, val failures: Int = 0, val value: T? = null, val error: String? = null)

/** [error] = posledné sťahovanie zlyhalo; [data] môžu byť staršie a vtedy sú označené časom. */
data class Forecast(val data: ForecastData?, val error: String?)

/** Kde sa údaje uchovajú. V aplikácii je to Room, v testoch mapa. */
interface Storage {
    suspend fun read(key: String): String?
    suspend fun write(key: String, body: String, nowMs: Long)
}

class RoomStorage(private val dao: FirnDao) : Storage {
    override suspend fun read(key: String) = dao.saved(key)?.body
    override suspend fun write(key: String, body: String, nowMs: Long) = dao.save(SavedResponse(key, body, nowMs))
}

/**
 * Údaje stredísk bez servera: telefón číta weby sám a výsledok si uloží.
 * Sťahovanie beží v [scope] aplikácie, aby ho zatvorenie obrazovky nezahodilo v polovici.
 */
class ResortRepository(
    private val storage: Storage,
    private val fetcher: Fetcher,
    private val scope: CoroutineScope,
    val online: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun resorts(): List<Resort> = SOURCES.map { resort(it.id) }

    suspend fun resort(id: String): Resort {
        val s = source(id)
        return Resort(s.id, s.name, s.region, s.bottom, s.top, read<Map<String, Section>>("resort/$id").value.orEmpty())
    }

    suspend fun forecast(id: String): Forecast = read<ForecastData>("forecast/$id").let { Forecast(it.value, it.error) }

    /** Najbližší čas, keď sa smie sťahovať; 0 = hneď. */
    suspend fun nextAt(ids: List<String> = SOURCES.map { it.id }): Long = ids.minOf { read<Map<String, Section>>("resort/$it").nextAt }

    suspend fun refreshAll() { SOURCES.map { s -> scope.async(Dispatchers.IO) { refreshResort(s) } }.awaitAll() }

    suspend fun refresh(id: String) {
        val s = source(id)
        listOf(scope.async(Dispatchers.IO) { refreshResort(s) }, scope.async(Dispatchers.IO) { refreshForecast(s) }).awaitAll()
    }

    private fun source(id: String) = SOURCES.first { it.id == id }

    private suspend fun refreshResort(s: Source) = claimed<Map<String, Section>>("resort/${s.id}", ::fetchInterval) { old ->
        var wait = 0L
        val pages = s.pages.mapValues { (_, url) ->
            try { Result.success(fetcher.get(url, s.hosts)) } catch (e: FetchError) {
                wait = max(wait, e.retryAfterMs)
                Result.failure(e)
            }
        }
        val fetchedAt = Instant.ofEpochMilli(now()).truncatedTo(ChronoUnit.SECONDS).atZone(BRATISLAVA).toOffsetDateTime().toString()
        val sections = s.parse(pages, fetchedAt).mapValues { (name, new) ->
            // Starý údaj nikdy neukážeme ako aktuálny, iba oddelene ako posledný známy.
            val before = old?.get(name)
            if (new.known) new else new.copy(lastKnown = before?.takeIf { it.known } ?: before?.lastKnown)
        }
        Outcome(sections, pages.values.firstNotNullOfOrNull { it.exceptionOrNull()?.message }, wait)
    }

    private suspend fun refreshForecast(s: Source) = claimed<ForecastData>("forecast/${s.id}", { 60 * MINUTE }) { old ->
        try {
            // Verejné API určené pre programy; robots.txt sa týka prehliadania webu.
            Outcome(parseForecast(s, fetcher.get(forecastUrl(s), setOf(FORECAST_HOST), checkRobots = false), now()), null, 0)
        } catch (e: FetchError) { Outcome(old, e.message, e.retryAfterMs) }
    }

    private class Outcome<T>(val value: T?, val error: String?, val retryAfterMs: Long)

    /** Čas ďalšieho pokusu zapíše ešte pred sťahovaním, takže limit platí aj po páde aplikácie. */
    private suspend inline fun <reified T> claimed(key: String, crossinline interval: (Long) -> Long, crossinline load: suspend (T?) -> Outcome<T>) {
        locks.getOrPut(key) { Mutex() }.withLock {
            val start = now()
            val saved = read<T>(key)
            // Čas v telefóne sa dá posunúť dozadu; vtedy by sme inak čakali donekonečna.
            val blocked = start < saved.nextAt && saved.nextAt - start <= 24 * 60 * MINUTE
            if (blocked || !online()) return // bez internetu sa nikoho nepýtame, pokus sa nepočíta
            write(key, saved.copy(nextAt = start + interval(start)))
            val result = load(saved.value)
            val failures = if (result.error == null) 0 else saved.failures + 1
            val wait = if (failures == 0) interval(start) else max(backoff(start, failures), result.retryAfterMs)
            write(key, Saved(start + wait, failures, result.value, result.error))
        }
    }

    private suspend inline fun <reified T> read(key: String): Saved<T> = try {
        storage.read(key)?.let { firnJson.decodeFromString<Saved<T>>(it) } ?: Saved()
    } catch (_: SerializationException) { Saved() }

    private suspend inline fun <reified T> write(key: String, saved: Saved<T>) = storage.write(key, firnJson.encodeToString(saved), now())
}

private val DAILY = listOf("temperature_2m_min", "temperature_2m_max", "snowfall_sum", "wind_gusts_10m_max", "weather_code")

fun forecastUrl(s: Source): String {
    val stations = listOf(s.bottom, s.top)
    return "https://$FORECAST_HOST/v1/forecast?latitude=${stations.joinToString(",") { it.lat.toString() }}" +
        "&longitude=${stations.joinToString(",") { it.lon.toString() }}&elevation=${stations.joinToString(",") { it.elevation.toString() }}" +
        "&daily=${DAILY.joinToString(",")}&timezone=Europe/Bratislava&forecast_days=7"
}

fun parseForecast(s: Source, body: String, nowMs: Long): ForecastData = try {
    val both = firnJson.parseToJsonElement(body).jsonArray
    fun days(station: Station, raw: JsonObject): StationDays {
        val daily = raw.getValue("daily").jsonObject
        fun value(field: String, i: Int): JsonPrimitive = (daily.getValue(field) as JsonArray)[i].jsonPrimitive
        return StationDays(station.name, station.elevation, daily.getValue("time").jsonArray.mapIndexed { i, day ->
            Day(
                day.jsonPrimitive.contentOrNull.orEmpty().take(10), value(DAILY[0], i).doubleOrNull, value(DAILY[1], i).doubleOrNull,
                value(DAILY[2], i).doubleOrNull, value(DAILY[3], i).doubleOrNull, value(DAILY[4], i).intOrNull,
            )
        })
    }
    ForecastData(nowMs, days(s.bottom, both[0].jsonObject), days(s.top, both[1].jsonObject))
} catch (e: RuntimeException) { // zlý JSON, chýbajúce pole, iný typ
    throw FetchError("nečakaná odpoveď predpovede (${e.javaClass.simpleName})")
}
