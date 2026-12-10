package com.erisdor.gnotes.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AiLogicTest {
    @Test fun insertsAtTheCursor() = assertEquals("ab-X-cd", AiLogic.insertAt("abcd", 2, "-X-"))
    @Test fun clampsToTheEnds() { assertEquals("Xabc", AiLogic.insertAt("abc", -5, "X")); assertEquals("abcX", AiLogic.insertAt("abc", 99, "X")) }
    @Test fun neverSplitsAnEmoji() { assertEquals("aX🙂b", AiLogic.insertAt("a🙂b", 2, "X")); assertEquals("a🙂Xb", AiLogic.insertAt("a🙂b", 3, "X")) }
}
