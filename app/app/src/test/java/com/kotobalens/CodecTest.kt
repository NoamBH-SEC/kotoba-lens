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
