package com.erisdor.gnotes.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Looks the person picks on this phone only. */
class UiPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _dynamic = MutableStateFlow(prefs.getBoolean(DYNAMIC, false))

    /** Use the wallpaper's colours (Material You) instead of the gnotes blue. */
    val dynamicColor: StateFlow<Boolean> = _dynamic

    fun setDynamicColor(on: Boolean) {
        prefs.edit().putBoolean(DYNAMIC, on).apply()
        _dynamic.value = on
    }

    companion object {
        private const val DYNAMIC = "dynamic_color"
        /** Wallpaper colours exist from Android 12. */
        fun dynamicSupported(sdk: Int) = sdk >= 31
    }
}
