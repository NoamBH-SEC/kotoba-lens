package com.kotobalens

import com.kotobalens.ai.Gemini
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The model's answers come wrapped in all sorts of text; the JSON inside must still be found. */
class GeminiJsonTest {
    @Test fun findsJsonInsideCodeFences() {
        val o = Gemini.parseJson("```json\n{\"sentence\":\"壁に絵がかかっています。\",\"reading\":\"かべにえがかかっています。\"}\n```")
        assertEquals("壁に絵がかかっています。", o!!.getString("sentence"))
    }

    @Test fun emptyOrBrokenAnswersGiveNull() {
        assertNull(Gemini.parseJson(""))
        assertNull(Gemini.parseJson("Sorry, I can't help with that."))
        assertNull(Gemini.parseJson("{\"sentence\": \"unfinished"))
    }
}
