package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import com.erisdor.gnotes.model.NoteSummary
import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.model.Session
import com.erisdor.gnotes.model.Tree
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private var clock = 1_000L
    private fun cache(cap: Int = 200) = OfflineCache(java.io.File(tmp.root, "offline"), cap) { clock++ }.also { it.bind("https://x|demo") }
    private fun note(id: String, text: String = "# $id", v: String = "v1") = Note(id, title = id, text = text, version = v)

    @Test fun aNoteComesBackWithItsTextAndVersion() {
        val c = cache(); c.putNote(note("a", "# A\nbody", "v7"))
        val n = c.note("a")!!
        assertEquals("# A\nbody", n.text); assertEquals("v7", n.version)
    }

    @Test fun theTreeComesBack() {
        val c = cache(); c.putTree(Tree(listOf(Notebook("b1", name = "Home")), listOf(NoteSummary("a", "b1", "A"))))
        val t = cache().tree()!!   // a second instance reads the same files
        assertEquals("Home", t.notebooks.single().name); assertEquals("A", t.notes.single().title)
    }

    @Test fun onlyTheNewestNotesAreKept() {
        val c = cache(cap = 3)
        for (i in 1..5) c.putNote(note("n$i"))
        assertEquals(3, c.size())
        assertNull(c.note("n1")); assertNull(c.note("n2")); assertNotNull(c.note("n5"))
    }

    @Test fun openingANoteKeepsItFromBeingEvicted() {
        val c = cache(cap = 3)
        c.putNote(note("n1")); c.putNote(note("n2")); c.putNote(note("n3"))
        c.note("n1")                      // opened again: now the newest
        c.putNote(note("n4"))
        assertNotNull(c.note("n1")); assertNull(c.note("n2"))
    }

    @Test fun signingOutWipesEverythingAndLaterWritesAreIgnored() {
        val c = cache(); c.putNote(note("a")); c.putTree(Tree())
        c.clear()
        assertNull(c.note("a")); assertNull(c.tree()); assertFalse(java.io.File(tmp.root, "offline").exists())
        c.putNote(note("late"))           // a request that finished after sign-out
        assertNull(c.note("late")); assertFalse(java.io.File(tmp.root, "offline").exists())
    }

    @Test fun anotherUserNeverSeesTheLastOnesNotes() {
        val c = cache(); c.putNote(note("a"))
        val d = OfflineCache(java.io.File(tmp.root, "offline")); d.bind("https://x|someone-else")
        assertNull(d.note("a"))
        val again = OfflineCache(java.io.File(tmp.root, "offline")); again.bind("https://x|demo")
        assertNull(again.note("a"))       // it was wiped when the other user bound
    }

    @Test fun theSameUserKeepsTheCopyAcrossRestarts() {
        cache().putNote(note("a"))
        val d = OfflineCache(java.io.File(tmp.root, "offline")); d.bind("https://x|demo")
        assertNotNull(d.note("a"))
    }

    @Test fun oddIdsAndDamagedFilesAreHarmless() {
        val c = cache(); c.putNote(note("../evil"))
        assertEquals(0, c.size()); assertNull(c.note("../evil"))
        c.putNote(note("a")); java.io.File(tmp.root, "offline/notes/a.json").writeText("{not json")
        assertNull(c.note("a"))
    }

    // --- the editor on top of it ---

    private class Server {
        val texts = mutableListOf("# T\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nend\n")
        var down = false
        var unknownVersions = false
        fun head() = Note("n1", text = texts.last(), version = "v${texts.size - 1}")
        fun load(): Note { if (down) throw GnotesException("offline"); return head() }
        fun save(text: String, version: String): Note {
            if (down) throw GnotesException("offline")
            val i = version.removePrefix("v").toInt()
            if (i >= texts.size || (unknownVersions && i < texts.size - 1)) throw GnotesException("That version isn't one this note has had", status = 400)
            val merged = TextMerge.merge(texts[i], text, texts.last())
            if (merged != texts.last()) texts += merged
            return head()
        }
    }

    private fun tables(s: String) = Regex("(?m)^\\|---").findAll(s).count()

    @Test fun anOpenedNoteShowsFromTheCopyAtOnceAndOfflineEditsSyncWithoutDuplicates() = runTest {
        val srv = Server(); val c = cache()
        // online: open and read it once
        val first = NoteEditor(this, "n1", load = { srv.load().also(c::putNote) }, save = { _, t, v -> srv.save(t, v).also(c::putNote) }, cached = { c.note(it) })
        first.open()
        // offline: open again, from the copy
        srv.down = true
        val e = NoteEditor(this, "n1", load = { srv.load() }, save = { _, t, v -> srv.save(t, v).also(c::putNote) }, cached = { c.note(it) })
        e.open()
        assertFalse(e.state.value.loading); assertNull(e.state.value.error)
        assertEquals(srv.texts.last(), e.state.value.text)
        // edit the table cell and add a line while offline; someone else edits another spot on the server meanwhile
        val local = e.state.value.text.replace("| 1 | 2 |", "| 1 | two |") + "offline line\n"
        e.edit(local); advanceTimeBy(20_000)
        assertTrue(e.state.value.saveFailed)
        srv.texts += srv.texts.last().replace("# T", "# T (renamed elsewhere)")
        srv.down = false; advanceUntilIdle()
        val final = srv.texts.last()
        assertEquals(1, tables(final)); assertEquals(1, Regex("offline line").findAll(final).count())
        assertTrue(final, final.contains("| 1 | two |") && final.startsWith("# T (renamed elsewhere)"))
        assertEquals(final, e.state.value.text); assertFalse(e.state.value.dirty)
        assertEquals(final, c.note("n1")!!.text)
    }

    @Test fun aVersionTheRestartedServerForgotIsRebasedNotDuplicated() = runTest {
        // The server was rebuilt while the phone was offline: the copy's version is gone and the note is a newer text.
        val srv = Server(); val c = cache()
        c.putNote(srv.head().copy(version = "v7"))               // the copy, read at a version the rebuilt server will not have
        srv.texts.clear(); srv.texts += "# T\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nend\nadded elsewhere\n"
        val e = NoteEditor(this, "n1", load = { srv.load() }, save = { _, t, v -> srv.save(t, v) }, cached = { c.note(it) })
        srv.down = true; e.open()
        assertTrue(e.state.value.text.endsWith("end\n"))
        e.edit(e.state.value.text.replace("| 1 | 2 |", "| 1 | 22 |")); advanceTimeBy(5_000)
        srv.down = false; advanceUntilIdle()
        val final = srv.texts.last()
        assertEquals(1, tables(final)); assertTrue(final, final.contains("| 1 | 22 |") && final.contains("added elsewhere"))
        assertEquals(final, e.state.value.text)
    }

    @Test fun typingWhileTheRefreshIsOnItsWayIsNotOverwritten() = runTest {
        val srv = Server(); val c = cache(); c.putNote(srv.head())
        srv.texts += srv.texts.last() + "from elsewhere\n"
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val e = NoteEditor(this, "n1", load = { gate.await(); srv.load() }, save = { _, t, v -> srv.save(t, v) }, cached = { c.note(it) })
        val opening = launch { e.open() }
        advanceTimeBy(10)
        e.edit(e.state.value.text + "typed\n")
        gate.complete(Unit); opening.join(); advanceUntilIdle()
        val final = srv.texts.last()
        assertTrue(final, final.contains("typed") && final.contains("from elsewhere")); assertEquals(1, tables(final))
        assertEquals(final, e.state.value.text)
    }

    @Test fun aCopyThatIsStaleAndCleanIsReplacedByTheServersWhenOnline() = runTest {
        val srv = Server(); val c = cache(); c.putNote(srv.head())
        srv.texts += srv.texts.last() + "new\n"
        val e = NoteEditor(this, "n1", load = { srv.load() }, save = { _, t, v -> srv.save(t, v) }, cached = { c.note(it) })
        e.open()
        assertEquals(srv.texts.last(), e.state.value.text)
    }

    @Test fun withNoCopyAndNoServerTheNoteStillReportsAnError() = runTest {
        val srv = Server(); srv.down = true
        val e = NoteEditor(this, "n1", load = { srv.load() }, save = { _, t, v -> srv.save(t, v) }, cached = { null })
        e.open()
        assertNotNull(e.state.value.error)
    }

    // --- the tree ---

    @Test fun theListsComeFromTheCopyWhenTheServerCannotBeReached() = runTest {
        val c = cache()
        MockWebServer().use { server ->
            server.start()
            val s = Session(server.url("/").toString().trimEnd('/'), "gnk_k", "demo", "Demo", "cookie")
            val body = """{"notebooks":[{"id":"b1","name":"Home"}],"notes":[{"id":"a","notebook_id":"b1","title":"Pantry"}],"shared":[]}"""
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
            val online = TreeRepository(GnotesApi(okhttp3.OkHttpClient()), AppApi(okhttp3.OkHttpClient()), { s }, {}, cache = c)
            online.refresh()
            assertEquals("Pantry", online.state.value.notes.single().title)
            // a cold start with the server gone
            server.enqueue(MockResponse.Builder().code(503).body("{}").build())
            val cold = TreeRepository(GnotesApi(okhttp3.OkHttpClient()), AppApi(okhttp3.OkHttpClient()), { s }, {}, cache = c)
            cold.refresh()
            assertTrue(cold.state.value.loaded); assertEquals("Pantry", cold.state.value.notes.single().title)
            assertNull(cold.state.value.error)
        }
    }
}
