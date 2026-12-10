package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder

/** The app's own routes (`/api/...`), reached with the session cookie [GnotesApi.signIn] kept. Same shapes the web app uses. */
class AppApi(private val client: OkHttpClient, private val json: Json = GnotesApi.DefaultJson) {

    // --- notes tree, search, tags ---

    suspend fun tree(s: Session): Tree = get(s, "/api/tree", Tree.serializer())

    suspend fun search(s: Session, q: String): List<SearchResult> = get(s, "/api/search?q=${enc(q)}", SearchReply.serializer()).results

    suspend fun searchMeaning(s: Session, q: String): List<SearchResult> =
        get(s, "/api/search/meaning?q=${enc(q)}", SearchReply.serializer()).results

    suspend fun tags(s: Session): List<TagInfo> = get(s, "/api/tags", ListSerializer(TagInfo.serializer()))

    suspend fun tagNotes(s: Session, tag: String): List<TagNote> =
        get(s, "/api/tags/${tag.split('/').joinToString("/") { enc(it) }}/notes", ListSerializer(TagNote.serializer()))

    suspend fun backlinks(s: Session, id: String): List<Backlink> = get(s, "/api/notes/$id/backlinks", ListSerializer(Backlink.serializer()))

    // --- note types ---

    suspend fun types(s: Session): List<NoteType> = get(s, "/api/types", TypesReply.serializer()).types

    /** Makes Book, Recipe and Plant for you when you have none of them; answers with the types it made. */
    suspend fun starterTypes(s: Session): List<NoteType> = post(s, "/api/types/starter", obj(), TypesReply.serializer()).types

    /** Adds a property to a type, for every note that uses it; the existing ones go back as they are (id, name, kind). */
    suspend fun addProperty(s: Session, type: NoteType, name: String, kind: String, multi: Boolean) {
        val props = buildJsonArray {
            type.properties.forEach { add(buildJsonObject { put("id", it.id); put("name", it.name); put("kind", it.kind) }) }
            add(buildJsonObject {
                put("name", name.trim()); put("kind", kind)
                if (kind == "choice") put("options", buildJsonArray { add(buildJsonObject { put("label", "Yes") }); add(buildJsonObject { put("label", "No") }) })
                if (kind == "link" && multi) put("multi", true)
            })
        }
        patch(s, "/api/types/${type.id}", obj("properties" to props))
    }

    /** Notes whose link properties point at this one. */
    suspend fun relations(s: Session, id: String): List<RelationGroup> = get(s, "/api/notes/$id/relations", RelationsReply.serializer()).groups

    /** The type new notes in a notebook start with, or null for none (the notebook's owner only). */
    suspend fun setDefaultType(s: Session, notebookId: String, typeId: String?) {
        patch(s, "/api/notebooks/$notebookId", obj("default_type_id" to (typeId?.let(::JsonPrimitive) ?: JsonNull)))
    }

    // --- saved views ---

    suspend fun views(s: Session): List<SavedView> = get(s, "/api/views", ViewsReply.serializer()).views

    suspend fun createView(s: Session, name: String, query: ViewQuery, layout: JsonObject): SavedView =
        post(s, "/api/views", obj("name" to JsonPrimitive(name), "query" to viewJson(ViewQuery.serializer(), query), "layout" to layout), SavedView.serializer())

    /** Changes any of the name, the question and the layout; what is null stays as it was. */
    suspend fun updateView(s: Session, id: String, name: String? = null, query: ViewQuery? = null, layout: JsonObject? = null): SavedView {
        val body = buildJsonObject {
            if (name != null) put("name", name)
            if (query != null) put("query", viewJson(ViewQuery.serializer(), query))
            if (layout != null) put("layout", layout)
        }
        return decode(SavedView.serializer(), send(authed(s, "/api/views/$id").patch(body.str()).build()))
    }

    suspend fun deleteView(s: Session, id: String) { delete(s, "/api/views/$id") }

    /** Runs a question without saving it. */
    suspend fun runQuery(s: Session, query: ViewQuery, limit: Int = 200, offset: Int = 0): ViewRun =
        post(s, "/api/query", obj("query" to viewJson(ViewQuery.serializer(), query), "limit" to JsonPrimitive(limit), "offset" to JsonPrimitive(offset)), ViewRun.serializer())

    suspend fun runView(s: Session, id: String, limit: Int = 200, offset: Int = 0): ViewRun =
        get(s, "/api/views/$id/notes?limit=$limit&offset=$offset", ViewRun.serializer())

    // --- note and notebook changes ---

    suspend fun pin(s: Session, id: String, pinned: Boolean) { put(s, "/api/notes/$id/pin", obj("pinned" to JsonPrimitive(pinned))) }

    suspend fun hideTasks(s: Session, id: String, hide: Boolean) { patch(s, "/api/notes/$id", obj("hide_tasks" to JsonPrimitive(hide))) }

    suspend fun moveNote(s: Session, id: String, notebookId: String?) { patch(s, "/api/notes/$id", obj("notebook_id" to (notebookId?.let(::JsonPrimitive) ?: JsonNull))) }

    suspend fun createNotebook(s: Session, name: String, parentId: String?): String =
        post(s, "/api/notebooks", obj("name" to JsonPrimitive(name), "parent_id" to (parentId?.let(::JsonPrimitive) ?: JsonNull)), IdReply.serializer()).id

    suspend fun renameNotebook(s: Session, id: String, name: String) { patch(s, "/api/notebooks/$id", obj("name" to JsonPrimitive(name))) }

    suspend fun moveNotebook(s: Session, id: String, parentId: String?) { patch(s, "/api/notebooks/$id", obj("parent_id" to (parentId?.let(::JsonPrimitive) ?: JsonNull))) }

    suspend fun deleteNotebook(s: Session, id: String) { delete(s, "/api/notebooks/$id") }

    /** A notebook as a zip of Markdown. */
    suspend fun exportNotebook(s: Session, id: String): ByteArray = bytes(s, "/api/notebooks/$id/export")

    // --- tasks ---

    suspend fun tasks(s: Session): List<TaskItem> = get(s, "/api/tasks", TasksReply.serializer()).tasks

    /** Adds a task to the end of the Inbox note (made the first time); answers with that note's id. */
    suspend fun addTask(s: Session, text: String, due: String?, time: String?, repeat: String?): String =
        post(s, "/api/tasks", obj(
            "text" to JsonPrimitive(text), "due" to (due?.let(::JsonPrimitive) ?: JsonNull),
            "time" to (time?.let(::JsonPrimitive) ?: JsonNull), "repeat" to (repeat?.let(::JsonPrimitive) ?: JsonNull),
        ), IdReply.serializer()).note.orEmpty()

    /** Ticks or unticks a task on the note's latest text (409 when that line changed). A repeating task moves to its next date: `next`. */
    suspend fun toggleTask(s: Session, t: TaskItem, done: Boolean, today: String): OkReply =
        post(s, "/api/tasks/toggle", obj(
            "note" to JsonPrimitive(t.note), "line" to JsonPrimitive(t.line), "text" to JsonPrimitive(t.text),
            "done" to JsonPrimitive(done), "today" to JsonPrimitive(today),
        ), OkReply.serializer())

    suspend fun setTimeZone(s: Session, tz: String) { put(s, "/api/me/tz", obj("tz" to JsonPrimitive(tz))) }

    // --- trash ---

    suspend fun trash(s: Session): List<TrashItem> = get(s, "/api/trash", ListSerializer(TrashItem.serializer()))

    suspend fun restore(s: Session, kind: String, id: String) { post(s, "/api/trash/$kind/$id/restore", obj()) }

    suspend fun deleteForever(s: Session, kind: String, id: String) { delete(s, "/api/trash/$kind/$id") }

    suspend fun emptyTrash(s: Session) { delete(s, "/api/trash") }

    // --- history ---

    suspend fun history(s: Session, id: String): List<NoteVersion> = get(s, "/api/notes/$id/history", ListSerializer(NoteVersion.serializer()))

    suspend fun historyVersion(s: Session, id: String, vid: Long): String = get(s, "/api/notes/$id/history/$vid", VersionText.serializer()).text

    suspend fun restoreVersion(s: Session, id: String, vid: Long): String =
        post(s, "/api/notes/$id/history/$vid/restore", obj(), VersionText.serializer()).text

    // --- sharing ---

    suspend fun shares(s: Session, kind: String, id: String): List<ShareInfo> = get(s, "/api/${kind}s/$id/shares", ListSerializer(ShareInfo.serializer()))

    suspend fun users(s: Session): List<UserSummary> = get(s, "/api/users", ListSerializer(UserSummary.serializer()))

    suspend fun share(s: Session, kind: String, id: String, username: String, role: String): String =
        post(s, "/api/shares", obj(
            "resource_type" to JsonPrimitive(kind), "resource_id" to JsonPrimitive(id),
            "username" to JsonPrimitive(username), "role" to JsonPrimitive(role),
        ), IdReply.serializer()).id

    suspend fun setShareRole(s: Session, shareId: String, role: String) { patch(s, "/api/shares/$shareId", obj("role" to JsonPrimitive(role))) }

    suspend fun unshare(s: Session, shareId: String) { delete(s, "/api/shares/$shareId") }

    suspend fun invite(s: Session, kind: String?, id: String?, role: String = "editor"): CreatedInvite =
        post(s, "/api/invites", obj(
            "resource_type" to (kind?.let(::JsonPrimitive) ?: JsonNull), "resource_id" to (id?.let(::JsonPrimitive) ?: JsonNull),
            "role" to JsonPrimitive(role),
        ), CreatedInvite.serializer())

    suspend fun invites(s: Session): List<PendingInvite> = get(s, "/api/invites", ListSerializer(PendingInvite.serializer()))

    suspend fun revokeInvite(s: Session, id: String) { delete(s, "/api/invites/$id") }

    // --- AI ---

    suspend fun features(s: Session): Features = get(s, "/api/features", Features.serializer())

    suspend fun summary(s: Session, id: String): NoteSummaryText = get(s, "/api/notes/$id/summary", NoteSummaryText.serializer())

    suspend fun summarize(s: Session, id: String): NoteSummaryText = post(s, "/api/notes/$id/summary", obj(), NoteSummaryText.serializer())

    suspend fun tidy(s: Session, id: String, text: String): AiText = post(s, "/api/notes/$id/tidy", obj("text" to JsonPrimitive(text)), AiText.serializer())

    suspend fun editWithAi(s: Session, id: String, instruction: String, text: String): AiText =
        post(s, "/api/notes/$id/edit", obj("instruction" to JsonPrimitive(instruction), "text" to JsonPrimitive(text)), AiText.serializer())

    suspend fun writeWithAi(s: Session, id: String, prompt: String, text: String, at: Int): String =
        post(s, "/api/notes/$id/write", obj("prompt" to JsonPrimitive(prompt), "text" to JsonPrimitive(text), "at" to JsonPrimitive(at)), VersionText.serializer()).text

    suspend fun undoAskAction(s: Session, a: AskAction) {
        post(s, "/api/ask/undo", obj("action" to json.encodeToJsonElement(AskAction.serializer(), a)))
    }

    /**
     * One turn of a Scribe/Ask conversation (`messages` ends with the new question), streamed as server-sent events:
     * [onSources] gets the notes found, [onText] each piece of the answer, [onAction] each change Scribe made.
     */
    suspend fun ask(
        s: Session, messages: List<AskMessage>,
        onSources: (AskSources) -> Unit, onText: (String) -> Unit, onAction: (AskAction) -> Unit,
    ): AskDone = withContext(Dispatchers.IO) {
        val body = obj("messages" to json.encodeToJsonElement(ListSerializer(AskMessage.serializer()), messages)).str()
        val req = authed(s, "/api/ask").post(body).build()
        try {
            client.newBuilder().readTimeout(java.time.Duration.ofMinutes(5)).build().newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    val text = r.body.string()
                    val msg = runCatching { json.decodeFromString(ApiError.serializer(), text).message }.getOrNull()?.takeIf { it.isNotBlank() }
                    throw Errors.forStatus(r.code, msg)
                }
                val reader = r.body.source()
                var name: String? = null
                var done: AskDone? = null
                while (true) {
                    val line = reader.readUtf8Line() ?: break
                    when {
                        line.startsWith("event:") -> name = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            val data = line.removePrefix("data:").trim()
                            when (name) {
                                "sources" -> onSources(json.decodeFromString(AskSources.serializer(), data))
                                "delta" -> onText(json.parseToJsonElement(data).jsonObject["text"]?.jsonPrimitive?.content.orEmpty())
                                "action" -> onAction(json.decodeFromString(AskAction.serializer(), data))
                                "done" -> done = json.decodeFromString(AskDone.serializer(), data)
                                "error" -> throw GnotesException(json.parseToJsonElement(data).jsonObject["message"]?.jsonPrimitive?.content ?: "Ask couldn't answer.", status = 409)
                            }
                        }
                    }
                }
                done ?: throw GnotesException("The answer stopped partway.")
            }
        } catch (e: GnotesException) {
            throw e
        } catch (e: IOException) {
            throw Errors.network(e)
        }
    }

    // --- attachments, import ---

    suspend fun upload(s: Session, noteId: String, filename: String, mime: String, data: ByteArray): AttachmentMeta {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("note_id", noteId)
            .addFormDataPart("file", filename, data.toRequestBody(mime.toMediaType()))
            .build()
        return decode(AttachmentMeta.serializer(), send(authed(s, "/api/attachments").post(body).build()))
    }

    suspend fun attachmentMeta(s: Session, id: String): AttachmentMeta = get(s, "/api/attachments/$id/meta", AttachmentMeta.serializer())

    /** The file's bytes, capped at [limit]; larger files are refused rather than held in memory. */
    suspend fun downloadAttachment(s: Session, id: String, limit: Long = 100L shl 20): ByteArray = withContext(Dispatchers.IO) {
        try {
            client.newCall(authed(s, "/api/attachments/$id").get().build()).execute().use { r ->
                if (!r.isSuccessful) throw Errors.forStatus(r.code, null)
                val len = r.body?.contentLength() ?: -1
                if (len > limit) throw GnotesException("That file is too big to open here")
                r.body?.bytes() ?: ByteArray(0)
            }
        } catch (e: GnotesException) { throw e } catch (e: IOException) { throw Errors.network(e) }
    }

    suspend fun photoText(s: Session, id: String): String = post(s, "/api/attachments/$id/text", obj(), VersionText.serializer()).text

    suspend fun transcribe(s: Session, id: String): String = post(s, "/api/attachments/$id/transcribe", obj(), VersionText.serializer()).text

    suspend fun importNotes(s: Session, notebookId: String?, files: List<Triple<String, String, ByteArray>>): ImportResult {
        val b = MultipartBody.Builder().setType(MultipartBody.FORM)
        if (notebookId != null) b.addFormDataPart("notebook_id", notebookId)
        for ((name, mime, data) in files) b.addFormDataPart("file", name, data.toRequestBody(mime.toMediaType()))
        return decode(ImportResult.serializer(), send(authed(s, "/api/import").post(b.build()).build()))
    }

    // --- account and admin ---

    suspend fun me(s: Session): Me = get(s, "/api/me", Me.serializer())

    suspend fun setDisplayName(s: Session, name: String): Me = decode(Me.serializer(), send(authed(s, "/api/me").patch(obj("display_name" to JsonPrimitive(name)).str()).build()))

    suspend fun setScribeAccess(s: Session, access: String): Me =
        decode(Me.serializer(), send(authed(s, "/api/me/scribe").patch(obj("access" to JsonPrimitive(access)).str()).build()))

    /** Picks the notebook Today uses; null goes back to the default. */
    suspend fun setDailyNotebook(s: Session, notebookId: String?): Me =
        decode(Me.serializer(), send(authed(s, "/api/me/daily").patch(obj("notebook_id" to (notebookId?.let(::JsonPrimitive) ?: JsonNull)).str()).build()))

    suspend fun changePassword(s: Session, current: String, next: String) {
        post(s, "/api/me/password", obj("current" to JsonPrimitive(current), "new" to JsonPrimitive(next)))
    }

    suspend fun logoutOthers(s: Session) { post(s, "/api/me/logout-others", obj()) }

    suspend fun apiKeys(s: Session): List<ApiKeyInfo> = get(s, "/api/me/keys", ListSerializer(ApiKeyInfo.serializer()))

    /** [scope] is read, add or write; [notebookId] limits the key to that notebook and what is inside it. */
    suspend fun createApiKey(s: Session, name: String, scope: String, notebookId: String? = null): NewApiKey =
        post(s, "/api/me/keys", buildJsonObject {
            put("name", name); put("scope", scope)
            if (notebookId != null) put("notebook_id", notebookId)
        }, NewApiKey.serializer())

    suspend fun adminCreateUser(s: Session, username: String, displayName: String, password: String) {
        post(s, "/api/admin/users", obj("username" to JsonPrimitive(username), "display_name" to JsonPrimitive(displayName), "password" to JsonPrimitive(password)))
    }

    suspend fun revokeApiKey(s: Session, id: String) { delete(s, "/api/me/keys/$id") }

    suspend fun adminUsers(s: Session): List<AdminUser> = get(s, "/api/admin/users", ListSerializer(AdminUser.serializer()))

    suspend fun adminUpdateUser(s: Session, id: String, isAdmin: Boolean? = null, disabled: Boolean? = null) {
        patch(s, "/api/admin/users/$id", buildJsonObject {
            isAdmin?.let { put("is_admin", JsonPrimitive(it)) }; disabled?.let { put("disabled", JsonPrimitive(it)) }
        })
    }

    suspend fun adminResetPassword(s: Session, id: String, password: String) { post(s, "/api/admin/users/$id/password", obj("password" to JsonPrimitive(password))) }

    suspend fun adminSettings(s: Session): AdminSettings = get(s, "/api/admin/settings", AdminSettings.serializer())

    suspend fun saveService(s: Session, kind: String, url: String, model: String, key: String?, enabled: Boolean, realtimeUrl: String? = null): JsonObject =
        decode(JsonObject.serializer(), send(authed(s, "/api/admin/settings/$kind").put(serviceBody(url, model, key, enabled, realtimeUrl).str()).build()))

    suspend fun testService(s: Session, kind: String, url: String, model: String, key: String?, realtimeUrl: String? = null): OkReply =
        post(s, "/api/admin/settings/$kind/test", serviceBody(url, model, key, true, realtimeUrl), OkReply.serializer())

    suspend fun reindex(s: Session) { post(s, "/api/admin/semantic/reindex", obj()) }

    private fun serviceBody(url: String, model: String, key: String?, enabled: Boolean, realtimeUrl: String?) = buildJsonObject {
        put("url", url); put("model", model); put("enabled", enabled)
        if (key != null) put("key", key)
        if (realtimeUrl != null) put("realtime_url", realtimeUrl)
    }

    // --- plumbing ---

    /** Absolute URL and the cookie header, for loading attachments with an image loader. */
    fun attachmentUrl(s: Session, id: String) = "${s.baseUrl}/api/attachments/$id"

    fun cookieHeader(s: Session) = "$SESSION_COOKIE=${s.cookie.orEmpty()}"

    suspend fun bytes(s: Session, path: String): ByteArray = withContext(Dispatchers.IO) {
        try {
            client.newCall(authed(s, path).get().build()).execute().use { r ->
                if (!r.isSuccessful) throw Errors.forStatus(r.code, null)
                r.body.bytes()
            }
        } catch (e: GnotesException) { throw e } catch (e: IllegalArgumentException) { throw GnotesException("That doesn't look like a server address.", cause = e) } catch (e: IOException) { throw Errors.network(e) }
    }

    private suspend fun <T> get(s: Session, path: String, ser: KSerializer<T>): T = decode(ser, send(authed(s, path).get().build()))
    private suspend fun <T> post(s: Session, path: String, body: JsonObject, ser: KSerializer<T>): T =
        decode(ser, send(authed(s, path).post(body.str()).build()))
    private suspend fun post(s: Session, path: String, body: JsonObject) { send(authed(s, path).post(body.str()).build()) }
    private suspend fun put(s: Session, path: String, body: JsonObject) { send(authed(s, path).put(body.str()).build()) }
    private suspend fun patch(s: Session, path: String, body: JsonObject) { send(authed(s, path).patch(body.str()).build()) }
    private suspend fun delete(s: Session, path: String) { send(authed(s, path).delete().build()) }

    private suspend fun send(req: Request): String = Wire.send(client, json, req)
    private fun <T> decode(ser: KSerializer<T>, text: String): T = Wire.decode(json, ser, text.ifBlank { "{}" })

    private fun authed(s: Session, path: String): Request.Builder {
        val cookie = s.cookie ?: throw GnotesException("You were signed out. Sign in again.", unauthorized = true, status = 401)
        return Request.Builder().url(s.baseUrl + path).header("Cookie", "$SESSION_COOKIE=$cookie")
    }

    /** Views are sent with every field present (an empty `where` stays) and no nulls. */
    private fun <T> viewJson(ser: KSerializer<T>, v: T): JsonElement = VIEW_JSON.encodeToJsonElement(ser, v)
    private fun obj(vararg pairs: Pair<String, JsonElement>) = buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }
    private fun JsonObject.str(): RequestBody = json.encodeToString(JsonObject.serializer(), this).toRequestBody(JSON)
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private companion object {
        val JSON = "application/json".toMediaType()
        val VIEW_JSON = Json { encodeDefaults = true; explicitNulls = false }
    }
}
