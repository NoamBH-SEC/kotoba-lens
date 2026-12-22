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
        val weak: List<String> = emptyList(),   // words you struggle with in Anki, most recently failed first
    ) {
        val isEmpty get() = known.isEmpty() && next.isEmpty()
    }

    @Volatile private var cached: Snapshot? = null

    fun snapshot(): Snapshot? {
        cached?.let { return it }
        val s = runCatching {
            val o = JSONObject(cacheFile.readText())
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            Snapshot(list("known"), list("recent"), list("next"), o.optLong("time"), list("weak"))
        }.getOrNull()
        cached = s
        return s
    }

    private fun save(s: Snapshot) {
        cached = s
        com.kotobalens.data.TextFiles.writeAtomically(cacheFile, JSONObject().put("known", JSONArray(s.known))
            .put("recent", JSONArray(s.recent)).put("next", JSONArray(s.next)).put("time", s.time)
            .put("weak", JSONArray(s.weak)).toString())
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
            // Words you struggle with, using Anki's own search: answered Again lately, forgotten often, low ease,
            // or (with FSRS on) less than 85% likely to be remembered now. Most recently failed first. A search
            // Anki refuses (prop:r without FSRS) is skipped.
            fun tier(q: String, n: Int) = runCatching { words("$noteType -is:new -is:suspended $q", n, api, idx) }.getOrDefault(emptyList())
            val weak = (tier("rated:7:1", 30) + tier("rated:14:1", 30) + tier("prop:lapses>=3", 40) +
                tier("prop:r<0.85", 40) + tier("prop:ease<2.2", 40)).distinct().take(30)
            val snap = Snapshot(known, recent, next, System.currentTimeMillis(), weak)
            save(snap)
            AppState.log("Anki progress: ${known.size} words studied, ${weak.size} weak, next: ${next.take(3).joinToString("、")}")
            "Found ${known.size} studied words in \"${settings.ankiNoteType}\", ${weak.size} you struggle with" +
                (if (weak.isNotEmpty()) " (" + weak.take(5).joinToString("、") + ")" else "") + ". Next new words: " +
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

    /**
     * The words to tell the AI about: recently reviewed first, then others, up to [max]. With [weakPicks], also
     * that many of your weak words to try to use, the ones used least today first, so all of them come up
     * through the day.
     */
    fun forPrompt(max: Int = 300, weakPicks: Int = 0): Snapshot? {
        val s = snapshot() ?: return null
        if (s.isEmpty) return null
        val rest = s.known.filter { it !in s.recent }.shuffled().take((max - s.recent.size).coerceAtLeast(0))
        val counts = usedToday()
        val picks = if (weakPicks > 0) s.weak.shuffled().sortedBy { counts[it] ?: 0 }.take(weakPicks) else emptyList()
        return Snapshot((s.recent.take(max) + rest), s.recent, s.next, s.time, picks)
    }

    // ---- How often each weak word came up today (resets each day)
    private val usedFile = File(ctx.filesDir, "anki_weak_today.json")
    private fun today() = java.time.LocalDate.now().toString()

    /** Weak word → sentences that used it today. */
    @Synchronized fun usedToday(): Map<String, Int> = runCatching {
        val o = JSONObject(usedFile.readText())
        if (o.optString("day") != today()) return@runCatching emptyMap<String, Int>()
        val c = o.getJSONObject("counts")
        c.keys().asSequence().associateWith { c.getInt(it) }
    }.getOrDefault(emptyMap())

    /**
     * After a sentence: which of [offered] weak words it used (in its text, or as a word's dictionary form),
     * counted for today. Returns that word, or "".
     */
    @Synchronized fun noteUsed(offered: List<String>, ja: String, wordsJson: String): String {
        if (offered.isEmpty() || ja.isBlank()) return ""
        val forms = runCatching {
            val a = JSONArray(wordsJson)
            (0 until a.length()).flatMap { i -> a.getJSONObject(i).let { listOf(it.optString("d"), it.optString("w")) } }
        }.getOrDefault(emptyList()).filter { it.isNotBlank() }.toSet()
        val hit = offered.firstOrNull { it in forms || ja.contains(it) } ?: return ""
        val counts = usedToday().toMutableMap()
        counts[hit] = (counts[hit] ?: 0) + 1
        runCatching { com.kotobalens.data.TextFiles.writeAtomically(usedFile, JSONObject().put("day", today()).put("counts", JSONObject(counts as Map<*, *>)).toString()) }
        AppState.log("Practice word used: $hit (${counts[hit]}× today)")
        return hit
    }
}
