package sk.firn.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import sk.firn.app.track.GpsPoint
import sk.firn.app.track.IMPORT_GAP_MS
import sk.firn.app.track.ImportError
import sk.firn.app.track.Pistes
import sk.firn.app.track.Summary
import sk.firn.app.track.TrackAnalyzer
import sk.firn.app.track.forEachInZip
import sk.firn.app.track.isTrackFile
import sk.firn.app.track.looksLikeSkiing
import sk.firn.app.track.overlaps
import sk.firn.app.track.readTrack
import sk.firn.app.track.splitRides

/** Nájdená jazda. Body nedržíme v pamäti, pri ukladaní sa súbor prečíta znova. */
class Candidate(
    val file: String, val start: Long, val end: Long, val summary: Summary,
    val skiing: Boolean, val duplicate: Boolean, val chosen: Boolean, internal val load: () -> List<GpsPoint>,
)

sealed interface ImportState {
    data class Reading(val done: Int) : ImportState
    data class Ready(val rides: List<Candidate>, val problems: List<String>) : ImportState
    data class Saving(val done: Int, val total: Int) : ImportState
    data class Finished(val saved: Int, val problems: List<String>) : ImportState
}

class Importer(private val context: Context, private val dao: FirnDao, private val scope: CoroutineScope, private val pistes: () -> Pistes) {
    private val flow = MutableStateFlow<ImportState?>(null)
    val state: StateFlow<ImportState?> = flow
    private var job: Job? = null

    fun close() { job?.cancel(); flow.value = null }

    fun files(uris: List<Uri>) = start { found ->
        // Iba content:// od iných aplikácií. Cesta file:// by mohla ukazovať do našich vlastných súborov.
        for (uri in uris.filter { it.scheme == "content" }) document(uri, name(uri), picked = true, found)
    }

    /** Priečinok zo „Stiahnuť osobné údaje“ má tisíce súborov, čítame iba trasy cvičení. */
    fun folder(tree: Uri) = start { found ->
        val folders = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree)))
        while (folders.isNotEmpty()) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folders.removeFirst())
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            context.contentResolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1).orEmpty()
                    if (c.getString(2) == Document.MIME_TYPE_DIR) {
                        if (!name.startsWith("com.samsung.") || "exercise" in name) folders += id
                    } else if (isTrackFile(name) || name.endsWith(".zip", true)) {
                        document(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, picked = false, found)
                    }
                }
            }
        }
    }

    private class Found(val busy: MutableList<LongRange>, val check: () -> Unit) {
        val rides = mutableListOf<Candidate>()
        val problems = mutableListOf<String>()
        var files = 0
    }

    private fun start(scan: (Found) -> Unit) {
        job?.cancel()
        flow.value = ImportState.Reading(0)
        job = scope.launch(Dispatchers.IO) {
            val saved = dao.allRides().filter { !it.simulated }.map { it.startedAt..(it.endedAt ?: it.startedAt) }
            val found = Found(saved.toMutableList()) { ensureActive() }
            try { scan(found) } catch (e: IOException) { found.problems += reason(e) } catch (e: SecurityException) { found.problems += "k súborom nie je prístup" }
            ensureActive()
            flow.value = ImportState.Ready(found.rides.sortedByDescending { it.start }, found.problems)
        }
    }

    private fun open(uri: Uri): InputStream = context.contentResolver.openInputStream(uri) ?: throw IOException("súbor sa nedá otvoriť")

    private fun document(uri: Uri, name: String, picked: Boolean, found: Found) {
        val zip = attempt(name, found) { open(uri).use { it.read() == 'P'.code && it.read() == 'K'.code } } ?: return
        if (!zip) {
            track(name, picked, found, { open(uri).use(::readTrack) }) { open(uri).use(::readTrack) }
            return
        }
        attempt(name, found) {
            forEachInZip(open(uri)) { entry, input ->
                track(entry.substringAfterLast('/'), picked = false, found, { readTrack(input) }) {
                    var points = emptyList<GpsPoint>()
                    forEachInZip(open(uri)) { other, again -> if (other == entry) points = readTrack(again) }
                    points
                }
            }
        }
    }

    private fun track(name: String, picked: Boolean, found: Found, first: () -> List<GpsPoint>, again: () -> List<GpsPoint>) {
        found.check()
        found.files++
        flow.value = ImportState.Reading(found.files)
        val label = if (name.endsWith(".location_data.json", true)) "Samsung Health" else clean(name) ?: "súbor"
        val points = attempt(label, found, first) ?: return
        splitRides(points).forEachIndexed { index, ride ->
            val range = ride.first().timeMs..ride.last().timeMs
            val summary = pistes().correct(TrackAnalyzer.analyze(ride, IMPORT_GAP_MS), ride)
            val skiing = looksLikeSkiing(summary)
            val duplicate = found.busy.any { overlaps(it, range) }
            val chosen = !duplicate && (picked || skiing)
            if (chosen) found.busy += range
            found.rides += Candidate(label, range.first, range.last, summary, skiing, duplicate, chosen) { splitRides(again())[index] }
        }
    }

    private fun <T> attempt(name: String, found: Found, block: () -> T): T? = try { block() } catch (e: ImportError) {
        found.problems += "${clean(name)}: ${e.message}"; null
    } catch (e: IOException) { found.problems += "${clean(name)}: ${reason(e)}"; null
    } catch (_: SecurityException) { found.problems += "${clean(name)}: k súboru nie je prístup"; null }

    private fun reason(e: IOException) = "súbor sa nedá prečítať (${clean(e.message) ?: e.javaClass.simpleName})"

    fun save(rides: List<Candidate>) {
        flow.value = ImportState.Saving(0, rides.size)
        job = scope.launch(Dispatchers.IO) {
            val problems = mutableListOf<String>()
            var saved = 0
            rides.forEachIndexed { i, c ->
                ensureActive()
                flow.value = ImportState.Saving(i, rides.size)
                try {
                    dao.addWithPoints(Ride(startedAt = c.start, endedAt = c.end, imported = c.file), c.load())
                    saved++
                } catch (e: ImportError) { problems += "${c.file}: ${e.message}"
                } catch (e: IOException) { problems += "${c.file}: ${reason(e)}"
                } catch (_: SecurityException) { problems += "${c.file}: prístup k súboru vypršal, vyber ho znova"
                } catch (_: IndexOutOfBoundsException) { problems += "${c.file}: súbor sa medzitým zmenil" }
            }
            flow.value = ImportState.Finished(saved, problems)
        }
    }

    private fun name(uri: Uri): String = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: RuntimeException) { null } ?: "súbor" // cudzí poskytovateľ názov nemusí podporovať
}
