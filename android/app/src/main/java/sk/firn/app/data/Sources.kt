package sk.firn.app.data

import java.net.URI
import java.time.ZonedDateTime
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Čítanie webov stredísk priamo v telefóne. Rovnaké pravidlá ako backend/firn/resorts:
 * stav sa číta z textu, nie z čísla ikony, a čo sa nedá prečítať, je neznáme aj s dôvodom.
 */
class Station(val lat: Double, val lon: Double, val elevation: Int, val name: String)

/** Výsledok jednej časti stránky. */
class Parsed(val data: SectionData, val sourceTime: ZonedDateTime? = null)

private class ParseError(message: String) : Exception(message)

class Source(
    val id: String,
    val name: String,
    val region: String,
    val bottom: Station,
    val top: Station,
    val pages: Map<String, String>,
    private val parsers: Map<String, Pair<String, (Document) -> Parsed>>,
) {
    val hosts: Set<String> = pages.values.map { URI(it).host }.toSet()

    /** Každá časť sa číta samostatne: chyba v jednej tabuľke nezahodí ostatné. */
    fun parse(pages: Map<String, Result<String>>, fetchedAt: String): Map<String, Section> {
        val documents = pages.mapValues { (_, page) -> page.map { Jsoup.parse(it) } }
        fun unknown(reason: String) = Section(known = false, reason = reason, fetchedAt = fetchedAt)
        return SECTIONS.associateWith { name ->
            val (page, parser) = parsers[name] ?: return@associateWith unknown("stredisko tento údaj na čítaných stránkach neuvádza")
            val document = documents.getValue(page).getOrElse { return@associateWith unknown("stiahnutie zlyhalo: ${it.message}") }
            try {
                val p = parser(document)
                Section(known = true, sourceTime = p.sourceTime?.toOffsetDateTime()?.toString(), fetchedAt = fetchedAt, data = p.data)
            } catch (e: ParseError) {
                unknown("čítanie zlyhalo: ${e.message}")
            } catch (e: RuntimeException) {
                unknown("čítanie zlyhalo: nečakaná štruktúra (${e.javaClass.simpleName})")
            }
        }
    }
}

val SECTIONS = listOf("status", "lifts", "slopes", "snow", "weather")

// --- spoločné pomôcky ---

/** Texty uzlov oddelené medzerou, aby sa slová zo susedných prvkov nezliali. */
private fun Element?.txt(limit: Int = MAX_NAME): String? {
    if (this == null) return null
    val out = StringBuilder()
    fun walk(node: Node) { if (node is TextNode) out.append(node.wholeText).append(' ') else node.childNodes().forEach(::walk) }
    walk(this)
    return clean(out.toString(), limit)
}

private fun Element.kids(tag: String) = children().filter { it.normalName() == tag }
private fun Element.one(css: String): Element? = selectFirst(css)
private fun <T : Any> need(value: T?, what: String): T = value ?: throw ParseError("nenašlo sa: $what")

/** Prázdna tabuľka je chyba čítania, nie „nula lanoviek“. */
private fun List<Item>.filled(what: String) = ifEmpty { throw ParseError("tabuľka je prázdna: $what") }

private fun counted(items: List<Item>, counting: List<Item> = items) =
    SectionData(open = counting.count { it.status == "open" }, total = counting.size, items = items)

/** Bobová dráha a zipline nie sú lyžiarske zariadenia, v zozname ostanú, ale nepočítajú sa. */
private fun lifts(items: List<Item>) = counted(items.filled("lanovky"), items.filter { item ->
    listOf("zipline", "bobová", "coaster").none { it in item.name.orEmpty().lowercase() }
})

private fun slopes(items: List<Item>) = counted(items.filled("zjazdovky"))

private fun snow(items: List<Item>): SectionData {
    val depths = items.filled("sneh").mapNotNull { it.depth }
    return SectionData(minCm = depths.minOrNull(), maxCm = depths.maxOrNull(), items = items)
}

// --- Jasná: tabuľky dopĺňa skript z laravel.jasna.sk, čítame rovnaké fragmenty ---

private fun jasnaTable(d: Document, id: String, columns: Int): Pair<List<List<Element>>, ZonedDateTime?> {
    val table = need(d.getElementById(id)?.takeIf { it.normalName() == "table" }, "tabuľka $id")
    val body = need(table.one("tbody"), "telo tabuľky")
    val rows = body.kids("tr").map { tr ->
        tr.kids("td").also { if (it.size < columns) throw ParseError("málo stĺpcov v tabuľke $id") }
    }
    return rows to localTime(table.one("tfoot").txt(200))
}

private fun icon(cell: Element): String? = cell.one("img")?.let { clean(it.attr("alt").ifEmpty { it.attr("title") }) }

private fun jasnaLifts(d: Document): Parsed {
    val (rows, time) = jasnaTable(d, "lanovky_table", 9)
    return Parsed(lifts(rows.map { Item(it[2].txt(), it[3].txt(), status(icon(it[0])), length = integer(it[4].txt())) }), time)
}

private fun jasnaStatus(d: Document): Parsed {
    val lifts = jasnaLifts(d)
    val states = lifts.data.items.map { it.status }.toSet()
    val state = if ("open" in states) "open" else if (states == setOf("closed")) "closed" else "unknown"
    return Parsed(SectionData(state = state), lifts.sourceTime)
}

private fun jasnaSlopes(d: Document): Parsed {
    val (rows, time) = jasnaTable(d, "zjazdovky_table", 11)
    return Parsed(slopes(rows.map { Item(it[2].txt(), it[3].txt(), status(icon(it[0])), length = integer(it[7].txt())) }), time)
}

private fun jasnaSnow(d: Document): Parsed {
    val (rows, time) = jasnaTable(d, "zjazdovky_table", 11)
    return Parsed(snow(rows.map { Item(it[2].txt(), it[3].txt(), depth = integer(it[6].txt()), condition = icon(it[5])) }), time)
}

// --- Kubínska hoľa ---

private fun kubinskaTable(d: Document, header: String): Pair<Element, List<List<Element>>> {
    val block = d.select(".kubinska--table").firstOrNull { block ->
        val head = block.one(".kubinska--table__header")
        head != null && head.select("div").firstOrNull { it !== head }.txt() == header
    }
        ?: throw ParseError("nenašla sa tabuľka '$header'")
    return block to block.select(".kubinska--table__row").map { it.kids("div") }
}

/** Musí sedieť názov súboru ikony aj alt, inak je stav neznámy. */
private fun tick(cell: Element): String {
    val img = cell.one("img") ?: return "unknown"
    val file = img.attr("src").substringAfterLast('/').replace("icon-green-tick", "icon-tick")
    return when (clean(img.attr("alt"))) {
        "Tick" -> if ("icon-tick" in file) "open" else "unknown"
        "Cross" -> if ("icon-cross" in file && "icon-tick" !in file) "closed" else "unknown"
        else -> "unknown"
    }
}

private val CODE = Regex("""^(\d+[a-z]?|[A-Z])\.\s*(.+)""")
private fun split(label: String?): Pair<String?, String?> =
    CODE.find(label.orEmpty())?.destructured?.let { (code, name) -> code to name } ?: (null to label)

private fun kubinskaTime(block: Element) =
    localTime(block.select("p").firstOrNull { "aktualiz" in it.wholeText() }.txt(200))

private fun kubinskaLifts(d: Document) = Parsed(lifts(kubinskaTable(d, "Názov").second.map {
    val (code, name) = split(it[0].txt())
    Item(code, name, tick(it[1]), length = integer(it[4].txt()))
}))

private fun kubinskaSlopes(d: Document): Parsed {
    val (block, rows) = kubinskaTable(d, "Zjazdovka")
    return Parsed(slopes(rows.map {
        val (code, name) = split(it[0].txt())
        Item(code, name, tick(it[1]), length = integer(it[3].txt()))
    }), kubinskaTime(block))
}

private fun kubinskaSnow(d: Document): Parsed {
    val (block, rows) = kubinskaTable(d, "Zjazdovka")
    return Parsed(snow(rows.map {
        val (code, name) = split(it[0].txt())
        val condition = listOf(it[5], it[6]).mapNotNull { cell -> cell.txt() }.filter { v -> v != "-" }.joinToString(", ")
        Item(code, name, depth = integer(it[4].txt()), condition = condition.ifEmpty { null })
    }), kubinskaTime(block))
}

private fun kubinskaStatus(d: Document) = Parsed(SectionData(
    state = status(need(d.one(".season--info p"), "stav strediska").txt()),
    hours = d.one(".header--resort__day-skiing .header--resort__data").txt(),
))

private fun kubinskaWeather(d: Document): Parsed {
    val label = need(d.one(".header--resort__weather .header--resort__data"), "počasie").txt().orEmpty()
    val value = Regex("""(-?\d+)\s*°C""").find(label) ?: throw ParseError("pri počasí chýba teplota")
    return Parsed(SectionData(temperature = value.groupValues[1].toDouble()))
}

// --- Veľká Rača: stav a snehová správa majú rôzne dátumy ---

private fun racaTime(d: Document) = localTime(d.one(".sp-stav .sp-akt").txt(200))

private fun racaCard(d: Document, title: String) = d.select(".sp-stav .sp-karta").firstOrNull { it.one(".sp-k-nadpis").txt() == title }
    ?: throw ParseError("nenašla sa karta '$title'")

private fun racaRows(d: Document, heading: String, length: (String) -> String): List<Item> {
    val block = d.select(".sp-prevadzka .sp-blok").firstOrNull { it.one("h3").txt() == heading }
        ?: throw ParseError("nenašiel sa zoznam '$heading'")
    return block.select("li.sp-r").map { li ->
        val title = need(li.one(".sp-r-nazov"), "názov").clone()
        val small = title.one("small")
        val detail = small.txt().orEmpty()
        small?.remove()
        Item(li.one(".sp-zn").txt(), title.txt(), status(li.one(".sp-r-stav").txt()), length = integer(length(detail)))
    }
}

private fun racaSnow(d: Document): Parsed {
    val report = need(d.getElementById("snehove-spravy"), "snehová správa")
    val items = report.select("table tbody tr").map { tr ->
        val td = tr.select("td")
        Item(td[0].txt(), td[1].txt(), depth = integer(td[3].txt()), condition = td[2].txt())
    }
    return Parsed(snow(items), localTime(report.one(".sp-sn-akt time").txt()))
}

private fun racaStatus(d: Document) = Parsed(SectionData(
    state = status(racaCard(d, "Stredisko").one(".sp-k-hodnota").txt()),
    notice = d.one(".sp-stav .sp-oznam").txt(MAX_NOTICE),
), racaTime(d))

private fun racaWeather(d: Document): Parsed {
    val value = racaCard(d, "Počasie teraz").one(".sp-k-hodnota").txt().orEmpty()
    val degrees = number(value)
    if ("°C" !in value || degrees == null) throw ParseError("pri počasí chýba teplota")
    return Parsed(SectionData(temperature = degrees))
}

// --- Kálnica: jedna zjazdovka a vlek. Novinky obsahujú staré výšky snehu, tie nečítame ---

private fun kalnicaState(d: Document) = status(need(d.one("[data-hero-target=badgeText]"), "stav strediska").txt())

private fun kalnicaConditions(d: Document): Map<String?, String?> {
    val section = need(d.one("section#conditions"), "blok Snehové podmienky")
    val pairs = section.select("dt").associate { dt -> dt.txt() to dt.nextElementSiblings().firstOrNull { it.normalName() == "dd" }.txt() }
    return if ("Výška snehu" in pairs) pairs else throw ParseError("v bloku podmienok chýba 'Výška snehu'")
}

private fun kalnicaStatus(d: Document): Parsed {
    val times = d.select("h2").firstOrNull { it.txt() == "Prevádzkové hodiny" }?.closest("section")?.select("p.tabular-nums").orEmpty()
    return Parsed(SectionData(
        state = kalnicaState(d), notice = d.one(".animate-marquee").txt(MAX_NOTICE),
        hours = clean(times.mapNotNull { it.txt() }.joinToString(", "), 120),
    ))
}

private fun kalnicaSnow(d: Document): Parsed {
    val pairs = kalnicaConditions(d)
    val condition = listOfNotNull(pairs["Podmienky"], pairs["Typ snehu"]).joinToString(", ").ifEmpty { null }
    return Parsed(snow(listOf(Item(name = "Zjazdovka Kálnica", depth = integer(pairs["Výška snehu"]), condition = condition))))
}

private fun kalnicaWeather(d: Document): Parsed {
    val texts = need(d.getElementById("weather_forecast"), "počasie").select("p").map { it.txt().orEmpty() }
    return Parsed(SectionData(temperature = number(texts.firstOrNull { it.endsWith("°C") }) ?: throw ParseError("pri počasí chýba teplota")))
}

// --- zoznam ---

val SOURCES: List<Source> = listOf(
    Source(
        "jasna", "Jasná", "Nízke Tatry", Station(48.97058, 19.58365, 1117, "Biela Púť"), Station(48.94390, 19.59007, 2004, "Chopok"),
        mapOf(
            "lifts" to "https://laravel.jasna.sk/api/jasna/lanovky?lang=sk",
            "slopes" to "https://laravel.jasna.sk/api/jasna/snehove-zjazdovky?lang=sk",
        ),
        mapOf("status" to ("lifts" to ::jasnaStatus), "lifts" to ("lifts" to ::jasnaLifts), "slopes" to ("slopes" to ::jasnaSlopes), "snow" to ("slopes" to ::jasnaSnow)),
    ),
    Source(
        "kubinska", "Kubínska hoľa", "Orava",
        Station(49.25094, 19.26643, 763, "dolná stanica lanovky A"), Station(49.27012, 19.25484, 1356, "horná stanica lanovky B"),
        mapOf("slopes" to "https://www.kubinska.sk/stredisko/trate-a-zjazdovky/", "lifts" to "https://www.kubinska.sk/stredisko/lanovky/"),
        mapOf(
            "status" to ("slopes" to ::kubinskaStatus), "lifts" to ("lifts" to ::kubinskaLifts), "slopes" to ("slopes" to ::kubinskaSlopes),
            "snow" to ("slopes" to ::kubinskaSnow), "weather" to ("slopes" to ::kubinskaWeather),
        ),
    ),
    Source(
        "velka-raca", "Veľká Rača", "Kysuce", Station(49.41513, 18.92052, 637, "Dedovka"), Station(49.41192, 18.94763, 1026, "horná stanica Lalíky"),
        mapOf("main" to "https://snowparadise.sk/zima/lyzovanie/lanovky-a-zjazdovky/"),
        mapOf(
            "status" to ("main" to ::racaStatus),
            "lifts" to ("main" to { d -> Parsed(lifts(racaRows(d, "Lanovky a vleky") { it.substringAfterLast("·") }), racaTime(d)) }),
            "slopes" to ("main" to { d -> Parsed(slopes(racaRows(d, "Zjazdovky") { it.substringBefore("·") }), racaTime(d)) }),
            "snow" to ("main" to ::racaSnow), "weather" to ("main" to ::racaWeather),
        ),
    ),
    Source(
        "kalnica", "Skipark Kálnica", "Považský Inovec",
        Station(48.75522, 17.93724, 252, "dolná stanica vleku"), Station(48.75179, 17.93222, 345, "horná stanica vleku"),
        mapOf("main" to "https://www.skiparkkalnica.sk/"),
        mapOf(
            "status" to ("main" to ::kalnicaStatus),
            "lifts" to ("main" to { d -> Parsed(lifts(listOf(Item(name = "Kotvový vlek", status = kalnicaState(d))))) }),
            "slopes" to ("main" to { d ->
                Parsed(slopes(listOf(Item(name = "Zjazdovka Kálnica", status = kalnicaState(d), length = integer(kalnicaConditions(d)["Aktuálna dĺžka svahu"])))))
            }),
            "snow" to ("main" to ::kalnicaSnow), "weather" to ("main" to ::kalnicaWeather),
        ),
    ),
)
