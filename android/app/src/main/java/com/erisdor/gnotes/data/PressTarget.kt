package com.erisdor.gnotes.data

/** Where a long press lands in a text block, in the block's own coordinates. */
object PressTarget {
    /**
     * True when a press at ([x], [y]) is on the text: inside the block's height and, horizontally, within [slack] of the line's
     * extent ([lineLeft] to [lineRight]). Anything else (empty space, past the end of a line, below the last line) is not a word.
     */
    fun onText(x: Float, y: Float, lineLeft: Float, lineRight: Float, height: Float, slack: Float): Boolean =
        y >= 0f && y <= height && lineRight > lineLeft && x >= lineLeft - slack && x <= lineRight + slack
}
