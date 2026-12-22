package sk.firn.app.record

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import sk.firn.app.MainActivity
import sk.firn.app.R
import sk.firn.app.data.PointRow
import sk.firn.app.data.Ride
import sk.firn.app.firn
import sk.firn.app.track.GpsPoint
import sk.firn.app.track.Summary
import sk.firn.app.track.TrackAnalyzer
import sk.firn.app.ui.km
import sk.firn.app.ui.meters

enum class Signal { WAITING, OK, LOST, DISABLED }

data class Live(val startedAt: Long, val signal: Signal, val summary: Summary, val simulated: Boolean, val track: List<GpsPoint>)

/**
 * Záznam jazdy na popredí. Každý bod sa hneď zapíše do databázy, takže pád stratí najviac posledný.
 * Po páde sa služba sama nespustí: bez povolenia polohy na pozadí to Android ani nedovolí.
 */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val points = Channel<GpsPoint>(Channel.UNLIMITED)
    private val analyzer = TrackAnalyzer()
    private val accepted = mutableListOf<GpsPoint>()
    private var source: Source? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var startedAt = 0L
    private var lastFix = 0L
    private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (source == null) begin(intent.getBooleanExtra(EXTRA_SIMULATE, false))
            ACTION_STOP -> if (source == null) stopSelf() else finish()
            else -> if (source == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin(simulate: Boolean) {
        val fake = if (simulate) simulatedSource() else null
        startedAt = System.currentTimeMillis()
        createChannel()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Chýba povolenie presnej polohy")
            stopSelf()
            return
        }
        val first = notification(getString(R.string.channel_recording))
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION, first)
        }
        // Pri vypnutom displeji by procesor zaspal a body by meškali.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "firn:recording").apply { acquire(MAX_HOURS * 3_600_000L) }
        val active = fake ?: GpsSource(this)
        source = active
        publish(fake != null)
        active.start { point ->
            lastFix = SystemClock.elapsedRealtime()
            points.trySend(point)
        }
        scope.launch { store(fake != null) }
        scope.launch {
            var tick = 0
            while (true) {
                publish(fake != null)
                if (tick++ % 5 == 0) updateNotification()
                delay(1000)
            }
        }
        Log.i(TAG, "Záznam spustený, umelý=${fake != null}")
    }

    private suspend fun store(simulated: Boolean) {
        val dao = firn.dao
        firn.recovery.join() // najprv uzavrieť staré prerušené jazdy, až potom otvoriť novú
        val rideId = dao.addRide(Ride(startedAt = startedAt, simulated = simulated))
        for (p in points) {
            dao.addPoint(PointRow(0, rideId, p.timeMs, p.lat, p.lon, p.altitude, p.accuracy, p.speed))
            if (analyzer.add(p)) accepted += p
        }
        // Kanál je zatvorený a prázdny, všetko je zapísané.
        dao.finish(rideId, System.currentTimeMillis())
        Log.i(TAG, "Záznam uložený")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun finish() {
        if (stopping) return
        stopping = true
        source?.stop()
        points.close()
    }

    private fun signal(): Signal {
        val s = source
        return when {
            s != null && !s.enabled -> Signal.DISABLED
            lastFix == 0L -> Signal.WAITING
            SystemClock.elapsedRealtime() - lastFix > LOST_MS -> Signal.LOST
            else -> Signal.OK
        }
    }

    private fun publish(simulated: Boolean) {
        val shown = state.value?.track
        val track = if (shown != null && shown.size == accepted.size) shown else accepted.toList()
        val next = Live(startedAt, signal(), analyzer.summary(), simulated, track)
        val before = state.value?.signal
        if (before != next.signal) Log.i(TAG, "Signál: $before -> ${next.signal}")
        state.value = next
    }

    private fun updateNotification() {
        val live = state.value ?: return
        val text = when (live.signal) {
            Signal.DISABLED -> "GPS je vypnuté, zapni polohu"
            Signal.WAITING -> "Hľadám signál GPS"
            Signal.LOST -> "Signál GPS sa stratil, záznam beží ďalej"
            Signal.OK -> "${km(live.summary.distanceM)}, zjazdené ${meters(live.summary.descentM)}"
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(text))
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL, getString(R.string.channel_recording), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(this, 1, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_resorts)
            .setContentTitle(getString(R.string.channel_recording))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setUsesChronometer(true)
            .setWhen(startedAt)
            .setShowWhen(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    override fun onDestroy() {
        source?.stop()
        wakeLock?.takeIf { it.isHeld }?.release()
        state.value = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FirnRecording"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION = 1
        private const val ACTION_START = "sk.firn.app.START"
        private const val ACTION_STOP = "sk.firn.app.STOP"
        private const val EXTRA_SIMULATE = "simulate"
        private const val LOST_MS = 10_000L
        private const val MAX_HOURS = 14

        private val state = MutableStateFlow<Live?>(null)
        val live: StateFlow<Live?> = state

        private fun intent(context: Context, action: String) = Intent(context, RecordingService::class.java).setAction(action)

        fun start(context: Context, simulate: Boolean = false) {
            context.startForegroundService(intent(context, ACTION_START).putExtra(EXTRA_SIMULATE, simulate))
        }

        fun stop(context: Context) {
            context.startService(intent(context, ACTION_STOP))
        }
    }
}
