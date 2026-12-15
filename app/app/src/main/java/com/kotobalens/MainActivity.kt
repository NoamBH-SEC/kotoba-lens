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

class MainActivity : ComponentActivity() {
    private lateinit var settings: Settings

    /** Low on memory: drop the cached list pictures (they're made again when needed). */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            com.kotobalens.ui.Thumbs.trim()
            val rt = Runtime.getRuntime()
            AppState.log("Android asked the app to free memory (level $level); using ${(rt.totalMemory() - rt.freeMemory()) / 1048576} " +
                "of ${rt.maxMemory() / 1048576} MB")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        settings = Settings.get(this)
        setContent {
            val ver by settings.changes.collectAsState()
            ver.hashCode()
            KotobaTheme(settings.theme) {
                // Status and navigation bar icons: light on the dark theme, dark on the light one
                val dark = K.dark
                LaunchedEffect(dark) {
                    val bar = if (dark) androidx.activity.SystemBarStyle.dark(K.AppBg.toArgb())
                    else androidx.activity.SystemBarStyle.light(K.AppBg.toArgb(), K.AppBg.toArgb())
                    enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
                }
                App()
            }
        }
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

fun service(): NarratorService? = NarratorService.instance

private val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

// ====================================================================== the app
@Composable
fun App() {
    val ctx = LocalContext.current
    var tab by Nav.tab
    // Back from any tab returns to Home first (screens inside History and Settings step out one level first)
    androidx.activity.compose.BackHandler(enabled = tab != 0) { tab = 0 }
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

    val settings = Settings.get(ctx)
    settings.changes.collectAsState().value
    val assistantMode = settings.mode == "assistant"
    if (assistantMode && tab == 2) tab = 0          // no Learn tab in assistant mode
    Scaffold(containerColor = K.AppBg, bottomBar = { TabBar(tab, assistantMode) { tab = it } }) { pad ->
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
fun TabBar(tab: Int, assistantMode: Boolean = false, onTab: (Int) -> Unit) {
    // Learn is all Japanese study, so assistant mode leaves it out (the other tabs keep their numbers)
    val tabs = listOf(KIcons.Home to "Home", KIcons.History to "History", KIcons.Learn to "Learn",
        KIcons.Clip to "Clip", KIcons.Settings to "Settings").withIndex().filter { !assistantMode || it.index != 2 }
    Column(Modifier.fillMaxWidth().background(K.AppBg).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(K.BorderSubtle))
        Row(Modifier.fillMaxWidth().height(58.dp)) {
            tabs.forEach { (i, t) ->
                val (icon, name) = t
                val on = tab == i
                Column(Modifier.weight(1f).fillMaxHeight()
                    .clickable(role = androidx.compose.ui.semantics.Role.Tab, onClickLabel = name) { onTab(i) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(icon, null, Modifier.size(22.dp), tint = if (on) K.AccentText else K.Solid)
                    Spacer(Modifier.height(2.dp))
                    Text(name, style = MaterialTheme.typography.labelSmall, color = if (on) K.AccentText else K.TextMuted)
                }
            }
        }
    }
}

// ====================================================================== Home
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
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
    val capturing by AppState.capturing.collectAsState()
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    ver.hashCode()

    val reduced = reducedMotion()
    val resting by AppState.clipResting.collectAsState()

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("Kotoba Lens")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                StatusDot(when (conn) { Conn.READY -> if (paused) K.Amber else K.Green; Conn.OFF -> K.Solid; else -> K.Amber })
                Text(when (conn) {
                    Conn.READY -> if (!capturing) "Clip connected, not capturing" else if (paused) "Clip connected, paused"
                        else if (resting) "Clip connected, resting (nothing changing)" else "Clip connected, capturing"
                    Conn.PAIRING -> "Pairing"; Conn.CONNECTING -> "Connecting"
                    Conn.SCANNING -> "Looking for the clip"; Conn.OFF -> if (running) "Bluetooth is off" else "Stopped"
                }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (battery >= 0) {
                    Icon(KIcons.Battery, "Clip battery", Modifier.size(16.dp), tint = K.Solid)
                    Text("$battery%", style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                }
            }
            if (detail.isNotEmpty() && conn != Conn.READY) Hint(detail, Modifier.padding(top = K.s4))
            Hint(if (s.mode == "assistant") "Assistant mode" else "Japanese mode", Modifier.padding(top = K.s4))
            BusyLine(busy)
            // Connecting and capturing are separate: connect only for updates, video or settings
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(K.s8),
                verticalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
                if (!running) {
                    Button(onClick = { NarratorService.start(ctx, capture = false) }) { Text("Connect") }
                    OutlinedButton(onClick = { NarratorService.start(ctx, capture = true) }, icon = KIcons.Play) { Text("Connect and capture") }
                } else {
                    if (!capturing) Button(onClick = { service()?.setCapturing(true) }, icon = KIcons.Play) { Text("Start capturing") }
                    else {
                        OutlinedButton(onClick = { service()?.setPaused(!paused) }, icon = if (paused) KIcons.Play else KIcons.Pause) {
                            Text(if (paused) "Resume" else "Pause")
                        }
                        OutlinedButton(onClick = { service()?.setCapturing(false) }) { Text("Stop capturing") }
                    }
                    TextButton(onClick = { NarratorService.stop(ctx) }) { Text("Disconnect") }
                }
            }
            val how = when {
                !running -> "Connect only links the clip (for updates, video and settings). Capturing makes the automatic sentences."
                !capturing -> "Connected only: no automatic photos or sentences. A press of the clip's button still gets an answer."
                else -> ""
            }
            if (how.isNotEmpty()) Hint(how, Modifier.padding(top = K.s4))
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
                    if (e == null) EmptyState(if (s.mode == "assistant") "Nothing yet" else "No sentences yet",
                        "Press the clip's button once, or tap Look now. What it says appears here.")
                    else {
                        if (e.heard.isNotEmpty()) Hint("You said: ${e.heard}", Modifier.padding(bottom = K.s4))
                        if (e.ja.isNotEmpty()) Text(e.ja, fontSize = 26.sp, lineHeight = 36.sp)
                        if (e.reading.isNotEmpty() && e.reading != e.ja) Text(e.reading, fontSize = 16.sp, color = K.TextMuted)
                        if (e.en.isNotEmpty()) Text(e.en, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = K.s8))
                        if (e.note.isNotEmpty()) Row(Modifier.padding(top = K.s8), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(KIcons.Info, null, Modifier.size(16.dp).padding(top = 2.dp), tint = K.AccentText)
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
                    Icon(KIcons.Question, null, Modifier.size(16.dp).padding(top = 2.dp), tint = K.AccentText)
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

        // The mode is changed often, so it lives here rather than in Settings
        Title("Mode")
        Choice("", listOf("narrate" to "Japanese", "assistant" to "Assistant"), s.mode) { s.mode = it }
        Hint(if (s.mode == "assistant") "A smart-glasses assistant: tells you what things are, reads and translates " +
            "text in any language, answers questions and remembers what you tell it. In English, with no language " +
            "learning."
        else "Japanese practice: one natural Japanese sentence about what you're doing, at your level, plus the " +
            "learning features.")

        Title("Ask")
        OutlinedTextField(value = question, onValueChange = { question = it }, colors = fieldColors(),
            label = { Text(if (s.mode == "assistant") "Type a question" else "Type a question, e.g. How do I say \"I'm tired\"?") },
            modifier = Modifier.fillMaxWidth())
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

        LastHour(last)

        Spacer(Modifier.height(K.s24))
    }
}

/**
 * Home: what it said in the last hour, newest first, in a box with its own scroll, so you can glance at
 * what just happened (and scroll down to the start of the hour) without making the page long.
 * The full list, with any time range, is on the History tab.
 */
@Composable
fun LastHour(last: Entry?) {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    var entries by remember { mutableStateOf(emptyList<Entry>()) }
    // Fresh when something new is said, and every minute so older lines drop off
    LaunchedEffect(last) {
        while (true) {
            val now = System.currentTimeMillis()
            entries = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                store.entriesIn(now - 3_600_000L, now + 1, HistoryKinds.TALK + HistoryKinds.SENTENCES)
            }.sortedByDescending { it.time }
            kotlinx.coroutines.delay(60_000)
        }
    }
    Title("Last hour")
    if (entries.isEmpty()) { Hint("Nothing in the last hour yet. Everything is on the History tab."); return }
    Hint("${entries.size} in the last hour, newest first. Scroll inside the box; older ones are on the History tab.")
    Panel(Modifier.padding(top = K.s8)) {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(380.dp)) {
            items(entries.size, key = { entries[it].time }) { i -> HistoryRow(entries[i]) }
        }
    }
}

// ====================================================================== History, summaries and memories
@Composable
fun HistoryScreen() {
    var view by Nav.historyView
    if (view == "photos") {
        androidx.activity.compose.BackHandler { view = "days" }
        StorageScreen(onBack = { view = "days" }); return
    }
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    s.changes.collectAsState().value
    val store = remember { Store(ctx) }
    // Read from storage in the background, so a long history never holds up the screen
    var days by remember { mutableStateOf(emptyList<String>()) }
    var daysLoaded by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf(store.today()) }   // journal and summary
    LaunchedEffect(Unit) {
        days = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.days() }
        days.firstOrNull()?.let { day = it }
        daysLoaded = true
    }
    val range = rememberRangeState("1d")                                            // sentences
    val allKinds = HistoryKinds.TALK + HistoryKinds.SENTENCES
    var entries by remember { mutableStateOf(emptyList<Entry>()) }
    var summary by remember { mutableStateOf(store.summary(day)) }
    var memories by remember { mutableStateOf(store.memories()) }
    var newMemory by remember { mutableStateOf("") }
    var part by remember { mutableStateOf("said") }       // said, journal, summary, memories
    val last by AppState.last.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(day, last) { summary = store.summary(day) }
    // A new sentence moves "the last hour" forward to now, so it shows up
    LaunchedEffect(last) { if (!range.isAll && range.preset != "custom") range.now = System.currentTimeMillis() }
    LaunchedEffect(range.from, range.to, last) {
        entries = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.entriesIn(range.from, range.to, allKinds) }
    }

    // One lazy list: only the rows on screen are built and their photos loaded, however long the range
    val sorted = remember(entries) { entries.sortedByDescending { it.time } }
    androidx.compose.foundation.lazy.LazyColumn(state = Nav.historyList) {
      item {
        ScreenHeader("History") {
            TextButton(onClick = { view = "photos" }) {
                Text("Photos and storage")
                Icon(KIcons.ChevronRight, null, Modifier.size(16.dp))
            }
        }
        if (daysLoaded && days.isEmpty()) {
            EmptyState("Nothing saved yet", "Everything the clip says is kept here by day, with its photo. Start the " +
                "app on the Home tab and press the clip's button.")
            return@item
        }
        // Sibling views of the same day: what it said (the main one), the journal, and (if on) summary and memories
        val parts = buildList {
            add("said" to if (s.mode == "assistant") "What it said" else "Sentences")
            if (s.mode != "assistant") add("journal" to "Journal")
            if (s.summaries) { add("summary" to "Summary"); add("memories" to "Memories") }
        }
        if (parts.none { it.first == part }) part = "said"
        Choice("", parts, part) { part = it }
        // Sentences: any time range. Journal and summary are daily, so they pick a day.
        when (part) {
            "said" -> TimeRangePicker(range, "Which time")
            "journal", "summary" -> DayPicker(day) { day = it }
        }

        when (part) {
            "journal" -> JournalSection(day, store)
            "summary" -> {
                Title("Summary of $day")
                if (summary.isNotEmpty() && summary != "Working…") Text(summary)
                else if (summary.isEmpty()) Hint("No summary yet for this day.")
                OutlinedButton(onClick = {
                    val svc = service() ?: return@OutlinedButton
                    summary = "Working…"
                    scope.launch { summary = svc.pipeline.summarise(day) }
                }, loading = summary == "Working…", modifier = Modifier.padding(top = K.s8)) {
                    Text(if (summary.isEmpty() || summary == "Working…") "Summarise this day" else "Summarise again")
                }
            }
            "memories" -> {
                Title("Memories")
                Hint("Things you asked it to remember (press the clip 3 times and say \"remember that…\"). " +
                    "Assistant mode uses them.")
                if (memories.isEmpty()) Hint("None yet.", Modifier.padding(top = K.s8))
                for (m in memories.reversed()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { store.deleteMemory(m.time); memories = store.memories() }) { Text("Delete") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s8)) {
                    OutlinedTextField(newMemory, { newMemory = it }, label = { Text("Add a memory") }, colors = fieldColors(),
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        if (newMemory.isNotBlank()) { store.addMemory(newMemory.trim()); newMemory = ""; memories = store.memories() }
                    }) { Text("Add") }
                }
            }
            else -> {
                Title("What it said (${entries.size})")
                if (entries.isEmpty()) Hint("Nothing said in ${range.label}.")
            }
        }
      }
      if (days.isNotEmpty() && part == "said") {
        val multiDay = range.to - range.from > 86_400_000L || range.isAll
        items(sorted.size, key = { sorted[it].time }) { i ->
            val e = sorted[i]
            // A date line whenever the day changes, since a range can cover several days
            val d = store.dayOf(e.time)
            if (multiDay && (i == 0 || store.dayOf(sorted[i - 1].time) != d)) {
                Text(java.time.LocalDate.parse(d).format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM")),
                    style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
                    modifier = Modifier.padding(top = K.s16, bottom = K.s4))
            }
            HistoryRow(e)
        }
      }
      item { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * A photo shown large over the screen. Pinch to zoom, twist to rotate, drag to move, double-tap to zoom in
 * or back. Tapping anywhere outside the photo (or Back) closes it.
 */
@Composable
fun PhotoViewer(file: File, onClose: () -> Unit) {
    // Big enough for the screen, without loading a full 3 MP photo at full size
    val photo = remember(file.path) {
        runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1800) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }.getOrNull()
    }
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
            else Text("This photo isn't on the phone any more.", color = androidx.compose.ui.graphics.Color.White)
        }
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
    var bigPhoto by remember { mutableStateOf(false) }
    if (bigPhoto) PhotoViewer(File(ctx.filesDir, "photos/" + e.photo)) { bigPhoto = false }
    // The photo the sentence was about (Settings → Save photos), shown small
    val thumb = com.kotobalens.ui.rememberThumb(if (e.photo.isBlank()) null else File(ctx.filesDir, "photos/" + e.photo)).value
    Column(Modifier.fillMaxWidth().padding(top = K.s8)) {
        Row(verticalAlignment = Alignment.Top) {
            if (thumb != null) {
                Image(bitmap = thumb, contentDescription = "Photo (tap to see it bigger)", contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.width(88.dp).height(66.dp).clip(K.control).border(1.dp, K.BorderSubtle, K.control)
                        .clickable(onClickLabel = "See the photo bigger") { bigPhoto = true })
                Spacer(Modifier.width(K.s12))
            }
            Column(Modifier.weight(1f)) {
                if (e.ja.isNotEmpty()) Text(e.ja, fontSize = 18.sp,
                    modifier = androidx.compose.ui.Modifier.clickable { open = !open })
                if (e.reading.isNotEmpty() && e.reading != e.ja) Hint(e.reading)
                if (e.en.isNotEmpty()) Text(e.en, style = MaterialTheme.typography.bodySmall)
                if (e.note.isNotEmpty()) Text(e.note, style = MaterialTheme.typography.bodySmall, color = K.AccentText)
                if (e.heard.isNotEmpty()) Hint("You said: " + e.heard)
                val playingNow by (service()?.speech?.nowPlaying ?: kotlinx.coroutines.flow.MutableStateFlow<String?>(null)).collectAsState()
                if (playingNow == "history:" + e.time) Text("Playing…", style = MaterialTheme.typography.labelSmall,
                    color = K.AccentText, modifier = Modifier.padding(top = 2.dp))
                else Text(timeFmt.format(Date(e.time)) + "  ·  " + e.kind + if (words.isNotEmpty() && !open) "  ·  tap for words" else "",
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
            if (e.ja.isNotEmpty() || e.en.isNotEmpty()) {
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
        }
        HorizontalDivider(Modifier.padding(top = K.s8), color = K.BorderSubtle)
    }
}

// ====================================================================== Learn: recap, flashcards, Anki, quiz
@Composable
fun LearnScreen() {
    if (Nav.learnView.value == "cards") { CardsScreen(onBack = { Nav.learnView.value = "main" }); return }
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

    Column(Modifier.verticalScroll(Nav.learnScroll)) {
        ScreenHeader("Learn")
        // The feature's main switch first; its modes and options appear only while it's on
        Panel {
            SwitchRow("Learning extras", "Flashcards, recap, quiz, conversation, pronunciation, \"How do I say…?\" " +
                "and reading signs.", s.extras) { s.extras = it }
            if (s.extras) SwitchRow("Quiz mode", "The clip asks what things are called instead of narrating. Answer by " +
                "pressing 3 times; press twice to hear the answer.", s.quiz) { s.quiz = it }
        }
        ProgressSection(store, s)
        if (!s.extras) {
            EmptyState("Learning extras are off", "Turn them on above to make flashcards, get a daily recap and " +
                "practise speaking with the clip.")
            return@Column
        }

        Title("Flashcards")
        val waiting = cards.filter { !it.exported }
        Panel(Modifier.clickable { Nav.learnView.value = "cards" }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${waiting.size} to send · ${cards.size - waiting.size} sent to Anki",
                        style = MaterialTheme.typography.bodyMedium)
                    Hint(waiting.takeLast(4).reversed().joinToString("、") { it.word }.ifEmpty {
                        "Cards are added as you go, and by the daily recap." })
                }
                Icon(KIcons.ChevronRight, null, Modifier.size(16.dp), tint = K.Solid)
            }
        }
        if (!hasAnkiPerm) OutlinedButton(onClick = { askAnki.launch(AnkiExport.PERMISSION) },
            modifier = Modifier.padding(top = K.s8)) { Text("Allow access to AnkiDroid") }
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
            Button(onClick = { Nav.learnView.value = "cards" }) { Text("Review and send cards") }
        }
        if (message.isNotEmpty()) Text(message, modifier = Modifier.padding(vertical = 6.dp))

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


        Title("Conversation practice")
        SwitchRow("Talk in conversations", "While on, talking to the clip (3 presses) is a chat in Japanese at " +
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
        for ((what, how) in listOf(
            "Pronunciation" to "After it says a sentence, press 3 times and say it back. It scores you and gives a tip.",
            "How do I say…?" to "Press 3 times and ask, e.g. \"How do I say 'where is the station'?\"",
            "Signs and menus" to "Point at Japanese text and press once; it reads and explains it.")) {
            Column(Modifier.padding(vertical = K.s4)) {
                Text(what, style = MaterialTheme.typography.bodyMedium)
                Hint(how)
            }
        }

        // Options last: set once, rarely changed
        Title("Options")
        SwitchRow("Pronunciation practice", "", s.pronunciation) { s.pronunciation = it }
        SwitchRow("How do I say…?", "", s.howToSay) { s.howToSay = it }
        SwitchRow("Read signs and menus", "", s.readSigns) { s.readSigns = it }
        SwitchRow("Make flashcards as you go", "", s.flashcards) { s.flashcards = it }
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

        NumberSetting("Daily goal (sentences)", s.dailyGoal) { s.dailyGoal = it }
        SwitchRow("Show streaks", "Days in a row you reach your goal. Off if you'd rather not keep count.", s.showStreaks) {
            s.showStreaks = it
        }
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
                Icon(KIcons.Edit, null, Modifier.size(14.dp).padding(top = 2.dp), tint = K.AccentText)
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
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var places by remember { mutableStateOf(com.kotobalens.privacy.PrivacyGuard.places(s)) }
    var name by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        msg = if (com.kotobalens.privacy.PrivacyGuard.hasPermission(ctx)) "Location allowed. Tap Pause here again." else "Location wasn't allowed."
    }
    SwitchRow("Blur faces", "Faces are pixelated on the phone before a photo is sent to Google or saved. " +
        "Adds a fraction of a second.", s.blurFaces) { s.blurFaces = it }
    Text("Private places", style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
        modifier = Modifier.padding(top = K.s24, bottom = K.s4))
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
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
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

