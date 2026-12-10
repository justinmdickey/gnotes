# Typed notes, properties, relationships and saved views

Scoping spec. Nothing here is built. It covers four features from the design canvas ("gnotes: borrowed from Tolaria", artboards 2 to 4 and 6): typed notes with properties, relationships between notes, and saved views. Scoped API keys (artboard 5) are built and are not part of this.

The recommendation in one paragraph: keep properties **inside the note's Loro document as a map beside the text**, index them into SQL the way tasks and tags are indexed, and run views as a small JSON filter against that index. That is the only option where offline edits merge, history and restore cover them, and the plain Markdown copy can still carry them as a header. Build in four phases; phase 1 alone (a type with a few properties on a note) is useful and ships without views.

## What exists today that this builds on

- A note is one `LoroText` named `body`, in a `LoroDoc` per note (`docs/DESIGN.md`, "Note content"). Title and preview are caches of the first line.
- Derived data (tasks, links, tags) is parsed from the text on every update and written to SQL tables (`note_tasks`, `note_links`, `note_tags`), for lists and search. The doc stays the source of truth.
- Clients edit offline and merge by Loro. New notes made offline are queued and sent with `POST /notes {id}`.
- Visibility for any list is one SQL fragment (`visible_notes!`), so lists follow sharing and API-key notebook limits without each route redoing it.
- Plain Markdown copies are written by `export.rs`, one file per note, for backup and leaving the app.
- Import drops YAML front matter and keeps its `title:`.

## Decision 1: where properties live

Options considered:

| | Merges offline | History and restore | Markdown copy | Title and AI features | Cost |
| --- | --- | --- | --- | --- | --- |
| A. SQL index only (a table the server owns) | No. Needs its own offline queue and conflict rules | Separate history to build | Server writes the header | Untouched | Smallest server change, but offline editing needs a second sync system in three apps |
| B. Front matter in the note text | Yes, as text | Free | The text is the file | Breaks: title is the first line, Tidy Up and Edit with AI rewrite the whole text and can eat the header, import strips it today | Every editor has to hide or fold a YAML block; two devices editing the same value merge character by character into nonsense ("DoneReading") |
| C. A `LoroMap` named `props` in the same doc, indexed into SQL | Yes, per property | Free: a version is the doc's frontiers, which cover every container | Server writes a header into the copy | Untouched: the text is still only the text | Clients need the map in their Loro doc, and restore must write the map back as well as the text |

**Choice: C.** Each property is one key in the map, so two devices editing different properties merge cleanly and two editing the same one resolve to last writer by Loro's rules, whole value, never half of each. The text keeps its meaning, so title, preview, Tidy Up, search, the add-only rule and every existing client keep working. Old clients ignore a container they don't know.

The SQL side is a derived index like tasks: on every update the room reads the map and rewrites that note's rows. Views and filters read only the index. If the index is lost it is rebuilt from the docs, like `tasks::backfill`.

Map shape (all keys are strings, values are JSON-like):

```
props
  type            "<type id>"                  which type, if any
  p.<prop id>     value                        one key per property, id stable across renames
```

Values by kind: text and choice are strings, number is a number, date is `YYYY-MM-DD`, rating is an integer 1 to 5, link is a note id string (or a list of them when multi). Absent key means empty.

## Decision 2: offline merge behaviour

Because the map lives in the doc, nothing new is needed for offline: the same join, catch-up and push paths carry it. Rules:

- Different properties edited on two devices: both kept.
- The same property edited on two devices: last writer wins, whole value. The loser's value is still in history.
- Setting a type on one device while another edits that note's properties: values stay; ones not in the type are kept as orphans and shown under "Other" (never deleted by a type change).
- A device offline can edit values of types it already has cached. It cannot create or edit type definitions offline (they are server data, below); the "New Type" button is disabled with a quiet "needs a connection". This avoids a second queue.
- Views run on the server, so they need a connection. Offline, a client can still show a view's last result from its cache, marked stale. (Offline views over the locally saved notes is possible later, since every note is already saved, and is not planned here.)

What goes wrong: an old client (before this feature) that rewrites the doc from a snapshot it holds can drop the unknown container if it re-exports from a text-only model. The web and GTK clients use the Loro doc directly and keep unknown containers; Android currently uses REST, not Loro, so it never touches the map. Add a test that an old-style text-only write does not clear `props`.

## Decision 3: how types are defined

A type is a name, an icon, and a list of properties (id, name, kind, options for choices, single or multi for links). Where it lives:

- **Per person, stored on the server** (`note_types`, owned by a user), edited in Settings or from "New Type" in the type picker. Nothing is global, so no admin step.
- **A note carries its type id; a note's type definition is resolved through the note's owner.** Someone a note is shared with reads and edits its property values but cannot edit the type. The API sends the type definition inside the note response, so the receiving client needs nothing of its own. This avoids the hard question of "whose Book is this" in shared notebooks: it is the owner's, always.
- Property ids are UUIDs, so renaming a property or reordering them never orphans values.
- A starter set (Book, Recipe, Car service, Plant, from the canvas) is offered once per person and copied to them, so editing yours never changes anyone else's.
- Deleting a type clears `type` on its notes; their values stay as orphans, so it can be undone by remaking the type with the same property ids is not promised (say so in the confirmation).
- Notebook defaults ("new notes in Recipes start as a Recipe", from artboard 2b): a nullable `default_type_id` on the notebook. Phase 2.

Trade-off accepted: two people who both keep recipes have two Recipe types. That is simple and predictable; a shared type library is a later question.

## Decision 4: the query model for views

A view is a saved question, stored per person (`saved_views`: id, owner, name, query JSON, layout JSON, position). It never changes notes. The query is a small JSON structure, not a text language:

```json
{
  "type": "<type id>",
  "where": [
    { "prop": "<prop id>", "op": "lt", "value": 30 },
    { "prop": "tag", "op": "is", "value": "vegetarian" },
    { "prop": "notebook", "op": "in", "value": "<notebook id>" }
  ],
  "sort": [{ "prop": "<prop id>", "dir": "asc" }],
  "group_by": "<prop id>"
}
```

- Operators, by kind: `is`, `is_not`, `contains` (text), `lt` `gt` `between` (number, date, rating), `empty`, `not_empty`, and for links `points_to`. All conditions are AND. One level of OR is a later extension; the format leaves room (`any: [...]`).
- Built-in pseudo-properties: `notebook` (it or its sub-notebooks), `tag`, `updated`, `title`, `pinned`.
- Execution: one SQL query joining `notes` to `note_props` (typed columns: `text_value`, `num_value`, `date_value`, `link_note_id`, so sorting and range filters are real SQL), always inside `visible_notes!()`. A view therefore obeys sharing, trash, and an API key's notebook limit for free, and cannot show a note you couldn't open.
- Layout is separate from the query: `table` (columns, order) or `board` (group by a choice property). A board is a table grouped. Dragging a card sets the group property of that note (a normal property edit, so it merges and appears in history) and is the one place a view writes.
- Paging: 100 rows, cursor by sort key. Counts ("4 of 6 recipes") come from the same query.
- Not supported at first: formulas, rollups, cross-note aggregation, free text query language. These are where such features usually sprawl.

## Relationships

A relationship is a property of kind "Link to a note" (artboard 4: Belongs to, Related). It stores a note id, indexed in `note_props.link_note_id`.

- **Related** is a free multi-link property; **Belongs to** is a single link. Both are ordinary properties on a type, not special cases.
- The reverse side ("every service that belongs to Audi TT") is a query on the index: notes whose link property points here, grouped by the property's name. The note screen shows it next to Linked From, which stays exactly as it is (links written in the text).
- A target you can't see is shown as "a note you can't see" with no title, so shared notes don't leak titles. A trashed target shows as removed; restoring the target restores the link.
- Moving or renaming a target never breaks a link (it is an id).
- No cycle checks and no cascade: deleting a note leaves dangling ids, shown as removed.

## What the Markdown copy carries

The copy under `data/export/` stays the one-way backup mirror. For a typed note it starts with a header:

```
---
type: Book
author: Richard Powers
status: Reading
started: 2026-11-12
belongs_to: "[[Audi TT]]"
---
# The Overstory
...
```

- Keys are the property names, values plain (dates ISO, links as `[[Title]]`, lists as YAML lists). Choices write the option label.
- Only the copy gets the header. The note text and the Loro doc do not, so the app's title, preview and search are unaffected.
- Notebook export (zip) uses the same header, so leaving the app keeps properties readable in any Markdown tool.
- Import already drops front matter. Round trip is optional and gated: a header carrying `type:` that matches one of the importer's types fills properties by name; anything else is dropped as today. Phase 4.

## API changes

All additive. `/api/v1` only grows (a public contract); the app's own routes change freely.

- Note responses (v1 and the app): `type` (id or null), `properties` (object keyed by property id, with display names in the type definition), and an embedded `type_def` so a reader needs no second call. Lists get `type` only.
- `PATCH /notes/{id}`: accepts `type` and `properties` (a partial object; `null` removes a key). Writes go through a new `write_props` beside `write_text_by`, with the same author and key attribution. History shows "Added by agent key" for them too. An add-only key may set properties only on notes it creates in the same request; it cannot change existing values (setting a value is a change).
- `POST /notes`: accepts `type` and `properties`.
- `GET/POST /types`, `PATCH/DELETE /types/{id}`: your types. v1 reads them; writes are `write` keys only.
- `GET/POST /views`, `PATCH/DELETE /views/{id}`: saved views. `GET /views/{id}/notes` runs one; `POST /query` runs an ad-hoc query body without saving. v1 gets read access for keys, honoring the notebook limit.
- Restore (`POST /notes/{id}/history/{vid}/restore`) writes the version's props back along with its text.
- `/me` and `docs/API.md` get the new fields documented in the same change.

## Phased plan

Estimates are focused working days for one person who knows the codebase; "S" 1 to 3, "M" 4 to 8, "L" 9 to 15. Android has no Loro today (it talks to `/api/v1`, and reads and writes properties through `PATCH`), which makes its share smaller but means no offline property editing there.

| Phase | Ships | Server | Web | GTK | Android | Why this order |
| --- | --- | --- | --- | --- | --- | --- |
| 1. Typed notes, smallest slice | Types (text, number, date, choice), the property header on a note, type picker, starter types, index table, v1 fields, history and restore covering props | M (map, `write_props`, index, `note_types`, migration, tests for merge, restore, old-client text write) | M (header panel, picker, type editor in Settings) | S (read-only header, edit values, no type editor) | S (show and edit values via PATCH) | Useful alone: a Book note has an author and a status in a fixed place. Everything else reads this. |
| 2. Rating, link kinds, relationships | Rating and "Link to a note" kinds, Belongs to and Related, the reverse list on the note, notebook default type | S | S | S | S | One more kind each plus one reverse query. Cheap once phase 1 exists. |
| 3. Saved views, table only | Filter bar, table layout, views in the sidebar, `POST /query`, `saved_views` | M | M | M | S (read a view as a list) | The table alone is the first slice of views, per the canvas summary. |
| 4. Board layout and Markdown round trip | Board with drag to set Status, import of typed headers, shared-header export for zips | S | M (drag on touch is the hard part) | M | S | Polish on top of working views; the copy header itself ships in phase 1 as it is server-only. |

Totals: server about M+S+M+S, web M+S+M+M, GTK S+S+M+M, Android S each. Roughly 7 to 9 weeks for one person across all three apps; phase 1 alone is roughly 2 weeks. The canvas ordering (keys, properties, relationships, views) matches.

Risks worth naming:

- Phase 1 is the real cost: the map in three clients' Loro handling (Android excepted), restore, and the index. If the map turns out awkward in the web editor's Loro binding, fall back to option A for phase 1 and accept online-only property edits (loses the offline requirement).
- Index drift: like tasks, it is rebuilt from docs; add the backfill and a startup consistency check.
- Type edits that remove a property only hide values; nothing is destroyed.

## Open questions for Justin

1. Should a recipe or book type be shared with the people you share a notebook with, or is "your own types, they only see the values" enough? (The spec assumes the second.)
2. Is it fine that properties can only be edited offline for types the device has already seen, and that making or changing a type needs a connection?
3. Should the Android app edit properties in the first release, or only show them?
4. Do you want the property header at the top of the exported Markdown files for every typed note (the spec says yes), even though other tools will show it as raw text?
5. Which comes first for you: a few types on notes (phase 1), or views, given views are useless without types? If views matter most, the table-only view in phase 3 could be pulled ahead of relationships.
