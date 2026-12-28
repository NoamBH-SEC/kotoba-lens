package com.kotobalens

import com.kotobalens.ui.RangeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class TimeRangeTest {
    private fun at(d: Int, h: Int, m: Int, s: Int = 0) = LocalDateTime.of(2026, 12, d, h, m, s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun wholeDayHasItsLastMinuteAndNothingOfTheNextDay() {
        val r = RangeState("custom").apply { RangeState.wholeDay(at(5, 14, 20)).let { customFrom = it.first; customTo = it.second } }
        fun has(t: Long) = t in r.from until r.to                 // (as everywhere the range is used)
        assertTrue(has(at(5, 0, 0))); assertTrue(has(at(5, 23, 59, 59))); assertFalse(has(at(6, 0, 0))); assertFalse(has(at(4, 23, 59, 59)))
        assertEquals("5 Dec 2026", r.label)
    }

    @Test fun labels() {
        assertEquals("5 Dec 2026 to 7 Dec 2026", RangeState.customLabel(at(5, 0, 0), at(8, 0, 0)))
        assertEquals("5 Dec 2026, 08:00 to 5 Dec 2026, 09:30", RangeState.customLabel(at(5, 8, 0), at(5, 9, 30)))
    }
}
