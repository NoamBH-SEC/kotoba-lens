package com.kotobalens.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/** File helpers for the app's own data: whole-file replacement that can't leave a half-written file, and tail reads. */
object TextFiles {
    /**
     * Replaces [f] with [bytes]: written to a temporary file next to it, flushed to the disk, then renamed over
     * it (a rename within one folder is atomic). A crash or full disk leaves either the old file or the new one.
     */
    fun writeAtomically(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            FileOutputStream(tmp).use { o -> o.write(bytes); o.fd.sync() }
            if (!tmp.renameTo(f)) throw IOException("Couldn't replace ${f.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    fun writeAtomically(f: File, text: String) = writeAtomically(f, text.toByteArray(Charsets.UTF_8))

    /**
     * The last [n] lines of a UTF-8 text file, read from the end in blocks: a long file costs only the bytes of
     * those lines, and never more than [maxBytes] (older lines past that are left out). A final newline doesn't
     * count as an empty last line.
     */
    fun tailLines(f: File, n: Int, maxBytes: Int = 1 shl 20): List<String> {
        if (n <= 0 || !f.exists()) return emptyList()
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            var start = len
            var found = 0
            var atLineStart = false
            val block = ByteArray(8192)
            // Walk back until the line break before the n-th last line is found, the start, or maxBytes
            search@ while (start > 0 && len - start < maxBytes) {
                val step = minOf(block.size.toLong(), start, maxBytes - (len - start)).toInt()
                start -= step
                raf.seek(start); raf.readFully(block, 0, step)
                for (i in step - 1 downTo 0) {
                    // (the break that ends the last line isn't a line of its own)
                    if (block[i] == '\n'.code.toByte() && start + i != len - 1 && ++found == n) {
                        start += i + 1; atLineStart = true; break@search
                    }
                }
            }
            if (start == 0L) atLineStart = true
            val bytes = ByteArray((len - start).toInt())
            raf.seek(start); raf.readFully(bytes)
            var lines = String(bytes, Charsets.UTF_8).split('\n')
            if (lines.last().isEmpty()) lines = lines.dropLast(1)
            // Stopped at maxBytes in the middle of a line: that piece is left out
            if (!atLineStart && !startsAtLine(raf, start)) lines = lines.drop(1)
            return lines.takeLast(n)
        }
    }

    private fun startsAtLine(raf: RandomAccessFile, pos: Long): Boolean {
        if (pos == 0L) return true
        raf.seek(pos - 1)
        return raf.read() == '\n'.code
    }
}
