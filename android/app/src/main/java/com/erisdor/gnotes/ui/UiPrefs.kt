package com.erisdor.gnotes.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Looks the person picks on this phone only. */
class UiPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _theme = MutableStateFlow(AppTheme.of(prefs.getString(THEME, null)))

    /** Adwaita (the libadwaita dark surfaces) or OLED (pure black). Dark either way; Adwaita unless chosen. */
    val theme: StateFlow<AppTheme> = _theme

    fun setTheme(t: AppTheme) {
        prefs.edit().putString(THEME, t.name).apply()
        _theme.value = t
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
        private const val HAPTICS = "haptics"
    }
}
