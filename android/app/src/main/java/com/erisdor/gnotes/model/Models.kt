package com.erisdor.gnotes.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes of /api/v1 (docs/API.md, server/src/v1.rs). Every optional field has a default; unknown keys are ignored.

/** A notebook as `GET /api/tree` lists it (times are epoch milliseconds there). */
@Serializable
data class Notebook(
    val id: String,
    @SerialName("parent_id") val parentId: String? = null,
    val name: String = "",
    val owner: String = "",
    val role: String = "owner",
    @SerialName("updated_at") val updatedAt: Long = 0,
    /** Has a share of its own, given by you or to you. */
    val shared: Boolean = false,
    @SerialName("shared_with") val sharedWith: List<String> = emptyList(),
)

/** A note as `GET /api/tree` lists it. */
@Serializable
data class NoteSummary(
    val id: String,
    @SerialName("notebook_id") val notebookId: String? = null,
    val title: String = "",
    val preview: String = "",
    val owner: String = "",
    val role: String = "owner",
    @SerialName("updated_at") val updatedAt: Long = 0,
    val shared: Boolean = false,
    @SerialName("shared_with") val sharedWith: List<String> = emptyList(),
    /** Its checkboxes are a plain list, kept out of Tasks. */
    @SerialName("hide_tasks") val hideTasks: Boolean = false,
    val pinned: Boolean = false,
) {
    val canEdit: Boolean get() = role == "owner" || role == "editor"
}

@Serializable
data class SharedRoot(
    @SerialName("share_id") val shareId: String = "",
    @SerialName("resource_type") val resourceType: String = "",
    @SerialName("resource_id") val resourceId: String = "",
    val hidden: Boolean = false,
)

@Serializable
data class Tree(
    val notebooks: List<Notebook> = emptyList(),
    val notes: List<NoteSummary> = emptyList(),
    val shared: List<SharedRoot> = emptyList(),
)

@Serializable
data class Note(
    val id: String,
    @SerialName("notebook_id") val notebookId: String? = null,
    val title: String = "",
    val owner: String = "",
    val role: String = "owner",
    @SerialName("updated_at") val updatedAt: String = "",
    val pinned: Boolean = false,
    val version: String = "",
    val text: String = "",
) {
    val canEdit: Boolean get() = role == "owner" || role == "editor"
}

/** `POST /api/auth/login` answer (the app's own route). */
@Serializable
data class LoginUser(
    val id: String = "",
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
)

/** `POST /api/me/keys` answer: the token is shown once. */
@Serializable
data class NewKey(val token: String, val key: KeyRef? = null) {
    @Serializable data class KeyRef(val id: String = "")
}

@Serializable
data class ApiError(val error: String = "", val message: String = "")

/**
 * What the app keeps after sign-in. [token] is a `gnk_…` API key minted at sign-in (note text, `/api/v1`); [cookie] is the
 * login session's cookie value (everything else, the app's own routes). A session without a cookie is from v0.1 and is
 * asked to sign in again.
 */
data class Session(
    val baseUrl: String, val token: String, val username: String, val displayName: String, val cookie: String? = null,
    /** The id of the key minted at sign-in, so signing out can revoke it; null for a session from before the app kept it. */
    val keyId: String? = null,
)
