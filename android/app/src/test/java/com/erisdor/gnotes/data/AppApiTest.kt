package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.AskMessage
import com.erisdor.gnotes.model.Session
import com.erisdor.gnotes.model.TaskItem
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AppApiTest {
    private lateinit var server: MockWebServer
    private lateinit var s: Session
    private val api = AppApi(okhttp3.OkHttpClient())

    @Before fun up() {
        server = MockWebServer().apply { start() }
        s = Session(server.url("/").toString().trimEnd('/'), "gnk_k", "demo", "Demo", "cookie123")
    }
    @After fun down() { server.close() }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun fixture(name: String): String =
        (java.io.File("docs/fixtures/$name").takeIf { it.isFile } ?: java.io.File("../docs/fixtures/$name")).readText()

    @Test fun capturedFixturesParse() = runTest {
        server.enqueue(json(fixture("tree.json"))); server.enqueue(json(fixture("tasks.json")))
        server.enqueue(json(fixture("search.json"))); server.enqueue(json(fixture("tags.json"))); server.enqueue(json(fixture("features.json")))
        val t = api.tree(s)
        assertEquals(t.notebooks.first { it.name == "Home" }.id, t.notebooks.first { it.name == "Kitchen" }.parentId)
        assertTrue(t.notes.any { it.title == "Pantry" })
        val tasks = api.tasks(s)
        assertTrue(tasks.any { it.time == "14:30" && it.due != null }); assertTrue(tasks.any { it.repeat == "week" })
        assertTrue(api.search(s, "garage").isNotEmpty())
        assertTrue(api.tags(s).any { it.tag == "groceries" })
        assertEquals("dev", api.features(s).version)
    }

    @Test fun treeReadsPinnedSharedAndHidden() = runTest {
        server.enqueue(json("""{"notebooks":[{"id":"a","parent_id":null,"name":"Home","owner":"Demo","role":"owner","updated_at":5,"shared":true,"shared_with":["Sam"]}],
            "notes":[{"id":"n","notebook_id":"a","title":"T","preview":"p","owner":"Demo","role":"editor","updated_at":9,"shared":false,"shared_with":[],"hide_tasks":true,"pinned":true}],
            "shared":[{"share_id":"s","resource_type":"note","resource_id":"x","hidden":false}]}"""))
        val t = api.tree(s)
        assertEquals(listOf("Sam"), t.notebooks[0].sharedWith)
        assertTrue(t.notes[0].pinned); assertTrue(t.notes[0].hideTasks); assertTrue(t.notes[0].canEdit)
        assertEquals("x", t.shared[0].resourceId)
        val r = server.takeRequest()
        assertEquals("/api/tree", r.url.encodedPath); assertEquals("gnotes_session=cookie123", r.headers["Cookie"])
        assertNull("the app routes use the cookie, not the key", r.headers["Authorization"])
    }

    @Test fun dailyNotebookIsReadAndSaved() = runTest {
        server.enqueue(json("""{"id":"u","username":"d","display_name":"D","daily_notebook_id":"nb1"}"""))
        assertEquals("nb1", api.me(s).dailyNotebookId)
        server.enqueue(json("""{"id":"u","username":"d","display_name":"D","daily_notebook_id":null}"""))
        assertNull(api.setDailyNotebook(s, null).dailyNotebookId)
        server.takeRequest()
        val r = server.takeRequest()
        assertEquals("PATCH", r.method); assertEquals("/api/me/daily", r.url.encodedPath)
        assertEquals("""{"notebook_id":null}""", r.body!!.utf8())
    }

    @Test fun scopedKeyIsCreatedAndListed() = runTest {
        server.enqueue(json("""{"key":{"id":"k1","name":"inbox","scope":"add","created_at":1,"notebook_id":"nb","notebook_name":"Inbox"},"token":"gnk_x"}"""))
        val k = api.createApiKey(s, "inbox", "add", "nb")
        assertEquals("add", k.key.scope); assertEquals("Inbox", k.key.notebookName)
        assertEquals("""{"name":"inbox","scope":"add","notebook_id":"nb"}""", server.takeRequest().body!!.utf8())
        server.enqueue(json("""{"key":{"id":"k2","name":"all","scope":"read","created_at":1},"token":"gnk_y"}"""))
        api.createApiKey(s, "all", "read")
        assertEquals("""{"name":"all","scope":"read"}""", server.takeRequest().body!!.utf8())
        server.enqueue(json("""[{"id":"k1","name":"inbox","scope":"add","created_at":1,"last_used_at":null,"notebook_id":null}]"""))
        assertNull(api.apiKeys(s)[0].notebookId)
    }

    @Test fun noCookieMeansSignInAgain() = runTest {
        val e = runCatching { api.tree(s.copy(cookie = null)) }.exceptionOrNull() as GnotesException
        assertTrue(e.unauthorized); assertEquals(0, server.requestCount)
    }

    @Test fun tasksParse() = runTest {
        server.enqueue(json("""{"tasks":[{"note":"n","title":"Garage","notebook":null,"line":3,"text":"Call","done":false,"due":"2026-12-20","time":"14:30","repeat":"week","column":null}]}"""))
        val t = api.tasks(s).single()
        assertEquals("14:30", t.time); assertEquals("week", t.repeat); assertEquals("n:3", t.key)
    }

    @Test fun toggleSendsTheLineAndToday() = runTest {
        server.enqueue(json("""{"ok":true,"next":"2026-12-27"}"""))
        val r = api.toggleTask(s, TaskItem("n", line = 3, text = "Call"), true, "2026-12-20")
        assertEquals("2026-12-27", r.next)
        val q = server.takeRequest()
        assertEquals("POST", q.method); assertEquals("/api/tasks/toggle", q.url.encodedPath)
        assertEquals("""{"note":"n","line":3,"text":"Call","done":true,"today":"2026-12-20"}""", q.body!!.utf8())
    }

    @Test fun searchEncodesTheQuery() = runTest {
        server.enqueue(json("""{"results":[{"note":"n","title":"Release","snippet":[{"text":"the ","hit":false},{"text":"deploy","hit":true}],"source":"text"}]}"""))
        val r = api.search(s, "deploy list").single()
        assertTrue(r.snippet[1].hit)
        assertEquals("deploy%20list", server.takeRequest().url.encodedQuery!!.removePrefix("q="))
    }

    @Test fun pinAndMoveUseTheirOwnRoutes() = runTest {
        server.enqueue(json("{}")); server.enqueue(json("{}"))
        api.pin(s, "n", true); api.moveNote(s, "n", null)
        val a = server.takeRequest(); val b = server.takeRequest()
        assertEquals("PUT", a.method); assertEquals("/api/notes/n/pin", a.url.encodedPath); assertEquals("""{"pinned":true}""", a.body!!.utf8())
        assertEquals("PATCH", b.method); assertEquals("""{"notebook_id":null}""", b.body!!.utf8())
    }

    @Test fun trashRoutes() = runTest {
        server.enqueue(json("""[{"resource_type":"note","id":"n","name":"Old","deleted_at":1,"purge_at":2}]""")); server.enqueue(json("{}")); server.enqueue(json("{}")); server.enqueue(json("{}"))
        assertEquals("Old", api.trash(s).single().name)
        api.restore(s, "note", "n"); api.deleteForever(s, "note", "n"); api.emptyTrash(s)
        server.takeRequest()
        assertEquals("/api/trash/note/n/restore", server.takeRequest().url.encodedPath)
        val d = server.takeRequest(); assertEquals("DELETE", d.method); assertEquals("/api/trash/note/n", d.url.encodedPath)
        assertEquals("/api/trash", server.takeRequest().url.encodedPath)
    }

    @Test fun askStreamsSourcesTextActionsAndDone() = runTest {
        val sse = "event: sources\ndata: {\"query\":\"q\",\"terms\":[\"q\"],\"notes\":[{\"n\":1,\"note\":\"n\",\"title\":\"T\",\"snippet\":[]}]}\n\n" +
            "event: delta\ndata: {\"text\":\"Hel\"}\n\nevent: delta\ndata: {\"text\":\"lo [1]\"}\n\n" +
            "event: action\ndata: {\"kind\":\"created\",\"note\":\"n\",\"title\":\"T\",\"text\":\"x\"}\n\n" +
            "event: done\ndata: {\"answer\":\"Hello [1]\",\"cited\":[1]}\n\n"
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(sse).build())
        val text = StringBuilder(); var sources = 0; val actions = mutableListOf<String>()
        val done = api.ask(s, listOf(AskMessage("user", "q")), { sources = it.notes.size }, { text.append(it) }, { actions += it.kind })
        assertEquals("Hello [1]", text.toString()); assertEquals("Hello [1]", done.answer); assertEquals(1, sources); assertEquals(listOf("created"), actions)
        assertTrue(server.takeRequest().body!!.utf8().contains("\"role\":\"user\""))
    }

    @Test fun askErrorEventBecomesAnException() = runTest {
        server.enqueue(MockResponse.Builder().body("event: error\ndata: {\"message\":\"No model\"}\n\n").build())
        val e = runCatching { api.ask(s, listOf(AskMessage("user", "q")), {}, {}, {}) }.exceptionOrNull() as GnotesException
        assertEquals("No model", e.message)
    }

    @Test fun shareBodies() = runTest {
        server.enqueue(json("""{"id":"sh"}"""))
        assertEquals("sh", api.share(s, "note", "n", "sam", "editor"))
        assertEquals("""{"resource_type":"note","resource_id":"n","username":"sam","role":"editor"}""", server.takeRequest().body!!.utf8())
    }

    @Test fun sharingRoutes() = runTest {
        server.enqueue(json("""[{"id":"s1","username":"ann","display_name":"Ann","role":"editor"}]"""))
        server.enqueue(json("""{"id":"s2"}"""))
        server.enqueue(json("""{"id":"i1","token":"tok","expires_at":9}"""))
        assertEquals("editor", api.shares(s, "note", "n1")[0].role)
        assertEquals("s2", api.share(s, "notebook", "b1", "ann", "viewer"))
        assertEquals("tok", api.invite(s, "note", "n1", "editor").token)
        assertEquals("/api/notes/n1/shares", server.takeRequest().url.encodedPath)
        val post = server.takeRequest()
        assertEquals("/api/shares", post.url.encodedPath)
        assertTrue(post.body!!.utf8().let { it.contains("\"resource_type\":\"notebook\"") && it.contains("\"username\":\"ann\"") })
        assertEquals("/api/invites", server.takeRequest().url.encodedPath)
    }

    @Test fun backlinksHistoryRestoreAndExport() = runTest {
        server.enqueue(json("""[{"id":"x","title":"Other","notebook_id":null,"updated_at":3}]"""))
        server.enqueue(json("""[{"id":7,"display_name":"Demo","created_at":100}]"""))
        server.enqueue(json("""{"text":"old"}"""))
        server.enqueue(json("""{"text":"old"}"""))
        server.enqueue(MockResponse.Builder().body("PK").build())
        assertEquals("Other", api.backlinks(s, "n1")[0].title)
        assertEquals(7L, api.history(s, "n1")[0].id)
        assertEquals("old", api.historyVersion(s, "n1", 7))
        assertEquals("old", api.restoreVersion(s, "n1", 7))
        assertEquals(2, api.exportNotebook(s, "b1").size)
        assertEquals("/api/notes/n1/backlinks", server.takeRequest().url.encodedPath)
        assertEquals("/api/notes/n1/history", server.takeRequest().url.encodedPath)
        assertEquals("/api/notes/n1/history/7", server.takeRequest().url.encodedPath)
        val r = server.takeRequest(); assertEquals("POST", r.method); assertEquals("/api/notes/n1/history/7/restore", r.url.encodedPath)
        assertEquals("/api/notebooks/b1/export", server.takeRequest().url.encodedPath)
    }

    @Test fun typesRelationsAndTheNotebookDefaultUseTheAppsOwnRoutes() = runTest {
        server.enqueue(json(fixture("types.json"))); server.enqueue(json(fixture("relations.json"))); server.enqueue(json("{}")); server.enqueue(json(fixture("types.json")))
        assertTrue(api.types(s).map { it.name }.containsAll(listOf("Book", "Recipe")))
        assertEquals("Part of", api.relations(s, "n1").single().propName)
        api.setDefaultType(s, "nb1", "t1"); api.starterTypes(s)
        val types = server.takeRequest(); val rel = server.takeRequest(); val def = server.takeRequest(); val starter = server.takeRequest()
        assertEquals("/api/types", types.url.encodedPath); assertEquals("gnotes_session=cookie123", types.headers["Cookie"])
        assertEquals("/api/notes/n1/relations", rel.url.encodedPath)
        assertEquals("PATCH", def.method); assertEquals("/api/notebooks/nb1", def.url.encodedPath); assertEquals("""{"default_type_id":"t1"}""", def.body!!.utf8())
        assertEquals("POST", starter.method); assertEquals("/api/types/starter", starter.url.encodedPath)
    }
}
