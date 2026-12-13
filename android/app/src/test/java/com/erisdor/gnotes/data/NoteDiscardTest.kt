package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** An untouched new note vanishes when the user leaves it; anything typed, or any older note, stays. */
@OptIn(ExperimentalCoroutinesApi::class)
class NoteDiscardTest {
    private val removed = mutableListOf<String>()
    private val creates = mutableListOf<String>()
    private val saves = mutableListOf<String>()
    private var offline = false

    private fun TestScope.fresh() = NoteEditor(
        this, "draft-1",
        load = { Note("x", text = "", version = "v1") },
        save = { id, t, _ -> saves += "$id:$t"; Note(id, text = t, version = "v2") },
        create = { if (offline) throw GnotesException("offline"); creates += "made"; Note("real-${creates.size}", text = "", version = "v1") },
        remove = { removed += it },
        retryMs = 1000,
    )

    private fun TestScope.existing(text: String = "old") = NoteEditor(
        this, "n1",
        load = { Note("n1", text = text, version = "v1") },
        save = { id, t, _ -> saves += "$id:$t"; Note(id, text = t, version = "v2") },
        remove = { removed += it },
    )

    @Test fun untouchedNewNoteIsDeleted() = runTest {
        val e = fresh(); e.open(); advanceUntilIdle()
        assertTrue(e.discardIfUntouched())
        assertEquals(listOf("real-1"), removed)
    }

    @Test fun typedBodyIsKept() = runTest {
        val e = fresh(); e.open(); advanceUntilIdle()
        e.edit("# Groceries"); advanceUntilIdle()
        assertFalse(e.discardIfUntouched()); assertTrue(removed.isEmpty())
    }

    @Test fun typedThenErasedIsKept() = runTest {
        val e = fresh(); e.open(); advanceUntilIdle()
        e.edit("a"); advanceUntilIdle(); e.edit(""); advanceUntilIdle()
        assertFalse(e.discardIfUntouched()); assertTrue(removed.isEmpty())
    }

    @Test fun existingNoteEmptiedOnPurposeIsKept() = runTest {
        val e = existing(); e.open(); advanceUntilIdle()
        e.edit(""); advanceUntilIdle()
        assertFalse(e.discardIfUntouched()); assertTrue(removed.isEmpty())
    }

    @Test fun existingEmptyNoteOpenedAndLeftIsKept() = runTest {
        val e = existing(""); e.open(); advanceUntilIdle()
        assertFalse(e.discardIfUntouched()); assertTrue(removed.isEmpty())
    }

    @Test fun offlineEmptyDraftIsDroppedAndNeverCreated() = runTest {
        offline = true
        val e = fresh(); e.open(); advanceTimeBy(2500)
        assertTrue(e.discardIfUntouched())
        offline = false; advanceUntilIdle()
        assertTrue(creates.isEmpty()); assertTrue(removed.isEmpty())
    }

    @Test fun comingBackAndTypingMakesTheNoteAgain() = runTest {
        val e = fresh(); e.open(); advanceUntilIdle()
        assertTrue(e.discardIfUntouched())
        e.edit("hello"); advanceUntilIdle()
        assertEquals(2, creates.size); assertEquals(listOf("real-2:hello"), saves)
        assertFalse(e.discardIfUntouched())
    }

    @Test fun failedRemovalKeepsTheNote() = runTest {
        val e = NoteEditor(this, "draft-1", load = { Note("x") }, save = { id, _, _ -> Note(id) },
            create = { Note("real", text = "", version = "v1") }, remove = { throw GnotesException("offline") })
        e.open(); advanceUntilIdle()
        assertFalse(e.discardIfUntouched())
    }
}
