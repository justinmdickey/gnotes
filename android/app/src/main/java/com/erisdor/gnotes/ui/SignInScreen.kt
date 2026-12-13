package com.erisdor.gnotes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.ServerUrl
import com.erisdor.gnotes.ui.settings.ServerErrors
import com.erisdor.gnotes.ui.settings.ServerField
import com.erisdor.gnotes.ui.settings.ServerScreen
import com.erisdor.gnotes.ui.settings.ServerStatus
import com.erisdor.gnotes.ui.settings.connectThenSave
import kotlinx.coroutines.launch

/** First run: the same Server screen as Settings (same fields, same button, same errors) with the app's name as the title. Connect signs in; nothing is kept unless it works. */
@Composable
fun SignInScreen(container: AppContainer) {
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { if (url.isEmpty()) url = container.sessionStore.lastUrl() }

    // The form keeps a phone's width on a tablet instead of stretching edge to edge.
    Box(Modifier.fillMaxSize(), Alignment.TopCenter) { Box(Modifier.widthIn(max = 440.dp)) {
        ServerScreen(
            title = "Gnotes", status = ServerStatus.NotSet, showStatus = false, connecting = busy, error = error,
            connectEnabled = url.isNotBlank() && user.isNotBlank() && pass.isNotEmpty(),
            fields = listOf(
                ServerField("Address", url, { url = it }, placeholder = "https://notes.example.com", keyboard = KeyboardType.Uri),
                ServerField("Username", user, { user = it }),
                ServerField("Password", pass, { pass = it }, secret = true),
            ),
            onConnect = {
                val base = ServerUrl.normalize(url)
                if (base == null) { error = "Check the address."; return@ServerScreen }
                busy = true; error = null
                scope.launch {
                    error = connectThenSave(check = { runCatching { container.signIn(base, user.trim(), pass) } }, save = {})
                    busy = false
                }
            },
        )
    } }
}
