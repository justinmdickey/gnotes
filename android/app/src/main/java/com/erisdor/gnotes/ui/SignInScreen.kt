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
import com.erisdor.gnotes.data.ServerUrl
import kotlinx.coroutines.launch

@Composable
fun SignInScreen(container: AppContainer) {
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { if (url.isEmpty()) url = container.sessionStore.lastUrl() }

    fun submit() {
        val base = ServerUrl.normalize(url)
        if (base == null) { error = "Type your server's address, like notes.example.com"; return }
        if (user.isBlank() || pass.isEmpty()) { error = "Type your username and password."; return }
        busy = true; error = null
        scope.launch {
            try { container.signIn(base, user.trim(), pass) } catch (e: GnotesException) { error = e.message }
            busy = false
        }
    }

    // The form keeps a phone's width on a tablet instead of stretching edge to edge.
    Box(Modifier.fillMaxSize(), Alignment.Center) { Column(
        Modifier.widthIn(max = 440.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(NoteIcon, null, tint = Gnotes.colors.accent, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(12.dp))
        Text("Gnotes", style = MaterialTheme.typography.headlineMedium)
        Text("Sign in to your server", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(24.dp))
        Field("Server address", url, { url = it }, keyboard = KeyboardType.Uri)
        Spacer(Modifier.height(12.dp))
        Field("Username", user, { user = it })
        Spacer(Modifier.height(12.dp))
        Field("Password", pass, { pass = it }, password = true, ime = ImeAction.Go, onGo = ::submit)
        error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = ::submit, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            else Text("Sign in")
        }
    } }
}

@Composable
private fun Field(
    label: String, value: String, onChange: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text, password: Boolean = false, ime: ImeAction = ImeAction.Next, onGo: () -> Unit = {},
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) KeyboardType.Password else keyboard, imeAction = ime,
            autoCorrectEnabled = false, capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None,
        ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { onGo() }),
        shape = MaterialTheme.shapes.small,
    )
}
