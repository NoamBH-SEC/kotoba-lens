package com.kotobalens.video.enhance

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A small grey copy of a video frame and three smaller ones, for finding how the picture moved. Values 0..255.
 * No Android code in this folder's maths, so it is tested on a computer.
 */
class Pyramid(w: Int, h: Int) {
    class Level(val w: Int, val h: Int) { val p = FloatArray(w * h) }
    val levels = ArrayList<Level>().apply {
        var a = w; var b = h
        repeat(LEVELS) { add(Level(a, b)); a /= 2; b /= 2 }
    }
    val base get() = levels[0]

    /** Fills the smaller copies from the first one. */
    fun build() {
        for (l in 1 until levels.size) {
            val s = levels[l - 1]; val d = levels[l]
            for (y in 0 until d.h) {
                var i = 2 * y * s.w; var o = y * d.w
                repeat(d.w) { d.p[o++] = (s.p[i] + s.p[i + 1] + s.p[i + s.w] + s.p[i + s.w + 1]) * 0.25f; i += 2 }
            }
        }
    }
    companion object { const val LEVELS = 4 }
}

/**
 * How a frame lies on the one before it: a point p of this frame (from the middle, as a share of the picture's
 * height) was at  e^zoom · R(turn) · p + (dx, dy)  in the previous one, plus [mesh] for things nearer or moving.
 */
class Motion(
    val dx: Float, val dy: Float, val turn: Float, val zoom: Float,
    /** False: the pictures have too little in common (a cut, a whip of the head, darkness). */
    val ok: Boolean,
    /** log(brightness here / brightness in the previous frame) of the same things: the camera changing its exposure. */
    val light: Float,
    /** Grain: how much the same spot differs between the frames, 0..1 of full scale. */
    val noise: Float,
    /** What is left over the movement above, on a [MESH_W] x [MESH_H] grid: x, y pairs, share of the height. Null: none. */
    val mesh: FloatArray?,
) {
    companion object {
        const val MESH_W = 17
        const val MESH_H = 10
        val NONE = Motion(0f, 0f, 0f, 0f, false, 0f, 0f, null)
    }
}

/** Finds the [Motion] between two frames by following small patches (Lucas-Kanade). One instance per thread. */
class MotionTracker(private val w: Int, private val h: Int) {
    private val cx = (w - 1) / 2f
    private val cy = (h - 1) / 2f
    private val n = 2 * R + 1
    private val patch = FloatArray(n * n); private val gx = FloatArray(n * n); private val gy = FloatArray(n * n)
    private val rnd = java.util.Random(1)

    private class Track(val x: Float, val y: Float, val px: Float, val py: Float, val err: Float, val ratio: Float, val strength: Float)

    fun between(cur: Pyramid, prev: Pyramid): Motion {
        val (sx, sy) = coarseShift(cur, prev)
        val tracks = ArrayList<Track>(COLS * ROWS)
        for ((x, y, s) in corners(cur.base)) follow(cur, prev, x, y, sx, sy, s)?.let { tracks += it }
        if (tracks.size < 12) return Motion.NONE
        val fit = similarity(tracks) ?: return Motion.NONE
        val inside = tracks.filter { off(fit, it) < NEAR }
        if (inside.size < 10 || inside.size < tracks.size * 0.3f) return Motion.NONE
        val light = inside.map { it.ratio }.sorted().let { ln(it[it.size / 2].coerceIn(0.5f, 2f)) }
        // The calmest patches show the grain; busy ones also show tiny misalignments. (Reading between pixels hides some
        // of it: measured, about a third.)
        val calm = inside.map { it.err }.sorted().let { it[it.size / 4] }
        val turn = kotlin.math.atan2(fit[1], fit[0]); val zoom = ln(hypot(fit[0], fit[1]))
        return Motion(fit[2] / h, fit[3] / h, turn, zoom, true, light, calm / 1.4142f * 1.35f / 255f, mesh(fit, tracks))
    }

    /** The whole picture's shift, by trying every one on the smallest copies: finds fast turns the patches would miss. */
    private fun coarseShift(cur: Pyramid, prev: Pyramid): Pair<Float, Float> {
        val a = cur.levels.last(); val b = prev.levels.last()
        val rx = a.w / 3; val ry = a.h / 3
        // Compared without their average, so a change of exposure doesn't matter
        val ma = a.p.average().toFloat(); val mb = b.p.average().toFloat()
        var best = Float.MAX_VALUE; var bx = 0; var by = 0
        for (dy in -ry..ry) for (dx in -rx..rx) {
            var sum = 0f; var count = 0
            var y = max(0, -dy)
            while (y < min(a.h, a.h - dy)) {
                var x = max(0, -dx)
                val end = min(a.w, a.w - dx)
                while (x < end) { sum += abs(a.p[y * a.w + x] - ma - b.p[(y + dy) * b.w + x + dx] + mb); count++; x++ }
                y++
            }
            // A slight preference for small shifts settles flat pictures at none
            val score = sum / count * (1f + 0.002f * (abs(dx) + abs(dy))) + 0.01f * (abs(dx) + abs(dy))
            if (score < best) { best = score; bx = dx; by = dy }
        }
        val k = 1 shl (Pyramid.LEVELS - 1)
        return bx * k.toFloat() to by * k.toFloat()
    }

    /** The best patch to follow in each cell of a grid: one with detail in both directions. */
    private fun corners(l: Pyramid.Level): List<Triple<Int, Int, Float>> {
        val out = ArrayList<Triple<Int, Int, Float>>()
        val m = R + 2
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val x0 = max(m, c * l.w / COLS); val x1 = min(l.w - m - 1, (c + 1) * l.w / COLS)
            val y0 = max(m, r * l.h / ROWS); val y1 = min(l.h - m - 1, (r + 1) * l.h / ROWS)
            var best = MIN_DETAIL; var bx = -1; var by = -1
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    var xx = 0f; var yy = 0f; var xy = 0f
                    var v = -4
                    while (v <= 4) {
                        var i = (y + v) * l.w + x - 4
                        var u = -4
                        while (u <= 4) {
                            val dx = l.p[i + 1] - l.p[i - 1]; val dy = l.p[i + l.w] - l.p[i - l.w]
                            xx += dx * dx; yy += dy * dy; xy += dx * dy
                            i += 2; u += 2
                        }
                        v += 2
                    }
                    val s = (xx + yy) / 2 - sqrt((xx - yy) * (xx - yy) / 4 + xy * xy)     // the weaker direction
                    if (s > best) { best = s; bx = x; by = y }
                    x += 4
                }
                y += 4
            }
            if (bx >= 0) out += Triple(bx, by, best)
        }
        return out
    }

    private fun at(l: Pyramid.Level, x: Float, y: Float): Float {
        val x0 = x.toInt(); val y0 = y.toInt(); val fx = x - x0; val fy = y - y0
        val i = y0 * l.w + x0
        val a = l.p[i]; val b = l.p[i + 1]; val c = l.p[i + l.w]; val d = l.p[i + l.w + 1]
        return a + (b - a) * fx + (c + (d - c) * fx - a - (b - a) * fx) * fy
    }

    /** Where this frame's patch at (x, y) was in the previous frame, from the smallest copies to the largest. */
    private fun follow(cur: Pyramid, prev: Pyramid, x: Int, y: Int, sx: Float, sy: Float, strength: Float): Track? {
        val top = Pyramid.LEVELS - 2
        var dx = sx / (1 shl top); var dy = sy / (1 shl top)
        var err = 0f; var ratio = 1f
        for (lv in top downTo 0) {
            val a = cur.levels[lv]; val b = prev.levels[lv]
            val k = 1f / (1 shl lv)
            val px = (x + 0.5f) * k - 0.5f; val py = (y + 0.5f) * k - 0.5f
            val lim = R + 1.5f
            if (px < lim || py < lim || px > a.w - lim - 1 || py > a.h - lim - 1) { if (lv > 0) { dx *= 2; dy *= 2; continue } else return null }
            var xx = 0f; var yy = 0f; var xy = 0f; var mean = 0f
            var i = 0
            for (v in -R..R) for (u in -R..R) {
                val qx = px + u; val qy = py + v
                patch[i] = at(a, qx, qy); mean += patch[i]
                gx[i] = (at(a, qx + 1, qy) - at(a, qx - 1, qy)) / 2; gy[i] = (at(a, qx, qy + 1) - at(a, qx, qy - 1)) / 2
                xx += gx[i] * gx[i]; yy += gy[i] * gy[i]; xy += gx[i] * gy[i]; i++
            }
            mean /= i
            val det = xx * yy - xy * xy
            if (det < 1f) return null
            var it = 0
            while (it++ < 12) {
                val qx = px + dx; val qy = py + dy
                if (qx < lim || qy < lim || qx > b.w - lim - 1 || qy > b.h - lim - 1) return null
                var mb = 0f
                for (v in -R..R) for (u in -R..R) mb += at(b, qx + u, qy + v)
                mb /= i
                var ex = 0f; var ey = 0f; var sq = 0f
                var j = 0
                for (v in -R..R) for (u in -R..R) {
                    val d = (patch[j] - mean) - (at(b, qx + u, qy + v) - mb)       // brightness taken out
                    ex += d * gx[j]; ey += d * gy[j]; sq += d * d; j++
                }
                err = sqrt(sq / j); ratio = (mean + 1f) / (mb + 1f)
                val mx = (yy * ex - xy * ey) / det; val my = (xx * ey - xy * ex) / det
                dx += mx; dy += my
                if (mx * mx + my * my < 0.0004f) break
            }
            if (lv > 0) { dx *= 2; dy *= 2 }
        }
        if (err > 22f) return null
        return Track(x - cx, y - cy, x + dx - cx, y + dy - cy, err, ratio, strength)
    }

    // A similarity as (a, b, tx, ty): x' = a x - b y + tx,  y' = b x + a y + ty
    private fun off(m: FloatArray, t: Track) = hypot(m[0] * t.x - m[1] * t.y + m[2] - t.px, m[1] * t.x + m[0] * t.y + m[3] - t.py)

    private fun similarity(all: List<Track>): FloatArray? {
        var best: FloatArray? = null; var score = 0f
        repeat(120) {
            val p = all[rnd.nextInt(all.size)]; val q = all[rnd.nextInt(all.size)]
            val x = q.x - p.x; val y = q.y - p.y; val d = x * x + y * y
            if (d < 400f) return@repeat
            val u = q.px - p.px; val v = q.py - p.py
            val a = (u * x + v * y) / d; val b = (v * x - u * y) / d
            val s = hypot(a, b)
            if (s < 0.8f || s > 1.25f || abs(b) > 0.4f) return@repeat
            val m = floatArrayOf(a, b, p.px - a * p.x + b * p.y, p.py - b * p.x - a * p.y)
            var n = 0f
            for (t in all) { val o = off(m, t); if (o < NEAR) n += 1f - o / NEAR * 0.5f }
            if (n > score) { score = n; best = m }
        }
        var m = best ?: return null
        repeat(3) { m = leastSquares(all.filter { off(m, it) < NEAR }) ?: return m }
        return m
    }

    private fun leastSquares(ts: List<Track>): FloatArray? {
        if (ts.size < 4) return null
        val n = ts.size
        var mx = 0f; var my = 0f; var mu = 0f; var mv = 0f
        for (t in ts) { mx += t.x; my += t.y; mu += t.px; mv += t.py }
        mx /= n; my /= n; mu /= n; mv /= n
        var a = 0f; var b = 0f; var d = 0f
        for (t in ts) {
            val x = t.x - mx; val y = t.y - my; val u = t.px - mu; val v = t.py - mv
            a += x * u + y * v; b += x * v - y * u; d += x * x + y * y
        }
        if (d < 1f) return null
        a /= d; b /= d
        return floatArrayOf(a, b, mu - a * mx + b * my, mv - b * mx - a * my)
    }

    /** What the patches near each grid point still moved by themselves (nearer things, people), smoothly blended. */
    private fun mesh(m: FloatArray, tracks: List<Track>): FloatArray {
        val gw = Motion.MESH_W; val gh = Motion.MESH_H
        val out = FloatArray(gw * gh * 2)
        val reach = w / COLS * 1.1f
        for (j in 0 until gh) for (i in 0 until gw) {
            val x = i * (w - 1f) / (gw - 1) - cx; val y = j * (h - 1f) / (gh - 1) - cy
            var sw = 0.35f; var sx = 0f; var sy = 0f               // (a pull towards "nothing extra")
            for (t in tracks) {
                val d2 = ((t.x - x) * (t.x - x) + (t.y - y) * (t.y - y)) / (reach * reach)
                if (d2 > 6f) continue
                val rx = t.px - (m[0] * t.x - m[1] * t.y + m[2]); val ry = t.py - (m[1] * t.x + m[0] * t.y + m[3])
                if (rx * rx + ry * ry > 64f) continue
                val k = exp(-d2)
                sw += k; sx += k * rx; sy += k * ry
            }
            out[(j * gw + i) * 2] = sx / sw / h; out[(j * gw + i) * 2 + 1] = sy / sw / h
        }
        return out
    }

    companion object {
        private const val R = 6                  // patches of 13 x 13
        private const val COLS = 14
        private const val ROWS = 9
        private const val NEAR = 1.2f            // pixels of the small copy: moves with the whole picture
        private const val MIN_DETAIL = 900f

        /** One frame's movement as a transform of a point (tests and checks). */
        fun apply(m: Motion, x: Float, y: Float): Pair<Float, Float> {
            val s = exp(m.zoom); val c = s * cos(m.turn); val d = s * sin(m.turn)
            return (c * x - d * y + m.dx) to (d * x + c * y + m.dy)
        }
    }
}
