package com.kotobalens.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One thing the app said (or heard). Saved one per line in history/<date>.jsonl. */
data class Entry(
    val time: Long,
    val kind: String,          // "narrate", "assistant", "sign", "quiz", "voice", "recap"
    val ja: String,
    val reading: String,
    val en: String,
    val note: String = "",
    val heard: String = "",
    val model: String = "",
    val photo: String = "",    // file name in photos/, or ""
    val words: String = "",    // word-by-word breakdown as JSON: [{w, r, m, d}]
) {
    fun toJson(): JSONObject = JSONObject().put("time", time).put("kind", kind).put("ja", ja)
        .put("reading", reading).put("en", en).put("note", note).put("heard", heard)
        .put("model", model).put("photo", photo).put("words", words)

    companion object {
        fun from(o: JSONObject) = Entry(
            o.optLong("time"), o.optString("kind"), o.optString("ja"), o.optString("reading"),
            o.optString("en"), o.optString("note"), o.optString("heard"), o.optString("model"),
            o.optString("photo"), o.optString("words"),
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
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("word", word).put("wordFurigana", wordFurigana)
        .put("wordReading", wordReading).put("wordMeaning", wordMeaning).put("sentence", sentence)
        .put("sentenceFurigana", sentenceFurigana).put("sentenceMeaning", sentenceMeaning)
        .put("photo", photo).put("exported", exported)

    companion object {
        fun from(o: JSONObject) = Card(
            o.optLong("id"), o.optString("word"), o.optString("wordFurigana"), o.optString("wordReading"),
            o.optString("wordMeaning"), o.optString("sentence"), o.optString("sentenceFurigana"),
            o.optString("sentenceMeaning"), o.optString("photo"), o.optBoolean("exported"),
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

data class Memory(val time: Long, val text: String)

class Store(ctx: Context) {
    private val root = ctx.filesDir
    val photos = File(root, "photos").apply { mkdirs() }
    val audio = File(root, "audio").apply { mkdirs() }
    private val history = File(root, "history").apply { mkdirs() }
    private val summaries = File(root, "summaries").apply { mkdirs() }
    private val memoriesFile = File(root, "memories.jsonl")
    private val cardsFile = File(root, "cards.jsonl")
    private val lock = Any()

    fun today(): String = LocalDate.now().toString()
    private fun dayOf(t: Long): String = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate().toString()

    fun savePhoto(jpeg: ByteArray, time: Long): String {
        val name = "$time.jpg"
        File(photos, name).writeBytes(jpeg)
        return name
    }

    fun photoFile(name: String): File? = if (name.isBlank()) null else File(photos, name).takeIf { it.exists() }

    fun add(e: Entry) = synchronized(lock) {
        File(history, dayOf(e.time) + ".jsonl").appendText(e.toJson().toString() + "\n")
    }

    fun days(): List<String> = history.list()?.filter { it.endsWith(".jsonl") }
        ?.map { it.removeSuffix(".jsonl") }?.sortedDescending() ?: emptyList()

    fun entries(day: String): List<Entry> = synchronized(lock) {
        val f = File(history, "$day.jsonl")
        if (!f.exists()) return emptyList()
        f.readLines().mapNotNull { runCatching { Entry.from(JSONObject(it)) }.getOrNull() }
    }

    fun recent(n: Int): List<Entry> = entries(today()).takeLast(n)

    // ---- Summaries ----
    fun saveSummary(day: String, text: String) = File(summaries, "$day.txt").writeText(text)
    fun summary(day: String): String = File(summaries, "$day.txt").let { if (it.exists()) it.readText() else "" }

    // ---- Journal (one diary entry per day) ----
    private val journalDir = File(root, "journal").apply { mkdirs() }
    fun saveJournal(day: String, o: JSONObject) = File(journalDir, "$day.json").writeText(o.toString())
    fun journal(day: String): JSONObject? =
        File(journalDir, "$day.json").takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    // ---- Memories ----
    fun addMemory(text: String) = synchronized(lock) {
        memoriesFile.appendText(JSONObject().put("time", System.currentTimeMillis()).put("text", text).toString() + "\n")
    }
    fun memories(): List<Memory> = synchronized(lock) {
        if (!memoriesFile.exists()) return emptyList()
        memoriesFile.readLines().mapNotNull { l ->
            runCatching { JSONObject(l).let { Memory(it.optLong("time"), it.optString("text")) } }.getOrNull()
        }
    }
    fun deleteMemory(time: Long) = synchronized(lock) {
        val keep = memories().filter { it.time != time }
        memoriesFile.writeText(keep.joinToString("") {
            JSONObject().put("time", it.time).put("text", it.text).toString() + "\n"
        })
    }

    // ---- Flashcards ----
    fun cards(): List<Card> = synchronized(lock) {
        if (!cardsFile.exists()) return emptyList()
        cardsFile.readLines().mapNotNull { runCatching { Card.from(JSONObject(it)) }.getOrNull() }
    }
    /** Adds a card unless the same word is already waiting or exported. Returns true if added. */
    fun addCard(c: Card): Boolean = synchronized(lock) {
        if (cards().any { it.word == c.word }) return false
        cardsFile.appendText(c.toJson().toString() + "\n")
        true
    }
    fun saveCards(all: List<Card>) = synchronized(lock) {
        cardsFile.writeText(all.joinToString("") { it.toJson().toString() + "\n" })
    }
    fun deleteCard(id: Long) = saveCards(cards().filter { it.id != id })

    /** Deletes history and photos older than the number of days in Settings (0 = keep forever). */
    fun cleanUp(keepDays: Int) {
        if (keepDays <= 0) return
        val cutoff = LocalDate.now().minusDays(keepDays.toLong()).toString()
        history.listFiles()?.forEach { if (it.name.removeSuffix(".jsonl") < cutoff) it.delete() }
        val cutoffMs = System.currentTimeMillis() - keepDays * 86_400_000L
        val inCards = cards().map { it.photo }.toSet()
        photos.listFiles()?.forEach { f ->
            val t = f.name.removeSuffix(".jpg").toLongOrNull() ?: return@forEach
            if (t < cutoffMs && f.name !in inCards) f.delete()
        }
        audio.listFiles()?.forEach { if (it.lastModified() < System.currentTimeMillis() - 86_400_000L) it.delete() }
    }
}
