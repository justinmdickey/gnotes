package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.NoteSummary
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class NoteGroupsTest {
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 9)
    private fun at(date: String, hour: Int = 12) = LocalDate.parse(date).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    private fun note(id: String, ms: Long, pinned: Boolean = false) = NoteSummary(id, updatedAt = ms, pinned = pinned)

    @Test fun bucketsInOrder() {
        val notes = listOf(
            note("p", at("2026-01-01"), pinned = true), note("a", at("2026-12-09", 8)), note("b", at("2026-12-08")), note("c", at("2026-12-05")),
            note("d", at("2026-11-20")), note("e", at("2026-09-02")), note("f", at("2026-09-01")),
        )
        val g = NoteGroups.group(notes, today, zone, Locale.US)
        assertEquals(listOf("Pinned", "Today", "Yesterday", "Previous 7 Days", "Previous 30 Days", "September 2026"), g.map { it.first })
        assertEquals(listOf("e", "f"), g.last().second.map { it.id })
    }

    @Test fun emptyListHasNoGroups() = assertEquals(0, NoteGroups.group(emptyList(), today, zone).size)

    @Test fun todayTitleIsTheFullDate() = assertEquals("Wednesday, December 9, 2026", TodayNote.title(today, Locale.US))

    @Test fun timeTodayDateOtherwise() {
        assertEquals("12:00 PM", NoteGroups.whenLabel(at("2026-12-09"), today, zone, Locale.US).replace(' ', ' '))
        assertEquals("Yesterday", NoteGroups.whenLabel(at("2026-12-08"), today, zone, Locale.US))
        assertEquals("Dec 1", NoteGroups.whenLabel(at("2026-12-01"), today, zone, Locale.US))
        assertEquals("Oct 3, 2025", NoteGroups.whenLabel(at("2025-10-03"), today, zone, Locale.US))
    }

    @Test fun yesterdayIsLiteralEvenAcrossYearBoundary() {
        val newYear = LocalDate.of(2026, 1, 1)
        assertEquals("Yesterday", NoteGroups.whenLabel(at("2025-12-31"), newYear, zone, Locale.US))
    }
}
