package sk.firn.app.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

val SLOVAK: Locale = Locale.forLanguageTag("sk")

fun km(m: Double): String = String.format(SLOVAK, "%.2f km", m / 1000)
fun meters(m: Double): String = "${m.roundToInt()} m"
fun kmh(ms: Double): String = String.format(SLOVAK, "%.1f km/h", ms * 3.6)
fun degrees(c: Double?): String = c?.let { "${it.roundToInt()} °C" } ?: "–"

fun duration(ms: Long): String {
    val s = ms / 1000
    return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
}

private fun format(pattern: String) = DateTimeFormatter.ofPattern(pattern, SLOVAK).withZone(ZoneId.systemDefault())

fun dateTime(ms: Long): String = format("d. M. yyyy HH:mm").format(Instant.ofEpochMilli(ms))
fun shortTime(ms: Long): String = format("d. M. HH:mm").format(Instant.ofEpochMilli(ms))
fun fileTime(ms: Long): String = format("yyyy-MM-dd-HHmm").format(Instant.ofEpochMilli(ms))
fun dayName(date: String): String =
    runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d. M.", SLOVAK)) }.getOrDefault(date)

fun weatherText(code: Int?): String = when (code) {
    0 -> "jasno"
    1 -> "takmer jasno"
    2 -> "polooblačno"
    3 -> "zamračené"
    45, 48 -> "hmla"
    51, 53, 55 -> "mrholenie"
    56, 57 -> "mrznúce mrholenie"
    61, 63, 65 -> "dážď"
    66, 67 -> "mrznúci dážď"
    71, 73, 75, 77 -> "sneženie"
    80, 81, 82 -> "prehánky"
    85, 86 -> "snehové prehánky"
    95, 96, 99 -> "búrka"
    else -> "neznáme"
}
