package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** Shows a snackbar; [action] (with its label) runs when the user taps it, e.g. Undo. */
fun interface Toaster { fun show(message: String, actionLabel: String?, action: (() -> Unit)?) }

val LocalToast = staticCompositionLocalOf { Toaster { _, _, _ -> } }

/** Where the user can go; provided once by the root so any screen can open a note or a place. */
class Navigator(
    val openNote: (String) -> Unit,
    val openFolder: (String?) -> Unit,
    val go: (String) -> Unit,
    val back: () -> Unit,
    val switchTab: (com.erisdor.gnotes.ui.nav.Tab) -> Unit,
    val showDialog: (DialogSpec) -> Unit,
)

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("no Navigator") }

@Composable
fun EmptyState(title: String, body: String, icon: ImageVector = NoteIcon) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(icon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(body, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
fun Avatar(name: String, size: Int = 36, onClick: (() -> Unit)? = null) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(Gnotes.colors.accentBg).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        Alignment.Center,
    ) { Text(name.firstOrNull()?.uppercase() ?: "?", color = MaterialTheme.colorScheme.onPrimary, style = if (size > 44) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium) }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
        color = Gnotes.colors.dimFg, style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
fun GIconView(name: String, tint: androidx.compose.ui.graphics.Color = LocalContentColor.current, size: Int = 24, desc: String? = null) {
    Icon(GIcon[name], desc, tint = tint, modifier = Modifier.size(size.dp))
}
