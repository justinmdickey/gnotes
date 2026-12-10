package com.erisdor.gnotes.ui

import androidx.compose.foundation.shape.RoundedCornerShape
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
 * The gnotes colour roles (docs/design/DESIGN-SYSTEM.md 2.1). Every value comes from the generated [GnotesTokens];
 * nothing here or in a screen types a colour. Roles Material has a slot for are also on the scheme (table 3.3).
 */
data class GnotesColors(
    val windowBg: Color, val viewBg: Color, val sidebarBg: Color, val headerbarBg: Color, val dialogBg: Color, val popoverBg: Color, val cardBg: Color,
    val fg: Color, val dimFg: Color, val border: Color, val hover: Color, val active: Color, val buttonBg: Color, val entryBg: Color, val scrim: Color,
    /** Blue as text or icon. */
    val accent: Color,
    /** Blue as a fill, under [accentFg]. */
    val accentBg: Color, val accentFg: Color, val accentSoft: Color,
    val destructive: Color, val destructiveBg: Color, val success: Color, val warning: Color,
    /** The shared badge and nothing else. */
    val shared: Color,
    val highlightBg: Color, val highlightFg: Color, val toastBg: Color, val toastFg: Color, val toastAction: Color, val codeBg: Color,
    /** The plate under a row, the compose bar and a menu: one step above the page. */
    val raised: Color = cardBg,
    /** A 1 dp line: the tab bar's top edge and an outline. */
    val hairline: Color = border,
    /** Third text grey, under [dimFg]: values, captions, placeholders. */
    val mutedFg: Color = dimFg,
)

/** The two themes (Justin, 2026-12-10). Both dark, both libadwaita blue; only the surfaces change. */
enum class AppTheme(val label: String) { Adwaita("Adwaita"), Oled("OLED");
    companion object { fun of(name: String?) = entries.firstOrNull { it.name == name } ?: Adwaita }
}

internal val ADWAITA_ACCENT_TEXT = Color(0xFF78AEED)

/**
 * Adwaita: the libadwaita 1.6+ dark palette (window #222226, view #1d1d20, header bar #2e2e32, dialogs and popovers #36363a,
 * accent text #78aeed on dark, accent fill #3584e4 under white; named-colors.scss of libadwaita 1.6, which `tokens.json`
 * already carries for the surfaces). Only the accent text differs from the shared dark tokens (they hold GNOME 46's #81d0ff).
 */
private val Adwaita = GnotesTokens.Dark.run {
    GnotesColors(
        windowBg, viewBg, sidebarBg, headerbarBg, dialogBg, popoverBg, Color(0xFF313137), fg, dimFg, border, hover, active, buttonBg, entryBg, scrim,
        ADWAITA_ACCENT_TEXT, accentBg, accentFg, accentSoft, destructive, destructiveBg, success, warning, shared, highlightBg, highlightFg, toastBg, toastFg, toastAction, codeBg,
        raised = Color(0xFF313137), hairline = Color(0xFF3A3A3F), mutedFg = Color(0xA6FFFFFF),
    )
}

/** OLED: pure black with the design system's dark neutrals (surface #0e0e0e, raised #141414, hairline #1a1a1a, track #262626, text #f2f2f2 / #a6a6a6 / #8c8c8c). */
private val Oled = GnotesTokens.Dark.run {
    GnotesColors(
        windowBg = Color.Black, viewBg = Color.Black, sidebarBg = Color(0xFF0E0E0E), headerbarBg = Color.Black, dialogBg = Color(0xFF1C1C1E), popoverBg = Color(0xFF1C1C1E),
        cardBg = Color(0xFF141414), fg = Color(0xFFF2F2F2), dimFg = Color(0xFFA6A6A6), border = Color(0xFF262626), hover = hover, active = active,
        buttonBg = Color(0xFF141414), entryBg = Color(0xFF141414), scrim = scrim,
        accent = ADWAITA_ACCENT_TEXT, accentBg = accentBg, accentFg = accentFg, accentSoft = accentSoft, destructive = Color(0xFFCF6679), destructiveBg = destructiveBg,
        success = success, warning = warning, shared = shared, highlightBg = highlightBg, highlightFg = highlightFg, toastBg = Color(0xFF1F1F1F), toastFg = Color(0xFFF2F2F2),
        toastAction = toastAction, codeBg = Color(0xFF141414),
        raised = Color(0xFF141414), hairline = Color(0xFF1A1A1A), mutedFg = Color(0xFF8C8C8C),
    )
}

val LocalGnotes = staticCompositionLocalOf { Adwaita }

object Gnotes {
    val colors: GnotesColors @Composable get() = LocalGnotes.current
}

/** Every Material slot, from table 3.3, so nothing falls back to Material's purple. */
internal fun schemeOf(c: GnotesColors) = ColorScheme(
    primary = c.accentBg, onPrimary = c.accentFg, primaryContainer = c.accentSoft, onPrimaryContainer = c.accent, inversePrimary = c.toastAction,
    secondary = c.accentBg, onSecondary = c.accentFg, secondaryContainer = c.buttonBg, onSecondaryContainer = c.fg,
    tertiary = c.accent, onTertiary = c.accentFg, tertiaryContainer = c.accentSoft, onTertiaryContainer = c.accent,
    background = c.windowBg, onBackground = c.fg, surface = c.viewBg, onSurface = c.fg, surfaceVariant = c.entryBg, onSurfaceVariant = c.dimFg,
    surfaceTint = Color.Transparent, inverseSurface = c.toastBg, inverseOnSurface = c.toastFg,
    error = c.destructive, onError = c.viewBg, errorContainer = c.destructiveBg, onErrorContainer = Color.White,
    outline = c.border, outlineVariant = c.border, scrim = c.scrim,
    surfaceBright = c.viewBg, surfaceDim = c.windowBg, surfaceContainerLowest = c.viewBg, surfaceContainerLow = c.dialogBg,
    surfaceContainer = c.headerbarBg, surfaceContainerHigh = c.popoverBg, surfaceContainerHighest = c.popoverBg,
)

private fun style(size: TextUnit, line: TextUnit, weight: Int) = TextStyle(fontSize = size, lineHeight = line, fontWeight = FontWeight(weight))

private val Type = GnotesTokens.Text.run {
    Typography(
        bodySmall = style(xs, xsLine, 400), labelSmall = style(xs, xsLine, 600), labelMedium = style(xs, xsLine, 600),
        bodyMedium = style(sm, smLine, 400), bodyLarge = style(md, mdLine, 400),
        titleSmall = style(sm, smLine, 700), titleMedium = style(md, mdLine, 600), labelLarge = style(md, mdLine, 600),
        titleLarge = style(lg, lgLine, 700), headlineSmall = style(xl, xlLine, 700), headlineMedium = style(xl, xlLine, 700),
        headlineLarge = style(display, displayLine, 800), displaySmall = style(display, displayLine, 800),
        displayMedium = style(display, displayLine, 800), displayLarge = style(display, displayLine, 800),
    )
}

private val AdwShapes = GnotesTokens.Radius.run {
    Shapes(extraSmall = RoundedCornerShape(sm), small = RoundedCornerShape(base), medium = RoundedCornerShape(md), large = RoundedCornerShape(lg), extraLarge = RoundedCornerShape(lg))
}

@Composable
fun GnotesTheme(theme: AppTheme = AppTheme.Adwaita, content: @Composable () -> Unit) {
    val c = if (theme == AppTheme.Oled) Oled else Adwaita
    CompositionLocalProvider(LocalGnotes provides c) {
        MaterialTheme(colorScheme = schemeOf(c), typography = Type, shapes = AdwShapes, content = content)
    }
}

internal fun themeColors(theme: AppTheme) = if (theme == AppTheme.Oled) Oled else Adwaita

/** How a note's text is set, for the reading view and the editor alike (6.3). */
object MdType {
    private val T = GnotesTokens.Text
    private val M = GnotesTokens.Markdown
    private val centred = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
    val body = TextStyle(fontSize = T.lg, lineHeight = T.lg * M.lineHeight, lineHeightStyle = centred)

    fun heading(level: Int): TextStyle {
        val (scale, weight) = when (level) { 1 -> M.h1Scale to M.h1Weight; 2 -> M.h2Scale to M.h2Weight; else -> M.h3Scale to M.h3Weight }
        return TextStyle(fontSize = T.lg * scale, lineHeight = T.lg * scale * 1.25f, fontWeight = FontWeight(weight), lineHeightStyle = centred)
    }
    val code = TextStyle(fontFamily = FontFamily.Monospace, fontSize = T.lg * M.codeScale, lineHeight = T.lg * M.codeScale * 1.6f)
    /** Inline code is a little larger than a block's. */
    val inlineCode = T.lg * 0.92f
    /** A table's cells, and the small pills for dates. */
    val cell = TextStyle(fontSize = T.md, lineHeight = T.mdLine)
    val pill = T.xs
    val bold = FontWeight(700)
}
