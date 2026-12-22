package com.kotobalens

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import com.kotobalens.ai.Gemini
import com.kotobalens.assist.AlertReceiver
import com.kotobalens.assist.AlertService
import com.kotobalens.assist.Alerts
import com.kotobalens.assist.Reminders
import com.kotobalens.assist.Spoken
import com.kotobalens.assist.TimeWords
import com.kotobalens.audio.Speech
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import com.kotobalens.features.Assistant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime

/** The Android side of timers, reminders and confirmations: the real alarm, service and notifications, on a simulated phone. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlertsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val alarms get() = shadowOf(ctx.getSystemService(AlarmManager::class.java))
    private val notes get() = shadowOf(ctx.getSystemService(NotificationManager::class.java))
    private fun note(id: Int) = notes.getNotification(id)
    private fun texts() = notes.allNotifications.map { it.extras.getCharSequence("android.text")?.toString() ?: "" }

    @Before fun start() { org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true); clean() }
    @After fun clean() {
        Reminders.remove(ctx, Reminders.list.value.map { it.id }.toSet())
        Alerts.ringing.value = emptyList(); Alerts.keepRinging(ctx, emptyList())
        AppState.pending.value = null; AppState.talkClear()
        ctx.getSystemService(NotificationManager::class.java).cancelAll()
    }

    private fun timer(secs: Long, label: String = "") = Reminders.add(ctx, listOf(TimeWords.Request.Timer(secs, label))).saved.single()

    @Test fun oneExactAlarmForWhicheverIsNext() {
        timer(600); val b = timer(300, "pasta")
        val a = alarms.scheduledAlarms.single()
        assertEquals(b.due, a.triggerAtMs)
        assertNotNull("an alarm clock alarm, so it's exact while the phone sleeps", a.alarmClockInfo)
        Reminders.remove(ctx, setOf(b.id))
        assertTrue(alarms.scheduledAlarms.single().triggerAtMs > b.due)
        Reminders.remove(ctx, Reminders.list.value.map { it.id }.toSet())
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun addedTogetherTheyAreAllKept() {
        val made = Reminders.add(ctx, (1L..5L).map { TimeWords.Request.Timer(it * 60, "t$it") }).saved
        assertEquals(5, made.map { it.id }.toSet().size)
        assertEquals(5, Reminders.list.value.size)
    }

    private fun goOff() {
        val r = Reminders.list.value.first { it.active }
        Reminders.restore(ctx, listOf(r.copy(due = System.currentTimeMillis() - 100)))
        AlertReceiver().onReceive(ctx, Intent(AlertReceiver.DUE))
        val i = shadowOf(ctx).nextStartedService
        assertEquals(AlertService::class.java.name, i.component?.className)
        service = Robolectric.buildService(AlertService::class.java, i).create().startCommand(0, 1)
    }
    private lateinit var service: org.robolectric.android.controller.ServiceController<AlertService>

    @Test fun goesOffAndIsAnswered() {
        timer(300, "pasta"); goOff()
        assertEquals("pasta", Alerts.ringing.value.single().text)
        val n = shadowOf(service.get()).lastForegroundNotification
        assertEquals("5 minute pasta timer done", n.extras.getCharSequence("android.title").toString())
        assertEquals(listOf("Done", "In 10 minutes"), n.actions.map { it.title.toString() })
        assertEquals("Done.", AlertService.finish(ctx, snooze = false))
        assertTrue(Alerts.ringing.value.isEmpty())
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertEquals("", AlertService.finish(ctx, snooze = false))              // nothing left to answer
        service.destroy()
    }

    @Test fun snoozedComesAgainInTenMinutes() {
        timer(300); goOff()
        assertEquals("OK, again in 10 minutes.", AlertService.finish(ctx, snooze = true))
        val left = alarms.scheduledAlarms.single().triggerAtMs - System.currentTimeMillis()
        assertTrue("$left", left in 590_000..600_500)
        service.destroy()
    }

    @Test fun ifAndroidEndsTheAppWhileRingingItIsShownAsMissed() {
        timer(300, "pasta"); goOff()
        service.destroy()
        Alerts.ringing.value = emptyList()                    // a new process knows nothing
        Alerts.recover(ctx)
        assertTrue(texts().toString(), "You may have missed this" in texts())
        ctx.getSystemService(NotificationManager::class.java).cancelAll()
        Alerts.recover(ctx)
        assertTrue("only once", texts().isEmpty())
    }

    @Test fun missedWhileThePhoneWasOff() {
        val r = timer(300, "pasta")
        Reminders.restore(ctx, listOf(r.copy(due = System.currentTimeMillis() - 3_600_000)))
        AlertReceiver().onReceive(ctx, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(texts().toString(), "Missed while the phone was off" in texts())
        assertFalse(Reminders.list.value.single().active)
    }

    /** Off the main thread, which goes on running meanwhile, as in the app. */
    private fun inBackground(block: suspend () -> Unit) {
        val job = CoroutineScope(Dispatchers.Default).async { block() }
        val end = System.currentTimeMillis() + 60_000
        while (!job.isCompleted) {
            assertTrue("took too long", System.currentTimeMillis() < end)
            shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(10)
        }
        job.getCompletionExceptionOrNull()?.let { throw it }
    }

    private fun assistant() = Assistant(ctx, Store(ctx), Gemini(ctx), Speech(ctx, Gemini(ctx)) { null }, { }, { null }, { it }, { false }, { _, _ -> false })

    /** The simulated phone has no voice: exactly the case where the confirmation has to be shown instead. */
    @Test fun aTypedTimerIsSetAndConfirmedWithoutInternetOrVoice() = inBackground {
        val said = assistant().turn(null, null, "Set a timer for 5 minutes for pasta", japanese = false)
        assertTrue(said, said.startsWith("5 minute pasta timer set. It ends at"))
        assertEquals(300L, Reminders.list.value.single().seconds)
        assertTrue(texts().toString(), texts().any { it.startsWith("5 minute pasta timer set.") })
        assertEquals(said, AppState.talk.value.last().answer)
    }

    @Test fun whenTheAiCannotBeAskedItSaysNothingWasAdded() = inBackground {
        val said = assistant().turn(null, null, "Put lunch with Dana on Friday in my calendar", japanese = false)
        assertTrue(said, "Nothing was added" in said)
        assertTrue(texts().toString(), texts().any { "Nothing was added" in it })
    }

    @Test fun anEventIsOnlyAnsweredOnceAndAFailureIsSaid() = inBackground {
        val a = assistant()
        val t = LocalDateTime.now().plusDays(1)
        AppState.pending.value = Assistant.Pending.AddEvent("Add Dentist?", Spoken.Event("Dentist", t, t.plusHours(1)))
        val first = a.answerEvent(true)                       // (no calendar on this phone)
        assertTrue(first, first.startsWith("It wasn't added"))
        assertNull(AppState.pending.value)
        assertEquals("There's nothing waiting to be added.", a.answerEvent(true))
    }

    @Test fun calendarAnswersNeverReachTheAi() {
        val store = Store(ctx)
        store.add(Entry(System.currentTimeMillis(), Entry.CALENDAR, "", "", "Next: Secret meeting, today at 3 PM.", heard = "What's next?"))
        assertTrue(store.recent(5).any { "Secret" in it.en })
        val sent = store.recentForAi(5)
        assertTrue(sent.none { "Secret" in it.en || it.kind == Entry.CALENDAR })
        assertTrue(sent.any { it.heard == "What's next?" })
    }
}
