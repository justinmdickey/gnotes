package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent

@Composable
internal fun FindBar(
    query: String,
    onQuery: (String) -> Unit,
    label: String,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    focus: FocusRequester,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Gnotes.colors.headerbarBg)
            .padding(horizontal = GnotesTokens.Space.lg, vertical = GnotesTokens.Space.sm)
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { onClose(); true } else false
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs),
    ) {
        SearchField(
            value = query,
            onChange = onQuery,
            placeholder = "Find in note",
            modifier = Modifier.weight(1f),
            focus = focus,
            onSearch = onNext,
        )
        Text(
            text = label,
            color = Gnotes.colors.dimFg,
            style = MaterialTheme.typography.bodySmall,
        )
        IconButton(onClick = onPrev, modifier = Modifier.size(40.dp)) {
            GIconView("chevron_up", desc = "Previous match")
        }
        IconButton(onClick = onNext, modifier = Modifier.size(40.dp)) {
            GIconView("expand", desc = "Next match")
        }
        IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
            GIconView("close", desc = "Close find")
        }
    }
}
