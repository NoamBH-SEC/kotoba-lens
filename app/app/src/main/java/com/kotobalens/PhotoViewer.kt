package com.kotobalens

import android.Manifest
import android.graphics.BitmapFactory
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kotobalens.AppState.Conn
import com.kotobalens.ui.*
import androidx.compose.material3.Icon
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import com.kotobalens.anki.AnkiExport
import com.kotobalens.audio.Say
import com.kotobalens.data.Card as FlashCard
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import com.kotobalens.features.Pipeline
import com.kotobalens.ota.Updater
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
