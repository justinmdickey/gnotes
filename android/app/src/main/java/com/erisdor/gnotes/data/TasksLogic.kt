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

    /** A date as written in a note (`2026-12-24 14:30 every week`) in words: "Dec 24, 2:30 PM, every week". Another year shows its year. */
    fun writtenWhen(raw: String, today: LocalDate, locale: Locale = Locale.getDefault()): String {
        val parts = raw.split(" ", limit = 2)
        val d = runCatching { LocalDate.parse(parts[0]) }.getOrNull() ?: return raw
        val rest = parts.getOrNull(1).orEmpty()
        val time = Regex("^(\\d{2}:\\d{2})").find(rest)?.value
        val repeat = Regex("every \\w+$").find(rest)?.value
        val day = d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "EEE, MMM d" else "MMM d, yyyy", locale))
        val t = time?.let { runCatching { LocalTime.parse(it).format(DateTimeFormatter.ofPattern("h:mm a", locale)) }.getOrDefault(it) }
        return listOfNotNull(day, t, repeat).joinToString(", ")
    }

    fun whenLabel(due: String, time: String?, today: LocalDate, locale: Locale = Locale.getDefault()): Label {
        val l = dueLabel(due, today, locale)
        if (time == null) return l
        val t = runCatching { LocalTime.parse(time).format(DateTimeFormatter.ofPattern("h:mm a", locale)) }.getOrDefault(time)
        return l.copy(text = "${l.text}, $t")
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
