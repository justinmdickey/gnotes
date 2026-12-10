package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchActionTest {
    @Test fun shortcutsMapToActions() {
        assertEquals(LaunchAction.NewNote, LaunchActions.from(LaunchActions.NEW_NOTE, null, null, null, emptyList()))
        assertEquals(LaunchAction.Today, LaunchActions.from(LaunchActions.TODAY, null, null, null, emptyList()))
        assertNull(LaunchActions.from("android.intent.action.MAIN", null, null, null, emptyList()))
    }

    @Test fun sharedTextAndPictures() {
        val t = LaunchActions.from("android.intent.action.SEND", "text/plain", " Page ", " https://example.org ", emptyList())
        assertEquals(LaunchAction.Share("Page", "https://example.org", emptyList()), t)
        val p = LaunchActions.from("android.intent.action.SEND_MULTIPLE", "image/*", null, null, listOf("content://a", "content://b"))
        assertEquals(2, (p as LaunchAction.Share).images.size)
        // addresses of other types are ignored, and nothing at all is nothing to do
        assertNull(LaunchActions.from("android.intent.action.SEND", "application/pdf", null, null, listOf("content://a")))
    }

    @Test fun noteTextPutsTheSubjectFirst() {
        assertEquals("Page\n\nhttps://x.org", LaunchActions.noteText("Page", "https://x.org", 0))
        assertEquals("Page and more", LaunchActions.noteText("Page", "Page and more", 0))
        assertEquals("just words", LaunchActions.noteText("", "just words", 0))
        assertEquals("Shared photo", LaunchActions.noteText("", "", 1))
        assertEquals("Shared photos", LaunchActions.noteText("", "", 3))
    }

    @Test fun embedsGoUnderTheText() {
        assertEquals("Shared photo\n\n![Photo](att:1)\n![Photo](att:2)", LaunchActions.withEmbeds("Shared photo\n", listOf("![Photo](att:1)", "![Photo](att:2)")))
        assertEquals("same", LaunchActions.withEmbeds("same", emptyList()))
    }
}
