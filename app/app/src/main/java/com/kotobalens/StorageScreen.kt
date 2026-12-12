package com.kotobalens

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.kotobalens.data.Exporter
import com.kotobalens.data.Store
import com.kotobalens.media.TimeLapse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Kinds of history line, so photos, talk and sentences can be deleted separately. */
object HistoryKinds {
    /** What you said to the clip and its answers, and conversation practice. */
    val TALK = setOf("voice", "conversation")
    /** The sentences it made about what you saw, with their word breakdowns. */
    val SENTENCES = setOf("narrate", "assistant", "sign", "quiz", "recap", "away")
}

/** Exports and time-lapses keep going (in the background service) if you leave the screen. */
object StorageJobs {
    val progress = MutableStateFlow("")
    val lastVideo = MutableStateFlow<Uri?>(null)
    val changed = MutableStateFlow(0)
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
    val lastVideo by StorageJobs.lastVideo.collectAsState()
    val days = remember(changed) { store.allDays() }
    var mode by remember { mutableStateOf("day") }        // pick, hour, day, week, all
    var day by remember { mutableStateOf(days.firstOrNull() ?: store.today()) }
    var hour by remember { mutableStateOf(java.time.LocalTime.now().hour) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var confirm by remember { mutableStateOf("") }        // "photos", "talk", "sentences" or ""
    var fps by remember { mutableStateOf(s.timelapseFps) }
    var clock by remember { mutableStateOf(s.timelapseClock) }
    val localScope = rememberCoroutineScope()
    val scope = NarratorService.instance?.scope ?: localScope
    val zone = ZoneId.systemDefault()

    fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    val date = runCatching { LocalDate.parse(day) }.getOrDefault(LocalDate.now())
    val (from, to) = when (mode) {
        "hour" -> date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli() to
            date.atTime(hour, 0).plusHours(1).atZone(zone).toInstant().toEpochMilli()
        "week" -> start(date.minusDays(6)) to start(date.plusDays(1))
        "all" -> 0L to Long.MAX_VALUE
        else -> start(date) to start(date.plusDays(1))
    }
    val label = when (mode) {
        "pick" -> "chosen photos from $day"
        "hour" -> "$day, %02d:00 to %02d:00".format(hour, (hour + 1) % 24)
        "week" -> "the week ${date.minusDays(6)} to $day"
        "all" -> "everything"
        else -> day
    }
    val fileLabel = when (mode) {
        "pick" -> "${day}_chosen"; "hour" -> "${day}_%02dh".format(hour)
        "week" -> "week_to_$day"; "all" -> "everything"; else -> day
    }

    // What's in the chosen time (loaded off the main thread)
    val inRange by produceState<Selection?>(null, from, to, changed) {
        value = withContext(Dispatchers.IO) {
            val p = store.photosIn(from, to)
            Selection(p, store.entriesIn(from, to, HistoryKinds.TALK), store.entriesIn(from, to, HistoryKinds.SENTENCES),
                p.sumOf { it.length() })
        }
    }
    val usage by produceState("", changed) {
        value = withContext(Dispatchers.IO) {
            val all = store.photos.listFiles() ?: emptyArray()
            "Photos on this phone: ${all.size} (${mb(all.sumOf { it.length() })}). " +
                "History: ${store.days().size} days."
        }
    }
    val chosenPhotos: List<File> = inRange?.photos?.let { p -> if (mode == "pick") p.filter { it.name in picked } else p } ?: emptyList()
    val chosenBytes = chosenPhotos.sumOf { it.length() }
    fun withTimes(files: List<File>) = files.map { it to (store.photoTime(it) ?: it.lastModified()) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            TextButton(onClick = onBack, icon = KIcons.Back, modifier = Modifier.padding(top = K.s8)) { Text("History") }
            Text("Photos and storage", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = K.s8))
            Hint(usage)
            Hint("Photos, talk history and sentences are kept and deleted separately, so you can clear out " +
                "photos and keep your words. Flashcards, Anki and your journal are never deleted here.")
            Choice("Choose", listOf("pick" to "Photos I pick", "hour" to "An hour", "day" to "A day",
                "week" to "A week", "all" to "Everything"), mode) { mode = it; picked = emptySet() }
            if (mode != "all") {
                Text(if (mode == "week") "The 7 days ending on" else "Day", style = MaterialTheme.typography.labelMedium,
                    color = K.TextMuted, modifier = Modifier.padding(top = K.s8))
                if (days.isEmpty()) Hint("No saved photos or history yet.")
                else Choice("", days.take(60).map { it to it.substring(5) }, day) { day = it; picked = emptySet() }
            }
            if (mode == "hour") {
                Choice("Hour", (0..23).map { it.toString() to "%02d:00".format(it) }, hour.toString()) { hour = it.toInt() }
            }
            Spacer(Modifier.height(8.dp))
            val sel = inRange
            if (sel == null) BusyLine("Counting…")
            else {
                Text("In $label:", fontWeight = FontWeight.Bold)
                Text(if (mode == "pick") "${chosenPhotos.size} of ${sel.photos.size} photos chosen (${mb(chosenBytes)})"
                    else "${sel.photos.size} photos (${mb(sel.bytes)})")
                if (mode != "pick") {
                    Text("${sel.talk.size} talk history items")
                    Text("${sel.sentences.size} sentences with word breakdowns")
                }
            }
        }

        if (mode == "pick") {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { picked = inRange?.photos?.map { it.name }?.toSet() ?: emptySet() }) { Text("Choose all") }
                    TextButton(onClick = { picked = emptySet() }) { Text("Clear") }
                }
                if (inRange?.photos?.isEmpty() == true) Hint("No photos saved on this day.")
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
            Title("Save")
            val busy = progress.endsWith("…")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = chosenPhotos.isNotEmpty() && !busy, onClick = {
                    val list = withTimes(chosenPhotos)
                    scope.launch(Dispatchers.IO) {
                        StorageJobs.progress.value = "Saving to the Gallery…"
                        val n = Exporter.toGallery(ctx, list) { StorageJobs.progress.value = "Saving to the Gallery… $it of ${list.size}…" }
                        StorageJobs.progress.value = "Saved $n photos to the Gallery (Pictures/Kotoba Lens)."
                    }
                }) { Text("Photos to Gallery") }
                OutlinedButton(enabled = (chosenPhotos.isNotEmpty() || mode != "pick") && !busy, onClick = {
                    val list = withTimes(chosenPhotos)
                    val hist = if (mode == "pick") emptyList() else
                        ((inRange?.talk ?: emptyList()) + (inRange?.sentences ?: emptyList())).sortedBy { it.time }
                    scope.launch(Dispatchers.IO) {
                        StorageJobs.progress.value = "Making a ZIP…"
                        val name = Exporter.toZip(ctx, fileLabel, list, hist) { StorageJobs.progress.value = "Making a ZIP… $it of ${list.size} photos…" }
                        StorageJobs.progress.value = if (name != null) "Saved $name to Downloads (photos and history)." else "Couldn't save the ZIP."
                    }
                }) { Text("ZIP to Downloads") }
            }
            Hint("The ZIP has the photos and the history (sentences, words and talk) as text, as a backup.")

            Title("Time-lapse")
            Hint("Turns the chosen photos into a video, one photo per frame. For a smooth one, switch on " +
                "Settings → History → Keep every photo.")
            Choice("Speed", listOf("4" to "Slow", "8" to "Normal", "15" to "Fast", "25" to "Very fast"), fps.toString()) {
                fps = it.toInt(); s.timelapseFps = fps
            }
            SwitchRow("Show the time in the corner", "", clock) { clock = it; s.timelapseClock = it }
            Button(enabled = chosenPhotos.size >= 2 && !busy, onClick = {
                val list = withTimes(chosenPhotos)
                scope.launch(Dispatchers.IO) {
                    StorageJobs.progress.value = "Making the time-lapse…"
                    StorageJobs.lastVideo.value = null
                    val tmp = File(ctx.cacheDir, "timelapse.mp4")
                    val err = TimeLapse.make(list, tmp, fps, clock) { n, of ->
                        if (n % 10 == 0 || n == of) StorageJobs.progress.value = "Making the time-lapse… $n of $of frames…"
                    }
                    if (err != null) { StorageJobs.progress.value = err; return@launch }
                    val uri = Exporter.videoToMovies(ctx, tmp, fileLabel)
                    tmp.delete()
                    StorageJobs.lastVideo.value = uri
                    StorageJobs.progress.value = if (uri != null) "Time-lapse saved to Movies/Kotoba Lens " +
                        "(${list.size} photos, ${"%.1f".format(list.size / fps.toFloat())} s)." else "Couldn't save the video."
                }
            }) { Text("Make a time-lapse of ${chosenPhotos.size} photos") }
            lastVideo?.let { uri ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            if (progress.isNotEmpty()) {
                if (busy) BusyLine(progress) else Text(progress, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = K.s8))
            }

            Title("Compress old photos")
            Hint("Makes photos older than ${s.compressAfterDays} days smaller (usually a third to half the space). " +
                "Each photo is marked inside its file once compressed, so it's never compressed twice. Works on " +
                "all saved photos, whatever is chosen above.")
            Choice("How much", listOf("gentle" to "Gentle (looks the same)", "strong" to "Strong (smallest)"), s.compressLevel) {
                s.compressLevel = it
            }
            NumberSetting("Older than (days)", s.compressAfterDays) { s.compressAfterDays = it }
            val waiting by produceState(-1, changed, ver) {
                value = withContext(Dispatchers.IO) {
                    com.kotobalens.data.PhotoCompressor.countWaiting(store.photos.listFiles()?.toList() ?: emptyList(), s.compressAfterDays)
                }
            }
            OutlinedButton(enabled = waiting > 0 && !busy, loading = progress.startsWith("Compressing"), onClick = {
                scope.launch(Dispatchers.IO) { compressNow(store, s) }
            }) { Text(when { waiting < 0 -> "Counting…"; waiting == 0 -> "Nothing to compress"; else -> "Compress $waiting photos" }) }
            SwitchRow("Do this by itself once a day", "", s.compressAuto) { s.compressAuto = it }

            Title("Delete")
            Hint("Each one asks first. Deleted items can't be brought back, so save a ZIP first if unsure.")
            OutlinedButton(danger = true, enabled = chosenPhotos.isNotEmpty() && !busy, onClick = { confirm = "photos" }) {
                Text(if (mode == "all") "Delete all photos" else "Delete these ${chosenPhotos.size} photos")
            }
            if (mode != "pick") {
                OutlinedButton(danger = true, enabled = (inRange?.talk?.isNotEmpty() == true) && !busy,
                    onClick = { confirm = "talk" }) {
                    Text(if (mode == "all") "Delete all talk history" else "Delete talk history (${inRange?.talk?.size ?: 0})")
                }
                OutlinedButton(danger = true, enabled = (inRange?.sentences?.isNotEmpty() == true) && !busy,
                    onClick = { confirm = "sentences" }) {
                    Text(if (mode == "all") "Delete all sentences and words" else "Delete sentences and words (${inRange?.sentences?.size ?: 0})")
                }
            } else Hint("To delete talk history or sentences, choose an hour, a day, a week or everything.")
            Spacer(Modifier.height(32.dp))
        }
    }

    if (confirm.isNotEmpty()) {
        val sel = inRange
        val onCards = remember(confirm) { store.photosOnWaitingCards() }
        val (title, body) = when (confirm) {
            "photos" -> {
                val keep = chosenPhotos.count { it.name in onCards }
                "Delete ${chosenPhotos.size - keep} photos?" to ("From $label, ${mb(chosenBytes)}. Sentences, word " +
                    "breakdowns and talk history stay (just without the picture)." +
                    (if (keep > 0) " $keep photos on flashcards you haven't sent to Anki yet are kept." else "") +
                    " This can't be undone.")
            }
            "talk" -> "Delete ${sel?.talk?.size ?: 0} talk history items?" to ("From $label: what you said to the " +
                "clip, its answers, and conversation practice. Photos, sentences, words and flashcards stay. " +
                "This can't be undone.")
            else -> "Delete ${sel?.sentences?.size ?: 0} sentences?" to ("From $label, with their word breakdowns. " +
                "Photos, talk history, flashcards, Anki and your journal stay. This can't be undone.")
        }
        AlertDialog(
            onDismissRequest = { confirm = "" },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                OutlinedButton(danger = true, onClick = {
                    val what = confirm
                    val files = chosenPhotos
                    confirm = ""
                    scope.launch(Dispatchers.IO) {
                        StorageJobs.progress.value = when (what) {
                            "photos" -> store.deletePhotos(files).let { (d, k) ->
                                "Deleted $d photos" + (if (k > 0) " (kept $k on flashcards)." else ".")
                            }
                            "talk" -> {
                                if (mode == "all") AppState.conversation.value = emptyList()
                                "Deleted ${store.deleteEntries(from, to, HistoryKinds.TALK)} talk history items."
                            }
                            else -> "Deleted ${store.deleteEntries(from, to, HistoryKinds.SENTENCES)} sentences."
                        }
                        picked = emptySet()
                        StorageJobs.changed.value++
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = "" }) { Text("Cancel") } },
        )
    }
}

/** Compresses old photos (from the button, or once a day if switched on). */
fun compressNow(store: Store, s: Settings) {
    StorageJobs.progress.value = "Compressing old photos…"
    val r = com.kotobalens.data.PhotoCompressor.compressOld(store.photos.listFiles()?.toList() ?: emptyList(),
        s.compressAfterDays, com.kotobalens.data.PhotoCompressor.level(s.compressLevel)) { n, of ->
        if (n % 20 == 0 || n == of) StorageJobs.progress.value = "Compressing old photos… $n of $of…"
    }
    StorageJobs.progress.value = "Compressed ${r.done} photos, saving ${mb(r.savedBytes)}."
    StorageJobs.changed.value++
}

private fun mb(bytes: Long): String =
    if (bytes < 1_000_000) "${bytes / 1000} KB" else "%.1f MB".format(bytes / 1_000_000.0)

private val thumbTime = SimpleDateFormat("HH:mm", Locale.US)

@Composable
private fun Thumb(f: File, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val bmp by produceState<ImageBitmap?>(null, f) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                var sample = 1
                while (o.outWidth / (sample * 2) >= 200) sample *= 2
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }.getOrNull()
        }
    }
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
