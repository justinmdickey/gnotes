package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.MarkdownEdit.Target
import org.junit.Assert.*
import org.junit.Test

class MarkdownEditTest {
    @Test fun wrapsUnwrapsAndPairsInline() {
        assertEquals(Edit("a **bc** d", 4, 6), MarkdownEdit.toggleInline(Edit("a bc d", 2, 4), "**"))
        assertEquals(Edit("a bc d", 2, 4), MarkdownEdit.toggleInline(Edit("a **bc** d", 4, 6), "**"))
        assertEquals(Edit("a bc d", 2, 4), MarkdownEdit.toggleInline(Edit("a **bc** d", 2, 8), "**"))
        assertEquals(Edit("a **** d", 4, 4), MarkdownEdit.toggleInline(Edit("a  d", 2, 2), "**"))
    }

    @Test fun blockPrefixesReplaceEachOtherAndToggleOff() {
        assertEquals("- [ ] milk", MarkdownEdit.setBlock(Edit("milk", 4), "- [ ] ").text)
        assertEquals("# milk", MarkdownEdit.setBlock(Edit("- [ ] milk", 3), "# ").text)
        assertEquals("milk", MarkdownEdit.setBlock(Edit("# milk", 2), "# ").text)
        assertEquals("milk", MarkdownEdit.setBlock(Edit("- [x] milk", 5), "").text)
    }

    @Test fun blockAppliesToEverySelectedLineAndNumbersCountUp() {
        assertEquals("1. a\n2. b\n3. c", MarkdownEdit.setBlock(Edit("a\nb\nc", 0, 5), "1. ").text)
        assertEquals("- a\n- b", MarkdownEdit.setBlock(Edit("a\nb", 0, 3), "- ").text)
    }

    @Test fun enterContinuesLists() {
        fun enter(t: String, at: Int) = MarkdownEdit.afterEnter(Edit(t, at), Edit(t.substring(0, at) + "\n" + t.substring(at), at + 1))
        assertEquals(Edit("- a\n- ", 6), enter("- a", 3))
        assertEquals(Edit("- [x] a\n- [ ] ", 14), enter("- [x] a", 7))
        assertEquals(Edit("1. a\n2. ", 8), enter("1. a", 4))
        assertEquals(Edit("  - a\n  - ", 10), enter("  - a", 5))
    }

    @Test fun enterOnAnEmptyItemEndsTheList() {
        assertEquals(Edit("- a\n", 4), MarkdownEdit.afterEnter(Edit("- a\n- ", 6), Edit("- a\n- \n", 7)))
    }

    @Test fun enterInPlainTextOrHeadingIsLeftAlone() {
        val after = Edit("hello\n", 6)
        assertSame(after, MarkdownEdit.afterEnter(Edit("hello", 5), after))
        val h = Edit("# Title\n", 8)
        assertSame(h, MarkdownEdit.afterEnter(Edit("# Title", 7), h))
    }

    @Test fun tapOnTheBoxTicksIt() {
        assertEquals("- [x] milk", MarkdownEdit.toggleCheckboxAt("- [ ] milk", 3)!!.text)
        assertEquals("- [ ] milk", MarkdownEdit.toggleCheckboxAt("- [x] milk", 4)!!.text)
        assertNull(MarkdownEdit.toggleCheckboxAt("- [ ] milk", 8))
        assertNull(MarkdownEdit.toggleCheckboxAt("just text", 2))
    }

    @Test fun indentOnlyListLines() {
        assertEquals("  - a", MarkdownEdit.indent(Edit("- a", 0), 1).text)
        assertEquals("- a", MarkdownEdit.indent(Edit("  - a", 3), -1).text)
        assertEquals("plain", MarkdownEdit.indent(Edit("plain", 0), 1).text)
    }

    @Test fun dueDateGoesOnTheLine() {
        assertEquals("- [ ] a @2026-12-10", MarkdownEdit.setDue(Edit("- [ ] a", 3), "2026-12-10").text)
        assertEquals("- [ ] a", MarkdownEdit.setDue(Edit("- [ ] a @2026-12-10", 3), null).text)
    }

    @Test fun whatTheCursorIsInside() {
        assertEquals(Target.Wiki("Pantry"), MarkdownEdit.targetAt("see [[Pantry]] ok", 8))
        assertEquals(Target.Url("https://x.org/a"), MarkdownEdit.targetAt("go https://x.org/a. now", 8))
        assertEquals(Target.Tag("home/garden"), MarkdownEdit.targetAt("a #home/garden b", 5))
        assertNull(MarkdownEdit.targetAt("nothing here", 3))
        assertNull(MarkdownEdit.targetAt("issue#12", 7))
    }

    private val att = "![pic](att:11111111-2222-3333-4444-555555555555)"

    @Test fun typedPlainTextIsTakenAsTyped() {
        assertEquals(Edit("hello!", 6), MarkdownEdit.typed(Edit("hello", 5), Edit("hello!", 6)))
    }

    @Test fun typedEnterContinuesAList() {
        assertEquals(Edit("- one\n- ", 8), MarkdownEdit.typed(Edit("- one", 5), Edit("- one\n", 6)))
    }

    @Test fun typedInsideAnAttachmentLinkLandsAfterIt() {
        val before = "a$att b"
        val r = MarkdownEdit.typed(Edit(before, 5), Edit(before.substring(0, 5) + "X" + before.substring(5), 6))
        assertEquals("a${att}X b", r.text)
        assertEquals(1 + att.length + 1, r.start)
    }

    @Test fun typedBackspaceInsideALinkRemovesAllOfIt() {
        val before = "a$att b"
        val r = MarkdownEdit.typed(Edit(before, 1 + att.length), Edit(before.removeRange(att.length, att.length + 1), att.length))
        assertEquals("a b", r.text)
    }

    @Test fun typedUrlPastedOverSelectedTextBecomesALink() {
        // "docs" selected in "see docs here", a URL pasted over it: "see [docs](url) here", caret after the link.
        val r = MarkdownEdit.typed(Edit("see docs here", 4, 8), Edit("see https://example.com here", 4, 25))
        assertEquals("see [docs](https://example.com) here", r.text)
        assertEquals(5 + "[docs](https://example.com)".length, r.start)
    }

    @Test fun typedSelectionInsideALinkSnapsToItsEnds() {
        val t = "a$att b"
        assertEquals(1 + att.length, MarkdownEdit.typed(Edit(t, 0), Edit(t, 1 + att.length - 2)).start)
    }
}
