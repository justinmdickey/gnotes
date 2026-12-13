package com.erisdor.gnotes.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.R
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * The gnotes colour roles, on the suite's surface ladder (justin-design-system). Roles are named as before so screens did not
 * change; the values now come from [Palette] (dark or light) and the chosen accent. This file and AccentColor.kt are the only
 * places a colour literal may live (a test fails on one anywhere else).
 */
data class GnotesColors(
    val windowBg: Color, val viewBg: Color, val sidebarBg: Color, val headerbarBg: Color, val dialogBg: Color, val popoverBg: Color, val cardBg: Color,
    val fg: Color, val dimFg: Color, val border: Color, val hover: Color, val active: Color, val buttonBg: Color, val entryBg: Color, val scrim: Color,
    /** The accent as text, an icon, a bar or a ring on the ground (`accent-text`). */
    val accent: Color,
    /** The accent as a fill, under [accentFg]. */
    val accentBg: Color, val accentFg: Color, val accentSoft: Color,
    val destructive: Color, val destructiveBg: Color, val onDestructive: Color, val success: Color, val warning: Color,
    /** The shared badge and nothing else. */
    val shared: Color,
    val highlightBg: Color, val highlightFg: Color, val toastBg: Color, val toastFg: Color, val toastAction: Color, val codeBg: Color,
    /** The plate under a compose bar, a field and a menu: one step above the page. */
    val raised: Color,
    /** A 1 dp line: the tab bar's top edge and an outline. */
    val hairline: Color,
    /** Third text grey, under [dimFg]: values, captions, placeholders. */
    val mutedFg: Color,
    /** Tracks, switches that are off, chips at rest. */
    val track: Color,
    val dark: Boolean,
)

/** One theme's neutral and status values as ARGB ints, so JVM tests can pin them. */
data class Palette(
    val background: Int, val surface: Int, val raised: Int, val hairline: Int, val track: Int,
    val text: Int, val textSecondary: Int, val textMuted: Int,
    val error: Int, val success: Int, val warning: Int, val info: Int,
    val scrim: Int, val destructive: Int, val onDestructive: Int,
) {
    companion object {
        val DARK = Palette(
            background = 0xFF000000.toInt(), surface = 0xFF0E0E0E.toInt(), raised = 0xFF141414.toInt(),
            hairline = 0xFF1A1A1A.toInt(), track = 0xFF262626.toInt(),
            text = 0xFFF2F2F2.toInt(), textSecondary = 0xFFA6A6A6.toInt(), textMuted = 0xFF8C8C8C.toInt(),
            error = 0xFFCF6679.toInt(), success = 0xFF22C55E.toInt(), warning = 0xFFF59E0B.toInt(), info = 0xFF3B82F6.toInt(),
            scrim = 0x99000000.toInt(), destructive = 0xFFB3261E.toInt(), onDestructive = 0xFFFFFFFF.toInt(),
        )
        val LIGHT = Palette(
            background = 0xFFF1F1EE.toInt(), surface = 0xFFF9F9F7.toInt(), raised = 0xFFFFFFFF.toInt(),
            hairline = 0xFFE4E4E0.toInt(), track = 0xFFD6D6D1.toInt(),
            text = 0xFF161616.toInt(), textSecondary = 0xFF575757.toInt(), textMuted = 0xFF696969.toInt(),
            error = 0xFFB3261E.toInt(), success = 0xFF157A3C.toInt(), warning = 0xFFA3530A.toInt(), info = 0xFF1F5FCC.toInt(),
            scrim = 0x66000000.toInt(), destructive = 0xFFB3261E.toInt(), onDestructive = 0xFFFFFFFF.toInt(),
        )
        fun of(dark: Boolean) = if (dark) DARK else LIGHT
    }
}

/** accent-muted: the accent at 16 percent in dark, 20 in light (the wash behind a selected row). */
internal fun accentMutedAlpha(dark: Boolean) = if (dark) 0.16f else 0.20f

/** The colour roles for a theme and an accent. Pure: nothing here reads the phone. */
fun gnotesColors(dark: Boolean, accent: Int = AccentColor.DEFAULT): GnotesColors {
    val p = Palette.of(dark)
    fun c(v: Int) = Color(v)
    val acc = c(accent)
    val onAcc = c(AccentColor.onAccent(accent))
    val text = c(p.text)
    return GnotesColors(
        windowBg = c(p.background), viewBg = c(p.background), sidebarBg = c(p.surface), headerbarBg = c(p.background),
        dialogBg = c(p.raised), popoverBg = c(p.raised), cardBg = c(p.surface),
        fg = text, dimFg = c(p.textSecondary), border = c(p.hairline), hover = text.copy(alpha = 0.06f), active = text.copy(alpha = 0.12f),
        buttonBg = c(p.track), entryBg = c(p.raised), scrim = c(p.scrim),
        accent = c(AccentColor.textFor(accent, dark)), accentBg = acc, accentFg = onAcc, accentSoft = acc.copy(alpha = accentMutedAlpha(dark)),
        destructive = c(p.error), destructiveBg = c(p.destructive), onDestructive = c(p.onDestructive), success = c(p.success), warning = c(p.warning),
        shared = c(p.info),
        highlightBg = acc.copy(alpha = 0.35f), highlightFg = text,
        toastBg = if (dark) c(p.track) else c(p.text), toastFg = if (dark) c(p.text) else c(p.background), toastAction = if (dark) c(AccentColor.textFor(accent, true)) else acc,
        codeBg = c(p.raised), raised = c(p.raised), hairline = c(p.hairline), mutedFg = c(p.textMuted), track = c(p.track), dark = dark,
    )
}

val LocalGnotes = staticCompositionLocalOf { gnotesColors(true) }

object Gnotes {
    val colors: GnotesColors @Composable get() = LocalGnotes.current
}

/** Every Material slot, so nothing falls back to Material's purple. */
internal fun schemeOf(c: GnotesColors) = ColorScheme(
    primary = c.accentBg, onPrimary = c.accentFg, primaryContainer = c.accentSoft, onPrimaryContainer = c.accent, inversePrimary = c.toastAction,
    secondary = c.fg, onSecondary = c.windowBg, secondaryContainer = c.track, onSecondaryContainer = c.fg,
    tertiary = c.accent, onTertiary = c.accentFg, tertiaryContainer = c.accentSoft, onTertiaryContainer = c.accent,
    background = c.windowBg, onBackground = c.fg, surface = c.viewBg, onSurface = c.fg, surfaceVariant = c.raised, onSurfaceVariant = c.dimFg,
    surfaceTint = Color.Transparent, inverseSurface = c.toastBg, inverseOnSurface = c.toastFg,
    error = c.destructive, onError = c.windowBg, errorContainer = c.destructiveBg, onErrorContainer = c.onDestructive,
    outline = c.hairline, outlineVariant = c.hairline, scrim = c.scrim,
    surfaceBright = c.raised, surfaceDim = c.windowBg, surfaceContainerLowest = c.windowBg, surfaceContainerLow = c.sidebarBg,
    surfaceContainer = c.sidebarBg, surfaceContainerHigh = c.raised, surfaceContainerHighest = c.track,
)

/** Inter, bundled (SIL OFL 1.1), 400 / 500 / 600 / 700. */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold), Font(R.font.inter_bold, FontWeight.Bold),
)

private fun style(size: TextUnit, line: TextUnit, weight: Int) = TextStyle(fontFamily = Inter, fontSize = size, lineHeight = line, fontWeight = FontWeight(weight))

private val Type = GnotesTokens.Text.run {
    Typography(
        bodySmall = style(sm, smLine, 400), labelSmall = style(xs, xsLine, 600), labelMedium = style(xs, xsLine, 500),
        bodyMedium = style(sm, smLine, 400), bodyLarge = style(md, mdLine, 400),
        titleSmall = style(sm, smLine, 600), titleMedium = style(md, mdLine, 600), labelLarge = style(md, mdLine, 500),
        titleLarge = style(lg, lgLine, 700), headlineSmall = style(xl, xlLine, 700), headlineMedium = style(xl, xlLine, 700),
        headlineLarge = style(display, displayLine, 700), displaySmall = style(display, displayLine, 700),
        displayMedium = style(display, displayLine, 700), displayLarge = style(display, displayLine, 700),
    )
}

private val SuiteShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp), extraLarge = RoundedCornerShape(16.dp),
)

/** True while the dark colours are on screen; the system bars follow it. */
val LocalIsDark = staticCompositionLocalOf { true }

@Composable
fun GnotesTheme(mode: ThemeMode = ThemeMode.Dark, accent: Int = AccentColor.DEFAULT, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.Dark -> true; ThemeMode.Light -> false; ThemeMode.System -> isSystemInDarkTheme() }
    val c = remember(dark, accent) { gnotesColors(dark, accent) }
    CompositionLocalProvider(LocalGnotes provides c, LocalIsDark provides dark, LocalContentColor provides c.fg) {
        MaterialTheme(colorScheme = schemeOf(c), typography = Type, shapes = SuiteShapes, content = content)
    }
}

internal fun themeColors(dark: Boolean, accent: Int = AccentColor.DEFAULT) = gnotesColors(dark, accent)

/** How a note's text is set, for the reading view and the editor alike (6.3). */
object MdType {
    private val T = GnotesTokens.Text
    private val M = GnotesTokens.Markdown
    private val centred = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
    val body = TextStyle(fontFamily = Inter, fontSize = T.lg, lineHeight = T.lg * M.lineHeight, lineHeightStyle = centred)

    fun heading(level: Int): TextStyle {
        val (scale, weight) = when (level) { 1 -> M.h1Scale to M.h1Weight; 2 -> M.h2Scale to M.h2Weight; else -> M.h3Scale to M.h3Weight }
        return TextStyle(fontFamily = Inter, fontSize = T.lg * scale, lineHeight = T.lg * scale * 1.25f, fontWeight = FontWeight(weight), lineHeightStyle = centred)
    }
    val code = TextStyle(fontFamily = FontFamily.Monospace, fontSize = T.lg * M.codeScale, lineHeight = T.lg * M.codeScale * 1.6f)
    /** Inline code is a little larger than a block's. */
    val inlineCode = T.lg * 0.92f
    /** A table's cells, and the small pills for dates. */
    val cell = TextStyle(fontFamily = Inter, fontSize = T.md, lineHeight = T.mdLine)
    val pill = T.xs
    val bold = FontWeight(700)
}
