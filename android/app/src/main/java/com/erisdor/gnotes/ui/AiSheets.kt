package com.erisdor.gnotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.model.NoteSummaryText
import kotlinx.coroutines.launch

/** What the AI note actions do to a note. */
enum class AiKind(val title: String) { Tidy("Tidy up"), Edit("Edit with AI"), Write("Write with AI") }

/** The note's summary, made on request and kept until the note changes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SummarySheet(container: AppContainer, noteId: String, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var sum by remember { mutableStateOf<NoteSummaryText?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun make() {
        busy = true; error = null
        scope.launch {
            try { sum = container.tree.read { api, s -> api.summarize(s, noteId) } } catch (e: GnotesException) { error = e.message }
            busy = false
        }
    }
    LaunchedEffect(noteId) {
        try { sum = container.tree.read { api, s -> api.summary(s, noteId) } } catch (e: GnotesException) { error = e.message }
        loaded = true
        if (sum?.summary == null && error == null) make()
    }
    GSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).heightIn(min = 140.dp, max = 560.dp).animateContentSize()) {
            Text("Summary", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            when {
                busy || !loaded -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text("Summarizing…", color = Gnotes.colors.dimFg) }
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                else -> Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    MarkdownText(sum?.summary.orEmpty())
                }
            }
            if (!busy && loaded) Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                if (sum?.stale == true) Text("The note has changed since.", color = Gnotes.colors.dimFg, modifier = Modifier.weight(1f).align(Alignment.CenterVertically))
                GTextButton(onClick = ::make) { Text(if (sum?.stale == true) "Update" else "Summarize again") }
            }
        }
    }
}

/**
 * Tidy up, Edit with AI and Write with AI: ask (an instruction for Edit and Write), look at what came back, then apply.
 * [text] is the note as the editor shows it and [cursor] a UTF-16 position in it; [apply] gets the whole new text.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiNoteSheet(container: AppContainer, noteId: String, kind: AiKind, text: String, cursor: Int, apply: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var instruction by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(kind == AiKind.Tidy) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun run() {
        busy = true; error = null
        scope.launch {
            try {
                result = container.tree.read { api, s ->
                    when (kind) {
                        AiKind.Tidy -> api.tidy(s, noteId, text).text
                        AiKind.Edit -> api.editWithAi(s, noteId, instruction.trim(), text).text
                        AiKind.Write -> AiLogic.insertAt(text, cursor, api.writeWithAi(s, noteId, instruction.trim(), text, cursor))
                    }
                }
            } catch (e: GnotesException) { error = e.message }
            busy = false
        }
    }
    LaunchedEffect(Unit) { if (kind == AiKind.Tidy) run() }
    GSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).heightIn(min = 140.dp, max = 620.dp).animateContentSize()) {
            Text(kind.title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val r = result
            when {
                busy -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text("Working…", color = Gnotes.colors.dimFg) }
                r != null && r == text -> { Text(if (kind == AiKind.Tidy) "This note is already tidy." else "The AI left the note as it was.", color = Gnotes.colors.dimFg) }
                r != null -> {
                    Text(if (kind == AiKind.Tidy) "Rearranged and formatted. Everything in the note is still there." else "Here is the changed note.", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.weight(1f, fill = false)) {
                        MarkdownText(r, Modifier.verticalScroll(rememberScrollState()).padding(14.dp))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                        GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Discard") }
                        Button(onClick = { apply(r); onDismiss() }) { Text("Apply") }
                    }
                }
                kind != AiKind.Tidy -> {
                    OutlinedTextField(
                        instruction, { instruction = it }, Modifier.fillMaxWidth(), maxLines = 4,
                        label = { Text(if (kind == AiKind.Edit) "What should change?" else "What should it write here?") },
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                        GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") }
                        Button(onClick = ::run, enabled = instruction.isNotBlank()) { Text(if (kind == AiKind.Edit) "Edit" else "Write") }
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            // Tidy up has no form to press again, so a failure offers it here.
            if (error != null && !busy && kind == AiKind.Tidy) Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Close") }
                Button(onClick = ::run) { Text("Try again") }
            }
        }
    }
}

object AiLogic {
    /** [insert] put into [text] at [at], moved off a surrogate pair and clamped; the server answers with the text to insert. */
    fun insertAt(text: String, at: Int, insert: String): String {
        var i = at.coerceIn(0, text.length)
        if (i in 1 until text.length && Character.isLowSurrogate(text[i]) && Character.isHighSurrogate(text[i - 1])) i--
        return text.substring(0, i) + insert + text.substring(i)
    }
}
