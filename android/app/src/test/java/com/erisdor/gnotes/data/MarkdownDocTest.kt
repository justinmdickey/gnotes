package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownDocTest {
    internal val note = """
        # Title

        First line
        second line

        - one
          - nested
        1. step
        - [ ] open @2026-12-24
        - [x] done

        > quoted
        > again

        ```kotlin
        val x = 1
        ```

        ---

        | Item | Qty |
        | --- | ---: |
        | Rice | 2 |
        | Oil |

        ![Photo](att:01234567-89ab-cdef-0123-456789abcdef)
        [report.pdf](att:01234567-89ab-cdef-0123-456789abcdef)
    """.trimIndent()

    @Test fun blocksInOrder() {
        val b = MarkdownDoc.parse(note)
        assertEquals(
            listOf("Heading", "Paragraph", "Item", "Item", "Item", "Item", "Item", "Quote", "Code", "Rule", "Table", "Embed", "Embed"),
            b.map { it::class.simpleName },
        )
        assertEquals("First line\nsecond line", (b[1] as MdBlock.Paragraph).text)
        assertEquals(1, (b[3] as MdBlock.Item).depth)
        assertEquals("1", (b[4] as MdBlock.Item).number)
        assertEquals("quoted\nagain", (b[7] as MdBlock.Quote).text)
        val code = b[8] as MdBlock.Code
        assertEquals("kotlin", code.lang); assertEquals("val x = 1", code.code)
        val t = b[10] as MdBlock.Table
        assertEquals(listOf("Item", "Qty"), t.header)
        assertEquals(listOf(MdBlock.Table.Align.Start, MdBlock.Table.Align.End), t.align)
        assertEquals(listOf(listOf("Rice", "2"), listOf("Oil", "")), t.rows)
        assertTrue((b[11] as MdBlock.Embed).image); assertTrue(!(b[12] as MdBlock.Embed).image)
    }

    @Test fun everyBlockKnowsWhereItIsInTheNote() {
        for (b in MarkdownDoc.parse(note)) {
            assertTrue(b.start in 0..b.end && b.end <= note.length)
            assertTrue("starts a line", b.start == 0 || note[b.start - 1] == '\n')
            assertTrue("ends a line", b.end == note.length || note[b.end] == '\n')
        }
    }

    @Test fun aBoxOffsetTicksThatBoxInTheText() {
        val open = MarkdownDoc.parse(note).filterIsInstance<MdBlock.Item>().first { it.kind == MdBlock.Item.Kind.Open }
        assertEquals('[', note[open.box])
        val after = MarkdownEdit.toggleCheckboxAt(note, open.box + 1)!!.text
        assertTrue(after.contains("- [x] open @2026-12-24"))
        assertEquals(2, MarkdownDoc.parse(after).count { it is MdBlock.Item && it.kind == MdBlock.Item.Kind.Done })
    }

    @Test fun anUnclosedFenceRunsToTheEnd() {
        val b = MarkdownDoc.parse("```\na\nb")
        assertEquals("a\nb", (b.single() as MdBlock.Code).code)
    }

    @Test fun barsWithoutASeparatorLineAreNotATable() =
        assertEquals("Paragraph", MarkdownDoc.parse("a | b\nc | d").single()::class.simpleName)

    @Test fun inlineMarksAreTakenOutAndRemembered() {
        val i = MdInline.parse("A **bold *both*** `co**de` [site](https://example.org/x) https://example.org. [[Pantry]] #home/garden ~~gone~~ @2026-12-24 14:30")
        assertEquals("A bold both co**de site https://example.org. Pantry #home/garden gone 2026-12-24 14:30", i.text)
        fun of(k: MdInline.Kind) = i.spans.filter { it.kind == k }.map { i.text.substring(it.start, it.end) to it.target }
        assertEquals(listOf("bold both" to ""), of(MdInline.Kind.Bold))
        assertEquals(listOf("both" to ""), of(MdInline.Kind.Italic))
        assertEquals(listOf("co**de" to ""), of(MdInline.Kind.Code))
        assertEquals(listOf("site" to "https://example.org/x", "https://example.org" to "https://example.org"), of(MdInline.Kind.Link))
        assertEquals(listOf("Pantry" to "Pantry"), of(MdInline.Kind.Wiki))
        assertEquals(listOf("#home/garden" to "home/garden"), of(MdInline.Kind.Tag))
        assertEquals(listOf("gone" to ""), of(MdInline.Kind.Strike))
        assertEquals(1, of(MdInline.Kind.Due).size)
    }

    @Test fun plainTextAndLoneMarksAreLeftAlone() {
        assertEquals("2 * 3 * 4 and snake_case_name and a#b", MdInline.parse("2 * 3 * 4 and snake_case_name and a#b").text)
        assertTrue(MdInline.parse("2 * 3 * 4 and snake_case_name and a#b").spans.isEmpty())
    }
}
