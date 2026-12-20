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
        val small = File(dir, photo.name.substringBeforeLast('.') + "_" + photo.lastModified() + ".jpg")
        val bmp = (if (small.exists()) decode(small, MAX_PX) else null) ?: decode(photo, MAX_PX)?.also { b ->
            // Written whole or not at all, so a half-written file is never shown as a grey picture
            runCatching {
                val buf = java.io.ByteArrayOutputStream()
                b.compress(Bitmap.CompressFormat.JPEG, 85, buf)
                com.kotobalens.data.TextFiles.writeAtomically(small, buf.toByteArray())
            }
            // Pruned when the app starts and then every so often (not just once), so it stays bounded
            if (made.incrementAndGet() % PRUNE_EVERY == 1) runCatching { com.kotobalens.data.CacheDir.prune(dir, MAX_BYTES, keep = small) }
        } ?: return null
        val img = bmp.asImageBitmap()
        mem.put(key, img)
        return img
    }

    private fun decode(f: File, maxPx: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = Decode.sampleSize(o.outWidth, o.outHeight, maxPx)
            inPreferredConfig = Bitmap.Config.RGB_565      // half the memory; fine for photos
        }) ?: return null
        val scale = maxPx.toFloat() / maxOf(b.width, b.height)
        if (scale >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1),
            (b.height * scale).toInt().coerceAtLeast(1), true).also { if (it !== b) b.recycle() }
    }.getOrNull()

    /** The small files are kept under 40 MB, the least recently made dropped first. */
    private const val MAX_BYTES = 40_000_000L
    private const val PRUNE_EVERY = 50
    private val made = java.util.concurrent.atomic.AtomicInteger(0)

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
