package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack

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

/**
 * An empty or failed page: one line in secondary text, and the action that fixes it. [body] is only the failure's reason or a
 * rare second line; the old icon badge and the explanatory sentence are gone (redesign, "StateBlock").
 */
@Composable
fun EmptyState(title: String, body: String = "", icon: ImageVector = NoteIcon, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(GnotesTokens.Space.xl3), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(title, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (body.isNotBlank() && action != null) Text(body, color = Gnotes.colors.mutedFg, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        if (action != null) { Spacer(Modifier.height(GnotesTokens.Space.lg)); GTextButton(onClick = onAction) { Text(action) } }
    }
}

/** What the slim line under the header says right now (null = hide it) and what tapping it does. Provided by the signed-in host. */
class SyncUi(val text: String?, val retry: () -> Unit)
val LocalSync = compositionLocalOf { SyncUi(null) {} }

/** The web's offline strip: one quiet 24 dp line under the header while the device is offline or the server is out of reach. Tap to try again. */
@Composable
fun SyncLine() {
    val sync = LocalSync.current
    var last by remember { mutableStateOf("") }
    if (sync.text != null) last = sync.text
    AnimatedVisibility(sync.text != null, enter = expandVertically(tween(GnotesTokens.Motion.fastMs, easing = GnotesTokens.Motion.easeOut)) + fadeIn(tween(GnotesTokens.Motion.fastMs)), exit = shrinkVertically(tween(GnotesTokens.Motion.fastMs, easing = GnotesTokens.Motion.easeOut)) + fadeOut(tween(GnotesTokens.Motion.fastMs))) {
        Row(
            Modifier.fillMaxWidth().background(Gnotes.colors.raised).clickable(onClick = sync.retry).height(24.dp).padding(horizontal = 16.dp)
                .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite; contentDescription = last },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GIconView("offline", tint = Gnotes.colors.dimFg, size = 14)
            Text(last, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** The 48 dp bar at the top of every screen: back (when there is somewhere to go), a title, at most two icon buttons. No divider, no subtitle. The offline line sits under it unless [sync] is off. */
@Composable
fun AppHeader(title: String?, onBack: (() -> Unit)? = null, sync: Boolean = true, content: @Composable RowScope.() -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}) {
  Column {
    Row(Modifier.fillMaxWidth().height(48.dp).background(Gnotes.colors.headerbarBg).padding(start = if (onBack != null) 0.dp else 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        if (title != null) Text(title, Modifier.weight(1f).padding(start = if (onBack != null) 0.dp else 0.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        content()
        actions()
    }
    if (sync) SyncLine()
  }
}

/** A header icon button: 48 dp touch target, secondary colour. */
@Composable
fun HeaderIcon(icon: String, desc: String, tint: androidx.compose.ui.graphics.Color = Gnotes.colors.dimFg, onClick: () -> Unit) =
    IconButton(onClick = onClick, Modifier.size(48.dp)) { GIconView(icon, tint = tint, desc = desc) }

/**
 * The one row of every list, as row [index] of the [count] on its group: an optional 48 dp icon, a title, an optional second line and one
 * trailing value. [chevron] marks a row that opens another list; a note shows its date instead. [selected] takes the accent wash (the open note in a tablet's list).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ListRow(
    title: String, modifier: Modifier = Modifier, subtitle: AnnotatedString? = null, leadingIcon: String? = null, trailing: String? = null,
    trailingIcon: String? = null, selected: Boolean = false, dimTitle: Boolean = false, chevron: Boolean = false, index: Int = 0, count: Int = 1,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val c = Gnotes.colors
    val haptics = rememberHaptics()
    val card = if (selected) c.accentSoft.compositeOver(c.cardBg) else c.cardBg
    Row(
        modifier.fillMaxWidth().groupRow(index, count, card)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick?.let { go -> { haptics.hold(); go() } }).heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leadingIcon != null) Box(Modifier.size(48.dp), Alignment.Center) { GIconView(leadingIcon, tint = c.dimFg, size = 24) }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp), color = if (dimTitle) c.dimFg else c.fg, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (subtitle != null && subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = c.dimFg, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (trailing != null || trailingIcon != null || chevron) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (trailingIcon != null) GIconView(trailingIcon, tint = c.mutedFg, size = 16)
            if (trailing != null) Text(trailing, color = c.mutedFg, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), maxLines = 1)
            if (chevron) Chevron()
        }
    }
}

/** The pill search field at the top of a list: entry colour, a search icon, a clear button once there is text. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, focus: androidx.compose.ui.focus.FocusRequester? = null, onSearch: () -> Unit = {}) {
    val c = Gnotes.colors
    androidx.compose.foundation.text.BasicTextField(
        value, onChange, modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(10.dp)).background(c.raised).then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.fg), cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSearch() }),
    ) { inner ->
        Row(Modifier.padding(start = 12.dp, end = 4.dp).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            GIconView("search", tint = c.dimFg, size = 18)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (value.isEmpty()) Text(placeholder, color = c.mutedFg, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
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

/** A small group title above rows, in tracked caps. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier.fillMaxWidth().padding(start = GnotesTokens.Space.xl, end = GnotesTokens.Space.xl, top = GnotesTokens.Space.xl, bottom = 6.dp),
        color = Gnotes.colors.mutedFg, style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp, letterSpacing = 1.sp), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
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

/**
 * Every dropdown (⋮) menu in the app. Material's default container is the headerbar colour, which is pure black in OLED and
 * hides the menu against the note, so it sits on the popover colour with a hairline edge (a shadow is invisible on black).
 */
@Composable
fun GMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    DropdownMenu(
        expanded = expanded, onDismissRequest = onDismissRequest, modifier = modifier,
        shape = RoundedCornerShape(12.dp), containerColor = Gnotes.colors.popoverBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, Gnotes.colors.border),
        content = content,
    )

/** What a dialog or sheet button means: the action in the accent, the way out quiet, the one that destroys in red. */
enum class Tone { Accent, Quiet, Danger }

/**
 * Every quiet button in the app: an outline, so it reads as a button, and its text in the colour of its [tone]. [flat] drops the outline
 * and is only for a toolbar over the keyboard or a small pop-up, where the bar itself says these are buttons.
 */
@Composable
fun GTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tone: Tone = Tone.Accent, flat: Boolean = false, contentPadding: PaddingValues = if (flat) ButtonDefaults.TextButtonContentPadding else PaddingValues(horizontal = 16.dp), content: @Composable RowScope.() -> Unit) {
    val c = Gnotes.colors
    val color = when (tone) { Tone.Accent -> c.accent; Tone.Quiet -> c.dimFg; Tone.Danger -> c.destructive }
    TextButton(
        onClick = onClick, modifier = modifier, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = color, disabledContentColor = c.mutedFg),
        border = if (flat) null else androidx.compose.foundation.BorderStroke(1.dp, c.track), contentPadding = contentPadding, content = content,
    )
}
