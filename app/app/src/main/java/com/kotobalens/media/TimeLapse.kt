package com.kotobalens.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns saved photos into a time-lapse video (H.264 .mp4), with the phone's own video encoder.
 * Each photo is one frame. Runs off the main thread; a day of photos takes a few seconds to a minute.
 */
object TimeLapse {
    /**
     * @param photos the photos in order, with the time each was taken (for the clock in the corner)
     * @return null if it worked, or what went wrong
     */
    fun make(photos: List<Pair<File, Long>>, out: File, fps: Int, clock: Boolean, progress: (Int, Int) -> Unit): String? {
        if (photos.size < 2) return "Need at least 2 photos"
        // Size: 1280x960 if the photos are big enough (Wi-Fi mode), otherwise 640x480
        val big = photos.take(20).any { (f, _) ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            maxOf(o.outWidth, o.outHeight) >= 1280
        }
        val w = if (big) 1280 else 640
        val h = if (big) 960 else 480

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, w * h * 5)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = try { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }
        catch (e: Exception) { return "No video encoder on this phone" }
        var muxer: MediaMuxer? = null
        var muxing = false
        var good = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            val info = MediaCodec.BufferInfo()

            fun stalled(since: Long) { if (System.nanoTime() - since > STALL_NS) error("the phone's video encoder stopped answering") }

            fun drain(end: Boolean) {
                var since = System.nanoTime()
                while (true) {
                    val i = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                    when {
                        i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return else stalled(since)
                        i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            track = muxer!!.addTrack(codec.outputFormat); muxer!!.start(); muxing = true
                        }
                        i >= 0 -> {
                            since = System.nanoTime()
                            val buf = codec.getOutputBuffer(i)
                            if (buf != null && info.size > 0 && muxing &&
                                info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                buf.position(info.offset); buf.limit(info.offset + info.size)
                                muxer!!.writeSampleData(track, buf, info)
                            }
                            codec.releaseOutputBuffer(i, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                        }
                    }
                }
            }

            val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frame)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; textSize = h / 22f; setShadowLayer(4f, 0f, 0f, Color.BLACK)
            }
            val fmt = SimpleDateFormat("EEE d MMM  HH:mm", Locale.getDefault())
            val argb = IntArray(w * h)
            var n = 0
            for ((f, time) in photos) {
                val bmp = decode(f, w) ?: continue
                canvas.drawColor(Color.BLACK)
                val scale = minOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
                val dw = (bmp.width * scale).toInt(); val dh = (bmp.height * scale).toInt()
                canvas.drawBitmap(bmp, null, Rect((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
                bmp.recycle()
                if (clock) canvas.drawText(fmt.format(Date(time)), h / 30f, h - h / 30f, text)
                frame.getPixels(argb, 0, w, 0, 0, w, h)

                var idx: Int
                val since = System.nanoTime()
                do { idx = codec.dequeueInputBuffer(10_000); if (idx < 0) { drain(false); stalled(since) } } while (idx < 0)
                val image = codec.getInputImage(idx) ?: return "The video encoder refused the frame"
                fillYuv(image, argb, w, h)
                codec.queueInputBuffer(idx, 0, w * h * 3 / 2, n * 1_000_000L / fps, 0)
                drain(false)
                n++
                progress(n, photos.size)
            }
            var idx: Int
            val since = System.nanoTime()
            do { idx = codec.dequeueInputBuffer(10_000); if (idx < 0) { drain(false); stalled(since) } } while (idx < 0)
            codec.queueInputBuffer(idx, 0, 0, n * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            frame.recycle()
            if (n < 2) return "Couldn't read the photos"
            // The video is only complete once this has worked (it writes the list of frames)
            muxing = false
            muxer.stop()
            good = true
            return null
        } catch (e: Exception) {
            return "Video failed: ${e.message}"
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxing) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            if (!good) out.delete()
        }
    }

    /** This long without anything from the encoder: it won't come any more. */
    private const val STALL_NS = 15_000_000_000L

    private fun decode(f: File, targetW: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= targetW) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** ARGB pixels to the encoder's YUV 4:2:0 layout (planar or semi-planar, whichever it uses). */
    private fun fillYuv(image: android.media.Image, argb: IntArray, w: Int, h: Int) {
        val y = image.planes[0]; val u = image.planes[1]; val v = image.planes[2]
        val yb = y.buffer; val ub = u.buffer; val vb = v.buffer
        val yRow = y.rowStride; val yPix = y.pixelStride
        val row = ByteArray(w)
        for (j in 0 until h) {
            val o = j * w
            for (i in 0 until w) {
                val c = argb[o + i]
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                row[i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
            }
            if (yPix == 1) { yb.position(j * yRow); yb.put(row) }
            else for (i in 0 until w) yb.put(j * yRow + i * yPix, row[i])
        }
        val uRow = u.rowStride; val uPix = u.pixelStride
        val vRow = v.rowStride; val vPix = v.pixelStride
        for (j in 0 until h / 2) {
            for (i in 0 until w / 2) {
                val c = argb[(j * 2) * w + i * 2]
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                ub.put(j * uRow + i * uPix, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
                vb.put(j * vRow + i * vPix, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
            }
        }
    }
}
