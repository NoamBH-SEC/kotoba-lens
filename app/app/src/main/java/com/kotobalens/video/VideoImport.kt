package com.kotobalens.video

import java.io.File
import java.io.InputStream

/** Adding a clip video from the phone's files ("On this phone"). */
object VideoImport {
    /** The copied file isn't a video the app can read. */
    class NotAVideo : Exception()

    /**
     * Copies a video into [dir] under a name nothing there has yet. It's copied under a temporary name and looked at first,
     * so a file that isn't a clip video, or a full disk, never touches the videos already there.
     */
    fun add(dir: File, wanted: String, open: () -> InputStream): File {
        val tmp = File.createTempFile("import", ".tmp", dir)
        try {
            open().use { i -> tmp.outputStream().use { i.copyTo(it) } }
            try { AviFile.open(tmp) } catch (e: Exception) { throw NotAVideo() }
            return synchronized(this) {
                val f = freeName(dir, wanted)
                if (!tmp.renameTo(f)) throw java.io.IOException("couldn't save it")
                f
            }
        } finally { tmp.delete() }
    }

    /** "REC_1.avi", or "REC_1 (2).avi" if there is one already. */
    private fun freeName(dir: File, wanted: String): File {
        val clean = wanted.replace(Regex("[^A-Za-z0-9_.-]"), "_").trimStart('.')
        val base = (if (clean.endsWith(".avi", true)) clean.dropLast(4) else clean).ifEmpty { "imported" }
        return generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) "$base.avi" else "$base ($it).avi") }.first { !it.exists() }
    }
}
