package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.MoveTargets
import com.erisdor.gnotes.model.Notebook
import kotlinx.coroutines.launch

/** Choices for the Today notebook: the default first, then every notebook you own. */
object TodayChoices {
    data class Choice(val id: String?, val label: String, val depth: Int)
    fun list(notebooks: List<Notebook>): List<Choice> {
        val owned = notebooks.filter { it.role == "owner" }.map { it.id }.toSet()
        val mine = MoveTargets.list(notebooks.filter { it.id in owned }, null).filter { it.id != null }
        return listOf(Choice(null, "Default (a notebook named Daily)", 0)) + mine.map { Choice(it.id, it.label, it.depth) }
    }
}

/** Where Today's note is made. Saves at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayNotebookSheet(container: AppContainer, notebooks: List<Notebook>, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    var current by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching { container.tree.read { api, s -> api.me(s) } }.onSuccess { current = it.dailyNotebookId }
        loaded = true
    }
    val choices = remember(notebooks) { TodayChoices.list(notebooks) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text("Today notebook", Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium)
        Text("Today opens a note for the day in this notebook.", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg)
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 480.dp)) {
            items(choices, key = { it.id ?: "default" }) { c ->
                val here = loaded && c.id == current
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = loaded) {
                        scope.launch {
                            try { container.tree.read { api, s -> api.setDailyNotebook(s, c.id) }; toast.show("Saved", null, null) }
                            catch (e: GnotesException) { toast.show(e.message.orEmpty(), null, null) }
                        }
                        onDismiss()
                    }.padding(start = (24 + c.depth * 20).dp, end = 24.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(c.label, Modifier.weight(1f), maxLines = 1)
                    if (here) Text("Picked", color = Gnotes.colors.accent, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
