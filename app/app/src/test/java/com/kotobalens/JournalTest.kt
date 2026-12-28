package com.kotobalens

import com.kotobalens.data.Card
import com.kotobalens.data.Store
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JournalTest {
    private val store = Store(RuntimeEnvironment.getApplication())
    private val day = "2026-01-02"

    @Test fun changesAreKeptUntilTheEntryIsReplaced() {
        assertFalse("nothing to change yet", store.saveJournalDraft(day, "x", ""))
        store.saveJournal(day, JSONObject().put("ja", "one").put("en", "1"))
        assertTrue(store.saveJournalDraft(day, "one, mine", "one"))
        assertEquals("one, mine", store.journal(day)!!.getString("draft"))
        assertEquals("the entry itself stays", "1", store.journal(day)!!.getString("en"))
        assertTrue(store.saveJournalDraft(day, "one", "one"))
        assertFalse("changed back", store.journal(day)!!.has("draft"))
        // A late save must not land on an entry written meanwhile
        store.saveJournal(day, JSONObject().put("ja", "two"))
        assertFalse(store.saveJournalDraft(day, "one, mine", "one"))
        assertFalse(store.journal(day)!!.has("draft"))
    }

    /** Open screens show a change only if they're told about it. */
    @Test fun everyChangeIsAnnounced() {
        fun changes(what: String, block: () -> Unit) { val was = Store.changes.value; block(); assertTrue(what, Store.changes.value > was) }
        val c = Card(7, "w", "w", "w", "m", "s", "s", "m", "")
        changes("card added") { store.addCard(c) }
        changes("card changed") { store.updateCard(c.copy(wordMeaning = "n")) }
        changes("cards sent") { store.setExported(setOf(7), true) }
        changes("card deleted") { store.deleteCard(7) }
        changes("cards restored") { store.restoreCards(listOf(c)) }
        val at = store.addMemory("x")
        changes("memory deleted") { store.deleteMemory(at) }
        store.deleteCard(7)
    }
}
