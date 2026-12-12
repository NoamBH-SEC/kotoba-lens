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

class MainActivity : ComponentActivity() {
    private lateinit var settings: Settings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings.get(this)
        // Light theme only: dark status and navigation bar icons on the light background
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.light(0xFFF7F9FC.toInt(), 0xFFF7F9FC.toInt()),
            navigationBarStyle = androidx.activity.SystemBarStyle.light(0xFFF7F9FC.toInt(), 0xFFF7F9FC.toInt()),
        )
        setContent { KotobaTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        applyScreenOn()
    }

    fun applyScreenOn() {
        if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

private fun service(): NarratorService? = NarratorService.instance

private val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

// ====================================================================== the app
@Composable
fun App() {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(0) }   // kept when the phone rotates
    val needed = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
            else add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    fun granted() = needed.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    var hasPerms by remember { mutableStateOf(granted()) }
    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPerms = granted()
        if (hasPerms) NarratorService.start(ctx)
    }
    LaunchedEffect(Unit) {
        if (hasPerms) { if (NarratorService.instance == null) NarratorService.start(ctx) }
        else askPerms.launch(needed.toTypedArray())
    }

    Scaffold(containerColor = K.AppBg, bottomBar = { TabBar(tab) { tab = it } }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = K.s16)) {
            if (!hasPerms) {
                Panel(Modifier.padding(top = K.s12)) {
                    Text("Kotoba Lens needs Bluetooth to talk to the clip, and notifications to keep running in your pocket.")
                    Spacer(Modifier.height(K.s12))
                    Button(onClick = { askPerms.launch(needed.toTypedArray()) }) { Text("Allow Bluetooth and notifications") }
                }
            }
            when (tab) {
                0 -> HomeScreen()
                1 -> HistoryScreen()
                2 -> LearnScreen()
                3 -> ClipScreen()
                else -> SettingsScreen()
            }
        }
    }
}

/** The tab bar: quieter than the content. Switching is instant. */
@Composable
fun TabBar(tab: Int, onTab: (Int) -> Unit) {
    val tabs = listOf(KIcons.Home to "Home", KIcons.History to "History", KIcons.Learn to "Learn",
        KIcons.Clip to "Clip", KIcons.Settings to "Settings")
    Column(Modifier.fillMaxWidth().background(K.AppBg).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(K.BorderSubtle))
        Row(Modifier.fillMaxWidth().height(58.dp)) {
            tabs.forEachIndexed { i, (icon, name) ->
                val on = tab == i
                Column(Modifier.weight(1f).fillMaxHeight()
                    .clickable(role = androidx.compose.ui.semantics.Role.Tab, onClickLabel = name) { onTab(i) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(icon, null, Modifier.size(22.dp), tint = if (on) K.Accent else K.Solid)
                    Spacer(Modifier.height(2.dp))
                    Text(name, style = MaterialTheme.typography.labelSmall, color = if (on) K.AccentText else K.TextMuted)
                }
            }
        }
    }
}

// ====================================================================== Home
@Composable
fun HomeScreen() {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val ver by s.changes.collectAsState()
    val conn by AppState.conn.collectAsState()
    val detail by AppState.connDetail.collectAsState()
    val battery by AppState.battery.collectAsState()
    val paused by AppState.paused.collectAsState()
    val busy by AppState.busy.collectAsState()
    val last by AppState.last.collectAsState()
    val quiz by AppState.quizQuestion.collectAsState()
    val running by AppState.running.collectAsState()
    val log by AppState.log.collectAsState()
    var showLog by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    ver.hashCode()

    val reduced = reducedMotion()

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("Kotoba Lens")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                StatusDot(when (conn) { Conn.READY -> if (paused) K.Amber else K.Green; Conn.OFF -> K.Solid; else -> K.Amber })
                Text(when (conn) {
                    Conn.READY -> if (paused) "Clip connected, paused" else "Clip connected"
                    Conn.PAIRING -> "Pairing"; Conn.CONNECTING -> "Connecting"
                    Conn.SCANNING -> "Looking for the clip"; Conn.OFF -> if (running) "Bluetooth is off" else "Stopped"
                }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (battery >= 0) {
                    Icon(KIcons.Battery, "Clip battery", Modifier.size(16.dp), tint = K.Solid)
                    Text("$battery%", style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                }
            }
            if (detail.isNotEmpty() && conn != Conn.READY) Hint(detail, Modifier.padding(top = K.s4))
            Hint(if (s.mode == "assistant") "Full assistant mode" else "Japanese sentences mode", Modifier.padding(top = K.s4))
            BusyLine(busy)
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
                if (running) {
                    OutlinedButton(onClick = { service()?.setPaused(!paused) }, icon = if (paused) KIcons.Play else KIcons.Pause) {
                        Text(if (paused) "Resume" else "Pause")
                    }
                    TextButton(onClick = { NarratorService.stop(ctx) }) { Text("Stop") }
                } else Button(onClick = { NarratorService.start(ctx) }, icon = KIcons.Play) { Text("Start") }
            }
        }

        Spacer(Modifier.height(K.s12))
        Panel {
            // Signature moment 1: a new sentence fades and rises in, 200 ms (fade only with reduced motion)
            AnimatedContent(
                targetState = last,
                contentKey = { it?.time },
                transitionSpec = {
                    (fadeIn(tween(200, easing = K.EaseOut)) +
                        slideInVertically(tween(200, easing = K.EaseOut)) { if (reduced) 0 else it / 10 }) togetherWith
                        fadeOut(tween(120))
                },
                label = "sentence",
            ) { e ->
                Column(Modifier.fillMaxWidth()) {
                    if (e == null) EmptyState("No sentences yet",
                        "Press the clip's button once, or tap Look now. What it says appears here.")
                    else {
                        if (e.heard.isNotEmpty()) Hint("You said: ${e.heard}", Modifier.padding(bottom = K.s4))
                        if (e.ja.isNotEmpty()) Text(e.ja, fontSize = 26.sp, lineHeight = 36.sp)
                        if (e.reading.isNotEmpty() && e.reading != e.ja) Text(e.reading, fontSize = 16.sp, color = K.TextMuted)
                        if (e.en.isNotEmpty()) Text(e.en, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = K.s8))
                        if (e.note.isNotEmpty()) Row(Modifier.padding(top = K.s8), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(KIcons.Info, null, Modifier.size(16.dp).padding(top = 2.dp), tint = K.Accent)
                            Text(e.note, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(timeFmt.format(Date(e.time)) + "  ·  " + e.model, style = MaterialTheme.typography.labelSmall,
                            color = K.TextMuted, modifier = Modifier.padding(top = K.s8))
                    }
                }
            }
            if (quiz.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = K.s12), color = K.BorderSubtle)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(KIcons.Question, null, Modifier.size(16.dp).padding(top = 2.dp), tint = K.Accent)
                    Text(quiz, style = MaterialTheme.typography.bodyMedium)
                }
                Hint("Press the clip 3 times and answer, or twice to hear the answer.", Modifier.padding(top = K.s4))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
                Button(onClick = { service()?.captureNow() }, enabled = conn == Conn.READY, icon = KIcons.Look) { Text("Look now") }
                OutlinedButton(onClick = { service()?.repeatLast() }, enabled = last != null, icon = KIcons.Repeat) { Text("Repeat") }
                OutlinedButton(onClick = { service()?.startTalking() }, enabled = conn == Conn.READY, icon = KIcons.Mic) { Text("Talk") }
            }
            if (conn != Conn.READY && running) Hint("Look now and Talk work once the clip is connected.", Modifier.padding(top = K.s8))
        }

        Title("Mode")
        Choice("", listOf("narrate" to "Japanese sentences", "assistant" to "Full assistant"), s.mode) { s.mode = it }
        Hint(if (s.mode == "assistant") "Identifies things, translates text, remembers what you tell it and answers questions."
        else "Says one natural Japanese sentence about what you're doing.")

        SwitchRow("Keep screen on", "Needed for offline AI: Android only lets it run while the app is on screen.",
            s.keepScreenOn) { s.keepScreenOn = it; (ctx as? MainActivity)?.applyScreenOn() }

        Title("Ask")
        OutlinedTextField(value = question, onValueChange = { question = it }, colors = fieldColors(),
            label = { Text("Type a question, e.g. How do I say \"I'm tired\"?") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
            OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                answer = "…"
                scope.launch { answer = svc.pipeline.askTyped(question) }
            }, enabled = question.isNotBlank() && running, loading = answer == "…") { Text("Ask") }
            if (answer.isNotEmpty() && answer != "…") TextButton(onClick = {
                val svc = service() ?: return@TextButton
                svc.scope.launch { svc.speech.speak(listOf(Say(answer, true))) }
            }, icon = KIcons.Play) { Text("Read it out") }
        }
        if (answer.isNotEmpty() && answer != "…") Text(answer, modifier = Modifier.padding(vertical = K.s8))
        if (!running) Hint("Start the app above to ask questions.")

        Title("Clip button")
        for ((press, what) in listOf("1 press" to "Describe now", "2 presses" to "Repeat, or hear the quiz answer",
            "3 presses" to "Talk to it", "Hold 2 s" to "Pause or resume", "Hold 6 s" to "Let a new phone pair")) {
            Row(Modifier.padding(vertical = 3.dp)) {
                Text(press, style = MaterialTheme.typography.labelMedium, color = K.TextMuted, modifier = Modifier.width(88.dp))
                Text(what, style = MaterialTheme.typography.bodySmall)
            }
        }
        Hint("A home screen widget with Look, Repeat and Pause is also available: long-press your home screen, " +
            "tap Widgets, then Kotoba Lens.", Modifier.padding(top = K.s12))

        TextButton(onClick = { showLog = !showLog }, modifier = Modifier.padding(top = K.s16)) {
            Text(if (showLog) "Hide activity log" else "Show activity log")
        }
        if (showLog) {
            if (log.isEmpty()) Hint("Nothing logged yet.")
            for (line in log.takeLast(40).reversed()) Text(line, fontSize = 12.sp, lineHeight = 16.sp,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = K.TextMuted)
        }
        Spacer(Modifier.height(K.s24))
    }
}

// ====================================================================== History, summaries and memories
@Composable
fun HistoryScreen() {
    var view by remember { mutableStateOf("days") }
    if (view == "photos") { StorageScreen(onBack = { view = "days" }); return }
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val store = remember { Store(ctx) }
    val days = remember { store.days() }
    var day by remember { mutableStateOf(days.firstOrNull() ?: store.today()) }
    var entries by remember { mutableStateOf(store.entries(day)) }
    var summary by remember { mutableStateOf(store.summary(day)) }
    var memories by remember { mutableStateOf(store.memories()) }
    var newMemory by remember { mutableStateOf("") }
    val last by AppState.last.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(day, last) { entries = store.entries(day); summary = store.summary(day) }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("History") {
            TextButton(onClick = { view = "photos" }) {
                Text("Photos and storage")
                Icon(KIcons.ChevronRight, null, Modifier.size(16.dp))
            }
        }
        if (days.isEmpty()) {
            EmptyState("Nothing saved yet", "Every sentence the clip says is kept here by day, with its photo and " +
                "word breakdown. Start the app on the Home tab and press the clip's button.")
            return@Column
        }
        Choice("", days.take(30).map { it to it.substring(5) }, day) { day = it }
        if (s.summaries) {
            Title("Summary")
            if (summary.isNotEmpty()) Text(summary) else Hint("No summary yet for this day.")
            OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                summary = "Working…"
                scope.launch { summary = svc.pipeline.summarise(day) }
            }, loading = summary == "Working…") { Text("Summarise this day") }

            Title("Memories")
            Hint("Things you asked it to remember (press the clip 3 times and say \"remember that…\"). " +
                "Full assistant mode uses them.")
            for (m in memories.reversed()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("• " + m.text, modifier = Modifier.weight(1f))
                    TextButton(onClick = { store.deleteMemory(m.time); memories = store.memories() }) { Text("Delete") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newMemory, { newMemory = it }, label = { Text("Add a memory") }, colors = fieldColors(),
                    modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    if (newMemory.isNotBlank()) { store.addMemory(newMemory.trim()); newMemory = ""; memories = store.memories() }
                }) { Text("Add") }
            }
        }
        JournalSection(day, store)

        Title("What it said (${entries.size})")
        if (entries.isEmpty()) Hint("Nothing said on this day.")
        for (e in entries.reversed()) HistoryRow(e)
        Spacer(Modifier.height(24.dp))
    }
}

/** One word from a sentence's breakdown. */
class Word(val w: String, val r: String, val m: String, val d: String)

fun parseWords(json: String): List<Word> = runCatching {
    val a = org.json.JSONArray(json)
    (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        Word(o.optString("w"), o.optString("r"), o.optString("m"), o.optString("d"))
    }.filter { it.w.isNotBlank() }
}.getOrDefault(emptyList())

@Composable
fun HistoryRow(e: Entry) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Word?>(null) }
    val words = remember(e.words) { parseWords(e.words) }
    // The photo the sentence was about (Settings → Save photos), shown small
    val thumb = remember(e.photo) {
        if (e.photo.isBlank()) null else runCatching {
            BitmapFactory.decodeFile(File(ctx.filesDir, "photos/" + e.photo).path,
                BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap()
        }.getOrNull()
    }
    Column(Modifier.fillMaxWidth().padding(top = K.s8)) {
        Row(verticalAlignment = Alignment.Top) {
            if (thumb != null) {
                Image(bitmap = thumb, contentDescription = "Photo", contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.width(88.dp).height(66.dp).clip(K.control).border(1.dp, K.BorderSubtle, K.control))
                Spacer(Modifier.width(K.s12))
            }
            Column(Modifier.weight(1f)) {
                if (e.ja.isNotEmpty()) Text(e.ja, fontSize = 18.sp,
                    modifier = androidx.compose.ui.Modifier.clickable { open = !open })
                if (e.reading.isNotEmpty() && e.reading != e.ja) Hint(e.reading)
                if (e.en.isNotEmpty()) Text(e.en, style = MaterialTheme.typography.bodySmall)
                if (e.note.isNotEmpty()) Text(e.note, style = MaterialTheme.typography.bodySmall, color = K.AccentText)
                if (e.heard.isNotEmpty()) Hint("You said: " + e.heard)
                Text(timeFmt.format(Date(e.time)) + "  ·  " + e.kind + if (words.isNotEmpty() && !open) "  ·  tap for words" else "",
                    style = MaterialTheme.typography.labelSmall, color = K.TextMuted, modifier = Modifier.padding(top = 2.dp))
                if (open && words.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (w in words) {
                            val on = picked == w
                            Box(Modifier.clip(K.control).background(if (on) K.AccentSubtle else K.Panel)
                                .border(1.dp, if (on) K.AccentBorder else K.BorderSubtle, K.control)
                                .clickable { picked = if (on) null else w }.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                Text(w.w, fontSize = 16.sp, color = if (on) K.AccentText else K.Text)
                            }
                        }
                    }
                    picked?.let { w ->
                        Text(w.w + (if (w.r.isNotBlank() && w.r != w.w) "  [" + w.r + "]" else "") + "  " + w.m,
                            fontWeight = FontWeight.Bold)
                        if (w.d.isNotBlank() && w.d != w.w) Hint("Dictionary form: " + w.d)
                        TextButton(onClick = {
                            val word = w.d.ifBlank { w.w }
                            val furi = if (w.r.isNotBlank() && w.r != word) "$word[${w.r}]" else word
                            val added = Store(ctx).addCard(com.kotobalens.data.Card(System.currentTimeMillis(), word,
                                furi, w.r, w.m, e.ja, e.ja, e.en, e.photo))
                            android.widget.Toast.makeText(ctx, if (added) "Added to flashcards" else "Already in your flashcards",
                                android.widget.Toast.LENGTH_SHORT).show()
                        }) { Text("Add as a flashcard") }
                    }
                }
            }
            if (e.ja.isNotEmpty()) IconAction(KIcons.Play, "Say it again", {
                val svc = service() ?: return@IconAction
                svc.scope.launch { svc.speech.speak(listOf(Say(e.ja, false))) }
            })
        }
        HorizontalDivider(Modifier.padding(top = K.s8), color = K.BorderSubtle)
    }
}

// ====================================================================== Learn: recap, flashcards, Anki, quiz
@Composable
fun LearnScreen() {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val ver by s.changes.collectAsState()
    val store = remember { Store(ctx) }
    var cards by remember { mutableStateOf(store.cards()) }
    var recap by remember { mutableStateOf<Pipeline.Recap?>(null) }
    var ankiMsg by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var hasAnkiPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, AnkiExport.PERMISSION) == PackageManager.PERMISSION_GRANTED)
    }
    val askAnki = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasAnkiPerm = it }
    val busy by AppState.busy.collectAsState()
    val scope = rememberCoroutineScope()
    ver.hashCode()

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("Learn")
        ProgressSection(store, s)
        SwitchRow("Japanese learning extras", "Pronunciation practice, \"How do I say…?\", reading signs and menus, " +
            "flashcards and quiz.", s.extras) { s.extras = it }
        if (!s.extras) { Hint("Turn this on to use the features below."); return@Column }
        SwitchRow("Quiz mode", "The clip asks you what things are called instead of narrating. " +
            "Answer by pressing 3 times; press twice to hear the answer.", s.quiz) { s.quiz = it }

        Title("Use what you've studied")
        SwitchRow("Use my Anki progress", "Builds sentences mostly from the words you've studied in your " +
            "\"${s.ankiNoteType}\" deck, plus at most one new word, usually the next one in your deck. Reads " +
            "AnkiDroid every 6 hours; nothing in Anki is changed.", s.useAnkiProgress) {
            s.useAnkiProgress = it
            if (it) service()?.let { svc -> scope.launch { ankiMsg = svc.ankiProgress.refresh() } }
        }
        if (s.useAnkiProgress) {
            if (!hasAnkiPerm) OutlinedButton(onClick = { askAnki.launch(AnkiExport.PERMISSION) }) { Text("Allow access to AnkiDroid") }
            OutlinedButton(onClick = {
                service()?.let { svc -> ankiMsg = "Reading AnkiDroid…"; scope.launch { ankiMsg = svc.ankiProgress.refresh() } }
            }) { Text("Read my deck now") }
            if (ankiMsg.isNotEmpty()) Hint(ankiMsg)
        }

        Title("Daily recap")
        Hint("A short story of your day in easy Japanese, and the most useful words from it added as flashcards.")
        OutlinedButton(onClick = {
            val svc = service() ?: run { message = "Start the app on the Home tab first."; return@OutlinedButton }
            message = "Making the recap…"
            scope.launch {
                val r = svc.pipeline.dailyRecap(store.today())
                recap = r
                message = if (r.error.isNotEmpty()) r.error else "Added ${r.cards} new flashcard(s)."
                cards = store.cards()
            }
        }, loading = message == "Making the recap…") { Text("Make today's recap") }
        recap?.let { r ->
            if (r.ja.isNotEmpty()) {
                Text(r.ja, fontSize = 18.sp, modifier = Modifier.padding(top = 8.dp))
                Hint(r.reading)
                Text(r.en, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { service()?.let { svc -> svc.scope.launch { svc.pipeline.speakRecap(r) } } }) {
                    Text("Listen")
                }
            }
        }

        Title("Flashcards (Kaishi 1.5k format)")
        val waiting = cards.filter { !it.exported }
        Hint("${waiting.size} waiting, ${cards.size - waiting.size} already sent to Anki. Cards are added as you go " +
            "and by the daily recap. They go into AnkiDroid with your Kaishi 1.5k note type, including word and " +
            "sentence audio and the photo.")
        if (!hasAnkiPerm) OutlinedButton(onClick = { askAnki.launch(AnkiExport.PERMISSION) }) { Text("Allow access to AnkiDroid") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val svc = service() ?: run { message = "Start the app on the Home tab first."; return@Button }
                message = "Sending to AnkiDroid…"
                scope.launch { message = svc.anki.export(waiting); cards = store.cards() }
            }, enabled = waiting.isNotEmpty() && busy.isEmpty()) { Text("Send to AnkiDroid") }
            OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                val f = svc.anki.exportTsv(waiting.ifEmpty { cards })
                ctx.startActivity(Intent.createChooser(svc.anki.shareIntent(f), "Save cards"))
            }, enabled = cards.isNotEmpty()) { Text("Save as file") }
        }
        if (message.isNotEmpty()) Text(message, modifier = Modifier.padding(vertical = 6.dp))
        if (busy.isNotEmpty()) Hint(busy)
        for (c in cards.reversed()) CardRow(c) { store.deleteCard(c.id); cards = store.cards() }

        Title("Conversation practice")
        SwitchRow("Conversation practice", "While on, talking to the clip (3 presses) is a chat in Japanese at " +
            "your level instead of questions and commands, with gentle corrections. Leave it off while you " +
            "aren't speaking; you can also type your replies below.", s.conversation) { s.conversation = it }
        if (s.conversation) {
            val conv by AppState.conversation.collectAsState()
            var reply by remember { mutableStateOf("") }
            for ((who, text) in conv) Column(Modifier.padding(vertical = K.s4)) {
                Text(if (who == "Partner") "Partner" else "You", style = MaterialTheme.typography.labelSmall,
                    color = if (who == "Partner") K.AccentText else K.TextMuted)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { service()?.let { svc -> svc.scope.launch { svc.pipeline.startConversation() } } }) {
                    Text(if (conv.isEmpty()) "Start a conversation" else "Start again")
                }
                if (conv.isNotEmpty()) OutlinedButton(onClick = { service()?.pipeline?.endConversation() }) { Text("End") }
            }
            if (conv.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(reply, { reply = it }, label = { Text("Type your reply (Japanese or English)") }, colors = fieldColors(),
                    modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    val t = reply.trim(); reply = ""
                    if (t.isNotEmpty()) service()?.let { svc -> svc.scope.launch { svc.pipeline.conversationTyped(t) } }
                }) { Text("Send") }
            }
        }

        Title("Practice with the clip")
        Hint("• Pronunciation: after it says a sentence, press 3 times and say it back. It scores you and gives a tip.\n" +
            "• How do I say…?: press 3 times and ask (\"How do I say 'where is the station'?\").\n" +
            "• Signs and menus: point at Japanese text and press once; it reads it and explains it.")
        SwitchRow("Pronunciation practice", "", s.pronunciation) { s.pronunciation = it }
        SwitchRow("How do I say…?", "", s.howToSay) { s.howToSay = it }
        SwitchRow("Read signs and menus", "", s.readSigns) { s.readSigns = it }
        SwitchRow("Make flashcards", "", s.flashcards) { s.flashcards = it }
        Spacer(Modifier.height(24.dp))
    }
}

/** History > Journal: a diary entry for the day, written at your level, that you can edit and have checked. */
@Composable
fun JournalSection(day: String, store: Store) {
    val scope = rememberCoroutineScope()
    var entry by remember(day) { mutableStateOf(store.journal(day)) }
    var text by remember(day) { mutableStateOf(entry?.optString("ja") ?: "") }
    var msg by remember(day) { mutableStateOf("") }
    Title("Journal")
    val e = entry
    if (e == null) Hint("A short diary entry about this day, in Japanese at your level, written from what the " +
        "clip saw. You can rewrite it in your own words and have it checked.")
    else {
        OutlinedTextField(text, { text = it }, label = { Text("Your diary (edit it in your own words)") }, colors = fieldColors(),
            modifier = Modifier.fillMaxWidth())
        if (e.optString("reading").isNotBlank()) Hint(e.optString("reading"))
        if (e.optString("en").isNotBlank()) Text(e.optString("en"), style = MaterialTheme.typography.bodySmall)
        e.optJSONArray("notes")?.let { notes ->
            for (i in 0 until notes.length()) Row(Modifier.padding(top = K.s4), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(KIcons.Edit, null, Modifier.size(14.dp).padding(top = 2.dp), tint = K.Accent)
                Text(notes.optString(i), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            val svc = service() ?: run { msg = "Start the app on the Home tab first."; return@Button }
            msg = "Writing…"
            scope.launch {
                val (o, err) = svc.pipeline.writeJournal(day)
                if (o != null) { entry = o; text = o.optString("ja"); msg = "" } else msg = err
            }
        }, loading = msg == "Writing…") { Text(if (e == null) "Write this day's journal" else "Write again") }
        if (e != null) OutlinedButton(onClick = {
            val svc = service() ?: return@OutlinedButton
            msg = "Checking…"
            scope.launch {
                val (o, err) = svc.pipeline.checkJournal(day, text)
                if (o != null) { entry = o; text = o.optString("ja"); msg = "Checked: corrections are listed above." } else msg = err
            }
        }) { Text("Check my changes") }
        if (e != null) IconAction(KIcons.Play, "Read the diary aloud", {
            service()?.let { svc -> svc.scope.launch { svc.pipeline.speakJapanese(text) } }
        })
    }
    if (msg.isNotEmpty()) Hint(msg)
}

/** Settings > Privacy: places where the clip pauses itself, and face blurring. */
@Composable
fun PrivacySettings(s: Settings) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var places by remember { mutableStateOf(com.kotobalens.privacy.PrivacyGuard.places(s)) }
    var name by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        msg = if (com.kotobalens.privacy.PrivacyGuard.hasPermission(ctx)) "Location allowed. Tap Pause here again." else "Location wasn't allowed."
    }
    Title("Privacy")
    SwitchRow("Blur faces", "Faces are pixelated on the phone before a photo is sent to Google or saved. " +
        "Adds a fraction of a second.", s.blurFaces) { s.blurFaces = it }
    Text("Private places", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = K.s12))
    Hint("The clip pauses by itself in these places and resumes when you leave (checked every 2 minutes). " +
        "Locations stay on your phone. It never resumes a pause you started yourself.")
    for (p in places) Row(verticalAlignment = Alignment.CenterVertically) {
        OneLine("${p.name}  ·  ${p.radius} m", Modifier.weight(1f))
        TextButton(onClick = {
            places = places - p; com.kotobalens.privacy.PrivacyGuard.savePlaces(s, places)
        }) { Text("Remove") }
    }
    OutlinedTextField(name, { name = it }, label = { Text("Name for where you are now, e.g. Home bathroom") },
        colors = fieldColors(), modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = {
        if (!com.kotobalens.privacy.PrivacyGuard.hasPermission(ctx)) {
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return@OutlinedButton
        }
        msg = "Finding where you are…"
        scope.launch {
            val loc = com.kotobalens.privacy.PrivacyGuard.currentLocation(ctx)
            if (loc == null) { msg = "Couldn't get your location. Is Location on?"; return@launch }
            places = places + com.kotobalens.privacy.Place(name.ifBlank { "Place ${places.size + 1}" }, loc.latitude, loc.longitude)
            com.kotobalens.privacy.PrivacyGuard.savePlaces(s, places)
            name = ""
            msg = "Added. The clip will pause within about 150 m of here."
            NarratorService.instance?.let { svc -> svc.goForeground(svc.currentNotification()) }
        }
    }) { Text("Pause here") }
    if (msg.isNotEmpty()) Hint(msg)
}

/** Today's numbers, the last 7 days as bars, and (if switched on) streaks. */
@Composable
fun ProgressSection(store: Store, s: Settings) {
    val last by AppState.last.collectAsState()
    var stats by remember { mutableStateOf<com.kotobalens.data.Stats?>(null) }
    LaunchedEffect(last, s.dailyGoal) {
        stats = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.kotobalens.data.Stats.compute(store, s.dailyGoal)
        }
    }
    Title("Your progress")
    val st = stats ?: run { BusyLine("Counting…"); return }
    val t = st.today
    Row(horizontalArrangement = Arrangement.spacedBy(K.s24)) {
        for ((n, what) in listOfNotNull("${t.sentences}/${s.dailyGoal}" to "sentences", "${t.newWords}" to "new words",
            "${t.cards}" to "cards", if (t.avgScore >= 0) "${t.avgScore}" to "pronunciation" else null)) {
            Column {
                Text(n, style = MaterialTheme.typography.titleLarge)
                Text(what, style = MaterialTheme.typography.labelSmall, color = K.TextMuted)
            }
        }
    }
    Hint("Different words met in the last 90 days: ${st.wordsAllTime}" +
        (if (t.spoken > 0) ". Spoke ${t.spoken} times today." else ""), Modifier.padding(top = K.s8))
    val max = (st.week.maxOfOrNull { it.sentences } ?: 1).coerceAtLeast(s.dailyGoal).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().height(70.dp).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom) {
        for (d in st.week) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth()
                    .height((50f * d.sentences / max).dp.coerceAtLeast(2.dp))
                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                    .background(if (d.sentences >= s.dailyGoal) K.Accent else K.BorderSubtle))
                Text(d.date.substring(8), style = MaterialTheme.typography.labelSmall, color = K.TextMuted)
            }
        }
    }
    if (s.showStreaks) Text("Streak: ${st.streak} days in a row reaching your goal, best ${st.bestStreak}",
        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = K.s8))
    NumberSetting("Daily goal (sentences)", s.dailyGoal) { s.dailyGoal = it }
    SwitchRow("Show streaks", "Days in a row you reach your goal. Off if you'd rather not keep count.", s.showStreaks) {
        s.showStreaks = it
    }
}

@Composable
fun CardRow(c: FlashCard, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = K.s4), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (c.exported) Icon(KIcons.Check, "Sent to Anki", Modifier.size(16.dp), tint = K.Green)
                Text(c.word, fontSize = 16.sp)
                Text(c.wordReading, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            }
            OneLine(c.wordMeaning)
            if (c.sentence.isNotEmpty()) OneLine(c.sentence + "  " + c.sentenceMeaning, muted = true)
        }
        TextButton(onClick = onDelete) { Text("Delete") }
    }
}

// ====================================================================== Clip: pairing, battery, updates
@Composable
fun ClipScreen() {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val conn by AppState.conn.collectAsState()
    val fw by AppState.clipFirmware.collectAsState()
    val battery by AppState.battery.collectAsState()
    val mv by AppState.batteryMv.collectAsState()
    val speaker by AppState.clipHasSpeaker.collectAsState()
    val mic by AppState.clipHasMic.collectAsState()
    val progress by AppState.update.collectAsState()
    var release by remember { mutableStateOf<Updater.Release?>(null) }
    var older by remember { mutableStateOf<List<Updater.Release>>(emptyList()) }
    var offlineStatus by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val appVersion = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("Clip")
        val sd by AppState.clipSdCard.collectAsState()
        val queued by AppState.clipQueued.collectAsState()
        val wifiState by AppState.clipWifi.collectAsState()
        val ip by AppState.clipIp.collectAsState()
        @Composable fun Fact(label: String, value: String, mono: Boolean = false) {
            Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = K.TextMuted, modifier = Modifier.width(112.dp))
                Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    fontFamily = if (mono) androidx.compose.ui.text.font.FontFamily.Monospace else null)
            }
        }
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8),
                modifier = Modifier.padding(bottom = K.s8)) {
                StatusDot(if (conn == Conn.READY) K.Green else if (conn == Conn.OFF) K.Solid else K.Amber)
                Text(when (conn) { Conn.READY -> "Connected"; Conn.PAIRING -> "Pairing"; Conn.CONNECTING -> "Connecting";
                    Conn.SCANNING -> "Looking for the clip"; Conn.OFF -> "Off" }, style = MaterialTheme.typography.titleSmall)
            }
            Fact("Firmware", fw.ifEmpty { "Unknown until connected" }, mono = fw.isNotEmpty())
            Fact("Battery", if (battery >= 0) "$battery%  ($mv mV)" else "Not wired (two resistors, see the guide)")
            Fact("Speaker", if (speaker) "Fitted" else "Not fitted")
            Fact("Microphone", if (mic) "Working" else "Off")
            Fact("microSD card", if (sd) "In use" + (if (queued > 0) ", $queued photos waiting" else "") else "None (optional)")
            if (s.wifiPhotos) Fact("Wi-Fi photos", when (wifiState) {
            "ready" -> "on ($ip)"
            "connecting" -> "joining your Wi-Fi…"
            "failed" -> "couldn't join (check the name and password); trying again in 30 minutes"
            "unreachable" -> "the phone can't reach the clip (see the guide); trying again in 30 minutes"
            "no network saved" -> "no network saved yet"
            else -> "Off (only on your home Wi-Fi)"
        }.replaceFirstChar { it.uppercase() })
        }
        var sdMsg by remember { mutableStateOf("") }
        OutlinedButton(onClick = {
            val svc = service() ?: return@OutlinedButton
            sdMsg = "Checking…"
            svc.checkSdCard()
            scope.launch {
                kotlinx.coroutines.delay(2500)
                sdMsg = if (AppState.clipSdCard.value) "Card found" +
                    (AppState.clipQueued.value.takeIf { it > 0 }?.let { ", $it photos waiting (they're sent now)" } ?: "")
                else "No card found. The clip checks by itself every 3 hours and when the phone connects."
            }
        }, enabled = conn == Conn.READY) { Text("Check microSD card now") }
        if (sdMsg.isNotEmpty()) Hint(sdMsg)
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
            OutlinedButton(onClick = { service()?.reconnect() }) { Text("Reconnect") }
            TextButton(onClick = { service()?.forgetClip() }) { Text("Forget clip") }
        }
        Hint("To pair: switch the clip on and keep this app open. The first time, the clip pairs by itself. To pair " +
            "again later (new phone, or after Forget), hold the clip's button for 6 seconds until the light blinks.")

        Title("Updates")
        Hint("App: $appVersion. Updates come from your GitHub repository (Settings → Updates).")
        OutlinedButton(onClick = {
            val svc = service() ?: return@OutlinedButton
            AppState.update.value = "Checking…"
            scope.launch {
                svc.updater.latest().onSuccess {
                    release = it
                    AppState.update.value = "Newest build: ${it.version}"
                }.onFailure { AppState.update.value = it.message ?: "Couldn't check" }
            }
        }, loading = progress == "Checking…") { Text("Check for updates") }
        release?.let { r ->
            val clipOld = fw.isEmpty() || Updater.newer(r.version, fw)
            val appOld = Updater.newer(r.version, appVersion)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val svc = service() ?: return@Button
                    val b = svc.ble ?: return@Button
                    svc.scope.launch {
                        val msg = svc.updater.updateClip(b, r) { AppState.update.value = it }
                        AppState.update.value = msg
                    }
                }, enabled = conn == Conn.READY) { Text(if (clipOld) "Update clip" else "Reinstall clip firmware") }
                OutlinedButton(onClick = {
                    val svc = service() ?: return@OutlinedButton
                    svc.scope.launch { AppState.update.value = svc.updater.updateApp(r) { AppState.update.value = it } }
                }) { Text(if (appOld) "Update app" else "Reinstall app") }
            }
            Hint("Keep the clip charged and near the phone while it updates (about a minute).")
        }
        release?.let { r -> if (r.notes.isNotBlank()) Text("What's new in ${r.version}:\n" + r.notes.take(600), style = MaterialTheme.typography.bodySmall) }
        if (progress.isNotEmpty() && progress != "Checking…") Text(progress, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = K.s8))

        Title("Older versions")
        Hint("Every build is kept on GitHub. If a new version of the clip's firmware doesn't work as expected, " +
            "put an earlier one back on the clip here. The app itself can't go back this way (Android blocks " +
            "installing an older app over a newer one): ask Claude to undo the change instead, which makes a " +
            "new build with the old behaviour.")
        OutlinedButton(onClick = {
            val svc = service() ?: return@OutlinedButton
            scope.launch {
                svc.updater.recent().onSuccess { older = it }.onFailure { AppState.update.value = it.message ?: "Couldn't load" }
            }
        }) { Text("Show older versions") }
        for (r in older) {
            Panel(Modifier.padding(vertical = K.s4)) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(r.version, style = MaterialTheme.typography.titleSmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                        Text("  ·  " + r.date + (if (r.version == fw) "  ·  on the clip now" else ""),
                            style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                    }
                    if (r.notes.isNotBlank()) Hint(r.notes.take(400), Modifier.padding(vertical = K.s4))
                    OutlinedButton(onClick = {
                        val svc = service() ?: return@OutlinedButton
                        val b = svc.ble ?: return@OutlinedButton
                        svc.scope.launch { AppState.update.value = svc.updater.updateClip(b, r) { AppState.update.value = it } }
                    }, enabled = conn == Conn.READY && r.version != fw) { Text("Put this version on the clip") }
                }
            }
        }

        Title("Offline AI")
        Hint("Uses Gemini Nano, built into your Galaxy S25+. No internet or SD card needed, but Android only " +
            "allows it while this app is open on screen, the sentences are simpler, and the phone's own voice is used.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                scope.launch { offlineStatus = "Status: " + svc.offline.status() }
            }) { Text("Check") }
            OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                scope.launch { svc.offline.download { offlineStatus = it } }
            }) { Text("Download model") }
        }
        if (offlineStatus.isNotEmpty()) Text(offlineStatus)

        Title("Running in the background")
        Hint("Samsung phones close background apps to save battery. Allow this app to run unrestricted so the clip " +
            "keeps working with the screen off.")
        OutlinedButton(onClick = {
            val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + ctx.packageName))
            runCatching { ctx.startActivity(i) }
        }) { Text("Allow background use") }
        if (s.keepScreenOn) Hint("Keep screen on is active.")
        Spacer(Modifier.height(24.dp))
    }
}

// ====================================================================== Settings
@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val ver by s.changes.collectAsState()
    var quota by remember { mutableStateOf("") }
    LaunchedEffect(ver) { quota = service()?.gemini?.quotaSummary() ?: "" }
    val scroll = rememberScrollState()
    val anchors = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    var find by remember { mutableStateOf("") }
    val jump = rememberCoroutineScope()

    androidx.compose.runtime.CompositionLocalProvider(LocalAnchors provides anchors) {
    Column(Modifier.verticalScroll(scroll)) {
        ScreenHeader("Settings")
        // Find a setting: type, tap a section, and the screen jumps there (instantly, no animation)
        OutlinedTextField(find, { find = it }, singleLine = true, colors = fieldColors(),
            placeholder = { Text("Find a setting") },
            leadingIcon = { Icon(KIcons.Search, null, Modifier.size(18.dp), tint = K.Solid) },
            trailingIcon = { if (find.isNotEmpty()) IconAction(KIcons.Close, "Clear", { find = "" }) },
            modifier = Modifier.fillMaxWidth())
        if (find.isNotBlank()) {
            val q = find.trim()
            val hits = anchors.keys.filter { t -> t.contains(q, true) || (SETTING_WORDS[t] ?: "").contains(q, true) }
                .sortedBy { anchors[it] ?: 0 }
            Panel(Modifier.padding(top = K.s8)) {
                if (hits.isEmpty()) Hint("No setting matches \"$q\". Try voice, Wi-Fi, photos or Anki.")
                for (h in hits) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable {
                    val y = anchors[h] ?: 0
                    find = ""
                    jump.launch { scroll.scrollTo(y) }
                }, verticalAlignment = Alignment.CenterVertically) {
                    Text(h, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Icon(KIcons.ChevronRight, null, Modifier.size(16.dp), tint = K.Solid)
                }
            }
        }
        Title("Gemini")
        TextSetting("API key", s.apiKey, "Free key from aistudio.google.com/apikey. Keep that project without " +
            "billing to stay free. Stored only on this phone.", secret = true) { s.apiKey = it }
        if (quota.isNotEmpty()) Hint(quota)

        Title("Free allowance")
        SwitchRow("Switch models when one runs out", "On: the most free calls a day (the next model takes over " +
            "when one is used up). Off: only the first model in the list, so the style stays the same; " +
            "fewer calls, so automatic sentences come less often.", s.modelSwitching) { s.modelSwitching = it }
        SwitchRow("Make the free calls last all day", "Spaces out automatic sentences based on how many free " +
            "calls are left, keeping 10% spare for button presses and questions, which are never held back.", s.paceCalls) { s.paceCalls = it }
        NumberSetting("…until (hour, 0-23)", s.dayEndHour) { s.dayEndHour = it }
        TextSetting("Free requests a day per model", s.modelLimits, "As shown for your key in AI Studio " +
            "(aistudio.google.com, Usage). Used to work out what's left.") { s.modelLimits = it }

        Title("Features")
        Choice("Mode", listOf("narrate" to "Japanese sentences", "assistant" to "Full assistant"), s.mode) { s.mode = it }
        SwitchRow("Summaries and memories", "Remembers what you tell it; daily summaries in History.", s.summaries) { s.summaries = it }
        SwitchRow("Search and ask", "Answers questions using Google Search (press 3 times and ask).", s.search) { s.search = it }
        SwitchRow("Japanese learning extras", "Set them up on the Learn tab.", s.extras) { s.extras = it }

        Title("Japanese")
        Choice("Level", listOf("1" to "N5 beginner", "2" to "N4", "3" to "N3"), s.level.toString()) { s.level = it.toInt() }
        SwitchRow("Polite form (です/ます)", "Off = casual speech, like a friend.", s.polite) { s.polite = it }
        Choice("English meaning", listOf("1" to "English first", "2" to "Japanese first", "0" to "Japanese only"),
            s.englishMode.toString()) { s.englishMode = it.toInt() }
        NumberSetting("Pause between languages (ms)", s.englishPauseMs) { s.englishPauseMs = it }

        Title("Voice and sound")
        SwitchRow("Gemini voices", "Natural voices, free daily allowance. When used up (or offline) the phone's own " +
            "voice takes over.", s.useGeminiVoice) { s.useGeminiVoice = it }
        TextSetting("Gemini voice name", s.voiceName, "Try Kore, Aoede, Leda, Puck or Charon.") { s.voiceName = it }
        Text("Phone voice speed: ${"%.2f".format(s.androidRate)}")
        Slider(value = s.androidRate, onValueChange = { s.androidRate = it }, valueRange = 0.5f..1.3f)
        Choice("Play on", listOf("auto" to "Automatic", "phone" to "Phone / earbuds", "clip" to "Clip speaker"), s.output) { s.output = it }
        Hint("Automatic: your earbuds when they're connected, otherwise the clip's speaker if you fitted one, " +
            "otherwise the phone.")
        Title("Earbud controls")
        SwitchRow("Control Kotoba Lens from my earbuds", "Galaxy Buds 3 Pro: pinch once, twice or three times " +
            "(other earbuds: their play/pause, next and previous). Works when no music is playing; while music " +
            "plays, the gestures control your music as usual.", s.budsControl) { s.budsControl = it }
        if (s.budsControl) {
            val opts = com.kotobalens.media.BudsControl.ACTIONS
            Choice("Pinch once (play/pause)", opts, s.budsPlayPause) { s.budsPlayPause = it }
            Choice("Pinch twice (next)", opts, s.budsNext) { s.budsNext = it }
            Choice("Pinch three times (previous)", opts, s.budsPrevious) { s.budsPrevious = it }
            Hint("Pinch and hold is set in the Galaxy Wearable app (Earbuds settings > Earbud controls), and " +
                "Samsung doesn't let other apps use it. Swipe up or down stays volume.")
        }
        Text("Clip speaker volume: ${(s.clipVolume * 100).toInt()}%")
        Slider(value = s.clipVolume, onValueChange = { s.clipVolume = it }, valueRange = 0.05f..1f)

        Title("Clip hardware")
        SwitchRow("Speaker fitted", "Turn on if you soldered the amplifier and speaker (guide Step 8). " +
            "The clip restarts to switch it on.", s.speakerFitted) { s.speakerFitted = it }
        SwitchRow("Battery wires fitted", "Turn on if you soldered the two resistors (guide Step 10). " +
            "Shows the clip's battery level.", s.batteryFitted) { s.batteryFitted = it }

        Title("When the clip looks")
        SwitchRow("Automatic", "Off = only when you press the button.", s.autoMode) { s.autoMode = it }
        NumberSetting("Check for changes every (seconds)", s.checkSec, "Done on the clip; costs nothing.") { s.checkSec = it }
        NumberSetting("Never speak more often than (seconds)", s.minGapSec) { s.minGapSec = it }
        NumberSetting("Speak at least every (seconds)", s.maxQuietSec, "Even if nothing changed. 0 = never.") { s.maxQuietSec = it }
        NumberSetting("Change sensitivity (0-255)", s.threshold, "Lower = reacts to smaller changes.") { s.threshold = it }
        SwitchRow("Camera sleeps between checks", "Saves battery; adds about half a second to each look.", s.camSleep) { s.camSleep = it }
        SwitchRow("Sharper photos", "Takes 3 photos each time and sends the sharpest. Helps while walking; " +
            "uses a little more battery.", s.burstPhotos) { s.burstPhotos = it }

        Title("microSD card in the clip (optional)")
        Hint("With a card in the clip's slot, it keeps taking photos when your phone is out of range and sends " +
            "them when it's back. Without a card, or if you take it out, the clip simply works as before. It " +
            "looks for a card when the phone connects and every 3 hours; after putting one in, press " +
            "\"Check microSD card now\" on the Clip tab.")
        SwitchRow("Keep photos while the phone is away", "", s.sdQueue) { s.sdQueue = it }
        NumberSetting("Keep going without the phone for (minutes)", s.awayMin, "Then the clip sleeps to save its " +
            "battery. 10 to 240.") { s.awayMin = it }
        SwitchRow("Write sentences for those photos", "Silently, into History and the daily recap. At most one " +
            "per 3 minutes of away time, to save the free allowance.", s.describeAway) { s.describeAway = it }

        WifiSettings(s)

        Title("Offline")
        Choice("Use offline AI", listOf("off" to "Never", "fallback" to "When online fails", "always" to "Always"), s.offline) { s.offline = it }
        Hint("Only works while the app is open on screen (Android's rule). Voice questions always need internet.")

        Title("Watch")
        SwitchRow("Show on my watch", "Sends each sentence to the Kotoba Lens watch app on your Galaxy Watch " +
            "(install it once: see the guide). Its buttons work like the clip's.", s.watchSync) { s.watchSync = it }
        SwitchRow("Buzz the watch for each new sentence", "", s.watchVibrate) { s.watchVibrate = it }

        PrivacySettings(s)

        Title("History")
        NumberSetting("Keep history for (days)", s.historyDays, "0 = forever.") { s.historyDays = it }
        SwitchRow("Save photos", "Used for flashcard pictures and summaries. Stored only on this phone.", s.savePhotos) { s.savePhotos = it }
        SwitchRow("Keep every photo (for time-lapses)", "Keeps every photo the clip sends, not only the ones " +
            "it spoke about. Uses much more space; clear it out in History → Photos and storage.", s.keepAllPhotos) { s.keepAllPhotos = it }

        Title("Anki")
        TextSetting("Deck", s.ankiDeck, "New cards go here. \"::\" makes a sub-deck.") { s.ankiDeck = it }
        TextSetting("Note type", s.ankiNoteType, "The note type from your Kaishi 1.5k deck.") { s.ankiNoteType = it }

        Title("Updates")
        TextSetting("GitHub repository", s.githubRepo, "Like yourname/kotoba-lens") { s.githubRepo = it }
        TextSetting("GitHub token (only for a private repository)", s.githubToken, secret = true) { s.githubToken = it }

        Title("Advanced")
        TextSetting("Models, best first", s.visionModels) { s.visionModels = it }
        TextSetting("Voice models, best first", s.ttsModels) { s.ttsModels = it }
        NumberSetting("Safety limit: AI calls per day", s.dailyLimit) { s.dailyLimit = it }
        TextButton(onClick = {
            s.visionModels = Settings.DEFAULT_VISION_MODELS; s.ttsModels = Settings.DEFAULT_TTS_MODELS
        }) { Text("Reset model lists") }
        Spacer(Modifier.height(24.dp))
    }
    }
}

/** Extra words that find each Settings section. */
private val SETTING_WORDS = mapOf(
    "Gemini" to "api key google ai studio",
    "Free allowance" to "calls quota limit pace models switch",
    "Features" to "mode assistant summaries memories search",
    "Japanese" to "level jlpt polite english",
    "Voice and sound" to "voice speed speaker volume tts gemini voices",
    "Earbud controls" to "buds galaxy pinch gestures headphones",
    "Clip hardware" to "speaker battery resistors",
    "When the clip looks" to "camera automatic sensitivity seconds sharper burst",
    "microSD card in the clip (optional)" to "sd card away queue",
    "Wi-Fi photos at home" to "wifi network password full size",
    "Offline" to "gemini nano offline ai",
    "Watch" to "galaxy watch vibrate",
    "Privacy" to "faces blur places location pause",
    "History" to "photos keep days time-lapse timelapse",
    "Anki" to "deck note type flashcards kaishi",
    "Updates" to "github repository token",
    "Advanced" to "models safety limit",
)

