package sk.firn.app.track

import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Súbor sa nedá použiť; text je dôvod pre používateľa. */
class ImportError(message: String) : Exception(message)

private const val MAX_BYTES = 200_000_000L
private const val MAX_POINTS = 500_000
private const val NEW_RIDE_MS = 6 * 3_600_000L

/** Iné aplikácie ukladajú body redšie a pri státí vôbec, preto za výpadok berieme až dve minúty. */
const val IMPORT_GAP_MS = 120_000L

private const val SAMSUNG = ".location_data.json"

fun isTrackFile(name: String): Boolean = name.lowercase().let { it.endsWith(".gpx") || it.endsWith(".tcx") || it.endsWith(SAMSUNG) }

/** Súbor je cudzí vstup: obmedzíme veľkosť aj počet bodov a obsah iba čítame. */
fun readTrack(input: InputStream): List<GpsPoint> {
    val limited = BufferedInputStream(Limited(input))
    val plain = if (limited.peek(2).let { it.size == 2 && it[0] == 0x1f.toByte() && it[1] == 0x8b.toByte() }) {
        BufferedInputStream(Limited(GZIPInputStream(limited))) // Samsung niekedy balí JSON do gzip
    } else limited
    val head = plain.peek(4096).decodeToString().trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    val points = try {
        when {
            head.startsWith("[") -> readSamsung(plain)
            head.startsWith("<") -> if ("<!DOCTYPE" in head || "<!ENTITY" in head) throw ImportError("súbor má nepovolenú hlavičku") else readXml(plain)
            else -> throw ImportError("nie je to GPX, TCX ani trasa zo Samsung Health")
        }
    } catch (e: SAXException) {
        throw e.exception as? ImportError ?: ImportError("súbor je poškodený")
    } catch (_: SerializationException) {
        throw ImportError("súbor je poškodený")
    } catch (_: IllegalArgumentException) {
        throw ImportError("súbor je poškodený")
    }
    if (points.isEmpty()) throw ImportError("neobsahuje body trasy s časom")
    // Nula pri všetkých bodoch znamená, že prístroj výšku nemal.
    val noAltitude = points.all { it.altitude == null || it.altitude == 0.0 }
    return points.sortedBy { it.timeMs }.distinctBy { it.timeMs }.map { if (noAltitude) it.copy(altitude = null) else it }
}

private fun BufferedInputStream.peek(count: Int): ByteArray {
    mark(count)
    val buffer = ByteArray(count)
    var size = 0
    while (size < count) { val n = read(buffer, size, count - size); if (n < 0) break; size += n }
    reset()
    return buffer.copyOf(size)
}

private class Limited(input: InputStream) : FilterInputStream(input) {
    private var total = 0L
    private fun count(n: Int): Int { if (n > 0) total += n; if (total > MAX_BYTES) throw IOException("súbor je príliš veľký"); return n }
    override fun read(): Int = super.read().also { if (it >= 0) count(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = count(super.read(b, off, len))
    override fun markSupported() = false
}

@Serializable
private class SamsungPoint(
    @SerialName("start_time") val time: Long? = null, val latitude: Double? = null, val longitude: Double? = null,
    val altitude: Double? = null, val accuracy: Float? = null,
)

private val lenient = Json { ignoreUnknownKeys = true; coerceInputValues = true }

@OptIn(ExperimentalSerializationApi::class)
private fun readSamsung(input: InputStream): List<GpsPoint> {
    val raw = lenient.decodeFromStream<List<SamsungPoint>>(input)
    if (raw.size > MAX_POINTS) throw ImportError("trasa má priveľa bodov")
    return raw.mapNotNull { p -> if (p.time == null) null else point(p.time, p.latitude, p.longitude, p.altitude, p.accuracy?.takeIf { it > 0 }, null) }
}

private fun point(time: Long, lat: Double?, lon: Double?, altitude: Double?, accuracy: Float?, speed: Float?): GpsPoint? {
    if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
    return GpsPoint(time, lat, lon, altitude?.takeIf { it in -500.0..9000.0 }, accuracy, speed?.takeIf { it in 0f..100f })
}

private fun readXml(input: InputStream): List<GpsPoint> {
    val handler = TrackHandler()
    SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().parse(input, handler)
    if (handler.points.isEmpty() && handler.withoutTime > 0) throw ImportError("body nemajú čas, ide iba o naplánovanú trasu")
    return handler.points
}

/** GPX (trkpt) aj TCX (Trackpoint). */
private class TrackHandler : DefaultHandler() {
    val points = mutableListOf<GpsPoint>()
    var withoutTime = 0
    private val text = StringBuilder()
    private var inside = false
    private var lat: Double? = null
    private var lon: Double? = null
    private var altitude: Double? = null
    private var speed: Float? = null
    private var time: Long? = null

    override fun resolveEntity(publicId: String?, systemId: String?) = InputSource("".reader()) // nič z internetu ani z disku

    override fun startElement(uri: String?, localName: String, qName: String?, attributes: Attributes) {
        text.setLength(0)
        if (localName != "trkpt" && localName != "Trackpoint") return
        inside = true
        lat = attributes.getValue("lat")?.toDoubleOrNull()
        lon = attributes.getValue("lon")?.toDoubleOrNull()
        altitude = null; speed = null; time = null
    }

    override fun characters(ch: CharArray, start: Int, length: Int) { if (inside && text.length < 200) text.append(ch, start, length) }

    override fun endElement(uri: String?, localName: String, qName: String?) {
        if (!inside) return
        val value = text.toString().trim()
        text.setLength(0)
        when (localName) {
            "time", "Time" -> time = parseTime(value)
            "ele", "AltitudeMeters" -> altitude = value.toDoubleOrNull()
            "speed", "Speed" -> speed = value.toFloatOrNull()
            "LatitudeDegrees" -> lat = value.toDoubleOrNull()
            "LongitudeDegrees" -> lon = value.toDoubleOrNull()
            "trkpt", "Trackpoint" -> {
                inside = false
                val t = time
                if (t == null) withoutTime++ else point(t, lat, lon, altitude, null, speed)?.let(points::add)
                if (points.size > MAX_POINTS) throw SAXException(ImportError("trasa má priveľa bodov"))
            }
        }
    }
}

private fun parseTime(value: String): Long? = try {
    OffsetDateTime.parse(value).toInstant().toEpochMilli()
} catch (_: DateTimeException) {
    // GPX má byť v UTC, niektoré aplikácie však Z na konci vynechajú.
    try { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC).toEpochMilli() } catch (_: DateTimeException) { null }
}

/** Jeden súbor môže obsahovať viac dní. Prestávka nad 6 hodín začne novú jazdu. */
fun splitRides(points: List<GpsPoint>): List<List<GpsPoint>> {
    val rides = mutableListOf<List<GpsPoint>>()
    var start = 0
    for (i in 1..points.size) if (i == points.size || points[i].timeMs - points[i - 1].timeMs > NEW_RIDE_MS) {
        rides += points.subList(start, i)
        start = i
    }
    return rides.filter { it.size > 1 }
}

/** Lanovka stúpa okolo 1 m/s a viac, cyklista ani bežec dlhodobo nad 0,5 m/s nevyšliape. */
fun looksLikeSkiing(s: Summary): Boolean = s.runs > 0 && s.segments.any {
    it.kind == Kind.LIFT && it.verticalM >= 50 && it.verticalM / ((it.endMs - it.startMs) / 1000.0) >= 0.6
}

/** Prekrývajú sa aspoň polovicou kratšej z nich? Vtedy ide najskôr o ten istý deň z dvoch aplikácií. */
fun overlaps(a: LongRange, b: LongRange): Boolean {
    val common = minOf(a.last, b.last) - maxOf(a.first, b.first)
    return common > 0 && common * 2 >= minOf(a.last - a.first, b.last - b.first)
}

/** Prejde trasy v ZIP archíve. [visit] dostane názov a obsah jednej položky. */
fun forEachInZip(input: InputStream, visit: (String, InputStream) -> Unit) {
    var entries = 0
    ZipInputStream(BufferedInputStream(input)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++entries > 200_000) throw ImportError("archív má priveľa súborov")
            if (!entry.isDirectory && isTrackFile(entry.name)) visit(entry.name, object : FilterInputStream(zip) { override fun close() = Unit })
        }
    }
}
