package com.kotobalens

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kotobalens.AppState.Conn
import com.kotobalens.assist.CalendarBook
import com.kotobalens.assist.Reminders
import com.kotobalens.ble.Protocol
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import com.kotobalens.features.Assistant
import com.kotobalens.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.util.Date

/** The file of a photo named in History, or null (none, or no longer on the phone). */
fun photoOf(ctx: Context, name: String): File? = if (name.isBlank()) null
    else File(ctx.filesDir, (if (name.startsWith("thing_")) "things/" else "photos/") + name).takeIf { it.exists() }

/** A photo big enough to fill the width of the screen, read in the background. */
@Composable
fun rememberPhoto(file: File?, side: Int = 1080): ImageBitmap? = produceState<ImageBitmap?>(null, file?.path) {
    value = if (file == null) null else withContext(Dispatchers.IO) { runCatching { Decode.bounded(file.readBytes(), side)?.asImageBitmap() }.getOrNull() }
}.value

/** Home: what it just said, the three things you do most, asking, and what's coming up. */
@Composable
fun HomeScreen() {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    s.changes.collectAsState().value
    val conn by AppState.conn.collectAsState()
    val last by AppState.last.collectAsState()
    val running by AppState.running.collectAsState()

    Column(Modifier.verticalScroll(Nav.homeScroll)) {
        ScreenHeader("Kotoba Lens")
        ClipLine(conn, running)
        if (running) RecordingLine(conn)
        PrivacyLine()
        UpdateCard()
        Spacer(Modifier.height(K.s12))
        Segments(listOf("narrate" to "Japanese", "assistant" to "Assistant"), s.mode) { s.mode = it }
        Spacer(Modifier.height(K.s16))
        if (!running) ConnectPanel() else {
            Now(last, s)
            Spacer(Modifier.height(K.s12))
            Actions(conn)
        }
        AskSection(s, conn, running)
        UpNext()
        Earlier(last)
        Spacer(Modifier.height(K.s32))
    }
}

/** One line about the clip; a tap opens the Clip tab. */
@Composable
private fun ClipLine(conn: Conn, running: Boolean) {
    val battery by AppState.battery.collectAsState()
    val paused by AppState.paused.collectAsState()
    val capturing by AppState.capturing.collectAsState()
    val resting by AppState.clipResting.collectAsState()
    val busy by AppState.busy.collectAsState()
    val sending by com.kotobalens.video.WifiOnly.on.collectAsState()
    val (color, text) = when {
        !running -> K.Solid to "Not connected"
        sending -> K.Amber to "Sending a video. The clip is back when that's done"
        conn == Conn.OFF -> K.Red to "Bluetooth is off"
        conn == Conn.PAIRING -> K.Amber to "Pairing. Tap Pair if your phone asks"
        conn != Conn.READY -> K.Amber to "Looking for the clip"
        paused -> K.Amber to "Paused"
        !capturing -> K.Solid to "Connected, not capturing"
        resting -> K.Green to "Resting until something changes"
        else -> K.Green to "Capturing"
    }
    Row(Modifier.fillMaxWidth().clip(K.control).clickable(onClickLabel = "Open Clip") { Nav.go(Nav.CLIP) }.padding(horizontal = K.s4, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color)
        Spacer(Modifier.width(10.dp))
        Text(if (busy.isNotEmpty() && running) busy else text, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (battery >= 0 && conn == Conn.READY) {
            Icon(KIcons.Battery, "Clip battery", Modifier.size(18.dp), tint = if (battery <= 15) K.Red else K.Solid)
            Spacer(Modifier.width(K.s4))
            Text("$battery%", style = MaterialTheme.typography.bodyMedium, color = if (battery <= 15) K.Red else K.TextMuted)
        }
    }
}

/**
 * While the clip records a video, however it was started: says so, with a button to stop it. It follows what the clip
 * reports, not what was asked for, so it never shows for a recording that didn't start.
 */
@Composable
private fun RecordingLine(conn: Conn) {
    val video by AppState.clipVideo.collectAsState()
    if (conn != Conn.READY || !video.startsWith("rec")) return
    var stopping by remember { mutableStateOf(false) }
    LaunchedEffect(stopping) { if (stopping) { delay(6_000); stopping = false } }     // still recording: it can be tapped again
    Row(Modifier.fillMaxWidth().padding(top = K.s8).clip(K.panel).background(K.Panel).padding(start = K.s16, end = K.s8, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        StatusDot(K.Red)
        Spacer(Modifier.width(10.dp))
        Text("Recording video", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { service()?.let { stopping = true; it.videoCommand(Protocol.VIDEO_STOP) } }, enabled = !stopping, danger = true) {
            Text(if (stopping) "Stopping…" else "Stop recording")
        }
    }
}

/** Private places are set but can't work now: says why, and opens Privacy. */
@Composable
private fun PrivacyLine() {
    val problem by AppState.privacyProblem.collectAsState()
    if (problem.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(top = K.s8).clip(K.panel).background(K.Panel).clickable(onClickLabel = "Open Privacy") { Nav.openSettings("privacy") }
        .padding(horizontal = K.s16, vertical = K.s12), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(K.Red)
        Spacer(Modifier.width(10.dp))
        Text(problem, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ConnectPanel() {
    val ctx = LocalContext.current
    Panel {
        Text("Start with your clip", style = MaterialTheme.typography.titleMedium)
        Text("Press the clip's button to wake it, then connect.", style = MaterialTheme.typography.bodyMedium, color = K.TextMuted,
            modifier = Modifier.padding(top = K.s4, bottom = K.s16))
        Button(onClick = { NarratorService.start(ctx, capture = false) }, modifier = Modifier.fillMaxWidth()) { Text("Connect") }
        Spacer(Modifier.height(K.s8))
        OutlinedButton(onClick = { NarratorService.start(ctx, capture = true) }, modifier = Modifier.fillMaxWidth()) { Text("Connect and start capturing") }
    }
}

/** The last thing it said, with its photo. */
@Composable
private fun Now(last: Entry?, s: Settings) {
    val ctx = LocalContext.current
    val quiz by AppState.quizQuestion.collectAsState()
    val reduced = reducedMotion()
    Column(Modifier.fillMaxWidth().clip(K.panel).background(K.Panel)) {
        if (last == null) {
            Column(Modifier.padding(K.s24)) {
                Text(if (s.mode == "assistant") "Ready when you are" else "Your first sentence appears here", style = MaterialTheme.typography.titleMedium)
                Text("Press the clip once, or tap Look.", style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.padding(top = K.s4))
            }
        } else AnimatedContent(targetState = last, contentKey = { it.time },
            transitionSpec = {       // a new sentence fades in and rises a little (only fades with reduced motion)
                (fadeIn(tween(220, easing = K.EaseOut)) + slideInVertically(tween(220, easing = K.EaseOut)) { if (reduced) 0 else it / 20 }) togetherWith fadeOut(tween(120))
            }, label = "sentence") { e -> Sentence(e, ctx) }
        if (quiz.isNotEmpty()) {
            HorizontalDivider(color = K.BorderSubtle)
            Column(Modifier.padding(K.s16)) {
                Text("Quiz", style = MaterialTheme.typography.labelMedium, color = K.AccentText)
                Text(quiz, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 2.dp))
                Hint("Tap Talk to answer. Press the clip twice to hear it.", Modifier.padding(top = K.s4))
            }
        }
    }
}

@Composable
private fun Sentence(e: Entry, ctx: Context) {
    val file = remember(e.photo) { photoOf(ctx, e.photo) }
    val photo = rememberPhoto(file)
    var big by remember { mutableStateOf(false) }
    if (big && file != null) PhotoViewer(file) { big = false }
    Column {
        if (photo != null) Image(photo, "What the clip saw", contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clickable(onClickLabel = "See the photo") { big = true })
        Column(Modifier.padding(start = K.s16, end = K.s8, top = K.s12, bottom = K.s12)) {
            if (e.heard.isNotEmpty()) Text(e.heard, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.padding(bottom = 6.dp))
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f).padding(top = K.s4)) {
                    if (e.ja.isNotEmpty()) Text(e.ja, fontSize = 23.sp, lineHeight = 33.sp)
                    if (e.reading.isNotEmpty() && e.reading != e.ja) Text(e.reading, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.padding(top = 2.dp))
                    if (e.en.isNotEmpty()) Text(e.en, style = if (e.ja.isEmpty()) MaterialTheme.typography.titleLarge.copy(fontWeight = null) else MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(top = if (e.ja.isEmpty()) 0.dp else K.s8))
                    if (e.note.isNotEmpty()) Text(e.note, style = MaterialTheme.typography.bodyMedium, color = K.AccentText, modifier = Modifier.padding(top = K.s8))
                }
                if (e.ja.isNotEmpty() || e.en.isNotEmpty()) PlayEntryButton(e)
            }
            val words = remember(e.words) { parseWords(e.words) }
            if (words.isNotEmpty()) { Spacer(Modifier.height(K.s12)); WordTaps(e, words) }
            Text(timeFmt.format(Date(e.time)), style = MaterialTheme.typography.labelSmall, color = K.TextMuted, modifier = Modifier.padding(top = K.s12))
        }
    }
}

/** Look, Talk, and pausing: big enough to hit while walking. */
@Composable
private fun Actions(conn: Conn) {
    val paused by AppState.paused.collectAsState()
    val capturing by AppState.capturing.collectAsState()
    val step by AppState.talkStep.collectAsState()
    val ready = conn == Conn.READY
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.s8)) {
        Tile(KIcons.Look, "Look", Modifier.weight(1f), ready && !paused) { service()?.captureNow() }
        if (step == "recording") Tile(KIcons.Mic, "Stop", Modifier.weight(1f), ready, filled = true) { service()?.stopTalking() }
        else Tile(KIcons.Mic, "Talk", Modifier.weight(1f), ready) { service()?.startTalking() }
        when {
            !capturing -> Tile(KIcons.Play, "Start", Modifier.weight(1f), true, filled = true) { service()?.setCapturing(true) }
            paused -> Tile(KIcons.Play, "Resume", Modifier.weight(1f), true, filled = true) { service()?.setPaused(false) }
            else -> Tile(KIcons.Pause, "Pause", Modifier.weight(1f), true) { service()?.setPaused(true) }
        }
    }
}

@Composable
private fun Tile(icon: ImageVector, label: String, modifier: Modifier, enabled: Boolean, filled: Boolean = false, onClick: () -> Unit) {
    Column(modifier.clip(K.panel).background(if (filled) K.Accent else K.Panel).clickable(enabled = enabled, role = Role.Button) { onClick() }
        .alpha(if (enabled) 1f else 0.4f).padding(vertical = K.s16), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(24.dp), tint = if (filled) K.OnAccent else K.Text)
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (filled) K.OnAccent else K.Text, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Ask by typing here, with Talk, or with "Hi ESP": one conversation, with what it heard and the answer. */
@Composable
private fun AskSection(s: Settings, conn: Conn, running: Boolean) {
    var text by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val turns by AppState.talk.collectAsState()
    val pending by AppState.pending.collectAsState()
    val practice by AppState.practice.collectAsState()
    val scope = rememberCoroutineScope()
    fun send() {
        val q = text.trim()
        val svc = service() ?: return
        if (q.isEmpty() || working) return
        text = ""; working = true
        // In the service, so leaving the screen doesn't stop it half way
        svc.scope.launch { try { svc.pipeline.askTyped(q) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; AppState.talkAdd(q, "That didn't work: ${e.message}") } finally { working = false } }
    }
    LaunchedEffect(practice) { while (practice.isNotEmpty()) { service()?.pipeline?.practiceOpen(); delay(15_000) } }
    Title("Ask")
    if (practice.isNotEmpty() && s.mode != "assistant") Group(modifier = Modifier.padding(bottom = K.s8)) {
        ListRow(if (practice == "conversation") "Conversation practice is open" else "Pronunciation practice is open", sub = "Talk goes to it for now",
            trailing = { TextButton(onClick = { service()?.pipeline?.endPractice() }) { Text("End") } })
    }
    val buttons: @Composable () -> Unit = {
        pending?.let { p -> if (p is Assistant.Pending.AddEvent) Row(Modifier.padding(top = K.s8), horizontalArrangement = Arrangement.spacedBy(K.s8)) {
            fun answer(yes: Boolean) { service()?.answerTapped(yes) }
            Button(onClick = { answer(true) }) { Text("Add it") }
            OutlinedButton(onClick = { answer(false) }) { Text("Don't add") }
        } }
    }
    TalkBox(working, newestFirst = true, underNewest = buttons)
    if (turns.isEmpty()) buttons()
    if (turns.isEmpty() && !working) Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = K.s12), horizontalArrangement = Arrangement.spacedBy(K.s8)) {
        for (t in listOf("Set a timer for 10 minutes", "What's next today?", "Where did I put my keys?")) Box(Modifier.clip(CircleShape)
            .background(K.Panel).clickable(enabled = running) { text = t }.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(t, style = MaterialTheme.typography.labelMedium, color = K.TextMuted)
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = if (turns.isEmpty()) 0.dp else K.s8), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it }, shape = K.panel, enabled = running, maxLines = 4,
            placeholder = { Text(if (running) "Ask, or say what to do" else "Connect to ask", style = MaterialTheme.typography.bodyMedium) },
            textStyle = MaterialTheme.typography.bodyMedium, colors = fieldColors().copy(focusedContainerColor = K.Panel, unfocusedContainerColor = K.Panel, disabledContainerColor = K.Panel),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
            trailingIcon = {
                val on = text.isNotBlank() && !working
                Box(Modifier.padding(end = 6.dp).size(40.dp).clip(CircleShape).background(if (on) K.Accent else K.ElementBg)
                    .clickable(enabled = on, onClickLabel = "Send") { send() }, contentAlignment = Alignment.Center) {
                    Icon(KIcons.Send, "Send", Modifier.size(20.dp), tint = if (on) K.OnAccent else K.Solid)
                }
            }, modifier = Modifier.fillMaxWidth())
    }
    if (turns.isEmpty()) Hint(if (s.voiceCommands) "Or say \"${s.wakeName}\" and ask out loud." else "Or press the clip 3 times and ask out loud.",
        Modifier.padding(start = K.s16, top = K.s8))
}

/**
 * What you asked and the answers, for this session only: gone when the app is opened again, or 30 minutes after the
 * last one. Also used by Practice. [newestFirst] (Home): the latest is at the top, with [underNewest] right below it.
 */
@Composable
fun TalkBox(working: Boolean = false, newestFirst: Boolean = false, underNewest: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val turns by AppState.talk.collectAsState()
    val step by AppState.talkStep.collectAsState()
    val pending by AppState.pending.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val listening = step in setOf("recording", "wake", "understanding", "answer")
    if (turns.isEmpty() && step.isEmpty() && !working) return
    if (!listening && !working && now - AppState.talkAt > AppState.TALK_KEEP_MS && pending == null) {
        LaunchedEffect(AppState.talkAt) { AppState.talkClear() }
        return
    }
    val line = when (step) {
        "recording" -> "Listening. Speak, then tap Stop."
        "wake" -> "Listening…"
        "answer" -> "Say yes or no…"
        "understanding" -> "Thinking…"
        else -> if (working) "Thinking…" else step
    }
    @Composable
    fun Line(modifier: Modifier) {
        if (line.isNotEmpty()) Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            if (listening || working) { CircularProgressIndicator(Modifier.size(14.dp), color = K.AccentText, strokeWidth = 2.dp); Spacer(Modifier.width(K.s8)) }
            Text(line, style = MaterialTheme.typography.bodyMedium, color = if (listening || working) K.TextMuted else K.Red)
        }
    }
    val shown = turns.takeLast(4).let { if (newestFirst) it.reversed() else it }
    Panel {
        if (newestFirst) Line(Modifier.padding(bottom = if (shown.isEmpty()) 0.dp else K.s12))       // what's happening now is the newest
        for ((i, t) in shown.withIndex()) key(t) {
            if (i > 0) Spacer(Modifier.height(K.s16))
            if (t.heard.isNotBlank()) Text(t.heard, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted)
            if (t.answer.isNotBlank()) Text(t.answer, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 2.dp))
            if (t.sub.isNotBlank()) Text(t.sub, style = MaterialTheme.typography.bodyLarge, color = K.AccentText, modifier = Modifier.padding(top = 2.dp))
            val f = remember(t.photo) { photoOf(ctx, t.photo) }
            rememberPhoto(f, 800)?.let { p ->
                var big by remember { mutableStateOf(false) }
                if (big && f != null) PhotoViewer(f) { big = false }
                Image(p, "Photo", contentScale = ContentScale.Crop, modifier = Modifier.padding(top = K.s8).fillMaxWidth().aspectRatio(16f / 9f).clip(K.control).clickable { big = true })
            }
            if (newestFirst && i == 0) underNewest()
        }
        if (!newestFirst) Line(Modifier.padding(top = if (shown.isEmpty()) 0.dp else K.s12))
    }
}

/** The next few timers, reminders and events. */
@Composable
private fun UpNext() {
    val ctx = LocalContext.current
    val list by Reminders.list.collectAsState()
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }
    val events by produceState(emptyList<com.kotobalens.assist.Spoken.Event>(), tick) {
        value = withContext(Dispatchers.IO) { val n = LocalDateTime.now(); runCatching { CalendarBook(ctx).events(n, n.plusHours(24)) }.getOrDefault(emptyList()) }
    }
    val soon = System.currentTimeMillis() + 24 * 3_600_000L
    val rows = list.filter { it.active && it.due < soon }.sortedBy { it.due }.take(3)
    val next = events.filter { !it.allDay }.take(2)
    if (rows.isEmpty() && next.isEmpty()) return
    Group("Coming up") {
        for (r in rows) ReminderLine(r) { Nav.go(Nav.AGENDA) }
        for (e in next) EventLine(e) { Nav.go(Nav.AGENDA) }
    }
}

/** The last few things it said; the rest is on the History tab. */
@Composable
private fun Earlier(last: Entry?) {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    val entries by produceState(emptyList<Entry>(), last) {
        value = withContext(Dispatchers.IO) { store.recent(7) }.filter { it.time != last?.time && (it.ja.isNotBlank() || it.en.isNotBlank()) }.sortedByDescending { it.time }.take(5)
    }
    if (entries.isEmpty()) return
    Group("Earlier") {
        for (e in entries) HistoryRow(e)
        ListRow("See all") { Nav.go(Nav.HISTORY) }
    }
}
