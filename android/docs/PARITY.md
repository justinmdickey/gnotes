# Android parity notes

The cross-client ledger (Web | Linux GTK | Android, one row per feature) is `docs/design/PARITY.md`; it is the place to look up whether a feature is built and to update a row. This file keeps only what is specific to the Android app: how it talks to the server and why it has no live collaboration or offline editing.

Status vocabulary matches the ledger: done / partial / planned. Rows below are historical detail from the original port; where they disagree with the ledger, the ledger (verified against code) wins.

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

## Things that are web-only on purpose

- Web Push (service worker, VAPID subscription): replaced by local notifications, see Reminders above.
- Offline copies of every note (IndexedDB Loro snapshots): needs the Loro doc; the Android app has a disk cache (`data/OfflineCache.kt`) so notes opened before open offline and typing is retried, but notes made offline are not queued for later sync.
- Desktop keyboard shortcuts, drag handles, hover menus.

## Android-specific notes

- Hold-+ on the Notes list offers New note, New notebook and New task; the web's Voice Memo and Photo entries are reached from inside a note on Android (format bar and attachment sheet).
- A note draws as a page when not being edited (real headings, tables, code cards, pictures and players); tapping it switches to the plain highlighted editor. Tables and embeds are therefore read-only in the drawn view and edited as text.
- Saved views need a connection (the last result is shown dimmed as "Offline" when the server cannot be reached). The board layout ships in 0.10.0 (Move to from the card menu; no drag yet).
- Scribe access, reminders, the share target, shortcuts, widget, Material You colours and the updater are Android-only surfaces; the ledger lists them under "Native extras".
