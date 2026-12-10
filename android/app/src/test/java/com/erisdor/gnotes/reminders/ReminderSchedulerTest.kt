package com.erisdor.gnotes.reminders

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ReminderSchedulerTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val shadow get() = shadowOf(ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
    private fun r(line: Int, at: Long) = Reminder("n:$line", "n", line, "task$line", "T", at)

    @Test fun setsOneAlarmPerReminderAndCancelsStaleOnes() {
        val s = ReminderScheduler(ctx)
        s.sync(listOf(r(1, 5_000), r(2, 6_000)))
        assertEquals(2, shadow.scheduledAlarms.size)
        s.sync(listOf(r(2, 6_000)))                       // task 1 was ticked on the web
        assertEquals(listOf(6_000L), shadow.scheduledAlarms.map { it.triggerAtTime })
    }

    @Test fun syncingTwiceDoesNotDuplicate() {
        val s = ReminderScheduler(ctx)
        s.sync(listOf(r(1, 5_000))); s.sync(listOf(r(1, 5_000)))
        assertEquals(1, shadow.scheduledAlarms.size)
    }

    @Test fun signOutClearsEverything() {
        val s = ReminderScheduler(ctx)
        s.sync(listOf(r(1, 5_000), r(2, 6_000))); s.cancelAll()
        assertEquals(0, shadow.scheduledAlarms.size)
    }
}
