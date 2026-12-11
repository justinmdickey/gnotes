package com.erisdor.gnotes.data

/**
 * The "/" menu, the same list as the web editor's (web/src/lib/slash.ts): type a slash at the start of a line or after a space, then pick a
 * style or something to add. Pure functions on text, tested on the JVM. The emoji picker is left out: the keyboard has emoji.
 */
object SlashMenu {
    enum class Section(val title: String) { Text("Text"), Add("Add"), Ai("AI") }

    /** [prefix] is the line mark for a style item; [aliases] are other words that find it. */
    enum class Item(val label: String, val icon: String, val section: Section, val prefix: String? = null, val aliases: List<String> = emptyList()) {
        Title("Title", "textformat", Section.Text, "# ", listOf("h1")),
        Heading("Heading", "textformat", Section.Text, "## ", listOf("h2", "header")),
        Subheading("Subheading", "textformat", Section.Text, "### ", listOf("h3")),
        Body("Body", "textformat", Section.Text, "", listOf("text", "paragraph", "plain")),
        Checklist("Checklist", "checklist", Section.Text, "- [ ] ", listOf("todo", "task", "checkbox")),
        Bullets("Bulleted List", "bullets", Section.Text, "- ", listOf("bullets", "ul", "list")),
        Numbers("Numbered List", "numbers", Section.Text, "1. ", listOf("number", "ol", "list")),
        Quote("Quote", "quote", Section.Text, "> ", listOf("blockquote")),
        Code("Code Block", "code", Section.Add, null, listOf("fence")),
        Table("Table", "table", Section.Add, null, listOf("grid")),
        Kanban("Kanban Board", "board", Section.Add, null, listOf("board", "kanban", "columns", "trello")),
        Photo("Photo", "camera", Section.Add, null, listOf("image", "picture")),
        File("File", "file", Section.Add, null, listOf("attach", "attachment")),
        Voice("Voice Memo", "mic", Section.Add, null, listOf("record", "audio")),
        Prompt("AI Prompt", "sparkle", Section.Ai, null, listOf("ai", "prompt", "write")),
        Tidy("Tidy Up", "broom", Section.Ai, null, listOf("clean up", "format", "improve")),
    }

    /** An open "/query": [from] is the slash's offset, [typed] what follows it up to the caret. */
    data class Query(val from: Int, val typed: String)

    private val TRIGGER = Regex("(?:^|\\s)/(\\w+( \\w*)?)?$")

    /** The menu is open when the caret follows a slash at line start or after a space (never inside code). */
    fun query(text: String, caret: Int): Query? {
        if (caret < 1 || caret > text.length) return null
        val ls = text.lastIndexOf('\n', caret - 1).let { it + 1 }
        val seg = text.substring(ls, caret)
        val m = TRIGGER.find(seg) ?: return null
        val slash = ls + m.range.first + m.value.indexOf('/')
        if (inCode(text, ls, slash - ls)) return null
        return Query(slash, text.substring(slash + 1, caret))
    }

    /** Inside a fenced block, or after an odd number of backticks on the line: a slash there is just a slash. */
    private fun inCode(text: String, lineStart: Int, col: Int): Boolean {
        var fenced = false
        for (l in text.substring(0, lineStart).split('\n')) if (l.trimStart().let { it.startsWith("```") || it.startsWith("~~~") }) fenced = !fenced
        if (fenced) return true
        return text.substring(lineStart, lineStart + col).count { it == '`' } % 2 == 1
    }

    /** An item that matches what was typed; [via] is the other word it was found under, when its name did not match. */
    data class Match(val item: Item, val via: String? = null)

    /** The items for [typed]: all of them when nothing is typed, else those whose name or alias starts with it (name starts first, then name-contains). */
    fun filter(typed: String, canAI: Boolean): List<Match> {
        val items = Item.entries.filter { canAI || it.section != Section.Ai }
        val t = typed.trim().lowercase()
        if (t.isEmpty()) return items.map { Match(it) }
        val rank = LinkedHashMap<Item, Pair<Int, String?>>()
        fun starts(s: String) = s.startsWith(t) || s.split(' ').any { it.startsWith(t) }
        for (i in items) {
            val name = i.label.lowercase()
            val alias = i.aliases.firstOrNull { it.startsWith(t) }
            when {
                starts(name) -> rank[i] = 0 to null
                alias != null -> rank[i] = 1 to alias
                name.contains(t) -> rank[i] = 2 to null
            }
        }
        return rank.entries.sortedBy { it.value.first }.map { Match(it.key, it.value.second) }
    }

    /** The text with the "/query" taken out (the caret ends where it was). */
    fun remove(e: Edit, q: Query): Edit {
        val end = maxOf(e.start, e.end).coerceAtMost(e.text.length)
        return Edit(e.text.removeRange(q.from, end), q.from)
    }

    /** Applies a style or insert item to the text; null for the items that act elsewhere (photo, file, voice, the AI items). */
    fun apply(e: Edit, item: Item): Edit? = when {
        item.prefix != null -> MarkdownEdit.setBlock(e, item.prefix)
        item == Item.Code -> codeBlock(e)
        item == Item.Table -> insertBlock(e, TABLE)
        item == Item.Kanban -> insertBlock(e, BOARD)
        else -> null
    }

    /** What the web's Table item inserts: a header row and two empty rows, three columns. */
    const val TABLE = Tables.STARTER

    /** What the web's Kanban Board item inserts (kanban.ts `template`): To do with one empty card, Doing and Done. */
    const val BOARD = "```kanban\n## To do\n- \n\n## Doing\n\n## Done\n```"

    /** An empty fenced block with the caret inside; on a line with text it goes under that line. */
    fun codeBlock(e: Edit): Edit {
        val ls = e.text.lastIndexOf('\n', (e.start - 1).coerceAtLeast(0)).let { if (e.start == 0) 0 else it + 1 }
        val le = e.text.indexOf('\n', e.start).let { if (it < 0) e.text.length else it }
        val has = e.text.substring(ls, le).isNotBlank()
        val before = if (has) "\n" else ""
        val from = if (has) le else ls
        return Edit(e.text.substring(0, from) + before + "```\n\n```" + e.text.substring(le), from + before.length + 4)
    }

    /** [block] as its own paragraph at the caret (the web's insertBlock); the caret waits on the line after it. */
    fun insertBlock(e: Edit, block: String): Edit {
        val t = e.text
        val ls = t.lastIndexOf('\n', (e.start - 1).coerceAtLeast(0)).let { if (e.start == 0) 0 else it + 1 }
        val le = t.indexOf('\n', e.start).let { if (it < 0) t.length else it }
        val blank = le == ls && ls > 0
        val at = if (blank) ls else le
        val before = if (blank) { val pe = ls - 1; val ps = t.lastIndexOf('\n', (pe - 1).coerceAtLeast(0)).let { if (pe == 0) 0 else it + 1 }; if (pe > ps) "\n" else "" } else if (t.substring(0, at).isBlank()) "" else "\n\n"
        val ins = "$before$block\n"
        return Edit(t.substring(0, at) + ins + t.substring(at), at + ins.length)
    }
}
