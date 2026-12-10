# Android / web parity

What the web app (`web/src/*.svelte`, `web/src/lib`, `server/src`) does, whether the Android app does it, and how. Statuses: **done**,
**partial** (works, narrower than the web), **not done** (with the reason). The last column says where it lives on Android.

## How the app talks to the server

The web app uses the server's own routes (`/api/*`) with a session cookie, and note *text* over a Loro websocket. The v0.1 Android app
used only `/api/v1` with an API key. `/api/v1` can't reach tags, history, sharing, trash, pinning, tasks toggling or the AI routes ("Keys
can't reach your account, sharing or admin settings"), so the app now keeps **two credentials from one sign-in**: the API key (note text,
`/api/v1`) and the session cookie (everything else). Both are Keystore-sealed. A v0.1 install has no cookie and is asked to sign in once
more. The server was not changed.

## Live collaboration: what blocks it

Not feasible in this session, so the app stays on REST with `version` merging (a save sends the version it was based on and the server
merges anything written since, exactly as two people typing are merged) plus a short poll while a note is open and has no unsaved edits.
Findings:

- Loro publishes no Kotlin or JVM bindings. Its FFI crate (`loro-ffi`, UniFFI) lists Swift, Python, React Native, C# and Go
  consumers; Kotlin could be generated from it, but it ships no Android artifact.
- Using it means cross-compiling `loro-ffi` (or a small JNI crate around the `loro` crate the server uses) for four Android ABIs with the
  NDK, shipping the `.so` files plus JNA, and teaching the CI image (`ci/Dockerfile`) a Rust + NDK toolchain. The CI image today has
  neither, and committing prebuilt binaries to a public repo is not acceptable.
- The protocol itself (`docs/DESIGN.md`, "Websocket protocol") is simple frames of Loro updates, so once a binding exists the rest is
  small: a `/api/ws` client in OkHttp (the session cookie is sent; OkHttp sends no `Origin`, which the server allows), a `LoroDoc` per open
  note, a `TextWatcher` diff into `LoroText.update`, and presence frames for remote cursors.
- Not faked: no "live" badge, no cursors. Edits from the web reach the phone within a few seconds through the poll, and the phone's edits
  reach the web as soon as the debounced save lands (the server writes through the note's live room, so web viewers see it as it happens).

## Table

(Final statuses are filled in at the end of the work; "planned" rows are not built yet.)

### Navigation and lists

| Web feature | Android | Status |
| --- | --- | --- |
| Bottom tab bar (Notes, Tasks, Scribe/Search, Shared) | Tabs, each with its own back stack | done (the third tab is Scribe when the server has it, else Search) |
| Nested notebook sidebar / breadcrumbs | Notebook lists with crumbs; tablet: navigation rail + list-detail | done |
| Recent (bucketed by day) | Recent screen, grouped like the web | done |
| Today daily note | Notes row; Settings > Today notebook, or the launcher shortcut and widget | done (shortcut and widget built, on-screen check pending) |
| Pinned notes | Pin / unpin, pinned group | done |
| Row actions (pin, move, share, rename, export, trash) | Swipe actions and long-press sheet | done |
| Move dialog (notes and notebooks) | Move sheet with notebook tree | done |
| New / rename / delete notebook | Dialogs and menu | done |
| Export notebook as zip | Saved through the system file picker | done (built, unit-tested; picker not seen on screen) |
| Search (words) | Search screen, snippets with highlighted words | done |
| Search by meaning | Meaning toggle when the server has semantic search | done (unit-tested; demo server has no semantic search, not seen live) |
| Tags list and tag pages | Tags screen, `#tag` chips on a note | done |
| Linked From (backlinks) | Note menu sheet | done (seen on screen) |
| Note history with restore | Note menu sheet | done |
| Trash: list, restore, delete forever, empty | Trash screen; moving to trash never asks, it shows a toast with Undo | done |

## Editor

| Web feature | Android | Status |
| --- | --- | --- |
| Markdown editing | Existing plain editor with highlighting | done |
| Format bar (bold, italic, strike, code, headings, lists, quote, checklist) | Keyboard-top format bar | done (Title, Heading, Subheading, Body, styles, lists, due date, quote, indent) |
| Checklists (tap to tick, Enter continues the list) | Tap the box; list continuation | done (verified on emulator) |
| Fenced code blocks | Monospace tinted lines | done |
| Web links and `[[wiki links]]` | Styled; open from the format bar; `[[` suggests titles | done (styled; Open chip; [[ suggests titles) |
| Embeds (photos, files via `att:`) | Attachment strip under the note | planned |
| Tables | Drawn as text only (no grid editor) | planned |
| Kanban boards | Not drawn; cards still show in Tasks | planned |
| Slash menu | Format bar covers its text styles and adds | planned |
| Emoji by name | Android keyboard emoji | planned |
| Drag handles | Not on a phone | planned |
| Undo / redo | System text field undo | planned |
| Live collaborative editing + remote cursors | See "Live collaboration" above | not done: poll every 8 s while a note is open and clean (done); blocker documented above |
| Who wrote what (blame bars) | Needs Loro peers | planned |
| Offline editing | Not done, see above | planned |

## Tasks and reminders

| Web feature | Android | Status |
| --- | --- | --- |
| Tasks tab (up next, sections per notebook, scope chips, search, done) | Tasks screen | done (Up next, a section per notebook, scope chips remembered per device, Show done) |
| Tick / untick with undo | Checkbox with undo snackbar | done |
| New task to Inbox (date, time, repeat) | FAB sheet with date and time pickers | done |
| Due date on a line in a note | "Due" button on the format bar | done |
| Repeating tasks | Server moves the date; shown as a repeat chip | done |
| Reminders (Web Push on the web) | Local notifications (AlarmManager + WorkManager), Done and Snooze actions | done (verified on emulator: alarm fired, Done ticked the task on the server) |
| Hide a note's checkboxes from Tasks | Note menu | planned |

## AI

| Web feature | Android | Status |
| --- | --- | --- |
| Scribe / Ask chat with citations and Undo of its actions | Scribe tab | done (seen live against a mock AI) |
| Find (search by meaning from Ask) | Scribe tab | done (Find icon in the Scribe header) |
| Summary | Note menu | done (seen live) |
| Tidy Up (preview and apply) | Note menu | done (seen live: already-tidy message) |
| Edit with AI (instruction, preview) | Note menu | done (seen live: preview, Apply updates the note) |
| AI Prompt block | Note menu: "Write with AI" at the cursor | done (unit-tested; not seen live) |
| Scribe access setting | Settings > Account | built, on-screen check pending |

## Media

| Web feature | Android | Status |
| --- | --- | --- |
| Photo attach | System photo picker (no in-app camera) | done (seen live; scaled to JPEG like the web) |
| Photo text (OCR) | Tap the tile in the attachment strip | done (seen live against a mock) |
| Voice memo with transcript | Recorder sheet, uploaded then transcribed | done (seen live; transcribed after recording) |
| Live transcript while recording | Needs the server's realtime websocket; transcribed after recording instead | planned |
| Files (PDF etc.) as chips | Attachment strip, Open hands the downloaded file to another app | done (seen live: opened in the Photos viewer) |

## Sharing

| Web feature | Android | Status |
| --- | --- | --- |
| Share dialog (people picker, roles, remove) | Share sheet | done (people list not seen with a second user: the demo has one) |
| Shared tab | Shared screen | done |
| Invites (create link, unused list, revoke) | Share sheet, Settings > Pending invites | partial (list and revoke built, on-screen check pending) |
| Join an invite link | Open `.../join/<token>` in the app | done |

## Settings and admin

| Web feature | Android | Status |
| --- | --- | --- |
| Account (name, password, sign out others) | Settings > Account, Devices | done (seen on screen) |
| API keys (list, create, revoke) | Settings > API keys | done, with scope (read, add, write) and one-notebook limit; the app's own key is marked "This device" and is revoked on sign-out |
| Import markdown / zip / Evernote | Settings, file picker | built, on-screen check pending |
| People (admin: make admin, disable, reset password, add) | Settings | built, on-screen check pending |
| AI Services (ServiceForm: url, model, key, test) | Settings | built, on-screen check pending |
| Notifications settings | Settings > Reminders opens the Android notification settings | done |

## Native extras (Android only)

| Web feature | Android | Status |
| --- | --- | --- |
| Predictive back, edge to edge | Manifest opt-in | done (opt-in and enableEdgeToEdge already present) |
| Material You colour option (gnotes accent by default) | Settings > Appearance > Use wallpaper colors | done (Android 12+; off by default, changes only the blue) |
| Share text or images into Gnotes as a new note | System share sheet target | built, on-screen check pending |
| App shortcuts (New note, Today) | Launcher shortcuts | built, on-screen check pending |
| Home-screen widget (New note, Today buttons) | Glance widget | built, on-screen check pending |
| In-app updater | Existing | done |

## Things that are web-only on purpose

- Web Push (service worker, VAPID subscription): replaced by local notifications, see Reminders above.
- Offline copies of every note (IndexedDB Loro snapshots): needs the Loro doc; the Android app is online-only and keeps the last
  tree and tasks in memory for a session, not on disk.
- Desktop keyboard shortcuts, drag handles, hover menus.

## Typed notes (0.8.0)

| Feature | Web | Android |
|---|---|---|
| Type chip, picker, remove type | Yes | done (sheet; "Add starter types"; notebook default type checkbox) |
| Properties block (collapsed summary, grid) | Yes | done, per-device open state |
| 340 dp side panel at 1040 dp and wider | Yes | done |
| Editors: text, number, choice, date, rating, link | Yes | done |
| Linked by property | Yes | done (read, opens the note) |
| Hide from Tasks, Clear done (note menu) | Yes | done |
| Round due label, written dates in list previews | Yes | done |
| Toast pushes the + button up | Yes | done |
| Add property under the grid (own types) | Yes | done |
| Hold-+ menu | Yes | partial (New note, New notebook, New task; no Voice memo or Photo) |
| Join invite link (`/join/<token>` opens the app; creates the account) | Yes | done |
| [[ suggestions | Yes | done (chips above the format bar) |

## Saved views (0.9.0)

| Feature | Web | Android |
|---|---|---|
| Views group in the Notes list with counts | Yes | done (refetched on open, no live push) |
| View screen: name, count line, "Type is" chip | Yes | done (seen live) |
| Filter chips: add, change, remove, same operators and words | Yes | done (seen: rating, date and link filters) |
| Sort menu (one key, words by kind) | Yes | partial (one key; the web allows two, kept if already saved) |
| "Not saved yet" / "Edited" bar, Save view, Save as new | Yes | done (seen live) |
| Rename, Delete view, Columns | Yes | done (seen live) |
| New <Type> from a view | Yes | done (seen live: opens typed as Book) |
| Table on wide screens, cards on narrow | Yes | done (seen live on phone and tablet) |
| Lenient run of a view whose property was removed | Yes | done ("ignored" note; not seen live) |
| Live refresh from other devices | Yes | not done (no websocket on Android) |
| Table / Board switch (top bar, as the web; Board dimmed when the type has no Choice property) | Yes | done (not yet seen on an emulator) |
| Board: a column per option with its pill and count, "No <property>" only when needed, cards with title, dim line and stars | Yes | done (unit-tested; not yet seen on an emulator) |
| Board: Group by chip, up to 500 rows, "Nothing to Group By" when the property is gone | Yes | done (not yet seen on an emulator) |
| Board: move a card with ⋮ › Move to <option>; it moves at once and snaps back with a toast on failure | Yes (also drag on wide screens) | done (unit-tested; not yet seen on an emulator; no drag on Android) |
| Board: New <Type> at the foot of each column, typed with that value set | Yes | done (unit-tested; not yet seen on an emulator) |
| Board: no move controls for viewers (role from the notes tree) | Yes | done (unit-tested; not yet seen on an emulator) |
| Board edits and New <Type> need a connection | Yes | done (not yet seen on an emulator) |
