package com.kotobalens.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Decoding photos no bigger than they are needed: a 4K photo for a 1600-pixel use is decoded at half size. */
object Decode {
    /**
     * The largest power-of-two step that still leaves the longest side at least [maxSide] (so the picture is
     * only ever scaled down afterwards, never up). 1 when the picture is already small enough or unreadable.
     */
    fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 1
        val side = maxOf(width, height)
        var sample = 1
        while (side / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    /** A photo file at a reduced size: its longest side is at least [atLeast] pixels, if the photo has that many. Null if it can't be read. */
    fun file(f: java.io.File, atLeast: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = sampleSize(o.outWidth, o.outHeight, atLeast); inPreferredConfig = config })
    }

    /**
     * A JPEG decoded with its longest side at most [maxSide] (decoded at a reduced size first, then scaled).
     * Null if it can't be decoded. The caller owns the result and should recycle it.
     */
    fun bounded(jpeg: ByteArray, maxSide: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply {
            inSampleSize = sampleSize(o.outWidth, o.outHeight, maxSide)
            inPreferredConfig = config
        }) ?: return null
        val side = maxOf(b.width, b.height)
        if (side <= maxSide) return b
        val scale = maxSide.toFloat() / side
        val small = Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1),
            (b.height * scale).toInt().coerceAtLeast(1), true)
        if (small !== b) b.recycle()
        return small
    }
}
