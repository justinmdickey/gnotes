package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.NoteSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Date buckets for Recent and long lists, as web/src/NoteList.svelte draws them: Pinned, Today, Yesterday, Previous 7 Days, Previous 30 Days, then months. */
object NoteGroups {
    fun group(notes: List<NoteSummary>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): List<Pair<String, List<NoteSummary>>> {
        val startOfToday = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val day = 24L * 60 * 60 * 1000
        val out = mutableListOf<Pair<String, MutableList<NoteSummary>>>()
        val pinned = notes.filter { it.pinned }
        if (pinned.isNotEmpty()) out += "Pinned" to pinned.toMutableList()
        for (n in notes.filter { !it.pinned }) {
            val t = n.updatedAt
            val label = when {
                t >= startOfToday -> "Today"
                t >= startOfToday - day -> "Yesterday"
                t >= startOfToday - 7 * day -> "Previous 7 Days"
                t >= startOfToday - 30 * day -> "Previous 30 Days"
                else -> Instant.ofEpochMilli(t).atZone(zone).format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
            }
            if (out.lastOrNull()?.first != label) out += label to mutableListOf()
            out.last().second += n
        }
        return out
    }

    /** The row date per docs/design/DESIGN-SYSTEM.md 7.4: "3:05 PM" today, "Yesterday", "Oct 3" this year, "Oct 3, 2025" before it. */
    fun whenLabel(ms: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val d = Instant.ofEpochMilli(ms).atZone(zone)
        val date = d.toLocalDate()
        return when {
            date == today -> d.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
            date == today.minusDays(1) -> "Yesterday"
            date.year == today.year -> d.format(DateTimeFormatter.ofPattern("MMM d", locale))
            else -> d.format(DateTimeFormatter.ofPattern("MMM d, yyyy", locale))
        }
    }
}

/** Today's daily note: the full date as the title, in a top-level notebook called "Daily" (the web's `openToday`). */
object TodayNote {
    const val NOTEBOOK = "Daily"

    fun title(today: LocalDate, locale: Locale = Locale.getDefault()): String =
        today.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))

    /** The picked notebook when you still own it, else a top-level notebook named Daily you own, else null (make one, without saving the setting). */
    fun notebook(picked: String?, notebooks: List<com.erisdor.gnotes.model.Notebook>): com.erisdor.gnotes.model.Notebook? =
        picked?.let { id -> notebooks.firstOrNull { it.id == id && it.role == "owner" } }
            ?: notebooks.firstOrNull { it.name == NOTEBOOK && it.role == "owner" && it.parentId == null }

    /** The note a new daily note starts as: the date as a heading. */
    fun starterText(title: String) = "# $title\n"
}
