package com.kotobalens.video

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The biggest frame or sound chunk accepted from a file (a 1080p JPEG is well under 1 MB). */
private const val MAX_CHUNK = 4_000_000
/** The biggest index read into memory (16 bytes per entry: about 2 million chunks, hours of video). */
private const val MAX_INDEX = 32L * 1024 * 1024
/** At most this many frames and sound chunks are listed (a crafted file can't make the list exhaust memory). */
private const val MAX_ENTRIES = 2_000_000
/** Largest picture side accepted from a header. */
private const val MAX_SIDE = 8192
/** Header lists nest two deep in a real AVI; deeper nesting is a damaged or crafted file. */
private const val MAX_DEPTH = 4

/**
 * The clip's video files: AVI with MJPEG frames and 16 kHz mono sound (see firmware/KotobaLens/avi.h).
 * An empty video chunk means "show the previous frame again", so time stays right when frames were skipped.
 */
class AviFile private constructor(
    val file: File,
    val width: Int,
    val height: Int,
    /** Frames per second of the slots (rate / scale). */
    val fps: Double,
    /** Every video slot in order: file offset of the JPEG and its size (0 = repeat the previous frame). */
    val slots: List<Pair<Long, Int>>,
    /** Sound chunks in order: file offset and size. */
    val sound: List<Pair<Long, Int>>,
    val soundRate: Int,
) {
    val seconds: Double get() = if (fps > 0) slots.size / fps else 0.0
    val realFrames: Int get() = slots.count { it.second > 0 }

    companion object {
        /** Reads the layout of an AVI file. Works without the index too (a recording cut short by a power cut). */
        fun open(file: File): AviFile {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                fun u32(pos: Long): Long { raf.seek(pos); val b = ByteArray(4); raf.readFully(b); return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL }
                fun tag(pos: Long): String { raf.seek(pos); val b = ByteArray(4); raf.readFully(b); return String(b, Charsets.ISO_8859_1) }
                if (len < 64 || tag(0) != "RIFF" || tag(8) != "AVI ") throw IllegalArgumentException("Not an AVI file")
                var width = 0; var height = 0; var rate = 0L; var scale = 1L; var soundRate = 16000
                var moviStart = -1L; var moviEnd = len; var idxStart = -1L; var idxLen = 0L
                var streamType = ""
                // Walk the top-level chunks and the header lists. Every field is read only if its chunk is big
                // enough to hold it, and nothing outside the file is ever read.
                fun walk(start: Long, end: Long, depth: Int) {
                    if (depth > MAX_DEPTH) throw IllegalArgumentException("Damaged AVI header")
                    var p = start
                    while (p + 8 <= end) {
                        val id = tag(p); val size = u32(p + 4)
                        val data = p + 8
                        val dataEnd = minOf(end, data + size)
                        fun has(n: Int) = data + n <= dataEnd
                        when (id) {
                            "LIST" -> if (has(4)) {
                                val kind = tag(data)
                                if (kind == "movi") { moviStart = data; moviEnd = minOf(len, data + size) }
                                else walk(data + 4, dataEnd, depth + 1)
                            }
                            "avih" -> if (has(40)) { width = u32(data + 32).toInt(); height = u32(data + 36).toInt() }
                            "strh" -> if (has(28)) {
                                streamType = tag(data)
                                if (streamType == "vids") { scale = u32(data + 20); rate = u32(data + 24) }
                            }
                            "strf" -> if (streamType == "auds" && has(8)) soundRate = u32(data + 4).toInt()
                            "idx1" -> { idxStart = data; idxLen = size }
                        }
                        if (id == "LIST" && size == 0L && moviStart == data) break   // cut short: 'movi' never got its size
                        p = data + size + (size and 1)
                    }
                }
                walk(12, len, 0)
                if (moviStart < 0) throw IllegalArgumentException("No video in this file")
                if (width !in 0..MAX_SIDE || height !in 0..MAX_SIDE) throw IllegalArgumentException("Damaged AVI header")
                if (soundRate !in 4000..48000) soundRate = 16000
                if (moviEnd <= moviStart + 4) moviEnd = len     // header never finished: read to the end
                val slots = ArrayList<Pair<Long, Int>>()
                val sound = ArrayList<Pair<Long, Int>>()
                fun full() = slots.size + sound.size >= MAX_ENTRIES
                if (idxStart > 0 && idxLen in 16..MAX_INDEX && idxStart + idxLen <= len) {
                    // The index: offsets are counted from the 'movi' tag
                    val buf = ByteArray(idxLen.toInt())
                    raf.seek(idxStart); raf.readFully(buf)
                    val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
                    var i = 0
                    while (i + 16 <= buf.size && !full()) {
                        val id = String(buf, i, 4, Charsets.ISO_8859_1)
                        val off = (bb.getInt(i + 8).toLong() and 0xFFFFFFFFL) + moviStart + 8   // past the chunk header
                        // A damaged index (power cut, bad card) must not point outside the file: such an entry
                        // becomes an empty slot (the previous frame is shown again) instead of a huge read
                        val raw = bb.getInt(i + 12)
                        val size = if (raw < 0 || raw > MAX_CHUNK || off + raw > len) 0 else raw
                        if (id.endsWith("dc") || id.endsWith("db")) slots += off to size
                        else if (id.endsWith("wb")) sound += off to size
                        i += 16
                    }
                } else {
                    // No index: read the chunks one after another
                    var p = moviStart + 4
                    while (p + 8 <= moviEnd && !full()) {
                        val id = tag(p); val size = u32(p + 4)
                        if (p + 8 + size > len) break
                        if (id == "LIST") { p += 12; continue }
                        val ok = size <= MAX_CHUNK
                        if (id.endsWith("dc") || id.endsWith("db")) slots += (p + 8) to (if (ok) size.toInt() else 0)
                        else if (id.endsWith("wb")) sound += (p + 8) to (if (ok) size.toInt() else 0)
                        p += 8 + size + (size and 1)
                    }
                }
                // A rate outside what a camera can do is a damaged header: fall back to the clip's usual 30
                val fps = (if (rate > 0 && scale > 0) rate.toDouble() / scale else 30.0).takeIf { it in 0.1..240.0 } ?: 30.0
                return AviFile(file, width, height, fps, slots, sound, soundRate)
            }
        }
    }
}

/**
 * Writes an AVI like the clip's, from JPEG frames with their times (the live view's "Record on phone").
 * No sound. Long gaps between frames become "repeat" entries so the timing stays right.
 */
class AviWriter(private val file: File, private val width: Int, private val height: Int, private val maxBytes: Long = MAX_BYTES) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw")
    private val index = java.io.ByteArrayOutputStream()
    private var moviBytes = 0L
    private var slots = 0
    private var maxChunk = 0
    private var t0 = -1L
    private var lastTs = 0L
    private var period = 0.0
    private var cal = 0
    private var calSum = 0L
    private var closed = false

    init {
        try { raf.setLength(0); raf.write(ByteArray(HDR)) } catch (e: Exception) { raf.close(); throw e }
    }

    val frames: Int get() = slots
    val bytes: Long get() = HDR + moviBytes

    /** The file can't take another frame: its offsets would no longer fit in the 32 bits an AVI has for them. */
    val full: Boolean @Synchronized get() = bytes + index.size() > maxBytes

    /** Adds one JPEG taken at tsUs (microseconds, any starting point). Fails if it can't be written; what's there stays good. */
    @Synchronized fun addFrame(jpeg: ByteArray, len: Int, tsUs: Long) {
        if (closed || full) return
        if (t0 < 0) { t0 = tsUs; lastTs = tsUs }
        else {
            val d = tsUs - lastTs
            lastTs = tsUs
            if (cal < 10) { calSum += d; if (++cal == 10) period = calSum / 10.0 }
            else if (d < period * 1.4) period = period * 0.95 + d * 0.05
            else if (d > period * 1.6) repeat(minOf(120, (d / period + 0.5).toInt() - 1)) { chunk(null, 0) }
        }
        chunk(jpeg, len)
    }

    private fun chunk(data: ByteArray?, len: Int) {
        val pad = len and 1
        val h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        h.put("00dc".toByteArray()); h.putInt(len)
        try {
            raf.write(h.array())
            if (data != null && len > 0) raf.write(data, 0, len)
            if (pad == 1) raf.write(0)
        } catch (e: java.io.IOException) {               // (the storage is full: take the half frame off again)
            runCatching { raf.setLength(bytes); raf.seek(bytes) }
            throw e
        }
        val e = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        e.put("00dc".toByteArray()); e.putInt(if (len > 0) 0x10 else 0); e.putInt((4 + moviBytes).toInt()); e.putInt(len)
        index.write(e.array())
        moviBytes += 8 + len + pad
        slots++
        if (len > maxChunk) maxChunk = len
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        val idx = index.toByteArray()
        val tag = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        tag.put("idx1".toByteArray()); tag.putInt(idx.size)
        // With no room left for the index the video is still good without it, as long as it gets its header
        val indexed = try { raf.write(tag.array()); raf.write(idx); true } catch (e: java.io.IOException) { runCatching { raf.setLength(bytes) }; false }
        val durMs = if (slots > 1 && lastTs > t0) ((lastTs - t0 + period) / 1000).toLong().coerceAtLeast(1) else 1L
        val rate = if (slots > 1) slots * 1000L else 30L
        val scale = if (slots > 1) durMs else 1L
        raf.use { it.seek(0); it.write(header(rate, scale, if (indexed) idx.size / 16 else 0)) }
    }

    /** The same 1024-byte header the clip writes (avi.h), with an empty sound stream. */
    private fun header(rate: Long, scale: Long, entries: Int): ByteArray {
        val b = ByteBuffer.allocate(HDR).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(s: String) { b.put(s.toByteArray(Charsets.ISO_8859_1)) }
        val idxBytes = if (entries > 0) 8 + entries * 16 else 0
        val usPerFrame = (scale * 1_000_000L / rate).toInt()
        val fpsInt = ((rate + scale / 2) / scale).toInt()
        tag("RIFF"); b.putInt((HDR - 8 + moviBytes + idxBytes).toInt()); tag("AVI ")
        val strlV = 4 + (8 + 56) + (8 + 40); val strlA = 4 + (8 + 56) + (8 + 18)
        tag("LIST"); b.putInt(4 + (8 + 56) + (8 + strlV) + (8 + strlA)); tag("hdrl")
        tag("avih"); b.putInt(56)
        b.putInt(usPerFrame); b.putInt(maxChunk * fpsInt); b.putInt(0); b.putInt(0x10); b.putInt(slots); b.putInt(0)
        b.putInt(2); b.putInt(maxChunk); b.putInt(width); b.putInt(height); repeat(4) { b.putInt(0) }
        tag("LIST"); b.putInt(strlV); tag("strl")
        tag("strh"); b.putInt(56)
        tag("vids"); tag("MJPG"); b.putInt(0); b.putInt(0); b.putInt(0); b.putInt(scale.toInt()); b.putInt(rate.toInt())
        b.putInt(0); b.putInt(slots); b.putInt(maxChunk); b.putInt(-1); b.putInt(0)
        b.putShort(0); b.putShort(0); b.putShort(width.toShort()); b.putShort(height.toShort())
        tag("strf"); b.putInt(40)
        b.putInt(40); b.putInt(width); b.putInt(height); b.putShort(1); b.putShort(24); tag("MJPG")
        b.putInt(width * height * 3); repeat(4) { b.putInt(0) }
        tag("LIST"); b.putInt(strlA); tag("strl")
        tag("strh"); b.putInt(56)
        tag("auds"); b.putInt(0); b.putInt(0); b.putInt(0); b.putInt(0); b.putInt(2); b.putInt(32000)
        b.putInt(0); b.putInt(0); b.putInt(4096); b.putInt(-1); b.putInt(2); repeat(4) { b.putShort(0) }
        tag("strf"); b.putInt(18)
        b.putShort(1); b.putShort(1); b.putInt(16000); b.putInt(32000); b.putShort(2); b.putShort(16); b.putShort(0)
        val used = b.position()
        tag("JUNK"); b.putInt(HDR - 12 - used - 8)
        b.position(HDR - 12)
        tag("LIST"); b.putInt((4 + moviBytes).toInt()); tag("movi")
        return b.array()
    }

    companion object {
        const val HDR = 1024
        /** Below the 2 GB some players stop at. */
        const val MAX_BYTES = 2_000_000_000L
    }
}
