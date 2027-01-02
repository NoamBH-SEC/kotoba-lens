package com.kotobalens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryWatchTest {
    private val w = BatteryWatch()
    private var now = 0L
    /** One reading a minute, as the clip sends them. */
    private fun say(percent: Int, mv: Int = 3600): Int? { now += 60_000; return w.reading(percent, mv, now) }

    @Test fun warnsOnceWhenLowAndOnceWhenAlmostEmpty() {
        assertNull(say(40)); assertNull(say(16))
        assertNull("only for a moment so far", say(15))
        assertEquals(14, say(14)); assertTrue(w.low)
        repeat(5) { assertNull(say(12)) }
        assertNull(say(5)); assertEquals(4, say(4))
        repeat(5) { assertNull(say(2)) }
        assertNull("a little up and down isn't charging", say(20)); assertNull(say(14)); assertNull(say(14))
    }

    @Test fun aDipWhileItRecordsIsNotLow() {
        repeat(5) { assertNull(say(14)); assertNull(say(22)) }
        assertFalse(w.low)
    }

    @Test fun severalReadingsInTheSameSecondAreOne() {
        assertNull(w.reading(10, 3600, 1000)); assertNull(w.reading(10, 3600, 1200)); assertNull(w.reading(10, 3600, 2000))
        assertEquals(10, w.reading(10, 3600, 61_000))
    }

    @Test fun startsOverAfterCharging() {
        say(10); assertEquals(10, say(10))
        assertNull(say(95)); assertFalse(w.low)
        assertNull(say(15)); assertEquals(15, say(15))
    }

    /** "Battery wires" switched on without the wires: the clip measures nothing, which isn't an empty battery. */
    @Test fun noWiresIsNotEmpty() { repeat(5) { assertNull(say(0, 40)) }; repeat(5) { assertNull(say(-1, 0)) } }
}
