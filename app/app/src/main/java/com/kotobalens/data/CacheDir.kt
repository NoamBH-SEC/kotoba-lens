package com.kotobalens.data

import java.io.File

/** Size limits for the app's own caches (spoken sentences, list pictures). */
object CacheDir {
    /**
     * Deletes the least recently used files in [dir] (by modification time; readers touch a file when they
     * use it) until the folder holds at most [maxBytes]. [keep] is never deleted (the file just written).
     * Leftover temporary files from an interrupted write are removed too. Returns how many files went.
     */
    fun prune(dir: File, maxBytes: Long, keep: File? = null): Int {
        val files = dir.listFiles()?.filter { it.isFile } ?: return 0
        var removed = 0
        val live = ArrayList<File>()
        for (f in files) {
            if (f.name.endsWith(".tmp") && f.lastModified() < System.currentTimeMillis() - 60_000) {
                if (f.delete()) removed++
            } else live += f
        }
        var total = 0L
        // Newest first; the one being kept counts first so it is never what tips the total over
        val ordered = live.sortedWith(compareByDescending<File> { it == keep }.thenByDescending { it.lastModified() })
        for (f in ordered) {
            total += f.length()
            if (total > maxBytes && f != keep && f.delete()) removed++
        }
        return removed
    }
}
