package com.kotobalens.ai

import android.graphics.Bitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.kotobalens.AppState

/**
 * Offline AI: Gemini Nano, the small model built into the Galaxy S25+ (through Google's ML Kit).
 * It runs on the phone itself, so it needs no internet and no SD card.
 * Android only lets an app use it while the app is open on screen, so offline narration
 * works only with the app open (turn on "Keep screen on" on the Home screen).
 */
class OfflineAi {
    private val model by lazy { Generation.getClient() }

    /** True if the app is open on screen, which Android requires for the built-in model. */
    fun appOnScreen(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    /** "ready", "download" (can be downloaded), "downloading" or "unavailable". */
    suspend fun status(): String = try {
        when (model.checkStatus()) {
            FeatureStatus.AVAILABLE -> "ready"
            FeatureStatus.DOWNLOADABLE -> "download"
            FeatureStatus.DOWNLOADING -> "downloading"
            else -> "unavailable"
        }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: Exception) {
        "unavailable"
    }

    /** Downloads the built-in model (Google does this once; it may take a few minutes on Wi-Fi). */
    suspend fun download(onText: (String) -> Unit) {
        try {
            model.download().collect { st ->
                when (st) {
                    is DownloadStatus.DownloadStarted -> onText("Download started")
                    is DownloadStatus.DownloadProgress -> onText("Downloaded ${st.totalBytesDownloaded / 1_000_000} MB")
                    is DownloadStatus.DownloadFailed -> onText("Download failed: ${st.e.message}")
                    else -> onText("Offline model ready")
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            onText("Download failed: ${e.message}")
        }
    }

    /** Returns the model's text, or "" if it failed. */
    suspend fun run(prompt: String, jpeg: ByteArray?): String {
        if (!appOnScreen()) {
            AppState.log("Offline AI needs the app open on screen")
            return ""
        }
        // The on-device model works on small pictures: decoded at reduced size, not as a full-size bitmap
        val bmp: Bitmap? = jpeg?.let { runCatching { com.kotobalens.ui.Decode.bounded(it, MAX_SIDE) }.getOrNull() }
        return try {
            val req = if (bmp != null)
                generateContentRequest(ImagePart(bmp), TextPart(prompt)) { temperature = 0.4f }
            else
                generateContentRequest(TextPart(prompt)) { temperature = 0.4f }
            val r = model.generateContent(req)
            r.candidates.firstOrNull()?.text ?: ""
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppState.log("Offline AI failed: ${e.message}")
            ""
        } finally {
            bmp?.recycle()
        }
    }

    private companion object {
        const val MAX_SIDE = 1024
    }
}
