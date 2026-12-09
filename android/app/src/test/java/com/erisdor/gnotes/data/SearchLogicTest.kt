package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.SearchResult
import com.erisdor.gnotes.model.SnippetPart
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchLogicTest {
    @Test fun oneLetterIsNotWorthAskingAbout() {
        assertEquals(false, SearchLogic.worthSearching(" a ")); assertEquals(true, SearchLogic.worthSearching("ab"))
    }

    @Test fun mergeKeepsWordsFirstAndDropsDuplicates() {
        val w = listOf(SearchResult("1", "One"), SearchResult("2", "Two"))
        val m = listOf(SearchResult("2", "Two", source = "meaning"), SearchResult("3", "Three", source = "meaning"))
        assertEquals(listOf("1", "2", "3"), SearchLogic.merge(w, m).map { it.note })
        assertEquals("text", SearchLogic.merge(w, m)[1].source)
    }

    @Test fun flattenFindsHitRanges() {
        val (t, h) = SearchLogic.flatten(listOf(SnippetPart("buy "), SnippetPart("milk", true), SnippetPart(" today"), SnippetPart("eggs", true)))
        assertEquals("buy milk todayeggs", t)
        assertEquals(listOf(4..7, 14..17), h)
    }
}
