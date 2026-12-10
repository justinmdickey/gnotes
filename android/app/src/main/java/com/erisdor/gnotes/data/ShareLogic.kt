package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.CreatedInvite
import com.erisdor.gnotes.model.ShareInfo
import com.erisdor.gnotes.model.UserSummary

object ShareLogic {
    val ROLES = listOf("viewer" to "Can view", "editor" to "Can edit")

    fun roleLabel(role: String) = ROLES.firstOrNull { it.first == role }?.second ?: role

    /** People who could still be added: everyone except yourself and those already shared with, matching the typed text. */
    fun candidates(users: List<UserSummary>, shares: List<ShareInfo>, me: String, query: String): List<UserSummary> {
        val q = query.trim().lowercase()
        val have = shares.map { it.username }.toSet()
        return users.filter { it.username != me && it.username !in have && (q.isEmpty() || it.username.lowercase().contains(q) || it.displayName.lowercase().contains(q)) }
            .sortedBy { it.displayName.ifBlank { it.username }.lowercase() }
    }

    /** The link to send: the server's own when it gives one, else the join path on the server the app talks to. */
    fun inviteUrl(baseUrl: String, i: CreatedInvite) = i.url ?: "${baseUrl.trimEnd('/')}/join/${i.token}"
}
