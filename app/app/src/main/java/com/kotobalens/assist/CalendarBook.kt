package com.kotobalens.assist

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.kotobalens.Settings
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The phone's own calendar (Google, Samsung or any account on the phone). Events are read and written on the phone;
 * what's in your calendar is never sent to the AI.
 */
@SuppressLint("MissingPermission")            // every call checks allowed() first
class CalendarBook(private val ctx: Context) {
    class Cal(val id: Long, val name: String, val account: String, val color: Int, val writable: Boolean, val primary: Boolean)

    companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        fun allowed(ctx: Context) = PERMISSIONS.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    }

    fun allowed() = allowed(ctx)

    fun calendars(): List<Cal> {
        if (!allowed()) return emptyList()
        val c = CalendarContract.Calendars.CONTENT_URI
        val cols = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.VISIBLE)
        val out = ArrayList<Cal>()
        ctx.contentResolver.query(c, cols, null, null, null)?.use { q ->
            while (q.moveToNext()) if (q.getInt(6) == 1) out.add(Cal(q.getLong(0), q.getString(1) ?: "Calendar", q.getString(2) ?: "", q.getInt(3),
                q.getInt(4) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR, q.getInt(5) == 1))
        }
        return out
    }

    /** Where new events go: the one chosen in Settings, else the account's main calendar, else any that can be written to. */
    fun target(): Cal? {
        val w = calendars().filter { it.writable }
        val chosen = Settings.get(ctx).calendarId
        return w.firstOrNull { it.id == chosen } ?: w.firstOrNull { it.primary } ?: w.firstOrNull()
    }

    private fun local(ms: Long, allDay: Boolean): LocalDateTime =
        Instant.ofEpochMilli(ms).atZone(if (allDay) ZoneOffset.UTC else ZoneId.systemDefault()).toLocalDateTime()

    /** Events between two times, soonest first (shown calendars only; ones you declined are left out). */
    fun events(from: LocalDateTime, to: LocalDateTime): List<Spoken.Event> {
        if (!allowed()) return emptyList()
        val zone = ZoneId.systemDefault()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            // (a day either side: all-day events are kept in UTC; the exact times are checked below)
            ContentUris.appendId(it, ReminderList.millis(from.minusDays(1), zone)); ContentUris.appendId(it, ReminderList.millis(to.plusDays(1), zone))
        }.build()
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS)
        val out = ArrayList<Spoken.Event>()
        ctx.contentResolver.query(uri, cols, CalendarContract.Instances.VISIBLE + " = 1", null, CalendarContract.Instances.BEGIN + " ASC")?.use { q ->
            while (q.moveToNext()) {
                if (q.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                val allDay = q.getInt(4) == 1
                val e = Spoken.Event(q.getString(1) ?: "", local(q.getLong(2), allDay), local(q.getLong(3), allDay), allDay, q.getString(5) ?: "", q.getLong(0))
                if (e.start < to && (e.end > from || e.start >= from)) out.add(e)
            }
        }
        return out.sortedWith(compareBy({ it.start }, { it.title }))
    }

    /** Adds an event and returns it as the calendar has it now. Throws, with a reason to say, if it isn't there. */
    fun add(e: Spoken.Event): Spoken.Event {
        val cal = target() ?: throw IllegalStateException("there's no calendar on this phone that I can add to")
        val zone = ZoneId.systemDefault()
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, cal.id)
            put(CalendarContract.Events.TITLE, e.title)
            put(CalendarContract.Events.EVENT_LOCATION, e.place)
            put(CalendarContract.Events.ALL_DAY, if (e.allDay) 1 else 0)
            if (e.allDay) {
                put(CalendarContract.Events.DTSTART, e.start.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
                put(CalendarContract.Events.DTEND, e.end.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
                put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
            } else {
                put(CalendarContract.Events.DTSTART, ReminderList.millis(e.start, zone))
                put(CalendarContract.Events.DTEND, ReminderList.millis(e.end, zone))
                put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
            }
        }
        val id = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)?.lastPathSegment?.toLongOrNull()
            ?: throw IllegalStateException("the calendar didn't take it")
        val alert = Settings.get(ctx).calendarAlert
        if (alert >= 0 && !e.allDay) runCatching {
            ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, id); put(CalendarContract.Reminders.MINUTES, alert)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            })
        }
        return read(id) ?: throw IllegalStateException("it isn't in the calendar after adding it")
    }

    private fun read(id: Long): Spoken.Event? = ctx.contentResolver.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
        arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_LOCATION, CalendarContract.Events.DELETED), null, null, null)?.use { q ->
        if (!q.moveToFirst() || q.getInt(5) == 1) return null
        val allDay = q.getInt(3) == 1
        Spoken.Event(q.getString(0) ?: "", local(q.getLong(1), allDay), local(q.getLong(2), allDay), allDay, q.getString(4) ?: "", id)
    }

    fun remove(id: Long): Boolean = allowed() &&
        ctx.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null) == 1
}
