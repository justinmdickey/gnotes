package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.SlashMenu.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlashMenuTest {
    private fun labels(typed: String, ai: Boolean = true) = SlashMenu.filter(typed, ai).map { it.item }

    @Test fun opensAtLineStartAndAfterASpaceOnly() {
        assertEquals(SlashMenu.Query(0, ""), SlashMenu.query("/", 1))
        assertEquals(SlashMenu.Query(6, "he"), SlashMenu.query("hello /he", 9))
        assertEquals(SlashMenu.Query(2, "to"), SlashMenu.query("a\n/to", 5))
        assertNull(SlashMenu.query("and/or", 6))
        assertNull(SlashMenu.query("https://x.io", 8))
        assertNull(SlashMenu.query("hello", 5))
    }

    @Test fun backspacingPastTheSlashClosesIt() {
        assertNull(SlashMenu.query("hello ", 6))
        assertNull(SlashMenu.query("/he llo wor", 11))
    }

    @Test fun neverOpensInCode() {
        assertNull(SlashMenu.query("```\n/", 5))
        assertNull(SlashMenu.query("use `a /", 8))
        assertEquals(SlashMenu.Query(8, ""), SlashMenu.query("```\n```\n/", 9))
    }

    @Test fun emptyQueryListsEverythingInOrder() {
        assertEquals(Item.entries.toList(), labels(""))
        assertEquals(Item.entries.filter { it.section != SlashMenu.Section.Ai }, labels("", ai = false))
    }

    @Test fun typingNarrowsByNameAndAlias() {
        assertEquals(Item.Heading, labels("he").first())
        assertTrue(Item.Subheading in labels("he"))
        assertEquals(listOf(Item.Title), labels("h1"))
        assertEquals(listOf(Item.Checklist), labels("todo"))
        assertEquals(Item.Bullets, labels("bul").first())
        assertEquals(listOf(Item.Tidy), labels("clean"))
        assertEquals(Item.Prompt, labels("ai").first())
        assertEquals("todo", SlashMenu.filter("todo", true).first().via)
        assertTrue(labels("zzz").isEmpty())
    }

    @Test fun aiItemsHiddenWhenAiIsOff() {
        assertTrue(labels("tidy", ai = false).isEmpty())
        assertTrue(labels("prompt", ai = false).isEmpty())
    }

    @Test fun pickingRemovesTheSlashTextThenAppliesTheStyle() {
        val text = "intro\n/he"
        val q = SlashMenu.query(text, text.length)!!
        val removed = SlashMenu.remove(Edit(text, text.length), q)
        assertEquals("intro\n", removed.text)
        assertEquals("intro\n## ", SlashMenu.apply(removed, Item.Heading)!!.text)
        assertEquals("intro\n- [ ] ", SlashMenu.apply(removed, Item.Checklist)!!.text)
        assertEquals("intro\n> ", SlashMenu.apply(removed, Item.Quote)!!.text)
        assertEquals("intro\n1. ", SlashMenu.apply(removed, Item.Numbers)!!.text)
        assertNull(SlashMenu.apply(removed, Item.Photo))
        assertNull(SlashMenu.apply(removed, Item.Tidy))
    }

    @Test fun codeBlockAndTableInsertMarkdown() {
        val r = SlashMenu.apply(Edit("", 0), Item.Code)!!
        assertEquals("```\n\n```", r.text); assertEquals(4, r.start)
        assertTrue(SlashMenu.apply(Edit("", 0), Item.Table)!!.text.startsWith("| Column 1 |"))
    }
}
