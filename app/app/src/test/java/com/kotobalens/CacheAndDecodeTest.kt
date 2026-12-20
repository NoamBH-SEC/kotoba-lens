package com.kotobalens

import com.kotobalens.data.CacheDir
import com.kotobalens.ui.Decode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CacheAndDecodeTest {
    @Test fun sampleSizeNeverGoesBelowTheTarget() {
        assertEquals(1, Decode.sampleSize(1600, 1200, 1600))
        assertEquals(2, Decode.sampleSize(4000, 3000, 1600))      // 2000 px decoded, then scaled to 1600
        assertEquals(8, Decode.sampleSize(4000, 3000, 320))       // 500 px
        assertEquals(1, Decode.sampleSize(0, 0, 320))
        assertEquals(1, Decode.sampleSize(-1, 100, 320))
        for (w in listOf(321, 1000, 4096, 12000)) {
            val s = Decode.sampleSize(w, w / 2, 320)
            assertTrue(w / s >= 320)
            assertTrue(w / (s * 2) < 320)
        }
    }

    private fun dir(): File = Files.createTempDirectory("kotoba").toFile()

    @Test fun pruneDropsTheLeastRecentlyUsedFirst() {
        val d = dir()
        try {
            val now = System.currentTimeMillis()
            val files = (0 until 5).map { i -> File(d, "f$i").apply { writeBytes(ByteArray(100)); setLastModified(now - (5 - i) * 10_000L) } }
            // 500 bytes, limit 300: the two oldest go
            assertEquals(2, CacheDir.prune(d, 300))
            assertFalse(files[0].exists()); assertFalse(files[1].exists())
            assertTrue(files[2].exists() && files[3].exists() && files[4].exists())
        } finally { d.deleteRecursively() }
    }

    @Test fun pruneNeverDeletesTheFileJustWritten() {
        val d = dir()
        try {
            val old = File(d, "old").apply { writeBytes(ByteArray(100)) }
            val keep = File(d, "new").apply { writeBytes(ByteArray(250)); setLastModified(System.currentTimeMillis() - 3_600_000) }
            CacheDir.prune(d, 300, keep = keep)
            assertTrue(keep.exists()); assertFalse(old.exists())
        } finally { d.deleteRecursively() }
    }

    @Test fun pruneRemovesStaleTempFiles() {
        val d = dir()
        try {
            val tmp = File(d, "x.wav.tmp").apply { writeBytes(ByteArray(10)); setLastModified(System.currentTimeMillis() - 120_000) }
            val fresh = File(d, "y.wav.tmp").apply { writeBytes(ByteArray(10)) }   // being written right now
            CacheDir.prune(d, 1_000_000)
            assertFalse(tmp.exists()); assertTrue(fresh.exists())
        } finally { d.deleteRecursively() }
    }
}
