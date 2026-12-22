package com.kotobalens.assist

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** A timer or a reminder. */
data class Reminder(
    val id: Long,
    val timer: Boolean,
    /** What to remind you of; a timer's name, or "". */
    val text: String,
    /** When it goes off next, in milliseconds since 1970. */
    val due: Long,
    /**
     * The clock time you asked for (2026-12-22T18:00), so "at 6" stays 6 o'clock where you are if you travel. For a
     * repeating one, its first time. "" for a timer or "in 20 minutes": those are a length of time, not a clock time.
     */
    val at: String = "",
    /** "", "daily", "weekdays", "weekly" or "monthly". */
    val repeat: String = "",
    /** A timer's length. */
    val seconds: Long = 0,
    /** When it went off for the last time (0: still to come). */
    val done: Long = 0,
) {
    val active get() = done == 0L

    fun toJson(): JSONObject = JSONObject().put("id", id).put("timer", timer).put("text", text).put("due", due).put("at", at)
        .put("repeat", repeat).put("seconds", seconds).put("done", done)

    companion object {
        fun from(o: JSONObject) = Reminder(o.getLong("id"), o.optBoolean("timer"), o.optString("text"), o.getLong("due"),
            o.optString("at"), o.optString("repeat"), o.optLong("seconds"), o.optLong("done"))
    }
}

/** What happens to the list of timers and reminders as time passes. No Android code, so it is unit tested. */
object ReminderList {
    val REPEATS = setOf("daily", "weekdays", "weekly", "monthly")
    /** Ones that have gone off stay visible (as done) for this long. */
    private const val KEEP_DONE_MS = 24 * 3_600_000L

    fun local(ms: Long, zone: ZoneId): LocalDateTime = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()
    fun millis(t: LocalDateTime, zone: ZoneId): Long = t.atZone(zone).toInstant().toEpochMilli()

    fun write(list: List<Reminder>): String = JSONArray(list.map { it.toJson() }).toString()
    fun read(text: String): List<Reminder> {
        if (text.isBlank()) return emptyList()
        val a = JSONArray(text)
        return (0 until a.length()).map { Reminder.from(a.getJSONObject(it)) }
    }

    fun make(r: TimeWords.Request, id: Long, now: Long, zone: ZoneId): Reminder = when (r) {
        is TimeWords.Request.Timer -> Reminder(id, true, r.label, now + r.seconds * 1000, seconds = r.seconds)
        is TimeWords.Request.Reminder -> {
            val at = if (r.repeat == "weekdays") TimeWords.nextAfter(r.at, r.repeat, local(now, zone)) else r.at
            Reminder(id, false, r.text, millis(at, zone), if (r.clock) at.toString() else "", r.repeat)
        }
    }

    /** The next one to go off, or null. */
    fun next(list: List<Reminder>): Reminder? = list.filter { it.active }.minByOrNull { it.due }

    class Fired(val list: List<Reminder>, val fired: List<Reminder>)

    /** Takes the ones that are due: single ones become done, repeating ones move on to their next time. */
    fun fire(list: List<Reminder>, now: Long, zone: ZoneId): Fired {
        // (half a second early counts: alarms can come a few milliseconds before their time)
        val due = list.filter { it.active && it.due <= now + 500 }.sortedBy { it.due }
        val ids = due.map { it.id }.toSet()
        return Fired(tidy(list.map { r ->
            if (r.id !in ids) r
            else if (r.repeat.isEmpty() || r.at.isEmpty()) r.copy(done = now)
            else r.copy(due = millis(TimeWords.nextAfter(LocalDateTime.parse(r.at), r.repeat, local(maxOf(now, r.due), zone)), zone))
        }, now), due)
    }

    fun tidy(list: List<Reminder>, now: Long) = list.filter { it.active || now - it.done < KEEP_DONE_MS }

    /** The phone moved to another time zone (or its clock was set): clock times are kept, so "at 6" is 6 here. */
    fun rezone(list: List<Reminder>, now: Long, zone: ZoneId): List<Reminder> = list.map { r ->
        if (!r.active || r.at.isEmpty()) return@map r
        val at = LocalDateTime.parse(r.at)
        if (r.repeat.isEmpty()) r.copy(due = millis(at, zone))
        // One that is due but hasn't gone off yet keeps its time, so it isn't skipped
        else if (r.due <= now) r
        else r.copy(due = millis(TimeWords.nextAfter(at, r.repeat, local(now, zone)), zone))
    }

    /** Again in [minutes]: a new, single one, so a repeating reminder keeps its own times. */
    fun snoozed(r: Reminder, id: Long, now: Long, minutes: Int) =
        Reminder(id, r.timer, r.text, now + minutes * 60_000L, seconds = if (r.timer) minutes * 60L else 0)

    /** The same one, [seconds] later (or earlier). Null if it would already be over. */
    fun shifted(r: Reminder, seconds: Long, now: Long, zone: ZoneId): Reminder? {
        val due = r.due + seconds * 1000
        if (due <= now || r.repeat.isNotEmpty()) return null
        return r.copy(due = due, at = if (r.at.isEmpty()) "" else local(due, zone).toString(), seconds = if (r.timer) (r.seconds + seconds).coerceAtLeast(1) else 0)
    }

    /** "All my timers", "every reminder": but not "my every day pills reminder", which is one that repeats. */
    fun everyOne(said: String) = Regex("\\b(all|both|everything|every (one|single|timer|reminder|alarm)|each (one|timer|reminder))\\b").containsMatchIn(said.lowercase())

    /**
     * The ones you mean by "the pasta timer", "my 6 o'clock reminder" or "the 10 minute timer". Empty: nothing like
     * it. More than one: it's unclear, so nothing should be cancelled yet.
     */
    fun matching(list: List<Reminder>, said: String, target: String, now: Long, zone: ZoneId): List<Reminder> {
        val text = TimeWords.normal(said.ifBlank { target })
        val timers = Regex("\\btimers?\\b|\\bcount ?down\\b").containsMatchIn(text)
        val reminders = Regex("\\breminders?\\b|\\bremind\\b").containsMatchIn(text)
        val pool = list.filter { it.active && (timers == reminders || it.timer == timers) }.sortedBy { it.due }
        if (pool.isEmpty()) return emptyList()
        if (everyOne(text)) return pool
        val generic = setOf("timer", "reminder", "cancel", "delete", "remove", "stop", "clear", "turn", "off", "please", "remind", "set", "minute",
            "hour", "second", "oclock", "pm", "am", "can", "you", "about", "one", "no")
        // By name
        val words = (Search.words(target) + Search.words(text)) - generic
        val named = words.filter { w -> w.none(Char::isDigit) }.let { ws -> pool.filter { r -> ws.any { it in Search.words(r.text) } } }
        if (named.size == 1) return named
        val from = named.ifEmpty { pool }
        // By length ("the 10 minute timer") or by time ("my 6 o'clock reminder")
        TimeWords.seconds(text)?.let { s -> from.filter { it.timer && it.seconds == s }.let { if (it.isNotEmpty()) return it } }
        TimeWords.find(text, local(now, zone))?.let { f ->
            if (f.seconds == null) from.filter { r -> local(r.due, zone).let { d -> d.minute == f.at.minute && d.hour % 12 == f.at.hour % 12 } }
                .let { if (it.isNotEmpty()) return it }
        }
        if (named.isNotEmpty()) return named
        return if (words.isEmpty() || pool.size == 1 && words.all { it.any(Char::isDigit) }) pool else emptyList()
    }
}
