package com.erisdor.gnotes.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.ui.Gnotes

/**
 * One field of a Server screen. [readOnly] shows an Info row instead (a signed-in username). A saved secret is shown as
 * [value] = "" with the placeholder "Saved": typing replaces it, it is never revealed.
 */
data class ServerField(
    val label: String,
    val value: String,
    val onChange: (String) -> Unit = {},
    val placeholder: String? = null,
    val secret: Boolean = false,
    val keyboard: KeyboardType = KeyboardType.Text,
    val readOnly: Boolean = false,
)

/**
 * The Server screen every server uses: the status line, the fields, one Connect button that tests with what is typed and saves
 * only when the test passes, one red line when it fails, and [footer] for the rows at the bottom (Sign out, Remove). [title] is
 * the server's name (the app name on first run). The caller owns the test and the save, see [connectThenSave].
 */
@Composable
fun ServerScreen(
    title: String,
    status: ServerStatus,
    fields: List<ServerField>,
    connecting: Boolean,
    error: String?,
    onConnect: () -> Unit,
    onBack: (() -> Unit)? = null,
    statusDetail: String? = null,
    connectEnabled: Boolean = true,
    showStatus: Boolean = true,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val c = Gnotes.colors
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(title, onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            header?.invoke(this)
            if (showStatus) {
                val shown = if (connecting) ServerStatus.Checking else status
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(shown)
                    Spacer(Modifier.width(8.dp))
                    Text(shown.line + (statusDetail?.takeIf { shown == ServerStatus.Connected }?.let { " · $it" } ?: ""), color = c.dimFg, fontSize = 14.sp)
                }
            }
            fields.forEachIndexed { i, f ->
                if (i > 0) Spacer(Modifier.height(12.dp))
                if (f.readOnly) {
                    Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                        Text(f.label, color = c.dimFg, fontSize = 12.sp)
                        Text(f.value, color = c.fg, fontSize = 16.sp)
                    }
                } else {
                    val last = i == fields.lastIndex
                    SettingsField(
                        f.value, f.onChange, f.label, placeholder = f.placeholder, secret = f.secret,
                        keyboard = KeyboardOptions(
                            keyboardType = if (f.secret) KeyboardType.Password else f.keyboard, imeAction = if (last) ImeAction.Go else ImeAction.Next,
                            autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None,
                        ),
                        keyboardActions = KeyboardActions(onGo = { if (!connecting && connectEnabled) onConnect() }),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            PillButton(if (connecting) "Checking…" else "Connect", enabled = !connecting && connectEnabled, onClick = onConnect)
            if (error != null) {
                Text(error, color = c.destructive, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            }
            if (footer != null) {
                Spacer(Modifier.height(24.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.cardBg), verticalArrangement = Arrangement.spacedBy(0.dp), content = footer)
            }
        }
    }
}
