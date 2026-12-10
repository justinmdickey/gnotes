package com.erisdor.gnotes.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes of the app's own routes (`/api/...`, server/src/ modules; mirrored by web/src/lib/api.ts). Optional fields have defaults.

/** A checkbox line in a note, from the server's task index. */
@Serializable
data class TaskItem(
    val note: String,
    val title: String = "",
    val notebook: String? = null,
    /** 0-based line in the note's text. */
    val line: Int = 0,
    /** The task without its `- [ ]` or due date. */
    val text: String = "",
    val done: Boolean = false,
    /** `YYYY-MM-DD`, from an `@YYYY-MM-DD` in the line. */
    val due: String? = null,
    /** `HH:MM`, 24-hour, local time: a reminder at that moment. */
    val time: String? = null,
    /** `day`, `weekday`, `week` or `month`. */
    val repeat: String? = null,
    val column: String? = null,
) {
    val key: String get() = "$note:$line"
}

@Serializable
data class TasksReply(val tasks: List<TaskItem> = emptyList())

@Serializable
data class SnippetPart(val text: String = "", val hit: Boolean = false)

@Serializable
data class SearchResult(
    val note: String,
    val title: String = "",
    val snippet: List<SnippetPart> = emptyList(),
    /** `text` (full-text) or `meaning` (semantic). */
    val source: String = "text",
    val file: String? = null,
)

@Serializable
data class SearchReply(val results: List<SearchResult> = emptyList())

@Serializable
data class Backlink(
    val id: String,
    val title: String = "",
    @SerialName("notebook_id") val notebookId: String? = null,
    @SerialName("updated_at") val updatedAt: Long = 0,
)

@Serializable
data class TagInfo(val tag: String, val count: Int = 0)

@Serializable
data class TagNote(
    val id: String,
    val title: String = "",
    @SerialName("notebook_id") val notebookId: String? = null,
    @SerialName("updated_at") val updatedAt: Long = 0,
)

@Serializable
data class TrashItem(
    @SerialName("resource_type") val resourceType: String,
    val id: String,
    val name: String = "",
    @SerialName("deleted_at") val deletedAt: Long = 0,
    @SerialName("purge_at") val purgeAt: Long = 0,
)

@Serializable
data class NoteVersion(
    val id: Long,
    @SerialName("user_id") val userId: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("created_at") val createdAt: Long = 0,
)

@Serializable
data class VersionText(val text: String = "")

@Serializable
data class ShareInfo(
    val id: String,
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    val role: String = "viewer",
)

@Serializable
data class UserSummary(
    val id: String,
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
)

@Serializable
data class CreatedInvite(val id: String = "", val token: String = "", @SerialName("expires_at") val expiresAt: Long = 0, val url: String? = null)

@Serializable
data class PendingInvite(
    val id: String,
    @SerialName("resource_type") val resourceType: String? = null,
    @SerialName("resource_id") val resourceId: String? = null,
    val role: String = "editor",
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("expires_at") val expiresAt: Long = 0,
)

@Serializable
data class InvitePreview(val inviter: String = "", val shared: String? = null, @SerialName("expires_at") val expiresAt: Long = 0)

@Serializable
data class Features(
    val transcription: Boolean = false,
    @SerialName("live_transcription") val liveTranscription: Boolean = false,
    @SerialName("photo_text") val photoText: Boolean = false,
    val summaries: Boolean = false,
    @SerialName("semantic_search") val semanticSearch: Boolean = false,
    val ask: Boolean = false,
    @SerialName("ask_actions") val askActions: Boolean = false,
    @SerialName("max_upload") val maxUpload: Long = 0,
    val version: String = "",
)

@Serializable
data class NoteSummaryText(val summary: String? = null, val stale: Boolean = false, @SerialName("created_at") val createdAt: Long = 0)

@Serializable
data class AiText(val original: String = "", val text: String = "")

@Serializable
data class AttachmentMeta(
    val id: String,
    @SerialName("note_id") val noteId: String = "",
    val filename: String = "",
    val mime: String = "",
    val size: Long = 0,
)

@Serializable
data class ApiKeyInfo(
    val id: String,
    val name: String = "",
    val scope: String = "read",
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("last_used_at") val lastUsedAt: Long? = null,
    /** The notebook the key is limited to; null for all notes. */
    @SerialName("notebook_id") val notebookId: String? = null,
    @SerialName("notebook_name") val notebookName: String? = null,
)

@Serializable
data class NewApiKey(val key: ApiKeyInfo, val token: String)

@Serializable
data class Me(
    val id: String = "",
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("is_admin") val isAdmin: Boolean = false,
    @SerialName("scribe_access") val scribeAccess: String = "add",
    /** The notebook the person picked for Today; null for the default, a top-level notebook named Daily. */
    @SerialName("daily_notebook_id") val dailyNotebookId: String? = null,
)

@Serializable
data class AdminUser(
    val id: String,
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("is_admin") val isAdmin: Boolean = false,
    val disabled: Boolean = false,
    @SerialName("created_at") val createdAt: Long = 0,
)

@Serializable
data class ServiceSettings(
    val enabled: Boolean = false,
    val url: String = "",
    val model: String = "",
    @SerialName("has_key") val hasKey: Boolean = false,
    @SerialName("from_env") val fromEnv: Boolean = false,
    @SerialName("realtime_url") val realtimeUrl: String? = null,
)

@Serializable
data class AdminSettings(
    val whisper: ServiceSettings = ServiceSettings(),
    val vision: ServiceSettings = ServiceSettings(),
    val summary: ServiceSettings = ServiceSettings(),
    val embed: ServiceSettings = ServiceSettings(),
)

@Serializable
data class ImportResult(val notes: Int = 0, val notebooks: Int = 0, val attachments: Int = 0, val skipped: List<String> = emptyList(), @SerialName("notebook_id") val notebookId: String? = null)

@Serializable
data class AskMessage(val role: String, val text: String)

@Serializable
data class AskNote(val n: Int = 0, val note: String = "", val title: String = "", val snippet: List<SnippetPart> = emptyList())

@Serializable
data class AskSources(val query: String = "", val terms: List<String> = emptyList(), val notes: List<AskNote> = emptyList())

@Serializable
data class AskDone(val answer: String? = null, val cited: List<Int> = emptyList())

@Serializable
data class AskAction(
    val kind: String = "",
    val note: String = "",
    val title: String = "",
    val text: String = "",
    val before: String? = null,
    val after: String? = null,
    val line: Int? = null,
)

@Serializable
data class OkReply(val ok: Boolean = true, val next: String? = null, val message: String? = null)

@Serializable
data class IdReply(val id: String = "", val note: String? = null)

/** One choice of a choice property; [style] is `plain`, `accent` or `strong`. */
@Serializable
data class PropOption(val id: String, val label: String = "", val style: String = "plain")

/** One property of a note type, as `GET /api/types` lists it. */
@Serializable
data class PropDef(
    val id: String,
    val name: String = "",
    /** `text`, `number`, `date`, `choice`, `rating` or `link`; others may come later and are skipped. */
    val kind: String = "text",
    val options: List<PropOption> = emptyList(),
    val unit: String? = null,
    @SerialName("unit_before") val unitBefore: Boolean = false,
    /** A link that holds a list of notes. */
    val multi: Boolean = false,
)

/** A note type: yours, and other people's that a note you can see uses. */
@Serializable
data class NoteType(
    val id: String,
    val name: String = "",
    val icon: String = "note",
    val mine: Boolean = false,
    val position: Int = 0,
    val deleted: Boolean = false,
    @SerialName("note_count") val noteCount: Int = 0,
    val properties: List<PropDef> = emptyList(),
)

@Serializable
data class TypesReply(val types: List<NoteType> = emptyList())

/** Notes whose link properties point at a note, grouped by type and property (`GET /api/notes/{id}/relations`). */
@Serializable
data class RelationGroup(
    @SerialName("type_id") val typeId: String = "",
    @SerialName("type_name") val typeName: String = "",
    @SerialName("prop_id") val propId: String = "",
    @SerialName("prop_name") val propName: String = "",
    val notes: List<Backlink> = emptyList(),
)

@Serializable
data class RelationsReply(val groups: List<RelationGroup> = emptyList())

// --- saved views (Phase 3; `/api/views`, `/api/query`, mirrored by web/src/lib/api.ts) ---

/** One condition of a view; `empty` and `not_empty` take no value, a choice takes an option id or a list of them. */
@Serializable
data class ViewCond(val field: String, val op: String, val value: kotlinx.serialization.json.JsonElement? = null)

@Serializable
data class ViewSort(val field: String, val dir: String = "asc")

/** A view is always over one type, which gives the table its columns. */
@Serializable
data class ViewQuery(
    @SerialName("type_id") val typeId: String,
    @SerialName("where") val conds: List<ViewCond> = emptyList(),
    val sort: List<ViewSort> = emptyList(),
)

/** The layout is kept as the server sent it, so keys this version doesn't know (a board's) go back unchanged. */
@Serializable
data class SavedView(
    val id: String,
    val name: String = "",
    val query: ViewQuery,
    val layout: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val position: Int = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    /** How many notes it holds now; null when its type is gone. */
    val count: Int? = null,
)

@Serializable
data class ViewsReply(val views: List<SavedView> = emptyList())

@Serializable
data class ViewRow(
    val id: String,
    val title: String = "",
    @SerialName("notebook_id") val notebookId: String? = null,
    @SerialName("updated_at") val updatedAt: Long = 0,
    val pinned: Boolean = false,
    val tags: List<String> = emptyList(),
    /** The stored values by property id: numbers, text, option ids, note ids. */
    val props: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
)

/** A condition or sort key whose property was removed, which the run skipped. */
@Serializable
data class ViewIgnored(val field: String = "", @SerialName("in") val where: String = "")

@Serializable
data class ViewRun(
    val total: Int = 0,
    @SerialName("type_total") val typeTotal: Int = 0,
    val ignored: List<ViewIgnored> = emptyList(),
    val rows: List<ViewRow> = emptyList(),
    /** The titles of the notes the rows link to, by id. */
    val links: Map<String, String> = emptyMap(),
)
