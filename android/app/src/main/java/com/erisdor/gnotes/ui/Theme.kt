package com.erisdor.gnotes.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Tokens ported from web/src/app.css (Adwaita): light values in :root, dark under prefers-color-scheme.
 * Roles the Material scheme has no slot for live here.
 */
data class GnotesColors(
    val windowBg: Color,
    val viewBg: Color,
    val headerbarBg: Color,
    val dimFg: Color,
    val border: Color,
    val accent: Color,       // blue text and icons: crumbs, folders, current place
    val accentBg: Color,     // blue fill for the primary action
    val shared: Color,
    val destructive: Color,
    val entryBg: Color,
)

private val Light = GnotesColors(
    windowBg = Color(0xFFFAFAFB), viewBg = Color(0xFFFFFFFF), headerbarBg = Color(0xFFFFFFFF),
    dimFg = Color(0x8C000006), border = Color(0x1F000006), accent = Color(0xFF0461BE), accentBg = Color(0xFF3584E4),
    shared = Color(0xFFE5A50A), destructive = Color(0xFFC30000), entryBg = Color(0x14000006),
)
private val Dark = GnotesColors(
    windowBg = Color(0xFF222226), viewBg = Color(0xFF1D1D20), headerbarBg = Color(0xFF2E2E32),
    dimFg = Color(0x8CFFFFFF), border = Color(0x26FFFFFF), accent = Color(0xFF81D0FF), accentBg = Color(0xFF3584E4),
    shared = Color(0xFFF6D32D), destructive = Color(0xFFFF938C), entryBg = Color(0x1AFFFFFF),
)

val LocalGnotes = staticCompositionLocalOf { Light }

object Gnotes {
    val colors: GnotesColors @Composable get() = LocalGnotes.current
}

// --text-xs..xl at 15px root: 12 / 13 / 15 / 17 / 22 sp; radii 7 / 9 / 12 / 15.
private val Type = Typography(
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    headlineMedium = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
)
private val AdwShapes = Shapes(
    extraSmall = RoundedCornerShape(7.dp), small = RoundedCornerShape(9.dp), medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(15.dp), extraLarge = RoundedCornerShape(15.dp),
)

@Composable
fun GnotesTheme(dark: Boolean = isSystemInDarkTheme(), dynamic: Boolean = false, content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val wallpaper = if (dynamic && UiPrefs.dynamicSupported(android.os.Build.VERSION.SDK_INT))
        if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
    else null
    val base = if (dark) Dark else Light
    // Wallpaper colours replace only the blue; surfaces, the yellow for shared and the red stay gnotes.
    val c = if (wallpaper != null) base.copy(accent = wallpaper.primary, accentBg = wallpaper.primary) else base
    val fg = if (dark) Color.White else Color(0xCC000006)
    val scheme = if (wallpaper != null) wallpaper.copy(background = c.windowBg, surface = c.viewBg) else if (dark) {
        darkColorScheme(
            primary = c.accentBg, onPrimary = Color.White, background = c.windowBg, onBackground = fg,
            surface = c.viewBg, onSurface = fg, surfaceVariant = c.entryBg, onSurfaceVariant = c.dimFg,
            surfaceContainer = c.headerbarBg, surfaceContainerHigh = Color(0xFF36363A), surfaceContainerHighest = Color(0xFF36363A),
            outline = c.border, outlineVariant = c.border, error = c.destructive, secondaryContainer = Color(0x1AFFFFFF), onSecondaryContainer = fg,
        )
    } else {
        lightColorScheme(
            primary = c.accentBg, onPrimary = Color.White, background = c.windowBg, onBackground = fg,
            surface = c.viewBg, onSurface = fg, surfaceVariant = c.entryBg, onSurfaceVariant = c.dimFg,
            surfaceContainer = c.headerbarBg, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
            outline = c.border, outlineVariant = c.border, error = c.destructive, secondaryContainer = Color(0x14000006), onSecondaryContainer = fg,
        )
    }
    CompositionLocalProvider(LocalGnotes provides c) {
        MaterialTheme(colorScheme = scheme, typography = Type, shapes = AdwShapes, content = content)
    }
}

/** The sizes and colours the reading view and the editor share, so a note looks the same in both. */
object MdType {
    val body = TextStyle(
        fontSize = 16.sp, lineHeight = 25.sp,
        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.None),
    )
    fun heading(level: Int) = when (level) {
        1 -> TextStyle(fontSize = 27.sp, lineHeight = 34.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        2 -> TextStyle(fontSize = 21.sp, lineHeight = 28.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        3 -> TextStyle(fontSize = 18.sp, lineHeight = 25.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        else -> TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    }
    val code = TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 13.5.sp, lineHeight = 20.sp)
}
