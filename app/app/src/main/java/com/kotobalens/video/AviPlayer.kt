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
    /** What the header says: pictures in the whole video (0 if it was cut short), and the frame rate as a fraction. */
    var stated = 0; private set
    var rate = 30L; private set
    var scale = 1L; private set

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
                val sc = u32(b, p + 28); val rt = u32(b, p + 32)
                if (kind == "vids" && sc > 0) (rt.toDouble() / sc).takeIf { it in 0.1..240.0 }?.let { fps = it; rate = rt; scale = sc }
                if (kind == "vids" && p + 44 <= b.size) stated = u32(b, p + 40).coerceAtMost(MAX_ENTRIES.toLong()).toInt()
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
 * What a video is played from. Pictures and sound are asked for by number and may not be here yet; [poll] is called
 * now and then to look for more. Used only from the player's thread, apart from [note].
 */
interface WatchSource {
    /** Finds the start. False: nothing here yet, ask again. Throws if it can't be played. */
    fun open(): Boolean
    val fps: Double
    val soundRate: Int
    /** Picture slots in the video, as far as known. */
    val slots: Int
    /** No more slots will be found. */
    val whole: Boolean
    fun poll(at: Int) {}
    /** It is playing, or paused. */
    fun playing(on: Boolean) {}
    /** The first slot from [at] on that isn't here yet ([slots] if everything is). */
    fun hereUntil(at: Int): Int = slots
    /** Puts a slot's JPEG at the start of [into] (a bigger array if needed): the array and the size. Size 0: no new picture, -1: not here. */
    fun picture(slot: Int, into: ByteArray): Pair<ByteArray, Int>
    /** Sound bytes from [sample] on, into [out]: how many, 0 if not here yet, -1 if there is no more. */
    fun sound(sample: Long, out: ByteArray): Int
    /** Something to say about the picture quality, or empty. */
    val note: MutableStateFlow<String>
    fun close()
}

/** A whole file on the phone, or one that a download is still adding to at its end. */
class FileSource(private val find: () -> Pair<File, Boolean>?) : WatchSource {
    private var raf: RandomAccessFile? = null
    private var avi: AviTail? = null
    private var starts = LongArray(0)              // where each sound chunk begins, in bytes of sound
    private var counted = 0
    private var soundBytes = 0L
    override var whole = false; private set
    override val fps get() = avi?.fps ?: 30.0
    override val soundRate get() = avi?.soundRate ?: 16000
    override val slots get() = avi?.slots?.size ?: 0
    override val note = MutableStateFlow("")

    override fun open(): Boolean {
        val r = raf ?: find()?.let { runCatching { RandomAccessFile(it.first, "r") }.getOrNull() }?.also { raf = it } ?: return false
        val a = avi ?: AviTail(r).also { avi = it }
        if (!a.extend()) return false
        poll(0)
        return true
    }

    override fun poll(at: Int) {
        val a = avi ?: return
        if (whole) return
        val all = find()?.second == true
        a.extend()
        if (all || a.ended) whole = true
        if (starts.size < a.sound.size) starts = starts.copyOf(a.sound.size + 1000)
        while (counted < a.sound.size) { starts[counted] = soundBytes; soundBytes += a.sound[counted].second; counted++ }
    }

    override fun picture(slot: Int, into: ByteArray): Pair<ByteArray, Int> {
        val a = avi ?: return into to -1
        var s = slot
        while (s > 0 && a.slots[s].second == 0) s--        // "same picture again"
        val (off, n) = a.slots[s]
        val b = if (into.size < n) ByteArray(n + n / 4) else into
        raf!!.seek(off); raf!!.readFully(b, 0, n)
        return b to n
    }

    override fun sound(sample: Long, out: ByteArray): Int {
        val a = avi ?: return 0
        val at = sample * 2
        if (at >= soundBytes) return if (whole) -1 else 0
        var i = java.util.Arrays.binarySearch(starts, 0, counted, at)
        if (i < 0) i = -i - 2
        val (off, n) = a.sound[i]
        val skip = (at - starts[i]).toInt()
        val k = minOf(n - skip, out.size and 1.inv())
        raf!!.seek(off + skip); raf!!.readFully(out, 0, k)
        return k
    }

    override fun close() { runCatching { raf?.close() } }
}

/**
 * Plays a clip video (AVI: JPEG pictures and plain sound), which Android's own player can't. It plays what is here and
 * waits for more when it runs out ([WatchSource]).
 */
class AviPlayer(private val source: WatchSource) {
    val picture = MutableStateFlow<Bitmap?>(null)
    /** Changes with every picture shown ([picture] may be the same bitmap again with new contents). */
    val shown = MutableStateFlow(0)
    val playing = MutableStateFlow(true)
    val position = MutableStateFlow(0.0)
    /** Seconds in the video as far as known, and whether that is all of it. */
    val length = MutableStateFlow(0.0)
    val complete = MutableStateFlow(false)
    /** From the position on, everything is here up to this second. */
    val loaded = MutableStateFlow(0.0)
    val waiting = MutableStateFlow(true)
    val error = MutableStateFlow("")
    /** The clip can't send parts of this one: it has to be fetched whole. */
    val cutShort = MutableStateFlow(false)
    val note get() = source.note
    @Volatile private var closed = false
    @Volatile private var seekTo = -1.0
    private val thread = Thread({
        try { run() } catch (e: Throwable) { if (e is ClipSource.NoIndex) cutShort.value = true else if (!closed) error.value = e.message ?: "This video can't be played" }
        finally { source.close() }
    }, "avi-player")

    fun start() { thread.start() }
    /** Before [start]: begin at [sec], playing or paused. */
    fun from(sec: Double, play: Boolean) { if (sec > 0) seekTo = sec; playing.value = play }
    /** Where it is, or is on its way to. */
    val at get() = seekTo.takeIf { it >= 0 } ?: position.value
    fun seek(sec: Double) { seekTo = sec.coerceAtLeast(0.0) }
    fun toggle() {
        // At the end, Play starts again
        if (!playing.value && complete.value && position.value >= length.value - 0.2) seekTo = 0.0
        playing.value = !playing.value
    }
    fun pause() { playing.value = false }
    fun close() { closed = true; thread.interrupt() }

    private fun run() {
        var track: AudioTrack? = null
        try {
            while (!source.open()) { if (closed) return; source.playing(playing.value); nap(100) }
            track = sound(source.soundRate)
            play(track)
        } finally { runCatching { track?.pause(); track?.flush(); track?.release() } }
    }

    private fun nap(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { closed = true } }

    private fun sound(rate: Int): AudioTrack? = runCatching {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, rate)).setTransferMode(AudioTrack.MODE_STREAM).build()
    }.getOrNull()

    private fun play(track: AudioTrack?) {
        // The clock runs by itself and is nudged to the sound, so a video without sound (or whose sound ends early) plays too
        val fps = source.fps
        val rate = source.soundRate
        var clock = 0.0
        var last = System.nanoTime()
        var running = false            // clock and sound are going
        var base = 0L                  // the sample the sound started from, and the next one to hand over
        var next = 0L
        var soundOver = false
        val pcm = ByteArray(8192)
        var drawn = -1
        var checked = 0L
        val frames = arrayOfNulls<Bitmap>(3)       // reused in turn: the screen may still be drawing the last one
        var turn = 0
        var jpeg = ByteArray(0)

        fun stopSound() { if (track != null) runCatching { track.pause(); track.flush() } }
        fun show(slot: Int) {
            val (b, n) = source.picture(slot, jpeg)
            jpeg = b
            if (n < 0) return                                    // not here yet: ask again
            drawn = slot
            if (n == 0) return
            fun opts(re: Bitmap?) = BitmapFactory.Options().apply { inMutable = true; inBitmap = re }
            val bmp = runCatching { BitmapFactory.decodeByteArray(jpeg, 0, n, opts(frames[turn])) }.getOrNull()
                ?: BitmapFactory.decodeByteArray(jpeg, 0, n, opts(null)) ?: return     // a damaged picture: keep the last one
            frames[turn] = bmp
            turn = (turn + 1) % frames.size
            picture.value = bmp
            shown.value++
        }

        while (!closed) {
            val now = System.nanoTime()
            val total = source.slots / fps
            fun slotAt(sec: Double) = (sec * fps).toInt().coerceIn(0, (source.slots - 1).coerceAtLeast(0))
            val target = seekTo
            if (target >= 0) {
                seekTo = -1.0
                clock = target.coerceAtMost((total - 1 / fps).coerceAtLeast(0.0))
                stopSound(); running = false
                drawn = -1
                checked = 0
            }
            if (now - checked > 200_000_000) {
                checked = now
                source.playing(playing.value)
                source.poll(slotAt(clock))
                length.value = source.slots / fps
                complete.value = source.whole
            }
            // Enough ahead to go on? (more after a wait, so it doesn't stop and start all the time)
            val here = source.hereUntil(slotAt(clock)) / fps
            loaded.value = here
            val toEnd = source.whole && here >= total - 0.001
            val enough = toEnd || here - clock > (if (running) 0.15 else 1.5)
            waiting.value = !enough
            val want = playing.value && enough && source.slots > 0
            if (want && !running) {
                stopSound()
                base = (clock * rate).toLong(); next = base; soundOver = false
                runCatching { track?.play() }
                last = System.nanoTime(); running = true
            } else if (!want && running) { stopSound(); running = false }

            if (running) {
                clock += (now - last).coerceAtLeast(0) / 1e9
                if (now > last) last = now
                if (track != null && !soundOver) {
                    while (true) {                               // keep the sound buffer full, never waiting for it
                        val n = source.sound(next, pcm)
                        if (n < 0) { soundOver = true; break }
                        if (n == 0) break
                        val w = track.write(pcm, 0, n, AudioTrack.WRITE_NON_BLOCKING)
                        if (w <= 0) break
                        next += w / 2
                        if (w < n) break
                    }
                    val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    if (head > 0 && head < next - base) {
                        val off = (base + head).toDouble() / rate - clock
                        clock += if (kotlin.math.abs(off) > 0.3) off else off * 0.1
                    }
                }
                if (clock >= total) {
                    clock = total
                    if (source.whole) { playing.value = false; stopSound(); running = false }
                }
            }
            position.value = clock
            if (source.slots > 0) {
                val slot = slotAt(clock)
                if (slot != drawn) show(slot)
            }
            nap(if (running) 5 else 40)
        }
    }
}
