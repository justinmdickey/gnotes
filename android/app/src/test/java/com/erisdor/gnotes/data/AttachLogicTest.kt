package com.erisdor.gnotes.data

import org.junit.Assert.*
import org.junit.Test

class AttachLogicTest {
    private val id = "01a25d2b-668d-71cd-8727-0f67be22276f"

    @Test fun findsPhotosAndFiles() {
        val t = "# T\n![Photo](att:$id)\ntext\n[manual.pdf](att:$id)\n- ![Voice memo](att:$id)"
        val e = AttachLogic.find(t)
        assertEquals(listOf(1, 3, 4), e.map { it.line })
        assertEquals(listOf(false, true, false), e.map { it.file })
        assertEquals("Voice memo", e[2].label)
    }

    @Test fun kindUsesMimeThenLabel() {
        val e = AttachLogic.Embed(id, "Photo", false, 0)
        assertEquals(AttachLogic.Kind.Memo, AttachLogic.kindOf(e, "audio/webm"))
        assertEquals(AttachLogic.Kind.Photo, AttachLogic.kindOf(e, null))
        assertEquals(AttachLogic.Kind.Memo, AttachLogic.kindOf(e.copy(label = "Voice memo"), null))
        assertEquals(AttachLogic.Kind.File, AttachLogic.kindOf(e.copy(file = true), "image/png"))
    }

    @Test fun insertOnNewLineAfterCursorLine() {
        val line = AttachLogic.embedLine("Photo", id, false)
        val (t, c) = AttachLogic.insert("# T\nhello", 6, line)
        assertEquals("# T\nhello\n$line\n", t)
        assertEquals(t.length, c)
    }

    @Test fun insertNeverTakesTheTitleLine() {
        val line = AttachLogic.embedLine("Photo", id, false)
        val (t, _) = AttachLogic.insert("", 0, line)
        assertEquals("\n$line\n", t)
    }

    @Test fun insertUsesEmptyLine() {
        val line = AttachLogic.embedLine("Photo", id, false)
        val (t, c) = AttachLogic.insert("# T\n\nend", 4, line)
        assertTrue(t.startsWith("# T\n$line"))
        assertEquals(t.indexOf('\n', 4) + 1, c)
    }

    @Test fun fileLinkHasNoBangAndLabelIsCleaned() {
        assertEquals("[a b.pdf](att:$id)", AttachLogic.embedLine("a [b].pdf", id, true))
    }

    @Test fun writeUnderFillsBlankLineOrAddsOne() {
        val e = "![Photo](att:$id)"
        assertEquals("# T\n$e\nwords\nmore", AttachLogic.writeUnder("# T\n$e\n\nmore", id, "words"))
        assertEquals("# T\n$e\nwords\nmore", AttachLogic.writeUnder("# T\n$e\nmore", id, "words"))
        assertEquals("# T\n$e\nwords", AttachLogic.writeUnder("# T\n$e", id, "words"))
        assertNull(AttachLogic.writeUnder("# T", id, "x"))
    }

    @Test fun removeTakesTheLineOnly() {
        val e = "![Photo](att:$id)"
        assertEquals("# T\nwords", AttachLogic.remove("# T\n$e\nwords", id))
        assertEquals("# T", AttachLogic.remove("# T\n$e", id))
    }

    @Test fun sizes() {
        assertEquals("512 B", AttachLogic.humanSize(512)); assertEquals("3 KB", AttachLogic.humanSize(3072)); assertEquals("2.0 MB", AttachLogic.humanSize(2_097_152))
    }
}

class CollapseMapTest {
    private val id = "01a25d2b-668d-71cd-8727-0f67be22276f"
    private val text = "# T\n![Photo](att:$id)\nafter"

    @Test fun findsLinksAndLabels() {
        val m = CollapseMap.of(text)
        assertEquals(1, m.spans.size)
        assertEquals("Photo", m.spans[0].label)
        assertEquals(4, m.spans[0].start)
    }

    @Test fun offsetsRoundTripOutsideTheLink() {
        val m = CollapseMap.of(text)
        assertEquals(3, m.toDisplay(3)); assertEquals(3, m.toOriginal(3))
        assertEquals(4 + 5, m.toDisplay(m.spans[0].end))
        assertEquals(m.spans[0].end, m.toOriginal(9))
        // the last offset of the note maps both ways
        assertEquals(text.length, m.toOriginal(m.toDisplay(text.length)))
    }

    @Test fun insideTheLinkSnapsToItsEnds() {
        val m = CollapseMap.of(text)
        assertEquals(9, m.toDisplay(10))
        assertEquals(4, m.toOriginal(5)); assertEquals(m.spans[0].end, m.toOriginal(8))
    }

    @Test fun noLinksIsIdentity() {
        val m = CollapseMap.of("plain [x](http://a)")
        assertEquals(7, m.toDisplay(7)); assertEquals(7, m.toOriginal(7))
    }
}
