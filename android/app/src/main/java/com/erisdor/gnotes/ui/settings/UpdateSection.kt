package com.erisdor.gnotes.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.ui.GTextButton
import com.erisdor.gnotes.ui.Gnotes
import com.erisdor.gnotes.ui.Tone
import com.erisdor.gnotes.update.UpdateState

/** What the Update section says. Pure. */
object UpdateLogic {
    /** The one line of the block that replaces "Check for updates" while an update is on offer; null when the row is shown. */
    fun line(s: UpdateState): String? = when (s) {
        is UpdateState.Available -> "${s.info.version} available"
        is UpdateState.Downloading -> "Downloading ${s.info.version}" + (fraction(s)?.let { " · ${(it * 100).toInt()}%" } ?: "")
        is UpdateState.NeedsInstallPermission -> "Allow installs to continue"
        is UpdateState.Installing -> "Installing ${s.info.version}…"
        is UpdateState.AwaitingConfirmation -> "Ready to install ${s.info.version}"
        is UpdateState.Failed -> if (s.info != null) s.message else null
        else -> null
    }

    /** The one button of the block. */
    fun button(s: UpdateState): String? = when (s) {
        is UpdateState.Available -> "Update"
        is UpdateState.NeedsInstallPermission -> "Allow"
        is UpdateState.AwaitingConfirmation -> "Install"
        is UpdateState.Failed -> if (s.info != null) "Try again" else null
        else -> null
    }

    /** Second line of "Check for updates". */
    fun checkLine(s: UpdateState): String? = when (s) {
        UpdateState.Checking -> "Checking…"
        is UpdateState.UpToDate -> "Up to date"
        is UpdateState.NeedsToken -> if (s.rejected) "That token was refused" else "Needs an update token"
        is UpdateState.Failed -> s.message
        else -> null
    }

    fun checkIsError(s: UpdateState): Boolean = s is UpdateState.Failed || s is UpdateState.NeedsToken

    /** Off while a check runs, and while there is no token to check with. */
    fun checkEnabled(s: UpdateState): Boolean = s != UpdateState.Checking && s !is UpdateState.NeedsToken

    /** The token row shows while the release host asks for one or one is saved. */
    fun showToken(s: UpdateState, tokenSet: Boolean): Boolean = s != UpdateState.Disabled && (tokenSet || s is UpdateState.NeedsToken)

    /** 0..1 while downloading; null when the size is not known. */
    fun fraction(s: UpdateState.Downloading): Float? = if (s.total > 0) (s.done.toFloat() / s.total).coerceIn(0f, 1f) else null

    /** The release notes in short: what stands above the first `---`, no headings or blank lines, at most [lines] lines and 400 letters. */
    fun shortNotes(text: String, lines: Int = 6): String {
        val all = text.lines().takeWhile { it.trim() != "---" }.map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { if (it.startsWith("- ") || it.startsWith("* ")) "• " + it.drop(2).trim() else it }
        val kept = all.take(lines).joinToString("\n")
        val cut = kept.take(400).trimEnd()
        return if (cut.length < kept.length || all.size > lines) "$cut…" else cut
    }
}

/**
 * The last section of Settings: the installed version, then the check, or the whole update in place while one is on offer:
 * [onAct] is the one button (download, allow, install, try again).
 */
@Composable
fun UpdateSection(state: UpdateState, version: String, tokenSet: Boolean, onCheck: () -> Unit, onAct: () -> Unit, onCancel: () -> Unit, onToken: () -> Unit) {
    val c = Gnotes.colors
    SettingsSection("Update") {
        InfoRow("Version", version)
        val line = UpdateLogic.line(state)
        when {
            state == UpdateState.Disabled -> {}
            line == null -> ActionRow("Check for updates", UpdateLogic.checkLine(state), secondIsError = UpdateLogic.checkIsError(state), enabled = UpdateLogic.checkEnabled(state), onClick = onCheck)
            else -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val failed = state is UpdateState.Failed
                Text(
                    line, color = if (failed) c.destructive else c.fg, fontSize = if (failed) 14.sp else 16.sp, lineHeight = if (failed) 20.sp else 24.sp,
                    fontWeight = if (failed) FontWeight.Normal else FontWeight.Medium,
                    // TalkBack reads a new step; not every percent of the download
                    modifier = if (state is UpdateState.Downloading) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                when (state) {
                    is UpdateState.Available -> UpdateLogic.shortNotes(state.info.notes).takeIf { it.isNotEmpty() }?.let {
                        Text(it, color = c.dimFg, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    }
                    is UpdateState.Downloading -> ProgressLine(UpdateLogic.fraction(state))
                    is UpdateState.Installing -> ProgressLine(1f)
                    else -> {}
                }
                UpdateLogic.button(state)?.let { label ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton(label, wide = false, onClick = onAct)
                        if (state is UpdateState.AwaitingConfirmation) GTextButton(onClick = onCancel, tone = Tone.Quiet) { Text("Cancel") }
                    }
                }
            }
        }
        if (UpdateLogic.showToken(state, tokenSet)) TextRow("Update token", if (tokenSet) "Set" else "Not set", onToken)
    }
}

/** A thin bar: filled to [fraction], or a plain track when the size is not known. */
@Composable
private fun ProgressLine(fraction: Float?) {
    Box(
        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Gnotes.colors.track)
            .semantics { progressBarRangeInfo = if (fraction == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(fraction, 0f..1f) },
    ) {
        if (fraction != null) Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Gnotes.colors.accent))
    }
}
