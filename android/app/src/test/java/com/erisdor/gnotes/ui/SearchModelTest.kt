package com.erisdor.gnotes.ui

import com.erisdor.gnotes.model.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchModelTest {
    @Test fun answersAreKeptForTheSameQuestionAndAskedAgainForAnother() {
        val m = SearchModel()
        m.query = "shelf"
        assertFalse(m.isAnswered("shelf", false, 0))
        m.answer("shelf", false, 0, listOf(SearchResult("1", "Shelf plans")))
        // A new screen after turning the phone finds the same question answered: nothing is asked again.
        assertTrue(m.isAnswered("shelf ", false, 0))
        assertEquals(listOf("1"), m.results.map { it.note })
        assertFalse(m.isAnswered("shelves", false, 0))
        assertFalse(m.isAnswered("shelf", true, 0))
        assertFalse(m.isAnswered("shelf", false, 1))
    }

    @Test fun clearForgetsTheBoxAndTheAnswers() {
        val m = SearchModel()
        m.query = "x1"; m.answer("x1", false, 0, listOf(SearchResult("1", "A")))
        m.clear()
        assertEquals("", m.query); assertTrue(m.results.isEmpty()); assertFalse(m.isAnswered("x1", false, 0))
    }
}
