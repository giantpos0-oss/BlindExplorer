package com.willwalsh.treker.explore

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Listens to the phone's own step detector (a built-in Android sensor, not a Google service), so
 * BlindExplorer can tell you've got off a bus and started walking without waiting two minutes.
 * Does nothing without the Physical activity permission or a step sensor.
 */
class StepWatch(private val context: Context) : SensorEventListener {
    private val times = ArrayDeque<Long>()
    private var listening = false

    fun hasPermission() = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    /** Starts listening if it can; safe to call again. */
    fun start() {
        if (listening || !hasPermission()) return
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) ?: return
        listening = sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stop() {
        if (!listening) return
        (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(this)
        listening = false
        synchronized(times) { times.clear() }
    }

    /** Steady walking: at least 18 steps in the last 20 seconds, and some in the last 5. */
    fun walking(): Boolean {
        start()
        val now = System.currentTimeMillis()
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > 20_000) times.removeFirst()
            return times.size >= 18 && now - (times.lastOrNull() ?: 0L) < 5_000
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = System.currentTimeMillis()
        synchronized(times) {
            times.addLast(now)
            while (times.size > 200) times.removeFirst()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
