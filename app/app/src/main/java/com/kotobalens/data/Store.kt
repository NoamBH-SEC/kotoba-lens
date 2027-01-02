package com.kotobalens.data

import android.content.Context
import org.json.JSONObject
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What the app keeps on the phone: history, photos, flashcards, memories, the diary and where things are. */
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

        // The names of everything in a backup, the same as in the app's own folder
        internal const val CARDS = "cards.jsonl"
        internal const val MEMORIES = "memories.jsonl"
        internal const val THINGS = "things.jsonl"
        internal val HISTORY_NAME = Regex("history/\\d{4}-\\d{2}-\\d{2}\\.jsonl")
        internal val DAY_NAME = Regex("summaries/\\d{4}-\\d{2}-\\d{2}\\.txt|journal/\\d{4}-\\d{2}-\\d{2}\\.json")
        internal val PICTURE_NAME = Regex("photos/\\d{1,19}\\.jpg|things/thing_\\d{1,19}\\.jpg|webpics/web_\\d{1,19}(_\\d{1,9})?\\.(jpg|png)")
    }

    private val root = ctx.filesDir
    val photos = File(root, "photos").apply { mkdirs() }
    /** Photos of where you put things: apart from the others, so clearing out old photos never removes them. */
    private val thingPhotos = File(root, "things").apply { mkdirs() }
    private val thingsFile = File(root, THINGS)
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
    private val memoriesFile = File(root, MEMORIES)
    private val cardsFile = File(root, CARDS)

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

    /**
     * Puts [e], with its sentence, in place of the plain line saved for the same photo from the clip's card. False if
     * that line is gone: one you deleted meanwhile must not come back.
     */
    fun fillInAway(e: Entry): Boolean = synchronized(lock) {
        val day = dayOf(e.time)
        val all = entries(day)
        val at = all.indexOfFirst { it.time == e.time && it.kind == "away" && it.photo == e.photo && it.ja.isBlank() && it.en.isBlank() }
        if (at < 0) return false
        rewrite(File(history, "$day.jsonl"), all.toMutableList().also { it[at] = e })
        true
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
        if (o.str("ja") != of) return false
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
        (0 until a.length()).joinToString(" ") { i -> a.getJSONObject(i).let { it.str("d") + " " + it.str("dr") + " " + it.str("m") } }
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

    /**
     * Deletes web pictures that no card uses any more. Not at once when a card is deleted, because of Undo, and not new
     * ones: a picture is there a moment before its card says so. Returns how many.
     */
    fun cleanWebPictures(now: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        // (a card that can't be read isn't a deleted one: then nothing is removed)
        if (cardsFile.exists() && cardsFile.readLines().count { it.isNotBlank() } != cards().size) return 0
        val used = cards().map { it.webPic }.toSet()
        webPics.listFiles()?.count { it.name !in used && it.lastModified() < now - 86_400_000L && it.delete() } ?: 0
    }

    // ---- Photos and history manager (History → Photos and storage) ----
    fun photoTime(f: File): Long? = f.name.removeSuffix(".jpg").toLongOrNull()

    /** Saved photos taken in [from, to), oldest first. */
    fun photosIn(from: Long, to: Long): List<File> =
        (photos.listFiles() ?: emptyArray()).filter { f -> photoTime(f)?.let { it in from until to } == true }
            .sortedBy { photoTime(it) }

    /** History lines in [from, to) whose kind is in [kinds]. */
    fun entriesIn(from: Long, to: Long, kinds: Set<String>): List<Entry> = synchronized(lock) {
        daysBetween(from, to).flatMap { entries(it) }.filter { it.time in from until to && it.kind in kinds }
    }

    private fun daysBetween(from: Long, to: Long): List<String> {
        val first = if (from <= 0) "" else dayOf(from)
        val last = if (to == Long.MAX_VALUE) "\uFFFF" else dayOf(to - 1)
        return days().filter { it in first..last }
    }

    /** Deletes history lines in [from, to) whose kind is in [kinds], and the summaries of those days. Returns how many lines. */
    fun deleteEntries(from: Long, to: Long, kinds: Set<String>): Int = synchronized(lock) {
        var n = 0
        for (day in daysBetween(from, to)) {
            val f = File(history, "$day.jsonl")
            val all = entries(day)
            val keep = all.filterNot { it.time in from until to && it.kind in kinds }
            n += all.size - keep.size
            if (keep.size != all.size) {
                rewrite(f, keep)
                File(summaries, "$day.txt").delete()       // it tells what was in those lines (it can be written again from the rest)
            }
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

    // ---- Backup (Backup.kt). Restoring only adds: nothing here is replaced or removed ----
    /** Every text file of yours, as its name in a backup. */
    internal fun backupTexts(): List<String> = listOf(CARDS, MEMORIES, THINGS) +
        listOf("history", "journal", "summaries").flatMap { d -> (File(root, d).list() ?: emptyArray()).sorted().map { "$d/$it" } }
            .filter { HISTORY_NAME.matches(it) || DAY_NAME.matches(it) }
    internal fun backupText(name: String): String? = synchronized(lock) { File(root, name).takeIf { it.exists() }?.readText() }

    /** Every photo and picture, as its name in a backup, newest first. */
    internal fun backupPictures(): List<Pair<String, File>> = listOf(webPics, thingPhotos, photos)
        .flatMap { d -> (d.listFiles() ?: emptyArray()).sortedByDescending { it.name }.map { "${d.name}/${it.name}" to it } }
        .filter { PICTURE_NAME.matches(it.first) }

    private fun <T> readLines(text: String, read: (JSONObject) -> T): List<T> =
        text.lineSequence().filter { it.isNotBlank() }.mapNotNull { runCatching { read(JSONObject(it)) }.getOrNull() }.toList()

    /** Adds the lines of a day ([name]: history/<date>.jsonl) that aren't here. Returns how many. */
    internal fun addHistory(name: String, text: String): Int = synchronized(lock) {
        val f = File(root, name)
        val here = entries(f.name.removeSuffix(".jsonl"))
        val known = here.map { it.time to it.kind }.toHashSet()
        val new = readLines(text) { Entry.from(it) }.filter { known.add(it.time to it.kind) }.map { it.copy(photo = Backup.photoName(it.photo)) }
        if (new.isNotEmpty()) rewrite(f, (here + new).sortedBy { it.time })
        new.size
    }

    /** A day's summary or diary, if that day has none here. */
    internal fun addDayText(name: String, text: String): Boolean = synchronized(lock) {
        val f = File(root, name)
        if (f.exists() || text.isBlank() || f.name.endsWith(".json") && runCatching { JSONObject(text) }.isFailure) return false
        TextFiles.writeAtomically(f, text)
        changed()
        true
    }

    internal fun addMemories(text: String): Int = synchronized(lock) {
        val times = memories().map { it.time }.toHashSet()
        val new = readLines(text) { Memory(it.getLong("time"), it.getString("text")) }.filter { times.add(it.time) }
        if (new.isEmpty()) return 0
        TextFiles.writeAtomically(memoriesFile, (memories() + new).sortedBy { it.time }.joinToString("") {
            JSONObject().put("time", it.time).put("text", it.text).toString() + "\n" })
        changed()
        new.size
    }

    internal fun addThings(text: String): Int = synchronized(lock) {
        val times = things().map { it.time }.toHashSet()
        val new = readLines(text) { Thing(it.getLong("time"), it.getString("item"), it.optString("place"), it.optString("heard"),
            Backup.photoName(it.optString("photo"))) }.filter { times.add(it.time) }
        if (new.isEmpty()) return 0
        writeThings(things() + new)
        changed()
        new.size
    }

    /** The cards whose word isn't in the list yet, as [addCard] does. */
    internal fun addCards(text: String): Int = synchronized(lock) {
        val here = cards()
        val words = here.map { it.word }.toHashSet(); val ids = here.map { it.id }.toHashSet()
        val new = readLines(text) { Card.from(it) }.filter { it.word.isNotBlank() && it.id !in ids && words.add(it.word) && ids.add(it.id) }
            .map { it.copy(photo = Backup.photoName(it.photo), webPic = Backup.webName(it.webPic)) }
        if (new.isNotEmpty()) saveCards((here + new).sortedBy { it.id })
        new.size
    }

    /** A photo or picture that isn't here. [read] is only asked for it then. */
    internal fun addPicture(name: String, read: () -> ByteArray): Boolean {
        val f = File(root, name)
        if (f.exists()) return false
        val b = read()
        // (a JPEG or a PNG, nothing else)
        if (b.size < 4 || !(b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() || b[0] == 0x89.toByte() && b[1] == 0x50.toByte())) return false
        TextFiles.writeAtomically(f, b)
        changed()
        return true
    }
}
