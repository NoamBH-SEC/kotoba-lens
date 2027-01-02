package com.kotobalens.video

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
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
    val sd by AppState.clipSdCard.collectAsState()
    val wifi by AppState.clipWifi.collectAsState()
    val ip by AppState.clipIp.collectAsState()
    val sending by WifiOnly.on.collectAsState()          // busy with a download, with only Wi-Fi on
    val queue by VideoJobs.rows.collectAsState()
    val changed by VideoJobs.changed.collectAsState()
    s.changes.collectAsState().value          // redraw when a setting changes
    val ready = conn == AppState.Conn.READY
    val recording = mode.startsWith("rec")

    var live by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf<ClipVideos.Listing?>(null) }
    var listMsg by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<ClipVideos.Item?>(null) }
    var deleteLocal by remember { mutableStateOf<File?>(null) }
    var making by remember { mutableStateOf<((Int) -> Unit)?>(null) }      // asks: as filmed, or smooth 60 fps
    var tick by remember { mutableStateOf(0) }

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

    var tryMsg by remember { mutableStateOf("") }
    val joining by AppState.clipWifiNetwork.collectAsState()
    val vpn = remember(wifi) { ClipHttp.vpnOn(ctx) }
    // The phone's own lists. (The file picker is asked for here: a row that scrolls away would lose its answer.)
    val local = remember(changed, tick) { VideoJobs.phoneVideos(ctx) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            try {
                val f = VideoImport.add(VideoJobs.folder(ctx), uri.lastPathSegment?.substringAfterLast('/') ?: "imported") {
                    ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("it can't be opened") }
                VideoJobs.lastMessage.value = "Added ${f.name}."
            } catch (e: VideoImport.NotAVideo) { VideoJobs.lastMessage.value = "That isn't a clip video (AVI)."
            } catch (e: Exception) { VideoJobs.lastMessage.value = "Couldn't add it: ${e.message}" }
            VideoJobs.changed.value++
        }
    }
    val made = remember(changed) { VideoJobs.made(ctx) }
    val l = listing
    val done = remember(s.videoDownloaded.size, changed) { s.videoDownloaded.toSet() }
    val onClip = if (ClipVideos.ready() && l != null && !l.busy && l.card) l.files else emptyList()

    // Only the rows in view are drawn, however many videos there are
    LazyColumn(Modifier.fillMaxSize()) {
      item {
        SubHeader("Video", "Clip", onBack = onBack)
        Group { SwitchRow("Clip Wi-Fi", if (s.clipWifi) (if (wifi == "unreachable" && vpn) "The clip joined \"$joining\" ($ip), " +
            "but a VPN on this phone blocks it. Turn the VPN off, or let it allow local network traffic." else wifiLine(wifi, ip, s, joining)) else "Needed for the list, downloads and live view", s.clipWifi) {
            s.clipWifi = it
            if (it) service()?.wifi?.retryNow() else service()?.wifi?.settingsChanged()
        } }
        if (s.clipWifi && wifi in setOf("failed", "unreachable", "off", "no network saved") && ready)
            TextButton(onClick = {
                val w = service()?.wifi ?: return@TextButton
                tryMsg = "Trying…"
                scope.launch { tryMsg = w.retryAndExplain() }
            }) { Text(if (tryMsg == "Trying…") "Trying…" else "Try again now") }
        if (tryMsg.isNotEmpty() && tryMsg != "Trying…") Hint(tryMsg, Modifier.padding(start = K.s16))

        // ---- Record on the clip's card
        Group("Record on the clip") { GroupItem {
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
                sending -> "The clip is sending a video. You can record again when that's done."
                !ready -> "Connect the clip first (Home tab)."
                !sd -> "Needs a microSD card in the clip (up to 32 GB, FAT32)."
                else -> "Or press the clip 4 times, even without the phone." + if (!fast && camera.isNotEmpty()) " This card is slow, so some " +
                    "frames may be skipped." else ""
            }, Modifier.padding(top = K.s8))
        }
        ListRow("Watch live", sub = if (sending) "After the download" else if (ClipVideos.ready()) "" else "Needs the clip on Wi-Fi",
            enabled = ClipVideos.ready() && !sending) { live = true }
        }

        // ---- Downloading, and making MP4s
        if (queue.isNotEmpty() || VideoJobs.lastMessage.collectAsState().value.isNotEmpty()) Spacer(Modifier.height(K.s8))
        QueuePanel()

        // ---- On the clip's card
        Group { ListRow("Files on the clip", sub = "Watch videos and look through the memory card", icon = KIcons.Folder) { com.kotobalens.Nav.clipView.value = "files" } }
        Title("On the clip's card")
        when {
            !ClipVideos.ready() -> Panel { Hint("The list needs the clip on Wi-Fi.") }
            l == null -> Panel { Hint(listMsg.ifEmpty { "Loading…" }) }
            l.busy -> Panel { Hint(listMsg) }
            !l.card -> Panel { Hint("No microSD card in the clip.") }
            l.files.isEmpty() -> Panel { Hint("No videos yet.") }
            else -> {
                val got = l.files.count { it.name in done }
                Hint("${counted(l.files.size, "video")}, $got downloaded" +
                    (if (l.freeMb >= 0) ", ${"%.1f".format(l.freeMb / 1024.0)} GB free" else ""), Modifier.padding(start = K.s16, bottom = K.s4))
            }
        }
      }
      items(onClip.size) { n ->
        val v = onClip[n]
        Panel(Modifier.padding(vertical = K.s4)) {
            val downloaded = v.name in done
            val job = VideoJobs.rowFor(queue, v.name)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                Text(if (v.takenAt > 0) dateFmt.format(Date(v.takenAt)) else v.name, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f))
                Text(if (v.busy) "Recording" else if (job != null) badge(job) else if (downloaded) "Downloaded" else "Not downloaded",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (v.busy || job?.state == VideoJobs.State.FAILED) K.Red else if (job != null) K.Accent else if (downloaded) K.Green else K.Amber)
            }
            Text("${clock(v.seconds.toInt())} · ${mb(v.bytes)} · ${"%.0f".format(v.fps)} fps · ${v.width}×${v.height}",
                style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            if (!v.busy) Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                Button(onClick = { making = { fps -> VideoJobs.add(ctx, VideoJobs.Job.FromClip(v, fps)) } }) { Text("Make 720p") }
                OutlinedButton(onClick = { VideoJobs.add(ctx, VideoJobs.Job.Download(v)) }, enabled = job == null || job.state == VideoJobs.State.FAILED) { Text(if (downloaded) "Download again" else "Download") }
                TextButton(onClick = { confirmDelete = v }) { Text("Delete") }
            }
        }
      }
      item {
        if (ClipVideos.ready()) TextButton(onClick = { tick++ }, modifier = Modifier.padding(top = K.s4)) { Text("Refresh") }

        Title("On this phone")
        if (local.isEmpty()) Panel { Hint("The clip's own files that you downloaded, and live recordings, appear here.") }
        else Hint("Only this app can show these. Make 720p puts one in your Gallery.", Modifier.padding(start = K.s16, bottom = K.s4))
      }
      items(local.size) { n ->
        val f = local[n]
        Panel(Modifier.padding(vertical = K.s4)) {
            val info by androidx.compose.runtime.produceState<AviFile?>(null, f.path, f.length()) {
                value = withContext(Dispatchers.IO) { runCatching { AviFile.open(f) }.getOrNull() } }
            Text(f.name, style = MaterialTheme.typography.titleSmall)
            Text((info?.let { i -> "${clock(i.seconds.toInt())} · ${"%.0f".format(i.fps)} fps · ${i.width}×${i.height} · " } ?: "") + mb(f.length()),
                style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                Button(onClick = { making = { fps -> VideoJobs.add(ctx, VideoJobs.Job.Convert(f, fps, f.lastModified())) } },
                    enabled = info != null) { Text("Make 720p") }
                OutlinedButton(onClick = {
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                    runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/x-msvideo")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share video")) }
                }) { Text("Share") }
                TextButton(onClick = { deleteLocal = f }) { Text("Delete") }
            }
        }
      }
      item {
        TextButton(onClick = { import.launch(arrayOf("video/*", "application/octet-stream")) }, modifier = Modifier.padding(top = K.s4)) {
            Text("Add a clip video from the phone's files")
        }

        // ---- Finished MP4s
        Title("Finished videos")
        if (made.isEmpty()) Panel { Hint("720p videos appear here, and in your Gallery (Movies/Kotoba Lens).") }
      }
      items(minOf(made.size, 30)) { n ->
        val m = made[n]
        Panel(Modifier.padding(vertical = K.s4)) {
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

      }
      item {
        // ---- Settings
        Group("Better video", footer = "Done by the phone when it makes a 720p video. The clip's original isn't changed, so you can try other choices on the same recording (keep the original file for that).") {
            Choice("Steady picture", listOf("0" to "Off", "1" to "Normal", "2" to "Strong"), s.videoSteady.toString(),
                sub = "Takes the shake out of walking. The edges are cut off a little; more with Strong.") { s.videoSteady = it.toInt() }
            SwitchRow("Less grain", "Blends each picture with the ones before it", s.videoDenoise) { s.videoDenoise = it; service()?.pushClipConfig() }
            SwitchRow("Better colours", "Contrast, brightness and a truer white", s.videoColours) { s.videoColours = it }
            SwitchRow("Clearer speech", "Less background noise, and an even volume", s.videoSpeech) { s.videoSpeech = it }
        }
        Group("Video settings", footer = "Bigger sizes and Best quality need a fast card. If the card falls behind, the clip lowers the quality for a moment instead of skipping pictures.") {
            VideoSizeChoice(s)
            val newClip = com.kotobalens.ota.Updater.newer(AppState.clipFirmware.collectAsState().value, "2.0.152")
            if (newClip && (camera.isEmpty() || camera == "OV3660")) {
                Choice("Light", listOf("0" to "Normal", "1" to "Indoor", "2" to "Fast movement"), s.videoLight.toString(),
                    sub = when (s.videoLight) { 1 -> "Brighter and less grainy, about 25 to 30 pictures a second"; 2 -> "Less blur when you move, but darker indoors"; else -> "As many pictures a second as the size allows" }) {
                    s.videoLight = it.toInt(); service()?.pushClipConfig() }
                val here = remember(s.videoMains) { com.kotobalens.MainsPower.hz(ctx) }
                Choice("Lamp flicker", listOf("0" to "Automatic", "50" to "50 Hz", "60" to "60 Hz"), s.videoMains.toString(),
                    sub = "Now $here Hz. If you see dark bands under lamps, try the other one.") { s.videoMains = it.toInt(); service()?.pushClipConfig() }
            }
            Choice("Quality", listOf("16" to "Smaller files", "10" to "Normal", "8" to "Best"), s.videoQuality.toString()) { s.videoQuality = it.toInt(); service()?.pushClipConfig() }
            SwitchRow("Keep it smooth in dim light", "Darker and grainier, but not slower", s.videoDim) { s.videoDim = it; service()?.pushClipConfig() }
            Choice("New file every", listOf("5" to "5 min", "10" to "10 min", "15" to "15 min"), s.videoSegMin.toString()) { s.videoSegMin = it.toInt(); service()?.pushClipConfig() }
            SwitchRow("Faster downloads",
                "The clip restarts with only Wi-Fi on while it sends. Until it's done it can't take photos, listen or record",
                s.videoWifiOnly) { s.videoWifiOnly = it }
            SwitchRow("Delete from the clip after downloading", "As soon as the whole file is on the phone", s.videoDeleteAfter) { s.videoDeleteAfter = it }
            SwitchRow("Keep the original file", "The clip's AVI, after the MP4 is made", s.videoKeepAvi) { s.videoKeepAvi = it }
            FlipSwitches(s)
        }
        // One list of networks for the clip, the same as in Settings → The clip → Wi-Fi
        com.kotobalens.ClipNetworks(s)
        Spacer(Modifier.height(K.s32))
      }
    }

    making?.let { go -> MakeDialog(onClose = { making = null }) { go(it) } }

    confirmDelete?.let { v ->
        AlertDialog(shape = K.floating, containerColor = K.Panel,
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
    deleteLocal?.let { f ->
        AlertDialog(shape = K.floating, containerColor = K.Panel,
            onDismissRequest = { deleteLocal = null },
            title = { Text("Delete from this phone?") },
            text = { Text("${f.name} (${mb(f.length())}) is deleted. If the clip's copy is gone too, this can't be undone. A video in your Gallery stays.") },
            confirmButton = { OutlinedButton(onClick = { deleteLocal = null; f.delete(); VideoJobs.changed.value++ }, danger = true) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleteLocal = null }) { Text("Cancel") } },
        )
    }
}

/** Full-screen live view, with "Record on phone". */
@Composable
private fun LiveScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember { LivePlayer(ctx).also { it.start() } }
    DisposableEffect(Unit) { onDispose { player.close() } }
    OnAway { player.setAway(it) }
    val status by player.status.collectAsState()
    val fps by player.fps.collectAsState()
    val size by player.size.collectAsState()
    val rec by player.recording.collectAsState()
    val recSec by player.recSeconds.collectAsState()
    val saved by player.saved.collectAsState()
    val recProblem by player.recProblem.collectAsState()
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
            if (recProblem.isNotEmpty()) Text(recProblem, color = K.Amber, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = K.s12))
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
        Triple("Flip top to bottom", s.flipVertical) { v: Boolean -> s.flipVertical = v },
        Triple("Flip left to right", s.flipHorizontal) { v: Boolean -> s.flipHorizontal = v })) {
        if (!dark) SwitchRow(label, "", on) { set(it); service()?.pushClipConfig() }
        else Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s4)) {
            Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            KSwitch(on, { set(it); service()?.pushClipConfig() })
        }
    }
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
    fun l(size: String, rate: String, extra: String = "") = size + if (fps) ", ${rate.removePrefix("~")}" else extra
    if (dark) { Panel { VideoSizeChoice(s) }; return }        // (on its own surface over the black live view)
    val fast = fps && com.kotobalens.ota.Updater.newer(AppState.clipFirmware.collectAsState().value, "2.0.152")
    Choice("Picture size", listOfNotNull(
        "2" to l("1920×1080", "~17 fps", ", sharpest"),
        "1" to l("1280×720", if (fast) "~20 fps" else "~17 fps"),
        if (fast) "7" to "1280×720, a bit closer, 25 fps" else null,
        if (fast) "8" to "1280×720, for a wide lens, 30 fps" else null,
        "3" to l("1024×768 (4:3)", "~28 fps"),
        "0" to l("960×540", "~35 fps", ", standard"),
        "6" to l("640×480 (4:3)", "~28 fps"),
        "4" to l("640×360", "~35 fps"),
        "5" to l("480×270", "~35 fps", ", smallest"),
    ), s.videoRes.toString()) { s.videoRes = it.toInt(); service()?.pushClipConfig() }
}

private val dateFmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())

internal fun clock(sec: Int): String = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60)
    else "%d:%02d".format(sec / 60, sec % 60)

internal fun mb(bytes: Long): String = if (bytes >= 1_000_000_000) "%.2f GB".format(bytes / 1e9) else "%.0f MB".format(bytes / 1e6)

internal fun wifiLine(state: String, ip: String, s: Settings, network: String = ""): String = when (state) {
    "ready" -> "On \"$network\""
    "connecting" -> "The clip is joining \"$network\"…"
    "failed" -> "The clip couldn't join \"$network\" yet. Check the password, and that it's on 2.4 GHz."
    "unreachable" -> "The clip joined \"$network\", but the phone can't reach it. It may be a guest network or a VPN."
    else -> if (network.isEmpty()) "Save your Wi-Fi below, and the clip joins it when your phone is on it."
    else "Waiting for the clip to join \"$network\"…"
}
