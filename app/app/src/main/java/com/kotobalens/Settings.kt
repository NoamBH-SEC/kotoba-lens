package com.kotobalens

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** Every setting in the app, saved on the phone. Change them on the Settings screen. */
class Settings private constructor(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Goes up by one after every change, so the screens redraw. */
    val changes = MutableStateFlow(0)

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        p.edit().apply(block).apply()
        changes.value = changes.value + 1
    }
    private fun s(k: String, d: String) = p.getString(k, d) ?: d

    // Secrets are stored encrypted with a key in Android's Keystore (data/SecretBox.kt), and kept decrypted
    // in memory only. A value saved by an older version (plain text) is encrypted the first time it's read.
    // Encryption fails closed: a secret that can't be encrypted is never written (data/SecretVault.kt).
    private val vault = com.kotobalens.data.SecretVault(
        cipher = com.kotobalens.data.SecretBox::seal,
        opener = com.kotobalens.data.SecretBox::open,
        read = { k -> s(k, "") },
        write = { k, v -> edit { putString(k, v) } },
        onProblem = { k, m -> secretProblems.value = secretProblems.value + (k to m); AppLog.add("Settings: $m") },
    )
    /** Secrets that couldn't be read or saved securely, by setting name, with a message safe to show. */
    val secretProblems = MutableStateFlow<Map<String, String>>(emptyMap())
    private fun secret(k: String): String = vault.get(k)
    private fun setSecret(k: String, v: String): Boolean {
        val saved = vault.set(k, v)
        if (saved) secretProblems.value = secretProblems.value - k
        changes.value = changes.value + 1
        return saved
    }
    private fun i(k: String, d: Int) = p.getInt(k, d)
    private fun f(k: String, d: Float) = p.getFloat(k, d)
    private fun b(k: String, d: Boolean) = p.getBoolean(k, d)

    // ---- Gemini ----
    var apiKey: String get() = secret("apiKey"); set(v) { setSecret("apiKey", v.trim()) }
    var visionModels: String
        get() = s("visionModels", DEFAULT_VISION_MODELS); set(v) = edit { putString("visionModels", v.trim()) }
    var ttsModels: String
        get() = s("ttsModels", DEFAULT_TTS_MODELS); set(v) = edit { putString("ttsModels", v.trim()) }
    var dailyLimit: Int get() = i("dailyLimit", DEFAULT_DAILY_LIMIT); set(v) = edit { putInt("dailyLimit", v) }
    /** On: when a model's free allowance runs out, use the next one (most free calls). Off: only the first model. */
    var modelSwitching: Boolean get() = b("modelSwitching", true); set(v) = edit { putBoolean("modelSwitching", v) }
    /** Space out automatic sentences so the free calls left last until bedtime. */
    var paceCalls: Boolean get() = b("paceCalls", true); set(v) = edit { putBoolean("paceCalls", v) }
    /** The hour (0-23) the free calls should last until. */
    var dayEndHour: Int get() = i("dayEndHour", 23); set(v) = edit { putInt("dayEndHour", v.coerceIn(0, 23)) }
    /** Free requests a day for each model, as Google shows them in AI Studio ("model=500, model=1500"). */
    var modelLimits: String get() = s("modelLimits", DEFAULT_LIMITS); set(v) = edit { putString("modelLimits", v.trim()) }

    /** A model's free requests a day: your number, or one the app learned from Google; voice models ~10. */
    fun limitFor(model: String): Int =
        modelLimits.split(',').mapNotNull { e -> e.split('=').takeIf { it.size == 2 } }
            .firstOrNull { it[0].trim() == model }?.get(1)?.trim()?.toIntOrNull() ?: if ("tts" in model) 10 else 500

    /** Google said [model] was used up after [calls] calls today: keep that as its limit (if it's lower). */
    fun learnLimit(model: String, calls: Int): Boolean {
        if (calls <= 0 || calls >= limitFor(model)) return false
        val rest = modelLimits.split(',').map { it.trim() }.filter { it.isNotEmpty() && it.substringBefore('=').trim() != model }
        modelLimits = (rest + "$model=$calls").joinToString(", ")
        return true
    }

    /** Gemini's voice (10 free a day per model): "played" = only for speech you play yourself (▶, repeat); "all". */
    var geminiVoiceFor: String get() = s("geminiVoiceFor", "played"); set(v) = edit { putString("geminiVoiceFor", v) }
    /** The models actually used, given the model switching setting. */
    fun activeVisionModels(): List<String> = visionModelList().let { if (modelSwitching) it else it.take(1) }

    // ---- Japanese ----
    var level: Int get() = i("level", 1); set(v) = edit { putInt("level", v.coerceIn(1, 3)) }
    var polite: Boolean get() = b("polite", true); set(v) = edit { putBoolean("polite", v) }
    /** 0 = Japanese only, 1 = English first, 2 = Japanese first. */
    var englishMode: Int get() = i("englishMode", 1); set(v) = edit { putInt("englishMode", v.coerceIn(0, 2)) }
    var englishPauseMs: Int get() = i("englishPauseMs", 700); set(v) = edit { putInt("englishPauseMs", v) }

    // ---- Mode and feature switches ----
    /** "narrate" = basic Japanese sentences, "assistant" = identify, remember and translate. */
    var mode: String get() = s("mode", "narrate"); set(v) = edit { putString("mode", v) }
    var summaries: Boolean get() = b("summaries", false); set(v) = edit { putBoolean("summaries", v) }
    var search: Boolean get() = b("search", false); set(v) = edit { putBoolean("search", v) }
    var extras: Boolean get() = b("extras", false); set(v) = edit { putBoolean("extras", v) }
    var howToSay: Boolean get() = b("howToSay", true); set(v) = edit { putBoolean("howToSay", v) }
    var readSigns: Boolean get() = b("readSigns", true); set(v) = edit { putBoolean("readSigns", v) }
    var flashcards: Boolean get() = b("flashcards", true); set(v) = edit { putBoolean("flashcards", v) }
    /** Progress on the Learn tab. */
    var dailyGoal: Int get() = i("dailyGoal", 50); set(v) = edit { putInt("dailyGoal", v.coerceAtLeast(1)) }
    var showStreaks: Boolean get() = b("showStreaks", false); set(v) = edit { putBoolean("showStreaks", v) }
    var quiz: Boolean get() = b("quiz", false); set(v) = edit { putBoolean("quiz", v) }

    // ---- Voice and sound ----
    var useGeminiVoice: Boolean get() = b("useGeminiVoice", true); set(v) = edit { putBoolean("useGeminiVoice", v) }
    var voiceName: String get() = s("voiceName", "Kore"); set(v) = edit { putString("voiceName", v.trim()) }
    /** How fast Japanese is said, in any voice. Until it's changed it's the same as the English speed, as it always was. */
    var japaneseRate: Float get() = f("japaneseRate", androidRate); set(v) = edit { putFloat("japaneseRate", v) }
    val hasJapaneseRate get() = p.contains("japaneseRate")
    var androidRate: Float get() = f("androidRate", 0.9f); set(v) = edit { putFloat("androidRate", v) }
    // ---- Earbud controls ----
    /** Let earbud gestures control Kotoba Lens when no music is playing. */
    var budsControl: Boolean get() = b("budsControl", false); set(v) = edit { putBoolean("budsControl", v) }
    var budsPlayPause: String get() = s("budsPlayPause", "describe"); set(v) = edit { putString("budsPlayPause", v) }
    var budsNext: String get() = s("budsNext", "repeat"); set(v) = edit { putString("budsNext", v) }
    var budsPrevious: String get() = s("budsPrevious", "talk"); set(v) = edit { putString("budsPrevious", v) }
    /** "auto", "phone" (phone speaker or earbuds) or "clip" (the clip's own speaker). */
    var output: String get() = s("output", "auto"); set(v) = edit { putString("output", v) }
    var clipVolume: Float get() = f("clipVolume", 0.3f); set(v) = edit { putFloat("clipVolume", v) }

    // ---- When the clip looks (sent to the clip) ----
    var autoMode: Boolean get() = b("autoMode", true); set(v) = edit { putBoolean("autoMode", v) }
    var checkSec: Int get() = i("checkSec", 4); set(v) = edit { putInt("checkSec", v.coerceIn(ClipLimits.checkSec)) }
    var minGapSec: Int get() = i("minGapSec", 20); set(v) = edit { putInt("minGapSec", v.coerceIn(ClipLimits.minGapSec)) }
    var maxQuietSec: Int get() = i("maxQuietSec", 180); set(v) = edit { putInt("maxQuietSec", v.coerceIn(ClipLimits.maxQuietSec)) }
    var threshold: Int get() = i("threshold", 14); set(v) = edit { putInt("threshold", v.coerceIn(ClipLimits.threshold)) }
    /** Nothing changed for this many minutes (the clip isn't being worn): rest. 0 = never. */
    var restMin: Int get() = i("restMin", 5); set(v) = edit { putInt("restMin", v.coerceIn(ClipLimits.restMin)) }
    /** While resting, look this often (minutes), and go back to normal on a change. */
    var restCheckMin: Int get() = i("restCheckMin", 10); set(v) = edit { putInt("restCheckMin", v.coerceIn(ClipLimits.restCheckMin)) }
    var camSleep: Boolean get() = b("camSleep", true); set(v) = edit { putBoolean("camSleep", v) }
    /** Take 3 photos each time and send the sharpest (helps while walking; a little more battery). */
    var burstPhotos: Boolean get() = b("burstPhotos", false); set(v) = edit { putBoolean("burstPhotos", v) }

    // ---- microSD card in the clip (optional) ----
    /** Keep photos on the clip's microSD card while the phone is away, and send them when it's back. */
    var sdQueue: Boolean get() = b("sdQueue", true); set(v) = edit { putBoolean("sdQueue", v) }
    /** How long the clip keeps taking photos without the phone before it sleeps (only with a card in). */
    var awayMin: Int get() = i("awayMin", 30); set(v) = edit { putInt("awayMin", v.coerceIn(ClipLimits.awayMin)) }
    /** Write sentences (silently) for photos taken while away, so they appear in History and the recap. */
    var describeAway: Boolean get() = b("describeAway", true); set(v) = edit { putBoolean("describeAway", v) }

    // ---- Clip Wi-Fi ----
    /** On Wi-Fi, the clip sends photos in full size over it instead of over Bluetooth. */
    var wifiPhotos: Boolean get() = b("wifiPhotos", false); set(v) = edit { putBoolean("wifiPhotos", v) }

    /** A Wi-Fi network the clip may join: one the phone uses (the clip follows the phone) or the phone's hotspot. */
    class ClipNet(val ssid: String, val pass: String, val hotspot: Boolean = false)

    /** The last saved network the clip was sent (used when Android won't say which Wi-Fi the phone is on). */
    var lastClipSsid: String get() = s("lastClipSsid", ""); set(v) = edit { putString("lastClipSsid", v) }

    /**
     * The networks the clip knows, saved encrypted (passwords included). The clip joins the one the phone is
     * on; when the phone isn't on Wi-Fi, the phone's hotspot (if saved). Replaces the separate home Wi-Fi,
     * hotspot and "which network for video" settings, which are moved in here the first time.
     */
    var clipNetworks: List<ClipNet>
        get() {
            val stored = secret("clipNetworks")
            if (stored.isEmpty() && !p.contains("clipNetworks")) return migrateNetworks()
            return runCatching {
                val a = org.json.JSONArray(stored)
                (0 until a.length()).map { i -> a.getJSONObject(i).let { ClipNet(it.getString("s"), it.optString("p"), it.optBoolean("h")) } }
            }.getOrDefault(emptyList())
        }
        set(v) { saveNetworks(v) }

    /** False if they couldn't be encrypted: then nothing was saved. */
    private fun saveNetworks(v: List<ClipNet>): Boolean {
        val a = org.json.JSONArray()
        for (n in v.distinctBy { it.ssid }) a.put(org.json.JSONObject().put("s", n.ssid).put("p", n.pass).put("h", n.hotspot))
        return setSecret("clipNetworks", a.toString())
    }

    private fun migrateNetworks(): List<ClipNet> {
        val list = buildList {
            val home = s("homeSsid", "").trim()
            if (home.isNotEmpty()) add(ClipNet(home, s("homeWifiPass", "")))
            val hs = s("hotspotSsid", "").trim()
            if (hs.isNotEmpty() && hs != home) add(ClipNet(hs, s("hotspotPass", ""), hotspot = true))
        }
        // (the old ones are plain text, but the only copy until the encrypted one is saved)
        if (saveNetworks(list)) edit { remove("homeSsid"); remove("homeWifiPass"); remove("hotspotSsid"); remove("hotspotPass"); remove("videoNetwork") }
        return list
    }

    /** Adds or replaces a network (by name). */
    fun saveClipNet(n: ClipNet) { clipNetworks = clipNetworks.filter { it.ssid != n.ssid } + n }
    fun forgetClipNet(ssid: String) { clipNetworks = clipNetworks.filter { it.ssid != ssid } }

    // ---- Video ----
    /** JPEG quality on the clip: 8 best, 10 normal, 16 smaller files. (12 and 9 were normal and best before 2.0.153.) */
    var videoQuality: Int get() = i("videoQuality", 10).let { when (it) { 12 -> 10; 9 -> 8; else -> it } }; set(v) = edit { putInt("videoQuality", v.coerceIn(6, 30)) }
    /** Keep the frame rate in dim light (darker, grainier picture instead of a slower one). */
    var videoDim: Boolean get() = b("videoDim", true); set(v) = edit { putBoolean("videoDim", v) }
    /** A new file on the clip every this many minutes. */
    var videoSegMin: Int get() = i("videoSegMin", 10); set(v) = edit { putInt("videoSegMin", v.coerceIn(1, 20)) }
    /** Video picture size: 0 fast 960x540, 1 1280x720, 2 1920x1080, 3 1024x768 (4:3), 4 640x360, 5 480x270, 6 640x480 (4:3),
     *  7 1280x720 from the middle of the picture, 8 the same for a wide lens. */
    var videoRes: Int get() = i("videoRes", 0); set(v) = edit { putInt("videoRes", v.coerceIn(0, 8)) }
    /** Light: 0 normal, 1 indoor (brighter, about 25 fps), 2 fast movement (less blur, darker). */
    var videoLight: Int get() = i("videoLight", 0); set(v) = edit { putInt("videoLight", v.coerceIn(0, 2)) }
    /** How fast lamps flicker: 0 from the country you're in, or 50 or 60 Hz. */
    var videoMains: Int get() = i("videoMains", 0); set(v) = edit { putInt("videoMains", v) }
    // What the phone does to a recording when it makes the finished video
    /** Steadying: 0 off, 1 normal, 2 strong (a tighter picture). */
    var videoSteady: Int get() = i("videoSteady", 1); set(v) = edit { putInt("videoSteady", v.coerceIn(0, 2)) }
    var videoDenoise: Boolean get() = b("videoDenoise", true); set(v) = edit { putBoolean("videoDenoise", v) }
    var videoColours: Boolean get() = b("videoColours", true); set(v) = edit { putBoolean("videoColours", v) }
    var videoSpeech: Boolean get() = b("videoSpeech", true); set(v) = edit { putBoolean("videoSpeech", v) }
    /** Flip photos and video top to bottom / left to right on the clip (both = a half turn). 2.0.50 had one switch for both. */
    var flipVertical: Boolean get() = b("flipVertical", b("cameraFlip", false)); set(v) = edit { putBoolean("flipVertical", v) }
    var flipHorizontal: Boolean get() = b("flipHorizontal", b("cameraFlip", false)); set(v) = edit { putBoolean("flipHorizontal", v) }
    /** Delete a video from the clip's card once it's safely on the phone. */
    var videoDeleteAfter: Boolean get() = b("videoDeleteAfter", false); set(v) = edit { putBoolean("videoDeleteAfter", v) }
    /** For a big download the clip restarts with only Wi-Fi on (WifiOnly): faster, but it does nothing else meanwhile. */
    var videoWifiOnly: Boolean get() = b("videoWifiOnly", true); set(v) = edit { putBoolean("videoWifiOnly", v) }
    /** Names of clip videos already downloaded to the phone, oldest first. (Before 2.0.160 a set without an order, "videoDownloaded".) */
    val videoDownloaded: List<String> get() = p.getString("videosDownloaded", null)?.let { t ->
        runCatching { org.json.JSONArray(t).let { a -> (0 until a.length()).map(a::getString) } }.getOrNull()
    } ?: p.getStringSet("videoDownloaded", null)?.sorted() ?: emptyList()
    /** Remembers one more; the oldest are forgotten past 500. */
    fun addVideoDownloaded(name: String) = synchronized(this) {
        val all = (videoDownloaded - name + name).takeLast(500)
        edit { putString("videosDownloaded", org.json.JSONArray(all).toString()).remove("videoDownloaded") }
    }
    /** Live view: scale the picture up to fill the screen (off: shown at its own size, pixel for pixel). */
    var liveUpscale: Boolean get() = b("liveUpscale", true); set(v) = edit { putBoolean("liveUpscale", v) }
    /** The clip listens for the "Hi ESP" wake word (recognised on the clip itself). */
    var voiceCommands: Boolean get() = b("voiceCommands", false); set(v) = edit { putBoolean("voiceCommands", v) }
    /** Which wake word: its place in [WakeWords.names]. */
    var wakeWord: Int get() = i("wakeWord", 0).takeIf { it in ClipLimits.ww } ?: 0; set(v) = edit { putInt("wakeWord", v) }
    val wakeName: String get() = WakeWords.name(wakeWord)
    /** Buzz the phone when the clip hears its wake word. */
    var wakeBuzz: Boolean get() = b("wakeBuzz", true); set(v) = edit { putBoolean("wakeBuzz", v) }
    /** The clip's neural end-of-speech detector instead of loudness (a test; off unless switched on). */
    var neuralEndpoint: Boolean get() = b("neuralEndpoint", false); set(v) = edit { putBoolean("neuralEndpoint", v) }
    /** Let the clip join Wi-Fi at all (video list, downloads, live view, Wi-Fi photos). */
    var clipWifi: Boolean get() = b("clipWifi", true); set(v) = edit { putBoolean("clipWifi", v) }
    /** Keep the clip's original AVI on the phone after making the MP4. */
    var videoKeepAvi: Boolean get() = b("videoKeepAvi", false); set(v) = edit { putBoolean("videoKeepAvi", v) }

    // ---- Clip hardware (sent to the clip; it restarts when these change) ----
    var speakerFitted: Boolean get() = b("speakerFitted", false); set(v) = edit { putBoolean("speakerFitted", v) }
    var batteryFitted: Boolean get() = b("batteryFitted", false); set(v) = edit { putBoolean("batteryFitted", v) }

    /** Warn when the clip's battery is low (BatteryWatch). Needs the battery wires. */
    var batteryWarning: Boolean get() = b("batteryWarning", true); set(v) = edit { putBoolean("batteryWarning", v) }

    // ---- Appearance ----
    /** "dark" (default), "light" or "system" (follow the phone's setting). */
    var theme: String get() = s("theme", "dark"); set(v) = edit { putString("theme", v) }

    // ---- Offline ----
    /** "off", "fallback" (only when online fails) or "always". Works only with the app open on screen. */
    var offline: String get() = s("offline", "fallback"); set(v) = edit { putString("offline", v) }

    // ---- Watch ----
    /** Show sentences on the Kotoba Lens watch app (if it's installed on your Galaxy Watch). */
    var watchSync: Boolean get() = b("watchSync", true); set(v) = edit { putBoolean("watchSync", v) }
    var watchVibrate: Boolean get() = b("watchVibrate", false); set(v) = edit { putBoolean("watchVibrate", v) }

    // ---- Privacy ----
    /** Places where the clip pauses by itself, as JSON (see privacy/PrivacyGuard.kt). */
    var privacyPlaces: String get() = s("privacyPlaces", "[]"); set(v) = edit { putString("privacyPlaces", v) }
    var blurFaces: Boolean get() = b("blurFaces", false); set(v) = edit { putBoolean("blurFaces", v) }

    // ---- History ----
    var historyDays: Int get() = i("historyDays", 90); set(v) = edit { putInt("historyDays", v) }
    var savePhotos: Boolean get() = b("savePhotos", true); set(v) = edit { putBoolean("savePhotos", v) }
    /** Keep every photo the clip sends, not only the ones that got a sentence (for time-lapses). */
    var keepAllPhotos: Boolean get() = b("keepAllPhotos", false); set(v) = edit { putBoolean("keepAllPhotos", v) }
    var timelapseFps: Int get() = i("timelapseFps", 8); set(v) = edit { putInt("timelapseFps", v.coerceIn(2, 30)) }
    /** Compress photos older than this many days (each photo only once). */
    var compressAfterDays: Int get() = i("compressAfterDays", 7); set(v) = edit { putInt("compressAfterDays", v.coerceIn(1, 365)) }
    var compressLevel: String get() = s("compressLevel", "gentle"); set(v) = edit { putString("compressLevel", v) }
    /** Compress old photos by itself once a day. */
    var compressAuto: Boolean get() = b("compressAuto", false); set(v) = edit { putBoolean("compressAuto", v) }
    var timelapseClock: Boolean get() = b("timelapseClock", true); set(v) = edit { putBoolean("timelapseClock", v) }

    // ---- Calendar ----
    /** The calendar new events go to (0: the account's main one). */
    var calendarId: Long get() = p.getLong("calendarId", 0); set(v) = edit { putLong("calendarId", v) }
    /** An alert this many minutes before an event the app adds (-1: none). */
    var calendarAlert: Int get() = i("calendarAlert", 30); set(v) = edit { putInt("calendarAlert", v) }

    // ---- Anki ----
    var ankiDeck: String get() = s("ankiDeck", "Kaishi 1.5k::Kotoba Lens"); set(v) = edit { putString("ankiDeck", v.trim()) }
    /** Build sentences from the words you've studied in your Anki deck (read from AnkiDroid). */
    var useAnkiProgress: Boolean get() = b("useAnkiProgress", false); set(v) = edit { putBoolean("useAnkiProgress", v) }
    /** The picture new flashcards send to Anki: "moment" (the clip's photo), "web" (Wikimedia Commons) or "none". */
    var ankiPicture: String get() = s("ankiPicture", "moment"); set(v) = edit { putString("ankiPicture", v) }
    var ankiNoteType: String get() = s("ankiNoteType", "Kaishi 1.5k"); set(v) = edit { putString("ankiNoteType", v.trim()) }

    // ---- Updates ----
    /** Your GitHub repository, like "noam/kotoba-lens". */
    var githubRepo: String get() = s("githubRepo", ""); set(v) = edit { putString("githubRepo", v.trim().removePrefix("https://github.com/").trim('/')) }
    var githubToken: String get() = secret("githubToken"); set(v) { setSecret("githubToken", v.trim()) }

    // ---- The paired clip ----
    var deviceAddress: String get() = s("deviceAddress", ""); set(v) = edit { putString("deviceAddress", v) }
    /** Capturing: automatic photos and sentences. Off = connected only (for updates, video, settings). */
    var capturing: Boolean get() = b("capturing", false); set(v) = edit { putBoolean("capturing", v) }
    var keepScreenOn: Boolean get() = b("keepScreenOn", false); set(v) = edit { putBoolean("keepScreenOn", v) }

    // ---- Backup (data/Backup.kt) ----
    fun forBackup(): JSONObject = com.kotobalens.data.SettingsBackup.write(p)
    /** Returns how many settings were set. */
    fun fromBackup(o: JSONObject): Int { var n = 0; edit { n = com.kotobalens.data.SettingsBackup.read(o, p, this) }; return n }

    fun visionModelList() = visionModels.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    fun ttsModelList() = ttsModels.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * The settings the clip needs, as the JSON it reads. Each value is kept inside the range the clip accepts
     * ([ClipLimits], the same as CFG_RULES in firmware/KotobaLens/config_parse.h): the clip rejects the whole
     * text if any value is out of range. [firmware]: the clip's version, or empty if it hasn't said yet; values that
     * only newer clips know are left out for older ones. [mainsHz]: 50 or 60 (MainsPower).
     */
    fun clipConfigJson(firmware: String = "", mainsHz: Int = 50): String = JSONObject().apply {
        put("checkSec", checkSec.coerceIn(ClipLimits.checkSec)); put("minGapSec", minGapSec.coerceIn(ClipLimits.minGapSec))
        put("maxQuietSec", maxQuietSec.coerceIn(ClipLimits.maxQuietSec))
        put("threshold", threshold.coerceIn(ClipLimits.threshold)); put("auto", autoMode); put("camSleep", camSleep)
        put("restMin", restMin.coerceIn(ClipLimits.restMin)); put("restCheckMin", restCheckMin.coerceIn(ClipLimits.restCheckMin))
        put("volume", clipVolume.coerceIn(0f, 1f).toDouble())
        put("speaker", speakerFitted); put("divider", batteryFitted)
        put("burst", burstPhotos); put("sdQueue", sdQueue); put("awayMin", awayMin.coerceIn(ClipLimits.awayMin))
        put("vq", videoQuality.coerceIn(ClipLimits.vq)); put("vdim", videoDim); put("vseg", videoSegMin.coerceIn(ClipLimits.vseg))
        put("voice", voiceCommands)
        put("nvad", neuralEndpoint); put("ww", wakeWord)
        val newer = com.kotobalens.ota.Updater.newer(firmware, "2.0.152")
        // (an older clip has only the slower 1280x720; before the clip has said its version, nothing is said about size)
        if (videoRes <= 6 || newer) put("vres", videoRes.coerceIn(ClipLimits.vres)) else if (firmware.isNotEmpty()) put("vres", 1)
        if (newer) { put("vhz", mainsHz.coerceIn(ClipLimits.vhz)); put("vexp", videoLight.coerceIn(ClipLimits.vexp)); put("vpic", videoDenoise) }
        put("vflip", flipVertical); put("hmirror", flipHorizontal)
        put("ack", true)                                  // the app confirms each photo from the card (older clips ignore it)
        put("epoch", System.currentTimeMillis() / 1000)   // sets the clip's clock for photo time stamps
    }.toString()

    /** The ranges the clip accepts for each whole-number setting (firmware/KotobaLens/config_parse.h, CFG_RULES). */
    object ClipLimits {
        val checkSec = 1..3600
        val minGapSec = 0..3600
        val maxQuietSec = 0..65535
        val threshold = 0..255
        val restMin = 0..1440
        val restCheckMin = 1..1440
        val awayMin = 0..1440
        val vq = 6..30
        val vseg = 1..20
        val vres = 0..8
        val vhz = 50..60
        val vexp = 0..2
        val ww = 0..5
        /** By name, for the test that compares them with the firmware. */
        val all = mapOf("checkSec" to checkSec, "minGapSec" to minGapSec, "maxQuietSec" to maxQuietSec,
            "threshold" to threshold, "restMin" to restMin, "restCheckMin" to restCheckMin, "awayMin" to awayMin,
            "vq" to vq, "vseg" to vseg, "vres" to vres, "vhz" to vhz, "vexp" to vexp, "ww" to ww)
    }

    companion object {
        // Best first. Each has its own free daily allowance; the app moves to the next one when one runs out
        // and goes back to the first after midnight Pacific time, when Google resets them.
        const val DEFAULT_VISION_MODELS = "gemini-3.1-flash-lite,gemini-3.5-flash-lite,gemma-4-31b-it,gemma-4-26b-a4b-it"
        const val DEFAULT_LIMITS = "gemini-3.1-flash-lite=500, gemini-3.5-flash-lite=500, gemma-4-31b-it=1500, gemma-4-26b-a4b-it=1500, " +
            "gemini-3.8-flash-tts=10, gemini-3.8-flash-lite-tts=10, gemini-3.1-flash-tts-preview=10"
        const val DEFAULT_DAILY_LIMIT = 3000
        const val DEFAULT_TTS_MODELS = "gemini-3.8-flash-tts,gemini-3.8-flash-lite-tts,gemini-3.1-flash-tts-preview"

        @Volatile private var instance: Settings? = null
        fun get(ctx: Context): Settings =
            instance ?: synchronized(this) { instance ?: Settings(ctx.applicationContext).also { instance = it } }
    }
}
