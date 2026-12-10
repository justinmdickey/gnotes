package com.erisdor.gnotes.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Looks the person picks on this phone only. */
class UiPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _dynamic = MutableStateFlow(prefs.getBoolean(DYNAMIC, false))

    /** Use the wallpaper's colour (Material You) for the blue. Off unless the person turns it on. */
    val dynamicColor: StateFlow<Boolean> = _dynamic

    fun setDynamicColor(on: Boolean) {
        prefs.edit().putBoolean(DYNAMIC, on).apply()
        _dynamic.value = on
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
        private const val DYNAMIC = "dynamic_color"
        /** Wallpaper colours exist from Android 12. */
        fun dynamicSupported(sdk: Int) = sdk >= 31
    }
}
