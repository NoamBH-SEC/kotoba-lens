package com.kotobalens

import com.kotobalens.ota.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdaterTest {
    @Test fun versionsCompareByNumber() {
        assertTrue(Updater.newer("2.0.14", "2.0.9"))
        assertFalse(Updater.newer("2.0.9", "2.0.14"))
        assertFalse(Updater.newer("2.0.83", "2.0.83"))
        assertTrue(Updater.newer("v2.1.0", "2.0.99"))
        assertTrue(Updater.newer("2.0.1", ""))
    }

    @Test fun aTestLabelIsNotPartOfTheNumber() {
        assertFalse("2.0.5-test2 isn't 2.0.52", Updater.newer("2.0.5-test2", "2.0.6"))
        assertTrue(Updater.newer("2.0.6", "2.0.5-test2"))
        assertTrue("the release after its test build", Updater.newer("2.0.5", "2.0.5-test2"))
        assertFalse(Updater.newer("2.0.5-test2", "2.0.5"))
        assertFalse(Updater.newer("2.0.5-a", "2.0.5-b"))
        assertTrue(Updater.sameBuild("v2.0.5-probe", "2.0.5"))
        assertFalse(Updater.sameBuild("2.0.5-test2", "2.0.52"))
    }

    /** A test release's firmware says only its number: that isn't the clip having gone back. */
    @Test fun aTestReleaseDoesNotLookLikeGoingBack() {
        AppState.trialStarts("2.0.5-probe")
        AppState.trialRuns("2.0.5")
        assertFalse(AppState.clipWentBack.value)
        AppState.trialRuns("2.0.4")
        assertTrue(AppState.clipWentBack.value)
        assertEquals("", AppState.clipTrial.value)
        AppState.clipWentBack.value = false
    }

    @Test fun theBiggestFirmwareIsTheClipsSlot() {
        val f = listOf("../../firmware/KotobaLens/partitions.csv", "../firmware/KotobaLens/partitions.csv").map(::File).first { it.exists() }
        val slots = f.readLines().filter { it.startsWith("app") }.map { Integer.decode(it.split(',')[4].trim()) }
        assertEquals(listOf(Updater.MAX_FIRMWARE, Updater.MAX_FIRMWARE), slots)
    }

    @Test fun sha256IsTheStandardOne() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Updater.hex(Updater.sha256(ByteArray(0))))
    }
}
