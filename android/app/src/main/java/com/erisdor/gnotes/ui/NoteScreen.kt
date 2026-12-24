package com.erisdor.gnotes.ui

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.platform.LocalUriHandler
import com.erisdor.gnotes.data.Edit
import com.erisdor.gnotes.data.MarkdownEdit
import com.erisdor.gnotes.data.TreeLogic
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteScreen(vm: NoteViewModel, onBack: () -> Unit, onTrashed: () -> Unit, showBack: Boolean = true) {
    val st by vm.state.collectAsState()
    val trashError by vm.trashError.collectAsState()
    val doc = remember { DocValue() }
    var value by doc.state
    var menu by remember { mutableStateOf(false) }
    val ops = LocalOps.current
    val tree by vm.container.tree.state.collectAsState()
    val summary = tree.notes.firstOrNull { it.id == vm.noteId }
    var sheet by remember { mutableStateOf<String?>(null) }
    val features by vm.container.features.collectAsState()
    val focus = remember { FocusRequester() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var pickDue by remember { mutableStateOf(false) }
    // A note you can edit opens as the editor itself (no reading mode): a tap puts the caret where you tapped, and the keyboard comes up then.
    var focusAsked by remember { mutableStateOf(0) }
    val readScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val nav = LocalNavigator.current
    val toast = LocalToast.current
    val uri = LocalUriHandler.current
    val snackbar = remember { SnackbarHostState() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val attach = remember(vm.noteId) {
        AttachController(vm.container, vm.noteId, scope, context, { value.text }, { value.selection.start },
            { t, c -> value = TextFieldValue(t, TextRange(c.coerceIn(0, t.length))); vm.editor.edit(t) },
            { toast.show(it, null, null) }, { features.maxUpload })
    }
    var openAtt by remember { mutableStateOf<Pair<com.erisdor.gnotes.data.AttachLogic.Embed, com.erisdor.gnotes.data.AttachLogic.Kind>?>(null) }
    var recording by remember { mutableStateOf(false) }
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { u -> u?.let(attach::addPhoto) }
    val pickFile = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { u -> u?.let(attach::addFile) }

    // Text replaced from outside the keyboard (first load, a server merge): take it, keep the cursor if we can.
    LaunchedEffect(st.revision) {
        if (st.revision > 0 && st.text != value.text) {
            val old = value.text
            val sel = value.selection
            value = TextFieldValue(st.text, if (old.isEmpty()) TextRange(st.text.length)
                else TextRange(com.erisdor.gnotes.data.TextMerge.mapOffset(old, st.text, sel.start), com.erisdor.gnotes.data.TextMerge.mapOffset(old, st.text, sel.end)))
        }
    }
    // A brand new note opens with the keyboard up.
    LaunchedEffect(st.loading, st.canEdit) { if (!st.loading && st.canEdit && st.text.isBlank()) focusAsked++ }
    LaunchedEffect(focusAsked) { if (focusAsked > 0) { kotlinx.coroutines.delay(60); runCatching { focus.requestFocus(); keyboard?.show() } } }
    fun openTarget(t: MarkdownEdit.Target) = when (t) {
        is MarkdownEdit.Target.Url -> runCatching { uri.openUri(t.url) }.let { }
        is MarkdownEdit.Target.Wiki -> vm.noteIdByTitle(t.title)?.let { nav.openNote(it) } ?: toast.show("No note called “${t.title}”", null, null)
        is MarkdownEdit.Target.Tag -> nav.go(com.erisdor.gnotes.ui.nav.Routes.tag(t.tag))
    }
    val links = remember(vm) {
        MdLinkHandler { kind, target ->
            when (kind) {
                com.erisdor.gnotes.data.MdInline.Kind.Wiki -> vm.noteIdByTitle(target)?.let { nav.openNote(it) } ?: toast.show("No note called “$target”", null, null)
                com.erisdor.gnotes.data.MdInline.Kind.Tag -> nav.go(com.erisdor.gnotes.ui.nav.Routes.tag(target))
                else -> if (target.startsWith("http://") || target.startsWith("https://") || target.startsWith("mailto:")) runCatching { uri.openUri(target) }
            }
        }
    }
    LaunchedEffect(trashError) { trashError?.let { snackbar.showSnackbar(it); vm.trashError.value = null } }

    // Save when the app goes to the background.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) { vm.editor.flush(); vm.discardIfEmpty() } }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    // Type, properties and Linked by property (6.3).
    val types by vm.container.types.types.collectAsState()
    val typeDef = remember(types, st.type) { types.firstOrNull { it.id == st.type?.id } }
    LaunchedEffect(st.type?.id, st.loading) { if (!st.loading && (types.isEmpty() || (st.type != null && typeDef == null))) vm.container.types.refresh() }
    var relations by remember(vm.noteId) { mutableStateOf<List<com.erisdor.gnotes.model.RelationGroup>>(emptyList()) }
    LaunchedEffect(vm.noteId, st.loading) { if (!st.loading) runCatching { relations = vm.container.tree.read { a, s -> a.relations(s, vm.noteId) } } }
    var propsOpen by remember { mutableStateOf(vm.container.ui.propsOpen) }
    var linkFor by remember { mutableStateOf<com.erisdor.gnotes.model.PropertyValue?>(null) }
    LaunchedEffect(st.propsError) { st.propsError?.let { toast.show(it, null, null); vm.editor.clearPropsError() } }
    val notebooks = tree.notebooks
    val host = PropsHost(
        noteId = vm.noteId, type = st.type, def = typeDef, values = com.erisdor.gnotes.data.PropsLogic.align(typeDef, st.properties), canEdit = st.canEdit,
        relations = relations, onChange = vm.editor::setProperty, onPickType = { sheet = "type" }, onOpenNote = { nav.openNote(it) },
        onPickLink = { linkFor = it }, onToast = { toast.show(it, null, null) },
        onAddProperty = if (st.canEdit && typeDef != null && typeDef.mine) ({ n, k, m ->
            try { vm.container.types.addProperty(typeDef, n, k, m); vm.editor.poll(); null } catch (e: com.erisdor.gnotes.data.GnotesException) { e.message ?: "Couldn't add the property" }
        }) else null,
    )
    val notebookName: (String?) -> String = { id -> notebooks.firstOrNull { it.id == id }?.name.orEmpty() }

    val dim = Gnotes.colors.dimFg
    val accent = Gnotes.colors.accent
    // Markdown is shown only when asked for from the ⋮ menu ("Edit as Markdown"), and each time a note opens it starts as the rich editor.
    var mdMode by remember(vm.noteId) { mutableStateOf(false) }
    val nc = Gnotes.colors
    val dueLabel = remember { { d: String -> "\u202F" + com.erisdor.gnotes.data.TasksLogic.writtenLabel(d, LocalDate.now()).text + "\u202F" } }
    // The rich editor is a list of blocks, one text field each, drawn like the reading view. It lives only while a note is being edited.
    val editable = st.canEdit && !st.loading && st.error == null
    val blockEd = remember(vm.noteId, editable, mdMode) { if (editable && !mdMode) BlockEditor(st.text, if (st.text.isBlank()) 0 else -1, scope) else null }
    blockEd?.onImage = attach::addReceived
    // The keyboard's format keys go through the same lambda as the format bar's Bold, Italic and Strikethrough.
    blockEd?.onInline = { m -> value = value.apply(MarkdownEdit.toggleInline(value.edit(), m)); vm.editor.edit(value.text) }
    var finding by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var matches by remember { mutableStateOf(emptyList<BlockEditor.Found>()) }
    var findAt by remember { mutableStateOf(0) }
    val findFocus = remember { FocusRequester() }
    blockEd?.onFind = { finding = true }
    val findHook = LocalFindHook.current
    DisposableEffect(blockEd) {
        val open: (() -> Unit)? = if (blockEd != null) ({ finding = true }) else null
        findHook.onFind = open
        onDispose { if (findHook.onFind === open) findHook.onFind = null }
    }
    androidx.activity.compose.BackHandler(enabled = blockEd?.xsel != null) { blockEd?.clearSel() }
    androidx.activity.compose.BackHandler(enabled = finding) { finding = false; findQuery = ""; matches = emptyList(); blockEd?.endFind() }
    if (blockEd != null) {
        // The editor is the truth while it is open; the rest of the screen reads the note's text and caret from `value`, which mirrors it.
        LaunchedEffect(blockEd) {
            snapshotFlow { blockEd.markdown() to blockEd.caret() }.collect { (md, c) ->
                blockEd.noteChange(md)
                val sel = TextRange(c.first, c.second)
                if (md != value.text) { doc.mirror(TextFieldValue(md, sel)); vm.editor.edit(md) }
                else if (sel != value.selection) doc.mirror(TextFieldValue(md, sel))
            }
        }
        // Today's note (and any note opened to be written in): the caret goes in the body, with the keyboard up.
        LaunchedEffect(blockEd) {
            if (vm.container.bodyFocus.remove(vm.noteId)) blockEd.focusBody()
            // Opened from a search result: scroll to the first place the words are and light it for a moment.
            vm.container.findHint.remove(vm.noteId)?.let { blockEd.reveal(it) }
        }
        // Text put into `value` from elsewhere (an attachment, the "/" menu, a date, the AI, the server) is read back into the blocks.
        LaunchedEffect(doc.writes) { if (doc.writes > 0) blockEd.reload(value.text, value.selection.start) }
        // Find bar: request focus on the search field when opened.
        LaunchedEffect(finding) { if (finding) { kotlinx.coroutines.delay(60); runCatching { findFocus.requestFocus() } } }
        // Find bar: re-run search when query changes.
        LaunchedEffect(findQuery, finding) {
            if (!finding) return@LaunchedEffect
            matches = blockEd.findAll(findQuery)
            findAt = 0
            blockEd.holdFlash = true
            blockEd.showFound(matches.getOrNull(findAt))
        }
    }
    val style = remember(dim, accent) { MarkdownStyle(dim, accent) }
    // Markdown mode edits the note's text in a state-based field. `value` stays the screen's copy of the text and caret, as with the block editor:
    // the field's changes are mirrored into it (and saved), and writes made elsewhere on the screen are pushed back into the field.
    val mdState = remember(vm.noteId, editable, mdMode) { TextFieldState(value.text, value.selection) }
    if (editable && mdMode) {
        LaunchedEffect(mdState) {
            snapshotFlow { mdState.text.toString() to mdState.selection }.collect { (t, sel) ->
                if (t != value.text) { doc.mirror(TextFieldValue(t, sel)); vm.editor.edit(t) }
                else if (sel != value.selection) doc.mirror(TextFieldValue(t, sel))
            }
        }
        LaunchedEffect(doc.writes) {
            if (doc.writes > 0 && (mdState.text.toString() != value.text || mdState.selection != value.selection)) mdState.edit {
                replace(0, length, value.text)
                selection = TextRange(value.selection.start.coerceIn(0, length), value.selection.end.coerceIn(0, length))
            }
        }
    }
    var linkDialog by remember { mutableStateOf(false) }
    var emojiPicker by remember { mutableStateOf(false) }
    // The "/" menu: closed by tapping the text or an item; reopens for the next slash.
    var slashDismissed by remember { mutableStateOf(-1) }
    val haptics = rememberHaptics()
    val title = TreeLogic.displayTitle(st.text.lineSequence().firstOrNull().orEmpty().trimStart('#', ' '))

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
          Column {
            TopAppBar(
                windowInsets = WindowInsets(0),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Gnotes.colors.headerbarBg),
                navigationIcon = { if (showBack) IconButton(onClick = { vm.editor.flush(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    // Saving is automatic: a quiet ring while it saves, a tick when saved, the reason when it can't.
                    val line = LocalSync.current.text != null
                    val status = com.erisdor.gnotes.data.EditorStatus.text(st, line)
                    when {
                        com.erisdor.gnotes.data.EditorStatus.quiet(st, line) -> {}
                        com.erisdor.gnotes.data.EditorStatus.isError(st, line) -> Text(status.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
                        st.dirty -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Gnotes.colors.dimFg)
                        !st.loading && st.error == null && st.canEdit -> GIconView("check", tint = Gnotes.colors.dimFg, size = 16, desc = "Saved")
                        !st.canEdit && !st.loading -> Text("View only", style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg)
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) { GIconView("more", desc = "More") }
                        GMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            // The same list in the same order as the web and the Linux app (6.3).
                            @Composable fun item(icon: String, label: String, onClick: () -> Unit) =
                                DropdownMenuItem(text = { Text(label) }, leadingIcon = { GIconView(icon, tint = Gnotes.colors.dimFg, size = 20) }, onClick = { menu = false; onClick() })
                            if (st.canEdit) item("code", if (mdMode) "Edit as rich text" else "Edit as Markdown") { mdMode = !mdMode }
                            if (blockEd != null) item("search", "Find in note") { finding = true }
                            if (st.canEdit) {
                                item("camera", "Photo…") { pickPhoto.launch("image/*") }
                                item("mic", "Voice memo…") { recording = true }
                                item("file", "File…") { pickFile.launch("*/*") }
                                item("calendar", "Due date…") { pickDue = true }
                                HorizontalDivider(color = Gnotes.colors.border)
                            }
                            if (features.summaries) item("sparkle", "Summary") { sheet = "summary" }
                            if (features.summaries && st.canEdit) {
                                item("sparkle", "Edit with AI…") { sheet = "edit" }
                                item("sparkle", "AI prompt…") { sheet = "write" }
                                item("broom", "Tidy up") { sheet = "tidy" }
                            }
                            if (features.summaries) HorizontalDivider(color = Gnotes.colors.border)
                            if (st.canEdit) item("note", if (st.type == null) "Type…" else "Change type…") { sheet = "type" }
                            item("link", "Linked from…") { sheet = "links" }
                            if (st.canEdit && summary != null && (summary.hideTasks || com.erisdor.gnotes.data.TasksLogic.hasChecklist(st.text)))
                                item("checklist", if (summary.hideTasks) "Show in Tasks" else "Hide from Tasks") { ops.hideTasks(summary, !summary.hideTasks) }
                            if (st.canEdit && com.erisdor.gnotes.data.TasksLogic.hasDone(st.text)) item("check", "Clear done") {
                                val (text, n) = com.erisdor.gnotes.data.TasksLogic.clearDone(st.text)
                                val before = st.text
                                vm.editor.replace(text)
                                toast.show("Cleared $n done", "Undo") { vm.editor.replace(before) }
                            }
                            item("clock", "History…") { sheet = "history" }
                            if (summary != null) item("pin", if (summary.pinned) "Unpin" else "Pin") { ops.pin(summary) }
                            if (st.canEdit) item("move", "Move to…") { nav.showDialog(DialogSpec.Move("note", vm.noteId, title)) }
                            if (st.canEdit) item("share", "Share…") { nav.showDialog(DialogSpec.Share("note", vm.noteId, title)) }
                            if (summary == null || summary.role == "owner") DropdownMenuItem(
                                leadingIcon = { GIconView("trash", tint = Gnotes.colors.destructive, size = 20) },
                                text = { Text("Move to trash", color = Gnotes.colors.destructive) },
                                onClick = { menu = false; val id = vm.noteId; vm.trash { onTrashed(); toast.show("Note moved to trash", "Undo") { ops.restore("note", id) } } },
                            )
                        }
                    }
                },
            )
            HorizontalDivider(color = Gnotes.colors.border)
            SyncLine()
            if (finding && blockEd != null) {
                FindBar(
                    query = findQuery,
                    onQuery = { findQuery = it },
                    label = com.erisdor.gnotes.data.NoteFind.label(findAt, matches.size, findQuery),
                    onPrev = { findAt = com.erisdor.gnotes.data.NoteFind.step(findAt, matches.size, -1); blockEd.showFound(matches.getOrNull(findAt)) },
                    onNext = { findAt = com.erisdor.gnotes.data.NoteFind.step(findAt, matches.size, 1); blockEd.showFound(matches.getOrNull(findAt)) },
                    onClose = { finding = false; findQuery = ""; matches = emptyList(); blockEd.endFind() },
                    focus = findFocus,
                )
            }
          }
        },
    ) { pad ->
        BoxWithConstraints(Modifier.padding(pad).fillMaxSize()) {
          // A pane at least 1040 dp wide has room for the text column and a 340 dp panel; narrower, the properties sit above the title.
          val wide = maxWidth >= PANEL_MIN_WIDTH && !st.loading && st.error == null && (host.hasGrid() || relations.isNotEmpty())
          val head: @Composable () -> Unit = {
              if (!st.loading && st.error == null && (st.canEdit || st.type != null)) Column(Modifier.fillMaxWidth().padding(top = GnotesTokens.Space.md)) {
                  notebookName(summary?.notebookId).takeIf { it.isNotBlank() }?.let { Text(it, Modifier.clickable(enabled = st.canEdit) { nav.showDialog(DialogSpec.Move("note", vm.noteId, title)) }.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg, maxLines = 1) }
                  if (!(wide && host.hasGrid())) PropsHead(host, propsOpen) { propsOpen = !propsOpen; vm.container.ui.propsOpen = propsOpen }
                  if (!wide && host.hasGrid() && propsOpen) { PropGrid(host); HorizontalDivider(color = Gnotes.colors.border, modifier = Modifier.padding(top = GnotesTokens.Space.sm, bottom = GnotesTokens.Space.lg)) }
              }
          }
          val foot: @Composable () -> Unit = { if (!wide) RelationsBlock(relations, notebookName, { nav.openNote(it) }) }
          Row(Modifier.fillMaxSize()) {
          Box(Modifier.weight(1f).fillMaxHeight()) {
            when {
                st.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 3.dp)
                st.error != null -> EmptyState("Couldn't open this note", st.error!!, GIcon["offline"], "Try again", vm::retry)
                !st.canEdit -> {
                    val embedIds = remember(st.text) { com.erisdor.gnotes.data.AttachLogic.find(st.text).map { it.id }.distinct() }
                    LaunchedEffect(embedIds) { if (embedIds.isNotEmpty()) { if (attach.auth == null) attach.loadAuth(); embedIds.forEach { attach.loadMeta(it) } } }
                    MarkdownView(
                        st.text, readScroll, Modifier.fillMaxSize(), canEdit = st.canEdit,
                        onEditAt = {},
                        onToggle = { box -> MarkdownEdit.toggleCheckboxAt(st.text, box + 1)?.let { vm.editor.replace(it.text) } },
                        links = links,
                        embed = { b -> EmbedBlock(b, attach) { e, k -> openAtt = e to k } },
                        onBoard = { start, f ->
                            val t = vm.editor.state.value.text
                            com.erisdor.gnotes.data.MarkdownDoc.parse(t).firstOrNull { it is com.erisdor.gnotes.data.MdBlock.Code && it.start == start }?.let { b -> vm.editor.replace(t.replaceRange(b.start, b.end, f(t.substring(b.start, b.end)))) }
                        },
                        header = head, footer = foot,
                    )
                }
                else -> Column(Modifier.fillMaxSize()) {
                    if (mdMode) MarkdownBanner { vm.editor.flush(); mdMode = false }
                    if (blockEd != null) {
                        val embedIds = remember(value.text) { com.erisdor.gnotes.data.AttachLogic.find(value.text).map { it.id }.distinct() }
                        LaunchedEffect(embedIds) { if (embedIds.isNotEmpty()) { if (attach.auth == null) attach.loadAuth(); embedIds.forEach { attach.loadMeta(it) } } }
                        BlockEditorView(
                            blockEd, readScroll, Modifier.weight(1f).fillMaxWidth(), links, dueLabel,
                            embed = { b -> EmbedBlock(b, attach) { e, k -> openAtt = e to k } }, header = head, footer = foot,
                        )
                    } else Box(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Column(Modifier.fillMaxWidth()) {
                    Box(Modifier.padding(horizontal = GUTTER)) { head() }
                    BasicTextField(
                    state = mdState,
                    inputTransformation = MdInput,
                    outputTransformation = style.output,
                    lineLimits = TextFieldLineLimits.MultiLine(),
                    onTextLayout = { result -> layout = result() },
                    readOnly = !st.canEdit,
                    textStyle = MdType.body.copy(color = MaterialTheme.colorScheme.onSurface, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                    cursorBrush = SolidColor(Gnotes.colors.accentBg),
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 240.dp).padding(horizontal = GUTTER, vertical = 12.dp).then(Modifier).focusRequester(focus)
                        .pointerInput(st.canEdit, mdMode) {
                            // A tap on a checkbox ticks it. Watched without consuming, so the cursor and the keyboard behave as usual.
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
                                if (!st.canEdit || (up.position - down.position).getDistance() > 12f) return@awaitEachGesture
                                slashDismissed = com.erisdor.gnotes.data.SlashMenu.query(value.text, value.selection.start)?.from ?: -1
                                val at = layout?.getOffsetForPosition(up.position) ?: return@awaitEachGesture
                                val off = com.erisdor.gnotes.data.CollapseMap.of(value.text).toOriginal(at)
                                val e = MarkdownEdit.toggleCheckboxAt(value.text, off) ?: return@awaitEachGesture
                                haptics.toggle(e.text.count { it == 'x' || it == 'X' } > value.text.count { it == 'x' || it == 'X' })
                                value = TextFieldValue(e.text, value.selection)
                                vm.editor.edit(e.text)
                                up.consume()
                            }
                        },
                    decorator = TextFieldDecorator { inner -> Box { if (mdState.text.isEmpty()) Text("Title", style = MdType.heading(1), color = Gnotes.colors.dimFg); inner() } },
                )
                    Box(Modifier.padding(horizontal = GUTTER)) { foot() }
                } }
                    if (mdMode) AttachmentStrip(value.text, attach) { e, k -> openAtt = e to k }
                    if (st.canEdit) {
                        val target = MarkdownEdit.targetAt(value.text, value.selection.start)
                        if (target != null && mdMode) OpenChip(target) { openTarget(target) }
                        val wiki = remember(value.text, value.selection) { if (value.selection.collapsed) MarkdownEdit.wikiQuery(value.text, value.selection.start) else null }
                        if (wiki != null) {
                            val q = wiki.second.trim()
                            val picks = remember(tree.notes, q) {
                                tree.notes.map { it.title }.filter { it.isNotBlank() && it != title && (q.isEmpty() || it.contains(q, ignoreCase = true)) }.distinct().sortedBy { !it.startsWith(q, ignoreCase = true) }.take(8)
                            }
                            if (picks.isNotEmpty()) androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(picks) { t ->
                                    AssistChip(onClick = { value = value.apply(MarkdownEdit.completeWiki(value.edit(), wiki.first, t)); vm.editor.edit(value.text) }, label = { Text(t, maxLines = 1) })
                                }
                            }
                        }
                        val slash = remember(value.text, value.selection) { if (value.selection.collapsed) com.erisdor.gnotes.data.SlashMenu.query(value.text, value.selection.start) else null }
                        if (slash != null && slash.from != slashDismissed) {
                            val canAI = features.summaries && st.canEdit
                            SlashPopup(com.erisdor.gnotes.data.SlashMenu.filter(slash.typed, canAI)) { item ->
                                val removed = com.erisdor.gnotes.data.SlashMenu.remove(value.edit(), slash)
                                val SM = com.erisdor.gnotes.data.SlashMenu
                                val Table = com.erisdor.gnotes.data.SlashMenu.Item.Table; val Kan = com.erisdor.gnotes.data.SlashMenu.Item.Kanban
                                if (blockEd != null && (item == Table || item == Kan)) {
                                    // The block editor takes a table or board itself, so the new block gets the caret (the screen's copy follows the editor).
                                    blockEd.insertBlock(removed.text, removed.start, if (item == Table) SM.TABLE else SM.BOARD)
                                    slashDismissed = -1
                                    return@SlashPopup
                                }
                                val done = com.erisdor.gnotes.data.SlashMenu.apply(removed, item) ?: removed
                                value = value.apply(done); vm.editor.edit(value.text)
                                slashDismissed = -1
                                when (item) {
                                    com.erisdor.gnotes.data.SlashMenu.Item.Photo -> pickPhoto.launch("image/*")
                                    com.erisdor.gnotes.data.SlashMenu.Item.File -> pickFile.launch("*/*")
                                    com.erisdor.gnotes.data.SlashMenu.Item.Voice -> recording = true
                                    com.erisdor.gnotes.data.SlashMenu.Item.Prompt -> sheet = "write"
                                    com.erisdor.gnotes.data.SlashMenu.Item.Tidy -> sheet = "tidy"
                                    else -> {}
                                }
                            }
                        }
                        if (mdMode) FormatBar(
                            onInline = { m -> value = value.apply(MarkdownEdit.toggleInline(value.edit(), m)); vm.editor.edit(value.text) },
                            onBlock = { p -> value = value.apply(MarkdownEdit.setBlock(value.edit(), p)); vm.editor.edit(value.text) },
                            onIndent = { d -> value = value.apply(MarkdownEdit.indent(value.edit(), d)); vm.editor.edit(value.text) },
                            onDue = { pickDue = true },
                        ) else if (blockEd != null) {
                            val fe = blockEd.focused()
                            val fb = fe?.blk
                            RichBar(
                                heading = if (fb?.kind == com.erisdor.gnotes.data.BKind.Heading) fb.level else 0,
                                block = when (fb?.kind) {
                                    com.erisdor.gnotes.data.BKind.Task -> "- [ ] "; com.erisdor.gnotes.data.BKind.Bullet -> "- "
                                    com.erisdor.gnotes.data.BKind.Number -> "1. "; com.erisdor.gnotes.data.BKind.Quote -> "> "; else -> null
                                },
                                marks = blockEd.marks(),
                                onBlock = blockEd::setStyle, onInline = blockEd::toggleInline, onIndent = blockEd::indent,
                                canIndent = blockEd.canIndent(1), canOutdent = blockEd.canIndent(-1), inCode = fb?.kind == com.erisdor.gnotes.data.BKind.Code,
                                onCodeBlock = blockEd::codeBlock, onEmoji = { emojiPicker = true },
                                onLink = { linkDialog = true },
                                onTable = { val c = blockEd.caret(); blockEd.insertBlock(blockEd.markdown(), c.second, com.erisdor.gnotes.data.SlashMenu.TABLE) },
                                onBoard = { val c = blockEd.caret(); blockEd.insertBlock(blockEd.markdown(), c.second, com.erisdor.gnotes.data.SlashMenu.BOARD) },
                                onUndo = if (blockEd.canUndo) blockEd::undo else null, onRedo = if (blockEd.canRedo) blockEd::redo else null,
                            )
                        }
                    }
                }
            }
          }
          if (wide) PropsPanel(host, notebookName)
          }
        }
    }
    if (emojiPicker && blockEd != null) EmojiSheet(onPick = { blockEd.insertText(it); emojiPicker = false }, onDismiss = { emojiPicker = false })
    if (linkDialog || blockEd?.linkRequest == true) {
        val existing = remember { blockEd?.linkUrl() }
        var url by remember { mutableStateOf(existing ?: "https://") }
        val close = { linkDialog = false; blockEd?.linkRequest = false }
        AlertDialog(
            onDismissRequest = close, title = { Text(if (existing != null) "Edit link" else "Add a link") },
            text = { OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Address") }) },
            confirmButton = {
                GTextButton(onClick = {
                    if (url.isNotBlank() && url != "https://") {
                        if (blockEd != null) blockEd.setLink(url)
                        else { value = value.apply(com.erisdor.gnotes.data.RichEdit.link(value.edit(), url.trim())); vm.editor.edit(value.text) }
                    }
                    close()
                }) { Text(if (existing != null) "Save" else "Add") }
            },
            dismissButton = {
                Row {
                    if (existing != null && blockEd != null) GTextButton(onClick = { blockEd.setLink(""); close() }) { Text("Remove link") }
                    GTextButton(onClick = close, tone = Tone.Quiet) { Text("Cancel") }
                }
            },
        )
    }
    if (pickDue) {
        val ds = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { pickDue = false },
            confirmButton = { GTextButton(onClick = { ds.selectedDateMillis?.let { ms -> value = value.apply(MarkdownEdit.setDue(value.edit(), Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC).toLocalDate().toString())); vm.editor.edit(value.text) }; pickDue = false }) { Text("Set") } },
            dismissButton = { GTextButton(onClick = { value = value.apply(MarkdownEdit.setDue(value.edit(), null)); vm.editor.edit(value.text); pickDue = false }) { Text("Remove date") } },
        ) { DatePicker(ds) }
    }

    when (sheet) {
        "type" -> TypePickerSheet(
            vm.container, st.type?.id, notebooks.firstOrNull { it.id == summary?.notebookId }, isOwner = summary == null || summary.role == "owner",
            onUse = { t -> vm.editor.setType(t?.id, t?.let { com.erisdor.gnotes.model.TypeRef(it.id, it.name, it.icon) }) }, onDismiss = { sheet = null },
        )
        "links" -> BacklinksSheet(vm.container, vm.noteId, onOpen = { nav.openNote(it) }, onDismiss = { sheet = null })
        "summary" -> SummarySheet(vm.container, vm.noteId, onDismiss = { sheet = null })
        "tidy", "edit", "write" -> AiNoteSheet(
            vm.container, vm.noteId, AiKind.valueOf(sheet!!.replaceFirstChar { it.uppercase() }), value.text, value.selection.start,
            apply = { new -> vm.editor.replace(new) }, onDismiss = { sheet = null },
        )
        "history" -> HistorySheet(vm.container, vm.noteId, st.canEdit, onRestored = vm::retry, onDismiss = { sheet = null })
    }
    linkFor?.let { pv ->
        val def = typeDef?.properties?.firstOrNull { it.id == pv.id }
        val cur = com.erisdor.gnotes.data.PropsLogic.links(pv)
        LinkPickerSheet(vm.container, vm.noteId, cur.map { it.id }.toSet(), onPick = { l -> com.erisdor.gnotes.data.PropsLogic.setLinks(pv, def, if (def?.multi ?: pv.multi) cur + l else listOf(l))?.let(vm.editor::setProperty) }, onDismiss = { linkFor = null })
    }
    openAtt?.let { (e, k) -> AttachmentSheet(e, k, attach, st.canEdit, features.photoText, features.transcription, onDismiss = { openAtt = null }) }
    if (recording) RecorderSheet(onDone = { f -> recording = false; attach.addRecording(f, features.transcription) }, onDismiss = { recording = false })
}

/** The strip over the text while a note is being edited as Markdown: says so, and Done goes back to the rich editor. */
@Composable
private fun MarkdownBanner(onDone: () -> Unit) {
    Surface(color = Gnotes.colors.accentSoft, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Editing Markdown" }) {
        Row(Modifier.padding(start = GUTTER, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            GIconView("code", tint = Gnotes.colors.accent, size = 18)
            Text("Editing Markdown", Modifier.weight(1f).padding(start = 8.dp), color = Gnotes.colors.accent, style = MaterialTheme.typography.labelLarge)
            GTextButton(onClick = onDone, tone = Tone.Quiet) { Text("Done") }
        }
    }
}

/** What Markdown mode does with a change the keyboard made: attachment links stay whole and Enter continues a list ([MarkdownEdit.typed]). */
private object MdInput : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val now = asCharSequence().toString()
        val r = MarkdownEdit.typed(Edit(originalText.toString(), originalSelection.start, originalSelection.end), Edit(now, selection.start, selection.end))
        if (r.text != now) replace(0, length, r.text)
        val sel = TextRange(r.start.coerceIn(0, length), r.end.coerceIn(0, length))
        if (sel != selection) selection = sel
    }
}

/** The note's text and caret as the rest of the screen sees them. Writes from the screen bump [writes]; the block editor mirrors itself in with [mirror], which does not. */
private class DocValue {
    private val inner = mutableStateOf(TextFieldValue(""))
    var writes by mutableIntStateOf(0)
        private set
    val state = object : MutableState<TextFieldValue> {
        override var value: TextFieldValue
            get() = inner.value
            set(v) { inner.value = v; writes++ }
        override fun component1() = value
        override fun component2(): (TextFieldValue) -> Unit = { value = it }
    }
    fun mirror(v: TextFieldValue) { inner.value = v }
}

private fun TextFieldValue.edit() = Edit(text, selection.min, selection.max)
private fun TextFieldValue.apply(e: Edit) = TextFieldValue(e.text, TextRange(e.start, e.end))

@Composable
private fun OpenChip(t: MarkdownEdit.Target, onClick: () -> Unit) {
    val label = when (t) { is MarkdownEdit.Target.Url -> "Open link"; is MarkdownEdit.Target.Wiki -> "Open “${t.title}”"; is MarkdownEdit.Target.Tag -> "Search #${t.tag}" }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) { AssistChip(onClick = onClick, label = { Text(label, maxLines = 1) }, leadingIcon = { GIconView("link", size = 18) }) }
}

/** Sits above the keyboard: headings, text styles, lists, quote, due date, indent. */
@Composable
private fun FormatBar(onInline: (String) -> Unit, onBlock: (String) -> Unit, onIndent: (Int) -> Unit, onDue: () -> Unit) {
    Surface(color = Gnotes.colors.headerbarBg) {
        Column {
            HorizontalDivider(color = Gnotes.colors.border)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp).imePadding0(), verticalAlignment = Alignment.CenterVertically) {
                // Paragraph styles by name, never H1 or H2 (6.3).
                listOf("Title" to "# ", "Heading" to "## ", "Subheading" to "### ", "Body" to "").forEach { (name, mark) ->
                    GTextButton(onClick = { onBlock(mark) }, flat = true, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(name, color = Gnotes.colors.fg, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
                }
                FBtn("bold", "Bold") { onInline("**") }
                FBtn("italic", "Italic") { onInline("*") }
                FBtn("strikethrough", "Strikethrough") { onInline("~~") }
                FBtn("code", "Code") { onInline("`") }
                FBtn("checklist", "Checklist") { onBlock("- [ ] ") }
                FBtn("bullets", "Bulleted list") { onBlock("- ") }
                FBtn("numbers", "Numbered list") { onBlock("1. ") }
                FBtn("calendar", "Due date") { onDue() }
                FBtn("quote", "Quote") { onBlock("> ") }
                GTextButton(onClick = { onIndent(-1) }, flat = true, modifier = Modifier.semantics { contentDescription = "Outdent" }) { Text("←", color = Gnotes.colors.fg) }
                GTextButton(onClick = { onIndent(1) }, flat = true, modifier = Modifier.semantics { contentDescription = "Indent" }) { Text("→", color = Gnotes.colors.fg) }
            }
        }
    }
}

private fun Modifier.imePadding0() = this

@Composable
private fun FBtn(icon: String, desc: String, onClick: () -> Unit) { IconButton(onClick = onClick) { GIconView(icon, desc = desc, size = 22) } }

/** The "/" menu card, above the keyboard: sections of items, narrowed as you type. */
@Composable
private fun SlashPopup(matches: List<com.erisdor.gnotes.data.SlashMenu.Match>, onPick: (com.erisdor.gnotes.data.SlashMenu.Item) -> Unit) {
    if (matches.isEmpty()) return
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).heightIn(max = 260.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), color = Gnotes.colors.popoverBg, shadowElevation = 6.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Gnotes.colors.border),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).semantics { contentDescription = "Slash menu" }) {
            var last: com.erisdor.gnotes.data.SlashMenu.Section? = null
            matches.forEach { m ->
                if (m.item.section != last) {
                    last = m.item.section
                    Text(m.item.section.title, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.labelSmall, color = Gnotes.colors.dimFg)
                }
                Row(Modifier.fillMaxWidth().clickable { onPick(m.item) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    GIconView(m.item.icon, tint = Gnotes.colors.dimFg, size = 20)
                    Text(m.item.label, Modifier.padding(start = 12.dp), color = Gnotes.colors.fg)
                    m.via?.let { Text(it, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg) }
                }
            }
        }
    }
}

/** The rich editor's bar above the keyboard, scrolling sideways: text style picker, marks, lists, quote, code, link; indent and outdent inside a list. What applies at the caret shows in the accent colour. */
@Composable
private fun RichBar(
    heading: Int, block: String?, marks: Set<com.erisdor.gnotes.data.RichText.Kind>,
    onBlock: (String) -> Unit, onInline: (String) -> Unit, onIndent: (Int) -> Unit, onLink: () -> Unit,
    onTable: () -> Unit, onBoard: () -> Unit, onUndo: (() -> Unit)? = null, onRedo: (() -> Unit)? = null,
    canIndent: Boolean = false, canOutdent: Boolean = false, inCode: Boolean = false, onCodeBlock: () -> Unit = {}, onEmoji: () -> Unit = {},
) {
    val on = Gnotes.colors.accent
    val off = Gnotes.colors.fg
    var styles by remember { mutableStateOf(false) }
    @Composable fun tog(icon: String, desc: String, active: Boolean, click: () -> Unit) =
        IconButton(onClick = click, modifier = Modifier.semantics { contentDescription = desc }) { GIconView(icon, tint = if (active) on else off, size = 22, desc = desc) }
    Surface(color = Gnotes.colors.headerbarBg) {
        Column {
            HorizontalDivider(color = Gnotes.colors.hairline)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (styles) {
                    // The style choices replace the strip in place (as the web's "Aa" does), so the keyboard and the caret stay where they are.
                    GTextButton(onClick = { styles = false }, flat = true, modifier = Modifier.semantics { contentDescription = "Back to formatting" }) { GIconView("back", tint = off, size = 20, desc = "Back") }
                    listOf("Title" to 1, "Heading" to 2, "Subheading" to 3, "Body" to 0).forEach { (name, level) ->
                        val cur = if (level == 0) heading == 0 && block == null else heading == level
                        Box(
                            Modifier.padding(horizontal = 3.dp).heightIn(min = 40.dp).clip(CircleShape).background(if (cur) Gnotes.colors.accentSoft else Color.Transparent)
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { if (!(level == 0 && cur)) onBlock(if (level == 0) "" else "#".repeat(level) + " ") }
                                .padding(horizontal = 14.dp).semantics { contentDescription = name; selected = cur },
                            Alignment.Center,
                        ) { Text(name, color = if (cur) on else off, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
                    }
                    return@Row
                }
                GTextButton(onClick = { styles = true }, flat = true, modifier = Modifier.semantics { contentDescription = "Text style" }) {
                    Text("Aa", color = if (heading > 0) on else off, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                }
                tog("bold", "Bold", com.erisdor.gnotes.data.RichText.Kind.Bold in marks) { onInline("**") }
                tog("italic", "Italic", com.erisdor.gnotes.data.RichText.Kind.Italic in marks) { onInline("*") }
                tog("strikethrough", "Strikethrough", com.erisdor.gnotes.data.RichText.Kind.Strike in marks) { onInline("~~") }
                tog("checklist", "Checklist", block == "- [ ] ") { onBlock("- [ ] ") }
                tog("bullets", "Bulleted list", block == "- ") { onBlock("- ") }
                tog("numbers", "Numbered list", block == "1. ") { onBlock("1. ") }
                tog("quote", "Quote", block == "> ") { onBlock("> ") }
                @Composable fun step(icon: String, desc: String, enabled: Boolean, click: () -> Unit) =
                    IconButton(onClick = click, enabled = enabled, modifier = Modifier.semantics { contentDescription = desc }) { GIconView(icon, tint = if (enabled) off else Gnotes.colors.dimFg.copy(alpha = 0.4f), size = 22, desc = desc) }
                step("outdent", "Outdent", canOutdent) { onIndent(-1) }
                step("indent", "Indent", canIndent) { onIndent(1) }
                tog("code", "Code", com.erisdor.gnotes.data.RichText.Kind.Code in marks) { onInline("`") }
                tog("codeblock", "Code block", inCode) { onCodeBlock() }
                tog("emoji", "Emoji", false) { onEmoji() }
                tog("link", "Link", com.erisdor.gnotes.data.RichText.Kind.Link in marks) { onLink() }
                tog("table", "Insert table", false) { onTable() }
                tog("board", "Insert kanban board", false) { onBoard() }
                GTextButton(onClick = { onUndo?.invoke() }, flat = true, enabled = onUndo != null, modifier = Modifier.semantics { contentDescription = "Undo" }) { Text("↶", color = off) }
                GTextButton(onClick = { onRedo?.invoke() }, flat = true, enabled = onRedo != null, modifier = Modifier.semantics { contentDescription = "Redo" }) { Text("↷", color = off) }
            }
        }
    }
}
