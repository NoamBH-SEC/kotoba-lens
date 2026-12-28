package com.kotobalens.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Makes old photos smaller to save space. Each compressed photo gets a small tag written inside the
 * JPEG file itself (a comment), so it is never compressed a second time, even after a backup and
 * restore, and its file name (which History and flashcards point to) stays the same.
 */
object PhotoCompressor {
    private const val TAG = "KotobaLens-compressed"
    private val tagBytes = TAG.toByteArray()

    /** "gentle": up to 1600 px, quality 75. "strong": up to 1024 px, quality 55. */
    class Level(val maxSide: Int, val quality: Int)
    fun level(name: String) = if (name == "strong") Level(1024, 55) else Level(1600, 75)

    /** True if the photo already has the tag (looks only at the start of the file, where the tag goes). */
    fun isCompressed(f: File): Boolean = runCatching {
        val head = ByteArray(64)
        val n = f.inputStream().use { it.read(head) }
        n > 4 && head.copyOf(n).let { h -> indexOf(h, tagBytes) >= 0 }
    }.getOrDefault(false)

    class Result(val done: Int, val skipped: Int, val savedBytes: Long)

    /**
     * Compresses every untagged photo older than [olderThanDays]. Photos already tagged are skipped.
     * If compressing wouldn't make a photo smaller, the original is kept and just tagged.
     * [replace] puts the smaller one in its place, and says false if the photo has been deleted meanwhile.
     */
    fun compressOld(photos: List<File>, olderThanDays: Int, level: Level, replace: (File, ByteArray) -> Boolean, progress: (Int, Int) -> Unit): Result {
        val cutoff = System.currentTimeMillis() - olderThanDays * 86_400_000L
        val todo = photos.filter { f -> (f.name.removeSuffix(".jpg").toLongOrNull() ?: f.lastModified()) < cutoff }
            .filterNot { isCompressed(it) }
        var done = 0; var saved = 0L
        for ((i, f) in todo.withIndex()) {
            runCatching {
                val before = f.length()
                val original = f.readBytes()
                val smaller = recompress(original, level)
                val body = if (smaller != null && smaller.size < original.size) smaller else original
                val tagged = withTag(body) ?: return@runCatching
                if (replace(f, tagged)) { done++; saved += before - tagged.size }
            }
            progress(i + 1, todo.size)
        }
        return Result(done, photos.size - todo.size, saved)
    }

    /** How many photos older than [olderThanDays] aren't compressed yet. */
    fun countWaiting(photos: List<File>, olderThanDays: Int): Int {
        val cutoff = System.currentTimeMillis() - olderThanDays * 86_400_000L
        return photos.count { f -> (f.name.removeSuffix(".jpg").toLongOrNull() ?: f.lastModified()) < cutoff && !isCompressed(f) }
    }

    private fun recompress(jpeg: ByteArray, level: Level): ByteArray? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        if (o.outWidth <= 0) return null
        var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val side = maxOf(bmp.width, bmp.height)
        if (side > level.maxSide) {
            val k = level.maxSide.toFloat() / side
            val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true)
            bmp.recycle(); bmp = scaled
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, level.quality, out)
        bmp.recycle()
        return out.toByteArray()
    }

    /** Puts a JPEG comment (FF FE) with the tag right after the start marker (FF D8). */
    private fun withTag(jpeg: ByteArray): ByteArray? {
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
        val len = tagBytes.size + 2
        val seg = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte()) + tagBytes
        return jpeg.copyOfRange(0, 2) + seg + jpeg.copyOfRange(2, jpeg.size)
    }

    private fun indexOf(h: ByteArray, n: ByteArray): Int {
        outer@ for (i in 0..h.size - n.size) {
            for (j in n.indices) if (h[i + j] != n[j]) continue@outer
            return i
        }
        return -1
    }
}
