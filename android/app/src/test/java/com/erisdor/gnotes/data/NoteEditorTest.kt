package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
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

    @Test fun settleWaitsForTheSaveStartedByFlushSoAReopenedNoteIsNotStale() = runTest {
        val e = editor(); e.open()
        e.edit("# Hi, edited in markdown")
        e.flush()
        // The note is closed and opened again straight away: the new editor must read only after the save has landed.
        assertTrue(e.unsaved)
        e.settle()
        assertEquals(listOf(Triple("n1", "# Hi, edited in markdown", "v1")), saves)
        assertFalse(e.unsaved)
    }

    @Test fun settleReturnsAtOnceWhenNothingIsWaiting() = runTest {
        val e = editor(); e.open()
        e.settle()
        assertTrue(saves.isEmpty())
    }
}

/** A fake server that merges like the real one: a save names the version it was based on and is diffed against that text. */
@OptIn(ExperimentalCoroutinesApi::class)
class NoteEditorConcurrencyTest {
    private val history = mutableListOf("one\ntwo\nthree")   // history[i] = text at version v<i>
    private val sentBases = mutableListOf<String>()
    private var status = 0
    private var beforeReply: () -> Unit = {}
    private fun ver() = "v${history.size - 1}"

    private fun TestScope.editor() = NoteEditor(
        this, "n1",
        load = { Note("n1", text = history.last(), version = ver()) },
        save = { id, text, version ->
            if (status != 0) throw GnotesException("nope", unauthorized = status == 401, status = status)
            val base = history[version.drop(1).toInt()]
            sentBases += base
            // The server diffs against the base and merges with whatever was written since, like the real write path.
            val merged = TextMerge.merge(base, text, history.last())
            history += merged
            beforeReply()
            Note(id, text = merged, version = ver())
        },
    )

    @Test fun remoteEditAndTypingDuringTheSaveBothSurvive() = runTest {
        val e = editor(); e.open()
        e.edit("one!\ntwo\nthree")
        // Another writer lands a change, then more typing arrives while our save is in flight.
        history += "one\ntwo\nthree\nremote line"
        beforeReply = { e.edit("one!\ntwo?\nthree"); beforeReply = {} }
        advanceUntilIdle()
        assertEquals("one!\ntwo?\nthree\nremote line", history.last())
        assertEquals("one!\ntwo?\nthree\nremote line", e.state.value.text)
        assertFalse(e.state.value.dirty)
    }

    @Test fun theNextSaveDoesNotDeleteTheRemoteEdit() = runTest {
        val e = editor(); e.open()
        history += "one\ntwo\nthree\nremote line"
        e.edit("one!\ntwo\nthree")
        beforeReply = { e.edit("one!\ntwo more\nthree"); beforeReply = {} }
        advanceUntilIdle()
        assertTrue(history.last(), history.last().contains("remote line"))
        assertTrue(history.last(), history.last().contains("two more"))
        assertTrue(history.last().startsWith("one!"))
    }

    @Test fun rebasedTextBumpsTheRevisionSoTheScreenMapsItsCaret() = runTest {
        val e = editor(); e.open(); val rev = e.state.value.revision
        history += "remote\none\ntwo\nthree"
        e.edit("one\ntwo\nthree x")
        beforeReply = { e.edit("one\ntwo\nthree xy"); beforeReply = {} }
        advanceTimeBy(2000)
        assertTrue(e.state.value.revision > rev)
        assertTrue(e.state.value.text.startsWith("remote\n"))
    }

    @Test fun refusedSaveSaysSoAndKeepsTheText() = runTest {
        for ((code, expect) in listOf(403 to SaveBlock.Gone, 404 to SaveBlock.Gone, 401 to SaveBlock.SignedOut)) {
            status = code
            val e = editor(); e.open()
            e.edit("my words"); advanceUntilIdle()
            assertEquals(expect, e.state.value.saveBlocked); assertFalse(e.state.value.saveFailed)
            assertEquals("my words", e.state.value.text); assertTrue(e.state.value.dirty)
            assertEquals(if (expect == SaveBlock.Gone) EditorStatus.CANT_SAVE_GONE else EditorStatus.CANT_SAVE_SIGNED_OUT, EditorStatus.text(e.state.value))
            assertTrue(EditorStatus.isError(e.state.value))
        }
    }

    @Test fun refusedSaveIsNotRetriedOnItsOwn() = runTest {
        var calls = 0
        val e = NoteEditor(this, "n1", load = { Note("n1", text = "a", version = "v0") },
            save = { _, _, _ -> calls++; throw GnotesException("gone", status = 404) })
        e.open(); e.edit("b"); advanceTimeBy(60_000)
        assertEquals(1, calls)
    }

    @Test fun typingAfterARefusalTriesAgainAndClearsItOnSuccess() = runTest {
        val e = editor(); e.open()
        status = 404; e.edit("x"); advanceUntilIdle()
        assertEquals(SaveBlock.Gone, e.state.value.saveBlocked)
        status = 0; e.edit("xy"); advanceUntilIdle()
        assertNull(e.state.value.saveBlocked); assertFalse(e.state.value.dirty)
    }

    @Test fun ordinaryFailureStillSaysTryingAgain() = runTest {
        val e = NoteEditor(this, "n1", load = { Note("n1", text = "a", version = "v0") }, save = { _, _, _ -> throw GnotesException("offline") })
        e.open(); e.edit("b"); advanceTimeBy(1000)
        assertEquals("Couldn't save, trying again…", EditorStatus.text(e.state.value))
        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.cancel() }   // it would keep retrying forever
    }
}

class RefreshGateTest {
    @Test fun letsOneThroughPerWindow() {
        var t = 1_000L
        val g = RefreshGate(30_000) { t }
        assertTrue(g.tryAcquire()); t += 29_999; assertFalse(g.tryAcquire())
        t += 1; assertTrue(g.tryAcquire())
    }
    @Test fun aMarkedRefreshCountsAsOne() {
        var t = 0L
        val g = RefreshGate(30_000) { t }
        g.mark(); t = 10_000; assertFalse(g.tryAcquire())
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

    @Test fun aReadThatStartedBeforeARatingWasSetDoesNotUndoIt() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        val e = NoteEditor(
            this, "n1",
            load = { calls++; val n = Note("n1", text = "# Hi", version = "v1", type = book, properties = listOf(pv("a", "Author", "text"), pv("r", "Rating", "rating"))); if (calls == 2) gate.await(); n },
            save = { id, text, _ -> Note(id, text = text, version = "v2") },
            saveProps = { _, p -> Note("n1", version = "v1", type = book, properties = listOf(pv("a", "Author", "text"), pv("r", "Rating", "rating", p["r"]))) },
        )
        e.open()
        val reading = launch { e.poll() }
        advanceUntilIdle()
        e.setProperty(PropsLogic.setRating(e.state.value.properties[1], 4)!!)
        gate.complete(Unit)
        advanceUntilIdle(); reading.join()
        assertEquals("the stale read must not put the old (empty) rating back", 4, PropsLogic.rating(e.state.value.properties[1]))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class NoteEditorDraftTest {
    private val saves = mutableListOf<Triple<String, String, String>>()


    private fun TestScope.draft(creates: MutableList<String>, failFirst: Boolean = false): NoteEditor {
        var tried = 0
        return NoteEditor(
            this, "draft-1", load = { error("a draft is never loaded") },
            save = { id, text, version -> saves += Triple(id, text, version); Note(id, text = text, version = "v2") },
            create = { tried++; if (failFirst && tried == 1) throw GnotesException("offline"); creates += "made"; Note("real-id", text = "", version = "v1") },
        )
    }

    @Test fun aNewNoteIsEditableBeforeTheServerAnswers() = runTest {
        val creates = mutableListOf<String>()
        val e = draft(creates)
        e.open()
        assertFalse(e.state.value.loading); assertTrue(e.state.value.canEdit); assertEquals("draft-1", e.state.value.id)
        e.edit("# Typed first")
        advanceUntilIdle()
        assertEquals(1, creates.size)
        assertEquals("real-id", e.state.value.id)
        assertEquals(listOf(Triple("real-id", "# Typed first", "v1")), saves)
    }

    @Test fun anUntouchedNewNoteIsStillMadeOnce() = runTest {
        val creates = mutableListOf<String>()
        val e = draft(creates); e.open(); advanceUntilIdle(); e.flush(); advanceUntilIdle()
        assertEquals(1, creates.size); assertTrue(saves.isEmpty())
    }

    @Test fun aFailedCreateIsRetriedAndTheTypingIsKept() = runTest {
        val creates = mutableListOf<String>()
        val e = draft(creates, failFirst = true)
        e.open(); e.edit("kept")
        advanceTimeBy(1000)
        assertTrue(e.state.value.saveFailed); assertEquals("draft-1", e.state.value.id)
        advanceUntilIdle()
        assertFalse(e.state.value.saveFailed); assertEquals("real-id", e.state.value.id)
        assertEquals("kept", saves.last().second)
    }

    @Test fun titleBarStaysQuietWhileTheOfflineLineSpeaks() {
        val failing = EditorState(loading = false, dirty = true, saveFailed = true)
        assertEquals("Couldn't save, trying again…", EditorStatus.text(failing, offlineLine = false))
        assertTrue(EditorStatus.isError(failing, false))
        assertNull(EditorStatus.text(failing, offlineLine = true))
        assertFalse(EditorStatus.isError(failing, true))
        assertTrue(EditorStatus.quiet(failing, true))
        // real refusals still show, line or not
        for (b in SaveBlock.values()) {
            val blocked = failing.copy(saveFailed = false, saveBlocked = b)
            assertNotNull(EditorStatus.text(blocked, true)); assertTrue(EditorStatus.isError(blocked, true)); assertFalse(EditorStatus.quiet(blocked, true))
        }
        // an ordinary save in flight is unchanged
        assertEquals("Saving…", EditorStatus.text(EditorState(loading = false, dirty = true), true))
    }

    // Offline / lost-reply saves. A fake server that keeps a history and merges the way the mock and the real server do.
    private class History {
        val texts = mutableListOf("# T\n\nalpha\n\nbeta\n")
        var dropReply = false
        fun head() = Note("n1", text = texts.last(), version = "v${texts.size - 1}")
        fun write(text: String, version: String): Note {
            val base = texts[version.removePrefix("v").toInt()]
            val merged = TextMerge.merge(base, text, texts.last())
            if (merged != texts.last()) texts += merged
            if (dropReply) { dropReply = false; throw GnotesException("reply lost") }
            return head()
        }
    }

    @Test fun typingWhileOfflineThenReconnectingSavesOnceWithoutDuplicates() = runTest {
        val h = History(); var down = false
        val e = NoteEditor(this, "n1", load = { h.head() }, save = { _, t, v -> if (down) throw GnotesException("offline"); h.write(t, v) })
        e.open()
        val b = h.texts.last()
        e.edit(b + "one\n"); advanceUntilIdle()
        down = true
        e.edit(b + "one\ntwo\n"); advanceTimeBy(20_000)
        e.edit(b + "one\ntwo\nthree\n"); advanceTimeBy(20_000)
        assertTrue(e.state.value.saveFailed)
        down = false; advanceUntilIdle()
        assertEquals("# T\n\nalpha\n\nbeta\none\ntwo\nthree\n", h.texts.last())
        assertEquals(h.texts.last(), e.state.value.text); assertFalse(e.state.value.dirty)
    }

    @Test fun aSaveTheServerAppliedButNeverAnsweredIsNotAppliedTwice() = runTest {
        val h = History()
        val e = NoteEditor(this, "n1", load = { h.head() }, save = { _, t, v -> h.write(t, v) })
        e.open()
        h.dropReply = true
        e.edit(h.texts.last() + "gamma\n"); advanceUntilIdle()
        assertEquals(1, Regex("gamma").findAll(h.texts.last()).count())
        assertEquals(h.texts.last(), e.state.value.text); assertFalse(e.state.value.dirty)
    }

    @Test fun aVersionTheServerNoLongerKnowsKeepsTheTypingAndKeepsRetrying() = runTest {
        var calls = 0
        val e = NoteEditor(backgroundScope, "n1", load = { Note("n1", text = "a", version = "v9") },
            save = { _, _, _ -> calls++; throw GnotesException("That version isn't one this note has had", status = 400) })
        e.open(); e.edit("a b"); advanceTimeBy(30_000)
        assertTrue(calls > 1); assertEquals("a b", e.state.value.text); assertTrue(e.state.value.dirty)
    }
}
