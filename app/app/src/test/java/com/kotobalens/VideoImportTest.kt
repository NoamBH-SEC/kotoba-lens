package com.kotobalens

import com.kotobalens.video.AviFile
import com.kotobalens.video.AviWriter
import com.kotobalens.video.VideoImport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VideoImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun video(name: String, frames: Int): File = File(tmp.newFolder(), name).also { f ->
        AviWriter(f, 320, 240).use { w -> repeat(frames) { w.addFrame(ByteArray(100) { 1 }, 100, it * 33_000L) } }
    }

    @Test fun aBadFileLeavesTheVideoOfThatNameAlone() {
        val dir = tmp.newFolder("videos")
        val mine = VideoImport.add(dir, "REC_1.avi") { video("a.avi", 5).inputStream() }
        val before = mine.readBytes()
        assertThrows(VideoImport.NotAVideo::class.java) { VideoImport.add(dir, "REC_1.avi") { "not a video".byteInputStream() } }
        assertThrows(java.io.IOException::class.java) { VideoImport.add(dir, "REC_1.avi") { throw java.io.IOException("gone") } }
        assertArrayEquals(before, mine.readBytes())
        assertEquals("nothing else is left behind", listOf("REC_1.avi"), dir.list()!!.toList())
    }

    @Test fun aSecondVideoOfThatNameGetsItsOwn() {
        val dir = tmp.newFolder("videos")
        VideoImport.add(dir, "REC_1.avi") { video("a.avi", 5).inputStream() }
        val two = VideoImport.add(dir, "REC_1.avi") { video("b.avi", 9).inputStream() }
        assertEquals("REC_1 (2).avi", two.name)
        assertEquals(9, AviFile.open(two).slots.size)
        assertEquals("my_video.avi", VideoImport.add(dir, "my video") { video("c.avi", 3).inputStream() }.name)
    }
}
