package com.kotobalens

import android.graphics.Rect
import com.kotobalens.privacy.BlurResult
import com.kotobalens.privacy.FaceBlur
import com.kotobalens.privacy.Pixelate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** With Blur faces on, a failure must never hand back the unblurred original (privacy/FaceBlur.kt). */
class FaceBlurTest {
    private class Img { var pixelated = 0; var released = 0 }

    private val original = byteArrayOf(1, 2, 3, 4)
    private val blurred = byteArrayOf(9, 9)

    private fun run(
        img: Img? = Img(),
        decodeThrows: Throwable? = null,
        faces: Int = 1,
        detectThrows: Exception? = null,
        encodeResult: ByteArray? = blurred,
    ): Pair<BlurResult, Img?> {
        val r = FaceBlur.blurWith(
            original,
            decode = { if (decodeThrows != null) throw decodeThrows; img },
            detect = { if (detectThrows != null) throw detectThrows; List(faces) { Rect() } },
            pixelate = { i, f -> i.pixelated += f.size },
            encode = { encodeResult },
            release = { it.released++ },
        )
        return r to img
    }

    private fun assertNotOriginal(r: BlurResult) {
        assertTrue("must be Failed, got $r", r is BlurResult.Failed)
    }

    @Test fun facesAreBlurred() {
        val (r, img) = run(faces = 1)
        assertTrue(r is BlurResult.Ok)
        assertArrayEquals(blurred, (r as BlurResult.Ok).jpeg)
        assertEquals(1, r.faces)
        assertEquals(1, img!!.pixelated)
        assertEquals(1, img.released)
    }

    @Test fun multipleFaces() {
        val (r, img) = run(faces = 3)
        assertEquals(3, (r as BlurResult.Ok).faces)
        assertEquals(3, img!!.pixelated)
        assertEquals(1, img.released)
    }

    @Test fun noFacesKeepsTheOriginal() {
        val (r, img) = run(faces = 0)
        assertArrayEquals(original, (r as BlurResult.Ok).jpeg)
        assertEquals(0, r.faces)
        assertEquals(0, img!!.pixelated)
        assertEquals(1, img.released)
    }

    @Test fun undecodablePhotoFails() {
        val (r, _) = run(img = null)
        assertNotOriginal(r)
        assertNotOriginal(run(decodeThrows = IllegalArgumentException("bad")).first)
        assertNotOriginal(run(decodeThrows = OutOfMemoryError()).first)
    }

    @Test fun detectorFailureFailsAndReleases() {
        val (r, img) = run(detectThrows = java.util.concurrent.ExecutionException(RuntimeException("ml kit")))
        assertNotOriginal(r)
        assertEquals(0, img!!.pixelated)
        assertEquals(1, img.released)
    }

    @Test fun encodeFailureFailsAndReleases() {
        val (r, img) = run(encodeResult = null)
        assertNotOriginal(r)
        assertEquals(1, img!!.released)
    }

    @Test fun pixelateAveragesBlocks() {
        // 2x2 blocks over a 4x2 image: left block black/white average, right block uniform
        val px = intArrayOf(
            0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF102030.toInt(), 0xFF102030.toInt(),
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF102030.toInt(), 0xFF102030.toInt())
        Pixelate.blocks(px, 4, 2, 1)   // 1 block across the shorter side (2) -> 2x2 blocks
        val grey = 0xFF7F7F7F.toInt()
        assertArrayEquals(intArrayOf(grey, grey, 0xFF102030.toInt(), 0xFF102030.toInt(),
            grey, grey, 0xFF102030.toInt(), 0xFF102030.toInt()), px)
    }

    @Test fun pixelateRemovesDetail() {
        val w = 60; val h = 60
        val px = IntArray(w * h) { if ((it / w + it % w) % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        Pixelate.blocks(px, w, h, Pixelate.BLOCKS)
        assertTrue("at most 36 distinct blocks", px.toSet().size <= 2)   // a checkerboard averages to greys
        // every 10x10 block is one colour
        for (y in 0 until h) for (x in 0 until w) assertEquals(px[(y / 10 * 10) * w + x / 10 * 10], px[y * w + x])
    }

    @Test fun paddedBoxIsClippedAndTinyBoxesSkipped() {
        assertArrayEquals(intArrayOf(0, 0, 125, 125), Pixelate.padded(0, 0, 100, 100, 640, 480))
        assertArrayEquals(intArrayOf(575, 375, 640, 480), Pixelate.padded(600, 400, 700, 500, 640, 480))
        assertNull(Pixelate.padded(10, 10, 12, 12, 640, 480))
    }
}
