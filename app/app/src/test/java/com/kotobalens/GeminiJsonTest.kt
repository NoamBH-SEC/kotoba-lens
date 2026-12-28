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

    @Test fun onlyTheSettingGoogleNamesIsCertain() {
        assertEquals(Gemini.OPT_JSON to true, Gemini.optionToDrop(0, "JSON mode is not enabled for this model", false))
        assertEquals(Gemini.OPT_THINK to true, Gemini.optionToDrop(0, "Thinking level is not supported", false))
        assertEquals("a guess", Gemini.OPT_THINK to false, Gemini.optionToDrop(0, "Unable to process input image", false))
        assertEquals("search is only left out of a request that has it", 0 to false,
            Gemini.optionToDrop(Gemini.OPT_THINK or Gemini.OPT_RES or Gemini.OPT_JSON or Gemini.OPT_SYSTEM, "bad", false))
        assertEquals(Gemini.TTS_VOICE to true, Gemini.ttsOptionToDrop(0, "Unknown name \"voice\""))
        assertEquals(Gemini.TTS_STYLE to false, Gemini.ttsOptionToDrop(0, "Text is too long"))
        assertEquals(0 to false, Gemini.ttsOptionToDrop(3, "Text is too long"))
    }

    @Test fun shortAnswersAreGivenUpBeforeTheyHoldUpTheNextQuestion() {
        assertEquals(15_000, Gemini.patienceMs(sound = true, search = false, maxTokens = Gemini.MAX_TOKENS))
        assertEquals(30_000, Gemini.patienceMs(sound = true, search = true, maxTokens = Gemini.MAX_TOKENS))
        assertEquals(60_000, Gemini.patienceMs(sound = false, search = false, maxTokens = Gemini.MAX_TOKENS_LONG))
    }
}
