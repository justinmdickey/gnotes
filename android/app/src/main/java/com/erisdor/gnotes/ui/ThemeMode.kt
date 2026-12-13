package com.erisdor.gnotes.ui

/** Settings > Appearance > Theme. Dark is the default. */
enum class ThemeMode(val label: String) {
    System("System"), Light("Light"), Dark("Dark");

    companion object {
        /**
         * Reads a stored name. Builds before the suite design saved `Adwaita` or `Oled` under the same key; both were dark, so
         * they, a missing value and anything unknown mean Dark.
         */
        fun of(name: String?): ThemeMode = entries.firstOrNull { it.name == name } ?: Dark
    }
}
