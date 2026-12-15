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
            // Weak words: the ones Anki says you struggle with, and how often they came up today
            val ap = service()?.ankiProgress
            val weak = remember(ankiMsg) { ap?.snapshot()?.weak ?: emptyList() }
            if (weak.isNotEmpty()) {
                val used = remember(ankiMsg, cards) { ap?.usedToday() ?: emptyMap() }
                Hint("Practising ${weak.size} words you struggle with in Anki (answered Again lately, often " +
                    "forgotten, or low ease). Sentences use one when it fits what's in view.", Modifier.padding(top = K.s8))
                Text(weak.joinToString("、") { w -> used[w]?.let { "$w ×$it" } ?: w },
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = K.s4))
                if (used.isNotEmpty()) Hint("×N: used today.")
            }
        }

        NumberSetting("Daily goal (sentences)", s.dailyGoal) { s.dailyGoal = it }
        SwitchRow("Show streaks", "Days in a row you reach your goal. Off if you'd rather not keep count.", s.showStreaks) {
            s.showStreaks = it
        }
        Spacer(Modifier.height(24.dp))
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
