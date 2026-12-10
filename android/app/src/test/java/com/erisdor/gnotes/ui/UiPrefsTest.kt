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
}
