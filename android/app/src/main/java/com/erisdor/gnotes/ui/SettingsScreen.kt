package com.erisdor.gnotes.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.AppApi
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What each scope of a key lets it do, in words. */
object KeyScopes {
    val all = listOf("read" to "Read only", "add" to "Add only", "write" to "Read and write")
    fun label(scope: String) = all.firstOrNull { it.first == scope }?.second ?: scope
    fun hint(scope: String) = when (scope) {
        "read" -> "Can read notes. Cannot change anything."
        "add" -> "Can make notes and add to the end of a note. Cannot edit, move or delete."
        else -> "Can read, edit, move and trash notes."
    }
}

val SCRIBE_LEVELS = listOf(
    "read" to "Read only: searches and answers",
    "add" to "Add: can also add to your notes",
    "full" to "Full: can also edit, move and trash",
)

private val SERVICES = listOf(
    "whisper" to "Speech-to-text",
    "vision" to "Text from photos",
    "summary" to "AI summaries",
    "embed" to "Semantic search",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, displayName: String, baseUrl: String, onSignOut: () -> Unit) {
    val nav = LocalNavigator.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val tree by container.tree.state.collectAsState()
    var me by remember { mutableStateOf<Me?>(null) }
    var keys by remember { mutableStateOf<List<ApiKeyInfo>>(emptyList()) }
    var users by remember { mutableStateOf<List<AdminUser>>(emptyList()) }
    var services by remember { mutableStateOf<AdminSettings?>(null) }
    var invites by remember { mutableStateOf<List<PendingInvite>>(emptyList()) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<Any?>(null) }
    var newToken by remember { mutableStateOf<String?>(null) }

    fun <T> call(block: suspend (AppApi, Session) -> T, ok: (T) -> Unit = {}) {
        scope.launch {
            try { ok(container.tree.read(block)) } catch (e: GnotesException) { toast.show(e.message.orEmpty(), null, null) }
        }
    }
    fun load() {
        call({ api, s -> api.me(s) }) { me = it }
        call({ api, s -> api.apiKeys(s) }) { keys = it }
        call({ api, s -> api.invites(s) }) { invites = it }
    }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(me?.isAdmin) {
        if (me?.isAdmin == true) {
            call({ api, s -> api.adminUsers(s) }) { users = it }
            call({ api, s -> api.adminSettings(s) }) { services = it }
        }
    }
    val context = LocalContext.current
    val importPick = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> if (uris.isNotEmpty()) importFiles(context, container, scope, uris, toast) }

    var showUpdates by remember { mutableStateOf(false) }
    val ownKey = (container.session.collectAsState().value as? com.erisdor.gnotes.SessionState.SignedIn)?.session?.keyId
    val updateState by container.updates.state.collectAsState()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = WindowInsets(0), colors = TopAppBarDefaults.topAppBarColors(containerColor = Gnotes.colors.headerbarBg),
                    navigationIcon = { IconButton(onClick = nav.back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    title = { Text("Settings", style = MaterialTheme.typography.titleLarge) },
                )
                HorizontalDivider(color = Gnotes.colors.border)
            }
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)) {
            item(key = "who") {
                Row(Modifier.fillMaxWidth().padding(vertical = GnotesTokens.Space.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xl)) {
                    Avatar(me?.displayName ?: displayName, size = 56)
                    Column(Modifier.weight(1f)) {
                        Text(me?.displayName ?: displayName, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(me?.username?.takeIf { it.isNotBlank() }?.let { "@$it" }, "Admin".takeIf { me?.isAdmin == true }, baseUrl.removePrefix("https://").removePrefix("http://")).joinToString(" · "),
                            color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            item(key = "account") {
                Group("Account") {
                    Line("Name", me?.displayName ?: displayName) { dialog = "name" }
                    Line("Username", me?.username?.let { "@$it" } ?: "…", enabled = false) {}
                    Line("Password", null, trailing = { Hint("Change…") }) { dialog = "password" }
                }
            }
            item(key = "notes") {
                Group("Notes") { Line("Import notes", "Markdown files, a .zip from Obsidian or Bear, or Evernote exports (.enex)") { importPick.launch("*/*") } }
            }
            item(key = "scribe") {
                Group("Scribe") {
                    Line("What Scribe may do", null, trailing = { Hint(SCRIBE_LEVELS.firstOrNull { it.first == me?.scribeAccess }?.second?.substringBefore(":") ?: "…") }) { dialog = "scribe" }
                }
            }
            item(key = "today") {
                Group("Today") {
                    Line("Daily notebook", "Today opens a note for the day in this notebook.", trailing = { Hint(me?.dailyNotebookId?.let { id -> tree.notebooks.firstOrNull { it.id == id }?.name } ?: "Default (Daily)") }) { nav.showDialog(DialogSpec.TodayNotebook) }
                }
            }
            item(key = "reminders") {
                Group("Reminders") {
                    val on = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
                    Line("Notifications on this device", if (on) "On" else "Off. Reminders can't show until you allow them.", trailing = { Hint("Open…") }) {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }
            }
            item(key = "look") {
                Group("Appearance") {
                    val theme by container.ui.theme.collectAsState()
                    Line("Theme", "Both are dark. OLED is pure black.", trailing = { Hint(theme.label) }) {
                        container.ui.setTheme(if (theme == AppTheme.Adwaita) AppTheme.Oled else AppTheme.Adwaita)
                    }
                    val md by container.ui.openInMarkdown.collectAsState()
                    Line("Open notes in Markdown", "Show the raw text instead of the rich editor.", trailing = { Switch(md, null) }) { container.ui.setOpenInMarkdown(!md) }
                }
            }
            item(key = "devices") {
                Group("Devices") {
                    Line("Other devices", "Signs you out everywhere else", trailing = { Hint("Sign out others") }) { dialog = "others" }
                    Line("This device", null, trailing = { Text("Sign out", color = Gnotes.colors.destructive, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }) { dialog = "signout" }
                }
            }
            item(key = "keys") {
                Group("API keys", "Keys let scripts and other apps reach your notes. A key can be limited to one notebook.") {
                    keys.forEach { k ->
                        val sub = KeyScopes.label(k.scope) + (k.notebookName?.let { " · only $it" } ?: "") + (k.lastUsedAt?.let { " · used " + com.erisdor.gnotes.data.NoteGroups.whenLabel(it, java.time.LocalDate.now()) } ?: " · never used")
                        // This device's own key goes when you sign out; revoking it here would cut the app off mid-use.
                        if (k.id == ownKey) Line(k.name.ifBlank { "API key" }, "This device · $sub", enabled = false) {}
                        else Line(k.name.ifBlank { "API key" }, sub, trailing = { Hint("Revoke") }) { picked = k; dialog = "revoke" }
                    }
                    Line("New API key", null, accent = true, icon = "plus") { dialog = "newkey" }
                }
            }
            if (me?.isAdmin == true) {
                item(key = "people") {
                    Group("People") {
                        users.forEach { u -> Line(u.displayName.ifBlank { u.username }, listOfNotNull("@${u.username}", if (u.isAdmin) "Admin" else null, if (u.disabled) "Disabled" else null).joinToString(" · ")) { picked = u; dialog = "user" } }
                        Line("Invite someone new", null, accent = true, icon = "person_add") { dialog = "newuser" }
                    }
                }
                if (invites.isNotEmpty()) item(key = "invites") {
                    Group("Unused invites") {
                        invites.forEach { i -> Line(if (i.resourceType == null) "Join link" else "Share as ${i.role}", null, trailing = { Hint("Cancel") }) { picked = i; dialog = "revokeInvite" } }
                    }
                }
                item(key = "ai") {
                    Group("AI services", "For everyone on this server.") {
                        SERVICES.forEach { (kind, label) ->
                            val st = services?.let { sv -> when (kind) { "summary" -> sv.summary; "vision" -> sv.vision; "whisper" -> sv.whisper; else -> sv.embed } }
                            Line(label, if (st == null) "…" else if (st.enabled) st.model.ifBlank { st.url } else null, trailing = { Hint(if (st?.enabled == true) "On" else "Off") }) { picked = kind to label; dialog = "service" }
                        }
                    }
                }
            } else if (invites.isNotEmpty()) item(key = "invites") {
                Group("Unused invites") {
                    invites.forEach { i -> Line(if (i.resourceType == null) "Join link" else "Share as ${i.role}", null, trailing = { Hint("Cancel") }) { picked = i; dialog = "revokeInvite" } }
                }
            }
            if (updateState !is com.erisdor.gnotes.update.UpdateState.Disabled) item(key = "app") {
                Group("This app") {
                    Line(if (updateState is com.erisdor.gnotes.update.UpdateState.Available) "Update available" else "Check for updates", null) { showUpdates = true; container.updates.checkNow() }
                }
            }
            item(key = "version") {
                Text("Gnotes ${com.erisdor.gnotes.BuildConfig.VERSION_NAME}", Modifier.fillMaxWidth().padding(top = GnotesTokens.Space.xl2), color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
    if (showUpdates) UpdateDialog(container.updates, onDismiss = { showUpdates = false })

    fun close() { dialog = null; picked = null }
    when (dialog) {
        "name" -> NameDialog("Name", me?.displayName.orEmpty(), "Save", { close() }) { n -> close(); call({ api, s -> api.setDisplayName(s, n) }) { me = it; toast.show("Name saved", null, null) } }
        "scribe" -> AlertDialog(
            onDismissRequest = { close() }, title = { Text("What Scribe may do") },
            text = { Column { SCRIBE_LEVELS.forEach { (v, label) ->
                Row(Modifier.fillMaxWidth().clickable { close(); call({ api, s -> api.setScribeAccess(s, v) }) { me = it; toast.show("Saved", null, null) } }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(me?.scribeAccess == v, null); Spacer(Modifier.width(8.dp)); Text(label)
                } } } },
            confirmButton = {}, dismissButton = { TextButton(onClick = { close() }) { Text("Cancel") } },
        )
        "password" -> PasswordDialog(onDismiss = { close() }) { cur, new -> close(); call({ api, s -> api.changePassword(s, cur, new) }) { toast.show("Password changed", null, null) } }
        "others" -> ConfirmDialog("Sign out others?", "Every other phone and browser signed in as you will need to sign in again.", "Sign out others", { close() }) {
            close(); call({ api, s -> api.logoutOthers(s) }) { toast.show("Other devices signed out", null, null) }
        }
        "signout" -> ConfirmDialog("Sign out?", "You will need your server address and password to sign in again.", "Sign out", { close() }) { close(); onSignOut() }
        "newkey" -> NewKeyDialog(tree.notebooks, { close() }) { name, sc, nb ->
            close(); call({ api, s -> api.createApiKey(s, name, sc, nb) }) { newToken = it.token; load() }
        }
        "revoke" -> (picked as? ApiKeyInfo)?.let { k -> ConfirmDialog("Revoke “${k.name}”?", "Anything using this key stops working right away.", "Revoke", { close() }) {
            close(); call({ api, s -> api.revokeApiKey(s, k.id) }) { load() }
        } }
        "revokeInvite" -> (picked as? PendingInvite)?.let { i -> ConfirmDialog("Cancel this invite?", "The link stops working.", "Cancel invite", { close() }) {
            close(); call({ api, s -> api.revokeInvite(s, i.id) }) { load() }
        } }
        "newuser" -> NewUserDialog({ close() }) { u, n, p -> close(); call({ api, s -> api.adminCreateUser(s, u, n, p) }) { toast.show("Added", null, null); load(); call({ api, s -> api.adminUsers(s) }) { users = it } } }
        "user" -> (picked as? AdminUser)?.let { u -> UserDialog(u, { close() },
            onAdmin = { v -> close(); call({ api, s -> api.adminUpdateUser(s, u.id, isAdmin = v) }) { call({ api, s -> api.adminUsers(s) }) { users = it } } },
            onDisabled = { v -> close(); call({ api, s -> api.adminUpdateUser(s, u.id, disabled = v) }) { call({ api, s -> api.adminUsers(s) }) { users = it } } },
            onPassword = { p -> close(); call({ api, s -> api.adminResetPassword(s, u.id, p) }) { toast.show("Password reset", null, null) } },
        ) }
        "service" -> (picked as? Pair<*, *>)?.let { (kind, label) ->
            val st = services?.let { sv -> when (kind) { "summary" -> sv.summary; "vision" -> sv.vision; "whisper" -> sv.whisper; else -> sv.embed } } ?: ServiceSettings()
            ServiceDialog(label as String, st, { close() },
                onTest = { u, m, k, onResult -> call({ api, s -> api.testService(s, kind as String, u, m, k) }) { onResult(if (it.ok) "Works" else (it.message ?: "Didn't work")) } },
                onSave = { u, m, k, en -> close(); call({ api, s -> api.saveService(s, kind as String, u, m, k, en) }) { toast.show("Saved", null, null); call({ api, s -> api.adminSettings(s) }) { services = it } } })
        }
    }
    newToken?.let { t ->
        val clip = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { newToken = null }, title = { Text("Your new API key") },
            text = { Column { Text("Copy it now. It is shown once."); Spacer(Modifier.height(8.dp)); SelectionContainer { Text(t, style = MaterialTheme.typography.bodySmall) } } },
            confirmButton = { TextButton(onClick = { clip.setText(AnnotatedString(t)); toast.show("Key copied", null, null) }) { Text("Copy") } },
            dismissButton = { TextButton(onClick = { newToken = null }) { Text("Done") } },
        )
    }
}

private fun importFiles(ctx: android.content.Context, container: AppContainer, scope: kotlinx.coroutines.CoroutineScope, uris: List<Uri>, toast: Toaster) {
    scope.launch {
        try {
            val files = withContext(Dispatchers.IO) {
                uris.map { u ->
                    var name = "file"
                    ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) name = it.getString(0) ?: name }
                    Triple(name, ctx.contentResolver.getType(u) ?: "application/octet-stream", ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() })
                }
            }
            val r = container.tree.change { api, s -> api.importNotes(s, null, files) }
            toast.show("Imported ${r.notes} notes" + if (r.skipped.isNotEmpty()) ", skipped ${r.skipped.size}" else "", null, null)
        } catch (e: GnotesException) { toast.show(e.message.orEmpty(), null, null) } catch (e: Exception) { toast.show("Couldn't import those files", null, null) }
    }
}

/** A boxed list (6.11): a small heavy title in dim, then rows on a card with hairlines between them. */
@Composable
private fun Group(title: String?, hint: String? = null, rows: @Composable ColumnScope.() -> Unit) {
    val S = GnotesTokens.Space
    Column(Modifier.fillMaxWidth()) {
        if (title != null) Text(title, Modifier.padding(start = S.xs, top = S.xl2, bottom = if (hint == null) S.md else S.xs2), color = Gnotes.colors.dimFg, style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold)
        if (hint != null) Text(hint, Modifier.padding(start = S.xs, end = S.xs, bottom = S.md), color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
        Surface(shape = MaterialTheme.shapes.large, color = Gnotes.colors.cardBg, border = androidx.compose.foundation.BorderStroke(1.dp, Gnotes.colors.border), modifier = Modifier.fillMaxWidth()) {
            // Every row draws a hairline under itself; the last one is cut off so it doesn't double the card's edge.
            Column(Modifier.layout { m, c -> val p = m.measure(c); layout(p.width, (p.height - 1.dp.roundToPx()).coerceAtLeast(0)) { p.place(0, 0) } }, content = rows)
        }
    }
}

/** The quiet word at the end of a row: its value, or what tapping does. */
@Composable
private fun Hint(text: String) = Text(text, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))

@Composable
private fun Line(title: String, sub: String?, accent: Boolean = false, icon: String? = null, enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val color = if (accent) Gnotes.colors.accent else Gnotes.colors.fg
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).heightIn(min = GnotesTokens.Size.row).padding(horizontal = GnotesTokens.Space.xl, vertical = GnotesTokens.Space.md),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.lg),
        ) {
            if (icon != null) GIconView(icon, tint = color, size = 20)
            Column(Modifier.weight(1f)) {
                Text(title, color = color, style = MaterialTheme.typography.bodyLarge, fontWeight = if (accent) androidx.compose.ui.text.font.FontWeight.SemiBold else null)
                if (sub != null) Text(sub, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            trailing?.invoke()
        }
        HorizontalDivider(color = Gnotes.colors.border)
    }
}

@Composable
private fun ConfirmDialog(title: String, body: String, confirm: String, onDismiss: () -> Unit, onOk: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(body) },
    confirmButton = { TextButton(onClick = onOk) { Text(confirm, color = Gnotes.colors.destructive) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onOk: (String, String) -> Unit) {
    var cur by remember { mutableStateOf("") }; var new by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Change password") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(cur, { cur = it }, singleLine = true, label = { Text("Current password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            OutlinedTextField(new, { new = it }, singleLine = true, label = { Text("New password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        } },
        confirmButton = { TextButton(onClick = { onOk(cur, new) }, enabled = cur.isNotEmpty() && new.length >= 8) { Text("Change") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NewKeyDialog(notebooks: List<Notebook>, onDismiss: () -> Unit, onOk: (String, String, String?) -> Unit) {
    var name by remember { mutableStateOf("") }; var scope by remember { mutableStateOf("read") }; var nb by remember { mutableStateOf<String?>(null) }
    var pickNb by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("New API key") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("What it is for") })
            KeyScopes.all.forEach { (v, l) -> Row(Modifier.fillMaxWidth().clickable { scope = v }, verticalAlignment = Alignment.CenterVertically) { RadioButton(scope == v, { scope = v }); Text(l) } }
            Text(KeyScopes.hint(scope), style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg)
            TextButton(onClick = { pickNb = true }) { Text(nb?.let { id -> "Only: " + notebooks.firstOrNull { it.id == id }?.name } ?: "All notes (tap to limit to one notebook)") }
        } },
        confirmButton = { TextButton(onClick = { onOk(name.trim(), scope, nb) }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (pickNb) AlertDialog(
        onDismissRequest = { pickNb = false }, title = { Text("Limit to") },
        text = { LazyColumn(Modifier.heightIn(max = 360.dp)) {
            item { Text("All notes", Modifier.fillMaxWidth().clickable { nb = null; pickNb = false }.padding(vertical = 12.dp)) }
            items(notebooks.sortedBy { it.name.lowercase() }.size) { i -> val n = notebooks.sortedBy { it.name.lowercase() }[i]; Text(n.name, Modifier.fillMaxWidth().clickable { nb = n.id; pickNb = false }.padding(vertical = 12.dp)) }
        } },
        confirmButton = {}, dismissButton = { TextButton(onClick = { pickNb = false }) { Text("Close") } },
    )
}

@Composable
private fun NewUserDialog(onDismiss: () -> Unit, onOk: (String, String, String) -> Unit) {
    var u by remember { mutableStateOf("") }; var n by remember { mutableStateOf("") }; var p by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Add person") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(u, { u = it }, singleLine = true, label = { Text("Username") })
            OutlinedTextField(n, { n = it }, singleLine = true, label = { Text("Name") })
            OutlinedTextField(p, { p = it }, singleLine = true, label = { Text("Password (8 or more)") }, visualTransformation = PasswordVisualTransformation())
        } },
        confirmButton = { TextButton(onClick = { onOk(u.trim(), n.trim(), p) }, enabled = u.isNotBlank() && p.length >= 8) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun UserDialog(u: AdminUser, onDismiss: () -> Unit, onAdmin: (Boolean) -> Unit, onDisabled: (Boolean) -> Unit, onPassword: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(u.displayName.ifBlank { u.username }) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onAdmin(!u.isAdmin) }) { Text(if (u.isAdmin) "Remove admin" else "Make admin") }
            TextButton(onClick = { onDisabled(!u.disabled) }) { Text(if (u.disabled) "Enable account" else "Disable account") }
            OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text("New password") }, visualTransformation = PasswordVisualTransformation())
            TextButton(onClick = { onPassword(pw) }, enabled = pw.length >= 8) { Text("Reset password") }
        } },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ServiceDialog(label: String, st: ServiceSettings, onDismiss: () -> Unit, onTest: (String, String, String?, (String) -> Unit) -> Unit, onSave: (String, String, String?, Boolean) -> Unit) {
    var url by remember { mutableStateOf(st.url) }; var model by remember { mutableStateOf(st.model) }; var key by remember { mutableStateOf("") }
    var on by remember { mutableStateOf(st.enabled) }; var result by remember { mutableStateOf<String?>(null) }
    val keyOrNull = key.ifBlank { null }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(label) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (st.fromEnv) Text("Set by the server's environment; saving here overrides it.", style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg)
            OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Address") })
            OutlinedTextField(model, { model = it }, singleLine = true, label = { Text("Model") })
            OutlinedTextField(key, { key = it }, singleLine = true, label = { Text(if (st.hasKey) "Key (leave empty to keep)" else "Key (optional)") }, visualTransformation = PasswordVisualTransformation())
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(on, { on = it }); Spacer(Modifier.width(8.dp)); Text("On") }
            // Always there, so the dialog keeps its size when Test answers.
            Text(result ?: " ", style = MaterialTheme.typography.bodySmall, minLines = 2, maxLines = 2)
        } },
        confirmButton = { TextButton(onClick = { onSave(url.trim(), model.trim(), keyOrNull, on) }, enabled = url.isNotBlank()) { Text("Save") } },
        dismissButton = { Row { TextButton(onClick = { result = "Testing…"; onTest(url.trim(), model.trim(), keyOrNull) { result = it } }, enabled = url.isNotBlank()) { Text("Test") }; TextButton(onClick = onDismiss) { Text("Cancel") } } },
    )
}
