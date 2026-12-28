package com.kotobalens

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TryingTest {
    @Test fun errorsAreCaughtButBeingStoppedIsNot() {
        assertEquals(3, trying { 3 }.getOrNull())
        assertTrue(trying { error("x") }.isFailure)
        assertThrows(CancellationException::class.java) { trying { throw CancellationException("stop") } }
    }
}
