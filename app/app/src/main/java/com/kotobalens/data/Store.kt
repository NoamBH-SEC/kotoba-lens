package com.kotobalens.data

import android.content.Context
import org.json.JSONObject
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One thing the app said (or heard). Saved one per line in history/<date>.jsonl. */
data class Entry(
    val time: Long,
    val kind: String,          // "narrate", "assistant", "sign", "quiz", "voice", "calendar", "recap"
    val ja: String,
    val reading: String,
    val en: String,
    val note: String = "",
    val heard: String = "",
    val model: String = "",
    val photo: String = "",    // file name in photos/, or ""
    val words: String = "",    // word-by-word breakdown as JSON: [{w, r, m, d, dr}]
    val practice: String = "", // a weak Anki word this sentence used on purpose, or ""
    val seen: String = "",     // things and words in view, in English, so a search finds what the sentence left out
) {
    fun toJson(): JSONObject = JSONObject().put("time", time).put("kind", kind).put("ja", ja)
        .put("reading", reading).put("en", en).put("note", note).put("heard", heard)
        .put("model", model).put("photo", photo).put("words", words).put("practice", practice)
        .also { if (seen.isNotEmpty()) it.put("seen", seen) }

    companion object {
        /** Read out from your calendar: shown in History, but never sent to the AI. */
        const val CALENDAR = "calendar"
        fun from(o: JSONObject) = Entry(
            o.optLong("time"), o.optString("kind"), o.optString("ja"), o.optString("reading"),
            o.optString("en"), o.optString("note"), o.optString("heard"), o.optString("model"),
            o.optString("photo"), o.optString("words"), o.optString("practice"),
            o.optString("seen"),
        )
    }
}

/** A flashcard in the Kaishi 1.5k layout. Furigana fields use Anki's 漢字[かんじ] style. */
data class Card(
    val id: Long,
    val word: String,
    val wordFurigana: String,
    val wordReading: String,
    val wordMeaning: String,
    val sentence: String,
    val sentenceFurigana: String,
    val sentenceMeaning: String,
    val photo: String = "",
    val exported: Boolean = false,
    /** The picture sent to Anki: "moment" (the clip's photo), "web", "none", or "" for Settings → Anki's choice. */
    val pic: String = "",
    /** The chosen web picture, a file name in webpics/ (see WebPictures). */
    val webPic: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("word", word).put("wordFurigana", wordFurigana)
        .put("wordReading", wordReading).put("wordMeaning", wordMeaning).put("sentence", sentence)
        .put("sentenceFurigana", sentenceFurigana).put("sentenceMeaning", sentenceMeaning)
        .put("photo", photo).put("exported", exported).put("pic", pic).put("webPic", webPic)

    companion object {
        fun from(o: JSONObject) = Card(
            o.optLong("id"), o.optString("word"), o.optString("wordFurigana"), o.optString("wordReading"),
            o.optString("wordMeaning"), o.optString("sentence"), o.optString("sentenceFurigana"),
            o.optString("sentenceMeaning"), o.optString("photo"), o.optBoolean("exported"),
            o.optString("pic"), o.optString("webPic"),
        )

        /** Reads a card from the AI's JSON. Returns null if it has no word. */
        fun fromAi(o: JSONObject?, photo: String = ""): Card? {
            if (o == null) return null
            val word = o.optString("word").trim()
            if (word.isEmpty()) return null
            return Card(
                System.currentTimeMillis(), word,
                o.optString("word_furigana").ifBlank { word },
                o.optString("word_reading"), o.optString("word_meaning"),
                o.optString("sentence"), o.optString("sentence_furigana").ifBlank { o.optString("sentence") },
                o.optString("sentence_meaning"), photo,
            )
        }
    }
}

/**
 * A different key for every line of a list, for LazyColumn: its key has to be unique (two the same crash the
 * app), and two lines can carry the same time (two photos kept on the clip in the same second).
 */
fun uniqueKeys(entries: List<Entry>): List<String> {
    val seen = HashMap<Long, Int>()
    return entries.map { e ->
        val n = (seen[e.time] ?: 0) + 1
        seen[e.time] = n
        if (n == 1) "${e.time}" else "${e.time}#$n"
    }
}

data class Memory(val time: Long, val text: String)

/** Where you said you put something, with the photo from that moment (kept until you delete it). */
data class Thing(val time: Long, val item: String, val place: String, val heard: String = "", val photo: String = "")

class Store(ctx: Context) {
    companion object {
        /** One lock for every Store, so the screens and the background service never write a file at once. */
        private val lock = Any()
        /**
         * Goes up whenever a history line or a photo is saved or deleted, so open screens (History, Photos and
         * storage) show it straight away instead of only when they're opened again.
         */
        val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
        private fun changed() { changes.update { it + 1 } }
        private val keptFacts = HashMap<String, Kept<Stats.Facts>>()
        private val keptLines = HashMap<String, java.lang.ref.SoftReference<Kept<List<Line>>>>()
        /** How the photo of where something was put is named. */
        private const val THING = "thing_"
    }

    private val root = ctx.filesDir
    val photos = File(root, "photos").apply { mkdirs() }
    /** Photos of where you put things: apart from the others, so clearing out old photos never removes them. */
    private val thingPhotos = File(root, "things").apply { mkdirs() }
    private val thingsFile = File(root, "things.jsonl")
    val audio = File(root, "audio").apply { mkdirs() }
    /** Pictures from the web chosen for flashcards. */
    val webPics = File(root, "webpics").apply { mkdirs() }
    fun webPicFile(name: String): File? = if (name.isBlank()) null else File(webPics, name).takeIf { it.exists() }

    /** The file to send to Anki as a card's picture, following the card's choice (or [default]), or null. */
    fun cardPicture(c: Card, default: String): File? = when (c.pic.ifBlank { default }) {
        "none" -> null
        "web" -> webPicFile(c.webPic)
        else -> photoFile(c.photo)
    }
    private val history = File(root, "history").apply { mkdirs() }
    private val summaries = File(root, "summaries").apply { mkdirs() }
    private val memoriesFile = File(root, "memories.jsonl")
    private val cardsFile = File(root, "cards.jsonl")

    fun today(): String = LocalDate.now().toString()
    fun dayOf(t: Long): String = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate().toString()

    /** Puts a smaller copy in a photo's place. False if the photo is gone: one you deleted must not come back. */
    fun replacePhoto(f: File, jpeg: ByteArray): Boolean = synchronized(lock) {
        if (!f.exists()) return false
        TextFiles.writeAtomically(f, jpeg)
        true
    }

    fun savePhoto(jpeg: ByteArray, time: Long): String {
        val name = "$time.jpg"
        TextFiles.writeAtomically(File(photos, name), jpeg)
        changed()
        return name
    }

    fun photoFile(name: String): File? = if (name.isBlank()) null
        else File(if (name.startsWith(THING)) thingPhotos else photos, name).takeIf { it.exists() }

    fun add(e: Entry) {
        synchronized(lock) { File(history, dayOf(e.time) + ".jsonl").appendText(e.toJson().toString() + "\n") }
        changed()
    }

    fun days(): List<String> = history.list()?.filter { it.endsWith(".jsonl") }
        ?.map { it.removeSuffix(".jsonl") }?.sortedDescending() ?: emptyList()

    fun entries(day: String): List<Entry> = synchronized(lock) {
        val f = File(history, "$day.jsonl")
        if (!f.exists()) return emptyList()
        f.readLines().mapNotNull { runCatching { Entry.from(JSONObject(it)) }.getOrNull() }
    }

    /** What was worked out from one day's file, good for as long as the file is as it was then ([size], [at]). */
    private class Kept<T>(val size: Long, val at: Long, val value: T) { fun fits(f: File) = f.length() == size && f.lastModified() == at }

    /** One day for the numbers in Learn. Only days that changed since the last time are read again. */
    fun facts(day: String): Stats.Facts = synchronized(lock) {
        val f = File(history, "$day.jsonl")
        if (!f.exists()) return Stats.NOTHING
        keptFacts[f.path]?.takeIf { it.fits(f) }?.let { return it.value }
        val size = f.length(); val at = f.lastModified()
        Stats.facts(entries(day)).also { keptFacts[f.path] = Kept(size, at, it) }
    }

    /** A line of history, ready to be searched. */
    private class Line(val entry: Entry, val doc: com.kotobalens.assist.Search.Doc)

    /** One day's lines for searching, kept between letters typed (Android may take them back when memory is short). */
    private fun lines(day: String): List<Line> = synchronized(lock) {
        val f = File(history, "$day.jsonl")
        if (!f.exists()) return emptyList()
        keptLines[f.path]?.get()?.takeIf { it.fits(f) }?.let { return it.value }
        val size = f.length(); val at = f.lastModified()
        val l = entries(day).map { e -> Line(e, com.kotobalens.assist.Search.Doc(0, e.time,
            listOf(e.ja, e.reading, e.en, e.note, e.heard, e.seen, wordForms(e.words)).joinToString(" "))) }
        keptLines[f.path] = java.lang.ref.SoftReference(Kept(size, at, l))
        l
    }

    /** The last [n] lines of today's history, read from the end of the file (not the whole day). */
    fun recent(n: Int): List<Entry> = synchronized(lock) {
        TextFiles.tailLines(File(history, today() + ".jsonl"), n).mapNotNull { runCatching { Entry.from(JSONObject(it)) }.getOrNull() }
    }

    /**
     * [recent], as the AI may see it: what you asked about your calendar stays, what was read out from it doesn't.
     * Your calendar is never sent to the AI.
     */
    fun recentForAi(n: Int): List<Entry> = recent(n).map {
        if (it.kind == Entry.CALENDAR) it.copy(kind = "voice", en = "(read out from the calendar on the phone)") else it }

    // ---- Summaries ----
    fun saveSummary(day: String, text: String) = synchronized(lock) { TextFiles.writeAtomically(File(summaries, "$day.txt"), text) }
    fun summary(day: String): String = File(summaries, "$day.txt").let { if (it.exists()) it.readText() else "" }

    // ---- Journal (one diary entry per day) ----
    private val journalDir = File(root, "journal").apply { mkdirs() }
    fun saveJournal(day: String, o: JSONObject) = synchronized(lock) { TextFiles.writeAtomically(File(journalDir, "$day.json"), o.toString()) }
    /**
     * Your changes to a day's entry, saved as you type (the entry itself, and what goes with it, stay until it's checked).
     * [of]: the entry they were made to; if that has been replaced meanwhile, they're not put over the new one.
     */
    fun saveJournalDraft(day: String, text: String, of: String): Boolean = synchronized(lock) {
        val o = journal(day) ?: return false
        if (o.optString("ja") != of) return false
        if (text == of) o.remove("draft") else o.put("draft", text)
        saveJournal(day, o)
        true
    }
    fun journal(day: String): JSONObject? =
        File(journalDir, "$day.json").takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    // ---- Memories ----
    /** Returns when it was saved, which is also how it's found again to delete it. */
    fun addMemory(text: String): Long = synchronized(lock) {
        val at = System.currentTimeMillis()
        memoriesFile.appendText(JSONObject().put("time", at).put("text", text).toString() + "\n")
        changed()
        at
    }
    fun memories(): List<Memory> = synchronized(lock) {
        if (!memoriesFile.exists()) return emptyList()
        memoriesFile.readLines().mapNotNull { l ->
            runCatching { JSONObject(l).let { Memory(it.optLong("time"), it.optString("text")) } }.getOrNull()
        }
    }
    fun deleteMemory(time: Long) = synchronized(lock) {
        val keep = memories().filter { it.time != time }
        TextFiles.writeAtomically(memoriesFile, keep.joinToString("") {
            JSONObject().put("time", it.time).put("text", it.text).toString() + "\n"
        })
        changed()
    }

    // ---- Where things are ----
    /** Newest first. */
    fun things(): List<Thing> = synchronized(lock) {
        if (!thingsFile.exists()) return emptyList()
        thingsFile.readLines().mapNotNull { l -> runCatching { JSONObject(l).let {
            Thing(it.getLong("time"), it.getString("item"), it.optString("place"), it.optString("heard"), it.optString("photo")) } }.getOrNull() }
            .sortedByDescending { it.time }
    }
    private fun writeThings(l: List<Thing>) = TextFiles.writeAtomically(thingsFile, l.sortedBy { it.time }.joinToString("") {
        JSONObject().put("time", it.time).put("item", it.item).put("place", it.place).put("heard", it.heard).put("photo", it.photo).toString() + "\n" })

    /** Saves it and returns it as read back. */
    fun addThing(item: String, place: String, heard: String, jpeg: ByteArray?): Thing = synchronized(lock) {
        val at = System.currentTimeMillis()
        val name = if (jpeg == null) "" else "$THING$at.jpg".also { TextFiles.writeAtomically(File(thingPhotos, it), jpeg) }
        writeThings(things() + Thing(at, item, place, heard, name))
        changed()
        things().first { it.time == at }
    }
    fun deleteThing(time: Long) = synchronized(lock) {
        val all = things()
        all.filter { it.time == time }.forEach { if (it.photo.isNotEmpty()) File(thingPhotos, it.photo).delete() }
        writeThings(all.filter { it.time != time })
        changed()
    }

    // ---- Search ----
    /** The lines of history that best match any of [terms], best first. Read a day at a time, off the main thread. */
    fun search(terms: List<String>, from: Long, to: Long, max: Int): List<Entry> {
        if (terms.isEmpty()) return emptyList()
        val all = daysBetween(from, to).flatMap { lines(it) }.filter { it.entry.time in from until to }
        val best = com.kotobalens.assist.Search.rank(all.map { it.doc }, terms, max)
        val place = best.withIndex().associate { (i, d) -> d to i }
        return all.filter { it.doc in place }.sortedBy { place[it.doc] }.map { it.entry }
    }

    /** The dictionary forms and meanings in a sentence's word breakdown, so 飾る and "decorate" find 飾って. */
    private fun wordForms(words: String): String = if (words.isBlank()) "" else runCatching {
        val a = org.json.JSONArray(words)
        (0 until a.length()).joinToString(" ") { i -> a.getJSONObject(i).let { it.optString("d") + " " + it.optString("dr") + " " + it.optString("m") } }
    }.getOrDefault("")

    // ---- Flashcards ----
    fun cards(): List<Card> = synchronized(lock) {
        if (!cardsFile.exists()) return emptyList()
        cardsFile.readLines().mapNotNull { runCatching { Card.from(JSONObject(it)) }.getOrNull() }
    }
    /** Adds a card unless the same word is already waiting or exported. Returns true if added. */
    fun addCard(c: Card): Boolean = synchronized(lock) {
        if (cards().any { it.word == c.word }) return false
        cardsFile.appendText(c.toJson().toString() + "\n")
        changed()
        true
    }
    fun saveCards(all: List<Card>) = synchronized(lock) {
        TextFiles.writeAtomically(cardsFile, all.joinToString("") { it.toJson().toString() + "\n" })
        changed()
    }
    // Each change reads and rewrites the file under the lock, so two changes at once can't lose one another
    fun deleteCard(id: Long) = synchronized(lock) { saveCards(cards().filter { it.id != id }) }
    fun deleteCards(ids: Set<Long>) = synchronized(lock) { saveCards(cards().filter { it.id !in ids }) }
    /** Saves an edited card in place. */
    fun updateCard(c: Card) = synchronized(lock) { saveCards(cards().map { if (it.id == c.id) c else it }) }
    /** Puts deleted cards back (Undo). */
    fun restoreCards(back: List<Card>) = synchronized(lock) { saveCards((cards() + back).distinctBy { it.id }.sortedBy { it.id }) }
    fun setExported(ids: Set<Long>, exported: Boolean) = synchronized(lock) {
        saveCards(cards().map { if (it.id in ids) it.copy(exported = exported) else it })
    }

    // ---- Photos and history manager (History → Photos and storage) ----
    fun photoTime(f: File): Long? = f.name.removeSuffix(".jpg").toLongOrNull()

    /** Saved photos taken in [from, to), oldest first. */
    fun photosIn(from: Long, to: Long): List<File> =
        (photos.listFiles() ?: emptyArray()).filter { f -> photoTime(f)?.let { it in from until to } == true }
            .sortedBy { photoTime(it) }

    /** Every day that has a saved photo or history, newest first. */
    fun allDays(): List<String> {
        val d = HashSet(days())
        photos.list()?.forEach { n -> n.removeSuffix(".jpg").toLongOrNull()?.let { d.add(dayOf(it)) } }
        return d.sortedDescending()
    }

    /** History lines in [from, to) whose kind is in [kinds]. */
    fun entriesIn(from: Long, to: Long, kinds: Set<String>): List<Entry> = synchronized(lock) {
        daysBetween(from, to).flatMap { entries(it) }.filter { it.time in from until to && it.kind in kinds }
    }

    private fun daysBetween(from: Long, to: Long): List<String> {
        val first = if (from <= 0) "" else dayOf(from)
        val last = if (to == Long.MAX_VALUE) "\uFFFF" else dayOf(to - 1)
        return days().filter { it in first..last }
    }

    /** Deletes history lines in [from, to) whose kind is in [kinds]. Returns how many. */
    fun deleteEntries(from: Long, to: Long, kinds: Set<String>): Int = synchronized(lock) {
        var n = 0
        for (day in daysBetween(from, to)) {
            val f = File(history, "$day.jsonl")
            val all = entries(day)
            val keep = all.filterNot { it.time in from until to && it.kind in kinds }
            n += all.size - keep.size
            if (keep.size != all.size) rewrite(f, keep)
        }
        n
    }

    private fun rewrite(f: File, keep: List<Entry>) {
        if (keep.isEmpty()) f.delete()
        else TextFiles.writeAtomically(f, keep.joinToString("") { it.toJson().toString() + "\n" })
        changed()
    }

    /** Photos on flashcards not yet sent to Anki: kept, so the cards still get their picture. */
    fun photosOnWaitingCards(): Set<String> = cards().filter { !it.exported }.map { it.photo }.toSet()

    /**
     * Deletes these photos. The sentences that went with them stay (without the picture); empty
     * "taken while away" lines are removed. Returns (deleted, kept because a flashcard uses it).
     */
    fun deletePhotos(files: List<File>): Pair<Int, Int> = synchronized(lock) {
        val onCards = photosOnWaitingCards()
        var deleted = 0; var kept = 0
        val gone = HashSet<String>()
        for (f in files) {
            if (f.name in onCards) { kept++; continue }
            if (f.delete()) { deleted++; gone.add(f.name) }
        }
        if (gone.isNotEmpty()) changed()
        if (gone.isNotEmpty()) {
            val times = gone.mapNotNull { it.removeSuffix(".jpg").toLongOrNull() }
            val from = times.minOrNull() ?: 0L
            for (day in daysBetween(from - 86_400_000L, Long.MAX_VALUE)) {
                val all = entries(day)
                if (all.none { it.photo in gone }) continue
                val fixed = all.mapNotNull { e ->
                    when {
                        e.photo !in gone -> e
                        e.kind == "away" && e.ja.isBlank() -> null
                        else -> e.copy(photo = "")
                    }
                }
                rewrite(File(history, "$day.jsonl"), fixed)
            }
        }
        deleted to kept
    }

    /** Deletes history and photos older than the number of days in Settings (0 = keep forever). */
    fun cleanUp(keepDays: Int) = synchronized(lock) {
        if (keepDays <= 0) return@synchronized
        val cutoff = LocalDate.now().minusDays(keepDays.toLong()).toString()
        var removed = 0
        history.listFiles()?.forEach { if (it.name.removeSuffix(".jsonl") < cutoff && it.delete()) removed++ }
        val cutoffMs = System.currentTimeMillis() - keepDays * 86_400_000L
        val inCards = cards().map { it.photo }.toSet()
        photos.listFiles()?.forEach { f ->
            val t = f.name.removeSuffix(".jpg").toLongOrNull() ?: return@forEach
            if (t < cutoffMs && f.name !in inCards && f.delete()) removed++
        }
        audio.listFiles()?.forEach { if (it.lastModified() < System.currentTimeMillis() - 86_400_000L) it.delete() }
        if (removed > 0) changed()
    }
}
