package com.erisdor.gnotes.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Looks the person picks on this phone only. */
class UiPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _theme = MutableStateFlow(ThemeMode.of(prefs.getString(THEME, null)))

    /** System, Light or Dark; Dark unless chosen. An older build saved `Adwaita` or `Oled` here: both read as Dark. */
    val theme: StateFlow<ThemeMode> = _theme

    fun setTheme(t: ThemeMode) {
        prefs.edit().putString(THEME, t.name).apply()
        _theme.value = t
    }

    private val _accent = MutableStateFlow(AccentColor.byName(prefs.getString(ACCENT, null)))

    /** The accent as an ARGB int: one of the eight swatches, Gold unless chosen. Saved by the swatch's name. */
    val accent: StateFlow<Int> = _accent

    fun setAccent(argb: Int) {
        prefs.edit().putString(ACCENT, AccentColor.nameOf(argb)).apply()
        _accent.value = argb
    }

    init {
        // One-time tidy: rewrite a pre-suite theme name (Adwaita, Oled) as the Dark it now means. Reads already treat it as Dark.
        val saved = prefs.getString(THEME, null)
        if (saved != null && ThemeMode.entries.none { it.name == saved }) prefs.edit().putString(THEME, ThemeMode.Dark.name).apply()
    }

    private val _haptics = MutableStateFlow(prefs.getBoolean(HAPTICS, true))

    /** Whether the app adds its own touch feedback (the system's touch-feedback setting still has the last word). On unless switched off. */
    val haptics: StateFlow<Boolean> = _haptics

    fun setHaptics(on: Boolean) {
        prefs.edit().putBoolean(HAPTICS, on).apply()
        _haptics.value = on
    }

    /** The chip last picked in Tasks: a top notebook's id, `shared`, `notes` or `all`. */
    var tasksScope: String
        get() = prefs.getString(TASKS_SCOPE, "all") ?: "all"
        set(v) { prefs.edit().putString(TASKS_SCOPE, v).apply() }

    /** Whether the server had Scribe when last asked: the third tab is Scribe, else Search. */
    var scribe: Boolean
        get() = prefs.getBoolean("scribe", false)
        set(v) { prefs.edit().putBoolean("scribe", v).apply() }

    /** Whether a typed note's properties show as a grid under the type chip (6.3). Per device, not per note; starts closed. */
    var propsOpen: Boolean
        get() = prefs.getBoolean("props_open", false)
        set(v) { prefs.edit().putBoolean("props_open", v).apply() }

    /** Notebooks open in the Notes tree; kept across restarts. */
    var treeExpanded: Set<String>
        get() = prefs.getStringSet(TREE_OPEN, emptySet())?.toSet() ?: emptySet()
        set(v) { prefs.edit().putStringSet(TREE_OPEN, v.toSet()).apply() }

    /** `Name` or `Modified`. */
    var treeSort: com.erisdor.gnotes.data.TreeSort
        get() = com.erisdor.gnotes.data.TreeSort.of(prefs.getString(TREE_SORT, null))
        set(v) { prefs.edit().putString(TREE_SORT, v.name).apply() }

    /** Notes opens as one tree of notebooks (on) or drills into one notebook at a time (off). */
    var treeView: Boolean
        get() = prefs.getBoolean(TREE_VIEW, true)
        set(v) { prefs.edit().putBoolean(TREE_VIEW, v).apply() }

    /** Not saved: where the centre + files a new note while the Notes tree is on screen (see NotebookTree.newNoteTarget). */
    var treeNewTarget: String? = null

    /** The notebook last tapped in the tree: the strip's New note goes there. Null is the top level. */
    var treeFocus: String?
        get() = prefs.getString(TREE_FOCUS, null)
        set(v) { prefs.edit().putString(TREE_FOCUS, v).apply() }

    companion object {
        private const val TREE_OPEN = "tree_open"
        private const val TREE_SORT = "tree_sort"
        private const val TREE_VIEW = "tree_view"
        private const val TREE_FOCUS = "tree_focus"
        private const val TASKS_SCOPE = "tasks_scope"
        private const val THEME = "theme"
        private const val ACCENT = "accent"
        private const val HAPTICS = "haptics"
    }
}
