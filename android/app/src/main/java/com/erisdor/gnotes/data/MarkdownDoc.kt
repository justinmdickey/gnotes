package com.erisdor.gnotes.data

/**
 * A note's Markdown as blocks, for the reading view. Line based like the web app's live preview: one source line is one
 * drawn line, nothing is re-flowed. Every block remembers where it sits in the note ([start]..[end]) so a tap can put the
 * cursor there and a checkbox can be ticked in the text. Pure Kotlin, tested without a device.
 */
sealed interface MdBlock {
    /** Offset of the block's first character in the note. */
    val start: Int
    /** Offset just after the block's last character (before its newline). */
    val end: Int

    data class Heading(val level: Int, val text: String, override val start: Int, override val end: Int) : MdBlock
    data class Paragraph(val text: String, override val start: Int, override val end: Int) : MdBlock
    data class Item(
        val depth: Int, val kind: Kind, val number: String, val text: String,
        /** Where its `[ ]` box starts in the note, for ticking; -1 when it has none. */
        val box: Int, override val start: Int, override val end: Int,
    ) : MdBlock {
        enum class Kind { Bullet, Number, Open, Done }
    }
    data class Quote(val text: String, override val start: Int, override val end: Int) : MdBlock
    data class Code(val lang: String, val code: String, override val start: Int, override val end: Int) : MdBlock
    data class Rule(override val start: Int, override val end: Int) : MdBlock
    data class Table(val header: List<String>, val align: List<Align>, val rows: List<List<String>>, override val start: Int, override val end: Int) : MdBlock {
        enum class Align { Start, Center, End }
    }
    /** A line that is only `![label](target)` or an attachment link `[name](att:id)`. */
    data class Embed(val label: String, val target: String, val image: Boolean, override val start: Int, override val end: Int) : MdBlock
}

object MarkdownDoc {
    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val ITEM = Regex("^(\\s*)(?:([-*+])|(\\d+)[.)])\\s+(?:\\[([ xX])]\\s+)?(.*)$")
    private val RULE = Regex("^\\s{0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
    private val FENCE = Regex("^\\s*(```+|~~~+)\\s*([\\w+#.-]*).*$")
    private val EMBED = Regex("^\\s*(!?)\\[([^\\]\\n]*)]\\(([^)\\s]+)\\)\\s*$")
    private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{1,}:?\\s*(\\|\\s*:?-{1,}:?\\s*)*\\|?\\s*$")

    fun parse(text: String): List<MdBlock> {
        val out = ArrayList<MdBlock>()
        val lines = text.split("\n")
        val starts = IntArray(lines.size)
        var p = 0
        for (i in lines.indices) { starts[i] = p; p += lines[i].length + 1 }
        fun endOf(i: Int) = starts[i] + lines[i].length

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) { i++; continue }

            val fence = FENCE.matchEntire(line)
            if (fence != null) {
                val mark = fence.groupValues[1]
                var j = i + 1
                while (j < lines.size && !lines[j].trimStart().startsWith(mark)) j++
                val body = lines.subList(i + 1, minOf(j, lines.size))
                val last = minOf(j, lines.size - 1)
                out += MdBlock.Code(fence.groupValues[2], body.joinToString("\n"), starts[i], endOf(last))
                i = last + 1; continue
            }

            val h = HEADING.matchEntire(line)
            if (h != null) { out += MdBlock.Heading(h.groupValues[1].length, h.groupValues[2].trim().trimEnd('#').trimEnd(), starts[i], endOf(i)); i++; continue }

            if (RULE.matches(line)) { out += MdBlock.Rule(starts[i], endOf(i)); i++; continue }

            if (line.contains('|') && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1]) && lines[i + 1].contains('-')) {
                val header = cells(line)
                val sep = cells(lines[i + 1])
                if (header.isNotEmpty() && sep.size == header.size) {
                    val align = sep.map { c -> when { c.startsWith(":") && c.endsWith(":") -> MdBlock.Table.Align.Center; c.endsWith(":") -> MdBlock.Table.Align.End; else -> MdBlock.Table.Align.Start } }
                    var j = i + 2
                    val rows = ArrayList<List<String>>()
                    while (j < lines.size && lines[j].contains('|') && lines[j].isNotBlank()) {
                        val r = cells(lines[j])
                        rows += List(header.size) { k -> r.getOrElse(k) { "" } }
                        j++
                    }
                    out += MdBlock.Table(header, align, rows, starts[i], endOf(j - 1))
                    i = j; continue
                }
            }

            val e = EMBED.matchEntire(line)
            if (e != null && (e.groupValues[1] == "!" || e.groupValues[3].startsWith("att:"))) {
                out += MdBlock.Embed(e.groupValues[2], e.groupValues[3], e.groupValues[1] == "!", starts[i], endOf(i)); i++; continue
            }

            val item = ITEM.matchEntire(line)
            if (item != null) {
                val indent = item.groupValues[1].replace("\t", "  ").length
                val check = item.groupValues[4]
                val kind = when {
                    check == " " -> MdBlock.Item.Kind.Open
                    check.isNotEmpty() -> MdBlock.Item.Kind.Done
                    item.groupValues[3].isNotEmpty() -> MdBlock.Item.Kind.Number
                    else -> MdBlock.Item.Kind.Bullet
                }
                val box = if (check.isEmpty()) -1 else starts[i] + line.indexOf('[', item.groupValues[1].length)
                out += MdBlock.Item(indent / 2, kind, item.groupValues[3], item.groupValues[5], box, starts[i], endOf(i))
                i++; continue
            }

            if (line.trimStart().startsWith(">")) {
                var j = i
                val body = ArrayList<String>()
                while (j < lines.size && lines[j].trimStart().startsWith(">")) { body += lines[j].trimStart().removePrefix(">").removePrefix(" "); j++ }
                out += MdBlock.Quote(body.joinToString("\n"), starts[i], endOf(j - 1))
                i = j; continue
            }

            // A paragraph: this line and the plain lines right under it.
            var j = i + 1
            while (j < lines.size && plain(lines, j)) j++
            out += MdBlock.Paragraph(lines.subList(i, j).joinToString("\n") { it.trim() }, starts[i], endOf(j - 1))
            i = j
        }
        return out
    }

    private fun plain(lines: List<String>, j: Int): Boolean {
        val l = lines[j]
        if (l.isBlank() || HEADING.matches(l) || RULE.matches(l) || FENCE.matches(l) || ITEM.matches(l) || l.trimStart().startsWith(">")) return false
        val e = EMBED.matchEntire(l)
        if (e != null && (e.groupValues[1] == "!" || e.groupValues[3].startsWith("att:"))) return false
        if (l.contains('|') && j + 1 < lines.size && TABLE_SEP.matches(lines[j + 1]) && lines[j + 1].contains('-')) return false
        return true
    }

    /** The cells of one table row; `\|` is a bar inside a cell. */
    fun cells(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.substring(0, s.length - 1)
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var k = 0
        while (k < s.length) {
            val c = s[k]
            if (c == '\\' && k + 1 < s.length && s[k + 1] == '|') { cur.append('|'); k += 2; continue }
            if (c == '|') { out += cur.toString().trim(); cur.clear() } else cur.append(c)
            k++
        }
        out += cur.toString().trim()
        return out
    }
}

/** One line's text with its marks taken out, and what each stretch is. */
data class MdInline(val text: String, val spans: List<Span>) {
    data class Span(val start: Int, val end: Int, val kind: Kind, val target: String = "")
    enum class Kind { Bold, Italic, Strike, Code, Link, Wiki, Tag, Due }

    companion object {
        internal val TOKEN = Regex(
            "(`+)(.+?)\\1" +                                             // 1,2 code
                "|!?\\[\\[([^\\]\\n]+)]]" +                              // 3 wiki
                "|!?\\[([^\\]\\n]*)]\\(([^)\\s]+)\\)" +                  // 4,5 link
                "|\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*(?!\\*)" +                    // 6 bold
                "|__(?=\\S)(.+?)(?<=\\S)__" +                            // 7 bold
                "|~~(?=\\S)(.+?)(?<=\\S)~~" +                            // 8 strike
                "|(?<![*\\w])\\*(?=[^\\s*])(.+?)(?<=[^\\s*])\\*(?![*\\w])" +   // 9 italic
                "|(?<![_\\w])_(?=[^\\s_])(.+?)(?<=[^\\s_])_(?![_\\w])" +       // 10 italic
                "|(https?://[^\\s<>)\\]]+)" +                            // 11 bare address
                "|(?<![\\p{L}\\p{N}_/])#(\\p{L}[\\p{L}\\p{N}_/-]*)" +    // 12 tag
                "|(?<![\\S])@(\\d{4}-\\d{2}-\\d{2}(?: (?:[01]\\d|2[0-3]):[0-5]\\d)?(?: every (?:day|weekday|week|month))?)(?![\\p{L}\\p{N}])", // 13 due
        )

        /** [due] turns a written date (`2026-12-24 14:30 every week`) into the words to show for it. */
        fun parse(source: String, due: (String) -> String = { it }): MdInline {
            val sb = StringBuilder()
            val spans = ArrayList<Span>()
            walk(source, sb, spans, due)
            return MdInline(sb.toString(), spans)
        }

        private fun walk(s: String, sb: StringBuilder, spans: MutableList<Span>, due: (String) -> String) {
            var at = 0
            for (m in TOKEN.findAll(s)) {
                sb.append(s, at, m.range.first)
                at = m.range.last + 1
                val g = m.groups
                val from = sb.length
                fun nested(kind: Kind, inner: String) { walk(inner, sb, spans, due); spans += Span(from, sb.length, kind) }
                when {
                    g[2] != null -> { sb.append(g[2]!!.value); spans += Span(from, sb.length, Kind.Code) }
                    g[3] != null -> { val t = g[3]!!.value; sb.append(t.substringAfter('|')); spans += Span(from, sb.length, Kind.Wiki, t.substringBefore('|')) }
                    g[5] != null -> { val label = g[4]!!.value.ifBlank { g[5]!!.value }; walk(label, sb, spans, due); spans += Span(from, sb.length, Kind.Link, g[5]!!.value) }
                    g[6] != null -> nested(Kind.Bold, g[6]!!.value)
                    g[7] != null -> nested(Kind.Bold, g[7]!!.value)
                    g[8] != null -> nested(Kind.Strike, g[8]!!.value)
                    g[9] != null -> nested(Kind.Italic, g[9]!!.value)
                    g[10] != null -> nested(Kind.Italic, g[10]!!.value)
                    g[11] != null -> { val u = g[11]!!.value.trimEnd('.', ',', ';', ':', '!', '?'); sb.append(u); spans += Span(from, sb.length, Kind.Link, u); sb.append(g[11]!!.value.substring(u.length)) }
                    g[12] != null -> { sb.append('#').append(g[12]!!.value); spans += Span(from, sb.length, Kind.Tag, g[12]!!.value) }
                    g[13] != null -> { sb.append(due(g[13]!!.value)); spans += Span(from, sb.length, Kind.Due, g[13]!!.value) }
                }
            }
            sb.append(s, at, s.length)
        }
    }
}
