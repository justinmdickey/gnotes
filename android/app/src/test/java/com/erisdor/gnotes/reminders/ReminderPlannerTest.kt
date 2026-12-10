package com.erisdor.gnotes.reminders

import com.erisdor.gnotes.model.TaskItem
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ReminderPlannerTest {
    private val zone = ZoneId.of("UTC")
    private fun ms(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val now = ms("2026-12-09T12:00:00")
    private fun t(line: Int, due: String?, time: String?, done: Boolean = false) = TaskItem("n", "T", null, line, "task$line", done, due, time)

    @Test fun onlyOpenTimedFutureTasksWithinAWeek() {
        val r = ReminderPlanner.plan(listOf(
            t(1, "2026-12-09", "13:00"), t(2, "2026-12-09", "11:00"), t(3, "2026-12-10", null), t(4, "2026-12-09", "14:00", done = true),
            t(5, "2026-12-30", "09:00"), t(6, "2026-12-09", "12:30"), t(7, null, "09:00"),
        ), now, zone)
        assertEquals(listOf(6, 1), r.map { it.line })
    }

    @Test fun carriesWhatTheNotificationNeeds() {
        val r = ReminderPlanner.plan(listOf(t(1, "2026-12-10", "09:00")), now, zone).single()
        assertEquals("n:1", r.key); assertEquals("task1", r.text); assertEquals(ms("2026-12-10T09:00:00"), r.atMillis)
    }

    @Test fun neverPlansMoreThanTheCap() {
        val many = (1..200).map { t(it, "2026-12-10", "09:%02d".format(it % 60)) }
        assertEquals(ReminderPlanner.MAX, ReminderPlanner.plan(many, now, zone).size)
    }
}
