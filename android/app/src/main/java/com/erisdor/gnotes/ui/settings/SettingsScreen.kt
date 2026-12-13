package com.erisdor.gnotes.ui.settings

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle.Event
import androidx.lifecycle.LifecycleEventObserver
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.BuildConfig
import com.erisdor.gnotes.data.AppApi
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.NoteGroups
import com.erisdor.gnotes.model.*
import com.erisdor.gnotes.ui.*
import com.erisdor.gnotes.update.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

/** What Scribe may do; the sentence lives in the picker, the row shows the short name. */
val SCRIBE_LEVELS = listOf("read" to "Read only", "add" to "Add", "full" to "Full")
const val SCRIBE_NOTE = "Read only searches and answers. Add can also add to your notes. Full can also edit, move and trash."

private val SERVICES = listOf("whisper" to "Speech-to-text", "vision" to "Text from photos", "summary" to "AI summaries", "embed" to "Semantic search")

/** The pages of Settings. Back goes to the root first; the root's back leaves Settings. */
private sealed interface Page {
    data object Root : Page
    data object Server : Page
    data object Keys : Page
    data class Key(val key: ApiKeyInfo) : Page
    data object People : Page
    data class Person(val id: String) : Page
    data object Invites : Page
    data object Ai : Page
    data class Service(val kind: String, val label: String) : Page
    data object Licences : Page
}

private fun host(url: String) = url.removePrefix("https://").removePrefix("http://").trimEnd('/')

@Composable
fun SettingsScreen(container: AppContainer, displayName: String, baseUrl: String, onSignOut: () -> Unit) {
    val nav = LocalNavigator.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tree by container.tree.state.collectAsState()
    var page by remember { mutableStateOf<Page>(Page.Root) }
    var me by remember { mutableStateOf<Me?>(null) }
    var status by remember { mutableStateOf(ServerStatus.Checking) }
    var keys by remember { mutableStateOf<List<ApiKeyInfo>>(emptyList()) }
    var users by remember { mutableStateOf<List<AdminUser>>(emptyList()) }
    var services by remember { mutableStateOf<AdminSettings?>(null) }
    var invites by remember { mutableStateOf<List<PendingInvite>>(emptyList()) }
    var newToken by remember { mutableStateOf<String?>(null) }

    // Page-level loads are background work: a failure is kept per page and shown only inside that page, never as a toast.
    val loadErrors = remember { mutableStateMapOf<String, String>() }
    fun <T> call(block: suspend (AppApi, Session) -> T, ok: (T) -> Unit = {}) {
        scope.launch {
            try { ok(container.tree.read(block)) } catch (e: GnotesException) { toast.show(e.message.orEmpty(), null, null) }
        }
    }
    fun <T> load(name: String, block: suspend (AppApi, Session) -> T, ok: (T) -> Unit) {
        scope.launch {
            try { ok(container.tree.read(block)); loadErrors.remove(name) } catch (e: GnotesException) { loadErrors[name] = ServerErrors.describe(e) }
        }
    }
    fun loadKeys() = load("keys", { api, s -> api.apiKeys(s) }) { keys = it }
    fun loadInvites() = load("invites", { api, s -> api.invites(s) }) { invites = it }
    fun loadUsers() = load("people", { api, s -> api.adminUsers(s) }) { users = it }
    fun loadServices() = load("ai", { api, s -> api.adminSettings(s) }) { services = it }
    fun check() {
        status = ServerStatus.Checking
        scope.launch {
            val m = try { withTimeoutOrNull(5000) { container.tree.read { api, s -> api.me(s) } } } catch (e: GnotesException) { null }
            if (m != null) { me = m; status = ServerStatus.Connected } else status = ServerStatus.CantConnect
        }
    }
    LaunchedEffect(Unit) { check(); loadKeys(); loadInvites() }
    LaunchedEffect(me?.isAdmin) { if (me?.isAdmin == true) { loadUsers(); loadServices() } }

    val importPick = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> if (uris.isNotEmpty()) importFiles(context, container, scope, uris, toast) }
    val ownKey = (container.session.collectAsState().value as? com.erisdor.gnotes.SessionState.SignedIn)?.session?.keyId
    val admin = me?.isAdmin == true

    BackHandler(enabled = page != Page.Root) {
        page = when (val p = page) { is Page.Key -> Page.Keys; is Page.Person -> Page.People; is Page.Service -> Page.Ai; else -> Page.Root }
    }
    val back: () -> Unit = { page = when (val p = page) { is Page.Key -> Page.Keys; is Page.Person -> Page.People; is Page.Service -> Page.Ai; else -> Page.Root } }

    Column(Modifier.fillMaxSize()) {
        when (val p = page) {
            Page.Root -> RootPage(container, me, displayName, baseUrl, status, keys.size, users.size, invites.size, admin, tree.notebooks, onBack = nav.back,
                open = { page = it }, onImport = { importPick.launch("*/*") },
                setScribe = { v -> call({ api, s -> api.setScribeAccess(s, v) }) { me = it; toast.show("Saved", null, null) } })
            Page.Server -> ServerPage(container, me, displayName, baseUrl, status, back, onChecked = { check() }, call = { b, ok -> call(b, ok) }, onSignOut = onSignOut, onMe = { me = it })
            Page.Keys -> {
                SettingsHeader("API keys", back)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    var newKey by remember { mutableStateOf(false) }
                    loadErrors["keys"]?.let { SettingsSection("") { InfoRow("Couldn't load keys", it) } }
                    SettingsSection("Keys") {
                        keys.forEach { k ->
                            val sub = KeyScopes.label(k.scope) + (k.notebookName?.let { " · $it" } ?: "") + (k.lastUsedAt?.let { " · " + NoteGroups.whenLabel(it, java.time.LocalDate.now()) } ?: " · never used")
                            // This device's own key goes when you sign out; revoking it here would cut the app off mid-use.
                            if (k.id == ownKey) InfoRow(k.name.ifBlank { "API key" }, "This device")
                            else OpenRow(k.name.ifBlank { "API key" }, second = sub) { page = Page.Key(k) }
                        }
                        ActionRow("New API key") { newKey = true }
                    }
                    if (newKey) NewKeyDialog(tree.notebooks, { newKey = false }) { name, sc, nb ->
                        newKey = false; call({ api, s -> api.createApiKey(s, name, sc, nb) }) { newToken = it.token; loadKeys() }
                    }
                }
            }
            is Page.Key -> {
                val k = p.key
                var revoke by remember { mutableStateOf(false) }
                SettingsHeader(k.name.ifBlank { "API key" }, back)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    SettingsSection("Key") {
                        InfoRow("Access", KeyScopes.label(k.scope))
                        InfoRow("Notebook", k.notebookName ?: "All notes")
                        InfoRow("Last used", k.lastUsedAt?.let { NoteGroups.whenLabel(it, java.time.LocalDate.now()) } ?: "Never")
                    }
                    SettingsSection("") { ActionRow("Revoke", destructive = true) { revoke = true } }
                }
                if (revoke) ConfirmDialog("Revoke “${k.name}”?", "Anything using this key stops working right away.", "Revoke", {
                    call({ api, s -> api.revokeApiKey(s, k.id) }) { loadKeys(); page = Page.Keys }
                }, { revoke = false })
            }
            Page.People -> {
                var add by remember { mutableStateOf(false) }
                SettingsHeader("People", back)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    loadErrors["people"]?.let { SettingsSection("") { InfoRow("Couldn't load people", it) } }
                    SettingsSection("People") {
                        users.forEach { u -> OpenRow(u.displayName.ifBlank { u.username }, second = listOfNotNull("@${u.username}", if (u.isAdmin) "Admin" else null, if (u.disabled) "Disabled" else null).joinToString(" · ")) { page = Page.Person(u.id) } }
                        ActionRow("Invite someone new") { add = true }
                    }
                    if (invites.isNotEmpty()) InvitesSection(container, invites) { loadInvites() }
                    if (add) NewUserDialog({ add = false }) { u, n, pw -> add = false; call({ api, s -> api.adminCreateUser(s, u, n, pw) }) { toast.show("Added", null, null); loadUsers() } }
                }
            }
            is Page.Person -> {
                val u = users.firstOrNull { it.id == p.id }
                if (u == null) { page = Page.People } else {
                    var reset by remember { mutableStateOf(false) }
                    SettingsHeader(u.displayName.ifBlank { u.username }, back)
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                        SettingsSection("Account") {
                            InfoRow("Username", "@${u.username}")
                            ToggleRow("Admin", u.isAdmin) { v -> call({ api, s -> api.adminUpdateUser(s, u.id, isAdmin = v) }) { loadUsers() } }
                            ToggleRow("Disabled", u.disabled) { v -> call({ api, s -> api.adminUpdateUser(s, u.id, disabled = v) }) { loadUsers() } }
                            ActionRow("Reset password") { reset = true }
                        }
                    }
                    if (reset) EditDialog("Reset password", "", "New password", secret = true, note = "8 or more characters.", onSave = { pw ->
                        if (pw.length >= 8) call({ api, s -> api.adminResetPassword(s, u.id, pw) }) { toast.show("Password reset", null, null) } else toast.show("Use 8 or more characters", null, null)
                    }, onDismiss = { reset = false })
                }
            }
            Page.Invites -> {
                SettingsHeader("Invites", back)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { InvitesSection(container, invites) { loadInvites() } }
            }
            Page.Ai -> {
                SettingsHeader("AI services", back)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    loadErrors["ai"]?.let { SettingsSection("") { InfoRow("Couldn't load services", it) } }
                    SettingsSection("Services") {
                        SERVICES.forEach { (kind, label) ->
                            val st = services?.service(kind)
                            ServerRow(label, if (st == null) "…" else if (st.enabled) host(st.model.ifBlank { st.url }) else "Not set", if (st?.enabled == true) ServerStatus.Connected else ServerStatus.NotSet) { page = Page.Service(kind, label) }
                        }
                    }
                }
            }
            is Page.Service -> ServicePage(p.label, services?.service(p.kind) ?: ServiceSettings(), back,
                test = { u, m, k -> container.tree.read { a, s -> a.testService(s, p.kind, u, m, k) } },
                save = { u, m, k, en -> container.tree.read { a, s -> a.saveService(s, p.kind, u, m, k, en) }; services = container.tree.read { a, s -> a.adminSettings(s) } })
            Page.Licences -> LicencesScreen(back)
        }
    }
    newToken?.let { t ->
        val clip = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { newToken = null }, containerColor = Gnotes.colors.dialogBg, title = { Text("Your new API key") },
            text = { Column { Text("Copy it now. It is shown once.", color = Gnotes.colors.dimFg); Spacer(Modifier.height(8.dp)); SelectionContainer { Text(t, style = MaterialTheme.typography.bodySmall) } } },
            confirmButton = { GTextButton(onClick = { clip.setText(AnnotatedString(t)); toast.show("Key copied", null, null) }) { Text("Copy") } },
            dismissButton = { GTextButton(onClick = { newToken = null }, tone = Tone.Quiet) { Text("Done") } },
        )
    }
}

private fun AdminSettings.service(kind: String) = when (kind) { "summary" -> summary; "vision" -> vision; "whisper" -> whisper; else -> embed }

@Composable
private fun RootPage(
    container: AppContainer, me: Me?, displayName: String, baseUrl: String, status: ServerStatus, keyCount: Int, userCount: Int, inviteCount: Int, admin: Boolean,
    notebooks: List<Notebook>, onBack: () -> Unit, open: (Page) -> Unit, onImport: () -> Unit, setScribe: (String) -> Unit,
) {
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val updates = container.updates
    val updateState by updates.state.collectAsState()
    val theme by container.ui.theme.collectAsState()
    val accent by container.ui.accent.collectAsState()
    val haptics by container.ui.haptics.collectAsState()
    var picker by remember { mutableStateOf<String?>(null) }
    var tokenDialog by remember { mutableStateOf(false) }
    var tokenSet by remember { mutableStateOf(false) }
    LaunchedEffect(updateState) { tokenSet = updates.hasToken() }
    // The reminders row mirrors Android's switch: coming back from the system page re-reads it.
    var notifOn by remember { mutableStateOf(androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Event.ON_RESUME) notifOn = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    val scribe = SCRIBE_LEVELS.firstOrNull { it.first == me?.scribeAccess }?.second ?: "…"
    SettingsHeader("Settings", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        SettingsSection("Server") {
            ServerRow("Gnotes", listOfNotNull(host(baseUrl), me?.username?.takeIf { it.isNotBlank() }?.let { "@$it" }).joinToString(" · "), status) { open(Page.Server) }
        }
        SettingsSection("Notes") {
            ChoiceRow("Daily notebook", me?.dailyNotebookId?.let { id -> notebooks.firstOrNull { it.id == id }?.name } ?: "Daily") { nav.showDialog(DialogSpec.TodayNotebook) }
            ChoiceRow("Scribe access", scribe) { picker = "scribe" }
            ActionRow("Import notes", onClick = onImport)
        }
        SettingsSection("Notifications") {
            ToggleRow("Reminders", notifOn, second = if (notifOn) null else "Blocked by Android") {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
        }
        SettingsSection("Appearance") {
            ChoiceRow("Theme", theme.label) { picker = "theme" }
            AccentRow(accent) { container.ui.setAccent(it) }
            ToggleRow("Haptics", haptics) { container.ui.setHaptics(it) }
        }
        if (keyCount > 0 || admin || inviteCount > 0) SettingsSection("Sharing") {
            OpenRow("API keys", keyCount.toString()) { open(Page.Keys) }
            if (admin) {
                OpenRow("People", userCount.toString()) { open(Page.People) }
                OpenRow("AI services") { open(Page.Ai) }
            } else if (inviteCount > 0) OpenRow("Invites", inviteCount.toString()) { open(Page.Invites) }
        }
        SettingsSection("About") {
            InfoRow("Version", BuildConfig.VERSION_NAME)
            if (updateState !is UpdateState.Disabled) {
                ActionRow(updateTitle(updateState), updateSummary(updateState), secondIsError = updateIsError(updateState), enabled = updateEnabled(updateState)) {
                    if (updateState is UpdateState.Idle || updateState is UpdateState.UpToDate || updateState is UpdateState.Failed && (updateState as UpdateState.Failed).info == null) updates.checkNow() else updates.onTap()
                }
                if (showUpdateToken(updateState, tokenSet)) TextRow("Update token", if (tokenSet) "Set" else "Not set") { tokenDialog = true }
            }
            OpenRow("Source") { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(com.erisdor.gnotes.update.ForgejoUpdateSource.DEFAULT_BASE + "/" + com.erisdor.gnotes.update.ForgejoUpdateSource.DEFAULT_REPO))) }
            OpenRow("Licences") { open(Page.Licences) }
        }
    }
    when (picker) {
        "theme" -> PickerDialog("Theme", ThemeMode.entries, theme, { it.label }, { container.ui.setTheme(it) }, { picker = null })
        "scribe" -> PickerDialog("Scribe access", SCRIBE_LEVELS, SCRIBE_LEVELS.firstOrNull { it.first == me?.scribeAccess } ?: SCRIBE_LEVELS[1], { it.second }, { (v, _) ->
            setScribe(v)
        }, { picker = null }, note = SCRIBE_NOTE)
    }
    if (tokenDialog) EditDialog("Update token", "", "Token", secret = true, placeholder = if (tokenSet) "Saved" else null,
        remove = if (tokenSet) ({ updates.setToken(null) }) else null, onSave = { updates.setToken(it) }, onDismiss = { tokenDialog = false })
}

@Composable
private fun InvitesSection(container: AppContainer, invites: List<PendingInvite>, reload: () -> Unit) {
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    var picked by remember { mutableStateOf<PendingInvite?>(null) }
    SettingsSection("Invites") {
        invites.forEach { i -> TextRow(if (i.resourceType == null) "Join link" else "Share as ${i.role}", "Remove") { picked = i } }
    }
    picked?.let { i ->
        ConfirmDialog("Remove this invite?", "The link stops working.", "Remove", {
            scope.launch { try { container.tree.read { a, s -> a.revokeInvite(s, i.id) }; reload() } catch (e: GnotesException) { toast.show(e.message.orEmpty(), null, null) } }
        }, { picked = null })
    }
}

private class ServiceFailed(message: String) : Exception(message)

@Composable
private fun ServicePage(
    label: String, st: ServiceSettings, onBack: () -> Unit,
    test: suspend (String, String, String?) -> OkReply, save: suspend (String, String, String?, Boolean) -> Unit,
) {
    var url by remember(st) { mutableStateOf(st.url) }
    var model by remember(st) { mutableStateOf(st.model) }
    var key by remember { mutableStateOf("") }
    var on by remember(st) { mutableStateOf(st.enabled) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var shown by remember(st) { mutableStateOf(if (st.enabled) ServerStatus.Connected else ServerStatus.NotSet) }
    val scope = rememberCoroutineScope()
    val keyOrNull = key.ifBlank { null }
    ServerScreen(
        title = label, status = shown, connecting = busy, error = error, onBack = onBack, connectEnabled = url.isNotBlank(),
        fields = listOf(
            ServerField("Address", url, { url = it }, placeholder = "https://ai.example.com/v1", keyboard = androidx.compose.ui.text.input.KeyboardType.Uri),
            ServerField("Model", model, { model = it }),
            ServerField("API key", key, { key = it }, placeholder = if (st.hasKey) "Saved" else "Optional", secret = true),
        ),
        onConnect = {
            busy = true; error = null
            scope.launch {
                error = connectThenSave(
                    check = { if (!on) Result.success(Unit) else runCatching { val r = test(url.trim(), model.trim(), keyOrNull); if (!r.ok) throw ServiceFailed(r.message ?: "That didn't work.") } },
                    save = { save(url.trim(), model.trim(), keyOrNull, on); key = "" },
                    describe = { if (it is ServiceFailed) it.message.orEmpty() else ServerErrors.describe(it, ServerErrors.Refused.Key) },
                )
                if (error == null) shown = if (on) ServerStatus.Connected else ServerStatus.NotSet
                busy = false
            }
        },
        footer = { ToggleRow("On", on, second = if (st.fromEnv) "Set by the server" else null) { on = it } },
    )
}

@Composable
private fun ServerPage(
    container: AppContainer, me: Me?, displayName: String, baseUrl: String, status: ServerStatus, onBack: () -> Unit, onChecked: () -> Unit,
    call: (suspend (AppApi, Session) -> Any?, (Any?) -> Unit) -> Unit, onSignOut: () -> Unit, onMe: (Me) -> Unit,
) {
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(baseUrl) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }
    ServerScreen(
        title = "Gnotes", status = status, connecting = busy, error = error, onBack = onBack, connectEnabled = address.isNotBlank(),
        fields = listOf(
            ServerField("Address", address, { address = it }, placeholder = "https://notes.example.com", keyboard = androidx.compose.ui.text.input.KeyboardType.Uri),
            ServerField("Username", me?.username?.let { "@$it" } ?: "…", readOnly = true),
        ),
        onConnect = {
            val norm = com.erisdor.gnotes.data.ServerUrl.normalize(address)
            if (norm == null) { error = "Check the address."; return@ServerScreen }
            busy = true; error = null
            scope.launch {
                error = container.changeAddress(norm)
                if (error == null) { address = norm; onChecked() }
                busy = false
            }
        },
        footer = {
            TextRow("Name", me?.displayName ?: displayName) { dialog = "name" }
            TextRow("Password", "Change") { dialog = "password" }
            ActionRow("Sign out other devices", destructive = true) { dialog = "others" }
            ActionRow("Sign out", destructive = true) { dialog = "signout" }
        },
    )
    when (dialog) {
        "name" -> EditDialog("Name", me?.displayName.orEmpty(), "Name", onSave = { n -> call({ api, s -> api.setDisplayName(s, n.trim()) }) { (it as? Me)?.let(onMe); toast.show("Saved", null, null) } }, onDismiss = { dialog = null })
        "password" -> PasswordDialog(onDismiss = { dialog = null }) { cur, new -> dialog = null; call({ api, s -> api.changePassword(s, cur, new) }) { toast.show("Password changed", null, null) } }
        "others" -> ConfirmDialog("Sign out other devices?", "Every other phone and browser signed in as you will need to sign in again.", "Sign out", {
            call({ api, s -> api.logoutOthers(s) }) { toast.show("Other devices signed out", null, null) }
        }, { dialog = null })
        "signout" -> ConfirmDialog("Sign out?", "You will need your server address and password to sign in again.", "Sign out", onSignOut, { dialog = null })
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
