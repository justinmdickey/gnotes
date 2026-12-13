# Typed notes, properties, relationships and saved views

Build spec. Nothing here is built yet. It covers, in build order:

| Phase | Ships | Canvas artboards |
| --- | --- | --- |
| 0 | A setting for which notebook Today uses | none |
| 1 | Typed notes with properties | 2a, 2b, 2c |
| 2 | Relationships (a property that points at a note), notebook default type | 4 |
| 3 | Saved views as a table | 3a, Part · Sidebar with `views="on"` |
| 4 | Saved views as a board, typed headers on import | 3b |

The canvas is "gnotes: borrowed from Tolaria" (`https://claude.ai/artifact/HycNheSGX7bfwwC6sgRfSG`). Artboards 1a and 1b show the app before this work; 5a and 5b (scoped API keys) are built. Where this spec and the canvas disagree, this spec wins; the known differences are listed under [Where this differs from the canvas](#where-this-differs-from-the-canvas).

Every phase is shippable alone and is built server first, then web, then GTK. **Android is listed separately in each phase and is not part of these builds**: another agent owns `android/`, so a builder working from this spec does not touch that folder. See [Android](#android).

Each phase also updates `docs/DESIGN.md` and `docs/API.md` in the same change as the code, as `AGENTS.md` requires. Use the next free migration number if the ones named here are taken.

## Settled decisions

These were open questions in the first draft. They are closed.

1. **A type belongs to one person, and a note uses its owner's types.** The server already gives every note in a notebook to that notebook's owner (`tree::add_note`), and a note never changes owner, so "the note's owner" and "the notebook's owner" are the same person. People a note is shared with see the type's name and fields and edit the values. They cannot change the definition. They see only the owner's types that are in use on something shared with them, not the owner's whole list.
2. **Changing a type definition needs a connection. Editing values works offline** (web and GTK), because values live in the note's Loro document.
3. **Android shows and edits values of existing types in its first version.** Making and editing types stays in web and GTK.
4. **Exported and mirrored Markdown gets a front-matter header for typed notes only.** Untyped notes are written exactly as today.
5. **Order: typed notes, relationships, table view, board.** The daily notebook setting ships first as phase 0.

Defaults chosen where nothing was specified:

- Rating is part of phase 1, not phase 2: the canvas shows it on the first typed note and it is one integer.
- A removed property or a deleted type is kept as a tombstone. Values are never destroyed by a definition change.
- A multi-link value is one list, last writer wins as a whole. Two devices adding different related notes to the same note while one is offline keep only the later list. Accepted for a household app; the loser is in History.
- Property edits are not part of the editor's undo stack.
- The board is drag and drop with a mouse and a "Move to" menu on touch.
- `/api/v1` gets types and views read-only. Type and view editing by agents can be added later; `/api/v1` only grows.
- Views page by `limit` and `offset`, not a cursor.
- No formulas, rollups, cross-note totals, OR conditions or text query language.

## What exists today that this builds on

- A note is one `LoroDoc` with one `LoroText` named `body` (`server/src/rooms.rs`). Title and preview are caches of the first lines.
- On every update `Room::record()` re-parses the text and rewrites that note's rows in `note_tasks`, `note_links` and `note_tags` when they changed. `RoomState` caches the last parse so an edit that doesn't touch them writes nothing. Each index has a `backfill` run once at startup, flagged in `settings`.
- Server-side writes go through `rooms::write_text_by`: fork the doc at a base version, change the fork, import the difference under the room lock, then `record()`. It carries the author and, for an API key, the key's name into `note_versions`.
- History is a list of frontiers (`note_versions`); a version's content is `doc.fork_at(frontiers)`. Frontiers cover every container in the doc.
- Lists that must follow sharing use the SQL fragment `search::visible_notes!()` (binds the user as `?1`, defines `visible(id)`).
- `export.rs` keeps one Markdown file per note under `data/export`; a copy is stale when its modified time differs from `notes.updated_at`.
- Web and GTK hold the note's Loro doc and sync it over the websocket; both save whole docs offline. Android has no Loro: it uses the app's REST routes with a session and `/api/v1` with a key it mints.
- Today: web (`openToday` in `web/src/lib/store.svelte.ts`) and Android (`Ops.openToday`) look for a top-level notebook named "Daily" that you own and make it when missing. **GTK has no Today action yet.**

---

## Phase 0: daily notebook setting

Today opens the day's note in a notebook the person picks. Until they pick, it behaves exactly as now.

### Data

Migration `0022_daily_notebook.sql`:

```sql
-- The notebook Today uses; NULL means the default, a top-level notebook named "Daily".
ALTER TABLE users ADD COLUMN daily_notebook_id TEXT REFERENCES notebooks(id) ON DELETE SET NULL;
```

`auth::User` gains `pub daily_notebook_id: Option<String>`, so every reply that carries the user (`GET /api/me`, login, setup, the other `/me` routes) carries it. Trashing the notebook leaves the column alone, so restoring the notebook restores the setting; deleting it for good clears it.

### API

`PATCH /api/me/daily`

```json
{ "notebook_id": "019a…" }      // or null for the default
```

Answers the user, like `PATCH /api/me/scribe`:

```json
{ "id": "…", "username": "justin", "display_name": "Justin", "is_admin": true, "scribe_access": "add", "daily_notebook_id": "019a…" }
```

Rules: the notebook must exist, not be in the trash, and be owned by the caller (`notebook_role == Owner`); anything else is `404`. A missing `notebook_id` field is `400`. After saving, the server sends `{"t":"me_changed"}` to the caller's own websocket connections (`hub.send_user`); a client that gets it refetches `/api/me`.

`GET /api/v1/me` adds `user.daily_notebook_id`, `null` when unset or when the notebook is outside a limited key's notebooks.

### How every client finds the notebook

One rule, the same in web, GTK and Android. Given the user and the tree:

1. If `daily_notebook_id` is set and the tree holds a notebook with that id and role `owner`, use it.
2. Otherwise use the top-level notebook named exactly `Daily` with role `owner`.
3. Otherwise create a top-level notebook named `Daily` and use it. Do not save it as the setting.

Then, as today: open the note in that notebook whose title is today's long date, or create it with `# <date>` as its first line. Nothing moves existing daily notes; a person who switches from "Daily" to "Dailies" keeps both notebooks.

Offline, clients use the user they last saved and steps 1 and 2 only; step 3 needs a connection, as creating a notebook does now.

### UI

- **Web:** `Settings.svelte`, account page, a group titled "Today" under Scribe with one row, "Daily notebook", and the note "Today opens a note for the day in this notebook." It opens the same notebook picker `keys:new` uses for limiting a key, listing only notebooks you own, with a first choice "Default (a notebook named Daily)". Picking saves at once and toasts "Saved". `openToday` follows the rule above. `app.user` refreshes on `me_changed`.
- **GTK:** Preferences, account page, an `AdwComboRow` "Daily notebook" in a group "Today", filled from `settings::notebook_choices` limited to owned notebooks, first entry "Default (Daily)". Add the Today action GTK lacks: a sidebar row "Today" under Recent (`x-office-calendar-symbolic`), a `Row::Today` that follows the rule above and uses the same English long date as the web ("Friday, December 4, 2026") so both clients land on the same note. Add a `today` command to `ui/drive.rs`.

### Tests

- `server/tests/api.rs`: `/me` has `daily_notebook_id: null` at first; setting an owned notebook returns it and `/me` keeps it; a notebook shared with you as editor, a trashed one and an unknown id are `404`; `null` clears it; deleting the notebook for good clears it; a second websocket of the same user gets `me_changed`; `/v1/me` shows it and hides it for a key limited elsewhere.
- Web e2e (`web/e2e/live-edit.mjs`, in the existing "Today's note" flow): with nothing set, Today still makes and opens "Daily"; after picking another notebook in Settings, Today's note is made there and "Daily" gets no new note; trashing the picked notebook makes Today fall back to "Daily".
- GTK e2e (`gtk/scripts/e2e.mjs`): `today` makes the note in "Daily"; after the setting is changed through the API, `today` makes it in the picked notebook.
- Screenshots: `shot.mjs account` (web) and `settings` (GTK), phone and desktop, dark and light.

Effort: server under a day, web a day, GTK a day or two (the new Today row). **S overall.**

---

## Phase 1: typed notes

A note can have a type (Book, Recipe). A type is a named list of properties. The note shows them in the same place every time and you fill them in.

### Where properties live

In the note's Loro document, in a map beside the text, indexed into SQL the way tasks and tags are. Reasons, kept from the first draft:

| | Merges offline | History and restore | Markdown copy | Title and AI features |
| --- | --- | --- | --- | --- |
| SQL only | No, needs a second sync system in each app | Separate history to build | Server writes the header | Untouched |
| Front matter in the text | As text, so two edits of one value merge into nonsense | Free | The text is the file | Breaks: the title is the first line, and Tidy Up and Edit with AI rewrite the whole text |
| **A `LoroMap` in the same doc, indexed into SQL** | Yes, per property | Free: a version's frontiers cover the map | Server writes a header into the copy | Untouched |

### Loro layout

```
LoroDoc (one per note)
├─ body   LoroText   the Markdown, unchanged
└─ props  LoroMap    root container, `doc.get_map("props")` / `doc.getMap("props")`
     "type"          string        the type's id
     "p.<prop id>"   value         one key per property
```

- The map is flat. Ids are UUIDs in lowercase hyphenated form. An absent key means empty; clearing a value deletes its key (never store `null`).
- Old notes have no `props`; reading the root map of such a doc gives an empty map. No migration of documents.
- Value by kind:

| Kind | Stored as | Example |
| --- | --- | --- |
| `text` | string, one line, at most 500 characters | `"Richard Powers"` |
| `number` | finite number | `25` |
| `date` | string `YYYY-MM-DD` | `"2026-11-12"` |
| `choice` | string, the option's id | `"019b…"` |
| `rating` | integer 1 to 5 (a whole number written as `4.0` reads the same) | `4` |
| `daterange` | list of two strings, a start and a finish `YYYY-MM-DD`, `""` for an end left open; neither end set means no value | `["2026-12-03", ""]` |
| `link` (phase 2), single | string, a note id | `"019a…"` |
| `link` (phase 2), multi | list of note id strings, no repeats, at most 50 | `["019a…", "019c…"]` |

- Clients commit property changes with the origin `"props"` and exclude that origin from the editor's `UndoManager` (`excludeOriginPrefixes: ["props"]` in web, `add_exclude_origin_prefix("props")` in GTK).
- Merge rules, all from Loro with nothing added: different keys edited on two devices both stay; the same key resolves to one whole value; a type set on one device while another edits values keeps both.

### SQL

Migration `0023_note_types.sql`:

```sql
-- Note types: a person's named lists of properties. A note uses its owner's types.
-- Deleting sets deleted_at; the row stays so old values keep their names.
CREATE TABLE note_types (
    id         TEXT PRIMARY KEY,
    owner_id   TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name       TEXT NOT NULL,
    icon       TEXT NOT NULL DEFAULT 'note',
    -- JSON array of property objects, in display order; removed ones stay with "removed": true.
    properties TEXT NOT NULL DEFAULT '[]',
    position   INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    deleted_at INTEGER
);
CREATE INDEX note_types_owner ON note_types(owner_id);
CREATE UNIQUE INDEX note_types_name ON note_types(owner_id, name COLLATE NOCASE) WHERE deleted_at IS NULL;

-- The "type" key of the note's props map, as written; may name a type that is gone.
ALTER TABLE notes ADD COLUMN type_id TEXT;
CREATE INDEX notes_type ON notes(type_id);

-- Each note's property values, derived from its props map on every edit that changes them
-- (props.rs). The doc stays the only source; this is an index for lists, views and relations.
CREATE TABLE note_props (
    note_id    TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
    prop_id    TEXT NOT NULL,
    -- 0 for a single value; the position in a list value.
    ord        INTEGER NOT NULL DEFAULT 0,
    text_value TEXT,
    num_value  REAL,
    PRIMARY KEY (note_id, prop_id, ord)
);
CREATE INDEX note_props_text ON note_props(prop_id, text_value);
CREATE INDEX note_props_num ON note_props(prop_id, num_value);
CREATE INDEX note_props_target ON note_props(text_value);
```

A stored property object:

```json
{ "id": "019b…", "name": "Status", "kind": "choice",
  "options": [ { "id": "019b…", "label": "To read", "style": "plain" },
               { "id": "019b…", "label": "Reading", "style": "accent" },
               { "id": "019b…", "label": "Done", "style": "strong" } ] }
{ "id": "019b…", "name": "Time", "kind": "number", "unit": "min", "unit_before": false }
{ "id": "019b…", "name": "Belongs to", "kind": "link", "multi": false }
{ "id": "019b…", "name": "Finished", "kind": "date", "removed": true }
```

`options` only on `choice`; `unit` and `unit_before` only on `number`; `multi` only on `link`.

**A note's effective type** is the row `note_types t` with `t.id = notes.type_id AND t.owner_id = notes.owner_id AND t.deleted_at IS NULL`. No such row means the note is untyped, whatever `type_id` holds.

### Indexing (`server/src/props.rs`, new)

The index is a pure function of the map, with no look at type definitions, so it can always be rebuilt:

- `notes.type_id` = the `type` key when it is a UUID string, else `NULL`.
- For each key `p.<uuid>`: a string becomes one row with `text_value`; a number becomes one row with `num_value`; a list of strings becomes one row per item with `ord` and `text_value`. Anything else (booleans, nested values, a string over 500 characters, more than 100 keys) is skipped.
- `RoomState` caches the parsed map like `tasks`; `record()` rewrites the rows and `type_id` only when it changed, then calls `hub.tree_changed()` if `type_id` changed and `hub.props_changed()` (a new `{"t":"props_changed"}` to every connection, like `tasks_changed`) always.
- String values that are not UUIDs are appended to the note's search text after its own words, the way PDF text is, so searching "Powers" finds the book.
- `props::backfill` at startup, once, flagged in `settings`, like `tasks::backfill`.
- A property-only edit is an edit: it moves `updated_at`, makes a history checkpoint and wakes the exporter, through the existing `record()` path.

### Server writes

Generalise `write_text_by` into `write_doc_by(state, note, user_id, by, base, change)` where `change` gets the fork's text and props and may change either; both land in one update and one history entry. `write_text_by` becomes a thin wrapper. Props changes ignore `base` (they apply to the latest state). An Add only key may not change props on an existing note: its only route to them is `POST /v1/notes`.

Restore (`POST /notes/{id}/history/{vid}/restore`) writes the version's text **and** its props map back in one `write_doc_by`: set every key the version had, delete every key it didn't.

### Validation

Type definitions (`400` with a message unless noted):

- Name: 1 to 40 characters after trimming, unique among your live types ignoring case (`409`). At most 50 live types per person.
- Icon: one of `note book recipe car plant person place project money health home star`. Unknown becomes `note`.
- At most 30 live properties per type. Property name: 1 to 40 characters, unique among the type's live properties ignoring case, and not `type`, `title` or `tags`.
- Kind: `text`, `number`, `date`, `daterange`, `choice`, `rating` (phase 2 adds `link`). **A property's kind never changes**, nor does a link's `multi`; sending a different one is `400`.
- Choice: 1 to 30 options, label 1 to 40 characters, unique ignoring case, `style` one of `plain accent strong` (default `plain`). Options may be renamed, reordered, added and removed.
- Number: `unit` at most 8 characters.
- The server assigns ids to properties and options sent without one.

Values, checked on every REST write (`400` naming the property). Loro updates from web and GTK cannot be checked, so those clients enforce the same rules in their inputs, and a value that breaks them is simply not shown or indexed as that kind:

- The note must have an effective type, or the request must set one. A key must be a live property of that type, given by id or by name ignoring case.
- `text`: string, line breaks turned into spaces, trimmed, at most 500 characters. Empty clears.
- `number`: a finite JSON number with absolute value at most 1e15.
- `date`: a real calendar date as `YYYY-MM-DD`.
- `choice`: an option id of that property, or its label ignoring case.
- `rating`: an integer 1 to 5; a whole float such as `4.0` is the same. `0` clears.
- `daterange`: `{ "start", "end" }` (either may be `null` or `""`), a two-item list, or the text `start/end`. Both ends open clears it. A finish before the start is `400`. The API reads it back as `{ "start", "end" }` with `null` for an open end. In the note's header (and Markdown export) it is the quoted text `"2026-12-03/2026-12-12"`.
- `null` clears any property.
- Older apps and `daterange`: the list stays in the note, so nothing is lost unless the app writes that property. An older Android and web app show it as plain text or nothing; an older Linux app draws any kind it doesn't know as five stars, so a tap there would replace the range with a number. An older server refuses the kind in `POST /types`.
- Setting `type`: a live type owned by the note's owner that the caller can see (below). `null` removes the type; values stay in the map.

Who may do what:

| Action | Who |
| --- | --- |
| Read a note's type and values | viewer and up |
| Set values, set or remove a note's type | editor and up |
| Create, edit, delete a type | its owner only |
| See a type's definition | its owner; anyone who can see a note that uses it or (phase 2) a notebook that defaults to it |

### API

App routes (session), all new unless marked:

`GET /api/types`: your types, plus other people's types you may see. Tombstones are included so old values can be named; clients leave `deleted` ones out of pickers.

```json
{ "types": [ {
    "id": "019b…", "owner_id": "019a…", "owner": "Justin", "mine": true,
    "name": "Book", "icon": "book", "position": 0, "updated_at": 1796860000000,
    "deleted": false, "note_count": 6,
    "properties": [
      { "id": "019b…", "name": "Author", "kind": "text" },
      { "id": "019b…", "name": "Status", "kind": "choice", "options": [ { "id": "019b…", "label": "To read", "style": "plain" } ] },
      { "id": "019b…", "name": "Rating", "kind": "rating" },
      { "id": "019b…", "name": "Started", "kind": "date" } ],
    "removed_properties": [ { "id": "019b…", "name": "Finished", "kind": "date" } ]
} ] }
```

`note_count` counts notes you can see that use it.

`POST /api/types`: `{ "id"?, "name", "icon"?, "properties": [ { "name", "kind", … } ] }` answers the type as above. A client-chosen `id` is allowed (GTK's Move to a Server copies types with their ids before notes); an id in use is `409`.

`PATCH /api/types/{id}`: `{ "name"?, "icon"?, "position"?, "properties"? }` answers the type. `properties` is the whole ordered list of live properties: an item with a known id updates it, an item without an id is new, a live property left out becomes `removed`, and a removed property's id sent again brings it back.

`DELETE /api/types/{id}`: sets `deleted_at` and `updated_at`; answers `{ "ok": true }`. Notes keep their `type` key and values.

`POST /api/types/starter`: creates whichever starter types you don't have by name; answers `{ "types": [ …the ones created… ] }`.

Every type change sends `{"t":"types_changed"}` to every connection; clients refetch `/api/types`.

`PATCH /api/notes/{id}/props`: for clients without the note's doc in hand (Android, board drags, tests).

```json
{ "type": "019b…", "properties": { "Author": "Richard Powers", "019b…": null } }
```

answers the raw state after the write:

```json
{ "type_id": "019b…", "props": { "019b…": "Richard Powers", "019b…": 4 }, "version": "AQHx…" }
```

`props` is keyed by property id with the stored values. Send `type`, `properties` or both; neither is `400`.

Changed app routes:

- `GET /api/tree`: each note gains `type_id` (its effective type's id, else `null`) and `owner_id`; each notebook gains `owner_id`.
- `GET /api/notes/{id}/history/{vid}` and the restore reply: `{ "text", "type_id", "props" }`.

`/api/v1` (documented in `docs/API.md`):

- `GET /v1/types`: the same list as `/api/types` without `owner_id`, `mine` and `position`.
- `GET /v1/notes`: each note gains `type_id`; new query `type_id` filters by it.
- `GET /v1/notes/{id}`, and every reply that returns a note, gain:

```json
"type": { "id": "019b…", "name": "Book", "icon": "book" },
"properties": [
  { "id": "019b…", "name": "Author",  "kind": "text",   "value": "Richard Powers" },
  { "id": "019b…", "name": "Status",  "kind": "choice", "value": "Reading", "option_id": "019b…" },
  { "id": "019b…", "name": "Rating",  "kind": "rating", "value": null },
  { "id": "019b…", "name": "Started", "kind": "date",   "value": "2026-11-12" }
]
```

`type` is `null` and `properties` is `[]` for an untyped note. Every live property of the type is listed in order, empty ones with `null`. A choice's `value` is its label.

- `POST /v1/notes` and `PATCH /v1/notes/{id}` accept `type` (a type id or name, or `null`) and `properties` (object keyed by property name or id; `null` clears). On `PATCH`, the "send something" check becomes text, `notebook_id`, `type` or `properties`; `version` still goes with `text` only.

### Starter types

`POST /api/types/starter` creates, when missing by name:

| Type | Icon | Properties |
| --- | --- | --- |
| Book | `book` | Author (text), Status (choice: To read `plain`, Reading `accent`, Done `strong`), Rating (rating), Started (date) |
| Recipe | `recipe` | Time (number, unit `min`), Serves (number), Source (text), Last made (date) |
| Plant | `plant` | Bed (text), Planted (date), Sun (choice: Full sun, Part shade, Shade), Water (choice: Daily, Twice a week, Weekly) |
| Car service (added in phase 2) | `car` | Belongs to (link, single), Date (date), Odometer (number, unit `mi`), Cost (number, unit `$`, before), Next due (text) |

### Markdown copies and export

For a note with an effective type, `export.rs` writes a header before the text, in both the mirror under `data/export` and the notebook zip:

```
---
type: Book
Author: "Richard Powers"
Status: "Reading"
Rating: 4
Started: 2026-11-12
---
# The Overstory
```

- `type:` first, then the type's live properties in order, **only those with a value**. Untyped notes get no header.
- Keys are the property names as written; a name that isn't letters, digits, spaces, `_` or `-` is written as a JSON string. Text and choice (its label) are JSON strings, which are valid YAML; numbers, ratings and dates are bare. The unit is not written.
- A typed copy is current when its modified time equals `max(notes.updated_at, note_types.updated_at)`; an untyped one when it equals `notes.updated_at`, as now. So renaming a property, or deleting a type, rewrites the copies of its notes on the exporter's next pass with no other bookkeeping.
- Import still drops front matter until phase 4.

### UI

All three clients show the same thing on an open note (artboard **2a**): a type chip beside the notebook chip, and under the title a two-column grid of property name and value, then a thin rule, then the rest of the note.

Shared behaviour:

- **Type chip.** Always there; reads "No type" on an untyped note. Editors open the picker with it; viewers see it as plain text.
- **Type picker** (artboard **2b**): a dialog "Note Type" with a radio list: "No type" (sub-line "A plain note, as now"), then each live type the note's owner has that you can see, with its property names joined by " · " as the sub-line. Buttons Cancel and "Use <name>". Under the list, for the note's owner only: "New Type" (opens the type editor) and, when you have none of the starter types, "Add Starter Types". The hint under the list reads "The note's text stays as it is. <Name> adds <n> empty properties above it."
- **Value editors.** Text: click to edit in place, Enter or blur saves. Number: the same with a numeric input; shown with the locale's thousands separators, whole numbers without decimals, others to at most 2, and the unit ("25 min", "$640"). Date: the platform date picker; shown as "Nov 12, 2026". Date range ("Dates", for a start and a finish, as for a book being read): one tap opens the platform's range picker (Material range picker on Android; two months side by side where you tap the start, then the finish, on the web; a calendar popover with a Start and a Finish toggle on Linux). Either end can stay empty or be cleared; shown as "Dec 3 → Dec 12", "Started Dec 3" or "Finished Dec 12" (the year only when it isn't this one). Views see it as two date fields, "<name> (start)" and "<name> (end)". Choice: a menu of the options plus "None"; shown as a pill in the option's style (`plain` neutral, `accent` soft accent, `strong` filled). Rating: five stars, clicking the current rating clears it; empty reads "Not rated yet" in dim text. Stars and pills use foreground and accent only; yellow stays the shared badge.
- **Empty values** show a dim "Empty" that opens the editor.
- **Add property** (the popover in **2a**), for the type's owner while connected: name, a Kind list (Text, Number, Date, Date range, Choice, Rating; phase 2 adds Link to a note), the hint "Every <Type> gets this property, empty until you fill it in.", and "Add to <Type>". Choice asks for its options in the same popover. It `PATCH`es the type.
- **Other.** Values in the map that are not live properties of the note's effective type (after a type change, a removed property, a deleted type) show in a collapsed row "Other (n)" at the end of the grid: name (looked up by id across every type and removed property the client knows, else "Unknown property") and value, read-only, each with Remove for editors.
- **Offline.** Value editing and choosing among cached types work. New Type, Add Starter Types, Add property and the type editor are disabled with the line "Needs a connection".
- **Type editor**, the type's owner only: name, icon (a row of the twelve icons), the property list with rename, move up, move down, remove, and add; for a choice, its options with label, style, reorder and remove; and Delete Type, confirmed with "<n> notes use <Name>. They keep their values, shown under Other." No canvas artboard; build it from the existing boxed lists and dialogs.

Per client:

- **Web.** Chip in `.note-head` in `Editor.svelte`. The grid is a CodeMirror block widget placed after the first line of the document (the title), so it scrolls with the text as in 2a; it is fed by a state effect when the doc's `props` map or the cached types change, not rebuilt from the text. Reads and writes go straight to `doc.getMap("props")`. Types are fetched at start and on `types_changed`, and cached in IndexedDB with the tree. Type editor: Settings, a "Note Types" page. Phones use the same grid with 44px rows (artboard **2c** shows the phone layout). New icons go in `web/src/lib/icons.ts`; the canvas artboards hold paths for the recipe bowl and the steering wheel.
- **GTK.** Chip in the note view's header row. The grid is a widget **above the text view, between the chips and the title**, not under the title: anything placed inside the `GtkTextView` would need a character in the buffer, which is bound to the Loro text. Reads and writes go to `doc.get_map("props")` in `note.rs`. Types are cached beside the tree. Type editor: Preferences, a "Note Types" page. `migrate.rs` copies your types (with their ids) before notes. Icons: the nearest stock Adwaita symbolic icon per type icon, `text-x-generic-symbolic` where none fits.

### Tests

- `server/tests/api.rs`:
  - types: create, list, rename, reorder, remove and bring back a property; duplicate name `409`; a kind change `400`; reserved names `400`; delete leaves a tombstone and the note untyped; another user cannot patch or delete; `types_changed` is sent.
  - visibility: a sharee sees a type only once a note using it is shared with them, and never the owner's other types.
  - values over REST: each kind's good and bad values; by name and by id; choice by label; `null` clears; a viewer gets `403`; properties without a type `400`.
  - over the websocket: a Loro update that sets `props` keys lands in `note_props` and `notes.type_id`, shows in `/tree`, and sends `props_changed`.
  - merge: two forks set different properties, both survive; two set the same one, exactly one survives whole.
  - **an old client's text-only update does not clear `props`**, and `write_text_by` leaves it alone.
  - history: a version's `props` are returned, and restore brings back both text and props.
  - v1: note shape with `type` and `properties`; `POST` with them; an Add only key can set them on create and gets `403` on `PATCH`; a notebook-limited key sees only types in use inside its limit.
  - search finds a note by a text property's value.
  - export: a typed note's copy starts with the header, an untyped one doesn't; renaming a property rewrites the copy; deleting the type removes the header.
  - backfill: rows deleted from `note_props` come back after `props::backfill` with the flag cleared.
- Web e2e: add starter types; set Book on a note and see four empty properties; fill each kind and reload; a second browser sees the values live; go offline, change a value, reconnect, it syncs; New Type is disabled offline; change the type and the old values show under Other; add a property from the note and it appears on another Book; a viewer sees values and no editors.
- GTK e2e: new `drive.rs` commands to set a type and a value; the server then holds them; a value set from the web shows in GTK.
- Screenshots: add demo data to `web/scripts/shot.mjs` (a Reading notebook of Book notes, a Recipes notebook) and screens `types` and `picktype:<title>`; shoot `note:The Overstory` and the picker, phone and desktop, dark and light, and compare with 2a to 2c. GTK: `note:<title>` and `settings:types`.

Effort: server M, web M, GTK M. **The largest phase.**

---

## Phase 2: relationships and notebook default type

A property can point at another note. "Belongs to" is a single link; "Related" is a multi link. Both are ordinary properties (artboard **4**).

### Data

Migration `0024_default_type.sql`:

```sql
-- New notes in this notebook start with this type. No foreign key: a deleted type means no default.
ALTER TABLE notebooks ADD COLUMN default_type_id TEXT;
```

Links need no new tables: a link value is a note id in `note_props.text_value`, found in reverse through `note_props_target`.

### Rules

- New kind `link` with `multi` (fixed once made). Value rules on REST writes: each id must be a note the writer can see and not the note itself; a multi list has no repeats and at most 50; an empty list clears.
- A link is an id, so moving or renaming the target never breaks it.
- No cycle checks and no cascade. A target that is trashed, deleted or not shared with you is simply missing from your tree, and every client shows it as a dim, unclickable "Unavailable note". Its title is never sent to someone who can't see it. Restoring or sharing the target brings the link back.
- The reverse side is a query, not stored data. It sits above Linked From, which stays exactly as it is (links written in the text).
- Default type: only the notebook's owner sets it, to one of their live types or `null`. When a note is created in a notebook with a default type, **whoever creates the content sets it**: web and GTK write `props.type` into the new doc before its first sync (so it also works offline), and `POST /v1/notes` applies it when the request has no `type`. `POST /api/notes` itself does not touch the doc.
- A note whose only content is its default type still counts as blank for discard and for the Markdown copies (blank means empty text).

### API

`GET /api/notes/{id}/relations` and `GET /v1/notes/{id}/relations`: notes you can see whose link properties point here, grouped by the pointing note's type and property, newest first inside a group. A row counts only when that property is a live `link` property of the pointing note's effective type.

```json
{ "groups": [ {
    "type_id": "019b…", "type_name": "Car service",
    "prop_id": "019b…", "prop_name": "Belongs to",
    "notes": [ { "id": "019a…", "title": "Timing belt and water pump", "notebook_id": "019a…", "updated_at": 1796860000000 } ]
} ] }
```

(`updated_at` is RFC 3339 in v1, as elsewhere.)

`PATCH /api/notebooks/{id}` accepts `default_type_id` (id or `null`); `/tree` notebooks gain `default_type_id`. Not in v1.

v1 note properties of kind `link`: `"value": { "id": "019a…", "title": "Audi TT" }`, or a list of those for multi. Targets the key's user can't see are left out. Writes take a note id, or a list of ids.

The Markdown header writes a link as `"[[Title]]"` and a multi link as a YAML list of those; unavailable and untitled targets are left out. A renamed target shows its new title the next time the pointing note or its type changes.

`POST /api/types/starter` now also offers Car service.

### UI

- **Value** (artboard 4): each target is a chip with the note icon and title that opens the note. A single link shows one chip or "Empty"; a multi link shows its chips and a round + button. Each chip has a small remove control when you can edit.
- **Picker:** a dialog with a search field over the titles in your tree, most recently edited first, without the note itself; picking one sets or adds it. It works offline, from the cached tree.
- **Reverse list:** a block above Linked From titled "Linked by Property", one sub-heading per group ("Car service · Belongs to") and rows drawn like Linked From's. Hidden when empty. Refetched on `props_changed` and `tree_changed`.
- **Default type:** in the type picker, for the notebook's owner, a checkbox under the list: "New notes in <Notebook> start as a <Type>". The picker's hint gains the canvas sentence "…and new notes in <Notebook> can start as a <Type>."
- "Link to a note" joins the Kind list in Add property and the type editor, with a "More than one" switch.
- **Web:** `Editor.svelte` beside the backlinks block. **GTK:** `noteview.rs` beside its backlinks; the picker reuses the move dialog's search list.

### Tests

- Server: set and clear single and multi links; self-link, an invisible target and a repeat are `400`; relations lists only visible pointing notes, grouped; trashing the target hides it from v1 output and restoring brings it back; a sharee never receives the title of a target they can't see; default type: owner only, applied by `POST /v1/notes`, not applied when the request names a type; export writes `[[Title]]`.
- Web e2e: add a Belongs to on a Car service note, pick "Audi TT", open Audi TT and see the service under Linked by Property; remove it and the block goes; a note made in a notebook with a default type opens with that type, also when made offline.
- GTK e2e: set a link through `drive`, the server holds it; a default-typed note made in GTK has its type on the server.
- Screenshots: `note:Timing belt and water pump` and `note:Audi TT`, both clients, against artboard 4.

Effort: server S, web S, GTK S.

---

## Phase 3: saved views, table

A view is a saved question about notes of one type: filters, a sort and a layout. It never changes a note. It is per person and private.

### Data

Migration `0025_saved_views.sql`:

```sql
-- Saved views: a person's stored questions over typed notes (views.rs).
CREATE TABLE saved_views (
    id         TEXT PRIMARY KEY,
    owner_id   TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name       TEXT NOT NULL,
    query      TEXT NOT NULL,   -- JSON, below
    layout     TEXT NOT NULL,   -- JSON, below
    position   INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX saved_views_owner ON saved_views(owner_id);
```

### Query

```json
{
  "type_id": "019b…",
  "where": [
    { "field": "019b…",    "op": "lt",       "value": 30 },
    { "field": "tag",      "op": "is",       "value": "vegetarian" },
    { "field": "notebook", "op": "in",       "value": "019a…" }
  ],
  "sort": [ { "field": "019b…", "dir": "asc" } ]
}
```

- `type_id` is required: a view is always over one type, which is what gives the table its columns. It may be any type you can see.
- `where` has at most 10 conditions, all of which must hold. `sort` has at most 2 keys; with none, newest edit first.
- `field` is a property id of that type, or one of the built-ins `title`, `tag`, `notebook`, `updated`, `pinned`.

| Field kind | Operators | Value |
| --- | --- | --- |
| `text`, `title` | `contains` (ignoring case), `is`, `empty`, `not_empty` | string |
| `number`, `rating` | `eq`, `lt`, `lte`, `gt`, `gte`, `empty`, `not_empty` | number |
| `date`, `updated` | `is`, `before`, `after`, `empty`, `not_empty` | `YYYY-MM-DD`, or `today`, `today+N`, `today-N` in the asker's time zone (`users.tz`, UTC when unset) |
| `daterange` | the same as `date`, on two fields: the property's id is its start, `<id>.end` its finish | as `date` |
| `choice` | `is`, `is_not`, `empty`, `not_empty` | an option id, or a list of them (any of) |
| `link` | `is`, `empty`, `not_empty` | a note id |
| `tag` | `is` | a tag without `#`; matches nested tags as the Tags page does |
| `notebook` | `in` | a notebook id; includes the notebooks inside it |
| `pinned` | `is` | boolean |

`empty` and `not_empty` take no value. An unknown field, an operator that doesn't fit the kind, or a wrong value type is `400`. A saved view whose property was later removed still runs: that condition or sort key is ignored and the reply lists it in `ignored`.

### Layout

```json
{ "kind": "table", "columns": [ "019b…", "019b…", "tags" ] }
```

`columns` are property ids of the type and the built-ins `tags`, `notebook`, `updated`, at most 12. The title is always the first column and is not listed. A new view starts with every live property in order, then `tags`.

### Execution (`server/src/views.rs`, new)

One SQL statement built from the validated query, every value bound, starting with `visible_notes!()`:

```sql
SELECT n.id, n.title, n.notebook_id, n.updated_at, n.pinned
FROM notes n
JOIN note_types t ON t.id = n.type_id AND t.owner_id = n.owner_id AND t.deleted_at IS NULL
LEFT JOIN note_props s1 ON s1.note_id = n.id AND s1.prop_id = ? AND s1.ord = 0      -- one per sort key
WHERE n.deleted_at IS NULL AND n.id IN (SELECT id FROM visible) AND n.type_id = ?
  AND EXISTS (SELECT 1 FROM note_props p WHERE p.note_id = n.id AND p.prop_id = ? AND p.num_value < ?)
ORDER BY s1.num_value IS NULL, s1.num_value ASC, n.title COLLATE NOCASE, n.id
LIMIT ? OFFSET ?
```

- The property's kind, from the type definition, picks the column: `num_value` for number and rating, `text_value` for the rest. Dates compare as text, which is correct for `YYYY-MM-DD`. Text sorts `COLLATE NOCASE`. A choice sorts by its options' order (a `CASE` over the option ids). Empty values sort last in both directions. A date range's two ends are rows `ord` 0 (start) and 1 (finish) of the property in `note_props`, so each sorts and filters as a date of its own; a range with an open end is empty on that end.
- A view therefore obeys sharing and the trash, and for an API key the result is also filtered to the key's notebooks.
- `total` is the count of matches and `type_total` the count of visible notes of the type, from the same `WHERE` without the conditions. Values and tags for the page of rows come from two more queries by note id.
- `limit` defaults to 200, at most 500; `offset` defaults to 0.

### API

`POST /api/query`: runs a query without saving.

```json
{ "query": { … }, "limit": 200, "offset": 0 }
```

```json
{
  "total": 4, "type_total": 6, "ignored": [],
  "rows": [ {
    "id": "019a…", "title": "Miso eggplant", "notebook_id": "019a…",
    "updated_at": 1796860000000, "pinned": false, "tags": ["vegetarian"],
    "props": { "019b…": 25, "019b…": 2, "019b…": "2026-09-18", "019b…": "Library cookbook, p. 112" }
  } ],
  "links": { "019a…": "Audi TT" }
}
```

`props` holds the stored values by property id. `links` maps every link target in the rows that you can see to its title.

`GET /api/views`: `{ "views": [ { "id", "name", "query", "layout", "position", "updated_at", "count" } ] }`, in `position` order; `count` is each view's `total`. At most 30 views per person.

`POST /api/views`: `{ "name", "query", "layout" }` answers the view. Name 1 to 60 characters. `PATCH /api/views/{id}`: any of `name`, `query`, `layout`, `position`. `DELETE /api/views/{id}`. `GET /api/views/{id}/notes?limit=&offset=` runs it and answers like `/api/query`. Only the owner reaches a view; anyone else gets `404`. View changes send `{"t":"views_changed"}` to the owner's connections.

`/api/v1`: `GET /v1/views` and `GET /v1/views/{id}/notes`, read-only, with RFC 3339 times, honouring the key's notebook limit in rows and counts. No ad-hoc query in v1: read-only keys may only `GET`.

### UI

Artboard **3a**, and the sidebar part with `views="on"`.

- **Sidebar:** a foldable "Views" section above "Notes", one row per view with a table icon, its name and its count. On phones the same group sits at the top of the Notes tab's root list. The section is hidden until you have a view or a type; with a type and no views it holds one row, "New View".
- **Opening a view** replaces the list and note panes with one wide pane: crumb "Views", the name as the heading, the sub-line "<total> of <type_total> <type name, lower case>" (or "<total> <type name>" when equal).
- **Filter bar:** a chip per condition, reading as a sentence ("Type is **Recipe**", "Time is under **30 min**"), each opening a small popover to change or remove it; a "+ Filter" chip that lists the type's properties and the built-ins, then the operators for that kind; on the right a "Sort: **…**" chip. The Type chip changes the type and clears conditions that no longer apply. Operator wording: `lt` "is under", `gt` "is over", `lte` "is at most", `gte` "is at least", `eq` and `is` "is", `is_not` "is not", `contains` "contains", `before` "is before", `after` "is after", `empty` "is empty", `not_empty` "is not empty". Sort wording by kind: date "Oldest first / Newest first", number "Lowest first / Highest first", others "A to Z / Z to A", prefixed with the property name.
- **Saving:** every change runs `POST /api/query` at once. A saved view that differs from what is stored shows the state "Edited" with "Save as New…" and a suggested "Save View"; an unchanged one shows "Saved". "New View" starts an unsaved view over your first type, named on first save.
- **Table:** `.tablebox`, a header row and one row per note; the title column is bold; numbers and ratings right-aligned with tabular figures; dates short ("Sep 18"); choices as pills; links as plain titles; tags as small pills. Clicking a row opens the note. The box scrolls sideways on narrow screens. A "Load more" row appears when `total` exceeds the rows shown. Empty result: `StatusPage` "No notes match" with "Clear Filters".
- **Headerbar:** the Table / Board switch is added in phase 4, not shown now; a view menu (Rename, Columns…, Delete View); and the suggested New button, labelled "New <type>". It makes a note of the view's type in, in order: the notebook of the view's `notebook` condition; else the one notebook you own whose default type is this type; else the top level. Then it opens the note.
- **Staying current:** an open view and the sidebar counts refetch, debounced by a second, on `props_changed`, `tree_changed` and `views_changed`.
- **Offline:** views need a connection. The sidebar rows stay, greyed; an open view shows its last result under a quiet "Offline, showing the last result".
- **Web:** a new `View.svelte` pane and route `#/view/<id>` in the hash router. **GTK:** a `Row::View` in the sidebar and a view page using `GtkColumnView`; the filter bar is a row of `GtkMenuButton` chips.

### Tests

- Server: every operator on every kind, including `today±N` with a set time zone; sort by each kind in both directions with empties last; choice sort follows option order; `tag`, `notebook` (with sub-notebooks), `pinned`, `title`, `updated`; a note shared with you appears, a trashed or unshared one doesn't; `total` and `type_total`; paging; bad field, operator or value `400`; a removed property is reported in `ignored`; view CRUD, position, the 30 limit, another user gets `404`; `views_changed`; v1 lists and runs views inside a key's notebook limit and refuses nothing it shouldn't.
- Web e2e: New View over Recipe, add "Time is under 30", see 4 of 6, sort by Last made, Save View, the row shows in the sidebar with count 4; change a recipe's time in its note and the count drops without a reload; Save as New; rename and delete; a row opens its note; "New recipe" makes a typed note.
- GTK e2e: `drive` opens a saved view and reports its rows; the rows match `/api/views/{id}/notes`.
- Screenshots: web `view:Recipes under 30 min` phone and desktop, dark and light, against 3a; GTK `view:<name>`.

Effort: server M, web M, GTK M.

---

## Phase 4: board, and typed headers on import

### Board

Artboard **3b**. A board is a view grouped by one choice property.

```json
{ "kind": "board", "group_by": "019b…", "card": [ "019b…", "019b…" ] }
```

`group_by` must be a live `choice` property of the view's type. `card` lists up to 3 properties shown on each card under the title; by default the first two live properties that aren't the group. A view stores one layout; switching between Table and Board in the headerbar rewrites `layout` and keeps a sensible other half (the table's columns are rebuilt from the type when switching back). The server needs no new route: the client fetches up to 500 rows from the same endpoints and groups them.

- **Columns:** one per option, in the options' order, each with its label and count; a first column "No <property>" only when some rows have no value. Inside a column, rows keep the view's sort.
- **Cards:** the title in bold, the first `card` property in dim text under it, the rest in a small foot line (a rating as stars, a date as "Started Nov 12"). Clicking a card opens the note.
- **Moving a card** sets that note's group property with `PATCH /api/notes/{id}/props`. It is an ordinary property edit: it merges, it is in History, and it is the only way a view changes a note. With a mouse, drag the card to another column. On touch, and from the keyboard or a right click, a card's menu has "Move to" listing the columns. The card moves at once and snaps back with a toast if the write fails. Viewers of a note can't move its card. The foot hint reads "Dragging a card to another column changes that <type>'s <property>. Nothing else in the note changes."
- **"New <type>"** at the foot of each column makes a note as the headerbar button does, with the group property set to that column's option.
- The filter bar gains "Group by: **<property>**" beside Sort, listing the type's choice properties. The Table / Board switch appears in the headerbar; Board is disabled with the tooltip "Add a Choice property to use a board" when the type has none.
- Boards need a connection, like all views.
- **Web:** columns in a horizontal scroller, HTML drag and drop on wide screens only. **GTK:** `GtkDragSource` and `GtkDropTarget` on cards and columns, plus the same menu.

### Typed headers on import

`POST /import` reads a note's front matter instead of dropping all of it when it has a `type:` that matches one of the importer's live types by name, ignoring case:

- The note gets that type. Each other key that matches a live property name, ignoring case, is parsed by the property's kind: text as is; number and rating as numbers; date as `YYYY-MM-DD`; choice by label; link as `[[Title]]` (or a list of them), resolved to a note in the same import or an existing note of yours with exactly that title, only when exactly one matches.
- Anything that doesn't match or doesn't parse is dropped silently, as all front matter is today. `title:` keeps working as now. No types or properties are ever created by an import.
- `rooms::seed` takes the props to write into the fresh snapshot, and the import indexes them in its transaction, as it does tasks.

So a notebook exported from Gnotes and imported again by the same person keeps its types and values.

### Tests

- Server: a `board` layout validates its `group_by`; import of a zip made by export restores type, each kind of value and links between notes of the same zip; a header with an unknown type or property is dropped and the note imports as before; a file with ordinary front matter imports as before.
- Web e2e: switch a Book view to Board, see three columns with counts, drag a card to Done and the note's Status is Done in the note and in History; "Move to" from the card menu does the same at phone width; "New Book" in Reading makes a Book with Status Reading; a viewer's card doesn't move.
- GTK e2e: `drive` moves a card and the server holds the new value.
- Screenshots: web `view:All books` desktop and phone, dark and light, against 3b; GTK the same view.

Effort: server S, web M, GTK M.

---

## Android

Not built by the builder of the phases above. Another agent owns `android/`; hand it this section once the phase's server work is merged. Android has no Loro, so everything goes over REST and nothing here works offline.

| Phase | Android work | Uses |
| --- | --- | --- |
| 0 | `Me` gains `daily_notebook_id`; `Ops.openToday` refetches `/api/me` and follows the three-step rule; a "Daily notebook" picker in the account menu | `GET /api/me`, `PATCH /api/me/daily` |
| 1 | The type chip and property grid of artboard **2c**, between the chips and the text; edit values with the platform pickers; choose a note's type among existing ones, including "No type"; "Other" read-only. **No "Add property", no New Type, no type editor**, although 2c draws an Add property button | `GET /api/types`, `GET /v1/notes/{id}`, `PATCH /api/notes/{id}/props`, `type_id` in `/api/tree` |
| 2 | Link values as chips that open the note, a title-search picker over the tree, the Linked by Property block; new notes get the notebook's default type through `POST /v1/notes` | `GET /api/notes/{id}/relations` |
| 3 | A Views group at the top of Notes; a view opens as a list of rows (title, then up to three property values per row); no filter editing | `GET /api/views`, `GET /api/views/{id}/notes` |
| 4 | A board as a column picker over the same list, with "Move to" on a card | `PATCH /api/notes/{id}/props` |

Each is S. Android refreshes a note's properties when it opens the note and after its own writes; it has no websocket.

## Where this differs from the canvas

- The canvas notes (sticky 2 and artboard 6) say properties live in the server's index and that offline edits would need their own queue. They live in the note's Loro document and merge like text.
- 2a draws a per-property icon (a stopwatch for Time). Icons are per kind.
- 2b's hint mentions the notebook default; that sentence and the checkbox arrive in phase 2.
- 2c draws "Add property" on Android; Android cannot change types in its first version.
- 3a and 3b draw the Table / Board switch on both; phase 3 ships without it.
- GTK puts the property grid above the title, not under it.
- A target you can't open reads "Unavailable note" whether it is trashed or not shared.

## Departures found while building

- **Phase 0, bad body is `400` by hand.** axum answers a body with a missing field with `422`, so `PATCH /me/daily` reads the JSON itself and answers `400` as specified.
- **Phase 0, web picker.** The Settings row is a native `<select>` (the control the key dialog's notebook list already uses) and its first option reads "Default (Daily)", the GTK wording, because the longer text was cut off at phone width.
- **Phase 0, GTK Today row.** It sits under Recent as specified; GTK has no Tags row, so the order is Search, Tasks, Recent, Today, Shared.
- **Phase 0, web offline.** The saved user (`gnotes.user` in the browser) is rewritten whenever the setting changes, so Today finds the picked notebook with no network.
- **Phase 1, reading the map.** `props::raw_map` reads the doc's whole value, not `doc.get_map("props")`: asking for a root container that isn't there registers it, and the next snapshot then carries its name, so a note nobody set a property on would no longer be byte-for-byte what it was.
- **Phase 1, history shape.** `GET /notes/{id}/history/{vid}` and the restore reply carry `type_id` as the map named it then (not the effective type) and `props` as the indexed values by property id.
- **Phase 1, a refused create.** `POST /v1/notes` with a bad `type` or `properties` makes the note, finds the request wrong, and deletes the empty note again, so a `400` leaves nothing behind.
- **Phase 1, other people's types.** An editor may set a note owner's type only when it is already one they can see (used by a note they can see), as the visibility table says; a sharee cannot pick an owner's unused type.
- **Phase 1, blank typed notes.** A note with no text and only properties still has no Markdown copy, like any blank note.
- **Phase 1, starter types.** The server makes Book, Recipe and Plant. Car service is left for the phase that needs it. "Add Starter Types" shows only while you have none of the three; the server makes whichever you lack.
- **Phase 1, web grid is a widget.** The grid is a CodeMirror block widget after the title line (its `eq` is always true and it ignores events, so the editor never rebuilds it), with a Svelte component mounted in it. Properties and type are written with commit origin `props`, which the undo manager excludes, so Undo never takes a value back.
- **Phase 1, GTK grid sits above the text.** The `GtkTextView` can't hold a widget at the top without a character in the buffer, so the chip and grid sit in a fixed column above the scrolled text instead of scrolling with it. The data model is unchanged.
- **Phase 1, GTK date entry.** A date is typed as `YYYY-MM-DD` in a popover with Today and Clear, not picked from a calendar.
- **Phase 1, move to a server.** GTK's Move to a Server copies the notes' types with their ids before the notes, so a note's `props` map still points at them.
- **Phase 1, the cursor e2e flake.** The web e2e check on a remote cursor read its position before the other client's end-of-document presence had arrived, so it compared against a stale rectangle under load. It now waits until the cursor has reached the document end. It was a test race, not a product bug.
- **Phase 2, starter types.** Car service now ships too (Belongs to link, Date, Odometer, Cost, Next due), so the server makes four starters.
- **Phase 2, a default type a sharee cannot use.** `POST /v1/notes` falls back to a note with no type when the notebook's default is not usable by the creator, rather than failing the create.
- **Phase 2, multi is fixed once made.** A link property's "More than one" setting is chosen when the property is added; changing it later answers `400`, since a single id and a list cannot be converted safely.
- **Phase 2, GTK Linked by Property.** GTK has no Linked From list, so the reverse list is a quiet capped-height block under the text, hidden while nothing points at the note, refetched when the tree or a property changes.
- **Phase 2, design tokens.** The GTK stylesheet now loads the generated token files (dark values while the theme is dark) and gives `type-chip`, `props-grid`, `status-pill` and `pill-*` real rules; choice values are pills. The web typed-note components use the type, space and radius tokens, and the strong pill uses `fg` on `view-bg`, so it turns in dark mode.
- **Phase 3, filter editor is a dialog.** Adding or editing a condition opens a small dialog (field, operator, value) on web and GTK, not an inline row, so it fits at phone width.
- **Phase 3, saved run is lenient.** A saved view runs through the same query as `POST /query` but skips what no longer exists (a deleted property, a removed option) and reports it in `ignored`, where an ad-hoc `/query` with the same input answers `400`.
- **Phase 3, view equality ignores key order.** The server returns JSON with sorted keys, so "Edited" compares a canonical, key-sorted form rather than the text.
- **Phase 3, Tags column hides when empty.** A Tags column in a layout shows only when some row in the result has a tag.
- **Phase 3, web phone layout is a container query.** Below a 560px pane the table turns into one card per row (title, then "Label value" pairs, empty values left out), decided by the pane's own width rather than the viewport, so it also holds beside the sidebar.
- **Phase 3, GTK condition editor limits.** A link property offers only "is empty" / "is not empty", and a multi-choice property is filtered with "has" only; richer link and multi-choice conditions are web-only for now.
- **Phase 3, GTK narrow view is a list of cards.** Under a 560px pane the ColumnView is swapped for a boxed list of the same rows (title, a dim line of plain values, pills and stars, numbers labelled), the same rule as the web. This replaces an earlier sideways-scrolling table. Above that width the ColumnView keeps its 220px title column and scrolls sideways if the columns are wider than the pane.
- **Phase 3, no resting "Saved".** The state bar shows only "Not saved yet", "Edited" or the offline note; a saved, unchanged view shows nothing (web and GTK).
- **Phase 3, views from the server only.** Views are read and written through `/views`; there are no v1 write endpoints for them.
- **Phase 4, board edits need a connection.** A card moves, and "New <type>" makes a note, over REST (`PATCH /notes/{id}/props`) rather than through the note's document, so both are online-only on web and GTK and say "Needs a connection" otherwise. Table views and the editor keep working offline.
- **Phase 4, who can move a card.** Web and GTK read the viewer's role from the notes tree (a note shared on its own has no notebook), so a viewer's cards have no drag handle, no Move menu and no right-click menu.
- **Phase 4, GTK switch placement.** The Table/Board switch sits beside the count in the page body, not in the headerbar, because a headerbar with the switch, New and the menu cut the view's name to "Boo..." at phone width. The web keeps it in the headerbar; the design system leaves a container's place to the platform, and `docs/design/DIVERGENCES.md` records it.
- **Phase 4, the board hint follows the width.** A wide pane says dragging changes the property; a narrow one (web phone, GTK under 560px) says "Use ⋮ › Move to to change a book's status." and puts it above the board, so a short column leaves no gap before it.
- **Phase 4, GTK real drag is untested.** The headless Sway in the e2e harness exposes no IPC socket here, so a synthesised pointer drag could not be driven; moves are tested through the drive command and the drop handler shares its code (`move_card`).
- **Phase 4, boards load up to 500 notes.** A board asks for 500 rows at a time (a table 200) with Load More after that, so a column is not silently short.
- **Phase 4, moving is by drag, menu or right-click.** On web, drag is off on a phone and the card's menu ("Move to <option>") is the way; GTK offers both everywhere, since a GTK drag follows a mouse or a long press. A card dropped on "No <property>" clears the value.
- **Phase 4, board layout rules.** The server rejects a board whose `group_by` is not a live choice property, a board with `columns`, more than three `card` properties, the group among them, or a table carrying `group_by` or `card`. A saved board whose property was later removed runs, and shows "Nothing to Group By" with a way back to a table.
- **Phase 4, typed import.** A `type:` header matches the importer's own type by name (ignoring case). Headers other than `type`, unknown properties and values that do not fit (a word for a number, an unknown option) are dropped, not errors; a `[[Title]]` link resolves against the importer's notes and the other notes in the same import.

## Phases and effort

S is 1 to 3 focused working days, M is 4 to 8. Android is extra and S per phase.

| Phase | Server | Web | GTK | Total |
| --- | --- | --- | --- | --- |
| 0. Daily notebook setting | S (under a day) | S | S | about 3 days |
| 1. Typed notes | M | M | M | about 3 weeks |
| 2. Relationships, default type | S | S | S | about 1 week |
| 3. Saved views, table | M | M | M | about 3 weeks |
| 4. Board, typed import | S | M | M | about 2 weeks |

About 9 weeks for one builder across server, web and GTK. Phases 0 and 1 together are the first useful release.

Risks:

- **Phase 1 carries most of the risk**: the map in two clients' Loro handling, the editor widget in the web app, restore, and the index. If the web block widget fights CodeMirror, fall back to GTK's placement (grid above the title) rather than changing the data model.
- **Index drift** is handled the way it is for tasks: the index is rebuilt from the docs by `props::backfill`, and never read as the truth for a note that is open.
- **Type edits** only hide values. Nothing a person typed is destroyed by removing a property, changing a note's type or deleting a type.
