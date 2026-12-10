package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.TaskItem
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

class TasksLogicTest {
    private val today = LocalDate.of(2026, 12, 9)
    private fun t(line: Int, due: String?, time: String? = null, done: Boolean = false, repeat: String? = null) =
        TaskItem("n", "Note", null, line, "task $line", done, due, time, repeat)

    @Test fun writesAndReadsDueText() {
        assertEquals("@2026-12-10 14:30 every week", TasksLogic.writeWhen("2026-12-10", "14:30", "week"))
        val w = TasksLogic.findWhen("- [ ] Water plants @2026-12-10 09:00 every day")!!
        assertEquals(Triple("2026-12-10", "09:00", "day"), Triple(w.date, w.time, w.repeat))
        assertNull(TasksLogic.findWhen("email me@2026-12-10x"))
    }

    @Test fun setWhenReplacesAddsAndRemoves() {
        assertEquals("a @2026-12-11", TasksLogic.setWhen("a @2026-12-10", "2026-12-11"))
        assertEquals("a @2026-12-11 08:00", TasksLogic.setWhen("a", "2026-12-11", "08:00"))
        assertEquals("a b", TasksLogic.setWhen("a @2026-12-10 b", null))
    }

    @Test fun bucketsAreSortedSoonestFirst() {
        val g = TasksLogic.grouped(listOf(t(1, null), t(2, "2026-12-12"), t(3, "2026-12-08"), t(4, "2026-12-09", "15:00"), t(5, "2026-12-09", "08:00"), t(6, "2026-12-01", done = true)), today)
        assertEquals(listOf("Overdue", "Today", "Upcoming", "No date"), g.map { it.first.label })
        assertEquals(listOf(5, 4), g[1].second.map { it.line })
    }

    @Test fun filterMatchesTextOrNoteTitle() {
        assertEquals(1, TasksLogic.grouped(listOf(t(1, null), t(2, null)), today, "task 2").flatMap { it.second }.size)
        assertEquals(2, TasksLogic.grouped(listOf(t(1, null), t(2, null)), today, "note").flatMap { it.second }.size)
    }

    @Test fun labels() {
        assertEquals("3 days late", TasksLogic.dueLabel("2026-12-06", today).text)
        assertEquals(TasksLogic.Tone.Late, TasksLogic.dueLabel("2026-12-06", today).tone)
        assertEquals("Tomorrow, 9:00 AM", TasksLogic.whenLabel("2026-12-10", "09:00", today, Locale.US).text)
        assertEquals("Dec 25", TasksLogic.dueLabel("2026-12-25", today, Locale.US).text)
    }

    @Test fun countsLine() {
        assertEquals("3 open · 1 overdue · 1 reminder today", TasksLogic.counts(listOf(t(1, "2026-12-01"), t(2, "2026-12-09", "10:00"), t(3, null), t(4, null, done = true)), today))
        assertEquals("", TasksLogic.counts(emptyList(), today))
    }

    @Test fun reminderMoment() {
        assertEquals(LocalDateTime.of(2026, 12, 9, 10, 0), TasksLogic.atOf("2026-12-09", "10:00"))
        assertNull(TasksLogic.atOf("2026-12-09", null))
    }
}
