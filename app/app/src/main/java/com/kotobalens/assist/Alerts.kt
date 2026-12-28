package com.kotobalens.assist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.kotobalens.AppLog
import com.kotobalens.AppState
import com.kotobalens.trying
import com.kotobalens.MainActivity
import com.kotobalens.NarratorService
import com.kotobalens.R
import com.kotobalens.ai.Gemini
import com.kotobalens.audio.Say
import com.kotobalens.audio.Speech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZoneId

/** The notifications for timers, reminders and confirmations that couldn't be spoken. */
object Alerts {
    private const val DUE = "reminders"
    private const val QUIET = "timers"
    const val RINGING_ID = 20
    private const val COUNTDOWN_ID = 21
    private const val CONFIRM_ID = 22
    private const val MISSED_ID = 30          // and up, one for each

    /** What is going off right now (empty: nothing). */
    val ringing = MutableStateFlow<List<Reminder>>(emptyList())

    private fun manager(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(DUE, "Timers and reminders", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When a timer or reminder goes off"; enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(QUIET, "Running timers", NotificationManager.IMPORTANCE_LOW).apply {
            description = "The time left on a running timer"
        })
        return nm
    }

    private fun open(ctx: Context) = PendingIntent.getActivity(ctx, 8, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.OPEN, "agenda"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(ctx: Context, what: String, id: Long, note: Int): PendingIntent = PendingIntent.getBroadcast(ctx,
        (what + id).hashCode(), Intent(ctx, AlertReceiver::class.java).setAction(what).putExtra("id", id).putExtra("note", note),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun title(r: Reminder) = if (r.timer) Spoken.timerName(r).replaceFirstChar { it.uppercase() } + " done" else r.text

    private fun base(ctx: Context, channel: String) = Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_notification)
        .setContentIntent(open(ctx)).setVisibility(Notification.VISIBILITY_PRIVATE)

    fun ringingNotification(ctx: Context, list: List<Reminder>): Notification {
        manager(ctx)
        val b = base(ctx, DUE).setCategory(Notification.CATEGORY_ALARM).setOngoing(true)
            .setContentTitle(if (list.size == 1) title(list[0]) else "${list.size} reminders")
            .setContentText(if (list.size == 1) (if (list[0].timer) "Time's up" else "Reminder") else list.joinToString(", ") { title(it) })
            .setDeleteIntent(action(ctx, AlertReceiver.DONE, 0, 0))
            .addAction(Notification.Action.Builder(null, "Done", action(ctx, AlertReceiver.DONE, 0, 0)).build())
            .addAction(Notification.Action.Builder(null, "In 10 minutes", action(ctx, AlertReceiver.SNOOZE, 0, 0)).build())
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    /** One that nobody answered, or that couldn't be said (the phone was off): stays until you clear it. */
    fun leave(ctx: Context, r: Reminder, why: String) {
        val note = MISSED_ID + (r.id % 1000).toInt()
        manager(ctx).notify(note, base(ctx, DUE).setCategory(Notification.CATEGORY_REMINDER).setOnlyAlertOnce(true)
            .setContentTitle(title(r)).setContentText(why).setShowWhen(true).setWhen(r.due).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Done", action(ctx, AlertReceiver.CLEAR, r.id, note)).build()).build())
    }

    /** The running timer, counting down in the notification shade. */
    fun countdown(ctx: Context, r: Reminder?) {
        val nm = manager(ctx)
        val left = (r?.due ?: 0) - System.currentTimeMillis()
        if (r == null || left <= 0) { nm.cancel(COUNTDOWN_ID); return }
        nm.notify(COUNTDOWN_ID, base(ctx, QUIET).setContentTitle(Spoken.timerName(r).replaceFirstChar { it.uppercase() })
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_STOPWATCH)
            .setWhen(r.due).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true).setTimeoutAfter(left + 1000)
            .addAction(Notification.Action.Builder(null, "Cancel", action(ctx, AlertReceiver.CANCEL, r.id, COUNTDOWN_ID)).build()).build())
    }

    /** A confirmation you may not have heard (a call, the volume off, no voice): shown and buzzed instead. */
    fun confirmation(ctx: Context, text: String) {
        manager(ctx).notify(CONFIRM_ID, base(ctx, DUE).setCategory(Notification.CATEGORY_STATUS).setContentTitle("Kotoba Lens")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setTimeoutAfter(10 * 60_000L).build())
    }

    // What is ringing is also kept in storage: if Android ends the app in the middle, it's shown as missed, not lost
    private fun kept(ctx: Context) = ctx.applicationContext.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    fun keepRinging(ctx: Context, list: List<Reminder>) { kept(ctx).edit().putString("ringing", ReminderList.write(list)).commit() }
    /** Anything that was ringing when the app was last ended. */
    fun recover(ctx: Context) {
        if (ringing.value.isNotEmpty()) return
        val was = runCatching { ReminderList.read(kept(ctx).getString("ringing", "") ?: "") }.getOrDefault(emptyList())
        if (was.isEmpty()) return
        keepRinging(ctx, emptyList())
        for (r in was) leave(ctx, r, "You may have missed this")
    }

    fun clear(ctx: Context, note: Int) = ctx.getSystemService(NotificationManager::class.java).cancel(note)

    /** Notifications are on, but the running timer's own kind is switched off in Android's settings: nothing would show. */
    fun countdownOff(ctx: Context) = manager(ctx).getNotificationChannel(QUIET)?.importance == NotificationManager.IMPORTANCE_NONE

    fun notificationsOff(ctx: Context) = !ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
}

/** Android's alarm, the notification buttons, and the moments when the alarm has to be set again. */
class AlertReceiver : BroadcastReceiver() {
    companion object {
        const val DUE = "com.kotobalens.DUE"
        const val DONE = "com.kotobalens.DONE"
        const val SNOOZE = "com.kotobalens.SNOOZE"
        const val CANCEL = "com.kotobalens.CANCEL_TIMER"
        const val CLEAR = "com.kotobalens.CLEAR"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        AppLog.init(app)
        when (intent.action) {
            DUE -> { AppState.log("Alarm: Android says a timer or reminder is due"); AlertService.ring(app) }
            DONE -> AlertService.finish(app, snooze = false)
            SNOOZE -> AlertService.finish(app, snooze = true)
            CANCEL -> safely { Reminders.remove(app, setOf(intent.getLongExtra("id", 0))); AppState.log("Timer cancelled from its notification") }
            CLEAR -> Alerts.clear(app, intent.getIntExtra("note", 0))
            Intent.ACTION_BOOT_COMPLETED -> {
                // Anything that should have gone off while the phone was off is shown, not lost
                safely { for (r in Reminders.takeDue(app)) Alerts.leave(app, r, "Missed while the phone was off") }
                safely { Alerts.recover(app) }
                safely { Reminders.rescheduleAll(app) }
            }
            Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> safely { Reminders.rescheduleAll(app) }
        }
    }

    private fun safely(block: () -> Unit) { runCatching(block).onFailure { AppState.log("Reminders: $it") } }
}

/**
 * Says a timer or reminder out loud when it's due, with a notification that has Done and In 10 minutes. Said again a
 * few times until you answer: tap a button, press the clip twice, or say "Hi ESP, done". Uses the app's own speech
 * (earbuds, phone or clip speaker) when it's running, and the phone's voice when it isn't.
 */
class AlertService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + com.kotobalens.AppLog.errors("a reminder"))
    private var job: Job? = null
    @Volatile private var last = 0
    private var own: Speech? = null
    private var wake: PowerManager.WakeLock? = null

    companion object {
        @Volatile private var instance: AlertService? = null
        private var hold: PowerManager.WakeLock? = null

        fun ring(ctx: Context) {
            // Android keeps the phone awake only until the receiver returns: hold it until the service is up
            val h = hold ?: ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KotobaLens:due")
                .apply { setReferenceCounted(false) }.also { hold = it }
            h.acquire(10_000)
            try { ctx.startForegroundService(Intent(ctx, AlertService::class.java)) }
            catch (e: Exception) {
                // Android didn't allow it: the notification still comes, with its sound
                AppState.log("Reminder: couldn't start speaking (${e.javaClass.simpleName}); shown as a notification")
                for (r in Reminders.due(ctx)) Alerts.leave(ctx, r, if (r.timer) "Time's up" else "Reminder")
            }
        }

        /** Done, or again in 10 minutes. Returns what is confirmed, or "" if nothing was going off. */
        fun finish(ctx: Context, snooze: Boolean): String {
            val was = Alerts.ringing.value
            Alerts.ringing.value = emptyList()
            if (was.isNotEmpty()) Alerts.keepRinging(ctx, emptyList())
            instance?.quit()
            if (was.isEmpty()) return ""
            if (!snooze) return "Done."
            return try { was.forEach { Reminders.snooze(ctx, it) }; "OK, again in 10 minutes." }
            catch (e: Exception) { AppState.log("Snooze failed: ${e.message}"); "I couldn't snooze it. It won't come again." }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        last = startId
        Alerts.recover(this)
        val due = Reminders.due(this)
        Alerts.ringing.update { it + due }
        if (due.isNotEmpty()) Alerts.keepRinging(this, Alerts.ringing.value)
        val now = Alerts.ringing.value
        val n = Alerts.ringingNotification(this, now)
        // (media playback: from Android 17 on, a "short service" isn't allowed to make a sound)
        if (Build.VERSION.SDK_INT >= 29) startForeground(Alerts.RINGING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(Alerts.RINGING_ID, n)
        if (now.isEmpty()) { quit(); return START_NOT_STICKY }
        if (due.isEmpty()) return START_NOT_STICKY            // already being said
        AppState.log("Going off: " + com.kotobalens.AppLog.hide(due.joinToString("; ") { if (it.timer) Spoken.timerName(it) else it.text }))
        // (again for each one, so a second reminder in the middle gets its full time too)
        (wake ?: getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KotobaLens:reminder")
            .apply { setReferenceCounted(false) }.also { wake = it }).acquire(5 * 60_000L)
        job?.cancel()
        job = scope.launch { say() }
        return START_NOT_STICKY
    }

    private suspend fun say() {
        delay(1200)                                             // after the notification's own sound
        for (gap in listOf(20_000L, 30_000L, 40_000L, 0L)) {
            // (looked up each time: the clip may connect or disconnect in between)
            val speech = NarratorService.instance?.speech ?: own ?: Speech(applicationContext, Gemini(applicationContext)) { null }.also { own = it }
            var waited = 0
            while (AppState.talking() && waited < 15_000) { delay(500); waited += 500 }      // you're talking: let you finish
            val list = Alerts.ringing.value
            if (list.isEmpty()) return
            val text = list.joinToString(" ") { Spoken.due(it, System.currentTimeMillis(), ZoneId.systemDefault()) }
            val heard = trying { speech.speak(listOf(Say(text, true)), online = false, alert = true) }.getOrDefault(false) && !speech.volumeOff(alert = true)
            currentCoroutineContext().ensureActive()            // answered while it was speaking: nothing more to show
            if (!heard) {
                AppState.log("Reminder couldn't be spoken (a call, or the volume is off): sounding the notification again")
                getSystemService(NotificationManager::class.java).notify(Alerts.RINGING_ID, Alerts.ringingNotification(this, list))
            }
            if (gap > 0) delay(gap)
        }
        leaveAndQuit("You may have missed this")
    }

    private fun leaveAndQuit(why: String) {
        val list = Alerts.ringing.value
        Alerts.ringing.value = emptyList()
        Alerts.keepRinging(applicationContext, emptyList())
        quit()
        for (r in list) Alerts.leave(applicationContext, r, why)
    }

    private fun quit() {
        job?.cancel()
        // Not if another one has just come due and is on its way in: stopping then would crash the app
        if (stopSelfResult(last)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        own?.shutdown(); own = null
        runCatching { if (wake?.isHeld == true) wake?.release() }
        super.onDestroy()
    }
}

/** Says a confirmation when the clip's service isn't running (from the app's own screens), or shows it if it can't. */
object Voice {
    suspend fun say(ctx: Context, text: String) {
        if (text.isEmpty()) return
        val app = ctx.applicationContext
        val running = NarratorService.instance?.speech
        val speech = running ?: Speech(app, Gemini(app)) { null }
        try {
            val heard = trying { speech.speak(listOf(Say(text, true)), online = false) }.getOrDefault(false) && !speech.volumeOff()
            if (!heard) Alerts.confirmation(app, text)
        } finally { if (running == null) speech.shutdown() }
    }
}
