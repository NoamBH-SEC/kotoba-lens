package com.kotobalens.anki

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Looks a word up on Jisho.org (its public search API), to check a card before it goes to Anki.
 * Free and needs no key; uses none of the Gemini allowance.
 */
object Jisho {
    class Entry(
        val word: String,       // kanji form, or the reading if the word has none
        val reading: String,
        val meanings: List<String>,   // one line per sense, e.g. "to eat; to live on (e.g. a salary)"
        val partOfSpeech: String,
        val jlpt: String,       // "N5" … "N1", or ""
        val common: Boolean,
    )

    suspend fun search(word: String): Result<List<Entry>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL("https://jisho.org/api/v1/search/words?keyword=" + URLEncoder.encode(word.trim(), "UTF-8"))
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 10000
                setRequestProperty("User-Agent", "KotobaLens/2 (personal Japanese study app)")
            }
            try {
                if (c.responseCode != 200) error("Jisho answered ${c.responseCode}")
                val data = JSONObject(c.inputStream.use {
                    com.kotobalens.video.HttpLimits.readBody(it, c.contentLengthLong, com.kotobalens.video.HttpLimits.MAX_SEARCH_ANSWER) }.toString(Charsets.UTF_8)).optJSONArray("data") ?: return@runCatching emptyList()
                (0 until minOf(data.length(), 5)).map { i ->
                    val d = data.getJSONObject(i)
                    val jp = d.optJSONArray("japanese")?.optJSONObject(0)
                    val senses = d.optJSONArray("senses")
                    val meanings = (0 until minOf(senses?.length() ?: 0, 4)).map { k ->
                        val defs = senses!!.getJSONObject(k).optJSONArray("english_definitions")
                        (0 until (defs?.length() ?: 0)).joinToString("; ") { defs!!.getString(it) }
                    }.filter { it.isNotBlank() }
                    val pos = senses?.optJSONObject(0)?.optJSONArray("parts_of_speech")?.let { a ->
                        (0 until a.length()).joinToString(", ") { a.getString(it) }
                    } ?: ""
                    val jlpt = d.optJSONArray("jlpt")?.let { a ->
                        (0 until a.length()).map { a.getString(it) }.maxOrNull()?.removePrefix("jlpt-")?.uppercase()
                    } ?: ""
                    val reading = jp?.optString("reading") ?: ""
                    Entry(jp?.optString("word")?.ifBlank { reading } ?: reading, reading, meanings, pos, jlpt,
                        d.optBoolean("is_common"))
                }
            } finally { c.disconnect() }
        }
    }

    fun pageUrl(word: String) = "https://jisho.org/search/" + URLEncoder.encode(word.trim(), "UTF-8").replace("+", "%20")
}
