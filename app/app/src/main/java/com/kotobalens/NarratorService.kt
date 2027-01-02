package com.kotobalens

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.kotobalens.AppState.Conn
import com.kotobalens.ai.Gemini
import com.kotobalens.ai.OfflineAi
import com.kotobalens.anki.AnkiExport
import com.kotobalens.audio.Speech
import com.kotobalens.ble.BleClient
import com.kotobalens.ble.Protocol
import com.kotobalens.data.Store
import com.kotobalens.features.Pipeline
import com.kotobalens.ota.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Runs in the background (with a notification) so the clip keeps working with the screen off
 * and the phone in your pocket.
 */
class NarratorService : Service(), BleClient.Listener {

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_PAUSE = "pause"
        const val ACTION_CAPTURE = "capture"   // notification: Start capturing / Stop capturing (toggles)
        /** Run a named action (extra "what"), from the widget or the watch. */
        const val ACTION_DO = "do"
        const val EXTRA_CAPTURE = "capture"

        @Volatile var instance: NarratorService? = null
            private set

        /** Starts the app's service: connects to the clip. capture = true/false also starts or stops capturing. */
        fun start(ctx: Context, capture: Boolean? = null) {
            val i = Intent(ctx, NarratorService::class.java)
            if (capture != null) i.putExtra(EXTRA_CAPTURE, capture)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            if (instance == null) {
                // Not running: starting it only to stop it would flash a notification. Just clear any leftover.
                ctx.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                return
            }
            ctx.startService(Intent(ctx, NarratorService::class.java).setAction(ACTION_STOP))
        }

        private const val NOTIFICATION_ID = 1
        private const val PRIVACY_NOTIFICATION_ID = 4101
        private const val CANNOT_RUN_ID = 4102
        private const val BATTERY_NOTIFICATION_ID = 4103
        private val CLIP_ACTIONS = setOf("describe", "talk", "conversation")
        private const val RECONNECT_GRACE_MS = 60_000L
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + AppLog.errors("the service"))
    lateinit var settings: Settings
    lateinit var store: Store
    lateinit var gemini: Gemini
    lateinit var offline: OfflineAi
    lateinit var speech: Speech
    lateinit var pipeline: Pipeline
    lateinit var anki: AnkiExport
    lateinit var updater: Updater
    lateinit var ankiProgress: com.kotobalens.anki.AnkiProgress
    lateinit var buds: com.kotobalens.media.BudsControl
    lateinit var privacy: com.kotobalens.privacy.PrivacyGuard
    lateinit var watch: WatchLink
    lateinit var wifi: WifiPhotos
    var ble: BleClient? = null
        private set
    private var statusJob: Job? = null
    private var notifyJob: Job? = null
    @Volatile private var stopping = false
    private var lastText = ""
    private var lastButtons = ""
    private val notice = ServiceNotice(this)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppState.log("Service started (connecting to the clip)")
        settings = Settings.get(this)
        AppState.capturing.value = false     // connecting never starts capturing by itself
        AppState.keepCardPhotos = false
        store = Store(this)
        gemini = Gemini(this)
        offline = OfflineAi()
        speech = Speech(this, gemini) { ble }
        ankiProgress = com.kotobalens.anki.AnkiProgress(this)
        pipeline = Pipeline(this, store, gemini, offline, speech, { ble }, ankiProgress, { voiceCommand(it) }) { listenForAnswer() }
        anki = AnkiExport(this, store, speech)
        updater = Updater(this)
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KotobaLens:work")
        notice.createChannel()
        val shown = goForeground(notification("Starting…").also { lastText = "Starting…" })
        if (!shown || !bluetoothAllowed()) { cannotRun(shown); return }
        getSystemService(NotificationManager::class.java).cancel(CANNOT_RUN_ID)
        instance = this
        AppState.running.value = true
        ble = BleClient(this, scope, this).also { it.start() }
        wifi = WifiPhotos(this, scope) { ble }
        wifi.start()
        scope.launch { AppState.conn.collectLatest { if (it != Conn.READY) wifi.onDisconnected() } }
        // When the clip was lost: a reconnect after more than a moment starts not capturing (see onReady)
        scope.launch {
            var was = false
            AppState.conn.collect {
                val ready = it == Conn.READY
                if (was && !ready) lostAt = android.os.SystemClock.elapsedRealtime()
                was = ready
            }
        }
        privacy = com.kotobalens.privacy.PrivacyGuard(this, scope) { applyPaused(it) }
        scope.launch {
            settings.changes.collectLatest {
                if (com.kotobalens.privacy.PrivacyGuard.places(settings).isNotEmpty()) privacy.start() else privacy.stop()
            }
        }
        // Said in a notification too: with the phone in your pocket you wouldn't see it on Home
        scope.launch {
            AppState.privacyProblem.map { it.isNotEmpty() }.distinctUntilChanged().collect { bad ->
                val nm = getSystemService(NotificationManager::class.java)
                if (!bad) { nm.cancel(PRIVACY_NOTIFICATION_ID); return@collect }
                nm.createNotificationChannel(NotificationChannel("privacy", "Private places", NotificationManager.IMPORTANCE_DEFAULT))
                val open = PendingIntent.getActivity(this@NarratorService, 0, Intent(this@NarratorService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                val text = AppState.privacyProblem.value
                nm.notify(PRIVACY_NOTIFICATION_ID, Notification.Builder(this@NarratorService, "privacy").setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle("The clip may not pause in private places").setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
            }
        }
        buds = com.kotobalens.media.BudsControl(this) { action(it) }
        if (settings.budsControl) buds.start()
        speech.afterSpeaking = { if (settings.budsControl) buds.claim() }
        scope.launch {
            settings.changes.collectLatest { if (settings.budsControl) buds.start() else buds.stop() }
        }
        // Keep the home screen widget and the watch up to date
        watch = WatchLink(this) { action(it) }
        watch.start()
        scope.launch { AppState.last.collectLatest { KotobaWidget.update(this@NarratorService); watch.push(vibrate = it != null) } }
        scope.launch { AppState.paused.collectLatest { KotobaWidget.update(this@NarratorService); watch.push() } }
        scope.launch { AppState.conn.collectLatest { watch.push() } }
        // (its screen stays on while the clip listens or the app talks)
        scope.launch { kotlinx.coroutines.flow.combine(AppState.talkStep, AppState.busy) { _, _ -> WatchLink.active() }.distinctUntilChanged().collect { watch.push() } }
        scope.launch { AppState.quizQuestion.collectLatest { watch.push(vibrate = it.isNotEmpty()) } }
        // Once a day: delete what's older than Settings → History keeps, and compress old photos if switched on
        // (History → Photos and storage). The service can run for weeks, so once at the start isn't enough.
        scope.launch(Dispatchers.IO) {
            while (true) {
                runCatching { store.cleanUp(settings.historyDays) }
                    .onFailure { AppState.log("Couldn't clean up old history: ${it.message}") }
                runCatching { store.cleanWebPictures() }
                if (settings.compressAuto) compressNow(store, settings)
                delay(24 * 60 * 60_000L)
            }
        }
        // Your Anki words, read again when they're more than 6 hours old (looked at every hour, for the same reason)
        scope.launch {
            while (true) {
                if (settings.useAnkiProgress) ankiProgress.refreshIfOld()
                delay(60 * 60_000L)
            }
        }
        // Keep the notification up to date with everything it shows: its text and its Pause/Resume/Start buttons
        notifyJob = scope.launch {
            kotlinx.coroutines.flow.combine(AppState.conn, AppState.paused, AppState.capturing, AppState.battery,
                AppState.clipResting) { c, _, _, _, _ -> c }.collectLatest { c -> post(statusText(c)) }
        }
        // (also after a force stop, which clears alarms)
        scope.launch(Dispatchers.IO) { runCatching { com.kotobalens.assist.Alerts.recover(this@NarratorService); com.kotobalens.assist.Reminders.rescheduleAll(this@NarratorService) }.onFailure { AppState.log("Reminders: couldn't set the alarm again: $it") } }
        // "Add it? Say yes or no" with no answer: say that nothing was added
        scope.launch {
            AppState.pending.collectLatest { p ->
                while (p != null) {
                    delay((p.asked + com.kotobalens.features.Assistant.PENDING_MS - System.currentTimeMillis()).coerceAtLeast(3000))
                    work { pipeline.assistant.expirePending() }     // (its own job: clearing the question ends this one)
                }
            }
        }
        // Send changed settings to the clip
        scope.launch {
            settings.changes.drop(1).collectLatest {
                delay(2000)            // waits until you've stopped typing (Wi-Fi names and passwords)
                sendConfig()
                wifi.settingsChanged()
            }
        }
    }

    private var started = false
    private var lostAt = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (stopping) return START_NOT_STICKY              // (it couldn't start: see cannotRun)
        // Android restarting the service by itself (no intent) carries on as before; anything you start doesn't
        if (!started) {
            started = true
            if (intent == null) AppState.capturing.value = settings.capturing else settings.capturing = false
        }
        if (intent?.hasExtra(EXTRA_CAPTURE) == true) setCapturing(intent.getBooleanExtra(EXTRA_CAPTURE, false))
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_PAUSE -> setPaused(!AppState.paused.value)
            ACTION_CAPTURE -> setCapturing(!AppState.capturing.value)
            ACTION_DO -> intent.getStringExtra("what")?.let { action(it) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        stopping = true
        if (::pipeline.isInitialized) pipeline.assistant.closing()
        // Stop the notification updates first: ble.stop() below reports "off", and an update posted
        // after the service has gone would leave a stuck notification that can't be swiped away.
        notifyJob?.cancel()
        AppState.running.value = false
        ble?.stop()
        if (::wifi.isInitialized) wifi.stop()   // unregisters its network callback (it holds this service)
        if (::buds.isInitialized) buds.stop()
        if (::watch.isInitialized) watch.stop()
        speech.shutdown()
        scope.cancel()
        AppState.conn.value = Conn.OFF
        if (::watch.isInitialized) watch.push()            // the watch would otherwise go on showing "Connected"
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    // ------------------------------------------------------------ helpers
    fun currentNotification(): Notification = notification(lastText.ifEmpty { statusText(AppState.conn.value) })

    private fun notification(text: String): Notification = notice.build(text)

    /**
     * Runs as a foreground service: "connected device" for the clip, plus "location" when private places are
     * set and location is allowed (so the privacy pause can check where you are with the screen off).
     */
    /** False if Android won't let it run (then it says so in the log). */
    fun goForeground(n: Notification): Boolean {
        if (Build.VERSION.SDK_INT < 29) { startForeground(NOTIFICATION_ID, n); return true }
        val clip = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val location = com.kotobalens.privacy.PrivacyGuard.places(settings).isNotEmpty() && com.kotobalens.privacy.PrivacyGuard.hasPermission(this)
        for (type in if (location) listOf(clip or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION, clip) else listOf(clip)) {
            try { startForeground(NOTIFICATION_ID, n, type); return true }
            catch (e: Exception) { AppState.log("Android didn't let the service run (${e.javaClass.simpleName})") }
        }
        return false
    }

    private fun bluetoothAllowed() = Build.VERSION.SDK_INT < 31 || listOf(android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_SCAN)
        .all { checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }

    /** It can't run, for example because Bluetooth isn't allowed any more: says so and stops, instead of crashing. */
    private fun cannotRun(shown: Boolean) {
        stopping = true
        val text = if (bluetoothAllowed()) "Android didn't let Kotoba Lens run in the background. Open the app and tap Connect."
            else "Kotoba Lens isn't allowed to use Bluetooth. Open the app and allow Nearby devices."
        AppState.log(text)
        // A service that was started has to show itself for a moment before it may stop, or Android closes the app
        if (!shown && Build.VERSION.SDK_INT >= 34) runCatching { startForeground(NOTIFICATION_ID, notification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE) }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(CANNOT_RUN_ID, Notification.Builder(this, ServiceNotice.CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Kotoba Lens stopped").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Runs work with the phone kept awake until it finishes. */
    private fun work(block: suspend () -> Unit) {
        scope.launch {
            wake?.acquire(3 * 60_000L)
            try { block() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { AppState.log("Error: ${e.message}") }
            finally { if (wake?.isHeld == true) wake?.release() }
        }
    }

    private var lastConfig: org.json.JSONObject? = null

    suspend fun sendConfig() {
        val b = ble ?: return
        if (!b.ready) return
        val js = settings.clipConfigJson(AppState.clipFirmware.value, MainsPower.hz(this))
        if (b.commandText(Protocol.CMD_SET_CONFIG, js)) {
            // The clip settings that changed since last time (or all of them, the first time after connecting)
            runCatching {
                val now = org.json.JSONObject(js)
                val before = lastConfig
                val changed = now.keys().asSequence().filter { before == null || before.opt(it)?.toString() != now.opt(it)?.toString() }
                    .map { "$it=${now.opt(it)}" }.toList()
                if (changed.isNotEmpty()) AppState.log("Clip settings sent: " + changed.joinToString(", ").take(400))
                lastConfig = now
            }
        }
    }

    /** You paused or resumed (app, notification, widget, watch, earbuds, voice): it wins over the location pause. */
    fun setPaused(p: Boolean) {
        privacy.userChanged()
        applyPaused(p)
    }

    private fun applyPaused(p: Boolean) {
        AppState.paused.value = p
        sendPause()
        speech.stop()
        post(statusText(AppState.conn.value))
    }

    /** Capturing on or off. Off keeps the clip connected (updates, video, settings) but takes no automatic photos. */
    fun setCapturing(c: Boolean) {
        AppState.keepCardPhotos = false
        settings.capturing = c
        AppState.capturing.value = c
        if (c && AppState.paused.value) { privacy.userChanged(); AppState.paused.value = false }
        sendPause()
        if (!c) speech.stop()
        post(statusText(AppState.conn.value))
    }

    /** The clip takes automatic photos only while capturing and not paused. */
    private fun sendPause() {
        val off = AppState.paused.value || !AppState.capturing.value
        scope.launch { ble?.command(Protocol.CMD_PAUSE, if (off) 1 else 0) }
    }

    private fun statusText(c: Conn): String = when (c) {
        Conn.READY -> "Connected" + (if (!AppState.capturing.value) " (not capturing)" else if (AppState.paused.value) " (paused)" else if (AppState.clipResting.value) " (resting: nothing changing)" else "") +
            (AppState.battery.value.takeIf { it >= 0 }?.let { ", clip battery $it%" } ?: "")
        Conn.PAIRING -> "Pairing…"
        Conn.CONNECTING -> "Connecting to the clip…"
        Conn.SCANNING -> (if (com.kotobalens.video.WifiOnly.on.value) "The clip is sending a video" else "Looking for the clip…") +
            (if (AppState.paused.value) " (paused)" else "")
        Conn.OFF -> "Bluetooth is off"
    }

    /** Updates the notification, only when its text has changed, and never after the service has stopped. */
    @Synchronized
    private fun post(text: String) {
        // The buttons too: "Pause" has to become "Resume" even when the text stays the same (not connected)
        val buttons = "${AppState.conn.value == Conn.READY} ${AppState.capturing.value} ${AppState.paused.value}"
        if (stopping || (text == lastText && buttons == lastButtons)) return
        lastText = text
        lastButtons = buttons
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    // Buttons on the Home screen
    fun captureNow() = scope.launch { ble?.command(Protocol.CMD_CAPTURE) }

    /** "Hi ESP, …" (or Talk): a spoken command the phone understood. */
    private fun voiceCommand(intent: String) {
        when (intent) {
            "video_start" -> videoCommand(Protocol.VIDEO_START)
            "video_stop" -> videoCommand(Protocol.VIDEO_STOP)
            "pause" -> if (AppState.capturing.value && !AppState.paused.value) setPaused(true)
            "resume" -> setCapturing(true)              // starts capturing if it was off, and un-pauses
            "look" -> captureNow()
        }
    }
    /** "Check microSD card now" on the Clip tab. The answer comes back in the clip's status. */
    fun checkSdCard() = scope.launch { ble?.command(Protocol.CMD_SD_CHECK) }
    /** Start or stop recording video on the clip's card, or make a new password for its video page. */
    fun videoCommand(action: Int) = scope.launch { ble?.command(Protocol.CMD_VIDEO, action.toByte()) }
    fun pushClipConfig() = scope.launch { sendConfig() }

    /** Installs the speech model on the clip; runs in the service, so leaving the screen doesn't stop it. */
    fun installSpeechModel() {
        if (AppState.speechModelBusy.value) return
        AppState.speechModelBusy.value = true
        AppState.speechModelMsg.value = "Starting…"
        scope.launch {
            try { AppState.speechModelMsg.value = updater.installSpeechModel { AppState.speechModelMsg.value = it } }
            finally { AppState.speechModelBusy.value = false }
        }
    }
    fun repeatLast() = work { pipeline.onDoublePress() }
    /** Talk (Home): the clip records up to 8 s, or until Stop. The Talk box on Home shows each step. */
    fun startTalking() = scope.launch {
        if (!AppState.clipHasMic.value) { AppState.talkStepTo("The clip reports no working microphone, so it can't record."); return@launch }
        speech.stop()
        if (ble?.write(byteArrayOf(Protocol.CMD_RECORD.toByte(), 0x40, 0x1F, 1)) != true) {   // 8000 ms
            AppState.talkStepTo("Couldn't reach the clip. Try again."); return@launch
        }
        AppState.log("Talk: recording on the clip")
        AppState.talkStepTo("recording")
        talkWatch?.cancel()
        talkWatch = scope.launch {
            delay(14_000)   // 8 s of recording plus sending it (a recording that arrives cancels this)
            if (AppState.talkStep.value == "recording" || AppState.talkStep.value == "understanding") {
                AppState.log("Talk: the clip sent no recording")
                nothingCame("The clip didn't send a recording (it may be recording video, or busy). Try again.")
            }
        }
    }
    private var talkWatch: kotlinx.coroutines.Job? = null

    /** You spoke, but no recording came from the clip: said out loud too, so silence never means "maybe". */
    private fun nothingCame(shown: String) {
        AppState.talkStepTo(shown)
        work {
            val text = "I didn't get that. Nothing was added. Try again."
            val heard = trying { speech.speak(listOf(com.kotobalens.audio.Say(text, true)), online = false) }.getOrDefault(false) && !speech.volumeOff()
            if (!heard) com.kotobalens.assist.Alerts.confirmation(this, text)
        }
    }

    /** "Add it" or "Don't add" tapped. If the clip is recording a spoken answer at that moment, that recording is dropped. */
    fun answerTapped(yes: Boolean) = scope.launch {
        if (AppState.talkStep.value == "answer") {
            dropAnswerUntil = System.currentTimeMillis() + 10_000
            AppState.talkStepTo("")
            ble?.command(Protocol.CMD_STOP_RECORD)
        }
        speech.stop()
        pipeline.assistant.answerEvent(yes)
    }
    @Volatile private var dropAnswerUntil = 0L

    /** After it asked something: records on the clip until you stop speaking (5 s at most), so you can just say yes. */
    private suspend fun listenForAnswer(): Boolean {
        if (ble?.ready != true || !AppState.clipHasMic.value || AppState.clipVideo.value.startsWith("rec")) return false
        ble?.command(Protocol.CMD_BEEP, Protocol.BEEP_QUIZ.toByte())
        if (ble?.write(byteArrayOf(Protocol.CMD_RECORD.toByte(), 0x88.toByte(), 0x13, 1, Protocol.RECORD_UNTIL_QUIET.toByte())) != true) return false   // 5000 ms (older clips ignore the flag)
        AppState.talkStepTo("answer")
        talkWatch?.cancel()
        talkWatch = scope.launch { delay(12_000); if (AppState.talkStep.value == "answer") AppState.talkStepTo("") }
        return true
    }
    fun stopTalking() = scope.launch {
        ble?.command(Protocol.CMD_STOP_RECORD)
        if (AppState.talkStep.value == "recording") AppState.talkStepTo("understanding")
    }
    private fun tell(text: String) {
        AppState.log(text)
        scope.launch(Dispatchers.Main) { android.widget.Toast.makeText(this@NarratorService, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    /** One named action, from the earbuds, the widget or the watch. */
    fun action(id: String) {
        // These need the clip. Pressed on the widget or the earbuds, silence would look like a broken button
        if (id in CLIP_ACTIONS && AppState.conn.value != Conn.READY) {
            tell(if (com.kotobalens.video.WifiOnly.on.value) "The clip is sending a video. It's back when that's done"
                else if (AppState.connDetail.value == "Bluetooth is off") "Bluetooth is off, so the clip can't be reached"
                else "The clip isn't connected yet. Try again in a moment")
            return
        }
        when (id) {
            "describe" -> captureNow()
            "repeat" -> repeatLast()
            "repeat_slow" -> if (settings.mode == "assistant") repeatLast() else work { speech.repeatSlowly() }
            "talk" -> startTalking()
            "pause" -> setPaused(!AppState.paused.value)
            "mode" -> {
                settings.mode = if (settings.mode == "assistant") "narrate" else "assistant"
                work { speech.speak(listOf(com.kotobalens.audio.Say(
                    if (settings.mode == "assistant") "Assistant mode" else "Japanese mode", true))) }
            }
            "english", "conversation" -> if (settings.mode == "assistant") AppState.log("That gesture is for Japanese mode") else if (id == "conversation") work { pipeline.startConversation().let { if (it.isNotEmpty()) tell(it) } } else {
                settings.englishMode = (settings.englishMode + 1) % 3
                work { speech.speak(listOf(com.kotobalens.audio.Say(when (settings.englishMode) {
                    1 -> "English first"; 2 -> "Japanese first"; else -> "Japanese only" }, true))) }
            }
            "quiz" -> if (AppState.quizQuestion.value.isNotEmpty()) repeatLast() else captureNow()
        }
    }

    fun forgetClip() { ble?.forget(); ble?.start() }
    fun reconnect() { if (!com.kotobalens.video.WifiOnly.on.value) { ble?.stop(); ble?.start() } }

    // ------------------------------------------------------------ from the clip
    override fun onReady() {
        lastConfig = null
        // A short Bluetooth drop carries on; after the clip was off or away, you choose when to start again
        if (lostAt > 0 && android.os.SystemClock.elapsedRealtime() - lostAt > RECONNECT_GRACE_MS && AppState.capturing.value &&
            !com.kotobalens.video.WifiOnly.justEnded()) {
            setCapturing(false)
            AppState.keepCardPhotos = true      // photos the clip saved while away were taken while capturing
            AppState.log("Clip back after a while: not capturing until you start it")
        }
        lostAt = 0
        scope.launch {
            sendConfig()
            ble?.command(Protocol.CMD_PAUSE, if (AppState.paused.value || !AppState.capturing.value) 1 else 0)
            ble?.command(Protocol.CMD_GET_STATUS)
            ble?.command(Protocol.CMD_BEEP, Protocol.BEEP_READY.toByte())
        }
        wifi.onBleReady()
        statusJob?.cancel()
        statusJob = scope.launch {
            while (true) { delay(5 * 60_000L); ble?.command(Protocol.CMD_GET_STATUS) }
        }
    }

    override fun onPhoto(id: Int, jpeg: ByteArray, reason: Int, diff: Int, takenAt: Long) {
        AppState.log("Photo ${jpeg.size / 1024} KB (" + when (reason) {
            Protocol.REASON_BUTTON -> "button"; Protocol.REASON_REQUEST -> "app"
            Protocol.REASON_QUEUED -> "taken while away"; else -> "auto, change $diff"
        } + ")")
        // One from the card is deleted there only once it's safe here (older clips ignore this for Bluetooth)
        work { pipeline.onPhoto(jpeg, reason, takenAt) { if (reason == Protocol.REASON_QUEUED) ble?.command(Protocol.CMD_PHOTO_DONE, id.toByte()) } }
    }

    override fun onPhotoReady(id: Int, len: Int, reason: Int, diff: Int, takenAt: Long) {
        work {
            val jpeg = wifi.fetch(id, len)
            if (jpeg == null) { AppState.log("Couldn't fetch a photo over Wi-Fi"); return@work }
            if (reason != Protocol.REASON_QUEUED) ble?.command(Protocol.CMD_PHOTO_DONE, id.toByte())
            AppState.log("Photo over Wi-Fi")
            onPhoto(id, jpeg, reason, diff, takenAt)
        }
    }

    override fun onMic(data: ByteArray, rate: Int, codec: Int, purpose: Int) {
        AppState.log("Recording ${data.size * 1000L / rate} ms")
        talkWatch?.cancel()
        val wake = purpose == 2
        if (!wake && System.currentTimeMillis() < dropAnswerUntil) { dropAnswerUntil = 0; AppState.log("Not used: you had already tapped an answer"); return }
        if (data.size < rate / 4) scope.launch {
            speech.speak(listOf(com.kotobalens.audio.Say("I didn't hear anything.", true)), online = false)
        }
        if (data.size < rate / 4) AppState.talkStepTo(if (wake) "Didn't hear anything after \"${settings.wakeName}\". Say it again, then your question."
            else "The recording was too short. Tap Talk and speak, then tap Stop.")
        else AppState.talkStepTo("understanding")
        work { pipeline.onVoice(data, rate, codec, wake) }
    }

    private val batteryWatch = BatteryWatch()

    /**
     * The clip's battery is getting low: a notification, and said out loud if the clip is talking to you anyway (not
     * while paused or not capturing: you may be somewhere quiet). Taken back once it has been charged.
     */
    private fun checkBattery(percent: Int, millivolts: Int) {
        val was = batteryWatch.low
        val warn = batteryWatch.reading(percent, millivolts, android.os.SystemClock.elapsedRealtime())
        val nm = getSystemService(NotificationManager::class.java)
        if (was && !batteryWatch.low) nm.cancel(BATTERY_NOTIFICATION_ID)
        if (warn == null || !settings.batteryWarning) return
        val text = BatteryWatch.text(warn)
        AppState.log(text)
        nm.createNotificationChannel(NotificationChannel("battery", "Clip battery", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(BATTERY_NOTIFICATION_ID, Notification.Builder(this, "battery").setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Charge the clip").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build())
        if (AppState.capturing.value && !AppState.paused.value && !AppState.talking())
            work { speech.speak(listOf(com.kotobalens.audio.Say(text.replace("%", " percent"), true)), online = false) }
    }

    /** A short buzz: the clip heard "Hi ESP" (with no speaker on it, nothing else says so). */
    @Suppress("DEPRECATION")
    private fun buzz() {
        runCatching {
            getSystemService(android.os.Vibrator::class.java)?.vibrate(
                android.os.VibrationEffect.createOneShot(120, android.os.VibrationEffect.DEFAULT_AMPLITUDE),
                android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build(),
            )
        }
    }

    override fun onEvent(ev: Int, arg: Int) {
        when (ev) {
            // Two presses while a timer or reminder is going off: done
            Protocol.EV_PRESS_2 -> if (com.kotobalens.assist.AlertService.finish(this, snooze = false).isEmpty()) work { pipeline.onDoublePress() }
            Protocol.EV_TALK_START -> {
                speech.stop()
                if (arg == 2 && settings.wakeBuzz) buzz()
                AppState.busy.value = if (arg == 2) "Listening after \"${settings.wakeName}\"…" else "Recording… (press once to stop)"
                if (arg == 2 || AppState.talkStep.value != "answer") AppState.talkStepTo(if (arg == 2) "wake" else "recording")
                talkWatch?.cancel()
                talkWatch = scope.launch {
                    delay(16_000)
                    if (AppState.talkStep.value == "wake" || AppState.talkStep.value == "recording" ||
                        AppState.talkStep.value == "answer" || AppState.talkStep.value == "understanding")
                        nothingCame("The clip didn't send a recording. Try again.")
                }
            }
            Protocol.EV_PAUSE -> {
                // Resuming on the clip (hold 2 s, or a voice resume made while the phone was away) while not
                // capturing starts capturing
                if (arg == 0 && !AppState.capturing.value) { setCapturing(true); return }
                if (arg == 1 && !AppState.capturing.value) return
                val changed = AppState.paused.value != (arg == 1)
                AppState.paused.value = arg == 1
                if (arg == 1) speech.stop()
                if (changed) { privacy.userChanged(); AppState.log(if (arg == 1) "Paused on the clip" else "Resumed on the clip") }
            }
            Protocol.EV_CAPTURE -> if (arg == 1) {
                // "Kotoba start capturing Japanese": the same as Home → Start capturing, in Japanese mode
                settings.mode = "narrate"
                setCapturing(true)                    // (un-pauses too, as a choice of yours that a private place respects)
                AppState.log("Voice: start capturing (Japanese)")
            } else {
                // "Kotoba stop capturing Japanese" (clip firmware 2.0.98): a pause, like Home → Pause.
                // Later firmware pauses on the clip and sends EV_PAUSE instead.
                if (AppState.capturing.value && !AppState.paused.value) setPaused(true)
                AppState.log("Voice: pause capturing")
            }
            Protocol.EV_WIFI_ONLY -> com.kotobalens.video.WifiOnly.answered(arg)
            Protocol.EV_PAIRING -> AppState.log("Clip is in pairing mode")
            Protocol.EV_SLEEPING -> AppState.log("Clip is going to sleep (press its button to wake it)")
            Protocol.EV_VIDEO -> {
                AppState.clipVideo.value = when (arg) {
                    1 -> if (AppState.clipVideo.value.contains("live")) "rec+live" else "rec"
                    else -> if (AppState.clipVideo.value.contains("live")) "live" else "off"
                }
                AppState.clipVideoSaid.value = AppState.clipVideoSaid.value.first + 1 to arg
                when (arg) {
                    2 -> AppState.log("Video stopped: the clip's microSD card is full")
                    3 -> AppState.log("Video couldn't start; the clip's message above says why")
                    4 -> AppState.log("Video stopped: the microSD card had an error")
                }
                scope.launch { ble?.command(Protocol.CMD_GET_STATUS) }
            }
        }
    }

    override fun onStatus(json: String) {
        runCatching {
            val o = JSONObject(json)
            val fw = o.optString("fw", AppState.clipFirmware.value)
            AppState.trialRuns(fw)
            if (fw != AppState.clipFirmware.value) { AppState.clipFirmware.value = fw; pushClipConfig() }     // (some settings only go to newer clips)
            if (o.optBoolean("divider")) {
                AppState.battery.value = o.optInt("bat", -1)
                AppState.batteryMv.value = o.optInt("mv", 0)
                checkBattery(AppState.battery.value, AppState.batteryMv.value)
            }
            AppState.clipHasSpeaker.value = o.optBoolean("speaker")
            AppState.clipHasMic.value = o.optBoolean("mic")
            // The app decides pause (yours, the location privacy pause, or not capturing). The clip only reports
            // its state; if it differs (it restarted, or missed a message), it's told again.
            if (o.has("paused") && o.optBoolean("paused") != (AppState.paused.value || !AppState.capturing.value)) sendPause()
            AppState.clipProto.value = o.optInt("proto", 1)
            AppState.clipSdCard.value = o.optBoolean("sd")
            AppState.clipQueued.value = o.optInt("queued")
            if (o.has("vid")) {
                AppState.clipVideo.value = o.optString("vid", "off")
                AppState.clipVideoSec.value = o.optInt("vs")
                AppState.clipVideoFps.value = o.optInt("vf") / 10f
                AppState.clipVideoDrops.value = o.optInt("vd")
                AppState.clipVideoSize.value = "${o.optInt("vw")}x${o.optInt("vh")}"
                o.optString("vcam").takeIf { it.isNotEmpty() }?.let { AppState.clipCamera.value = it }
                AppState.clipVideoFreeMb.value = o.optLong("vfree", -1)
                AppState.clipSdFast.value = o.optBoolean("vmmc")
                AppState.clipPageKey.value = o.optString("pk")
            }
            if (o.has("vc")) {
                AppState.clipVoice.value = o.optInt("vc")
                AppState.clipVad.value = o.optInt("vv")
                AppState.clipWord.value = o.optInt("ww")
            }
            val rest = o.optBoolean("rest")
            if (rest != AppState.clipResting.value) { AppState.clipResting.value = rest; post(statusText(AppState.conn.value)) }
            wifi.onStatus(o)
        }
    }

    override fun onOtaAck(offset: Long, state: Int) = updater.onOtaAck(offset, state)
}
