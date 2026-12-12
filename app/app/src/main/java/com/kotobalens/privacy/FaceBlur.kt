package com.kotobalens.privacy

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.kotobalens.AppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Blurs faces in a photo before it's sent anywhere or saved (Settings > Privacy > Blur faces).
 * Face detection runs on the phone with ML Kit; nothing leaves the phone to find the faces.
 */
object FaceBlur {
    private val detector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f).build())
    }

    /** Returns the photo with faces pixelated, or the original if there are none (or detection fails). */
    suspend fun blur(jpeg: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        try {
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@withContext jpeg
            val faces = Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0)))
            if (faces.isEmpty()) return@withContext jpeg
            val out = bmp.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(out)
            val paint = Paint().apply { isFilterBitmap = false }
            for (f in faces) {
                val b = f.boundingBox
                val padX = b.width() / 4; val padY = b.height() / 4
                val r = Rect((b.left - padX).coerceAtLeast(0), (b.top - padY).coerceAtLeast(0),
                    (b.right + padX).coerceAtMost(out.width), (b.bottom + padY).coerceAtMost(out.height))
                if (r.width() < 4 || r.height() < 4) continue
                val part = Bitmap.createBitmap(out, r.left, r.top, r.width(), r.height())
                val tiny = Bitmap.createScaledBitmap(part, 6.coerceAtMost(r.width()), 6.coerceAtMost(r.height()), true)
                canvas.drawBitmap(Bitmap.createScaledBitmap(tiny, r.width(), r.height(), false), null, r, paint)
            }
            val bos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, 85, bos)
            AppState.log("Blurred ${faces.size} face(s)")
            bos.toByteArray()
        } catch (e: Exception) {
            AppState.log("Face blur failed: ${e.message}")
            jpeg
        }
    }
}
