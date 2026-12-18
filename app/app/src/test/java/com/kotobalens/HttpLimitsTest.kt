package com.kotobalens

import com.kotobalens.anki.WebPictures
import com.kotobalens.video.HttpLimits
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class HttpLimitsTest {
    private fun bytes(n: Int) = ByteArray(n) { it.toByte() }

    /** Hands out at most 3 bytes per read, like a slow socket. */
    private class Trickle(private val src: ByteArray) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos < src.size) src[pos++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= src.size) return -1
            val n = minOf(3, len, src.size - pos)
            System.arraycopy(src, pos, b, off, n); pos += n; return n
        }
    }

    @Test fun readBodyWithLengthReadsExactly() {
        val body = bytes(100)
        assertArrayEquals(body, HttpLimits.readBody(Trickle(body), 100, 1000))
    }

    @Test fun readBodyRejectsStatedLengthOverLimitBeforeReading() {
        var touched = false
        val s = object : InputStream() { override fun read(): Int { touched = true; return 0 } }
        assertThrowsTooBig { HttpLimits.readBody(s, 5_000_000_000L, 1000) }
        assertFalse(touched)
    }

    @Test fun readBodyFailsWhenStreamEndsEarly() {
        try { HttpLimits.readBody(ByteArrayInputStream(bytes(10)), 20, 1000); throw AssertionError("no error") }
        catch (e: IOException) { assertFalse(e is HttpLimits.TooBig) }
    }

    @Test fun readBodyWithoutLengthStopsAtLimit() {
        assertArrayEquals(bytes(1000), HttpLimits.readBody(Trickle(bytes(1000)), -1, 1000))
        assertThrowsTooBig { HttpLimits.readBody(ByteArrayInputStream(bytes(1001)), -1, 1000) }
    }

    @Test fun readBodyRejectsOtherNegativeLengths() {
        try { HttpLimits.readBody(ByteArrayInputStream(bytes(1)), -5, 10); throw AssertionError("no error") }
        catch (_: IOException) {}
    }

    @Test fun contentLengthParsing() {
        assertEquals(-1L, HttpLimits.parseContentLength(null))
        assertEquals(123L, HttpLimits.parseContentLength(" 123 "))
        assertNull(HttpLimits.parseContentLength("-1"))
        assertNull(HttpLimits.parseContentLength("12a"))
        assertNull(HttpLimits.parseContentLength(""))
        assertNull(HttpLimits.parseContentLength("9".repeat(19)))
    }

    @Test fun contentRangeParsing() {
        assertEquals(Triple(100L, 199L, 1000L), HttpLimits.parseContentRange("bytes 100-199/1000"))
        assertNull(HttpLimits.parseContentRange("bytes 200-100/1000"))
        assertNull(HttpLimits.parseContentRange("bytes 0-1000/1000"))
        assertNull(HttpLimits.parseContentRange("bytes 0-9/*"))
        assertNull(HttpLimits.parseContentRange("items 0-9/10"))
        assertNull(HttpLimits.parseContentRange(null))
    }

    @Test fun resumeAcceptsMatchingPartialAnswer() {
        assertEquals(500L to 1000L, HttpLimits.resumePlan(206, 500, 500, "bytes 500-999/1000", 10_000))
        assertEquals(500L to 1000L, HttpLimits.resumePlan(206, 500, -1, "bytes 500-999/1000", 10_000))
    }

    @Test fun resumeRejectsWrongStartShortRangeOrMismatchedLength() {
        for ((cl, cr) in listOf(500L to "bytes 400-999/1000", 400L to "bytes 500-899/1000", 499L to "bytes 500-999/1000")) {
            try { HttpLimits.resumePlan(206, 500, cl, cr, 10_000); throw AssertionError("accepted $cr") } catch (_: IOException) {}
        }
    }

    @Test fun fullAnswerRestartsFromZeroAndNeedsLength() {
        assertEquals(0L to 800L, HttpLimits.resumePlan(200, 500, 800, null, 10_000))
        try { HttpLimits.resumePlan(200, 0, -1, null, 10_000); throw AssertionError("no error") } catch (_: IOException) {}
        try { HttpLimits.resumePlan(200, 0, null, null, 10_000); throw AssertionError("no error") } catch (_: IOException) {}
        try { HttpLimits.resumePlan(404, 0, 10, null, 10_000); throw AssertionError("no error") } catch (_: IOException) {}
    }

    @Test fun resumeRejectsFilesOverLimit() {
        assertThrowsTooBig { HttpLimits.resumePlan(200, 0, 20_000, null, 10_000) }
        assertThrowsTooBig { HttpLimits.resumePlan(206, 10, 19_990, "bytes 10-19999/20000", 10_000) }
    }

    @Test fun magicChecks() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
        assertTrue(HttpLimits.looksLikeJpeg(jpeg))
        assertFalse(HttpLimits.looksLikeJpeg(jpeg, 3))
        assertFalse(HttpLimits.looksLikeJpeg("<html>".toByteArray()))
        assertTrue(HttpLimits.looksLikeAvi("RIFF\u0000\u0000\u0000\u0000AVI LIST".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(HttpLimits.looksLikeAvi("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(HttpLimits.looksLikeAvi(ByteArray(4)))
    }

    @Test fun webPictureAddressesAndBytes() {
        assertTrue(WebPictures.allowedPictureUrl("https://upload.wikimedia.org/wikipedia/commons/a/ab/X.jpg"))
        assertFalse(WebPictures.allowedPictureUrl("http://upload.wikimedia.org/x.jpg"))
        assertFalse(WebPictures.allowedPictureUrl("https://upload.wikimedia.org.evil.example/x.jpg"))
        assertFalse(WebPictures.allowedPictureUrl("https://192.168.4.1/photo.jpg"))
        assertFalse(WebPictures.allowedPictureUrl("file:///sdcard/x.jpg"))
        assertFalse(WebPictures.allowedPictureUrl("not a url"))
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
        assertTrue(WebPictures.isPictureBytes(png))
        assertFalse(WebPictures.isPictureBytes("<svg></svg>".toByteArray()))
    }

    private fun assertThrowsTooBig(block: () -> Unit) {
        try { block(); throw AssertionError("no error") } catch (_: HttpLimits.TooBig) {}
    }
}
