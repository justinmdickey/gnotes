package com.erisdor.gnotes.ui.nav

/** The four places the bottom bar goes: the same ones the web app's tab bar has (Notes, Tasks, Scribe or Search, Shared). */
enum class Tab(val root: String, val label: String) {
    Notes("notes", "Notes"), Tasks("tasks", "Tasks"), Ask("ask", "Scribe"), Search("find", "Search"), Shared("shared", "Shared");

    companion object {
        /** Always four, in this order. The third is Scribe when the server has it set up, and Search when it doesn't. */
        fun shown(ask: Boolean): List<Tab> = listOf(Notes, Tasks, if (ask) Ask else Search, Shared)
    }
}

/**
 * Routes are plain strings so the back stack survives rotation and process death:
 * `notes`, `f:<notebook>`, `n:<note>`, `v:<view>` (`v:new` for one not saved yet), `recent`, `trash`, `tags`, `tag:<tag>`, `tasks`, `ask`, `shared`, `settings`, `settings:<section>`.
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
    /** Search as a pushed screen, from the icon in a top bar. */
    const val SEARCH = "search"
    /** Search as the third tab, when there is no Scribe. */
    const val FIND = "find"

    fun folder(id: String?) = if (id == null) NOTES else "f:$id"
    fun note(id: String) = "n:$id"
    fun tag(tag: String) = "tag:$tag"
    fun view(id: String) = "v:$id"
    const val NEW_VIEW = "v:new"
    fun settings(section: String) = "settings:$section"

    fun isNote(route: String) = route.startsWith("n:")
    fun isView(route: String) = route.startsWith("v:")
    fun viewId(route: String) = route.removePrefix("v:")
    fun noteId(route: String) = route.removePrefix("n:")
    fun folderId(route: String): String? = if (route.startsWith("f:")) route.removePrefix("f:") else null

    /** Which bottom-bar place a route sits under, or null for Settings, which isn't one. Notes and Shared share the folder routes. */
    fun tabOf(route: String, sharedFolder: Boolean = false): Tab? = when {
        route == TASKS -> Tab.Tasks
        route == ASK -> Tab.Ask
        route == FIND -> Tab.Search
        route == SHARED -> Tab.Shared
        route.startsWith("f:") -> if (sharedFolder) Tab.Shared else Tab.Notes
        route.startsWith("v:") -> Tab.Notes
        route == NOTES || route == RECENT || route == TRASH || route == TAGS || route.startsWith("tag:") -> Tab.Notes
        else -> null
    }
}

/**
 * The back stack: pure, so it is tested without a device. Each bottom-bar place keeps its own stack, the way Android apps do:
 * leaving Notes for Tasks and coming back finds the notebook you were in. [items] is the stack on screen; its bottom is always
 * a place's top. [parked] holds the stacks of the places not on screen.
 */
data class NavStack(val items: List<String> = listOf(Routes.NOTES), val parked: Map<Tab, List<String>> = emptyMap()) {
    val top: String get() = items.last()
    /** The place on screen. */
    val tab: Tab get() = Tab.entries.firstOrNull { it.root == items.first() } ?: Tab.Notes
    /** Back has somewhere to go inside the app: up the stack, or from another place's top to Notes. */
    val canPop: Boolean get() = items.size > 1 || tab != Tab.Notes

    fun push(route: String) = if (route == top) this else copy(items = items + route)

    /** Swaps the screen on top for another (a view that was just saved takes its own address). */
    fun replaceTop(route: String) = copy(items = items.dropLast(1) + route)

    /** Opening a note while another is open (a tablet's detail pane) replaces it rather than stacking them. */
    fun openNote(id: String): NavStack {
        val r = Routes.note(id)
        val base = if (Routes.isNote(top)) items.dropLast(1) else items
        return copy(items = base + r)
    }

    /** Back: up one screen; from the top of Tasks, Scribe or Shared to Notes; from the top of Notes nowhere (the system leaves the app). */
    fun pop() = when {
        items.size > 1 -> copy(items = items.dropLast(1))
        tab != Tab.Notes -> switchTo(Tab.Notes)
        else -> this
    }

    /** A bottom-bar tap: that place as it was left. A tap on the place already showing goes to its top. */
    fun switchTo(to: Tab): NavStack {
        if (to == tab) return copy(items = listOf(to.root))
        return NavStack(parked[to] ?: listOf(to.root), parked - to + (tab to items))
    }

    /** True when [route] is on this stack or a parked one, so its screen state is still wanted. */
    fun holds(route: String) = route in items || parked.values.any { route in it }

    fun encode() = (listOf(items) + parked.values).joinToString("\n") { it.joinToString("|") }

    companion object {
        fun decode(s: String): NavStack {
            val stacks = s.split("\n").map { l -> l.split("|").filter { it.isNotEmpty() } }.filter { it.isNotEmpty() }
            val items = stacks.firstOrNull() ?: return NavStack()
            val parked = stacks.drop(1).mapNotNull { st -> Tab.entries.firstOrNull { it.root == st.first() }?.let { it to st } }.toMap()
            return NavStack(items, parked)
        }
    }
}
