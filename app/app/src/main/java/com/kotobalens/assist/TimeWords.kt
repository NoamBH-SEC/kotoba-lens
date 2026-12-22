package com.kotobalens.assist

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Times in plain English, both ways: said out loud ("tomorrow at 9 AM", "1 hour 30 minutes") and read from what
 * you said or typed ("in 20 minutes", "on Friday at 6"). No Android code, so every phrase is unit tested.
 *
 * The AI also works out times, but it can miscalculate. When exactly one time is said in words this understands,
 * this answer is used, and what is spoken back is always made from the time that was really saved.
 */
object TimeWords {
    // ------------------------------------------------------------------ saying
    fun duration(seconds: Long): String {
        val h = seconds / 3600; val m = seconds % 3600 / 60; val s = seconds % 60
        fun part(n: Long, unit: String) = if (n == 0L) null else "$n $unit" + (if (n == 1L) "" else "s")
        return listOfNotNull(part(h, "hour"), part(m, "minute"), part(s, "second")).joinToString(" ").ifEmpty { "0 seconds" }
    }

    /** For "your 10 minute timer": no plural. */
    fun durationAsName(seconds: Long): String = duration(seconds).replace(Regex("(hour|minute|second)s"), "$1")

    fun clock(t: LocalTime): String = when {
        t == LocalTime.NOON -> "noon"
        t == LocalTime.MIDNIGHT -> "midnight"
        t.minute == 0 -> t.format(DateTimeFormatter.ofPattern("h a", Locale.US))
        else -> t.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
    }

    fun day(d: LocalDate, today: LocalDate): String = when {
        d == today -> "today"
        d == today.plusDays(1) -> "tomorrow"
        d == today.minusDays(1) -> "yesterday"
        d > today && d < today.plusDays(7) -> "on " + d.format(DateTimeFormatter.ofPattern("EEEE", Locale.US))
        d.year == today.year || (d > today && d < today.plusMonths(6)) ->
            "on " + d.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.US))
        else -> "on " + d.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.US))
    }

    /** "today at 6 PM", "tomorrow at 9:30 AM", "on Friday at noon". */
    fun moment(t: LocalDateTime, now: LocalDateTime): String = day(t.toLocalDate(), now.toLocalDate()) + " at " +
        clock(t.toLocalTime().withSecond(0).withNano(0))

    fun repeats(repeat: String, at: LocalDateTime): String {
        val time = clock(at.toLocalTime().withSecond(0).withNano(0))
        return when (repeat) {
            "daily" -> "every day at $time"
            "weekdays" -> "every weekday at $time"
            "weekly" -> "every " + at.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)) + " at $time"
            "monthly" -> "every month on the ${ordinal(at.dayOfMonth)} at $time"
            else -> ""
        }
    }

    private fun ordinal(n: Int) = "$n" + when { n % 100 in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

    // ------------------------------------------------------------------ understanding
    sealed class Request {
        data class Timer(val seconds: Long, val label: String) : Request()
        /** [clock]: a clock time ("at 6"), not a length of time ("in 20 minutes"). */
        data class Reminder(val at: LocalDateTime, val text: String, val repeat: String = "", val clock: Boolean = true) : Request()
    }

    /** A time found in a sentence: what it means, and which part of the sentence said it. */
    class Found(val at: LocalDateTime, val seconds: Long?, val repeat: String, val spans: List<IntRange>)

    private val ONES = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19)
    private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "ninety" to 90)

    /** "twenty five" → "25", "a.m." → "am", so the patterns below only have to know digits. */
    fun normal(text: String): String {
        var s = " " + text.lowercase(Locale.US).replace('’', '\'').replace(Regex("[,;!?\"]"), " ").replace(Regex("\\.(\\s|$)"), " ") + " "
        s = s.replace(Regex("\\b([ap])\\.\\s?m\\b\\.?"), "$1m").replace("o'clock", " oclock ")
        s = s.replace(Regex("\\b(${TENS.keys.joinToString("|")})[ -](${ONES.keys.take(9).joinToString("|")})\\b")) {
            "${TENS[it.groupValues[1]]!! + ONES[it.groupValues[2]]!!}" }
        for ((w, n) in TENS) s = s.replace(Regex("\\b$w\\b"), "$n")
        for ((w, n) in ONES) if (n > 1) s = s.replace(Regex("\\b$w\\b"), "$n")
        s = s.replace(Regex("\\bone (?=(hour|minute|min|second|sec|day|week)\\b)"), "1 ")
            .replace(Regex("(?<=\\b(at|by|for) )one\\b"), "1")
        s = s.replace(Regex("(\\d+)[ -](hour|minute|min|second|sec)\\b"), "$1 $2").replace(Regex("(\\d)(h|hr|hrs|m|mins?|s|secs?)(?=\\b|\\d)"), "$1 $2 ")
        s = s.replace(Regex("\\b(h|m) ?(?=\\d)"), "$1 ").replace(Regex("\\s+"), " ").trim()
        // "1 hour 30" and "2 minutes 30": the next unit down
        s = s.replace(Regex("\\b(\\d+|an?) (hours?|hrs?|h) (?:and )?(\\d{1,2})(?= (?:to|for|that|timer|from|please|called)\\b|$)"), "$1 $2 $3 minutes")
            .replace(Regex("\\b(\\d+|an?) (minutes?|mins?|m) (?:and )?(\\d{1,2})(?= (?:to|for|that|timer|from|please|called)\\b|$)"), "$1 $2 $3 seconds")
        s = s.replace(Regex("\\b(\\d{1,2} (?:past|to)) one\\b"), "$1 1")
        // "at 20 past 5", "at 10 to 6": as the clock shows it
        return s.replace(Regex("\\b(at|by|around|for) (\\d{1,2})(?: minutes?)? (past|after|to|before) (\\d{1,2})\\b(?![:.]\\d| (?:$UNIT|people|days?|weeks?)\\b)")) { m ->
            val min = m.groupValues[2].toInt(); val h = m.groupValues[4].toInt(); val to = m.groupValues[3] in setOf("to", "before")
            // (only minutes people say this way: "at 3 to 4" is more likely a range)
            if (h !in 1..12 || min !in setOf(5, 10, 15, 20, 25) || (m.groupValues[1] == "for" && to)) m.value
            else "%s %d:%02d".format(Locale.US, m.groupValues[1], if (to) (h + 10) % 12 + 1 else h, if (to) 60 - min else min) }
    }

    private const val UNIT = "(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)"
    private const val HALF = "half an hour|half hour|an hour and a half|a quarter of an hour|quarter of an hour"
    private val DURATION = Regex("(?:$HALF|(?:\\d+(?:\\.\\d+)?|an?) $UNIT(?: and a half)?(?:(?: and)? \\d+ $UNIT)*)")

    /** Seconds in "1 hour and 30 minutes", "90 seconds", "half an hour", "2 and a half hours"; null if it isn't one. */
    fun seconds(text: String): Long? {
        val s = text.trim().replace(Regex("^(\\d+) and a half $UNIT"), "$1.5 $2")
        when (s) {
            "half an hour", "half hour" -> return 1800
            "an hour and a half", "1 hour and a half" -> return 5400
            "a quarter of an hour", "quarter of an hour" -> return 900
        }
        var total = 0.0
        var any = false
        for (m in Regex("(\\d+(?:\\.\\d+)?|\\ban?) $UNIT( and a half)?").findAll(s)) {
            val one = when (m.groupValues[2][0]) { 'h' -> 3600; 'm' -> 60; else -> 1 }
            total += (m.groupValues[1].toDoubleOrNull() ?: 1.0) * one + (if (m.groupValues[3].isNotEmpty()) one / 2.0 else 0.0)
            any = true
        }
        return if (any && total >= 1) Math.round(total) else null
    }

    private val DAYS = DayOfWeek.entries.associateBy { it.name.lowercase(Locale.US) }
    private val MONTHS = java.time.Month.entries.flatMap { m -> val n = m.name.lowercase(Locale.US); listOf(n to m, n.take(3) to m) }.toMap()
    private const val CLOCK = "(?:at |by |@ ?)?(?:(\\d{1,2})[:.](\\d{2})(?: ?(am|pm))?|(\\d{1,2}) ?(am|pm|oclock(?: (?:in the (?:morning|afternoon|evening)|at night))?)|(?:at|by) (\\d{1,2})|(?:at )?(noon|midnight|midday))"
    private val CLOCK_RE = Regex("(?<![\\d:.])\\b$CLOCK\\b(?![:\\d]| (?:hours?|minutes?|mins?|seconds?|secs?|days?|weeks?|people|percent)\\b)(?: (in the morning|in the afternoon|in the evening|at night|tonight|this morning|this afternoon|this evening))?")
    private val HALF_PAST = Regex("\\b(?:at )?(half past|quarter past|quarter to) (\\d{1,2})\\b")
    private val MONTH_NAMES = MONTHS.keys.sortedByDescending { it.length }.joinToString("|")
    private val DATE_RE = Regex("\\b(?:on )?(?:the )?(?:(\\d{1,2})(?:st|nd|rd|th)?(?: of)? ($MONTH_NAMES)|($MONTH_NAMES) (?:the )?(\\d{1,2})(?:st|nd|rd|th)?)\\b(?: (20\\d\\d)\\b)?")
    private val DOM_RE = Regex("\\b(?:on )?the (\\d{1,2})(?:st|nd|rd|th)\\b(?= (?:at|to|that|for|in|by|about|and|remind|every|please|around|$CLOCK)\\b|$)")
    private val DAY_RE = Regex("\\b(the day after tomorrow|day after tomorrow|tomorrow|today|tonight|this morning|this afternoon|this evening|" +
        "(?:(?:on|this|next) )?(?:${DAYS.keys.joinToString("|")}))\\b(?: (morning|afternoon|evening|night)\\b)?")
    private val REPEAT_RE = Regex("\\b(every day|daily|each day|every morning|every evening|every night|every weekday|on weekdays|every month|" +
        "(?:every|each) (?:${DAYS.keys.joinToString("|")})|every week)\\b")
    private val IN_RE = Regex("\\b(?:in|after) ((?:\\d+ and a half $UNIT)|${DURATION.pattern})(?= |$)|\\b(${DURATION.pattern}) from now\\b")
    private val IN_DAYS = Regex("\\bin (\\d+|an?) (days?|weeks?)\\b")

    /**
     * The one time said in [text] (already [normal]), or null if there is none, or more than one, or it's unclear.
     * An hour without AM or PM: with no day given, the next time the clock shows it (not midnight to 4 in the daytime); on another day, 1 to 6 mean the
     * afternoon and 7 to 12 the morning (or noon). What was understood is always said back.
     */
    fun find(text: String, now: LocalDateTime): Found? {
        val spans = ArrayList<IntRange>()
        IN_RE.findAll(text).toList().let { l ->
            if (l.size > 1) return null
            l.firstOrNull()?.let { m ->
                val secs = seconds(m.value.removePrefix("in ").removePrefix("after ").removeSuffix(" from now")) ?: return null
                // "in 20 minutes" says it all: another clock time in the same sentence makes it unclear
                if (CLOCK_RE.containsMatchIn(text) || DAY_RE.containsMatchIn(text) || REPEAT_RE.containsMatchIn(text)) return null
                return Found(now.plusSeconds(secs), secs, "", listOf(m.range))
            }
        }
        // ---- the time of day
        var time: LocalTime? = null
        var sure = true                       // false: could be AM or PM
        var part = ""                         // morning, afternoon, evening, night
        val half = HALF_PAST.findAll(text).toList()
        val clocks = CLOCK_RE.findAll(text).toList()
        if (half.size + clocks.size > 1) return null
        half.firstOrNull()?.let { m ->
            val h = m.groupValues[2].toInt().takeIf { it in 1..12 } ?: return null
            time = when (m.groupValues[1]) { "half past" -> LocalTime.of(h % 24, 30); "quarter past" -> LocalTime.of(h % 24, 15)
                else -> LocalTime.of(h % 24, 0).minusMinutes(15) }
            sure = false; spans.add(m.range)
        }
        clocks.firstOrNull()?.let { m ->
            val g = m.groupValues
            when (g[7]) {
                "noon", "midday" -> time = LocalTime.NOON
                "midnight" -> time = LocalTime.MIDNIGHT
                else -> {
                    val h = (g[1].ifEmpty { g[4].ifEmpty { g[6] } }).toInt()
                    val min = g[2].ifEmpty { "0" }.toInt()
                    val ap = g[3].ifEmpty { g[5].takeIf { it == "am" || it == "pm" } ?: "" }
                    if (h > 23 || min > 59 || (ap.isNotEmpty() && h !in 1..12)) return null
                    time = LocalTime.of(when (ap) { "am" -> h % 12; "pm" -> h % 12 + 12; else -> h }, min)
                    sure = ap.isNotEmpty() || h > 12 || h == 0
                    part = g[5].substringAfter("oclock", "").trim().ifEmpty { g[8] }
                }
            }
            spans.add(m.range)
        }
        // ---- the day
        val today = now.toLocalDate()
        var date: LocalDate? = null
        var saidDay = false
        val dates = DATE_RE.findAll(text).toList()
        val doms = DOM_RE.findAll(text).toList()
        val inDays = IN_DAYS.findAll(text).toList()
        val repeats = REPEAT_RE.findAll(text).toList()
        val days = DAY_RE.findAll(text).filter { d -> repeats.none { d.range.first in it.range } && clocks.none { d.range.first in it.range } }.toList()
        if (dates.size + doms.size + inDays.size + days.size > 1 || repeats.size > 1) return null
        dates.firstOrNull()?.let { m ->
            val g = m.groupValues
            val month = MONTHS[g[2].ifEmpty { g[3] }] ?: return null
            val dom = g[1].ifEmpty { g[4] }.toInt()
            val year = g[5].toIntOrNull()
            date = runCatching { LocalDate.of(year ?: today.year, month, dom) }.getOrNull() ?: return null
            if (year == null && date!! < today) date = date!!.plusYears(1)
            saidDay = true; spans.add(m.range)
        }
        doms.firstOrNull()?.let { m ->                    // "on the 5th": the next one
            val dom = m.groupValues[1].toInt().takeIf { it in 1..31 } ?: return null
            date = (0L..12L).map { today.withDayOfMonth(1).plusMonths(it) }.filter { dom <= it.lengthOfMonth() }
                .map { it.withDayOfMonth(dom) }.first { it >= today }
            saidDay = true; spans.add(m.range)
        }
        inDays.firstOrNull()?.let { m ->
            val n = m.groupValues[1].toLongOrNull() ?: 1
            date = today.plusDays(if (m.groupValues[2].startsWith("week")) n * 7 else n)
            saidDay = true; spans.add(m.range)
        }
        days.firstOrNull()?.let { m ->
            val w = m.groupValues[1].removePrefix("on ").removePrefix("the ")
            if (m.groupValues[2].isNotEmpty()) part = m.groupValues[2]
            when {
                w == "day after tomorrow" -> date = today.plusDays(2)
                w == "tomorrow" -> date = today.plusDays(1)
                w == "today" -> date = today
                w == "tonight" -> { date = today; part = "night" }
                w.startsWith("this ") && w.removePrefix("this ") !in DAYS -> { date = today; part = w.removePrefix("this ") }
                else -> {
                    val next = w.startsWith("next ")
                    val d = DAYS[w.removePrefix("next ").removePrefix("this ")] ?: return null
                    var ahead = ((d.value - today.dayOfWeek.value + 7) % 7).toLong()
                    if (ahead == 0L && (next || (time ?: LocalTime.of(9, 0)).let { t -> sure && !today.atTime(t).isAfter(now) })) ahead = 7
                    date = today.plusDays(ahead)
                }
            }
            saidDay = true; spans.add(m.range)
        }
        var repeat = ""
        repeats.firstOrNull()?.let { m ->
            val r = m.value
            repeat = when {
                "weekday" in r -> "weekdays"
                r == "every month" -> "monthly"
                r == "every week" -> "weekly"
                DAYS.keys.any { it in r } -> {
                    val d = DAYS[r.substringAfter(' ')] ?: return null
                    if (date == null) date = today.plusDays(((d.value - today.dayOfWeek.value + 7) % 7).toLong())
                    "weekly"
                }
                else -> { if ("morning" in r) part = "morning"; if ("evening" in r) part = "evening"; if ("night" in r) part = "night"; "daily" }
            }
            spans.add(m.range)
        }
        part = part.removePrefix("in the ").removePrefix("at ").removePrefix("this ").let { if (it == "tonight") "night" else it }

        // ---- together
        if (time == null) {
            time = when (part) { "morning" -> LocalTime.of(9, 0); "afternoon" -> LocalTime.of(15, 0); "evening" -> LocalTime.of(19, 0)
                "night" -> LocalTime.of(20, 0)
                else -> if ((saidDay && date != today) || repeat.isNotEmpty()) LocalTime.of(9, 0) else return null }
            sure = true
        }
        var t = time!!
        if (!sure) {
            val h = t.hour
            t = when {
                part == "morning" -> if (h == 12) t.minusHours(12) else t
                part == "afternoon" || part == "evening" -> if (h < 12) t.plusHours(12) else t
                part == "night" -> if (h in 5..11) t.plusHours(12) else if (h == 12) t.minusHours(12) else t
                date == null && repeat.isEmpty() -> {              // the next time the clock shows it
                    // (in the daytime "at one" doesn't mean the middle of the night)
                    val c = (0L..1L).flatMap { d -> listOf(today.plusDays(d).atTime(t), today.plusDays(d).atTime(t.plusHours(12))) }
                        .sorted().first { it.isAfter(now) && (it.hour !in 0..4 || now.hour !in 5..21) }
                    return Found(c, null, "", spans)
                }
                date == today -> listOf(t, t.plusHours(12)).firstOrNull { today.atTime(it).isAfter(now) } ?: t
                h in 1..6 -> t.plusHours(12)
                else -> t
            }
        }
        var at = (date ?: today).atTime(t)
        if (!at.isAfter(now)) {
            if (part == "night" && t.hour < 5) at = at.plusDays(1)       // "tonight at 1"
            else if (t == LocalTime.MIDNIGHT) at = at.plusDays(1)          // "midnight" is the coming one
            else if (repeat.isNotEmpty()) at = nextAfter(at, repeat, now)
            else if (date == null) at = at.plusDays(1)
            else return null                                               // a day and time that have passed
        }
        if (repeat == "weekdays") while (at.dayOfWeek.value > 5) at = at.plusDays(1)
        return Found(at, null, repeat, spans)
    }

    /** The first time after [now] in a series that started at [first]. */
    fun nextAfter(first: LocalDateTime, repeat: String, now: LocalDateTime): LocalDateTime {
        if (repeat == "weekdays" && first.dayOfWeek.value > 5) return nextAfter(first.plusDays(8L - first.dayOfWeek.value), repeat, now)   // never a weekend
        if (first.isAfter(now) || repeat.isEmpty()) return first
        val days = java.time.temporal.ChronoUnit.DAYS.between(first.toLocalDate(), now.toLocalDate()).coerceAtLeast(0)
        when (repeat) {
            "monthly" -> {                // counted from the first, so the 31st comes back after a short month
                var n = java.time.temporal.ChronoUnit.MONTHS.between(first, now).coerceAtLeast(0)
                while (!first.plusMonths(n).isAfter(now)) n++
                return first.plusMonths(n)
            }
            "weekly" -> {
                var t = first.plusDays(days / 7 * 7)
                while (!t.isAfter(now)) t = t.plusDays(7)
                return t
            }
            else -> {
                var t = first.plusDays(days)
                while (!t.isAfter(now) || (repeat == "weekdays" && t.dayOfWeek.value > 5)) t = t.plusDays(1)
                return t
            }
        }
    }

    private val TIMER = Regex("\\btimers?\\b|\\bcount ?down\\b")
    private val REMIND = Regex("\\b(?:remind me|set (?:a|me a|another) reminder|(?:add|create|make) a reminder|reminder)\\b(?: (?:to|that|about|for|of)\\b)?")

    /**
     * The AI's date for an event, checked against the weekday that was said: "on Thursday" must be a Thursday. If it
     * isn't, the day comes from [own] (worked out here) and the time of day stays.
     */
    fun rightDay(said: String, ai: LocalDateTime, own: LocalDateTime?): LocalDateTime {
        val named = java.time.DayOfWeek.entries.filter { Regex("\\b" + it.name.lowercase(Locale.US) + "s?\\b").containsMatchIn(said.lowercase(Locale.US)) }
        if (named.size != 1 || ai.dayOfWeek == named[0] || own?.dayOfWeek != named[0]) return ai
        return own.toLocalDate().atTime(ai.toLocalTime())
    }

    /**
     * A timer or reminder said in plain English, or null if it isn't clearly exactly one of them. Used for typed
     * requests (no AI or internet needed) and to check the AI's arithmetic for spoken ones.
     */
    fun request(said: String, now: LocalDateTime): Request? {
        val text = normal(said)
        if (Regex("\\b(cancel|delete|remove|stop|clear|what|which|how (much|long)|when|where|do i have|don't|dont|list|show|why|who|said|say|says|mean|means|translate|" +
            "change|extend|restart|reset|update|move|longer|shorter|instead|add \\d+|to the timer|undo)\\b").containsMatchIn(text)) return null
        // A question about one ("did I set a timer…", "is there a timer…") isn't a request for one
        if (Regex("^((hey|ok|okay|so|and|please) )*(did|do|does|is|are|was|were|has|have|had|am|should|if)\\b").containsMatchIn(text)) return null
        if (TIMER.containsMatchIn(text) && Regex("\\bremind me\\b").containsMatchIn(text)) return null          // two things at once
        if (TIMER.containsMatchIn(text) && !REMIND.containsMatchIn(text)) {
            val all = DURATION.findAll(text).toList()
            if (all.size != 1 || Regex("\\d+ and \\d+ $UNIT").containsMatchIn(text) || CLOCK_RE.containsMatchIn(text)) return null
            val m = all[0]
            val whole = Regex("\\d+ and a half $UNIT").find(text)?.value ?: m.value
            val secs = seconds(whole) ?: return null
            var label = text.replace(whole, " ")
            label = label.replace(Regex("\\b(please|can you|could you|can i|could i|i need|i want|for me|set|start|make|create|add|me|a|an|the|new|another|hey|ok|and|timer|count ?down|of|in|now)\\b"), " ")
                .replace(Regex("\\b(called|named|to|with|label)\\b"), " for ").replace(Regex("\\s+"), " ").trim()
            label = label.replace(Regex("^(for( |$))+"), "").replace(Regex("(( |^)for)+$"), "").trim()
            return if (secs in 1..86_400 && !label.any(Char::isDigit)) Request.Timer(secs, label) else null
        }
        val r = REMIND.find(text) ?: return null
        if (REMIND.findAll(text).count() != 1) return null
        val f = find(text, now) ?: return null
        var what = text
        for (s in (f.spans + listOf(r.range)).sortedByDescending { it.first }) what = what.removeRange(s.first, s.last + 1)
        what = what.replace(Regex("\\s+"), " ").trim()
        val lead = Regex("^(please|(?:can|could|will|would) you|hey|ok|okay|and|to|that|about|for|of|i need to|i have to|i should|starting|on|at)( |$)")
        while (lead.containsMatchIn(what)) what = what.replace(lead, "").trim()
        what = what.replace(Regex("(( |^)(please|at|on|by|starting|to|and))+$"), "").trim()
        if (what.isEmpty()) return null
        // Words about time that weren't understood ("at 6 the day after Christmas"): not certain, so it isn't guessed
        if (what.startsWith("past ") || Regex("\\b(before|after|until|till|next|last|days?|weeks?|weekends?|months?|years?|mornings?|afternoons?|evenings?|nights?|noon|midnight|" +
            "today|tomorrow|tonight|yesterday|christmas|easter|every|each|except|then|twice|times)\\b").containsMatchIn(what)) return null
        // The words as they were typed (capitals kept) when they appear in one piece
        val kept = said.replace('’', '\'').let { o -> o.lowercase(Locale.US).indexOf(what).let { i -> if (i < 0) what else o.substring(i, i + what.length) } }
        return Request.Reminder(f.at.withNano(0).let { if (f.seconds == null) it.withSecond(0) else it }, kept, f.repeat, clock = f.seconds == null)
    }
}
