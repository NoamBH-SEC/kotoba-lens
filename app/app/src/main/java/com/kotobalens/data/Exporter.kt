package com.kotobalens.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Copies photos, history and videos out of the app into the phone's Gallery and Downloads. */
object Exporter {
    private val nameFmt get() = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)   // not thread-safe: one per use

    /**
     * One file being written to a public folder. It stays invisible to other apps (and to the Gallery) until
     * [commit]; [abort] removes whatever was written. So a failed or cancelled export never leaves a
     * half-written file behind.
     */
    interface Pending<U> {
        val out: OutputStream
        fun commit(): U
        fun abort()
    }

    /**
     * Runs [write] into [p], then publishes it. If [write] or the publish fails (or the coroutine/job is
     * cancelled by an exception), the partial file is removed and the error is passed on.
     */
    fun <U, T> writeAtomically(p: Pending<U>, write: (OutputStream) -> T): Pair<U, T> {
        var done = false
        try {
            val r = p.out.use { write(it) }
            val uri = p.commit()
            done = true
            return uri to r
        } finally {
            if (!done) runCatching { p.abort() }
        }
    }

    /** Opens a new, hidden file in a public folder: Pictures/Kotoba Lens, Movies/Kotoba Lens or Download. */
    private fun create(ctx: Context, collection: String, name: String, mime: String, taken: Long = 0): Pending<Uri>? {
        if (Build.VERSION.SDK_INT >= 29) {
            val (uri, dir) = when (collection) {
                "pictures" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES + "/Kotoba Lens"
                "movies" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES + "/Kotoba Lens"
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS
            }
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (taken > 0 && collection != "downloads") put(MediaStore.MediaColumns.DATE_TAKEN, taken)
            }
            val cr = ctx.contentResolver
            val item = cr.insert(uri, v) ?: return null
            val os = try { cr.openOutputStream(item) } catch (e: Exception) { null }
            if (os == null) { runCatching { cr.delete(item, null, null) }; return null }
            return object : Pending<Uri> {
                override val out: OutputStream = os
                override fun commit(): Uri {
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    if (cr.update(item, done, null, null) != 1) throw java.io.IOException("Couldn't finish saving $name")
                    return item
                }
                override fun abort() { cr.delete(item, null, null) }
            }
        }
        // Older Android: the app's own folder on the phone's storage. Written under a temporary name, renamed
        // when complete.
        val dir = ctx.getExternalFilesDir(when (collection) {
            "pictures" -> Environment.DIRECTORY_PICTURES; "movies" -> Environment.DIRECTORY_MOVIES
            else -> Environment.DIRECTORY_DOWNLOADS
        }) ?: return null
        val f = File(dir, name)
        val part = File(dir, "$name.part")
        val os = runCatching { part.outputStream() }.getOrNull() ?: return null
        return object : Pending<Uri> {
            override val out: OutputStream = os
            override fun commit(): Uri {
                if (f.exists()) f.delete()
                if (!part.renameTo(f)) throw java.io.IOException("Couldn't finish saving $name")
                // Videos are opened and shared by other apps, which need a content:// address
                return if (collection == "movies") FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f) else Uri.fromFile(f)
            }
            override fun abort() { part.delete() }
        }
    }

    /** Copies [file] into a public folder; nothing is left behind if it fails. */
    fun saveFile(ctx: Context, collection: String, file: File, name: String, mime: String, taken: Long = 0): Uri? {
        val p = create(ctx, collection, name, mime, taken) ?: return null
        return writeAtomically(p) { o -> file.inputStream().use { it.copyTo(o) } }.first
    }

    /** A name for each photo, by when it was taken. Two from the same second get different names. */
    internal fun photoNames(times: List<Long>): List<String> {
        val fmt = nameFmt; val used = HashSet<String>()
        return times.map { t ->
            val base = fmt.format(Date(t))
            var name = base; var n = 2
            while (!used.add(name)) name = "${base}_${n++}"
            name
        }
    }

    /** Saves photos to the Gallery (Pictures/Kotoba Lens). Returns how many. */
    fun toGallery(ctx: Context, photos: List<Pair<File, Long>>, progress: (Int) -> Unit): Int {
        var n = 0
        val names = photoNames(photos.map { it.second })
        for ((i, photo) in photos.withIndex()) {
            val (f, time) = photo
            val name = "KotobaLens_${names[i]}.jpg"
            val ok = runCatching { saveFile(ctx, "pictures", f, name, "image/jpeg", time) }.getOrNull() != null
            if (!ok) { com.kotobalens.AppState.log("Couldn't save ${f.name} to the Gallery"); continue }
            n++
            progress(n)
        }
        return n
    }

    /** One ZIP in Downloads with the photos and the history lines (as JSON lines). Returns its name, or null. */
    fun toZip(ctx: Context, label: String, photos: List<Pair<File, Long>>, history: List<Entry>, progress: (Int) -> Unit): String? {
        val name = "KotobaLens_$label.zip"
        val p = create(ctx, "downloads", name, "application/zip") ?: return null
        writeAtomically(p) { os -> writeZip(os, photos, history, progress) }
        return name
    }

    internal fun writeZip(os: OutputStream, photos: List<Pair<File, Long>>, history: List<Entry>, progress: (Int) -> Unit) {
        val zip = ZipOutputStream(os.buffered())
        if (history.isNotEmpty()) {
            zip.putNextEntry(ZipEntry("history.jsonl"))
            for (e in history) zip.write((e.toJson().toString() + "\n").toByteArray())
            zip.closeEntry()
        }
        val names = photoNames(photos.map { it.second })
        for ((i, photo) in photos.withIndex()) {
            zip.putNextEntry(ZipEntry("photos/${names[i]}.jpg"))
            photo.first.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
            progress(i + 1)
        }
        zip.close()   // writes the directory and frees the compressor; the stream underneath closes too
    }

    /** Copies a finished video into Movies/Kotoba Lens. Returns its address for opening or sharing. */
    fun videoToMovies(ctx: Context, video: File, label: String): Uri? {
        return runCatching { saveFile(ctx, "movies", video, "KotobaLens_timelapse_$label.mp4", "video/mp4") }.getOrNull()
    }
}
