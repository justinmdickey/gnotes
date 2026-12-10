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
import androidx.compose.ui.focus.focusRequester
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
    val replace: (String) -> Unit = {},
)

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("no Navigator") }

/** An empty or failed page (6.10): the icon in a soft round badge, a title, one sentence, and the action that fixes it. */
@Composable
fun EmptyState(title: String, body: String, icon: ImageVector = NoteIcon, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(GnotesTokens.Space.xl3), Arrangement.Center, Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(Gnotes.colors.buttonBg), Alignment.Center) { Icon(icon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(32.dp)) }
        Spacer(Modifier.height(GnotesTokens.Space.xl))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(GnotesTokens.Space.xs))
        Text(body, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(GnotesTokens.Space.xl)); Button(onClick = onAction) { Text(action) } }
    }
}

/** The pill search field at the top of a list: entry colour, a search icon, a clear button once there is text. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, focus: androidx.compose.ui.focus.FocusRequester? = null, onSearch: () -> Unit = {}) {
    val c = Gnotes.colors
    androidx.compose.foundation.text.BasicTextField(
        value, onChange, modifier.fillMaxWidth().height(44.dp).clip(CircleShape).background(c.entryBg).then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.fg), cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accentBg),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSearch() }),
    ) { inner ->
        Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            GIconView("search", tint = c.dimFg, size = 18)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (value.isEmpty()) Text(placeholder, color = c.dimFg, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                inner()
            }
            if (value.isNotEmpty()) IconButton(onClick = { onChange("") }, Modifier.size(36.dp)) { GIconView("close", tint = c.dimFg, size = 16, desc = "Clear") }
        }
    }
}

@Composable
fun Avatar(name: String, size: Int = 36, onClick: (() -> Unit)? = null) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(Gnotes.colors.accentBg).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        Alignment.Center,
    ) { Text(name.firstOrNull()?.uppercase() ?: "?", color = Gnotes.colors.accentFg, style = if (size > 44) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium) }
}

/** A small group title above rows (6.1, 6.11). */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.fillMaxWidth().padding(start = GnotesTokens.Space.xl, end = GnotesTokens.Space.xl, top = GnotesTokens.Space.xl, bottom = GnotesTokens.Space.sm),
        color = Gnotes.colors.dimFg, style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
    )
}

@Composable
fun GIconView(name: String, tint: androidx.compose.ui.graphics.Color = LocalContentColor.current, size: Int = 24, desc: String? = null) {
    Icon(GIcon[name], desc, tint = tint, modifier = Modifier.size(size.dp))
}

/**
 * Every bottom sheet in the app: it opens at its full height in one move (no half-open stop to jump from), sits on the
 * dialog colour and keeps clear of the keyboard and the gesture bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor = Gnotes.colors.dialogBg, contentColor = Gnotes.colors.fg, content = content,
)

/**
 * Whether the pull-to-refresh indicator shows. It follows the person's pull and nothing else: a refresh the app starts itself
 * (opening a list, switching tabs, coming back from a note, after a create or a move) never shows the arrow.
 */
class Pulling {
    var active by mutableStateOf(false)
        private set

    suspend fun run(block: suspend () -> Unit) {
        active = true
        try { block() } finally { active = false }
    }
}

@Composable
fun rememberPulling() = remember { Pulling() }
