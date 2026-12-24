package com.erisdor.gnotes.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.ui.AccentColor
import com.erisdor.gnotes.ui.Chevron
import com.erisdor.gnotes.ui.GTextButton
import com.erisdor.gnotes.ui.GroupMargin
import com.erisdor.gnotes.ui.RowGroup
import com.erisdor.gnotes.ui.Tone
import com.erisdor.gnotes.ui.GIcon
import com.erisdor.gnotes.ui.Gnotes

/*
 * The suite settings standard: ten row types and the section card. Presentation only, no storage. Same names and shapes as
 * Stereo's SettingsRows.kt. Rules: one line per row (a second line only for state), a hairline around the card and between rows,
 * no leading icons, no paragraphs; explanations go into pickers and dialogs.
 */

/** A server's state as the dot and the status line show it. */
enum class ServerStatus(val line: String) {
    Connected("Connected"),
    CantConnect("Can't connect"),
    NotSet("Not set"),
    Checking("Checking…"),
}

/** One section: a muted capitals label on the page, then the rows on one lifted group. Without a [title], just the gap. */
@Composable
fun SettingsSection(title: String, content: @Composable () -> Unit) {
    val c = Gnotes.colors
    if (title.isEmpty()) Spacer(Modifier.height(24.dp)) else Text(
        title.uppercase(), color = c.mutedFg, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp),
    )
    RowGroup(Modifier.padding(horizontal = GroupMargin).fillMaxWidth(), content = content)
}

/** The screen header: 48 dp, the title in 18 sp bold, a back arrow when the screen was pushed. */
@Composable
fun SettingsHeader(title: String, onBack: (() -> Unit)? = null) {
    val c = Gnotes.colors
    Row(Modifier.fillMaxWidth().height(48.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            Box(Modifier.size(48.dp).clickable(onClick = onBack).semantics { contentDescription = "Back"; role = Role.Button }, contentAlignment = Alignment.Center) {
                Icon(GIcon["back"], contentDescription = null, tint = c.fg, modifier = Modifier.size(24.dp))
            }
        } else Spacer(Modifier.width(16.dp))
        Text(title, color = c.fg, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The shared row frame: min 56 dp (72 with a second line), 16 dp sides, the whole row ripples. [second] is state only. */
@Composable
private fun RowFrame(
    title: String, second: String? = null, secondIsError: Boolean = false, titleColor: Color = Gnotes.colors.fg,
    titleWeight: FontWeight = FontWeight.Normal, onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
) {
    val c = Gnotes.colors
    val line = second?.takeIf { it.isNotEmpty() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (line != null) 72.dp else 56.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = titleColor, fontSize = 16.sp, lineHeight = 24.sp, fontWeight = titleWeight, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line != null) {
                Text(line, color = if (secondIsError) c.destructive else c.dimFg, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) { Spacer(Modifier.width(12.dp)); trailing() }
    }
}

@Composable
private fun Value(text: String) {
    Text(text, color = Gnotes.colors.dimFg, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
}

/** Title and a switch; the whole row flips it. Disabled = muted title. */
@Composable
fun ToggleRow(title: String, checked: Boolean, enabled: Boolean = true, second: String? = null, onChange: (Boolean) -> Unit) {
    val c = Gnotes.colors
    RowFrame(title, second, titleColor = if (enabled) c.fg else c.mutedFg, onClick = if (enabled) ({ onChange(!checked) }) else null) {
        Switch(
            checked = checked, onCheckedChange = null, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = c.accentBg, checkedThumbColor = c.accentFg, checkedBorderColor = Color.Transparent,
                uncheckedTrackColor = c.track, uncheckedThumbColor = c.dimFg, uncheckedBorderColor = Color.Transparent,
                disabledCheckedTrackColor = c.track, disabledCheckedThumbColor = c.mutedFg, disabledCheckedBorderColor = Color.Transparent,
                disabledUncheckedTrackColor = c.track, disabledUncheckedThumbColor = c.mutedFg, disabledUncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/** One of N: the current value and a chevron; open [PickerDialog]. */
@Composable
fun ChoiceRow(title: String, value: String, enabled: Boolean = true, second: String? = null, onClick: () -> Unit) {
    val c = Gnotes.colors
    RowFrame(title, second, titleColor = if (enabled) c.fg else c.mutedFg, onClick = if (enabled) onClick else null) {
        Row(verticalAlignment = Alignment.CenterVertically) { Value(value); Chevron(Modifier.padding(start = 4.dp)) }
    }
}

/** A one-field editor: the value on the right ("Set" / "Not set" for secrets), a chevron; open [EditDialog]. */
@Composable
fun TextRow(title: String, value: String, onClick: () -> Unit) {
    RowFrame(title, onClick = onClick) { Row(verticalAlignment = Alignment.CenterVertically) { Value(value); Chevron(Modifier.padding(start = 4.dp)) } }
}

/** Pushes a sub-screen: an optional count or value and a chevron. */
@Composable
fun OpenRow(title: String, value: String? = null, second: String? = null, onClick: () -> Unit) {
    RowFrame(title, second, onClick = onClick) { Row(verticalAlignment = Alignment.CenterVertically) { if (value != null) Value(value); Chevron(Modifier.padding(start = 4.dp)) } }
}

/** A server: its name, the host (and user) as the second line, a status dot and a chevron; opens the Server screen. */
@Composable
fun ServerRow(name: String, host: String, status: ServerStatus, onClick: () -> Unit) {
    RowFrame(name, host, onClick = onClick) { Row(verticalAlignment = Alignment.CenterVertically) { StatusDot(status); Spacer(Modifier.width(8.dp)); Chevron(Modifier.padding(start = 4.dp)) } }
}

/** Does it now. Accent title, or red with [destructive] (then it must confirm first, see [ConfirmDialog]). */
@Composable
fun ActionRow(title: String, second: String? = null, secondIsError: Boolean = false, destructive: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Gnotes.colors
    RowFrame(
        title, second, secondIsError,
        titleColor = when { !enabled -> c.mutedFg; destructive -> c.destructive; else -> c.accent },
        titleWeight = FontWeight.Medium, onClick = if (enabled) onClick else null,
    )
}

/** Read-only: muted title, the value in primary text, no ripple. */
@Composable
fun InfoRow(title: String, value: String) {
    val c = Gnotes.colors
    RowFrame(title, titleColor = c.dimFg) {
        Text(value, color = c.fg, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
    }
}

/** A list that is not there: [title] says it is loading, empty or could not be loaded, [error] why. */
@Composable
fun StateRow(title: String, error: String? = null) = RowFrame(title, error, secondIsError = true, titleColor = Gnotes.colors.dimFg)

/** The rows of a list from the server: loading, could not load (why, and Try again), empty, or [row] for each. [what] ends "Couldn't load". */
@Composable
fun <T> LoadedRows(items: List<T>?, error: String?, what: String, empty: String, onRetry: () -> Unit, row: @Composable (T) -> Unit) {
    when {
        items == null && error != null -> { StateRow("Couldn't load $what", error); ActionRow("Try again", onClick = onRetry) }
        items == null -> StateRow("Loading…")
        items.isEmpty() -> StateRow(empty)
        else -> items.forEach { row(it) }
    }
}

/** Eight swatches edge to edge; applies at once. */
@Composable
fun AccentRow(current: Int, onPick: (Int) -> Unit) {
    val c = Gnotes.colors
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.heightIn(min = 40.dp).padding(horizontal = 16.dp).padding(top = 8.dp), contentAlignment = Alignment.CenterStart) {
            Text("Accent", color = c.fg, fontSize = 16.sp, lineHeight = 24.sp)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            AccentColor.SWATCHES.forEach { (name, argb) ->
                val on = argb == current
                // 40 dp, or an eighth of the row where eight of those don't fit (a 360 dp phone).
                Box(
                    Modifier.weight(1f, fill = false).widthIn(max = 40.dp).fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                        .then(if (on) Modifier.border(2.dp, c.fg, CircleShape) else Modifier)
                        .padding(5.dp).clip(CircleShape).background(Color(argb))
                        .semantics { contentDescription = if (on) "$name, selected" else name; role = Role.RadioButton; selected = on }
                        .clickable { onPick(argb) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (on) Icon(GIcon["check"], contentDescription = null, tint = Color(AccentColor.onAccent(argb)), modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** 8 dp: filled green = connected, filled red = can't connect, hollow ring = not set, a dim fill while checking. */
@Composable
fun StatusDot(status: ServerStatus, modifier: Modifier = Modifier) {
    val c = Gnotes.colors
    val base = modifier.size(8.dp).clip(CircleShape)
    when (status) {
        ServerStatus.Connected -> Box(base.background(c.success))
        ServerStatus.CantConnect -> Box(base.background(c.destructive))
        ServerStatus.NotSet -> Box(base.border(1.5.dp, c.track, CircleShape))
        ServerStatus.Checking -> Box(base.background(c.mutedFg))
    }
}

// ---- dialogs ----

/** Radio list: the title is the row's title, [note] is the one sentence of help, a tap picks and closes. */
@Composable
fun <T> PickerDialog(title: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit, onDismiss: () -> Unit, note: String? = null) {
    val c = Gnotes.colors
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.dialogBg, shape = RoundedCornerShape(12.dp),
        title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                if (note != null) Text(note, color = c.dimFg, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
                options.forEach { o ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(o); onDismiss() }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = o == selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.dimFg))
                        Text(label(o), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") } },
    )
}

/** One field, Save / Cancel, an optional Remove. [note] is the one sentence of help. */
@Composable
fun EditDialog(
    title: String, initial: String, label: String, note: String? = null, secret: Boolean = false, placeholder: String? = null,
    remove: (() -> Unit)? = null, onSave: (String) -> Unit, onDismiss: () -> Unit,
) {
    val c = Gnotes.colors
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.dialogBg, shape = RoundedCornerShape(12.dp),
        title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                if (note != null) Text(note, color = c.dimFg, fontSize = 14.sp, modifier = Modifier.padding(bottom = 12.dp))
                SettingsField(text, { text = it }, label, placeholder = placeholder, secret = secret)
            }
        },
        confirmButton = { GTextButton(onClick = { onSave(text); onDismiss() }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (remove != null) GTextButton(onClick = { remove(); onDismiss() }, tone = Tone.Danger) { Text("Remove") }
                GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") }
            }
        },
    )
}

/** The title is the question, one sentence of consequence, a red button repeating the verb, Cancel. */
@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val c = Gnotes.colors
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.dialogBg, shape = RoundedCornerShape(12.dp),
        title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold) }, text = { Text(text, color = c.dimFg, fontSize = 14.sp) },
        confirmButton = { GTextButton(onClick = { onDismiss(); onConfirm() }, tone = Tone.Danger) { Text(confirm) } },
        dismissButton = { GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") } },
    )
}

/** Outlined field: card fill, track border, accent border on focus, 10 dp radius, 56 dp tall. The label is the vocabulary word only. */
@Composable
fun SettingsField(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, placeholder: String? = null,
    secret: Boolean = false, keyboard: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
) {
    val c = Gnotes.colors
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true, label = { Text(label) },
        placeholder = placeholder?.let { { Text(it, color = c.mutedFg) } },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = keyboard, keyboardActions = keyboardActions, shape = RoundedCornerShape(10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = c.cardBg, unfocusedContainerColor = c.cardBg, unfocusedBorderColor = c.track, focusedBorderColor = c.accent,
            focusedLabelColor = c.accent, unfocusedLabelColor = c.dimFg, cursorColor = c.accent, focusedTextColor = c.fg, unfocusedTextColor = c.fg,
        ),
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
    )
}

/** The one primary button of a Server screen: an accent pill, 34 dp tall inside a 48 dp target. */
@Composable
fun PillButton(text: String, enabled: Boolean = true, wide: Boolean = true, onClick: () -> Unit) {
    val c = Gnotes.colors
    val width = if (wide) Modifier.fillMaxWidth() else Modifier
    Box(width.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Box(
            width.height(34.dp).clip(RoundedCornerShape(17.dp))
                .background(if (enabled) c.accentBg else c.track).then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = if (wide) 0.dp else 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, color = if (enabled) c.accentFg else c.mutedFg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}
