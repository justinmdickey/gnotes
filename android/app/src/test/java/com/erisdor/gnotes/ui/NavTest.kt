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

    @Test fun eachPlaceKeepsItsOwnStack() {
        val inFolder = NavStack().push(Routes.folder("a"))
        val back = inFolder.switchTo(Tab.Tasks).switchTo(Tab.Notes)
        assertEquals(listOf("notes", "f:a"), back.items)
        assertEquals(Tab.Notes, back.tab)
        // a second tap on the place already showing goes to its top
        assertEquals(listOf("notes"), back.switchTo(Tab.Notes).items)
    }

    @Test fun backFromAnotherPlacesTopGoesToNotesThenStops() {
        val tasks = NavStack().push("f:a").switchTo(Tab.Tasks)
        assertEquals(true, tasks.canPop)
        val notes = tasks.pop()
        assertEquals(listOf("notes", "f:a"), notes.items)
        assertEquals(false, NavStack().canPop)
    }

    @Test fun settingsSitsOnThePlaceItWasOpenedFrom() {
        val s = NavStack().switchTo(Tab.Tasks).push(Routes.SETTINGS)
        assertEquals(Tab.Tasks, s.tab)
        assertEquals(listOf("tasks"), s.pop().items)
    }

    @Test fun parkedStacksSurviveText() {
        val s = NavStack().push("f:a").switchTo(Tab.Shared).push("f:b").openNote("n1")
        assertEquals(s, NavStack.decode(s.encode()))
        assertEquals(true, s.holds("f:a")); assertEquals(false, s.holds("f:zzz"))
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

class ViewRouteTest {
    @Test fun viewRoutesLiveUnderNotesAndReplaceInPlace() {
        assertTrue(Routes.isView(Routes.view("abc"))); assertEquals("abc", Routes.viewId("v:abc"))
        assertEquals(Tab.Notes, Routes.tabOf(Routes.view("abc")))
        val s = NavStack().push(Routes.NEW_VIEW).replaceTop(Routes.view("abc"))
        assertEquals(listOf(Routes.NOTES, "v:abc"), s.items)
    }
}
