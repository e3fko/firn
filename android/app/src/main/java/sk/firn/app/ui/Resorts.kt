package sk.firn.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import sk.firn.app.data.Age
import sk.firn.app.data.Forecast
import sk.firn.app.data.Item
import sk.firn.app.data.Resort
import sk.firn.app.data.Section
import sk.firn.app.data.age
import sk.firn.app.data.toMillis
import sk.firn.app.firn

private class Shown<T>(val value: T, val busy: Boolean, val offline: Boolean, val nextAt: Long)

/** Najprv ukáže uložené údaje, potom ich na pozadí obnoví. */
@Composable
private fun <T> loading(key: Any?, read: suspend () -> T, refresh: suspend () -> Unit, nextAt: suspend () -> Long): Pair<Shown<T>?, () -> Unit> {
    val repository = LocalContext.current.firn.repository
    var attempt by remember(key) { mutableIntStateOf(0) }
    val shown by produceState<Shown<T>?>(null, key, attempt) {
        value = Shown(read(), true, false, nextAt())
        refresh()
        value = Shown(read(), false, !repository.online(), nextAt())
    }
    return shown to { attempt++ }
}

private fun LazyListScope.connection(shown: Shown<*>?, retry: () -> Unit) {
    item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f).padding(top = 12.dp)) {
                when {
                    shown == null || shown.busy -> Muted("Zisťujem novinky na weboch stredísk…")
                    shown.offline -> Muted("Bez internetu, vidíš uložené údaje", LocalStatus.current.warning)
                    else -> Muted("Posledný známy stav. Ďalšie sťahovanie najskôr ${shortTime(shown.nextAt)}")
                }
            }
            TextButton(retry, enabled = shown?.busy == false) { Text("Obnoviť") }
        }
    }
}

@Composable
fun ResortsScreen(open: (String) -> Unit) {
    val repository = LocalContext.current.firn.repository
    val (shown, retry) = loading(repository, repository::resorts, repository::refreshAll) { repository.nextAt() }
    Page {
        item { Title("Strediská") }
        connection(shown, retry)
        items(shown?.value.orEmpty(), key = { it.id }) { r ->
            Panel({ open(r.id) }) {
                Text(r.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Muted("${r.region}, ${r.bottom.elevation}–${r.top.elevation} m n. m.")
                State(r.section("status"))
                Summary(r)
                val worst = listOf("status", "lifts", "slopes", "snow")
                    .map { r.section(it).age(it, System.currentTimeMillis()) }.maxBy { it.ordinal }
                val warning = worst == Age.STALE || worst == Age.UNKNOWN
                Muted(
                    when (worst) {
                        Age.FRESH -> "Údaje sú čerstvé"
                        Age.UNVERIFIED -> "Vek časti údajov stredisko neuvádza"
                        Age.STALE -> "Časť údajov je zastaraná"
                        Age.UNKNOWN -> "Časť údajov je neznáma"
                    },
                    if (warning) LocalStatus.current.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Summary(r: Resort) = Facts(
    "Lanovky" to ratio(r.section("lifts")),
    "Trate" to ratio(r.section("slopes")),
    "Sneh" to snow(r.section("snow")),
    "Teplota na webe" to (r.section("weather").takeIf { it.known }?.data?.temperature?.let(::degrees) ?: "neznáma"),
)

private fun ratio(s: Section) = s.data?.takeIf { s.known && it.open != null }?.let { "${it.open} z ${it.total}" } ?: "neznáme"

private fun snow(s: Section): String {
    val data = s.data?.takeIf { s.known } ?: return "neznáme"
    val max = data.maxCm ?: return "neznáme"
    return if (data.minCm == max) "$max cm" else "${data.minCm}–$max cm"
}

@Composable
private fun State(s: Section) {
    val (text, color) = when (s.data?.state.takeIf { s.known }) {
        "open" -> "Otvorené" to LocalStatus.current.open
        "closed" -> "Zatvorené" to LocalStatus.current.closed
        else -> "Stav neznámy" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(text, color = color, fontWeight = FontWeight.Bold)
}

@Composable
private fun AgeLine(name: String, s: Section) {
    val source = s.sourceTime?.toMillis()?.let(::shortTime)
    val fetched = s.fetchedAt?.toMillis()?.let(::shortTime)
    val age = s.age(name, System.currentTimeMillis())
    val text = when (age) {
        Age.UNKNOWN -> "Neznáme: ${s.reason ?: "bez dôvodu"}"
        Age.UNVERIFIED -> "Vek neznámy, stiahnuté $fetched"
        Age.STALE -> "Zastarané, " + (source?.let { "údaj strediska z $it" } ?: "stiahnuté $fetched")
        Age.FRESH -> "Údaj strediska z $source"
    }
    val warning = age == Age.STALE || age == Age.UNKNOWN
    Muted(text, if (warning) LocalStatus.current.warning else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ResortScreen(id: String) {
    val repository = LocalContext.current.firn.repository
    val (shown, retry) = loading(id, { repository.resort(id) to repository.forecast(id) }, { repository.refresh(id) }) { repository.nextAt(listOf(id)) }
    val resort = shown?.value?.first
    Page {
        item { Title(resort?.name ?: "Stredisko") }
        connection(shown, retry)
        if (resort != null) {
            item {
                Panel {
                    State(resort.section("status"))
                    AgeLine("status", resort.section("status"))
                    Summary(resort)
                    resort.section("status").data?.hours?.let { Muted("Prevádzkový čas podľa strediska: $it") }
                }
            }
            if (id in MAP_IDS) item { Subtitle("Mapa"); Panel { ResortMap(id) } }
            resort.section("status").data?.notice?.let { notice ->
                item { Panel { Muted("Oznam strediska"); Text(notice) } }
            }
            val snow = resort.section("snow")
            val depths = (snow.data ?: snow.lastKnown?.data)?.items.orEmpty().associateBy { it.code to it.name }
            rows("Zjazdovky", "slopes", resort.section("slopes"), if (snow.sourceTime != resort.section("slopes").sourceTime) snow else null) {
                depths[it.code to it.name]?.depth?.let { cm -> "$cm cm" } ?: "sneh neznámy"
            }
            rows("Lanovky a vleky", "lifts", resort.section("lifts"), null) { it.length?.let { m -> "$m m" } ?: "" }
        }
        item { Subtitle("Predpoveď") }
        forecastItems(shown?.value?.second)
    }
}

private fun LazyListScope.rows(title: String, name: String, section: Section, snow: Section?, extra: (Item) -> String) {
    item {
        Subtitle(title)
        AgeLine(name, section)
        if (snow != null) { Muted("Sneh má vlastný dátum:"); AgeLine("snow", snow) }
        if (!section.known && section.lastKnown != null) Muted("Nižšie je posledný známy stav, nie aktuálny.", LocalStatus.current.warning)
    }
    val items = (section.data ?: section.lastKnown?.data)?.items.orEmpty()
    if (items.isNotEmpty()) item {
        Panel {
            items.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(listOfNotNull(row.code, row.name).joinToString("  "), Modifier.weight(1f))
                    Column(Modifier.weight(0.6f)) {
                        val (text, color) = when (row.status) {
                            "open" -> "v prevádzke" to LocalStatus.current.open
                            "closed" -> "mimo prevádzky" to LocalStatus.current.closed
                            else -> "neznáme" to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(text, color = color)
                        extra(row).takeIf { it.isNotEmpty() }?.let { Muted(it) }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.forecastItems(forecast: Forecast?) {
    val data = forecast?.data
    if (data == null) {
        item { Muted(if (forecast == null) "Načítavam…" else "Predpoveď je neznáma: ${forecast.error ?: "ešte sa nestiahla"}") }
        return
    }
    val old = System.currentTimeMillis() - data.fetchedAt > 3 * 3_600_000L
    item {
        Muted("${if (old) "Zastarané, s" else "S"}tiahnuté ${shortTime(data.fetchedAt)}", if (old) LocalStatus.current.warning else MaterialTheme.colorScheme.onSurfaceVariant)
        forecast.error?.let { Muted("Novšiu sa nepodarilo stiahnuť: $it", LocalStatus.current.warning) }
    }
    items(listOf(data.top, data.bottom)) { station ->
        Panel {
            Text("${station.name}, ${station.elevation} m n. m.", fontWeight = FontWeight.Bold)
            for (d in station.days) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(dayName(d.date), Modifier.weight(0.8f))
                    Column(Modifier.weight(1.2f)) {
                        Text(weatherText(d.code))
                        Muted("sneh ${d.snow ?: "–"} cm, nárazy ${d.gusts ?: "–"} km/h")
                    }
                    Text("${degrees(d.min)} / ${degrees(d.max)}", Modifier.weight(1f))
                }
            }
        }
    }
    item { Muted("Weather data by Open-Meteo.com (CC BY 4.0)") }
}
