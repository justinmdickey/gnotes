package com.erisdor.gnotes.reminders

import com.erisdor.gnotes.data.TasksLogic
import com.erisdor.gnotes.model.TaskItem
import java.time.ZoneId

/** One notification to show: the task and the moment (epoch millis) it is due. */
data class Reminder(val key: String, val note: String, val line: Int, val text: String, val title: String, val atMillis: Long)

/** Which tasks get an alarm. Pure, so the rules are tested without Android. */
object ReminderPlanner {
    const val HORIZON_MS = 7L * 24 * 60 * 60 * 1000
    const val MAX = 48                 // Android allows ~500 alarms per app; a week of reminders is far fewer
    const val SNOOZE_MS = 10L * 60 * 1000

    /** Open tasks with a due date and a time that are still ahead of [now] and within a week, soonest first. */
    fun plan(tasks: List<TaskItem>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Reminder> =
        tasks.asSequence().filter { !it.done }.mapNotNull { t ->
            val at = TasksLogic.atOf(t.due, t.time)?.atZone(zone)?.toInstant()?.toEpochMilli() ?: return@mapNotNull null
            if (at <= now || at > now + HORIZON_MS) null else Reminder(t.key, t.note, t.line, t.text, t.title, at)
        }.sortedBy { it.atMillis }.take(MAX).toList()
}
