package com.kotobalens.anki

import android.content.Context
import android.net.Uri
import com.ichi2.anki.FlashCardsContract
import com.ichi2.anki.api.AddContentApi
import com.kotobalens.AppState
import com.kotobalens.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Reads which Kaishi 1.5k words you already know from AnkiDroid, so sentences can be built mostly from
 * words you've studied, plus one word that's next in your deck. Read-only: nothing in Anki is changed.
 */
class AnkiProgress(private val ctx: Context) {
    private val settings = Settings.get(ctx)
    private val cacheFile = File(ctx.filesDir, "anki_progress.json")

    class Snapshot(
        val known: List<String>,       // studied words, most recently reviewed first
        val recent: List<String>,      // reviewed in the last 7 days
        val next: List<String>,        // the next new words in the deck
        val time: Long,
    ) {
        val isEmpty get() = known.isEmpty() && next.isEmpty()
    }

    @Volatile private var cached: Snapshot? = null

    fun snapshot(): Snapshot? {
        cached?.let { return it }
        val s = runCatching {
            val o = JSONObject(cacheFile.readText())
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            Snapshot(list("known"), list("recent"), list("next"), o.optLong("time"))
        }.getOrNull()
        cached = s
        return s
    }

    private fun save(s: Snapshot) {
        cached = s
        cacheFile.writeText(JSONObject().put("known", JSONArray(s.known)).put("recent", JSONArray(s.recent))
            .put("next", JSONArray(s.next)).put("time", s.time).toString())
    }

    /** Words from notes matching an Anki search, using each note type's "Word" field. */
    private fun words(search: String, limit: Int, api: AddContentApi, wordIndex: HashMap<Long, Int>): List<String> {
        val out = LinkedHashSet<String>()
        val uri: Uri = FlashCardsContract.Note.CONTENT_URI
        val c = ctx.contentResolver.query(uri, arrayOf(FlashCardsContract.Note.MID, FlashCardsContract.Note.FLDS),
            search, null, null) ?: return emptyList()
        c.use {
            val iMid = it.getColumnIndex(FlashCardsContract.Note.MID)
            val iFlds = it.getColumnIndex(FlashCardsContract.Note.FLDS)
            while (it.moveToNext() && out.size < limit) {
                val mid = it.getLong(iMid)
                val idx = wordIndex.getOrPut(mid) {
                    val names = api.getFieldList(mid)?.map { n -> n.lowercase().trim() } ?: emptyList()
                    names.indexOfFirst { n -> n == "word" || n == "expression" || n == "vocab" }.coerceAtLeast(0)
                }
                val fields = it.getString(iFlds)?.split('\u001f') ?: continue
                val w = fields.getOrNull(idx)?.replace(Regex("<[^>]*>"), "")?.replace(Regex("\\[[^]]*]"), "")
                    ?.replace(" ", "")?.trim() ?: continue
                if (w.isNotEmpty() && w.length <= 12) out.add(w)
            }
        }
        return out.toList()
    }

    /** Reads your deck again. Returns a message for the screen. */
    suspend fun refresh(): String = withContext(Dispatchers.IO) {
        try {
            if (AddContentApi.getAnkiDroidPackageName(ctx) == null) return@withContext "AnkiDroid isn't installed."
            val api = AddContentApi(ctx)
            val idx = HashMap<Long, Int>()
            val noteType = "\"note:${settings.ankiNoteType}\""
            val recent = words("$noteType rated:7", 150, api, idx)
            val studied = words("$noteType -is:new", 3000, api, idx)
            val next = words("$noteType is:new", 15, api, idx)
            val known = (recent + studied).distinct()
            val snap = Snapshot(known, recent, next, System.currentTimeMillis())
            save(snap)
            AppState.log("Anki progress: ${known.size} words studied, next: ${next.take(3).joinToString("、")}")
            "Found ${known.size} studied words in \"${settings.ankiNoteType}\". Next new words: " +
                next.take(5).joinToString("、").ifEmpty { "none" }
        } catch (e: SecurityException) {
            "Allow access to AnkiDroid first (Learn tab)."
        } catch (e: Exception) {
            "Couldn't read AnkiDroid: ${e.message}"
        }
    }

    /** Re-reads the deck if the copy is more than 6 hours old. */
    suspend fun refreshIfOld() {
        val s = snapshot()
        if (s == null || System.currentTimeMillis() - s.time > 6 * 3_600_000L) refresh()
    }

    /** The words to tell the AI about: recently reviewed first, then others, up to [max]. */
    fun forPrompt(max: Int = 300): Snapshot? {
        val s = snapshot() ?: return null
        if (s.isEmpty) return null
        val rest = s.known.filter { it !in s.recent }.shuffled().take((max - s.recent.size).coerceAtLeast(0))
        return Snapshot((s.recent.take(max) + rest), s.recent, s.next, s.time)
    }
}
