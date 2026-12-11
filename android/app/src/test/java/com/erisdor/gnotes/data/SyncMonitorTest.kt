package com.erisdor.gnotes.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import com.erisdor.gnotes.model.Note
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SyncMonitorTest {
    private fun line(m: SyncMonitor) = SyncLine.text(m.state.value)

    @Test fun onlineAndReachableShowsNothing() {
        assertNull(line(SyncMonitor()))
    }

    @Test fun offlineSaysSoAndNamesNothingWaitingYet() {
        val m = SyncMonitor(); m.network(false)
        assertEquals("Offline · changes sync when you reconnect", line(m))
    }

    @Test fun serverDownWithNetworkIsTheQuietVariant() {
        val m = SyncMonitor(); m.server(false)
        assertEquals("Can't reach the server", line(m))
        m.server(true)
        assertNull(line(m))
    }

    @Test fun pendingCountFollowsEditorsAndSingularises() {
        val m = SyncMonitor(); m.network(false)
        val a = Any(); val b = Any()
        m.waiting(a, true)
        assertEquals("Offline · 1 change waiting", line(m))
        m.waiting(b, true)
        assertEquals("Offline · 2 changes waiting", line(m))
        m.waiting(b, true)                       // the same editor twice is still one note
        assertEquals(2, m.state.value.waiting)
        m.waiting(a, false)
        assertEquals("Offline · 1 change waiting", line(m))
        m.waiting(b, false)
        assertEquals("Offline · changes sync when you reconnect", line(m))
    }

    @Test fun serverDownCountsWaitingEditsToo() {
        val m = SyncMonitor(); m.server(false); m.waiting(Any(), true)
        assertEquals("Can't reach the server · 1 change waiting", line(m))
    }

    @Test fun waitingEditsAloneStayHiddenWhenEverythingIsReachable() {
        val m = SyncMonitor(); m.waiting(Any(), true)
        assertNull(line(m))
    }

    @Test fun offlineBeatsServerDownAndComingBackForgetsTheOldFailure() {
        val m = SyncMonitor(); m.server(false); m.network(false)
        assertEquals("Offline · changes sync when you reconnect", line(m))
        m.network(true)
        assertNull(line(m))                      // the next call decides again
    }

    @Test fun onlyAFailedConnectionOrGatewayCountsAsUnreachable() {
        assertTrue(SyncMonitor.isUnreachable(Errors.network(java.net.ConnectException())))
        assertTrue(SyncMonitor.isUnreachable(Errors.forStatus(503, null)))
        assertFalse(SyncMonitor.isUnreachable(Errors.forStatus(500, null)))
        assertFalse(SyncMonitor.isUnreachable(Errors.forStatus(404, null)))
        assertFalse(SyncMonitor.isUnreachable(Errors.forStatus(401, null)))
        assertFalse(SyncMonitor.isUnreachable(GnotesException("That doesn't look like a server address.")))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class EditorWaitingTest {
    @Test fun reportsWhileASaveKeepsFailingAndClearsOnSuccess() = runTest {
        var fail = true
        val seen = mutableListOf<Boolean>()
        val e = NoteEditor(this, "n1", load = { Note("n1", text = "a", version = "v1") },
            save = { id, t, _ -> if (fail) throw Errors.network(IOException()) else Note(id, text = t, version = "v2") },
            onWaiting = { seen += it })
        e.open()
        e.edit("ab"); advanceTimeBy(1000)
        assertEquals(listOf(true), seen)
        advanceTimeBy(5000)                      // a retry fails too: still one report
        assertEquals(listOf(true), seen)
        fail = false; advanceUntilIdle()
        assertEquals(listOf(true, false), seen)
    }

    @Test fun aRefusedSaveIsNotWaiting() = runTest {
        val seen = mutableListOf<Boolean>()
        val e = NoteEditor(this, "n1", load = { Note("n1", text = "a", version = "v1") },
            save = { _, _, _ -> throw Errors.forStatus(404, null) }, onWaiting = { seen += it })
        e.open(); e.edit("ab"); advanceUntilIdle()
        assertTrue(seen.isEmpty())
    }
}
