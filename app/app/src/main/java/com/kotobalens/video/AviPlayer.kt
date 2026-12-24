package com.kotobalens.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.RandomAccessFile

/**
 * The chunks of one of the clip's AVI files, found one after another, so a file that is still being downloaded can
 * be read as far as it has come: call [extend] again when it has grown. Not thread safe.
 */
class AviTail(private val raf: RandomAccessFile) {
    var fps = 30.0; private set
    var soundRate = 16000; private set
    /** Every picture slot: where its JPEG is and how big (0: the previous picture stays). */
    val slots = ArrayList<Pair<Long, Int>>()
    val sound = ArrayList<Pair<Long, Int>>()
    /** Everything there is has been found (the index follows the last chunk, or the file is damaged there). */
    var ended = false; private set
    private var pos = -1L
    val seconds get() = slots.size / fps

    private fun tag(b: ByteArray, p: Int) = String(b, p, 4, Charsets.ISO_8859_1)
    private fun u32(b: ByteArray, p: Int) = (0..3).fold(0L) { s, i -> s or ((b[p + i].toLong() and 0xFF) shl (8 * i)) }

    /** Reads on to the end of what's there. False if the header isn't there yet. Throws if it isn't an AVI. */
    fun extend(): Boolean {
        val len = raf.length()
        if (pos < 0 && !header(len)) return false
        val h = ByteArray(12)
        while (!ended && pos + 8 <= len) {
            raf.seek(pos); raf.readFully(h, 0, 8)
            val id = tag(h, 0); val size = u32(h, 4)
            when {
                id == "LIST" -> { pos += 12; continue }        // (a "rec " group: its chunks follow)
                id != "00dc" && id != "00db" && id != "01wb" && id != "JUNK" -> { ended = true; return true }   // idx1, or damaged
                size > MAX_CHUNK -> { ended = true; return true }
                pos + 8 + size > len -> return true             // not all here yet
            }
            if (slots.size + sound.size >= MAX_ENTRIES) { ended = true; return true }
            if (id[2] == 'd') slots += (pos + 8) to size.toInt() else if (id == "01wb" && size >= 2) sound += (pos + 8) to (size.toInt() and 1.inv())
            pos += 8 + size + (size and 1)
        }
        return true
    }

    private fun header(len: Long): Boolean {
        if (len < 12) return false
        val b = ByteArray(minOf(len, 8192L).toInt())
        raf.seek(0); raf.readFully(b)
        require(HttpLimits.looksLikeAvi(b)) { "This isn't a video from the clip" }
        var p = 12
        var kind = ""
        while (p + 12 <= b.size) {
            val id = tag(b, p); val size = u32(b, p + 4)
            if (id == "LIST") {
                if (tag(b, p + 8) == "movi") { pos = p + 12L; return true }
                p += 12; continue                              // look inside hdrl and strl
            }
            if (id == "strh" && p + 36 <= b.size) {
                kind = tag(b, p + 8)
                val scale = u32(b, p + 28); val rate = u32(b, p + 32)
                if (kind == "vids" && scale > 0) (rate.toDouble() / scale).takeIf { it in 0.1..240.0 }?.let { fps = it }
            }
            if (id == "strf" && kind == "auds" && p + 16 <= b.size) u32(b, p + 12).toInt().takeIf { it in 4000..48000 }?.let { soundRate = it }
            val next = p + 8 + size + (size and 1)
            if (next > b.size) break
            p = next.toInt()
        }
        require(b.size < 8192) { "This video's header is damaged" }
        return false
    }

    companion object {
        private const val MAX_CHUNK = 4_000_000L
        private const val MAX_ENTRIES = 2_000_000
    }
}

/**
 * Plays a clip video (AVI: JPEG pictures and plain sound), which Android's own player can't. The file may still be
 * downloading: it plays what is there and waits for more. [find] gives the file as it is now (the finished one or
 * the part so far, null if there is nothing yet) and whether it is complete.
 */
class AviPlayer(private val find: () -> Pair<File, Boolean>?) {
    val picture = MutableStateFlow<Bitmap?>(null)
    /** Changes with every picture shown ([picture] may be the same bitmap again with new contents). */
    val shown = MutableStateFlow(0)
    val playing = MutableStateFlow(true)
    val position = MutableStateFlow(0.0)
    /** Seconds that can be played now, and whether that is the whole video. */
    val available = MutableStateFlow(0.0)
    val complete = MutableStateFlow(false)
    val waiting = MutableStateFlow(true)
    val error = MutableStateFlow("")
    @Volatile private var closed = false
    @Volatile private var seekTo = -1.0
    private val thread = Thread({ runCatching { run() }.onFailure { if (!closed) error.value = it.message ?: "This video can't be played" } }, "avi-player")

    fun start() { thread.start() }
    fun seek(sec: Double) { seekTo = sec.coerceAtLeast(0.0) }
    fun toggle() {
        // At the end, Play starts again
        if (!playing.value && complete.value && position.value >= available.value - 0.2) seekTo = 0.0
        playing.value = !playing.value
    }
    fun close() { closed = true; thread.interrupt() }

    private fun run() {
        var raf: RandomAccessFile? = null
        var track: AudioTrack? = null
        try {
            while (raf == null) {
                if (closed) return
                raf = find()?.let { runCatching { RandomAccessFile(it.first, "r") }.getOrNull() }
                if (raf == null) nap(200)
            }
            val avi = AviTail(raf)
            while (!avi.extend()) { if (closed) return; nap(200) }
            track = if (avi.sound.isNotEmpty() || !complete.value) sound(avi.soundRate) else null
            play(raf, avi, track)
        } finally {
            runCatching { track?.pause(); track?.flush(); track?.release() }
            runCatching { raf?.close() }
        }
    }

    private fun nap(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { closed = true } }

    private fun sound(rate: Int): AudioTrack? = runCatching {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, rate)).setTransferMode(AudioTrack.MODE_STREAM).build()
    }.getOrNull()

    private fun play(raf: RandomAccessFile, avi: AviTail, track: AudioTrack?) {
        // The clock runs by itself and is nudged to the sound, so a video without sound (or whose sound ends early) plays too
        var clock = 0.0
        var last = System.nanoTime()
        var running = false            // clock and sound are going
        var soundBase = 0.0            // the time in the video of the first sample since the last flush
        var chunk = 0                  // next sound chunk, and how far into it
        var inChunk = 0
        var pcm = ByteArray(16384)
        var drawn = -1
        var checked = 0L
        val frames = arrayOfNulls<Bitmap>(3)       // reused in turn: the screen may still be drawing the last one
        var turn = 0
        var jpeg = ByteArray(0)

        fun stopSound() { if (track != null) runCatching { track.pause(); track.flush() } }
        fun soundAt(sec: Double) {                 // find the chunk that holds this moment
            var left = (sec * avi.soundRate).toLong() * 2
            chunk = 0
            while (chunk < avi.sound.size && left >= avi.sound[chunk].second) { left -= avi.sound[chunk].second; chunk++ }
            inChunk = if (chunk < avi.sound.size) left.toInt() else 0
            soundBase = if (chunk < avi.sound.size) sec else Double.MAX_VALUE
        }
        fun show(slot: Int) {
            var s = slot
            while (s > 0 && avi.slots[s].second == 0) s--        // "same picture again"
            val (off, n) = avi.slots[s]
            drawn = slot
            if (n == 0) return
            if (jpeg.size < n) jpeg = ByteArray(n + n / 4)
            raf.seek(off); raf.readFully(jpeg, 0, n)
            val o = BitmapFactory.Options().apply { inMutable = true; inBitmap = frames[turn] }
            val bmp = runCatching { BitmapFactory.decodeByteArray(jpeg, 0, n, o) }.getOrNull()
                ?: BitmapFactory.decodeByteArray(jpeg, 0, n) ?: return     // a damaged picture: keep the last one
            frames[turn] = bmp
            turn = (turn + 1) % frames.size
            picture.value = bmp
            shown.value++
        }

        while (!closed) {
            val now = System.nanoTime()
            if (now - checked > 250_000_000 && !complete.value) {
                checked = now
                val whole = find()?.second == true
                avi.extend()
                available.value = avi.seconds
                if (whole || avi.ended) complete.value = true
            }
            val target = seekTo
            if (target >= 0) {
                seekTo = -1.0
                clock = target.coerceAtMost((avi.seconds - 1 / avi.fps).coerceAtLeast(0.0))
                stopSound(); running = false
                drawn = -1
            }
            // Enough ahead to go on? (2 s after a wait, so it doesn't stop and start all the time)
            val ahead = avi.seconds - clock
            val enough = complete.value || ahead > (if (running) 0.15 else 2.0)
            waiting.value = !enough
            val want = playing.value && enough && avi.slots.isNotEmpty()
            if (want && !running) {
                stopSound(); soundAt(clock)
                runCatching { track?.play() }
                last = System.nanoTime(); running = true
            } else if (!want && running) { stopSound(); running = false }

            if (running) {
                clock += (now - last).coerceAtLeast(0) / 1e9
                if (now > last) last = now
                if (track != null && soundBase != Double.MAX_VALUE) {
                    // Keep the sound buffer full, never waiting for it
                    while (chunk < avi.sound.size) {
                        val (off, n) = avi.sound[chunk]
                        if (pcm.size < n) pcm = ByteArray(n)
                        val k = n - inChunk
                        if (k > 0) {
                            raf.seek(off + inChunk); raf.readFully(pcm, 0, k)
                            val w = track.write(pcm, 0, k, AudioTrack.WRITE_NON_BLOCKING)
                            if (w <= 0) break
                            inChunk += w
                        }
                        if (inChunk >= n) { chunk++; inChunk = 0 } else break
                    }
                    val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    if (head > 0 && chunk < avi.sound.size) {
                        val off = soundBase + head.toDouble() / avi.soundRate - clock
                        clock += if (kotlin.math.abs(off) > 0.3) off else off * 0.1
                    }
                }
                if (clock >= avi.seconds) {
                    clock = avi.seconds
                    if (complete.value) { playing.value = false; stopSound(); running = false }
                }
            }
            position.value = clock
            if (avi.slots.isNotEmpty()) {
                val slot = (clock * avi.fps).toInt().coerceIn(0, avi.slots.size - 1)
                if (slot != drawn) show(slot)
            }
            nap(if (running) 5 else 40)
        }
    }
}
