package com.kotobalens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kotobalens.data.Entry
import com.kotobalens.ui.*
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.tween
import com.kotobalens.data.Backup
import com.kotobalens.data.Exporter
import com.kotobalens.data.Store
import com.kotobalens.media.TimeLapse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Kinds of history line, so photos, talk and sentences can be deleted separately. */
object HistoryKinds {
    /** What you said to the clip and its answers, and conversation practice. */
    val TALK = setOf("voice", "conversation", Entry.CALENDAR)
    /** The sentences it made about what you saw, with their word breakdowns. */
    val SENTENCES = setOf("narrate", "assistant", "sign", "quiz", "recap", "away")
}

/** Exports and time-lapses keep going (in the background service) if you leave the screen. */
object StorageJobs {
    val progress = MutableStateFlow("")
    val lastVideo = MutableStateFlow<Uri?>(null)
    val changed = MutableStateFlow(0)
    /** One of them is running: only one at a time. [progress] then says how far it is, and after that how it went. */
    val busy = MutableStateFlow(false)

    /** For a backup, which must go on when you leave the screen, also when the clip's service isn't running. */
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO + AppLog.errors("a backup"))

    /** Runs one, starting with the text [first]. [work] returns what to say at the end; an error is said too. */
    suspend fun run(first: String, work: suspend () -> String) {
        if (!busy.compareAndSet(false, true)) return
        progress.value = first
        try { progress.value = work() }
        catch (e: kotlinx.coroutines.CancellationException) { progress.value = ""; throw e }
        catch (e: Throwable) {
            AppState.log("Photos and storage ($first): $e")
            progress.value = "That didn't work: ${e.message ?: e.javaClass.simpleName}"
        } finally { busy.value = false }
    }
}

private class Selection(
    val photos: List<File>,
    val talk: List<Entry>,
    val sentences: List<Entry>,
    val bytes: Long,
)

/** History → Photos and storage: save, make time-lapses, and delete by photo, hour, day, week or everything. */
@Composable
fun StorageScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val store = remember { NarratorService.instance?.store ?: Store(ctx) }
    val changed by StorageJobs.changed.collectAsState()
    val ver by s.changes.collectAsState()
    val progress by StorageJobs.progress.collectAsState()
    val busy by StorageJobs.busy.collectAsState()
    val lastVideo by StorageJobs.lastVideo.collectAsState()
    val range = rememberRangeState("1d")
    // A photo or sentence saved while this is open moves "the last day" forward to now, so it's counted
    val saved by Store.changes.collectAsState()
    LaunchedEffect(saved) { if (!range.isAll && range.preset != "custom") range.now = System.currentTimeMillis() }
    var pickOne by remember { mutableStateOf(false) }      // choose photos one by one inside the range
    var picked by remember { mutableStateOf(setOf<String>()) }
    var confirm by remember { mutableStateOf("") }        // "photos", "talk", "sentences" or ""
    var fps by remember { mutableStateOf(s.timelapseFps) }
    var clock by remember { mutableStateOf(s.timelapseClock) }
    val localScope = rememberCoroutineScope()
    val scope = NarratorService.instance?.scope ?: localScope
    val from = range.from
    val to = range.to
    val label = if (pickOne) "chosen photos from ${range.label}" else range.label
    val fileLabel = range.fileLabel + if (pickOne) "_chosen" else ""
    val all = range.isAll && !pickOne

    // Saving and opening a backup, wherever you choose (asked for here: a row that scrolls away would lose the answer)
    var restoring by remember { mutableStateOf<Uri?>(null) }
    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        // (another job may have started meanwhile, such as the daily compressing: after that one, never silently not at all)
        if (uri != null) StorageJobs.scope.launch {
            StorageJobs.busy.first { !it }
            StorageJobs.run("Making the backup…") { makeBackup(ctx.applicationContext, store, uri) }
        }
    }
    val openFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoring = it }

    // What's in the chosen time (loaded off the main thread)
    val inRange by produceState<Selection?>(null, from, to, changed, saved) {
        value = withContext(Dispatchers.IO) {
            val p = store.photosIn(from, to)
            Selection(p, store.entriesIn(from, to, HistoryKinds.TALK), store.entriesIn(from, to, HistoryKinds.SENTENCES),
                p.sumOf { it.length() })
        }
    }
    val usage by produceState("", changed, saved) {
        value = withContext(Dispatchers.IO) {
            val all = store.photos.listFiles() ?: emptyArray()
            "${counted(all.size, "photo")} (${mb(all.sumOf { it.length() })}) and ${counted(store.days().size, "day")} of history on this phone."
        }
    }
    val chosenPhotos: List<File> = inRange?.photos?.let { p -> if (pickOne) p.filter { it.name in picked } else p } ?: emptyList()
    val chosenBytes = chosenPhotos.sumOf { it.length() }
    fun withTimes(files: List<File>) = files.map { it to (store.photoTime(it) ?: it.lastModified()) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SubHeader("Photos and storage", "History", onBack = onBack)
            Group { ListRow("Files on the clip", sub = "Videos and photos on its memory card", icon = KIcons.Folder) { Nav.historyView.value = "files" } }
            Title("On this phone")
            Hint(usage, Modifier.padding(start = K.s16))
            TimeRangePicker(range, "Which time")
            val sel = inRange
            Group {
                if (sel == null) ListRow("Counting…")
                else if (pickOne) ListRow("${chosenPhotos.size} of ${counted(sel.photos.size, "photo")} chosen", value = mb(chosenBytes))
                else ListRow(counted(sel.photos.size, "photo"), value = mb(sel.bytes),
                    sub = "${counted(sel.sentences.size, "sentence")}, ${counted(sel.talk.size, "answer")}")
                SwitchRow("Choose photos one by one", "", pickOne) { pickOne = it; picked = emptySet() }
            }
        }

        if (pickOne) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { picked = inRange?.photos?.map { it.name }?.toSet() ?: emptySet() }) { Text("Choose all") }
                    TextButton(onClick = { picked = emptySet() }) { Text("Clear") }
                }
                if (inRange?.photos?.isEmpty() == true) Hint("No photos saved in this time.")
            }
            items(inRange?.photos?.chunked(4) ?: emptyList()) { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (f in row) Thumb(f, f.name in picked, Modifier.weight(1f)) {
                        picked = if (f.name in picked) picked - f.name else picked + f.name
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        item {
            Group("Save", footer = "The ZIP has the photos and history of the chosen time.") { GroupItem {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = chosenPhotos.isNotEmpty() && !busy, onClick = {
                    val list = withTimes(chosenPhotos)
                    scope.launch(Dispatchers.IO) {
                        StorageJobs.run("Saving to the Gallery…") {
                            val n = Exporter.toGallery(ctx, list) { StorageJobs.progress.value = "Saving to the Gallery… $it of ${list.size}…" }
                            "Saved $n photos to the Gallery (Pictures/Kotoba Lens)."
                        }
                    }
                }) { Text("Photos to Gallery") }
                OutlinedButton(enabled = (chosenPhotos.isNotEmpty() || !pickOne) && !busy, onClick = {
                    val list = withTimes(chosenPhotos)
                    val hist = if (pickOne) emptyList() else
                        ((inRange?.talk ?: emptyList()) + (inRange?.sentences ?: emptyList())).sortedBy { it.time }
                    scope.launch(Dispatchers.IO) {
                        StorageJobs.run("Making a ZIP…") {
                            val name = Exporter.toZip(ctx, fileLabel, list, hist) { StorageJobs.progress.value = "Making a ZIP… $it of ${list.size} photos…" }
                            if (name != null) "Saved $name to Downloads (photos and history)." else "Couldn't save the ZIP."
                        }
                    }
                }) { Text("ZIP to Downloads") }
            } } }

            Group("Time-lapse") { Choice("Speed", listOf("4" to "Slow", "8" to "Normal", "15" to "Fast", "25" to "Very fast"), fps.toString()) {
                fps = it.toInt(); s.timelapseFps = fps
            }
            SwitchRow("Show the time in the corner", "", clock) { clock = it; s.timelapseClock = it }
            GroupItem { Button(enabled = chosenPhotos.size >= 2 && !busy, onClick = {
                val list = withTimes(chosenPhotos)
                scope.launch(Dispatchers.IO) { StorageJobs.run("Making the time-lapse…") {
                    StorageJobs.lastVideo.value = null
                    val tmp = File(ctx.cacheDir, "timelapse.mp4")
                    val err = TimeLapse.make(list, tmp, fps, clock) { n, of ->
                        if (n % 10 == 0 || n == of) StorageJobs.progress.value = "Making the time-lapse… $n of $of frames…"
                    }
                    if (err != null) { tmp.delete(); return@run err }
                    val uri = Exporter.videoToMovies(ctx, tmp, fileLabel)
                    tmp.delete()
                    StorageJobs.lastVideo.value = uri
                    if (uri != null) "Time-lapse saved to Movies/Kotoba Lens " +
                        "(${list.size} photos, ${"%.1f".format(list.size / fps.toFloat())} s)." else "Couldn't save the video."
                } }
            }) { Text("Make a video of ${counted(chosenPhotos.size, "photo")}") }
            lastVideo?.let { uri ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = K.s8)) {
                    OutlinedButton(onClick = {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                    }) { Text("Play") }
                    OutlinedButton(onClick = {
                        runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4")
                            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share time-lapse")) }
                    }) { Text("Share") }
                }
            }
            } }
            if (progress.isNotEmpty()) {
                if (busy) BusyLine(progress) else Hint(progress, Modifier.padding(start = K.s16, top = K.s8))
            }

            Group("Backup", footer = "All of it in one file, for a new phone: history, photos, flashcards, memories, saved things, reminders, the diary " +
                "and settings. Not in it: videos, your Gemini key, Wi-Fi passwords and the GitHub repository. " +
                "The file isn't encrypted, so keep it somewhere private.") {
                ListRow("Back up everything", sub = "Choose where to save it", enabled = !busy) {
                    saveTo.launch("KotobaLens_backup_${java.time.LocalDate.now()}.zip")
                }
                ListRow("Restore a backup", sub = "Adds what isn't on this phone. Nothing here is removed", enabled = !busy) {
                    openFrom.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }
            }

            Group("Compress old photos") {
                Choice("How much", listOf("gentle" to "Looks the same", "strong" to "Smallest"), s.compressLevel) { s.compressLevel = it }
                NumberRow("Older than", s.compressAfterDays, "days", range = 1..365) { s.compressAfterDays = it }
                SwitchRow("Every day by itself", "", s.compressAuto) { s.compressAuto = it }
            val waiting by produceState(-1, changed, ver) {
                value = withContext(Dispatchers.IO) {
                    com.kotobalens.data.PhotoCompressor.countWaiting(store.photos.listFiles()?.toList() ?: emptyList(), s.compressAfterDays)
                }
            }
            GroupItem { OutlinedButton(enabled = waiting > 0 && !busy, loading = busy && progress.startsWith("Compressing"), onClick = {
                scope.launch(Dispatchers.IO) { compressNow(store, s) }
            }) { Text(when { waiting < 0 -> "Counting…"; waiting == 0 -> "Nothing to compress"; else -> "Compress ${counted(waiting, "photo")}" }) } } }

            Group("Delete", footer = "Asks first. Flashcards, Anki, your journal and saved things are never deleted here.") {
            ListRow(if (all) "Delete all photos" else "Delete ${counted(chosenPhotos.size, "photo")}", danger = true, chevron = false,
                enabled = chosenPhotos.isNotEmpty() && !busy) { confirm = "photos" }
            if (!pickOne) {
                ListRow(if (all) "Delete all questions and answers" else "Delete ${counted(inRange?.talk?.size ?: 0, "answer")}", danger = true, chevron = false,
                    enabled = (inRange?.talk?.isNotEmpty() == true) && !busy) { confirm = "talk" }
                ListRow(if (all) "Delete all sentences" else "Delete ${counted(inRange?.sentences?.size ?: 0, "sentence")}", danger = true, chevron = false,
                    enabled = (inRange?.sentences?.isNotEmpty() == true) && !busy) { confirm = "sentences" }
            }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    restoring?.let { uri ->
        var withSettings by remember(uri) { mutableStateOf(true) }
        AlertDialog(shape = K.floating, containerColor = K.Panel,
            onDismissRequest = { restoring = null },
            title = { Text("Restore this backup?") },
            text = { androidx.compose.foundation.layout.Column {
                Text("What isn't on this phone yet is added, also what you deleted here since the backup.")
                SwitchRow("Settings too", "They replace the ones here", withSettings) { withSettings = it }
            } },
            confirmButton = {
                Button(onClick = {
                    restoring = null
                    val settings = withSettings
                    StorageJobs.scope.launch {
                        StorageJobs.busy.first { !it }
                        StorageJobs.run("Restoring the backup…") { restoreBackup(ctx.applicationContext, store, uri, settings) }
                    }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("Cancel") } },
        )
    }

    if (confirm.isNotEmpty()) {
        val sel = inRange
        val onCards by androidx.compose.runtime.produceState(emptySet<String>(), confirm) { value = withContext(Dispatchers.IO) { store.photosOnWaitingCards() } }
        val (title, body) = when (confirm) {
            "photos" -> {
                val keep = chosenPhotos.count { it.name in onCards }
                "Delete ${counted(chosenPhotos.size - keep, "photo")}?" to ("From $label, ${mb(chosenBytes)}. Sentences, word " +
                    "breakdowns and talk history stay (just without the picture)." +
                    (if (keep > 0) " $keep photos on flashcards you haven't sent to Anki yet are kept." else "") +
                    " This can't be undone.")
            }
            "talk" -> "Delete ${counted(sel?.talk?.size ?: 0, "answer")}?" to ("From $label: what you said to the " +
                "clip, its answers, and conversation practice. Summaries of those days go too. Photos, sentences, words and flashcards stay. " +
                "This can't be undone.")
            else -> "Delete ${counted(sel?.sentences?.size ?: 0, "sentence")}?" to ("From $label, with their word " +
                "breakdowns and the summaries of those days. Photos, talk history, flashcards, Anki and your journal stay. This can't be undone.")
        }
        AlertDialog(shape = K.floating, containerColor = K.Panel,
            onDismissRequest = { confirm = "" },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                OutlinedButton(danger = true, onClick = {
                    val what = confirm
                    val files = chosenPhotos
                    confirm = ""
                    scope.launch(Dispatchers.IO) {
                        StorageJobs.run("Deleting…") { when (what) {
                            "photos" -> store.deletePhotos(files).let { (d, k) ->
                                "Deleted $d photos" + (if (k > 0) " (kept $k on flashcards)." else ".")
                            }
                            "talk" -> {
                                if (all) { AppState.conversation.value = emptyList(); AppState.practice.value = "" }
                                "Deleted ${store.deleteEntries(from, to, HistoryKinds.TALK)} talk history items."
                            }
                            else -> "Deleted ${store.deleteEntries(from, to, HistoryKinds.SENTENCES)} sentences."
                        } }
                        picked = emptySet()
                        StorageJobs.changed.value++
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = "" }) { Text("Cancel") } },
        )
    }
}

/** Writes a backup to the place you chose. A half-written one is removed. Returns what to say. */
private fun makeBackup(ctx: android.content.Context, store: Store, uri: Uri): String {
    var done = false
    try {
        val out = ctx.contentResolver.openOutputStream(uri) ?: return "Couldn't write there. Choose another place."
        val photos = Backup.write(ctx, store, out) { n, of -> StorageJobs.progress.value = "Making the backup… $n of $of photos…" }
        done = true
        AppState.log("Backup saved ($photos photos)")
        return "Backup saved, with ${counted(photos, "photo")}."
    } finally {
        if (!done) runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
    }
}

/** Returns what to say. */
private fun restoreBackup(ctx: android.content.Context, store: Store, uri: Uri, settings: Boolean): String {
    val input = ctx.contentResolver.openInputStream(uri) ?: return "That file can't be opened."
    return try {
        Backup.read(ctx, store, input, settings) { StorageJobs.progress.value = "Restoring the backup… $it photos…" }.text()
            .also { AppState.log("Backup: $it") }
    } catch (e: Backup.NotABackup) { e.message ?: "This isn't a Kotoba Lens backup." } finally { StorageJobs.changed.value++ }
}

/** Compresses old photos (from the button, or once a day if switched on). */
suspend fun compressNow(store: Store, s: Settings) = StorageJobs.run("Compressing old photos…") {
    val r = com.kotobalens.data.PhotoCompressor.compressOld(store.photos.listFiles()?.toList() ?: emptyList(),
        s.compressAfterDays, com.kotobalens.data.PhotoCompressor.level(s.compressLevel), store::replacePhoto) { n, of ->
        if (n % 20 == 0 || n == of) StorageJobs.progress.value = "Compressing old photos… $n of $of…"
    }
    StorageJobs.changed.value++
    "Compressed ${r.done} photos, saving ${mb(r.savedBytes)}."
}

private fun mb(bytes: Long): String =
    if (bytes < 1_000_000) "${bytes / 1000} KB" else "%.1f MB".format(bytes / 1_000_000.0)

private val thumbTime = SimpleDateFormat("HH:mm", Locale.US)

@Composable
private fun Thumb(f: File, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val bmp by com.kotobalens.ui.rememberThumb(f)
    Box(modifier.aspectRatio(4f / 3f).clip(K.control).background(K.ElementBg)
        .border(if (selected) 2.dp else 1.dp, if (selected) K.Accent else K.BorderSubtle, K.control).clickable { onClick() }) {
        bmp?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        val t = f.name.removeSuffix(".jpg").toLongOrNull()
        if (t != null) Text(thumbTime.format(Date(t)), color = Color(0xFFF8FAFD), style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).clip(K.control)
                .background(Color(0x99151A21)).padding(horizontal = 4.dp))
        // Signature moment 2: the tick appears with a short fade and settle (120 ms), no bounce
        AnimatedVisibility(selected, Modifier.align(Alignment.TopEnd).padding(4.dp),
            enter = fadeIn(tween(120)) + scaleIn(tween(120, easing = K.EaseOut), initialScale = 0.85f), exit = fadeOut(tween(80))) {
            Box(Modifier.size(20.dp).clip(androidx.compose.foundation.shape.CircleShape).background(K.Accent),
                contentAlignment = Alignment.Center) { Icon(KIcons.Check, "Chosen", Modifier.size(14.dp), tint = K.OnAccent) }
        }
    }
}
