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

    companion object {
        private val heard = setOf("narrate", "assistant", "sign", "voice", "conversation", "quiz")

        fun compute(store: Store, dailyGoal: Int): Stats {
            val days = (0 until 90).map { LocalDate.now().minusDays(it.toLong()).toString() }.reversed()
            val cardsByDay = store.cards().groupingBy {
                java.time.Instant.ofEpochMilli(it.id).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            }.eachCount()
            val seen = HashSet<String>()
            val all = days.map { d ->
                val entries = store.entries(d)
                var newWords = 0
                for (e in entries) {
                    if (e.words.isBlank()) continue
                    runCatching {
                        val a = JSONArray(e.words)
                        for (i in 0 until a.length()) {
                            val o = a.getJSONObject(i)
                            val w = o.optString("d").ifBlank { o.optString("w") }
                            if (w.isNotBlank() && seen.add(w)) newWords++
                        }
                    }
                }
                val scores = entries.mapNotNull { e ->
                    Regex("score (\\d+)").find(e.note)?.groupValues?.get(1)?.toIntOrNull()
                }
                Day(d, entries.count { it.kind in heard && it.ja.isNotBlank() }, newWords,
                    entries.count { it.heard.isNotBlank() }, if (scores.isEmpty()) -1 else scores.average().toInt(),
                    cardsByDay[d] ?: 0)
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
