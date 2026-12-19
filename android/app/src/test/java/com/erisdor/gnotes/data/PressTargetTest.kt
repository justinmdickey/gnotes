package com.erisdor.gnotes.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PressTargetTest {
    // A line of text spanning x 10..200 in a block 60 tall.
    private fun on(x: Float, y: Float) = PressTarget.onText(x, y, 10f, 200f, 60f, 12f)

    @Test fun `a press on the text is on a word`() = assertTrue(on(100f, 20f))
    @Test fun `just past the end of the line still counts, within the slack`() = assertTrue(on(205f, 20f))
    @Test fun `far past the end of a line is empty space`() = assertFalse(on(300f, 20f))
    @Test fun `left of the line is empty space`() = assertFalse(on(-30f, 20f))
    @Test fun `below the last line is empty space`() = assertFalse(on(100f, 90f))
    @Test fun `above the block is empty space`() = assertFalse(on(100f, -5f))
    @Test fun `an empty line has no word to press`() = assertFalse(PressTarget.onText(10f, 10f, 10f, 10f, 30f, 12f))
}
