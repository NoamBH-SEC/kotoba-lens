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
    // Choosing several: their paths. Null when not choosing.
    var chosen by remember(folder) { mutableStateOf<Set<String>?>(null) }
    var confirm by remember { mutableStateOf<List<ClipFiles.Entry>?>(null) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val queue by VideoJobs.rows.collectAsState()
    val changed by VideoJobs.changed.collectAsState()
    val finished = remember(queue) { VideoJobs.finished }

    // Keep the clip on Wi-Fi while this is open
    DisposableEffect(Unit) {
        service()?.wifi?.videoWanted = true
        service()?.pushClipConfig()
        onDispose { service()?.wifi?.videoWanted = false }
    }

    open?.let { e -> FileView(e, onClose = { changed -> open = null; if (changed) tick++ }); return }

    fun go(path: String) { if (path != folder) { trail = trail + path; listing = null } }
    fun leave() { if (chosen != null) chosen = null else if (trail.size > 1) { trail = trail.dropLast(1); listing = null } else onBack() }
    BackHandler { leave() }

    LaunchedEffect(wifi, ip, folder, tick, sending, if (s.videoDeleteAfter) finished else 0) { withContext(Dispatchers.Main.immediate) {      // (so everything the screen shows changes on its own thread)
        problem = ""
        if (!ClipVideos.ready()) { listing = null; return@withContext }
        if (sending) return@withContext             // the clip answers when the file is through; this runs again then
        val got = withContext(Dispatchers.IO) { runCatching { ClipFiles.list(ctx, folder) } }
        got.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            problem = if (it is java.net.SocketTimeoutException) "The clip didn't answer in time. It may be busy; try again in a moment."
                else it.message ?: "Couldn't load the folder"
            AppState.log("Clip card: listing $folder failed: $it")
            listing = null
        }
        val l = got.getOrNull() ?: return@withContext
        listing = l
        if (l.state == ClipFiles.State.BUSY) { delay(5000); tick++; return@withContext }
        // First pictures of the videos, one after another. Not while it records (that needs the card) or sends a file.
        if (l.old || l.recording) return@withContext
        for (e in l.entries) {
            val v = e.video ?: continue
            if (v.busy || v.bytes == 0L) continue
            val new = withContext(Dispatchers.IO) { ClipFiles.cachedThumb(ctx, e) == null && runCatching { ClipFiles.fetchThumb(ctx, e) }.getOrNull() != null }
            if (new) thumbs++
        }
    } }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SubHeader("Files on the clip", back, trailing = {
                val some = listing?.entries?.any { canChoose(it) } == true
                if (chosen != null) TextButton(onClick = { chosen = null }) { Text("Done") }
                else {
                    if (some) TextButton(onClick = { chosen = emptySet(); message = "" }) { Text("Select") }
                    if (ClipVideos.ready() && !sending) TextButton(onClick = { listing = null; message = ""; tick++ }) { Text("Refresh") }
                }
            }, onBack = { leave() })
        }
        item { QueuePanel() }
        chosen?.let { set ->
            item {
                ChooseBar(listing?.entries.orEmpty().filter { canChoose(it) }, set, onChange = { chosen = it },
                    download = { l -> VideoJobs.add(ctx, *l.map { if (it.video != null) VideoJobs.Job.Download(it.video) else VideoJobs.Job.SaveFile(it) }.toTypedArray()); chosen = null },
                    delete = { l -> confirm = l })
            }
        }
        if (message.isNotEmpty()) item { Hint(message, Modifier.padding(start = K.s16, bottom = K.s8)) }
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
                    else SwitchRow("Delete from the clip after downloading", "As soon as the whole file is on the phone", s.videoDeleteAfter) { s.videoDeleteAfter = it }
                }
                if (l.state == ClipFiles.State.GONE) item { EmptyState("This folder isn't there", "It may have been deleted.") }
                else if (l.entries.isEmpty()) item {
                    EmptyState(if (folder == ClipFiles.VIDEOS) "No videos yet" else "Empty folder",
                        if (folder == ClipFiles.VIDEOS) "Press the clip 4 times to start or stop recording." else "")
                }
                items(l.entries, key = { it.path }) { e ->
                    val set = chosen
                    EntryRow(e, thumbs, changed, VideoJobs.rowFor(queue, e.name), if (set == null || !canChoose(e)) null else e.path in set) {
                        if (set != null && canChoose(e)) chosen = if (e.path in set) set - e.path else set + e.path
                        else if (e.folder) go(e.path) else open = e
                    }
                }
                if (l.more) item { Hint("Only the first 300 are shown.", Modifier.padding(K.s16)) }
            }
        }
        item { Spacer(Modifier.height(K.s32)) }
    }
    confirm?.let { l ->
        AlertDialog(shape = K.floating, containerColor = K.Panel, onDismissRequest = { confirm = null },
            title = { Text("Delete ${counted(l.size, "file")} from the clip?") },
            text = { Text("They are deleted from the clip's card. This can't be undone. Copies on the phone stay.") },
            confirmButton = { OutlinedButton(danger = true, onClick = {
                confirm = null; chosen = null
                message = "Deleting…"
                scope.launch {
                    val bad = withContext(Dispatchers.IO) { l.count { ClipFiles.delete(ctx, it) != null } }
                    message = if (bad == 0) "Deleted ${counted(l.size, "file")}." else "${counted(bad, "file")} couldn't be deleted. The clip may be using them; try again."
                    tick++
                }
            }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

/** Can be picked with "Select". */
private fun canChoose(e: ClipFiles.Entry) = !e.folder && e.video?.busy != true && e.bytes > 0

/** While choosing: how much is chosen, and what to do with it. */
@Composable
private fun ChooseBar(all: List<ClipFiles.Entry>, set: Set<String>, onChange: (Set<String>) -> Unit, download: (List<ClipFiles.Entry>) -> Unit, delete: (List<ClipFiles.Entry>) -> Unit) {
    val l = all.filter { it.path in set }
    Panel(Modifier.padding(vertical = K.s8)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (l.isEmpty()) "Tap files to choose them" else "${counted(l.size, "file")}, ${mb(l.sumOf { it.bytes })}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { onChange(if (l.size == all.size) emptySet() else all.map { it.path }.toSet()) }) { Text(if (l.size == all.size) "None" else "All") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
            Button(onClick = { download(l) }, enabled = l.isNotEmpty()) { Text("Download") }
            TextButton(onClick = { delete(l) }, enabled = l.isNotEmpty() && l.all { it.canDelete }) { Text("Delete") }
        }
    }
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

/** [chosen]: null when files aren't being chosen. */
@Composable
private fun EntryRow(e: ClipFiles.Entry, thumbs: Int, changed: Int, job: VideoJobs.Row?, chosen: Boolean?, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val picture by produceState<Bitmap?>(null, e.path, e.bytes, thumbs) {
        if (value == null && e.video != null) value = withContext(Dispatchers.IO) { ClipFiles.cachedThumb(ctx, e)?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() } }
    }
    val local = remember(e.path, e.bytes, changed) { e.video?.let { VideoJobs.localCopy(ctx, it)?.second } == true }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(K.control).background(K.Panel).heightIn(min = 64.dp)
        .clickable(enabled = e.video?.busy != true, onClickLabel = if (chosen != null) "Choose" else "Open") { onClick() }.padding(horizontal = K.s12, vertical = K.s8),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s12)) {
        Box(Modifier.size(width = 80.dp, height = 45.dp).clip(K.control).background(if (e.folder) Color.Transparent else K.ElementBg), contentAlignment = Alignment.Center) {
            val p = picture
            if (p != null) Image(p.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(when { e.folder -> KIcons.Folder; e.video != null -> KIcons.Video; e.isPhoto -> KIcons.Photo; else -> KIcons.File }, null, Modifier.size(24.dp), tint = K.Solid)
        }
        Column(Modifier.weight(1f)) {
            Text(title(e), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(details(e), style = MaterialTheme.typography.bodySmall,
                color = if (e.video?.busy == true) K.Red else K.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (job != null) Text(badge(job), style = MaterialTheme.typography.labelMedium, color = if (job.state == VideoJobs.State.FAILED) K.Red else K.Accent, maxLines = 1)
            else if (local) Text("On this phone", style = MaterialTheme.typography.labelMedium, color = K.Green, maxLines = 1)
        }
        if (chosen != null) androidx.compose.material3.Checkbox(checked = chosen, onCheckedChange = null,
            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = K.Accent, uncheckedColor = K.BorderStrong))
        else if (e.video?.busy != true) Icon(KIcons.ChevronRight, null, Modifier.size(18.dp), tint = K.BorderStrong)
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
    val rows by VideoJobs.rows.collectAsState()
    val changed by VideoJobs.changed.collectAsState()
    val job = VideoJobs.rowFor(rows, e.name)
    val local = remember(changed) { e.video != null && VideoJobs.localCopy(ctx, e.video)?.second == true }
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
                if (e.video != null) {
                    if (!local) Button(onClick = { VideoJobs.add(ctx, VideoJobs.Job.Download(e.video)) }, enabled = job == null || job.state == VideoJobs.State.FAILED) { Text("Download") }
                    OutlinedButton(onClick = { making = true }) { Text("Make 720p") }
                } else Button(onClick = { VideoJobs.add(ctx, VideoJobs.Job.SaveFile(e)) }, enabled = job == null || job.state == VideoJobs.State.FAILED) { Text(if (e.isPhoto) "Save to Gallery" else "Save to Downloads") }
                if (e.canDelete) TextButton(onClick = { confirm = true }) { Text("Delete") }
            }
            if (local) Hint("It's on this phone: in Clip, Video. The copy for your Gallery is in Movies/Kotoba Lens; if it isn't there, tap Make 720p.", Modifier.padding(top = K.s8))
        }
        if (message.isNotEmpty()) Hint(message, Modifier.padding(start = K.s16))
        QueuePanel()
        Spacer(Modifier.height(K.s32))
    }
    if (making && e.video != null) MakeDialog(onClose = { making = false }) { fps ->
        VideoJobs.add(ctx, VideoJobs.Job.FromClip(e.video, fps))
        message = "The finished video goes to your Gallery (Movies/Kotoba Lens)."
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

/**
 * Plays the video: the phone's own copy if there is one, else straight from the clip. A recording that was cut short
 * (or a clip with older firmware) has to come over from its start; then it plays as it comes in.
 */
@Composable
private fun VideoView(v: ClipVideos.Item) {
    val ctx = LocalContext.current
    var again by remember { mutableStateOf(0) }
    var inOrder by remember(v.name) { mutableStateOf(!FastFiles.available()) }
    // Downloaded while it was open: go on from the phone's copy (the clip's may be deleted now)
    val changed by VideoJobs.changed.collectAsState()
    val arrived = remember(v.name, changed) { VideoJobs.localCopy(ctx, v)?.second == true }
    var from by remember(v.name) { mutableStateOf(0.0 to true) }
    val player = remember(v.name, inOrder, again, arrived && !inOrder) {
        val here = VideoJobs.localCopy(ctx, v)?.second == true
        AviPlayer(if (here || inOrder) FileSource { VideoJobs.localCopy(ctx, v) }
            else ClipSource(ctx, ClipFiles.join(ClipFiles.VIDEOS, v.name), v.bytes, v.seconds, v.fps))
    }
    DisposableEffect(player) {
        if (inOrder && VideoJobs.localCopy(ctx, v)?.second != true) VideoJobs.add(ctx, VideoJobs.Job.Watch(v))
        player.from(from.first, from.second)
        player.start()
        onDispose { from = player.at to player.playing.value; player.close(); VideoJobs.stopWatching(v) }
    }
    OnAway { away -> if (away) player.pause() }          // (its sound would go on without the picture)
    val cut by player.cutShort.collectAsState()
    if (cut) LaunchedEffect(player) { inOrder = true }
    val shown by player.shown.collectAsState()
    val playing by player.playing.collectAsState()
    val pos by player.position.collectAsState()
    val known by player.length.collectAsState()
    val whole by player.complete.collectAsState()
    val note by player.note.collectAsState()
    val waiting by player.waiting.collectAsState()
    val error by player.error.collectAsState()
    val rows by VideoJobs.rows.collectAsState()
    val total = if (whole) known else maxOf(v.seconds, known)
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
    val mine = rows.firstOrNull { it.job is VideoJobs.Job.Watch && it.job.clipName == v.name }
    val line = when {
        error.isNotEmpty() -> ""
        inOrder && !whole -> "This one can only play from its start as it comes in" + (mine?.let { ": " + stateLine(it) } ?: "") + "."
        else -> note
    }
    if (line.isNotEmpty()) Hint(line, Modifier.padding(start = K.s16))
    if (error.isNotEmpty() || inOrder && !whole && (mine == null || mine.state == VideoJobs.State.FAILED))
        TextButton(onClick = { again++ }) { Text("Try again") }
}

/** Asks: as filmed, or smooth 60 fps (if the phone can). */
@Composable
internal fun MakeDialog(onClose: () -> Unit, go: (Int) -> Unit) {
    val ctx = LocalContext.current
    val canSmooth = remember { FrameGen.available(ctx) }
    AlertDialog(shape = K.floating, containerColor = K.Panel,
        onDismissRequest = onClose,
        title = { Text("Make a 720p video") },
        text = { Text((if (canSmooth) "As filmed keeps the clip's frame rate (about 35 fps) and is quick. Smooth 60 fps adds " +
            "AI frames in between: smoother, but a few minutes per minute of video." else "Makes a 720p MP4 at the clip's frame rate.") + "\n\nSteadying, less grain, colours and clearer speech are set in Clip, Video, Better video.") },
        confirmButton = { Button(onClick = { onClose(); go(0) }) { Text("As filmed") } },
        dismissButton = { if (canSmooth) OutlinedButton(onClick = { onClose(); go(60) }) { Text("Smooth 60 fps") } },
    )
}
