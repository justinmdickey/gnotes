package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NoteEditorTest {
    private val saves = mutableListOf<Triple<String, String, String>>()
    private var serverText = "# Hi"
    private var failNext = false
    private var mergeInto: String? = null

    private fun TestScope.editor(role: String = "owner") = NoteEditor(
        this, "n1",
        load = { Note("n1", text = serverText, version = "v1", role = role) },
        save = { id, text, version ->
            if (failNext) { failNext = false; throw GnotesException("offline") }
            saves += Triple(id, text, version)
            Note(id, text = mergeInto ?: text, version = "v${saves.size + 1}")
        },
    )

    @Test fun loadsTextAndRole() = runTest {
        val e = editor(); e.open()
        assertEquals("# Hi", e.state.value.text); assertTrue(e.state.value.canEdit); assertFalse(e.state.value.loading)
    }

    @Test fun savesOnceAfterTypingStops() = runTest {
        val e = editor(); e.open()
        e.edit("# Hi a"); advanceTimeBy(300); e.edit("# Hi ab"); advanceTimeBy(300)
        assertTrue(saves.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(Triple("n1", "# Hi ab", "v1")), saves)
        assertFalse(e.state.value.dirty)
    }

    @Test fun nextSaveSendsTheNewVersion() = runTest {
        val e = editor(); e.open()
        e.edit("one"); advanceUntilIdle(); e.edit("two"); advanceUntilIdle()
        assertEquals(listOf("v1", "v2"), saves.map { it.third })
    }

    @Test fun adoptsServerMergeWhenNothingTypedMeanwhile() = runTest {
        val e = editor(); e.open(); val rev = e.state.value.revision
        mergeInto = "one\nfrom elsewhere"
        e.edit("one"); advanceUntilIdle()
        assertEquals("one\nfrom elsewhere", e.state.value.text)
        assertEquals(rev + 1, e.state.value.revision)
    }

    @Test fun readOnlyNoteNeverSaves() = runTest {
        val e = editor("viewer"); e.open()
        e.edit("sneaky"); advanceUntilIdle()
        assertTrue(saves.isEmpty()); assertFalse(e.state.value.canEdit); assertEquals("# Hi", e.state.value.text)
    }

    @Test fun failedSaveKeepsTextAndRetries() = runTest {
        val e = editor(); e.open()
        failNext = true
        e.edit("keep me"); advanceTimeBy(1000)
        assertTrue(e.state.value.saveFailed); assertTrue(e.state.value.dirty); assertEquals("keep me", e.state.value.text)
        advanceUntilIdle()
        assertEquals("keep me", saves.single().second); assertFalse(e.state.value.saveFailed)
    }

    @Test fun flushSavesAtOnce() = runTest {
        val e = editor(); e.open()
        e.edit("now"); e.flush(); advanceTimeBy(1)
        assertEquals(1, saves.size)
    }

    @Test fun loadFailureIsShown() = runTest {
        val e = NoteEditor(this, "n1", load = { throw GnotesException("That is gone or not shared with you.") }, save = { _, _, _ -> error("no") })
        e.open()
        assertEquals("That is gone or not shared with you.", e.state.value.error)
    }

    private var liveVersion = "v1"
    private fun TestScope.liveEditor() = NoteEditor(
        this, "n1", load = { Note("n1", text = serverText, version = liveVersion) },
        save = { id, text, _ -> serverText = text; Note(id, text = text, version = "v9") },
    )

    @Test fun pollTakesEditsMadeElsewhereWhileClean() = runTest {
        val e = liveEditor(); e.open(); val rev = e.state.value.revision
        serverText = "# Hi\nedited on the web"; liveVersion = "v2"
        e.poll()
        assertEquals("# Hi\nedited on the web", e.state.value.text); assertEquals(rev + 1, e.state.value.revision)
    }

    @Test fun pollNeverOverwritesUnsavedTyping() = runTest {
        val e = liveEditor(); e.open()
        e.edit("typing now")
        serverText = "other"; liveVersion = "v2"
        e.poll()
        assertEquals("typing now", e.state.value.text)
    }

    @Test fun pollWithNoChangeKeepsTheRevision() = runTest {
        val e = liveEditor(); e.open(); val rev = e.state.value.revision
        e.poll()
        assertEquals(rev, e.state.value.revision)
    }
}
