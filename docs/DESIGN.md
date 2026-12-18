# Gnotes design

Gnotes is a self-hosted Markdown notes app. One server holds a household's accounts and notes. Phones and desktops use an installable web app (PWA) that works offline and edits live with other people. A native GTK client for Linux desktops speaks the same protocol.

## Decisions

| Topic | Decision |
|---|---|
| Hosting | Self-hosted server. One binary or Docker image, SQLite, one data folder. |
| Clients | The PWA everywhere, and a GTK4/libadwaita client for Linux desktops. |
| Sync | Loro CRDT, one Loro document per note, over a websocket. |
| Live editing | Full live: edits, remote cursors and presence from day one. |
| Sharing | Single notes and whole notebooks, with other accounts on the same server only. |
| Roles | Owner, editor, viewer. |
| Encryption | TLS in transit. No end-to-end encryption, so the server admin can read notes. |
| Speech-to-text | The server forwards voice memos to an external OpenAI-compatible transcription API (e.g. faster-whisper). The note keeps the recording and the transcript. |
| AI summaries | On demand: Summarize in a note's actions sends the whole note to an OpenAI-compatible chat API (local or hosted) the first time it's asked for, and shows the gist, key points and action items read-only in a sheet. Kept in `note_summaries` beside the note, not in its text, with a hash of the text it covers so the sheet can say when the note has changed. |
| AI Tidy Up | On demand, from the note's actions or `/tidy`: the summary chat model improves a note's structure and formatting (headings, grouping, lists, tables, fenced code with its language). It may move and add, never remove: the server refuses any result that lost something, and the app shows the result for the user to apply. See [Tidy Up](#tidy-up). |
| AI edits | On demand: Edit with AI (in the note's actions) rewrites the whole note as you ask, and may remove things; the AI Prompt block (`/ai`) writes new text at one spot in the note. Both use the summary chat model and only ever change the note through the editor. See [Edit with AI and the AI Prompt block](#edit-with-ai-and-the-ai-prompt-block). |
| Text from photos | On demand: Get Text on a photo (on hover, always on touch) sends it to an OpenAI-compatible chat API with a vision model (e.g. Ollama or llama.cpp on local hardware), and the text it reads goes under the photo. |
| Tasks | A task is a checkbox line in any note, kanban cards included; the note's text stays the only source. The server indexes them (`note_tasks`, `server/src/tasks.rs`) whenever a note's tasks change, and the Tasks tab lists every open one you can see: a chip per top notebook (plus Shared, Notes and All, the pick remembered per device), a section per sub-notebook, soonest due first (`@YYYY-MM-DD` in the line). Ticking one there edits the note's latest text on the server and refuses (409) if that line changed. A time after the date (`@2026-12-10 14:30`, the reader's own wall time) makes a task a reminder; `every day|weekday|week|month` after that makes it repeat, and ticking a repeat moves its date on and leaves it open. Tasks shows reminders due within the hour, and ones that came in the last day, as Up Next with a countdown. |
| AI search | Optional. Notes are embedded in chunks through an OpenAI-compatible embeddings API, in the background after edits settle. Scribe is a chat with your notes on the summary chat model: it searches them by words and meaning when it needs to, shows what it found, and streams an answer with links to them; at a level that can act it changes your notes and notebooks. See [AI search](#ai-search). |

**CRDT** (conflict-free replicated data type): a data structure where edits made on different devices, even offline, merge automatically without conflicts.

## Stack

- **Server:** Rust, axum, tokio, sqlx (SQLite), `loro`, argon2. It serves the built PWA itself.
- **PWA:** TypeScript, Svelte 5, Vite, CodeMirror 6, `loro-crdt`, `loro-codemirror` (sync, remote cursors, collaborative undo), vite-plugin-pwa.
- **Styling:** Adwaita-like CSS with light and dark themes that follow `prefers-color-scheme`.

Server and PWA use the same Loro binary update format, which is what lets a native client plug in later.

## Data model

Structure (notebooks, note placement, permissions) lives in SQL and is changed through REST. Only note content is a CRDT. Moving or renaming things goes through the server, which keeps permission checks simple.

```
users         id, username, display_name, password_hash, is_admin, created_at,
              daily_notebook_id? (the notebook Today uses)
sessions      token_hash, user_id, created_at, expires_at, user_agent
notebooks     id, owner_id, parent_id?, name, created_at, updated_at, deleted_at?
notes         id, owner_id, notebook_id?, title, type_id?, created_at, updated_at, deleted_at?
note_snapshots note_id, snapshot BLOB, version BLOB, updated_at
note_updates  note_id, seq, data BLOB, user_id, created_at
note_versions note_id, version BLOB, user_id?, created_at
note_types    id, owner_id, name, icon, properties (JSON), position, created_at, updated_at, deleted_at?
note_props    note_id, prop_id, ord, text_value?, num_value?   (an index of the doc's props map)
shares        id, resource_type ('note'|'notebook'), resource_id, user_id,
              role ('editor'|'viewer'), created_by, created_at
attachments   id, note_id, uploader_id, filename, mime, size, sha256, created_at
```

- All ids are UUIDv7 (time-ordered), stored as text.
- `notes.title` is a cache taken from the first line of the note. The server updates it after each change.
- A note with no `notebook_id` sits at the owner's top level.
- `deleted_at` means the item is in the trash. The server permanently deletes items that have been in the trash for 30 days.

### Note content

Each note is a `LoroDoc` with one `LoroText` container named `body` holding the Markdown. The server stores:

- **`note_snapshots`:** a full snapshot and its version vector (a compact record of which edits a copy already has).
- **`note_updates`:** an append-only log of updates since that snapshot, tagged with the user who sent each one. This is the basis for "who changed what" history.

Compaction: when a note's room closes, or after 500 logged updates, the server writes a new snapshot and deletes the log rows it covers.

### Typed notes

A note can have a type. The definition (name, icon, ordered properties of kind text, number, date, choice, rating) lives in SQL, in `note_types.properties`; the values live in the note's own doc, in a root `LoroMap` named `props` beside `body`: a `type` key (the type's id) and one `p.<property id>` key per value, absent meaning empty. Why there: values merge offline per property, history and restore come free (a version's frontiers cover the map), and the title and the AI features are untouched. `server/src/props.rs` indexes the map into `note_props` and `notes.type_id` on every update that changes it (`Room::record()`), rebuilt at startup once by `props::backfill`; the doc is the only truth.

- **Old docs stay as they are.** A doc with no `props` map is read as empty and nothing is written to it until a property is set; reading is done through the doc's whole value, because asking for a root container that isn't there registers it and a later snapshot would carry its name. A text-only update (an older client) never touches the map.
- **Nothing a person typed is destroyed.** A removed property keeps its definition with `removed: true`, a deleted type keeps its row with `deleted_at`, and changing a note's type only hides values (clients list them under "Other").
- **A note's effective type** is the `note_types` row of `notes.type_id` owned by the note's owner and not deleted; `/tree` carries it as `type_id`.
- **Server writes** (`rooms::write_doc_by`) change text and map together as one update and one history entry. REST values are checked by kind (`types.rs`); values arriving as Loro updates cannot be, so clients check and a bad value is not shown or indexed as that kind. Restoring a version writes its text and its map back: keys it had are set, others deleted.
- **Visibility.** Your own types, plus another person's type only while a note you can see uses it. Only the owner edits or deletes a type.
- **Markdown copies** start with a front-matter header for a typed note (`type:` and the properties that have a value); a typed copy's time is the later of the note's and its type's `updated_at`, so editing a type rewrites its notes' copies. Import still drops front matter.
- Text values are appended to the note's search text, so searching an author finds the book.
- Clients commit property changes with the origin `props` and keep that origin out of the editor's undo stack.

### Note history

Since the snapshots keep the full op history, any past version can be rebuilt from its frontiers. What was missing was a list of meaningful points in time, so `note_versions` records checkpoints: the doc's `oplog_frontiers` at a moment, with the user who last edited and when.

- Checkpoints are written in `Room::record()` on every update that changed the doc. If the note's latest checkpoint is by the same user and less than 10 minutes old, that row's version and time are updated instead; otherwise a new row is inserted. One editing session by one person becomes one entry holding its end state.
- The app's History (a note's actions) lists them newest first under "Current", each as "<name> · <relative time>"; tapping one shows the note as it was then, read-only. "Restore This Version" writes that text back as a new edit through the note's room, so nothing is lost, open editors update live, and the restore is credited to the restorer as an entry of its own (it never folds into the open session), so the text it replaced stays one tap away.
- A note's text from before this existed has no checkpoints; its history starts with the first edit after the upgrade.
- An edit made with an API key records the key's name in `note_versions.key_name` (a copy, so it survives revoking the key) and shows as "Added by agent key '<name>'". A key's session never folds into a person's entry and vice versa: the open-session rule also compares `key_name`.

### Scoped API keys

Keys (`api_keys`, `api_keys.rs`) have an access level (`read`, `add`, `write`) and an optional notebook (`notebook_id`, no foreign key so a deleted notebook leaves a key that sees nothing, not everything).

- **Add only** is enforced on the server in two places. `KeyUser` refuses anything but GET and POST, and handlers that change or remove call `require_full()`. The only way a key changes text is `write_text_by` (`rooms.rs`), which, for an add-only key, requires under the room lock that the new text starts with the text it found, and refuses any `base` version. That is the whole rule for "append": nothing before the old end is removed or altered. A Loro update can't be judged like that (a concurrent insert in the middle of the text is legal CRDT), so keys have **no WebSocket path**: `/ws` takes the session cookie only and a bearer key gets 401. Agents append over REST instead. If keys ever get the WebSocket, an add-only key must stay off it or be given a server-side import that applies the rule above to the resulting text, not to the update bytes.
- **Notebook limit** is computed once per request into the set of that notebook and its non-trashed sub-notebooks (recursive CTE). Every v1 route checks it: lists filter, ids outside answer 404 (never 403, so existence doesn't leak), search over-fetches 500 hits and drops outside ones. Sub-notebooks are included because notebooks nest by design ("Car" holds "Parts"), and a key that can't see the notebooks inside the one it was given would be surprising.

### Today's notebook

Today opens the day's note (titled with the long date, `# <date>` as its first line) in a notebook. Every client finds it the same way: the notebook in `users.daily_notebook_id` when the tree holds it and you own it, else your top-level notebook named `Daily`, else a new top-level `Daily` (which is not saved as the setting). The column has a foreign key with `ON DELETE SET NULL`, so deleting the notebook for good clears it while trashing keeps it, and restoring brings the setting back. Nothing moves older daily notes. `PATCH /me/daily` sends `me_changed` to the caller's own connections so other devices refetch `/me`.

### Plain Markdown copies

The server keeps a readable copy of every note on disk, a few seconds after each edit:

```
data/export/<username>/<notebook path>/<title> (<short id>).md
data/export/<username>/<notebook path>/attachments/<filename> (<short id>).<ext>
```

These copies are for backup and leaving the app. The SQL database and Loro snapshots remain the source of truth.

- `<username>` is the note's owner, so a shared note is copied once, under its owner. The short id is the last 8 characters of the note's or attachment's id.
- Titles and notebook names lose characters that aren't safe in file names (`/ \ : * ? " < > |`, leading dots).
- One background task (`server/src/export.rs`) keeps the folder in line with the database, about 2 seconds after an edit or tree change, and once at startup so existing notes get copies. Each copy's modified time is its note's last edit; a copy whose time differs is rewritten.
- Renames, moves, trash and deletes remove the old copy and empty folders. Restoring brings it back. Blank notes have no copy. Files the server didn't write are left alone.
- Copies are written to a temporary file and renamed. A failed write is logged and never affects editing.

### Attachments

- Uploaded files are stored by content hash at `data/blobs/<sha256[0..2]>/<sha256>`. Any file type is allowed; the 50 MB limit is the only gate.
- Notes reference them as `![alt](att:<attachment id>)` for photos and recordings, or a plain `[name](att:<attachment id>)` for other files. The PWA resolves `att:` to `/api/attachments/<id>`.
- The server sends images and recordings inline, a PDF inline but sandboxed (so its scripts can't reach the app), and anything else as a named download — so an uploaded HTML or SVG file never runs on the app's origin.
- The plain Markdown copies rewrite `att:` links to relative `attachments/` paths.
- Audio recordings use the same syntax. The editor shows an audio player for audio MIME types.
- Every attachment request checks the requester's access to the note it belongs to.
- A PDF's text is read out (a pure-Rust crate, capped at 200 000 characters) when it's uploaded and once at startup for PDFs from before, and kept in `attachment_text`. It's read one PDF at a time, page by page, for up to 10 s; a page that can't be read is skipped, and a PDF with no text layer, or one that can't be read at all, gets none. Each PDF is marked as tried before it's read, so the startup pass (which runs in the background) never reads the same one twice, even one that took the server down. That text is appended to the note's search text after the note's own words, so full-text search, embeddings and Ask read it with no changes of their own, and a snippet that comes from a PDF names the file. Trashing or deleting a note, or deleting an attachment, removes its text.

### Import

`POST /import` brings existing notes in, for moving from Obsidian, Bear, Evernote or a plain folder. The PWA sends files from Account › Import, or from a drop anywhere on the window into the open folder.

- A `.zip` becomes a notebook named after its one top folder, or after the zip. Folders inside become notebooks; folders with no notes (e.g. `attachments/`) don't.
- Loose `.md`/`.txt` files go straight into the target notebook.
- `![alt](path)`, Obsidian's `![[path]]`, and a plain `[name](path)` to a file in the zip become attachments, of any type. Paths resolve next to the note first, then by file name anywhere in the zip.
- YAML front matter is dropped; its `title:` is kept. A note whose first line isn't a heading gets `# <file name>` on top, so the list shows a real title.
- Notes keep the zip's modified times, so an import doesn't flood Recent. Hidden files and folders (`.obsidian`) are ignored; anything else unused is listed as skipped.
- An Evernote export (`.enex`, alone or in a zip) becomes a notebook named after its file, since the export doesn't name its notebook. `server/src/enex.rs` reads it with a streaming XML reader and turns each note's ENML into Markdown with `htmd`: `# <title>`, a line of `#tags`, checkboxes as `- [ ]` items (so they show in Tasks), tables, links and lists. `<en-media>` points at a resource by the MD5 of its bytes; images become `![name](att:…)`, other files `[name](att:…)`, and files the body never shows are linked at the end. Evernote's created and updated times are kept. An encrypted section becomes a line saying it was skipped, and a note that can't be read is listed as skipped by title.
- Content is written as a fresh Loro snapshot. Everything lands in one transaction, so a failed import leaves no half-made notebooks.

### Export

`GET /notebooks/:id/export` downloads a notebook as a zip (`<name>.zip`), the mirror of Import: one folder named after the notebook, one `.md` per note with the plain copies' names (`<title> (<short id>).md`), sub-notebooks as folders, and each note's attachments in an `attachments` folder beside it. `att:` links are rewritten to point at those files, so the zip re-imports cleanly with the app's own Import. Viewers and up can export a notebook; it includes the sub-notebooks the caller can see, recursively, and skips trashed notes and notebooks. A missing attachment blob is skipped with a warning, never a failure.

## Permissions

A user's effective role on a note is the highest of:

1. `owner`, if they own the note.
2. A share on the note itself.
3. A share on the note's notebook or any parent notebook.

`owner > editor > viewer`. No role means the note doesn't exist for that user, and the server returns 404, not 403.

| Action | Viewer | Editor | Owner |
|---|---|---|---|
| Read, see cursors, add own presence | yes | yes | yes |
| Edit content, upload attachments | | yes | yes |
| Move within a shared notebook | | yes | yes |
| Rename or delete a notebook, trash a note | | | yes |
| Share or unshare | | | yes |

- Removing someone's access closes their open websocket rooms for that note with `revoked`. A copy already saved offline on their device can't be pulled back.
- Anyone can hide a shared item from their own "Shared with me" list. This is a per-user flag and doesn't change the share.

## Auth

- Username and password, hashed with argon2id.
- Sessions use an HttpOnly, Secure, SameSite=Lax cookie holding a random token. The database stores only the token's hash.
- The first admin is created with `gnotes-server create-user --admin <username>`. Admins invite others with one-time links (7 days) that can also share a note or notebook.
- Browsers only allow service workers and microphone access over HTTPS. The server expects a reverse proxy that handles TLS, such as Caddy or Tailscale Serve. The docs should make that the default setup.

## REST API

All endpoints are under `/api` and need a session unless marked otherwise. They take and return JSON.

```
POST   /auth/login                 (public)
POST   /auth/logout
GET    /me
PATCH  /me/daily                   {notebook_id}  the notebook Today uses; null for the default "Daily"
GET    /users                      everyone on the server, for the share picker

GET    /tree                       notebooks + note metadata visible to me (notes carry owner_id and type_id)
GET    /types                      my types, and others' that a note I can see uses; tombstones included
POST   /types                      {id?, name, icon?, properties}
PATCH  /types/:id                  owner: {name?, icon?, position?, properties?}; properties is the whole ordered list
DELETE /types/:id                  owner: a tombstone; notes keep their values
POST   /types/starter              owner: makes Book, Recipe and Plant when missing by name
PATCH  /notes/:id/props            editors: {type?, properties?} -> {type_id, props, version}; for clients without the doc
POST   /notebooks                  {name, parent_id?}
PATCH  /notebooks/:id              {name?, parent_id?}
GET    /notebooks/:id/export       the notebook as a zip of Markdown (viewers and up)
DELETE /notebooks/:id              to trash
POST   /notes                      {id?, notebook_id?}  -> {id}
PATCH  /notes/:id                  {notebook_id?}
DELETE /notes/:id                  to trash
GET    /trash                      my directly deleted items
POST   /trash/:type/:id/restore

GET    /search?q=                  full-text search of notes I can see -> {results}
GET    /search/meaning?q=          semantic search of notes I can see -> {results}, empty when off
POST   /ask                        {question} -> {answer, sources}; 409 unless Ask is set up
POST   /notes/:id/tidy             editors: {text?} -> {original, text}; the note improved by AI, not saved
POST   /notes/:id/edit             editors: {instruction, text?} -> {original, text}; the note changed by AI as asked, not saved
POST   /notes/:id/write            editors: {prompt, text, at} -> {text}; Markdown written by AI for position `at`, not saved
GET    /notes/:id/history          the note's saved versions, newest first: {id, user_id, display_name, created_at}
GET    /notes/:id/history/:vid     -> {text, type_id, props}: the note as it was at that version
POST   /notes/:id/history/:vid/restore   editors: that text and props become the note's current ones as a new edit -> {text, type_id, props}

GET    /notes/:id/shares           owner only (same for /notebooks/:id/shares)
POST   /shares                     {resource_type, resource_id, username, role}
PATCH  /shares/:id                 {role} (owner) or {hidden} (recipient)
DELETE /shares/:id

POST   /attachments                multipart {note_id, file}   (phase 2)
GET    /attachments/:id                                        (phase 2)
POST   /import                     multipart {notebook_id?, file...}: .md, .txt, .zip or .enex -> counts, skipped
GET    /features                   which optional services are on: transcription, photo_text, summaries,
                                   semantic_search, ask, ...

GET    /admin/settings             admin: every service's URL, model, has_key, from_env (never the key)
PUT    /admin/settings/:service    admin: {url, model, key?}; service is whisper, vision, summary or embed
POST   /admin/settings/:service/test  admin: checks the service's /models before saving

POST   /admin/users                admin only
GET    /invites                    admin: pending invite links
POST   /invites                    admin: {resource_type?, resource_id?, role} -> {token}; link is /join/<token>
DELETE /invites/:id                admin: revoke
GET    /join/:token                (public) who invited you and what's shared
POST   /join/:token                (public) {username, display_name, password}; logs in, applies the share
GET    /health                     (public)
```

Changes to `/tree` are pushed over the websocket as `tree_changed`, so clients only refetch when something changed.

`/search` matches every word typed as a prefix (`gro mil` finds "Groceries … milk"), anywhere in a note. Quotes and FTS5 operators in `q` are plain text. Results come best first, at most 200, never trashed notes:

```jsonc
{"results": [{"note": "<id>", "title": "Groceries", "source": "text",
              "snippet": [{"text": "…buy ", "hit": false}, {"text": "milk", "hit": true}]}]}
```

- `snippet` is a few words of the text after the title, around the match. A title-only match has no `hit` parts.
- `source` says which search found the note; full-text is `"text"`. Other kinds of search add their own value.
- The server keeps each note's text, with Markdown marks stripped, in an FTS5 index (`note_text`, `note_search`) updated on every edit and import. Notes from before the index existed are added at startup.
- The PWA folds results into the folder being searched and adds any title or preview matches. Offline it has only those.

### AI search

Both parts are off until an admin sets up Settings → Semantic Search (an OpenAI-compatible embeddings API). Scribe also needs Settings → AI Summaries, whose chat model writes the answers. `/features` says which are on; the app shows neither when they're off.

**Embeddings.** Each note's search text (`note_text`) is cut into chunks of about 1,000 characters at line breaks. Each chunk is embedded as its note's title plus the chunk, and kept in `note_chunks` (`note_id, idx, text, hash, model, embedding`) with a hash of that text and the model's name.

- One background task (`server/src/semantic.rs`) does the embedding. An edit marks its note; once typing pauses for 3 seconds (at most 30 seconds of continuous typing), the task embeds the chunks whose hash changed and reuses the rest.
- At startup, when the service or model changes, after an import, and hourly, it checks every note. That backfills old notes and picks up anything that failed.
- Requests go out one at a time, up to 16 chunks each. If the service fails, the run stops, is logged, and retries after 1 minute, doubling up to an hour. Editing never waits on it.
- Trashed notes aren't embedded, and keep their chunks for a restore. Deleting a note deletes its chunks.

**Query instructions.** Some embedding models are trained to see a prefix on queries, documents or both, and find much less without it. The server adds them by model name (`instructions` in semantic.rs):

| Model name contains | Query prefix | Document prefix |
|---|---|---|
| `qwen3` and `embed` | `Instruct: Given a web search query, retrieve relevant passages that answer the query\nQuery:` | none |
| `nomic-embed` | `search_query: ` | `search_document: ` |
| `e5` (not `e5-mistral`) | `query: ` | `passage: ` |
| `bge` (not `bge-m3`), `mxbai-embed` | `Represent this sentence for searching relevant passages: ` | none |

A document prefix is part of the embedded text, so its hash changes and those chunks are embedded again once.

**`GET /search/meaning?q=`** embeds `q` (3+ letters or digits) and compares it, by cosine similarity, with every chunk of the caller's visible, untrashed notes, using the same visibility as `/search`. That's brute force in Rust, which is plenty for a household. A note's best chunk counts. It must score at least 0.35 and be within 0.15 of the best result; at most 10 come back, as `{"note", "title", "source": "meaning", "snippet": [{"text": "<start of that chunk>", "hit": false}]}`.

**`POST /ask {messages: [{role, text}]}`** (`server/src/ask.rs`) is the next turn of a conversation. The app sends the conversation so far, ending with the new message (`role: "user"`, 3–1,000 characters); the server keeps none of it.

Scribe does more than search ("add an emoji to each notebook" needs no note at all), so a turn doesn't search first. The chat model gets a system message with the date, the caller's level, and their notebooks by path (up to 300, marked when view only), then the last 6 messages (1,500 characters each, 6,000 in all, citations removed), then the new one, and the tools for the caller's level (below). It runs as a tool loop: the model may call a tool, the server checks the tool's own rules, runs it as the caller, and feeds the result back, up to 12 calls, then the model writes the answer, streamed (`stream: true`; a service that sends one JSON body works too, as one piece).

- **Search is a tool.** `search_notes` runs the hybrid search below for a query the model writes itself (so a follow-up's search stands on its own). The notes it finds are numbered for the turn, in the order first found (a note found again keeps its number), and go back to the model with their closest passages, and to the app at once as a `sources` event with every note found so far. The prompt says to search rather than guess at a note, cite notes by those numbers, and reply `NO_ANSWER` when a search found nothing that answers.
- **Hybrid search.** The query's words, without stop words like "where", "is" and "note", go to full-text search as an any-word query (best 20 notes), and the query goes to the embeddings as above (at least 0.35, best 20 notes). The two lists are mixed by reciprocal rank fusion (each note scores the sum of 1 / (60 + rank) over the lists it's in), and the best 8 notes are kept, each with a snippet (the full-text snippet around the words found, or else the note's closest chunk with the query's words marked) and its closest 3 passages (by meaning, then by shared words; about 16,000 characters in all). Visibility and trash rules are the same as search.
- **Actions.** Every change is sent to the app at once as an `action` event (kind, the note's or notebook's id and title, the text it wrote, and the task's line for task tools) and is applied by the same code path as the app's own requests, so a note it writes is a real note.
- **Without tools.** A service that rejects tool calling (a 400 on the turn's first request) gets the older turn instead, and the flag is cleared until the summary service is saved again; a 400 later in the loop is only that turn's error. The older turn searches first: with earlier turns the chat model rewrites the conversation into one standalone search (e.g. "and the gutters?" after a roof question becomes "gutters Summit Exteriors"), the search runs, its notes go to the app, and their passages go to the model as a numbered system message, with a prompt to answer only from them. With nothing found, the model isn't asked.

The caller's **Scribe access** (`users.scribe_access`, changed by `PATCH /me/scribe`, default `add`) decides which tools are offered:

| Level | Tools offered |
| --- | --- |
| `read` | search and read notes and tasks, and answer |
| `add` | those, plus make a note or notebook, append to a note, add a task, and tick a task |
| `full` | those, plus change text inside a note (a note's title is its first line), rename and move a notebook, move a note, and move a note you own to the trash |

A tool takes notebooks by path ("Home/Kitchen") or by a name that's in only one place. Its own rules still apply: it can only change or move a note or notebook the caller can edit, and only trash one the caller owns, and it never shares, unshares, or empties the trash. Every change is one the app itself could make, and it's undone by `POST /ask/undo`, which the app's Undo button calls with the action as it came. The action carries what Undo needs (`before`: the replaced lines, the old notebook's id, a task's old state, a notebook's old name, or its old parent's id; `after`: the replaced lines as they read after the change), and the server checks the caller may still make that change, as for any edit. Undo puts things back how they were, so a second Undo changes nothing.

The reply is server-sent events:

```
event: sources   data: {"query": "<what was searched>", "terms": ["gift", "ideas"], "notes": [{"n": 1, "note": "<id>", "title": "Christmas gift ideas", "snippet": [{"text": "…", "hit": false}]}]}
event: delta     data: {"text": "That's in your note"}          // repeated as the answer is written
event: action    data: {"kind": "created", "note": "<id>", "title": "Plumber quote", "text": "$4,200 for the kitchen drain"}
event: done      data: {"answer": "That's in your note \"Christmas gift ideas\" [1].", "cited": [1]}
event: error     data: {"message": "Couldn't reach the answer service"}
```

- `sources` comes after each search, so a turn may have none, or several, each listing every note found so far.
- `answer` is null when the model says `NO_ANSWER`. Text that might still become `NO_ANSWER`, and a leading `<think>…</think>`, is held back rather than streamed; a reasoning model's separate `reasoning` is dropped.
- `cited` holds only numbers of notes that were found in the turn. Only notes the caller can see right now are ever sent: unsharing or trashing a note takes it out of search and Scribe at once.
- `action` is sent as each tool's change is applied, before the answer finishes; its `text` is what the tool wrote (the task's line, for a ticked task), and `before` (only for `replaced`) is the text it took back for Undo.
- Ending the conversation (New Chat, logging out) stops the answer: the server stops reading from the chat service.

**Measured.** With 30 household notes and 30 questions (finder questions like "where is that note about gift ideas?", follow-ups, exact words like "Stradic" or "policy 44-BX-1912", paraphrases like "which contractor is doing the shingles?") against qwen3-embedding:

| Retrieval | Right note first | In top 3 | Wanted notes in top 5 |
|---|---|---|---|
| Full text, all words (as `/search`) | 14 | 14 | 43% |
| Full text, any word without stop words | 26 | 26 | 87% |
| Embeddings, no query instruction | 26 | 27 | 97% |
| Embeddings, qwen3 query instruction | 27 | 29 | 97% |
| Mixed, as Ask does | 27 | 30 | 100% |

With the instruction, the note a question was about scored 0.48 (median), and the best match of an unrelated question 0.16–0.40. For meaning matches, a 0.35 floor made 72% of listed notes right ones, against 52% at 0.3.

**In the app.** Scribe is the app's AI search, a place of its own: the phone's Scribe tab and the top row of the desktop sidebar (`#/ask`). One field, "Ask or tell Scribe…", sits at the bottom with a send button. Sending starts a conversation, and the same field then asks follow-ups; nothing is listed while typing. Plain word search is the field at the top of each notes list. With no AI services set up the tab and row are **Search** (search icon), which open Notes with the cursor in its search field. The empty page is one line saying what the current level allows, with example chips for it.

- Each turn shows the question as a bubble and "Thinking…" until something comes back. Notes found show as cards (number, title, the snippet with matched words marked, and where the note lives) while the answer streams in above them. Once done, only the cited cards stay; if the notes don't say, the cards are listed as the closest ones. A turn that found nothing and changed nothing says so.
- When Scribe acts, each change shows as a card of its own (icon, the note's or notebook's title, the text it wrote) with an **Undo**; tapping it opens the note, a task's at its line, or the notebook. Undo takes the change back and strikes the card.
- The answer's `[n]` become small numbered links. A card or link opens the note; Back returns to the conversation.
- What's typed and the conversation stay while you visit other tabs, until **New Chat** or logging out; leaving doesn't stop an answer.
- Account has a **Scribe** group (shown when AI search is set up) with the access level: **Read only**, **Add** (the default) and **Full**, each with one line of what it may do. When the chat model can't call tools, the group says so and Scribe answers only.
- A note list's search finds notes inside its folder by their words only. Its **Ask Scribe** row opens Scribe with the search text and asks it. The row comes first when the search reads like a question (ends in `?` or starts with a question word), otherwise last. With no matches at all it's the empty page's button.

### Tidy Up

Tidy Up (`server/src/tidy.rs`) asks the summary chat model to improve a note: add a title and `##` headings, move related lines together, make lists, checklists and tables, put pasted code in fences with its language, bold a few key terms, fix spacing. The rule is that **nothing is ever removed**. The prompt says so, and the server checks it rather than trusting the model.

**`POST /notes/:id/tidy {text?}`** takes the text the app shows (or, without `text`, the note's text on the server), at most 20,000 characters, for an editor of the note (viewers get 403). It strips a leading `<think>…</think>` and a ``` fence around the whole reply, then compares the result with the original. Moving and adding are fine; these must all still be there:

- **Words:** runs of letters or digits, case-insensitive, each at least as many times as before. Markdown marks (`#`, `-`, `*`, `>`, `|`, `[ ]`, backticks) aren't words; digits are; emoji and other symbols, and `$ % & @ ?`, count too. A code fence's language doesn't.
- **Code:** every line inside a fenced block stays a line of fenced code, unchanged apart from its indentation. Every line of code in the result must be in the original, as a line or part of one, so text can move into a new fence but code can't be written.
- **Links:** every `att:` attachment and http(s) URL, exactly.
- **Checklists:** every item, with its box ticked or unticked as before.

When something's missing the reply is 409 "Couldn't tidy this note without losing some of it" and nothing changes. The server saves nothing either way: `{original, text}` goes back to the app.

**In the app.** Tidy Up (a broom) is in the note's actions, and in the slash menu as `/tidy`, `/clean up`, `/format` or `/improve`, for editors when AI Summaries is set up. It isn't a headerbar button or on the format bar, which are full on phones. A dialog (a bottom sheet on phones) shows the result drawn like a note, with Apply and Cancel. Apply checks the note hasn't changed meanwhile, then writes the result through the editor as the smallest edits that get there (unchanged lines matched by a longest common subsequence, each changed run trimmed to the characters that differ), so collaborators see it live and their edits merge. It's one undo step, and its toast offers Undo.

Measured against Qwen3.8 (vLLM, temperature 0) with nine synthetic messy notes (pasted code and config, a rambling house to-do list, a meeting with a checklist, a recipe with a photo, a trip plan with links, a table, a German shopping list, an already tidy list, and loose snippets), all nine passed the check, in 3–16 seconds each.

### Edit with AI and the AI Prompt block

Two more ways the summary chat model changes a note, both in `server/src/ai_edit.rs`, both for editors when AI Summaries is set up, and both saving nothing: the app writes the result through the editor, so it syncs and merges like typing and is one undo step.

**Edit with AI** rewrites the whole note as asked ("Make it all bullets", "Add action items at the end"). `POST /notes/:id/edit {instruction, text?}` takes an instruction of at most 1,000 characters and the same text as Tidy Up (at most 20,000 characters), strips a `<think>` block and a wrapping fence the same way, and returns `{original, text}`. Unlike Tidy Up there's no check that nothing was lost: removing things is often the point. In the app it's the first of the note's actions: a dialog asks "Describe a change…" and offers a few idea chips that ask straight away, then shows the result in Tidy Up's preview (Apply, Cancel, Try Again; Undo in the toast).

**The AI Prompt block** writes new text at one spot. The slash menu's AI Prompt (also `/ai`, `/prompt`, `/write`) puts a prompt field under the cursor's line. It's a CodeMirror block widget held in a state field (`web/src/lib/aiPrompt.ts`), not text in the Loro doc, so collaborators never see it; its position is mapped through every change, theirs included. Enter sends `POST /notes/:id/write {prompt, text, at}`: the note's text with `<<WRITE HERE>>` put in at `at` (an editor position, in UTF-16 code units), so the model writes for that spot with the rest as context. The reply is only the new Markdown, without a `<think>` block, the marker, or a ```` ```markdown ```` fence around it (a fence around code it was asked for stays). The answer replaces the field: on a blank line (or one with just a list marker or checkbox) it takes the line's place, otherwise it goes on a new line under it. A spinner shows while it writes; an error shows in a toast and keeps the prompt to try again. Escape, or Enter with nothing typed, removes the field.

## Reminders

- `server/src/reminders.rs` runs a loop every 20 seconds, and soon after any task changes. For each person whose app has told the server their time zone (`PUT /me/tz`, sent at every start), it sends each open task they can see in Tasks whose date and time has come on their clock, up to 12 hours late (the server was down), once (`reminders_sent`). Shared notes remind everyone who sees them; Hide from Tasks also mutes them.
- A reminder goes to the person's open apps as a `reminder` websocket message, shown as a card with Snooze 10 min and Done (Done only for editors), and by Web Push (`server/src/push.rs`: RFC 8291 encryption, a VAPID key made on first use) to every device that turned notifications on in Account. The service worker (`web/public/push-sw.js`) shows it only when no Gnotes window is on screen; its Done and Snooze call the same endpoints.
- Snooze (`POST /reminders/snooze`) sends it again in 10 minutes, to that person only. It doesn't change the note, so a repeat's time and other people's reminders stay as written.
- A native client can schedule its own alarms from `due` and `time` in `/api/v1/tasks`.

## Websocket protocol

A client opens one websocket to `/api/ws` (authenticated by the session cookie) and joins the notes it has open on that one connection.

- **Control messages** are JSON text frames.
- **Document data** goes in binary frames: `[kind: u8][note id: 16 bytes][payload]`.

### Frame kinds

| Kind | Direction | Payload |
|---|---|---|
| `0x01` update | both | Loro update bytes |
| `0x02` presence | both | Encoded Loro `EphemeralStore` changes (cursors, name, color) |

### Control messages

```jsonc
// client -> server
{"t":"join",  "note":"<id>", "version":"<base64 version vector or null>"}
{"t":"leave", "note":"<id>"}

// server -> client
{"t":"joined", "note":"<id>", "role":"editor", "version":"<base64 version vector>"}
{"t":"saved",  "note":"<id>", "version":"<base64 version vector>"}  // to the one client whose update was persisted
{"t":"error",  "note":"<id>", "code":"not_found|forbidden|bad_update|bad_version|out_of_sync"}
{"t":"role",   "note":"<id>", "role":"viewer"}   // a share changed while the note is open
{"t":"revoked","note":"<id>"}
{"t":"tree_changed"}                          // sent to every connection; carries no content
{"t":"me_changed"}                            // sent to your own connections when your account setting changed
{"t":"props_changed"}                         // sent to every connection when some note's properties changed
{"t":"types_changed"}                         // sent to every connection when a type was made, changed or deleted; refetch /types
```

### Join and catch-up

1. The client sends `join` with the version vector of its local copy, or `null` if it has none.
2. The server loads the note's room if it isn't already in memory, checks the client's role, and replies `joined` with the server's version vector.
3. The server sends one `0x01` frame with everything the client is missing (`export({mode:"update", from: clientVersion})`, or a full snapshot if the client sent `null`).
4. The client sends one `0x01` frame with everything the server is missing, which covers edits made offline.
5. From then on, both sides stream `0x01` and `0x02` frames as changes happen.

### Server rules

- Each open note has one in-memory room holding the `LoroDoc`, the connected clients and the presence state. A room closes 60 seconds after its last client leaves.
- `0x01` from a viewer is rejected with `forbidden`. Otherwise the server imports the update, appends it to `note_updates`, forwards it to the room's other clients, and replies `saved` to the client that sent it once the update is persisted, so "Saved" in its editor means on the server, not just on the device.
- If an update depends on changes the server doesn't have, the server replies `out_of_sync` and doesn't forward it. The client rejoins with its version, which fills the gap.
- `0x02` presence is relayed to other clients and never saved. Presence entries expire after 30 seconds without a refresh.
- Loro peer ids are random for each session. The server tags every update with the sending user's id, so attribution never relies on peer ids.

## PWA

- **Views:** notebook tree, note list, editor, Shared (what's shared with you, then what you've shared), Tasks, Ask (search), trash, share dialog, settings. Phones have one bottom tab bar: Notes, Tasks, + (a new note), Ask, Shared, with Recent and Trash at the bottom of Notes; Account is the avatar at the top right of each tab's headerbar. The layout adapts from a phone (one pane) to a desktop (sidebar, list and editor side by side), the same way libadwaita's split views do.
- **Note actions:** a floating action button at the bottom right of an open note (above the tab bar on phones) fans out labeled actions: Edit with AI and Tidy Up (with AI set up), Move to… (editors) and Move to Trash (owners). It replaced the headerbar's ⋮ menu; Share stays in the headerbar. Tapping outside or Escape closes it, and on phones it steps aside while you type, like the tab bar.
- **Editor:** CodeMirror 6 with Markdown highlighting and in-place styling instead of a separate preview pane. `LoroExtensions(doc, {ephemeral, user}, undoManager, doc => doc.getText("body"))` handles sync, cursors and undo.
- **Offline:** every note in the tree is saved in IndexedDB a moment after every change, along with a cached copy of `/tree`, in one database per account. A background pass, a few notes at a time, keeps the whole tree saved: after sign-in, on each `tree_changed`, and on reconnect it asks `POST /notes/snapshots` for each note whose saved copy is behind (the server answers a whole snapshot of each note the caller can see whose version differs, a page at a time, so the reply can be saved as the copy), drops copies of notes gone from the tree, and leaves notes with unsent edits alone until they sync (a note unshared while offline loses its copy when the push is refused). With no server the app opens as the last signed-in account (kept in `localStorage`), shows the saved tree and notes, and edits them; phones show a quiet Offline strip, wide screens the sidebar footer. On reconnect the client rejoins open notes with its saved version, so offline edits merge on their own; notes edited offline and since closed are marked dirty and pushed the same way in the background. Creating a note offline gives it a client-made UUIDv7 id; it's queued and sent with `POST /notes {id}` on reconnect (at the top level if its notebook is gone). Because every note is saved, any task can be ticked offline, and the note list's search matches whole note text from the saved copies, with the same every-word-as-prefix rule as `/search`. Account shows how far the pass is ("Saving notes… 120 of 340", "All N notes saved on this device"). Photos and recordings aren't fetched ahead; ones already seen stay in the HTTP cache. Log Out deletes the account's database; being signed out by the server keeps it, since it may hold unsent edits.
- **Voice notes:** recorded with MediaRecorder (Opus in WebM on Chrome and Firefox, AAC in MP4 on Safari), uploaded as an attachment, and linked into the note. When the server has speech-to-text, the transcript goes on the line under the player. Recording needs HTTPS. Recording shows a small floating bar, not a dialog, so the note stays readable.
- **Live transcripts:** with a live URL set, the app streams 16 kHz PCM from an AudioWorklet over `/api/transcribe/live`, and the server relays it to the realtime endpoint (OpenAI realtime transcription events, flat `session.update`). The browser can't reach that endpoint itself (it's usually plain `ws://` on the server's network). Words are written into the note as they arrive; each final transcript replaces its stretch, and the player goes above it on stop. If nothing comes through live, the whole recording is transcribed as before.
- **Photos:** picked from the camera or library, pasted, or dropped. Images over 2048px or 1.5 MB are shrunk to JPEG in the browser before upload.
- **Install:** a web app manifest plus a service worker that caches the app shell. The UI encourages installing to the home screen, because iOS can clear storage for tabs that aren't installed.

## GTK client

`gtk/` is a native client in Rust (gtk4-rs, libadwaita) for Linux desktops: the PWA's desktop layout, the same REST API and websocket protocol, and the same Loro document format through the `loro` crate.

- **Layout:** an `AdwNavigationSplitView`, sidebar beside the open note, one pane at a time below 640sp. The sidebar holds Ask (with AI search set up), Search, Tasks, Recent, Shared, your notebooks with their notes, what's shared with you, and Trash; a banner says when the server is out of reach. Tasks lists every open checkbox like the web's, by notebook, ticks them on the server, opens a note at a task's line, and New Task (Ctrl+T) adds to the Inbox. Its headerbar has New Note and the main menu, as GNOME apps do: New Notebook, Import, Move to a Server or Log Out, Preferences (account, API keys, import; for admins, people, invites and AI services), Keyboard Shortcuts and About.
- **Theme:** everything comes from the theme in use, not from Adwaita's defaults: note text is the desktop's document font, code its monospace font, links and checkboxes the accent a theme or `gtk.css` sets (read off a widget styled `.accent`).
- **Parts:** `api`, `sync`, `note` and `cache` have no GTK in them and are tested against an in-process server (`gtk/tests/client.rs`). `ui/` is the app. HTTP and the websocket run on a tokio runtime off the GTK thread; results come back as futures on the GTK main loop.
- **Editor:** a `GtkTextView` bound to the note's `LoroText`. Typing becomes Loro edits as it happens; edits from others and undo come back as text deltas applied to the buffer. Undo is Loro's `UndoManager`, so it only takes back your own edits. Markdown is styled in place with text tags, with marks hidden except on the line being edited: they shrink to nothing rather than being `invisible`, since GTK places things after invisible text as if it were there. Checkboxes and bullets are drawn over see-through text, photos and recording buttons under the line that links them, and code is colored by language (syntect). Tables and boards are real widgets placed over their Markdown (`add_overlay`), which shows again while the cursor is in it; their edits go in as the smallest changes. Popovers set on the view (the "/" menu, the AI Prompt) must be unparented before it's disposed: GtkTextView loops forever on children it doesn't know.
- **Summary:** a view beside the note (`AdwViewStack`), switched in the headerbar, or at the bottom when the window is narrow, rather than a dialog: it stays open to read against the note, and switching back is one click.
- **Presence:** the same `EphemeralStore` keys loro-codemirror uses (`<peer>-cm-user` with `{name, colorClassName}`, `<peer>-cm-cursor` with encoded Loro cursors), so the PWA and GTK show each other's cursors.
- **Offline:** the session sits in `~/.config/gnotes/session.json` (mode 0600); the last tree, each opened note's snapshot, and notes edited or made offline sit in `~/.local/share/gnotes/<server>/<user id>/`, and work like the PWA's IndexedDB copies. Log Out deletes them.
- **Notes on this computer:** Start Writing runs the server inside the app (`local.rs`) on a free localhost port, with its data in `~/.local/share/gnotes/local` and an account it makes, whose password stays in that folder. Everything works as against a real server, because it is one. Move to a Server (`migrate.rs`) signs in to a server and copies everything over: notebooks in the same shape, notes with their ids and whole Loro documents, attachments uploaded and their `att:` links pointed at the copies. The local folder is then kept aside as `local-moved-<date>`. Local and server notes don't sync; a full local-first mode would need its own design.
- **Voice memos:** GStreamer records the microphone (Opus in WebM), with a tee of 16 kHz PCM to `/api/transcribe/live` when live transcripts are on. Where the memo goes is a set of `GtkTextMark`s, which follow everyone's edits.
- **Tests:** `gtk/scripts/e2e.mjs` drives the real app (`GNOTES_DRIVE`, commands in `ui/drive.rs`) on a headless Sway against a throwaway server with stand-in AI services, and checks what lands on the server. Broadway was tried first: it stalls without a browser attached and crashes with one.

## Deployment

```
docker run -v gnotes-data:/data -p 8080:8080 gnotes
```

- Config comes from environment variables: `GNOTES_DATA_DIR` (default `./data`), `GNOTES_BIND` (default `0.0.0.0:8080`), `GNOTES_PUBLIC_URL` (used to validate the websocket Origin header).
- Speech-to-text is set by an admin under Settings → Speech-to-Text: an OpenAI-compatible API URL including the version (e.g. `http://whisper:8000/v1`), a model and an optional key. Once saved there, it overrides the env defaults `GNOTES_WHISPER_URL`, `GNOTES_WHISPER_MODEL` (default `whisper-1`) and `GNOTES_WHISPER_KEY`. An optional live URL (`ws://` or `wss://`, e.g. `ws://whisper:8000/v1/realtime`, env `GNOTES_WHISPER_REALTIME_URL`) turns on live transcripts. The key is never sent back to the app.
- Text from photos is set the same way under Settings → Text from Photos: an OpenAI-compatible URL including the version (e.g. `http://ollama:11434/v1`), a vision model (required, e.g. `qwen2.5vl`) and an optional key; env defaults `GNOTES_VISION_URL`, `GNOTES_VISION_MODEL`, `GNOTES_VISION_KEY`. `POST /attachments/:id/text` sends the photo as a data URL to `/chat/completions` and asks for the text only, or `NO_TEXT`.
- AI summaries are set the same way under Settings → AI Summaries; env defaults `GNOTES_SUMMARY_URL`, `GNOTES_SUMMARY_MODEL`, `GNOTES_SUMMARY_KEY`. Ask, Tidy Up, Edit with AI and the AI Prompt block use this chat model too.
- Semantic search is set under Settings → Semantic Search: an OpenAI-compatible URL including the version (e.g. `http://ollama:11434/v1`), an embedding model (required, e.g. `nomic-embed-text`) and an optional key; env defaults `GNOTES_EMBED_URL`, `GNOTES_EMBED_MODEL`, `GNOTES_EMBED_KEY`. The server calls `/embeddings`. Changing the model re-embeds every note.
- The data folder holds everything: `gnotes.db`, `blobs/` and `export/`. Backing up means copying that folder.

## Phases

1. **Foundation:** auth, schema, tree REST, websocket rooms with live edits and cursors, basic PWA editor. Two browsers editing one note live counts as done.
2. **Daily-use PWA:** offline storage, installable, sharing UI, images and voice recording, trash, Markdown copies on disk.
3. **Extras:** server-side whisper transcription, note history view, search (SQLite FTS5).
4. **GTK client:** Rust, gtk4-rs, libadwaita, the `loro` crate and the same websocket protocol. See [GTK client](#gtk-client).

## Decided

- **Search:** the server does full-text search (SQLite FTS5). Offline, the app matches whole note text from the notes it has saved, with the same every-word-as-prefix rule, plus titles and previews.
- **AI search:** optional, set up by an admin like Speech-to-Text. Semantic search embeds notes through an OpenAI-compatible embeddings endpoint so Ask can find them by meaning (the notes list searches words only); Ask is a conversation that finds notes by words and meaning and writes answers from them, linking them. The app keeps the conversation; the server stores none of it.
- **Accounts:** sign-up is by admin-made invite link only. Letting anyone with an email at an allowed domain join is planned after 1.0; it needs email addresses and a way to verify them.
