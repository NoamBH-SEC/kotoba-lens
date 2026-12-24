package com.kotobalens.video.enhance

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Makes the sound of a video clearer: takes out rumble and steady noise (wind, a fan, the camera's hiss) and brings
 * quiet speech up to an even level without ever distorting. Sound goes in piece by piece and comes out [DELAY]
 * samples later. Mono, 16-bit, 16 kHz.
 */
class VoiceCleaner(rate: Int = 16000) {
    // High-pass at 90 Hz, 2nd order: the clip's case and steps
    private val hp = run {
        val w = 2 * PI * 90 / rate; val al = sin(w) / (2 * 0.7071); val c = cos(w); val a0 = 1 + al
        doubleArrayOf((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
    }
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    private val window = FloatArray(N) { sin(PI * (it + 0.5) / N).toFloat() }      // (used twice: adds up to 1 with half overlap)
    private val hist = FloatArray(N); private var fill = N / 2
    private val over = FloatArray(N)
    private val re = FloatArray(N); private val im = FloatArray(N)
    private val fft = Fft(N)

    private val bins = N / 2 + 1
    private val smooth = FloatArray(bins); private val floor = FloatArray(bins); private val lowest = FloatArray(bins)
    private val before = FloatArray(bins) { 1f }; private val clean = FloatArray(bins)
    private var frames = 0

    private var env = 0f                  // loudness of the speech lately
    private var gain = 1f
    private val out = ShortQueue()

    /** Adds [n] samples and returns what is ready (as many as came in, after the first [DELAY]). */
    fun add(pcm: ShortArray, n: Int): ShortArray {
        for (i in 0 until n) {
            val x = pcm[i].toDouble()
            val y = hp[0] * x + hp[1] * x1 + hp[2] * x2 - hp[3] * y1 - hp[4] * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            hist[fill++] = (y / 32768).toFloat()
            if (fill == N) { frame(); System.arraycopy(hist, N / 2, hist, 0, N / 2); fill = N / 2 }
        }
        return out.take()
    }

    /** The last samples: silence is pushed through so nothing is missing. */
    fun finish(): ShortArray = add(ShortArray(DELAY), DELAY)

    private fun frame() {
        for (i in 0 until N) { re[i] = hist[i] * window[i]; im[i] = 0f }
        fft.run(re, im, false)
        frames++
        // The steady part of every frequency: the lowest it has been lately, a little raised
        val learn = min(1f, 2f / frames + 0.12f)
        var signal = 0f; var noise = 0f
        for (k in 0 until bins) {
            val p = re[k] * re[k] + im[k] * im[k] + 1e-10f
            smooth[k] = if (frames == 1) p else smooth[k] + learn * (p - smooth[k])
            if (frames == 1) { lowest[k] = p; floor[k] = p }
            if (smooth[k] < lowest[k]) lowest[k] = smooth[k] else lowest[k] *= 1.006f         // (about 1.6 dB a second up)
            floor[k] += 0.1f * (lowest[k] * 2.2f - floor[k])
            val post = p / floor[k]
            // How far above the noise it is, steadied over time so what's left doesn't warble
            val prior = 0.94f * clean[k] / floor[k] + 0.06f * max(post - 1, 0f)
            var g = prior / (1 + prior)
            g = max(g, MIN_GAIN)
            clean[k] = g * g * p
            before[k] = g
            if (k in SPEECH) { signal += p; noise += floor[k] }
        }
        // Neighbouring frequencies move together
        for (k in 1 until bins - 1) { val g = 0.25f * before[k - 1] + 0.5f * before[k] + 0.25f * before[k + 1]; re[k] *= g; im[k] *= g; re[N - k] = re[k]; im[N - k] = -im[k] }
        re[0] *= before[0]; re[N / 2] *= before[bins - 1]; im[0] = 0f; im[N / 2] = 0f
        fft.run(re, im, true)

        // Levelling: only speech decides, silence is never pumped up
        var e = 0f
        for (i in 0 until N) e += re[i] * re[i]
        val rms = sqrt(e / N) * 1.4142f
        val speaking = signal > 6 * noise && rms > 0.0015f
        if (speaking) env += (if (rms > env) 0.25f else 0.02f) * (rms - env)
        val want = if (env > 0.0005f) (TARGET / env).coerceIn(0.5f, MAX_GAIN) else 1f
        val from = gain
        gain += (if (want < gain) 0.2f else 0.012f) * (want - gain)
        for (i in 0 until N) over[i] += re[i] * window[i]
        for (i in 0 until N / 2) {
            val v = over[i] * (from + (gain - from) * i / (N / 2))
            out.add((soft(v) * 32767).toInt().coerceIn(-32768, 32767).toShort())
        }
        System.arraycopy(over, N / 2, over, 0, N / 2)
        over.fill(0f, N / 2, N)
    }

    /** Loud peaks bend over instead of being cut off. */
    private fun soft(v: Float): Float {
        val a = abs(v)
        if (a <= 0.7f) return v
        val b = 0.7f + 0.28f * (1 - exp(-(a - 0.7f) / 0.28f))
        return if (v < 0) -b else b
    }

    private class ShortQueue {
        private var b = ShortArray(4096); private var n = 0
        fun add(s: Short) { if (n == b.size) b = b.copyOf(n * 2); b[n++] = s }
        fun take(): ShortArray = b.copyOf(n).also { n = 0 }
    }

    /** A plain radix-2 FFT. */
    private class Fft(private val n: Int) {
        private val c = FloatArray(n / 2) { cos(-2 * PI * it / n).toFloat() }
        private val s = FloatArray(n / 2) { sin(-2 * PI * it / n).toFloat() }
        fun run(re: FloatArray, im: FloatArray, back: Boolean) {
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val step = n / len; val half = len / 2
                var i = 0
                while (i < n) {
                    for (k in 0 until half) {
                        val wr = c[k * step]; val wi = if (back) -s[k * step] else s[k * step]
                        val a = i + k; val b = a + half
                        val xr = re[b] * wr - im[b] * wi; val xi = re[b] * wi + im[b] * wr
                        re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi
                    }
                    i += len
                }
                len = len shl 1
            }
            if (back) for (i in 0 until n) { re[i] /= n; im[i] /= n }
        }
    }

    companion object {
        private const val N = 512                       // 32 ms
        const val DELAY = N / 2
        private val SPEECH = 8..110                     // 250 to 3400 Hz
        private val MIN_GAIN = 10f.pow(-14f / 20)       // noise is turned down by at most 14 dB: some stays, or it sounds hollow
        private const val TARGET = 0.10f                // speech at about -20 dB
        private const val MAX_GAIN = 8f
    }
}
