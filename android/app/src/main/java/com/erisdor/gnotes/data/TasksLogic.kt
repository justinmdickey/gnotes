package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.NoteSummary
import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.model.TaskItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Task arithmetic the Tasks tab and the reminders share; no Android imports (mirrors web/src/lib/dates.ts and Tasks.svelte). */
object TasksLogic {
    private val FENCE = Regex("^\\s{0,3}(`{3,}|~{3,})")
    private val TICKED = Regex("^\\s*[-*+]\\s+\\[[xX]]")
    private val ANY_ITEM = Regex("^\\s*[-*+]\\s+\\[[ xX]]")

    /** True when a note has any checklist line outside a code fence (the web shows "Hide from Tasks" only then). */
    fun hasChecklist(text: String): Boolean = scan(text, 0) { ANY_ITEM.containsMatchIn(it) }.isNotEmpty()

    /** True when a ticked item exists anywhere, the title line included, as the web decides whether the menu offers "Clear Done". */
    fun hasDone(text: String): Boolean = scan(text, 0) { TICKED.containsMatchIn(it) }.isNotEmpty()

    /** Takes out every ticked item below the title line, leaving code fences alone; returns the new text and how many went. */
    fun clearDone(text: String): Pair<String, Int> {
        val gone = scan(text) { TICKED.containsMatchIn(it) }.toSet()
        if (gone.isEmpty()) return text to 0
        val kept = text.split("\n").filterIndexed { i, _ -> i !in gone }
        return kept.joinToString("\n") to gone.size
    }

    private fun scan(text: String, first: Int = 1, match: (String) -> Boolean): List<Int> {
        var fence: String? = null
        val out = ArrayList<Int>()
        text.split("\n").forEachIndexed { i, line ->
            if (i < first) return@forEachIndexed
            val mark = FENCE.find(line)?.groupValues?.get(1)
            if (mark != null) fence = if (fence != null) null else mark
            else if (fence == null && match(line)) out += i
        }
        return out
    }

    val REPEATS = listOf("day", "weekday", "week", "month")

    /** `@YYYY-MM-DD [HH:MM] [every day|weekday|week|month]` as written in a line, e.g. `@2026-12-10 14:30 every week`. */
    fun writeWhen(date: String, time: String?, repeat: String?) =
        "@$date${time?.let { " $it" }.orEmpty()}${repeat?.let { " every $it" }.orEmpty()}"

    private val DUE = Regex("""(^|\s)@(\d{4}-\d{2}-\d{2})(?: ((?:[01]\d|2[0-3]):[0-5]\d))?(?: every (day|weekday|week|month))?(?![\p{L}\p{N}])""")

    /** The first due date in [text], or null. */
    fun findWhen(text: String): When? = DUE.find(text)?.let { m ->
        When(m.groupValues[2], m.groupValues[3].ifEmpty { null }, m.groupValues[4].ifEmpty { null }, m.range.first + m.groupValues[1].length, m.range.last + 1)
    }

    data class When(val date: String, val time: String?, val repeat: String?, val from: Int, val to: Int)

    /** Sets (or with null removes) the due date of one line, in place or at its end. */
    fun setWhen(line: String, date: String?, time: String? = null, repeat: String? = null): String {
        val m = findWhen(line)
        return when {
            m != null && date != null -> line.substring(0, m.from) + writeWhen(date, time, repeat) + line.substring(m.to)
            m != null -> (line.substring(0, m.from).trimEnd() + line.substring(m.to)).trimEnd()
            date != null -> line.trimEnd() + " " + writeWhen(date, time, repeat)
            else -> line
        }
    }

    /** When the reminder is due, in local time: [due] plus [time], or null when the task isn't a reminder. */
    fun atOf(due: String?, time: String?): LocalDateTime? {
        if (due == null || time == null) return null
        return runCatching { LocalDateTime.of(LocalDate.parse(due), LocalTime.parse(time)) }.getOrNull()
    }

    /** "Today", "Tomorrow", "Yesterday", "3 days late", "Fri", "Oct 20" and whether it is late or today. */
    data class Label(val text: String, val tone: Tone)
    enum class Tone { Late, Today, Soon, None }

    fun dueLabel(due: String, today: LocalDate, locale: Locale = Locale.getDefault()): Label {
        val d = runCatching { LocalDate.parse(due) }.getOrNull() ?: return Label(due, Tone.None)
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, d).toInt()
        return when {
            days == 0 -> Label("Today", Tone.Today)
            days == 1 -> Label("Tomorrow", Tone.None)
            days == -1 -> Label("Yesterday", Tone.Late)
            days < 0 -> Label("${-days} days late", Tone.Late)
            days < 7 -> Label(d.dayOfWeek.getDisplayName(TextStyle.SHORT, locale), Tone.None)
            else -> Label(d.format(DateTimeFormatter.ofPattern("MMM d", locale)), Tone.None)
        }
    }

    /** A date as written in a note (`2026-12-24 14:30 every week`) as its due label: "Thu 2:30 PM · Every week". */
    fun writtenLabel(raw: String, today: LocalDate, locale: Locale = Locale.getDefault()): Label {
        val parts = raw.split(" ", limit = 2)
        val rest = parts.getOrNull(1).orEmpty()
        val time = Regex("^(\\d{2}:\\d{2})").find(rest)?.value
        val repeat = Regex("every \\w+$").find(rest)?.value?.replaceFirstChar { it.uppercase() }
        val l = whenLabel(parts[0], time, today, locale)
        return if (repeat == null) l else l.copy(text = "${l.text} · $repeat")
    }

    fun whenLabel(due: String, time: String?, today: LocalDate, locale: Locale = Locale.getDefault()): Label {
        val l = dueLabel(due, today, locale)
        if (time == null) return l
        val t = runCatching { LocalTime.parse(time).format(DateTimeFormatter.ofPattern("h:mm a", locale)) }.getOrDefault(time)
        return l.copy(text = "${l.text} $t")
    }

    /** Soonest due first, undated last; on one day by time, untimed last. */
    val byDue = Comparator<TaskItem> { a, b ->
        val x = a.due?.let { "$it ${a.time ?: "~"}" }
        val y = b.due?.let { "$it ${b.time ?: "~"}" }
        when { x != null && y != null -> x.compareTo(y); x != null -> -1; y != null -> 1; else -> 0 }
    }

    enum class Bucket(val label: String) { Overdue("Overdue"), Today("Today"), Upcoming("Upcoming"), Someday("No date") }

    fun bucketOf(t: TaskItem, today: LocalDate): Bucket {
        val d = t.due?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return Bucket.Someday
        return when { d.isBefore(today) -> Bucket.Overdue; d == today -> Bucket.Today; else -> Bucket.Upcoming }
    }

    /** Open tasks in the buckets Overdue, Today, Upcoming, No date (empty buckets left out), each soonest first. */
    fun grouped(tasks: List<TaskItem>, today: LocalDate, query: String = ""): List<Pair<Bucket, List<TaskItem>>> {
        val q = query.trim().lowercase()
        val open = tasks.filter { !it.done && (q.isEmpty() || it.text.lowercase().contains(q) || it.title.lowercase().contains(q)) }
        return Bucket.entries.mapNotNull { b ->
            open.filter { bucketOf(it, today) == b }.sortedWith(byDue).takeIf { it.isNotEmpty() }?.let { b to it }
        }
    }

    /** The summary line under the title: "5 open · 1 overdue · 2 reminders today". */
    fun counts(tasks: List<TaskItem>, today: LocalDate): String {
        val open = tasks.filter { !it.done }
        val late = open.count { bucketOf(it, today) == Bucket.Overdue }
        val reminders = open.count { it.time != null && it.due == today.toString() }
        return listOfNotNull(
            open.size.takeIf { it > 0 }?.let { "$it open" }, late.takeIf { it > 0 }?.let { "$it overdue" },
            reminders.takeIf { it > 0 }?.let { "$it ${if (it == 1) "reminder" else "reminders"} today" },
        ).joinToString(" · ")
    }

    // ---- The Tasks screen as the web and the Linux app lay it out: Up Next, then a section per notebook.

    data class Scope(val id: String, val label: String)
    data class Section(val key: String, val label: String, val items: List<TaskItem>)
    data class Board(
        /** Chips to pick from; empty when every open task is in one place. */
        val scopes: List<Scope>,
        /** The chip that is on: a top notebook's id, `shared`, `notes` or `all`. */
        val showing: String,
        val upNext: List<TaskItem>, val sections: List<Section>, val done: List<TaskItem>,
    ) {
        val isEmpty get() = upNext.isEmpty() && sections.isEmpty() && done.isEmpty()
    }

    private fun secondsUntil(t: TaskItem, now: LocalDateTime) = atOf(t.due, t.time)?.let { java.time.Duration.between(now, it).seconds }

    /** A reminder in the coming hour, or one from the last day that is still open. */
    fun soonish(t: TaskItem, now: LocalDateTime): Boolean {
        val s = secondsUntil(t, now) ?: return false
        return s < 3600 && s > -86400
    }

    /** What an Up Next row says: "In 12 min", "Now", "5 min ago", "2 hr ago". */
    fun nextLabel(t: TaskItem, now: LocalDateTime): Label {
        val s = secondsUntil(t, now) ?: return Label("", Tone.None)
        val min = Math.floorDiv(-s, 60L)
        return when {
            s > 0 -> Label("In ${(s + 59) / 60} min", Tone.Soon)
            s > -60 -> Label("Now", Tone.Today)
            min < 60 -> Label("$min min ago", Tone.Late)
            else -> Label("${min / 60} hr ago", Tone.Late)
        }
    }

    /**
     * [scope] is the remembered chip. A search looks through everything; a chip that no longer exists means everything.
     * Sections: the top notebooks A–Z (each one's sub-notebooks, then its own notes), what is shared with you, then loose notes.
     */
    fun board(tasks: List<TaskItem>, notebooks: List<Notebook>, notes: List<NoteSummary>, scope: String, query: String, now: LocalDateTime): Board {
        val byId = notebooks.associateBy { it.id }
        val noteById = notes.associateBy { it.id }
        fun path(t: TaskItem): List<Notebook> {
            val out = ArrayDeque<Notebook>()
            var cur = (noteById[t.note]?.let { it.notebookId } ?: if (noteById.containsKey(t.note)) null else t.notebook)?.let { byId[it] }
            while (cur != null && out.size < 32) { out.addFirst(cur); cur = cur.parentId?.let { byId[it] } }
            return out
        }
        fun owned(t: TaskItem) = noteById[t.note]?.role == "owner"
        fun scopeOf(t: TaskItem): String {
            val top = path(t).firstOrNull()
            return when { top != null -> if (top.role == "owner") top.id else "shared"; owned(t) -> "notes"; else -> "shared" }
        }
        val tops = notebooks.filter { it.role == "owner" && it.parentId == null }.sortedBy { it.name.lowercase() }
        val used = tasks.filter { !it.done }.map(::scopeOf).toSet()
        val chips = tops.filter { it.id in used }.map { Scope(it.id, it.name) } +
            listOfNotNull(Scope("shared", "Shared").takeIf { "shared" in used }, Scope("notes", "Notes").takeIf { "notes" in used })
        val scopes = if (chips.size > 1) chips + Scope("all", "All") else emptyList()
        val q = query.trim().lowercase()
        val showing = if (q.isNotEmpty() || scopes.none { it.id == scope }) "all" else scope

        val shown = tasks.filter { (showing == "all" || scopeOf(it) == showing) && (q.isEmpty() || it.text.lowercase().contains(q) || it.title.lowercase().contains(q)) }
        val open = shown.filter { !it.done }
        val upNext = open.filter { soonish(it, now) }.sortedBy { secondsUntil(it, now) }
        class Sec(val label: String, val rank: Int, val items: MutableList<TaskItem> = ArrayList())
        val secs = LinkedHashMap<String, Sec>()
        for (t in open) {
            if (soonish(t, now)) continue
            val p = path(t)
            val (key, sec) = if (p.isEmpty()) {
                if (owned(t)) "notes" to Sec("Notes", 2_000_000) else "shared-notes" to Sec("Shared with you", 1_000_000)
            } else {
                val top = p.first()
                val rank = if (top.role == "owner") tops.indexOfFirst { it.id == top.id } * 2 else 1_000_000
                val below = if (showing == top.id) p.drop(1) else p
                p.last().id to Sec((below.ifEmpty { p }).joinToString(" › ") { it.name }, rank + if (p.size == 1) 1 else 0)
            }
            secs.getOrPut(key) { sec }.items += t
        }
        val sections = secs.entries.sortedWith(compareBy({ it.value.rank }, { it.value.label.lowercase() })).map { Section(it.key, it.value.label, it.value.items.sortedWith(byDue)) }
        return Board(scopes, showing, upNext, sections, shown.filter { it.done })
    }

    /** "Every week" for `week`, as a row and a chip say it. */
    fun repeatLabel(repeat: String) = "Every $repeat"

    /** The quick picks of the New task sheet's Due row, as dates. */
    fun quickDue(pick: String, today: LocalDate): LocalDate? = when (pick) {
        "today" -> today
        "tomorrow" -> today.plusDays(1)
        "weekend" -> today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SATURDAY))
        "next week" -> today.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY))
        else -> null
    }

    /** A note's place: its notebooks' names, outermost first. */
    fun place(notebooks: List<Notebook>, notebookId: String?): List<String> {
        val byId = notebooks.associateBy { it.id }
        val out = ArrayDeque<String>()
        var cur = notebookId?.let { byId[it] }
        while (cur != null && out.size < 32) { out.addFirst(cur.name); cur = cur.parentId?.let { byId[it] } }
        return out.toList()
    }

    /** Notes whose checkboxes stay out of Tasks (a grocery list), counted for the "N notes hidden" line. */
    fun hiddenCount(notes: List<NoteSummary>) = notes.count { it.hideTasks }
}
