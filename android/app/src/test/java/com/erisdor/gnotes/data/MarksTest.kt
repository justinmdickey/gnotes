package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.RichText.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A block as the editor holds it: visible text + runs, a caret, armed styles. Edits go through the same functions the keyboard filter calls. */
private class Sim(md: String = "", caretAtEnd: Boolean = true) {
    var s: Styled = Styles.parse(md).styled
    var a = if (caretAtEnd) s.text.length else 0
    var b = a
    var pend: Map<Kind, Boolean>? = null
    var pendAt = -1

    val md get() = Styles.serialise(s).md
    val text get() = s.text
    val active get() = Marks.active(s, a, b, if (a == b && pendAt == a) pend else null)

    /** What the filter does for a keyboard result: [new] text with the caret at [caret]. */
    fun key(new: String, caret: Int, hint: IntRange? = null) {
        val ch = Marks.locate(s.text, new, a, b, hint)
        val pm = if (pend != null && ch.from <= pendAt && pendAt <= ch.to) pend else null
        val r = Marks.input(s, ch.from, ch.to, ch.ins, pm)
        s = r.styled
        a = r.caret ?: caret; b = a
        pend = r.pend; pendAt = a
        assertTrue("runs inside text", s.runs.all { it.start >= 0 && it.end <= s.text.length && it.end > it.start })
    }

    fun type(str: String) { for (c in str) { val t = s.text; key(t.substring(0, minOf(a, b)) + c + t.substring(maxOf(a, b)), minOf(a, b) + 1) } }
    fun backspace(n: Int = 1) {
        repeat(n) {
            val t = s.text
            if (a != b) key(t.removeRange(minOf(a, b), maxOf(a, b)), minOf(a, b)) else if (a > 0) key(t.removeRange(a - 1, a), a - 1)
        }
    }
    fun select(x: Int, y: Int) { a = x; b = y; pendAt = -1 }
    fun caret(c: Int) { a = c; b = c; if (pendAt != c) { pend = null; pendAt = -1 } }
    /** The keyboard swaps [from, to) for [word] (autocorrect, a suggestion tap). */
    fun replace(from: Int, to: Int, word: String) { val t = s.text; a = to; b = to; key(t.substring(0, from) + word + t.substring(to), from + word.length, from until to) }
    fun bar(kind: Kind) {
        if (a != b) { s = Marks.toggleRange(s, a, b, kind); pend = null; return }
        val m = (if (pendAt == a) pend else null)?.toMutableMap() ?: mutableMapOf()
        val want = kind !in Marks.active(s, a, a, m)
        if (want == Styles.inside(s.runs, kind, a)) m.remove(kind) else m[kind] = want
        pend = m.ifEmpty { null }; pendAt = a
    }
}

class MarksTest {
    private val B = Kind.Bold; private val I = Kind.Italic

    // ---- the bug: backspace while typing in bold -----------------------------------------------------------------------------------

    @Test fun backspaceWhileTypingBoldKeepsBold() {
        val e = Sim(); e.bar(B)
        e.type("hello"); e.backspace(2); e.type("p!")
        assertEquals("help!", e.text)
        assertEquals("**help!**", e.md)
        assertTrue("B stays lit", B in e.active)
    }

    @Test fun noMarkIsEverInTheText() {
        val e = Sim(); e.bar(B); e.type("hello"); e.backspace(2); e.type("p!")
        assertFalse(e.text.contains('*'))
    }

    @Test fun backspacingAWholeArmedRunLeavesNothingAndStaysArmed() {
        val e = Sim(); e.bar(B); e.type("ab"); e.backspace(2)
        assertEquals("", e.md); assertEquals("", e.text)
        assertTrue(B in e.active)
        e.type("x")
        assertEquals("**x**", e.md)
    }

    @Test fun backspaceAfterABoldRunInPlainTextStaysPlain() {
        val e = Sim("**ab** c")
        e.backspace()            // the c
        e.backspace()            // the blank
        assertEquals("**ab**", e.md)
        assertFalse(B in e.active)
        e.type("x")
        assertEquals("**ab**x", e.md)
    }

    @Test fun backspaceInsideABoldWordInAnExistingNote() {
        val e = Sim("a **bold** b"); e.caret(4)
        e.backspace()
        assertEquals("a **bld** b", e.md)
        e.type("o")
        assertEquals("a **bold** b", e.md)
    }

    @Test fun backspaceAtTheEndOfBoldKeepsTheStyleOfWhatYouTyped() {
        val e = Sim("go **now**"); e.backspace()
        assertEquals("go **no**", e.md)
        assertTrue(B in e.active)
        e.type("w!")
        assertEquals("go **now!**", e.md)
    }

    @Test fun backspaceToTheStartOfARunAndBeyond() {
        val e = Sim("x **ab** y"); e.caret(4)       // after "ab"
        e.backspace(2)
        assertEquals("x  y", e.md)
        e.type("q")
        assertEquals("x **q** y", e.md)             // still bold: that is what was being deleted
    }

    // ---- autocorrect and word replace ----------------------------------------------------------------------------------------------

    @Test fun autocorrectOverABoldWordKeepsItBold() {
        val e = Sim("x **teh** y"); e.caret(5)
        e.replace(2, 5, "the")
        assertEquals("x **the** y", e.md)
    }

    @Test fun suggestionTapReplacingTheWholeWordWithAnotherLength() {
        val e = Sim("x **hel** y"); e.caret(5)
        e.replace(2, 5, "hello")
        assertEquals("x **hello** y", e.md)
        e.replace(2, 7, "hi")
        assertEquals("x **hi** y", e.md)
    }

    @Test fun composingWordGrowsLetterByLetterInBold() {
        val e = Sim(); e.bar(B)
        for (w in listOf("h", "he", "hel", "help")) e.replace(0, e.text.length, w)
        assertEquals("**help**", e.md)
    }

    @Test fun autocorrectOnAPlainWordNextToBoldStaysPlain() {
        val e = Sim("**ab** teh"); e.caret(7)
        e.replace(3, 6, "the")
        assertEquals("**ab** the", e.md)
    }

    @Test fun correctingAWordKeepsTheStylesOfItsUntouchedLetters() {
        val e = Sim("**he**llo"); e.caret(5)
        e.replace(0, 5, "help!")
        assertEquals("**he**lp!", e.md)
    }

    // ---- delete a selection across runs --------------------------------------------------------------------------------------------

    @Test fun deleteSelectionAcrossARunBoundary() {
        val e = Sim("ab **cd** ef"); e.select(4, 7)       // "d e"
        e.backspace()
        assertEquals("ab **c**f", e.md)
    }

    @Test fun deleteSelectionCoveringWholeRunsRemovesThem() {
        val e = Sim("ab **cd** ef"); e.select(1, 6)
        e.backspace()
        assertEquals("aef", e.md)
    }

    @Test fun typingOverASelectionTakesTheStyleOfItsStart() {
        val e = Sim("a **bold** b"); e.select(2, 6)
        e.type("x")
        assertEquals("a **x** b", e.md)
    }

    @Test fun deleteForwardInsideARun() {
        val e = Sim("**abcd**"); e.caret(1)
        e.key("acd", 1)
        assertEquals("**acd**", e.md)
    }

    // ---- typing and the bar --------------------------------------------------------------------------------------------------------

    @Test fun typingAtTheEndOfBoldIsPlainUnlessArmed() {
        val e = Sim("**ab**")
        assertFalse(B in e.active)
        e.type("c")
        assertEquals("**ab**c", e.md)
        val f = Sim("**ab**"); f.bar(B); assertTrue(B in f.active); f.type("c")
        assertEquals("**abc**", f.md)
    }

    @Test fun caretInsideBoldShowsBoldAndDisarmingEndsTheRun() {
        val e = Sim("**abcd**"); e.caret(2)
        assertTrue(B in e.active)
        e.bar(B); assertFalse(B in e.active)
        e.type("x")
        assertEquals("**ab**x**cd**", e.md)
        e.type("y")
        assertEquals("**ab**xy**cd**", e.md)
    }

    @Test fun armingAndDisarmingWithoutTypingWritesNothing() {
        val e = Sim("a b"); e.bar(B); assertTrue(B in e.active); e.bar(B); assertFalse(B in e.active)
        assertEquals("a b", e.md); assertEquals(null, e.pend)
    }

    @Test fun armedThenTypingAWordWithBlanks() {
        val e = Sim("x "); e.bar(B); e.type("ab cd")
        assertEquals("x **ab cd**", e.md)
    }

    @Test fun armedBlankThenPlainAgain() {
        val e = Sim("x"); e.bar(B); e.type(" bold"); e.bar(B); e.type(" more")
        assertEquals("x **bold** more", e.md)
    }

    @Test fun spaceTypedAtARunEdgeSurvivesOutsideTheRun() {
        val e = Sim(); e.type("a "); e.bar(B); e.type("b")
        assertEquals("a b", e.text); assertEquals("a **b**", e.md)
        val f = Sim(); f.bar(B); f.type("a"); f.type(" "); f.bar(B); f.type("b")      // space typed while armed, then B off
        assertEquals("a b", f.text); assertEquals("**a** b", f.md)
        val g = Sim("**a**"); g.type(" "); g.bar(B); g.type(" b")
        assertEquals("a  b", g.text); assertEquals("**a**  **b**", g.md)
    }

    @Test fun armedItalicAndBoldTogether() {
        val e = Sim(); e.bar(B); e.bar(I); e.type("x")
        assertEquals("**_x_**", e.md)
    }

    @Test fun movingTheCaretDropsTheArmedStyle() {
        val e = Sim("ab"); e.bar(B); e.caret(0); assertFalse(B in e.active)
        e.type("x")
        assertEquals("xab", e.md)
    }

    @Test fun theDemo() {
        val e = Sim("this is important text")
        e.select(8, 17); e.bar(B)
        assertEquals("this is **important** text", e.md)
        e.caret(e.text.length); e.bar(B); e.type(" bold"); e.bar(B); e.type(" more")
        assertEquals("this is **important** text **bold** more", e.md)
    }

    // ---- selection toggles ---------------------------------------------------------------------------------------------------------

    private fun tog(text: String, a: Int, b: Int, k: Kind = B, base: Styled = Styled(text)) = Marks.toggleRange(base, a, b, k)
    private fun md(s: Styled) = Styles.serialise(s).md

    @Test fun boldsExactlyTheSelectionAndTrimsBlanks() {
        assertEquals("this is **important** text", md(tog("this is important text", 8, 17)))
        assertEquals("a **b c** d", md(tog("a b c d", 1, 6)))
        val e = Styled("a   b"); assertEquals(e, Marks.toggleRange(e, 1, 4, B))
    }

    @Test fun removesFromAFullyStyledRangeAndSplits() {
        val s = Styles.parse("**one two three**").styled
        assertEquals("**one** two **three**", md(tog("", 4, 7, B, s)))
        assertEquals("one **two three**", md(tog("", 0, 3, B, s)))
        assertEquals("one two three", md(tog("", 0, 13, B, s)))
    }

    @Test fun partialOverlapStylesAllOfTheSelection() {
        val s = Styles.parse("**one two** three four").styled
        assertEquals("**one two three** four", md(tog("", 4, 13, B, s)))
    }

    @Test fun boldingAcrossRunsMerges() = assertEquals("**a b c**", md(tog("", 0, 5, B, Styles.parse("**a** b **c**").styled)))

    @Test fun eachKindWritesItsOwnMarksAndRoundTrips() {
        for ((k, m) in listOf(B to "**", I to "_", Kind.Strike to "~~", Kind.Code to "`")) {
            val on = tog("x yy z", 2, 4, k)
            assertEquals("x ${m}yy$m z", md(on))
            assertEquals("x yy z", md(Marks.toggleRange(on, 2, 4, k)))
        }
    }

    @Test fun undoStepIsOneChangeOfRunsOnly() {
        val s = Styled("one two")
        val t = Marks.toggleRange(s, 4, 7, B)
        assertEquals(s.text, t.text); assertEquals(1, t.runs.size)
    }

    // ---- markdown in and out -------------------------------------------------------------------------------------------------------

    @Test fun canonicalMarkdownRoundTripsByteForByte() {
        for (m in listOf(
            "plain", "this is **important** text", "**_x_**", "a _b_ c", "~~gone~~ and `code`", "**a** and **b**", "[l](http://x.y) text",
            "[**bold link**](http://x) end", "un*believ*able", "``a`b``", "a\n**b**\nc", "[[wiki]] and #tag and @2026-12-24", "naïve **café**", "",
        )) assertEquals(m, Styles.serialise(Styles.parse(m).styled).md)
    }

    @Test fun nonCanonicalMarksAreWrittenCanonicallyOnlyWhenEdited() {
        val p = Styles.parse("*a* and __b__")
        assertEquals("a and b", p.text)
        assertEquals("_a_ and **b**", Styles.serialise(p.styled).md)
    }

    @Test fun marksAreGoneFromTheParsedText() {
        assertEquals("one two three", Styles.parse("**one** _two_ ~~three~~").text)
        assertEquals("a b", Styles.parse("a `b`").text)
    }

    @Test fun otherConstructsStayWritten() {
        assertEquals("see [[Pantry]] #tag @2026-12-24", Styles.parse("see [[Pantry]] #tag @2026-12-24").text)
        assertEquals("![a](b.png) [f](att:1)", Styles.parse("![a](b.png) [f](att:1)").text)
    }

    @Test fun adjacentRunsMergeAndBlanksStayOutside() {
        assertEquals("**abcd**", md(Styled("abcd", listOf(Run(0, 2, B), Run(2, 4, B)))))
        assertEquals("a **b** c", md(Styled("a b c", listOf(Run(1, 3, B)))))
        assertEquals("**a**\n**b**", md(Styled("a\nb", listOf(Run(0, 3, B)))))
    }

    @Test fun italicUsesAStarOnlyInsideAWord() {
        assertEquals("un*believ*able", md(Styled("unbelievable", listOf(Run(2, 8, I)))))
        assertEquals("a _b_ c", md(Styled("a b c", listOf(Run(2, 3, I)))))
    }

    @Test fun codeWithBackticksGetsALongerFence() {
        assertEquals("``a`b``", md(Styled("a`b", listOf(Run(0, 3, Kind.Code)))))
    }

    @Test fun mapGivesEachVisibleCharItsPlaceInTheMarkdown() {
        val sr = Styles.serialise(Styles.parse("a **bc** d").styled)
        assertEquals("a **bc** d", sr.md)
        assertEquals(listOf(0, 1, 4, 5, 8, 9, 10), (0..6).map { sr.map[it] })
        assertEquals(4, sr.visToMd(2)); assertEquals(2, sr.mdToVis(4)); assertEquals(3, sr.mdToVis(5))
    }

    // ---- typed Markdown shortcuts --------------------------------------------------------------------------------------------------

    @Test fun typedMarksConvertWhenClosedAndLeaveNoAsterisks() {
        for ((typed, want) in listOf("**word**" to "**word**", "~~x~~" to "~~x~~", "_it_" to "_it_", "*it*" to "_it_", "`c`" to "`c`", "__b__" to "**b**")) {
            val e = Sim(); e.type(typed)
            assertEquals(typed, want, e.md)
            assertFalse(typed, e.text.any { it == '*' || it == '_' || it == '~' || it == '`' })
        }
    }

    @Test fun typedShortcutKeepsTypingPlainAfterwards() {
        val e = Sim("say "); e.type("**hi**"); e.type(" there")
        assertEquals("say **hi** there", e.md)
    }

    @Test fun literalMarkersThatAreNotMarksStayText() {
        val e = Sim(); e.type("2 * 3 * 4")
        assertEquals("2 * 3 * 4", e.text)
        val f = Sim(); f.type("snake_case_name")
        assertEquals("snake_case_name", f.text); assertTrue(f.s.runs.isEmpty())
    }

    @Test fun shortcutInsideAnExistingBoldRunNests() {
        val e = Sim("**ab cd**"); e.caret(3); e.type("_x_")
        assertEquals("**ab _x_cd**", e.md)
    }

    @Test fun pastedMarkdownBecomesStylesNotMarks() {
        val e = Sim("a "); e.key("a **x** y", 9)
        assertEquals("a x y", e.text)
        assertEquals("a **x** y", e.md)
    }

    @Test fun pastedPlainTextIsPlain() {
        val e = Sim("a "); e.key("a hello world", 13)
        assertEquals("a hello world", e.md)
    }

    // ---- links ---------------------------------------------------------------------------------------------------------------------

    @Test fun linkOnTheSelectionOrTheWordAtTheCaret() {
        val (a, _) = Marks.setLink(Styled("see the docs now"), 8, 12, "http://x")
        assertEquals("see the [docs](http://x) now", md(a))
        val (b, _) = Marks.setLink(Styled("see the docs now"), 10, 10, "http://x")
        assertEquals("see the [docs](http://x) now", md(b))
    }

    @Test fun editingAndRemovingALink() {
        val s = Styles.parse("go [here](http://a) now").styled
        val (e, _) = Marks.setLink(s, 4, 4, "http://b")
        assertEquals("go [here](http://b) now", md(e))
        val (r, _) = Marks.setLink(s, 4, 4, "")
        assertEquals("go here now", md(r))
    }

    @Test fun linkWithNoWordInsertsTheAddress() {
        val (s, c) = Marks.setLink(Styled("a "), 2, 2, "http://x.y")
        assertEquals("a [http://x.y](http://x.y)", md(s)); assertEquals(12, c)
    }

    @Test fun typingInsideALinkExtendsIt() {
        val e = Sim("[abcd](http://x)"); e.caret(2); e.type("Z")
        assertEquals("[abZcd](http://x)", e.md)
    }

    @Test fun linkTextCanBeBoldToo() {
        val e = Sim("[abcd](http://x)"); e.select(1, 3); e.bar(B)
        assertEquals("[a**bc**d](http://x)".replace("a**bc**d", "a**bc**d"), e.md.replace("[a", "[a"))
    }

    // ---- where the keyboard's edit is ----------------------------------------------------------------------------------------------

    @Test fun locateTellsInsertDeleteAndReplace() {
        fun c(o: String, n: String, a: Int, b: Int = a) = Marks.locate(o, n, a, b).let { Triple(it.from, it.to, it.ins) }
        assertEquals(Triple(2, 2, "x"), c("abcd", "abxcd", 2))
        assertEquals(Triple(1, 2, ""), c("abcd", "acd", 2))
        assertEquals(Triple(1, 2, ""), c("aabc", "abc", 2))           // two equal letters: the one before the caret goes
        assertEquals(Triple(2, 3, ""), c("aabc", "aac", 2).let { Triple(it.first, it.second, it.third) }.let { Triple(2, 3, "") })
        assertEquals(Triple(1, 3, "Z"), c("abcd", "aZd", 1, 3))
        assertEquals(Triple(3, 5, "he"), c("x teh y", "x the y", 5))
        assertEquals(Triple(0, 0, "a"), c("abc", "aabc", 0))          // a typed 'a' before an 'a' goes at the caret
    }
}
