package com.kotobalens

import com.kotobalens.assist.Search
import com.kotobalens.assist.TimeWords
import com.kotobalens.assist.TimeWords.Request.Reminder
import com.kotobalens.assist.TimeWords.Request.Timer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

/** What people say for timers and reminders, and exactly what is set. Null: not clear enough, so the AI or a question decides. */
class TimeWordsTest {
    private val now: LocalDateTime = LocalDateTime.of(2026, 12, 22, 14, 5, 30)   // a Tuesday afternoon
    private fun d(day: Int, h: Int, m: Int = 0, mo: Int = 12, y: Int = 2026) = LocalDateTime.of(y, mo, day, h, m)
    private fun chk(said: String, want: Any?, at: LocalDateTime = now) = assertEquals(said, want, TimeWords.request(said, at))
    private fun eq(got: Any?, want: Any?) = assertEquals(want, got)

    @Test fun understandsTimersAndReminders() {
        chk("Set a timer for 10 minutes", Timer(600,""))
        chk("set a 5 minute timer for pasta", Timer(300,"pasta"))
        chk("Timer 90 seconds", Timer(90,""))
        chk("start a timer for an hour and a half", Timer(5400,""))
        chk("set a timer for one hour and thirty minutes", Timer(5400,""))
        chk("two and a half minutes timer", Timer(150,""))
        chk("twenty five minute timer called laundry", Timer(1500,"laundry"))
        chk("half an hour timer", Timer(1800,""))
        chk("set timers for 5 and 10 minutes", null)
        chk("set a timer for 5 minutes and a timer for 10 minutes", null)
        chk("cancel the 10 minute timer", null)
        chk("how long is left on my timer", null)
        chk("1h30m timer", Timer(5400,""))
        chk("10m timer for eggs", Timer(600,"eggs"))
        chk("pasta timer 8 minutes", Timer(480,"pasta"))
        chk("Remind me at 6 to call Dana", Reminder(d(22,18),"call Dana"))
        chk("remind me to call Dana at 6", Reminder(d(22,18),"call Dana"))
        chk("Remind me at 6 to call Dana", Reminder(d(23,6),"call Dana"), d(22,19))
        chk("remind me at 6pm to call Dana", Reminder(d(23,18),"call Dana"), d(22,19))
        chk("remind me in 20 minutes to check the oven", Reminder(now.plusMinutes(20).withNano(0),"check the oven",clock=false))
        chk("remind me to check the oven in twenty minutes", Reminder(now.plusMinutes(20).withNano(0),"check the oven",clock=false))
        chk("remind me tomorrow at 9 to buy milk", Reminder(d(23,9),"buy milk"))
        chk("remind me tomorrow at 5 to buy milk", Reminder(d(23,17),"buy milk"))
        chk("remind me tomorrow to buy milk", Reminder(d(23,9),"buy milk"))
        chk("remind me tomorrow morning to buy milk", Reminder(d(23,9),"buy milk"))
        chk("remind me tomorrow evening at 7 to buy milk", Reminder(d(23,19),"buy milk"))
        chk("remind me on Friday at 6 to pay rent", Reminder(d(25,18),"pay rent"))
        chk("remind me on Tuesday at 6 pm to pay rent", Reminder(d(22,18),"pay rent"))
        chk("remind me on Tuesday at 9 am to pay rent", Reminder(d(29,9),"pay rent"))
        chk("remind me next Tuesday at 6 pm to pay rent", Reminder(d(29,18),"pay rent"))
        chk("remind me tonight to take my pills", Reminder(d(22,20),"take my pills"))
        chk("remind me tonight at 11 to take my pills", Reminder(d(22,23),"take my pills"))
        chk("remind me at half past 7 to leave", Reminder(d(22,19,30),"leave"))
        chk("remind me at quarter to 8 to leave", Reminder(d(22,19,45),"leave"))
        chk("remind me at 18:30 to leave", Reminder(d(22,18,30),"leave"))
        chk("remind me at 6:30 p.m. to leave", Reminder(d(22,18,30),"leave"))
        chk("remind me at noon to eat", Reminder(d(23,12),"eat"))
        chk("remind me at midnight to sleep", Reminder(d(23,0),"sleep"))
        chk("remind me on 3 January at 10 am to call the bank", Reminder(d(3,10,0,1,2027),"call the bank"))
        chk("remind me on January 3rd to call the bank", Reminder(d(3,9,0,1,2027),"call the bank"))
        chk("remind me in 3 days at 4pm to call the bank", Reminder(d(25,16),"call the bank"))
        chk("remind me every day at 8 am to take vitamins", Reminder(d(23,8),"take vitamins","daily"))
        chk("remind me every weekday at 8 to stretch", Reminder(d(23,8),"stretch","weekdays"))
        chk("every Monday at 7 pm remind me to put the bins out", Reminder(d(28,19),"put the bins out","weekly"))
        chk("remind me every night at 10 to lock the door", Reminder(d(22,22),"lock the door","daily"))
        chk("remind me to call Dana", null)
        chk("remind me at 6 and at 7 to call Dana", null)
        chk("remind me about the meeting at 3 at 2:30", null)
        chk("remind me today at 9 am to run", null)
        chk("what reminders do I have at 6", null)
        chk("what time is it", null)
        chk("Remind me to buy 6 eggs at 5 pm", Reminder(d(22,17),"buy 6 eggs"))
        chk("remind me to take 2 pills in an hour", Reminder(now.plusHours(1).withNano(0),"take 2 pills",clock=false))
        chk("remind me in 1 hour that the parking runs out", Reminder(now.plusHours(1).withNano(0),"the parking runs out",clock=false))
        chk("Set a reminder for 7 pm to feed the cat", Reminder(d(22,19),"feed the cat"))
        chk("remind me at one to eat", Reminder(d(23,13),"eat"))
        chk("remind me at 2 to eat", Reminder(d(23,2),"eat"), d(22,23))
        chk("timer 1h 30m", Timer(5400,""))
        chk("remind me at 3 to call mom", Reminder(d(22,15),"call mom"))
        chk("Hey, can you remind me please to call Mom at 3?", Reminder(d(22,15),"call Mom"))
        chk("remind me on the 5th of January to call", Reminder(d(5,9,0,1,2027),"call"))
        chk("remind me in 2 weeks to renew my passport", Reminder(d(5,9,0,1,2027),"renew my passport"))
        chk("remind me at 25 to call", null)
        chk("timer 0 minutes", null)
        chk("set a timer 100 hours", null)
        chk("remind me at 12 to eat", Reminder(d(23,12),"eat"))
        chk("remind me tomorrow at 12 to eat", Reminder(d(23,12),"eat"))
        chk("remind me at 1230 to eat", null)
        chk("remind me every month on the 1st at 9 am to pay rent", Reminder(d(1,9,0,1,2027),"pay rent","monthly"))
        chk("remind me on the 25th to wrap gifts", Reminder(d(25,9),"wrap gifts"))
        chk("remind me this Friday at noon to eat", Reminder(d(25,12),"eat"))
        chk("in 10 minutes remind me to call Yuki-san", Reminder(now.plusMinutes(10).withNano(0),"call Yuki-san",clock=false))
        chk("remind me to be at the station by 5 pm", Reminder(d(22,17),"be at the station"))
        chk("remind me today at 5 to run", Reminder(d(22,17),"run"))
        chk("remind me at 5 o'clock in the morning to run", Reminder(d(23,5),"run"))
    }

    @Test fun questionsAndChangesAreNotRequests() {
        for (said in listOf("how do I say remind me at 6 to call Dana in Japanese", "what does set a timer for 5 minutes mean",
            "translate remind me at 6 to call mom", "did I set a timer for 10 minutes", "is there a timer for 5 minutes",
            "why did you set a timer for 5 minutes", "did you remind me at 6 to call Dana", "change the timer to 5 minutes",
            "add 5 minutes to the timer", "who said remind me at 6 to eat", "restart the 10 minute timer", "make the 10 minute timer 15 minutes",
            "remind me at 6 the day after Christmas to call Dana", "don't set a timer for 10 minutes")) chk(said, null)
        chk("could you set a timer for 5 minutes", Timer(300, ""))
        chk("can I set a timer for me for 5 minutes", Timer(300, ""))
        chk("will you remind me at 6 to call Dana", Reminder(d(22, 18), "call Dana"))
    }

    @Test fun spokenTimesAndLengths() {
        chk("set a timer for 1 hour 30", Timer(5400, "")); chk("set a timer for an hour twenty", Timer(4800, "")); chk("timer for 2 minutes thirty", Timer(150, ""))
        chk("remind me at twenty past five to leave", Reminder(d(22, 17, 20), "leave")); chk("remind me at ten to six to leave", Reminder(d(22, 17, 50), "leave"))
        chk("remind me at five past six to leave", Reminder(d(22, 18, 5), "leave")); chk("remind me at 5 to one to leave", Reminder(d(23, 12, 55), "leave"))
        chk("remind me at ten past to go", null)
        chk("remind me at 5 to go to the 2nd floor", Reminder(d(22, 17), "go to the 2nd floor"))
        chk("remind me on the 5th at 9 am to call", Reminder(d(5, 9, 0, 1, 2027), "call"))
        chk("set a timer for 10 minutes and remind me tomorrow to buy milk", null)
        eq(TimeWords.nextAfter(d(26, 8), "weekdays", now), d(28, 8))          // a Saturday
    }

    @Test fun eventsLandOnTheDayYouSaid() {
        eq(TimeWords.rightDay("add dentist on Thursday at 3", d(25, 15), d(24, 15)), d(24, 15))       // the AI said a Friday
        eq(TimeWords.rightDay("add dentist on Thursday at 3", d(24, 15), d(24, 15)), d(24, 15))
        eq(TimeWords.rightDay("meeting tomorrow from 3 to 5 pm", d(23, 15), d(23, 17)), d(23, 15))
        eq(TimeWords.rightDay("trip from Friday to Sunday", d(25, 0), null), d(25, 0))
    }

    @Test fun saysTimesClearly() {
        eq(TimeWords.duration(5400),"1 hour 30 minutes")
        eq(TimeWords.duration(60),"1 minute")
        eq(TimeWords.durationAsName(600),"10 minute")
        eq(TimeWords.moment(d(22,18),now),"today at 6 PM")
        eq(TimeWords.moment(d(23,9,30),now),"tomorrow at 9:30 AM")
        eq(TimeWords.moment(d(25,12),now),"on Friday at noon")
        eq(TimeWords.moment(d(3,10,0,1,2027),now),"on Sunday 3 January at 10 AM")
        eq(TimeWords.nextAfter(d(31,9,0,1),"monthly",d(28,10,0,2)),d(31,9,0,3))
        eq(TimeWords.nextAfter(d(25,8),"weekdays",d(25,9)),d(28,8))
        eq(TimeWords.nextAfter(d(1,8),"daily",d(22,8)),d(23,8))
        eq(TimeWords.nextAfter(d(1,8),"weekly",d(22,7)),d(22,8))
    }

    @Test fun searchFindsTheRightThings() {
        val docs=listOf("a red restaurant sign that says Sakura","keys on the table 鍵","a blue car","my key is under the plant","The sign of a shop").mapIndexed{i,s->Search.Doc(i,i.toLong(),s)}
        eq(Search.rank(docs,listOf("restaurant","sign"),5).map{it.index},listOf(0,4))
        eq(Search.rank(docs,listOf("keys","鍵"),5).map{it.index},listOf(1,3))
        eq(Search.rank(docs,listOf("the"),5).size,0)
        eq(Search.spread((0..99).toList(),3),listOf(0,49,99))
        eq(Search.terms("where are my keys"),listOf("keys"))
    }
}
