package com.erisdor.gnotes.data

import org.junit.Assert.*
import org.junit.Test

class LinkPasteTest {
    private val url = "https://example.com"

    @Test fun wrapsSelectedTextAroundAUrl() {
        assertEquals("[docs](https://example.com)", LinkPaste.wrap("docs", url))
    }

    @Test fun trimsSurroundingWhitespaceFromThePastedUrl() {
        assertEquals("[docs](https://example.com)", LinkPaste.wrap("docs", " $url\n"))
    }

    @Test fun nothingWhenNoSelectionOrANewlineOrNotAUrl() {
        assertNull(LinkPaste.wrap("", url))
        assertNull(LinkPaste.wrap("a\nb", url))
        assertNull(LinkPaste.wrap("x", "hello"))
        assertNull(LinkPaste.wrap("x", "ftp://example.com"))
        assertNull(LinkPaste.wrap("x", "a b"))
    }

    @Test fun escapesBracketsInSelectedText() {
        assertEquals("""[a\]b](https://example.com)""", LinkPaste.wrap("a]b", url))
    }
}
