package sk.firn.app.record

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import sk.firn.app.track.GpsPoint

/** Odkiaľ prichádzajú body. V debug verzii existuje aj umelá jazda na skúšanie bez hôr. */
interface Source {
    fun start(onPoint: (GpsPoint) -> Unit)
    fun stop()
    val enabled: Boolean
}

/** Priamo GPS prijímač, bez služieb Google. */
class GpsSource(context: Context) : Source {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var listener: LocationListener? = null

    override val enabled: Boolean
        get() = LocationManager.GPS_PROVIDER in manager.allProviders && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)

    @SuppressLint("MissingPermission") // povolenie overuje RecordingService pred spustením
    override fun start(onPoint: (GpsPoint) -> Unit) {
        if (LocationManager.GPS_PROVIDER !in manager.allProviders) return
        // Pred API 30 treba všetky metódy, inak systém pri vypnutí GPS aplikáciu zhodí.
        val l = object : LocationListener {
            override fun onLocationChanged(location: Location) = onPoint(location.toPoint())
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            @Deprecated("Staré API") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        listener = l
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, l, Looper.getMainLooper())
    }

    override fun stop() {
        listener?.let(manager::removeUpdates)
        listener = null
    }
}

private fun Location.toPoint() = GpsPoint(
    timeMs = time,
    lat = latitude,
    lon = longitude,
    altitude = if (hasAltitude()) altitude else null,
    accuracy = if (hasAccuracy()) accuracy else null,
    speed = if (hasSpeed()) speed else null,
)
