package com.kotobalens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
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
private class Page(val id: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val words: String, val summary: (Settings) -> String)

private class Section(val title: String, val pages: List<Page>)

private val GROUPS = listOf(
    Section("", listOf(
        Page("language", "Japanese level", KIcons.Language, "level jlpt n5 n4 n3 polite casual english meaning pause language") { s ->
            listOf("N5", "N4", "N3")[s.level - 1] + ", " + when (s.englishMode) { 1 -> "English first"; 2 -> "Japanese first"; else -> "Japanese only" }
        },
        Page("anki", "Anki", KIcons.Learn, "deck note type flashcards kaishi ankidroid picture") { s -> s.ankiDeck },
        Page("listening", "Asking and wake word", KIcons.Mic, "listening hi esp alexa jarvis computer wake word voice commands talk ask question microphone speech model search google summaries") { s ->
            (if (s.voiceCommands) "\"${s.wakeName}\" on" else "Wake word off") + (if (s.search) ", Google Search" else "")
        },
        Page("calendar", "Reminders and calendar", KIcons.Agenda, "reminders timers alarms calendar events alert notification") { _ -> "Where events go, and alerts" },
        Page("voice", "Voice and sound", KIcons.Sound, "speaking voice speed japanese fast slow speaker volume tts gemini voices play output earbuds") { s ->
            when (s.output) { "phone" -> "Phone or earbuds"; "clip" -> "Clip speaker"; else -> "Automatic output" }
        },
    )),
    Section("Clip", listOf(
        Page("camera", "Camera", KIcons.Look, "automatic photos sensitivity seconds sharper burst look change flip") { s ->
            if (s.autoMode) "Checks every ${s.checkSec} seconds" else "Only when you press the button"
        },
        Page("wifi", "Wi-Fi", KIcons.Wifi, "wifi wi-fi network password hotspot full size photos") { s ->
            val n = s.clipNetworks.size
            if (n == 0) "No networks saved" else if (n == 1) "1 network" else "$n networks"
        },
        Page("away", "Away from the phone", KIcons.Photo, "microsd sd card away queue offline photos") { s ->
            if (s.sdQueue) "Keeps photos for ${s.awayMin} minutes" else "Off"
        },
        Page("hardware", "Fitted parts", KIcons.Clip, "hardware speaker battery resistors amplifier soldered") { s ->
            listOfNotNull(if (s.speakerFitted) "Speaker" else null, if (s.batteryFitted) "Battery wires" else null).joinToString(", ").ifEmpty { "None" }
        },
        Page("controls", "Earbuds, watch and widget", KIcons.Watch, "buds galaxy pinch gestures headphones watch vibrate widget home screen") { s ->
            listOfNotNull(if (s.budsControl) "Earbud gestures" else null, if (s.watchSync) "Watch" else null).joinToString(", ").ifEmpty { "Off" }
        },
    )),
    Section("App", listOf(
        Page("ai", "AI", KIcons.Bolt, "gemini api key google ai studio quota calls limit pace models usage free allowance offline nano internet") { s ->
            if (s.apiKey.isBlank()) "Add your Gemini key" else "Gemini, free plan"
        },
        Page("privacy", "Privacy", KIcons.Lock, "faces blur places location pause private") { s ->
            val n = com.kotobalens.privacy.PrivacyGuard.places(s).size
            (if (s.blurFaces) "Faces blurred" else "Faces not blurred") + (if (n == 0) "" else if (n == 1) ", 1 private place" else ", $n private places")
        },
        Page("history", "History and photos", KIcons.History, "photos keep days time-lapse timelapse storage delete compress video files sd memory card explorer") { s ->
            if (s.historyDays == 0) "Kept forever" else "Kept ${s.historyDays} days"
        },
        Page("appearance", "Appearance", KIcons.Sun, "theme dark light mode night colours screen on") { s ->
            when (s.theme) { "light" -> "Light"; "system" -> "Same as the phone"; else -> "Dark" }
        },
        Page("system", "Battery", KIcons.Phone, "background battery samsung unrestricted") { _ -> "Keep running in the background" },
        Page("about", "Updates", KIcons.Update, "about version github repository token update app firmware clip") { _ -> "App and clip" },
        Page("advanced", "Advanced", KIcons.Settings, "models safety limit reset activity log debug") { _ -> "Models and the activity log" },
        Page("tips", "How it works", KIcons.Question, "help tour guide tutorial tips how explain features new") { _ -> "A short tour" },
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
        if (current.id == "advanced") { AdvancedPage(current, s) { page = "" }; return }
        Column(Modifier.verticalScroll(remember(page) { androidx.compose.foundation.ScrollState(0) })) {
            SubHeader(current.title, "Settings") { page = "" }
            SettingsPage(current.id, s)
            Spacer(Modifier.height(K.s32))
        }
        return
    }

    var find by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(Nav.settingsScroll)) {
        SubHeader("Settings", "the app") { Nav.back() }
        SearchField(find, "Find a setting") { find = it }
        if (find.isNotBlank()) {
            val q = find.trim()
            val hits = ALL_PAGES.filter { shown(it, s) && (it.title.contains(q, true) || it.words.contains(q, true)) }
            if (hits.isEmpty()) EmptyState("No setting called \"$q\"", "Try voice, Wi-Fi or photos.")
            else Group { hits.forEach { p -> PageRow(p, s) { find = ""; page = p.id } } }
        } else for (g in GROUPS) {
            val pages = g.pages.filter { shown(it, s) }
            if (pages.isNotEmpty()) Group(g.title) { pages.forEach { p -> PageRow(p, s) { page = p.id } } }
        }
        Spacer(Modifier.height(K.s32))
    }
}

@Composable
private fun PageRow(p: Page, s: Settings, onClick: () -> Unit) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    ListRow(p.title, sub = p.summary(s), icon = p.icon, onClick = onClick)
}

@Composable
private fun SliderRow(label: String, shown: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) = GroupItem {
    Row { Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)); Text(shown, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted) }
    Slider(value = value, onValueChange = onChange, valueRange = range, colors = sliderColors())
}

@Composable
private fun SettingsPage(id: String, s: Settings) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    when (id) {
        "language" -> {
            Group {
                Choice("Level", listOf("1" to "N5", "2" to "N4", "3" to "N3"), s.level.toString()) { s.level = it.toInt() }
                SwitchRow("Polite form", "です and ます. Off: casual, like with a friend", s.polite) { s.polite = it }
            }
            Group("English") {
                Choice("What you hear", listOf("1" to "English first", "2" to "Japanese first", "0" to "Japanese only"), s.englishMode.toString()) { s.englishMode = it.toInt() }
                if (s.englishMode != 0) NumberRow("Pause between them", s.englishPauseMs, "ms", "1000 ms is one second.", 0..10_000) { s.englishPauseMs = it }
            }
        }
        "voice" -> {
            Group("Where it plays", footer = "Automatic: your earbuds if they're connected, then the clip's speaker, then the phone.") {
                Choice("", listOf("auto" to "Automatic", "phone" to "Phone", "clip" to "Clip"), s.output) { s.output = it }
                if (s.speakerFitted) SliderRow("Clip volume", "${(s.clipVolume * 100).toInt()}%", s.clipVolume, 0.05f..1f) { s.clipVolume = it }
            }
            Group("Speed", footer = "1.00× is the phone voice's normal speed. Japanese applies to both voices; English to the phone's voice.") {
                SliderRow("Japanese", "${"%.2f".format(s.japaneseRate)}×", s.japaneseRate, 0.4f..1.5f) { s.japaneseRate = it }
                ListRow("Hear it", "今日はいい天気ですね", icon = KIcons.Sound, chevron = false) {
                    service()?.let { it.speech.sayWord(it.scope, "speed", "今日はいい天気ですね。") }
                }
                SliderRow("English", "${"%.2f".format(s.androidRate)}×", s.androidRate, 0.5f..1.3f) {
                    if (!s.hasJapaneseRate) s.japaneseRate = s.androidRate       // (moving English must not move Japanese)
                    s.androidRate = it
                }
            }
            Group("Voice", footer = "Gemini's voice has about 10 free uses a day. The rest use the phone's voice, and so do timers, reminders and confirmations.") {
                SwitchRow("Gemini's voice", "More natural", s.useGeminiVoice) { s.useGeminiVoice = it }
                if (s.useGeminiVoice) {
                    Choice("Use it for", listOf("played" to "What I play", "all" to "Everything"), s.geminiVoiceFor) { s.geminiVoiceFor = it }
                    ValueRow("Gemini voice", s.voiceName, hint = "Try Kore, Aoede, Leda, Puck or Charon.") { s.voiceName = it }
                }
            }
        }
        "calendar" -> CalendarSettings(s)
        "camera" -> {
            Group {
                SwitchRow("Automatic", "Looks for changes by itself. Off: only when you press the button", s.autoMode) { s.autoMode = it }
                if (s.autoMode) {
                    NumberRow("Check for changes every", s.checkSec, "s", "Done on the clip. Uses no AI calls.", Settings.ClipLimits.checkSec) { s.checkSec = it }
                    NumberRow("Speak at most every", s.minGapSec, "s", range = Settings.ClipLimits.minGapSec) { s.minGapSec = it }
                    NumberRow("Speak at least every", s.maxQuietSec, "s", "Even if nothing changed. 0: never.", Settings.ClipLimits.maxQuietSec) { s.maxQuietSec = it }
                    NumberRow("Change needed", s.threshold, "of 255", "Lower reacts to smaller changes. 14 is normal.", Settings.ClipLimits.threshold) { s.threshold = it }
                }
            }
            if (s.autoMode) Group("When you put it down") {
                NumberRow("Rest after no change for", s.restMin, "min", "0: never rest.", Settings.ClipLimits.restMin) { s.restMin = it }
                if (s.restMin > 0) NumberRow("While resting, look every", s.restCheckMin, "min", range = Settings.ClipLimits.restCheckMin) { s.restCheckMin = it }
            }
            Group("Picture") {
                SwitchRow("Sharper photos", "Takes 3 and keeps the sharpest. Uses a little more battery", s.burstPhotos) { s.burstPhotos = it }
                SwitchRow("Sleep between checks", "Saves battery. Each look takes half a second longer", s.camSleep) { s.camSleep = it }
                com.kotobalens.video.FlipSwitches(s)
            }
        }
        "away" -> Group(footer = "Needs a microSD card in the clip. Photos are sent when the phone is back.") {
            SwitchRow("Keep photos while the phone is away", "", s.sdQueue) { s.sdQueue = it }
            if (s.sdQueue) {
                NumberRow("Keep going for", s.awayMin, "min", "Then the clip sleeps. Never sooner than 10.", Settings.ClipLimits.awayMin) { s.awayMin = it }
                SwitchRow("Write sentences for them", "Quietly, into History", s.describeAway) { s.describeAway = it }
            }
        }
        "wifi" -> WifiSettings(s)
        "listening" -> ListeningSettings(s)
        "tips" -> TipsTour()
        "appearance" -> {
            Group("Theme") { Choice("", listOf("dark" to "Dark", "light" to "Light", "system" to "As phone"), s.theme) { s.theme = it } }
            Group { SwitchRow("Keep the screen on", "While the app is open", s.keepScreenOn) { s.keepScreenOn = it; (ctx as? MainActivity)?.applyScreenOn() } }
        }
        "hardware" -> Group(footer = "Turn these on only after soldering the part. The clip restarts to use it.") {
            SwitchRow("Speaker", "Amplifier and speaker, step 8 of the guide", s.speakerFitted) { s.speakerFitted = it }
            SwitchRow("Battery wires", "Two resistors, step 10. Shows the battery level", s.batteryFitted) { s.batteryFitted = it }
        }
        "ai" -> {
            Group("Gemini", footer = "Free, from aistudio.google.com/apikey. Stored encrypted on this phone.") {
                ValueRow("API key", s.apiKey, hint = "Keep the project without billing to stay free.", secret = true) { s.apiKey = it }
            }
            SecretProblem(s, "apiKey")
            Title("Used today")
            UsageSection(s)
            Group {
                SwitchRow("Make the free calls last", "Spaces out automatic sentences. Your own questions always go through", s.paceCalls) { s.paceCalls = it }
                if (s.paceCalls) ValueRow("Until", "${s.dayEndHour}", "%02d:00".format(s.dayEndHour), "The hour, 0 to 23.", number = true,
                    check = { it.toIntOrNull()?.let { h -> h in 0..23 } == true }) { t -> t.toIntOrNull()?.let { s.dayEndHour = it } }
                SwitchRow("Switch models when one runs out", "More free calls a day", s.modelSwitching) { s.modelSwitching = it }
            }
            OfflineSection(s)
        }
        "controls" -> {
            Group("Earbuds", footer = if (s.budsControl) "Works while no music is playing." else "") {
                SwitchRow("Earbud gestures", "Pinch your Galaxy Buds to control it", s.budsControl) { s.budsControl = it }
                if (s.budsControl) {
                    val opts = com.kotobalens.media.BudsControl.ACTIONS
                    Choice("Pinch once", opts, s.budsPlayPause) { s.budsPlayPause = it }
                    Choice("Pinch twice", opts, s.budsNext) { s.budsNext = it }
                    Choice("Pinch three times", opts, s.budsPrevious) { s.budsPrevious = it }
                }
            }
            Group("Galaxy Watch") {
                SwitchRow("Show sentences on the watch", "Needs the Kotoba Lens watch app", s.watchSync) { s.watchSync = it }
                if (s.watchSync) SwitchRow("Buzz for each one", "", s.watchVibrate) { s.watchVibrate = it }
            }
            Group("Widget", footer = "Hold an empty spot on your home screen, tap Widgets, then Kotoba Lens.") { ListRow("Home screen widget", sub = "The last sentence, with Look, Repeat and Pause") }
        }
        "system" -> Group(footer = "Samsung closes background apps to save battery. This keeps the clip and your reminders working with the screen off.") {
            ListRow("Allow background use") {
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))) }
            }
        }
        "privacy" -> PrivacySettings(s)
        "history" -> Group(footer = "Flashcards, the journal and where things are stay until you delete them.") {
            NumberRow("Keep history for", s.historyDays, "days", "0: forever.", 0..36_500) { s.historyDays = it }
            SwitchRow("Save photos", "The photo each sentence was about", s.savePhotos) { s.savePhotos = it }
            SwitchRow("Keep every photo", "For time-lapses. Uses much more space", s.keepAllPhotos) { s.keepAllPhotos = it }
            ListRow("Photos and storage") { Nav.go(Nav.HISTORY, history = "photos") }
            ListRow("Files on the clip", sub = "Videos and photos on its memory card") { Nav.go(Nav.HISTORY, history = "files") }
        }
        "anki" -> Group(footer = "Each card can use a different picture: open it in Learn, Flashcards.") {
            ValueRow("Deck", s.ankiDeck, hint = "\"::\" makes a sub-deck.") { s.ankiDeck = it }
            ValueRow("Note type", s.ankiNoteType, hint = "From your Kaishi 1.5k deck.") { s.ankiNoteType = it }
            Choice("Picture", listOf("moment" to "The moment", "web" to "From the web", "none" to "None"), s.ankiPicture) { s.ankiPicture = it }
        }
        "about" -> AboutPage(s)
        "advanced" -> {
            var resetAi by remember { mutableStateOf(false) }
            Group("AI models", footer = "Only change these if Google renames its models.") {
                ValueRow("Models, best first", s.visionModels, shown = "${s.visionModelList().size}") { s.visionModels = it }
                ValueRow("Voice models, best first", s.ttsModels, shown = "${s.ttsModelList().size}") { s.ttsModels = it }
                ValueRow("Free requests a day", s.modelLimits, shown = "Per model", hint = "As shown for your key in AI Studio.") { s.modelLimits = it }
                NumberRow("Most AI calls a day", s.dailyLimit, range = 1..100_000) { s.dailyLimit = it }
                ListRow("Reset these", danger = true, chevron = false) { resetAi = true }
            }
            if (resetAi) androidx.compose.material3.AlertDialog(onDismissRequest = { resetAi = false }, shape = K.floating, containerColor = K.Panel,
                title = { Text("Reset these?", style = MaterialTheme.typography.titleLarge) },
                text = { Text("Both lists of models, the free requests a day and the most calls a day go back to how they came with the app.") },
                confirmButton = { OutlinedButton(onClick = {
                    resetAi = false
                    s.visionModels = Settings.DEFAULT_VISION_MODELS; s.ttsModels = Settings.DEFAULT_TTS_MODELS
                    s.modelLimits = Settings.DEFAULT_LIMITS; s.dailyLimit = Settings.DEFAULT_DAILY_LIMIT
                }, danger = true) { Text("Reset") } },
                dismissButton = { TextButton(onClick = { resetAi = false }) { Text("Cancel") } })
        }
    }
}

/** Where new events go, their alert, and whether Android lets reminders be on time. */
@Composable
private fun CalendarSettings(s: Settings) {
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(com.kotobalens.assist.CalendarBook.allowed(ctx)) }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { allowed = com.kotobalens.assist.CalendarBook.allowed(ctx) }
    Group("Calendar", footer = "Read and written on this phone. Your calendar is never sent to the AI.") {
        if (!allowed) ListRow("Allow calendar") { ask.launch(com.kotobalens.assist.CalendarBook.PERMISSIONS) }
        else {
            val book = remember { com.kotobalens.assist.CalendarBook(ctx) }
            val cals by androidx.compose.runtime.produceState(emptyList<com.kotobalens.assist.CalendarBook.Cal>()) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { book.calendars().filter { it.writable } }.getOrDefault(emptyList()) }
            }
            if (cals.isEmpty()) ListRow("New events go to", value = "No calendar found")
            else Choice("New events go to", listOf("0" to "Main calendar") + cals.map { "${it.id}" to it.name + (if (it.account.isNotEmpty() && it.account != it.name) " (${it.account})" else "") },
                s.calendarId.toString()) { s.calendarId = it.toLong() }
            Choice("Alert before an event", listOf("-1" to "None", "0" to "At the start", "10" to "10 minutes", "30" to "30 minutes", "60" to "1 hour", "1440" to "1 day"),
                s.calendarAlert.toString()) { s.calendarAlert = it.toInt() }
        }
    }
    var exact by remember { mutableStateOf(com.kotobalens.assist.Reminders.exactAllowed(ctx)) }
    var notes by remember { mutableStateOf(!com.kotobalens.assist.Alerts.notificationsOff(ctx)) }
    OnResume {          // (they may have been changed in Android's settings meanwhile)
        allowed = com.kotobalens.assist.CalendarBook.allowed(ctx)
        exact = com.kotobalens.assist.Reminders.exactAllowed(ctx)
        notes = !com.kotobalens.assist.Alerts.notificationsOff(ctx)
    }
    Group("Timers and reminders", footer = "Said out loud, up to 4 times until you answer. Press the clip twice, or say \"${s.wakeName}, done\". After the phone restarts, unlock it once so reminders can go off.") {
        ListRow("On time", value = if (exact) "Yes" else "Not allowed", sub = if (exact) "" else "Tap to allow exact alarms", chevron = false, onClick = if (exact) null else ({
            if (android.os.Build.VERSION.SDK_INT >= 31) runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + ctx.packageName))) }
        }))
        ListRow("Notifications", value = if (notes) "On" else "Off", chevron = false, onClick = if (notes) null else ({
            runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)) }
        }))
    }
}

@Composable
private fun OfflineSection(s: Settings) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    Group("Without internet", footer = "Gemini Nano, built into newer Galaxy phones. Android allows it only while this app is on screen.") {
        Choice("Use the phone's own AI", listOf("off" to "Never", "fallback" to "If offline", "always" to "Always"), s.offline) { s.offline = it }
        if (s.offline != "off") {
            ListRow("Check the model", sub = status, chevron = false) {
                val svc = service() ?: run { status = "Connect on Home first"; return@ListRow }
                status = "Checking…"
                scope.launch { status = when (svc.offline.status()) { "ready" -> "Ready"; "download" -> "Not downloaded yet"; "downloading" -> "Downloading"; else -> "Not available on this phone" } }
            }
            ListRow("Download the model", chevron = false) {
                val svc = service() ?: run { status = "Connect on Home first"; return@ListRow }
                scope.launch { svc.offline.download { status = it } }
            }
        }
    }
}

/** Advanced, with the activity log under it: a list that only draws the lines in view. */
@Composable
private fun AdvancedPage(p: Page, s: Settings, onBack: () -> Unit) {
    val log by AppState.log.collectAsState()
    val lines = remember(log) { log.takeLast(250).reversed() }
    LazyColumn(Modifier.fillMaxSize()) {
        item { SubHeader(p.title, "Settings", onBack = onBack); SettingsPage(p.id, s); LogHeader(lines.isEmpty()) }
        items(lines.size) { i ->
            val last = i == lines.lastIndex; val line = lines[i]
            val r = androidx.compose.foundation.shape.RoundedCornerShape(0.dp, 0.dp, if (last) 20.dp else 0.dp, if (last) 20.dp else 0.dp)
            Text(line, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().clip(r).background(K.Panel).padding(horizontal = K.s16).padding(top = 1.dp, bottom = if (last) K.s16 else 1.dp),
                color = if (line.contains("CRASH") || line.contains("Warning") || line.contains("restarted after")) K.Amber else K.TextMuted)
        }
        item { Spacer(Modifier.height(K.s32)) }
    }
}

@Composable
private fun LogHeader(empty: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { Title("Activity log") }
        TextButton(onClick = { AppLog.clear(ctx) }) { Text("Clear") }
        TextButton(onClick = { scope.launch {
            // Up to 2 MB of log is copied in the background
            val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppLog.exportFile(ctx) } ?: return@launch
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Kotoba Lens log").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share the log"))
        } }) { Text("Share") }
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp, 20.dp, if (empty) 20.dp else 0.dp, if (empty) 20.dp else 0.dp))
        .background(K.Panel).padding(start = K.s16, end = K.s16, top = K.s16, bottom = if (empty) K.s16 else K.s8)) {
        Hint(if (empty) "Nothing logged yet." else "Sharing leaves out what you said, memories, reminders and network names.")
    }
}

@Composable
private fun AboutPage(s: Settings) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    UpdatesSection()
    Group("Where updates come from") {
        ValueRow("GitHub repository", s.githubRepo, hint = "Like yourname/kotoba-lens") { s.githubRepo = it }
        ValueRow("GitHub token", s.githubToken, hint = "Only for a private repository.", secret = true) { s.githubToken = it }
        ListRow("Earlier clip firmware") { Nav.go(Nav.CLIP) }
    }
    SecretProblem(s, "githubToken")
}

/** Shown under a secret's field when it couldn't be read back or saved securely (the message holds no secret). */
@Composable
internal fun SecretProblem(s: Settings, key: String) {
    val problem = s.secretProblems.collectAsState().value[key] ?: return
    Text(problem, style = MaterialTheme.typography.bodySmall, color = K.Amber, modifier = Modifier.padding(start = K.s16, end = K.s16, top = K.s8, bottom = K.s8))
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
    if (g == null) { Panel { Hint("Shown while the app is connected.") }; return }
    val list = remember(tick) { g.usage() }
    val total = remember(tick) { g.callsToday() }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$total", style = MaterialTheme.typography.displaySmall)
            Text("AI calls", style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.weight(1f).padding(start = K.s8))
            Text("Starts again at ${g.resetsAtLocal()}", style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
        }
        for (u in list) {
            val (state, color) = when {
                u.missing -> "Not found" to K.TextMuted
                u.usedUp -> "Used up" to K.Red
                u.busyMs > 0 -> "Busy for ${u.busyMs / 1000 + 1} s" to K.Amber
                else -> "${u.used} of ${u.limit}" to K.TextMuted
            }
            Row(modifier = Modifier.fillMaxWidth().padding(top = K.s16)) {
                Text(u.model + (if (u.voice) " (voice)" else ""), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(state, style = MaterialTheme.typography.bodySmall, color = color)
            }
            UsageBar(if (u.usedUp) u.limit else u.used, u.limit)
        }
    }
}

@Composable
private fun UsageBar(used: Int, limit: Int) {
    val f = if (limit <= 0) 0f else (used.toFloat() / limit).coerceIn(0f, 1f)
    val color = when { f >= 0.9f -> K.Red; f >= 0.7f -> K.Amber; else -> K.AccentText }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp)
        .clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(K.ElementBg)) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(f).height(6.dp).background(color))
    }
}
