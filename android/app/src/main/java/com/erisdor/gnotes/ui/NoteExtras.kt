package com.erisdor.gnotes.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.model.Backlink
import com.erisdor.gnotes.model.NoteVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private fun whenText(epochSeconds: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(Locale.getDefault())
        .format(Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()))

/** Notes that link to this one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BacklinksSheet(container: AppContainer, noteId: String, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    var links by remember { mutableStateOf<List<Backlink>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(noteId) {
        try { links = container.tree.read { api, s -> api.backlinks(s, noteId) } } catch (e: GnotesException) { failed = e.message; links = emptyList() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Linked from", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val l = links
            when {
                l == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed != null -> Text(failed!!, color = MaterialTheme.colorScheme.error)
                l.isEmpty() -> Text("No other note links here yet. Type [[ and a title in another note to link to this one.", color = Gnotes.colors.dimFg)
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(l, key = { it.id }) { b ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { onDismiss(); onOpen(b.id) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GIconView("note", tint = Gnotes.colors.dimFg)
                            Text(b.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** Saved versions of a note: look at one, restore it. Restoring is itself saved, so it can be undone from here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistorySheet(container: AppContainer, noteId: String, canRestore: Boolean, onRestored: () -> Unit, onDismiss: () -> Unit) {
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var versions by remember { mutableStateOf<List<NoteVersion>?>(null) }
    var open by remember { mutableStateOf<Pair<NoteVersion, String>?>(null) }
    fun fail(e: GnotesException) = toast.show(e.message ?: "That didn't work.", null, null)
    LaunchedEffect(noteId) {
        try { versions = container.tree.read { api, s -> api.history(s, noteId) } } catch (e: GnotesException) { fail(e); versions = emptyList() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).heightIn(max = 600.dp)) {
            val o = open
            if (o == null) {
                Text("History", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                val v = versions
                when {
                    v == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    v.isEmpty() -> Text("No earlier versions yet.", color = Gnotes.colors.dimFg)
                    else -> LazyColumn {
                        items(v, key = { it.id }) { ver ->
                            Column(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable {
                                scope.launch { try { open = ver to container.tree.read { api, s -> api.historyVersion(s, noteId, ver.id) } } catch (e: GnotesException) { fail(e) } }
                            }.padding(vertical = 8.dp)) {
                                Text(whenText(ver.createdAt), style = MaterialTheme.typography.bodyLarge)
                                ver.displayName?.takeIf { it.isNotBlank() }?.let { Text(it, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            } else {
                Text(whenText(o.first.createdAt), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.weight(1f, fill = false)) {
                    Text(o.second.ifBlank { "(empty)" }, Modifier.verticalScroll(rememberScrollState()).padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { open = null }) { Text("Back") }
                    if (canRestore) Button(onClick = {
                        scope.launch {
                            try { container.tree.change { api, s -> api.restoreVersion(s, noteId, o.first.id) }; onRestored(); toast.show("Restored that version", null, null); onDismiss() } catch (e: GnotesException) { fail(e) }
                        }
                    }) { Text("Restore this version") }
                }
            }
        }
    }
}

/** Asks where to save, then writes a notebook's zip there. Shows nothing itself. */
@Composable
fun ExportRunner(container: AppContainer, id: String, name: String, onDone: () -> Unit) {
    val toast = LocalToast.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) { onDone(); return@rememberLauncherForActivityResult }
        container.appScope.launch {
            try {
                val data = container.tree.read { api, s -> api.exportNotebook(s, id) }
                withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)?.use { it.write(data) } }
                toast.show("Exported “$name”", null, null)
            } catch (e: GnotesException) { toast.show(e.message ?: "Couldn't export that.", null, null) }
            catch (e: java.io.IOException) { toast.show("Couldn't write the file.", null, null) }
        }
        onDone()
    }
    LaunchedEffect(id) { pick.launch(name.ifBlank { "notebook" }.replace(Regex("[^A-Za-z0-9 _-]"), "_") + ".zip") }
}
