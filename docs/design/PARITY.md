# Parity: web, Linux (GTK) and Android

Verified against the code on main on 2026-12-12 (greps of `web/src`, `gtk/src`, `android/app/src/main`); updated 2026-12-12 when Android 0.10.0 merged the editor fixes and the board.

The ledger of DESIGN-SYSTEM.md section 8: one row per feature, one column per client. A feature is not finished until its row is filled in for all three. States: **✓** built, **partial** (what is missing), **planned**, **n/a** (does not make sense on that client). Android-only notes, the Android architecture and its blockers are in `android/docs/PARITY.md`.


## Navigation and lists

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Notebook tree, breadcrumbs, move notes and notebooks | ✓ | ✓ (drag and drop in the sidebar) | ✓ (move sheet; tablet rail + list-detail) |
| Recent grouped by day | ✓ | ✓ | ✓ |
| Today (daily note) | ✓ | ✓ | ✓ (also launcher shortcut and widget) |
| Pin / Unpin, Pinned group | ✓ | ✓ | ✓ |
| Row actions menu | ✓ (right-click, long-press) | ✓ (right-click, long-press) | ✓ (swipe, long-press sheet) |
| New / rename / delete notebook | ✓ | ✓ | ✓ |
| Tags page, a tag's notes | ✓ | ✓ (not on notes kept on this computer) | ✓ |
| Linked From (backlinks) | ✓ | ✓ (note menu) | ✓ (note menu sheet) |
| Trash: restore, delete forever, empty | ✓ | ✓ | ✓ (toast with Undo instead of a confirm) |
| Hold-+ / capture menu | ✓ (hold + offers Task, Voice Memo, Photo) | n/a (New Note button; mic and Add Photo live in the note's format bar) | partial (hold + offers New note, New notebook, New task; no Voice memo or Photo, which are in the note) |

## Editor

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Markdown editing with live styling | ✓ | ✓ | partial (plain editor with highlighting; a drawn reading view when not editing) |
| Format bar (text styles, lists, quote, checklist, due date) | ✓ | ✓ | ✓ (keyboard-top bar) |
| Checklists: tick, Enter continues | ✓ | ✓ | ✓ |
| Fenced code blocks, syntax colours | ✓ | ✓ | partial (monospace card; no syntax colours) |
| Drawn `---` rule, round checkboxes, heading scale from tokens | ✓ | ✓ | ✓ (reading view) |
| Links, `[[wiki links]]`, `[[` suggestions | ✓ | ✓ | ✓ (suggestion chips above the format bar) |
| Embeds: photos, voice memos, files via `att:` | ✓ | ✓ | ✓ (drawn in the reading view, strip under the text while editing; files open in another app) |
| Tables | ✓ (grid editor) | ✓ (grid editor) | partial (drawn read-only in the reading view; edited as text) |
| Kanban blocks (```kanban) | ✓ | ✓ | ✓ (board in reading view and editor; tick, add, edit, move via long-press menu, add/rename column; no drag) |
| Slash menu | ✓ | ✓ | ✓ (`data/SlashMenu.kt`, `SlashMenuTest`) |
| Slash menu: Divider, Today's Date | ✓ | planned | planned |
| Emoji by name | ✓ | ✓ | n/a (system keyboard emoji) |
| Drag handles | ✓ | planned | n/a (not on a phone) |
| Undo / redo | ✓ | ✓ | ✓ (`data/UndoStack.kt` at `ui/BlockEditor.kt:823-824`) |
| Who wrote what (blame bars) | ✓ | ✓ | planned (needs Loro peers) |
| Hide from Tasks / Clear Done (note menu) | ✓ | ✓ | ✓ |
| Typing survives a save that raced another writer; honest "save refused" status | ✓ (Loro merge) | ✓ (Loro merge) | ✓ (0.10.0; REST text merge) |

## Typed notes and properties

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Type chip, picker, remove type, starter types | ✓ | ✓ | ✓ |
| Properties grid (collapsed summary, grid) | ✓ | ✓ | ✓ (per-device open state) |
| Side panel on wide screens | ✓ | ✓ | ✓ (340 dp at 1040 dp and wider) |
| Editors: text, number, choice, date, rating, link | ✓ | ✓ | ✓ |
| Date range property (start and finish, either may be empty; two-month picker / calendar popover / Material range picker; views sort and filter each end) | ✓ | ✓ | ✓ |
| Add property under the grid (own types) | ✓ | ✓ | ✓ |
| Link properties and Linked by Property | ✓ | ✓ (reverse list under the text, or in the panel) | ✓ (read, opens the note) |
| Notebook default type | ✓ | ✓ | ✓ |
| Typed front matter on import | ✓ | ✓ (server side) | ✓ (server side) |

## Saved views

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Views group in the Notes list with counts | ✓ | ✓ | ✓ (refetched on open) |
| View screen: name, count line, "Type is" chip | ✓ | ✓ | ✓ |
| Filter chips: add, change, remove, same operators and words | ✓ | ✓ | ✓ |
| Sort menu | ✓ (one key; "Newest edit first" default) | ✓ (one key) | ✓ (one key) |
| Columns picker | ✓ | ✓ | ✓ |
| Table on wide screens, cards on narrow | ✓ | ✓ | ✓ |
| Board layout: group by a choice property, column per option | ✓ | ✓ | ✓ (0.10.0; Table/Board switch, Group by chip, up to 500 rows) |
| Board: move a card to another column | ✓ (drag) | ✓ (drag on a wide pane, card menu on a narrow one) | ✓ (0.10.0; card menu "Move to", no drag) |
| Board: New <Type> at the foot of a column | ✓ | ✓ | ✓ (0.10.0) |
| Board: viewers get no move controls | ✓ | ✓ | ✓ (0.10.0) |
| "Not saved yet" / "Edited" bar, Save view, Save as new | ✓ | ✓ | ✓ |
| Rename, Delete view | ✓ | ✓ | ✓ |
| New <Type> from a view | ✓ | ✓ | ✓ |
| Lenient run of a view whose property was removed | ✓ | ✓ | ✓ |
| Live refresh from other devices | ✓ | ✓ | planned (no websocket on Android) |

## Tasks and reminders

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Tasks list: Up next, sections per notebook, scope chips, show done | ✓ | ✓ | ✓ |
| Tick / untick with undo | ✓ | ✓ | ✓ |
| New task to Inbox (date, time, repeat) | ✓ | ✓ (Ctrl+T) | ✓ |
| Repeating tasks | ✓ | ✓ | ✓ |
| Reminders | ✓ (Web Push and in-app card) | ✓ (dialog and desktop notification) | ✓ (local notifications with Done and Snooze) |
| Tasks while offline | partial (ticking works for notes kept on the device; adding says "can't be added offline yet") | partial (neither ticking nor adding works offline) | n/a (online only) |

## Search and AI

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Search by words, highlighted snippets | ✓ | ✓ (also searches notes kept on this computer) | ✓ |
| Search by meaning | ✓ (via Scribe) | partial (API call exists, no search toggle; Scribe only) | ✓ (Meaning toggle in Search) |
| Scribe chat with citations and Undo | ✓ | ✓ | ✓ |
| Summary | ✓ | ✓ | ✓ |
| Tidy Up, Edit with AI, AI Prompt | ✓ | ✓ | ✓ |
| AI failures say what happened (offline, unreachable, timeout, rate limit, bad key, the service's own message) and offer Try Again | ✓ | ✓ | ✓ |
| Photo text (OCR) | ✓ | ✓ (Get Text) | ✓ |
| Voice memo, transcript after recording | ✓ | ✓ | ✓ |
| Live transcript while recording | ✓ | ✓ | planned (needs the realtime websocket) |

## Sharing and roles

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Share dialog: people, roles (owner/editor/viewer), remove | ✓ | ✓ | ✓ |
| Shared with you (list, shared notebooks) | ✓ | ✓ | ✓ |
| Invites: create link, pending list, revoke | ✓ | ✓ | ✓ |
| Join an invite link | ✓ | ✓ | ✓ (`/join/<token>` opens the app) |
| Role-aware UI (viewers cannot edit) | ✓ | ✓ | ✓ |

## Live collaboration, offline, connection

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Live co-editing over the Loro websocket | ✓ | ✓ | n/a on this architecture (REST with `version` merge plus a short poll while a note is open and clean; blockers in `android/docs/PARITY.md`) |
| Remote cursors / presence | ✓ | ✓ | planned (needs Loro) |
| Offline editing, offline copies of notes | ✓ (IndexedDB per account) | ✓ (copies kept on this computer; notes made offline sync later) | partial (notes opened before open offline and typing is retried; no queue for notes made offline) |
| Notes kept only on this computer (no server) | n/a | ✓ | n/a |
| Connection status | partial (an "Offline" bar on phone widths) | ✓ (Offline banner in the sidebar) | ✓ (`data/SyncMonitor.kt:40-49`, `ui/Ui.kt:66-80`) |

## History, import and export

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| History: versions, preview, Restore This Version | ✓ | ✓ | ✓ |
| Import markdown / zip / Evernote | ✓ | ✓ (also drop files on the window) | ✓ |
| Export a notebook as zip | ✓ | ✓ (system file picker) | ✓ (system file picker) |

## Settings and admin

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Account (name, password), sign out other devices | ✓ | ✓ | ✓ |
| API keys (list, create, revoke, scopes) | ✓ | ✓ | ✓ (the app's own key is marked "This device") |
| People (admin) | ✓ | ✓ | ✓ |
| AI services (url, model, key; tested before saving) | ✓ | ✓ | ✓ |
| Sign In / Sign Out wording, Trash toast wording | ✓ | ✓ | ✓ |

## Native extras

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| Share text or images into gnotes as a new note | n/a | n/a | ✓ |
| Launcher shortcuts, home-screen widget | n/a | n/a | ✓ |
| Update section at the end of Settings | version only (the server updates it) | checks, links to the release | checks, downloads, installs |
| Wallpaper (Material You) colours | n/a | n/a | ✓ (off by default) |

## Polish and feedback

| Feature | Web | Linux (GTK) | Android |
|---|---|---|---|
| New note opens before the server answers | ✓ | ✓ | ✓ |
| Trash and pin show at once, roll back on failure | ✓ | partial (trash optimistic; pin not) | ✓ |
| Save state shown in the note | ✓ | ✓ (title subtitle) | ✓ |
| Find inside the open note (Ctrl+F) | ✓ | ✓ | planned (the global search scrolls to a hit; no in-note find bar) |
| Tab / Shift+Tab and Ctrl shortcuts for format and indent | ✓ | ✓ | ✓ (hardware keyboard, `data/KeyMap.kt`) |
| Paste a link over selected text | ✓ | ✓ | ✓ |
| Paste from a web page keeps formatting (HTML to Markdown) | ✓ (Shift+Ctrl+V pastes plain) | planned | planned |
| Quick open (Ctrl+K) | ✓ | partial (opens Search) | partial (Ctrl+K opens Search) |
| Keyboard shortcut list | ✓ | ✓ | planned |
| Row dates follow the same relative rules | ✓ (`lib/when.ts`) | ✓ | ✓ (`NoteGroups.whenLabel`) |
| Motion tokens (one set of durations and curves) | ✓ | partial (CSS tokens only) | ✓ (`GnotesTokens.Motion`) |
| Arrow keys and focus return in menus | ✓ | n/a (toolkit menus) | n/a |
| Tab title follows the open note | ✓ | n/a | n/a |
