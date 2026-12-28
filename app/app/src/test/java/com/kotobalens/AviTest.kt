package com.kotobalens

import com.kotobalens.video.AviFile
import com.kotobalens.video.AviWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.fail

/** Writes an AVI the way the live view does and reads it back the way the converter does. */
class AviTest {
    @Test fun writtenFramesReadBackWithGapsAsRepeats() {
        val f = File.createTempFile("kotoba", ".avi")
        try {
            val jpeg = ByteArray(1234) { it.toByte() }
            AviWriter(f, 960, 540).use { w ->
                var t = 0L
                repeat(60) { w.addFrame(jpeg, jpeg.size, t); t += 33_333 }   // 30 fps
                t += 500_000                                                    // half a second missing
                repeat(30) { w.addFrame(jpeg, jpeg.size, t); t += 33_333 }
            }
            val a = AviFile.open(f)
            assertEquals(960, a.width)
            assertEquals(540, a.height)
            assertEquals(90, a.realFrames)
            assertTrue("the gap should become repeat slots", a.slots.size > 90)
            for ((off, size) in a.slots) if (size > 0) assertTrue(off + size <= f.length())
        } finally { f.delete() }
    }

    @Test fun aLongRecordingStopsBeforeItsOffsetsOverflow() {
        val f = File.createTempFile("kotoba", ".avi")
        try {
            val jpeg = ByteArray(1000) { 1 }
            val w = AviWriter(f, 960, 540, maxBytes = 50_000)
            var n = 0
            while (!w.full && n < 1000) { w.addFrame(jpeg, jpeg.size, n * 33_333L); n++ }
            assertTrue("it stopped", n < 60)
            val had = w.frames
            w.addFrame(jpeg, jpeg.size, n * 33_333L)
            assertEquals("nothing is added to a full file", had, w.frames)
            w.close()
            assertEquals(had, AviFile.open(f).realFrames)
        } finally { f.delete() }
    }

    private fun le(vararg parts: Any): ByteArray {
        val bb = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
        for (x in parts) when (x) {
            is String -> bb.put(x.toByteArray(Charsets.ISO_8859_1))
            is Int -> bb.putInt(x)
            is ByteArray -> bb.put(x)
        }
        return bb.array().copyOf(bb.position())
    }
    private fun riff(body: ByteArray) = (le("RIFF", body.size + 4, "AVI ") + body).let { if (it.size < 64) it + ByteArray(64 - it.size) else it }
    private fun write(b: ByteArray) = File.createTempFile("kotoba", ".avi").apply { writeBytes(b) }

    private fun rejects(b: ByteArray) {
        val f = write(b)
        try { AviFile.open(f); fail("accepted a damaged file") }
        catch (_: IllegalArgumentException) {}
        catch (_: java.io.IOException) {}
        finally { f.delete() }
    }

    @Test fun deeplyNestedListsAreRejectedWithoutBlowingTheStack() {
        // 200,000 header lists inside each other (12 bytes each), then a real 'movi' list at the bottom
        val n = 200_000
        val tail = le("LIST", 4, "movi")
        val bb = ByteBuffer.allocate(12 * n + tail.size).order(ByteOrder.LITTLE_ENDIAN)
        for (k in 0 until n) {
            bb.put("LIST".toByteArray()); bb.putInt(12 * (n - k - 1) + tail.size + 4); bb.put("hdrl".toByteArray())
        }
        bb.put(tail)
        rejects(riff(bb.array()))
    }

    @Test fun headerFieldsOutsideTheirChunkAreNotRead() {
        // An 'avih' that claims 4 bytes, then a valid movi with one frame: no width is read from the next chunk
        val frame = ByteArray(10) { 1 }
        val b = riff(le("avih", 4, 0, "LIST", 4 + 8 + frame.size, "movi", "00dc", frame.size, frame))
        val f = write(b)
        try {
            val a = AviFile.open(f)
            assertEquals(0, a.width)
            assertEquals(1, a.realFrames)
        } finally { f.delete() }
    }

    @Test fun absurdPictureSizeIsRejected() {
        val avih = ByteArray(56).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(32, 100_000).putInt(36, 100_000) }
        rejects(riff(le("avih", 56, avih, "LIST", 4, "movi")))
    }

    @Test fun hugeChunksWithoutIndexBecomeRepeatSlotsNotHugeReads() {
        // A chunk claims 5 MB (over the per-chunk limit) and the file really is that long
        val big = 5_000_000
        val f = File.createTempFile("kotoba", ".avi")
        try {
            val hdr = le("RIFF", 0, "AVI ", "LIST", 4 + 8 + big, "movi", "00dc", big)
            java.io.RandomAccessFile(f, "rw").use { it.write(hdr); it.setLength(hdr.size + big.toLong()) }
            val a = AviFile.open(f)
            assertEquals(1, a.slots.size)
            assertEquals(0, a.slots[0].second)
        } finally { f.delete() }
    }

    @Test fun indexPointingOutsideTheFileGivesEmptySlots() {
        val frame = ByteArray(10) { 1 }
        val idx = le("00dc", 0x10, 0, frame.size, "00dc", 0x10, 0x7FFFFFF0, 100, "00dc", 0x10, 0, -5)
        val b = riff(le("LIST", 4 + 8 + frame.size, "movi", "00dc", frame.size, frame, "idx1", idx.size, idx))
        val f = write(b)
        try {
            val a = AviFile.open(f)
            assertEquals(listOf(10, 0, 0), a.slots.map { it.second })
        } finally { f.delete() }
    }
}
