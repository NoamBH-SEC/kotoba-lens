package com.kotobalens

import com.kotobalens.data.Entry
import com.kotobalens.data.Stats
import com.kotobalens.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Learn's numbers and the search keep what they read; a change to history must still show. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryCacheTest {
    private val store = Store(RuntimeEnvironment.getApplication())
    private val now = System.currentTimeMillis()
    private fun add(at: Long, ja: String, en: String, word: String, note: String = "") = store.add(Entry(at, "narrate", ja, "", en, note, "", "", "", """[{"w":"$word","d":"$word"}]"""))
    private fun find(q: String) = store.search(listOf(q), 0, Long.MAX_VALUE, 10).map { it.en }

    @Test fun changesShow() {
        add(now, "\u672c", "A book", "\u672c"); add(now + 1, "\u732b", "A cat", "\u732b", "score 80")
        Stats.compute(store, 1).today.let { assertEquals(2, it.sentences); assertEquals(2, it.newWords); assertEquals(80, it.avgScore) }
        assertEquals(listOf("A book"), find("book"))
        assertSame("read once", store.facts(store.dayOf(now)), store.facts(store.dayOf(now)))
        add(now + 2, "\u672c", "Another book", "\u672c")
        Stats.compute(store, 1).today.let { assertEquals(3, it.sentences); assertEquals("the same word isn't new twice", 2, it.newWords) }
        assertEquals(setOf("A book", "Another book"), find("book").toSet())
        store.deleteEntries(now, now + 1, setOf("narrate"))
        assertEquals(listOf("Another book"), find("book"))
        assertEquals(2, Stats.compute(store, 1).today.sentences)
        store.deleteEntries(0, Long.MAX_VALUE, setOf("narrate"))
        assertEquals(emptyList<String>(), find("book"))
    }
}
