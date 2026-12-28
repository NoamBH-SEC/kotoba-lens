package com.kotobalens

import com.kotobalens.privacy.PlaceRules
import com.kotobalens.privacy.PlaceRules.Do
import com.kotobalens.privacy.PrivacyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyGuardTest {
    @Test fun pausesInsideAndResumesOutside() {
        val r = PlaceRules()
        assertEquals(Do.NOTHING, r.at(false, paused = false))
        assertEquals(Do.PAUSE, r.at(true, paused = false)); assertTrue(r.autoPaused)
        assertEquals(Do.NOTHING, r.at(true, paused = true))
        assertEquals(Do.RESUME, r.at(false, paused = true)); assertFalse(r.autoPaused)
    }

    @Test fun yourOwnChoiceWins() {
        val r = PlaceRules()
        r.at(true, false); r.userChanged()                           // resumed by hand, inside
        assertEquals(Do.NOTHING, r.at(true, paused = false))
        assertEquals(Do.NOTHING, r.at(false, paused = false))
        assertEquals(Do.PAUSE, r.at(true, paused = false))           // the next visit counts again
        val mine = PlaceRules()                                      // paused by hand before arriving: never resumed
        mine.userChanged()
        assertEquals(Do.NOTHING, mine.at(true, paused = true)); assertEquals(Do.NOTHING, mine.at(false, paused = true))
    }

    /** Removing the last place used to leave the clip paused. */
    @Test fun removingTheLastPlaceLiftsItsPause() {
        val r = PlaceRules(); r.at(true, false)
        assertEquals(Do.RESUME, r.placesGone(paused = true)); assertFalse(r.autoPaused)
        assertEquals(Do.NOTHING, PlaceRules().placesGone(paused = true))   // a pause of yours stays
    }

    /** The service restarted while paused in a place: it still knows it paused by itself. */
    @Test fun aRestartKeepsIt() = assertEquals(Do.RESUME, PlaceRules(autoPaused = true).at(false, paused = true))

    @Test fun saysWhenItCannotWork() {
        assertTrue("allow Location" in PrivacyGuard.problem(false, true, 0)); assertTrue("Location is off" in PrivacyGuard.problem(true, false, 0))
        assertEquals("", PrivacyGuard.problem(true, true, 0)); assertEquals("", PrivacyGuard.problem(true, true, 2))
        assertTrue("6 minutes" in PrivacyGuard.problem(true, true, 3))
    }
}
