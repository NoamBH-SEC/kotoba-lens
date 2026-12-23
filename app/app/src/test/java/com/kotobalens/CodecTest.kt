package com.kotobalens

import com.kotobalens.audio.Codec
import com.kotobalens.audio.Pcm
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecTest {
    @Test fun wavRoundTripKeepsRateAndSamples() {
        val p = Pcm(24000, ShortArray(1000) { (it * 31 - 15000).toShort() })
        val back = Codec.fromWav(Codec.toWav(p))!!
        assertEquals(24000, back.rate)
        assertArrayEquals(p.samples, back.samples)
    }

    @Test fun notAWavGivesNull() { assertNull(Codec.fromWav(ByteArray(100))) }

    @Test fun muLawIsClose() {
        for (v in listOf(0, 100, -100, 5000, -5000, 30000, -30000)) {
            val d = Codec.muLawDecode(Codec.muLawEncode(v.toShort())).toInt()
            assertTrue("$v came back as $d", kotlin.math.abs(d - v) <= maxOf(8, kotlin.math.abs(v) / 16))
        }
    }

    @Test fun resampleKeepsTheDuration() {
        val p = Pcm(24000, ShortArray(24000))
        val r = Codec.resample(p, 16000)
        assertEquals(16000, r.rate)
        assertEquals(16000, r.samples.size)
    }

    @Test fun stretchChangesTheLengthButNotThePitch() {
        val p = Pcm(24000, ShortArray(48000) { (8000 * kotlin.math.sin(2 * Math.PI * 180 * it / 24000)).toInt().toShort() })
        fun crossings(x: Pcm) = (1 until x.samples.size).count { x.samples[it - 1] < 0 && x.samples[it] >= 0 } / x.seconds
        for (speed in listOf(0.45f, 0.7f, 1.2f, 1.66f)) {
            val r = Codec.stretch(p, speed)
            assertEquals(2.0 / speed, r.seconds, 0.01)
            assertEquals("pitch at $speed", 180.0, crossings(r), 4.0)
            val mid = r.samples.copyOfRange(2400, r.samples.size - 4800)
            assertTrue("level at $speed", mid.max() in 7000..9000)
            for (i in 1 until mid.size) assertTrue("a click at $speed", kotlin.math.abs(mid[i] - mid[i - 1]) < 900)
        }
    }

    @Test fun stretchLeavesShortOrNormalSpeechAlone() {
        val p = Pcm(24000, ShortArray(24000) { it.toShort() })
        assertTrue(Codec.stretch(p, 1f) === p)
        val tiny = Pcm(24000, ShortArray(100))
        assertTrue(Codec.stretch(tiny, 0.5f) === tiny)
    }

    private fun wav(vararg chunks: Pair<String, ByteArray>, lens: Map<String, Int> = emptyMap()): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val bb = { n: Int -> java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(n).array() }
        val body = java.io.ByteArrayOutputStream()
        for ((id, data) in chunks) { body.write(id.toByteArray()); body.write(bb(lens[id] ?: data.size)); body.write(data) }
        out.write("RIFF".toByteArray()); out.write(bb(body.size() + 4)); out.write("WAVE".toByteArray()); out.write(body.toByteArray())
        return out.toByteArray().let { if (it.size < 44) it + ByteArray(44 - it.size) else it }
    }
    private fun fmt(format: Int = 1, channels: Int = 1, rate: Int = 16000, bits: Int = 16): ByteArray =
        java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(format.toShort()).putShort(channels.toShort()).putInt(rate).putInt(rate * 2)
            .putShort(2).putShort(bits.toShort()).array()

    @Test fun damagedWavHeadersGiveNullNotACrash() {
        val data = "data" to ByteArray(40)
        assertNull("no channels", Codec.fromWav(wav("fmt " to fmt(channels = 0), data)))
        assertNull("6 channels", Codec.fromWav(wav("fmt " to fmt(channels = 6), data)))
        assertNull("rate 0", Codec.fromWav(wav("fmt " to fmt(rate = 0), data)))
        assertNull("8-bit", Codec.fromWav(wav("fmt " to fmt(bits = 8), data)))
        assertNull("compressed", Codec.fromWav(wav("fmt " to fmt(format = 2), data)))
        assertNull("short fmt", Codec.fromWav(wav("fmt " to ByteArray(8), data)))
        assertNull("no fmt", Codec.fromWav(wav(data, "pad " to ByteArray(10))))
        // A chunk length that would move backwards or past the end must not loop or throw
        assertNull("negative length", Codec.fromWav(wav("junk" to ByteArray(4), "fmt " to fmt(), data, lens = mapOf("junk" to -12))))
    }

    @Test fun wavDataLongerThanTheFileIsReadToTheEnd() {
        val p = Codec.fromWav(wav("fmt " to fmt(), "data" to ByteArray(20), lens = mapOf("data" to Int.MAX_VALUE)))!!
        assertEquals(10, p.samples.size)
        assertEquals(16000, p.rate)
    }
}
