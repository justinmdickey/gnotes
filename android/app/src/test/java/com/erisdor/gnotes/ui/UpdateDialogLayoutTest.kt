package com.erisdor.gnotes.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The update dialog must keep one size: no content animation, fixed-height regions (Justin: it "writes out live and grows"). */
class UpdateDialogLayoutTest {
    private val src = listOf("app/src/main/java", "src/main/java").map { File(it, "com/erisdor/gnotes/ui/UpdateDialog.kt") }.first { it.exists() }.readText()

    @Test fun noContentAnimation() {
        assertFalse(src.contains("animateContentSize")); assertFalse(src.contains("AnimatedContent")); assertFalse(src.contains("AnimatedVisibility"))
    }

    @Test fun regionsHaveFixedSizes() {
        assertTrue(src.contains("MESSAGE_HEIGHT")); assertTrue(src.contains("DETAIL_HEIGHT")); assertTrue(src.contains("Modifier.width(DIALOG_WIDTH)"))
        assertFalse(src.contains("minLines"))
    }
}
