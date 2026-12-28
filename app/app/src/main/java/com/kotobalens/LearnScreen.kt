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

// ====================================================================== Learn: recap, flashcards, Anki, quiz
@Composable
fun LearnScreen() {
    if (Nav.learnView.value == "cards") { CardsScreen(onBack = { Nav.learnView.value = "main" }); return }
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val ver by s.changes.collectAsState()
    val store = remember { Store(ctx) }
    var cards by remember { mutableStateOf(emptyList<com.kotobalens.data.Card>()) }
    val saved by Store.changes.collectAsState()
    LaunchedEffect(saved) { cards = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.cards() } }
    val recap = AiJobs.recap.value
    val making = jobState("recap")
    var ankiMsg by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var hasAnkiPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, AnkiExport.PERMISSION) == PackageManager.PERMISSION_GRANTED)
    }
    val askAnki = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasAnkiPerm = it }
    OnResume { hasAnkiPerm = ContextCompat.checkSelfPermission(ctx, AnkiExport.PERMISSION) == PackageManager.PERMISSION_GRANTED }
    val busy by AppState.busy.collectAsState()
    val scope = rememberCoroutineScope()
    ver.hashCode()

    Column(Modifier.verticalScroll(Nav.learnScroll)) {
        ScreenHeader("Learn")
        if (!s.extras) {
            Panel {
                Text("Practise with your own day", style = MaterialTheme.typography.titleMedium)
                Text("Flashcards for Anki, a daily recap, quizzes and speaking practice, made from what the clip sees.",
                    style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.padding(top = K.s4, bottom = K.s16))
                Button(onClick = { s.extras = true }) { Text("Turn on learning extras") }
            }
            ProgressSection(store, s)
            Spacer(Modifier.height(K.s32))
            return@Column
        }
        ProgressSection(store, s)
        PracticeSection()

        val waiting = cards.filter { !it.exported }
        Group("Flashcards") {
            ListRow(if (waiting.size == 1) "1 card to send" else "${waiting.size} cards to send",
                sub = waiting.takeLast(4).reversed().joinToString("、") { it.word }.ifEmpty { "Cards are added as you go" },
                value = if (cards.size > waiting.size) "${cards.size - waiting.size} in Anki" else "") { Nav.learnView.value = "cards" }
            if (!hasAnkiPerm) ListRow("Allow access to AnkiDroid") { askAnki.launch(AnkiExport.PERMISSION) }
        }

        Group("Daily recap") {
            GroupItem {
                val r = recap
                if (r != null && r.ja.isNotEmpty()) {
                    Row { Text(r.ja, fontSize = 18.sp, lineHeight = 28.sp, modifier = Modifier.weight(1f))
                        IconAction(KIcons.Play, "Listen", { service()?.let { svc -> svc.scope.launch { svc.pipeline.speakRecap(r) } } }) }
                    Hint(r.reading, Modifier.padding(top = K.s4))
                    Text(r.en, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = K.s8, bottom = K.s12))
                } else Text("Your day as a short story in easy Japanese, with its best words as flashcards.", style = MaterialTheme.typography.bodyMedium,
                    color = K.TextMuted, modifier = Modifier.padding(bottom = K.s12))
                OutlinedButton(onClick = {
                    val svc = service() ?: run { message = "Connect on Home first."; return@OutlinedButton }
                    message = ""
                    AiJobs.run(svc.scope, "recap", "Making the recap…") {
                        val made = svc.pipeline.dailyRecap(store.today())
                        if (made.error.isEmpty()) AiJobs.recap.value = made
                        if (made.error.isNotEmpty()) made.error else if (made.cards == 1) "1 new flashcard." else "${made.cards} new flashcards."
                    }
                }, loading = making?.running == true) { Text(if (recap == null) "Make today's recap" else "Make it again") }
                val said = message.ifEmpty { making?.takeIf { !it.running }?.text ?: "" }
                if (said.isNotEmpty()) Hint(said, Modifier.padding(top = K.s8))
            }
        }

        // Options last: set once, rarely changed
        Group("Options") {
            SwitchRow("Quiz mode", "Asks what things are called instead of telling you", s.quiz) { s.quiz = it }
            SwitchRow("Read signs and menus", "", s.readSigns) { s.readSigns = it }
            SwitchRow("Make flashcards as you go", "", s.flashcards) { s.flashcards = it }
            SwitchRow("Use words from my Anki deck", "Words you know, one new one, and the ones you keep forgetting", s.useAnkiProgress) {
                s.useAnkiProgress = it
                if (it) service()?.let { svc -> scope.launch { ankiMsg = svc.ankiProgress.refresh() } }
            }
            if (s.useAnkiProgress) {
                ListRow("Read my deck now", sub = ankiMsg, chevron = false) {
                    service()?.let { svc -> ankiMsg = "Reading AnkiDroid…"; scope.launch { ankiMsg = svc.ankiProgress.refresh() } }
                }
                // The words Anki says you struggle with, and how often they came up today
                val ap = service()?.ankiProgress
                val weak = remember(ankiMsg) { ap?.snapshot()?.weak ?: emptyList() }
                if (weak.isNotEmpty()) GroupItem {
                    val used = remember(ankiMsg, cards) { ap?.usedToday() ?: emptyMap() }
                    Text("Words to practise", style = MaterialTheme.typography.bodyMedium)
                    Text(weak.joinToString("、") { w -> used[w]?.let { "$w ×$it" } ?: w }, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.padding(top = K.s4))
                }
            }
            NumberRow("Daily goal", s.dailyGoal, "sentences", range = 1..1000) { s.dailyGoal = it }
            SwitchRow("Show streaks", "", s.showStreaks) { s.showStreaks = it }
            SwitchRow("Learning extras", "", s.extras) { s.extras = it }
        }
        Spacer(Modifier.height(K.s32))
    }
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
    val st = stats ?: return
    val t = st.today
    Column(Modifier.padding(top = K.s12)) { Panel {
    Row(verticalAlignment = Alignment.Bottom) {
        Text("${t.sentences}", style = MaterialTheme.typography.displaySmall)
        Text(" of ${s.dailyGoal} sentences today", style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.padding(bottom = 7.dp))
    }
    val max = (st.week.maxOfOrNull { it.sentences } ?: 1).coerceAtLeast(s.dailyGoal).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().padding(top = K.s16), horizontalArrangement = Arrangement.spacedBy(K.s8), verticalAlignment = Alignment.Bottom) {
        for ((i, d) in st.week.withIndex()) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(8.dp)).background(K.ElementBg), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().height((64f * d.sentences / max).dp).background(if (d.sentences >= s.dailyGoal) K.Accent else K.AccentBorder))
            }
            Text(java.time.LocalDate.parse(d.date).format(java.time.format.DateTimeFormatter.ofPattern("EEEEE", Locale.getDefault())), style = MaterialTheme.typography.labelSmall,
                color = if (i == st.week.lastIndex) K.Text else K.TextMuted, modifier = Modifier.padding(top = 6.dp))
        }
    }
    val facts = listOfNotNull(if (t.newWords == 1) "1 new word" else "${t.newWords} new words", if (t.cards == 1) "1 card" else "${t.cards} cards",
        if (t.avgScore >= 0) "pronunciation ${t.avgScore}" else null, if (s.showStreaks) "${st.streak} day streak (best ${st.bestStreak})" else null)
    Text(facts.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = K.TextMuted, modifier = Modifier.padding(top = K.s12))
    } }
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

/**
 * Practice, only when you start it here: a conversation in Japanese, or saying the last sentence back for a
 * pronunciation score. While it's open, Talk and 3 presses go to it ("Hi ESP" never does); it ends with End,
 * or after 10 minutes without talking.
 */
@Composable
private fun PracticeSection() {
    val practice by AppState.practice.collectAsState()
    val conv by AppState.conversation.collectAsState()
    val talkStep by AppState.talkStep.collectAsState()
    val conn by AppState.conn.collectAsState()
    val busy by AppState.busy.collectAsState()
    var reply by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var starting by remember { mutableStateOf(false) }
    // Ends a practice left alone for 10 minutes, even while nobody talks
    LaunchedEffect(practice) {
        while (practice.isNotEmpty()) { service()?.pipeline?.practiceOpen(); kotlinx.coroutines.delay(15_000) }
    }
    if (practice.isEmpty()) {
        Group("Speaking practice") {
            ListRow("Start a conversation", sub = "Chat in Japanese, with gentle corrections", icon = KIcons.Chat, enabled = !starting) {
                val svc = service() ?: run { msg = "Connect on Home first."; return@ListRow }
                msg = ""; starting = true
                svc.scope.launch { try { msg = svc.pipeline.startConversation() } finally { starting = false } }
            }
            ListRow("Check my pronunciation", sub = "Say the last sentence back for a score and a tip", icon = KIcons.Mic, enabled = !starting) {
                val svc = service() ?: run { msg = "Connect on Home first."; return@ListRow }
                msg = ""; starting = true
                svc.scope.launch { try { msg = svc.pipeline.startPronunciation() } finally { starting = false } }
            }
        }
        if (starting) BusyLine("Starting…")
        if (msg.isNotEmpty()) Hint(msg, Modifier.padding(start = K.s16, top = K.s8))
        return
    }
    Title(if (practice == "conversation") "Conversation" else "Pronunciation")
    Panel {
        if (practice == "pronunciation") Hint(msg.ifEmpty { "Say the last sentence back." } +
            " Tap Talk, or press the clip 3 times.")
        for ((who, text) in conv) Column(Modifier.padding(vertical = K.s4)) {
            Text(if (who == "Partner") "Partner" else if (who == "Better") "Better" else "You",
                style = MaterialTheme.typography.labelSmall,
                color = if (who == "Partner") K.AccentText else K.TextMuted)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
        if (practice == "conversation" && conv.isEmpty()) BusyLine(busy.ifEmpty { "Starting…" })
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
            if (talkStep == "recording") Button(onClick = { service()?.stopTalking() }, icon = KIcons.Mic) { Text("Stop") }
            else OutlinedButton(onClick = { service()?.startTalking() }, enabled = conn == AppState.Conn.READY,
                icon = KIcons.Mic) { Text("Talk") }
            if (practice == "pronunciation") OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                svc.scope.launch { msg = svc.pipeline.startPronunciation() }
            }) { Text("Hear it again") }
            TextButton(onClick = { service()?.pipeline?.endPractice(); msg = "" }) { Text("End") }
        }
        TalkBox()
        if (practice == "conversation") Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(reply, { reply = it }, placeholder = { Text("Or type your reply") }, shape = K.control,
                colors = fieldColors(), modifier = Modifier.weight(1f))
            TextButton(onClick = {
                val t = reply.trim()
                val svc = service() ?: return@TextButton
                if (t.isEmpty()) return@TextButton
                reply = ""
                svc.scope.launch { svc.pipeline.conversationTyped(t) }
            }, enabled = reply.isNotBlank()) { Text("Send") }
        }
    }
}
