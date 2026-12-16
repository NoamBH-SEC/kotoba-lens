package com.kotobalens.privacy

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** The result of blurring: the photo to use, or why there is none. */
sealed class BlurResult {
    /** Safe to use: faces pixelated ([faces] > 0), or none found (the original, unchanged). */
    class Ok(val jpeg: ByteArray, val faces: Int) : BlurResult()
    /** The photo couldn't be checked or blurred. With Blur faces on it must not be sent, shown or saved. */
    class Failed(val reason: String) : BlurResult()
}

/**
 * Blurs faces in a photo before it's sent anywhere or saved (Settings > Privacy > Blur faces).
 * Face detection runs on the phone with ML Kit; nothing leaves the phone to find the faces.
 *
 * It fails closed: if the photo can't be decoded, detection fails or the result can't be encoded, the caller
 * gets [BlurResult.Failed], never the unblurred original. Only one bitmap is made (decoded mutable, pixelated
 * in place), and it is recycled on every path.
 */
object FaceBlur {
    private val detector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f).build())
    }

    suspend fun blur(jpeg: ByteArray): BlurResult = withContext(Dispatchers.Default) {
        blurWith(
            jpeg,
            decode = { bytes ->
                val o = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            },
            detect = { bmp -> Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0))).map { it.boundingBox } },
            pixelate = { bmp, faces -> pixelateInPlace(bmp, faces) },
            encode = { bmp ->
                ByteArrayOutputStream().use { bos -> if (bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos)) bos.toByteArray() else null }
            },
            release = { it.recycle() },
        )
    }

    /**
     * The fail-closed rules, separate from Android's bitmap classes so they can be unit tested. [release] is
     * called exactly once for every image [decode] returned, whatever happens.
     */
    fun <I : Any> blurWith(
        jpeg: ByteArray,
        decode: (ByteArray) -> I?,
        detect: (I) -> List<Rect>,
        pixelate: (I, List<Rect>) -> Unit,
        encode: (I) -> ByteArray?,
        release: (I) -> Unit,
    ): BlurResult {
        val img = try {
            decode(jpeg)
        } catch (e: Exception) {
            return BlurResult.Failed("the photo couldn't be decoded (${e.javaClass.simpleName})")
        } catch (e: OutOfMemoryError) {
            return BlurResult.Failed("not enough memory to decode the photo")
        } ?: return BlurResult.Failed("the photo couldn't be decoded")
        try {
            val faces = detect(img)
            if (faces.isEmpty()) return BlurResult.Ok(jpeg, 0)   // nothing to hide: the original is fine
            pixelate(img, faces)
            val out = encode(img) ?: return BlurResult.Failed("the blurred photo couldn't be saved as JPEG")
            return BlurResult.Ok(out, faces.size)
        } catch (e: Exception) {
            return BlurResult.Failed("face detection failed (${e.javaClass.simpleName})")
        } catch (e: OutOfMemoryError) {
            return BlurResult.Failed("not enough memory to blur the photo")
        } finally {
            release(img)
        }
    }

    /** Pixelates each face (with a margin) straight into [bmp]: no extra bitmaps, one pixel buffer reused. */
    private fun pixelateInPlace(bmp: Bitmap, faces: List<Rect>) {
        var buf = IntArray(0)
        for (f in faces) {
            val r = Pixelate.padded(f.left, f.top, f.right, f.bottom, bmp.width, bmp.height) ?: continue
            val w = r[2] - r[0]; val h = r[3] - r[1]
            if (buf.size < w * h) buf = IntArray(w * h)
            bmp.getPixels(buf, 0, w, r[0], r[1], w, h)
            Pixelate.blocks(buf, w, h, Pixelate.BLOCKS)
            bmp.setPixels(buf, 0, w, r[0], r[1], w, h)
        }
    }
}

/** The pixelation itself, on plain ARGB pixel arrays (unit tested). */
object Pixelate {
    /** Blocks across the shorter side of a face: few enough that a face can't be recognised. */
    const val BLOCKS = 6

    /** A face box grown by a quarter on each side and clipped to the picture, as [l, t, r, b]; null if too small. */
    fun padded(l: Int, t: Int, r: Int, b: Int, width: Int, height: Int): IntArray? {
        val padX = (r - l) / 4; val padY = (b - t) / 4
        val out = intArrayOf((l - padX).coerceAtLeast(0), (t - padY).coerceAtLeast(0),
            (r + padX).coerceAtMost(width), (b + padY).coerceAtMost(height))
        return if (out[2] - out[0] < 4 || out[3] - out[1] < 4) null else out
    }

    /** Replaces each block of [px] (w x h, ARGB) with its average colour, [blocks] blocks across the shorter side. */
    fun blocks(px: IntArray, w: Int, h: Int, blocks: Int) {
        val size = maxOf(1, (minOf(w, h) + blocks - 1) / blocks)
        var by = 0
        while (by < h) {
            val bh = minOf(size, h - by)
            var bx = 0
            while (bx < w) {
                val bw = minOf(size, w - bx)
                var a = 0L; var rr = 0L; var g = 0L; var bb = 0L
                for (y in by until by + bh) for (x in bx until bx + bw) {
                    val c = px[y * w + x]
                    a += (c ushr 24) and 0xFF; rr += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; bb += c and 0xFF
                }
                val n = (bw * bh).toLong()
                val avg = ((a / n).toInt() shl 24) or ((rr / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (bb / n).toInt()
                for (y in by until by + bh) java.util.Arrays.fill(px, y * w + bx, y * w + bx + bw, avg)
                bx += size
            }
            by += size
        }
    }
}
