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
    @Test fun themeIsDarkGoldUntilChosenAndRemembered() {
        val ctx = RuntimeEnvironment.getApplication()
        val p = UiPrefs(ctx)
        assertEquals(ThemeMode.Dark, p.theme.value)
        assertEquals(AccentColor.DEFAULT, p.accent.value)
        p.setTheme(ThemeMode.Light); p.setAccent(AccentColor.SWATCHES.first { it.first == "Blue" }.second)
        assertEquals(ThemeMode.Light, UiPrefs(ctx).theme.value)
        assertEquals(AccentColor.byName("Blue"), UiPrefs(ctx).accent.value)
    }

    @Test fun oldThemeValuesMigrateAndUnknownAccentIsGold() {
        val ctx = RuntimeEnvironment.getApplication()
        val sp = ctx.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
        sp.edit().putString("theme", "Adwaita").putString("accent", "Chartreuse").commit()
        val p = UiPrefs(ctx)
        assertEquals(ThemeMode.Dark, p.theme.value)
        assertEquals(AccentColor.DEFAULT, p.accent.value)
        assertEquals("Dark", sp.getString("theme", null))
        sp.edit().putString("theme", "Oled").commit()
        assertEquals(ThemeMode.Dark, UiPrefs(ctx).theme.value)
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

    @Test fun hapticsAreOnUntilSwitchedOffAndRemembered() {
        val ctx = RuntimeEnvironment.getApplication()
        val p = UiPrefs(ctx)
        assertTrue(p.haptics.value)
        p.setHaptics(false)
        assertFalse(p.haptics.value); assertFalse(UiPrefs(ctx).haptics.value)
        p.setHaptics(true); assertTrue(UiPrefs(ctx).haptics.value)
    }
}
