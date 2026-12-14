package com.erisdor.gnotes.data

/** Turns selected text and a pasted URL into a Markdown link, as the web and Linux apps do. Pure, so it is tested on the JVM. */
object LinkPaste {
    private val URL = Regex("""^https?://\S+$""")

    /** `[selected](url)` when [selected] is non-empty with no newline and [pasted] is a single URL (`]` escaped); else null. */
    fun wrap(selected: String, pasted: String): String? {
        if (selected.isEmpty() || selected.contains('\n')) return null
        val url = pasted.trim()
        if (!URL.matches(url)) return null
        return "[${selected.replace("]", "\\]")}]($url)"
    }
}
