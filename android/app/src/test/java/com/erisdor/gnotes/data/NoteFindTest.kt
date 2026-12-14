package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteFindTest {
    @Test fun twoMatchesInBreadAndBread() {
        assertEquals(listOf(0..4, 10..14), NoteFind.matches("Bread and bread", "bread"))
    }

    @Test fun noOverlap() {
        assertEquals(listOf(0..1, 2..3), NoteFind.matches("aaaa", "aa"))
    }

    @Test fun emptyQueryReturnsEmptyList() {
        assertEquals(emptyList<IntRange>(), NoteFind.matches("hello", ""))
    }

    @Test fun noMatchReturnsEmptyList() {
        assertEquals(emptyList<IntRange>(), NoteFind.matches("hello", "xyz"))
    }

    @Test fun labelWithMatches() {
        assertEquals("1 of 5", NoteFind.label(0, 5, "x"))
    }

    @Test fun labelWithNoMatches() {
        assertEquals("No results", NoteFind.label(0, 0, "x"))
    }

    @Test fun labelWithEmptyQuery() {
        assertEquals("", NoteFind.label(0, 0, ""))
    }

    @Test fun stepWrapsForward() {
        assertEquals(0, NoteFind.step(4, 5, 1))
    }

    @Test fun stepWrapsBackward() {
        assertEquals(4, NoteFind.step(0, 5, -1))
    }

    @Test fun stepWithZeroCountReturnsZero() {
        assertEquals(0, NoteFind.step(0, 0, 1))
    }

    @Test fun firstWithCaretInMiddle() {
        val matches = listOf(0..4, 10..14, 20..24)
        assertEquals(1, NoteFind.first(matches, 7))
    }

    @Test fun firstWithCaretPastLastWrapsToZero() {
        val matches = listOf(0..4, 10..14, 20..24)
        assertEquals(0, NoteFind.first(matches, 30))
    }

    @Test fun firstWithNoMatchesReturnsMinusOne() {
        assertEquals(-1, NoteFind.first(emptyList(), 5))
    }
}
