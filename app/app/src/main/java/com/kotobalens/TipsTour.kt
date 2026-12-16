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
    Tip("Welcome to Kotoba Lens", listOf(
        "Kotoba Lens is a small camera clipped to your glasses, plus this app on your phone. The clip looks at " +
            "what you're doing, and the app says one short, natural Japanese sentence about it, at your level, " +
            "with the English meaning. Over a day you hear hundreds of sentences about your own life.",
        "The clip only sees. Your phone does the thinking (with Google's Gemini AI) and the talking, through your " +
            "earbuds, the phone, or the clip's own speaker if you fitted one.",
        "This tour takes about five minutes. Use Next and Back, or Show me to open the part being explained. " +
            "You can leave at any time and carry on later from Settings → Tips.")),
    Tip("The clip's button", listOf(
        "One button does everything:",
        "• 1 press: describe what's in front of you right now.\n• 2 presses: repeat the last sentence (or hear " +
            "a quiz answer).\n• 3 presses: talk to it. Ask a question or say a command (or practise, once started in Learn).\n" +
            "• Hold 2 seconds: pause or resume.\n• Hold 6 seconds: let a new phone pair with it.",
        "The small orange light blinks while it's pairing. The clip also switches itself off after 10 minutes " +
            "without your phone; a press wakes it."), "Clip tab", { Nav.go(3) }),
    Tip("Home: the main screen", listOf(
        "The top panel shows the clip's state. A green dot means connected and working, amber means paused or " +
            "connecting, grey means off. The battery level shows on the right if you fitted the battery wires.",
        "Below it is the last sentence: big Japanese, its reading in kana, the English, and sometimes a short tip. " +
            "Tap a word under it to hear it and add it to Anki; ▶ plays the sentence. Look now makes the clip " +
            "describe what it sees, Repeat says it again. Talk and the Ask box are further down.",
        "Pause and Stop are in the top panel. Pause keeps the app ready; Stop closes it completely."), "Home", { Nav.go(0) }),
    Tip("Two modes", listOf(
        "Japanese sentences (the default): it describes what you're doing in one sentence. When nothing is " +
            "happening it talks about the scene instead, like the weather or how busy it is.",
        "Assistant: a general smart-glasses assistant. It tells you what things are, reads and translates text in " +
            "any language, answers questions and remembers what you ask it to, in plain English, with nothing about " +
            "learning Japanese. The Learn tab and the Japanese settings are hidden while it's on.",
        "Switch between them on the Home tab, or with an earbud gesture if you set one up."), "Home", { Nav.go(0) }),
    Tip("Asking questions", listOf(
        "Say \"Hi ESP\" (Settings → Listening), tap Talk on Home, or press the clip 3 times, and just speak: " +
            "\"What is this called?\", \"How do I say I'm hungry?\", \"Remember that my locker is number 12\", " +
            "or a command like \"start recording\". With Search and ask on, it can look things up on Google.",
        "Questions are always answered like the assistant. In Japanese mode the answer is in English, with any " +
            "Japanese said after it in a Japanese voice.",
        "No microphone handy? Type a question in the Ask box on the Home tab."), "Listening settings", { Nav.go(4, "listening") }),
    Tip("When it decides to speak", listOf(
        "Every few seconds the clip takes a tiny picture and compares it with the last one. That happens on the " +
            "clip and costs nothing. Only when the scene changes enough does it send a real photo to your phone.",
        "You choose how often it may speak, how sensitive it is, and whether it looks by itself at all, in " +
            "Settings → Camera. Sharper photos takes three shots and keeps the clearest, which helps while walking."),
        "Camera settings", { Nav.go(4, "camera") }),
    Tip("Your level and the English", listOf(
        "Pick N5 (beginner), N4 or N3, and polite or casual Japanese. The sentences stay within that level, " +
            "with at most one new word at a time.",
        "Choose whether you hear the English before the Japanese, after it, or not at all, and how long the " +
            "pause between them is."), "Language settings", { Nav.go(4, "language") }),
    Tip("Voices and sound", listOf(
        "Gemini voices sound natural and have a free daily allowance. When it runs out, or you're offline, the " +
            "phone's own voice takes over automatically.",
        "Where it plays: Automatic uses your earbuds when they're connected, otherwise the clip's speaker if you " +
            "fitted one, otherwise the phone."), "Speaking settings", { Nav.go(4, "voice") }),
    Tip("History: everything it said", listOf(
        "Every sentence is saved with the photo it was about. Choose any time: the last 10 minutes up to the " +
            "last month, everything, or your own dates and times.",
        "Tap a sentence to see its words one by one, with reading and meaning; tap a word to add it as a " +
            "flashcard. The play button says it again."), "History", { Nav.go(1) }),
    Tip("Journal, summary and memories", listOf(
        "Journal: a short diary of your day in Japanese, written from what the clip saw. Rewrite it in your " +
            "own words and have it checked. Pick any day with the arrows or the calendar.",
        "Summary and Memories appear when Summaries and memories is on (Settings → Listening). Memories are things " +
            "you asked it to remember; the assistant uses them later."), "History", { Nav.go(1) }),
    Tip("Photos and storage", listOf(
        "In History, tap Photos and storage. Choose a time (or tick photos one by one), then save them to your " +
            "Gallery, save a ZIP backup, or turn them into a time-lapse video.",
        "Delete photos, talk history, and sentences separately, so you can clear out heavy photos and keep your " +
            "words. Compress old photos makes photos older than a week smaller, once each."),
        "Photos and storage", { Nav.go(1, history = "photos") }),
    Tip("Learn: practice and progress", listOf(
        "The Learning extras switch at the top turns on the study features. Quiz mode makes the clip ask what " +
            "things are called instead of telling you.",
        "Progress shows today's sentences against your daily goal, new words, cards and your pronunciation " +
            "score, with a bar for each of the last 7 days."), "Learn", { Nav.go(2) }),
    Tip("Flashcards and Anki", listOf(
        "Words you meet become flashcards in your Kaishi 1.5k format, with the sentence, audio and the photo. " +
            "Open Review and send cards to see them, kept apart as To send and Sent to Anki.",
        "Tick the ones you want and send them to AnkiDroid, or delete the rest (with Undo). Tap a card to edit " +
            "it: Check on Jisho shows dictionary meanings and the JLPT level, with buttons to use them."),
        "Flashcards", { Nav.go(2, learn = "cards") }),
    Tip("Speaking practice", listOf(
        "Practice starts only from Learn → Practice. Check my pronunciation says the last sentence; say it back " +
            "with Talk or 3 presses for a score and a tip. Start a conversation chats in Japanese, answers briefly, " +
            "asks something back and gently corrects you.",
        "While practice is open, Talk and 3 presses go to it (\"Hi ESP\" still asks as usual). It ends with End, " +
            "or after 10 minutes without talking.",
        "Daily recap: a short review of the day's best words, which also makes flashcards."), "Learn", { Nav.go(2) }),
    Tip("The Clip tab", listOf(
        "Everything about the device: battery, microSD card, Wi-Fi photos, speaker and microphone, firmware.",
        "Updates shows the app and the clip together: Check for updates, then Install for either (the clip takes about a minute over Bluetooth). If a new version misbehaves, " +
            "Show earlier versions puts an older one back. Forget this clip is at the bottom, for pairing a new one."),
        "Clip tab", { Nav.go(3) }),
    Tip("Away from your phone", listOf(
        "With a microSD card in the clip and Keep photos while the phone is away on, the clip keeps looking when " +
            "your phone is out of range and saves the photos. When the phone is back, they're sent and added to " +
            "History quietly.",
        "Without a card, nothing changes: the clip waits, then sleeps."), "Away settings", { Nav.go(4, "away") }),
    Tip("Wi-Fi photos at home", listOf(
        "On your home Wi-Fi, the clip can send full-size photos over Wi-Fi, much faster than Bluetooth. " +
            "Everywhere else it uses Bluetooth as usual. Off by default; it uses more of the clip's battery."),
        "Wi-Fi settings", { Nav.go(4, "wifi") }),
    Tip("Earbuds, watch and widget", listOf(
        "Earbud gestures: pinch your Galaxy Buds once, twice or three times to describe, repeat, talk, switch " +
            "mode and more. You choose what each does.",
        "Galaxy Watch: see each sentence on your wrist, with buttons that work like the clip's.",
        "Home screen widget: the last sentence with Look, Repeat and Pause."), "Earbuds and watch", { Nav.go(4, "controls") }),
    Tip("Privacy", listOf(
        "Blur faces hides faces in photos before they leave your phone. Private places pause the clip " +
            "automatically somewhere you choose (a bathroom, an office) and resume when you leave.",
        "Holding the button 2 seconds always pauses it. History and photos stay on your phone only."),
        "Privacy settings", { Nav.go(4, "privacy") }),
    Tip("The AI and what it costs", listOf(
        "The app uses Google's Gemini with your own free API key, so it costs nothing. The free plan has daily " +
            "limits; the app spreads automatic sentences over the day and keeps 10% spare for your button presses.",
        "Settings → AI and free allowance shows how many calls are left. Offline AI (Gemini Nano on your phone) " +
            "can take over when there's no internet."), "AI settings", { Nav.go(4, "ai") }),
    Tip("Looks, battery and updates", listOf(
        "Appearance: dark (the default), light, or the same as your phone.",
        "Battery and screen: allow background use so Samsung doesn't stop the app in your pocket.",
        "About and updates: the same app and clip updates as the Clip tab. Every version is kept, so you can always go back."),
        "Appearance", { Nav.go(4, "appearance") }),
    Tip("You're ready", listOf(
        "Two habits help: press the clip whenever you're curious about something, and press it 3 times to say " +
            "the sentence back.",
        "In Settings, Find a setting jumps straight to anything. Back always steps out one level. The build " +
            "guide has troubleshooting for every part.",
        "がんばって! (Good luck!)")),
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
        if (t.go != null) OutlinedButton(onClick = t.go, icon = KIcons.ChevronRight, modifier = Modifier.padding(top = K.s16)) {
            Text("Show me: ${t.where}")
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s16)) {
        if (step > 0) OutlinedButton(onClick = { step-- }, icon = KIcons.Back) { Text("Back") }
        if (step < TIPS.lastIndex) Button(onClick = { step++ }) { Text("Next") }
        else Button(onClick = { step = 0; Nav.settingsPage.value = "" }, icon = KIcons.Check) { Text("Finish") }
    }
    if (step > 0 && step < TIPS.lastIndex) TextButton(onClick = { step = 0 }, modifier = Modifier.padding(top = K.s8)) {
        Text("Start again")
    }
    Hint("Show me opens that part of the app. Come back to Settings → Tips to carry on from this step.",
        Modifier.padding(top = K.s16))
}
