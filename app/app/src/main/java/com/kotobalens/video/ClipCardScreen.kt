package com.kotobalens.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kotobalens.AppState
import com.kotobalens.Settings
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
 * A file explorer for the clip's microSD card: opens on its videos, and every other folder is a tap away. Videos play
 * in the app while they come over; anything can be saved to the phone or deleted. Without a clip, Wi-Fi or a card it
 * says what's missing instead.
 */
@Composable
fun ClipCardScreen(back: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val conn by AppState.conn.collectAsState()
    val wifi by AppState.clipWifi.collectAsState()
    val ip by AppState.clipIp.collectAsState()
    val network by AppState.clipWifiNetwork.collectAsState()
    val sending by VideoJobs.downloading.collectAsState()
    s.changes.collectAsState().value
    val ready = conn == AppState.Conn.READY
    // The folders you came through; Back retraces them
    var trail by remember { mutableStateOf(listOf(ClipFiles.VIDEOS)) }
    val folder = trail.last()
    var listing by remember { mutableStateOf<ClipFiles.Listing?>(null) }
    var problem by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    var open by remember { mutableStateOf<ClipFiles.Entry?>(null) }
    var thumbs by remember { mutableStateOf(0) }

    // Keep the clip on Wi-Fi while this is open
    DisposableEffect(Unit) {
        service()?.wifi?.videoWanted = true
        service()?.pushClipConfig()
        onDispose { service()?.wifi?.videoWanted = false }
    }

    open?.let { e -> FileView(e, onClose = { changed -> open = null; if (changed) tick++ }); return }

    fun go(path: String) { if (path != folder) { trail = trail + path; listing = null } }
    fun leave() { if (trail.size > 1) { trail = trail.dropLast(1); listing = null } else onBack() }
    BackHandler { leave() }

    LaunchedEffect(wifi, ip, folder, tick, sending) {
        problem = ""
        if (!ClipVideos.ready()) { listing = null; return@LaunchedEffect }
        if (sending) return@LaunchedEffect             // the clip answers when the file is through; this runs again then
        val got = withContext(Dispatchers.IO) { runCatching { ClipFiles.list(ctx, folder) } }
        got.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            problem = if (it is java.net.SocketTimeoutException) "The clip didn't answer in time. It may be busy; try again in a moment."
                else it.message ?: "Couldn't load the folder"
            AppState.log("Clip card: listing $folder failed: $it")
            listing = null
        }
        val l = got.getOrNull() ?: return@LaunchedEffect
        listing = l
        if (l.state == ClipFiles.State.BUSY) { delay(5000); tick++; return@LaunchedEffect }
        // First pictures of the videos, one after another. Not while it records (that needs the card) or sends a file.
        if (l.old || l.recording) return@LaunchedEffect
        for (e in l.entries) {
            val v = e.video ?: continue
            if (v.busy || v.bytes == 0L) continue
            withContext(Dispatchers.IO) {
                if (ClipFiles.cachedThumb(ctx, e) == null && runCatching { ClipFiles.fetchThumb(ctx, e) }.getOrNull() != null) thumbs++
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SubHeader("Files on the clip", back, trailing = {
                if (ClipVideos.ready() && !sending) TextButton(onClick = { listing = null; tick++ }) { Text("Refresh") }
            }, onBack = { leave() })
        }
        item { JobPanel() }
        val l = listing
        when {
            !ready -> item { EmptyState("The clip isn't connected", "Connect it on the Home tab, and its files appear here. Videos you've already downloaded are in Clip, Video.") }
            !s.clipWifi -> item { EmptyState("Clip Wi-Fi is off", "Files come over Wi-Fi.") {
                Button(onClick = { s.clipWifi = true; service()?.wifi?.retryNow() }) { Text("Turn on") }
            } }
            !ClipVideos.ready() -> item { EmptyState("Waiting for the clip's Wi-Fi", wifiLine(wifi, ip, s, network)) {
                OutlinedButton(onClick = { service()?.wifi?.retryNow() }) { Text("Try again") }
            } }
            sending && l == null -> item { EmptyState("The clip is sending a file", "Its files appear here when that's done.") }
            problem.isNotEmpty() -> item { EmptyState("Couldn't load the files", problem) { OutlinedButton(onClick = { tick++ }) { Text("Try again") } } }
            l == null -> item { BusyLine("Loading…") }
            l.state == ClipFiles.State.NO_CARD -> item { EmptyState("No memory card in the clip", "Put in a microSD card (up to 32 GB, FAT32), then check again.") {
                OutlinedButton(onClick = { listing = null; tick++ }) { Text("Check again") }
            } }
            l.state == ClipFiles.State.BUSY -> item { EmptyState("Checking the card", "The clip does this once after it starts. On a big card it can take a minute.") }
            else -> {
                item {
                    if (l.old) Hint("Update the clip to see its folders too. For now, only its videos are shown.", Modifier.padding(start = K.s16, bottom = K.s8))
                    else Trail(folder) { go(it) }
                    val files = l.entries.filter { !it.folder }
                    val parts = listOfNotNull(
                        if (files.isNotEmpty()) "${counted(files.size, "file")}, ${mb(files.sumOf { it.bytes })}" else null,
                        if (l.freeMb >= 0) "${"%.1f".format(l.freeMb / 1024.0)} GB free" else null)
                    if (parts.isNotEmpty()) Hint(parts.joinToString(" · "), Modifier.padding(start = K.s16, bottom = K.s8))
                    if (folder == ClipFiles.WAITING) Hint("Photos taken while the phone was away. The clip sends them to History by itself, then removes them.", Modifier.padding(start = K.s16, bottom = K.s8))
                }
                if (l.state == ClipFiles.State.GONE) item { EmptyState("This folder isn't there", "It may have been deleted.") }
                else if (l.entries.isEmpty()) item {
                    EmptyState(if (folder == ClipFiles.VIDEOS) "No videos yet" else "Empty folder",
                        if (folder == ClipFiles.VIDEOS) "Press the clip 4 times to start or stop recording." else "")
                }
                items(l.entries, key = { it.path }) { e -> EntryRow(e, thumbs) { if (e.folder) go(e.path) else open = e } }
                if (l.more) item { Hint("Only the first 300 are shown.", Modifier.padding(K.s16)) }
            }
        }
        item { Spacer(Modifier.height(K.s32)) }
    }
}

/** What the phone is fetching or making now, with a way to stop it. */
@Composable
private fun JobPanel() {
    val job by VideoJobs.current.collectAsState()
    val text by VideoJobs.progress.collectAsState()
    val part by VideoJobs.fraction.collectAsState()
    val last by VideoJobs.lastMessage.collectAsState()
    if (job != null) Panel(Modifier.padding(vertical = K.s8)) {
        Text(text.ifEmpty { job?.label ?: "" }, style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(progress = { part }, modifier = Modifier.fillMaxWidth().padding(vertical = K.s8), color = K.Accent, trackColor = K.ElementBg)
        TextButton(onClick = { VideoJobs.cancelCurrent() }) { Text("Stop") }
    } else if (last.isNotEmpty()) Hint(last, Modifier.padding(start = K.s16, bottom = K.s8))
}

/** Card › video: every part goes there. */
@Composable
private fun Trail(folder: String, go: (String) -> Unit) {
    val parts = folder.split('/').filter { it.isNotEmpty() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { go("/") }, enabled = parts.isNotEmpty(), icon = KIcons.Folder) { Text("Card") }
        for ((i, p) in parts.withIndex()) {
            Icon(KIcons.ChevronRight, null, Modifier.size(14.dp), tint = K.Solid)
            if (i == parts.size - 1) Text(p, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = K.s8).weight(1f, fill = false))
            else TextButton(onClick = { go("/" + parts.take(i + 1).joinToString("/")) }) { Text(p) }
        }
    }
}

private val dateFmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())

private fun title(e: ClipFiles.Entry) = if ((e.video != null || e.path.startsWith(ClipFiles.WAITING + "/")) && e.takenAt > 0) dateFmt.format(Date(e.takenAt)) else e.name

private fun details(e: ClipFiles.Entry): String = when {
    e.folder -> when (e.path) { ClipFiles.VIDEOS -> "Videos the clip recorded"; ClipFiles.WAITING -> "Photos waiting to be sent"; else -> "Folder" }
    e.video != null -> if (e.video.busy) "Recording now" else "${clock(e.video.seconds.toInt())} · ${mb(e.bytes)} · ${e.video.width}×${e.video.height}"
    else -> (if (e.bytes < 1_000_000) "${(e.bytes + 999) / 1000} KB" else mb(e.bytes)) + if (e.takenAt > 0) " · ${dateFmt.format(Date(e.takenAt))}" else ""
}

@Composable
private fun EntryRow(e: ClipFiles.Entry, thumbs: Int, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val picture by produceState<Bitmap?>(null, e.path, e.bytes, thumbs) {
        if (value == null && e.video != null) value = withContext(Dispatchers.IO) { ClipFiles.cachedThumb(ctx, e)?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() } }
    }
    val local = remember(e.path, e.bytes) { e.video?.let { VideoJobs.localCopy(ctx, it)?.second } == true }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(K.control).background(K.Panel).heightIn(min = 64.dp)
        .clickable(enabled = e.video?.busy != true, onClickLabel = "Open") { onClick() }.padding(horizontal = K.s12, vertical = K.s8),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s12)) {
        Box(Modifier.size(width = 80.dp, height = 45.dp).clip(K.control).background(if (e.folder) Color.Transparent else K.ElementBg), contentAlignment = Alignment.Center) {
            val p = picture
            if (p != null) Image(p.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(when { e.folder -> KIcons.Folder; e.video != null -> KIcons.Video; e.isPhoto -> KIcons.Photo; else -> KIcons.File }, null, Modifier.size(24.dp), tint = K.Solid)
        }
        Column(Modifier.weight(1f)) {
            Text(title(e), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(details(e) + if (local) " · On this phone" else "", style = MaterialTheme.typography.bodySmall,
                color = if (e.video?.busy == true) K.Red else K.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (e.video?.busy != true) Icon(KIcons.ChevronRight, null, Modifier.size(18.dp), tint = K.BorderStrong)
    }
}

/** One file: a video plays, a photo shows, and each can be saved or deleted. */
@Composable
private fun FileView(e: ClipFiles.Entry, onClose: (changed: Boolean) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var making by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    BackHandler { onClose(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SubHeader(title(e), "Files", onBack = { onClose(false) })
        when {
            e.video != null -> VideoView(e.video)
            e.isPhoto -> PhotoView(e)
        }
        Panel(Modifier.padding(vertical = K.s8)) {
            Text(e.name, style = MaterialTheme.typography.titleSmall)
            Text(details(e) + (e.video?.let { " · ${"%.0f".format(it.fps)} fps" } ?: ""), style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
                if (e.video != null) Button(onClick = { making = true }) { Text("Save as 720p") }
                else Button(onClick = { VideoJobs.add(ctx, VideoJobs.Job.SaveFile(e)); message = "Saving…" }) { Text(if (e.isPhoto) "Save to Gallery" else "Save to Downloads") }
                if (e.canDelete) TextButton(onClick = { confirm = true }) { Text("Delete") }
            }
        }
        if (message.isNotEmpty()) Hint(message, Modifier.padding(start = K.s16))
        if (e.video == null) JobPanel()
        Spacer(Modifier.height(K.s32))
    }
    if (making && e.video != null) MakeDialog(onClose = { making = false }) { fps ->
        VideoJobs.add(ctx, VideoJobs.Job.FromClip(e.video, fps))
        message = "It's in the queue. The finished video goes to Movies/Kotoba Lens, and to Clip, Video."
    }
    if (confirm) AlertDialog(shape = K.floating, containerColor = K.Panel, onDismissRequest = { confirm = false },
        title = { Text("Delete from the clip?") },
        text = { Text("${e.name} is deleted from the clip's card. This can't be undone. A copy on the phone stays.") },
        confirmButton = { OutlinedButton(danger = true, onClick = {
            confirm = false
            if (e.video != null) VideoJobs.stopWatching(e.video)
            message = "Deleting…"
            scope.launch {
                val why = withContext(Dispatchers.IO) { ClipFiles.delete(ctx, e) }
                if (why == null) onClose(true) else message = why
            }
        }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable
private fun PhotoView(e: ClipFiles.Entry) {
    val ctx = LocalContext.current
    var why by remember { mutableStateOf("") }
    val bmp by produceState<Bitmap?>(null, e.path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val b = ClipFiles.photo(ctx, e)
                decodeFitting(b) ?: throw java.io.IOException("This photo is damaged")
            }.onFailure { why = it.message ?: "Couldn't load the photo" }.getOrNull()
        }
    }
    val b = bmp
    if (b != null) Image(b.asImageBitmap(), e.name, Modifier.fillMaxWidth().clip(K.control), contentScale = ContentScale.FillWidth)
    else if (why.isNotEmpty()) Hint(why, Modifier.padding(K.s16))
    else BusyLine("Loading…")
}

/** A photo from someone's card can be any size: at most about 2000 pixels a side is kept in memory. */
private fun decodeFitting(b: ByteArray): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(b, 0, b.size, o)
    if (o.outWidth <= 0 || o.outHeight <= 0) return null
    var n = 1
    while (maxOf(o.outWidth, o.outHeight) / n > 2048) n *= 2
    return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = n })
}

/** Plays the video while it comes over from the clip (it's kept on the phone, so the next time it plays at once). */
@Composable
private fun VideoView(v: ClipVideos.Item) {
    val ctx = LocalContext.current
    val player = remember(v.name) { AviPlayer { VideoJobs.localCopy(ctx, v) } }
    DisposableEffect(v.name) {
        if (VideoJobs.localCopy(ctx, v)?.second != true) VideoJobs.add(ctx, VideoJobs.Job.Watch(v))
        player.start()
        onDispose { player.close(); VideoJobs.stopWatching(v) }
    }
    val shown by player.shown.collectAsState()
    val playing by player.playing.collectAsState()
    val pos by player.position.collectAsState()
    val have by player.available.collectAsState()
    val whole by player.complete.collectAsState()
    val waiting by player.waiting.collectAsState()
    val error by player.error.collectAsState()
    val job by VideoJobs.current.collectAsState()
    val text by VideoJobs.progress.collectAsState()
    val last by VideoJobs.lastMessage.collectAsState()
    val total = if (whole) have else maxOf(v.seconds, have)
    val shape = if (v.width > 0 && v.height > 0) (v.width.toFloat() / v.height).coerceIn(0.5f, 3f) else 16f / 9

    Box(Modifier.fillMaxWidth().aspectRatio(shape).clip(K.control).background(Color.Black).clickable(onClickLabel = if (playing) "Pause" else "Play") { player.toggle() },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            shown                                        // redraw with every new picture
            val b = player.picture.value ?: return@Canvas
            val k = minOf(size.width / b.width, size.height / b.height)
            val w = (b.width * k).toInt(); val h = (b.height * k).toInt()
            drawImage(b.asImageBitmap(), dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()),
                dstSize = IntSize(w, h), filterQuality = FilterQuality.Medium)
        }
        if (error.isNotEmpty()) Text(error, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(K.s16))
        else if (waiting && playing) Text("Loading…", color = Color.White, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.clip(K.control).background(Color(0x99000000)).padding(horizontal = K.s12, vertical = K.s8))
        else if (!playing) Box(Modifier.size(56.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
            Icon(KIcons.Play, "Play", Modifier.size(28.dp), tint = Color.White)
        }
    }
    var drag by remember { mutableStateOf<Float?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
        IconAction(if (playing) KIcons.Pause else KIcons.Play, if (playing) "Pause" else "Play", { player.toggle() })
        Slider(value = drag ?: (if (total > 0) (pos / total).toFloat() else 0f).coerceIn(0f, 1f), onValueChange = { drag = it },
            onValueChangeFinished = { drag?.let { player.seek(it * total) }; drag = null }, modifier = Modifier.weight(1f))
        Text("${clock(((drag?.times(total)) ?: pos).toInt())} / ${clock(total.toInt())}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
    }
    if (!whole) {
        val mine = (job as? VideoJobs.Job.Watch)?.item?.name == v.name
        Hint(when {
            mine -> "$text. You can watch as it comes in, and skip to ${clock(have.toInt())}."
            job != null -> "Waiting for: ${job?.label}"
            else -> last
        }, Modifier.padding(start = K.s16))
        if (job == null && last.isNotEmpty()) TextButton(onClick = { VideoJobs.add(ctx, VideoJobs.Job.Watch(v)) }) { Text("Carry on loading") }
    }
}

/** Asks: as filmed, or smooth 60 fps (if the phone can). */
@Composable
internal fun MakeDialog(onClose: () -> Unit, go: (Int) -> Unit) {
    val ctx = LocalContext.current
    val canSmooth = remember { FrameGen.available(ctx) }
    AlertDialog(shape = K.floating, containerColor = K.Panel,
        onDismissRequest = onClose,
        title = { Text("Make a 720p video") },
        text = { Text(if (canSmooth) "As filmed keeps the clip's frame rate (about 35 fps) and is quick. Smooth 60 fps adds " +
            "AI frames in between: smoother, but a few minutes per minute of video." else "Makes a 720p MP4 at the clip's frame rate.") },
        confirmButton = { Button(onClick = { onClose(); go(0) }) { Text("As filmed") } },
        dismissButton = { if (canSmooth) OutlinedButton(onClick = { onClose(); go(60) }) { Text("Smooth 60 fps") } },
    )
}
