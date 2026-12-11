package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A kanban fence in a note: one Board block, byte for byte the same until the board itself is edited, and only that block changes. */
class KanbanBlockTest {
    private val board = "```kanban\n## To do\n- write docs\n- [ ] ship it\n\n## Doing\n- [x] build\n\n## Done\n```"
    private val note = "# Plan\n\nSome words.\n\n$board\n\n- [ ] a task\n\nEnd."

    private fun boardIdx(d: BlockDoc) = d.blocks.indexOfFirst { it.kind == BKind.Board }

    @Test fun aKanbanFenceIsABoardBlock() {
        val d = BlockDoc.parse(note)
        assertEquals(listOf(BKind.Heading, BKind.Paragraph, BKind.Board, BKind.Task, BKind.Paragraph), d.blocks.map { it.kind })
        assertEquals(board, d.blocks[2].body)
        // Other fences stay code.
        assertEquals(BKind.Code, BlockDoc.parse("```kotlin\nx\n```").blocks[0].kind)
    }

    @Test fun anUntouchedBoardRoundTripsByteForByte() {
        val samples = listOf(
            note, board, "$board\n", "\n\n$board", "```kanban\n```", "```kanban\n## A\n- x", "~~~kanban\n## A\n- x\n~~~",
            "```kanban\n## A\n- [ ] one\n\n\n## B\n  - odd   \nprose line\n```\n\ntext", "a\n\n```kanban\n## A\n```\n```kanban\n## B\n```\n",
            "```kanban\n- orphan\n## A\n```  \nafter",
        )
        for (s in samples) assertEquals(s, BlockDoc.parse(s).markdown())
    }

    @Test fun touchingTheBoardWithoutChangingItKeepsTheBytes() {
        val d = BlockDoc.parse(note)
        val i = boardIdx(d)
        assertEquals(note, d.setBoard(i, d.blocks[i].body).markdown())
        val edited = Kanban.toggle(d.blocks[i].body, 0, 1)
        assertEquals(note, d.setBoard(i, edited).setBoard(i, Kanban.toggle(edited, 0, 1)).markdown())
    }

    @Test fun anEditRewritesOnlyTheBoardBlock() {
        val d = BlockDoc.parse(note)
        val i = boardIdx(d)
        val moved = Kanban.moveCard(d.blocks[i].body, 0, 0, 1, 1)
        val out = d.setBoard(i, moved).markdown()
        assertEquals(note.replace(board, moved), out)
        // Everything outside the fence is the same bytes, and the board is still one block.
        val back = BlockDoc.parse(out)
        assertEquals(d.blocks.map { it.kind }, back.blocks.map { it.kind })
        for (k in d.blocks.indices) if (k != i) assertEquals(d.blocks[k].source(), back.blocks[k].source())
        assertEquals(moved, back.blocks[i].body)
    }

    @Test fun editingTwiceCarriesBothEdits() {
        var d = BlockDoc.parse(note)
        val i = boardIdx(d)
        d = d.setBoard(i, Kanban.setCard(d.blocks[i].body, 0, 0, "write the docs"))
        d = d.setBoard(i, Kanban.addCard(d.blocks[i].body, 2).src)
        d = d.setBoard(i, Kanban.setCard(d.blocks[i].body, 2, 0, "celebrate"))
        d = d.setBoard(i, Kanban.setTitle(d.blocks[i].body, 2, "Shipped"))
        assertEquals(note.replace("- write docs", "- write the docs").replace("## Done\n", "## Shipped\n- celebrate\n"), d.markdown())
    }

    @Test fun addingAColumnToAnEmptyBoardBlockStaysOneBlock() {
        val d = BlockDoc.parse("x\n\n```kanban\n```\n\ny")
        val i = boardIdx(d)
        val out = d.setBoard(i, Kanban.addColumn(d.blocks[i].body)).markdown()
        assertEquals("x\n\n```kanban\n## New column\n```\n\ny", out)
        assertTrue(BlockDoc.parse(out).blocks.any { it.kind == BKind.Board })
    }

    @Test fun setBoardOnAnotherBlockDoesNothing() {
        val d = BlockDoc.parse(note)
        assertEquals(note, d.setBoard(0, "```kanban\n```").markdown())
    }
}
