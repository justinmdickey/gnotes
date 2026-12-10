package com.erisdor.gnotes.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.SessionState
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.ShareLogic
import com.erisdor.gnotes.model.ShareInfo
import com.erisdor.gnotes.model.UserSummary
import kotlinx.coroutines.launch

/** Who a note or notebook is shared with, with roles, adding people and an invite link. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(container: AppContainer, spec: DialogSpec.Share, onDismiss: () -> Unit) {
    val toast = LocalToast.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = (container.session.collectAsState().value as? SessionState.SignedIn)?.session
    var shares by remember { mutableStateOf<List<ShareInfo>?>(null) }
    var users by remember { mutableStateOf<List<UserSummary>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("editor") }
    fun fail(e: GnotesException) = toast.show(e.message ?: "That didn't work.", null, null)
    suspend fun reload() { try { shares = container.tree.read { api, s -> api.shares(s, spec.kind, spec.id) } } catch (e: GnotesException) { fail(e); if (shares == null) shares = emptyList() } }
    LaunchedEffect(Unit) {
        reload()
        users = try { container.tree.read { api, s -> api.users(s) } } catch (e: GnotesException) { emptyList() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 24.dp).heightIn(max = 560.dp)) {
            Text("Share “${spec.name.ifBlank { "Untitled" }}”", style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f, fill = false)) {
                val list = shares
                if (list == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if (list.isEmpty()) item { Text("Only you can see this.", color = Gnotes.colors.dimFg, modifier = Modifier.padding(vertical = 8.dp)) }
                items(list.orEmpty(), key = { it.id }) { sh ->
                    var menu by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(sh.displayName.ifBlank { sh.username }, style = MaterialTheme.typography.bodyLarge)
                            if (sh.displayName.isNotBlank()) Text(sh.username, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
                        }
                        Box {
                            TextButton(onClick = { menu = true }) { Text(ShareLogic.roleLabel(sh.role)) }
                            DropdownMenu(menu, { menu = false }) {
                                ShareLogic.ROLES.forEach { (r, l) ->
                                    DropdownMenuItem(text = { Text(l) }, onClick = { menu = false; scope.launch { try { container.tree.read { api, s -> api.setShareRole(s, sh.id, r) }; reload() } catch (e: GnotesException) { fail(e) } } })
                                }
                                DropdownMenuItem(text = { Text("Stop sharing", color = Gnotes.colors.destructive) }, onClick = { menu = false; scope.launch { try { container.tree.change { api, s -> api.unshare(s, sh.id) }; reload() } catch (e: GnotesException) { fail(e) } } })
                            }
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Add a person") })
                    Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShareLogic.ROLES.forEach { (r, l) -> FilterChip(role == r, { role = r }, label = { Text(l) }) }
                    }
                }
                items(ShareLogic.candidates(users, shares.orEmpty(), session?.username.orEmpty(), query).take(6), key = { "u" + it.id }) { u ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                        scope.launch { try { container.tree.change { api, s -> api.share(s, spec.kind, spec.id, u.username, role) }; query = ""; reload() } catch (e: GnotesException) { fail(e) } }
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        GIconView("person_add", tint = Gnotes.colors.accent)
                        Text(u.displayName.ifBlank { u.username }, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                item {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = {
                        scope.launch {
                            try {
                                val inv = container.tree.read { api, s -> api.invite(s, spec.kind, spec.id, role) }
                                val url = ShareLogic.inviteUrl(session?.baseUrl.orEmpty(), inv)
                                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Send invite link"))
                            } catch (e: GnotesException) { fail(e) }
                        }
                    }, Modifier.fillMaxWidth()) { GIconView("link", size = 18); Spacer(Modifier.width(8.dp)); Text("Invite someone new with a link") }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
