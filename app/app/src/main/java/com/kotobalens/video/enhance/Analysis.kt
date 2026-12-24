package com.kotobalens.video.enhance

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger

/**
 * The first look through a video: small copies of every picture, on several processor cores at once, to find how the
 * camera moved and what the light was like.
 */
object Analysis {
    /** [shrunk]: how many times smaller the copies were. */
    class Result(val motions: List<Motion>, val stats: List<FrameStats>, val shrunk: Float)

    /** @param frames where each picture's JPEG is in [file], and its size */
    fun run(file: File, frames: List<Pair<Long, Int>>, width: Int, cancelled: () -> Boolean, progress: (Float) -> Unit): Result {
        val n = frames.size
        var sample = 1
        while (width / (sample * 2) >= 320) sample *= 2
        val motions = arrayOfNulls<Motion>(n); val stats = arrayOfNulls<FrameStats>(n)
        val done = AtomicInteger(0); val next = AtomicInteger(0)
        val stop = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val workers = List((Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)) { k ->
            Thread({
                try {
                    RandomAccessFile(file, "r").use { raf ->
                        val eye = Eye(raf, frames, sample)
                        while (true) {
                            val from = next.getAndAdd(RUN)
                            if (from >= n) break
                            eye.start(from - 1)            // (each stretch begins with the picture before it)
                            for (i in from until minOf(from + RUN, n)) {
                                if (cancelled() || stop.get() != null) return@Thread
                                eye.look(i)
                                motions[i] = eye.motion; stats[i] = eye.stats
                                done.incrementAndGet()
                            }
                        }
                    }
                } catch (e: Throwable) { stop.compareAndSet(null, e) }
            }, "video-look-$k").apply { start() }
        }
        for (w in workers) while (w.isAlive) { w.join(200); progress(done.get().toFloat() / n) }
        if (cancelled()) throw InterruptedException()
        stop.get()?.let { throw it }
        // A damaged picture shows the last good one, so it gets that one's values
        var last = stats.firstOrNull { it != null } ?: throw IllegalStateException("No readable pictures")
        val s = stats.map { v -> (v ?: last).also { last = it } }
        return Result(motions.map { it ?: Motion.NONE }, s, sample.toFloat())
    }

    private const val RUN = 60

    private class Eye(private val raf: RandomAccessFile, private val frames: List<Pair<Long, Int>>, private val sample: Int) {
        private var jpeg = ByteArray(0)
        private var bmp: Bitmap? = null
        private var px = IntArray(0)
        private var cur: Pyramid? = null; private var prev: Pyramid? = null
        private var known = false                          // prev holds the picture before
        private var tracker: MotionTracker? = null
        var motion: Motion? = null; private set
        var stats: FrameStats? = null; private set

        fun start(i: Int) { known = false; if (i >= 0) look(i) }

        fun look(i: Int) {
            motion = null; stats = null
            val (off, len) = frames[i]
            if (jpeg.size < len) jpeg = ByteArray(len + len / 4)
            raf.seek(off); raf.readFully(jpeg, 0, len)
            fun opts(re: Bitmap?) = BitmapFactory.Options().apply { inSampleSize = sample; inMutable = true; inBitmap = re }
            val b = runCatching { BitmapFactory.decodeByteArray(jpeg, 0, len, opts(bmp)) }.getOrNull()
                ?: BitmapFactory.decodeByteArray(jpeg, 0, len, opts(null)) ?: return
            bmp = b
            val w = b.width; val h = b.height
            if (w < 64 || h < 48) return
            if (cur?.base?.let { it.w == w && it.h == h } != true) { cur = Pyramid(w, h); prev = Pyramid(w, h); tracker = MotionTracker(w, h); px = IntArray(w * h); known = false }
            b.getPixels(px, 0, w, 0, 0, w, h)
            val c = cur!!
            for (k in px.indices) { val v = px[k]; c.base.p[k] = (((v shr 16) and 255) * 77 + ((v shr 8) and 255) * 150 + (v and 255) * 29) / 256f }
            c.build()
            stats = FrameStats.of(px)
            if (known) motion = tracker!!.between(c, prev!!)
            cur = prev; prev = c; known = true
        }
    }
}
