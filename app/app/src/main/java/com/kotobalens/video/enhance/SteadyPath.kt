package com.kotobalens.video.enhance

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Turns the camera's shaky path into a calm one. The picture is cropped a little ([margin] on each side) and moved
 * inside that crop. Smoothing is as strong as the crop allows at every moment: a walk becomes steady, and a real
 * turn of the head is followed without ever showing an edge.
 */
object SteadyPath {
    /** Where each output frame looks in its source: p_source = e^zoom · R(turn) · p + (dx, dy). Shares of the height. */
    class Shift(val dx: Float, val dy: Float, val turn: Float, val zoom: Float)

    private val STEPS = doubleArrayOf(0.0, 0.04, 0.08, 0.15, 0.25, 0.4, 0.6, 0.85, 1.2, 1.6)    // seconds

    /** [path]: dx, dy, turn, zoom added up from the first frame, four values per video slot. [aspect]: width / height. */
    fun smooth(path: FloatArray, fps: Double, aspect: Float, margin: Float): Array<Shift> {
        val n = path.size / 4
        if (n == 0) return emptyArray()
        val levels = STEPS.map { gaussian(path, it * fps) }
        // The strongest smoothing that still fits at each moment...
        val fit = FloatArray(n) { i ->
            var k = 0
            while (k + 1 < levels.size && fits(shift(levels[k + 1], path, i), aspect, margin)) k++
            k.toFloat()
        }
        // ...made gentle in time: take the weakest nearby, then blend
        val near = max(1, (0.35 * fps).toInt())
        val low = FloatArray(n) { i -> var m = fit[i]; for (j in max(0, i - near)..min(n - 1, i + near)) m = min(m, fit[j]); m }
        val soft = blur1(low, 0.3 * fps)
        return Array(n) { i ->
            val k = soft[i].toInt().coerceIn(0, levels.size - 1); val f = soft[i] - k
            val a = shift(levels[k], path, i); val b = shift(levels[min(k + 1, levels.size - 1)], path, i)
            var s = Shift(a.dx + (b.dx - a.dx) * f, a.dy + (b.dy - a.dy) * f, a.turn + (b.turn - a.turn) * f, a.zoom + (b.zoom - a.zoom) * f)
            // Never past the edge, whatever the blending did
            var t = 1f
            while (!fits(s, aspect, margin) && t > 0.05f) { t -= 0.05f; s = Shift(s.dx * t, s.dy * t, s.turn * t, s.zoom * t) }
            if (fits(s, aspect, margin)) s else Shift(0f, 0f, 0f, 0f)
        }
    }

    private fun shift(smooth: FloatArray, path: FloatArray, i: Int) = Shift(smooth[i * 4] - path[i * 4], smooth[i * 4 + 1] - path[i * 4 + 1],
        smooth[i * 4 + 2] - path[i * 4 + 2], smooth[i * 4 + 3] - path[i * 4 + 3])

    /** Do all four corners of the cropped picture stay inside the source? */
    fun fits(s: Shift, aspect: Float, margin: Float): Boolean {
        val k = exp(s.zoom) * (1 - 2 * margin); val c = k * cos(s.turn); val d = k * sin(s.turn)
        val hx = aspect / 2; val hy = 0.5f
        for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
            val x = c * hx * sx - d * hy * sy + s.dx; val y = d * hx * sx + c * hy * sy + s.dy
            if (abs(x) > hx || abs(y) > hy) return false
        }
        return true
    }

    /** Smooths each of the four values. Past the ends the path is continued point-mirrored, so a pan isn't held back there. */
    private fun gaussian(p: FloatArray, sigma: Double): FloatArray {
        if (sigma < 0.3) return p
        val n = p.size / 4
        val r = (sigma * 3).toInt() + 1
        val w = DoubleArray(r + 1) { exp(-0.5 * it * it / (sigma * sigma)) }
        val sum = w[0] + 2 * w.drop(1).sum()
        fun v(i: Int, c: Int): Double = when {
            i < 0 -> 2.0 * p[c] - p[min(-i, n - 1) * 4 + c]
            i >= n -> 2.0 * p[(n - 1) * 4 + c] - p[max(2 * (n - 1) - i, 0) * 4 + c]
            else -> p[i * 4 + c].toDouble()
        }
        return FloatArray(p.size) { k ->
            val i = k / 4; val c = k % 4
            var s = v(i, c) * w[0]
            for (j in 1..r) s += w[j] * (v(i - j, c) + v(i + j, c))
            (s / sum).toFloat()
        }
    }

    /** A gentle blur in time that keeps to the values at the ends. */
    fun blur1(p: FloatArray, sigma: Double): FloatArray {
        val n = p.size
        if (sigma < 0.3 || n < 2) return p.copyOf()
        val r = (sigma * 3).toInt() + 1
        val w = DoubleArray(r + 1) { exp(-0.5 * it * it / (sigma * sigma)) }
        return FloatArray(n) { i ->
            var s = 0.0; var t = 0.0
            for (j in -r..r) { val k = w[abs(j)]; s += k * p[(i + j).coerceIn(0, n - 1)]; t += k }
            (s / t).toFloat()
        }
    }
}
