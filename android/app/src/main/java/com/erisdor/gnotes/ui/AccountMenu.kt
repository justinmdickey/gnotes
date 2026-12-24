package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.update.UpdateManager
import com.erisdor.gnotes.update.offered

/**
 * The one menu at the top right of a tab: [extra] items for the place, then Settings and Sign out. It replaces the
 * avatar menu (the redesign has no avatar in any header). [extra] gets a function that closes the menu.
 */
@Composable
fun AccountMenu(
    displayName: String, baseUrl: String, updates: UpdateManager, onSettings: () -> Unit, onSignOut: () -> Unit,
    extra: @Composable ColumnScope.(close: () -> Unit) -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    var confirmOut by remember { mutableStateOf(false) }
    val state by updates.state.collectAsState()
    val update = state.offered != null
    Box {
        HeaderIcon("more", if (update) "More, update available" else "More") { menu = true }
        if (update) UpdateDot(Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 10.dp))
        GMenu(expanded = menu, onDismissRequest = { menu = false }) {
            extra { menu = false }
            DropdownMenuItem(text = { Text("Settings") }, modifier = if (update) Modifier.semantics { contentDescription = "Settings, update available" } else Modifier,
                trailingIcon = if (update) ({ UpdateDot() }) else null, onClick = { menu = false; onSettings() })
            DropdownMenuItem(text = { Text("Sign out") }, onClick = { menu = false; confirmOut = true })
        }
    }
    if (confirmOut) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmOut = false }, title = { Text("Sign out?") },
        text = { Text("You will need your server address and password to sign in again.") },
        confirmButton = { GTextButton(onClick = { confirmOut = false; onSignOut() }) { Text("Sign out", color = Gnotes.colors.destructive) } },
        dismissButton = { GTextButton(onClick = { confirmOut = false }, tone = Tone.Quiet) { Text("Cancel") } },
    )
}

/** An update is on offer: 8 dp in the accent, on the way to Settings. */
@Composable
private fun UpdateDot(modifier: Modifier = Modifier) = Box(modifier.size(8.dp).background(Gnotes.colors.accent, CircleShape))
