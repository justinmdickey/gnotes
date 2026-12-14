# Premium UX review: web, Linux (GTK) and Android

December 2026. Read against the code on `main`. The bar is Notion, Bear, Craft, Apple Notes and Evernote: does it feel smooth, seamless and expensive, and do the three apps feel like one product.

How this was done: by reading the source. No app was run, nothing was measured, and the only picture looked at was `docs/screenshots/desktop.png` (October). Every finding cites the code it rests on. What could not be judged this way is listed at the end.

Severity: **blocks-premium** (a user of Notion or Bear would notice in the first minute), **noticeable** (felt within a day), **nicety**.

## Verdict

The foundation is better than most hobby note apps and better than some commercial ones: one token file feeding three clients, live co-editing, real offline on web and GTK, block drag, Undo toasts everywhere, reduced-motion support, plain-English copy. What it lacks is the last layer that makes an app feel expensive, and that layer is missing in a different place on each client, which is also why the three do not yet feel like one product.

- **Web** looks the part but has no keyboard layer at all (no quick open, no new-note key, Tab does not indent a list), never tells you a note is saved, shows a blank page, then a spinner, then a wrong "No Notes Yet" on a cold start, and waits for the server before a new note, a trash or a pin shows.
- **GTK** has the keyboard layer the web lacks, but the same gaps in the editor (no Tab indent, no find in a note, no save state, paste drops formatting) and it waits for the server on New Note and Move to Trash.
- **Android** is the most polished in feedback (instant new note, save ring and tick, offline line, haptics, friendly errors) and the weakest in motion inside a screen (lists snap, nothing animates when rows come and go) and in hardware-keyboard support.

Fixing roughly the first fifteen issues in the companion issue list moves all three from "well made" to "premium". None needs a redesign.

## Parity matrix: the things that make an app feel premium

`docs/design/PARITY.md` is the feature ledger and is mostly right. This table covers the polish layer it does not track, plus the rows where the ledger is out of date. States: **yes**, **partial**, **no**.

| Feature | Web | GTK | Android |
|---|---|---|---|
| New note opens before the server answers | no: `web/src/lib/store.svelte.ts:105-112` awaits `api.createNote` | no: `gtk/src/ui/store.rs:583` awaits, placeholder only added at 598-600 | yes: `android/.../ui/Ops.kt:72-80` |
| Trash / pin show at once, roll back on failure | no: `store.svelte.ts:521-531`, `web/src/RowMenu.svelte:45`, `web/src/Editor.svelte:539-546` | no: `gtk/src/ui/dialogs.rs:296-315` | partial: row leaves only after the server answers (`data/TreeRepository.kt:77-81`); pin does a full tree refetch (`Ops.kt:29-31`, `TreeRepository.kt:92`) |
| Save state shown in the note | no (only "Connected" in the sidebar footer, `web/src/Sidebar.svelte:435-438`) | no (`gtk/src/ui/editor.rs:1085-1098` sets title and path only) | yes: ring, tick, reason (`ui/NoteScreen.kt:214-221`) |
| Offline indicator | partial: bar on phone widths, footer text on desktop; appears the instant the socket drops (`web/src/lib/sync.ts:100-107`) | yes: banner (`gtk/src/ui/sidebar.rs:226`) | yes: line under every header with a count (`data/SyncMonitor.kt:40-49`, `ui/Ui.kt:66-80`) |
| Friendly error text | no: raw `statusText` or empty string reaches toasts (`web/src/lib/api.ts:433-443`) | partial: `gtk/src/api.rs:568-575` prints the transport error in brackets | yes: `data/Errors.kt:9-28` |
| Lists do not flash a wrong empty state while loading | no: `web/src/NoteList.svelte:446-474` | yes (stacks with a "loading" child, `gtk/src/ui/lists.rs:244`) | yes (`ui/NotesScreens.kt:136-137`) |
| Search shows "No Results" only after the answer | no: `NoteList.svelte:449-454`, `web/src/lib/search.svelte.ts:41-69` has no pending flag | yes: generation counter, `lists.rs:341-360` | yes: `ui/SearchScreen.kt:89-94` |
| Quick open (type a title, Enter) | no | partial: Ctrl+K opens the Search page (`gtk/src/ui/window.rs:334`) | partial: Search tab or icon |
| Global shortcuts (new note, new task, search, settings) | no: none in `web/src/App.svelte` | yes: `window.rs:331-336` | no hardware-key shortcuts outside the editor |
| Shortcut help | no | yes: `window.rs:540-577` | no |
| Formatting shortcuts (bold, italic, styles) | yes: `web/src/lib/format.ts:114-125` | yes: `editor.rs:1776-1792` | no: only Ctrl+A/C/X/V and Escape (`ui/SelectionUi.kt:93-103`) |
| Tab / Shift+Tab indents a list item | no (not in `format.ts`, not in `Editor.svelte:607-647`) | no (`editor.rs:1757-1800` has no Tab case) | partial: indent buttons exist (`ui/BlockEditor.kt:345-347`), no Tab key |
| Find inside the open note | no (CodeMirror draws only visible lines, so the browser's find misses text) | no (Ctrl+F is global search) | partial: a search hit scrolls to its words (`ui/NoteScreen.kt:172`), no find bar |
| Paste a link over selected text makes a link | no (`Editor.svelte:873-896` handles files only) | no (`editor.rs:1697-1705` handles pictures only) | no |
| Paste keeps formatting from a web page or doc | no | no | partial: pasted Markdown lines become blocks (`data/CrossSel.kt:157-161`); HTML is not read |
| Slash menu | yes: `web/src/lib/slash.ts:77-99` | yes | yes: `data/SlashMenu.kt` (the ledger still says "planned") |
| Block drag to reorder | yes: `web/src/lib/dragHandles.ts` | no | n/a |
| Undo / redo | yes (Loro) | yes | yes (`data/UndoStack.kt`; the ledger says n/a) |
| Opens notes offline | yes | yes | yes, for notes opened before (`data/TreeRepository.kt:40,57`; the ledger says "planned") |
| Row dates as "3:05 PM / Yesterday / Oct 3 / Oct 3, 2025" (design system 7.4) | no: numeric `toLocaleDateString()` (`NoteList.svelte:254-258`, `web/src/Tags.svelte:46-50`) | yes: `lists.rs:76-83` | no: numeric short date "12/1/26" (`data/NoteGroups.kt:35-39`, pinned by `NoteGroupsTest.kt:32`) |
| Motion from tokens | partial: CSS uses `--fast` / `--slide`, JS transitions hard-code 120-340 ms (`web/src/lib/ui.svelte.ts:64-106`) | system (libadwaita) | partial: screen changes use tokens (`ui/Motion.kt:20-28`); the offline line, toast lift and tab bar do not (`Ui.kt:70`, `GnotesRoot.kt:310`, `GnotesRoot.kt:143,152`) |
| Rows animate when added, removed or reordered | yes: slide 200 ms (`NoteList.svelte:439-475`) | no | no: `items(...)` without `animateItem` (`ui/NotesScreens.kt:170-186`) |
| Linked From (backlinks) | yes | no (ledger: planned) | yes |
| Export a notebook | yes | no (ledger: planned) | yes |
| Haptics | n/a | n/a | yes: `ui/Haptics.kt` |
| Window / tab title follows the note | no (`document.title` is never set) | yes: `editor.rs:1088-1089` | n/a |

## Cross-app consistency

**Names and capitals.** The rule (design system 7.2: Title Case on web and GTK, sentence case on Android) is followed in everything read. Android's note menu keeps the shared order (`NoteScreen.kt:228-262`), GTK's ends Pin, Move to…, Move to Trash like the web's (`editor.rs:1062-1076`). No new naming drift found beyond what `docs/design/DIVERGENCES.md` already lists.

**Where the note's actions live.** This is the biggest structural difference. Web puts up to twelve actions in a floating speed dial, on desktop too (`Editor.svelte:493-516`, `1061-1063`); GTK and Android use a header menu. A twelve-item speed dial is the one web pattern that reads as "phone app stretched onto a desktop". Recommendation: on widths above 700 px the web uses a header ⋮ menu through the existing `Menu.svelte`, same order as GTK; the dial stays for phones.

**Shortcuts.** GTK defines them; the web has none outside the editor; Android has none for a hardware keyboard. They should be one table, shown by the same "Keyboard Shortcuts" list on web and GTK. Proposed, keeping GTK's existing keys:

| Action | Keys |
|---|---|
| New note | Ctrl+N (web also Alt+N, because a browser tab keeps Ctrl+N) |
| New notebook | Ctrl+Shift+N |
| New task | Ctrl+T (web also Alt+T) |
| Quick open / search | Ctrl+K |
| Find in this note | Ctrl+F while a note has focus |
| Search all notes | Ctrl+Shift+F (and Ctrl+F when no note has focus) |
| Settings / Preferences | Ctrl+, |
| Keyboard shortcuts | Ctrl+? |
| Indent / outdent list item | Tab / Shift+Tab |
| Editing | as `web/src/lib/format.ts:114-125` and `gtk/src/ui/editor.rs:1776-1792`, which already agree |

**Timing constants.** Save debounce is 800 ms on web (`Editor.svelte:663`) and GTK (`editor.rs:1197`), 700 ms on Android (`data/NoteEditor.kt:76`). Toasts are 2.6 s on web (`ui.svelte.ts:38-43`) and 3 s on Android (`GnotesRoot.kt:75`); both 5 s with an action. Search waits 150 ms on web, 250 ms on Android. None of these is wrong, but they are three hand-typed sets; they belong in `docs/design/tokens.json` beside `fast` and `slide`.

**Dates.** GTK follows 7.4; web and Android show numeric dates. Listed above; one small issue each.

**Behaviour that differs for no platform reason.** New note is instant only on Android. Save state is visible only on Android. Empty-list flash exists only on web. Error wording is friendly only on Android. These four are the heart of "feels seamless" and each has an existing reference implementation in one of the three apps to copy.

**The ledger is stale in three rows** (Android slash menu, undo, offline copies) and `AGENTS.md` still says the web tokens live in `app.css` (they are generated into `web/src/tokens.css`).

## Web findings

### First run, loading, empty states

1. **blocks-premium · Blank page, then a spinner, on every start.** `web/src/main.ts:26-27` mounts the app only after the Loro wasm loads; `web/index.html` has an empty `#app`. Then `App.svelte:207-216` waits for `api.me()` before showing anything (`224-225` is a bare spinner), although `cachedUser()` is synchronous (`lib/offline.ts:46-52`). `api.ts:433-443` has no timeout, so a hung network holds the spinner indefinitely. Fix: a static splash in `index.html` in the page colour; start from the cached user at once and verify in the background; abort requests after 15 s.
2. **blocks-premium · "No Notes Yet" flashes before the notes arrive.** `NoteList.svelte:446-474` shows the empty state whenever the tree is empty, and the tree starts empty (`store.svelte.ts:31`, cached copy loads async at `281-283`). Tasks, Trash and Tags already wait on `null`. Fix: an `app.treeLoaded` flag; render nothing until it is true.
3. **noticeable · "No Results" shows while the search is still running.** `NoteList.svelte:449-454`; `search.svelte.ts:41-69` exposes no pending state and swallows errors. Fix: `pending` flag; keep the previous results dimmed until the answer lands.
4. **nicety · Login swaps to the setup form after load** (`Login.svelte:14-16`). Fix: render the form after the check, with the card already in place.

### Editor

5. **blocks-premium · Tab does not indent a list item.** Not in `format.ts:114-125`, no `indentWithTab` in `Editor.svelte:607-647`; Tab leaves the editor. Every reference app indents. Fix: Tab / Shift+Tab on list lines add or remove two spaces, the unit Android uses (`BlockDoc.kt:252`).
6. **blocks-premium · Nothing says the note is saved.** The header (`Editor.svelte:900-929`) has no state; the only sign is "Connected" in the sidebar footer, hidden on a phone. Fix: a quiet state at the right of the note header: nothing when idle and saved, "Saving…" after 400 ms of unsent edits, "Saved on this device" offline. A true server "Saved" needs an acknowledgement the socket does not send today (`sync.ts:218-220`; the server only answers a join, `server/src/rooms.rs:453`).
7. **blocks-premium · Paste loses everything but plain text.** `Editor.svelte:873-896` handles files only. Pasting from a web page drops headings, lists, links and bold; pasting a URL over a selection replaces the words. Fix in two steps: URL over selection becomes `[words](url)` plus Ctrl+K for a link; then HTML to Markdown for the common tags.
8. **noticeable · No find in the note.** `@codemirror/search` is not a dependency, and the browser's own find cannot see lines CodeMirror has not drawn. Fix: add the search extension with a small bar styled from tokens.
9. **noticeable · Twelve actions in a speed dial on desktop** (`Editor.svelte:493-516`). `Fab.svelte:93-98` has no max height, so the fan may run off a short window (not checked on screen). Fix: header ⋮ menu above 700 px.
10. **noticeable · Slash menu is plain.** No hover state and no entrance (`Editor.svelte:2288-2362`), no Divider, date or link-to-note items (`slash.ts:77-99`).
11. **noticeable · Work on every keystroke grows with the note.** `Editor.svelte:660-664` calls `readChecklist` (whole text plus two regexes, `220-223`) and `refreshProps` (two `JSON.stringify`, `142-145`) on each change; backlinks and relations refetch on every tree change (`266-298`), and the server sends a tree change whenever the title or preview changes (`server/src/rooms.rs:639-641`). Fix: run them from the 800 ms save tick and debounce the refetch.
12. **nicety · Drag grip.** Drop positions are recomputed on every pointer move (`dragHandles.ts:206-238`); no Escape to cancel; the drop line appears without a fade (`Editor.svelte:2273-2286`); clicking the grip only shows who wrote the block (`dragHandles.ts:257-263`) where Notion opens a block menu.
13. **nicety · Format bar tooltips give no shortcut** (`FormatBar.svelte:82-119`); no link button.

### Navigation and keyboard

14. **blocks-premium · No quick open.** There is no Ctrl+K. With Scribe on, the desktop sidebar has no search entry at all (`Sidebar.svelte:339-354`), and with a note open the list pane that holds the only search field is hidden.
15. **blocks-premium · No global shortcuts and no shortcut list.** `App.svelte` handles keys only for the sidebar resize (`197-205`). GTK has both.
16. **noticeable · Menus and the speed dial ignore the arrow keys.** `Menu.svelte:69-75` handles Escape only, does not move focus in or give it back; `Fab.svelte` the same. Sidebar rows have no tree roles or arrow movement (`Sidebar.svelte:215-279`); note rows neither.
17. **noticeable · The tab title never changes.** `document.title` is not set anywhere, so history and the task switcher show "Gnotes" for every note.
18. **nicety · Sidebar cannot be hidden** (`App.svelte:353-362` resizes 200-480 px only). A focus mode is standard in Bear and Craft.

### Motion

19. **noticeable · Motion values are scattered.** The tokens define `--fast` 150 ms, `--slide` 340 ms and two curves; `ui.svelte.ts:64-106` hard-codes 300/200, 170, 340/200, 200, 260, 220 with JS easings; `App.svelte` adds 380, 160, 140, 120 (`58`, `251`, `277`, `284`, `302`); `app.css` 90, 150, 260, 300 (`57`, `155`, `461`, `472`); `Editor.svelte` about ten more. Rule 7 of the design system forbids exactly this. Fix: read the tokens in `ui.svelte.ts`; add `--medium` (220 ms) to `tokens.json` if two steps are not enough.
20. **noticeable · Things that snap.** Sidebar folders open with no animation, only the chevron turns (`Sidebar.svelte:319-326`, `546-552`). The phone tab bar disappears and reappears with the keyboard with no transition (`App.svelte:283-290`). Switching list views is a hard cut (`App.svelte:245`). The offline bar shows on the first dropped socket, so a half-second blip flashes it (`sync.ts:100-107`).
21. **nicety · Toasts cannot be paused** (`ui.svelte.ts:38-43`); an Undo that vanishes while the pointer is on it is a classic paper cut. The phone sheet draws a drag handle that does nothing (`Dialog.svelte:38`, `142-150`).

### Feedback and errors

22. **blocks-premium · New note waits for the server.** `store.svelte.ts:105-112`; the offline path (`113-118`) already makes the note locally, so the instant path exists.
23. **blocks-premium · Trash, pin, rename, move wait for the server; some failures are silent.** `store.svelte.ts:521-531` (no catch), `RowMenu.svelte:45` (`void`, no catch), `RowMenu.svelte:69-73`, `NoteList.svelte:248-252`, `Editor.svelte:539-546`, `store.svelte.ts:559-572`. `tasks.svelte.ts:67-107` is the pattern to copy.
24. **noticeable · Raw error text.** `api.ts:433-443` falls back to `res.statusText`, which is "Bad Gateway" or empty behind a proxy; callers toast it as is (`store.svelte.ts:171`, `215`, `569`). Android's `Errors.kt` has the wording.

### Look

25. **noticeable · Dates in rows are numeric** (`NoteList.svelte:254-258`, `Tags.svelte:46-50`) against 7.4.
26. **nicety · Focus rings only on buttons and selects** (`app.css:212-216`); rows that are not buttons and custom widgets get none. Selection colour is the browser default (no `::selection`, no `drawSelection`). Remote cursor name tags are always shown (`app.css:297-308`); Notion and Google Docs show them briefly, then on hover. `Dialog.svelte:138` types an 18 px radius.

### Performance

27. **noticeable · Long lists render every row** (`NoteList.svelte:439-475`), each with a slide transition; `Sidebar.svelte:122-126` re-sorts each folder on every render. Fix: `content-visibility: auto` on rows and a derived sorted map. Bundle size and typing latency were not measured.

## GTK findings

1. **blocks-premium · Tab does not indent a list item.** `editor.rs:1757-1800` handles Enter and Backspace for lists but not Tab, so a tab character is typed.
2. **blocks-premium · Nothing says the note is saved.** `editor.rs:1085-1098`; the save timer is at `1197`. Fix: the header subtitle shows "Saving…" after 400 ms of unsent edits and returns to the path when saved; "Saved on this computer" while offline.
3. **blocks-premium · New Note and Move to Trash wait for the server.** `store.rs:583` awaits the create before the placeholder at `598-600`; `dialogs.rs:296-315` awaits the delete before the row leaves. On a slow link both feel stuck with no feedback at all (no spinner either).
4. **noticeable · No find in the note.** Ctrl+F is bound to the global Search page (`window.rs:334`).
5. **noticeable · Paste keeps pictures and plain text only** (`editor.rs:1697-1705`). No link-over-selection, no HTML.
6. **noticeable · The whole note is restyled after each change.** `editor.rs:2673-2685` reads the full buffer and runs `styling::apply` on all of it. Fine for a page, likely to stutter on a long note. Not measured; worth a timing log before any rewrite.
7. **noticeable · Two places are missing.** Linked From and notebook export (ledger rows say "planned"; no `backlink` or export call in `gtk/src`).
8. **noticeable · No block drag handles** (ledger: planned). The web's is its nicest editor touch.
9. **nicety · Literal colours and corners in `gtk/src/ui/style.css`** (`#77767b` at 70, `#e01b24` at 112, radii at 117, 142, 165, 177) where `tokens.css` has variables.
10. **nicety · Errors print the transport detail**: "Couldn't reach the server (error sending request…)" (`api.rs:571`).
11. **nicety · The shortcuts window omits what the editor supports**: Redo via Ctrl+Y, and after the fixes above Tab and find.

## Android findings

1. **noticeable · Lists snap.** `NotesScreens.kt:170-186` and the other lazy lists use `items(...)` with keys but no `Modifier.animateItem()`, so a pinned, trashed, created or re-sorted row jumps. This is the largest gap between Android and the web on "smooth".
2. **noticeable · Trash and pin wait for the server.** A swiped row springs back and leaves only when the call returns (`NotesScreens.kt:239-245`, `Ops.kt:36-43`, `TreeRepository.kt:77-81`); pin refetches the whole tree before the pin icon shows (`Ops.kt:29-31`, `TreeRepository.kt:92`).
3. **noticeable · Row dates are numeric** ("12/1/26"): `NoteGroups.kt:35-39`, against 7.4.
4. **noticeable · A hardware keyboard gets almost nothing.** `SelectionUi.kt:93-103`: Ctrl+A/C/X/V and Escape. No Tab indent, no bold or italic, no new note or search keys. Tablets and Chromebooks are where a premium notes app earns its keep.
5. **noticeable · No find bar in a note**, no link-over-selection paste (`BlockEditor.kt:585-598`), no HTML paste.
6. **nicety · Three motions ignore the tokens.** The offline line uses Compose defaults (`Ui.kt:70`); the toast lift uses the default spring (`GnotesRoot.kt:310`); the tab bar is cut in and out with the keyboard (`GnotesRoot.kt:143,152`).
7. **nicety · Code blocks have no syntax colours** (ledger: partial). Tables are read-only outside Markdown mode. Both are known and large.
8. **Structural, known:** no live co-editing or presence, no live list refresh (REST plus poll; `android/docs/PARITY.md` explains why). This is the one place Android cannot match the others without a Loro binding. Not an issue for this round.
9. **Docs:** three ledger rows are stale (slash menu, undo, offline copies).

## Server

Two small additions would let every client be honest about state. Neither is in the issue list because the clients can ship useful save feedback without them.

- A `saved` control message after an update is persisted (`server/src/rooms.rs`, after the block ending at line 612), so "Saved" means on the server.
- A ping every 20-30 s on the websocket. Neither side has one (only the SSE keep-alive in `ask.rs`), so a silently dead connection is not noticed until the next send.

## Not assessed

- No app was run. Anything about how it looks in motion, real typing latency, scroll smoothness, overlap (toast over format bar, speed dial on a short window), colour contrast and dark mode is unverified.
- Bundle size and load time: there is no `web/dist` or `node_modules` on the review machine.
- Web `Settings.svelte`, `View.svelte`, `Ask.svelte`, the board, property grid, tables and kanban were skimmed only. GTK `views.rs`, `props.rs`, `tables.rs`, `settings.rs`, `ask.rs` and Android views, properties, settings, tasks, widget and updater were not reviewed in depth.
- Android's hold-+ capture menu described in the ledger was not found at the tab bar's + button (`GnotesRoot.kt:231-237` has a plain click); it may live elsewhere. Not confirmed either way.
- Screen-reader behaviour on all three; GTK and Android accessibility were not reviewed beyond what is cited.
- The end-to-end suites were not run.
