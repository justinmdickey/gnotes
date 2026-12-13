package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.model.NoteSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotebookTreeTest {
    private val nbs = listOf(
        Notebook("home", null, "Home"), Notebook("kit", "home", "Kitchen"), Notebook("gar", "home", "garage"),
        Notebook("per", null, "Personal"), Notebook("deep", "kit", "Deep"),
    )
    private val notes = listOf(
        NoteSummary("a", null, "Zed", updatedAt = 10), NoteSummary("b", "kit", "B", updatedAt = 50), NoteSummary("c", "kit", "C", pinned = true, updatedAt = 5),
        NoteSummary("d", "deep", "D", updatedAt = 90), NoteSummary("l2", null, "alpha", updatedAt = 20), NoteSummary("p", "per", "P", updatedAt = 30),
    )

    private fun rows(open: Set<String>, sort: TreeSort = TreeSort.Name) =
        NotebookTree.flatten(nbs, notes, open, sort).map { "${it.depth}:${it.key}" }

    @Test fun collapsedShowsTopNotebooksThenLooseNotes() =
        assertEquals(listOf("0:fhome", "0:fper", "0:nl2", "0:na"), rows(emptySet()))

    @Test fun openNotebookShowsSubnotebooksThenNotesOneDeeper() =
        assertEquals(
            listOf("0:fhome", "1:fgar", "1:fkit", "2:fdeep", "2:nb", "2:nc", "0:fper", "0:nl2", "0:na"),
            rows(setOf("home", "kit")),
        )

    @Test fun threeLevelsDeep() {
        val r = rows(setOf("home", "kit", "deep"))
        assertTrue("3:nd" in r)
        assertEquals(3, NotebookTree.flatten(nbs, notes, setOf("home", "kit", "deep"), TreeSort.Name).last { it.key == "nd" }.depth)
    }

    @Test fun openChildOfClosedParentStaysHidden() = assertFalse(rows(setOf("kit")).any { it.endsWith("fkit") })

    @Test fun folderRowCarriesCountAndState() {
        val f = NotebookTree.flatten(nbs, notes, setOf("home"), TreeSort.Name).first() as TreeRow.Folder
        assertTrue(f.expanded); assertTrue(f.hasChildren); assertEquals(3, f.noteCount)
    }

    // Home leads (its newest change is 90); inside Kitchen the pinned C comes before the newer B; Garage has no notes.
    @Test fun modifiedSortPutsNewestFirstAndPinnedFirstInsideABook() =
        assertEquals(listOf("0:fhome", "1:fkit", "2:fdeep", "2:nc", "2:nb", "1:fgar"), rows(setOf("home", "kit"), TreeSort.Modified).take(6))

    @Test fun nameSortIgnoresCase() = assertEquals(listOf("0:nl2", "0:na"), rows(emptySet()).filter { it.startsWith("0:n") })

    @Test fun parentLoopDoesNotHang() {
        val loop = listOf(Notebook("x", "y", "X"), Notebook("y", "x", "Y"))
        assertEquals(emptyList<TreeRow>(), NotebookTree.flatten(loop, emptyList(), setOf("x", "y"), TreeSort.Name))
    }

    @Test fun foreignLooseNotesStayOut() {
        val n = notes + NoteSummary("t", null, "T", role = "viewer")
        assertFalse(NotebookTree.flatten(nbs, n, emptySet(), TreeSort.Name).any { it.key == "nt" })
    }

    @Test fun footerCounts() {
        assertEquals("6 files, 5 folders", NotebookTree.footer(nbs, notes))
        assertEquals("1 file, 1 folder", NotebookTree.footer(nbs.take(1), notes.take(1)))
    }

    @Test fun sortParsing() { assertEquals(TreeSort.Modified, TreeSort.of("Modified")); assertEquals(TreeSort.Name, TreeSort.of(null)) }

    private val shared = nbs + listOf(Notebook("ro", null, "Library", role = "viewer"), Notebook("rw", null, "Team", role = "editor"), Notebook("rokid", "rw", "Sub", role = "viewer"))

    @Test fun plusOnlyWhereYouCanWrite() {
        assertEquals(listOf("home", "kit", "deep", "rw"), shared.filter { it.canEdit && it.id in setOf("home", "kit", "deep", "rw", "ro", "rokid") }.map { it.id })
        assertFalse(shared.first { it.id == "ro" }.canEdit); assertFalse(shared.first { it.id == "rokid" }.canEdit)
    }

    @Test fun centrePlusFilesIntoTheOpenTappedNotebook() {
        assertEquals("deep", NotebookTree.newNoteTarget(shared, setOf("home", "kit", "deep"), "deep"))
        assertEquals("rw", NotebookTree.newNoteTarget(shared, setOf("rw"), "rw"))
    }

    @Test fun centrePlusFallsBackToTopLevel() {
        assertEquals(null, NotebookTree.newNoteTarget(shared, setOf("home"), "kit"))   // tapped but collapsed
        assertEquals(null, NotebookTree.newNoteTarget(shared, setOf("ro"), "ro"))     // read-only
        assertEquals(null, NotebookTree.newNoteTarget(shared, setOf("gone"), "gone")) // no longer exists
        assertEquals(null, NotebookTree.newNoteTarget(shared, setOf("home"), null))
    }
}
