package com.erisdor.gnotes.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.erisdor.gnotes.data.TreeLogic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteScreen(vm: NoteViewModel, onBack: () -> Unit, onTrashed: () -> Unit, showBack: Boolean = true) {
    val st by vm.state.collectAsState()
    val trashError by vm.trashError.collectAsState()
    var value by remember { mutableStateOf(TextFieldValue("")) }
    var menu by remember { mutableStateOf(false) }
    var confirmTrash by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val snackbar = remember { SnackbarHostState() }

    // Text replaced from outside the keyboard (first load, a server merge): take it, keep the cursor if we can.
    LaunchedEffect(st.revision) {
        if (st.revision > 0 && st.text != value.text) {
            val at = value.selection.start.coerceAtMost(st.text.length)
            value = TextFieldValue(st.text, androidx.compose.ui.text.TextRange(if (value.text.isEmpty()) st.text.length else at))
        }
    }
    // A brand new note opens with the keyboard up.
    LaunchedEffect(st.loading, st.canEdit) { if (!st.loading && st.canEdit && st.text.isEmpty()) runCatching { focus.requestFocus() } }
    LaunchedEffect(trashError) { trashError?.let { snackbar.showSnackbar(it); vm.trashError.value = null } }

    // Save when the app goes to the background.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) vm.editor.flush() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    val dim = Gnotes.colors.dimFg
    val accent = Gnotes.colors.accent
    val style = remember(dim, accent) { MarkdownStyle(dim, accent) }
    val title = TreeLogic.displayTitle(st.text.lineSequence().firstOrNull().orEmpty().trimStart('#', ' '))

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Gnotes.colors.headerbarBg),
                navigationIcon = { if (showBack) IconButton(onClick = { vm.editor.flush(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        val status = when {
                            st.saveFailed -> "Couldn't save, trying again…"
                            st.dirty -> "Saving…"
                            !st.canEdit -> "Read only"
                            else -> null
                        }
                        if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, color = if (st.saveFailed) MaterialTheme.colorScheme.error else Gnotes.colors.dimFg)
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Move to trash", color = Gnotes.colors.destructive) },
                                onClick = { menu = false; confirmTrash = true },
                            )
                        }
                    }
                },
            )
            HorizontalDivider(color = Gnotes.colors.border)
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                st.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                st.error != null -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(st.error!!, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = vm::retry) { Text("Try again") }
                }
                else -> BasicTextField(
                    value = value,
                    onValueChange = { value = it; vm.editor.edit(it.text) },
                    readOnly = !st.canEdit,
                    textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp), lineHeight = androidx.compose.ui.unit.TextUnit(23f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    cursorBrush = SolidColor(Gnotes.colors.accentBg),
                    visualTransformation = style,
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).focusRequester(focus),
                )
            }
        }
    }

    if (confirmTrash) AlertDialog(
        onDismissRequest = { confirmTrash = false },
        title = { Text("Move to trash?") }, text = { Text("You can restore it from the trash on the web for 30 days.") },
        confirmButton = { TextButton(onClick = { confirmTrash = false; vm.trash(onTrashed) }) { Text("Move to trash", color = Gnotes.colors.destructive) } },
        dismissButton = { TextButton(onClick = { confirmTrash = false }) { Text("Cancel") } },
    )
}
