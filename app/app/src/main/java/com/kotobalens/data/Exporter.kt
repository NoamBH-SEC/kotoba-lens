package com.kotobalens.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Copies photos, history and videos out of the app into the phone's Gallery and Downloads. */
object Exporter {
    private val nameFmt = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)

    /** Opens a new file in a public folder: Pictures/Kotoba Lens, Movies/Kotoba Lens or Download. */
    private fun create(ctx: Context, collection: String, name: String, mime: String, taken: Long = 0): Pair<Uri, OutputStream>? {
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
                if (taken > 0 && collection != "downloads") put(MediaStore.MediaColumns.DATE_TAKEN, taken)
            }
            val item = ctx.contentResolver.insert(uri, v) ?: return null
            val os = ctx.contentResolver.openOutputStream(item) ?: return null
            return item to os
        }
        // Older Android: the app's own folder on the phone's storage
        val dir = ctx.getExternalFilesDir(when (collection) {
            "pictures" -> Environment.DIRECTORY_PICTURES; "movies" -> Environment.DIRECTORY_MOVIES
            else -> Environment.DIRECTORY_DOWNLOADS
        }) ?: return null
        val f = File(dir, name)
        return Uri.fromFile(f) to f.outputStream()
    }

    /** Saves photos to the Gallery (Pictures/Kotoba Lens). Returns how many. */
    fun toGallery(ctx: Context, photos: List<Pair<File, Long>>, progress: (Int) -> Unit): Int {
        var n = 0
        for ((f, time) in photos) {
            val (_, os) = create(ctx, "pictures", "KotobaLens_${nameFmt.format(Date(time))}.jpg", "image/jpeg", time) ?: continue
            os.use { o -> f.inputStream().use { it.copyTo(o) } }
            n++
            progress(n)
        }
        return n
    }

    /** One ZIP in Downloads with the photos and the history lines (as JSON lines). Returns its name, or null. */
    fun toZip(ctx: Context, label: String, photos: List<Pair<File, Long>>, history: List<Entry>, progress: (Int) -> Unit): String? {
        val name = "KotobaLens_$label.zip"
        val (_, os) = create(ctx, "downloads", name, "application/zip") ?: return null
        ZipOutputStream(os.buffered()).use { zip ->
            if (history.isNotEmpty()) {
                zip.putNextEntry(ZipEntry("history.jsonl"))
                for (e in history) zip.write((e.toJson().toString() + "\n").toByteArray())
                zip.closeEntry()
            }
            var n = 0
            for ((f, time) in photos) {
                zip.putNextEntry(ZipEntry("photos/${nameFmt.format(Date(time))}.jpg"))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                n++
                progress(n)
            }
        }
        return name
    }

    /** Copies a finished video into Movies/Kotoba Lens. Returns its address for opening or sharing. */
    fun videoToMovies(ctx: Context, video: File, label: String): Uri? {
        val (uri, os) = create(ctx, "movies", "KotobaLens_timelapse_$label.mp4", "video/mp4") ?: return null
        os.use { o -> video.inputStream().use { it.copyTo(o) } }
        return uri
    }
}
