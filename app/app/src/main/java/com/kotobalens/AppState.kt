package com.kotobalens

import com.kotobalens.data.Entry
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the screens show. The background service fills these in. */
object AppState {
    enum class Conn { OFF, SCANNING, CONNECTING, PAIRING, READY }

    val conn = MutableStateFlow(Conn.OFF)
    val connDetail = MutableStateFlow("")
    val battery = MutableStateFlow(-1)            // -1 = unknown (no battery wires fitted)
    val batteryMv = MutableStateFlow(0)
    val clipFirmware = MutableStateFlow("")
    val clipHasSpeaker = MutableStateFlow(false)
    val clipHasMic = MutableStateFlow(false)
    val clipSdCard = MutableStateFlow(false)      // a microSD card is in the clip
    val clipQueued = MutableStateFlow(0)          // photos waiting on the card
    /** Wi-Fi photo mode: "off", "connecting", "ready", "failed", "unreachable" or "no network saved". */
    val clipWifi = MutableStateFlow("off")
    val clipIp = MutableStateFlow("")
    /** The Wi-Fi network the clip was told to join (your home Wi-Fi or the phone's hotspot). */
    val clipWifiNetwork = MutableStateFlow("")
    /** Video on the clip: "off", "rec", "live" or "rec+live". */
    val clipVideo = MutableStateFlow("off")
    /** What the clip last said about a recording: how many times it has said something, and what (Protocol.EV_VIDEO). */
    val clipVideoSaid = MutableStateFlow(0 to -1)
    val clipVideoSec = MutableStateFlow(0)
    val clipVideoFps = MutableStateFlow(0f)
    val clipVideoDrops = MutableStateFlow(0)
    val clipVideoSize = MutableStateFlow("")       // e.g. "960x540"
    val clipCamera = MutableStateFlow("")          // e.g. "OV3660" (known once video has run)
    val clipVideoFreeMb = MutableStateFlow(-1L)
    val clipSdFast = MutableStateFlow(false)       // the card runs in the fast SD_MMC mode
    val clipPageKey = MutableStateFlow("")         // password the app uses for the clip's video downloads
    /** Voice commands on the clip: 0 off, 1 listening, 2 needs the one-time USB install, 3 not enough memory, -1 unknown. */
    val clipVad = MutableStateFlow(0)     // neural end of speech on the clip: 0 off, 1 in use, 2 needs model, 3 memory, 4 crashed
    val clipWord = MutableStateFlow(0)    // the wake word the clip listens for (WakeWords)
    val clipVoice = MutableStateFlow(-1)
    /** The clip is resting: nothing has changed for a while, so it only looks now and then. */
    val clipResting = MutableStateFlow(false)
    /** The clip's Bluetooth protocol version (1 = before it reported one). */
    val clipProto = MutableStateFlow(0)
    /** Installing the speech model on the clip: a message while busy or when done, and whether it's running. */
    val speechModelMsg = MutableStateFlow("")
    val speechModelBusy = MutableStateFlow(false)
    /** New firmware is being sent to the clip (its Wi-Fi stays off meanwhile). */
    val clipUpdating = MutableStateFlow(false)
    /** Why the automatic pause in private places doesn't work now, or "". */
    val privacyProblem = MutableStateFlow("")
    val paused = MutableStateFlow(false)
    /** Making automatic sentences. Off = only connected to the clip (updates, video, settings, presses). */
    val capturing = MutableStateFlow(false)
    /** Capturing was switched off by a reconnect: photos the clip saved while away are still wanted. */
    @Volatile var keepCardPhotos = false
    val busy = MutableStateFlow("")               // what the app is doing right now, or ""
    val last = MutableStateFlow<Entry?>(null)
    val quizQuestion = MutableStateFlow("")
    /** The current practice conversation, as (who, text) lines: "You" or "Partner". */
    val conversation = MutableStateFlow(listOf<Pair<String, String>>())
    /**
     * Practice started from Learn: "conversation", "pronunciation" or "" (none). While it's open, Talk and 3 presses
     * go to it; "Hi ESP" never does. It ends with End, or [PRACTICE_KEEP_MS] after the last turn.
     */
    val practice = MutableStateFlow("")
    @Volatile var practiceAt = 0L
    const val PRACTICE_KEEP_MS = 10 * 60_000L

    // ---- Talk: what you said and the answer, shown on Home for this session only (cleared when the app is
    // opened again, or 30 minutes after the last talk)
    class TalkTurn(val heard: String, val answer: String, val sub: String = "", val photo: String = "")
    val talk = MutableStateFlow(listOf<TalkTurn>())
    /** Where the talk is now: "recording", "understanding", an error to show, or "". */
    val talkStep = MutableStateFlow("")
    @Volatile var talkAt = 0L
    const val TALK_KEEP_MS = 30 * 60_000L
    /**
     * You're talking to it right now (or it's working out what you said): automatic sentences stay quiet. Only for
     * a minute after the last step, so a recording that never arrives can't keep them quiet for good.
     */
    fun talking(now: Long = System.currentTimeMillis()): Boolean =
        talkStep.value in setOf("wake", "recording", "understanding", "answer") && now - talkAt < 60_000L
    fun talkStepTo(step: String) { talkAt = System.currentTimeMillis(); talkStep.value = step }
    /** A question it asked and is waiting on ("Add Dentist…? Say yes or no."), with buttons in the app. */
    val pending = MutableStateFlow<com.kotobalens.features.Assistant.Pending?>(null)
    fun talkAdd(heard: String, answer: String, sub: String = "", photo: String = "") {
        talkAt = System.currentTimeMillis()
        talk.value = (talk.value + TalkTurn(heard, answer, sub, photo)).takeLast(8)
        talkStep.value = ""
    }
    fun talkClear() { talk.value = emptyList(); talkStep.value = "" }
    val update = MutableStateFlow("")             // firmware update progress text
    /** What is being updated now: "app", "clip" or "". */
    val updating = MutableStateFlow("")
    /**
     * The firmware the clip was just given, until it has decided to keep it (3 minutes after it started, with the phone
     * connected). Switched off before that, it goes back to the one it had: then [clipWentBack] is set.
     */
    val clipTrial = MutableStateFlow("")
    val clipWentBack = MutableStateFlow(false)
    @Volatile private var trialSeen = false
    fun trialStarts(version: String) { trialSeen = false; clipWentBack.value = false; clipTrial.value = version }
    /** The clip says something in its log, or which firmware it runs. */
    fun trialLog(text: String) { if ("New firmware confirmed" in text) clipTrial.value = "" }
    fun trialRuns(version: String) {
        val t = clipTrial.value
        if (t.isEmpty() || version.isEmpty()) return
        if (com.kotobalens.ota.Updater.sameBuild(version, t)) trialSeen = true
        else if (trialSeen) { clipTrial.value = ""; clipWentBack.value = true; log("Update: the clip went back to $version; it was switched off before it had kept $t") }
    }
    val running = MutableStateFlow(false)
    val log = MutableStateFlow(listOf<String>())
    val modelUsed = MutableStateFlow("")

    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    /** Adds a line to the activity log (Settings → Advanced), which is also kept in a file. */
    fun log(s: String) = AppLog.add(s)

}
