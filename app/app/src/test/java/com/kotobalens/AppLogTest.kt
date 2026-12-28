package com.kotobalens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogTest {
    @Test fun privatePartsAreLeftOut() {
        val h = AppLog::hide
        val text = listOf("Heard: \"${h("my pin\nis 1234")}\" → remember", "Remembered: ${h("Dana's code")}", "Clip: Health: 80 KB free",
            "Clip: " + AppLog.fromClip("Wi-Fi: couldn't join \"HomeNet\" (reason 15)")).joinToString("\n")
        val out = AppLog.redact(text)
        for (secret in listOf("1234", "Dana", "HomeNet")) assertFalse(out, secret in out)
        assertTrue(out, "→ remember" in out && "80 KB free" in out && "reason 15" in out)
    }

    /** Lines from before private parts were marked. */
    @Test fun oldLinesToo() {
        val out = AppLog.redact("12-24 10:00:00  Heard: \"call mum\" → question\n12-24 10:00:01  Going off: buy milk\n" +
            "12-24 10:00:02  Wi-Fi: asked the clip to use \"HomeNet\" (the phone's Wi-Fi)\n12-24 10:00:03  Alarm set for 9:00")
        for (secret in listOf("mum", "milk", "HomeNet")) assertFalse(out, secret in out)
        assertTrue(out, "→ question" in out && "(the phone's Wi-Fi)" in out && "Alarm set for 9:00" in out)
        assertEquals(4, out.lines().size)
    }
}
