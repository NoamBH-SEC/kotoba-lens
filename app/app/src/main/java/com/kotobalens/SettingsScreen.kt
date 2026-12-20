package com.kotobalens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kotobalens.ota.Updater
import com.kotobalens.ui.*
import kotlinx.coroutines.launch

/**
 * Settings, organised the way Android's own settings are:
 * - an overview of groups, most-used first, each row showing its current value;
 * - each group on its own screen with at most about a dozen settings;
 * - a feature's main switch at the top of its screen, its options under it only while it's on;
 * - rarely used and risky things (About, Advanced) last.
 */
private class Page(val id: String, val title: String, val words: String, val summary: (Settings) -> String)

private class Group(val title: String, val pages: List<Page>)

private val GROUPS = listOf(
    Group("Learning", listOf(
        Page("language", "Japanese level and English", "level jlpt n5 n4 n3 polite casual english meaning pause") { s ->
            listOf("N5", "N4", "N3")[s.level - 1] + " · " + (if (s.polite) "polite" else "casual") + " · " +
                when (s.englishMode) { 1 -> "English first"; 2 -> "Japanese first"; else -> "Japanese only" }
        },
        Page("anki", "Anki", "deck note type flashcards kaishi ankidroid picture") { s -> s.ankiDeck },
    )),
    Group("Talking", listOf(
        Page("listening", "Listening: Hi ESP and questions", "hi esp wake word voice commands talk ask question microphone " +
            "speech model search google memories remember summaries") { s ->
            (if (s.voiceCommands) "Hi ESP on" else "Hi ESP off") + (if (s.search) " · Google Search" else "") +
                (if (s.summaries) " · memories" else "")
        },
        Page("voice", "Speaking: voice and sound", "voice speed speaker volume tts gemini voices play output earbuds") { s ->
            (if (s.useGeminiVoice) "Gemini voice ${s.voiceName}" else "Phone voice") + " · " +
                when (s.output) { "phone" -> "phone or earbuds"; "clip" -> "clip speaker"; else -> "automatic output" }
        },
    )),
    Group("The clip", listOf(
        Page("camera", "Camera", "automatic photos sensitivity seconds sharper burst look change") { s ->
            if (s.autoMode) "Automatic · checks every ${s.checkSec} s" + (if (s.burstPhotos) " · sharper photos" else "")
            else "Only when you press the button"
        },
        Page("away", "Away from the phone", "microsd sd card away queue offline photos") { s ->
            if (s.sdQueue) "Keeps photos on a microSD card for ${s.awayMin} min" else "Off"
        },
        Page("wifi", "Wi-Fi", "wifi wi-fi network password hotspot full size photos") { s ->
            val n = s.clipNetworks.size
            (if (n == 0) "No networks saved" else "$n network" + (if (n > 1) "s" else "") + " saved") +
                if (s.wifiPhotos) ", photos over Wi-Fi" else ""
        },
        Page("hardware", "Clip hardware", "speaker battery resistors amplifier soldered") { s ->
            listOfNotNull(if (s.speakerFitted) "Speaker" else null, if (s.batteryFitted) "battery wires" else null)
                .joinToString(" and ").ifEmpty { "No optional parts" }.replaceFirstChar { it.uppercase() }
        },
        Page("controls", "Earbuds, watch and widget", "buds galaxy pinch gestures headphones watch vibrate widget home screen") { s ->
            listOfNotNull(if (s.budsControl) "Earbud gestures" else null, if (s.watchSync) "watch" else null)
                .joinToString(" and ").ifEmpty { "Off" }.replaceFirstChar { it.uppercase() }
        },
    )),
    Group("AI and privacy", listOf(
        Page("ai", "AI and free allowance", "gemini api key google ai studio quota calls limit pace models usage") { s ->
            if (s.apiKey.isBlank()) "No API key yet" else
                (if (s.modelSwitching) "Switches models" else "One model") + (if (s.paceCalls) " · paced until ${s.dayEndHour}:00" else "")
        },
        Page("offline", "Offline AI", "gemini nano offline no internet download model") { s ->
            when (s.offline) { "off" -> "Never"; "always" -> "Always"; else -> "When online fails" }
        },
        Page("privacy", "Privacy", "faces blur places location pause private") { s ->
            val n = com.kotobalens.privacy.PrivacyGuard.places(s).size
            (if (s.blurFaces) "Faces blurred" else "Faces not blurred") + " · " + (if (n == 1) "1 private place" else "$n private places")
        },
    )),
    Group("App", listOf(
        Page("appearance", "Appearance", "theme dark light mode night colours") { s ->
            when (s.theme) { "light" -> "Light"; "system" -> "Same as the phone"; else -> "Dark" }
        },
        Page("system", "Battery and screen", "background battery samsung keep screen on unrestricted") { s ->
            if (s.keepScreenOn) "Screen stays on" else "Runs in the background"
        },
        Page("history", "History and photos", "photos keep days time-lapse timelapse storage delete compress") { s ->
            (if (s.historyDays == 0) "Kept forever" else "Kept ${s.historyDays} days") +
                (if (s.keepAllPhotos) " · every photo" else if (s.savePhotos) " · photos saved" else " · no photos")
        },
        Page("about", "About and updates", "version github repository token update app firmware clip") { _ -> "App updates and where they come from" },
        Page("advanced", "Advanced", "models safety limit reset activity log debug") { _ -> "Model lists, safety limit, activity log" },
        Page("tips", "Tips: a tour of the app", "help tour guide tutorial how explain features new") { _ ->
            val st = Nav.tipsStep.intValue
            if (st == 0) "Every feature explained, step by step" else "Carry on from step ${st + 1}"
        },
    )),
)

private val ALL_PAGES = GROUPS.flatMap { it.pages }

/** Japanese-only settings, hidden in assistant mode. */
private val JAPANESE_PAGES = setOf("language", "anki")
private fun shown(p: Page, s: Settings) = s.mode != "assistant" || p.id !in JAPANESE_PAGES

@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    val ver by s.changes.collectAsState()
    var page by Nav.settingsPage
    ver.hashCode()

    val current = ALL_PAGES.firstOrNull { it.id == page }
    if (current != null) {
        BackHandler { page = "" }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            TextButton(onClick = { page = "" }, icon = KIcons.Back, modifier = Modifier.padding(top = K.s8)) { Text("Settings") }
            Text(current.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = K.s8))
            SettingsPage(current.id, s)
            Spacer(Modifier.height(K.s32))
        }
        return
    }

    var find by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(Nav.settingsScroll)) {
        ScreenHeader("Settings")
        OutlinedTextField(find, { find = it }, singleLine = true, colors = fieldColors(),
            placeholder = { Text("Find a setting") },
            leadingIcon = { Icon(KIcons.Search, null, Modifier.size(18.dp), tint = K.Solid) },
            trailingIcon = { if (find.isNotEmpty()) IconAction(KIcons.Close, "Clear", { find = "" }) },
            modifier = Modifier.fillMaxWidth())
        if (find.isNotBlank()) {
            val q = find.trim()
            val hits = ALL_PAGES.filter { shown(it, s) && (it.title.contains(q, true) || it.words.contains(q, true)) }
            Spacer(Modifier.height(K.s12))
            if (hits.isEmpty()) Hint("Nothing matches \"$q\". Try voice, Wi-Fi or photos.")
            else RowGroup { hits.forEach { p -> PageRow(p, s) { find = ""; page = p.id } } }
        } else for (g in GROUPS) {
            val pages = g.pages.filter { shown(it, s) }
            if (pages.isEmpty()) continue
            if (g.title.isNotEmpty()) Text(g.title, style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
                modifier = Modifier.padding(top = K.s24, bottom = K.s8))
            else Spacer(Modifier.height(K.s24))
            RowGroup { pages.forEach { p -> PageRow(p, s) { page = p.id } } }
        }
        Spacer(Modifier.height(K.s32))
    }
}

/** Rows of one group, in one bordered container; dividers only between rows of the same group. */
@Composable
private fun RowGroup(content: @Composable () -> Unit) {
    Panel(Modifier.padding(0.dp)) { content() }
}

@Composable
private fun PageRow(p: Page, s: Settings, onClick: () -> Unit) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClickLabel = p.title) { onClick() }
        .padding(vertical = K.s8), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.title, style = MaterialTheme.typography.bodyMedium)
            Text(p.summary(s), style = MaterialTheme.typography.bodySmall, color = K.TextMuted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(KIcons.ChevronRight, null, Modifier.size(16.dp), tint = K.Solid)
    }
}

/** A small heading inside a settings screen, for a group of related settings. */
@Composable
private fun Sub(text: String) = Text(text, style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
    modifier = Modifier.padding(top = K.s24, bottom = K.s4))

@Composable
private fun SettingsPage(id: String, s: Settings) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    when (id) {
        "language" -> {
            Choice("Level", listOf("1" to "N5 beginner", "2" to "N4", "3" to "N3"), s.level.toString()) { s.level = it.toInt() }
            SwitchRow("Polite form (です/ます)", "Off: casual speech, like with a friend.", s.polite) { s.polite = it }
            Choice("English meaning", listOf("1" to "English first", "2" to "Japanese first", "0" to "Japanese only"),
                s.englishMode.toString()) { s.englishMode = it.toInt() }
            if (s.englishMode != 0) NumberSetting("Pause between the two languages (ms)", s.englishPauseMs) { s.englishPauseMs = it }
            Hint("The mode (Japanese sentences or full assistant) is on the Home tab, since it's changed often.",
                Modifier.padding(top = K.s16))
        }
        "voice" -> {
            SwitchRow("Gemini voices", "Natural voices with a free daily allowance. When it runs out, or offline, " +
                "the phone's own voice takes over.", s.useGeminiVoice) { s.useGeminiVoice = it }
            if (s.useGeminiVoice) TextSetting("Gemini voice", s.voiceName, "Try Kore, Aoede, Leda, Puck or Charon.") { s.voiceName = it }
            if (s.useGeminiVoice) {
                Choice("Use Gemini's voice for", listOf("played" to "What I play myself", "all" to "Everything"), s.geminiVoiceFor) {
                    s.geminiVoiceFor = it
                }
                Hint("Gemini's voices have only about 10 free requests a day each. \"What I play myself\": ▶ in History " +
                    "and Home's Last hour, repeat slowly and the card editor use it; automatic sentences use the phone's voice, so the " +
                    "free requests last for when you're listening closely. A sentence played once in Gemini's voice " +
                    "is kept, so playing it again is free.")
            }
            Sub("Phone voice")
            Text("Speed: ${"%.2f".format(s.androidRate)}×", style = MaterialTheme.typography.bodyMedium)
            Slider(value = s.androidRate, onValueChange = { s.androidRate = it }, valueRange = 0.5f..1.3f, colors = sliderColors())
            Hint("Tapped words and Anki card audio always use the phone's voice.")
            Sub("Where it plays")
            Choice("", listOf("auto" to "Automatic", "phone" to "Phone or earbuds", "clip" to "Clip speaker"), s.output) { s.output = it }
            Hint("Automatic: your earbuds when connected, otherwise the clip's speaker if fitted, otherwise the phone.")
            if (s.speakerFitted) {
                Text("Clip speaker volume: ${(s.clipVolume * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = K.s16))
                Slider(value = s.clipVolume, onValueChange = { s.clipVolume = it }, valueRange = 0.05f..1f, colors = sliderColors())
            }
        }
        "camera" -> {
            SwitchRow("Automatic", "The clip looks for changes by itself. Off: only when you press its button.", s.autoMode) { s.autoMode = it }
            if (s.autoMode) {
                NumberSetting("Check for changes every (seconds)", s.checkSec, "Done on the clip; uses no free calls.") { s.checkSec = it }
                NumberSetting("Never speak more often than every (seconds)", s.minGapSec) { s.minGapSec = it }
                NumberSetting("Speak at least every (seconds)", s.maxQuietSec, "Even if nothing changed. 0: never.") { s.maxQuietSec = it }
                NumberSetting("Change sensitivity (0 to 255)", s.threshold, "Lower reacts to smaller changes.") { s.threshold = it }
                Sub("When it's put down")
                NumberSetting("Rest after nothing changes for (minutes)", s.restMin,
                    "The clip is probably lying somewhere, not on you: it stops the \"nothing new\" photos. 0: never rest.") { s.restMin = it }
                if (s.restMin > 0) NumberSetting("While resting, look every (minutes)", s.restCheckMin,
                    "When the picture changes (you picked it up) or you press its button, it goes back to normal.") { s.restCheckMin = it }
            }
            com.kotobalens.video.FlipSwitches(s)
            Sub("Photo quality and battery")
            SwitchRow("Sharper photos", "Takes 3 photos and sends the sharpest. Helps while walking; a little more battery.",
                s.burstPhotos) { s.burstPhotos = it }
            SwitchRow("Camera sleeps between checks", "Saves battery; adds about half a second to each look.", s.camSleep) { s.camSleep = it }
        }
        "away" -> {
            SwitchRow("Keep photos while the phone is away", "Needs a microSD card in the clip. Photos are sent when the " +
                "phone is back. Without a card the clip simply waits, as before.", s.sdQueue) { s.sdQueue = it }
            if (s.sdQueue) {
                NumberSetting("Keep going without the phone for (minutes)", s.awayMin, "Then the clip sleeps. 10 to 240.") { s.awayMin = it }
                SwitchRow("Write sentences for those photos", "Silently, into History and the daily recap. At most one " +
                    "per 3 minutes of away time, to save the free allowance.", s.describeAway) { s.describeAway = it }
                Hint("The clip looks for a card when the phone connects and every 3 hours. After putting one in, use " +
                    "Check microSD card now on the Clip tab.", Modifier.padding(top = K.s8))
            }
        }
        "wifi" -> WifiSettings(s)
        "listening" -> ListeningSettings(s)
        "tips" -> TipsTour()
        "appearance" -> {
            Choice("Theme", listOf("dark" to "Dark", "light" to "Light", "system" to "Same as the phone"), s.theme) { s.theme = it }
            Hint("Dark is easiest on the eyes and the battery outdoors and at night. The home screen widget follows " +
                "the phone's own dark mode setting.")
        }
        "hardware" -> {
            Hint("Turn these on only after soldering the part. The clip restarts to use it.")
            SwitchRow("Speaker", "Amplifier and speaker (guide Step 8).", s.speakerFitted) { s.speakerFitted = it }
            SwitchRow("Battery wires", "The two resistors (guide Step 10). Shows the clip's battery level.", s.batteryFitted) { s.batteryFitted = it }
        }
        "ai" -> {
            var quota by remember { mutableStateOf("") }
            LaunchedEffect(Unit) { quota = service()?.gemini?.quotaSummary() ?: "" }
            TextSetting("Gemini API key", s.apiKey, "Free key from aistudio.google.com/apikey. Keep that project " +
                "without billing to stay free. Stored only on this phone.", secret = true) { s.apiKey = it }
            SecretProblem(s, "apiKey")
            Sub("Usage today")
            UsageSection(s)
            if (quota.isNotEmpty()) Hint(quota.lines().filter { it.startsWith("To last") || it.startsWith("Automatic") }
                .joinToString("\n"), Modifier.padding(bottom = K.s8))
            SwitchRow("Switch models when one runs out", "On: the most free calls a day. Off: only the first model, " +
                "so the style stays the same, with fewer calls.", s.modelSwitching) { s.modelSwitching = it }
            SwitchRow("Make the free calls last all day", "Spaces out automatic sentences, keeping 10% spare for " +
                "button presses and questions, which are never held back.", s.paceCalls) { s.paceCalls = it }
            if (s.paceCalls) NumberSetting("Until (hour, 0 to 23)", s.dayEndHour) { s.dayEndHour = it }
            Hint("Google Search and memories are in Settings → Listening. Learning features have their own switch at " +
                "the top of the Learn tab.", Modifier.padding(top = K.s16))
        }
        "offline" -> {
            Hint("Gemini Nano, built into your Galaxy S25+. No internet needed, but Android only allows it while this " +
                "app is open on screen, the sentences are simpler, and the phone's own voice is used.")
            Choice("Use offline AI", listOf("off" to "Never", "fallback" to "When online fails", "always" to "Always"), s.offline) { s.offline = it }
            if (s.offline != "off") SwitchRow("Keep screen on", "Needed for offline AI to run.", s.keepScreenOn) {
                s.keepScreenOn = it; (ctx as? MainActivity)?.applyScreenOn()
            }
            var status by remember { mutableStateOf("") }
            Sub("The offline model")
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                OutlinedButton(onClick = {
                    val svc = service() ?: return@OutlinedButton
                    status = "Checking…"
                    scope.launch { status = "Status: " + svc.offline.status() }
                }, loading = status == "Checking…") { Text("Check") }
                OutlinedButton(onClick = {
                    val svc = service() ?: return@OutlinedButton
                    scope.launch { svc.offline.download { status = it } }
                }) { Text("Download model") }
            }
            if (status.isNotEmpty() && status != "Checking…") Hint(status, Modifier.padding(top = K.s8))
        }
        "controls" -> {
            SwitchRow("Earbud gestures", "Galaxy Buds 3 Pro: pinch once, twice or three times. Works when no music is " +
                "playing; while music plays, the gestures control your music as usual.", s.budsControl) { s.budsControl = it }
            if (s.budsControl) {
                val opts = com.kotobalens.media.BudsControl.ACTIONS
                Choice("Pinch once", opts, s.budsPlayPause) { s.budsPlayPause = it }
                Choice("Pinch twice", opts, s.budsNext) { s.budsNext = it }
                Choice("Pinch three times", opts, s.budsPrevious) { s.budsPrevious = it }
                Hint("Pinch and hold is set in the Galaxy Wearable app, and Samsung doesn't let other apps use it.")
            }
            Sub("Galaxy Watch")
            SwitchRow("Show sentences on the watch", "Needs the Kotoba Lens watch app (see the guide). Its buttons work " +
                "like the clip's.", s.watchSync) { s.watchSync = it }
            if (s.watchSync) SwitchRow("Buzz for each new sentence", "", s.watchVibrate) { s.watchVibrate = it }
            Sub("Home screen widget")
            Hint("Shows the last sentence with Look, Repeat and Pause. To add it, long-press your home screen, tap " +
                "Widgets, then Kotoba Lens.")
        }
        "system" -> {
            SwitchRow("Keep screen on", "Keeps the screen on while the app is open. Needed for offline AI.", s.keepScreenOn) {
                s.keepScreenOn = it; (ctx as? MainActivity)?.applyScreenOn()
            }
            Sub("Running in the background")
            Hint("Samsung phones close background apps to save battery. Allow this app to run unrestricted so the clip " +
                "keeps working with the screen off.")
            OutlinedButton(onClick = {
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + ctx.packageName))) }
            }, modifier = Modifier.padding(top = K.s8)) { Text("Allow background use") }
        }
        "privacy" -> PrivacySettings(s)
        "history" -> {
            NumberSetting("Keep history for (days)", s.historyDays, "0: forever. Flashcards and the journal are kept either way.") { s.historyDays = it }
            SwitchRow("Save photos", "The photo each sentence was about, for History, flashcards and summaries. " +
                "Stored only on this phone.", s.savePhotos) { s.savePhotos = it }
            SwitchRow("Keep every photo", "Every photo the clip sends, not only those it spoke about. For smooth " +
                "time-lapses; uses much more space.", s.keepAllPhotos) { s.keepAllPhotos = it }
            OutlinedButton(onClick = { Nav.historyView.value = "photos"; Nav.tab.value = 1 },
                modifier = Modifier.padding(top = K.s12)) {
                Text("Open Photos and storage")
                Icon(KIcons.ChevronRight, null, Modifier.size(16.dp))
            }
            Hint("Save, delete, compress and make time-lapses.", Modifier.padding(top = K.s4))
        }
        "anki" -> {
            TextSetting("Deck", s.ankiDeck, "New cards go here. \"::\" makes a sub-deck.") { s.ankiDeck = it }
            TextSetting("Note type", s.ankiNoteType, "The note type from your Kaishi 1.5k deck.") { s.ankiNoteType = it }
            Choice("Picture on new cards", listOf("moment" to "The moment", "web" to "From the web", "none" to "None"),
                s.ankiPicture) { s.ankiPicture = it }
            Hint("The moment: the clip's photo from when the sentence was made. From the web: the first match on " +
                "Wikimedia Commons for the meaning (free to reuse; works best for things). Each card can choose " +
                "its own when you open it in Learn → Review and send cards. Card audio always uses the phone's " +
                "own voice, so it uses none of the Gemini allowance.")
        }
        "about" -> AboutPage(s)
        "advanced" -> {
            Hint("Only change these if Google renames its models or you're troubleshooting.")
            TextSetting("Models, best first", s.visionModels) { s.visionModels = it }
            TextSetting("Voice models, best first", s.ttsModels) { s.ttsModels = it }
            TextSetting("Free requests a day per model", s.modelLimits, "As shown for your key in AI Studio, Usage.") { s.modelLimits = it }
            NumberSetting("Safety limit: AI calls a day", s.dailyLimit) { s.dailyLimit = it }
            OutlinedButton(onClick = {
                s.visionModels = Settings.DEFAULT_VISION_MODELS; s.ttsModels = Settings.DEFAULT_TTS_MODELS
                s.modelLimits = Settings.DEFAULT_LIMITS
            }, danger = true, modifier = Modifier.padding(top = K.s8)) { Text("Reset model lists") }
            Sub("Activity log")
            val log by AppState.log.collectAsState()
            val logCtx = LocalContext.current
            Hint("Newest first. Kept on the phone (about 2 MB at most) through restarts and crashes; " +
                "lines starting \"Clip:\" come from the clip. Share it when reporting a problem.")
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(vertical = K.s8)) {
                OutlinedButton(onClick = { scope.launch {
                    // Up to 2 MB of log is copied in the background
                    val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppLog.exportFile(logCtx) } ?: return@launch
                    val uri = androidx.core.content.FileProvider.getUriForFile(logCtx, logCtx.packageName + ".files", f)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "Kotoba Lens log")
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    logCtx.startActivity(android.content.Intent.createChooser(send, "Share the log"))
                } }) { Text("Share log") }
                TextButton(onClick = { AppLog.clear(logCtx) }) { Text("Clear") }
            }
            if (log.isEmpty()) Hint("Nothing logged yet.")
            for (line in log.takeLast(250).reversed()) Text(line, fontSize = 12.sp, lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace, color = if (line.contains("CRASH") || line.contains("Warning") ||
                    line.contains("restarted after")) K.Amber else K.TextMuted)
        }
    }
}

@Composable
private fun AboutPage(s: Settings) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    UpdatesSection()
    Hint("Earlier versions of the clip's firmware are on the Clip tab.", Modifier.padding(top = K.s12))
    Sub("Where updates come from")
    TextSetting("GitHub repository", s.githubRepo, "Like yourname/kotoba-lens") { s.githubRepo = it }
    TextSetting("GitHub token (only for a private repository)", s.githubToken, secret = true) { s.githubToken = it }
    SecretProblem(s, "githubToken")
}

/** Shown under a secret's field when it couldn't be read back or saved securely (the message holds no secret). */
@Composable
internal fun SecretProblem(s: Settings, key: String) {
    val problem = s.secretProblems.collectAsState().value[key] ?: return
    Hint("⚠ $problem", Modifier.padding(bottom = K.s4))
}

@Composable
private fun sliderColors() = SliderDefaults.colors(thumbColor = K.Accent, activeTrackColor = K.Accent,
    inactiveTrackColor = K.ElementBg)


/**
 * Settings → AI: how much of the free allowance each model has used today, with a bar per model, how many
 * calls went out in the last minute, and whether a model is busy for the minute or used up for the day.
 * Refreshes every few seconds while open.
 */
@Composable
private fun UsageSection(s: Settings) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(3000); tick++ } }
    val g = service()?.gemini
    if (g == null) { Hint("Shows once the app's service is running."); return }
    val list = remember(tick) { g.usage() }
    val total = remember(tick) { g.callsToday() }
    Panel(Modifier.padding(bottom = K.s8)) {
        Text("$total AI calls today", style = MaterialTheme.typography.titleSmall)
        UsageBar(total, s.dailyLimit)
        Hint("Your own safety limit: ${s.dailyLimit} a day. The free allowance starts again at ${g.resetsAtLocal()} " +
            "your time (midnight Pacific).", Modifier.padding(top = K.s4))
        for ((voice, title) in listOf(false to "Sentences, questions and Hi ESP", true to "Gemini's voice")) {
            val rows = list.filter { it.voice == voice }
            if (rows.isEmpty()) continue
            Text(title, style = MaterialTheme.typography.labelMedium, color = K.TextMuted, modifier = Modifier.padding(top = K.s12))
            for (u in rows) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = K.s8)) {
                    Text(u.model, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f))
                    val (state, color) = when {
                        u.missing -> "not found" to K.TextMuted
                        u.usedUp -> "used up today" to K.Red
                        u.busyMs > 0 -> "busy, free in ${u.busyMs / 1000 + 1} s" to K.Amber
                        else -> "ready" to K.Green
                    }
                    Text(state, style = MaterialTheme.typography.labelSmall, color = color)
                }
                UsageBar(if (u.usedUp) u.limit else u.used, u.limit)
                Text("${u.used} of about ${u.limit} today · ${u.lastMinute} in the last minute" +
                    (if (!voice && u.noAudio) " · can't take speech" else ""),
                    style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            }
        }
        Hint("Counts are this app's own calls with your key, so they can differ a little from Google's. The " +
            "limits are the numbers under Advanced (\"Free requests a day per model\"); for the exact ones, see " +
            "aistudio.google.com → Usage. Each model also has a per-minute limit; \"busy\" means it was reached.",
            Modifier.padding(top = K.s12))
    }
}

@Composable
private fun UsageBar(used: Int, limit: Int) {
    val f = if (limit <= 0) 0f else (used.toFloat() / limit).coerceIn(0f, 1f)
    val color = when { f >= 0.9f -> K.Red; f >= 0.7f -> K.Amber; else -> K.Green }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(top = K.s4).height(6.dp)
        .clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(K.BorderSubtle)) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(f).height(6.dp).background(color))
    }
}
