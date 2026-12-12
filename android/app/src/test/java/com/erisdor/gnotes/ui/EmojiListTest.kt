package com.erisdor.gnotes.ui

import com.erisdor.gnotes.data.BlockDoc
import com.erisdor.gnotes.data.CrossSel
import com.erisdor.gnotes.data.EmojiList
import com.erisdor.gnotes.data.SelPos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EmojiListTest {
    @Test fun theListHasCommonEmojiFoundByName() {
        val all = EmojiList.all
        assertTrue("only ${all.size}", all.size > 500)
        assertTrue(EmojiList.search(all, "grinning").any { it.text == "😀" })
        assertTrue(EmojiList.search(all, "taco").any { it.text == "🌮" })
        assertTrue(EmojiList.search(all, "face smiling").isNotEmpty())
        assertTrue(EmojiList.search(all, "zzzzqq").isEmpty())
        assertEquals(all, EmojiList.search(all, "  "))
        assertTrue(all.none { it.text.codePointAt(0) in 0x1F3FB..0x1F3FF })
    }

    @Test fun anEmojiIsTypedAtTheCaretAndSavesAsPlainText() {
        val d = BlockDoc.parse("- hello world")
        val op = CrossSel.replace(d, SelPos(0, 5), SelPos(0, 5), "🌮")!!
        assertEquals("- hello🌮 world", op.doc.markdown())
        assertEquals("- hello🌮 world", BlockDoc.parse(op.doc.markdown()).markdown())
    }
}
