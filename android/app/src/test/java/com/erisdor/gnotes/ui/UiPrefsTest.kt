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
    @Test fun dynamicColorIsOffUntilChosenAndRemembered() {
        val ctx = RuntimeEnvironment.getApplication()
        val p = UiPrefs(ctx)
        assertFalse(p.dynamicColor.value)
        p.setDynamicColor(true)
        assertTrue(p.dynamicColor.value)
        assertTrue(UiPrefs(ctx).dynamicColor.value)
        assertEquals(false, UiPrefs.dynamicSupported(30)); assertEquals(true, UiPrefs.dynamicSupported(31))
    }
}
