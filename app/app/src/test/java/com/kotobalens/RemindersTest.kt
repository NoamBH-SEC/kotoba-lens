package com.kotobalens

import com.kotobalens.assist.Reminder
import com.kotobalens.assist.ReminderList
import com.kotobalens.assist.Spoken
import com.kotobalens.assist.TimeWords
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The list of timers and reminders (what fires when, what "cancel ..." means) and the sentences that confirm each change. */
class RemindersTest {
    private val z = ZoneId.of("Asia/Jerusalem")
    private val now = LocalDateTime.of(2026, 12, 22, 14, 5, 30)
    private val ms = ReminderList.millis(now, z)
    private fun eq(got: Any?, want: Any?) = assertEquals(want, got)
    private fun mk(s: String, id: Long) = ReminderList.make(TimeWords.request(s, now)!!, id, ms, z)
    private val t=mk("10 minute timer",1)
    private val p=mk("set a timer for 8 minutes for pasta",2)
    private val r=mk("remind me at 6 to call Dana",3)
    private val dly=mk("remind me every day at 8 am to take vitamins",4)

    @Test fun setsFiresAndCancels() {
        eq(Spoken.added(t,now,z),"10 minute timer set. It ends at 2:15 PM.")
        eq(Spoken.added(p,now,z),"8 minute pasta timer set. It ends at 2:13 PM.")
        eq(Spoken.added(r,now,z),"Reminder set for today at 6 PM: call Dana.")
        eq(Spoken.added(dly,now,z),"Reminder set for every day at 8 AM: take vitamins. The first is tomorrow.")
        val l=listOf(t,p,r,dly)
        eq(ReminderList.next(l),p)
        val f=ReminderList.fire(l,p.due,z)
        eq(f.fired,listOf(p))
        eq(f.list.first{it.id==2L}.active,false)
        val f2=ReminderList.fire(l,dly.due+100,z)
        eq(f2.fired.map{it.id}.toSet(),setOf(1L,2L,3L,4L))
        eq(ReminderList.local(f2.list.first{it.id==4L}.due,z),LocalDateTime.of(2026,12,24,8,0))
        eq(ReminderList.fire(l,ms,z).fired.size,0)
        // early by a few ms: a repeating one must not fire twice
        val f3=ReminderList.fire(listOf(dly),dly.due-300,z)
        eq(f3.fired.size,1)
        eq(ReminderList.local(f3.list[0].due,z),LocalDateTime.of(2026,12,24,8,0))
        // days late (phone off): next is in the future
        eq(ReminderList.local(ReminderList.fire(listOf(dly),dly.due+3*86_400_000L+5000,z).list[0].due,z),LocalDateTime.of(2026,12,27,8,0))
        val ny=ZoneId.of("America/New_York")
        val rz=ReminderList.rezone(l,ms,ny)
        eq(ReminderList.local(rz[2].due,ny),LocalDateTime.of(2026,12,22,18,0))
        eq(rz[0].due,t.due)
        eq(ReminderList.local(rz[3].due,ny),LocalDateTime.of(2026,12,23,8,0))
        fun m(s:String,tg:String="")=ReminderList.matching(l,s,tg,ms,z).map{it.id}
        eq(m("cancel the pasta timer"),listOf(2L))
        eq(m("cancel the 10 minute timer"),listOf(1L))
        eq(m("cancel my timer"),listOf(2L,1L))
        eq(m("cancel all timers"),listOf(2L,1L))
        eq(m("cancel my every day vitamins reminder"),listOf(4L))
        eq(ReminderList.everyOne("cancel my every day pills reminder"), false); eq(ReminderList.everyOne("cancel every reminder"), true)
        eq(m("cancel my 6 o'clock reminder"),listOf(3L))
        eq(m("cancel the reminder to call Dana"),listOf(3L))
        eq(m("delete the vitamins reminder"),listOf(4L))
        eq(m("cancel the dentist reminder"),emptyList<Long>())
        eq(m("cancel everything"),listOf(2L,1L,3L,4L))
        eq(m("don't remind me to call Dana"),listOf(3L))
        eq(m("cancel the 7 o'clock reminder").size,0)
    }

    @Test fun changesTheTime() {
        val more = ReminderList.shifted(t, 300, ms, z)!!
        eq(more.seconds, 900L); eq(more.due, t.due + 300_000); eq(more.id, t.id)
        eq(Spoken.added(more, now, z), "15 minute timer set. It ends at 2:20 PM.")
        eq(ReminderList.shifted(t, -900, ms, z), null)                    // it would already be over
        eq(ReminderList.shifted(r, 3600, ms, z)!!.at, "2026-12-22T19:00")
        eq(ReminderList.shifted(dly, 3600, ms, z), null)                  // a repeating one gets a new time instead
    }

    @Test fun savesAndReadsBack() = eq(ReminderList.read(ReminderList.write(listOf(t, p, r, dly))), listOf(t, p, r, dly))

    @Test fun saysWhatHappened() {
        eq(Spoken.list(listOf(t, p, r, dly), ms, z), "You have 2 timers: the 8 minute pasta timer, 8 minutes left; the 10 minute timer, 10 minutes left. " +
            "2 reminders: call Dana, today at 6 PM; take vitamins, every day at 8 AM.")
        eq(Spoken.cancelled(listOf(r), ms, z), "Cancelled the reminder: call Dana, today at 6 PM.")
        eq(Spoken.due(r, r.due, z), "Reminder: call Dana.")
        eq(Spoken.due(p, p.due + 600_000, z), "Your 8 minute pasta timer is done. It was for today at 2:13 PM.")
        val e = Spoken.Event("Dentist", LocalDateTime.of(2026, 12, 24, 15, 0), LocalDateTime.of(2026, 12, 24, 16, 0), place = "12 Main Street")
        val g = e.copy(title = "Gym", place = "")
        eq(Spoken.askToAdd(e, listOf(g), now), "Add Dentist, on Thursday at 3 PM, at 12 Main Street, for 1 hour? You already have Gym then. Say yes or no.")
        eq(Spoken.eventAdded(e, now), "Added to your calendar: Dentist, on Thursday at 3 PM, at 12 Main Street, for 1 hour.")
        val day = LocalDate.of(2026, 12, 24).atStartOfDay()
        eq(Spoken.agenda(listOf(e, g), day, day.plusDays(1), now), "On Thursday you have 2 things: 3 PM, Dentist, at 12 Main Street; 3 PM, Gym.")
        eq(Spoken.agenda(emptyList(), day, day.plusDays(1), now), "On Thursday: nothing in your calendar.")
        eq(Spoken.eventAdded(Spoken.Event("Holiday", day, day.plusDays(1), true), now), "Added to your calendar: Holiday, on Thursday, all day.")
        eq(Spoken.placeSaved("your keys", "on the kitchen shelf", true), "Saved. Your keys: on the kitchen shelf. I kept a photo too.")
        eq(Spoken.placeFound("keys", "on the kitchen shelf", now.minusHours(2), now), "Keys: on the kitchen shelf. You told me today at 12:05 PM.")
    }
}
