package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.RichText.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarksTest {
    private fun bold(e: Edit) = Marks.toggleRange(e, Kind.Bold)
    private fun sel(s: String, word: String): Edit { val i = s.indexOf(word); return Edit(s, i, i + word.length) }

    // ---- a selection toggles exactly its range ------------------------------------------------------------------------------------

    @Test fun boldsExactlyTheSelectedWords() {
        val r = bold(sel("this is important text", "important"))
        assertEquals("this is **important** text", r.text)
        assertEquals("important", r.text.substring(r.start, r.end))
    }

    @Test fun spacesAtTheEdgesStayOutside() {
        assertEquals("a **b c** d", bold(Edit("a b c d", 1, 6)).text)
        assertEquals("a **b** c", bold(Edit("a b c", 1, 4)).text)
    }

    @Test fun anAllBlankSelectionDoesNothing() {
        val e = Edit("a   b", 1, 4)
        assertEquals(e, bold(e))
    }

    @Test fun aBareCaretNeverEditsTheText() {
        val e = Edit("a **b** c", 4)
        assertEquals(e, bold(e))
    }

    @Test fun removesBoldFromAFullyBoldSelection() {
        val s = "this is **important** text"
        // selected as the person sees it: the word, marks hidden (the offsets may sit on either side of the marks)
        for ((a, z) in listOf(10 to 19, 8 to 21, 10 to 21, 8 to 19)) {
            val r = bold(Edit(s, a, z))
            assertEquals("this is important text", r.text)
            assertEquals("important", r.text.substring(r.start, r.end))
        }
    }

    @Test fun removingFromTheMiddleSplitsTheRun() {
        assertEquals("**one** two **three**", bold(sel("**one two three**", "two")).text)
        assertEquals("**one** two three", bold(sel("**one two three**", "two three")).text)
        assertEquals("one **two three**", bold(sel("**one two three**", "one")).text)
    }

    @Test fun partialOverlapBoldsTheWholeSelectionAndKeepsTheRest() {
        // select "two three" where only "one two" is bold: result is one bold run, nothing outside the selection lost
        assertEquals("**one two three** four", bold(Edit("**one two** three four", 6, 17)).text)
        assertEquals("**zero one two** three", bold(Edit("zero **one two** three", 0, 10)).text)
    }

    @Test fun boldingAcrossTwoRunsMergesThem() {
        assertEquals("**a b c**", bold(Edit("**a** b **c**", 0, 13)).text)
    }

    @Test fun otherMarksInsideAreKept() {
        assertEquals("**a *b* c**", bold(Edit("a *b* c", 0, 7)).text)
        val r = bold(Edit("a *b* c", 0, 7))
        assertEquals("a *b* c", bold(Edit(r.text, r.start, r.end)).text)
    }

    @Test fun eachKindUsesItsOwnMarks() {
        for ((k, m) in listOf(Kind.Bold to "**", Kind.Italic to "*", Kind.Strike to "~~", Kind.Code to "`")) {
            val on = Marks.toggleRange(Edit("x yy z", 2, 4), k)
            assertEquals("x ${m}yy$m z", on.text)
            assertEquals("x yy z", Marks.toggleRange(Edit(on.text, on.start, on.end), k).text)
        }
    }

    @Test fun boldItalicStacksAndUnstacks() {
        val b = bold(Edit("go now", 3, 6))
        val bi = Marks.toggleRange(b, Kind.Italic)
        assertEquals("go ***now***", bi.text)
        val back = Marks.toggleRange(Edit(bi.text, bi.start, bi.end), Kind.Italic)
        assertEquals("go **now**", back.text)
    }

    @Test fun roundTripIsByteIdentical() {
        for (s in listOf("one two three", "naïve café au lait", "[l](http://x) and word", "x   y")) {
            for (k in Marks.KINDS) {
                val e = Edit(s, s.indexOf(' ') + 1, s.length)
                val once = Marks.toggleRange(e, k)
                val twice = Marks.toggleRange(Edit(once.text, once.start, once.end), k)
                assertEquals("$s / $k", s, twice.text)
            }
        }
    }

    // ---- the bar's state ----------------------------------------------------------------------------------------------------------

    @Test fun barShowsBoldInsideButNotAtEitherEnd() {
        val s = "a **bold** b"
        assertEquals(emptySet<Kind>(), Marks.active(Edit(s, 2), null))         // before the opening marks
        assertEquals(emptySet<Kind>(), Marks.active(Edit(s, 4), null))         // at the start of the word
        assertEquals(setOf(Kind.Bold), Marks.active(Edit(s, 6), null))         // inside
        assertEquals(emptySet<Kind>(), Marks.active(Edit(s, 8), null))         // at the end of the word: typing here is plain
        assertEquals(emptySet<Kind>(), Marks.active(Edit(s, 10), null))        // after the closing marks
    }

    @Test fun barShowsWhatTheNextCharacterWillBe() {
        val s = "a **bold** b"
        assertEquals(setOf(Kind.Bold), Marks.active(Edit(s, 11), mapOf(Kind.Bold to true)))
        assertEquals(emptySet<Kind>(), Marks.active(Edit(s, 6), mapOf(Kind.Bold to false)))
    }

    @Test fun barWithASelectionShowsStylesCoveringAllOfIt() {
        val s = "a **bold** b"
        assertEquals(setOf(Kind.Bold), Marks.active(Edit(s, 4, 8), null))
        assertEquals(setOf(Kind.Bold), Marks.active(Edit(s, 2, 10), null))
        assertEquals(emptySet<Kind>(), Marks.active(Edit(s, 0, 8), null))
    }

    @Test fun caretAtTheEndOfBoldRestsOutsideIt() {
        val s = "a **bold** b"
        assertEquals(10, Marks.snapCaret(s, 8))     // end of the word, before the hidden marks
        assertEquals(10, Marks.snapCaret(s, 9))     // between the closing marks
        assertEquals(2, Marks.snapCaret(s, 4))      // start of the word
        assertEquals(2, Marks.snapCaret(s, 3))
        assertEquals(6, Marks.snapCaret(s, 6))      // inside: untouched
        assertEquals(0, Marks.snapCaret(s, 0))
        assertEquals(11, Marks.snapCaret(s, 11))
    }

    // ---- arming and typing --------------------------------------------------------------------------------------------------------

    private fun type(text: String, at: Int, typed: String, pend: Map<Kind, Boolean>): Edit? =
        Marks.typed(Edit(text, at), Edit(text.substring(0, at) + typed + text.substring(at), at + typed.length), pend)

    @Test fun nothingIsWrittenByArmingOrDisarming() {
        // arming only sets state; with no typing there is no edit to make
        assertNull(type("abc", 3, "", mapOf(Kind.Bold to true)))
        assertNull(Marks.typed(Edit("abc", 3), Edit("abc", 3), mapOf(Kind.Bold to true)))
    }

    @Test fun armedTypingMakesBoldAndTheCaretLeavesTheRun() {
        val r = type("hi ", 3, "w", mapOf(Kind.Bold to true))!!
        assertEquals("hi **w**", r.text)
        assertEquals(r.text.length, r.start)
    }

    @Test fun armedTypingKeepsExtendingOneRun() {
        var t = "hi "; var c = 3
        for (ch in "word") { val r = type(t, c, ch.toString(), mapOf(Kind.Bold to true))!!; t = r.text; c = r.start }
        assertEquals("hi **word**", t)
    }

    @Test fun aSpaceTypedWhileArmedJoinsTheNextWord() {
        var t = "x "; var c = 2
        for (ch in "ab cd") {
            val r = type(t, c, ch.toString(), mapOf(Kind.Bold to true))
            if (r != null) { t = r.text; c = r.start } else { t = t.substring(0, c) + ch + t.substring(c); c++ }
        }
        assertEquals("x **ab cd**", t)
    }

    @Test fun disarmedTypingAtTheEndOfBoldIsPlainAlready() {
        // no pending state at all: the caret rests outside, so a plain insert is plain
        val t = "a **bold** b"
        val c = Marks.snapCaret(t, 8)
        val plain = t.substring(0, c) + "x" + t.substring(c)
        assertEquals("a **bold**x b", plain)
        assertEquals(RichText.inlineModel(plain).tokens.map { it.kind }, listOf(Kind.Bold))
    }

    @Test fun disarmedInsideBoldSplitsTheRun() {
        val r = type("**abcd**", 4, "x", mapOf(Kind.Bold to false))!!
        assertEquals("**ab**x**cd**", r.text)
        // and goes on plain
        val r2 = type(r.text, r.start, "y", mapOf(Kind.Bold to false))
        assertNull(r2)   // already outside: the plain insert stands
    }

    @Test fun armedAtTheStartOfAnotherRunDoesNotLeaveEmptyMarks() {
        val r = type("**ab**", 6, "c", mapOf(Kind.Bold to true))!!
        assertEquals("**abc**", r.text)
        assertTrue("****" !in r.text)
    }

    @Test fun armedAcrossTwoKinds() {
        val r = type("", 0, "x", mapOf(Kind.Bold to true, Kind.Italic to true))!!
        val m = RichText.inlineModel(r.text)
        assertEquals(setOf(Kind.Bold, Kind.Italic), m.tokens.map { it.kind }.toSet())
        assertEquals("x", m.display)
    }

    @Test fun markdownShortcutCharactersAreLeftAlone() {
        assertNull(type("a ", 2, "*", mapOf(Kind.Bold to true)))
    }

    @Test fun typedAfterBoldFollowedByArmedItalic() {
        val r = type("**a** ", 6, "b", mapOf(Kind.Italic to true))!!
        assertEquals("**a** *b*", r.text)
    }

    // ---- byte identity ------------------------------------------------------------------------------------------------------------

    @Test fun anUntouchedBlockSerialisesByteForByte() {
        val md = "this is **important** text\n\n- one *two*\n\n`code` and ~~gone~~ [l](http://x)\n"
        assertEquals(md, BlockDoc.parse(md).markdown())
    }

    @Test fun linkOnSelectionTrimsBlanksAndOnACaretTakesTheWord() {
        assertEquals("a [b c](u) d", RichEdit.link(Edit("a b c d", 1, 6), "u").text)
        assertEquals("go [now](http://x) please", RichEdit.link(Edit("go now please", 5), "http://x").text)
        assertEquals("[http://x](http://x)", RichEdit.link(Edit("", 0), "http://x").text)
    }
}
