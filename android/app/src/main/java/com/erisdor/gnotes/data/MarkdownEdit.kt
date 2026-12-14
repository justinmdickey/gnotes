package com.erisdor.gnotes.data

/** A text and its selection, [start] to [end] (equal when it is just a cursor). */
data class Edit(val text: String, val start: Int, val end: Int = start)

/** Markdown editing the format bar and the keyboard use. Pure functions on text and selection, so they are tested on the JVM. */
object MarkdownEdit {
    private val BLOCK = Regex("""^(\s*)(#{1,6} |- \[[ xX]\] |[-*] |\d+\. |> )""")

    /** Wraps the selection in [mark] (`**`, `*`, `~~`, `` ` ``), or unwraps it when already wrapped; a bare cursor gets an empty pair. */
    /** Where an open `[[` sits before the cursor (on this line, no `]]` after it yet) and what has been typed after it; else null. */
    fun wikiQuery(text: String, cursor: Int): Pair<Int, String>? {
        if (cursor < 2 || cursor > text.length) return null
        val from = lineStart(text, cursor)
        val open = text.lastIndexOf("[[", cursor - 2).let { if (text.startsWith("[[", cursor - 2)) cursor - 2 else it }
        if (open < from) return null
        val typed = text.substring(open + 2, cursor)
        return if (typed.contains(']') || typed.contains('[')) null else open to typed
    }

    /** Finishes the link started at [open]: `[[` and what was typed become `[[Title]]`, with the cursor after it. */
    fun completeWiki(e: Edit, open: Int, title: String): Edit {
        val tail = if (e.text.startsWith("]]", e.start)) e.start + 2 else e.start
        val link = "[[$title]]"
        return Edit(e.text.substring(0, open) + link + e.text.substring(tail), open + link.length)
    }

    fun toggleInline(e: Edit, mark: String): Edit {
        val (t, a, b) = Triple(e.text, minOf(e.start, e.end), maxOf(e.start, e.end))
        val n = mark.length
        if (a >= n && b + n <= t.length && t.substring(a - n, a) == mark && t.substring(b, b + n) == mark)
            return Edit(t.removeRange(b, b + n).removeRange(a - n, a), a - n, b - n)
        if (b - a >= 2 * n && t.substring(a, a + n) == mark && t.substring(b - n, b) == mark)
            return Edit(t.substring(0, a) + t.substring(a + n, b - n) + t.substring(b), a, b - 2 * n)
        return Edit(t.substring(0, a) + mark + t.substring(a, b) + mark + t.substring(b), a + n, b + n)
    }

    private fun lineStart(t: String, i: Int) = t.lastIndexOf('\n', (i - 1).coerceAtLeast(0)).let { if (i == 0) 0 else it + 1 }

    private fun lineEnd(t: String, i: Int) = t.indexOf('\n', i).let { if (it < 0) t.length else it }

    /** Makes the line with the cursor (or each selected line) start with [prefix] (`# `, `- `, `- [ ] `, `1. `, `> `, or "" for body); pressing it again removes it. */
    fun setBlock(e: Edit, prefix: String): Edit {
        val a = minOf(e.start, e.end); val b = maxOf(e.start, e.end)
        val from = lineStart(e.text, a); val to = lineEnd(e.text, b)
        val lines = e.text.substring(from, to).split("\n")
        val allSame = prefix.isNotEmpty() && lines.all { BLOCK.find(it)?.groupValues?.get(2)?.let { m -> sameKind(m, prefix) } == true }
        var delta = 0; var firstDelta = 0
        val out = lines.mapIndexed { i, l ->
            val m = BLOCK.find(l)
            val indent = m?.groupValues?.get(1).orEmpty()
            val body = if (m != null) l.substring(m.value.length) else l
            val newPrefix = if (allSame) "" else if (prefix == "1. ") "${i + 1}. " else prefix
            val r = indent + newPrefix + body
            delta += r.length - l.length; if (i == 0) firstDelta = r.length - l.length
            r
        }
        val text = e.text.substring(0, from) + out.joinToString("\n") + e.text.substring(to)
        return Edit(text, (a + firstDelta).coerceAtLeast(from), (b + delta).coerceAtLeast(from))
    }

    private fun sameKind(m: String, prefix: String) = m == prefix || (prefix == "1. " && m.matches(Regex("""\d+\. """))) || (prefix.startsWith("#") && m == prefix)

    /** Indents (+1) or outdents (-1) the selected lines by two spaces; only list lines, the way the web's Tab works. */
    fun indent(e: Edit, dir: Int): Edit {
        val a = minOf(e.start, e.end); val b = maxOf(e.start, e.end)
        val from = lineStart(e.text, a); val to = lineEnd(e.text, b)
        var delta = 0; var first = 0
        val out = e.text.substring(from, to).split("\n").mapIndexed { i, l ->
            val r = when {
                dir > 0 && BLOCK.containsMatchIn(l) -> "  $l"
                dir < 0 && l.startsWith("  ") -> l.substring(2)
                dir < 0 && l.startsWith(" ") -> l.substring(1)
                else -> l
            }
            delta += r.length - l.length; if (i == 0) first = r.length - l.length; r
        }
        return Edit(e.text.substring(0, from) + out.joinToString("\n") + e.text.substring(to), (a + first).coerceAtLeast(from), (b + delta).coerceAtLeast(from))
    }

    /**
     * What the Markdown text field does with one change the keyboard made: a URL pasted over selected text becomes a Markdown link
     * ([LinkPaste]), attachment links stay whole ([EmbedGuard]), and a newline continues a list ([afterEnter]). [before] is the text and
     * selection before the change, [after] as the keyboard left them.
     */
    fun typed(before: Edit, after: Edit): Edit {
        val a = minOf(before.start, before.end); val b = maxOf(before.start, before.end)
        if (b > a) {
            val sel = before.text.substring(a, b)
            val ins = after.text.substring(a, after.text.length - (before.text.length - b))
            if (ins.length > 1 && !ins.contains('\n')) LinkPaste.wrap(sel, ins)?.let { link ->
                return Edit(before.text.substring(0, a) + link + before.text.substring(b), a + link.length)
            }
        }
        val g = EmbedGuard.apply(before.text, after.text, after.start, after.end)
        val guarded = if (g.text == after.text && g.start == after.start && g.end == after.end) after else Edit(g.text, g.start, g.end)
        val fixed = afterEnter(Edit(before.text, before.start), Edit(guarded.text, guarded.start))
        return if (fixed.text == guarded.text) guarded else fixed
    }

    /**
     * After the user typed a newline: if the line before it was a list item, start the next one the same way (a checkbox starts unticked,
     * a number counts up); on an empty item, remove the item instead and end the list. [before] is the text and cursor before the newline.
     */
    fun afterEnter(before: Edit, after: Edit): Edit {
        if (after.text.length != before.text.length + 1 || after.start != before.start + 1 || after.text.getOrNull(before.start) != '\n') return after
        val ls = lineStart(before.text, before.start)
        val line = before.text.substring(ls, before.start)
        val m = BLOCK.find(line) ?: return after
        val mark = m.groupValues[2]
        if (mark.startsWith("#") || mark == "> " && false) return after
        val rest = line.substring(m.value.length)
        if (rest.isBlank()) {                                                   // empty item: leave the list
            return Edit(before.text.substring(0, ls) + before.text.substring(before.start), ls)
        }
        val next = when {
            mark.startsWith("- [") -> "- [ ] "
            mark.matches(Regex("""\d+\. """)) -> "${mark.dropLast(2).toInt() + 1}. "
            else -> mark
        }
        val ins = m.groupValues[1] + next
        return Edit(after.text.substring(0, after.start) + ins + after.text.substring(after.start), after.start + ins.length)
    }

    /** Ticks or unticks the checkbox on the line at [offset] when [offset] falls on its `[ ]`/`[x]`; null when it isn't a checkbox. */
    fun toggleCheckboxAt(text: String, offset: Int): Edit? {
        if (offset < 0 || offset > text.length) return null
        val ls = lineStart(text, offset)
        val m = Regex("""^(\s*[-*] )\[([ xX])]""").find(text.substring(ls, lineEnd(text, offset))) ?: return null
        val boxStart = ls + m.groupValues[1].length
        if (offset < boxStart - 1 || offset > boxStart + 3) return null
        val now = if (m.groupValues[2] == " ") "x" else " "
        return Edit(text.substring(0, boxStart + 1) + now + text.substring(boxStart + 2), offset)
    }

    /** Puts `@date` at the end of the cursor's line (replacing one already there). */
    fun setDue(e: Edit, date: String?, time: String? = null, repeat: String? = null): Edit {
        val ls = lineStart(e.text, e.start); val le = lineEnd(e.text, e.start)
        val line = e.text.substring(ls, le)
        val newLine = TasksLogic.setWhen(line, date, time, repeat)
        return Edit(e.text.substring(0, ls) + newLine + e.text.substring(le), (ls + newLine.length))
    }

    /** What the cursor is inside, for the "Open" chip: a `[[title]]`, a web address, or a `#tag`. */
    sealed interface Target { data class Wiki(val title: String) : Target; data class Url(val url: String) : Target; data class Tag(val tag: String) : Target }

    fun targetAt(text: String, cursor: Int): Target? {
        val ls = lineStart(text, cursor); val le = lineEnd(text, cursor)
        val line = text.substring(ls, le); val c = cursor - ls
        Regex("""\[\[([^\]\n]+)]]""").findAll(line).firstOrNull { c in it.range.first..it.range.last + 1 }?.let { return Target.Wiki(it.groupValues[1]) }
        Regex("""https?://[^\s<>)\]]+""").findAll(line).firstOrNull { c in it.range.first..it.range.last + 1 }?.let { return Target.Url(it.value.trimEnd('.', ',', ';', ':', '!', '?')) }
        Regex("""(?<![\p{L}\p{N}_/])#(\p{L}[\p{L}\p{N}_/-]*)""").findAll(line).firstOrNull { c in it.range.first..it.range.last + 1 }?.let { return Target.Tag(it.groupValues[1]) }
        return null
    }
}
