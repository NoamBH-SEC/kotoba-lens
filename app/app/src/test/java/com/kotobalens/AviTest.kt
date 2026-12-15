package com.kotobalens

import com.kotobalens.video.AviFile
import com.kotobalens.video.AviWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
}
