package com.kotobalens.video

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Everything on the clip's microSD card, for the card explorer: folders, files, deleting, and one file's bytes.
 * Goes over the clip's Wi-Fi page like [ClipVideos]. A clip with firmware before 2.0.151 doesn't know folders;
 * then only its videos are listed ([Listing.old]).
 */
object ClipFiles {
    const val VIDEOS = "/video"
    /** Photos kept while the phone was away; the clip sends them by itself and then deletes them. */
    const val WAITING = "/kotoba"

    data class Entry(val name: String, val path: String, val folder: Boolean, val bytes: Long = 0, val time: Long = 0,
                     val video: ClipVideos.Item? = null) {
        private val ext get() = name.substringAfterLast('.', "").lowercase()
        val isPhoto get() = !folder && ext in setOf("jpg", "jpeg")
        /** When it was made, in milliseconds; 0 if the clip didn't know the time. */
        val takenAt: Long get() = video?.takenAt?.takeIf { it > 0 }
            // A waiting photo's name starts with its time
            ?: (if (path.startsWith("$WAITING/")) Regex("^(\\d{10})_").find(name)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) else null)
                ?.takeIf { it > EPOCH_OK }
            ?: (time * 1000).takeIf { it > EPOCH_OK } ?: 0L
        val canDelete get() = !folder && video?.busy != true && !path.startsWith("$WAITING/")

        companion object { fun of(v: ClipVideos.Item) = Entry(v.name, join(VIDEOS, v.name), false, v.bytes, 0, v) }
    }

    enum class State { OK, NO_CARD, BUSY, GONE }

    data class Listing(val state: State, val entries: List<Entry> = emptyList(), val freeMb: Long = -1, val recording: Boolean = false,
                       val more: Boolean = false, val old: Boolean = false)

    /** Before 2017 the clip's clock wasn't set (files then say 1980 or 1970). */
    private const val EPOCH_OK = 1_500_000_000_000L

    fun join(folder: String, name: String) = if (folder == "/") "/$name" else "$folder/$name"
    fun parent(path: String) = path.substringBeforeLast('/', "").ifEmpty { "/" }

    /** Percent-encodes everything but plain letters, digits and - _ . ~ (the clip decodes it). */
    fun encode(path: String): String = buildString {
        for (b in path.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xFF).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-_.~") append(c) else append("%%%02X".format(b.toInt() and 0xFF))
        }
    }

    fun list(ctx: Context, folder: String): Listing {
        if (!ClipVideos.ready()) throw IOException("The clip isn't on Wi-Fi")
        return ClipVideos.oneAtATime {
            val (code, body) = ClipHttp.get(ctx, ClipVideos.ip(), ClipVideos.port, "/api/dir?k=${ClipVideos.key()}&p=${encode(folder)}", readMs = 40_000)
            when (code) {
                200 -> parse(folder, String(body))
                404 -> null
                else -> throw IOException("The clip answered $code")
            }
        } ?: fromVideos(ClipVideos.list(ctx))
    }

    /** Reads the clip's answer. Entries that make no sense are left out rather than failing the whole list. */
    fun parse(folder: String, json: String): Listing {
        val o = JSONObject(json)
        if (!o.optBoolean("card", true)) return Listing(State.NO_CARD)
        if (o.optBoolean("busy")) return Listing(State.BUSY)
        if (o.optBoolean("gone")) return Listing(State.GONE)
        val a = o.optJSONArray("files")
        val list = (0 until (a?.length() ?: 0)).mapNotNull { i ->
            val f = a!!.optJSONObject(i) ?: return@mapNotNull null
            val name = f.optString("n")
            if (name.isEmpty() || '/' in name) return@mapNotNull null
            val video = if (f.has("w")) ClipVideos.Item(name, f.optLong("b"), f.optDouble("s", 0.0), f.optDouble("f", 0.0), f.optInt("w"),
                f.optInt("h"), f.optBoolean("busy")) else null
            Entry(name, join(folder, name), f.optInt("d") == 1, f.optLong("b"), f.optLong("t"), video)
        }
        return Listing(State.OK, sorted(list), o.optLong("free", -1), o.optBoolean("rec"), o.optBoolean("more"))
    }

    private fun fromVideos(l: ClipVideos.Listing) = Listing(
        if (!l.card) State.NO_CARD else if (l.busy) State.BUSY else State.OK,
        sorted(l.files.map { Entry(it.name, join(VIDEOS, it.name), false, it.bytes, 0, it) }), l.freeMb, l.recording, old = true)

    /** Folders first, then the newest files. */
    private fun sorted(l: List<Entry>) = l.sortedWith(compareByDescending<Entry> { it.folder }
        .thenByDescending { if (it.folder) 0L else it.takenAt }.thenBy { it.name.lowercase() })

    /** Where a file is fetched from. The clip's own videos use the address every firmware knows. */
    fun address(e: Entry) = if (e.video != null) "/v/${e.name}?k=${ClipVideos.key()}" else "/api/file?k=${ClipVideos.key()}&p=${encode(e.path)}"

    /** Null if it's gone, otherwise why not. */
    fun delete(ctx: Context, e: Entry): String? {
        if (e.video != null) return if (ClipVideos.delete(ctx, e.name)) null.also { VideoJobs.forgetPart(ctx, e.name) } else "Couldn't delete it. The clip may be busy; try again."
        val code = runCatching { ClipHttp.request(ctx, ClipVideos.ip(), ClipVideos.port, "POST", "/api/remove?k=${ClipVideos.key()}&p=${encode(e.path)}").use { it.code } }.getOrDefault(0)
        return when (code) {
            200 -> null.also { VideoJobs.forgetPart(ctx, e.name) }
            404 -> "It isn't on the card any more."
            409 -> "The clip is using this file right now."
            else -> "Couldn't delete it. The clip may be busy; try again."
        }
    }

    /** A file's address and port for reading it right away: the fast server's if the clip has one. */
    private fun direct(e: Entry) = if (FastFiles.available()) FastFiles.port to FastFiles.address(e.path)
        else ClipVideos.port to "/api/file?k=${ClipVideos.key()}&p=${encode(e.path)}"

    fun photo(ctx: Context, e: Entry): ByteArray {
        val (port, at) = direct(e)
        val (code, body) = try { ClipHttp.get(ctx, ClipVideos.ip(), port, at, max = HttpLimits.MAX_CLIP_PHOTO) }
            catch (x: java.net.ConnectException) { if (port == ClipVideos.port) throw x; FastFiles.missing(); return photo(ctx, e) }
        if (code != 200) throw IOException(if (code == 404) "It isn't on the card any more" else "The clip answered $code")
        if (!HttpLimits.looksLikeJpeg(body)) throw IOException("This photo is damaged")
        return body
    }

    // ---- Small pictures of the videos: their first frame, kept in the app's cache
    private const val THUMB_BYTES = 10_000_000L
    private fun thumbFile(ctx: Context, e: Entry) = File(File(ctx.cacheDir, "clipthumbs").apply { mkdirs() }, "${e.name}_${e.bytes}.jpg")

    fun cachedThumb(ctx: Context, e: Entry): File? = thumbFile(ctx, e).takeIf { it.length() > 0 }

    /** Fetches only the start of the video, up to its first frame. Null if that can't be had. */
    fun fetchThumb(ctx: Context, e: Entry): File? {
        val v = e.video ?: return null
        val want = if (v.width > 1000) 400_000L else 140_000L
        val (port, at) = direct(e)
        val head = ClipHttp.request(ctx, ClipVideos.ip(), port, "GET", at,
            mapOf("Range" to "bytes=0-${want - 1}"), readMs = 8000).use { r ->
            val len = r.length ?: return null
            if (r.code != 206 && r.code != 200 || len < 0) return null
            HttpLimits.readBody(r.body, minOf(len, want), want)
        }
        val (off, n) = firstFrame(head) ?: return null
        val out = thumbFile(ctx, e)
        // Shrunk before it's kept: a full frame for every row would fill the cache
        val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = if (v.width > 1000) 8 else 4 }
        val bmp = android.graphics.BitmapFactory.decodeByteArray(head, off, n, o) ?: return null
        val part = File(out.path + ".part")
        part.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        if (!part.renameTo(out)) return null
        com.kotobalens.data.CacheDir.prune(out.parentFile!!, THUMB_BYTES, keep = out)          // (the oldest go: they were never cleared)
        return out
    }

    /** The first whole JPEG in the start of an AVI: where it begins and its size. */
    fun firstFrame(b: ByteArray): Pair<Int, Int>? {
        if (!HttpLimits.looksLikeAvi(b)) return null
        fun u32(p: Int) = (0..3).fold(0L) { s, i -> s or ((b[p + i].toLong() and 0xFF) shl (8 * i)) }
        fun tag(p: Int) = String(b, p, 4, Charsets.ISO_8859_1)
        var p = 12
        while (p + 12 <= b.size) {
            val id = tag(p); val size = u32(p + 4)
            if (id == "LIST" && tag(p + 8) == "movi") { p += 12; continue }
            if (id == "00dc" && size > 0) {
                if (p + 8 + size > b.size) return null
                return (p + 8) to size.toInt()
            }
            val next = p + 8 + size + (size and 1)
            if (next > b.size) return null
            p = next.toInt()
        }
        return null
    }
}
