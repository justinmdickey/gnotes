package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The web's `kanban.ts` has no unit tests of its own; these pin its parser and edits (same inputs, same bytes) from reading its code. */
class KanbanTest {
    private val board = "```kanban\n## To do\n- write docs\n- [ ] ship it\n\n## Doing\n- [x] build\n\n## Done\n```"

    private fun titles(s: String) = Kanban.parse(s).columns.map { it.title }
    private fun cards(s: String, col: Int) = Kanban.parse(s).columns[col].cards.map { it.text }

    // ---- parser ------------------------------------------------------------------------------------------------------------------

    @Test fun recognisesTheFence() {
        assertTrue(Kanban.isBoard("```kanban\n## A\n```"))
        assertTrue(Kanban.isBoard("~~~kanban"))
        assertTrue(Kanban.isBoard("   ```  kanban  \n"))
        assertFalse(Kanban.isBoard("```kotlin\n```"))
        assertFalse(Kanban.isBoard("```kanban extra\n```"))
        assertFalse(Kanban.isBoard("    ```kanban"))
    }

    @Test fun columnsAndCards() {
        assertEquals(listOf("To do", "Doing", "Done"), titles(board))
        assertEquals(listOf("write docs", "ship it"), cards(board, 0))
        assertEquals(listOf("build"), cards(board, 1))
        assertEquals(emptyList<String>(), cards(board, 2))
    }

    @Test fun plainCardsHaveNoBoxAndTasksKnowTheirState() {
        val b = Kanban.parse(board)
        assertNull(b.columns[0].cards[0].done)
        assertEquals(false, b.columns[0].cards[1].done)
        assertEquals(true, b.columns[1].cards[0].done)
        val c = b.columns[1].cards[0]
        assertEquals('x', board[c.mark])
        assertEquals("build", board.substring(c.textFrom, c.to))
    }

    @Test fun offsetsPointAtTheText() {
        val b = Kanban.parse(board)
        assertEquals("To do", board.substring(b.columns[0].titleFrom, b.columns[0].titleFrom + 5))
        val card = b.columns[0].cards[1]
        assertEquals("- [ ] ship it", board.substring(card.from, card.to))
        assertEquals("ship it", board.substring(card.textFrom, card.to))
        assertEquals(card.to, b.columns[0].end)
        assertEquals(board.length - 3, b.close)
        assertEquals(board.length, b.to)
    }

    @Test fun anEmptyColumnEndsAtItsHeading() {
        val b = Kanban.parse(board)
        assertEquals("```kanban\n## To do\n- write docs\n- [ ] ship it\n\n## Doing\n- [x] build\n\n## Done".length, b.columns[2].end)
    }

    @Test fun anOpenFenceHasNoCloseAndIsNotMistakenForOne() {
        val open = "```kanban\n## A\n- one"
        val b = Kanban.parse(open)
        assertNull(b.close)
        assertEquals(listOf("one"), b.columns[0].cards.map { it.text })
        assertEquals(open.length, b.to)
        // A lone opening line is open too.
        assertNull(Kanban.parse("```kanban").close)
    }

    @Test fun linesOutsideColumnsAreKeptButNotDrawn() {
        val s = "```kanban\n- orphan\nnotes\n## A\nsome prose\n- one\n```"
        assertEquals(listOf("A"), titles(s))
        assertEquals(listOf("one"), cards(s, 0))
    }

    @Test fun otherBulletsAndSpacing() {
        val s = "```kanban\n## A\n* star\n+ plus\n  - indented\n-\n- [X] big\n-   spaced  \n```"
        assertEquals(listOf("star", "plus", "indented", "", "big", "spaced  "), cards(s, 0))
        assertEquals(true, Kanban.parse(s).columns[0].cards[4].done)
    }

    @Test fun headingsNeedTwoHashesAndAllowABareOne() {
        val s = "```kanban\n# one hash\n## \n##tight\n### three\n## Real\n```"
        assertEquals(listOf("", "Real"), titles(s))
    }

    @Test fun aTildeFenceCloses() {
        val s = "~~~kanban\n## A\n- x\n~~~"
        assertEquals(s.length - 3, Kanban.parse(s).close)
    }

    // ---- edits -------------------------------------------------------------------------------------------------------------------

    @Test fun anUntouchedBoardIsUnchangedByEveryNoOp() {
        assertEquals(board, Kanban.setCard(board, 0, 0, "write docs"))
        assertEquals(board, Kanban.setTitle(board, 1, "Doing"))
        assertEquals(board, Kanban.moveCard(board, 0, 0, 0, 0))
        assertEquals(board, Kanban.moveCard(board, 0, 0, 0, 1))
        assertEquals(board, Kanban.toggle(board, 0, 0))
        assertEquals(board, Kanban.setCard(board, 9, 0, "x"))
        assertEquals(board, Kanban.deleteCard(board, 0, 9))
    }

    @Test fun editingACardChangesOnlyItsText() {
        assertEquals(board.replace("write docs", "write the docs"), Kanban.setCard(board, 0, 0, "write the docs"))
        assertEquals(board.replace("build", "built"), Kanban.setCard(board, 1, 0, "built"))
    }

    @Test fun typingIntoAnEmptyCardKeepsAMarkerSpace() {
        // "-" alone is an empty card; text typed after it gets the space the Markdown needs.
        assertEquals("```kanban\n## A\n- hi\n```", Kanban.setCard("```kanban\n## A\n- \n```", 0, 0, "hi"))
        assertEquals("```kanban\n## A\n- hi\n```", Kanban.setCard("```kanban\n## A\n-\n```", 0, 0, "hi"))
        assertEquals("```kanban\n## A\n- [ ] hi\n```", Kanban.setCard("```kanban\n## A\n- [ ] \n```", 0, 0, "hi"))
    }

    @Test fun renamingAColumn() {
        assertEquals(board.replace("## Doing", "## In progress"), Kanban.setTitle(board, 1, "In progress"))
        assertEquals("```kanban\n## Named\n```", Kanban.setTitle("```kanban\n##\n```", 0, "Named"))
        assertEquals("```kanban\n## Named\n```", Kanban.setTitle("```kanban\n## \n```", 0, "Named"))
    }

    @Test fun addingACardGoesAtTheColumnsEnd() {
        val a = Kanban.addCard(board, 0)
        assertEquals(2, a.index)
        // The column's last card is a task, so the new card is one too.
        assertEquals(board.replace("- [ ] ship it\n", "- [ ] ship it\n- [ ] \n"), a.src)
        assertEquals(listOf("write docs", "ship it", ""), cards(a.src, 0))
        val d = Kanban.addCard(board, 1)
        assertEquals(board.replace("- [x] build\n", "- [x] build\n- [ ] \n"), d.src)
    }

    @Test fun aCardAfterAPlainCardIsPlainAndAnEmptyColumnStartsPlain() {
        assertEquals("```kanban\n## A\n- one\n- \n```", Kanban.addCard("```kanban\n## A\n- one\n```", 0).src)
        val e = Kanban.addCard(board, 2)
        assertEquals(0, e.index)
        assertEquals(board.replace("## Done\n", "## Done\n- \n"), e.src)
    }

    @Test fun addingAfterACardInTheMiddle() {
        val a = Kanban.addCard(board, 0, after = 0)
        assertEquals(1, a.index)
        assertEquals("```kanban\n## To do\n- write docs\n- \n- [ ] ship it\n\n## Doing\n- [x] build\n\n## Done\n```", a.src)
    }

    @Test fun deletingACardTakesItsLine() {
        assertEquals(board.replace("- write docs\n", ""), Kanban.deleteCard(board, 0, 0))
        assertEquals(board.replace("- [ ] ship it\n", ""), Kanban.deleteCard(board, 0, 1))
        assertEquals(board.replace("- [x] build\n", ""), Kanban.deleteCard(board, 1, 0))
    }

    @Test fun tickingATask() {
        assertEquals(board.replace("[ ] ship it", "[x] ship it"), Kanban.toggle(board, 0, 1))
        assertEquals(board.replace("[x] build", "[ ] build"), Kanban.toggle(board, 1, 0))
        // Twice is back where it was.
        assertEquals(board, Kanban.toggle(Kanban.toggle(board, 0, 1), 0, 1))
        // A plain card has no box.
        assertEquals(board, Kanban.toggle(board, 0, 0))
    }

    @Test fun addingAColumn() {
        assertEquals(board.replace("## Done\n```", "## Done\n\n## New column\n```"), Kanban.addColumn(board))
        assertEquals("```kanban\n## New column\n```", Kanban.addColumn("```kanban\n```"))
        assertEquals("```kanban\n## A\n- one\n\n## New column\n```", Kanban.addColumn("```kanban\n## A\n- one\n```"))
        // An open fence gets a blank line and the heading, and stays open.
        assertEquals("```kanban\n## A\n\n## New column", Kanban.addColumn("```kanban\n## A"))
        // A blank line before the fence is left alone.
        assertEquals("```kanban\n## A\n\n## New column\n```", Kanban.addColumn("```kanban\n## A\n\n```"))
        assertEquals(4, titles(Kanban.addColumn(board)).size)
    }

    @Test fun movingACardToAnotherColumn() {
        val toEnd = Kanban.moveCard(board, 0, 0, 1, 1)
        assertEquals("```kanban\n## To do\n- [ ] ship it\n\n## Doing\n- [x] build\n- write docs\n\n## Done\n```", toEnd)
        val toFront = Kanban.moveCard(board, 0, 1, 1, 0)
        assertEquals("```kanban\n## To do\n- write docs\n\n## Doing\n- [ ] ship it\n- [x] build\n\n## Done\n```", toFront)
        val toEmpty = Kanban.moveCard(board, 1, 0, 2, 0)
        assertEquals("```kanban\n## To do\n- write docs\n- [ ] ship it\n\n## Doing\n\n## Done\n- [x] build\n```", toEmpty)
        val back = Kanban.moveCard(toEmpty, 2, 0, 1, 0)
        assertEquals(board, back)
    }

    @Test fun movingWithinAColumn() {
        assertEquals("```kanban\n## To do\n- [ ] ship it\n- write docs\n\n## Doing\n- [x] build\n\n## Done\n```", Kanban.moveCard(board, 0, 0, 0, 2))
        assertEquals("```kanban\n## To do\n- [ ] ship it\n- write docs\n\n## Doing\n- [x] build\n\n## Done\n```", Kanban.moveCard(board, 0, 1, 0, 0))
    }

    @Test fun movingKeepsCardsAndColumnsInPlaceOnAnOpenFence() {
        val s = "```kanban\n## A\n- one\n## B\n- two"
        assertEquals("```kanban\n## A\n## B\n- two\n- one", Kanban.moveCard(s, 0, 0, 1, 1))
    }
}
