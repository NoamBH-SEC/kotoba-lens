package com.kotobalens.video.enhance

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** What one picture looks like: worked out from its small copy. Brightness 0..1. */
class FrameStats(val low: Float, val mid: Float, val high: Float,
                 /** Red and blue against green in the parts that are nearly grey, and how much of the picture that is. */
                 val redGreen: Float, val blueGreen: Float, val greyPart: Float) {
    companion object {
        /** [px]: ARGB pixels. */
        fun of(px: IntArray): FrameStats {
            val hist = IntArray(256)
            var r = 0L; var g = 0L; var b = 0L; var grey = 0
            for (p in px) {
                val pr = (p shr 16) and 255; val pg = (p shr 8) and 255; val pb = p and 255
                hist[(pr * 77 + pg * 150 + pb * 29) shr 8]++
                val hi = maxOf(pr, pg, pb); val lo = minOf(pr, pg, pb)
                if (hi in 40..235 && (hi - lo) * 5 < hi) { r += pr; g += pg; b += pb; grey++ }
            }
            fun at(share: Float): Float { var left = (px.size * share).toInt(); for (i in 0..255) { left -= hist[i]; if (left < 0) return i / 255f }; return 1f }
            return FrameStats(at(0.004f), at(0.5f), at(0.993f), if (g > 0) r.toFloat() / g else 1f, if (g > 0) b.toFloat() / g else 1f, grey.toFloat() / px.size)
        }
    }
}

/**
 * The colours and brightness of a video: a little more contrast, a truer white and no flicker, changing so slowly
 * that it can't be seen to. Everything is limited: a dark evening stays dark.
 */
object Look {
    class Set(val gain: Float, val red: Float, val blue: Float, val black: Float, val white: Float, val gamma: Float)

    /** [light]: Motion.light of each picture (0 where it isn't known). */
    fun plan(stats: List<FrameStats>, light: FloatArray, fps: Double, colours: Boolean): Array<Set> {
        val n = stats.size
        // Brightness jumps between pictures of the same thing: lamps that flicker, and the camera's exposure stepping
        val level = FloatArray(n); for (i in 1 until n) level[i] = level[i - 1] + light[i]
        val calm = SteadyPath.blur1(level, 0.45 * fps)
        val slow = 1.6 * fps
        val low = SteadyPath.blur1(FloatArray(n) { stats[it].low }, slow)
        val mid = SteadyPath.blur1(FloatArray(n) { stats[it].mid }, slow)
        val high = SteadyPath.blur1(FloatArray(n) { stats[it].high }, slow)
        // White from the nearly grey parts, over many seconds; pictures without such parts don't count
        fun tint(v: (FrameStats) -> Float): FloatArray {
            val w = SteadyPath.blur1(FloatArray(n) { trust(stats[it]) }, 4 * fps)
            val s = SteadyPath.blur1(FloatArray(n) { trust(stats[it]) * ln(v(stats[it]).coerceIn(0.5f, 2f)) }, 4 * fps)
            return FloatArray(n) { exp(-(s[it] / (w[it] + 0.05f) * 0.6f).coerceIn(-0.09f, 0.09f)) }
        }
        val red = tint { it.redGreen }; val blue = tint { it.blueGreen }
        return Array(n) { i ->
            val gain = exp((calm[i] - level[i]).coerceIn(-0.10f, 0.10f))
            if (!colours) return@Array Set(gain, 1f, 1f, 0f, 1f, 1f)
            val black = (low[i] * 0.8f).coerceIn(0f, 0.07f)
            val white = (high[i] * 1.02f).coerceIn(0.80f, 1f)
            val m = ((mid[i] - black) / (white - black)).coerceIn(0.02f, 0.98f)
            // Half way towards a middle brightness, and only for dark pictures
            val gamma = if (m < 0.40f) (1 + (ln(0.40f) / ln(m) - 1) * 0.5f).coerceIn(0.80f, 1f) else 1f
            // (the two together leave the overall brightness as it was)
            val k = 1f / (0.299f * red[i] + 0.587f + 0.114f * blue[i])
            Set(gain * k, red[i], blue[i], black, white, gamma)
        }
    }

    private fun trust(s: FrameStats) = if (s.greyPart < 0.03f || abs(ln(s.redGreen)) > 0.4f) 0f else s.greyPart.coerceAtMost(0.3f) / 0.3f
}
