package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.SearchResult
import com.erisdor.gnotes.model.SnippetPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun combineDedupesByNoteAndPutsExactTitlesFirst() {
        val w = listOf(SearchResult("1", "Garage shelf"), SearchResult("2", "Shelf"), SearchResult("3", "Shelves for the shed"), SearchResult("4", "Workshop"))
        val m = listOf(SearchResult("3", "Shelves for the shed", source = "meaning"), SearchResult("5", "Storage ideas", source = "meaning"), SearchResult("6", "shelf", source = "meaning"))
        val out = SearchLogic.combine("Shelf", w, m)
        // exact title ("Shelf", then the meaning-only "shelf" is a different note and also exact), then titles that start with it, then the rest in order ("shelving" does not contain "shelf")
        assertEquals(listOf("2", "6", "1", "3", "4", "5"), out.map { it.note })
        assertEquals("text", out.first { it.note == "3" }.source)
    }

    @Test fun combineWithNothingFromMeaningIsJustTheWords() {
        val w = listOf(SearchResult("1", "One"), SearchResult("2", "Two"))
        assertEquals(listOf("1", "2"), SearchLogic.combine("zz", w, emptyList()).map { it.note })
    }

    @Test fun plainTakesMarkdownOutAndKeepsTheHits() {
        val t = "- [ ] buy brackets - [x] sand the **boards** see [the shelf guide](https://e.com/a) `code` ## Head"
        val h = listOf(t.indexOf("shelf").let { it until it + 5 })
        val (out, hits) = SearchLogic.plain(t, h)
        assertEquals("\u2610 buy brackets \u2611 sand the boards see the shelf guide code Head", out)
        assertEquals("shelf", out.substring(hits[0].first, hits[0].last + 1))
    }

    @Test fun firstHitIsTheWholeQueryAsTyped() {
        val blocks = listOf("Garage shelf plans", "Measure the alcove for the shelf", "second Shelf brackets")
        val h = SearchLogic.firstHit(blocks, "shelf")!!
        assertEquals(0, h.block); assertEquals(7..11, h.range)
        // The whole phrase beats an earlier block that only has one of its words.
        val p = SearchLogic.firstHit(blocks, "the shelf")!!
        assertEquals(1, p.block); assertEquals("the shelf", blocks[1].substring(p.range))
    }

    @Test fun firstHitFallsBackToTheEarliestWordOfTheFirstBlockHoldingOne() {
        val blocks = listOf("nothing here", "brackets and boards", "boards first? no: boards and brackets")
        val h = SearchLogic.firstHit(blocks, "boards brackets")!!
        assertEquals(1, h.block)
        assertEquals("brackets", blocks[1].substring(h.range))
        assertNull(SearchLogic.firstHit(blocks, "zebra"))
        assertNull(SearchLogic.firstHit(blocks, "  "))
        assertEquals(0, SearchLogic.firstHit(listOf("MiLk run"), "milk")!!.range.first)
    }
}
