package com.kotobalens.video

import android.content.Context
import android.graphics.Bitmap
import java.io.File

/**
 * AI frame generation: makes the pictures between two video frames with RIFE 4.6 (a frame
 * interpolation network), on the phone's GPU through ncnn and Vulkan. Used to smooth videos to 60 fps.
 */
class FrameGen private constructor(private var handle: Long) : AutoCloseable {
    val usesGpu: Boolean get() = handle != 0L && nativeUsesGpu(handle)

    /** Fills `out` with the picture at time t (0..1) between a and b. All three: ARGB_8888, same size. */
    fun interpolate(a: Bitmap, b: Bitmap, t: Float, out: Bitmap): Boolean =
        handle != 0L && nativeInterpolate(handle, a, b, t, out) == 0

    override fun close() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0
    }

    companion object {
        private const val MODEL = "rife-v4.6"

        @Volatile private var loaded: Boolean? = null

        private fun loadLibrary(): Boolean = loaded ?: runCatching { System.loadLibrary("framegen"); true }
            .getOrDefault(false).also { loaded = it }

        /** True if this app build includes frame generation. */
        fun available(ctx: Context): Boolean =
            loadLibrary() && runCatching { ctx.assets.list(MODEL)?.contains("flownet.bin") == true }.getOrDefault(false)

        /** Loads the network (a second or two the first time). Null if it can't run on this phone. */
        fun open(ctx: Context, gpu: Boolean = true): FrameGen? {
            if (!available(ctx)) return null
            val dir = File(ctx.filesDir, MODEL)
            dir.mkdirs()
            for (name in listOf("flownet.param", "flownet.bin")) {
                val f = File(dir, name)
                val asset = runCatching { ctx.assets.openFd("$MODEL/$name").length }.getOrDefault(-1L)
                if (!f.exists() || (asset > 0 && f.length() != asset)) {
                    ctx.assets.open("$MODEL/$name").use { i -> f.outputStream().use { i.copyTo(it) } }
                }
            }
            val h = runCatching { nativeCreate(dir.absolutePath, gpu, 4) }.getOrDefault(0L)
            return if (h != 0L) FrameGen(h) else null
        }

        @JvmStatic private external fun nativeCreate(dir: String, gpu: Boolean, threads: Int): Long
        @JvmStatic private external fun nativeUsesGpu(h: Long): Boolean
        @JvmStatic private external fun nativeInterpolate(h: Long, a: Bitmap, b: Bitmap, t: Float, out: Bitmap): Int
        @JvmStatic private external fun nativeDestroy(h: Long)
    }
}
