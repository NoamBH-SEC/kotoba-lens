package com.kotobalens

import com.kotobalens.video.enhance.FrameStats
import com.kotobalens.video.enhance.Look
import com.kotobalens.video.enhance.Motion
import com.kotobalens.video.enhance.MotionTracker
import com.kotobalens.video.enhance.Plan
import com.kotobalens.video.enhance.Pyramid
import com.kotobalens.video.enhance.SteadyPath
import com.kotobalens.video.enhance.VoiceCleaner
import com.kotobalens.video.enhance.Wish
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** The maths of the better video: finding and smoothing the camera's movement, colours, and the sound. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnhanceTest {
    private val rnd = java.util.Random(4)

    /** A made-up scene of boxes, seen shifted by (x, y) pixels, with grain and a brightness. */
    private val boxes = List(260) { intArrayOf(rnd.nextInt(700) - 100, rnd.nextInt(500) - 100, 8 + rnd.nextInt(50), 8 + rnd.nextInt(50), 20 + rnd.nextInt(210)) }
    private fun shot(x: Int, y: Int, grain: Float, light: Float = 1f): Pyramid {
        val w = 320; val h = 180; val p = Pyramid(w, h)
        p.base.p.fill(110f)
        for (b in boxes) for (j in maxOf(0, b[1] - y) until minOf(h, b[1] + b[3] - y)) for (i in maxOf(0, b[0] - x) until minOf(w, b[0] + b[2] - x)) p.base.p[j * w + i] = b[4].toFloat()
        for (i in p.base.p.indices) p.base.p[i] = (p.base.p[i] * light + grain * rnd.nextGaussian().toFloat()).coerceIn(0f, 255f)
        p.build(); return p
    }

    @Test fun movementLightAndGrainAreFound() {
        val t = MotionTracker(320, 180)
        for ((dx, dy) in listOf(3 to -2, -40 to 12, 0 to 0)) {
            val m = t.between(shot(100 + dx, 80 + dy, 5f, 0.85f), shot(100, 80, 5f))
            assertTrue(m.ok)
            assertEquals(dx / 180f, m.dx, 0.002f); assertEquals(dy / 180f, m.dy, 0.002f)
            assertEquals(0f, m.turn, 0.004f); assertEquals(0f, m.zoom, 0.004f)
            assertEquals(kotlin.math.ln(0.85f), m.light, 0.03f); assertTrue("${m.noise * 255}", m.noise * 255 in 2.5f..8f)
        }
        val flat = Pyramid(320, 180); flat.base.p.fill(50f); flat.build()
        assertFalse(t.between(flat, flat).ok)
    }

    @Test fun aWalkBecomesSteadyWithoutShowingAnEdge() {
        val n = 280; val path = FloatArray(n * 4)
        for (i in 0 until n) { path[i * 4] = (0.02 * sin(i * 0.4) + if (i > 140) 1.2 * minOf(1.0, (i - 140) / 40.0) else 0.0).toFloat(); path[i * 4 + 1] = (0.028 * sin(i * 0.45)).toFloat() }
        val s = SteadyPath.smooth(path, 28.0, 16 / 9f, 0.06f)
        assertTrue(s.all { SteadyPath.fits(it, 16 / 9f, 0.06f) })
        fun shake(v: (Int) -> Float): Double { var q = 0.0; for (i in 1 until n - 1) q += (v(i + 1) - 2 * v(i) + v(i - 1)).toDouble().let { it * it }; return sqrt(q / n) }
        assertTrue(shake { path[it * 4 + 1] + s[it].dy } < 0.1 * shake { path[it * 4 + 1] })
    }

    private val calm = FrameStats(0.05f, 0.3f, 0.9f, 1.05f, 0.95f, 0.3f)

    @Test fun coloursAreOnlyNudged() {
        val l = Look.plan(List(60) { calm }, FloatArray(60) { if (it == 0) 0f else 0.08f * if (it % 2 == 0) 1 else -1 }, 28.0, true)
        for (s in l) {
            assertTrue(s.gain in 0.85f..1.15f && s.red in 0.9f..1.1f && s.blue in 0.9f..1.1f && s.black in 0f..0.07f && s.white in 0.8f..1f && s.gamma in 0.8f..1f)
        }
        assertTrue(l[30].red < 1 && l[30].blue > 1)                                  // red in the greys: less red
        assertTrue((l[30].gain > l[31].gain) != (l[31].gain > l[32].gain))            // the flicker is countered
        val off = Look.plan(List(5) { calm }, FloatArray(5), 28.0, false)[2]
        assertEquals(1f, off.red, 0f); assertEquals(1f, off.gamma, 0f)
    }

    @Test fun thePlanJoinsPicturesAndStopsAtCuts() {
        val move = Motion(0.01f, 0f, 0f, 0f, true, 0.1f, 0.01f, null)
        val motions = List(20) { if (it == 0 || it == 10) Motion.NONE else move }
        val p = Plan(DoubleArray(20) { it / 25.0 }, motions, List(20) { calm }, 16 / 9f, Wish(), 0.02)
        assertFalse(p.step(-1.0, 0.0, 2f).have); assertFalse(p.step(9.0, 10.0, 2f).have); assertFalse(p.step(5.0, 5.0, 2f).have)
        val s = p.step(4.25, 5.5, 2f)                                                  // made-up pictures in between
        assertTrue(s.have); assertEquals(0.0125f, s.move[2], 1e-5f); assertEquals(kotlin.math.exp(0.125f), s.light, 1e-4f)
        for (i in 0..38) { val f = p.finish(i / 2.0, 2f); assertTrue(f.look.all { it.isFinite() } && f.steady.all { it.isFinite() } && f.wobble.all { it.isFinite() }) }
        // One picture only, and nothing known about any of them
        Plan(doubleArrayOf(0.0), listOf(Motion.NONE), listOf(calm), 1.3f, Wish(), 0.0).finish(0.0, 1f)
        Plan(DoubleArray(5) { it / 25.0 }, List(5) { Motion.NONE }, List(5) { calm }, 1.3f, Wish(2), 0.03).finish(3.5, 1f)
    }

    @Test fun speechComesOutLouderAndNoiseQuieter() {
        val n = 16000 * 8
        fun speaking(i: Int) = i % 16000 < 9000 && i > 16000
        val x = ShortArray(n) { i -> val t = i / 16000.0
            ((if (speaking(i)) (1..12).sumOf { h -> sin(2 * PI * 140 * h * t) / h } * 0.012 else 0.0) * 32767 + rnd.nextGaussian() * 150).toInt().toShort() }
        val c = VoiceCleaner(); val y = ArrayList<Short>(); var i = 0
        while (i < n) { val k = minOf(1 + rnd.nextInt(4000), n - i); y += c.add(x.copyOfRange(i, i + k), k).toList(); i += k }
        y += c.finish().toList()
        assertTrue(y.size >= n + VoiceCleaner.DELAY - 256)
        fun loud(v: (Int) -> Int, on: Boolean): Double { var s = 0.0; var m = 0; for (j in 64000 until n - 600) if (speaking(j) == on && j % 16000 in (if (on) 500..8500 else 12000..15500)) { s += v(j).toDouble() * v(j); m++ }; return sqrt(s / m) }
        val d = VoiceCleaner.DELAY
        val before = loud({ x[it].toInt() }, true) / loud({ x[it].toInt() }, false); val after = loud({ y[it + d].toInt() }, true) / loud({ y[it + d].toInt() }, false)
        assertTrue("speech over noise: $before to $after", after > before * 2)
        assertTrue(loud({ y[it + d].toInt() }, true) > loud({ x[it].toInt() }, true))
        assertTrue(y.all { abs(it.toInt()) < 32700 })
        assertTrue(VoiceCleaner().add(ShortArray(16000), 16000).all { it.toInt() == 0 })
    }

    @Test fun newerSettingsOnlyGoToNewerClips() {
        val s = Settings.get(RuntimeEnvironment.getApplication())
        s.videoRes = 8; s.videoLight = 2
        try {
            val old = JSONObject(s.clipConfigJson("2.0.152", 60)); assertEquals(1, old.getInt("vres")); assertFalse(old.has("vhz") || old.has("vexp") || old.has("vpic"))
            assertFalse(JSONObject(s.clipConfigJson("", 60)).has("vres"))
            val new = JSONObject(s.clipConfigJson("2.0.153", 60)); assertEquals(8, new.getInt("vres")); assertEquals(60, new.getInt("vhz")); assertEquals(2, new.getInt("vexp"))
            assertTrue(s.clipConfigJson("2.0.153", 60).length < 480)
        } finally { s.videoRes = 0; s.videoLight = 0 }
        assertEquals(60, MainsPower.forCountry("us")); assertEquals(50, MainsPower.forCountry("il")); assertEquals(50, MainsPower.forCountry(""))
    }
}
