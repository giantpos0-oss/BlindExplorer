package com.willwalsh.treker.camera

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Spots traffic lights in the camera picture with YOLOX-Nano (Apache 2.0, trained on the COCO
 * photos), on the phone. It only says a traffic light is there and where, never what color it
 * shows: that would be far too risky to trust.
 */
class LightDetector(context: Context) : AutoCloseable {
    data class Box(val cx: Float, val cy: Float, val w: Float, val h: Float, val score: Float)

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        context.assets.open("models/yolox_nano.onnx").use { it.readBytes() },
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) })
    private val input = session.inputNames.first()

    private val size = 416
    private val grid: List<Triple<Int, Int, Int>> = buildList {
        for (stride in intArrayOf(8, 16, 32)) { val n = size / stride; for (y in 0 until n) for (x in 0 until n) add(Triple(x, y, stride)) }
    }

    /** Traffic lights in [frame], in [frame]'s own pixels, most certain first. */
    fun find(frame: Bitmap, minScore: Float = 0.35f): List<Box> {
        // Letterbox to 416 x 416 with grey, as YOLOX was trained.
        val r = min(size.toFloat() / frame.width, size.toFloat() / frame.height)
        val nw = (frame.width * r).toInt(); val nh = (frame.height * r).toInt()
        val pad = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(pad).apply {
            drawColor(0xFF727272.toInt())
            drawBitmap(Bitmap.createScaledBitmap(frame, nw, nh, true), null, android.graphics.Rect(0, 0, nw, nh), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val px = IntArray(size * size); pad.getPixels(px, 0, size, 0, 0, size, size); pad.recycle()
        val plane = size * size
        val data = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val c = px[i]
            data[i] = (c and 255).toFloat()                 // blue
            data[plane + i] = (c shr 8 and 255).toFloat()   // green
            data[2 * plane + i] = (c shr 16 and 255).toFloat() // red
        }
        val out = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            session.run(mapOf(input to t)).use { res ->
                @Suppress("UNCHECKED_CAST")
                (res[0].value as Array<Array<FloatArray>>)[0]
            }
        }
        val found = ArrayList<Box>()
        for ((i, row) in out.withIndex()) {
            val score = row[4] * row[5 + TRAFFIC_LIGHT]
            if (score < minScore) continue
            val (gx, gy, s) = grid[i]
            val cx = (row[0] + gx) * s / r; val cy = (row[1] + gy) * s / r
            val w = exp(row[2]) * s / r; val h = exp(row[3]) * s / r
            found.add(Box(cx, cy, w, h, score))
        }
        // Keep the best box where several overlap.
        val kept = ArrayList<Box>()
        for (b in found.sortedByDescending { it.score }) if (kept.none { overlap(it, b) > 0.45f }) kept.add(b)
        return kept
    }

    private fun overlap(a: Box, b: Box): Float {
        val x1 = max(a.cx - a.w / 2, b.cx - b.w / 2); val x2 = min(a.cx + a.w / 2, b.cx + b.w / 2)
        val y1 = max(a.cy - a.h / 2, b.cy - b.h / 2); val y2 = min(a.cy + a.h / 2, b.cy + b.h / 2)
        val i = max(0f, x2 - x1) * max(0f, y2 - y1)
        return i / (a.w * a.h + b.w * b.h - i)
    }

    override fun close() { session.close() }

    companion object { private const val TRAFFIC_LIGHT = 9 }
}
