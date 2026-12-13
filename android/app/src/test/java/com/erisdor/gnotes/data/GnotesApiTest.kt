package com.erisdor.gnotes.data

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class GnotesApiTest {
    private lateinit var server: MockWebServer
    private lateinit var base: String
    private val api = GnotesApi(okhttp3.OkHttpClient())

    @Before fun up() { server = MockWebServer().apply { start() }; base = server.url("/").toString().trimEnd('/') }
    @After fun down() { server.close() }

    private fun fixture(name: String): String =
        (File("docs/fixtures/$name").takeIf { it.isFile } ?: File("../docs/fixtures/$name")).readText()

    private fun json(body: String, vararg headers: Pair<String, String>) =
        MockResponse.Builder().addHeader("Content-Type", "application/json").apply { headers.forEach { (k, v) -> addHeader(k, v) } }.body(body).build()

    @Test fun signInMintsAKeyAndKeepsTheSessionCookie() = runTest {
        server.enqueue(json(fixture("login.json"), "Set-Cookie" to "gnotes_session=abc; Path=/; HttpOnly"))
        server.enqueue(json(fixture("key-created.json")))
        val s = api.signIn(base, "demo", "pw", "Gnotes Android")
        assertEquals("gnk_demo_token", s.token); assertEquals("demo", s.username); assertEquals("demo", s.displayName)
        assertEquals("abc", s.cookie)
        assertTrue("the key's id is kept so signing out can revoke it", !s.keyId.isNullOrEmpty())
        val login = server.takeRequest(); val key = server.takeRequest()
        assertEquals("/api/auth/login", login.url.encodedPath)
        assertTrue(login.body!!.utf8().contains("\"password\":\"pw\""))
        assertEquals("/api/me/keys", key.url.encodedPath)
        assertTrue("session cookie sent on the key call", key.headers["Cookie"]!!.contains("gnotes_session=abc"))
        assertTrue(key.body!!.utf8().contains("\"scope\":\"write\""))
        assertEquals("the session is kept, not logged out", 2, server.requestCount)
    }

    @Test fun wrongPasswordReadsPlainly() = runTest {
        server.enqueue(MockResponse.Builder().code(401).body("""{"error":"unauthorized","message":"nope"}""").build())
        val e = runCatching { api.signIn(base, "demo", "bad", "x") }.exceptionOrNull() as GnotesException
        assertEquals("Wrong username or password.", e.message); assertFalse(e.unauthorized)
    }

    @Test fun saveSendsTextAndVersion() = runTest {
        server.enqueue(json(fixture("note.json")))
        val s = com.erisdor.gnotes.model.Session(base, "gnk_k", "demo", "Demo")
        val n = api.saveNote(s, "n1", "# Pantry\n\nrice", "AQHx")
        assertEquals("AbGz56n_6KKZugG2AQ", n.version)
        val r = server.takeRequest()
        assertEquals("PATCH", r.method); assertEquals("/api/v1/notes/n1", r.url.encodedPath)
        assertEquals("""{"text":"# Pantry\n\nrice","version":"AQHx"}""", r.body!!.utf8())
    }

    @Test fun createNoteInNotebook() = runTest {
        server.enqueue(json(fixture("note.json")))
        api.createNote(com.erisdor.gnotes.model.Session(base, "k", "u", "U"), "kitchen")
        val r = server.takeRequest()
        assertEquals("POST", r.method); assertEquals("""{"notebook_id":"kitchen","text":""}""", r.body!!.utf8())
    }

    @Test fun createNoteInNestedNotebookSendsItsId() = runTest {
        server.enqueue(json(fixture("note.json")))
        api.createNote(com.erisdor.gnotes.model.Session(base, "k", "u", "U"), "deep")
        assertTrue(server.takeRequest().body!!.utf8().contains(""""notebook_id":"deep""""))
    }

    @Test fun revokedKeyMeansUnauthorized() = runTest {
        server.enqueue(MockResponse.Builder().code(401).body("""{"error":"unauthorized","message":"bad key"}""").build())
        val e = runCatching { api.note(com.erisdor.gnotes.model.Session(base, "k", "u", "U"), "n1") }.exceptionOrNull() as GnotesException
        assertTrue(e.unauthorized)
    }

    @Test fun readOnlyMessageComesFromServer() = runTest {
        server.enqueue(MockResponse.Builder().code(403).body("""{"error":"forbidden","message":"You can only view this note"}""").build())
        val e = runCatching { api.saveNote(com.erisdor.gnotes.model.Session(base, "k", "u", "U"), "n", "t", "v") }.exceptionOrNull() as GnotesException
        assertEquals("You can only view this note", e.message)
    }

    @Test fun notGnotesServerIsExplained() = runTest {
        server.enqueue(json("<html>hello</html>"))
        val e = runCatching { api.note(com.erisdor.gnotes.model.Session(base, "k", "u", "U"), "n1") }.exceptionOrNull() as GnotesException
        assertTrue(e.message!!.contains("didn't answer like Gnotes"))
    }

    @Test fun unreachableServerIsExplained() = runTest {
        val dead = server.url("/").toString().trimEnd('/'); server.close()
        val e = runCatching { api.note(com.erisdor.gnotes.model.Session(dead, "k", "u", "U"), "n1") }.exceptionOrNull() as GnotesException
        assertTrue(e.message!!.startsWith("Can't connect"))
    }

    @Test fun setPropsPatchesTheNoteWithValuesKeyedById() = runTest {
        server.enqueue(json(fixture("note-typed.json")))
        val s = com.erisdor.gnotes.model.Session(base, "gnk_k", "demo", "Demo")
        val n = api.setProps(s, "n1", mapOf("p1" to kotlinx.serialization.json.JsonPrimitive(3), "p2" to kotlinx.serialization.json.JsonNull))
        val req = server.takeRequest()
        assertEquals("PATCH", req.method); assertEquals("/api/v1/notes/n1", req.url.encodedPath); assertEquals("Bearer gnk_k", req.headers["Authorization"])
        assertEquals("""{"properties":{"p1":3,"p2":null}}""", req.body!!.utf8())
        assertEquals("Book", n.type?.name); assertEquals(6, n.properties.size)
    }

    @Test fun setTypeSendsTheIdOrNullToTakeItOff() = runTest {
        server.enqueue(json(fixture("note-typed.json"))); server.enqueue(json(fixture("note.json")))
        val s = com.erisdor.gnotes.model.Session(base, "gnk_k", "demo", "Demo")
        api.setType(s, "n1", "t1"); api.setType(s, "n1", null)
        assertEquals("""{"type":"t1"}""", server.takeRequest().body!!.utf8())
        assertEquals("""{"type":null}""", server.takeRequest().body!!.utf8())
    }
}
