package com.kotobalens

import com.kotobalens.video.AviFile
import com.kotobalens.video.AviPlayer
import com.kotobalens.video.AviWriter
import com.kotobalens.video.ClipSource
import com.kotobalens.video.ClipVideos
import com.kotobalens.video.FastFiles
import com.kotobalens.video.VideoJobs
import com.kotobalens.video.VideoService
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Downloading in parts, watching without downloading, and the queue, against a stand-in for the clip's fast file server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FastFilesTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var srv: java.net.ServerSocket
    private var file = ByteArray(0)
    private val asked = AtomicInteger(0)
    @Volatile private var breakEvery = 0         // every n-th answer stops half way
    @Volatile private var maxAtOnce = 0
    private val now = AtomicInteger(0)

    @Before fun start() {
        srv = java.net.ServerSocket(0)
        Thread { runCatching { while (true) { val so = srv.accept(); Thread { so.use { runCatching { answer(it) } } }.apply { isDaemon = true }.start() } } }.apply { isDaemon = true }.start()
        FastFiles.port = srv.localPort
        AppState.clipFirmware.value = "2.0.152"; AppState.clipWifi.value = "ready"; AppState.clipIp.value = "127.0.0.1"; AppState.clipPageKey.value = "k"
    }
    @After fun stop() {
        srv.close(); FastFiles.port = 83
        AppState.clipWifi.value = "off"; AppState.clipIp.value = ""; AppState.clipPageKey.value = ""
        VideoJobs.cancelAll(); VideoJobs.rows.value.forEach { VideoJobs.cancel(it.id) }; VideoJobs.rows.value = emptyList(); VideoJobs.lastMessage.value = ""
    }

    private fun answer(so: java.net.Socket) {
        val lines = so.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }
        val n = asked.incrementAndGet()
        val out = so.getOutputStream()
        val body: ByteArray
        if ("/file?" in lines[0]) {
            val (a, b) = Regex("bytes=(\\d+)-(\\d+)").find(lines.first { it.startsWith("Range") })!!.destructured
            body = file.copyOfRange(a.toInt(), b.toInt() + 1)
            out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${body.size}\r\nContent-Range: bytes $a-$b/${file.size}\r\n\r\n".toByteArray())
        } else {
            // A piece of a recording, as the clip sends it: the header, the pictures asked for, and an empty index
            fun arg(k: String) = Regex("[?&]$k=(\\d+)").find(lines[0])!!.groupValues[1].toInt()
            val tmp = File.createTempFile("srv", ".avi").apply { writeBytes(file) }
            val avi = AviFile.open(tmp); tmp.delete()
            val o = java.io.ByteArrayOutputStream(); o.write(file, 0, 1024)
            for ((k, s) in avi.slots.drop(arg("s")).take(arg("c")).withIndex()) {
                val len = if (k % arg("n") == 0) s.second else 0
                o.write("00dc".toByteArray()); o.write(byteArrayOf(len.toByte(), (len shr 8).toByte(), (len shr 16).toByte(), 0))
                o.write(file, s.first.toInt(), len); if (len and 1 == 1) o.write(0)
            }
            o.write("idx1".toByteArray()); o.write(ByteArray(4))
            body = o.toByteArray()
            out.write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
        }
        val c = now.incrementAndGet(); synchronized(this) { maxAtOnce = maxOf(maxAtOnce, c) }
        try {
            if (breakEvery > 0 && n % breakEvery == 0) { out.write(body, 0, body.size / 2); return }
            Thread.sleep(20); out.write(body); out.flush()
        } finally { now.decrementAndGet() }
    }

    private fun video(frames: Int, size: Int): ByteArray = File.createTempFile("kotoba", ".avi").let { f ->
        AviWriter(f, 960, 540).use { w -> repeat(frames) { w.addFrame(ByteArray(size + it) { i -> (i * 7 + it).toByte() }, size + it, it * 40_000L) } }
        f.readBytes().also { f.delete() }
    }
    private fun dest() = File.createTempFile("kotoba", ".out").also { it.delete() }

    @Test fun aFileComesOverInPartsAtTheSameTime() {
        file = video(150, 120_000)
        val d = dest(); var top = 0L
        FastFiles.download(ctx, "/video/V_1.avi", file.size.toLong(), d, { false }, true) { got, total -> assertTrue(got <= total); top = got }
        assertArrayEquals(file, d.readBytes()); assertEquals(file.size.toLong(), top)
        assertTrue(maxAtOnce > 1); assertEquals((file.size + FastFiles.UNIT - 1) / FastFiles.UNIT, asked.get())
        assertFalse(File(d.path + ".parts").exists() || File(d.path + ".have").exists())
    }

    @Test fun brokenConnectionsAndStoppingLoseNothing() {
        file = video(150, 120_000); breakEvery = 3
        val d = dest(); var got = 0L
        try { FastFiles.download(ctx, "/v", file.size.toLong(), d, { got > 9_000_000 }, true) { g, _ -> got = g }; fail("wasn't stopped") } catch (_: IOException) {}
        assertFalse(d.exists())
        var first = -1L
        FastFiles.download(ctx, "/v", file.size.toLong(), d, { false }, true) { g, _ -> if (first < 0) first = g }
        assertTrue("went on from $first", first >= FastFiles.UNIT)
        assertArrayEquals(file, d.readBytes())
    }

    @Test fun aChangedOrDamagedFileIsRefused() {
        file = ByteArray(5000) { 1 }
        for ((size, why) in listOf(4000L to "changed", 5000L to "damaged", 0L to "empty"))
            try { FastFiles.download(ctx, "/v", size, dest(), { false }, true) { _, _ -> }; fail("accepted") } catch (e: IOException) { assertTrue("${e.message}", why in e.message!!) }
        FastFiles.download(ctx, "/v", 5000, dest(), { false }, false) { _, _ -> }       // (other files needn't be videos)
    }

    @Test fun aVideoIsWatchedInPieces() {
        file = video(200, 3000)
        val s = ClipSource(ctx, "/video/V_1.avi", file.size.toLong(), 8.0, 25.0)
        try {
            val end = System.currentTimeMillis() + 10_000
            while (!s.open()) { assertTrue(System.currentTimeMillis() < end); Thread.sleep(20) }
            assertEquals(200, s.slots); assertEquals(25.0, s.fps, 0.01)
            fun see(slot: Int) {
                s.poll(slot)
                while (true) {
                    assertTrue(System.currentTimeMillis() < end)
                    val (b, n) = s.picture(slot, ByteArray(10))
                    if (n < 0) { Thread.sleep(20); continue }
                    assertEquals(3000 + slot, n); assertEquals(slot.toByte(), b[0]); return
                }
            }
            for (i in listOf(0, 1, 31, 32, 63, 190, 199, 3)) see(i)
            while (s.hereUntil(3) < 200) { s.poll(3); assertTrue(System.currentTimeMillis() < end); Thread.sleep(20) }
            assertTrue(s.sound(0, ByteArray(100)) == 100)                      // (no sound in it: silence, so it keeps time)
            assertEquals(-1, s.sound(16000L * 8, ByteArray(100)))
        } finally { s.close() }
        assertEquals(0, FastFiles.watching.get())
    }

    /** A video opened and paused during a download used to leave the last parts waiting for ever. */
    @Test(timeout = 60_000) fun aDownloadFinishesWithThatVideoOpen() {
        file = video(150, 120_000)
        val d = dest(); var src: ClipSource? = null
        val p = java.util.concurrent.atomic.AtomicReference<AviPlayer>()
        try {
            FastFiles.download(ctx, "/video/V_1.avi", file.size.toLong(), d, { false }, true) { got, _ ->
                if (got > 1_000_000 && src == null) { src = ClipSource(ctx, "/video/V_1.avi", file.size.toLong(), 6.0, 25.0); p.set(AviPlayer(src!!).apply { from(0.0, false); start() }) }
            }
        } finally { p.get()?.close() }
        assertArrayEquals(file, d.readBytes()); assertEquals(0, FastFiles.downloads.get())
    }

    /** The parts given back by one that makes way are fetched by another, from where they were left. */
    @Test(timeout = 60_000) fun aDownloadMakesWayAndStillFinishes() {
        file = video(150, 120_000)
        val d = dest(); var on = false
        try {
            FastFiles.download(ctx, "/v", file.size.toLong(), d, { false }, true) { got, _ -> if (got > 1_000_000 && !on) { on = true; FastFiles.watching.incrementAndGet() } }
        } finally { if (on) FastFiles.watching.decrementAndGet() }
        assertArrayEquals(file, d.readBytes())
    }

    @Test fun aRecordingIsOnlySaidToHaveStartedWhenItHas() {
        fun say(start: Boolean, was: Boolean, said: Int?, now: Boolean) = com.kotobalens.features.Pipeline.videoReply(start, was, said, now)
        assertEquals("Started recording video", say(true, false, 1, true)); assertEquals("Started recording video", say(true, false, null, true))
        for (bad in listOf(2, 3, 4, null)) assertFalse("$bad", say(true, false, bad, false).startsWith("Started"))
        assertEquals("Stopped recording video", say(false, true, 0, false)); assertEquals("Stopped recording video", say(false, true, null, false))
        assertFalse(say(false, true, null, true).startsWith("Stopped")); assertEquals("No video was being recorded", say(false, false, null, false))
    }

    @Test fun aRecordingCutShortIsNoticed() {
        file = video(5, 3000); for (i in 0 until 4) { file[32 + 16 + i] = 0; file[88 + 20 + 32 + i] = 0 }     // the header never got its length
        val p = AviPlayer(ClipSource(ctx, "/v", file.size.toLong(), 1.0, 25.0)); p.start()
        val end = System.currentTimeMillis() + 5000
        while (!p.cutShort.value && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue(p.cutShort.value); p.close()
    }

    // ---- The queue
    private fun item(n: Int) = ClipVideos.Item("V_176650000$n.avi", 1000, 1.0, 25.0, 960, 540, false)

    @Test fun theQueueTakesTurnsAndSaysWhereItIs() {
        VideoJobs.add(ctx, VideoJobs.Job.Download(item(1)), VideoJobs.Job.FromClip(item(2), 0), VideoJobs.Job.Download(item(3)), VideoJobs.Job.Download(item(1)))
        assertEquals(3, VideoJobs.rows.value.size)                             // the same one isn't added twice
        assertTrue(VideoJobs.needsClip())
        val a = VideoJobs.take(true)!!
        assertNull(VideoJobs.take(false))                                      // nothing to make yet
        assertEquals("Downloading: 1 of 3", VideoService.headline(VideoJobs.rows.value))
        VideoJobs.done(a, "ok")
        assertEquals("Getting ready: 2 of 3", VideoService.headline(VideoJobs.rows.value))
        val b = VideoJobs.take(true)!!; VideoJobs.ready(b)
        assertEquals(b.id, VideoJobs.take(false)!!.id)                         // made while the next one downloads
        val c = VideoJobs.take(true)!!
        VideoJobs.failed(c, "No Wi-Fi")
        assertEquals(VideoJobs.State.FAILED, VideoJobs.rowFor(VideoJobs.rows.value, item(3).name)!!.state)
        assertFalse(VideoJobs.needsClip())
        VideoJobs.retry(ctx, c.id)
        assertEquals(listOf(VideoJobs.State.MAKING, VideoJobs.State.WAITING), VideoJobs.rows.value.map { it.state })
        VideoJobs.cancel(VideoJobs.rows.value[1].id); assertEquals(1, VideoJobs.rows.value.size)     // waiting: gone at once
        VideoJobs.cancel(b.id); assertTrue(b.cancelled); assertEquals(1, VideoJobs.rows.value.size)   // running: when it has stopped
        VideoJobs.add(ctx, VideoJobs.Job.FromClip(item(2), 0)); assertEquals(2, VideoJobs.rows.value.size)  // can be added again meanwhile
        VideoJobs.failed(b, "x"); assertEquals(1, VideoJobs.rows.value.size); assertNotNull(VideoJobs.take(true))
    }

    @Test fun progressIsToldInWords() {
        var t = 1000L; val m = VideoService.Meter { t }
        assertEquals("0 of 50 MB", m.line(0, 50_000_000))
        t += 100; assertNull(m.line(100_000, 50_000_000))
        t += 1900; assertEquals("4 of 50 MB, 2.0 MB/s, 24 s left", m.line(4_000_000, 50_000_000))
        for (i in 1..6) { t += 1000; m.line(4_000_000, 50_000_000) }
        assertEquals("4 of 50 MB, waiting for the clip", run { t += 1000; m.line(4_000_000, 50_000_000) })
        t += 1000; assertEquals("4 of 50 MB, 60 KB/s", m.line(4_300_000, 50_000_000)!!.substringBeforeLast(","))
        t += 10; assertEquals("50 of 50 MB", m.line(50_000_000, 50_000_000)!!.substringBefore(","))
    }
}
