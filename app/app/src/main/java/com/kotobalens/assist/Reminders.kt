package com.kotobalens.assist

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.kotobalens.AppState
import com.kotobalens.MainActivity
import com.kotobalens.data.TextFiles
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Timers and reminders: one list, kept in a file, with one exact alarm set for whichever is next. Works without the
 * clip, the AI or the app being open; Android wakes the phone for it. After a restart, an update of the app or a new
 * time zone, [AlertReceiver] sets the alarm again.
 */
object Reminders {
    private val lock = Any()
    @Volatile private var loaded = false
    /** Everything still to come, and what went off in the last day. Screens watch this. */
    val list = MutableStateFlow<List<Reminder>>(emptyList())

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "reminders.json")
    private fun zone(): ZoneId = ZoneId.systemDefault()

    fun load(ctx: Context) = synchronized(lock) {
        if (loaded) return@synchronized
        val f = file(ctx)
        list.value = if (!f.exists()) emptyList() else try { ReminderList.read(f.readText()) } catch (e: Exception) {
            // Never lose them without a word: the file is kept aside and the log says so
            AppState.log("Reminders: the saved list couldn't be read (${e.message}); kept as reminders.bad.json")
            f.renameTo(File(f.parentFile, "reminders.bad.json"))
            emptyList()
        }
        loaded = true
    }

    /** Changes the list and saves it. The alarm is set by the caller's [schedule]. */
    private fun change(ctx: Context, block: (List<Reminder>) -> List<Reminder>) = synchronized(lock) {
        load(ctx)
        val new = block(list.value)
        TextFiles.writeAtomically(file(ctx), ReminderList.write(new))
        list.value = new
    }

    private var lastId = 0L
    /** The time, but never the same twice (two can be added in the same millisecond). */
    private fun newId(): Long = synchronized(lock) { maxOf(System.currentTimeMillis(), lastId + 1).also { lastId = it } }

    class Added(val saved: List<Reminder>, val exact: Boolean)

    /**
     * Saves these and sets the alarm. Returns them as read back from the phone's storage, so what is confirmed out
     * loud is what is really there. Throws if they couldn't be saved.
     */
    fun add(ctx: Context, requests: List<TimeWords.Request>): Added {
        val now = System.currentTimeMillis()
        val made = requests.map { r -> ReminderList.make(r, newId(), now, zone()) }
        return restore(ctx, made)
    }

    /** Puts back ones that were cancelled (Undo), adds a snoozed one, or saves a changed one in place of itself. */
    fun restore(ctx: Context, made: List<Reminder>): Added {
        val ids = made.map { it.id }.toSet()
        var before = emptyList<Reminder>()
        change(ctx) { l -> before = l; l.filter { it.id !in ids } + made }
        val exact = try { schedule(ctx) } catch (e: Exception) {
            // No alarm would ever come, so it isn't kept either: "nothing was added" has to be true
            runCatching { change(ctx) { l -> l.filter { it.id !in ids } + before.filter { it.id in ids } } }
            throw IllegalStateException("Android didn't let me set the alarm", e)
        }
        val back = ReminderList.read(file(ctx).readText()).filter { it.id in ids }
        check(back.size == made.size) { "it couldn't be saved" }
        // For the log: what was really set, and whether it can be seen while it runs
        for (r in back) AppState.log("Alarm set for ${at(r.due)}" + (if (exact) "" else " (Android may be a few minutes late)") + when {
            Alerts.notificationsOff(ctx) -> "; notifications are off for this app"
            r.timer && Alerts.countdownOff(ctx) -> "; the \"Running timers\" notification is off in Android's settings"
            else -> ""
        })
        return Added(back.sortedBy { it.due }, exact)
    }

    fun remove(ctx: Context, ids: Set<Long>) {
        change(ctx) { l -> l.filter { it.id !in ids } }
        schedule(ctx)
    }

    /** Takes the ones that are due now (AlertService says them) and sets the alarm for the next. */
    fun takeDue(ctx: Context): List<Reminder> {
        var fired = emptyList<Reminder>()
        change(ctx) { l -> ReminderList.fire(l, System.currentTimeMillis(), zone()).also { fired = it.fired }.list }
        schedule(ctx)
        return fired
    }

    /** [takeDue], but one that's due is never lost, even if the phone's storage is full. */
    fun due(ctx: Context): List<Reminder> = try { takeDue(ctx) } catch (e: Exception) {
        AppState.log("Reminders: couldn't save that it went off ($e)")
        synchronized(lock) {
            // Remembered for now, though not in the file, so it doesn't ring over and over; and the next one still gets its alarm
            val f = ReminderList.fire(list.value, System.currentTimeMillis(), zone())
            list.value = f.list
            runCatching { schedule(ctx) }
            f.fired
        }
    }

    fun snooze(ctx: Context, r: Reminder, minutes: Int = 10): Added {
        val now = System.currentTimeMillis()
        return restore(ctx, listOf(ReminderList.snoozed(r, newId(), now, minutes)))
    }

    /** A new time zone, a changed clock, a restart or an update: work the times out again and set the alarm. */
    fun rescheduleAll(ctx: Context) {
        change(ctx) { l -> ReminderList.tidy(ReminderList.rezone(l, System.currentTimeMillis(), zone()), System.currentTimeMillis()) }
        schedule(ctx)
    }

    private fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone()).format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))

    fun nowLocal(): LocalDateTime = LocalDateTime.now()

    private fun alarmIntent(ctx: Context) = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, AlertReceiver::class.java).setAction(AlertReceiver.DUE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun exactAllowed(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Sets the phone's alarm for the next one. False if Android only allows an inexact one (a few minutes late). */
    fun schedule(ctx: Context): Boolean = synchronized(lock) {          // (two at once could leave the later alarm set)
        val app = ctx.applicationContext
        load(app)
        val am = app.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(app)
        val next = ReminderList.next(list.value)
        // (the countdown is only for show: if Android refuses it, the alarm is still set)
        runCatching { Alerts.countdown(app, list.value.filter { it.active && it.timer }.minByOrNull { it.due }) }
            .onFailure { AppState.log("Timer: its notification couldn't be shown ($it)") }
        if (next == null) { am.cancel(pi); return@synchronized true }
        val at = maxOf(next.due, System.currentTimeMillis() + 100)
        if (exactAllowed(app)) try {
            // An alarm clock alarm: exact even while the phone sleeps, and Android shows its alarm icon
            val show = PendingIntent.getActivity(app, 7, Intent(app, MainActivity::class.java).putExtra(MainActivity.OPEN, "agenda"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
            return@synchronized true
        } catch (e: SecurityException) { AppState.log("Reminders: Android refused an exact alarm") }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        false
    }
}
