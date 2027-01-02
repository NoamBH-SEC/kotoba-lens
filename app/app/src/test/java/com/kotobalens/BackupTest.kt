package com.kotobalens

import com.kotobalens.assist.Reminder
import com.kotobalens.assist.ReminderList
import com.kotobalens.assist.Reminders
import com.kotobalens.data.Backup
import com.kotobalens.data.Card
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A backup restored on a new phone, on the same phone, and when the file is wrong. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
    private val yours = listOf("history", "photos", "things", "webpics", "summaries", "journal")
    private lateinit var store: Store

    /** Everything of yours gone, as on a new phone. */
    private fun newPhone() {
        for (d in yours) File(ctx.filesDir, d).deleteRecursively()
        for (f in listOf("cards.jsonl", "memories.jsonl", "things.jsonl")) File(ctx.filesDir, f).delete()
        Reminders.load(ctx)
        Reminders.remove(ctx, Reminders.list.value.map { it.id }.toSet())
        store = Store(ctx)
    }
    private fun card(id: Long, word: String) = Card(id, word, word, "", "m", "s", "s", "m", photo = "${now - 5000}.jpg", webPic = "web_$id.jpg")
    private fun backup() = ByteArrayOutputStream().also { Backup.write(ctx, store, it) }.toByteArray()
    private fun restore(b: ByteArray, settings: Boolean = false) = Backup.read(ctx, store, ByteArrayInputStream(b), settings)
    private fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> for ((n, t) in files) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } } }.toByteArray()
    private val info = "backup.json" to """{"app":"kotoba-lens","format":1}"""

    private val day get() = store.dayOf(now - 5000)

    @Before fun fill() {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        newPhone()
        store.add(Entry(now - 5000, "narrate", "猫です。", "ねこです。", "It's a cat.", photo = store.savePhoto(jpeg, now - 5000)))
        store.addCard(card(7, "猫")); File(store.webPics, "web_7.jpg").writeBytes(jpeg)
        store.addMemory("Dana's birthday is on 14 March")
        store.addThing("keys", "on the shelf", "", jpeg)
        store.saveSummary(day, "A day with a cat."); store.saveJournal(day, JSONObject().put("ja", "猫"))
        Reminders.restore(ctx, listOf(Reminder(1, false, "call Dana", now + 3_600_000), Reminder(2, false, "over", now - 1000, done = now - 1000)))
        Settings.get(ctx).theme = "light"
    }

    @Test fun everythingComesBackOnANewPhone() {
        val b = backup()
        val thing = store.things().single()
        newPhone()
        Settings.get(ctx).theme = "dark"
        assertEquals(0, store.cards().size + store.memories().size + store.days().size)
        val r = restore(b, settings = true)
        assertEquals("", r.problem)
        assertEquals("猫です。", store.entries(day).single().ja)
        assertArrayEquals(jpeg, store.photoFile("${now - 5000}.jpg")!!.readBytes())
        assertEquals(card(7, "猫"), store.cards().single()); assertNotNull(store.webPicFile("web_7.jpg"))
        assertEquals("Dana's birthday is on 14 March", store.memories().single().text)
        assertEquals(thing, store.things().single()); assertNotNull(store.photoFile(thing.photo))
        assertEquals("A day with a cat.", store.summary(day)); assertEquals("猫", store.journal(day)!!.getString("ja"))
        assertEquals(listOf("call Dana"), Reminders.list.value.map { it.text })
        assertEquals("light", Settings.get(ctx).theme)
        assertEquals(1, r.history); assertEquals(2, r.photos); assertEquals(1, r.reminders)
    }

    /** Restored twice, or on a phone that is in use: nothing doubled, nothing replaced. */
    @Test fun whatIsHereStays() {
        val b = backup()
        store.saveSummary(day, "Mine, newer."); store.saveJournal(day, JSONObject().put("ja", "newer"))
        store.add(Entry(now, "voice", "", "", "Later.")); store.addCard(card(9, "犬"))
        Settings.get(ctx).theme = "dark"
        val r = restore(b)
        assertEquals("Everything in this backup is on the phone already.", r.text())
        assertEquals(listOf("It's a cat.", "Later."), store.entriesIn(0, Long.MAX_VALUE, setOf("narrate", "voice")).map { it.en })
        assertEquals(listOf("猫", "犬"), store.cards().map { it.word })
        assertEquals(1, store.memories().size); assertEquals(1, store.things().size)
        assertEquals("Mine, newer.", store.summary(day)); assertEquals("newer", store.journal(day)!!.getString("ja"))
        assertEquals("settings only when asked for", "dark", Settings.get(ctx).theme)
        assertEquals(1, Reminders.list.value.count { it.active })
    }

    @Test fun aReminderThatIsOverIsNotSaidNow() {
        newPhone()
        val daily = java.time.LocalDateTime.now().minusDays(3).withNano(0)
        val zone = java.time.ZoneId.systemDefault()
        val list = listOf(Reminder(11, false, "over", now - 86_400_000),
            Reminder(12, false, "vitamins", ReminderList.millis(daily, zone), daily.toString(), "daily"))
        val r = restore(zip(info, "reminders.json" to ReminderList.write(list), "end" to ""))
        assertEquals("", r.problem)
        val got = Reminders.list.value.single()
        assertEquals("vitamins", got.text); assertTrue(got.due > now && got.due < now + 25 * 3_600_000L)
    }

    @Test fun anotherFileIsRefused() {
        for (b in listOf("not a zip".toByteArray(), ByteArray(0), zip("history.jsonl" to "{}"), zip("backup.json" to "{}"), zip("backup.json" to "garbage"),
            zip("backup.json" to """{"app":"kotoba-lens","format":99}"""))) {
            try { restore(b); fail("accepted") } catch (e: Backup.NotABackup) { assertTrue(e.message!!.isNotEmpty()) }
        }
        assertEquals(1, store.cards().size)
    }

    /** A download that stopped halfway: said, and what was there is kept. */
    @Test fun aFileThatIsCutShort() {
        val b = backup()
        newPhone()
        val r = restore(b.copyOf(b.size / 2))
        assertTrue(r.problem, r.problem.startsWith("The file is damaged or not complete"))
        newPhone()
        assertTrue("no end", restore(zip(info, "memories.jsonl" to """{"time":1,"text":"x"}""")).text().contains("Restored 1 memory."))
        assertEquals("x", store.memories().single().text)
    }

    /** Names that point somewhere else, and files that aren't pictures, are left out. */
    @Test fun aFileThatMeansHarm() {
        newPhone()
        val line = Entry(5, "away", "", "", "", photo = "../cards.jsonl").toJson().toString()
        val r = restore(zip(info, "history/1970-01-01.jsonl" to line, "photos/x/evil.jpg" to "x", "photos/12.jpg" to "not a picture",
            "shared_prefs/settings.xml" to "x", "things.jsonl" to """{"time":1,"item":"a","photo":"../../databases/x"}""", "end" to ""))
        assertEquals("", r.problem)
        assertEquals("", store.entries("1970-01-01").single().photo); assertEquals("", store.things().single().photo)
        assertNull(store.photoFile("12.jpg")); assertFalse(File(ctx.filesDir, "shared_prefs").exists()); assertEquals(0, r.photos)
    }

    @Test fun theEndIsTheLastThing() {
        var last = ""
        ZipInputStream(ByteArrayInputStream(backup())).use { z -> while (true) last = (z.nextEntry ?: break).name }
        assertEquals("end", last)
    }
}
