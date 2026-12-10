package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.MoveTargets
import com.erisdor.gnotes.model.Notebook

/** A dialog or sheet any screen can ask the root to show. */
sealed interface DialogSpec {
    data class NewNotebook(val parent: String?) : DialogSpec
    data class RenameNotebook(val id: String, val name: String) : DialogSpec
    /** [kind] is `note` or `notebook`. */
    data class Move(val kind: String, val id: String, val name: String) : DialogSpec
    data class Export(val id: String, val name: String) : DialogSpec
    data class Share(val kind: String, val id: String, val name: String) : DialogSpec
    data object TodayNotebook : DialogSpec
}

data class SheetAction(val icon: ImageVector, val label: String, val destructive: Boolean = false, val onClick: () -> Unit)

/** A bottom sheet of actions: a row's long-press menu, a note's actions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionsSheet(title: String, actions: List<SheetAction>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(title, Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        actions.forEach { a ->
            val color = if (a.destructive) Gnotes.colors.destructive else MaterialTheme.colorScheme.onSurface
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { onDismiss(); a.onClick() }.padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(a.icon, null, tint = color, modifier = Modifier.size(24.dp))
                Text(a.label, color = color, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun NameDialog(title: String, initial: String = "", confirm: String = "Create", onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onOk(name.trim()) }, enabled = name.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Pick the notebook to move a note or a notebook into; the top level is the first row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveSheet(spec: DialogSpec.Move, notebooks: List<Notebook>, currentParent: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val targets = remember(notebooks, spec) { MoveTargets.list(notebooks, if (spec.kind == "notebook") spec.id else null) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text("Move “${spec.name.ifBlank { "Untitled" }}” to", Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        LazyColumn(Modifier.heightIn(max = 480.dp)) {
            items(targets, key = { it.id ?: "top" }) { t ->
                val here = t.id == currentParent
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !here) { onDismiss(); onPick(t.id) }
                        .padding(start = (24 + t.depth * 20).dp, end = 24.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(FolderIcon, null, tint = if (here) Gnotes.colors.dimFg else Gnotes.colors.accent, modifier = Modifier.size(22.dp))
                    Text(t.label, Modifier.weight(1f), color = if (here) Gnotes.colors.dimFg else MaterialTheme.colorScheme.onSurface, maxLines = 1)
                    if (here) Text("Here", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
