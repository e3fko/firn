package sk.firn.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import sk.firn.app.data.Candidate
import sk.firn.app.data.ImportState
import sk.firn.app.firn

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImportPanel() {
    val importer = LocalContext.current.firn.importer
    var help by remember { mutableStateOf(false) }
    val files = rememberLauncherForActivityResult(OpenMultipleDocuments()) { if (it.isNotEmpty()) importer.files(it) }
    val folder = rememberLauncherForActivityResult(OpenDocumentTree()) { it?.let(importer::folder) }
    Panel {
        Text("Jazdy z Bergfexu a Samsung Health", fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ files.launch(arrayOf("*/*")) }) { Text("Vybrať súbory") }
            OutlinedButton({ folder.launch(null) }) { Text("Vybrať priečinok") }
            OutlinedButton({ help = !help }) { Text(if (help) "Skryť návod" else "Ako na to") }
        }
        if (help) {
            Text("Bergfex", fontWeight = FontWeight.Bold)
            Text("Ulož GPX zaznamenanej aktivity a otvor ho cez „Vybrať súbory“. V aplikácii bergfex Ski export nemusí byť, skús web alebo turistickú aplikáciu bergfex s rovnakým účtom.")
            Text("Samsung Health, jedna jazda", fontWeight = FontWeight.Bold)
            Text("Otvor cvičenie v histórii a v ponuke s tromi bodkami hľadaj export do GPX. Pri niektorých cvičeniach táto možnosť chýba.")
            Text("Samsung Health, všetko naraz", fontWeight = FontWeight.Bold)
            Text("Nastavenia, Stiahnuť osobné údaje. Potom tu daj „Vybrať priečinok“ a nájdi priečinok Samsung Health v Stiahnutých súboroch. Nevadí, že je lyžovanie uložené ako bicykel.")
            Muted("Názvy v ponukách sa môžu líšiť podľa verzie aplikácie. Ak sú jazdy v inom zariadení, prenes sem súbory.")
        }
    }
}

@Composable
fun ImportScreen(state: ImportState) {
    val importer = LocalContext.current.firn.importer
    BackHandler { importer.close() }
    when (state) {
        is ImportState.Reading -> Progress("Čítam súbory", "Prečítaných trás: ${state.done}", null, importer::close)
        is ImportState.Saving -> Progress("Ukladám jazdy", "${state.done} z ${state.total}", state.done / state.total.coerceAtLeast(1).toFloat(), null)
        is ImportState.Finished -> Page {
            item { Title("Import je hotový") }
            item { Panel { Text("Uložené jazdy: ${state.saved}"); Problems(state.problems) } }
            item { Button(importer::close) { Text("Do histórie") } }
        }
        is ImportState.Ready -> Choose(state, importer::close, importer::save)
    }
}

@Composable
private fun Progress(title: String, text: String, fraction: Float?, cancel: (() -> Unit)?) = Page {
    item { Title(title) }
    item {
        Panel {
            Text(text)
            if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
        }
    }
    if (cancel != null) item { OutlinedButton(cancel) { Text("Zrušiť") } }
}

@Composable
private fun Problems(problems: List<String>) {
    if (problems.isEmpty()) return
    Text("Nepodarilo sa prečítať: ${problems.size}", color = LocalStatus.current.warning)
    problems.take(10).forEach { Muted(it) }
    if (problems.size > 10) Muted("a ďalšie")
}

@Composable
private fun Choose(state: ImportState.Ready, cancel: () -> Unit, save: (List<Candidate>) -> Unit) {
    var chosen by remember(state) { mutableStateOf(state.rides.filter { it.chosen }.toSet()) }
    Page {
        item { Title("Čo nahrať") }
        item {
            Panel {
                if (state.rides.isEmpty()) Text("Nenašla sa žiadna trasa s GPS bodmi a časom.")
                else Text("Nájdené: ${state.rides.size}, vybraté: ${chosen.size}. Lyžovanie sa pri priečinku a ZIP označí samo podľa lanoviek, výber skontroluj.")
                Problems(state.problems)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ save(state.rides.filter { it in chosen }) }, enabled = chosen.isNotEmpty()) { Text("Nahrať vybraté (${chosen.size})") }
                OutlinedButton(cancel) { Text("Zrušiť") }
            }
        }
        items(state.rides) { ride ->
            val toggle = { chosen = if (ride in chosen) chosen - ride else chosen + ride }
            Panel(toggle) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Checkbox(ride in chosen, { toggle() })
                    Column(Modifier.weight(1f)) {
                        val s = ride.summary
                        Text(dateTime(ride.start), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("${duration(ride.end - ride.start)}, ${km(s.distanceM)}, zjazdené ${meters(s.descentM)}, jazdy ${s.runs}, lanovky ${s.lifts}")
                        if (!ride.skiing) Muted("Nevyzerá ako lyžovanie s lanovkou")
                        if (ride.duplicate) Muted("Prekrýva sa s jazdou, ktorú už máš uloženú alebo vybranú", LocalStatus.current.warning)
                        Muted(ride.file)
                    }
                }
            }
        }
    }
}
