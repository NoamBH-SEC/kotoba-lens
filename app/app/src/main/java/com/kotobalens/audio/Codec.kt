package com.kotobalens.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Mono 16-bit audio. */
class Pcm(val rate: Int, val samples: ShortArray) {
    val seconds: Double get() = samples.size.toDouble() / rate
}

/** Audio helpers. The µ-law code is the same as the clip's (helpers.h). */
object Codec {
    fun muLawEncode(pcm: Short): Byte {
        val bias = 0x84
        val clip = 32635
        var s = pcm.toInt()
        val sign = (s shr 8) and 0x80
        if (sign != 0) s = -s
        if (s > clip) s = clip
        s += bias
        var exponent = 7
        var mask = 0x4000
        while ((s and mask) == 0 && exponent > 0) { exponent--; mask = mask shr 1 }
        val mantissa = (s shr (exponent + 3)) and 0x0F
        return ((sign or (exponent shl 4) or mantissa).inv() and 0xFF).toByte()
    }

    fun muLawDecode(b: Byte): Short {
        val u = b.toInt().inv() and 0xFF
        val sign = u and 0x80
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        var s = ((mantissa shl 3) + 0x84) shl exponent
        s -= 0x84
        return (if (sign != 0) -s else s).toShort()
    }

    fun decodeMuLaw(data: ByteArray, rate: Int): Pcm = Pcm(rate, ShortArray(data.size) { muLawDecode(data[it]) })

    fun encodeMuLaw(p: Pcm): ByteArray = ByteArray(p.samples.size) { muLawEncode(p.samples[it]) }

    /** Simple linear resampling: good enough for speech. */
    fun resample(p: Pcm, rate: Int): Pcm {
        if (p.rate == rate || p.samples.isEmpty()) return p
        val n = (p.samples.size.toLong() * rate / p.rate).toInt()
        val out = ShortArray(n)
        val step = p.rate.toDouble() / rate
        for (i in 0 until n) {
            val x = i * step
            val a = x.toInt().coerceAtMost(p.samples.size - 1)
            val b = (a + 1).coerceAtMost(p.samples.size - 1)
            val f = x - a
            out[i] = (p.samples[a] * (1 - f) + p.samples[b] * f).toInt().toShort()
        }
        return Pcm(rate, out)
    }

    /**
     * The same speech faster (above 1) or slower (below 1), at the same pitch: short overlapping pieces are laid
     * closer together or further apart, each moved slightly to where its wave lines up with the one before.
     */
    fun stretch(p: Pcm, speed: Float): Pcm {
        val x = p.samples
        val win = p.rate * 30 / 1000 / 2 * 2            // 30 ms pieces, half overlapping
        val half = win / 2
        val seek = p.rate * 8 / 1000                    // up to 8 ms either way: a full wave of a low voice
        if (kotlin.math.abs(speed - 1f) < 0.02f || speed <= 0f || x.size < win * 3) return p
        val total = (x.size / speed).toInt()
        val out = FloatArray(total + win)
        val w = FloatArray(win) { 0.5f - 0.5f * kotlin.math.cos(2 * Math.PI.toFloat() * it / win) }
        for (i in 0 until half) out[i] = x[i] * (1 - w[i])     // (the first half piece has nothing before it)
        var from = 0
        var o = 0
        while (o < total) {
            val aim = (o * speed).toInt()
            if (o > 0) {
                // What would have come next, had the piece before gone on: find the most similar place near the aim
                val next = from + half
                var best = aim; var bestScore = Float.NEGATIVE_INFINITY
                for (c in maxOf(0, aim - seek)..minOf(x.size - half - 1, aim + seek)) {
                    var dot = 0f; var e = 1f
                    var i = 0
                    while (i < half) {
                        val a = if (next + i < x.size) x[next + i].toFloat() else 0f
                        val b = x[c + i].toFloat()
                        dot += a * b; e += b * b
                        i += 3
                    }
                    val score = dot / kotlin.math.sqrt(e)
                    if (score > bestScore) { bestScore = score; best = c }
                }
                from = best
            }
            for (i in 0 until win) if (from + i < x.size) out[o + i] += x[from + i] * w[i]
            o += half
        }
        return Pcm(p.rate, ShortArray(total) { out[it].toInt().coerceIn(-32768, 32767).toShort() })
    }

    fun silence(rate: Int, ms: Int): Pcm = Pcm(rate, ShortArray(rate * ms / 1000))

    fun concat(parts: List<Pcm>): Pcm {
        if (parts.isEmpty()) return Pcm(24000, ShortArray(0))
        val rate = parts[0].rate
        val same = parts.map { resample(it, rate) }
        val out = ShortArray(same.sumOf { it.samples.size })
        var o = 0
        for (p in same) { p.samples.copyInto(out, o); o += p.samples.size }
        return Pcm(rate, out)
    }

    fun toWav(p: Pcm): ByteArray {
        val dataLen = p.samples.size * 2
        val bb = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + dataLen); bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(p.rate); bb.putInt(p.rate * 2); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(dataLen)
        for (s in p.samples) bb.putShort(s)
        return bb.array()
    }

    /**
     * Reads a 16-bit PCM WAV (mono or stereo; stereo is mixed down). Returns null if it isn't one or its headers
     * don't add up: every chunk length is checked against the bytes really there, so a damaged or hostile file
     * can't loop, read out of bounds or divide by zero. A data chunk longer than the file (a recording cut short)
     * is read up to the end of the file.
     */
    fun fromWav(b: ByteArray): Pcm? {
        if (b.size < 44 || String(b, 0, 4, Charsets.US_ASCII) != "RIFF" || String(b, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12L
        var rate = 0; var channels = 0; var bits = 0
        while (pos + 8 <= b.size) {
            val p = pos.toInt()
            val id = String(b, p, 4, Charsets.US_ASCII)
            val len = bb.getInt(p + 4).toLong() and 0xFFFFFFFFL
            val body = p + 8
            if (id == "fmt ") {
                if (len < 16 || body + 16 > b.size) return null
                val format = bb.getShort(body).toInt() and 0xFFFF
                if (format != 1 && format != 0xFFFE) return null           // PCM, or PCM in the extensible header
                channels = bb.getShort(body + 2).toInt()
                rate = bb.getInt(body + 4)
                bits = bb.getShort(body + 14).toInt()
            } else if (id == "data") {
                if (bits != 16 || channels !in 1..2 || rate !in WAV_RATES) return null
                val end = minOf(b.size.toLong(), body + len).toInt()
                val frames = (end - body) / (2 * channels)
                val out = ShortArray(frames)
                for (i in 0 until frames) {
                    var sum = 0
                    for (c in 0 until channels) sum += bb.getShort(body + (i * channels + c) * 2)
                    out[i] = (sum / channels).toShort()
                }
                return Pcm(rate, out)
            }
            pos += 8 + len + (len and 1)
        }
        return null
    }

    /** Sample rates accepted from a WAV file (anything else is a damaged header). */
    val WAV_RATES = 4000..192000

    /** Raw little-endian 16-bit mono PCM. */
    fun fromRaw(b: ByteArray, rate: Int): Pcm {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return Pcm(rate, ShortArray(b.size / 2) { bb.getShort(it * 2) })
    }

    fun scale(p: Pcm, gain: Float): Pcm =
        Pcm(p.rate, ShortArray(p.samples.size) { (p.samples[it] * gain).toInt().coerceIn(-32768, 32767).toShort() })

    fun bytes(vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        parts.forEach { o.write(it) }
        return o.toByteArray()
    }
}
