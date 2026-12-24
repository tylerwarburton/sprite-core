package dev.opencoms.wear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/** Calls [onPutOn] when the watch goes onto the wrist, while it is asked to look out for that. */
internal class OnWrist(context: Context, private val onPutOn: () -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val tell = Runnable { onPutOn() }
    private var on = false
    /** null until the sensor has said */
    private var worn: Boolean? = null

    @Synchronized
    fun watch(want: Boolean) {
        if (want == on) return
        on = want
        worn = null
        main.removeCallbacks(tell)
        if (!want) return sensors.unregisterListener(this)
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, true) ?: return
        sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, main)
    }

    override fun onSensorChanged(e: SensorEvent) = moved(e.values[0] >= 1f)

    internal fun moved(now: Boolean) {
        val before = worn
        worn = now
        main.removeCallbacks(tell)
        // Wear OS needs a moment to notice it too, and stays silent until then.
        if (now && before == false) main.postDelayed(tell, SETTLE_MS)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        const val SETTLE_MS = 2_000L
    }
}
