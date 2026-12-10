package com.erisdor.gnotes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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

private val DIALOG_WIDTH = 320.dp
private val MESSAGE_HEIGHT = 96.dp
private val DETAIL_HEIGHT = 120.dp

/** "Check for updates": shows what the updater is doing and the one action that fits. */
@Composable
fun UpdateDialog(updates: UpdateManager, onDismiss: () -> Unit) {
    val state by updates.state.collectAsState()
    UpdateDialogContent(
        state, onDismiss = {
            if (state is UpdateState.Installing || state is UpdateState.AwaitingConfirmation) updates.cancelInstall()
            onDismiss()
        },
        onAction = updates::onTap, onToken = updates::setToken,
    )
}

/**
 * The dialog itself, drawn from a state. The dialog has one fixed size from the first frame: fixed width, a fixed-height message,
 * a progress line (empty when idle), a fixed-height scrollable box for release notes, and a button that greys out instead of
 * disappearing. Nothing animates, so tapping "Check now" changes words, never the shape.
 */
@Composable
fun UpdateDialogContent(state: UpdateState, onDismiss: () -> Unit, onAction: () -> Unit, onToken: (String) -> Unit) {
    val (message, action) = describe(state)
    var token by remember { mutableStateOf("") }
    var lastAction by remember { mutableStateOf(action ?: "Check now") }
    if (action != null) lastAction = action
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.width(DIALOG_WIDTH),
        title = { Text("Gnotes ${BuildConfig.VERSION_NAME}") },
        text = {
            // Three regions of fixed size, so nothing moves or resizes as the state changes: message, progress bar, and a box for
            // the release notes (or the token field). No animation; release notes show whole, at once, and scroll when long.
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(MESSAGE_HEIGHT).verticalScroll(rememberScrollState())) { Text(message) }
                Box(Modifier.fillMaxWidth().height(20.dp).testTag("update-progress"), contentAlignment = Alignment.Center) {
                    val s = state
                    when {
                        s is UpdateState.Downloading && s.total > 0 -> LinearProgressIndicator(progress = { (s.done.toFloat() / s.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        s is UpdateState.Downloading || s is UpdateState.Checking || s is UpdateState.Installing -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                Box(Modifier.fillMaxWidth().height(DETAIL_HEIGHT).verticalScroll(rememberScrollState()).testTag("update-detail")) {
                    if (state is UpdateState.NeedsToken) {
                        OutlinedTextField(
                            token, { token = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Read-only token") },
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                    if (state is UpdateState.Available && state.info.notes.isNotBlank()) {
                        Text(state.info.notes.trim(), style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg)
                    }
                }
            }
        },
        confirmButton = {
            if (state !is UpdateState.Disabled) TextButton(
                onClick = { if (state is UpdateState.NeedsToken) onToken(token) else onAction() },
                enabled = action != null && (state !is UpdateState.NeedsToken || token.isNotBlank()),
            ) { Text(lastAction) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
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
