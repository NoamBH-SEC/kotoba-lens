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

    fun ip() = AppState.clipIp.value
    fun key() = AppState.clipPageKey.value
    fun ready() = AppState.clipWifi.value == "ready" && ip().isNotEmpty() && key().isNotEmpty()

    fun streamPath() = "/stream?k=${key()}"

    /** One list request at a time: the clip answers one at a time, so extra ones only queue up and time out. */
    private val listLock = java.util.concurrent.locks.ReentrantLock()

    fun list(ctx: Context): Listing {
        if (!ready()) throw IOException("The clip isn't on Wi-Fi")
        if (!listLock.tryLock(45, java.util.concurrent.TimeUnit.SECONDS)) throw IOException("Still waiting for the last list")
        try { return listNow(ctx) } finally { listLock.unlock() }
    }

    private fun listNow(ctx: Context): Listing {
        // The clip answers one request at a time on this port, so a download in progress delays the list
        val (code, body) = ClipHttp.get(ctx, ip(), 81, "/api/list?k=${key()}", readMs = 40_000)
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
        ClipHttp.request(ctx, ip(), 81, "POST", "/del?k=${key()}&n=$name").use { it.code == 200 }
    }.getOrDefault(false)

    /**
     * Downloads a video into `dest`, carrying on from where an earlier try stopped (dest + ".part").
     * progress(bytes so far, total)
     */
    fun download(ctx: Context, name: String, dest: File, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val part = File(dest.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        var tries = 0
        while (true) {
            try {
                val headers = if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap()
                ClipHttp.request(ctx, ip(), 81, "GET", "/v/$name?k=${key()}", headers, readMs = 20_000).use { r ->
                    if (r.code == 409) throw IOException("The clip is still recording this video")
                    if (r.code != 200 && r.code != 206) throw IOException("The clip answered ${r.code}")
                    if (r.code == 200) have = 0
                    val total = if (r.code == 206) r.header("content-range")?.substringAfterLast('/')?.toLongOrNull() ?: -1
                                else r.length
                    RandomAccessFile(part, "rw").use { out ->
                        out.setLength(have); out.seek(have)
                        copy(r.body, out, cancelled) { have += it; progress(have, total) }
                    }
                    if (total > 0 && have < total) throw IOException("Connection dropped")
                }
                break
            } catch (e: IOException) {
                if (cancelled() || ++tries > 5 || e.message?.contains("still recording") == true) throw e
                Thread.sleep(2000)            // Wi-Fi hiccup: try again from where it stopped
            }
        }
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) throw IOException("Couldn't save the file")
    }

    private fun copy(inp: InputStream, out: RandomAccessFile, cancelled: () -> Boolean, got: (Int) -> Unit) {
        val buf = ByteArray(256 * 1024)
        while (true) {
            if (cancelled()) throw IOException("Cancelled")
            val n = inp.read(buf)
            if (n < 0) return
            out.write(buf, 0, n)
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
    @Volatile var running = false
        private set

    fun run(onFrame: (ByteArray, Int, Long) -> Unit) {
        val ip = AppState.clipIp.value
        running = true
        try {
            val r = ClipHttp.request(ctx, ip, 82, "GET", ClipVideos.streamPath(), readMs = 10_000)
            response = r
            if (r.code != 200) throw IOException("The clip answered ${r.code}")
            val inp = r.body
            var buf = ByteArray(256 * 1024)
            while (running) {
                // Part headers, up to the blank line
                var len = -1
                var ts = 0L
                while (true) {
                    val line = ClipHttp.readLine(inp) ?: throw IOException("Stream ended")
                    if (line.isEmpty()) { if (len >= 0) break else continue }
                    val c = line.indexOf(':')
                    if (c < 0) continue
                    when (line.substring(0, c).trim().lowercase()) {
                        "content-length" -> len = line.substring(c + 1).trim().toIntOrNull() ?: -1
                        "x-timestamp" -> ts = line.substring(c + 1).trim().toLongOrNull() ?: 0L
                    }
                }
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
            running = false
            response?.close()
            response = null
        }
    }

    fun stop() {
        running = false
        response?.close()
    }
}
