package com.kotobalens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.kotobalens.ui.*

/**
 * Settings → Tips: a guided tour of every part of the app, one step at a time, in plain words.
 * Each step can open the place it talks about ("Show me"); the tour remembers the step you were on.
 */
private class Tip(
    val title: String,
    val body: List<String>,          // short paragraphs
    val where: String = "",          // label for the Show me button
    val go: (() -> Unit)? = null,
)

private val TIPS = listOf(
    Tip("The clip sees, the phone thinks", listOf(
        "The clip takes photos of what you're doing. Your phone turns them into a short Japanese sentence at your level and says it in your ear.",
        "In Assistant mode it speaks plain English instead: what things are, what a sign says, answers to questions."), "Home", { Nav.go(Nav.HOME) }),
    Tip("One button", listOf(
        "Press once to look, twice to repeat, three times to talk, four times for video.",
        "Hold for 2 seconds to pause. Nothing is seen or saved while it's paused."), "Clip", { Nav.go(Nav.CLIP) }),
    Tip("Ask for anything", listOf(
        "Say the wake word (\"Hi ESP\" unless you chose another) or press the clip 3 times, then speak. Or type on Home.",
        "\"What does that sign say?\" \"How do I say I'm hungry?\" \"Say that again.\""), "What you can say", { Nav.openSettings("listening") }),
    Tip("Timers and reminders", listOf(
        "\"Set a timer for 10 minutes.\" \"Remind me tomorrow at 9 to buy milk.\" You always hear back what was set, or that nothing was.",
        "When one is due, it's said up to 4 times, then left as a notification. Press the clip twice when you've heard it."), "Agenda", { Nav.go(Nav.AGENDA) }),
    Tip("Your calendar", listOf(
        "\"What's on tomorrow?\" reads it out. \"Add dentist on Thursday at 3\" asks you to say yes first, and then tells you it's in.",
        "Your calendar stays on the phone. It's never sent to the AI."), "Agenda", { Nav.go(Nav.AGENDA) }),
    Tip("Find things again", listOf(
        "\"Remember where I put this\" takes a photo and saves the place. Later, ask \"where are my keys?\"",
        "You can also ask about anything it has seen: \"What was that restaurant yesterday?\""), "Saved", { Nav.go(Nav.HISTORY, part = "saved") }),
    Tip("Everything is in History", listOf(
        "Every sentence is kept with its photo. Tap one to see its words, hear them, and make a flashcard.",
        "The Journal writes a short diary of your day that you can correct and have checked."), "History", { Nav.go(Nav.HISTORY) }),
    Tip("Learn", listOf(
        "Turn on Learning extras for flashcards that go to Anki, a daily recap, quizzes and speaking practice."), "Learn", { Nav.go(Nav.LEARN) }),
    Tip("Private by choice", listOf(
        "Blur faces before a photo leaves the phone, and choose places where the clip pauses by itself."), "Privacy", { Nav.openSettings("privacy") }),
    Tip("Free to run", listOf(
        "It uses Google's Gemini with your own free key. The app spreads the free calls over the day, and your own questions always go first.",
        "On the free plan, Google may use what's sent to improve its products."), "AI", { Nav.openSettings("ai") }),
)

@Composable
fun TipsTour() {
    var step by Nav.tipsStep
    if (step !in TIPS.indices) step = 0
    val t = TIPS[step]

    // Progress: a thin bar and "3 of 23"
    Row(Modifier.fillMaxWidth().padding(top = K.s8), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        TIPS.indices.forEach { i ->
            Box(Modifier.weight(1f).height(3.dp).clip(K.control).background(if (i <= step) K.Accent else K.ElementBg))
        }
    }
    Text("${step + 1} of ${TIPS.size}", style = MaterialTheme.typography.labelSmall, color = K.TextMuted,
        modifier = Modifier.padding(top = K.s8))

    Panel(Modifier.padding(top = K.s8)) {
        Text(t.title, style = MaterialTheme.typography.titleLarge)
        Column(Modifier.padding(top = K.s12), verticalArrangement = Arrangement.spacedBy(K.s12)) {
            for (p in t.body) Text(p, style = MaterialTheme.typography.bodyMedium)
        }
        if (t.go != null) OutlinedButton(onClick = t.go, modifier = Modifier.padding(top = K.s16)) {
            Text("Open ${t.where}")
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s16)) {
        if (step > 0) OutlinedButton(onClick = { step-- }) { Text("Back") }
        if (step < TIPS.lastIndex) Button(onClick = { step++ }) { Text("Next") }
        else Button(onClick = { step = 0; Nav.settingsPage.value = "" }) { Text("Done") }
    }
}
