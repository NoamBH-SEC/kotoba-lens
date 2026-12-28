package com.kotobalens.video

import android.content.Context
import com.kotobalens.AppState
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/** The videos on the clip's microSD card, reached over Wi-Fi (the clip's page on port 81). */
object ClipVideos {
    data class Item(val name: String, val bytes: Long, val seconds: Double, val fps: Double, val width: Int, val height: Int,
                    val busy: Boolean) {
        /** When it was recorded (from the file name), or 0 if the clip didn't know the time. */
        val takenAt: Long get() = Regex("^V_(\\d+)").find(name)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: 0L
    }
    /** [busy]: the clip is counting its card's free space (once after the card is mounted); ask again shortly. */
    data class Listing(val recording: Boolean, val freeMb: Long, val files: List<Item>, val card: Boolean,
                       val busy: Boolean = false)

    /** The clip's file page. (Changed only by tests, which stand in for the clip.) */
    @Volatile internal var port = 81
    fun ip() = AppState.clipIp.value
    fun key() = AppState.clipPageKey.value
    fun ready() = AppState.clipWifi.value == "ready" && ip().isNotEmpty() && key().isNotEmpty()

    fun streamPath() = "/stream?k=${key()}"

    private class NoRoom(message: String) : IOException(message)
    private const val KEEP_FREE = 50_000_000L       // don't fill the phone to the last byte

    /** One list request at a time: the clip answers one at a time, so extra ones only queue up and time out. */
    private val listLock = java.util.concurrent.locks.ReentrantLock()

    fun list(ctx: Context): Listing {
        if (!ready()) throw IOException("The clip isn't on Wi-Fi")
        return oneAtATime { listNow(ctx) }
    }

    internal fun <T> oneAtATime(ask: () -> T): T {
        if (!listLock.tryLock(45, java.util.concurrent.TimeUnit.SECONDS)) throw IOException("Still waiting for the last list")
        try { return ask() } finally { listLock.unlock() }
    }

    private fun listNow(ctx: Context): Listing {
        // The clip answers one request at a time on this port, so a download in progress delays the list
        val (code, body) = ClipHttp.get(ctx, ip(), port, "/api/list?k=${key()}", readMs = 40_000, max = HttpLimits.MAX_LIST)
        if (code != 200) throw IOException("The clip answered $code")
        val o = JSONObject(String(body))
        val arr = o.optJSONArray("files")
        val files = (0 until (arr?.length() ?: 0)).map { i ->
            val f = arr!!.getJSONObject(i)
            Item(f.getString("n"), f.optLong("b"), f.optDouble("s", 0.0), f.optDouble("f", 0.0), f.optInt("w"), f.optInt("h"),
                f.optBoolean("busy"))
        }.sortedByDescending { it.name }
        return Listing(o.optBoolean("rec"), o.optLong("free", -1), files, o.optBoolean("card", true), o.optBoolean("busy"))
    }

    fun delete(ctx: Context, name: String): Boolean = runCatching {
        ClipHttp.request(ctx, ip(), port, "POST", "/del?k=${key()}&n=$name").use { it.code == 200 }
    }.getOrDefault(false)

    /**
     * Downloads a video into `dest`, carrying on from where an earlier try stopped (dest + ".part").
     * progress(bytes so far, total). A resumed answer must continue exactly where the part file ends
     * (HttpLimits.resumePlan), and the finished file must be exactly the size the clip stated and start like an
     * AVI file; otherwise it isn't kept. [address] and [avi] are for other files on the card (ClipFiles).
     */
    fun download(ctx: Context, name: String, dest: File, cancelled: () -> Boolean, address: () -> String = { "/v/$name?k=${key()}" },
                 avi: Boolean = true, progress: (Long, Long) -> Unit) {
        val part = File(dest.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        var tries = 0
        var completeTotal = -1L
        while (true) {
            try {
                val headers = if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap()
                ClipHttp.request(ctx, ip(), port, "GET", address(), headers, readMs = 20_000).use { r ->
                    if (r.code == 409) throw IOException("The clip is still recording this video")
                    val (from, total) = HttpLimits.resumePlan(r.code, have, r.length, r.header("content-range"), HttpLimits.MAX_VIDEO)
                    have = from
                    val room = part.absoluteFile.parentFile?.usableSpace ?: Long.MAX_VALUE
                    if (room < total - have + KEEP_FREE) throw NoRoom("Not enough space on the phone: this needs ${(total - have) / 1_000_000} MB")
                    RandomAccessFile(part, "rw").use { out ->
                        out.setLength(have); out.seek(have)
                        copy(r.body, out, total - have, cancelled) { have += it; progress(have, total) }
                    }
                    if (have != total) throw IOException("Connection dropped")
                    completeTotal = total
                }
                break
            } catch (e: IOException) {
                if (e is HttpLimits.TooBig) { part.delete(); throw e }
                if (e is NoRoom || cancelled() || ++tries > 5 || e.message?.contains("still recording") == true) throw e
                Thread.sleep(2000)            // Wi-Fi hiccup: try again from where it stopped
            }
        }
        // Exactly the size the clip stated, and an AVI file: anything else is not kept as a video
        val head = ByteArray(12)
        val headOk = runCatching { RandomAccessFile(part, "r").use { it.readFully(head) }; true }.getOrDefault(false)
        if (part.length() != completeTotal || avi && (!headOk || !HttpLimits.looksLikeAvi(head))) {
            part.delete()
            throw IOException("The downloaded file is incomplete or damaged; download it again")
        }
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) throw IOException("Couldn't save the file")
    }

    /** Copies at most [limit] bytes: never more than the clip said it would send. */
    private fun copy(inp: InputStream, out: RandomAccessFile, limit: Long, cancelled: () -> Boolean, got: (Int) -> Unit) {
        val buf = ByteArray(256 * 1024)
        var left = limit
        while (left > 0) {                   // (anything past the stated length is never read or written)
            if (cancelled()) throw IOException("Cancelled")
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) return
            out.write(buf, 0, n)
            left -= n
            got(n)
        }
    }
}

/**
 * Live video from the clip: one JPEG after another (MJPEG) on port 82, each with the time it was taken.
 * Calls onFrame on this (background) thread until stopped or the connection ends.
 */
class LiveStream(private val ctx: Context) {
    @Volatile private var response: ClipHttp.Response? = null
    @Volatile private var stopped = false

    /** Reads until [stop] (also one from before this was called) or an error. */
    fun run(onFrame: (ByteArray, Int, Long) -> Unit) {
        if (stopped) return
        val ip = AppState.clipIp.value
        try {
            val r = ClipHttp.request(ctx, ip, 82, "GET", ClipVideos.streamPath(), readMs = 10_000)
            response = r
            if (stopped) return
            if (r.code != 200) throw IOException("The clip answered ${r.code}")
            val inp = r.body
            var buf = ByteArray(256 * 1024)
            while (!stopped) {
                // Part headers, up to the blank line
                var len = -1
                var ts = 0L
                while (true) {
                    val line = ClipHttp.readLine(inp) ?: throw IOException("Stream ended")
                    if (line.isEmpty()) { if (len >= 0) break else continue }
                    val c = line.indexOf(':')
                    if (c < 0) continue
                    when (line.substring(0, c).trim().lowercase()) {
                        "content-length" -> len = HttpLimits.parseContentLength(line.substring(c + 1))?.toInt() ?: -1
                        "x-timestamp" -> ts = line.substring(c + 1).trim().toLongOrNull() ?: 0L
                    }
                }
                if (len > HttpLimits.MAX_LIVE_FRAME) throw IOException("A live frame of $len bytes was refused")
                if (len > buf.size) buf = ByteArray(len)
                var got = 0
                while (got < len) {
                    val n = inp.read(buf, got, len - got)
                    if (n < 0) throw IOException("Stream ended")
                    got += n
                }
                onFrame(buf, len, if (ts != 0L) ts else System.nanoTime() / 1000)
            }
        } finally {
            response?.close()
            response = null
        }
    }

    fun stop() {
        stopped = true
        response?.close()
    }
}
