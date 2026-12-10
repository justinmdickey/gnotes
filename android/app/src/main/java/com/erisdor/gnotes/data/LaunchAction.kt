package com.erisdor.gnotes.data

/** What an outside caller asked the app to do: a launcher shortcut, the widget, or the system share sheet. */
sealed interface LaunchAction {
    data object NewNote : LaunchAction
    data object Today : LaunchAction

    /** [images] are content addresses, read when the note is made. */
    data class Share(val subject: String, val text: String, val images: List<String>) : LaunchAction
}

object LaunchActions {
    const val NEW_NOTE = "com.erisdor.gnotes.action.NEW_NOTE"
    const val TODAY = "com.erisdor.gnotes.action.TODAY"
    private const val SEND = "android.intent.action.SEND"
    private const val SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"

    /** Reads an intent's pieces, or null when there is nothing for the app to do. */
    fun from(action: String?, type: String?, subject: String?, text: String?, streams: List<String>): LaunchAction? = when (action) {
        NEW_NOTE -> LaunchAction.NewNote
        TODAY -> LaunchAction.Today
        SEND, SEND_MULTIPLE -> {
            val images = if (type?.startsWith("image/") == true) streams else emptyList()
            val body = text.orEmpty().trim()
            if (body.isEmpty() && images.isEmpty()) null else LaunchAction.Share(subject.orEmpty().trim(), body, images)
        }
        else -> null
    }

    /** A shared page arrives as a title and an address; the title becomes the note's first line, which is its title. */
    fun noteText(subject: String, text: String, imageCount: Int): String {
        val body = text.trim()
        if (subject.isNotEmpty() && body.isNotEmpty() && !body.startsWith(subject)) return "$subject\n\n$body"
        if (body.isNotEmpty()) return body
        if (subject.isNotEmpty()) return subject
        return if (imageCount == 1) "Shared photo" else "Shared photos"
    }

    /** Puts attachment lines under the text, each on its own line. */
    fun withEmbeds(text: String, lines: List<String>): String =
        if (lines.isEmpty()) text else text.trimEnd() + "\n\n" + lines.joinToString("\n")
}
