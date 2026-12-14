package com.kotobalens.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Small pictures for lists, the way image libraries such as Glide and Coil do it: decoded off the main
 * thread, only as big as they're shown (not the full photo), kept in a memory cache of fixed size (older
 * ones are dropped), and saved as small files in the app's cache folder so the next time is quick. Android
 * may empty that folder whenever it likes; they're simply made again.
 */
object Thumbs {
    private const val MAX_PX = 320                      // longest side: sharp at list sizes on a 3x screen
    private val mem = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 2   // RGB_565
    }

    fun load(ctx: Context, photo: File): ImageBitmap? {
        val key = photo.path + ":" + photo.lastModified()
        mem.get(key)?.let { return it }
        if (!photo.exists()) return null
        val dir = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
        if (!pruned) { pruned = true; prune(dir) }
        val small = File(dir, photo.name.substringBeforeLast('.') + "_" + photo.lastModified() + ".jpg")
        val bmp = (if (small.exists()) decode(small, MAX_PX) else null) ?: decode(photo, MAX_PX)?.also { b ->
            runCatching { small.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
        } ?: return null
        val img = bmp.asImageBitmap()
        mem.put(key, img)
        return img
    }

    private fun decode(f: File, maxPx: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565      // half the memory; fine for photos
        }) ?: return null
        val scale = maxPx.toFloat() / maxOf(b.width, b.height)
        if (scale >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1),
            (b.height * scale).toInt().coerceAtLeast(1), true).also { if (it !== b) b.recycle() }
    }.getOrNull()

    @Volatile private var pruned = false

    /** Keeps the small files under 40 MB, dropping the least recently made first. */
    private fun prune(dir: File) = runCatching {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return@runCatching
        var total = 0L
        for (f in files) { total += f.length(); if (total > 40_000_000L) f.delete() }
    }

    /** Frees the memory cache (Android asks when memory runs low). */
    fun trim() = mem.evictAll()
}

/** A list-sized picture of `photo`, loaded in the background (null until it's ready, or if there's none). */
@Composable
fun rememberThumb(photo: File?): State<ImageBitmap?> {
    val ctx = LocalContext.current
    return produceState<ImageBitmap?>(null, photo?.path) {
        value = photo?.let { withContext(Dispatchers.IO) { Thumbs.load(ctx.applicationContext, it) } }
    }
}
