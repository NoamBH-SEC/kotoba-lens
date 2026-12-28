package com.kotobalens.data

import org.json.JSONArray
import java.time.LocalDate

/** Progress worked out from History: nothing extra is stored. */
class Stats(
    val today: Day,
    val week: List<Day>,           // the last 7 days, oldest first
    val wordsAllTime: Int,         // different words met in the last 90 days
    val streak: Int,               // days in a row the daily goal was met (counting today if met)
    val bestStreak: Int,
) {
    class Day(val date: String, val sentences: Int, val newWords: Int, val spoken: Int, val avgScore: Int, val cards: Int)

    /** What one day adds, kept by [Store.facts] until that day's history changes. */
    class Facts(val sentences: Int, val spoken: Int, val scores: List<Int>, val words: Set<String>)

    companion object {
        private val heard = setOf("narrate", "assistant", "sign", "voice", "conversation", "quiz")

        private val SCORE = Regex("score (\\d+)")
        internal val NOTHING = Facts(0, 0, emptyList(), emptySet())

        internal fun facts(entries: List<Entry>): Facts {
            val words = LinkedHashSet<String>()
            for (e in entries) if (e.words.isNotBlank()) runCatching {
                val a = JSONArray(e.words)
                for (i in 0 until a.length()) a.getJSONObject(i).let { o -> o.optString("d").ifBlank { o.optString("w") } }.let { if (it.isNotBlank()) words.add(it) }
            }
            return Facts(entries.count { it.kind in heard && it.ja.isNotBlank() }, entries.count { it.heard.isNotBlank() },
                entries.mapNotNull { SCORE.find(it.note)?.groupValues?.get(1)?.toIntOrNull() }, words)
        }

        fun compute(store: Store, dailyGoal: Int): Stats {
            val days = (0 until 90).map { LocalDate.now().minusDays(it.toLong()).toString() }.reversed()
            val cardsByDay = store.cards().groupingBy {
                java.time.Instant.ofEpochMilli(it.id).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            }.eachCount()
            val seen = HashSet<String>()
            val all = days.map { d ->
                val f = store.facts(d)
                val newWords = f.words.count { seen.add(it) }
                Day(d, f.sentences, newWords, f.spoken, if (f.scores.isEmpty()) -1 else f.scores.average().toInt(), cardsByDay[d] ?: 0)
            }
            // Streaks: days in a row with at least the goal's number of sentences
            var best = 0
            var run = 0
            for (day in all) { run = if (day.sentences >= dailyGoal) run + 1 else 0; best = maxOf(best, run) }
            var streak = 0
            for (day in all.reversed()) {
                if (day.sentences >= dailyGoal) streak++
                else if (day.date == all.last().date) continue   // today isn't over yet
                else break
            }
            return Stats(all.last(), all.takeLast(7), seen.size, streak, best)
        }
    }
}
