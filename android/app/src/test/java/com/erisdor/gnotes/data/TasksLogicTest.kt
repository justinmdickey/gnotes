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
        assertEquals("Tomorrow 9:00 AM", TasksLogic.whenLabel("2026-12-10", "09:00", today, Locale.US).text)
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

    // ---- The board: Up Next, sections per notebook, scope chips.

    private val now = LocalDateTime.of(2026, 12, 9, 12, 0)
    private fun nb(id: String, name: String, parent: String? = null, role: String = "owner") = com.erisdor.gnotes.model.Notebook(id, parent, name, role = role)
    private fun note(id: String, nb: String?, role: String = "owner") = com.erisdor.gnotes.model.NoteSummary(id, nb, role = role)
    private fun task(note: String, line: Int, due: String? = null, time: String? = null, done: Boolean = false) =
        TaskItem(note, "Note $note", null, line, "task $line", done, due, time)
    private val books = listOf(nb("k", "Kitchen"), nb("p", "Pantry", "k"), nb("h", "Home"), nb("s", "Team", role = "editor"))
    private val notes = listOf(note("a", "k"), note("b", "p"), note("c", "h"), note("d", null), note("e", "s", "editor"), note("f", null, "viewer"))
    private val all = listOf(task("a", 1), task("b", 1, "2026-12-20"), task("b", 2, "2026-12-10"), task("c", 1), task("d", 1), task("e", 1), task("f", 1), task("c", 2, done = true))

    @Test fun sectionsFollowTheNotebooks() {
        val b = TasksLogic.board(all, books, notes, "all", "", now)
        assertEquals(listOf("Home", "Kitchen › Pantry", "Kitchen", "Shared with you", "Team", "Notes"), b.sections.map { it.label })
        assertEquals(listOf(2, 1), b.sections[1].items.map { it.line })
        assertEquals(listOf("Home", "Kitchen", "Shared", "Notes", "All"), b.scopes.map { it.label })
        assertEquals(1, b.done.size)
    }

    @Test fun aChipNarrowsToOnePlaceAndShortensItsPaths() {
        val b = TasksLogic.board(all, books, notes, "k", "", now)
        assertEquals(listOf("Pantry", "Kitchen"), b.sections.map { it.label })
        assertEquals("k", b.showing)
        assertTrue(b.done.isEmpty())
        // A search looks everywhere, and a chip that is gone means everything.
        assertEquals("all", TasksLogic.board(all, books, notes, "k", "task", now).showing)
        assertEquals("all", TasksLogic.board(all, books, notes, "gone", "", now).showing)
    }

    @Test fun noChipsWhenEverythingIsInOnePlace() =
        assertTrue(TasksLogic.board(listOf(task("a", 1), task("b", 1)), books, notes, "all", "", now).scopes.isEmpty())

    @Test fun remindersCloseAtHandGoUpNext() {
        val soon = task("a", 5, "2026-12-09", "12:30"); val missed = task("c", 6, "2026-12-09", "09:00")
        val later = task("a", 7, "2026-12-09", "18:00"); val old = task("a", 8, "2026-12-07", "09:00")
        val b = TasksLogic.board(listOf(later, soon, missed, old), books, notes, "all", "", now)
        assertEquals(listOf(6, 5), b.upNext.map { it.line })
        assertEquals(listOf(8, 7), b.sections.single { it.label == "Kitchen" }.items.map { it.line })
        assertEquals("In 30 min", TasksLogic.nextLabel(soon, now).text)
        assertEquals("3 hr ago", TasksLogic.nextLabel(missed, now).text)
        assertEquals("Now", TasksLogic.nextLabel(task("a", 9, "2026-12-09", "12:00"), now.plusSeconds(20)).text)
        assertEquals("5 min ago", TasksLogic.nextLabel(task("a", 9, "2026-12-09", "11:55"), now).text)
    }

    @Test fun aWrittenDateReadsAsItsDueLabel() {
        assertEquals("Tomorrow 9:00 AM · Every week", TasksLogic.writtenLabel("2026-12-10 09:00 every week", today, Locale.US).text)
        assertEquals(TasksLogic.Tone.Late, TasksLogic.writtenLabel("2026-12-01", today, Locale.US).tone)
    }

    // ---- The note menu's checklist state: `any` = a task line exists, `done` = one is ticked (#99).

    private fun checklistState(text: String) = TasksLogic.hasChecklist(text) to TasksLogic.hasDone(text)

    @Test fun taskStateShortNote() {
        assertEquals(true to true, checklistState("Title\n- [ ] a\n- [x] b"))
        assertEquals(true to false, checklistState("Title\n- [ ] a"))
        assertEquals(false to false, checklistState("Title\nno tasks here"))
    }

    @Test fun taskStateLongNoteMatchesShort() {
        // Long notes throttle how often the menu re-reads the state, never what it computes.
        val long = "Title\n" + "plain line of text\n".repeat(1500) + "- [x] last\n"
        assertTrue(long.length >= 25_000)
        assertEquals(true to true, checklistState(long))
        assertEquals(checklistState("Title\n- [x] last\n"), checklistState(long))

        val unticked = long.replace("- [x] last\n", "- [ ] last\n")
        assertEquals(true to false, checklistState(unticked))
        assertEquals(checklistState("Title\n- [ ] last\n"), checklistState(unticked))

        val noTask = unticked.replace("- [ ] last\n", "")
        assertEquals(false to false, checklistState(noTask))
    }

    @Test fun taskStateFollowsAnEditAtOnce() {
        // The state is read from the text after every edit: nothing stale between edits.
        val long = "Title\n" + "plain line of text\n".repeat(1500) + "- [ ] x\n"
        assertEquals(true to false, checklistState(long))
        assertEquals(true to true, checklistState(long.replace("[ ]", "[x]")))
    }

    @Test fun taskStateIgnoresFencedCode() {
        assertEquals(false to false, checklistState("Title\n```\n- [x] not a task\n```\n"))
    }

    @Test fun taskMarkers() {
        // *, + and - all mark a task; only the ticked one goes when done tasks are cleared.
        val text = "Title\n* [X] star\n+ [ ] plus\n- [ ] dash"
        assertTrue(TasksLogic.hasChecklist(text))
        assertEquals(1, TasksLogic.clearDone(text).second)
    }

    // The web reads the whole text, so a task typed on the first line counts for the menu state here too (#101).
    @Test fun titleLineCountsForMenuState() {
        assertEquals(true to true, checklistState("- [x] on the first line"))
        assertEquals(true to false, checklistState("- [ ] on the first line"))
        // Clearing still starts below the title, as on the web and GTK.
        assertEquals("- [x] title\nrest" to 0, TasksLogic.clearDone("- [x] title\nrest"))
        assertEquals("- [x] title" to 1, TasksLogic.clearDone("- [x] title\n- [x] b"))
    }

    @Test fun quickDuePicks() {
        assertEquals(LocalDate.of(2026, 12, 12), TasksLogic.quickDue("weekend", today))   // a Wednesday
        assertEquals(LocalDate.of(2026, 12, 14), TasksLogic.quickDue("next week", today))
        assertEquals(today.plusDays(1), TasksLogic.quickDue("tomorrow", today))
    }
}
