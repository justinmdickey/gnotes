package com.erisdor.gnotes.ui

import com.erisdor.gnotes.ui.nav.NavStack
import com.erisdor.gnotes.ui.nav.Routes
import com.erisdor.gnotes.ui.nav.Tab
import org.junit.Assert.*
import org.junit.Test

class NavTest {
    @Test fun tabTapResetsTheStack() {
        val s = NavStack().push(Routes.folder("a")).push(Routes.note("n")).switchTo(Tab.Shared)
        assertEquals(listOf("shared"), s.items)
    }

    @Test fun openingANoteOverANoteReplacesIt() {
        val s = NavStack().push("f:a").openNote("1").openNote("2")
        assertEquals(listOf("notes", "f:a", "n:2"), s.items)
        assertEquals(listOf("notes", "f:a"), s.pop().items)
    }

    @Test fun backNeverEmptiesTheStack() = assertEquals(listOf("notes"), NavStack().pop().items)

    @Test fun roundTripsThroughText() {
        val s = NavStack().push("tag:home/garden").openNote("x")
        assertEquals(s, NavStack.decode(s.encode()))
        assertEquals(NavStack(), NavStack.decode(""))
    }

    @Test fun tabsOfRoutes() {
        assertEquals(Tab.Notes, Routes.tabOf("f:1")); assertEquals(Tab.Shared, Routes.tabOf("f:1", sharedFolder = true))
        assertEquals(Tab.Notes, Routes.tabOf(Routes.TRASH)); assertEquals(Tab.Tasks, Routes.tabOf(Routes.TASKS))
        assertNull(Routes.tabOf("settings")); assertNull(Routes.tabOf("n:1"))
    }

    @Test fun pushingTheSameRouteTwiceIsOnce() = assertEquals(2, NavStack().push("recent").push("recent").items.size)
}
