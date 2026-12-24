package com.kotobalens.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import com.kotobalens.AppState
import com.kotobalens.video.enhance.Analysis
import com.kotobalens.video.enhance.GlEnhancer
import com.kotobalens.video.enhance.Plan
import com.kotobalens.video.enhance.VoiceCleaner
import com.kotobalens.video.enhance.Wish

/**
 * Turns a clip video (AVI: 960x540 JPEG frames + sound) into a 1280x720 H.264 MP4 the phone and any
 * computer can play. Each frame is scaled up on the GPU (GlUpscaler). With smoothing on, it also makes
 * new frames in between with AI (FrameGen) so the video plays at 60 frames a second.
 *
 * Smoothing is careful about what it can't do well: across a cut or a very fast head turn the two
 * frames have little in common, and made-up frames there would smear, so it shows the nearest real
 * frame instead.
 *
 * Before that, the pictures are made better if asked ([Wish]): a first look through the video finds how the camera
 * moved (Analysis), and then each picture is cleaned, steadied and sharpened (GlEnhancer). Should any of that fail on
 * a phone, the video is made the plain way instead.
 */
class VideoConverter(private val frameGen: FrameGen?, private val wish: Wish = Wish(0, false, false, false)) {
    class Result(val seconds: Double, val framesIn: Int, val framesOut: Int, val madeUp: Int, val outFps: Double, val height: Int,
                 val improved: Boolean)

    @Volatile var cancelled = false

    /**
     * @param smoothFps 0 = keep the clip's own frame rate, or e.g. 60 (needs frameGen)
     * @param progress fraction done 0..1 and a short status
     */
    fun convert(input: File, output: File, smoothFps: Int, progress: (Float, String) -> Unit): Result {
        val avi = AviFile.open(input)
        require(avi.realFrames > 1) { "This video has no frames" }
        // 720p for the fast and 720p modes (the 960x540 is scaled up), 1080p for 1080p, 960x720 for 4:3
        val outH = if (avi.height >= 1000) 1080 else 720
        val outW = (((if (avi.height > 0) avi.width.toDouble() / avi.height else 16.0 / 9) * outH / 16).roundToInt() * 16)
            .coerceIn(16, 1920)
        val smooth = smoothFps > 0 && frameGen != null
        val outFps = if (smooth) smoothFps.toDouble() else avi.fps
        val hasSound = avi.sound.isNotEmpty()
        // The real frames and when each one was taken
        val real = avi.slots.withIndex().filter { it.value.second > 0 }
            .map { Triple(it.index / avi.fps, it.value.first, it.value.second) }
        // The first look through the video
        val t0 = System.currentTimeMillis()
        var shrunk = 1f
        val plan = if (!wish.picture) null else try {
            val a = Analysis.run(input, real.map { it.second to it.third }, avi.width, { cancelled }) { f -> progress(f * LOOK, "Finding the movement: ${(f * 100).toInt()}%") }
            shrunk = a.shrunk
            val readout = AppState.clipCamera.value.let { if (it.isEmpty() || it == "OV3660") Plan.readout(avi.width, avi.height, avi.fps) else 0.0 }
            Plan(DoubleArray(real.size) { real[it].first }, a.motions, a.stats, avi.width.toFloat() / avi.height.coerceAtLeast(1), wish, readout).also {
                AppState.log("Video: looked at ${real.size} frames in ${(System.currentTimeMillis() - t0) / 1000.0} s, " +
                    "${a.motions.count { m -> m.ok }} follow the one before, grain ${"%.1f".format(it.noise(real.size / 2.0, shrunk) * 255)}")
            }
        } catch (e: InterruptedException) { throw e } catch (e: Throwable) { AppState.log("Video: the improvements don't work here ($e); made without them"); null }
        val head = if (plan != null) LOOK else 0f
        val info = MediaCodec.BufferInfo()
        var framesOut = 0
        var madeUp = 0
        // Everything is created inside the try, so whatever was made is released however this ends
        // (an error, a codec that won't start, or Cancel). A cancelled or failed run deletes its output.
        var raf: RandomAccessFile? = null
        var venc: MediaCodec? = null
        var encSurface: android.view.Surface? = null
        var aenc: MediaCodec? = null
        var mux: Muxer? = null
        var egl: EglCore? = null
        var eglSurface: android.opengl.EGLSurface? = null
        var gl: GlUpscaler? = null
        var better: GlEnhancer? = null
        var ok = false
        try {
            raf = RandomAccessFile(input, "r")
            // ---- Video encoder, drawn into by OpenGL
            val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (outW * outH * outFps * 0.22).toInt().coerceIn(4_000_000, 20_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, outFps.roundToInt().coerceAtLeast(1))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            venc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            venc.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encSurface = venc.createInputSurface()
            venc.start()

            // ---- Sound encoder (AAC)
            if (hasSound) {
                aenc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, avi.soundRate, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                aenc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                aenc.start()
            }

            mux = Muxer(output, hasSound)
            egl = EglCore()
            eglSurface = egl.windowSurface(encSurface)
            egl.makeCurrent(eglSurface)
            gl = GlUpscaler()

            // Sound is encoded alongside the video, a little ahead of it, so only a moment of it is ever held
            // in memory (it used to be encoded whole first and kept until the video caught up)
            better = if (plan == null) null else try { GlEnhancer(avi.width, avi.height, wish.denoise) }
                catch (e: Throwable) { AppState.log("Video: the graphics chip can't do the improvements ($e); made without them"); null }
            // (non-null from here on; the vars above are only for the cleanup in finally)
            val raf = raf; val venc = venc; val mux = mux; val egl = egl; val gl = gl; val eglSurface = eglSurface; val better = better
            val sound = aenc?.let { Sound(raf, avi, it, mux) }
            sound?.prime()

            val endTime = avi.slots.size / avi.fps
            val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val jpeg = ByteArray(real.maxOf { it.third })
            fun decode(i: Int, reuse: Bitmap?): Bitmap {
                val (_, off, len) = real[i]
                raf.seek(off); raf.readFully(jpeg, 0, len)
                opts.inBitmap = reuse
                return runCatching { BitmapFactory.decodeByteArray(jpeg, 0, len, opts) }.getOrNull()
                    ?: BitmapFactory.decodeByteArray(jpeg, 0, len, BitmapFactory.Options().apply { inMutable = true })
                    ?: reuse ?: Bitmap.createBitmap(avi.width.coerceAtLeast(16), avi.height.coerceAtLeast(16), Bitmap.Config.ARGB_8888)
            }

            var shownAt = -1.0
            /** [at]: which real frame, or between which two (12.4). */
            fun emit(bmp: Bitmap, tSec: Double, at: Double) {
                if (better != null && plan != null && bmp.width == avi.width && bmp.height == avi.height) {
                    if (at != shownAt) better.add(bmp, plan.step(shownAt, at, shrunk))       // (the same one again needs no new blending)
                    shownAt = at
                    better.draw(outW, outH, plan.finish(at, shrunk), framesOut)
                } else {
                    gl.upload(bmp)
                    gl.draw(outW, outH)
                }
                egl.swap(eglSurface, (tSec * 1e9).toLong())
                framesOut++
                drainVideo(venc, mux, info, false)
                sound?.pump((tSec * 1e6).toLong() + SOUND_LEAD_US)
            }

            if (!smooth) {
                var bmp: Bitmap? = null
                for (i in real.indices) {
                    if (cancelled) throw InterruptedException()
                    bmp = decode(i, bmp)
                    emit(bmp, real[i].first, i.toDouble())
                    if (i % 15 == 0) progress(head + (1 - head) * i / real.size, "Frame ${i + 1} of ${real.size}")
                }
            } else {
                val fg = frameGen!!
                var ia = 0
                var a = decode(0, null)
                var b = decode(minOf(1, real.size - 1), null)
                var out: Bitmap? = null
                var cut = isCut(a, b)
                val step = 1.0 / outFps
                var t = 0.0
                var j = 0
                while (t < endTime) {
                    if (cancelled) throw InterruptedException()
                    // Move to the pair of real frames around time t
                    while (ia + 1 < real.size && real[ia + 1].first <= t + 1e-6) {
                        ia++
                        val old = a; a = b
                        b = if (ia + 1 < real.size) decode(ia + 1, old) else a
                        cut = ia + 1 < real.size && isCut(a, b)
                    }
                    val ta = real[ia].first
                    val tb = if (ia + 1 < real.size) real[ia + 1].first else ta
                    val gap = tb - ta
                    val frac = if (gap > 0) ((t - ta) / gap).toFloat() else 0f
                    when {
                        frac < 0.02f || gap <= 0 -> emit(a, t, ia.toDouble())
                        frac > 0.98f -> emit(b, t, ia + 1.0)
                        // Too far apart (a long skip) or a cut: no good in-between exists, show the nearest
                        cut || gap > 0.25 -> emit(if (frac < 0.5f) a else b, t, if (frac < 0.5f) ia.toDouble() else ia + 1.0)
                        else -> {
                            if (out == null || out.width != a.width || out.height != a.height || b.width != a.width || b.height != a.height)
                                out = Bitmap.createBitmap(a.width, a.height, Bitmap.Config.ARGB_8888)
                            if (b.width == a.width && b.height == a.height && fg.interpolate(a, b, frac, out!!)) {
                                emit(out!!, t, ia + frac.toDouble()); madeUp++
                            } else emit(if (frac < 0.5f) a else b, t, if (frac < 0.5f) ia.toDouble() else ia + 1.0)
                        }
                    }
                    j++
                    t = j * step
                    if (j % 20 == 0) progress(head + (1 - head) * (t / endTime).toFloat().coerceAtMost(1f),
                        "Smoothing: ${"%.0f".format(t)} of ${"%.0f".format(endTime)} s")
                }
            }
            if (cancelled) throw InterruptedException()
            sound?.finish()
            venc.signalEndOfInputStream()
            drainVideo(venc, mux, info, true)
            mux.finish()
            mux.stop()
            ok = true
            return Result(endTime, real.size, framesOut, madeUp, outFps, outH, better != null)
        } finally {
            runCatching { better?.release() }
            runCatching { gl?.release() }
            eglSurface?.let { e -> runCatching { egl?.releaseSurface(e) } }
            runCatching { egl?.release() }
            runCatching { encSurface?.release() }
            runCatching { venc?.stop() }; runCatching { venc?.release() }
            runCatching { aenc?.stop() }; runCatching { aenc?.release() }
            runCatching { mux?.release() }
            runCatching { raf?.close() }
            if (!ok) output.delete()
        }
    }

    /** True when two frames look nothing alike (a cut, or a fast whip of the head). */
    private fun isCut(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return true
        val sa = Bitmap.createScaledBitmap(a, 48, 27, true)
        val sb = Bitmap.createScaledBitmap(b, 48, 27, true)
        val pa = IntArray(48 * 27); val pb = IntArray(48 * 27)
        sa.getPixels(pa, 0, 48, 0, 0, 48, 27); sb.getPixels(pb, 0, 48, 0, 0, 48, 27)
        sa.recycle(); sb.recycle()
        var sum = 0L
        for (i in pa.indices) {
            val x = pa[i]; val y = pb[i]
            sum += abs(((x shr 16) and 255) - ((y shr 16) and 255)) + abs(((x shr 8) and 255) - ((y shr 8) and 255)) + abs((x and 255) - (y and 255))
        }
        return sum / (pa.size * 3.0) > 48.0
    }

    /**
     * Feeds the clip's sound to the AAC encoder in step with the video and hands the result to the muxer.
     * Every wait is bounded and checks Cancel, so a stuck codec ends the job instead of hanging it.
     */
    private inner class Sound(
        private val raf: RandomAccessFile, private val avi: AviFile, private val aenc: MediaCodec, private val mux: Muxer,
    ) {
        private val info = MediaCodec.BufferInfo()
        private val cleaner = if (wish.speech) VoiceCleaner(avi.soundRate) else null
        private var skip = if (cleaner != null) VoiceCleaner.DELAY else 0      // its first samples are only the delay
        private var pcm = ByteArray(0)
        private var samples = 0L
        private var ci = 0
        private var pos = 0          // position inside pcm
        private var inputDone = false
        private var outputDone = false

        private fun inputUs() = samples * 1_000_000L / avi.soundRate

        /** Reads the next piece of sound into pcm. False: there is no more. */
        private fun load(): Boolean {
            while (true) {
                val last = ci >= avi.sound.size
                if (last && (cleaner == null || ci > avi.sound.size)) return false
                val raw = if (last) ByteArray(0) else { val (off, len) = avi.sound[ci]; ByteArray(len and 1.inv()).also { raf.seek(off); raf.readFully(it) } }
                ci++
                pos = 0
                if (cleaner == null) pcm = raw
                else {
                    val s = ShortArray(raw.size / 2) { (raw[2 * it].toInt() and 255 or (raw[2 * it + 1].toInt() shl 8)).toShort() }
                    val c = if (last) cleaner.finish() else cleaner.add(s, s.size)
                    val from = minOf(skip, c.size); skip -= from
                    pcm = ByteArray((c.size - from) * 2) { val v = c[from + it / 2].toInt(); (if (it % 2 == 0) v else v shr 8).toByte() }
                }
                if (pcm.isNotEmpty()) return true
            }
        }

        /** Queues one input buffer if the encoder has one free within [timeoutUs]. */
        private fun feedOne(timeoutUs: Long): Boolean {
            val idx = aenc.dequeueInputBuffer(timeoutUs)
            if (idx < 0) return false
            val buf = aenc.getInputBuffer(idx)!!
            buf.clear()
            if (pos >= pcm.size && !load()) {
                aenc.queueInputBuffer(idx, 0, 0, inputUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
                return true
            }
            val n = minOf(buf.remaining(), pcm.size - pos) and 1.inv()
            buf.put(pcm, pos, n)
            aenc.queueInputBuffer(idx, 0, n, inputUs(), 0)
            samples += n / 2
            pos += n
            return true
        }

        /** Writes what the encoder has ready; with [wait], keeps going until it signals the end. */
        private fun drain(wait: Boolean) {
            var waits = 0
            while (!outputDone) {
                if (cancelled) throw InterruptedException()
                val o = aenc.dequeueOutputBuffer(info, if (wait) 10_000 else 0)
                when {
                    o == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!wait) return
                        if (++waits > MAX_WAITS) throw java.io.IOException("The sound encoder stopped answering")
                    }
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> mux.addSound(aenc.outputFormat)
                    o >= 0 -> {
                        waits = 0
                        val buf = aenc.getOutputBuffer(o)!!
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) mux.writeSound(buf, info)
                        aenc.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        }

        /** Encodes until the sound's format is known, so the muxer can start with the first video frame. */
        fun prime() {
            var waits = 0
            while (!mux.hasSound && !outputDone) {
                if (cancelled) throw InterruptedException()
                if (!inputDone) feedOne(10_000)
                drain(false)
                if (!mux.hasSound && ++waits > MAX_WAITS) throw java.io.IOException("The sound encoder didn't start")
                if (!mux.hasSound) Thread.sleep(1)
            }
        }

        /** Feeds sound up to [untilUs] and writes what is ready. */
        fun pump(untilUs: Long) {
            var waits = 0
            while (!inputDone && inputUs() < untilUs) {
                if (cancelled) throw InterruptedException()
                if (feedOne(10_000)) waits = 0
                else if (++waits > MAX_WAITS) throw java.io.IOException("The sound encoder stopped taking sound")
                drain(false)
            }
            drain(false)
        }

        /** The rest of the sound, then the end of the stream. */
        fun finish() {
            var waits = 0
            while (!inputDone) {
                if (cancelled) throw InterruptedException()
                if (feedOne(10_000)) waits = 0
                else if (++waits > MAX_WAITS) throw java.io.IOException("The sound encoder stopped taking sound")
                drain(false)
            }
            drain(true)
        }
    }

    private fun drainVideo(venc: MediaCodec, mux: Muxer, info: MediaCodec.BufferInfo, end: Boolean) {
        var waits = 0
        while (true) {
            if (end && cancelled) throw InterruptedException()
            val o = venc.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            if (o != MediaCodec.INFO_TRY_AGAIN_LATER) waits = 0
            when {
                o == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                    else if (++waits > MAX_WAITS) throw java.io.IOException("The video encoder stopped answering")
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> mux.addVideo(venc.outputFormat)
                o >= 0 -> {
                    val buf = venc.getOutputBuffer(o)!!
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) mux.writeVideo(buf, info)
                    venc.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /**
     * Writes video and sound into one MP4. The muxer can only start once both tracks are known; samples that
     * arrive before that wait in memory. Sound now runs alongside the video, so that wait is a moment, and it
     * is capped: a codec that never produces a format fails the job instead of filling memory.
     */
    private class Muxer(file: File, private val withSound: Boolean) {
        private val m = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var vTrack = -1
        private var sTrack = -1
        private var started = false
        private var stopped = false
        private val waiting = ArrayList<Triple<Boolean, ByteArray, MediaCodec.BufferInfo>>()   // (is video, data, info)
        private var waitingBytes = 0L

        val hasSound: Boolean get() = sTrack >= 0

        fun addSound(f: MediaFormat) { if (sTrack < 0) { sTrack = m.addTrack(f); startIfReady() } }
        fun addVideo(f: MediaFormat) { if (vTrack < 0) { vTrack = m.addTrack(f); startIfReady() } }

        private fun startIfReady() {
            if (started || vTrack < 0 || (withSound && sTrack < 0)) return
            m.start(); started = true
            for ((video, b, i) in waiting) m.writeSampleData(if (video) vTrack else sTrack, ByteBuffer.wrap(b), i)
            waiting.clear(); waitingBytes = 0
        }

        private fun write(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
            buf.position(info.offset); buf.limit(info.offset + info.size)
            if (started) { m.writeSampleData(if (video) vTrack else sTrack, buf, info); return }
            waitingBytes += info.size
            if (waitingBytes > MAX_WAITING) throw java.io.IOException("The video couldn't start (no format from the encoder)")
            val b = ByteArray(info.size); buf.get(b)
            waiting += Triple(video, b, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) })
        }

        fun writeSound(buf: ByteBuffer, info: MediaCodec.BufferInfo) = write(false, buf, info)
        fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) = write(true, buf, info)

        fun finish() { if (!started) throw java.io.IOException("No video was made") }

        fun stop() { if (started && !stopped) { stopped = true; m.stop() } }

        fun release() {
            if (started && !stopped) runCatching { m.stop() }
            m.release()
        }
    }

    private companion object {
        /** How far the sound is encoded ahead of the video. */
        const val SOUND_LEAD_US = 500_000L
        /** The part of the progress bar that the first look through the video takes. */
        const val LOOK = 0.25f
        /** 10 ms waits on a codec before it counts as stuck (about 10 s). */
        const val MAX_WAITS = 1000
        /** Samples held before the muxer starts. */
        const val MAX_WAITING = 16L * 1024 * 1024
    }
}
