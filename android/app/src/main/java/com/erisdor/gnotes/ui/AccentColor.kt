package com.erisdor.gnotes.ui

/**
 * The one accent colour: Gold by default, or one of eight curated swatches picked in Settings > Appearance.
 * This file and Theme.kt are the only places a swatch colour is written down (a test fails on a literal anywhere else).
 * Pure ints, so JVM tests pin the contrast pick and the derived tones. The same eight swatches ship in Stereo, Frigate and Widgets.
 */
object AccentColor {
    const val DEFAULT: Int = 0xFFE9B949.toInt()
    const val DEFAULT_NAME = "Gold"

    /** Curated for OLED black: each has at least 4.5:1 against #000. */
    val SWATCHES: List<Pair<String, Int>> = listOf(
        DEFAULT_NAME to DEFAULT,
        "Orange" to 0xFFF08A4B.toInt(),
        "Red" to 0xFFE5646E.toInt(),
        "Pink" to 0xFFE883B5.toInt(),
        "Purple" to 0xFFA98BFF.toInt(),
        "Blue" to 0xFF5B9BF5.toInt(),
        "Teal" to 0xFF3CC4B5.toInt(),
        "Green" to 0xFF6CC56F.toInt(),
    )

    const val BLACK: Int = 0xFF000000.toInt()
    const val WHITE: Int = 0xFFFFFFFF.toInt()

    private fun lin(c: Int): Double { val s = c / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }

    /** WCAG relative luminance of an ARGB colour (alpha ignored). */
    fun luminance(argb: Int): Double =
        0.2126 * lin((argb shr 16) and 0xFF) + 0.7152 * lin((argb shr 8) and 0xFF) + 0.0722 * lin(argb and 0xFF)

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** Black or white, whichever reads better on [accent]: gold gets black. */
    fun onAccent(accent: Int): Int = if (contrast(accent, BLACK) >= contrast(accent, WHITE)) BLACK else WHITE

    /** The accent mixed over the ground [bg] at [f] (0..1). Per channel: round(bg + (channel - bg) * f). */
    fun shade(accent: Int, f: Float, bg: Int = BLACK): Int {
        fun ch(shift: Int): Int {
            val b = (bg shr shift) and 0xFF
            val c = (accent shr shift) and 0xFF
            return Math.round(b + (c - b) * f)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** `accent-text` in the light theme, per swatch: the darker tone used for text, icons, bars and rings. Gold stays bright on purpose. */
    val LIGHT_TEXT: Map<String, Int> = mapOf(
        "Gold" to 0xFFE9B949.toInt(),
        "Orange" to 0xFFAC5002.toInt(),
        "Red" to 0xFFC53046.toInt(),
        "Pink" to 0xFFB0417D.toInt(),
        "Purple" to 0xFF7950D2.toInt(),
        "Blue" to 0xFF1A68CC.toInt(),
        "Teal" to 0xFF03776D.toInt(),
        "Green" to 0xFF017C1C.toInt(),
    )

    /** `accent-text` for [accent]: the swatch itself in dark, its darker light-theme value in light. */
    fun textFor(accent: Int, dark: Boolean): Int = if (dark) accent else LIGHT_TEXT[nameOf(accent)] ?: accent

    /** The swatch with this name, or Gold for a missing or unknown name (an older or newer build wrote it). */
    fun byName(name: String?): Int = SWATCHES.firstOrNull { it.first == name }?.second ?: DEFAULT

    fun nameOf(argb: Int): String = SWATCHES.firstOrNull { it.second == argb }?.first ?: DEFAULT_NAME
}
