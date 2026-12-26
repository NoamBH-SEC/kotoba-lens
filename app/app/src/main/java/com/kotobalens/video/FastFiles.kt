package com.kotobalens.video

import android.content.Context
import com.kotobalens.AppState
import com.kotobalens.ota.Updater
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The clip's fast file server (port 83, firmware 2.0.152 and later). One connection to the clip is slow whatever the
 * Wi-Fi, because it can only have a few KB on its way at a time, so a file is fetched in parts over several at once.
 */
object FastFiles {
    /** (Changed only by tests, which stand in for the clip.) */
    @Volatile internal var port = 83
    const val UNIT = 2 * 1024 * 1024
    const val LANES = 4
    private const val GIVE_UP_S = 60                 // nothing at all for this long: it failed
    private const val KEEP_FREE = 50_000_000L       // don't fill the phone to the last byte

    /**
     * How many videos are playing straight from the clip and need more of it right now: a download then leaves most of
     * the Wi-Fi to them. One that is paused, or has enough ahead, doesn't count.
     */
    val watching = AtomicInteger(0)
    /** How many downloads are running. */
    val downloads = AtomicInteger(0)

    fun available() = Updater.newer(AppState.clipFirmware.value, "2.0.151") && System.nanoTime() / 1_000_000 > missingUntil

    /** The clip should have it but didn't answer there (it didn't start, short of memory): the slow way for a while. */
    fun missing() { missingUntil = System.nanoTime() / 1_000_000 + 120_000; AppState.log("The clip's fast file server didn't answer; using the slow way") }
    @Volatile private var missingUntil = Long.MIN_VALUE

    fun address(path: String) = "/file?k=${ClipVideos.key()}&p=${ClipFiles.encode(path)}"

    /** Won't get better by trying again. */
    class Final(message: String) : IOException(message)
    /** The fast server can't be reached at all: use the clip's ordinary page. */
    class NotThere : IOException("The clip's fast file server didn't answer")

    internal fun explain(code: Int): IOException = when (code) {
        404 -> Final("It isn't on the card any more")
        409 -> Final("The clip is still recording this video")
        403 -> IOException("The clip refused. Reconnect it and try again.")       // (its key changes when it rejoins the Wi-Fi: the next try has the new one)
        503 -> IOException("The clip's memory card is busy, or isn't in")
        else -> IOException("The clip answered $code")
    }

    /**
     * How much of every part of a file is here, also kept in a small file beside it, so a download that stopped goes on
     * with only what's missing. Starts over if it belongs to a file of another size.
     */
    internal class Parts(dest: File, val total: Long) {
        val data = File(dest.path + ".parts")
        private val list = File(dest.path + ".have")
        val count = ((total + UNIT - 1) / UNIT).toInt()
        private val here = IntArray(count)
        private val taken = BooleanArray(count)

        init {
            val b = if (data.length() == total) runCatching { java.nio.ByteBuffer.wrap(list.readBytes()) }.getOrNull() else null
            val mine = b != null && b.limit() >= 8 && b.getLong() == total
            if (mine && b!!.remaining() == 4 * count) for (i in 0 until count) here[i] = b.getInt().coerceIn(0, size(i).toInt())
            else {
                // (up to 2.0.156 there was one byte for each part: all here, or not)
                val old = mine && b!!.remaining() == count
                if (old) for (i in 0 until count) here[i] = if (b!!.get() == 1.toByte()) size(i).toInt() else 0
                else { delete(); RandomAccessFile(data, "rw").use { it.setLength(total) } }
                list.writeBytes(java.nio.ByteBuffer.allocate(8 + 4 * count).putLong(total).also { o -> here.forEach { o.putInt(it) } }.array())
            }
        }

        fun size(i: Int) = minOf(UNIT.toLong(), total - i.toLong() * UNIT)
        @Synchronized fun here(i: Int) = here[i].toLong()
        @Synchronized fun have() = here.sumOf { it.toLong() }
        @Synchronized fun all() = (0 until count).all { here[it].toLong() == size(it) }
        /** The next part that nobody is fetching, or -1. Whoever takes one gives it back, finished or not. */
        @Synchronized fun take(): Int { for (i in 0 until count) if (!taken[i] && here[i] < size(i)) { taken[i] = true; return i }; return -1 }
        @Synchronized fun giveBack(i: Int) { taken[i] = false }
        /** The first [bytes] of the part are written. */
        @Synchronized fun got(i: Int, bytes: Long) {
            here[i] = bytes.toInt()
            RandomAccessFile(list, "rw").use { it.seek(8L + 4 * i); it.writeInt(here[i]) }
        }
        fun delete() { data.delete(); list.delete() }
        fun forget() { list.delete() }
    }

    /**
     * Fetches [path] (its size is [bytes]) into [dest]. progress(bytes here, total) is called from several threads,
     * one at a time, and every second even if nothing came. A finished video must start like an AVI ([avi]).
     */
    fun download(ctx: Context, path: String, bytes: Long, dest: File, cancelled: () -> Boolean, avi: Boolean, progress: (Long, Long) -> Unit) {
        if (bytes > HttpLimits.MAX_VIDEO) throw HttpLimits.TooBig("The file is $bytes bytes; at most ${HttpLimits.MAX_VIDEO} are accepted")
        if (bytes <= 0) throw Final("This file is empty")
        File(dest.path + ".part").delete()                    // (left by an older version, or by the slow way)
        val parts = Parts(dest, bytes)                        // (takes up no space until something is written into it)
        val gate = Any()
        var have = parts.have()
        val room = dest.absoluteFile.parentFile?.usableSpace ?: Long.MAX_VALUE
        if (room < bytes - have + KEEP_FREE) throw Final("Not enough space on the phone: this needs ${(bytes - have) / 1_000_000} MB")
        val failed = AtomicReference<IOException>()
        val misses = AtomicInteger(0)
        val lastCame = java.util.concurrent.atomic.AtomicLong(System.nanoTime())     // when anything last came over
        val everAnswered = java.util.concurrent.atomic.AtomicBoolean(have > 0)
        progress(have, bytes)
        fun stop() = cancelled() || failed.get() != null
        fun yields(lane: Int) = lane > 0 && watching.get() > 0

        /** Gets the rest of a part. Returns early, leaving it to whoever is free, when a video being watched needs the Wi-Fi. */
        fun fetch(i: Int, lane: Int, file: RandomAccessFile, buf: ByteArray) {
            val start = i.toLong() * UNIT
            val size = parts.size(i)
            var got = parts.here(i)
            var kept = got
            try {
                while (got < size && !yields(lane)) {
                    if (stop()) throw IOException("Cancelled")
                    try {
                        ClipHttp.request(ctx, ClipVideos.ip(), port, "GET", address(path),
                            mapOf("Range" to "bytes=${start + got}-${start + size - 1}"), readMs = 10_000).use { r ->
                            everAnswered.set(true)
                            if (r.code != 206) throw explain(r.code)
                            val (a, b, t) = HttpLimits.parseContentRange(r.header("content-range")) ?: throw IOException("The clip sent a bad Content-Range")
                            if (t != bytes) throw Final("This file changed on the card. Refresh the list and try again.")
                            if (a != start + got || b != start + size - 1) throw IOException("The clip sent another part of the file")
                            while (got < size && !yields(lane)) {
                                if (stop()) throw IOException("Cancelled")
                                val n = r.body.read(buf, 0, minOf(buf.size.toLong(), size - got).toInt())
                                if (n < 0) throw IOException("Connection dropped")
                                file.seek(start + got); file.write(buf, 0, n)
                                got += n
                                lastCame.set(System.nanoTime())
                                if (got - kept >= 512 * 1024) { parts.got(i, got); kept = got }
                                synchronized(gate) { have += n; progress(have, bytes) }
                            }
                        }
                    } catch (e: IOException) {
                        if (stop() || e is Final) throw e
                        if (!everAnswered.get() && e is java.net.ConnectException) { missing(); throw NotThere() }
                        val m = misses.incrementAndGet()
                        if (m == 1 || m == 10 || m % 50 == 0) AppState.log("Download: connection trouble, trying again ($m so far): $e")
                        if (System.nanoTime() - lastCame.get() > GIVE_UP_S * 1_000_000_000L) {
                            if (e is java.net.SocketException || e is java.net.SocketTimeoutException) throw IOException("The clip stopped answering")
                            throw e
                        }
                        Thread.sleep(1500)                    // a Wi-Fi hiccup: go on from where it stopped
                    }
                }
            } finally {
                if (got > kept) parts.got(i, got)
                parts.giveBack(i)
            }
        }

        downloads.incrementAndGet()
        try {
            val lanes = (0 until minOf(LANES, parts.count)).map { lane ->
                Thread({
                    try {
                        RandomAccessFile(parts.data, "rw").use { f ->
                            val buf = ByteArray(128 * 1024)
                            // Until everything is here, not just until nothing is left to take: another lane may give its part back
                            while (!stop() && !parts.all()) {
                                val i = if (yields(lane)) -1 else parts.take()
                                if (i < 0) Thread.sleep(200) else fetch(i, lane, f, buf)
                            }
                        }
                    } catch (e: Exception) { if (!cancelled()) failed.compareAndSet(null, e as? IOException ?: IOException(e.toString())) }
                }, "clip-file-$lane").apply { start() }
            }
            try {
                for (l in lanes) while (l.isAlive) { l.join(1000); if (l.isAlive) synchronized(gate) { progress(have, bytes) } }
            } catch (e: InterruptedException) { failed.compareAndSet(null, IOException("Stopped")); throw e }
        } finally { downloads.decrementAndGet() }
        if (cancelled()) throw IOException("Cancelled")
        failed.get()?.let { throw it }
        if (!parts.all()) throw IOException("The download didn't finish; try again")
        val head = ByteArray(12)
        val ok = !avi || runCatching { RandomAccessFile(parts.data, "r").use { it.readFully(head) }; true }.getOrDefault(false) && HttpLimits.looksLikeAvi(head)
        if (!ok || parts.data.length() != bytes) { parts.delete(); throw IOException("The downloaded file is damaged; download it again") }
        if (dest.exists()) dest.delete()
        if (!parts.data.renameTo(dest)) throw IOException("Couldn't save the file")
        parts.forget()
    }
}

/**
 * Asks Android to keep the phone's Wi-Fi awake while something comes over from the clip: asleep, it answers late, and
 * the clip can't send more until it does.
 */
object FastWifi {
    private var users = 0
    private var lock: android.net.wifi.WifiManager.WifiLock? = null

    @Synchronized fun hold(ctx: Context) {
        if (users++ > 0) return
        runCatching {
            val wm = ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return
            @Suppress("DEPRECATION")
            val mode = if (android.os.Build.VERSION.SDK_INT >= 34) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
            lock = wm.createWifiLock(mode, "KotobaLens:files").apply { setReferenceCounted(false); acquire() }
        }
    }

    @Synchronized fun release() {
        if (users == 0 || --users > 0) return
        runCatching { lock?.release() }
        lock = null
    }
}
