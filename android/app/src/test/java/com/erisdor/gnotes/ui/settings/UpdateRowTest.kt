package com.erisdor.gnotes.ui.settings

import com.erisdor.gnotes.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRowTest {
    @Test fun idleSaysCheck() { assertEquals("Check for updates", updateTitle(UpdateState.Idle)); assertEquals(null, updateSummary(UpdateState.Idle)) }
    @Test fun checkingDisablesTheRow() { assertFalse(updateEnabled(UpdateState.Checking)); assertEquals("Checking…", updateSummary(UpdateState.Checking)) }
    @Test fun needsTokenIsAnErrorAndShowsTheTokenRow() {
        assertTrue(updateIsError(UpdateState.NeedsToken(false))); assertTrue(showUpdateToken(UpdateState.NeedsToken(false), false)); assertFalse(updateEnabled(UpdateState.NeedsToken(false)))
    }
    @Test fun tokenRowHidesWithoutNeedOrToken() { assertFalse(showUpdateToken(UpdateState.Idle, false)); assertTrue(showUpdateToken(UpdateState.Idle, true)) }
}
