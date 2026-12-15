package com.kotobalens

import com.kotobalens.ota.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun versionsCompareByNumber() {
        assertTrue(Updater.newer("2.0.14", "2.0.9"))
        assertFalse(Updater.newer("2.0.9", "2.0.14"))
        assertFalse(Updater.newer("2.0.83", "2.0.83"))
        assertTrue(Updater.newer("v2.1.0", "2.0.99"))
        assertTrue(Updater.newer("2.0.1", ""))
    }

    @Test fun sha256IsTheStandardOne() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Updater.hex(Updater.sha256(ByteArray(0))))
    }
}
