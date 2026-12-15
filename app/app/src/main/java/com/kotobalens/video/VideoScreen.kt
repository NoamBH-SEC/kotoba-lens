package com.kotobalens.video

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.ble.Protocol
import com.kotobalens.service
import com.kotobalens.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Video: record on the clip's card, watch live, and turn recordings into 720p MP4s (optionally smoothed
 * to 60 fps with AI frames). Opened from the Clip tab. While this screen is open the clip stays on Wi-Fi
 * (your home Wi-Fi, or the phone's hotspot if you set it below), which the list and live view need.
 */
@Composable
fun VideoScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val scope = rememberCoroutineScope()
    val conn by AppState.conn.collectAsState()
    val mode by AppState.clipVideo.collectAsState()
    val recSec by AppState.clipVideoSec.collectAsState()
    val vfps by AppState.clipVideoFps.collectAsState()
    val drops by AppState.clipVideoDrops.collectAsState()
    val vsize by AppState.clipVideoSize.collectAsState()
    val camera by AppState.clipCamera.collectAsState()
    val freeMb by AppState.clipVideoFreeMb.collectAsState()
    val fast by AppState.clipSdFast.collectAsState()
    val voice by AppState.clipVoice.collectAsState()
    val sd by AppState.clipSdCard.collectAsState()
    val wifi by AppState.clipWifi.collectAsState()
    val ip by AppState.clipIp.collectAsState()
    val jobText by VideoJobs.progress.collectAsState()
    val jobFrac by VideoJobs.fraction.collectAsState()
    val current by VideoJobs.current.collectAsState()
    val lastMsg by VideoJobs.lastMessage.collectAsState()
    val changed by VideoJobs.changed.collectAsState()
    s.changes.collectAsState().value          // redraw when a setting changes
    val ready = conn == AppState.Conn.READY
    val recording = mode.startsWith("rec")

    var live by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf<ClipVideos.Listing?>(null) }
    var listMsg by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<ClipVideos.Item?>(null) }
    var making by remember { mutableStateOf<((Int) -> Unit)?>(null) }      // asks: as filmed, or smooth 60 fps
    var tick by remember { mutableStateOf(0) }
    val canSmooth = remember { FrameGen.available(ctx) }

    BackHandler { if (live) live = false else onBack() }

    // Keep the clip on Wi-Fi while this screen is open
    DisposableEffect(Unit) {
        service()?.wifi?.videoWanted = true
        service()?.pushClipConfig()
        onDispose { service()?.wifi?.videoWanted = false }
    }
    // Refresh the clip's file list now and then (and when Wi-Fi comes up)
    LaunchedEffect(wifi, changed, tick) {
        if (!ClipVideos.ready()) { listing = null; return@LaunchedEffect }
        listMsg = "Loading…"
        listing = withContext(Dispatchers.IO) { runCatching { ClipVideos.list(ctx) }.onFailure {
            listMsg = when (it) {
                is java.net.SocketTimeoutException -> "The clip didn't answer in time (it may be busy with a download, or a big card is being checked). Try Refresh in a moment."
                else -> it.message ?: "Couldn't load"
            }
            com.kotobalens.AppState.log("Video: the clip's list failed: $it")
        }.getOrNull() }
        if (listing != null) listMsg = ""
        if (listing?.busy == true) {
            // The clip is counting its card's free space, once after it starts: on a big card that can take a
            // minute. It answers at once meanwhile; ask again in a few seconds.
            listMsg = "The clip is checking its card (once after it starts; up to a minute on a big card). " +
                "The list appears by itself."
            kotlinx.coroutines.delay(5000)
            tick++
        }
    }
    // While recording, count the seconds between the clip's status updates
    var shownSec by remember { mutableStateOf(0) }
    LaunchedEffect(recSec, recording) {
        shownSec = recSec
        while (recording) { delay(1000); shownSec++ }
    }

    if (live) { LiveScreen(onClose = { live = false; tick++ }); return }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        TextButton(onClick = onBack, icon = KIcons.Back, modifier = Modifier.padding(top = K.s8)) { Text("Clip") }
        Text("Video", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = K.s8))
        Hint("The clip films 960×540 at about 35 frames a second with sound (its sensor's fast mode, full wide view). " +
            "The phone turns that into a sharp 720p MP4, and can smooth it to 60 fps with AI frames.")
        val joining by AppState.clipWifiNetwork.collectAsState()
        val vpn = remember(wifi) { ClipHttp.vpnOn(ctx) }
        SwitchRow("Clip Wi-Fi", if (s.clipWifi) (if (wifi == "unreachable" && vpn) "The clip joined \"$joining\" ($ip), " +
            "but a VPN is on on this phone (the key icon at the top) and it blocks the phone from reaching the clip. Turn " +
            "the VPN off, or in the VPN app allow local network (LAN) traffic or leave Kotoba Lens out. Samsung's Secure " +
            "Wi-Fi and ad blockers that work as a VPN count too." else wifiLine(wifi, ip, s, joining)) else "Off: the clip stays off Wi-Fi (saves battery). " +
            "Recording still works; the list, downloads and live view need Wi-Fi.", s.clipWifi) {
            s.clipWifi = it
            if (it) service()?.wifi?.retryNow() else service()?.wifi?.settingsChanged()
        }
        var tryMsg by remember { mutableStateOf("") }
        if (s.clipWifi && wifi in setOf("failed", "unreachable", "off", "no network saved") && ready)
            TextButton(onClick = {
                val w = service()?.wifi ?: return@TextButton
                tryMsg = "Trying…"
                scope.launch { tryMsg = w.retryAndExplain() }
            }) { Text(if (tryMsg == "Trying…") "Trying…" else "Try again now") }
        if (tryMsg.isNotEmpty() && tryMsg != "Trying…") Hint(tryMsg)

        // ---- Record on the clip's card
        Title("Record on the clip")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                Box(Modifier.size(10.dp).background(if (recording) K.Red else K.Solid, CircleShape))
                Text(if (recording) "Recording  ${clock(shownSec)}" else "Not recording", style = MaterialTheme.typography.titleSmall,
                    fontFamily = if (recording) FontFamily.Monospace else null)
            }
            if (recording) Hint("${vsize.replace('x', '×')} at ${"%.1f".format(vfps)} fps" +
                (if (drops > 0) " · $drops frames skipped (the card was slow)" else "") +
                (if (freeMb >= 0) " · ${"%.1f".format(freeMb / 1024.0)} GB free" else ""),
                Modifier.padding(top = K.s4))
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
                if (!recording) Button(onClick = { service()?.videoCommand(Protocol.VIDEO_START) }, enabled = ready) { Text("Start recording") }
                else OutlinedButton(onClick = { service()?.videoCommand(Protocol.VIDEO_STOP) }, danger = true) { Text("Stop") }
            }
            Hint(when {
                !ready -> "Connect the clip first (Home tab)."
                !sd -> "Needs a microSD card in the clip (up to 32 GB, FAT32)."
                else -> "Or press the clip's button 4 times to start and stop, even without the phone. " +
                    "A new file starts every ${s.videoSegMin} minutes." + if (!fast && camera.isNotEmpty()) " The card is in its slower " +
                    "mode, so some frames may be skipped; a different card may help." else ""
            }, Modifier.padding(top = K.s8))
        }

        // ---- Voice
        Title("Hi ESP (hands-free)")
        val phrases = "Say \"Hi ESP\", wait for the short rising beep, then a question or a command:\n" +
            "\"start recording\" / \"stop recording\": video\n\"pause\" / \"resume\": capturing\n" +
            "\"look now\": a new photo and sentence\n\"say that again\": repeat\n" +
            "Anything else is a question, answered through Where it plays. It stops listening when you stop speaking."
        SwitchRow("Listen for \"Hi ESP\"", when {
            !s.voiceCommands -> "The clip listens for the wake word itself; the phone (with internet) understands " +
                "what you say after it. Uses more battery.\n$phrases"
            voice == 1 -> phrases
            voice == 2 -> "The clip needs the \"Hi ESP\" model: install it below (it replaces the old voice command model)."
            voice == 5 -> "The speech model on the clip is incomplete: install it again below."
            voice == 3 -> "Not enough memory on the clip right now; trying again shortly."
            voice == 4 -> "Held back: the clip restarted while listening. Turn this off and on to try again (the activity log says why)."
            !ready -> "Starts when the clip connects."
            else -> "Starting…"
        }, s.voiceCommands, enabled = true) { s.voiceCommands = it; service()?.pushClipConfig() }
        // The "Hi ESP" model goes onto the clip over Wi-Fi (about 0.3 MB)
        // Only when the model is missing or incomplete (not after any restart: that isn't the model's fault)
        val modelMsg by AppState.speechModelMsg.collectAsState()
        val modelBusy by AppState.speechModelBusy.collectAsState()
        val proto by AppState.clipProto.collectAsState()
        val fwNow by AppState.clipFirmware.collectAsState()
        // Firmware 2.0.77 and later take the model over Wi-Fi (they report protocol 2 from 2.0.85 on)
        val canModel = proto >= 2 || (fwNow.isNotEmpty() && !com.kotobalens.ota.Updater.newer("2.0.77", fwNow))
        if (s.voiceCommands && (voice == 2 || voice == 5 || modelBusy)) {
            Button(onClick = { service()?.installSpeechModel() }, enabled = !modelBusy && ClipVideos.ready() && canModel,
                loading = modelBusy, modifier = Modifier.padding(top = K.s8)) {
                Text("Install the speech model")
            }
            Hint(when {
                modelMsg.isNotEmpty() -> modelMsg
                !canModel -> "Update the clip first (Clip tab → Updates): its firmware can't take the model over Wi-Fi."
                !ClipVideos.ready() -> "Needs the clip on Wi-Fi (Clip Wi-Fi above)."
                else -> "About 0.3 MB over Wi-Fi; the clip restarts when it's done."
            }, Modifier.padding(top = K.s4))
        }

        // ---- Live
        Title("Watch live")
        Hint("Live video over Wi-Fi, scaled up to your screen. You can save it on the phone as it plays.")
        Button(onClick = { live = true }, enabled = ClipVideos.ready(), modifier = Modifier.padding(top = K.s8)) { Text("Watch live") }

        // ---- Making MP4s
        Title("Make 720p videos")
        Hint("Make 720p keeps the clip's own frame rate. " + if (canSmooth) "When you make one, you can choose " +
            "Smooth 60 fps instead: AI (RIFE) makes the frames in between on the phone's GPU. It looks much smoother " +
            "when you walk or turn, but takes a few minutes per minute of video, and across a cut or a very fast turn " +
            "it shows the real frames instead of guessing." else "AI smoothing isn't in this build of the app.")
        if (current != null || jobText.isNotEmpty()) Panel(Modifier.padding(top = K.s8)) {
            Text(current?.label ?: "", style = MaterialTheme.typography.titleSmall)
            Text(jobText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = K.s4))
            LinearProgressIndicator(progress = { jobFrac }, modifier = Modifier.fillMaxWidth(), color = K.Accent, trackColor = K.ElementBg)
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                OutlinedButton(onClick = { VideoJobs.cancelCurrent() }) { Text("Stop this one") }
                if (VideoJobs.queue.isNotEmpty()) TextButton(onClick = { VideoJobs.cancelAll() }) { Text("Stop all (${VideoJobs.queue.size + 1})") }
            }
        }
        if (lastMsg.isNotEmpty() && current == null) Hint(lastMsg, Modifier.padding(top = K.s8))

        // ---- On the clip's card
        Title("On the clip's card")
        val l = listing
        when {
            !ClipVideos.ready() -> Hint("The list needs the clip on Wi-Fi. " + wifiLine(wifi, ip, s))
            l == null -> Hint(listMsg.ifEmpty { "Loading…" })
            l.busy -> Hint(listMsg)
            !l.card -> Hint("No microSD card in the clip.")
            l.files.isEmpty() -> Hint("No videos yet.")
            else -> {
                val done = s.videoDownloaded
                val got = l.files.count { it.name in done }
                Hint("${l.files.size} videos: $got downloaded, ${l.files.size - got} not yet" +
                    (if (l.freeMb >= 0) " · ${"%.1f".format(l.freeMb / 1024.0)} GB free" else "") +
                    ". Downloading runs at Wi-Fi speed (often 1 to 3 MB/s), so a 10-minute video takes a few minutes.")
                for (v in l.files) Panel(Modifier.padding(vertical = K.s4)) {
                    val downloaded = v.name in done
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                        Text(if (v.takenAt > 0) dateFmt.format(Date(v.takenAt)) else v.name, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f))
                        Text(if (v.busy) "Recording" else if (downloaded) "Downloaded" else "Not downloaded",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (v.busy) K.Red else if (downloaded) K.Green else K.Amber)
                    }
                    Text("${clock(v.seconds.toInt())} · ${mb(v.bytes)} · ${"%.0f".format(v.fps)} fps · ${v.width}×${v.height}",
                        style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                    if (!v.busy) Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                        Button(onClick = { making = { fps -> VideoJobs.add(ctx, VideoJobs.Job.FromClip(v, fps)) } }) { Text("Make 720p") }
                        OutlinedButton(onClick = { VideoJobs.add(ctx, VideoJobs.Job.Download(v)) }) { Text(if (downloaded) "Download again" else "Download") }
                        TextButton(onClick = { confirmDelete = v }) { Text("Delete") }
                    }
                }
            }
        }
        if (ClipVideos.ready()) TextButton(onClick = { tick++ }, modifier = Modifier.padding(top = K.s4)) { Text("Refresh") }

        // ---- On this phone
        val local = remember(changed, tick) { VideoJobs.phoneVideos(ctx) }
        val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch(Dispatchers.IO) {
                val name = (uri.lastPathSegment?.substringAfterLast('/') ?: "imported").replace(Regex("[^A-Za-z0-9_.-]"), "_")
                    .let { if (it.endsWith(".avi", true)) it else "$it.avi" }
                runCatching {
                    ctx.contentResolver.openInputStream(uri)!!.use { i -> File(VideoJobs.folder(ctx), name).outputStream().use { i.copyTo(it) } }
                    AviFile.open(File(VideoJobs.folder(ctx), name))
                }.onFailure { File(VideoJobs.folder(ctx), name).delete(); VideoJobs.lastMessage.value = "That isn't a clip video (AVI)." }
                VideoJobs.changed.value++
            }
        }
        Title("On this phone")
        if (local.isEmpty()) Hint("Videos downloaded from the clip (with Download) and live recordings appear here.")
        for (f in local) Panel(Modifier.padding(vertical = K.s4)) {
            val info = remember(f.path, f.length()) { runCatching { AviFile.open(f) }.getOrNull() }
            Text(f.name, style = MaterialTheme.typography.titleSmall)
            Text((info?.let { "${clock(it.seconds.toInt())} · ${"%.0f".format(it.fps)} fps · ${it.width}×${it.height} · " } ?: "") + mb(f.length()),
                style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                Button(onClick = { making = { fps -> VideoJobs.add(ctx, VideoJobs.Job.Convert(f, fps, f.lastModified())) } },
                    enabled = info != null) { Text("Make 720p") }
                OutlinedButton(onClick = {
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                    runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/x-msvideo")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share video")) }
                }) { Text("Share") }
                TextButton(onClick = { f.delete(); VideoJobs.changed.value++ }) { Text("Delete") }
            }
        }
        TextButton(onClick = { import.launch(arrayOf("video/*", "application/octet-stream")) }, modifier = Modifier.padding(top = K.s4)) {
            Text("Add a clip video from the phone's files")
        }

        // ---- Finished MP4s
        val made = remember(changed) { VideoJobs.made(ctx) }
        Title("Finished videos")
        if (made.isEmpty()) Hint("720p MP4s are saved to Movies/Kotoba Lens and listed here.")
        for (m in made.take(30)) Panel(Modifier.padding(vertical = K.s4)) {
            Text(m.name, style = MaterialTheme.typography.titleSmall)
            Text("${clock(m.seconds.toInt())} · ${"%.0f".format(m.fps)} fps" + if (m.smoothed) " · AI smoothed" else "",
                style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                OutlinedButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(m.uri), "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { VideoJobs.forget(ctx, m) }
                }) { Text("Play") }
                OutlinedButton(onClick = {
                    runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4")
                        .putExtra(Intent.EXTRA_STREAM, Uri.parse(m.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share video")) }
                }) { Text("Share") }
                TextButton(onClick = { VideoJobs.forget(ctx, m) }) { Text("Remove from list") }
            }
        }

        // ---- Settings
        Title("Video settings")
        VideoSizeChoice(s)
        FlipSwitches(s)
        Choice("Picture quality", listOf("16" to "Smaller files", "12" to "Normal", "9" to "Best"), s.videoQuality.toString()) {
            s.videoQuality = it.toInt(); service()?.pushClipConfig()
        }
        Hint("Best makes files about half again as big; on a slow card that can mean skipped frames.")
        SwitchRow("Keep the frame rate in dim light", "Indoors at night the picture gets darker and grainier instead of " +
            "dropping to half the frame rate. Takes effect at the next recording.", s.videoDim) { s.videoDim = it; service()?.pushClipConfig() }
        Choice("New file every", listOf("5" to "5 min", "10" to "10 min", "15" to "15 min"), s.videoSegMin.toString()) {
            s.videoSegMin = it.toInt(); service()?.pushClipConfig()
        }
        SwitchRow("Delete from the clip after downloading", "Frees the clip's card: once a video is fully on the phone " +
            "(its size checked), it's deleted from the clip. The phone then keeps the AVI under On this phone.",
            s.videoDeleteAfter) { s.videoDeleteAfter = it }
        SwitchRow("Keep the AVI after making the MP4", "Off: once the MP4 is saved, the downloaded AVI is deleted from the " +
            "phone (only while the clip still has its own copy).", s.videoKeepAvi) { s.videoKeepAvi = it }
        // One list of networks for the clip, the same as in Settings → The clip → Wi-Fi
        com.kotobalens.ClipNetworks(s)
        Spacer(Modifier.height(K.s32))
    }

    making?.let { go ->
        AlertDialog(
            onDismissRequest = { making = null },
            title = { Text("Make a 720p video") },
            text = { Text(if (canSmooth) "As filmed keeps the clip's frame rate (about 35 fps) and is quick. Smooth 60 fps adds " +
                "AI frames in between: smoother, but a few minutes per minute of video." else "Makes a 720p MP4 at the clip's frame rate.") },
            confirmButton = { Button(onClick = { making = null; go(0) }) { Text("As filmed") } },
            dismissButton = { if (canSmooth) OutlinedButton(onClick = { making = null; go(60) }) { Text("Smooth 60 fps") } },
        )
    }

    confirmDelete?.let { v ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete from the clip?") },
            text = { Text("${v.name} (${mb(v.bytes)}) is deleted from the clip's card. A copy you made on the phone stays.") },
            confirmButton = { OutlinedButton(onClick = {
                confirmDelete = null
                scope.launch(Dispatchers.IO) { ClipVideos.delete(ctx, v.name); tick++ }
            }, danger = true) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/** Full-screen live view, with "Record on phone". */
@Composable
private fun LiveScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember { LivePlayer(ctx).also { it.start() } }
    DisposableEffect(Unit) { onDispose { player.close() } }
    val status by player.status.collectAsState()
    val fps by player.fps.collectAsState()
    val size by player.size.collectAsState()
    val rec by player.recording.collectAsState()
    val recSec by player.recSeconds.collectAsState()
    val saved by player.saved.collectAsState()
    val s = Settings.get(ctx)
    var upscale by remember { mutableStateOf(s.liveUpscale) }
    s.changes.collectAsState().value
    LaunchedEffect(upscale) { player.upscale = upscale }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(K.s8), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, icon = KIcons.Close) { Text("Close") }
            Spacer(Modifier.weight(1f))
            Text(if (fps > 0) "$size · ${"%.0f".format(fps)} fps → screen" else "", style = MaterialTheme.typography.labelMedium,
                color = Color.White, fontFamily = FontFamily.Monospace)
        }
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
            AndroidView(factory = { c -> TextureView(c).apply { surfaceTextureListener = player } }, modifier = Modifier.fillMaxSize())
            if (status.isNotEmpty()) Text(status, color = Color.White, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(K.s16))
        }
        Column(Modifier.padding(K.s16)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Upscale to the screen", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Text(if (upscale) "Sharp GPU scaling to fill the width" else "Shown at its own size, pixel for pixel",
                        color = Color(0xFFB8C2D3), style = MaterialTheme.typography.bodySmall)
                }
                androidx.compose.material3.Switch(checked = upscale, onCheckedChange = { upscale = it; s.liveUpscale = it })
            }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
                VideoSizeChoice(s, dark = true)
            }
            FlipSwitches(s, dark = true)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8),
                modifier = Modifier.padding(top = K.s12)) {
                if (!rec) Button(onClick = { player.startRecording() }, enabled = fps > 0) { Text("Record on phone") }
                else OutlinedButton(onClick = { player.stopRecording() }, danger = true) { Text("Stop  ${clock(recSec)}") }
            }
            Text("A phone recording keeps the clip's own picture size whatever the switch says, has no sound (the clip's " +
                "own recordings do), and may skip frames when Wi-Fi is busy.", color = Color(0xFFB8C2D3),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = K.s8))
            saved?.let { f ->
                Text("Saved ${f.name}.", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = K.s12))
                Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                    Button(onClick = {
                        VideoJobs.add(ctx, VideoJobs.Job.Convert(f, 0, f.lastModified()))
                        player.saved.value = null
                    }) { Text("Make 720p") }
                    TextButton(onClick = { player.saved.value = null }) { Text("Later") }
                }
            }
        }
    }
}

/**
 * Flip the picture top to bottom and/or left to right (photos and video, set on the clip).
 * Both on is a half turn: the fix for a camera that sits upside down.
 */
@Composable
fun FlipSwitches(s: Settings, dark: Boolean = false) {
    s.changes.collectAsState().value
    for ((label, on, set) in listOf(
        Triple("Flip vertically (top to bottom)", s.flipVertical) { v: Boolean -> s.flipVertical = v },
        Triple("Flip horizontally (left to right)", s.flipHorizontal) { v: Boolean -> s.flipHorizontal = v })) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s4)) {
            Text(label, color = if (dark) Color.White else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            androidx.compose.material3.Switch(checked = on, onCheckedChange = { set(it); service()?.pushClipConfig() })
        }
    }
    Text("For photos and video. Upside down? Turn on both (a half turn). Writing reads backwards? " +
        "Change Flip horizontally.", style = MaterialTheme.typography.bodySmall,
        color = if (dark) Color(0xFFB8C2D3) else K.TextMuted)
}

/**
 * Video picture size: more pixels or more frames a second. Applies to recording (from the next recording)
 * and live view (at once). Frame rates are for the OV3660 camera.
 */
@Composable
fun VideoSizeChoice(s: Settings, dark: Boolean = false) {
    s.changes.collectAsState().value          // redraw when it changes (the chosen size shows at once)
    val cam by AppState.clipCamera.collectAsState()
    // Frame rates are for the OV3660 (the XIAO Sense's camera); other cameras differ, so they show sizes only
    val fps = cam.isEmpty() || cam == "OV3660"
    fun l(size: String, rate: String, extra: String = "") = size + (if (fps) " · $rate" else "") + extra
    Choice("Picture size", listOf(
        "2" to l("1920×1080", "~17 fps", " (sharpest)"),
        "1" to l("1280×720", "~17 fps"),
        "3" to l("1024×768 (4:3)", "~28 fps"),
        "0" to l("960×540", "~35 fps", " (standard)"),
        "6" to l("640×480 (4:3)", "~28 fps"),
        "4" to l("640×360", "~35 fps"),
        "5" to l("480×270", "~35 fps", " (smallest)"),
    ), s.videoRes.toString()) { s.videoRes = it.toInt(); service()?.pushClipConfig() }
    Text(when (s.videoRes) {
        0 -> "Smoothest at a good size. The full wide view at half the sensor's resolution; the phone makes it 720p."
        3 -> "A taller view (4:3: more above and below), still fairly smooth."
        1 -> "Sharper, about half the frame rate: the camera reads its whole area and shrinks it."
        2 -> "Sharpest, about half the frame rate, and big files: a slow card may skip frames (use Smaller files)."
        6 -> "The taller 4:3 view at a small size: smaller files, softer picture."
        4 -> "Same view and smoothness as 960×540 with files about half the size; softer when enlarged. " +
            "Steadier over weak Wi-Fi."
        else -> "Same view and smoothness, about a quarter of the file size; soft, best for long recordings or weak Wi-Fi."
    } + " Every 16:9 size shows the same full wide view as 1920×1080; the 4:3 sizes show the whole sensor " +
        "(a bit more above and below)." + if (dark) "" else " Live view changes at once; a recording uses the new size from the next one.",
        style = MaterialTheme.typography.bodySmall, color = if (dark) Color(0xFFB8C2D3) else K.TextMuted)
}

private val dateFmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())

private fun clock(sec: Int): String = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60)
    else "%d:%02d".format(sec / 60, sec % 60)

private fun mb(bytes: Long): String = if (bytes >= 1_000_000_000) "%.2f GB".format(bytes / 1e9) else "%.0f MB".format(bytes / 1e6)

private fun wifiLine(state: String, ip: String, s: Settings, network: String = ""): String = when (state) {
    "ready" -> "The clip is on \"$network\" ($ip)."
    "connecting" -> "The clip is joining \"$network\"…"
    "failed" -> "The clip couldn't join \"$network\" yet and tries again every 10 seconds. Check the name and password (capitals count). For the phone's " +
        "hotspot: band 2.4 GHz, and if it still fails, set its security to WPA2-Personal (Mobile Hotspot → Configure)."
    "unreachable" -> "The clip joined \"$network\" ($ip) but the phone can't reach it. On home Wi-Fi: a guest network, " +
        "a router setting that keeps devices apart, or a VPN or Secure Wi-Fi on the phone. The phone's hotspot avoids this."
    else -> if (network.isEmpty()) "The clip joins the Wi-Fi your phone is on once it's saved (Wi-Fi networks for the clip, " +
        "below), or your hotspot when the phone is on mobile data."
    else "Waiting for the clip to join \"$network\"…"
}
