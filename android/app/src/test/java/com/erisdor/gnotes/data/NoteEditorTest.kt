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

@OptIn(ExperimentalCoroutinesApi::class)
class NoteEditorPropsTest {
    private val book = com.erisdor.gnotes.model.TypeRef("t1", "Book", "book")
    private fun pv(id: String, name: String, kind: String, v: kotlinx.serialization.json.JsonElement? = null) = com.erisdor.gnotes.model.PropertyValue(id, name, kind, v)
    private val sent = mutableListOf<Any>()
    private var failProps = false
    private var serverProps = listOf(pv("a", "Author", "text"), pv("r", "Rating", "rating"))

    private fun TestScope.editor() = NoteEditor(
        this, "n1",
        load = { Note("n1", text = "# Hi", version = "v1", type = book, properties = serverProps) },
        save = { id, text, _ -> Note(id, text = text, version = "v2") },
        saveType = { _, t -> sent += "type:$t"; Note("n1", version = "v1", type = t?.let { book }, properties = serverProps) },
        saveProps = { _, p ->
            if (failProps) throw GnotesException("Rating takes a number from 1 to 5")
            sent += p
            serverProps = serverProps.map { if (it.id in p) it.copy(value = p[it.id]) else it }
            Note("n1", version = "v1", type = book, properties = serverProps)
        },
    )

    @Test fun openingReadsTypeAndProperties() = runTest {
        val e = editor(); e.open()
        assertEquals("Book", e.state.value.type?.name); assertEquals(2, e.state.value.properties.size)
    }

    @Test fun aChangeShowsAtOnceAndGoesToTheServerByPropertyId() = runTest {
        val e = editor(); e.open()
        val ch = PropsLogic.setRating(e.state.value.properties[1], 4)!!
        e.setProperty(ch)
        assertEquals(4, PropsLogic.rating(e.state.value.properties[1]))
        advanceUntilIdle()
        assertEquals(listOf<Any>(mapOf("r" to kotlinx.serialization.json.JsonPrimitive(4))), sent)
        assertEquals(4, PropsLogic.rating(e.state.value.properties[1]))
    }

    @Test fun aRefusedChangeShowsTheServersWordsAndPutsTheOldValueBack() = runTest {
        val e = editor(); e.open()
        failProps = true
        e.setProperty(PropsLogic.setRating(e.state.value.properties[1], 4)!!)
        advanceUntilIdle()
        assertEquals("Rating takes a number from 1 to 5", e.state.value.propsError)
        assertEquals(0, PropsLogic.rating(e.state.value.properties[1]))
        e.clearPropsError(); assertNull(e.state.value.propsError)
    }

    @Test fun aViewerCannotChangeAnything() = runTest {
        val e = NoteEditor(this, "n1", load = { Note("n1", role = "viewer", type = book, properties = serverProps) }, save = { _, _, _ -> error("no") },
            saveProps = { _, _ -> error("no") })
        e.open(); e.setProperty(PropsLogic.setRating(e.state.value.properties[1], 4)!!); e.setType(null, null); advanceUntilIdle()
        assertEquals(0, PropsLogic.rating(e.state.value.properties[1])); assertEquals("Book", e.state.value.type?.name)
    }

    @Test fun takingTheTypeOffClearsTheGridAtOnce() = runTest {
        val e = editor(); e.open()
        e.setType(null, null)
        assertNull(e.state.value.type); assertTrue(e.state.value.properties.isEmpty())
        advanceUntilIdle(); assertEquals(listOf<Any>("type:null"), sent)
    }

    @Test fun pollingPicksUpPropertyChangesFromElsewhereButNotWhileOneIsPending() = runTest {
        val e = editor(); e.open()
        serverProps = serverProps.map { if (it.id == "a") it.copy(value = kotlinx.serialization.json.JsonPrimitive("Someone")) else it }
        e.poll()
        assertEquals("Someone", PropsLogic.text(e.state.value.properties[0]))
    }
}
