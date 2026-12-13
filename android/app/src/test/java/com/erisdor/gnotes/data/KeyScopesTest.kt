package com.erisdor.gnotes.data

import com.erisdor.gnotes.ui.settings.KeyScopes
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyScopesTest {
    @Test fun labelsAndFallback() {
        assertEquals("Add only", KeyScopes.label("add")); assertEquals("odd", KeyScopes.label("odd"))
        assertEquals(listOf("read", "add", "write"), KeyScopes.all.map { it.first })
    }
}
