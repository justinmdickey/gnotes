package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Notebook
import org.junit.Assert.assertEquals
import org.junit.Test

class MoveTargetsTest {
    private val nbs = listOf(
        Notebook("home", null, "Home"), Notebook("kit", "home", "Kitchen"), Notebook("gar", "home", "Garage"),
        Notebook("per", null, "Personal"), Notebook("view", null, "Read only", role = "viewer"),
    )

    @Test fun treeOrderWithDepthAndTopFirst() {
        val t = MoveTargets.list(nbs, null)
        assertEquals(listOf(null, "home", "gar", "kit", "per"), t.map { it.id })
        assertEquals(listOf(0, 0, 1, 1, 0), t.map { it.depth })
    }

    @Test fun aNotebookCannotMoveIntoItselfOrItsChildren() {
        assertEquals(listOf(null, "per"), MoveTargets.list(nbs, "home").map { it.id })
    }

    @Test fun viewerNotebooksAreLeftOut() = assertEquals(false, MoveTargets.list(nbs, null).any { it.id == "view" })
}
