package com.erisdor.gnotes.data

/** Photos, voice memos and files in a note: lines like `![Photo](att:ID)` (photo or memo) and `[name](att:ID)` (file). */
object AttachLogic {
    enum class Kind { Photo, Memo, File }

    data class Embed(val id: String, val label: String, val file: Boolean, val line: Int)

    private const val PREFIX = "(?:#{1,6}\\s+|>\\s?|[-*+]\\s+(?:\\[[ xX]\\]\\s+)?|\\d+[.)]\\s+)?"
    private const val ID = "[0-9a-f-]{36}"
    private val EMBED = Regex("^\\s*$PREFIX!\\[([^\\]\\n]*)\\]\\(att:($ID)\\)\\s*$")
    private val FILE = Regex("^\\s*$PREFIX\\[([^\\]\\n]*)\\]\\(att:($ID)\\)\\s*$")

    /** Every attachment line of the note, in order. */
    fun find(text: String): List<Embed> = text.split("\n").mapIndexedNotNull { i, l ->
        EMBED.matchEntire(l)?.let { Embed(it.groupValues[2], it.groupValues[1], false, i) }
            ?: FILE.matchEntire(l)?.let { Embed(it.groupValues[2], it.groupValues[1], true, i) }
    }

    fun kindOf(e: Embed, mime: String?): Kind = when {
        e.file -> Kind.File
        mime != null && mime.startsWith("audio/") -> Kind.Memo
        mime != null && mime.startsWith("image/") -> Kind.Photo
        e.label.contains("memo", true) || e.label.contains("voice", true) || e.label.contains("record", true) -> Kind.Memo
        else -> Kind.Photo
    }

    private fun clean(s: String) = s.replace(Regex("[\\[\\]\\n]"), "")

    fun embedLine(label: String, id: String, file: Boolean) = (if (file) "" else "!") + "[" + clean(label) + "](att:$id)"

    /**
     * Puts the embed on its own line at the cursor (or at the end), like the web app: the first line is the title and is never taken over.
     * Returns the new text and where the cursor goes, on the line after the embed.
     */
    fun insert(text: String, cursor: Int, line: String, atEnd: Boolean = false): Pair<String, Int> {
        val pos = if (atEnd) text.length else cursor.coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', pos - 1).let { if (pos == 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', pos).let { if (it < 0) text.length else it }
        val isFirst = lineStart == 0
        val empty = text.substring(lineStart, lineEnd).isBlank() && !isFirst
        val from = if (empty) lineStart else lineEnd
        val before = if (empty) "" else "\n"
        val hasNext = lineEnd < text.length
        val nextBlank = hasNext && text.substring(lineEnd + 1).substringBefore('\n').isBlank()
        val after = if (nextBlank) "" else "\n"
        val out = text.substring(0, from) + before + line + after + text.substring(lineEnd)
        return out to from + before.length + line.length + 1
    }

    /** Text under an embed (a transcript or the words read from a photo): onto the empty line left there, or a new one. Null if the embed is gone. */
    fun writeUnder(text: String, id: String, body: String): String? {
        val lines = text.split("\n").toMutableList()
        val i = lines.indexOfFirst { it.contains("att:$id") }
        if (i < 0) return null
        if (i + 1 < lines.size && lines[i + 1].isBlank()) lines[i + 1] = body else lines.add(i + 1, body)
        return lines.joinToString("\n")
    }

    /** Takes the embed's line out of the note; text under it stays. */
    fun remove(text: String, id: String): String {
        val lines = text.split("\n").toMutableList()
        val i = lines.indexOfFirst { it.contains("att:$id") }
        if (i < 0) return text
        lines.removeAt(i)
        return lines.joinToString("\n")
    }

    fun humanSize(bytes: Long): String = when {
        bytes >= 1L shl 20 -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1048576.0)
        bytes >= 1L shl 10 -> "${bytes shr 10} KB"
        else -> "$bytes B"
    }
}

/** An attachment link shown as just its label: original text [start, end) is drawn as [label]. */
data class Collapse(val start: Int, val end: Int, val label: String)

/** Offsets between the real note text and the text drawn with attachment links collapsed to their labels. */
class CollapseMap(val spans: List<Collapse>) {
    fun toDisplay(o: Int): Int {
        var shift = 0
        for (c in spans) {
            if (c.end <= o) shift += c.label.length - (c.end - c.start)
            else if (c.start < o) return c.start + shift + c.label.length
            else break
        }
        return o + shift
    }

    fun toOriginal(t: Int): Int {
        var shift = 0
        for (c in spans) {
            val ds = c.start + shift
            val de = ds + c.label.length
            if (t <= ds) return t - shift
            if (t < de) return if (t - ds < c.label.length / 2) c.start else c.end
            shift += c.label.length - (c.end - c.start)
        }
        return t - shift
    }

    companion object {
        private val LINK = Regex("!?\\[([^\\]\\n]*)\\]\\(att:[0-9a-f-]{36}\\)")
        fun of(text: String) = CollapseMap(LINK.findAll(text).map { Collapse(it.range.first, it.range.last + 1, it.groupValues[1].ifBlank { "Attachment" }) }.toList())
    }
}
