package com.erisdor.gnotes.data

import org.junit.Assert.*
import org.junit.Test

class TextMergeTest {
    @Test fun editsInDifferentPlacesBothSurvive() {
        assertEquals("# Title!\nline one\nline two (remote)", TextMerge.merge("# Title\nline one\nline two", "# Title!\nline one\nline two", "# Title\nline one\nline two (remote)"))
    }
    @Test fun noLocalChangeTakesRemote() = assertEquals("b", TextMerge.merge("a", "a", "b"))
    @Test fun noRemoteChangeTakesLocal() = assertEquals("b", TextMerge.merge("a", "b", "a"))
    @Test fun sameChangeBothSidesCountsOnce() = assertEquals("hi there", TextMerge.merge("hi", "hi there", "hi there"))
    @Test fun insertsAtTheSameSpotKeepBoth() {
        val m = TextMerge.merge("ab", "aXb", "aYb")
        assertTrue(m, m == "aYXb")
    }
    @Test fun remoteDeleteAndLocalInsertInsideItKeepTheInsert() {
        val m = TextMerge.merge("one two three", "one tw-o three", "one three")
        assertTrue(m, m.contains("-") && m.startsWith("one") && m.endsWith("hree") && !m.contains("wo"))
    }
    @Test fun multipleRemoteHunksAndLocalTypingBetween() {
        val base = "alpha\nbravo\ncharlie\ndelta\n"
        val remote = "ALPHA\nbravo\ncharlie\nDELTA\n"
        val local = "alpha\nbravo!\ncharlie\ndelta\n"
        assertEquals("ALPHA\nbravo!\ncharlie\nDELTA\n", TextMerge.merge(base, local, remote))
    }
    @Test fun hunksReplayToTheTarget() {
        val a = "The quick brown fox jumps over the lazy dog"
        val b = "A quick red fox leaps over the very lazy cat"
        val sb = StringBuilder(); var at = 0
        for (h in TextMerge.hunks(a, b)) { sb.append(a, at, h.start); sb.append(h.text); at = h.end }
        sb.append(a, at, a.length)
        assertEquals(b, sb.toString())
    }
    @Test fun hugeRewriteStillMerges() {
        val base = "x".repeat(10) + "a".repeat(3000)
        val remote = "x".repeat(10) + "b".repeat(3000)
        val local = "y" + base
        val m = TextMerge.merge(base, local, remote)
        assertTrue(m.startsWith("y")); assertTrue(m.contains("b".repeat(3000)))
    }

    @Test fun caretStaysOnItsWordWhenTextIsInsertedBeforeIt() {
        val old = "one two three"; val new = "zero\none two three"
        val at = old.indexOf("two") + 1
        assertEquals(new.indexOf("two") + 1, TextMerge.mapOffset(old, new, at))
    }
    @Test fun caretStaysWhenTextIsInsertedAfterIt() = assertEquals(4, TextMerge.mapOffset("one two", "one two three", 4))
    @Test fun caretMovesBackWhenTextBeforeItIsDeleted() = assertEquals(3, TextMerge.mapOffset("zero one two", "one two", 8))
    @Test fun caretInsideReplacedTextLandsAfterIt() = assertEquals(5, TextMerge.mapOffset("a cat sat", "a dog sat", 4))
    @Test fun caretRightAtAnInsertionStaysBeforeIt() = assertEquals(3, TextMerge.mapOffset("abc", "abcdef", 3))
    @Test fun caretIsClamped() {
        assertEquals(2, TextMerge.mapOffset("hello", "hi", 99))
        assertEquals(0, TextMerge.mapOffset("hello", "", 3))
    }
}
