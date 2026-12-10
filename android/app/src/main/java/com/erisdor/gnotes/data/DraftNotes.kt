package com.erisdor.gnotes.data

/** A note that is being made opens on a local id (`draft-…`) so the editor appears at once. */
object DraftNotes {
    private const val PREFIX = "draft-"
    fun newId() = PREFIX + java.util.UUID.randomUUID().toString()
    fun isDraft(id: String) = id.startsWith(PREFIX)
}
