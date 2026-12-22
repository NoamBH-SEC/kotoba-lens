package com.kotobalens.assist

import java.util.Locale
import kotlin.math.ln

/**
 * Finds lines of history by words, on the phone. No Android code, so it is unit tested.
 *
 * English is matched by whole words with simple endings removed ("keys" finds "key"); Japanese, which has no
 * spaces, by whether the text contains the term. A rare word counts for more than a common one, a line that has
 * more of the words comes first, and between equals the newest wins.
 */
object Search {
    private fun isCjk(c: Char) = c.code in 0x3040..0x30FF || c.code in 0x3400..0x9FFF || c == '々'
    private val WORD = Regex("[\\p{L}\\p{N}']+")
    private val STOP = setOf("the", "a", "an", "my", "your", "of", "in", "on", "at", "to", "is", "was", "were", "are", "and", "or", "i",
        "it", "that", "this", "me", "did", "do", "for", "with", "what", "where", "when", "which", "who", "how")

    fun stem(word: String): String {
        val w = word.lowercase(Locale.ROOT).removeSuffix("'s").trim('\'')
        return when {
            w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
            w.length > 4 && (w.endsWith("sses") || w.endsWith("shes") || w.endsWith("ches") || w.endsWith("xes")) -> w.dropLast(2)
            w.length > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") -> w.dropLast(1)
            else -> w
        }
    }

    /** The words of a text worth matching (small words like "the" left out). */
    fun words(text: String): Set<String> = WORD.findAll(text).map { it.value }.filter { it.none(::isCjk) }
        .map { it.lowercase(Locale.ROOT) }.filter { it !in STOP }.map(::stem).filter { it.isNotEmpty() }.toSet()

    class Doc(val index: Int, val time: Long, text: String) {
        val lower = text.lowercase(Locale.ROOT)
        val words = words(text)
    }

    fun matches(term: String, d: Doc): Boolean {
        val t = term.trim()
        if (t.isEmpty()) return false
        if (t.any(::isCjk)) return d.lower.contains(t.lowercase(Locale.ROOT))
        val w = words(t)
        return w.isNotEmpty() && d.words.containsAll(w)
    }

    /** The [max] best lines for [terms], best first. Terms are alternatives: a line needs at least one. */
    fun rank(docs: List<Doc>, terms: List<String>, max: Int): List<Doc> {
        val ts = terms.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }
        if (ts.isEmpty() || docs.isEmpty()) return emptyList()
        val hits = ts.map { t -> docs.filter { matches(t, it) } }
        val score = HashMap<Doc, Double>()
        for (h in hits) {
            val weight = ln(1.0 + docs.size.toDouble() / h.size.coerceAtLeast(1))
            for (d in h) score[d] = (score[d] ?: 0.0) + weight
        }
        return score.entries.sortedWith(compareByDescending<Map.Entry<Doc, Double>> { it.value }.thenByDescending { it.key.time })
            .take(max).map { it.key }
    }

    /** At most [max] of [list], spread evenly from first to last (for "what did I do yesterday?"). */
    fun <T> spread(list: List<T>, max: Int): List<T> = if (list.size <= max || max < 2) list.take(max)
        else (0 until max).map { list[(it.toLong() * (list.size - 1) / (max - 1)).toInt()] }

    /** What to look for in a typed search: every word on its own, plus a run of Japanese as it is. */
    fun terms(query: String): List<String> = WORD.findAll(query).map { it.value }
        .filter { it.any(::isCjk) || it.lowercase(Locale.ROOT) !in STOP }.toList()
}
