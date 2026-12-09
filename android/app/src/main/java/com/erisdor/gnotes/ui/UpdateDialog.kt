package com.erisdor.gnotes.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.BuildConfig
import com.erisdor.gnotes.update.UpdateManager
import com.erisdor.gnotes.update.UpdateState

/** "Check for updates": shows what the updater is doing and the one action that fits. */
@Composable
fun UpdateDialog(updates: UpdateManager, onDismiss: () -> Unit) {
    val state by updates.state.collectAsState()
    val (message, action) = describe(state)
    var token by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Gnotes ${BuildConfig.VERSION_NAME}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(message)
                val s = state
                if (s is UpdateState.Downloading) {
                    Spacer(Modifier.height(12.dp))
                    if (s.total > 0) LinearProgressIndicator(progress = { (s.done.toFloat() / s.total).coerceIn(0f, 1f) })
                    else LinearProgressIndicator()
                }
                if (s is UpdateState.NeedsToken) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        token, { token = it }, singleLine = true, label = { Text("Read-only token") },
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
                if (s is UpdateState.Checking) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator() }
                if (s is UpdateState.Available && s.info.notes.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(s.info.notes.trim(), style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg)
                }
            }
        },
        confirmButton = {
            if (action != null) TextButton(
                onClick = { if (state is UpdateState.NeedsToken) updates.setToken(token) else updates.onTap() },
                enabled = state !is UpdateState.NeedsToken || token.isNotBlank(),
            ) { Text(action) }
        },
        dismissButton = {
            TextButton(onClick = {
                if (state is UpdateState.Installing || state is UpdateState.AwaitingConfirmation) updates.cancelInstall()
                onDismiss()
            }) { Text("Close") }
        },
    )
}

private fun describe(s: UpdateState): Pair<String, String?> = when (s) {
    UpdateState.Disabled -> "Updates are switched off in debug builds." to null
    UpdateState.Idle -> "Not checked yet." to "Check now"
    is UpdateState.NeedsToken ->
        (if (s.rejected) "The release server refused the saved token. Paste a new read-only token (Forgejo: Settings > Applications, scope read:repository)."
        else "This release server only lets signed-in users read releases. Paste a read-only token (Forgejo: Settings > Applications, scope read:repository).") to "Save token"
    UpdateState.Checking -> "Checking for a newer version..." to null
    is UpdateState.UpToDate -> "You have the latest version." to "Check again"
    is UpdateState.Available -> "Version ${s.info.version} is available." to "Download and install"
    is UpdateState.Downloading -> "Downloading version ${s.info.version}..." to null
    is UpdateState.NeedsInstallPermission -> "Allow Gnotes to install apps, then tap Install." to "Open settings"
    is UpdateState.Installing -> "Handing version ${s.info.version} to Android..." to null
    is UpdateState.AwaitingConfirmation -> "Android needs one tap to install version ${s.info.version}." to "Install now"
    is UpdateState.Failed -> s.message to (if (s.info != null) "Retry" else "Check again")
}
