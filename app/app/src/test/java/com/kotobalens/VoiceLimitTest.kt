package com.kotobalens

import com.kotobalens.ai.Gemini
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Settings -> Advanced -> Most AI calls a day also covers Gemini's voice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceLimitTest {
    @Test fun noVoiceRequestOnceTheDailyLimitIsReached() {
        val ctx = RuntimeEnvironment.getApplication()
        val s = Settings.get(ctx)
        s.apiKey = "test"; s.useGeminiVoice = true
        val before = s.dailyLimit
        val said = AppState.log.value.size
        try {
            s.dailyLimit = 0
            assertNull(runBlocking { Gemini(ctx).tts("\u3053\u3093\u306b\u3061\u306f") })
            assertEquals("no request was made", said, AppState.log.value.size)
        } finally { s.dailyLimit = before; s.apiKey = "" }
    }
}
