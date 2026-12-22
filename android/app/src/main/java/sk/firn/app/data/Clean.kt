package sk.firn.app.data

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Čistenie textu z cudzích webov. Pravidlá sú rovnaké ako v backend/firn/clean.py. */
val BRATISLAVA: ZoneId = ZoneId.of("Europe/Bratislava")
const val MAX_NAME = 80
const val MAX_NOTICE = 400

private val INVISIBLE = setOf(
    Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
).map { it.toInt() }.toSet()
private val SPACES = Regex(" +")

/** Odstráni riadiace a neviditeľné znaky, zlúči medzery a skráti. Prázdny text je null. */
fun clean(text: String?, limit: Int = MAX_NAME): String? {
    if (text == null) return null
    val out = StringBuilder()
    text.take(limit * 50).codePoints().forEach { c ->
        if (Character.isWhitespace(c) || Character.isSpaceChar(c)) out.append(' ')
        else if (Character.getType(c) !in INVISIBLE) out.appendCodePoint(c)
    }
    val short = out.replace(SPACES, " ").trim()
    return when {
        short.isEmpty() -> null
        short.length <= limit -> short
        else -> short.take(limit - 1).trimEnd() + "…"
    }
}

private val NUMBER = Regex("""-?\d+(?:\s\d{3})*(?:[.,]\d+)?""")

/** „1 650 m“ -> 1650; prázdne alebo „-“ -> null, nikdy nie 0. */
fun number(text: String?): Double? =
    NUMBER.find(clean(text).orEmpty())?.value?.replace(" ", "")?.replace(',', '.')?.toDoubleOrNull()

fun integer(text: String?): Int? = number(text)?.let { Math.rint(it).toInt() }

private val TIME = Regex("""(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{4})\D{1,5}(\d{1,2}):(\d{2})""")

fun localTime(text: String?): ZonedDateTime? {
    val (day, month, year, hour, minute) = TIME.find(clean(text, 400).orEmpty())?.destructured ?: return null
    return try {
        LocalDateTime.of(year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt()).atZone(BRATISLAVA)
    } catch (_: DateTimeException) { null }
}

private val OPEN = setOf("v prevádzke", "otvorené", "stredisko otvorené", "otvorený")
private val CLOSED = setOf("mimo prevádzky", "zatvorené", "stredisko zatvorené", "zatvorený")

/** Iba presná zhoda s textom, ktorý stránky naozaj používajú. Ostatné je „unknown“. */
fun status(text: String?): String = when (clean(text).orEmpty().lowercase()) {
    in OPEN -> "open"
    in CLOSED -> "closed"
    else -> "unknown"
}
