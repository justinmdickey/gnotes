package com.erisdor.gnotes.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.data.NotebookTree
import com.erisdor.gnotes.data.TreeLogic
import com.erisdor.gnotes.data.TreeRow
import com.erisdor.gnotes.data.TreeSort
import com.erisdor.gnotes.model.NoteSummary
import com.erisdor.gnotes.model.Notebook

private val TREE_INDENT = 22.dp
private val TREE_PAD = 12.dp

/** The rows of the notebook tree, then the "N files, M folders" line. */
fun LazyListScope.notebookTreeItems(
    rows: List<TreeRow>, footer: String, focus: String?, selectedNote: String?,
    onFolder: (Notebook) -> Unit, onNewNote: (Notebook) -> Unit, onFolderMenu: (Notebook) -> Unit, onNote: (NoteSummary) -> Unit, onNoteMenu: (NoteSummary) -> Unit,
) {
    itemsIndexed(rows, key = { _, it -> it.key }) { i, r ->
        val c = Gnotes.colors
        val on = when (r) { is TreeRow.Folder -> focus == r.notebook.id; is TreeRow.Leaf -> selectedNote == r.note.id }
        val slice = rowMotion().groupRow(i, rows.size, if (on) c.accentSoft.compositeOver(c.cardBg) else c.cardBg)
        when (r) {
            is TreeRow.Folder -> FolderRow(r, { onFolder(r.notebook) }, { onNewNote(r.notebook) }, { onFolderMenu(r.notebook) }, slice)
            is TreeRow.Leaf -> NoteLeaf(r, { onNote(r.note) }, { onNoteMenu(r.note) }, slice)
        }
    }
    item(key = "tree-footer") {
        Text(footer, Modifier.fillMaxWidth().padding(horizontal = GnotesTokens.Space.xl, vertical = GnotesTokens.Space.xl), color = Gnotes.colors.mutedFg, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp))
    }
}

/** Faint vertical lines, one per level above this row, under each parent's chevron. */
private fun Modifier.guides(depth: Int, color: Color) = if (depth == 0) this else drawBehind {
    for (d in 1..depth) {
        val x = (TREE_PAD + TREE_INDENT * (d - 1) + 12.dp).toPx()
        drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
    }
}

@Composable
private fun FolderRow(r: TreeRow.Folder, onClick: () -> Unit, onNewNote: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Gnotes.colors
    val turn by animateFloatAsState(if (r.expanded) 0f else -90f, tween(GnotesTokens.Motion.fastMs, easing = GnotesTokens.Motion.easeOut), label = "chevron")
    val name = r.notebook.name
    Row(
        modifier.fillMaxWidth()
            .guides(r.depth, c.border).heightIn(min = GnotesTokens.Size.touch)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
            .semantics { contentDescription = name; stateDescription = if (r.expanded) "Expanded" else "Collapsed" }
            .padding(start = TREE_PAD + TREE_INDENT * r.depth),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp).rotate(turn), Alignment.Center) {
            GIconView("expand", tint = if (r.hasChildren) c.dimFg else c.mutedFg.copy(alpha = 0.5f), size = 18)
        }
        Text(name, Modifier.weight(1f).padding(vertical = 10.dp), color = c.fg, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (r.noteCount > 0) Text("${r.noteCount}", color = c.mutedFg, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp), maxLines = 1)
        // Same width with or without the +, so the counts line up down the list.
        if (r.notebook.canEdit) IconButton(onNewNote, Modifier.size(GnotesTokens.Size.touch)) { GIconView("plus", tint = c.mutedFg, size = 18, desc = "New note in $name") }
        else Spacer(Modifier.width(GnotesTokens.Size.touch))
    }
}

@Composable
private fun NoteLeaf(r: TreeRow.Leaf, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Gnotes.colors
    Row(
        modifier.fillMaxWidth()
            .guides(r.depth, c.border).heightIn(min = GnotesTokens.Size.touch)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = TREE_PAD + TREE_INDENT * r.depth + 24.dp, end = GnotesTokens.Space.xl),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(TreeLogic.displayTitle(r.note.title), Modifier.weight(1f).padding(vertical = 10.dp), color = c.fg, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (r.note.pinned) GIconView("pin", tint = c.mutedFg, size = 14)
    }
}

/** New note, new notebook, sort and collapse all, as one strip under the tree. */
@Composable
fun TreeStrip(sort: TreeSort, onNewNote: () -> Unit, onNewNotebook: () -> Unit, onSort: (TreeSort) -> Unit, onCollapseAll: () -> Unit) {
    val c = Gnotes.colors
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(c.sidebarBg).drawBehind { drawLine(c.border, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }.padding(horizontal = GnotesTokens.Space.md),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onNewNote, Modifier.size(GnotesTokens.Size.touch)) { GIconView("compose", tint = c.dimFg, desc = "New note") }
        IconButton(onNewNotebook, Modifier.size(GnotesTokens.Size.touch)) { GIconView("newfolder", tint = c.dimFg, desc = "New notebook") }
        Box {
            IconButton({ menu = true }, Modifier.size(GnotesTokens.Size.touch)) { androidx.compose.material3.Icon(SORT_ICON, "Sort", tint = c.dimFg, modifier = Modifier.size(24.dp)) }
            DropdownMenu(menu, { menu = false }) {
                listOf(TreeSort.Name to "Name", TreeSort.Modified to "Modified").forEach { (s, label) ->
                    DropdownMenuItem(
                        text = { Text(label, fontWeight = if (s == sort) FontWeight.Bold else FontWeight.Normal) },
                        leadingIcon = { if (s == sort) GIconView("check", size = 18) else Spacer(Modifier.size(18.dp)) },
                        onClick = { menu = false; onSort(s) },
                    )
                }
            }
        }
        IconButton(onCollapseAll, Modifier.size(GnotesTokens.Size.touch)) { GIconView("collapse", tint = c.dimFg, desc = "Collapse all") }
    }
}

private val SORT_ICON: ImageVector by lazy {
    ImageVector.Builder("sort", 24.dp, 24.dp, 16f, 16f).addPath(
        pathData = PathParser().parsePathString("M2.5 4.5h6M2.5 8h4M2.5 11.5h2M11.5 3v10M9.5 11l2 2 2-2").toNodes(), fill = null, stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()
}
