package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * The server calls the app makes. Sign-in uses the app's own session routes once to mint an API key (`/api/me/keys`),
 * then logs that session out; everything after uses `/api/v1` with the key as a Bearer token (docs/API.md).
 */
class GnotesApi(private val client: OkHttpClient, private val json: Json = DefaultJson) {

    suspend fun signIn(baseUrl: String, username: String, password: String, deviceName: String): Session {
        // A private client with a throwaway cookie jar: the login session lives only for these calls.
        val jar = MemoryCookies()
        val c = client.newBuilder().cookieJar(jar).build()
        val login = send(c, post("$baseUrl/api/auth/login", obj("username" to username, "password" to password)), signingIn = true)
        val user = decode(LoginUser.serializer(), login)
        val key = send(c, post("$baseUrl/api/me/keys", obj("name" to deviceName, "scope" to "write")))
        val token = decode(NewKey.serializer(), key).token
        runCatching { send(c, post("$baseUrl/api/auth/logout", obj())) }
        return Session(baseUrl, token, user.username, user.displayName.ifBlank { user.username })
    }

    suspend fun notebooks(s: Session): List<Notebook> =
        decode(ListSerializer(Notebook.serializer()), get(s, "/api/v1/notebooks"))

    suspend fun notes(s: Session): List<NoteSummary> =
        decode(ListSerializer(NoteSummary.serializer()), get(s, "/api/v1/notes?limit=1000"))

    suspend fun note(s: Session, id: String): Note = decode(Note.serializer(), get(s, "/api/v1/notes/$id"))

    suspend fun createNote(s: Session, notebookId: String?, text: String = ""): Note {
        val body = buildJsonObject {
            if (notebookId != null) put("notebook_id", JsonPrimitive(notebookId))
            put("text", JsonPrimitive(text))
        }
        return decode(Note.serializer(), send(client, authed(s, "/api/v1/notes").post(body.str()).build()))
    }

    /** Saves [text] on top of [version]; the server merges anything written since, so the answer may differ from [text]. */
    suspend fun saveNote(s: Session, id: String, text: String, version: String): Note {
        val body = obj("text" to text, "version" to version)
        return decode(Note.serializer(), send(client, authed(s, "/api/v1/notes/$id").patch(body.str()).build()))
    }

    suspend fun moveNote(s: Session, id: String, notebookId: String?): Note {
        val body = buildJsonObject { put("notebook_id", notebookId?.let { JsonPrimitive(it) } ?: JsonNull) }
        return decode(Note.serializer(), send(client, authed(s, "/api/v1/notes/$id").patch(body.str()).build()))
    }

    suspend fun trashNote(s: Session, id: String) {
        send(client, authed(s, "/api/v1/notes/$id").delete().build())
    }

    suspend fun createNotebook(s: Session, name: String, parentId: String?): Notebook {
        val body = buildJsonObject {
            put("name", JsonPrimitive(name))
            if (parentId != null) put("parent_id", JsonPrimitive(parentId))
        }
        return decode(Notebook.serializer(), send(client, authed(s, "/api/v1/notebooks").post(body.str()).build()))
    }

    // --- plumbing ---

    private suspend fun get(s: Session, path: String) = send(client, authed(s, path).get().build())

    private fun authed(s: Session, path: String) =
        Request.Builder().url(s.baseUrl + path).header("Authorization", "Bearer ${s.token}")

    private fun obj(vararg pairs: Pair<String, String>) = buildJsonObject { pairs.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }

    private fun JsonObject.str() = json.encodeToString(JsonObject.serializer(), this).toRequestBody(JSON)

    private fun post(url: String, body: JsonObject) = Request.Builder().url(url).post(body.str()).build()

    private fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, text: String): T = try {
        json.decodeFromString(serializer, text)
    } catch (e: kotlinx.serialization.SerializationException) {
        throw GnotesException("That server didn't answer like Gnotes. Check the address.", cause = e)
    }

    private suspend fun send(c: OkHttpClient, req: Request, signingIn: Boolean = false): String = withContext(Dispatchers.IO) {
        try {
            c.newCall(req).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) {
                    val msg = runCatching { json.decodeFromString(ApiError.serializer(), text).message }.getOrNull()?.takeIf { it.isNotBlank() }
                    throw Errors.forStatus(r.code, msg, signingIn)
                }
                text
            }
        } catch (e: GnotesException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw GnotesException("That doesn't look like a server address.", cause = e)
        } catch (e: IOException) {
            throw Errors.network(e)
        }
    }

    companion object {
        val DefaultJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        private val JSON = "application/json".toMediaType()
    }
}

private class MemoryCookies : CookieJar {
    private val jar = mutableListOf<Cookie>()
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        synchronized(jar) { jar.removeAll { old -> cookies.any { it.name == old.name } }; jar.addAll(cookies) }
    }
    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(jar) { jar.filter { it.matches(url) } }
}
