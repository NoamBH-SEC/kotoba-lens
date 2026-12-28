package com.kotobalens.features

import android.content.Context
import com.kotobalens.AppLog
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.trying
import com.kotobalens.ai.Gemini
import com.kotobalens.ai.Part
import com.kotobalens.ai.Prompts
import com.kotobalens.assist.AlertService
import com.kotobalens.assist.Alerts
import com.kotobalens.assist.CalendarBook
import com.kotobalens.assist.Reminder
import com.kotobalens.assist.ReminderList
import com.kotobalens.assist.Reminders
import com.kotobalens.assist.Search
import com.kotobalens.assist.Spoken
import com.kotobalens.assist.TimeWords
import com.kotobalens.audio.Say
import com.kotobalens.audio.Speech
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import com.kotobalens.data.Thing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** A text field of the AI's answer. An explicit null is nothing, not the word "null" (which Android's optString gives). */
private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

/**
 * Answers what you say or type, and does what you ask: timers, reminders, where you put things, finding something in
 * your history, and the calendar.
 *
 * The AI only works out what you want. The phone does it, checks it was saved, and says so out loud from what was
 * saved. So "set" is only ever heard when it is set, and when something fails you hear that nothing was added.
 */
class Assistant(
    private val ctx: Context,
    private val store: Store,
    private val gemini: Gemini,
    private val speech: Speech,
    private val beep: suspend (ok: Boolean) -> Unit,
    /** A new photo from the clip, as it's saved (faces blurred if that's on), or null. */
    private val freshPhoto: suspend () -> ByteArray?,
    /** Smaller, for the AI. */
    private val forAi: (ByteArray) -> ByteArray,
    /** Listens for a short answer on the clip. False if it can't (not connected, no microphone). */
    private val listen: suspend () -> Boolean,
    /** Video, pause and look commands; true if it was one. */
    private val command: suspend (intent: String, heard: String) -> Boolean,
) {
    private val s = Settings.get(ctx)
    private val calendar = CalendarBook(ctx)
    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** Something you were asked, waiting for your answer: "Add Dentist…?" or "When should I remind you?". */
    sealed class Pending(val question: String) {
        val asked = System.currentTimeMillis()
        /** You've been told that nothing was added, so running out of time needs no second message. */
        @Volatile var told = false
        /** [plain]: the question without what's already in the calendar (that is never sent to the AI). */
        class AddEvent(question: String, val event: Spoken.Event, val plain: String = question) : Pending(question)
        val forAi get() = if (this is AddEvent) plain else question
        class ReminderTime(question: String, val text: String) : Pending(question)
    }

    companion object {
        const val PENDING_MS = 2 * 60_000L
        private const val UNDO_MS = 10 * 60_000L
        private const val NOT_FOUND = "I didn't find that in your history"
        private const val NOT_SEEN = "I haven't seen or been told about"
        /** An answer that claims something was done. Only the phone does things, so that would be untrue. */
        private val CLAIM = Regex("\\b(i've|i have|i'll|i will|i just) (now |just |also )?(set|add(ed)?|sav(e|ed)|schedul(e|ed)|creat(e|ed)|cancel(l?ed)?|delet(e|ed)|remind|remember(ed)?|put)\\b", RegexOption.IGNORE_CASE)
        fun claims(say: String) = CLAIM.containsMatchIn(say.replace('\u2019', '\''))
    }

    private class Undo(val done: String, val act: () -> Unit) { val at = System.currentTimeMillis() }
    @Volatile private var undo: Undo? = null

    /** One thing you said ([audio]) or typed ([typed]). Returns the answer, for the screen. Whatever fails, you're told. */
    suspend fun turn(audio: Part.Audio?, photo: ByteArray?, typed: String?, japanese: Boolean): String =
        try { understand(audio, photo, typed, japanese) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            AppState.log("Assistant failed: $e")
            confirm(typed ?: "", "That didn't work: ${e.message ?: "something went wrong"}. Nothing was added or changed.", ok = false)
        }

    /** Practice or a quiz is open and you clearly asked for a timer or reminder instead: it's set. False if you didn't. */
    suspend fun setIfClear(heard: String): Boolean {
        val r = TimeWords.request(heard, LocalDateTime.now()) ?: return false
        try { addReminders(listOf(r), heard) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { confirm(heard, "It couldn't be saved: ${e.message}. Nothing was added.", ok = false) }
        return true
    }

    private suspend fun understand(audio: Part.Audio?, photo: ByteArray?, typed: String?, japanese: Boolean): String {
        val now = LocalDateTime.now()
        // Typed, and clearly one timer or reminder: no AI or internet needed
        if (typed != null && AppState.pending.value == null) TimeWords.request(typed, now)?.let { return addReminders(listOf(it), typed) }
        val recent = store.recentForAi(40)
        val (sys, user) = Prompts.assistantVoice(s, recent, store.memories(), photo != null, japanese,
            typed = typed, pending = AppState.pending.value?.forAi ?: "", ringing = Alerts.ringing.value.isNotEmpty())
        val parts = listOfNotNull(audio, photo?.let { Part.Image(it) }, Part.Text(user))
        // A slow answer: said once, so a long silence isn't taken for nothing happening
        val r = kotlinx.coroutines.coroutineScope {
            val slow = launch { delay(10_000); if (audio != null) trying { speech.speak(listOf(Say("Still working on it.", true)), online = false) } }
            try { gemini.generate(sys, parts, json = true, search = s.search, temperature = 0.3) } finally { slow.cancel() }
        }
        val o = if (r.ok) Gemini.parseJson(r.text) else null
        if (o == null) return failed(r.noConnection, r.error, typed)
        val intent = o.str("intent")
        val heard = typed ?: o.str("heard").trim()
        AppState.log("Heard: \"${AppLog.hide(heard)}\" → $intent")
        return try { act(intent, heard, o, japanese, r.model, now, typed != null) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            AppState.log("Assistant: $intent failed: $e")
            confirm(heard, "That didn't work: ${e.message ?: "something went wrong"}. Nothing was added or changed.", ok = false)
        }
    }

    private suspend fun act(intent: String, heard: String, o: JSONObject, japanese: Boolean, model: String, now: LocalDateTime, typed: Boolean): String {
        // ---- An answer to a question it asked
        when (val p = AppState.pending.value) {
            is Pending.AddEvent -> when {
                intent == "yes" -> return answerEvent(true, heard)
                intent == "no" -> return answerEvent(false, heard)
                heard.isBlank() -> { p.told = true
                    return confirm("", "I didn't hear a yes, so it isn't in your calendar. To add it, say ${s.wakeName}, yes, or tap Add it.", ok = false) }
                intent == "event" -> AppState.pending.value = null        // corrected: asked again below
            }
            is Pending.ReminderTime -> {
                // (a new request of its own isn't the answer, even with a time in it)
                val text = o.optJSONArray("items")?.optJSONObject(0)?.str("text")?.trim() ?: ""
                val other = intent in setOf("calendar", "event", "find", "put", "remember", "reminder_list", "reminder_cancel", "reminder_change", "undo", "translate",
                    "describe", "done", "snooze") || (intent == "reminder" && text.isNotEmpty() && Search.words(text).none { it in Search.words(p.text) })
                val f = if (other) null else TimeWords.find(TimeWords.normal(heard).let { t -> if (t.toIntOrNull() != null) "at $t" else t }, now)
                if (f != null && f.at.isAfter(now)) {
                    AppState.pending.value = null
                    return addReminders(listOf(TimeWords.Request.Reminder(f.at.withNano(0), p.text, f.repeat, clock = f.seconds == null)), heard)
                }
                if (intent == "no") { AppState.pending.value = null; return confirm(heard, "OK, no reminder was set.") }
                if (heard.isBlank()) { p.told = true; return confirm("", "I didn't hear a time, so no reminder is set.", ok = false) }
                if (intent == "reminder") AppState.pending.value = null
            }
            null -> {}
        }
        if (heard.isBlank()) return confirm("", "I didn't hear anything.", ok = false)
        if (command(intent, heard)) return ""
        when (intent) {
            "repeat" -> {
                if (japanese) { AppState.talkAdd(heard, "(saying the last sentence again, slowly)"); speech.repeatSlowly() }
                else { AppState.talkAdd(heard, "(saying the last answer again)"); speech.repeat() }
                return ""
            }
            "done", "snooze" -> return confirm(heard, AlertService.finish(ctx, snooze = intent == "snooze").ifEmpty { "Nothing is going off right now." })
            "reminder" -> return reminders(heard, o.optJSONArray("items"), now)
            "reminder_list" -> return tell(heard, Spoken.list(loaded(), System.currentTimeMillis(), zone), model = model, aloud = !typed)
            "reminder_cancel" -> return cancel(heard, o.str("target"))
            "reminder_change" -> return change(heard, o, now)
            "undo" -> return undoLast(heard)
            "remember" -> return remember(heard, o.str("remember").trim())
            "put" -> return put(heard, o.str("item").trim(), o.str("place").trim())
            "find" -> return find(heard, o, now, typed)
            "calendar" -> return readCalendar(heard, o, now, typed)
            "event" -> return askEvent(heard, o.optJSONObject("event"), now, typed)
        }
        // ---- A question: the AI's own answer
        // (clearly a timer or reminder, but taken for a question: set it)
        if (setIfClear(heard)) return ""
        val ja = if (japanese) o.str("say_ja").trim() else ""
        val reading = if (ja.isEmpty()) "" else o.str("reading").trim()
        val say = o.str("say").trim()
        if (say.isEmpty() && ja.isEmpty()) return confirm(heard, "I don't have an answer for that.", ok = false)
        if (claims(say)) return confirm(heard, "I didn't catch what to do, so nothing was added or changed. Say it another way, like: set a timer for 10 minutes.", ok = false)
        return tell(heard, say, ja, reading, model, aloud = !typed, lang = if (japanese) "en" else o.str("lang"))
    }

    // ================================================================== saying things
    /** An answer: shown, kept in History, and said (unless you typed). */
    private suspend fun tell(heard: String, say: String, ja: String = "", reading: String = "", model: String = "", aloud: Boolean = true,
                             photo: String = "", kind: String = "voice", lang: String = "en"): String {
        val sub = if (say.isNotEmpty() && ja.isNotEmpty()) ja + (if (reading.isNotEmpty() && reading != ja) "  ($reading)" else "") else ""
        AppState.talkAdd(heard, say.ifEmpty { ja }, sub, photo)
        val e = Entry(System.currentTimeMillis(), kind, ja, reading, say, "", heard, model, photo)
        keep(e)
        AppState.last.value = e
        if (aloud) {
            AppState.busy.value = "Speaking…"
            speech.speak(listOfNotNull(Say.answer(say, lang).takeIf { say.isNotEmpty() }, Say(ja, false).takeIf { ja.isNotEmpty() }))
        }
        return say.ifEmpty { ja }
    }

    /**
     * Something was done, or wasn't: always said out loud, in the phone's own voice so it needs no internet. If it
     * can't be heard (a call, the volume at zero), it's shown as a notification that buzzes, and the clip beeps.
     */
    private suspend fun confirm(heard: String, text: String, ok: Boolean = true, photo: String = ""): String {
        AppState.log((if (ok) "Confirmed: " else "Not done: ") + AppLog.hide(text))
        AppState.talkAdd(heard, text, "", photo)
        val e = Entry(System.currentTimeMillis(), "voice", "", "", text, "", heard, "", photo)
        keep(e)
        AppState.last.value = e
        if (!ok) runCatching { beep(false) }
        AppState.busy.value = "Speaking…"
        val heardIt = trying { speech.speak(listOf(Say(text, true)), online = false) }.getOrDefault(false) && !speech.volumeOff()
        if (!heardIt) { Alerts.confirmation(ctx, text); if (ok) beep(true) }
        return text
    }

    /** Into History. If that fails (the storage is full) you still have to hear what happened, so it never gets in the way. */
    private fun keep(e: Entry) { runCatching { store.add(e) }.onFailure { AppState.log("Couldn't save to History: ${it.message}") } }

    /** The AI couldn't be asked. */
    private suspend fun failed(noConnection: Boolean, error: String, typed: String?): String {
        AppState.log(if (noConnection) "Assistant: no internet" else "Assistant: $error")
        val text = if (noConnection) "There's no internet, so I couldn't do that. Nothing was added."
            else "Gemini didn't answer. Nothing was added. Try again in a moment."
        return confirm(typed ?: "", text, ok = false)
    }

    // ================================================================== timers and reminders
    private fun loaded(): List<Reminder> { Reminders.load(ctx); return Reminders.list.value }

    private suspend fun reminders(heard: String, items: JSONArray?, now: LocalDateTime): String {
        val list = (0 until (items?.length() ?: 0)).mapNotNull { items!!.optJSONObject(it) }
        // Said in words the phone understands itself: its own arithmetic is used, not the AI's
        val own = if (list.size <= 1) TimeWords.request(heard, now) else null
        if (own != null) return addReminders(listOf(own), heard)
        if (list.isEmpty()) return confirm(heard, "I didn't catch what to set. Nothing was added.", ok = false)
        val good = ArrayList<TimeWords.Request>()
        var past = 0
        for (i in list) {
            val alarm = Regex("\\b(alarm|wake)\\b").containsMatchIn(heard.lowercase())
            val text = i.str("text").trim().ifEmpty { if (i.str("type") == "timer") "" else if (alarm) "alarm" else "" }
            if (i.str("type") == "timer") {
                val secs = i.optLong("seconds")
                if (secs in 1..86_400) good.add(TimeWords.Request.Timer(secs, text))
                continue
            }
            val repeat = i.str("repeat").takeIf { it in ReminderList.REPEATS } ?: ""
            val inSeconds = i.optLong("seconds")
            var at = if (inSeconds > 0 && i.str("at").isBlank()) now.plusSeconds(inSeconds) else time(i.str("at"))
            if (at == null) {
                if (list.size == 1 && text.isNotEmpty()) return ask(heard, Pending.ReminderTime("When should I remind you to ${text.trimEnd('.')}? " +
                    "Nothing is set yet.", text))
                continue
            }
            if (!at.isAfter(now)) { if (repeat.isEmpty()) { past++; continue } else at = TimeWords.nextAfter(at, repeat, now) }
            // (a time but nothing to be reminded of, "remind me at 6": still set)
            good.add(TimeWords.Request.Reminder(at, text.ifEmpty { "time's up" }, repeat, clock = i.str("at").isNotBlank()))
        }
        if (good.isEmpty()) return confirm(heard, if (past > 0) "That time has already passed. Nothing was added. Say it again with the day."
            else "I didn't catch the time or what to remind you of. Nothing was added.", ok = false)
        return addReminders(good, heard, missed = list.size - good.size)
    }

    private fun time(text: String): LocalDateTime? = runCatching { LocalDateTime.parse(text.trim().replace(' ', 'T').take(19)) }.getOrNull()

    private suspend fun addReminders(requests: List<TimeWords.Request>, heard: String, missed: Int = 0, saved: () -> Unit = {}): String {
        val added = Reminders.add(ctx, requests)
        runCatching { saved() }                 // (only once the new one is safely there: the one it replaces goes)
        val ids = added.saved.map { it.id }.toSet()
        undo = Undo("the last " + (if (added.saved.first().timer) "timer" else "reminder") + " is cancelled") { Reminders.remove(ctx, ids) }
        val say = Spoken.addedAll(added.saved, LocalDateTime.now(), zone) +
            (if (missed > 0) " I didn't catch $missed more, so " + (if (missed == 1) "it wasn't" else "they weren't") + " added." else "") +
            (if (!added.exact) " It may come a few minutes late, because Android isn't allowing exact alarms for this app." else "") +
            (if (Alerts.notificationsOff(ctx)) " Notifications are off for this app, so you'll only hear it." else "")
        return confirm(heard, say)
    }

    /** From the buttons in the app: the same saving and the same spoken confirmation. */
    suspend fun addFromScreen(r: TimeWords.Request, replaces: Long? = null): String = try {
        addReminders(listOf(r), "", saved = { replaces?.let { Reminders.remove(ctx, setOf(it)) } }) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { confirm("", "It couldn't be saved: ${e.message}. Nothing was added.", ok = false) }

    private suspend fun cancel(heard: String, target: String): String {
        val now = System.currentTimeMillis()
        val all = loaded()
        val hit = ReminderList.matching(all, heard, target, now, zone)
        val everything = ReminderList.everyOne(heard)
        if (hit.isEmpty()) return confirm(heard, "I didn't find that one, so nothing was cancelled. " + Spoken.list(all, now, zone), ok = false)
        if (hit.size > 1 && !everything) return confirm(heard, "Which one? " + Spoken.list(hit, now, zone) + " Nothing was cancelled.", ok = false)
        Reminders.remove(ctx, hit.map { it.id }.toSet())
        undo = Undo("it's set again") {
            val back = hit.filter { it.due > System.currentTimeMillis() || it.repeat.isNotEmpty() }
            check(back.isNotEmpty()) { "its time has already passed" }
            Reminders.restore(ctx, back)
        }
        return confirm(heard, Spoken.cancelled(hit, now, zone))
    }

    /** "Add 5 minutes to the timer", "make the call Dana reminder 7 o'clock". */
    private suspend fun change(heard: String, o: JSONObject, now: LocalDateTime): String {
        val ms = System.currentTimeMillis()
        val target = o.str("target").trim()
        val all = loaded()
        val hit = ReminderList.matching(all, target.ifEmpty { heard }, target, ms, zone)
        if (hit.isEmpty()) return confirm(heard, "I didn't find that one, so nothing was changed. " + Spoken.list(all, ms, zone), ok = false)
        if (hit.size > 1) return confirm(heard, "Which one? " + Spoken.list(hit, ms, zone) + " Nothing was changed.", ok = false)
        val old = hit[0]
        val more = o.optLong("add_seconds")
        val to = o.optJSONArray("items")?.optJSONObject(0)
        val at = time(to?.str("at") ?: "")
        val repeat = to?.str("repeat")?.takeIf { it in ReminderList.REPEATS } ?: old.repeat
        val new = when {
            more != 0L -> ReminderList.shifted(old, more, ms, zone)
            old.timer && (to?.optLong("seconds") ?: 0) in 1..86_400 -> ReminderList.make(TimeWords.Request.Timer(to!!.optLong("seconds"), old.text), old.id, ms, zone)
            !old.timer && at != null -> (if (at.isAfter(now)) at else if (repeat.isNotEmpty()) TimeWords.nextAfter(at, repeat, now) else null)
                ?.let { ReminderList.make(TimeWords.Request.Reminder(it, old.text, repeat), old.id, ms, zone) }
            !old.timer && (to?.optLong("seconds") ?: 0) > 0 -> ReminderList.make(TimeWords.Request.Reminder(now.plusSeconds(to!!.optLong("seconds")).withNano(0),
                old.text, clock = false), old.id, ms, zone)
            else -> null
        } ?: return confirm(heard, "I couldn't work out the new time, so nothing was changed. It's still ${Spoken.describe(old, ms, zone)}.", ok = false)
        val saved = Reminders.restore(ctx, listOf(new)).saved
        undo = Undo("it's back to how it was") { check(old.due > System.currentTimeMillis()) { "its time has already passed" }; Reminders.restore(ctx, listOf(old)) }
        return confirm(heard, "Changed. " + Spoken.addedAll(saved, LocalDateTime.now(), zone))
    }

    private suspend fun undoLast(heard: String): String {
        val u = undo
        // A question still open is what "cancel that" means, unless something was done after it was asked
        val p = AppState.pending.value
        if (p != null && (u == null || u.at < p.asked)) {
            AppState.pending.value = null
            return confirm(heard, if (p is Pending.AddEvent) "OK, ${p.event.title} wasn't added." else "OK, no reminder was set.")
        }
        undo = null
        if (u == null || System.currentTimeMillis() - u.at > UNDO_MS) return confirm(heard, "There's nothing recent to undo.", ok = false)
        u.act()
        return confirm(heard, "Undone: ${u.done}.")
    }

    private suspend fun remember(heard: String, fact: String): String {
        if (fact.isEmpty()) return confirm(heard, "I didn't catch what to remember. Nothing was saved.", ok = false)
        val at = store.addMemory(fact)
        undo = Undo("I've forgotten that") { store.deleteMemory(at) }
        return confirm(heard, "I'll remember: " + fact.trimEnd('.') + ".")
    }

    // ================================================================== where things are
    private suspend fun put(heard: String, item0: String, place0: String): String {
        var item = item0; var place = place0
        AppState.busy.value = "Taking a photo…"
        val full = freshPhoto()
        if (full != null && (item.isEmpty() || place.isEmpty())) {
            AppState.busy.value = "Looking at where it is…"
            val (sys, user) = Prompts.whereIsIt(heard, item, place)
            val r = gemini.generate(sys, listOf(Part.Image(forAi(full)), Part.Text(user)), temperature = 0.2)
            val o = if (r.ok) Gemini.parseJson(r.text) else null
            if (item.isEmpty()) item = o?.str("item")?.trim() ?: ""
            if (place.isEmpty()) place = o?.str("place")?.trim() ?: ""
        }
        if (item.isEmpty() || (place.isEmpty() && full == null)) return confirm(heard, when {
            full != null -> "I couldn't tell what to remember. Nothing was saved. Say what it is and where you put it."
            AppState.paused.value -> "I'm paused, so I can't take a photo. Nothing was saved. Say what it is and where you put it."
            else -> "I couldn't get a photo from the clip. Nothing was saved. Say what it is and where you put it."
        }, ok = false)
        if (place.isEmpty()) place = "see the photo"
        val t = store.addThing(item, place, heard, full)
        undo = Undo("I've forgotten where that is") { store.deleteThing(t.time) }
        return confirm(heard, Spoken.placeSaved(t.item, t.place, t.photo.isNotEmpty()), photo = t.photo)
    }

    private fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { if (a!!.isNull(it)) "" else a.optString(it).trim() }.filter { it.isNotEmpty() }

    /** "Where are my keys?", "What was that restaurant sign yesterday?" */
    private suspend fun find(heard: String, o: JSONObject, now: LocalDateTime, typed: Boolean): String {
        val item = o.str("item").trim()
        val terms = (listOf(item) + strings(o.optJSONArray("terms"))).filter { it.isNotEmpty() }
        // Told where it is: that answer is certain, and comes straight from the phone
        val things = store.things()
        if (item.isNotEmpty()) {
            val docs = things.mapIndexed { i, t -> Search.Doc(i, t.time, t.item) }
            // ("car keys" also finds "keys": what it was saved as is said back, so you can tell)
            Search.rank(docs, listOf(item), 5).ifEmpty { Search.rank(docs, listOf(item.substringAfterLast(' ')), 5) }
                .maxByOrNull { it.time }?.let { d ->
                val t = things[d.index]
                return tell(heard, Spoken.placeFound(t.item, t.place, ReminderList.local(t.time, zone), now), aloud = !typed, photo = t.photo)
            }
        }
        AppState.busy.value = "Searching your history…"
        val from = time(o.str("from"))?.let { ReminderList.millis(it, zone) } ?: 0L
        val to = time(o.str("to"))?.let { ReminderList.millis(it, zone) } ?: Long.MAX_VALUE
        // (earlier searches that found nothing are left out, so it doesn't quote itself)
        var found = store.search(terms, from, to, 40).filterNot { it.kind == Entry.CALENDAR || it.en.startsWith(NOT_FOUND) || it.en.startsWith(NOT_SEEN) }
        if (found.isEmpty() && (from > 0 || to != Long.MAX_VALUE))
            found = Search.spread(store.entriesIn(from, to, com.kotobalens.HistoryKinds.TALK + com.kotobalens.HistoryKinds.SENTENCES - Entry.CALENDAR), 60)
        if (found.isEmpty()) return tell(heard, (if (item.isNotEmpty()) NOT_SEEN + " " + item + ". " else "$NOT_FOUND. ") + "Next time, say \"remember where I put this\".", aloud = !typed)
        // The best few photos go along: a sign's words may be in the picture but not in the sentence
        val withPhoto = found.filter { it.photo.isNotEmpty() }.take(3)
        val lines = found.sortedBy { it.time }
        val (sys, user) = Prompts.findAnswer(heard, lines, withPhoto)
        val parts = ArrayList<Part>()
        for (e in withPhoto) store.photoFile(e.photo)?.let { f -> parts.add(Part.Text("Photo of line ${lines.indexOf(e) + 1}:")); parts.add(Part.Image(forAi(f.readBytes()))) }
        parts.add(Part.Text(user))
        val r = gemini.generate(sys, parts, temperature = 0.2)
        val a = (if (r.ok) Gemini.parseJson(r.text) else null) ?: return failed(r.noConnection, r.error, heard)
        val best = if (a.optBoolean("found")) lines.getOrNull(a.optInt("best") - 1) else null
        return tell(heard, a.str("say").trim().ifEmpty { "$NOT_FOUND." }, model = r.model, aloud = !typed, photo = best?.photo ?: "")
    }

    // ================================================================== calendar
    private val needCalendar = "I'm not allowed to use your calendar yet. Open Kotoba Lens, go to Agenda, and tap Allow calendar."

    private suspend fun readCalendar(heard: String, o: JSONObject, now: LocalDateTime, typed: Boolean): String {
        if (!calendar.allowed()) return confirm(heard, needCalendar, ok = false)
        val terms = strings(o.optJSONArray("terms"))
        val from = time(o.str("from"))
        val to = time(o.str("to"))
        val say = when {
            terms.isNotEmpty() -> {               // "When is my dentist appointment?"
                val list = calendar.events(from ?: now, to ?: now.plusDays(180))
                val hits = Search.rank(list.mapIndexed { i, e -> Search.Doc(i, -i.toLong(), e.title + " " + e.place) }, terms, 3).map { list[it.index] }.sortedBy { it.start }
                if (hits.isEmpty()) "I don't see that in your calendar."
                else hits.joinToString(" ") { Spoken.event(it, now) + "." }
            }
            from == null || to == null || !to.isAfter(from) -> {       // "What's next?"
                val next = calendar.events(now, now.plusDays(30)).firstOrNull { it.start.isAfter(now) }
                if (next == null) "Nothing in your calendar for the next 30 days." else "Next: " + Spoken.event(next, now) + "."
            }
            else -> Spoken.agenda(calendar.events(if (from.toLocalDate() == now.toLocalDate() && from < now) now else from, to), from, to, now)
        }
        return tell(heard, say, aloud = !typed, kind = Entry.CALENDAR)
    }

    private suspend fun askEvent(heard: String, e: JSONObject?, now: LocalDateTime, typed: Boolean): String {
        if (!calendar.allowed()) return confirm(heard, "$needCalendar Nothing was added.", ok = false)
        val title = e?.str("title")?.trim() ?: ""
        val allDay = e?.optBoolean("all_day") == true
        val said = TimeWords.find(TimeWords.normal(heard), now)?.takeIf { it.seconds == null && !allDay }?.at
        val start = (time(e?.str("start") ?: "") ?: runCatching { LocalDate.parse(e?.str("start")?.take(10)).atStartOfDay() }.getOrNull())
            ?.let { ai -> TimeWords.rightDay(heard, ai, said) } ?: said
        if (title.isEmpty() || start == null) return confirm(heard, "I didn't catch " + (if (title.isEmpty()) "what to add" else "the time") +
            ". Nothing was added. Say it again with the day and time.", ok = false)
        // The length as the AI understood it, on the start worked out here
        val aiStart = time(e!!.str("start")); val aiEnd = time(e.str("end"))
        val length = if (aiStart != null && aiEnd != null && aiEnd.isAfter(aiStart)) java.time.Duration.between(aiStart, aiEnd) else java.time.Duration.ofHours(1)
        val ev = if (allDay) { val d = start.toLocalDate()
                val last = aiEnd?.toLocalDate()?.takeIf { it > d } ?: d.plusDays(1)
                Spoken.Event(title, d.atStartOfDay(), last.atStartOfDay(), true, e.str("place").trim())
            } else Spoken.Event(title, start, start.plus(length), false, e.str("place").trim())
        if (if (allDay) ev.end <= now.toLocalDate().atStartOfDay() else ev.end <= now)
            return confirm(heard, "That's " + Spoken.eventTime(ev, now) + ", which has passed. Nothing was added. Say it again with the day.", ok = false)
        val clash = if (allDay) emptyList() else calendar.events(ev.start, ev.end).filter { !it.allDay && it.end > ev.start }
        return ask(heard, Pending.AddEvent(Spoken.askToAdd(ev, clash, now), ev, Spoken.askToAdd(ev, emptyList(), now)), speakIt = !typed)
    }

    /** Asks, out loud and with buttons in the app, and listens for the answer. */
    private suspend fun ask(heard: String, p: Pending, speakIt: Boolean = true): String {
        AppState.pending.value = p
        AppState.talkAdd(heard, p.question)
        keep(Entry(System.currentTimeMillis(), if (p.forAi == p.question) "voice" else Entry.CALENDAR, "", "", p.question, "", heard))
        if (!speakIt) return p.question
        AppState.busy.value = "Speaking…"
        val heardIt = trying { speech.speak(listOf(Say(p.question, true)), online = false) }.getOrDefault(false) && !speech.volumeOff()
        if (!heardIt) Alerts.confirmation(ctx, p.question)
        else if (AppState.pending.value === p && !listen()) AppState.log("Can't listen on the clip: answer with the buttons in the app")
        return p.question
    }

    /** Yes or no to adding the event, said or tapped. */
    suspend fun answerEvent(yes: Boolean, heard: String = ""): String {
        val p = AppState.pending.value as? Pending.AddEvent
        // (said and tapped at the same moment: only one of them adds it)
        if (p == null || !AppState.pending.compareAndSet(p, null)) return confirm(heard, "There's nothing waiting to be added.", ok = false)
        if (!yes) return confirm(heard, "OK. It wasn't added.")
        val e = try { calendar.add(p.event) } catch (e: Exception) {
            AppState.log("Calendar: $e")
            return confirm(heard, "It wasn't added: ${e.message ?: "the calendar refused it"}.", ok = false)
        }
        undo = Undo("it's out of your calendar again") { if (!calendar.remove(e.id)) throw IllegalStateException("the calendar didn't let me remove it") }
        return confirm(heard, Spoken.eventAdded(e, LocalDateTime.now()))
    }

    /** A question nobody answered: says that nothing was added, unless that was already said. */
    suspend fun expirePending() {
        val p = AppState.pending.value ?: return
        if (System.currentTimeMillis() - p.asked < PENDING_MS || AppState.talking()) return
        if (AppState.pending.compareAndSet(p, null) && !p.told) confirm("", unanswered(p), ok = false)
    }

    /** The app is disconnecting with a question still open: shown, since the voice is going away too. */
    fun closing() {
        val p = AppState.pending.value ?: return
        if (AppState.pending.compareAndSet(p, null) && !p.told) Alerts.confirmation(ctx, unanswered(p))
    }

    private fun unanswered(p: Pending) = when (p) {
        is Pending.AddEvent -> "No answer, so ${p.event.title} wasn't added to your calendar."
        is Pending.ReminderTime -> "No answer, so no reminder was set."
    }
}
