package com.willwalsh.treker.explore

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

/**
 * Notices walking from the phone's motion sensor (the accelerometer), so BlindExplorer can tell
 * you've got off a bus and started walking without waiting two minutes. It counts the bounce of
 * each step: a rise in acceleration well above gravity, then a fall, between a third of a second
 * and a second and a half after the last one. A bus or car shakes, but not in a steady stride.
 * No permission is needed, and no Google service is used.
 */
class StepWatch(private val context: Context) : SensorEventListener {
    private val times = ArrayDeque<Long>()
    private var listening = false
    /** Gravity, smoothed slowly, and the bounce on top of it, smoothed a little. */
    private var gravity = SensorManager.GRAVITY_EARTH
    private var bounce = 0f
    private var high = false
    private var lastStep = 0L

    /** Starts listening if it can; safe to call again. */
    fun start() {
        if (listening) return
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        listening = sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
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
            if (times.size < 18 || now - (times.lastOrNull() ?: 0L) >= 5_000) return false
            // A steady stride: most gaps between steps close to the typical one.
            val gaps = times.zipWithNext { a, b -> b - a }.sorted()
            val mid = gaps[gaps.size / 2]
            return gaps.count { Math.abs(it - mid) < mid * 0.35 } >= gaps.size * 0.6
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
        val mag = sqrt(x * x + y * y + z * z)
        gravity += (mag - gravity) * 0.02f
        bounce += ((mag - gravity) - bounce) * 0.3f
        val now = System.currentTimeMillis()
        if (!high && bounce > 1.2f) {
            high = true
            val gap = now - lastStep
            if (gap in 330..1500) synchronized(times) {
                times.addLast(now)
                while (times.size > 200) times.removeFirst()
            }
            // A bounce too soon after the last is part of the same step.
            if (gap >= 330) lastStep = now
        } else if (high && bounce < 0.2f) high = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
