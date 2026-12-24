package com.kotobalens

import com.kotobalens.video.AviFile
import com.kotobalens.video.AviTail
import com.kotobalens.video.AviWriter
import com.kotobalens.video.ClipFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/** The card explorer's reading of the clip's answers, and playing a video that is still coming in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipFilesTest {
    @Test fun pathsAreEncodedForTheClip() {
        assertEquals("%2Fvideo%2FV_1.avi", ClipFiles.encode("/video/V_1.avi"))
        assertEquals("%2Fa%20b%26c%25%C3%A9", ClipFiles.encode("/a b&c%é"))
        assertEquals("/x", ClipFiles.join("/", "x")); assertEquals("/a/x", ClipFiles.join("/a", "x"))
    }

    @Test fun foldersComeFirstThenTheNewestFiles() {
        val l = ClipFiles.parse("/video", """{"card":true,"free":5,"more":true,"files":[{"n":"V_1766500000.avi","b":5,"s":1,"f":30,"w":960,"h":540},
            {"n":"V_1766600000.avi","b":5,"s":1,"f":30,"w":960,"h":540},{"n":"sub","d":1},{"n":"x/../y","b":1},{"b":3},7]}""")
        assertEquals(listOf("sub", "V_1766600000.avi", "V_1766500000.avi"), l.entries.map { it.name })
        assertTrue(l.more); assertEquals(ClipFiles.State.OK, l.state)
        assertEquals("/video/V_1766600000.avi", l.entries[1].path)
        assertFalse(l.entries[0].canDelete); assertTrue(l.entries[1].canDelete)
    }

    @Test fun noCardBusyAndGoneAreToldApart() {
        assertEquals(ClipFiles.State.NO_CARD, ClipFiles.parse("/", """{"card":false,"files":[]}""").state)
        assertEquals(ClipFiles.State.BUSY, ClipFiles.parse("/", """{"card":true,"busy":true}""").state)
        assertEquals(ClipFiles.State.GONE, ClipFiles.parse("/", """{"card":true,"gone":true}""").state)
        assertEquals(0, ClipFiles.parse("/", """{"card":true}""").entries.size)
    }

    @Test fun waitingPhotosCannotBeDeletedAndUnsetClocksGiveNoTime() {
        val p = ClipFiles.parse("/kotoba", """{"card":true,"files":[{"n":"1766500000_00001234.jpg","b":9,"t":315532800},{"n":"0000000000_1.jpg","b":9,"t":315532800}]}""").entries
        assertTrue(p.all { it.isPhoto && !it.canDelete })
        assertEquals(1766500000000L, p[0].takenAt); assertEquals(0L, p[1].takenAt)
    }

    private fun video(frames: Int): File = File.createTempFile("kotoba", ".avi").also { f ->
        AviWriter(f, 960, 540).use { w -> repeat(frames) { w.addFrame(ByteArray(1001 + it) { i -> (i + it).toByte() }, 1001 + it, it * 40_000L) } }
    }

    @Test fun theFirstFrameIsFoundInTheStartOfAFile() {
        val b = video(3).readBytes()
        val (off, n) = ClipFiles.firstFrame(b.copyOf(4000))!!
        assertEquals(1032, off); assertEquals(1001, n)
        assertNull(ClipFiles.firstFrame(b.copyOf(1500)))          // the frame isn't all there
        assertNull(ClipFiles.firstFrame(ByteArray(4000)))
        for (n2 in 0..1100 step 7) ClipFiles.firstFrame(b.copyOf(n2))   // never throws
    }

    /** However the download is cut into pieces, the player ends up with the same frames as the converter's reader. */
    @Test fun aGrowingFileGivesTheSameFramesAsTheWholeOne() {
        val whole = video(40); val b = whole.readBytes(); val want = AviFile.open(whole)
        for (step in listOf(1, 777, 5000, b.size)) {
            val part = File.createTempFile("kotoba", ".part"); part.writeBytes(ByteArray(0))
            RandomAccessFile(part, "r").use { r ->
                val t = AviTail(r)
                RandomAccessFile(part, "rw").use { w ->
                    var at = if (step == 1) b.size - 3000 else 0
                    w.write(b, 0, at)
                    while (at < b.size) {
                        val n = minOf(step, b.size - at); w.write(b, at, n); at += n
                        t.extend()
                        assertTrue(t.slots.all { it.first + it.second <= at })
                    }
                }
                assertTrue(t.ended); assertEquals(want.slots, t.slots); assertEquals(want.fps, t.fps, 0.001)
            }
            part.delete()
        }
        whole.delete()
    }

    @Test fun soundAndPicturesAreBothRead() {
        val f = video(1); val b = f.readBytes()
        val at = 1024
        val sound = "01wb".toByteArray() + byteArrayOf(4, 0, 0, 0, 1, 2, 3, 4)
        f.writeBytes(b.copyOf(at) + sound + b.copyOfRange(at, b.size))
        RandomAccessFile(f, "r").use { r ->
            val t = AviTail(r); t.extend()
            assertEquals(listOf(1032L to 4), t.sound); assertEquals(1, t.slots.size); assertEquals(16000, t.soundRate)
            r.seek(t.sound[0].first); val x = ByteArray(4); r.readFully(x); assertArrayEquals(byteArrayOf(1, 2, 3, 4), x)
        }
    }

    @Test fun damagedFilesEndInsteadOfHanging() {
        val f = File.createTempFile("kotoba", ".avi")
        f.writeBytes(ByteArray(9000) { 7 })
        RandomAccessFile(f, "r").use { r -> try { AviTail(r).extend(); fail("accepted") } catch (_: IllegalArgumentException) {} }
        val b = video(5).readBytes(); b[1024 + 8 + 1001 + 1 + 7] = 0x7F      // the second chunk claims to be huge
        f.writeBytes(b)
        RandomAccessFile(f, "r").use { r -> val t = AviTail(r); assertTrue(t.extend()); assertTrue(t.ended); assertEquals(1, t.slots.size) }
    }
}
