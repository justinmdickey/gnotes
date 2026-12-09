package com.erisdor.gnotes.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes of /api/v1 (docs/API.md, server/src/v1.rs). Every optional field has a default; unknown keys are ignored.

@Serializable
data class Notebook(
    val id: String,
    @SerialName("parent_id") val parentId: String? = null,
    val name: String = "",
    val owner: String = "",
    val role: String = "owner",
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class NoteSummary(
    val id: String,
    @SerialName("notebook_id") val notebookId: String? = null,
    val title: String = "",
    val preview: String = "",
    val owner: String = "",
    val role: String = "owner",
    @SerialName("updated_at") val updatedAt: String = "",
    val pinned: Boolean = false,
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
data class NewKey(val token: String)

@Serializable
data class ApiError(val error: String = "", val message: String = "")

/** What the app keeps after sign-in. [token] is a `gnk_…` API key minted at sign-in. */
data class Session(val baseUrl: String, val token: String, val username: String, val displayName: String)
