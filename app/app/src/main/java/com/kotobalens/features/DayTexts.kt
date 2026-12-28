package com.kotobalens.features

import com.kotobalens.Settings
import com.kotobalens.ai.Gemini
import com.kotobalens.ai.Part
import com.kotobalens.ai.Prompts
import com.kotobalens.anki.AnkiProgress
import com.kotobalens.audio.Say
import com.kotobalens.audio.Speech
import com.kotobalens.data.Card
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import org.json.JSONObject

/** A day's recap in Learn, as it was made. [error]: why there is none. */
class Recap(val ja: String, val reading: String, val en: String, val cards: Int, val error: String = "")

/** What the AI writes about a whole day: the recap in Learn, the diary and the summary in History. */
class DayTexts(private val s: Settings, private val store: Store, private val gemini: Gemini, private val speech: Speech, private val ankiProgress: AnkiProgress) {
    /** Makes today's recap and adds its words to the flashcard list. */
    suspend fun dailyRecap(day: String): Recap {
        val entries = store.entries(day).filter { it.ja.isNotBlank() }
        if (entries.isEmpty()) return Recap("", "", "", 0, "Nothing was said on that day yet.")
        val (sys, user) = Prompts.recap(s, entries.takeLast(150))
        val r = gemini.generate(sys, listOf(Part.Text(user)), temperature = 0.5, maxTokens = Gemini.MAX_TOKENS_LONG)
        val o = if (r.ok) Gemini.parseJson(r.text) else null
        if (o == null) return Recap("", "", "", 0, r.error.ifBlank { "The answer couldn't be read" })
        var added = 0
        val arr = o.optJSONArray("cards")
        if (arr != null) for (i in 0 until arr.length()) {
            val c = Card.fromAi(arr.optJSONObject(i)) ?: continue
            // attach a photo from the moment the sentence was said, if there is one
            val photo = entries.firstOrNull { it.ja == c.sentence && it.photo.isNotBlank() }?.photo ?: ""
            if (store.addCard(c.copy(id = System.currentTimeMillis() + i, photo = photo))) added++
        }
        val rec = Recap(o.optString("recap"), o.optString("recap_reading"), o.optString("recap_english"), added)
        store.add(Entry(System.currentTimeMillis(), "recap", rec.ja, rec.reading, rec.en, model = r.model))
        return rec
    }

    suspend fun speakRecap(rec: Recap) {
        speech.speak(listOf(Say(rec.ja, false), Say(rec.en, true)))
    }

    /** Writes the diary entry for a day and saves it. Returns the JSON {ja, reading, en} or an error. */
    suspend fun writeJournal(day: String): Pair<JSONObject?, String> {
        val entries = store.entries(day).filter { it.kind != Entry.CALENDAR && (it.ja.isNotBlank() || it.en.isNotBlank()) }
        if (entries.isEmpty()) return null to "Nothing was recorded on $day."
        val vocab = if (s.useAnkiProgress) ankiProgress.forPrompt() else null
        val (sys, user) = Prompts.journal(s, entries.takeLast(150), vocab)
        val r = gemini.generate(sys, listOf(Part.Text(user)), temperature = 0.6, maxTokens = Gemini.MAX_TOKENS_LONG)
        val o = if (r.ok) Gemini.parseJson(r.text) else null
        if (o == null) return null to r.error.ifBlank { "The answer couldn't be read" }
        o.put("edited", false)
        store.saveJournal(day, o)
        return o to ""
    }

    /** Checks your edited diary. Returns notes and the corrected version, and saves both. */
    suspend fun checkJournal(day: String, text: String): Pair<JSONObject?, String> {
        val (sys, user) = Prompts.journalCheck(s, text)
        val r = gemini.generate(sys, listOf(Part.Text(user)), temperature = 0.3, maxTokens = Gemini.MAX_TOKENS_LONG)
        val o = if (r.ok) Gemini.parseJson(r.text) else null
        if (o == null) return null to r.error.ifBlank { "The answer couldn't be read" }
        val saved = JSONObject().put("ja", o.optString("corrected", text)).put("reading", o.optString("reading"))
            .put("en", o.optString("en")).put("mine", text).put("notes", o.optJSONArray("notes")).put("edited", true)
        store.saveJournal(day, saved)
        return saved to ""
    }

    suspend fun speakJapanese(text: String) = speech.speak(listOf(Say(text, false)))

    /** Summary of a day for the Memories screen. */
    suspend fun summarise(day: String): String {
        val entries = store.entries(day).filter { it.kind != Entry.CALENDAR }
        if (entries.isEmpty()) return "Nothing recorded on $day."
        val dayMems = store.memories().filter {
            java.time.Instant.ofEpochMilli(it.time).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() == day
        }
        val (sys, user) = Prompts.summary(entries.takeLast(200), dayMems, japanese = s.mode != "assistant")
        val r = gemini.generate(sys, listOf(Part.Text(user)), json = false, temperature = 0.4, maxTokens = Gemini.MAX_TOKENS_LONG)
        if (!r.ok) return "Couldn't make a summary: ${r.error}"
        store.saveSummary(day, r.text.trim())
        return r.text.trim()
    }
}
