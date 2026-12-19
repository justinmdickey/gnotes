# Gnotes API

Let an agent or script find, read and write notes as you. Everything is JSON under `/api/v1`.

## Get a key

In the app, open **Account → API Keys → New API Key**. Pick:

- **Read only**: search and read notes. Any request other than `GET` is refused.
- **Add only**: also make notes and add to the end of a note (`POST /notes`, `append`, attachments, `POST /tasks`). It can never edit existing text, move, rename, trash or delete; those answer `403`.
- **Read and write**: also make, change, move and trash notes.

A key can also be limited to **one notebook**. It then works in that notebook and the notebooks inside it, and sees nothing else (see "Limiting a key to a notebook").

The key (`gnk_…`) is shown once. Send it with every request:

```sh
export GNOTES=https://notes.example.com
export KEY=gnk_...
curl -H "Authorization: Bearer $KEY" $GNOTES/api/v1/me
```

A key acts as you: it sees what you see, including notes and notebooks shared with you, with your role on each. Revoke it in the same place; it stops working at once. Keys can't reach your account, sharing or admin settings.

## Add only keys

An Add only key is for agents you trust to write down things but not to rewrite your notes. The server enforces it, not the client:

- Only `GET` and `POST` get through; `PATCH` and `DELETE` are `403` before anything else runs. `POST /notebooks` is refused too, so a key can't make notebooks.
- `append` is the only way it changes a note's text. The new text must start with the text the note holds at that moment, checked under the note's lock, so nothing already written is removed or altered. Two agents appending at once both land, one after the other.
- Keys never use the live (WebSocket) connection, the only other way into a note's text. It takes the app's own login, and a key is refused there with `401`. So there is no way to send an edit that changes or removes existing text.

## Limiting a key to a notebook

Pick a notebook when you make the key. The key then covers that notebook **and the notebooks inside it**, as they are now (a notebook added inside later is covered too).

- `GET /notebooks`, `/notes`, `/search` (both modes) and `/tasks` list only what's inside. Notes at the top level, in other notebooks, or only reachable by a share outside the limit are left out.
- Any id outside the limit answers `404`, the same as one that doesn't exist, so a key can't learn what else is there. This holds for reading, writing, moving to a notebook outside, and `notebook_id` in a query.
- `POST /notes` and `POST /notebooks` without a notebook make it directly in the key's notebook. `POST /tasks` (your top-level Inbox) answers `403` for a limited key; use `append` on a note instead.
- If the notebook is trashed or deleted, the key sees nothing; it never becomes unlimited.
- You can only limit a key to a notebook you can see.

Edits a key makes show in the note's History as "Added by agent key '<name>'", apart from your own, and stay labelled after the key is revoked.

## Endpoints

| Method and path | Does |
| --- | --- |
| `GET /me` | Who the key acts as, and its key: `name`, `scope` (`read`, `add` or `write`) and `notebook_id` (`null` for all notes); `user.daily_notebook_id` is the notebook the person picked for Today (`null` when unset, or outside the key's notebook) |
| `GET /notebooks` | Notebooks you can see, A–Z |
| `POST /notebooks` | Make a notebook: `{ "name", "parent_id"? }` |
| `PATCH /notebooks/{id}` | Rename a notebook, move it, or both: `{ "name"?, "parent_id"? }`. `default_type_id` (the owner only; one of their live types, or `null`) sets the type new notes in it start with (a full key, on a notebook inside its limit); `/tree` notebooks carry it |
| `GET /notes/{id}/relations` | Notes you can see whose link properties point at this one, grouped: `{ "groups": [{ "type_id", "type_name", "prop_id", "prop_name", "notes": [{ "id", "title", "notebook_id", "updated_at" }] }] }` |
| `GET /types` | The note types you can see: yours, and other people's that a note you can see uses. Each has `id`, `owner`, `name`, `icon`, `updated_at`, `deleted`, `note_count`, `properties` and `removed_properties` (see "Typed notes") |
| `POST /types` | Makes a type: `{ "name", "icon"?, "properties"? }`, each property `{ "name", "kind", "options"?, "unit"?, "unit_before"?, "multi"? }`. Same checks as the app (kinds, 30 options, 20 properties, unique names). Full keys with no notebook limit only. Reads back the type as `GET /types` lists it |
| `PATCH /types/{id}` | Changes one of your types: `{ "name"?, "icon"?, "properties"? }`. `properties` is the whole ordered list; give a known property's `id` to keep it (its kind can't change), leave one out to remove it (its values stay in the notes). Same key rule as `POST /types` |
| `DELETE /types/{id}` | Removes one of your types. Notes keep their values. Same key rule |
| `PATCH /notes/{id}/props` | Sets a note's type and values and nothing else: `{ "type"?, "properties"? }`, as on `PATCH /notes/{id}`. Replies `{ "type_id", "props", "version" }`. Full keys, on a note inside the key's notebook |
| `GET /views` | Your saved views: `{ "views": [{ "id", "name", "query", "layout", "updated_at", "count" }] }`; `count` is how many notes each holds (inside a key's notebook limit) |
| `GET /views/{id}/notes` | Runs one of your saved views: `{ "total", "type_total", "ignored", "rows": [{ "id", "title", "notebook_id", "updated_at", "pinned", "tags", "props" }], "links" }`. Query: `limit` (200, max 500), `offset`. `props` is the stored values by property id (see `GET /types`); `links` maps link targets you can see to their titles |
| `GET /notes` | Notes you can see, newest change first. Query: `notebook_id`, `type_id`, `limit` (100, max 1000). Each has `type_id` (`null` for a plain note) |
| `POST /notes` | Make a note: `{ "notebook_id"?, "text"?, "type"?, "properties"? }` |
| `GET /notes/{id}` | A note with its text |
| `PATCH /notes/{id}` | Change its text, type or properties, move it, or any of these: `{ "text"?, "version"?, "notebook_id"?, "type"?, "properties"? }` |
| `POST /notes/{id}/append` | Add `{ "text" }` at the end, after a blank line |
| `DELETE /notes/{id}` | Move a note you own to the trash (restorable for 30 days) |
| `GET /search?q=` | Notes that match, best first. Query: `mode` (`words` or `meaning`), `limit` (20, max 50) |
| `GET /tasks` | Checkbox lines in every note you can see, by due date. Query: `done` (`true` or `false`), `due_before` (`YYYY-MM-DD`) |
| `POST /tasks` | Add `{ "text", "due"?, "time"?, "repeat"? }` as a task at the end of your Inbox note (made the first time); answers with the note |

Leave out `notebook_id` to work at the top level. On `PATCH`, `"notebook_id": null` moves a note to the top level, and `"parent_id": null` a notebook.

## Notes are Markdown

A note is its text. Its title is the first line, so to rename a note, change its first line.

```sh
curl -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"text": "# Standup\n\n- Shipped the API"}' $GNOTES/api/v1/notes
```

```json
{
  "id": "019a0b6e-…",
  "notebook_id": null,
  "title": "Standup",
  "owner": "Justin",
  "role": "owner",
  "updated_at": "2026-10-06T14:03:51.123Z",
  "pinned": false,
  "version": "AQHx…",
  "text": "# Standup\n\n- Shipped the API"
}
```

A note's reply also carries `type` (`{ "id", "name", "icon" }`, or `null`) and `properties`, described next.

Writes go through the note's live session, so anyone with it open sees the change as it happens.

## Typed notes

A note can have a type (Book, Recipe), a named list of properties the person made in the app. Values live with the note, so they sync, appear in its history and are written into the Markdown copy as a header. `GET /types` lists the types. A note's reply lists every property of its type, in order, empty ones with `null`:

```json
"type": { "id": "019b…", "name": "Book", "icon": "book" },
"properties": [
  { "id": "019b…", "name": "Author", "kind": "text", "value": "Richard Powers" },
  { "id": "019b…", "name": "Status", "kind": "choice", "value": "Reading", "option_id": "019b…" },
  { "id": "019b…", "name": "Rating", "kind": "rating", "value": null }
]
```

A plain note has `"type": null` and `"properties": []`. Kinds are `text` (one line, up to 500 characters), `number`, `date` (`YYYY-MM-DD`), `choice` (its `value` is the option's label) `rating` (1 to 5) and `daterange` (its `value` is `{ "start", "end" }`, `null` for an end left open, or `null` when neither is set; send the same object, a two-item list or `"start/end"`). `link` points at another note (add `"multi": true` on the property for a list): its `value` is `{ "id", "title" }`, or a list of those; targets you can't see, or that are in the trash, are left out. More kinds may be added, so ignore ones you don't know.

To set them, send `type` (a type's id or name, or `null` to remove it; the values stay in the note) and `properties` (an object keyed by property name or id, `null` clearing one) on `POST /notes` or `PATCH /notes/{id}`. A choice takes its label or option id, a rating `0` to clear. A type must be one of the note owner's; a bad value is `400` naming the property and nothing is written. Add only keys can set them on a note they create, never on an existing one. A link takes a note id (a list of ids for a multi link, at most 50, no repeats) of a note you can see, never the note itself. `GET /notes/{id}/relations` lists the reverse side. `POST /notes` in a notebook with a default type applies it when the request names no `type`. Types are made with `POST /types` (full keys only; a key limited to a notebook can't, as types belong to the whole account) or in the app. A key limited to a notebook sees only the types in use on notes inside it.

## Editing without overwriting people

Send back the `version` you read along with the new text. Your change is merged with anything written since, the way two people typing at once are merged.

```sh
curl -s -H "Authorization: Bearer $KEY" $GNOTES/api/v1/notes/$ID > note.json
version=$(jq -r .version note.json)
# …work out NEW_TEXT from the note's .text…
jq -n --arg text "$NEW_TEXT" --arg version "$version" '{text: $text, version: $version}' |
  curl -X PATCH -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" -d @- $GNOTES/api/v1/notes/$ID
```

Without `version`, your text replaces whatever the note holds now. To only add, use `append`, which never needs a version:

```sh
curl -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"text": "- 14:05 deploy done"}' $GNOTES/api/v1/notes/$ID/append
```

## Attach a file

Any file type, up to 50 MB. Send it as a multipart `file` field; the answer's `markdown` is the link to put in the note — a plain `[name](att:id)`, which the app draws as a chip and the server sends back as a download (or a sandboxed inline view for a PDF):

```sh
curl -H "Authorization: Bearer $KEY" -F "file=@manual.pdf" $GNOTES/api/v1/notes/$ID/attachments
# { "id": "01a0…", "filename": "manual.pdf", "markdown": "[manual.pdf](att:01a0…)" }
```

## Search

`mode=words` (the default) finds notes with every word, as prefixes; matched words are wrapped in `**` in the snippet. `mode=meaning` finds notes about what you asked, even without its words. It needs Semantic Search set up in the admin's AI Services, and answers `409` otherwise.

```sh
curl -H "Authorization: Bearer $KEY" "$GNOTES/api/v1/search?q=deploy+checklist"
```

```json
[{ "id": "019a…", "title": "Release", "snippet": "…the **deploy** **checklist** before tagging…" }]
```

## Tasks

A task is any checkbox line in a note: `- [ ] Call the plumber @2026-10-20`, kanban cards included. `GET /tasks` lists them from every note you can see, soonest due first, with the note they're in and the line they're on. `due` comes from an `@YYYY-MM-DD` in the line and is left out of `text`; `column` is the board column for a card. To tick one, change the note's text: read it, change `- [ ]` to `- [x]` on that line, and `PATCH` it with the version you read.

A time right after the date makes the task a reminder: `- [ ] Call the plumber @2026-10-20 14:30` has `"time": "14:30"`, 24-hour, in the reader's own time zone. `every day`, `every weekday`, `every week` or `every month` after the date or time makes it repeat (`"repeat": "week"`); ticking a repeating task in the app moves its date to the next one and leaves it open. A client that shows notifications itself can schedule them from `due` and `time`.

```sh
curl -H "Authorization: Bearer $KEY" "$GNOTES/api/v1/tasks?done=false&due_before=2026-10-21"
```

```json
[{ "note_id": "019a…", "note_title": "Garage", "notebook_id": "019a…", "line": 3, "text": "Call the plumber", "done": false, "due": "2026-10-20", "time": "14:30", "repeat": null, "column": null }]
```

## Errors

Errors have a status and a JSON body saying what went wrong:

```json
{ "error": "forbidden", "message": "This key can only read; make a Read and write key to change notes" }
```

| Status | Means |
| --- | --- |
| 400 | The request is wrong: a missing or unknown field, or a `version` this note never had |
| 401 | No key, or a wrong or revoked one |
| 403 | Not allowed: a read-only key writing, an Add only key changing or deleting, or a note you can only view |
| 404 | No such note or notebook, or you can't see it (or it's outside the notebook the key is limited to) |
| 409 | Can't right now, e.g. search by meaning isn't set up. When an AI service failed, the body also has `reason` (`offline`, `unreachable`, `timeout`, `rate_limit`, `auth` or `error`) and `upstream`, the service's own one-line message or `null`; `message` already says it in plain words |

## Details

- Ids are UUIDs. Times are RFC 3339 in UTC.
- `role` is `owner`, `editor` or `viewer`. Editors can change text and move notes; only owners trash them.
- `pinned` says whether a note sits at the top of lists in the app. Pinning happens there, from a note's actions; the API reads it but doesn't change it.
- A note holds at most 1 MB of text.
- Attachments (photos, voice memos) show in the text as `![Photo](att:<id>)`. Keep those lines when you rewrite a note; the API doesn't upload or download attachments yet.
- `/api/v1` only grows: new endpoints and fields may appear, but what's here won't change shape.
