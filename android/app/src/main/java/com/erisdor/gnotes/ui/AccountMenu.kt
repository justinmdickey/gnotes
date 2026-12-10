package com.erisdor.gnotes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.erisdor.gnotes.update.UpdateManager
import com.erisdor.gnotes.update.UpdateState

/**
 * The one menu at the top right of a tab: [extra] items for the place, then Settings, Check for updates and Sign out. It replaces the
 * avatar menu (the redesign has no avatar in any header). [extra] gets a function that closes the menu.
 */
@Composable
fun AccountMenu(
    displayName: String, baseUrl: String, updates: UpdateManager, onSettings: () -> Unit, onSignOut: () -> Unit,
    extra: @Composable ColumnScope.(close: () -> Unit) -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    var confirmOut by remember { mutableStateOf(false) }
    var showUpdates by remember { mutableStateOf(false) }
    val updateState by updates.state.collectAsState()
    Box {
        HeaderIcon("more", "More") { menu = true }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = Gnotes.colors.popoverBg) {
            extra { menu = false }
            DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; onSettings() })
            DropdownMenuItem(
                text = { Text(if (updateState is UpdateState.Available) "Update available" else "Check for updates") },
                onClick = { menu = false; showUpdates = true; updates.checkNow() },
            )
            DropdownMenuItem(text = { Text("Sign out") }, onClick = { menu = false; confirmOut = true })
        }
    }
    if (confirmOut) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmOut = false }, title = { Text("Sign out?") },
        text = { Text("You will need your server address and password to sign in again.") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmOut = false; onSignOut() }) { Text("Sign out", color = Gnotes.colors.destructive) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmOut = false }) { Text("Cancel") } },
    )
    if (showUpdates) UpdateDialog(updates, onDismiss = { showUpdates = false })
}
