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
}
