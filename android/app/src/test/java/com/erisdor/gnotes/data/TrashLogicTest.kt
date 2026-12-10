package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TrashLogicTest {
    private val day = 24L * 60 * 60 * 1000
    @Test fun daysLeftRoundsUp() {
        assertEquals(30, TrashLogic.daysLeft(30 * day, 0)); assertEquals(1, TrashLogic.daysLeft(day / 2, 0)); assertEquals(0, TrashLogic.daysLeft(-5, 0))
    }
    @Test fun labels() {
        assertEquals("1 day left", TrashLogic.label(day, 0)); assertEquals("12 days left", TrashLogic.label(12 * day, 0)); assertEquals("Removed today", TrashLogic.label(0, 0))
    }
}
