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

/**
 * Sign-in and note text. Sign-in uses the app's own session routes: it keeps the session cookie (see [AppApi], which
 * serves everything but note text) and mints an API key (`/api/me/keys`). Note text is read and written through
 * `/api/v1` with the key as a Bearer token (docs/API.md), because the app's own routes carry note text only over the
 * Loro websocket (see android/docs/PARITY.md for why the app doesn't speak it).
 */
class GnotesApi(private val client: OkHttpClient, private val json: Json = DefaultJson) {

    suspend fun signIn(baseUrl: String, username: String, password: String, deviceName: String): Session {
        // A private cookie jar: the session cookie is kept (Keystore-sealed by [SessionStore]) for the app's own routes.
        val jar = MemoryCookies()
        val c = client.newBuilder().cookieJar(jar).build()
        val login = send(c, post("$baseUrl/api/auth/login", obj("username" to username, "password" to password)), signingIn = true)
        val user = decode(LoginUser.serializer(), login)
        val key = send(c, post("$baseUrl/api/me/keys", obj("name" to deviceName, "scope" to "write")))
        val made = decode(NewKey.serializer(), key)
        val cookie = jar.value(SESSION_COOKIE)
        return Session(baseUrl, made.token, user.username, user.displayName.ifBlank { user.username }, cookie, made.key?.id?.takeIf { it.isNotEmpty() })
    }

    /** Who invited you and what they shared, before you make an account (`GET /api/join/{token}`); throws the server's words for a dead link. */
    suspend fun invitePreview(baseUrl: String, token: String): InvitePreview =
        decode(InvitePreview.serializer(), send(client, Request.Builder().url("$baseUrl/api/join/$token").get().build()))

    /** Makes the account the invite offers, then signs in as it. */
    suspend fun join(baseUrl: String, token: String, username: String, displayName: String, password: String, deviceName: String): Session {
        send(client, post("$baseUrl/api/join/$token", obj("username" to username, "display_name" to displayName, "password" to password)), signingIn = true)
        return signIn(baseUrl, username, password, deviceName)
    }

    suspend fun note(s: Session, id: String): Note = decode(Note.serializer(), get(s, "/api/v1/notes/$id"))

    /** [typeId] makes it a typed note; without one the notebook's default type applies, as on the web. */
    suspend fun createNote(s: Session, notebookId: String?, text: String = "", typeId: String? = null): Note {
        val body = buildJsonObject {
            if (notebookId != null) put("notebook_id", JsonPrimitive(notebookId))
            if (typeId != null) put("type", JsonPrimitive(typeId))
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

    /** Gives a note a type, or takes its type off with null (`PATCH /api/v1/notes/{id}`). Its values stay in the note. */
    suspend fun setType(s: Session, id: String, typeId: String?): Note {
        val body = buildJsonObject { put("type", typeId?.let { JsonPrimitive(it) } ?: JsonNull) }
        return decode(Note.serializer(), send(client, authed(s, "/api/v1/notes/$id").patch(body.str()).build()))
    }

    /** Sets property values keyed by property id, a JSON null clearing one. Answers with the note and all its properties as they now stand. */
    suspend fun setProps(s: Session, id: String, props: Map<String, kotlinx.serialization.json.JsonElement>): Note {
        val body = buildJsonObject { put("properties", JsonObject(props)) }
        return decode(Note.serializer(), send(client, authed(s, "/api/v1/notes/$id").patch(body.str()).build()))
    }

    suspend fun trashNote(s: Session, id: String) {
        send(client, authed(s, "/api/v1/notes/$id").delete().build())
    }

    // --- plumbing ---

    private suspend fun get(s: Session, path: String) = send(client, authed(s, path).get().build())

    private fun authed(s: Session, path: String) =
        Request.Builder().url(s.baseUrl + path).header("Authorization", "Bearer ${s.token}")

    private fun obj(vararg pairs: Pair<String, String>) = buildJsonObject { pairs.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }

    private fun JsonObject.str() = json.encodeToString(JsonObject.serializer(), this).toRequestBody(JSON)

    private fun post(url: String, body: JsonObject) = Request.Builder().url(url).post(body.str()).build()

    private fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, text: String): T = Wire.decode(json, serializer, text)

    private suspend fun send(c: OkHttpClient, req: Request, signingIn: Boolean = false): String = Wire.send(c, json, req, signingIn)

    companion object {
        val DefaultJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        private val JSON = "application/json".toMediaType()
    }
}

const val SESSION_COOKIE = "gnotes_session"

private class MemoryCookies : CookieJar {
    fun value(name: String): String? = synchronized(jar) { jar.firstOrNull { it.name == name }?.value }
    private val jar = mutableListOf<Cookie>()
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        synchronized(jar) { jar.removeAll { old -> cookies.any { it.name == old.name } }; jar.addAll(cookies) }
    }
    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(jar) { jar.filter { it.matches(url) } }
}
