package com.erisdor.gnotes.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.LaunchAction
import com.erisdor.gnotes.model.InvitePreview
import kotlinx.coroutines.launch

/** Opened from an invite link: who invited you, then a name and password to make the account (the web's /join page). */
@Composable
fun JoinScreen(container: AppContainer, join: LaunchAction.Join, onCancel: () -> Unit) {
    val c = Gnotes.colors
    var preview by remember(join) { mutableStateOf<InvitePreview?>(null) }
    var dead by remember(join) { mutableStateOf<String?>(null) }
    var user by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(join) {
        try { preview = container.api.invitePreview(join.baseUrl, join.token) } catch (e: GnotesException) { dead = e.message ?: "This invite link isn't valid any more." }
    }
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.Center) {
            Text("Join Gnotes", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(4.dp))
            val p = preview
            when {
                dead != null -> Text(dead!!, color = MaterialTheme.colorScheme.error)
                p == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> Text(
                    if (p.shared != null) "${p.inviter} shared \"${p.shared}\" with you. Make an account on ${join.baseUrl.substringAfter("://")} to open it."
                    else "${p.inviter} invited you to ${join.baseUrl.substringAfter("://")}.",
                    color = c.dimFg, style = MaterialTheme.typography.bodyLarge,
                )
            }
            if (preview != null) {
                Spacer(Modifier.height(20.dp))
                JoinField("Username", user, { user = it })
                Spacer(Modifier.height(12.dp))
                JoinField("Your name", name, { name = it })
                Spacer(Modifier.height(12.dp))
                JoinField("Password", pass, { pass = it }, password = true)
                error?.let { Spacer(Modifier.height(12.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(20.dp))
                Button(
                    enabled = !busy && user.isNotBlank() && pass.length >= 8, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    onClick = {
                        busy = true; error = null
                        scope.launch {
                            try { container.join(join.baseUrl, join.token, user.trim(), name.trim().ifEmpty { user.trim() }, pass); container.launch.value = null }
                            catch (e: GnotesException) { error = e.message }
                            busy = false
                        }
                    },
                ) { if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary) else Text("Join") }
            }
            GTextButton(onClick = onCancel, Modifier.align(Alignment.CenterHorizontally)) { Text("Sign in instead") }
        }
    }
}

@Composable
private fun JoinField(label: String, value: String, onChange: (String) -> Unit, password: Boolean = false) = OutlinedTextField(
    value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small,
    visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Next, autoCorrectEnabled = false),
)
