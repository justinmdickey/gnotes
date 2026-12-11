package com.erisdor.gnotes.ui

import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UiPrefsTest {
    @Test fun themeIsAdwaitaUntilChosenAndRemembered() {
        val ctx = RuntimeEnvironment.getApplication()
        val p = UiPrefs(ctx)
        assertEquals(AppTheme.Adwaita, p.theme.value)
        p.setTheme(AppTheme.Oled)
        assertEquals(AppTheme.Oled, p.theme.value)
        assertEquals(AppTheme.Oled, UiPrefs(ctx).theme.value)
        assertEquals(AppTheme.Adwaita, AppTheme.of("light"))
    }

    @Test fun markdownIsOffUntilChosen() {
        val p = UiPrefs(RuntimeEnvironment.getApplication())
        assertFalse(p.openInMarkdown.value)
        p.setOpenInMarkdown(true)
        assertTrue(UiPrefs(RuntimeEnvironment.getApplication()).openInMarkdown.value)
    }

    @Test fun treeStateSurvivesARestart() {
        val ctx = RuntimeEnvironment.getApplication()
        val p = UiPrefs(ctx)
        assertTrue(p.treeView); assertTrue(p.treeExpanded.isEmpty()); assertEquals(com.erisdor.gnotes.data.TreeSort.Name, p.treeSort)
        p.treeExpanded = setOf("a", "b"); p.treeSort = com.erisdor.gnotes.data.TreeSort.Modified; p.treeView = false; p.treeFocus = "b"
        val q = UiPrefs(ctx)
        assertEquals(setOf("a", "b"), q.treeExpanded); assertEquals(com.erisdor.gnotes.data.TreeSort.Modified, q.treeSort)
        assertFalse(q.treeView); assertEquals("b", q.treeFocus)
        q.treeExpanded = emptySet(); assertTrue(UiPrefs(ctx).treeExpanded.isEmpty())
    }
}
