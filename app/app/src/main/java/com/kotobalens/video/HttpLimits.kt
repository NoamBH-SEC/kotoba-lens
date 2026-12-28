package com.kotobalens.video

import java.io.IOException
import java.io.InputStream

/**
 * Size and consistency checks for everything the app downloads over plain HTTP (the clip's photos, video list
 * and videos, and pictures from the web). No Android code, so they are unit tested. Nothing here trusts a
 * remote length: the limit is enforced while reading, and a body that doesn't match its stated length fails.
 */
object HttpLimits {
    /** A full-size photo from the clip over Wi-Fi (its largest JPEGs are about 1 MB). */
    const val MAX_CLIP_PHOTO = 8L * 1024 * 1024
    /** The clip's video list (300 files at most, about 100 bytes each). */
    const val MAX_LIST = 1L * 1024 * 1024
    /** One live-view frame (the clip's buffer is 420 KB). */
    const val MAX_LIVE_FRAME = 1L * 1024 * 1024
    /** The answer to a search (Wikimedia, Jisho). */
    const val MAX_SEARCH_ANSWER = 2L * 1024 * 1024
    /** A picture from the web for a flashcard. */
    const val MAX_WEB_PICTURE = 6L * 1024 * 1024
    /** A video file on the clip (the clip starts a new file before 3.6 GB; FAT32 stops at 4 GB). */
    const val MAX_VIDEO = 4L * 1024 * 1024 * 1024

    class TooBig(message: String) : IOException(message)

    /**
     * Reads the whole body: exactly [contentLength] bytes if it is known (>= 0), else until the end of the
     * stream. Fails if it is longer than [max], if a stated length is negative or over [max] (before anything
     * is allocated), or if the stream ends early.
     */
    fun readBody(inp: InputStream, contentLength: Long, max: Long): ByteArray {
        require(max in 0..Int.MAX_VALUE.toLong() - 8)
        if (contentLength > max) throw TooBig("The answer is $contentLength bytes; at most $max are accepted")
        if (contentLength >= 0) {
            val buf = ByteArray(contentLength.toInt())
            var got = 0
            while (got < buf.size) {
                val n = inp.read(buf, got, buf.size - got)
                if (n < 0) throw IOException("The answer ended after $got of $contentLength bytes")
                got += n
            }
            return buf
        }
        if (contentLength != -1L) throw IOException("Bad Content-Length")
        // No length given: read in steps, never past the limit
        val out = java.io.ByteArrayOutputStream()
        val step = ByteArray(16384)
        while (true) {
            val n = inp.read(step)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) throw TooBig("The answer is longer than $max bytes")
            out.write(step, 0, n)
        }
    }

    /** "Content-Length: 123" -> 123; missing -> -1; anything else (negative, not a number) -> null. */
    fun parseContentLength(v: String?): Long? {
        if (v == null) return -1
        val t = v.trim()
        if (t.isEmpty() || t.any { it !in '0'..'9' } || t.length > 18) return null
        return t.toLong()
    }

    /** "bytes 100-199/1000" -> (100, 199, 1000). Null if malformed or inconsistent. */
    fun parseContentRange(v: String?): Triple<Long, Long, Long>? {
        val m = Regex("""^\s*bytes\s+(\d{1,18})-(\d{1,18})/(\d{1,18})\s*$""").find(v ?: return null) ?: return null
        val (a, b, t) = m.destructured
        val start = a.toLong(); val end = b.toLong(); val total = t.toLong()
        if (start > end || end >= total) return null
        return Triple(start, end, total)
    }

    /**
     * Where a (possibly resumed) download continues, and its total size, from the answer to a request that asked
     * for bytes from [have] on. Throws if the answer doesn't fit: a 206 must start exactly at [have] and run to
     * the end of the file, a 200 is the whole file (start again from 0), anything else fails.
     * Returns (offset to write from, total size).
     */
    fun resumePlan(code: Int, have: Long, contentLength: Long?, contentRange: String?, max: Long): Pair<Long, Long> {
        if (contentLength == null) throw IOException("The clip sent a bad Content-Length")
        when (code) {
            206 -> {
                val (start, end, total) = parseContentRange(contentRange) ?: throw IOException("The clip sent a bad Content-Range")
                if (start != have) throw IOException("The clip resumed at $start, not at $have")
                if (end != total - 1) throw IOException("The clip sent only part of the rest of the file")
                if (contentLength >= 0 && contentLength != end - start + 1) throw IOException("Content-Length doesn't match Content-Range")
                if (total > max) throw TooBig("The file is $total bytes; at most $max are accepted")
                return start to total
            }
            200 -> {
                if (contentLength < 0) throw IOException("The clip didn't say how big the file is")
                if (contentLength > max) throw TooBig("The file is $contentLength bytes; at most $max are accepted")
                return 0L to contentLength
            }
            else -> throw IOException("The clip answered $code")
        }
    }

    /**
     * A JPEG starts with FF D8 FF. (Only the start is checked: some camera drivers leave padding after the end
     * marker. Whether the picture really decodes is checked when it is decoded.)
     */
    fun looksLikeJpeg(b: ByteArray, len: Int = b.size): Boolean =
        len >= 4 && len <= b.size && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()

    /** The first 12 bytes of an AVI file: "RIFF" size "AVI ". */
    fun looksLikeAvi(head: ByteArray): Boolean =
        head.size >= 12 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "AVI "
}
