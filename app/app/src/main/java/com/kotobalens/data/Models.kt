package com.kotobalens.data

import org.json.JSONObject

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
