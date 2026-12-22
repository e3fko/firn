package sk.firn.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.coalesce
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.match
import org.maplibre.android.style.expressions.Expression.neq
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.toColor
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import sk.firn.app.data.SOURCES
import sk.firn.app.track.GpsPoint
import sk.firn.app.track.Level

val MAP_IDS = SOURCES.map { it.id }
private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

/** Mimo známej trate. Fialová sa nepletie so žiadnou zjazdovkou ani lanovkou. */
private const val OFF = "#9b3fc4"
const val LIFT_COLOR = "#59666c"
private const val EASY = "#1f62c4"
private const val MEDIUM = "#c5282f"
private const val HARD = "#12181b"
val LEVEL_COLORS = mapOf(Level.EASY to EASY, Level.MEDIUM to MEDIUM, Level.HARD to HARD, Level.OFF to OFF)
private const val UNKNOWN = "#6b7f87"
private const val OTHER = "#6f7d83"
private const val LIFT = "#53676f"
private const val INK = "#12262e"

// Ortofotomozaika SR. Dlaždice má úrad iba v S-JTSK, preto WMS, ktoré obrázok prevedie do Web Mercatora.
private const val AERIAL = "https://zbgisws.skgeodesy.sk/zbgis_ortofoto_wms/service.svc/get?SERVICE=WMS&REQUEST=GetMap&VERSION=1.3.0" +
    "&LAYERS=1&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=512&HEIGHT=512&FORMAT=image/jpeg"

/** Voľba platí pre všetky mapy, kým aplikácia beží. */
private var aerial by mutableStateOf(false)

class Bounds(val south: Double, val west: Double, val north: Double, val east: Double)

fun boundsOf(points: List<GpsPoint>): Bounds? = if (points.isEmpty()) null else
    Bounds(points.minOf { it.lat }, points.minOf { it.lon }, points.maxOf { it.lat }, points.maxOf { it.lon })

private fun Context.asset(name: String) = assets.open(name).bufferedReader().use { it.readText() }

/** Ohraničenie zjazdoviek a lanoviek strediska; null, ak preň mapu nemáme. */
suspend fun resortBounds(context: Context, id: String): Bounds? = if (id !in MAP_IDS) null else withContext(Dispatchers.Default) {
    val lon = mutableListOf<Double>()
    val lat = mutableListOf<Double>()
    fun walk(a: JsonArray) {
        if (a.firstOrNull() is JsonPrimitive) { lon += (a[0] as JsonPrimitive).double; lat += (a[1] as JsonPrimitive).double }
        else a.forEach { walk(it.jsonArray) }
    }
    for (f in Json.parseToJsonElement(context.asset("$id.geojson")).jsonObject.getValue("features").jsonArray) {
        walk(f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray)
    }
    if (lat.isEmpty()) null else Bounds(lat.min(), lon.min(), lat.max(), lon.max())
}

/** Prst na mape posúva mapu, nie stránku pod ňou. */
private class MapFrame(context: Context, val view: MapView) : FrameLayout(context) {
    init { addView(view) }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        return super.dispatchTouchEvent(event)
    }
}

/**
 * Mapa žije dlhšie než riadok zoznamu, aby ju posun stránky nevytváral znova.
 * Podklad je svetlý aj v tmavom režime: tmavý má málo detailov a na slnku by ho nebolo vidno.
 * Štýl a trate sú v aplikácii, zo siete idú iba dlaždice podkladu. Bez siete preto ostane trasa aj trate.
 * [ride]: farebná je iba prejdená trasa, ostatné trate sú tenké a sivé, aby sa s ňou nepomýlili.
 */
class MapState internal constructor(context: Context, private val ride: Boolean) {
    internal val frame: FrameLayout
    internal val view: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var track = EMPTY
    private var edge = INK
    private var showAerial = false
    private var position: GpsPoint? = null
    private var bounds: Bounds? = null
    var onGesture: () -> Unit = {}

    init {
        MapLibre.getInstance(context)
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true).logoEnabled(false)
        view = MapView(context, options).apply { onCreate(null) }
        frame = MapFrame(context, view)
        view.getMapAsync { ready ->
            map = ready
            ready.uiSettings.isTiltGesturesEnabled = false
            ready.uiSettings.setAttributionTintColor(0xFF12262E.toInt())
            ready.addOnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) onGesture() }
            bounds?.let(::show)
            ready.setStyle(Style.Builder().fromJson(context.asset("map-light.json"))) { loaded ->
                aerialLayer(loaded)
                pistes(loaded)
                loaded.addSource(GeoJsonSource("track", track))
                loaded.addSource(GeoJsonSource("position", pointJson()))
                val round = arrayOf(lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND))
                loaded.addLayer(LineLayer("track-edge", "track").withProperties(*round, lineWidth(9f), lineColor(edge)))
                loaded.addLayer(LineLayer("track", "track").withProperties(*round, lineWidth(6f), lineColor(toColor(get("color")))))
                loaded.addLayer(CircleLayer("position", "position").withProperties(
                    circleRadius(7f), circleColor("#1f8fff"), circleStrokeColor("#ffffff"), circleStrokeWidth(3f),
                ))
                style = loaded
                aerial(showAerial)
                loaded.getSourceAs<GeoJsonSource>("track")?.setGeoJson(track)
            }
        }
    }

    /** Pod názvami miest, nad zvyškom podkladu. Skrytá vrstva nič nesťahuje. */
    private fun aerialLayer(style: Style) {
        val tiles = TileSet("2.2.0", AERIAL).apply { setBounds(16.8f, 47.7f, 22.6f, 49.65f); minZoom = 7f; maxZoom = 18f }
        style.addSource(RasterSource("aerial", tiles, 512))
        val layer = RasterLayer("aerial", "aerial").withProperties(visibility(Property.NONE))
        val label = style.layers.firstOrNull { it is SymbolLayer }
        if (label == null) style.addLayer(layer) else style.addLayerBelow(layer, label.id)
    }

    fun aerial(show: Boolean) {
        showAerial = show
        val value = visibility(if (show) Property.VISIBLE else Property.NONE)
        style?.getLayer("aerial")?.setProperties(value)
        for (id in MAP_IDS) style?.getLayer("$id-edge")?.setProperties(value)
    }

    private fun pistes(style: Style) {
        val color = if (ride) toColor(literal(OTHER)) else match(
            get("difficulty"), toColor(literal(UNKNOWN)),
            stop("novice", toColor(literal(EASY))), stop("easy", toColor(literal(EASY))),
            stop("intermediate", toColor(literal(MEDIUM))),
            stop("advanced", toColor(literal(HARD))), stop("expert", toColor(literal(HARD))),
        )
        for (id in MAP_IDS) {
            style.addSource(GeoJsonSource(id, URI("asset://$id.geojson")))
            if (!ride) style.addLayer(FillLayer("$id-area", id).withFilter(eq(get("kind"), "area")).withProperties(fillColor(color), fillOpacity(0.25f)))
            // Na tmavom lese by čierna trať a lanovka zanikli.
            style.addLayer(LineLayer("$id-edge", id).withFilter(neq(get("kind"), "area"))
                .withProperties(lineColor("#ffffff"), lineWidth(if (ride) 2.5f else 5f), lineOpacity(if (ride) 0.5f else 0.75f), visibility(Property.NONE)))
            style.addLayer(LineLayer("$id-slope", id).withFilter(eq(get("kind"), "slope")).withProperties(lineColor(color), lineWidth(if (ride) 1.2f else 2.5f), lineOpacity(if (ride) 0.6f else 1f)))
            style.addLayer(LineLayer("$id-lift", id).withFilter(eq(get("kind"), "lift"))
                .withProperties(lineColor(if (ride) OTHER else LIFT), lineWidth(if (ride) 1f else 2f), lineOpacity(if (ride) 0.6f else 1f), lineDasharray(arrayOf(3f, 1.5f))))
            style.addLayer(SymbolLayer("$id-name", id).withProperties(
                textField(coalesce(get("name"), get("ref"), literal(""))), textFont(arrayOf("Noto Sans Regular")), textSize(12f),
                symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                textColor(INK), textHaloColor("#ffffff"), textHaloWidth(1.5f),
            ).apply { minZoom = 13f })
        }
    }

    private fun pointJson() = position?.let { """{"type":"Point","coordinates":[${it.lon},${it.lat}]}""" } ?: EMPTY

    /** [light]: biely okraj odlíši prejdenú trasu od rovnako zafarbených zjazdoviek pod ňou. */
    fun track(geoJson: String, light: Boolean) {
        track = geoJson
        edge = if (light) "#ffffff" else INK
        style?.getLayer("track-edge")?.setProperties(lineColor(edge))
        style?.getSourceAs<GeoJsonSource>("track")?.setGeoJson(geoJson)
    }

    fun position(point: GpsPoint, follow: Boolean) {
        position = point
        style?.getSourceAs<GeoJsonSource>("position")?.setGeoJson(pointJson())
        val m = map ?: return
        if (follow) {
            val target = LatLng(point.lat, point.lon)
            if (m.cameraPosition.zoom < 12) m.moveCamera(CameraUpdateFactory.newLatLngZoom(target, 15.0))
            else m.easeCamera(CameraUpdateFactory.newLatLng(target), 700)
        }
    }

    fun show(b: Bounds) {
        bounds = b
        val m = map ?: return
        view.post {
            if (view.width == 0) return@post
            // Krátka trasa by inak priblížila mapu na pár metrov.
            val pad = 0.0008
            val area = LatLngBounds.from(b.north + pad, b.east + pad, b.south - pad, b.west - pad)
            m.moveCamera(CameraUpdateFactory.newLatLngBounds(area, (24 * view.resources.displayMetrics.density).toInt()))
        }
    }
}

@Composable
fun rememberMap(ride: Boolean = false): MapState {
    val context = LocalContext.current
    val state = remember { MapState(context, ride) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(state, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> state.view.onStart()
                Lifecycle.Event.ON_RESUME -> state.view.onResume()
                Lifecycle.Event.ON_PAUSE -> state.view.onPause()
                Lifecycle.Event.ON_STOP -> state.view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) state.view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) state.view.onStop()
            state.view.onDestroy()
        }
    }
    return state
}

@Composable
fun MapBox(state: MapState, description: String) {
    LaunchedEffect(state, aerial) { state.aerial(aerial) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!aerial, { aerial = false }, { Text("Mapa") })
        FilterChip(aerial, { aerial = true }, { Text("Satelit") })
    }
    val screen = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    AndroidView(
        { (state.frame.parent as? android.view.ViewGroup)?.removeView(state.frame); state.frame },
        Modifier.fillMaxWidth().height((screen * 0.5f).coerceIn(220.dp, 480.dp)).clip(RoundedCornerShape(12.dp)).semantics { contentDescription = description },
    )
    Muted((if (aerial) "Letecká snímka: © GKÚ Bratislava, NLC, CC BY 4.0. " else "") + "Mapa: © OpenStreetMap, OpenMapTiles, OpenFreeMap")
}

@Composable
fun PisteLegend() = Legend(EASY to "ľahká", MEDIUM to "stredná", HARD to "ťažká", UNKNOWN to "neznáma", LIFT to "lanovka (čiarkovane)")

@Composable
fun TrackLegend() = Legend(EASY to "modrá", MEDIUM to "červená", HARD to "čierna", OFF to "mimo známej trate", LIFT_COLOR to "lanovka alebo presun")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(vararg colors: Pair<String, String>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        for ((color, text) in colors) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                // Biely okraj: čierna trať by v tmavom režime splynula s pozadím.
                Box(Modifier.background(Color.White).padding(2.dp).size(18.dp, 4.dp).background(Color(android.graphics.Color.parseColor(color))))
                Muted(text)
            }
        }
    }
}

@Composable
fun ResortMap(id: String) {
    val context = LocalContext.current
    val state = rememberMap()
    LaunchedEffect(state, id) { resortBounds(context, id)?.let(state::show) }
    MapBox(state, "Mapa zjazdoviek a lanoviek")
    PisteLegend()
}
