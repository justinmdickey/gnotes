package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.model.NoteSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class TreeLogicTest {
    private val nbs = listOf(
        Notebook("home", null, "Home"), Notebook("kit", "home", "Kitchen"), Notebook("gar", "home", "garage"),
        Notebook("per", null, "Personal"), Notebook("deep", "kit", "Deep"),
    )
    private val notes = listOf(
        NoteSummary("a", null, "A"), NoteSummary("b", "kit", "B"), NoteSummary("c", "kit", "C", pinned = true),
        NoteSummary("d", "deep", "D"), NoteSummary("e", "kit", "E"),
    )

    @Test fun foldersAreAlphabeticalIgnoringCase() {
        assertEquals(listOf("home", "per"), TreeLogic.folders(nbs, null).map { it.id })
        assertEquals(listOf("gar", "kit"), TreeLogic.folders(nbs, "home").map { it.id })
    }
    @Test fun pinnedNotesFirstThenServerOrder() = assertEquals(listOf("c", "b", "e"), TreeLogic.notes(notes, "kit").map { it.id })
    @Test fun topLevelNotes() = assertEquals(listOf("a"), TreeLogic.notes(notes, null).map { it.id })
    @Test fun looseNotesAreYourOwnOutsideAnyNotebook() {
        val all = notes + listOf(
            NoteSummary("orphan", "gone", "O"), NoteSummary("theirs", null, "T", role = "viewer"),
            NoteSummary("pin", null, "P", pinned = true),
        )
        assertEquals(listOf("pin", "a", "orphan"), TreeLogic.looseNotes(all, nbs).map { it.id })
    }
    @Test fun crumbsRunFromTopDown() = assertEquals(listOf("home", "kit", "deep"), TreeLogic.crumbs(nbs, "deep").map { it.id })
    @Test fun crumbsEmptyForTopOrUnknown() {
        assertEquals(emptyList<Notebook>(), TreeLogic.crumbs(nbs, null))
        assertEquals(emptyList<Notebook>(), TreeLogic.crumbs(nbs, "nope"))
    }
    @Test fun crumbsSurviveACycle() {
        val loop = listOf(Notebook("x", "y", "X"), Notebook("y", "x", "Y"))
        assertEquals(2, TreeLogic.crumbs(loop, "x").size)
    }
    @Test fun noteCountIncludesSubNotebooks() = assertEquals(4, TreeLogic.noteCount(notes, nbs, "home"))
    @Test fun blankTitleReadsNewNote() = assertEquals("New note", TreeLogic.displayTitle(" "))
}

class TodayNotebookRuleTest {
    private fun nb(id: String, name: String, role: String = "owner", parent: String? = null) = com.erisdor.gnotes.model.Notebook(id = id, name = name, role = role, parentId = parent)
    private val tree = listOf(nb("d", "Daily"), nb("j", "Journal"), nb("s", "Shared", role = "editor"), nb("n", "Daily", parent = "j"))

    @org.junit.Test fun pickedOwnedNotebookWins() = org.junit.Assert.assertEquals("j", TodayNote.notebook("j", tree)?.id)
    @org.junit.Test fun pickedThatIsNotOwnedFallsBackToDaily() = org.junit.Assert.assertEquals("d", TodayNote.notebook("s", tree)?.id)
    @org.junit.Test fun pickedThatIsGoneFallsBackToDaily() = org.junit.Assert.assertEquals("d", TodayNote.notebook("zzz", tree)?.id)
    @org.junit.Test fun noSettingUsesTopLevelDailyOnly() = org.junit.Assert.assertEquals("d", TodayNote.notebook(null, tree)?.id)
    @org.junit.Test fun nothingAtAllMeansMakeOne() = org.junit.Assert.assertNull(TodayNote.notebook(null, listOf(nb("n", "Daily", parent = "j"), nb("s", "Daily", role = "editor"))))
}
