package com.erisdor.gnotes.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.ui.GTextButton
import com.erisdor.gnotes.ui.Gnotes
import com.erisdor.gnotes.ui.Tone

@Composable
private fun title(t: String) = Text(t, fontSize = 18.sp, fontWeight = FontWeight.Bold)

/** Current and new password, Save / Cancel. */
@Composable
fun PasswordDialog(onDismiss: () -> Unit, onOk: (String, String) -> Unit) {
    val c = Gnotes.colors
    var cur by remember { mutableStateOf("") }; var new by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.dialogBg, shape = RoundedCornerShape(12.dp), title = { title("Password") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsField(cur, { cur = it }, "Current password", secret = true)
            SettingsField(new, { new = it }, "New password", placeholder = "8 or more", secret = true)
        } },
        confirmButton = { GTextButton(onClick = { onOk(cur, new) }, enabled = cur.isNotEmpty() && new.length >= 8) { Text("Save") } },
        dismissButton = { GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") } },
    )
}

/** A name, a scope and an optional notebook limit. */
@Composable
fun NewKeyDialog(notebooks: List<Notebook>, onDismiss: () -> Unit, onOk: (String, String, String?) -> Unit) {
    val c = Gnotes.colors
    var name by remember { mutableStateOf("") }; var scope by remember { mutableStateOf("read") }; var nb by remember { mutableStateOf<String?>(null) }
    var pickNb by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.dialogBg, shape = RoundedCornerShape(12.dp), title = { title("New API key") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsField(name, { name = it }, "Name", placeholder = "What it is for")
            KeyScopes.all.forEach { (v, l) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { scope = v }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(scope == v, null, colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.dimFg)); Text(l, Modifier.padding(start = 12.dp))
                }
            }
            Text(KeyScopes.hint(scope), color = c.dimFg, fontSize = 14.sp)
            GTextButton(onClick = { pickNb = true }) { Text(nb?.let { id -> "Only " + notebooks.firstOrNull { it.id == id }?.name } ?: "Limit to a notebook") }
        } },
        confirmButton = { GTextButton(onClick = { onOk(name.trim(), scope, nb) }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") } },
    )
    if (pickNb) {
        val sorted = remember(notebooks) { notebooks.sortedBy { it.name.lowercase() } }
        AlertDialog(
            onDismissRequest = { pickNb = false }, containerColor = c.dialogBg, shape = RoundedCornerShape(12.dp), title = { title("Limit to") },
            text = { LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item { Text("All notes", Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { nb = null; pickNb = false }.padding(vertical = 12.dp)) }
                items(sorted, key = { it.id }) { n -> Text(n.name, Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { nb = n.id; pickNb = false }.padding(vertical = 12.dp)) }
            } },
            confirmButton = { GTextButton(onClick = { pickNb = false }, tone = Tone.Quiet) { Text("Cancel") } },
        )
    }
}

/** Username, name and a first password for a new person. */
@Composable
fun NewUserDialog(onDismiss: () -> Unit, onOk: (String, String, String) -> Unit) {
    val c = Gnotes.colors
    var u by remember { mutableStateOf("") }; var n by remember { mutableStateOf("") }; var p by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.dialogBg, shape = RoundedCornerShape(12.dp), title = { title("Add person") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsField(u, { u = it }, "Username", placeholder = "alex")
            SettingsField(n, { n = it }, "Name")
            SettingsField(p, { p = it }, "Password", placeholder = "8 or more", secret = true)
        } },
        confirmButton = { GTextButton(onClick = { onOk(u.trim(), n.trim(), p) }, enabled = u.isNotBlank() && p.length >= 8) { Text("Add") } },
        dismissButton = { GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") } },
    )
}
