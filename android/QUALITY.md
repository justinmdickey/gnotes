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

## Still rough

- There is no offline line under the header.
- Invite links create an account (as the web does); accepting an invite into an existing account is not offered.
- The rating stars are spaced 48 dp apart for touch (34 dp in the side panel, where five 48 dp stars do not fit), so the row looks looser than the web's. An unrated row shows five outline stars and no "Not rated yet" line, as on the web.
- The rich editor uses the state-based text field. "Edit as Markdown" still uses the value-based one with a visual
  transformation, which the current Compose release marks deprecated.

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
