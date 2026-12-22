package sk.firn.app.record

import android.os.Handler
import android.os.Looper
import java.util.Random
import sk.firn.app.track.GpsPoint

/** Iba debug: lanovka hore 60 s, jazda dole 60 s, 40 s bez signálu, dookola. Bod každú sekundu. */
fun simulatedSource(): Source? = object : Source {
    private val handler = Handler(Looper.getMainLooper())
    private val noise = Random(1)
    private var tick = 0
    override val enabled = true

    override fun start(onPoint: (GpsPoint) -> Unit) {
        val step = object : Runnable {
            override fun run() {
                val phase = tick++ % 160
                val up = phase < 60
                if (phase < 120) {
                    val height = if (up) phase * 3.0 else (120 - phase) * 3.0
                    val along = if (up) phase * 5.0 else (120 - phase) * 12.0
                    onPoint(
                        GpsPoint(
                            System.currentTimeMillis(), 48.95 + (along + noise.nextGaussian()) / 111_195, 19.59,
                            1200 + height + noise.nextGaussian() * 2, 5f, if (up) 5f else 12f,
                        ),
                    )
                }
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(step)
    }

    override fun stop() = handler.removeCallbacksAndMessages(null)
}
