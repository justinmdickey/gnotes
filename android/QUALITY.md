# Android quality pass (December 2026)

What was wrong with v0.6.0 on a phone, most visible first, and what was done about it. Everything marked fixed was looked
at on an emulator in light and dark, on a phone and at tablet size, against the demo server and a mock AI. The look and the
words follow `docs/design/DESIGN-SYSTEM.md`; colours, type and spacing come from `ui/Tokens.kt` (generated) through
`ui/Theme.kt` and nowhere else.

## Fixed

1. **Settings did not open.** The route was missing, so the tab bar hid and nothing replaced it. Settings is now a real
   screen: boxed groups in the same order and words as the web and Linux apps (Account, Notes, Scribe, Today, Reminders,
   Appearance, Devices, API keys, People, Unused invites, AI services), a version line at the end.
2. **Notes showed raw Markdown.** A note now opens in a reading view (headings, lists, round tick boxes, quotes, code
   cards, tables, links, tags, due dates as small labels) drawn from the design tokens. Tapping text or the pencil opens
   the editor with the cursor where you tapped; Done or Back returns to the reading view. Tick boxes work in both.
3. **Navigation felt wrong.** Each tab keeps its own back stack and scroll position, Back walks up before it leaves, a tab
   tapped twice goes to its top, screens move with Material's shared-axis and fade-through motion, and the system bars
   take the colour of the bar next to them.
4. **Dialogs and sheets jumped.** Every sheet opens at full height in one move (`GSheet`); the updater and AI-service
   dialogs keep one size with progress shown in place; AI sheets reserve their height while they work.
5. **Material purple leaked** into the time picker, the tablet rail and the snackbar. Every Material 3 colour slot is now
   set from the tokens. Material You is off by default and changes only the blue.
6. **Yellow was used for things that are not shared** (the widget's Today button, Scribe's action cards). Yellow now marks
   shared items only.
7. **Tasks was a flat list by date.** It is now the same board as the web and Linux apps: Up next, a section per
   notebook, scope chips (remembered), search, Show done, an Undo toast after a tick. The new-task sheet has Due,
   Remind me and Repeat choices that wrap instead of scrolling off screen.
8. **No Search tab without Scribe.** The third tab is Scribe when the server has it and Search when it does not; the last
   answer is remembered so the tab does not flip at start.
9. **Trash asked first, with out-of-date text.** Moving to trash never asks; a toast offers Undo. Deleting forever and
   emptying the trash still ask, in the glossary's words.
10. **Words drifted from the other apps.** Labels, empty states, toasts and confirmations use the glossary in sentence
    case ("Move to trash", "New note", "Nothing shared yet", "View only"). The note menu has the shared order, with icons,
    and gained Pin and Move to. The format bar says Title, Heading, Subheading, Body.
11. **Every sign-in left another "Gnotes Android" API key on the server.** Signing out now revokes the device's key (best
    effort when offline), and Settings marks that key "This device".
12. **Sign-in stretched across a tablet.** The form keeps a phone's width.
13. **A note's view model leaked and kept polling** after the note closed. Each open note owns its store and is cleared
    when it leaves the stack.
14. **Editing changed how a note looks.** The editor and the reading view now take their looks from one source
    (`ui/NoteStyle.kt`, with sizes in `MdType`): round tick boxes (drawn over a blank placeholder, tapping one ticks it),
    neutral upright quote with a drawn bar, dim list markers, code on `code-bg` as a rounded card, tags and dates as in the
    reading view. `NoteStyleTest` guards the values. Still different in the editor: a blank line is a full text line (the
    reading view puts a 12 dp gap there), bullets are a small dim dot glyph rather than a drawn circle, code fences stay
    visible as dim lines, the code card has less inner padding, and due labels have no per-tone colour.
15. **The rich editor is now a block editor.** Editing looks exactly like reading: the note is a list of blocks drawn with
    the reading view's own composables, gaps and gutters, and each text block (paragraph, heading, list item, quote, code)
    is its own state-based text field. Pictures, files, rules and tables show as they do in reading. Enter splits a block,
    a list item continues the list, an empty item turns back into a paragraph, Backspace at the start joins the block above.
    A block nobody touched writes back its original text, so opening and closing a note changes nothing (`BlockDocTest`
    checks every fixture plus a fuzz run). On the emulator the editor and reading view lined up to within 1 dp. Limits:
    a selection cannot span blocks; tables and pictures are changed through Markdown mode or the attachment sheet; marks
    are always hidden in the rich editor (Markdown mode shows them); due dates are rectangular chips, not rounded pills;
    undo is per note, in steps (`UndoStack`), on the bar and with Ctrl+Z.
16. **Kanban notes are drawn as boards.** A ```kanban block shows as a sideways-scrolling board in the reading view and the block editor
    (`ui/KanbanBoard.kt`): a column per `## Name` on the raised colour, about 80% of the screen wide (340 dp at most), cards below.
    Supported: tick a task card (`- [ ]`), tap a card to edit it (an emptied card goes away, Next starts the next card), Add card at a
    column's foot, tap a title to rename, Add column, and a long-press menu with Move to ▸ column and Delete card. Every change rewrites
    only that fenced block through `data/Kanban.kt`, a port of the web's `kanban.ts` (same bytes for the same edit); `BKind.Board` keeps
    an untouched board byte for byte (`KanbanTest`, `KanbanBlockTest`, `BlockDocTest`). Not done: drag and drop, deleting or reordering
    a column, "Edit as Markdown" for one board (the Markdown mode of the whole note still shows it as text), inline Markdown in cards
    (the web shows plain text too). The web has no kanban unit tests, so `KanbanTest` was written from its parser and edits.

17. **An offline line under the header.** A 24 dp strip under the header of the Notes, Tasks, Scribe, Search and Shared screens and
    under the note's top bar, in the web's words: "Offline · 2 changes waiting" (or "Offline · changes sync when you reconnect"), and
    a quieter "Can't reach the server" when the network is up but the server is not. It is hidden when everything is fine; Settings
    has none; tapping it refreshes the lists. Three inputs, none of them polling: the system's default-network callback
    (`data/NetworkWatcher.kt`), the outcome of the calls the app makes anyway (`TreeRepository` tells `SyncMonitor` after each one; only
    a failed connection or a 502-504 counts as "unreachable", a 404 or 500 means the server answered), and `NoteEditor`'s own state
    (a note whose save failed and still holds typing counts as one change waiting; it stops counting when the save lands or the
    server refuses it for good). Android keeps no offline queue, so "changes waiting" is notes whose typing is still only on the
    phone and is retried every few seconds while the app lives; a note you have opened before is kept on the phone and opens offline (see "Offline cache" below). Coming back online
    clears a stale "can't reach" at once and the next call decides again. `SyncMonitorTest` covers online, offline, server down
    and the count going up and down. While the line shows, the note's title bar says nothing about a failed save (no red "Couldn't save"); red stays for refusals only (signed out, note gone). `EditorStatus.quiet` picks it, tested in `NoteEditorTest`.
18. **"Edit as Markdown" uses the state-based text field**, as the block editor does: `TextFieldState`, an `InputTransformation`
    (`MarkdownEdit.typed`: attachment links stay whole, Enter continues a list, exactly the old rules) and an
    `OutputTransformation` (`MarkdownStyle.output`: the same marks and the attachment links shown as their labels). `NoteScreen`'s
    `value` is still the screen's copy of text and caret, mirrored from the field and pushed back into it for writes from the format
    bar, the "/" menu, attachments, the AI sheets and server merges. Saving goes through the same `vm.editor.edit`. Undo is the
    field's own (Ctrl+Z); the old value-based field had no undo of its own either. `MarkdownEditTest` and `MarkdownStyleTest` cover the
    rules and the display offsets; checked on an emulator (list continuation, bold from the bar, Ctrl+Z, save to the server).

## Usability audit fixes (December 2026)

Eight things that made the app feel unlike a native notes app, each checked on an emulator against the mock server:

1. **Search survives rotation.** The query, answers and chosen note live in a `SearchModel` ViewModel, so turning the phone (which rebuilds the screen, and switches between the one-pane and two-pane layout) keeps all of them and does not ask the server again.
2. **A note never opens stale.** Closing a note while its last edit is still being saved leaves that editor in `AppContainer.settling`; the next editor for the same note waits for it (`NoteEditor.settle`, at most 3 s, skipped when the last save failed so an offline reopen never waits) before it reads.
3. **Markdown is deliberate.** The settings switch is gone; a note always opens as a rich note. "Edit as Markdown" in the note's overflow menu is the only way in, and it shows an "Editing Markdown" banner (monospace text, a Done button).
4. **Pasting Markdown makes blocks.** A multi-line paste is parsed (`CrossSel.paste`) into list items, checklists, headings, tables and code at the caret, in the same undo step. A one-line paste stays plain text. Code blocks and quotes take pastes as text.
5. **No trailing empty blocks.** Enter on empty paragraphs at the end of a note is not saved (`BlockDoc.withoutTrailingEmpty`); empty paragraphs anywhere else are kept exactly.
6. **Today's note opens ready to type.** The caret is placed in the body under the date heading and the keyboard is up (`BlockDoc.bodyCaret`).
7. **Selecting across a table.** A table inside a selection spanning blocks is lit over its cells (and so is a picture or board).
8. **A search hit shows its match.** Opening a result scrolls to the first match in the note (`SearchLogic.firstHit`) and lights it for a moment.

Not reproduced: the end handle of a selection ending inside a code block drawing one line low. On the emulator the handle sat on the bottom of the line the selection ends on, with and without a language label, so nothing was changed there.

## Still rough

- The Markdown mode is on the state-based field; the search box, the property fields and the sign-in/settings password fields still use the value-based `BasicTextField` or `OutlinedTextField`, which Compose also marks deprecated (they take no part in the note text).
- Invite links create an account (as the web does); accepting an invite into an existing account is not offered.
- The rating stars are spaced 48 dp apart for touch (34 dp in the side panel, where five 48 dp stars do not fit), so the row looks looser than the web's. An unrated row shows five outline stars and no "Not rated yet" line, as on the web.

## 0.8.0 notes (typed notes)

- Properties: not yet checked against a real long-press or screen reader; the rating stars announce as a group with
  "n of 5". Phone and tablet, light and dark were looked at on the emulator for the Book note, type picker, select
  editor and wide panel.
- Link properties pick from the notes already loaded in the app; a very large tree is searched client-side.

## 0.9.0 notes (saved views)

- Looked at on the emulator against a throwaway server with demo data (8 Books): phone and tablet, light and dark, the Views
  group in the Notes list, a card list, a table, the filter menu, the Rating condition sheet, and the "Edited" bar after adding a
  filter. Also seen on the emulator, second pass: save as new, rename, delete (with its confirmation), the Columns sheet, a
  date condition ("is before 30 days ago", 9 books became 4), a link condition (picker, then "Belongs to is Groceries"), changing
  the type chip, New Book from the view (opens typed as Book in Library), and every hold-+ choice (note, notebook, task).
  Not looked at: the offline line, Load more past 200 rows (the demo has 8 books; logic is unit-tested), TalkBack.
- Found by looking: ratings stored by the server as 5.0 drew no stars (parsed as an integer); fixed with a test. The empty
  state bar left a 48 dp gap under the filters on a saved, unedited view; now 12 dp.
- Views need a connection (there is no websocket on Android). They refetch on open, on pull-to-refresh and when the Notes
  list shows; a stale list is not pushed in from other devices while you stay on a screen.
- The table shows at 560 dp and wider, cards below it. On a tablet a view fills the width (the 380 dp list pane gives way) and a
  note opened from it replaces it, with Back to return. The web keeps a pane.
- The Tags column hides when no row has a tag. The filter editor is a sheet, not an inline popover. Saved views come from the
  server only (no local cache), so with no connection the Views group is dimmed and shows what was last loaded.
- Holding + on the Notes list offers New note, New notebook and New task (task goes to the Inbox). The web also offers Voice memo
  and Photo; Android does not here (it has its own share and capture paths).
- Layout is kept as raw JSON so unknown keys survive a save from here.

## 0.10.0 notes (board layout)

- **Not yet looked at on an emulator.** Ghost's disk filled up during the work, so only unit tests, the debug build and the minified
  release build (plus the dex check) ran. The emulator pass (phone light and dark, tablet, Move to menu, New Book from a column, a
  viewer's board) is still to do before shipping.
- The Table/Board switch sits in the top bar beside New and the view menu, as on the web. Phone columns are 85% of the width and
  scroll sideways with the hint ("Use ⋮ › Move to to change a book's status.") above them; wide screens put the columns side by
  side with the drag sentence below. There is no drag on Android: Move to is the only way to move a card.
- A board asks for 500 rows (a table 200). Moving a card writes the property over REST and refetches; a failed write puts the card
  back with a toast. Offline, the menus say "Needs a connection". Viewers get no card menu (role from the notes tree).

## Inline marks in the block editor (bold, italic, strike, code)

- Before: with no selection, B wrapped the whole word at the caret (and a second B stripped the whole word again, including what you
  had just typed), so there was no way to stop bolding or to bold only what you typed next. A selection wrapped its raw range, blanks
  included. The caret at the end of bold text sat on either side of the hidden `**`, so where typing went was a guess. Seen on the
  emulator before the change.
- Now (like Docs and Notes): a selection toggles exactly that range (all bold already: remove it; partly bold: bold all of it, merging
  runs; blanks at the ends stay outside so no `** word**`). A bare caret writes nothing: B arms the style for the next typed text and
  shows active, B again disarms it (also inside bold, where it ends the run at the caret). The caret at the end or start of a run rests
  outside it, so typing there is plain unless armed; the button shows what the next character will be. A blank typed while armed stays
  plain and joins the next word (`**ab cd**`). Typing `**word**` still converts on the closing marks. A toggle is one undo step.
  Link applies to the selection or the word at the caret. Same rules on the web would be a separate change (its toolbar inserts a
  pair at a bare caret).
- Model (changed after Justin's backspace bug: backspacing in bold left a literal `**`): each text block's field holds only the visible
  characters; bold, italic, strike, code and links are runs beside it (`data/StyledText.kt`, edits in `data/Marks.kt`). No marker is ever
  in the buffer, so no edit can unbalance one. Every keyboard change (type, backspace, delete, autocorrect or suggestion over a word,
  paste, selection delete) is located as a replaced range and the runs shift by offset; typed text takes the armed style, else the style
  inside the run, and a delete or word replace keeps the style of what it removed, so backspacing in bold stays bold and B stays lit.
  Empty runs vanish. Markdown is read at load and written at save; an untouched block saves its original text byte for byte, an edited
  one is written canonically (`**`, `_`, `~~`, backticks, `**_x_**` for both), adjacent runs merged. Typed `**word**` and pasted
  Markdown become runs at once. Tapping a link opens an edit sheet (change address, remove). Limit: the tokenizer has no escapes, so a
  literal marker pair cannot be written as text.
- Seen on the emulator (fake server): arm B, "hello", two backspaces, "p!" saved `**Help!**` with no asterisks and B lit (before:
  `**Help!` unbalanced); a free-typing session with B/I, backspaces, typo fixes and a keyboard suggestion tap saved e.g.
  `**milk and eggs**`, `_realy fast_`, `**bold _wow_**`, `**pool**`, no asterisk visible in any screenshot.
## Tables and Kanban boards in the block editor (0.18.0)

Justin: "Can't edit tables. Don't see kanban boards as an option." Both are now native in the rich editor.

- **Kanban Board** is in the "/" menu (after Table; "board", "kanban", "columns" find it) and the format bar has Insert table and Insert
  kanban board buttons. It writes the web's starter (`SlashMenu.BOARD`, kanban.ts `template`) at the web's position
  (`SlashMenu.insertBlock`, same as blockWidget.ts `insertBlock`), shows as a live board at once and opens its first card for typing.
  `SlashMenuTest` compares the bytes with the web's rule for five note shapes.
- **Tables are editable.** A GFM table is a native grid (`ui/TableEditor.kt`, `data/Tables.kt`): tap a cell and type, inline bold /
  italic / strike / code / links use the same span model as text blocks (the bar's marks work on a selection in a cell), Enter or Next
  goes to the next cell (then the next row, then a new row), the grid scrolls sideways, every cell is at least 48 dp tall. A + below
  adds a row, a + at the right adds a column; a strip under the table (when a cell has focus) has Row above / below, Column left /
  right, Delete row, Delete column, Delete table. Alignment markers (`:---:`) survive every edit.
- **Bytes.** Written as the web writes (`| a | b |`, empty cell `|  |`, `| --- |`), `|` in a cell escaped as `\|`. A line whose cells
  did not change is written exactly as it was, so a table nobody changed, or changed and changed back, is byte for byte the same
  (`TablesTest`). Not done: pipes are not padded into aligned columns (the web does not either); armed bold with no selection inside
  a cell; moving rows or columns; drag to resize.

## Notes as a notebook tree
- Notes opens as one scrolling tree (default; "Show as list" in the account menu returns to the one-notebook-at-a-time drill-down, "Open as page"
  in a notebook's long-press opens that notebook there). Notebooks nest to any depth with a chevron that turns (`Motion` fast tween), 22 dp per
  level and a faint guide line under each parent's chevron; your loose top-level notes sit after the notebooks. Rows are at least 48 dp; a tap on a
  notebook toggles it, remembers it as "last tapped" (tinted) and ticks a haptic on open; a tap on a note opens it.
- No lazy loading: `GET /api/tree` already returns every notebook and note, so children are in memory and there is no spinner row to cache.
- Open notebooks, sort (Name or Modified) and the list/tree choice persist in `UiPrefs`. Name sort is case-blind with notebooks before notes;
  Modified is newest first (a notebook by its newest note) with pinned notes first. Footer reads "N files, M folders".
- Bottom strip: New note and New notebook (both inside the last-tapped notebook, else top level), Sort, Collapse all. Long-press a notebook:
  New note, New notebook, Open as page, Export, Move, Rename, Share, Trash; a note keeps its Pin/Move/Share/Trash sheet. Pull to refresh, the
  offline line, the Search entry, Today and the Views group are unchanged. Notebooks have no emoji icon in the API, so none is drawn.
- Logic is `data/NotebookTree.kt` (flatten, sort, footer), unit-tested in `NotebookTreeTest` and `UiPrefsTest`; `scripts/mock-gnotes.py` now
  serves 3-level nested notebooks, loose notes and 50 notes.
- Checked: `testDebugUnitTest` and `assembleDebug` pass on the build host. On a throwaway emulator against `scripts/mock-gnotes.py`
  (50 notes, notebooks three levels deep, loose root notes) the tree collapsed, opened to three levels with guide lines, the notebook
  long-press sheet, a restart that kept the open notebooks, and font scale 1.3 (rows stay 48 dp and nothing clips) were all looked at in OLED.
  The app has no light theme (Adwaita is the other dark one), so "light" is the Adwaita screenshot. Not exercised on the emulator:
  sort, collapse all and the haptic tick (the sort and flatten logic is unit-tested).

## Offline cache (0.21.0)

`data/OfflineCache.kt` keeps the notebook tree (`tree.json`) and, per opened note, its last-fetched text, version and properties (`notes/<id>.json`)
in the app's private files, newest 200 opened (file times order them). `TreeRepository` fills it from every answer it gets (tree, note read, save,
type/property change) and shows it on a cold start before asking the server; an unreachable refresh with a copy on screen shows no toast (the offline
line says it). `NoteEditor` opens from the copy at once (`cached`), then refreshes: a clean note takes the server's text, a note typed on meanwhile keeps
its text *and* the copy's version as a pair, so the save is diffed against the text it was written on and the server merges (same path as every online
edit; offline saves keep retrying every 4 s). A save refused with 400 ("a version this note never had", e.g. a rebuilt server) is rebased here with
`TextMerge` against the server's current note, once, and retried. Conflicts are therefore merged, never overwritten: both sides' edits stay.
The copy is bound to server + user, wiped on sign-out (explicit or a 401), after which late writes are ignored, and is not in backups.
Not done: typing that was never sent is still only in memory (as before): killing the app while offline loses it; the tree is rewritten whole on each refresh.
Tests: `OfflineCacheTest` (cap, eviction order, wipe, other user, damaged files, offline open + edit + reconnect with no second table, rebuilt server, typing during refresh).
