package sk.firn.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.firn.app.data.Ride
import sk.firn.app.firn
import sk.firn.app.record.RecordingService
import sk.firn.app.record.Signal
import sk.firn.app.track.GpsPoint
import sk.firn.app.track.Kind
import sk.firn.app.track.Segment
import sk.firn.app.track.Summary
import sk.firn.app.track.TrackAnalyzer
import sk.firn.app.track.toCsv
import sk.firn.app.track.toGpx

@Composable
fun RecordScreen(simulate: Boolean) {
    val context = LocalContext.current
    val live by RecordingService.live.collectAsStateWithLifecycle()
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(RequestMultiplePermissions()) { granted ->
        // Notifikácie sú dobrovoľné, presná poloha je nutná.
        denied = granted[Manifest.permission.ACCESS_FINE_LOCATION] != true
        if (!denied) RecordingService.start(context, simulate)
    }
    Page {
        item { Title("Záznam jazdy") }
        val now = live
        if (now == null) {
            item {
                Panel {
                    Text("Trasa, čas, rýchlosť a zjazdené prevýšenie. Záznam beží aj pri vypnutom displeji, kým ho nezastavíš.")
                    Muted("Jazdy zostávajú iba v tomto zariadení, nikam sa neposielajú.")
                    if (denied) Muted("Bez presnej polohy sa jazda nedá zaznamenať. Povoľ ju v nastaveniach aplikácie.", LocalStatus.current.closed)
                }
            }
            item {
                Button({
                    val needed = buildList {
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    if (needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
                        RecordingService.start(context, simulate)
                    } else ask.launch(needed.toTypedArray())
                }, Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(if (simulate) "Spustiť umelú jazdu" else "Spustiť záznam") }
            }
        } else {
            item {
                Panel {
                    val (text, color) = when (now.signal) {
                        Signal.OK -> "Signál GPS je v poriadku" to LocalStatus.current.open
                        Signal.WAITING -> "Hľadám signál GPS" to LocalStatus.current.warning
                        Signal.LOST -> "Signál GPS sa stratil, záznam beží ďalej" to LocalStatus.current.warning
                        Signal.DISABLED -> "GPS je vypnuté, zapni polohu" to LocalStatus.current.closed
                    }
                    Text(text, color = color, fontWeight = FontWeight.Bold)
                    if (now.simulated) Muted("Umelá jazda (iba debug)")
                    Stats(now.summary, System.currentTimeMillis() - now.startedAt)
                }
            }
            item {
                Button(
                    { RecordingService.stop(context) }, Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.background),
                ) { Text("Stop") }
            }
        }
    }
}

@Composable
private fun Stats(s: Summary, durationMs: Long) = Facts(
    "Čas" to duration(durationMs),
    "Vzdialenosť" to km(s.distanceM),
    "Zjazdené prevýšenie" to meters(s.descentM),
    "Max. rýchlosť" to kmh(s.maxSpeed),
    "Jazdy" to s.runs.toString(),
    "Lanovky" to s.lifts.toString(),
)

@Composable
fun HistoryScreen(open: (Long) -> Unit) {
    val rides by LocalContext.current.firn.dao.rides().collectAsStateWithLifecycle(null)
    Page {
        item { Title("História") }
        val list = rides
        if (list != null && list.isEmpty()) item { Muted("Zatiaľ tu nie je žiadna jazda. Spusti ju na karte Záznam.") }
        items(list.orEmpty(), key = { it.id }) { ride ->
            Panel({ open(ride.id) }) {
                Text(dateTime(ride.startedAt), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Muted("Trvanie ${duration((ride.endedAt ?: ride.startedAt) - ride.startedAt)}")
                Notes(ride)
            }
        }
    }
}

@Composable
private fun Notes(ride: Ride) {
    if (ride.interrupted) Muted("Záznam sa prerušil, uložené je všetko do posledného bodu", LocalStatus.current.warning)
    if (ride.simulated) Muted("Umelá jazda (iba debug)")
}

private class RideData(val ride: Ride, val points: List<GpsPoint>, val summary: Summary)

@Composable
fun RideScreen(id: Long, close: () -> Unit) {
    val context = LocalContext.current
    val dao = context.firn.dao
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    val data by produceState<RideData?>(null, id) {
        value = withContext(Dispatchers.Default) {
            val ride = dao.ride(id) ?: return@withContext null
            val points = dao.points(id).map { it.toPoint() }
            RideData(ride, points, TrackAnalyzer.analyze(points))
        }
    }

    fun write(uri: Uri?, content: () -> String) {
        if (uri == null) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(content().toByteArray()) } != null
                } catch (_: IOException) { false }
            }
            Toast.makeText(context, if (ok) "Súbor je uložený" else "Uloženie zlyhalo", Toast.LENGTH_LONG).show()
        }
    }
    val saveGpx = rememberLauncherForActivityResult(CreateDocument("application/gpx+xml")) { uri ->
        data?.let { d -> write(uri) { toGpx("Firn ${dateTime(d.ride.startedAt)}", d.points) } }
    }
    val saveCsv = rememberLauncherForActivityResult(CreateDocument("text/csv")) { uri ->
        data?.let { d -> write(uri) { toCsv(d.points) } }
    }

    Page {
        val d = data ?: return@Page
        val s = d.summary
        item { Title(dateTime(d.ride.startedAt)); Notes(d.ride) }
        item { Panel { Stats(s, (d.ride.endedAt ?: d.ride.startedAt) - d.ride.startedAt) } }
        if (s.accepted > 1) item { Panel { Route(d.points, s.segments); Muted("Plná farba je jazda, šedá lanovka alebo presun. Sever je hore.") } }
        item {
            Muted("Bodov GPS: ${s.accepted}, zahodených ako šum: ${s.rejected}")
            if (s.gaps > 0) Muted("Bez signálu: ${s.gaps}×, spolu ${duration(s.gapMs)}. Tento čas sa do vzdialenosti nepočíta.", LocalStatus.current.warning)
        }
        if (s.segments.isNotEmpty()) item { Subtitle("Úseky") }
        items(s.segments) { part ->
            Panel {
                val kind = when (part.kind) { Kind.RUN -> "Jazda"; Kind.LIFT -> "Lanovka"; Kind.CLIMB -> "Výstup" }
                Text("$kind, ${duration(part.endMs - part.startMs)}", fontWeight = FontWeight.Bold)
                Muted("${km(part.distanceM)}, prevýšenie ${meters(part.verticalM)}, najviac ${kmh(part.maxSpeed)}")
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val name = "firn-${fileTime(d.ride.startedAt)}"
                Button({ saveGpx.launch("$name.gpx") }, enabled = d.points.isNotEmpty()) { Text("Uložiť GPX") }
                Button({ saveCsv.launch("$name.csv") }, enabled = d.points.isNotEmpty()) { Text("Uložiť CSV") }
                OutlinedButton({ deleting = true }) { Text("Zmazať") }
            }
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Zmazať jazdu?") },
            text = { Text("Jazda sa odstráni natrvalo aj s trasou.") },
            confirmButton = { TextButton({ scope.launch { dao.delete(id); close() } }) { Text("Zmazať") } },
            dismissButton = { TextButton({ deleting = false }) { Text("Ponechať") } },
        )
    }
}

/** Nákres trasy bez mapy, takže sa nič nesťahuje ani neposiela. */
@Composable
private fun Route(points: List<GpsPoint>, segments: List<Segment>) {
    val runColor = MaterialTheme.colorScheme.primary
    val otherColor = LocalStatus.current.lift
    val good = remember(points) {
        val filter = TrackAnalyzer()
        points.filter(filter::add)
    }
    val runs = remember(segments) { segments.filter { it.kind == Kind.RUN } }
    Canvas(Modifier.fillMaxWidth().height(280.dp).semantics { contentDescription = "Nákres trasy" }) {
        val shrink = cos(Math.toRadians(good.first().lat))
        val xs = good.map { it.lon * shrink }
        val ys = good.map { -it.lat }
        val (minX, minY) = xs.min() to ys.min()
        val (spanX, spanY) = (xs.max() - minX) to (ys.max() - minY)
        val pad = 12.dp.toPx()
        val scale = min((size.width - 2 * pad) / max(spanX, 1e-6), (size.height - 2 * pad) / max(spanY, 1e-6))
        val left = (size.width - spanX * scale) / 2
        val top = (size.height - spanY * scale) / 2
        fun at(i: Int) = Offset((left + (xs[i] - minX) * scale).toFloat(), (top + (ys[i] - minY) * scale).toFloat())
        for (i in 1 until good.size) {
            if (good[i].timeMs - good[i - 1].timeMs > TrackAnalyzer.GAP_MS) continue
            val isRun = runs.any { good[i].timeMs in it.startMs..it.endMs }
            drawLine(if (isRun) runColor else otherColor, at(i - 1), at(i), (if (isRun) 4 else 2).dp.toPx(), StrokeCap.Round)
        }
    }
}
