package com.erisdor.gnotes.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeModeTest {
    @Test fun storedNamesRoundTrip() { for (m in ThemeMode.entries) assertEquals(m, ThemeMode.of(m.name)) }
    @Test fun oldThemesMigrateToDark() {
        for (old in listOf("Adwaita", "Oled", "light", "", null)) assertEquals(ThemeMode.Dark, ThemeMode.of(old))
    }
}
