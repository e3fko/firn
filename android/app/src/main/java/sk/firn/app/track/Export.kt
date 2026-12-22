package sk.firn.app.track

import java.time.Instant
import java.util.Locale

/** GPX 1.1. Výpadok signálu začne nový <trkseg>, aby mapa neukázala vymyslenú priamku. */
fun toGpx(name: String, points: List<GpsPoint>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    append("<gpx version=\"1.1\" creator=\"Firn\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
    append("<trk><name>").append(name.xml()).append("</name>\n<trkseg>\n")
    var previous: GpsPoint? = null
    for (p in points) {
        if (previous != null && p.timeMs - previous.timeMs > TrackAnalyzer.GAP_MS) append("</trkseg>\n<trkseg>\n")
        append("<trkpt lat=\"${p.lat.fixed(7)}\" lon=\"${p.lon.fixed(7)}\">")
        p.altitude?.let { append("<ele>${it.fixed(1)}</ele>") }
        append("<time>${Instant.ofEpochMilli(p.timeMs)}</time></trkpt>\n")
        previous = p
    }
    append("</trkseg>\n</trk>\n</gpx>\n")
}

fun toCsv(points: List<GpsPoint>): String = buildString {
    append("time_utc,latitude,longitude,altitude_m,accuracy_m,speed_ms\n")
    for (p in points) {
        append(Instant.ofEpochMilli(p.timeMs)).append(',').append(p.lat.fixed(7)).append(',').append(p.lon.fixed(7))
        append(',').append(p.altitude?.fixed(1).orEmpty())
        append(',').append(p.accuracy?.toDouble()?.fixed(1).orEmpty())
        append(',').append(p.speed?.toDouble()?.fixed(2).orEmpty()).append('\n')
    }
}

// Vždy desatinná bodka, aj v slovenskom telefóne.
private fun Double.fixed(digits: Int) = String.format(Locale.ROOT, "%.${digits}f", this)

private fun String.xml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
