package com.erisdor.gnotes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.erisdor.gnotes.update.UpdateManager
import com.erisdor.gnotes.update.UpdateState

/** The avatar at the top right of each tab: who you are, Settings, updates, sign out. */
@Composable
fun AccountMenu(displayName: String, baseUrl: String, updates: UpdateManager, onSettings: () -> Unit, onSignOut: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirmOut by remember { mutableStateOf(false) }
    var showUpdates by remember { mutableStateOf(false) }
    val updateState by updates.state.collectAsState()
    Box {
        Avatar(displayName, onClick = { menu = true })
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Column { Text(displayName); Text(baseUrl, style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg) } },
                onClick = { menu = false }, enabled = false,
            )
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
