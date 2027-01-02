package com.kotobalens

import com.kotobalens.data.Card
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** What goes when something is deleted, and photos from the clip's card. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LeftoversTest {
    private val store = Store(RuntimeEnvironment.getApplication())
    private val now = System.currentTimeMillis()

    @Test fun webPicturesOfDeletedCardsGoAfterADay() {
        fun picture(name: String, old: Boolean) = File(store.webPics, name).apply { writeText("x"); if (old) setLastModified(now - 2 * 86_400_000L) }
        val c = Card(1, "w", "w", "w", "m", "s", "s", "m", webPic = "web_1.jpg")
        store.addCard(c)
        picture("web_1.jpg", true); picture("web_2.jpg", true); picture("web_3.jpg", false)
        assertEquals(1, store.cleanWebPictures(now))
        assertNotNull("in use", store.webPicFile("web_1.jpg")); assertNull(store.webPicFile("web_2.jpg"))
        assertNotNull("just chosen", store.webPicFile("web_3.jpg"))
        store.deleteCard(1)
        assertNotNull("still there for Undo", store.webPicFile("web_1.jpg"))
        assertEquals(1, store.cleanWebPictures(now)); assertNull(store.webPicFile("web_1.jpg"))
        // A list that can't be read must not count as an empty one
        val cards = File(RuntimeEnvironment.getApplication().filesDir, "cards.jsonl")
        cards.writeText("damaged\n"); picture("web_4.jpg", true)
        assertEquals(0, store.cleanWebPictures(now)); assertNotNull(store.webPicFile("web_4.jpg"))
        cards.delete(); File(store.webPics, "web_4.jpg").delete(); File(store.webPics, "web_3.jpg").delete()
    }

    @Test fun aSummaryGoesWithTheLinesItWasMadeFrom() {
        val t = now - 10 * 86_400_000L
        val other = t - 5 * 86_400_000L
        for (at in listOf(t, other)) { store.add(Entry(at, "narrate", "a", "", "a")); store.saveSummary(store.dayOf(at), "about a") }
        store.deleteEntries(t - 1, t + 1, setOf("voice"))
        assertEquals("nothing was deleted", "about a", store.summary(store.dayOf(t)))
        store.deleteEntries(t - 1, t + 1, setOf("narrate"))
        assertEquals("", store.summary(store.dayOf(t)))
        assertEquals("another day", "about a", store.summary(store.dayOf(other)))
        store.deleteEntries(0, Long.MAX_VALUE, setOf("narrate"))
    }

    /** The photo is saved before its sentence exists, which then takes its place. */
    @Test fun theSentenceOfAnAwayPhotoTakesTheLinesPlace() {
        val t = (now / 1000 - 3600) * 1000
        val plain = Entry(t, "away", "", "", "", photo = store.savePhoto(byteArrayOf(1), t))
        store.add(plain); store.add(Entry(t + 1, "voice", "", "", "x"))
        val e = plain.copy(ja = "猫です。")
        assertTrue(store.fillInAway(e))
        assertEquals(listOf("猫です。", ""), store.entries(store.dayOf(t)).filter { it.time in t..t + 1 }.map { it.ja })
        assertFalse("only once", store.fillInAway(e))
        store.deleteEntries(t, t + 2, setOf("away", "voice"))
        assertFalse("deleted meanwhile: it doesn't come back", store.fillInAway(e))
        assertTrue(store.entries(store.dayOf(t)).none { it.time == t })
    }
}
