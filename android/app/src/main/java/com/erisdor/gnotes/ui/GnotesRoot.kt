package com.erisdor.gnotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.SessionState
import kotlinx.coroutines.launch

/** Routes are strings so the back stack survives rotation: `f:` the top level, `f:<notebook id>`, `n:<note id>`. */
@Composable
fun GnotesRoot(container: AppContainer) {
    val session by container.session.collectAsState()
    LaunchedEffect(Unit) { container.restore() }
    when (val s = session) {
        SessionState.Loading -> Box(Modifier.fillMaxSize())
        SessionState.SignedOut -> SignInScreen(container)
        is SessionState.SignedIn -> SignedInHost(container, s.session.displayName, s.session.baseUrl)
    }
}

@Composable
private fun SignedInHost(container: AppContainer, displayName: String, baseUrl: String) {
    var stackText by rememberSaveable { mutableStateOf("f:") }
    val stack = stackText.split("|")
    fun push(r: String) { stackText = "$stackText|$r" }
    fun pop() { if (stack.size > 1) stackText = stack.dropLast(1).joinToString("|") }
    BackHandler(enabled = stack.size > 1) { pop() }

    val route = stack.last()
    val scope = rememberCoroutineScope()
    if (route.startsWith("n:")) {
        val id = route.removePrefix("n:")
        val vm: NoteViewModel = viewModel(key = route, factory = viewModelFactory { initializer { NoteViewModel(container, id) } })
        NoteScreen(vm, onBack = ::pop, onTrashed = ::pop)
    } else {
        val folder = route.removePrefix("f:").ifEmpty { null }
        val vm: BrowseViewModel = viewModel(factory = viewModelFactory { initializer { BrowseViewModel(container) } })
        BrowseScreen(
            vm = vm, folder = folder, displayName = displayName, baseUrl = baseUrl,
            onBack = ::pop,
            onOpenFolder = { push("f:$it") },
            onOpenNote = { push("n:$it") },
            onSignOut = { scope.launch { container.signOut() } },
            updates = container.updates,
        )
    }
}

