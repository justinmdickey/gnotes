package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlTest {
    @Test fun addsHttpsWhenNoScheme() = assertEquals("https://notes.example.invalid", ServerUrl.normalize("notes.example.invalid"))
    @Test fun keepsHttpAndPort() = assertEquals("http://demo.invalid:8080", ServerUrl.normalize("  http://demo.invalid:8080/ "))
    @Test fun dropsDefaultPort() = assertEquals("https://demo.invalid", ServerUrl.normalize("https://demo.invalid:443"))
    @Test fun keepsProxyPathWithoutTrailingSlash() = assertEquals("https://demo.invalid/notes", ServerUrl.normalize("demo.invalid/notes/"))
    @Test fun dropsQueryAndFragment() = assertEquals("https://demo.invalid", ServerUrl.normalize("https://demo.invalid/?a=1#x"))
    @Test fun rejectsEmptyAndGarbage() {
        assertNull(ServerUrl.normalize(""))
        assertNull(ServerUrl.normalize("   "))
        assertNull(ServerUrl.normalize("not a url"))
        assertNull(ServerUrl.normalize("http://"))
    }
}
