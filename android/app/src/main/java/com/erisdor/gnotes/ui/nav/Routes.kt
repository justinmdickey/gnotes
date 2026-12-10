package com.erisdor.gnotes.ui.nav

/** The four places the bottom bar goes: the same ones the web app's tab bar has (Notes, Tasks, Scribe or Search, Shared). */
enum class Tab(val root: String, val label: String) {
    Notes("notes", "Notes"), Tasks("tasks", "Tasks"), Ask("ask", "Scribe"), Shared("shared", "Shared");

    companion object {
        /** The places the bottom bar offers, left to right; grows as features land. */
        val shown: List<Tab> = listOf(Notes, Tasks, Shared)

        /** Scribe has a tab only when the server has Ask set up. */
        fun shown(ask: Boolean): List<Tab> = if (ask) listOf(Notes, Tasks, Ask, Shared) else shown
    }
}

/**
 * Routes are plain strings so the back stack survives rotation and process death:
 * `notes`, `f:<notebook>`, `n:<note>`, `recent`, `trash`, `tags`, `tag:<tag>`, `tasks`, `ask`, `shared`, `settings`, `settings:<section>`.
 */
object Routes {
    const val NOTES = "notes"
    const val RECENT = "recent"
    const val TRASH = "trash"
    const val TAGS = "tags"
    const val TASKS = "tasks"
    const val ASK = "ask"
    const val SHARED = "shared"
    const val SETTINGS = "settings"
    const val SEARCH = "search"

    fun folder(id: String?) = if (id == null) NOTES else "f:$id"
    fun note(id: String) = "n:$id"
    fun tag(tag: String) = "tag:$tag"
    fun settings(section: String) = "settings:$section"

    fun isNote(route: String) = route.startsWith("n:")
    fun noteId(route: String) = route.removePrefix("n:")
    fun folderId(route: String): String? = if (route.startsWith("f:")) route.removePrefix("f:") else null

    /** Which bottom-bar place a route sits under, or null for Settings, which isn't one. Notes and Shared share the folder routes. */
    fun tabOf(route: String, sharedFolder: Boolean = false): Tab? = when {
        route == TASKS -> Tab.Tasks
        route == ASK -> Tab.Ask
        route == SHARED -> Tab.Shared
        route.startsWith("f:") -> if (sharedFolder) Tab.Shared else Tab.Notes
        route == NOTES || route == RECENT || route == TRASH || route == TAGS || route.startsWith("tag:") -> Tab.Notes
        else -> null
    }
}

/** The back stack: pure, so it is tested without a device. The bottom is always a place's top. */
data class NavStack(val items: List<String> = listOf(Routes.NOTES)) {
    val top: String get() = items.last()
    val canPop: Boolean get() = items.size > 1

    fun push(route: String) = if (route == top) this else NavStack(items + route)

    /** Opening a note while another is open (a tablet's detail pane) replaces it rather than stacking them. */
    fun openNote(id: String): NavStack {
        val r = Routes.note(id)
        val base = if (Routes.isNote(top)) items.dropLast(1) else items
        return NavStack(base + r)
    }

    fun pop() = if (canPop) NavStack(items.dropLast(1)) else this

    /** A bottom-bar tap: that place's top, with nothing behind it. */
    fun switchTo(tab: Tab) = NavStack(listOf(tab.root))

    fun encode() = items.joinToString("|")

    companion object {
        fun decode(s: String) = NavStack(s.split("|").filter { it.isNotEmpty() }.ifEmpty { listOf(Routes.NOTES) })
    }
}
