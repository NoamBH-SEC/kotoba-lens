package com.kotobalens

import com.kotobalens.data.PhotoCompressor
import com.kotobalens.data.Store
import com.kotobalens.video.VideoJobs
import com.kotobalens.video.badge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class VideoListsTest {
    private val ctx = RuntimeEnvironment.getApplication()

    @Test fun theOldestDownloadsAreForgottenFirst() {
        val s = Settings.get(ctx)
        for (i in 1..510) s.addVideoDownloaded("REC_$i.avi")
        s.addVideoDownloaded("REC_20.avi")               // downloaded again: now the newest
        val l = s.videoDownloaded
        assertEquals(500, l.size)
        assertFalse("REC_10.avi" in l); assertTrue("REC_12.avi" in l)
        assertEquals("REC_20.avi", l.last())
    }

    @Test fun finishedVideosFromTwoThreadsAreAllKept() {
        val made = (1..40).map { VideoJobs.Made("v$it", "content://$it", it.toLong(), 1.0, 30.0, false) }
        made.chunked(10).map { part -> Thread { part.forEach { VideoJobs.remember(ctx, it) } }.apply { start() } }.forEach { it.join() }
        assertEquals(made.map { it.name }.toSet(), VideoJobs.made(ctx).map { it.name }.toSet())
        VideoJobs.forget(ctx, made[0])
        assertEquals(39, VideoJobs.made(ctx).size)
    }

    @Test fun aFailureSaysWhatFailed() {
        val job = VideoJobs.Job.Convert(File("x.avi"), 0, 0)
        assertEquals("Didn't download", badge(VideoJobs.Row(1, job, VideoJobs.State.FAILED)))
        assertEquals("Couldn't make the video", badge(VideoJobs.Row(1, job, VideoJobs.State.FAILED, making = true)))
    }

    /** A photo deleted while it was being compressed stays deleted. */
    @Test fun compressingDoesNotBringAPhotoBack() {
        val store = Store(ctx)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(5000) { 1 } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val gone = File(store.photos, "1000.jpg").apply { writeBytes(jpeg) }; val stays = File(store.photos, "2000.jpg").apply { writeBytes(jpeg) }
        val r = PhotoCompressor.compressOld(listOf(gone, stays), 1, PhotoCompressor.level("gentle"), { f, b ->
            if (f == gone) store.deletePhotos(listOf(gone))
            store.replacePhoto(f, b)
        }) { _, _ -> }
        assertFalse(gone.exists()); assertTrue(PhotoCompressor.isCompressed(stays)); assertEquals(1, r.done)
        assertEquals(listOf("2000.jpg"), store.photos.list()!!.toList())
        stays.delete()
    }
}
