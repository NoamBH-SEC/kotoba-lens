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

        // Immersion first: the last sentence, its words (tap to hear, add to Anki) and play
        Spacer(Modifier.height(K.s12))
        Panel {
            Row(verticalAlignment = Alignment.Top) {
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
                    modifier = Modifier.weight(1f),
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
                last?.let { e -> if (e.ja.isNotEmpty() || e.en.isNotEmpty()) PlayEntryButton(e) }
            }
            val e = last
            val words = remember(e?.time, e?.words) { if (e == null) emptyList() else parseWords(e.words) }
            if (e != null && words.isNotEmpty()) {
                Hint("Tap a word to hear it, then add it to your flashcards or send it to Anki.", Modifier.padding(top = K.s8))
                WordTaps(e, words)
            }
            if (quiz.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = K.s12), color = K.BorderSubtle)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(KIcons.Question, null, Modifier.size(16.dp).padding(top = 2.dp), tint = K.AccentText)
                    Text(quiz, style = MaterialTheme.typography.bodyMedium)
                }
                Hint("Tap Talk below or press the clip 3 times and answer; press twice to hear the answer.", Modifier.padding(top = K.s4))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
                Button(onClick = { service()?.captureNow() }, enabled = conn == Conn.READY, icon = KIcons.Look) { Text("Look now") }
                OutlinedButton(onClick = { service()?.repeatLast() }, enabled = last != null, icon = KIcons.Repeat) { Text("Repeat") }
            }
            if (conn != Conn.READY && running) Hint("Look now and Talk work once the clip is connected.", Modifier.padding(top = K.s8))
        }

        // The mode is changed often, so it lives here rather than in Settings
        Title("Mode")
        Choice("", listOf("narrate" to "Japanese", "assistant" to "Assistant"), s.mode) { s.mode = it }
        Hint(if (s.mode == "assistant") "A smart-glasses assistant: tells you what things are, reads and translates " +
            "text in any language, answers questions and remembers what you tell it. In English, with no language " +
            "learning."
        else "Japanese immersion: one natural Japanese sentence about what you're doing, at your level. Questions " +
            "are answered like the assistant, in English.")

        AskCard(s, conn, running)

        LastHour(last)

        Spacer(Modifier.height(K.s24))
    }
}

/**
 * Home → Ask: "Hi ESP", Talk and typed questions, all answered like the assistant (commands work too), with
 * the Talk box showing what it heard and the answer. Practice from Learn, while open, takes Talk instead.
 */
@Composable
private fun AskCard(s: Settings, conn: Conn, running: Boolean) {
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val talkStep by AppState.talkStep.collectAsState()
    val practice by AppState.practice.collectAsState()
    LaunchedEffect(practice) {
        while (practice.isNotEmpty()) { service()?.pipeline?.practiceOpen(); kotlinx.coroutines.delay(15_000) }
    }
    Title("Ask")
    Panel {
        Hint((if (s.voiceCommands) "Say \"Hi ESP\", tap Talk" else "Tap Talk") + " or press the clip 3 times, then " +
            "ask a question or say a command (start or stop recording, pause, resume, look now, say that again)." +
            (if (s.mode != "assistant") " Answers are in English, with any Japanese said after it." else ""))
        val showPractice = practice.isNotEmpty() && s.mode != "assistant"
        if (showPractice) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s8)) {
            Text((if (practice == "conversation") "Conversation practice" else "Pronunciation practice") +
                " is open: Talk and 3 presses go to it.", style = MaterialTheme.typography.bodySmall,
                color = K.AccentText, modifier = Modifier.weight(1f))
            TextButton(onClick = { service()?.pipeline?.endPractice() }) { Text("End") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
            if (talkStep == "recording")
                Button(onClick = { service()?.stopTalking() }, icon = KIcons.Mic) { Text("Stop") }
            else OutlinedButton(onClick = { service()?.startTalking() }, enabled = conn == Conn.READY, icon = KIcons.Mic) { Text("Talk") }
        }
        TalkBox()
        HorizontalDivider(Modifier.padding(vertical = K.s12), color = K.BorderSubtle)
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
        if (answer.isNotEmpty() && answer != "…") Text(answer, modifier = Modifier.padding(top = K.s8))
        if (!running) Hint("Start the app above to ask questions.", Modifier.padding(top = K.s4))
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
        val keys = remember(entries) { com.kotobalens.data.uniqueKeys(entries) }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(380.dp)) {
            items(entries.size, key = { keys[it] }) { i -> HistoryRow(entries[i]) }
        }
    }
}


/**
 * What you said with Talk (so you can check it was understood) and the answer under it. Only for this
 * session: it's gone when the app is opened again, or 30 minutes after the last talk.
 */
@Composable
fun TalkBox() {
    val turns by AppState.talk.collectAsState()
    val step by AppState.talkStep.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(30_000); now = System.currentTimeMillis() } }
    if (turns.isEmpty() && step.isEmpty()) return
    if (step != "recording" && step != "wake" && step != "understanding" && now - AppState.talkAt > AppState.TALK_KEEP_MS) {
        LaunchedEffect(AppState.talkAt) { AppState.talkClear() }
        return
    }
    Column(Modifier.fillMaxWidth().padding(top = K.s12).clip(K.control).background(K.Panel)
        .border(1.dp, K.BorderSubtle, K.control).padding(K.s12)) {
        for ((i, t) in turns.withIndex()) {
            if (i > 0) HorizontalDivider(Modifier.padding(vertical = K.s8), color = K.BorderSubtle)
            Text("You said", style = MaterialTheme.typography.labelSmall, color = K.TextMuted)
            Text(t.heard.ifBlank { "(nothing understood)" }, style = MaterialTheme.typography.bodyMedium)
            if (t.answer.isNotBlank()) {
                Text("Answer", style = MaterialTheme.typography.labelSmall, color = K.TextMuted, modifier = Modifier.padding(top = K.s8))
                Text(t.answer, style = MaterialTheme.typography.bodyLarge)
                if (t.sub.isNotBlank()) Text(t.sub, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            }
        }
        val line = when (step) {
            "" -> ""
            "recording" -> "Recording on the clip… speak now, then tap Stop (it stops by itself after 8 seconds)."
            "wake" -> "Listening… ask your question or say a command; it stops when you stop speaking."
            "understanding" -> "Understanding what you said…"
            else -> step
        }
        if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall,
            color = if (step == "recording" || step == "wake" || step == "understanding") K.AccentText else K.Red,
            modifier = Modifier.padding(top = if (turns.isEmpty()) 0.dp else K.s8))
    }
}
