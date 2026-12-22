package com.kotobalens.assist

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * What is said back about timers, reminders, places and the calendar. Always made from what was really saved (read
 * back after saving), never from the AI's words, so hearing "set" means it is set. No Android code: unit tested.
 */
object Spoken {
    private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }
    private fun full(s: String) = s.trim().let { if (it.isEmpty() || it.last() in ".!?。") it else "$it." }

    fun timerName(r: Reminder): String =
        TimeWords.durationAsName(r.seconds) + (if (r.text.isNotEmpty()) " ${r.text}" else "") + " timer"

    fun added(r: Reminder, now: LocalDateTime, zone: ZoneId): String {
        val due = ReminderList.local(r.due, zone)
        if (r.timer) return cap(timerName(r)) + " set. It ends at " + TimeWords.clock(due.toLocalTime().withSecond(0).withNano(0)) + "."
        if (r.repeat.isNotEmpty()) return "Reminder set for " + TimeWords.repeats(r.repeat, LocalDateTime.parse(r.at)) + ": " + full(r.text) +
            " The first is " + TimeWords.day(due.toLocalDate(), now.toLocalDate()) + "."
        return "Reminder set for " + TimeWords.moment(due, now) + ": " + full(r.text)
    }

    fun addedAll(list: List<Reminder>, now: LocalDateTime, zone: ZoneId): String = list.joinToString(" ") { added(it, now, zone) }

    /** What is said when it goes off. */
    fun due(r: Reminder, now: Long, zone: ZoneId): String {
        val late = now - r.due > 120_000
        val was = if (late) " It was for " + TimeWords.moment(ReminderList.local(r.due, zone), ReminderList.local(now, zone)) + "." else ""
        return (if (r.timer) "Your " + timerName(r) + " is done." else "Reminder: " + full(r.text)) + was
    }

    private fun left(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(1)
        return TimeWords.duration(if (s >= 3600) s / 60 * 60 else if (s >= 120) s / 60 * 60 else s) + " left"
    }

    fun describe(r: Reminder, now: Long, zone: ZoneId): String = if (r.timer) "the ${timerName(r)}, " + left(r.due - now)
        else r.text.trimEnd('.') + ", " + (if (r.repeat.isNotEmpty()) TimeWords.repeats(r.repeat, LocalDateTime.parse(r.at))
            else TimeWords.moment(ReminderList.local(r.due, zone), ReminderList.local(now, zone)))

    /** "What reminders do I have?" */
    fun list(all: List<Reminder>, now: Long, zone: ZoneId): String {
        val active = all.filter { it.active }.sortedBy { it.due }
        if (active.isEmpty()) return "You have no timers or reminders."
        val timers = active.filter { it.timer }; val rest = active.filterNot { it.timer }
        return listOfNotNull(
            when (timers.size) {
                0 -> null
                1 -> cap(describe(timers[0], now, zone)) + "."
                else -> "You have ${timers.size} timers: " + timers.take(5).joinToString("; ") { describe(it, now, zone) } + "."
            },
            when (rest.size) {
                0 -> null
                1 -> "One reminder: " + describe(rest[0], now, zone) + "."
                else -> "${rest.size} reminders: " + rest.take(5).joinToString("; ") { describe(it, now, zone) } +
                    (if (rest.size > 5) "; and ${rest.size - 5} more" else "") + "."
            }).joinToString(" ")
    }

    fun cancelled(list: List<Reminder>, now: Long, zone: ZoneId): String = if (list.size == 1)
        "Cancelled " + (if (list[0].timer) "the ${timerName(list[0])}" else "the reminder: " + describe(list[0], now, zone)) + "."
        else "Cancelled ${list.size}: " + list.take(5).joinToString("; ") { if (it.timer) "the ${timerName(it)}" else it.text.trimEnd('.') } + "."

    // ------------------------------------------------------------------ calendar
    /** An event as the app reads or adds it. All-day events run from midnight to midnight. */
    data class Event(val title: String, val start: LocalDateTime, val end: LocalDateTime, val allDay: Boolean = false,
                     val place: String = "", val id: Long = 0)

    private fun name(e: Event) = e.title.trim().trimEnd('.').ifEmpty { "Something without a title" }

    fun eventTime(e: Event, now: LocalDateTime): String = if (e.allDay) TimeWords.day(e.start.toLocalDate(), now.toLocalDate()) + ", all day"
        else TimeWords.moment(e.start, now)

    fun event(e: Event, now: LocalDateTime): String = name(e) + ", " + eventTime(e, now) +
        (if (e.place.isNotBlank()) ", at " + e.place.trim().lines().first().take(60) else "")

    private fun howLong(e: Event): String {
        val s = java.time.Duration.between(e.start, e.end).seconds
        return if (e.allDay || s <= 0) "" else ", for " + TimeWords.duration(s)
    }

    fun askToAdd(e: Event, clash: List<Event>, now: LocalDateTime): String = "Add " + event(e, now) + howLong(e) + "?" +
        (if (clash.isNotEmpty()) " You already have " + clash.take(2).joinToString(" and ") { name(it) } + " then." else "") + " Say yes or no."

    fun eventAdded(e: Event, now: LocalDateTime): String = "Added to your calendar: " + event(e, now) + howLong(e) + "."

    /** What's on, for one day or a longer time. */
    fun agenda(events: List<Event>, from: LocalDateTime, to: LocalDateTime, now: LocalDateTime): String {
        val oneDay = from.toLocalDate() == to.minusSeconds(1).toLocalDate()
        val whenText = if (oneDay) cap(TimeWords.day(from.toLocalDate(), now.toLocalDate())) else ""
        if (events.isEmpty()) return if (oneDay) "$whenText: nothing in your calendar." else "Nothing in your calendar for that time."
        val shown = events.take(6)
        val parts = shown.map { e ->
            if (!oneDay) event(e, now)
            else (if (e.allDay || e.start < from) "all day, " else TimeWords.clock(e.start.toLocalTime().withSecond(0).withNano(0)) + ", ") + name(e) +
                (if (e.place.isNotBlank() && events.size <= 3) ", at " + e.place.trim().lines().first().take(60) else "")
        }
        val head = if (oneDay) "$whenText you have ${events.size} thing" + (if (events.size == 1) "" else "s") + ": "
            else "${events.size} thing" + (if (events.size == 1) "" else "s") + ": "
        return head + parts.joinToString("; ") + (if (events.size > shown.size) "; and ${events.size - shown.size} more" else "") + "."
    }

    // ------------------------------------------------------------------ where things are
    fun placeSaved(item: String, place: String, photo: Boolean): String = "Saved. " + cap(item) + ": " + full(place) +
        (if (photo) " I kept a photo too." else "")

    fun placeFound(item: String, place: String, savedAt: LocalDateTime, now: LocalDateTime): String =
        cap(item) + ": " + full(place) + " You told me " + TimeWords.moment(savedAt, now) + "."
}
