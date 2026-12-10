package com.erisdor.gnotes.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullingTest {
    @Test fun indicatorFollowsThePullAndNothingElse() = runBlocking {
        val p = Pulling()
        assertFalse("a list that opens or a tab switch never pulls", p.active)
        var during = false
        p.run { during = p.active }
        assertTrue("the person's pull shows it", during)
        assertFalse("and it goes when the refresh ends", p.active)
    }

    @Test fun indicatorGoesEvenWhenTheRefreshFails() = runBlocking {
        val p = Pulling()
        try { p.run { throw IllegalStateException("offline") } } catch (_: IllegalStateException) {}
        assertEquals(false, p.active)
    }
}
