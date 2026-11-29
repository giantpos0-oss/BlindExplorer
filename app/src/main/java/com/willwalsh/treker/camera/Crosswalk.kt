package com.willwalsh.treker.camera

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Crosswalk alignment from the camera, like StellarTrek's: how many degrees the crosswalk runs to
 * the left or right of where the phone points.
 *
 * The phone is held upright at chest height with the back camera facing the crosswalk. Every strong
 * edge in the picture is projected onto the ground, using the phone's tilt from its gravity sensor
 * and the camera's focal length, so perspective doesn't fool it. Crosswalk paint gives one family
 * of parallel lines on the ground: the bars of a zebra crossing run across your path, and the two
 * lines of a plain crossing run along it. Folding the angles by 90 degrees puts both families
 * together, so either kind works. The answer is the strongest direction, and how much of the
 * picture agrees with it says whether a crosswalk is really there.
 *
 * Tested on simulated views from 25 to 70 degrees of tilt: within about one degree.
 */
object Crosswalk {
    /** [veer]: degrees to turn, plus to the right. [agreement]: 0 to 1. [edges]: strong edge points used. */
    data class Reading(val veer: Double, val agreement: Double, val edges: Int)

    sealed class Result {
        data class Found(val reading: Reading) : Result()
        data class NotFound(val reading: Reading?) : Result()
        /** The phone isn't tipped down toward the ground enough to see a crosswalk. */
        object TipDown : Result()
    }

    const val W = 240
    const val H = 320

    /**
     * [frame]: the camera picture, upright (portrait). [up]: the phone's gravity sensor reading, which
     * points up, in the phone's own axes. [focal]: focal length in pixels of [frame]'s width.
     */
    fun measure(frame: Bitmap, up: FloatArray, focal: Double): Result {
        // Up, in camera axes: x right, y down the picture, z out of the back camera.
        val n = sqrt((up[0] * up[0] + up[1] * up[1] + up[2] * up[2]).toDouble())
        if (n < 1) return Result.NotFound(null)
        val uz = doubleArrayOf(up[0] / n, -up[1] / n, -up[2] / n)
        // Pointing down: the camera's axis must be tipped at least 15 degrees below level.
        if (-uz[2] < 0.26) return Result.TipDown
        // Ground axes in camera terms: Y forward (level), X right.
        val yv = doubleArrayOf(0 - uz[2] * uz[0], 0 - uz[2] * uz[1], 1 - uz[2] * uz[2]).also { v ->
            val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); for (i in 0..2) v[i] /= l
        }
        val xv = doubleArrayOf(yv[1] * uz[2] - yv[2] * uz[1], yv[2] * uz[0] - yv[0] * uz[2], yv[0] * uz[1] - yv[1] * uz[0])

        val small = Bitmap.createScaledBitmap(frame, W, H, true)
        val f = focal * W / frame.width
        val px = IntArray(W * H); small.getPixels(px, 0, W, 0, 0, W, H)
        if (small !== frame) small.recycle()
        var g = FloatArray(W * H) { i -> val c = px[i]; (0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)) }
        g = blur(blur(g))   // about the same as a Gaussian of 1.5 pixels

        val cx = W / 2.0; val cy = H / 2.0
        val bins = DoubleArray(90)
        var total = 0.0; var count = 0
        val psis = DoubleArray(W * H); val ws = DoubleArray(W * H); var k = 0
        fun ground(u: Double, v: Double, out: DoubleArray): Boolean {
            val dx = (u - cx) / f; val dy = (v - cy) / f
            val dz = dx * uz[0] + dy * uz[1] + uz[2]
            if (dz > -0.02) return false
            val t = -1.0 / dz
            out[0] = t * (dx * xv[0] + dy * xv[1] + xv[2])
            out[1] = t * (dx * yv[0] + dy * yv[1] + yv[2])
            // Ignore ground more than about 7 meters away (at chest height): too small to measure.
            return hypot(out[0], out[1]) * 1.4 < 7
        }
        val a = DoubleArray(2); val b = DoubleArray(2)
        for (y in (H * 0.2).toInt() until H - 1) for (x in 1 until W - 1) {
            val i = y * W + x
            val gx = ((g[i - W + 1] + 2 * g[i + 1] + g[i + W + 1]) - (g[i - W - 1] + 2 * g[i - 1] + g[i + W - 1])) / 8.0
            val gy = ((g[i + W - 1] + 2 * g[i + W] + g[i + W + 1]) - (g[i - W - 1] + 2 * g[i - W] + g[i - W + 1])) / 8.0
            val m = hypot(gx, gy)
            if (m < 12) continue
            val tu = -gy / m; val tv = gx / m
            if (!ground(x - 2 * tu, y - 2 * tv, a) || !ground(x + 2 * tu, y + 2 * tv, b)) continue
            val phi = Math.toDegrees(atan2(b[0] - a[0], b[1] - a[1]))
            val psi = ((phi + 45) % 90 + 90) % 90 - 45
            bins[((psi + 45).toInt()).coerceIn(0, 89)] += m
            psis[k] = psi; ws[k] = m; k++
            total += m; count++
        }
        if (count < 300) return Result.NotFound(null)
        // Smoothed peak (the folded angles wrap round every 90 degrees).
        var best = 0; var bestV = -1.0
        for (i in 0 until 90) {
            var s = 0.0; for (d in -2..2) s += bins[(i + d + 90) % 90]
            if (s > bestV) { bestV = s; best = i }
        }
        val peak = best - 45 + 0.5
        var near = 0.0; var sum = 0.0
        for (j in 0 until k) {
            val d = ((psis[j] - peak + 45) % 90 + 90) % 90 - 45
            if (abs(d) < 8) { near += ws[j]; sum += ws[j] * d }
        }
        val veer = peak + if (near > 0) sum / near else 0.0
        val r = Reading(veer, near / total, count)
        return if (r.agreement >= 0.55 && count >= 800) Result.Found(r) else Result.NotFound(r)
    }

    private fun blur(s: FloatArray): FloatArray {
        val o = FloatArray(s.size)
        for (y in 0 until H) for (x in 0 until W) {
            var t = 0f; var c = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx; val yy = y + dy
                if (xx in 0 until W && yy in 0 until H) { t += s[yy * W + xx]; c++ }
            }
            o[y * W + x] = t / c
        }
        return o
    }

    @Suppress("unused") private const val RAD = PI / 180
}
