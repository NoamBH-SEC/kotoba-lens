package com.kotobalens

import com.kotobalens.data.Card
import com.kotobalens.data.str
import com.kotobalens.features.Pipeline
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the AI answers, where it isn't what was asked for. */
class AiTextTest {
    /** As on a phone: Android's optString gives the word "null" for an explicit null. (The library used by the tests doesn't.) */
    private class Android(text: String) : JSONObject(text) {
        override fun optString(key: String?, defaultValue: String): String = opt(key)?.toString() ?: defaultValue
        override fun optString(key: String?): String = optString(key, "")
    }

    @Test fun nullIsNotAWord() {
        val o = Android("""{"note": null, "sentence": "猫です。", "empty": ""}""")
        assertEquals("this is what happened", "null", o.optString("note"))
        assertEquals("", o.str("note"))
        assertEquals("猫です。", o.str("sentence"))
        assertEquals("", o.str("missing")); assertEquals("x", o.str("missing", "x"))
        assertEquals("x", o.str("note", "x")); assertEquals("", o.str("empty", "x"))
        assertEquals("a word may be that word", "null", Android("""{"word":"null"}""").str("word"))
    }

    @Test fun noCardFromNull() {
        assertNull(Card.fromAi(Android("""{"word": null, "word_meaning": "cat"}""")))
        val c = Card.fromAi(Android("""{"word": "猫", "word_furigana": null, "word_meaning": null, "sentence": null}"""))!!
        assertEquals("猫", c.wordFurigana); assertEquals("", c.wordMeaning); assertEquals("", c.sentence); assertEquals("", c.sentenceFurigana)
    }

    @Test fun nothingNewIsSaidOnlyWhenItIsTime() {
        assertFalse("something new", Pipeline.staysQuiet(true, 180, 1000))
        assertTrue(Pipeline.staysQuiet(false, 180, 20_000))
        assertFalse("speak at least every 180 s", Pipeline.staysQuiet(false, 180, 180_000))
        assertFalse("a photo that comes a moment early", Pipeline.staysQuiet(false, 180, 178_000))
        assertTrue("0: never", Pipeline.staysQuiet(false, 0, 10_000_000))
        assertFalse("the first one", Pipeline.staysQuiet(false, 180, System.currentTimeMillis()))
    }
}
