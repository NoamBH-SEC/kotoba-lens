package com.kotobalens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import com.kotobalens.ui.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import java.io.File

/**
 * A photo shown large over the screen. Pinch to zoom, drag to move, double-tap to zoom in
 * or back. Tapping anywhere outside the photo (or Back) closes it.
 */
@Composable
fun PhotoViewer(file: File, onClose: () -> Unit) {
    // Big enough for the screen, without loading a full 3 MP photo at full size
    // Read in the background: null while loading, then the photo, or a failure if it's gone
    val loaded by androidx.compose.runtime.produceState<Result<androidx.compose.ui.graphics.ImageBitmap>?>(null, file.path) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1800) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })!!.asImageBitmap()
        } }
    }
    val photo = loaded?.getOrNull()
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        val noRipple = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.85f))
            .clickable(interactionSource = noRipple, indication = null, onClickLabel = "Close") { onClose() },
            contentAlignment = Alignment.Center) {
            if (photo != null) {
                // Pinch to zoom, drag to move; double-tap zooms in, or back to how it was (no rotating)
                var scale by remember { mutableStateOf(1f) }
                var pan by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                val gestures = androidx.compose.foundation.gestures.rememberTransformableState { zoom, move, _ ->
                    scale = (scale * zoom).coerceIn(1f, 8f)
                    pan = if (scale <= 1.01f) androidx.compose.ui.geometry.Offset.Zero else pan + move
                }
                Image(bitmap = photo, contentDescription = "Photo. Pinch to zoom, double-tap to zoom in or out.",
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().padding(K.s12)
                        .graphicsLayer {
                            scaleX = scale; scaleY = scale
                            translationX = pan.x; translationY = pan.y
                        }
                        .clip(K.control)
                        .transformable(gestures)
                        // A tap on the photo keeps it open; a double-tap zooms
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                if (scale > 1.01f) { scale = 1f; pan = androidx.compose.ui.geometry.Offset.Zero }
                                else scale = 2.5f
                            })
                        })
            }
            else if (loaded != null) Text("This photo isn't on the phone any more.", color = androidx.compose.ui.graphics.Color.White)
        }
    }
}
