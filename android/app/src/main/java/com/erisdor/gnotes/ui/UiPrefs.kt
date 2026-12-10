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

    private val _markdown = MutableStateFlow(prefs.getBoolean(MARKDOWN, false))

    /** Open every note as raw Markdown instead of the rich editor. Off unless chosen. */
    val openInMarkdown: StateFlow<Boolean> = _markdown

    fun setOpenInMarkdown(on: Boolean) {
        prefs.edit().putBoolean(MARKDOWN, on).apply()
        _markdown.value = on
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

    companion object {
        private const val TASKS_SCOPE = "tasks_scope"
        private const val THEME = "theme"
        private const val MARKDOWN = "open_in_markdown"
    }
}
