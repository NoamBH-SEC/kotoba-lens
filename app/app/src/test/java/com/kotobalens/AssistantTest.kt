package com.kotobalens

import com.kotobalens.ai.Gemini
import com.kotobalens.ai.Prompts
import com.kotobalens.data.Entry
import com.kotobalens.data.Memory
import com.kotobalens.data.uniqueKeys
import com.kotobalens.privacy.PrivacyGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** What the assistant is told, what counts as an AI call, and when automatic speech stays quiet. */
class AssistantTest {
    private fun entry(time: Long, kind: String = "voice", heard: String = "", en: String = "", ja: String = "") =
        Entry(time, kind, ja, "", en, heard = heard)

    @After fun reset() { AppState.talkClear() }

    @Test fun theAiIsToldTheDateAndTime() {
        val t = ZonedDateTime.of(2026, 12, 22, 9, 5, 0, 0, ZoneId.of("Asia/Tokyo"))
        assertEquals("It is now Tuesday 22 December 2026, 09:05 (Asia/Tokyo).", Prompts.nowText(t))
    }

    @Test fun memoriesCarryTheDayTheyWereSaved() {
        val noon = ZonedDateTime.of(2026, 12, 12, 12, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals("Dana's birthday is tomorrow (saved 12 Dec 2026)", Prompts.memoryLine(Memory(noon, "Dana's birthday is tomorrow")))
        assertEquals("no date", Prompts.memoryLine(Memory(0, "no date")))
    }

    @Test fun followUpsSeeRecentQuestionsOnly() {
        val now = 10_000_000L
        val talk = Prompts.recentTalk(listOf(
            entry(now - 700_000, heard = "too old", en = "gone"),
            entry(now - 60_000, heard = "What is this?", en = "A kettle."),
            entry(now - 30_000, kind = "narrate", en = "You are making tea.", ja = "お茶をいれています。"),
            entry(now - 20_000, heard = "How do I say it?", en = "Like this.", ja = "やかん"),
        ), now)
        assertFalse(talk.contains("too old"))
        assertFalse(talk.contains("making tea"))
        assertTrue(talk.contains("They: What is this?\nYou: A kettle.\nThey: How do I say it?\nYou: Like this. / やかん"))
        assertEquals("", Prompts.recentTalk(emptyList(), now))
    }

    @Test fun onlyAnsweredRequestsUseTheAllowance() {
        assertTrue(Gemini.countsAsCall(200))
        assertTrue(Gemini.countsAsCall(503))
        assertFalse(Gemini.countsAsCall(429))     // turned away
        assertFalse(Gemini.countsAsCall(-1))      // no connection
        assertTrue("sent, but no answer in time", Gemini.countsAsCall(-2, sent = true))
        assertFalse("never reached Google", Gemini.countsAsCall(-2))
    }

    @Test fun aCutOffAnswerIsNoticed() {
        assertTrue(Gemini.cutOff("""{"candidates":[{"finishReason":"MAX_TOKENS","content":{}}]}"""))
        assertFalse(Gemini.cutOff("""{"candidates":[{"finishReason":"STOP","content":{}}]}"""))
        assertFalse(Gemini.cutOff("not json"))
    }

    @Test fun listKeysAreAllDifferent() {
        val keys = uniqueKeys(listOf(entry(5), entry(5), entry(6), entry(5)))
        assertEquals(listOf("5", "5#2", "6", "5#3"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun automaticSpeechWaitsWhileYouTalkButNotForEver() {
        assertFalse(AppState.talking())
        for (step in listOf("wake", "recording", "understanding")) {
            AppState.talkStepTo(step)
            assertTrue(step, AppState.talking())
        }
        assertFalse(AppState.talking(System.currentTimeMillis() + 61_000))
        AppState.talkStepTo("Couldn't reach the clip. Try again.")
        assertFalse(AppState.talking())
    }

    @Test fun anOldLocationIsNotWhereYouAreNow() {
        val min = 60_000_000_000L
        assertTrue(PrivacyGuard.freshEnough(100 * min, 104 * min))
        assertFalse(PrivacyGuard.freshEnough(100 * min, 106 * min))
        assertFalse(PrivacyGuard.freshEnough(100 * min, 99 * min))
    }

    @Test fun neverClaimsToHaveDoneSomething() {
        for (t in listOf("I've set a timer for 10 minutes.", "I\u2019ll remind you at 6.", "I have added it to your calendar.", "I just cancelled it.")) assertTrue(t, com.kotobalens.features.Assistant.claims(t))
        for (t in listOf("That's a kettle.", "You can set a timer by saying so.", "I think it's 5 euros.", "The shop has added a sign.")) assertFalse(t, com.kotobalens.features.Assistant.claims(t))
    }

    @Test fun aQuestionToTheAiLeavesOutTheCalendar() {
        val e = com.kotobalens.assist.Spoken.Event("Dentist", java.time.LocalDateTime.of(2026, 12, 24, 15, 0), java.time.LocalDateTime.of(2026, 12, 24, 16, 0))
        val p = com.kotobalens.features.Assistant.Pending.AddEvent("Add Dentist? You already have Gym then.", e, "Add Dentist?")
        assertEquals("Add Dentist?", p.forAi)
    }
}
