package com.kotobalens.video

import android.content.Context
import com.kotobalens.AppState
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * A video watched straight from the clip, without downloading it first. It is fetched in short pieces from wherever
 * you are, several at once (one connection to the clip is slow). If the Wi-Fi can't carry every picture, only every
 * second, third... one is asked for, so it plays without stopping; the sound is always complete.
 */
class ClipSource(private val ctx: Context, private val path: String, private val bytes: Long, seconds: Double, listedFps: Double) : WatchSource {
    /** One piece: [PIECE] pictures and their sound, in a file that grows while it comes in. */
    private class Piece(val index: Int, val file: File, val step: Int) {
        @Volatile var done = false
        @Volatile var failed = false
        @Volatile var cancelled = false
        @Volatile var size = 0L                    // how much of the file is written
        var raf: RandomAccessFile? = null          // (from here on: only the player's thread)
        var avi: AviTail? = null
        fun drop() { cancelled = true; runCatching { raf?.close() }; raf = null; avi = null; file.delete() }
    }

    private val dir = File(ctx.cacheDir, "clipwatch/${System.nanoTime()}")
    private val pieces = HashMap<Int, Piece>()     // guarded by itself
    private var wanted = 0                         // the piece being watched; guarded by pieces
    private var made = 0                           // (every piece has a file of its own, even one fetched again)
    @Volatile private var closed = false
    @Volatile private var fatal: IOException? = null
    @Volatile private var misses = 0
    @Volatile private var answered = false
    private val pace = Pace()
    private var opened = false
    /** Pictures in the video: from the clip's list, and then exactly from the video itself. */
    @Volatile private var stated = (seconds * listedFps).toInt().coerceIn(1, 2_000_000)
    private var rate = 30L
    private var scale = 1L
    override var fps = listedFps.takeIf { it in 0.1..240.0 } ?: 30.0; private set
    override var soundRate = 16000; private set
    override val slots get() = if (opened) stated else 0
    override val whole get() = opened
    override val note = MutableStateFlow("")
    private var lanes: List<Thread> = emptyList()

    override fun open(): Boolean {
        fatal?.let { throw it }
        if (lanes.isEmpty()) {
            runCatching { dir.parentFile?.deleteRecursively() }      // (what an earlier one left when the app was closed)
            dir.mkdirs()
            FastWifi.hold(ctx)
            lanes = (0 until LANES).map { i -> Thread({ lane(i) }, "clip-watch-$i").apply { start() } }
        }
        val a = tail(0) ?: return false
        if (a.stated <= 0) throw NoIndex()
        stated = a.stated; fps = a.fps; soundRate = a.soundRate; rate = a.rate; scale = a.scale
        opened = true
        return true
    }

    /** This recording was cut short, so the clip can't send parts of it: it has to come over from the start. */
    class NoIndex : IOException("This recording was cut short")

    private fun lane(lane: Int) {
        while (!closed) {
            val p = next(lane)
            if (p == null) { nap(60); continue }
            try {
                fetch(p)
                misses = 0; answered = true
            } catch (e: Exception) {
                synchronized(pieces) { if (pieces[p.index] === p) pieces.remove(p.index) }
                p.failed = true
                if (closed || p.cancelled) { p.file.delete(); continue }
                if (e is NoIndex || e is FastFiles.Final) { fatal = e as IOException; return }
                if (!answered && e is java.net.ConnectException) { FastFiles.missing(); fatal = NoIndex(); return }
                if (++misses > 15) { fatal = IOException("The clip stopped answering. Try again."); return }
                AppState.log("Watching: piece ${p.index} failed: $e")
                nap(800)
            }
        }
    }

    private fun nap(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { } }

    @Volatile private var paused = false
    private var filling = true                     // fetching ahead, until there is enough; guarded by pieces
    private var pulling = false                    // counted in FastFiles.watching; guarded by pieces

    override fun playing(on: Boolean) { paused = !on }

    /** Downloads make way for this video, or don't have to. (Holding pieces) */
    private fun pull(on: Boolean) {
        if (on == pulling) return
        pulling = on
        if (on) FastFiles.watching.incrementAndGet() else FastFiles.watching.decrementAndGet()
    }

    /**
     * The next piece to fetch: the first one missing from where you are, at most [AHEAD_S] seconds ahead. While a file is
     * being downloaded too, it shares: paused, only what's needed to go on playing, over one connection; playing, all it
     * needs, but then nothing until half of that is used up.
     */
    private fun next(lane: Int): Piece? = synchronized(pieces) {
        if (closed) return null
        val sharing = FastFiles.downloads.get() > 0
        val resting = sharing && paused
        val last = (stated - 1) / PIECE
        val ahead = maxOf(2, (AHEAD_S * fps / PIECE).toInt())
        val until = minOf(last, wanted + if (resting) 2 else if (sharing && !filling) ahead / 2 else ahead)
        val i = if (resting && lane > 0) null else (wanted..until).firstOrNull { it !in pieces }
        if (i != null) filling = true
        else if (pieces.values.none { !it.done && !it.failed }) filling = false
        pull(filling && !paused)
        if (i == null) return null
        val every = chooseStep()
        Piece(i, File(dir, "${made++}"), every).also { pieces[i] = it }
    }

    private fun chooseStep(): Int {
        val s = pace.step(bytes.toDouble() / stated, fps)
        note.value = if (s > 1) "The Wi-Fi is slower than this video, so this preview leaves some pictures out. A download has them all." else ""
        return s
    }

    private fun fetch(p: Piece) {
        val q = "/play?k=${ClipVideos.key()}&p=${ClipFiles.encode(path)}&s=${p.index * PIECE}&c=$PIECE&n=${p.step}"
        pace.start()
        try {
            ClipHttp.request(ctx, ClipVideos.ip(), FastFiles.port, "GET", q, readMs = 8000).use { r ->
                when (r.code) {
                    200 -> {}
                    422 -> throw NoIndex()
                    else -> throw FastFiles.explain(r.code)
                }
                val buf = ByteArray(64 * 1024)
                val end = ByteArray(8)                       // the last 8 bytes so far: "idx1" and 0 when it's complete
                RandomAccessFile(p.file, "rw").use { out ->
                    out.setLength(0)
                    while (true) {
                        if (closed || p.cancelled) throw IOException("Stopped")
                        val n = r.body.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (n >= 8) System.arraycopy(buf, n - 8, end, 0, 8)
                        else { System.arraycopy(end, n, end, 0, 8 - n); System.arraycopy(buf, 0, end, 8 - n, n) }
                        p.size += n
                        pace.got(n)
                        if (p.size > MAX_PIECE) throw IOException("Too much was sent")
                    }
                }
                if (String(end, 0, 4, Charsets.ISO_8859_1) != "idx1") throw IOException("The connection dropped")
                p.done = true
            }
        } finally { pace.stop() }
    }

    /** What has arrived of a piece, or null. */
    private fun tail(i: Int): AviTail? {
        val p = synchronized(pieces) { pieces[i] } ?: return null
        val a = p.avi
        if (a != null && a.ended) return a
        if (p.size == 0L) return a
        val r = p.raf ?: runCatching { RandomAccessFile(p.file, "r") }.getOrNull()?.also { p.raf = it } ?: return null
        val t = a ?: AviTail(r)
        if (!t.extend()) return null
        p.avi = t
        return t
    }

    override fun poll(at: Int) {
        fatal?.let { throw it }
        val now = at / PIECE
        synchronized(pieces) {
            wanted = now
            // Pieces that won't be needed soon: stopped if they are still coming in, and thrown away when there are many
            for (p in pieces.values.filter { !it.done && (it.index < now || it.index > now + 40) }) { p.drop(); pieces.remove(p.index) }
            // One that was asked for with more pictures than the Wi-Fi turns out to manage: again, with fewer
            val fits = pace.step(bytes.toDouble() / stated, fps)
            for (p in pieces.values.filter { !it.done && fits >= 2 * it.step && it.size < bytes.toDouble() / stated * PIECE / it.step / 2 }) { p.drop(); pieces.remove(p.index) }
            var kept = pieces.values.sumOf { it.size }
            if (kept > KEEP_BYTES) for (p in pieces.values.filter { it.done && (it.index < now - 1 || it.index > now + 40) }.sortedByDescending { kotlin.math.abs(it.index - now) }) {
                if (kept <= KEEP_BYTES) break
                kept -= p.size; p.drop(); pieces.remove(p.index)
            }
        }
    }

    override fun hereUntil(at: Int): Int {
        var i = at / PIECE
        while (i * PIECE < stated) {
            val a = tail(i) ?: return maxOf(at, i * PIECE)
            // (sound comes in pieces of an eighth of a second, a little after its pictures)
            if (!a.ended) return maxOf(at, i * PIECE + a.slots.size - 1 - (fps / 7).toInt())
            i++
        }
        return stated
    }

    override fun picture(slot: Int, into: ByteArray): Pair<ByteArray, Int> {
        val i = slot / PIECE
        val a = tail(i) ?: return into to -1
        var s = slot - i * PIECE
        if (s >= a.slots.size) { if (!a.ended) return into to -1; s = a.slots.size - 1 }
        while (s >= 0 && a.slots[s].second == 0) s--
        if (s < 0) return into to 0
        val (off, n) = a.slots[s]
        val r = synchronized(pieces) { pieces[i]?.raf } ?: return into to -1
        val b = if (into.size < n) ByteArray(n + n / 4) else into
        r.seek(off); r.readFully(b, 0, n)
        return b to n
    }

    /** Where a piece's sound begins (the clip works it out the same way). */
    private fun firstSample(slot: Long) = slot * scale * soundRate / rate

    override fun sound(sample: Long, out: ByteArray): Int {
        var i = (sample * rate / (scale * soundRate) / PIECE).toInt()
        while (firstSample((i + 1L) * PIECE) <= sample) i++
        while (i > 0 && firstSample(i.toLong() * PIECE) > sample) i--
        if (sample >= firstSample(stated.toLong())) return -1
        val a = tail(i) ?: return 0
        val r = synchronized(pieces) { pieces[i]?.raf } ?: return 0
        var at = (sample - firstSample(i.toLong() * PIECE)) * 2
        for ((off, n) in a.sound) {
            if (at < n) {
                val k = minOf(n - at.toInt(), out.size and 1.inv())
                r.seek(off + at); r.readFully(out, 0, k)
                return k
            }
            at -= n
        }
        if (!a.ended) return 0
        // The piece has less sound than its pictures last (the end of a video, or one without sound): silence
        val k = minOf((firstSample((i + 1L) * PIECE) - sample) * 2, (out.size and 1.inv()).toLong()).toInt()
        out.fill(0, 0, k)
        return k
    }

    override fun close() {
        if (closed) return
        closed = true
        if (lanes.isNotEmpty()) FastWifi.release()
        synchronized(pieces) { pull(false); pieces.values.forEach { it.drop() }; pieces.clear() }
        dir.deleteRecursively()
    }

    /**
     * How fast the clip sends (all connections together, only while something is coming in), and which pictures to ask
     * for so that they arrive faster than they are played.
     */
    internal class Pace(private val clock: () -> Long = { System.nanoTime() }) {
        private var active = 0
        private var since = 0L
        private var busy = 0.0; private var sum = 0.0

        @Synchronized private fun tick() {
            val now = clock()
            if (active > 0) {
                val d = (now - since) / 1e9
                busy += d
                val k = Math.exp(-d / 6)              // (the last few seconds count most)
                busy *= k; sum *= k
            }
            since = now
        }
        @Synchronized fun start() { tick(); active++ }
        @Synchronized fun stop() { tick(); active-- }
        @Synchronized fun got(n: Int) { tick(); sum += n }
        /** Bytes a second, or until enough has come in a careful guess from last time. */
        @Synchronized fun speed(): Double { tick(); if (busy > 0.4) { lastSpeed = sum / busy; return lastSpeed }; return lastSpeed * 0.6 }

        /** Every how many pictures: 1 is all of them. */
        fun step(perSlot: Double, fps: Double): Int {
            val room = speed() * 0.75 - 32_000             // some to spare, and the sound
            if (room <= 0) return MAX_STEP
            return Math.ceil(perSlot * fps / room).toInt().coerceIn(1, MAX_STEP)
        }

        companion object { @Volatile var lastSpeed = 900_000.0 }
    }

    companion object {
        /** Pictures in a piece: about a second of video. */
        const val PIECE = 32
        private const val LANES = 3
        const val MAX_STEP = 10
        private const val AHEAD_S = 30
        private const val MAX_PIECE = 64L * 1024 * 1024
        private const val KEEP_BYTES = 250L * 1024 * 1024
    }
}
