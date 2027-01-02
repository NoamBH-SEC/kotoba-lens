package com.kotobalens

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.kotobalens.assist.Reminder
import com.kotobalens.assist.Reminders
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import com.kotobalens.ui.K
import com.kotobalens.ui.KotobaTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Opens every screen with sample data and saves a picture of it in build/screens. Fails if a screen crashes; the
 * pictures are for looking at (the Checks workflow keeps them).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val out = File("build/screens").apply { mkdirs() }

    private fun at(h: Int, m: Int, days: Long = 0) = LocalDateTime.now().plusDays(days).withHour(h).withMinute(m).withSecond(0).withNano(0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** A stand-in for a photo from the clip. */
    private fun photo(top: Int, bottom: Int): ByteArray {
        val b = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        c.drawPaint(android.graphics.Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, 200f, 480f, top, bottom, android.graphics.Shader.TileMode.CLAMP) })
        c.drawCircle(420f, 300f, 110f, android.graphics.Paint().apply { color = 0x66FFFFFF; isAntiAlias = true })
        return java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    @Before fun sample() {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val s = Settings.get(ctx)
        s.extras = true; s.summaries = true; s.voiceCommands = true; s.batteryFitted = true; s.mode = "narrate"; s.theme = "dark"
        s.githubRepo = "NoamBH-SEC/kotoba-lens"
        val store = Store(ctx)
        val now = System.currentTimeMillis()
        val words = "[{\"w\":\"コーヒー\",\"r\":\"\",\"m\":\"coffee\",\"d\":\"コーヒー\"},{\"w\":\"入れています\",\"r\":\"いれています\",\"m\":\"to make (a drink)\",\"d\":\"入れる\",\"dr\":\"いれる\"}]"
        if (store.recent(1).isEmpty()) {
            store.add(Entry(now - 3_000_000, "narrate", "空が青くて、いい天気です。", "そらがあおくて、いいてんきです。", "The sky is blue and the weather is nice.", photo = store.savePhoto(photo(0xFF5B9BD5.toInt(), 0xFFCFE3F2.toInt()), now - 3_000_000)))
            store.add(Entry(now - 2_000_000, "voice", "", "", "That's a kettle. It switches itself off when the water boils.", heard = "What is this?"))
            store.add(Entry(now - 1_000_000, "narrate", "机の上に本があります。", "つくえのうえにほんがあります。", "There is a book on the desk.", photo = store.savePhoto(photo(0xFF7A5C46.toInt(), 0xFFD9C2A7.toInt()), now - 1_000_000)))
            store.addThing("your keys", "on the kitchen shelf, next to the blue jar", "", photo(0xFF445566.toInt(), 0xFF99AABB.toInt()))
            store.addMemory("Dana's birthday is on 14 March")
        }
        val e = Entry(now - 60_000, "narrate", "コーヒーを入れています。", "コーヒーをいれています。", "You're making coffee.", photo = store.savePhoto(photo(0xFF3B2A20.toInt(), 0xFFB98B62.toInt()), now - 60_000), words = words)
        AppState.last.value = e
        AppState.running.value = true; AppState.conn.value = AppState.Conn.READY; AppState.capturing.value = true; AppState.paused.value = false
        AppState.battery.value = 82; AppState.clipFirmware.value = "2.0.141"; AppState.clipHasMic.value = true; AppState.clipSdCard.value = true
        AppState.talkClear(); AppState.pending.value = null; AppState.clipVideo.value = "off"
        latestRelease.value = null; AppState.updating.value = ""; AppState.update.value = ""; AppState.clipTrial.value = ""; AppState.clipWentBack.value = false
        Reminders.load(ctx)
        Reminders.list.value = listOf(Reminder(1, true, "pasta", now + 460_000, seconds = 480),
            Reminder(2, false, "call Dana", at(23, 30), LocalDateTime.now().withHour(23).withMinute(30).withSecond(0).withNano(0).toString()),
            Reminder(3, false, "take vitamins", at(8, 0, 1), LocalDateTime.now().plusDays(1).withHour(8).withMinute(0).withSecond(0).withNano(0).toString(), "daily"),
            Reminder(4, false, "buy milk", now - 7_200_000, done = now - 7_200_000))
    }

    private fun shoot(name: String, theme: String = "dark", wait: Long = 1500, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false   // (screens with a ticking clock never go idle on their own)
        rule.setContent { KotobaTheme(theme) {
            Scaffold(containerColor = K.AppBg, bottomBar = { TabBar(Nav.tab.value, false) {} }) { pad ->
                Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) { content() }
            }
        } }
        // Photos and lists are read in the background: give them a moment
        val end = System.currentTimeMillis() + wait
        while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeBy(100); rule.waitForIdle(); Thread.sleep(40) }
        val b = rule.runOnUiThread {
            val v = rule.activity.window.decorView
            Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
        }
        File(out, "$name.webp").outputStream().use { @Suppress("DEPRECATION") b.compress(Bitmap.CompressFormat.WEBP, 70, it) }
        assertTrue(File(out, "$name.webp").length() > 1000)
    }

    private fun tab(t: Int) { Nav.go(t); Nav.settingsPage.value = "" }

    @Test fun home() { tab(Nav.HOME); shoot("home") { HomeScreen() } }
    @Test @Config(qualifiers = "w400dp-h2000dp-xhdpi") fun homeAll() { tab(Nav.HOME); shoot("home_all") { HomeScreen() } }
    /** The clip's card explorer, with a stand-in for the clip that gives [answer] to every list. */
    private fun card(name: String, answer: String?, frame: ByteArray? = null) {
        tab(Nav.HISTORY)
        val srv = java.net.ServerSocket(0)
        val t = Thread { runCatching { while (true) srv.accept().use { so ->
            val req = so.getInputStream().bufferedReader().readLine() ?: ""
            val body = if ("/api/dir" in req) answer?.toByteArray() else if ("/api/file" in req) frame else null
            val head = if (body == null) "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n" else "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n"
            so.getOutputStream().apply { write(head.toByteArray()); body?.let { write(it) }; flush() }
        } } }.apply { isDaemon = true; start() }
        com.kotobalens.video.ClipVideos.port = srv.localPort
        Settings.get(ctx).clipWifi = true
        AppState.clipWifi.value = "ready"; AppState.clipIp.value = "127.0.0.1"; AppState.clipPageKey.value = "k"
        after = { srv.close(); t.interrupt() }
        shoot(name, wait = 3000) { com.kotobalens.video.ClipCardScreen("Storage") {} }
    }
    /** Ends the stand-in only after the test has looked at the screen: it changes when the clip goes away. */
    private var after = {}
    @org.junit.After fun clipAway() {
        after()
        com.kotobalens.video.ClipVideos.port = 81
        AppState.clipWifi.value = "off"; AppState.clipIp.value = ""; AppState.clipPageKey.value = ""
    }
    /** Waits a little for it, and says what is on the screen if it doesn't come. */
    private fun says(text: String) {
        val end = System.currentTimeMillis() + 6000
        while (true) {
            if (rule.onAllNodes(androidx.compose.ui.test.hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()) return
            if (System.currentTimeMillis() > end) break
            rule.mainClock.advanceTimeBy(100); rule.waitForIdle(); Thread.sleep(50)
        }
        val all = rule.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes()
            .flatMap { n -> n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } }
        throw AssertionError("\"$text\" isn't shown, but: $all")
    }

    @Test fun cardFiles() {
        val avi = File.createTempFile("kotoba", ".avi")
        com.kotobalens.video.AviWriter(avi, 640, 480).use { w -> val p = photo(0xFF5B9BD5.toInt(), 0xFFCFE3F2.toInt()); repeat(3) { w.addFrame(p, p.size, it * 30_000L) } }
        card("card_files", """{"card":true,"rec":false,"free":20480,"more":false,"files":[{"n":"old","d":1},
            {"n":"V_1766500000.avi","b":84000000,"t":1766500040,"s":42.0,"f":34.8,"w":960,"h":540,"busy":false},
            {"n":"V_1766510000.avi","b":9000000,"t":1766510040,"s":0.0,"f":0.0,"w":960,"h":540,"busy":true},
            {"n":"notes.txt","b":120,"t":315532800}]}""", avi.readBytes())
        says("notes.txt"); says("0:42"); says("Recording now"); says("20.0 GB free"); says("Delete from the clip after downloading")
    }
    /** Three in the queue: one coming over, one waiting, one that failed. */
    @Test fun cardQueue() {
        val jobs = com.kotobalens.video.VideoJobs
        fun v(n: Int) = com.kotobalens.video.ClipVideos.Item("V_17665${n}0000.avi", 84_000_000, 42.0, 34.8, 960, 540, false)
        jobs.add(ctx, com.kotobalens.video.VideoJobs.Job.Download(v(0)), com.kotobalens.video.VideoJobs.Job.Download(v(1)), com.kotobalens.video.VideoJobs.Job.FromClip(v(2), 0))
        jobs.failed(jobs.take(true)!!, "The clip isn't on Wi-Fi")
        jobs.show(jobs.take(true)!!, "38 of 84 MB, 2.1 MB/s, 22 s left", 0.225f)
        try {
            card("card_queue", """{"card":true,"rec":false,"free":20480,"files":[${(0..3).joinToString { """{"n":"V_17665${it}0000.avi","b":84000000,"s":42.0,"f":34.8,"w":960,"h":540}""" }}]}""")
            says("Downloading: 1 of 2"); says("22 s left"); says("Downloading 45%"); says("In the queue"); says("Try again"); says("Stop all")
        } finally { jobs.cancelAll(); jobs.rows.value.toList().forEach { r -> jobs.cancel(r.id) }; jobs.rows.value = emptyList(); jobs.lastMessage.value = "" }
    }
    @Test fun cardMissing() { card("card_missing", """{"card":false,"files":[]}"""); says("No memory card in the clip") }
    @Test fun cardFolderGone() { card("card_gone", """{"card":true,"gone":true,"files":[]}"""); says("This folder isn't there") }
    @Test fun cardEmpty() { card("card_empty", """{"card":true,"rec":false,"free":100,"files":[]}"""); says("No videos yet") }
    @Test fun cardGarbage() { card("card_garbage", "<html>not a list"); says("Couldn't load the files") }
    @Test fun cardOldClip() { card("card_old", null); says("Couldn't load the files") }     // (this stand-in has no video list either)
    @Test fun cardNoWifi() { tab(Nav.HISTORY); Settings.get(ctx).clipWifi = true; AppState.clipWifi.value = "off"; shoot("card_no_wifi") { com.kotobalens.video.ClipCardScreen("Storage") {} }; says("Waiting for the clip's Wi-Fi") }
    @Test fun cardNotConnected() { tab(Nav.HISTORY); AppState.conn.value = AppState.Conn.OFF; shoot("card_not_connected") { com.kotobalens.video.ClipCardScreen("Storage") {} }; says("The clip isn't connected") }
    @Test fun homeLight() { tab(Nav.HOME); shoot("home_light", "light") { HomeScreen() } }
    @Test @Config(qualifiers = "w400dp-h1700dp-xhdpi") fun homeAsking() {
        tab(Nav.HOME)
        AppState.talkAdd("Set a timer for 8 minutes for pasta", "8 minute pasta timer set. It ends at 2:13 PM.")
        AppState.talkAdd("Add dentist on Thursday at 3", "Add Dentist, on Thursday at 3 PM, for 1 hour? Say yes or no.")
        AppState.pending.value = com.kotobalens.features.Assistant.Pending.AddEvent("Add Dentist?", com.kotobalens.assist.Spoken.Event("Dentist", LocalDateTime.now(), LocalDateTime.now().plusHours(1)))
        shoot("home_asking") { HomeScreen() }
    }
    private fun shown(text: String) = rule.onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes()
    private fun frames() = repeat(5) { rule.mainClock.advanceTimeBy(100); rule.waitForIdle() }
    /** The newest action is at the top, and its buttons are right under it. */
    @Test @Config(qualifiers = "w400dp-h1700dp-xhdpi") fun homeNewestFirst() {
        tab(Nav.HOME)
        AppState.talkAdd("Start recording video.", "Started recording video")
        AppState.talkAdd("Stop recording video.", "Stopped recording video")
        AppState.talkAdd("Add dentist on Thursday", "Add Dentist? Say yes or no.")
        AppState.pending.value = com.kotobalens.features.Assistant.Pending.AddEvent("Add Dentist?", com.kotobalens.assist.Spoken.Event("Dentist", LocalDateTime.now(), LocalDateTime.now().plusHours(1)))
        shoot("home_newest_first") { HomeScreen() }
        val tops = listOf("Add Dentist? Say yes or no.", "Add it", "Stopped recording video", "Started recording video").map { shown(it).single().positionInRoot.y }
        assertTrue("$tops", tops == tops.sorted() && tops.toSet().size == 4)
    }
    /** "Stop recording" is there exactly while the clip says it is recording. */
    @Test fun homeRecording() {
        tab(Nav.HOME)
        AppState.clipVideo.value = "rec"
        shoot("home_recording") { HomeScreen() }
        says("Stop recording")
        for ((video, there) in listOf("off" to false, "rec+live" to true, "live" to false, "rec" to true)) {
            rule.runOnUiThread { AppState.clipVideo.value = video }; frames()
            assertTrue(video, shown("Stop recording").isNotEmpty() == there)
        }
        rule.runOnUiThread { AppState.conn.value = AppState.Conn.SCANNING }; frames()       // out of range: it couldn't be stopped from here
        assertTrue(shown("Stop recording").isEmpty())
    }
    /** The update card: the clip's update, while it's going on, while the clip settles, and gone after that. */
    @Test fun homeUpdate() {
        tab(Nav.HOME)
        val mine = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"
        AppState.clipFirmware.value = "0.0.1"
        latestRelease.value = com.kotobalens.ota.Updater.Release("v$mine", mine, emptyList())
        shoot("home_update") { HomeScreen() }
        says("Clip update $mine"); assertTrue(shown("Update").isNotEmpty())
        rule.runOnUiThread { AppState.updating.value = "clip"; AppState.update.value = "Sending to clip: 45% (20s)" }; frames()
        says("Updating the clip"); says("45%"); assertTrue(shown("Update").isEmpty())
        rule.runOnUiThread { AppState.updating.value = ""; AppState.trialStarts(mine); AppState.trialRuns("0.0.1"); AppState.clipFirmware.value = mine; AppState.trialRuns(mine) }; frames()
        says("leave the clip on")
        rule.runOnUiThread { AppState.trialLog("  5s ago: New firmware confirmed") }; frames()
        assertTrue(shown("Update").isEmpty() && shown("Clip update $mine").isEmpty() && AppState.clipTrial.value.isEmpty())
        rule.runOnUiThread { AppState.trialStarts(mine); AppState.trialRuns(mine); AppState.trialRuns("0.0.1"); AppState.clipFirmware.value = "0.0.1" }; frames()
        says("It went back to 0.0.1")
        rule.runOnUiThread { latestRelease.value = com.kotobalens.ota.Updater.Release("v99.0.1", "99.0.1", emptyList()) }; frames()
        says("App update 99.0.1"); assertTrue(shown("Clip update 99.0.1").isEmpty())
        AppState.clipWentBack.value = false; latestRelease.value = null
    }
    @Test fun aClipUpdateWaitsForWhatTheClipIsDoing() {
        assertTrue(clipUpdateWaits("rec", false) == "After the recording" && clipUpdateWaits("rec+live", true) == "After the recording")
        assertTrue(clipUpdateWaits("off", true) == "After the download" && clipUpdateWaits("off", false) == "" && clipUpdateWaits("live", false) == "")
    }
    @Test fun theUpdateCardIsOnlyThereWhenItIsNeeded() {
        assertTrue(updateStep(null, "2.0.1", "2.0.1", true, "", "") == "")
        assertTrue(updateStep("2.0.9", "2.0.9", "2.0.9", true, "", "") == "")
        assertTrue(updateStep("2.0.10", "2.0.9", "2.0.9", true, "", "") == "app")
        assertTrue(updateStep("2.0.10", "2.0.10", "2.0.9", true, "", "") == "clip")
        assertTrue(updateStep("2.0.10", "2.0.10", "2.0.9", false, "", "") == "")      // not connected: it can't be updated now
        assertTrue(updateStep("2.0.10", "2.0.10", "", true, "", "") == "")
        assertTrue(updateStep("2.0.10", "2.0.10", "2.0.10", true, "2.0.10", "") == "settling")
    }
    @Test fun homeOff() { tab(Nav.HOME); AppState.running.value = false; AppState.conn.value = AppState.Conn.OFF; shoot("home_off") { HomeScreen() } }
    @Test @Config(qualifiers = "w400dp-h1200dp-xhdpi") fun agenda() { tab(Nav.AGENDA); shoot("agenda") { AgendaScreen() } }
    @Test fun agendaLight() { tab(Nav.AGENDA); shoot("agenda_light", "light") { AgendaScreen() } }
    @Test fun history() { tab(Nav.HISTORY); shoot("history") { HistoryScreen() } }
    @Test fun historySaved() { tab(Nav.HISTORY); Nav.historyPart.value = "saved"; shoot("history_saved") { HistoryScreen() } }
    @Test @Config(qualifiers = "w400dp-h2100dp-xhdpi") fun learn() { tab(Nav.LEARN); shoot("learn") { LearnScreen() } }
    @Test @Config(qualifiers = "w400dp-h2000dp-xhdpi") fun clip() { tab(Nav.CLIP); shoot("clip") { ClipScreen() } }
    @Test @Config(qualifiers = "w400dp-h1750dp-xhdpi") fun settings() { tab(Nav.SETTINGS); shoot("settings") { SettingsScreen() } }
    @Test fun cards() {
        val st = Store(ctx)
        for ((i, c) in listOf(Triple("湯気", "ゆげ", "steam"), Triple("本棚", "ほんだな", "bookshelf"), Triple("曇り", "くもり", "cloudy")).withIndex())
            st.addCard(com.kotobalens.data.Card.fromAi(org.json.JSONObject().put("word", c.first).put("word_reading", c.second).put("word_meaning", c.third)
                .put("sentence", c.first + "が見えます。").put("sentence_reading", "").put("sentence_english", "You can see it."), "")!!.copy(id = 1000L + i))
        tab(Nav.LEARN); Nav.learnView.value = "cards"; shoot("cards") { LearnScreen() }
        Nav.learnView.value = ""
    }
    @Test fun ringing() {
        tab(Nav.AGENDA); com.kotobalens.assist.Alerts.ringing.value = listOf(Reminders.list.value[0])
        shoot("agenda_ringing", "light") { AgendaScreen() }
        com.kotobalens.assist.Alerts.ringing.value = emptyList()
    }
    @Test @Config(qualifiers = "w320dp-h1500dp-xhdpi", fontScale = 1.3f) fun homeNarrow() { tab(Nav.HOME); shoot("home_narrow") { HomeScreen() } }
    @Test @Config(qualifiers = "w320dp-h1500dp-xhdpi", fontScale = 1.3f) fun agendaNarrow() { tab(Nav.AGENDA); shoot("agenda_narrow") { AgendaScreen() } }
    @Test @Config(qualifiers = "w320dp-h1500dp-xhdpi", fontScale = 1.3f) fun clipNarrow() { tab(Nav.CLIP); shoot("clip_narrow") { ClipScreen() } }
    private fun page(id: String, theme: String = "dark") { Nav.openSettings(id); shoot("settings_$id", theme) { SettingsScreen() } }
    @Test @Config(qualifiers = "w400dp-h1300dp-xhdpi") fun settingsCamera() = page("camera")
    @Test @Config(qualifiers = "w400dp-h1400dp-xhdpi") fun settingsListening() = page("listening", "light")
    @Test fun settingsCalendar() = page("calendar")
    @Test @Config(qualifiers = "w400dp-h1200dp-xhdpi") fun settingsAi() = page("ai")
    @Test @Config(qualifiers = "w400dp-h1100dp-xhdpi") fun settingsVoice() = page("voice")
    @Test fun settingsTips() = page("tips")
    @Test fun settingsAdvanced() {
        repeat(30) { AppState.log("Line $it: Warning, for the picture".takeIf { _ -> it % 9 == 0 } ?: "Line $it of the activity log") }
        page("advanced"); says("Reset these"); says("Line 29")
    }
    @Test @Config(qualifiers = "w400dp-h1300dp-xhdpi") fun journal() {
        val st = Store(ctx)
        st.saveJournal(st.today(), org.json.JSONObject().put("ja", "今日は公園へ行きました。").put("reading", "きょうはこうえんへいきました。").put("en", "I went to the park today.")
            .put("mine", "今日は公園に行きた。").put("edited", true).put("notes", org.json.JSONArray().put("行きた → 行きました: the polite past")))
        tab(Nav.HISTORY); Nav.historyPart.value = "journal"
        shoot("journal") { HistoryScreen() }
        says("What you wrote"); says("the polite past")
        // "Write again" asks first, because this entry is yours
        rule.onAllNodes(androidx.compose.ui.test.hasText("Write again"))[0].performClick(); frames(); says("Replace your diary?")
        Nav.historyPart.value = "said"
    }
    @Test fun settingsWifi() = page("wifi")
    @Test fun settingsPrivacy() = page("privacy")
    @Test @Config(qualifiers = "w400dp-h2200dp-xhdpi") fun video() { tab(Nav.CLIP); shoot("video") { com.kotobalens.video.VideoScreen({}) } }
    @Test @Config(qualifiers = "w400dp-h1800dp-xhdpi") fun storage() {
        tab(Nav.HISTORY); shoot("storage") { StorageScreen({}) }; says("Files on the clip"); says("Back up everything")
    }
    @Test fun settingsHardware() { page("hardware"); says("Warn when the battery is low") }
}
