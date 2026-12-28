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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

// ====================================================================== History, summaries and memories
@Composable
fun HistoryScreen() {
    var view by Nav.historyView
    if (view == "photos") {
        androidx.activity.compose.BackHandler { view = "days" }
        StorageScreen(onBack = { view = "days" }); return
    }
    if (view == "files") { com.kotobalens.video.ClipCardScreen("Storage", onBack = { view = "photos" }); return }
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    s.changes.collectAsState().value
    val store = remember { Store(ctx) }
    // Read from storage in the background, so a long history never holds up the screen
    var days by remember { mutableStateOf(emptyList<String>()) }
    var daysLoaded by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf(store.today()) }   // journal and summary
    // Goes up whenever a sentence or photo is saved (or deleted), so the screen shows it straight away
    val saved by Store.changes.collectAsState()
    LaunchedEffect(Unit) {
        days = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.days() }
        days.firstOrNull()?.let { day = it }
        daysLoaded = true
    }
    LaunchedEffect(saved) {
        if (daysLoaded) days = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.days() }
    }
    val range = rememberRangeState("1d")
    val allKinds = HistoryKinds.TALK + HistoryKinds.SENTENCES
    var entries by remember { mutableStateOf(emptyList<Entry>()) }
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Entry>?>(null) }       // null: not searching
    var asked by remember { mutableStateOf("") }                       // the AI's answer to the search, "…" while it works
    var summary by remember { mutableStateOf("") }
    var part by Nav.historyPart
    val last by AppState.last.collectAsState()
    val scope = rememberCoroutineScope()
    val summing = jobState("summary:$day")
    LaunchedEffect(day, last, summing?.running) { summary = withContext(Dispatchers.IO) { store.summary(day) } }
    // Anything new moves "the last day" forward to now, so it shows up. Read once the range has moved, so the
    // new line is inside it (a read keyed on the old range could miss it).
    LaunchedEffect(saved, last) { if (!range.isAll && range.preset != "custom") range.now = System.currentTimeMillis() }
    LaunchedEffect(range.from, range.to, saved) {
        val from = range.from; val to = range.to
        entries = withContext(Dispatchers.IO) { store.entriesIn(from, to, allKinds) }
    }
    // Search as you type: all of history, on the phone (a pause first, so not on every letter)
    LaunchedEffect(query, saved) {
        val terms = com.kotobalens.assist.Search.terms(query)
        if (terms.isEmpty()) { found = null; asked = ""; return@LaunchedEffect }
        kotlinx.coroutines.delay(300)
        found = withContext(Dispatchers.IO) { store.search(terms, 0, Long.MAX_VALUE, 80) }
    }

    // One lazy list: only the rows on screen are built and their photos loaded, however long the range
    val sorted = remember(entries, found) { found ?: entries.sortedByDescending { it.time } }
    val keys = remember(sorted) { com.kotobalens.data.uniqueKeys(sorted) }
    androidx.compose.foundation.lazy.LazyColumn(state = Nav.historyList) {
      item {
        ScreenHeader("History") { IconAction(KIcons.Photo, "Photos and storage", { view = "photos" }) }
        if (daysLoaded && days.isEmpty() && part != "saved") {
            EmptyState("Nothing here yet", "Everything the clip says is kept here, with its photo.")
            return@item
        }
        SearchField(query, "Search, or ask a question") { query = it; asked = "" }
        if (query.isBlank()) {
            Spacer(Modifier.height(K.s12))
            val parts = buildList {
                add("said" to "All")
                if (s.mode != "assistant") add("journal" to "Journal")
                if (s.summaries) add("summary" to "Summary")
                add("saved" to "Saved")
            }
            if (parts.none { it.first == part }) part = "said"
            Segments(parts, part) { part = it }
            when (part) {
                "said" -> TimeRangePicker(range, "Show")
                "journal", "summary" -> DayPicker(day) { day = it }
            }
            when (part) {
                "journal" -> JournalSection(day, store)
                "summary" -> Panel(Modifier.padding(top = K.s8)) {
                    if (summary.isNotEmpty()) MarkdownText(summary)
                    else Text(if (summing?.running == true) "Writing it…" else "No summary for this day yet.", style = MaterialTheme.typography.bodyMedium, color = K.TextMuted)
                    OutlinedButton(onClick = {
                        val svc = service() ?: return@OutlinedButton
                        val d = day
                        // (what it says is shown from where it was saved; anything else is why there is none)
                        AiJobs.run(svc.scope, "summary:$d", "Writing it…") { svc.pipeline.summarise(d).let { if (it == svc.store.summary(d)) "" else it } }
                    }, loading = summing?.running == true, modifier = Modifier.padding(top = K.s16)) { Text(if (summary.isEmpty()) "Write a summary" else "Write it again") }
                    if (summing != null && !summing.running && summing.text.isNotEmpty()) Hint(summing.text, Modifier.padding(top = K.s8))
                }
                "saved" -> SavedSection(store)
                else -> if (entries.isEmpty()) EmptyState("Nothing in ${range.label}", "Choose a longer time above.")
            }
        } else {
            // The answer from the AI, only when asked for: typing alone never uses a call
            if (asked.isEmpty()) TextButton(onClick = {
                val svc = service() ?: run { asked = "Connect on Home first to ask."; return@TextButton }
                asked = "…"
                val q = query
                svc.scope.launch { val a = trying { svc.pipeline.askTyped(q) }.getOrElse { "That didn't work: ${it.message}" }; if (query == q) asked = a }
            }, icon = KIcons.Chat, modifier = Modifier.padding(top = K.s4)) { Text("Ask about this") }
            else Panel(Modifier.padding(top = K.s12)) { if (asked == "…") BusyLine("Looking through your history…") else Text(asked, style = MaterialTheme.typography.bodyLarge) }
            found?.let { l -> if (l.isEmpty()) EmptyState("No matches", "Try another word, in English or Japanese.")
                else Hint(if (l.size == 1) "1 match" else if (l.size == 80) "The 80 best matches" else "${l.size} matches, best first", Modifier.padding(start = K.s16, top = K.s16)) }
        }
        Spacer(Modifier.height(K.s8))
      }
      if ((days.isNotEmpty() && part == "said") || found != null) {
        val multiDay = found != null || range.to - range.from > 86_400_000L || range.isAll
        items(sorted.size, key = { keys[it] }) { i ->
            val e = sorted[i]
            val d = store.dayOf(e.time)
            val first = i == 0; val end = i == sorted.lastIndex
            // Days are headings when it's in time order; a search result says its own day
            val newDay = found == null && multiDay && (first || store.dayOf(sorted[i - 1].time) != d)
            val lastOfDay = end || (found == null && multiDay && store.dayOf(sorted[i + 1].time) != d)
            if (newDay) Text(java.time.LocalDate.parse(d).format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM")),
                style = MaterialTheme.typography.labelMedium, color = K.TextMuted, modifier = Modifier.padding(start = K.s16, top = if (first) K.s8 else K.s24, bottom = K.s8))
            val top = if (first || newDay) 20.dp else 0.dp; val bottom = if (lastOfDay) 20.dp else 0.dp
            Column(Modifier.clip(RoundedCornerShape(top, top, bottom, bottom)).background(K.Panel)) {
                HistoryRow(e, day = found != null)
                if (!lastOfDay) HorizontalDivider(Modifier.padding(horizontal = K.s16), color = K.BorderSubtle)
            }
        }
        item { Spacer(Modifier.height(K.s32)) }
      } else item { Spacer(Modifier.height(K.s32)) }
    }
}

/** Where you put things, and other facts you asked it to remember. */
@Composable
private fun SavedSection(store: Store) {
    val ctx = LocalContext.current
    val saved by Store.changes.collectAsState()
    var things by remember { mutableStateOf(emptyList<com.kotobalens.data.Thing>()) }
    var memories by remember { mutableStateOf(emptyList<com.kotobalens.data.Memory>()) }
    var adding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(saved) { withContext(Dispatchers.IO) { store.things() to store.memories() }.let { things = it.first; memories = it.second } }
    fun change(block: () -> Unit) { scope.launch { withContext(Dispatchers.IO) { block() } } }
    Group("Where things are") {
        if (things.isEmpty()) GroupItem {
            Text("Nothing saved", style = MaterialTheme.typography.bodyMedium)
            Hint("Say \"remember where I put this\". It takes a photo and tells you what it saved.", Modifier.padding(top = 2.dp))
        }
        for (t in things) {
            val f = remember(t.photo) { photoOf(ctx, t.photo) }
            val thumb = com.kotobalens.ui.rememberThumb(f).value
            var big by remember { mutableStateOf(false) }
            if (big && f != null) PhotoViewer(f) { big = false }
            Row(Modifier.fillMaxWidth().clickable(enabled = f != null) { big = true }.padding(start = K.s16, end = K.s8, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (thumb != null) { Image(thumb, "Photo", contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.size(52.dp).clip(K.control)); Spacer(Modifier.width(K.s12)) }
                else { Icon(KIcons.Pin, null, Modifier.size(22.dp), tint = K.Solid); Spacer(Modifier.width(K.s16)) }
                Column(Modifier.weight(1f)) {
                    Text(t.item.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium)
                    Text(t.place.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                }
                IconAction(KIcons.Close, "Forget this", { change { store.deleteThing(t.time) } })
            }
        }
    }
    Group("Memories") {
        if (memories.isEmpty()) GroupItem {
            Text("Nothing saved", style = MaterialTheme.typography.bodyMedium)
            Hint("Say \"remember that\" and any fact. It uses them when you ask something.", Modifier.padding(top = 2.dp))
        }
        for (m in memories.reversed()) ListRow(m.text, sub = java.time.LocalDate.parse(store.dayOf(m.time)).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")),
            trailing = { IconAction(KIcons.Close, "Forget this", { change { store.deleteMemory(m.time) } }) })
    }
    TextButton(onClick = { adding = true }, icon = KIcons.Plus, modifier = Modifier.padding(top = K.s4)) { Text("Add a memory") }
    if (adding) {
        var text by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(onDismissRequest = { adding = false }, shape = K.floating, containerColor = K.Panel,
            title = { Text("Add a memory", style = MaterialTheme.typography.titleLarge) },
            text = { OutlinedTextField(text, { text = it }, shape = K.control, colors = fieldColors(), maxLines = 4, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Button(onClick = { adding = false; val t = text.trim(); change { store.addMemory(t) } }, enabled = text.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } })
    }
}

/** One word from a sentence's breakdown. */
class Word(val w: String, val r: String, val m: String, val d: String, val dr: String = "")

fun parseWords(json: String): List<Word> = runCatching {
    val a = org.json.JSONArray(json)
    (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        Word(o.optString("w"), o.optString("r"), o.optString("m"), o.optString("d"), o.optString("dr"))
    }.filter { it.w.isNotBlank() }
}.getOrDefault(emptyList())

/** One line of history: its photo, what was said, and when. A tap opens its words. */
@Composable
fun HistoryRow(e: Entry, day: Boolean = false) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val words = remember(e.words) { parseWords(e.words) }
    val file = remember(e.photo) { photoOf(ctx, e.photo) }
    var bigPhoto by remember { mutableStateOf(false) }
    if (bigPhoto && file != null) PhotoViewer(file) { bigPhoto = false }
    val thumb = com.kotobalens.ui.rememberThumb(file).value
    Row(Modifier.fillMaxWidth().clickable(enabled = words.isNotEmpty(), onClickLabel = "Words") { open = !open }.padding(start = K.s16, end = K.s4, top = K.s12, bottom = K.s12),
        verticalAlignment = Alignment.Top) {
        if (thumb != null) {
            Image(bitmap = thumb, contentDescription = "Photo (tap to see it bigger)", contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(60.dp).clip(K.control).clickable(onClickLabel = "See the photo bigger") { bigPhoto = true })
            Spacer(Modifier.width(K.s12))
        }
        Column(Modifier.weight(1f)) {
            if (e.heard.isNotEmpty()) Text(e.heard, style = MaterialTheme.typography.bodySmall, color = K.TextMuted, modifier = Modifier.padding(bottom = 2.dp))
            if (e.ja.isNotEmpty()) Text(e.ja, fontSize = 17.sp, lineHeight = 25.sp)
            if (open && e.reading.isNotEmpty() && e.reading != e.ja) Text(e.reading, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            if (e.en.isNotEmpty()) Text(e.en, style = if (e.ja.isEmpty()) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                color = if (e.ja.isEmpty()) K.Text else K.TextMuted)
            if (e.note.isNotEmpty()) Text(e.note, style = MaterialTheme.typography.bodySmall, color = K.AccentText)
            val playing by (service()?.speech?.nowPlaying ?: kotlinx.coroutines.flow.MutableStateFlow<String?>(null)).collectAsState()
            val date = if (day) SimpleDateFormat("d MMM, ", Locale.getDefault()).format(Date(e.time)) else ""
            Text(if (playing == "history:" + e.time) "Playing" else date + timeFmt.format(Date(e.time)) + (if (e.practice.isNotEmpty()) "  ·  practised " + e.practice else ""),
                style = MaterialTheme.typography.labelSmall, color = if (playing == "history:" + e.time) K.AccentText else K.TextMuted, modifier = Modifier.padding(top = K.s4))
            if (open && words.isNotEmpty()) { Spacer(Modifier.height(K.s8)); WordTaps(e, words) }
        }
        if (e.ja.isNotEmpty() || e.en.isNotEmpty()) PlayEntryButton(e)
    }
}

/** One at a time and in order, and not stopped by leaving the screen. */
private val journalSaves = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + AppLog.errors("saving the diary"))

/** History > Journal: a diary entry for the day, written at your level, that you can edit and have checked. Edits save by themselves. */
@Composable
fun JournalSection(day: String, store: Store) {
    val job = jobState("journal:$day")
    val busy = job?.running == true
    var entry by remember(day) { mutableStateOf<org.json.JSONObject?>(null) }
    var text by remember(day) { mutableStateOf("") }
    var saved by remember(day) { mutableStateOf("") }         // what is on the phone
    LaunchedEffect(day, busy) {
        if (busy && entry != null) return@LaunchedEffect
        val e = withContext(journalSaves.coroutineContext.minusKey(kotlinx.coroutines.Job)) { store.journal(day) }     // (after any save still waiting)
        entry = e
        text = e?.let { it.optString("draft").ifEmpty { it.optString("ja") } } ?: ""
        saved = text
    }
    fun save() {
        val e = entry ?: return
        val t = text
        if (t == saved) return
        saved = t
        journalSaves.launch { store.saveJournalDraft(day, t, e.optString("ja")) }
    }
    LaunchedEffect(text) { kotlinx.coroutines.delay(800); save() }
    androidx.compose.runtime.DisposableEffect(day) { onDispose { save() } }
    var problem by remember(day) { mutableStateOf("") }
    var replace by remember(day) { mutableStateOf(false) }
    val e = entry
    fun write() {
        val svc = service() ?: run { problem = "Start the app on the Home tab first."; return }
        problem = ""
        AiJobs.run(svc.scope, "journal:$day", "Writing…") { svc.pipeline.writeJournal(day).second }
    }
    Spacer(Modifier.height(K.s8))
    if (e == null) Hint("A short diary entry for this day in Japanese, at your level. Rewrite it in your own words and have it checked.",
        Modifier.padding(start = K.s4, bottom = K.s12))
    else {
        OutlinedTextField(text, { text = it }, label = { Text("Your diary") }, shape = K.control, colors = fieldColors(), readOnly = busy,
            modifier = Modifier.fillMaxWidth())
        if (e.optString("reading").isNotBlank()) Hint(e.optString("reading"))
        if (e.optString("en").isNotBlank()) Text(e.optString("en"), style = MaterialTheme.typography.bodySmall)
        e.optJSONArray("notes")?.let { notes ->
            for (i in 0 until notes.length()) Row(Modifier.padding(top = K.s4), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(KIcons.Edit, null, Modifier.size(14.dp).padding(top = 2.dp), tint = K.AccentText)
                Text(notes.optString(i), style = MaterialTheme.typography.bodySmall)
            }
        }
        val mine = e.optString("mine")
        if (mine.isNotBlank() && mine != e.optString("ja")) {
            Text("What you wrote", style = MaterialTheme.typography.labelMedium, color = K.TextMuted, modifier = Modifier.padding(top = K.s12))
            Text(mine, style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // (asks first when there is something of yours in it)
        Button(onClick = { if (e != null && (e.optBoolean("edited") || text != e.optString("ja"))) replace = true else write() },
            enabled = !busy, loading = job?.text == "Writing…") { Text(if (e == null) "Write the entry" else "Write again") }
        if (e != null) OutlinedButton(onClick = {
            val svc = service() ?: run { problem = "Start the app on the Home tab first."; return@OutlinedButton }
            problem = ""
            save()
            val t = text
            AiJobs.run(svc.scope, "journal:$day", "Checking…") {
                svc.pipeline.checkJournal(day, t).let { (o, err) -> if (o != null) "Checked: corrections are listed above." else err } }
        }, enabled = !busy && text.isNotBlank(), loading = job?.text == "Checking…") { Text("Check my changes") }
        if (e != null) IconAction(KIcons.Play, "Read the diary aloud", {
            service()?.let { svc -> svc.scope.launch { svc.pipeline.speakJapanese(text) } }
        })
    }
    val msg = problem.ifEmpty { job?.takeIf { !it.running }?.text ?: "" }
    if (msg.isNotEmpty()) Hint(msg)
    if (replace) androidx.compose.material3.AlertDialog(onDismissRequest = { replace = false }, shape = K.floating, containerColor = K.Panel,
        title = { Text("Replace your diary?", style = MaterialTheme.typography.titleLarge) },
        text = { Text("What you wrote or had checked for this day is replaced by a new entry. This can't be undone.") },
        confirmButton = { OutlinedButton(onClick = { replace = false; write() }, danger = true) { Text("Replace") } },
        dismissButton = { TextButton(onClick = { replace = false }) { Text("Cancel") } })
}


/**
 * Anki-style furigana for a sentence ("壁[かべ]に 絵[え]が 飾[かざ]ってあります。"), built from its word
 * breakdown, so it costs nothing extra. Words are found in order; one that can't be found stays as written.
 */
fun sentenceFurigana(ja: String, words: List<Word>): String {
    val out = StringBuilder()
    var at = 0
    for (w in words) {
        if (w.r.isBlank() || w.w.none { it.code in 0x4E00..0x9FFF || it == '々' }) continue
        val i = ja.indexOf(w.w, at)
        if (i < 0) continue
        out.append(ja, at, i)
        val f = furigana(w.w, w.r)
        out.append(if (out.isEmpty() || f.startsWith(" ")) f else " $f")
        at = i + w.w.length
    }
    out.append(ja.substring(at))
    return out.toString()
}

/**
 * The words of a sentence as chips: a tap says the word (phone voice) and shows its reading and meaning, with
 * buttons to add it to the flashcards or send it straight to Anki. Used in History and on Home.
 */
@Composable
fun WordTaps(e: Entry, words: List<Word>) {
    val ctx = LocalContext.current
    var picked by remember(e.time) { mutableStateOf<Word?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (w in words) {
            val on = picked == w
            Box(Modifier.clip(K.control).background(if (on) K.AccentSubtle else K.ElementBg)
                .clickable {
                    picked = w
                    // Said in the phone's own voice; the reading, so a single kanji is read as in the sentence
                    service()?.let { svc -> svc.speech.sayWord(svc.scope, "word:" + e.time + ":" + w.w, w.r.ifBlank { w.w }) }
                }.padding(horizontal = 12.dp, vertical = K.s8)) {
                Text(w.w, fontSize = 16.sp, color = if (on) K.AccentText else K.Text)
            }
        }
    }
    picked?.let { w ->
        Text((if (w.r.isNotBlank() && w.r != w.w) w.r + "  " else "") + w.m, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 10.dp))
        if (w.d.isNotBlank() && w.d != w.w) Hint("Dictionary form: " + w.d)
        // The card is the dictionary form (飾る), so it takes that form's reading (かざる), not the
        // sentence's (かざって). Older sentences have no such reading: then it's left for Jisho in the
        // card editor rather than guessed wrong.
        fun makeCard(): com.kotobalens.data.Card {
            val word = w.d.ifBlank { w.w }
            val reading = if (word == w.w) w.r else w.dr
            return com.kotobalens.data.Card(System.currentTimeMillis(), word, furigana(word, reading),
                reading, w.m, e.ja, sentenceFurigana(e.ja, words), e.en, e.photo)
        }
        fun toast(t: String) = android.widget.Toast.makeText(ctx, t, android.widget.Toast.LENGTH_LONG).show()
        val tapScope = rememberCoroutineScope()
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
            // Adds it to Learn → flashcards, to check and send to Anki later (several at once)
            TextButton(onClick = {
                val c = makeCard()
                val app = ctx.applicationContext
                tapScope.launch {
                    // The card file is read and written in the background
                    val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val store = Store(app)
                        val have = store.cards().firstOrNull { it.word == c.word }
                        when {
                            have?.exported == true -> "${c.word} was already sent to Anki."
                            have != null -> "${c.word} is already waiting in Learn → flashcards. It goes to Anki when you send it from there."
                            store.addCard(c) -> "Added to Learn → flashcards. It goes to Anki when you send it from there."
                            else -> "Couldn't add it."
                        }
                    }
                    toast(msg)
                }
            }) { Text("Add to flashcards") }
            // Straight into AnkiDroid
            TextButton(onClick = {
                val svc = service() ?: run { toast("Start the app on the Home tab first."); return@TextButton }
                val store = svc.store
                val made = makeCard()
                tapScope.launch {
                    val c = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val have = store.cards().firstOrNull { it.word == made.word }
                        if (have?.exported == true) null else have ?: made.also { store.addCard(it) }
                    }
                    if (c == null) { toast("${made.word} was already sent to Anki."); return@launch }
                    toast("Sending ${c.word} to Anki…")
                    svc.scope.launch {
                        val msg = svc.anki.export(listOf(c))
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(msg) }
                    }
                }
            }) { Text("Send to Anki now") }
        }
    }
}

/** Play / stop for one sentence (the ▶ in History and on Home). */
@Composable
fun PlayEntryButton(e: Entry) {
    val ctx = LocalContext.current
    // Play / stop. The id ties the button to this sentence, so only its icon changes.
    val id = "history:" + e.time
    val svc = service()
    val playingId by (svc?.speech?.nowPlaying ?: kotlinx.coroutines.flow.MutableStateFlow<String?>(null)).collectAsState()
    val preparing by (svc?.speech?.preparing ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
    val mine = playingId == id
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        if (mine && preparing) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp),
            strokeWidth = 2.dp, color = K.AccentText)
        else IconAction(if (mine) KIcons.Pause else KIcons.Play, if (mine) "Stop" else "Play", {
            val s2 = service() ?: return@IconAction
            if (!mine && s2.speech.volumeOff()) android.widget.Toast.makeText(ctx,
                "Your media volume is off", android.widget.Toast.LENGTH_SHORT).show()
            s2.speech.toggle(s2.scope, id, if (e.ja.isNotEmpty()) listOf(Say(e.ja, false)) else listOf(Say(e.en, true)))
        })
    }
}
