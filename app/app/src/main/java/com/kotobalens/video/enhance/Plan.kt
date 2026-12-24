package com.kotobalens.video.enhance

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** What to do with a video's picture and sound. */
data class Wish(val steady: Int = 1, val denoise: Boolean = true, val colours: Boolean = true, val speech: Boolean = true) {
    val picture get() = steady > 0 || denoise || colours
}

/**
 * Everything the graphics steps ([Shaders]) need for each picture, from the measurements of the whole video. A moment
 * is a number: 12.0 is the 13th real picture, 12.4 one made up between it and the next.
 *
 * @param times when each real picture was taken, in seconds
 * @param motions how each lies on the one before it (the first: [Motion.NONE])
 * @param readout seconds the camera takes to read a picture from top to bottom (0: unknown, not corrected)
 */
class Plan(private val times: DoubleArray, private val motions: List<Motion>, stats: List<FrameStats>, aspect: Float,
           private val wish: Wish, private val readout: Double) {
    private val n = times.size
    private val fps = if (n > 1 && times[n - 1] > times[0]) (n - 1) / (times[n - 1] - times[0]) else 30.0
    private val margin = when (wish.steady) { 0 -> 0f; 1 -> 0.06f; else -> 0.11f }
    private val shape = aspect
    /** Pictures that follow on from the one before (no cut, no long gap). */
    private val joined = BooleanArray(n) { it > 0 && motions[it].ok && times[it] - times[it - 1] < 0.25 }
    private val shifts: Array<SteadyPath.Shift>
    private val looks: Array<Look.Set>
    private val grain: FloatArray

    init {
        val path = FloatArray(n * 4)
        for (i in 1 until n) {
            val m = motions[i]; val j = joined[i]
            path[i * 4] = path[i * 4 - 4] + if (j) m.dx else 0f
            path[i * 4 + 1] = path[i * 4 - 3] + if (j) m.dy else 0f
            path[i * 4 + 2] = path[i * 4 - 2] + if (j) m.turn else 0f
            path[i * 4 + 3] = path[i * 4 - 1] + if (j) m.zoom else 0f
        }
        shifts = if (wish.steady > 0) SteadyPath.smooth(path, fps, aspect, margin) else Array(n) { SteadyPath.Shift(0f, 0f, 0f, 0f) }
        looks = Look.plan(stats, FloatArray(n) { if (joined[it]) motions[it].light else 0f }, fps, wish.colours)
        // The grain hardly changes; a middle value of the pictures around is steadier than each one's own
        val known = FloatArray(n) { if (joined[it]) motions[it].noise else -1f }
        val usual = known.filter { it >= 0 }.sorted().let { if (it.isEmpty()) 0.01f else it[it.size / 2] }
        grain = SteadyPath.blur1(FloatArray(n) { if (known[it] >= 0) known[it].coerceIn(usual * 0.5f, usual * 2f) else usual }, fps)
    }

    /** For [Shaders.DENOISE]. */
    class Step(val move: FloatArray, val have: Boolean, val light: Float, val mesh: FloatArray?, val noise: Float)
    /** For [Shaders.FINISH]. */
    class Finish(val steady: FloatArray, val wobble: FloatArray, val gain: Float, val white: FloatArray, val look: FloatArray, val grain: Float)

    /** Grain in the full-size picture, from what the small copy shows ([shrunk]: how many times smaller that was). */
    fun noise(at: Double, shrunk: Float) = (grain[at.toInt().coerceIn(0, n - 1)] * (1 + 0.35f * (shrunk - 1))).coerceIn(0f, 0.12f)

    /** From the picture at [to] back to the earlier one at [from]. */
    fun step(from: Double, to: Double, shrunk: Float): Step {
        var dx = 0f; var dy = 0f; var turn = 0f; var zoom = 0f; var light = 0f
        var have = to > from && from >= 0
        var mesh: FloatArray? = null
        var i = from.toInt()
        while (have && i < to) {                               // each stretch between two real pictures that is crossed
            if (i + 1 >= n || !joined[i + 1]) { have = to <= i || from >= i + 1; break }
            val k = (minOf(to, i + 1.0) - maxOf(from, i.toDouble())).toFloat()
            val m = motions[i + 1]
            dx += k * m.dx; dy += k * m.dy; turn += k * m.turn; zoom += k * m.zoom; light += k * m.light
            m.mesh?.let { a -> val s = mesh ?: FloatArray(a.size).also { mesh = it }; for (q in a.indices) s[q] += k * a[q] }
            i++
        }
        val s = exp(zoom)
        return Step(floatArrayOf(s * cos(turn), s * sin(turn), dx, dy), have, exp(light), mesh, noise(to, shrunk))
    }

    fun finish(at: Double, shrunk: Float): Finish {
        val i = at.toInt().coerceIn(0, n - 1); val j = minOf(i + 1, n - 1); val f = (at - i).toFloat().coerceIn(0f, 1f)
        fun mix(a: Float, b: Float) = a + (b - a) * f
        val a = shifts[i]; val b = shifts[j]
        val dx = mix(a.dx, b.dx); val dy = mix(a.dy, b.dy); val turn = mix(a.turn, b.turn); val zoom = mix(a.zoom, b.zoom)
        val k = exp(zoom) * (1 - 2 * margin)
        val steady = floatArrayOf(k * cos(turn), k * sin(turn), dx, dy)
        val p = looks[i]; val q = looks[j]
        val black = mix(p.black, q.black); val white = mix(p.white, q.white)
        return Finish(steady, wobble(i, steady), mix(p.gain, q.gain), floatArrayOf(mix(p.red, q.red), 1f, mix(p.blue, q.blue)),
            floatArrayOf(black, 1 / (white - black), mix(p.gamma, q.gamma), if (wish.colours) 1.08f else 1f),
            noise(at, shrunk) * if (wish.denoise) 0.45f else 1f)
    }

    /** The camera's own movement while it reads one picture, from the pictures before and after. */
    private fun wobble(i: Int, steady: FloatArray): FloatArray {
        val v = FloatArray(4)
        if (readout <= 0 || wish.steady == 0) return v
        var c = 0
        for (j in intArrayOf(i, i + 1)) if (j in 1 until n && joined[j]) {
            val m = motions[j]; val t = (readout / (times[j] - times[j - 1])).toFloat().coerceAtMost(1f)
            v[0] += t * (exp(m.zoom) * cos(m.turn) - 1); v[1] += t * exp(m.zoom) * sin(m.turn); v[2] += t * m.dx; v[3] += t * m.dy; c++
        }
        if (c == 2) for (q in v.indices) v[q] /= 2f
        // Not past the edge of the picture
        val hx = shape / 2
        while (true) {
            var out = false
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                val x = steady[0] * hx * sx - steady[1] * 0.5f * sy + steady[2]; val y = steady[1] * hx * sx + steady[0] * 0.5f * sy + steady[3]
                val u = x - y * (v[0] * x - v[1] * y + v[2]); val w = y - y * (v[1] * x + v[0] * y + v[3])
                if (abs(u) > hx + 0.001f || abs(w) > 0.501f) out = true
            }
            if (!out || v.all { abs(it) < 1e-4f }) return v
            for (q in v.indices) v[q] *= 0.7f
        }
    }

    companion object {
        /**
         * Seconds the clip's camera (OV3660) takes to read one picture from top to bottom, known from its settings for
         * each picture size. A little less is used than that, so a wrong guess never bends the picture the other way.
         */
        fun readout(width: Int, height: Int, fps: Double): Double {
            if (width <= 0 || height <= 0) return 0.0
            val wide = width.toDouble() / height > 1.5
            return 0.9 * when {
                !wide -> 0.0335
                width >= 1900 -> 0.047
                width >= 1200 -> if (fps > 27) 0.023 else if (fps > 22.5) 0.031 else 0.047   // (0.031: between the two sizes that run at 25)
                else -> 0.0235
            }
        }
    }
}
