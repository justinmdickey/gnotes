# Gnotes

Self-hosted Markdown notes with live shared editing. `server/` is Rust (axum, SQLite via sqlx, Loro CRDT per note); `web/` is a Svelte 5 (runes) PWA with a CodeMirror 6 editor; `gtk/` is a native GTK4/libadwaita client in Rust. Why things are built this way: `docs/DESIGN.md`.

## Find work

Future work is tracked as issues on Forgejo (`git.erisdor.com/justin/gnotes`), read with `tea`: `tea issues ls` to list, `tea issue <n>` to read one. Each issue says where to start and when it's done. Skip `decision` issues until Justin has decided, and `epic` issues until he says to start. Put `Closes #<n>` in the commit body that finishes one.

## Working loop

For every task, in order:

1. Read the files you'll touch and the code around them; match their naming, comment style and idioms.
2. For a UI task, take **before** screenshots of the affected screens (see Look at the UI).
3. Make the smallest change that does the task. Leave unrelated code as it is.
4. Run the check for what you changed (see Check a change) and read its output.
5. For a UI task, take **after** screenshots of the same screens, put them next to the before shots, and look at them. The task is done when the tests pass *and* the after shots look right on phone and desktop, in dark and light.
6. Commit with a Conventional Commit message. Report what changed, what you verified, and anything you couldn't verify.

When a result surprises you (a test fails, a screenshot looks wrong), find the cause before changing more code. When context runs low, re-read Design rules and Look at the UI first; they hold the rules that are easiest to drift from.

## Run it

- Server: `cargo run -p gnotes-server` from the repo root serves on `:8080`, data in `./data`. Make an account with `GNOTES_PASSWORD=… cargo run -p gnotes-server -- create-user <name> --admin`.
- Web: `cd web && npx vite --host 0.0.0.0` on `:5173`, proxying `/api` to `:8080`. Phones on the LAN open `http://<this-machine>:5173`.
- The running `:8080` server keeps its old code: restart it after any change under `server/`.
- GTK client: `cargo run -p gnotes-gtk`, then sign in to `http://localhost:8080`. `GNOTES_GTK_DIR=/some/dir` keeps its session and offline copies there instead of your own.

## Check a change

Run the narrowest one that exercises it, and paste its result:

- `cargo test` for server changes (`server/tests/api.rs` drives the real HTTP and WebSocket API).
- `cd web && npm run check` for types.
- `cd web && npm run build && cargo build -p gnotes-server && npm run e2e` for UI behavior. The e2e runs against `web/dist` and `target/debug`, so a stale build tests stale code. It prints `ok - …` per check and ends with `all checks passed`.

- `cargo test -p gnotes-gtk` and `cargo build -p gnotes-server -p gnotes-gtk && node gtk/scripts/e2e.mjs` for the GTK client. The e2e runs the app on a headless Sway (nothing on your screen), drives it with `GNOTES_DRIVE` (commands in `gtk/src/ui/drive.rs`) and checks the server; same `ok - …` and `all checks passed`. Plain `cargo test` covers only the server.

Add an e2e check for each new UI behavior, in the flow where it naturally happens.

- Android client (`android/`): never build on the production server. `cd android && BUILD_HOST=user@docker-host REMOTE_DIR=gnotes-android-build scripts/remote-gradle.sh testDebugUnitTest assembleDebug assembleRelease` runs Gradle in Docker on a build host; the release variant is minified, so always build it (unit tests can't see R8 breakage). `scripts/ghost-emu.sh` drives a headless emulator container on that host; start your own container, never someone else's. Fixtures under `android/docs/fixtures/` come from a local gnotes server, never a real one. Details in `android/README.md`.

## Look at the UI

Tests prove behavior, not looks. After a visual change, take screenshots and look at them:

- `node web/scripts/shot.mjs [--phone|--desktop] [--tablet] [--light] [screen...]` starts a throwaway server with demo data (Home › Kitchen and Garage, Personal, a shared notebook, notes Groceries (hidden from Tasks), Pantry, Snippets with code blocks, and Garage, Remodel and Errands with dated tasks), logs in, and writes PNGs to `/tmp/gnotes-shots`; `--oled [--accent <id>]` takes them in the OLED style. Screens: `home recent tasks shared account settings:<keys|people|ai|types|licenses> keys:new ask notebook:<name> note:<title> fab:<title> search:<query>`; `--ai` adds stand-in AI services for `find:<query>`, `ask:<question>|<follow-up>`, `tidy:<title>`, `editai:<title>[|<instruction>]` and `prompt:<title>[|<prompt>]`. Build `web/dist` first.
- `SHOTS=/some/dir npm run e2e` also saves screenshots from inside the e2e flow (phone editing, keyboard bar, dialogs).
- `magick a.png b.png +append side.png` puts shots side by side, to compare before/after or neighboring screens.
- `node web/scripts/icon-sheet.mjs` renders every icon over its grid; check a new icon against its neighbors there.
- `node gtk/scripts/shot.mjs [--wide|--narrow|--size <w>x<h>] [--dark|--light] [screen...]` does the same for the GTK client (screens: `login home note:<title> notebook:<name> tasks new-task recent search:<query> shared trash share:<title> move:<title> new-notebook menu shortcuts notemenu:<title> styles:<title>`, `settings[:keys|people|ai|types|appearance|update]`, `--update` to show a newer version on offer), on a headless Sway with stock Adwaita, not your own `gtk.css`; `--oled [--accent <id>]` takes them in the OLED style; `--my-theme` uses your own GTK config instead, to check the app follows a custom theme. The GTK client follows GNOME's design: Adwaita widgets and symbolic icons, colors from the theme or `gtk/src/ui/style.css`.

Judge the phone shot first; most use is on a phone. Compare each element against its neighbors: same icon size and weight, same color role, aligned edges, no text clipped or wrapped, both themes readable.

## Design rules

The look is GNOME Adwaita, and that is the default. Settings › Appearance › Style also offers **OLED** on web and GTK (black ground, one accent, Inter), with Theme (System / Light / Dark) in both styles and an Accent row in OLED only; the choice is kept per device. Android has no Style row. Keep each look one system:

- **A style is a set of tokens, never widget code.** OLED is `docs/design/tokens-oled.json` (only what differs from `tokens.json`) plus one hand-written sheet per client for shapes: `web/src/oled.css` under `[data-style="oled"]`, and `gtk/src/ui/oled.css`, loaded only while OLED is chosen. A component that needs a different look in OLED is missing a token: add it there, not an `if`. With GTK chosen, nothing of OLED may apply: no attribute on `<html>`, no extra provider.

- **Tokens only.** Colors, `--text-*` sizes, `--radius-*` and `--icon-touch` live in `web/src/tokens.css`, generated from `docs/design/tokens.json` by `scripts/gen-tokens.py`, with dark values under `prefers-color-scheme`. Add a token when a new value is needed.
- **One icon set.** Icons come from `web/src/lib/icons.ts` through `<Icon>` (or `iconSvg()` in plain DOM): 16px grid, 1.5 round strokes, drawn inside 2.5–13.5.
- **Blue means primary or here.** Accent color marks the main action (the tab bar +, Done, suggested buttons) and the current place (active tab, crumbs, folder icons in lists). Headerbar tools are plain foreground, all the same touch size on phones. Yellow `--shared` is the shared badge.
- **Phone layout.** One bottom tab bar on every screen: Notes, Tasks, +, Scribe, Shared. Tasks lists every open checkbox in every note you can see; Recent and Trash are the last rows of Notes. Scribe is a chat with your notes, the app's AI search; at a level that can act it changes your notes and shows each change as a card with an Undo. Plain word search is the field at the top of each notes list. Until AI search is set up the tab is Search, which opens Notes with the cursor in that field. Account is your avatar at the top right of each tab's headerbar. + makes a note in one tap in the current folder; holding it offers a Voice Memo or Photo note. New Notebook lives in the headerbar. Every folder level looks and works the same, with breadcrumbs showing depth.
- **Shared pieces.** Popups use `lib/Dialog.svelte` (a bottom sheet on phones) and `lib/Menu.svelte`; a screen's own actions use `lib/Fab.svelte`, a neutral floating button that fans out labeled actions (an open note's Photo, Voice Memo, Summary, Edit with AI, Tidy Up, Move to, Trash); feedback uses `toast()`; confirmations use `ask()`; empty states use `lib/StatusPage.svelte`. Visibility helpers: `.phone-only`, `.wide-only`.

## Gotchas

- Routes live in the URL hash (`web/src/lib/store.svelte.ts`: `navigate`, `goBack`, `readHash`), so every screen change is a history entry and the phone back button works.
- Svelte props are live getters during component teardown; pin an id you need in cleanup with `untrack` at mount (see `Editor.svelte`).
- Note text exists only in the Loro doc over the WebSocket. REST creates notes and notebooks; titles and previews come from the text. To seed content in a test, type it in the editor.
- A new field on tree items needs the Rust struct in `server/src/tree.rs` and the type in `web/src/lib/api.ts`.
- `/api/v1` (`server/src/v1.rs`) is the agent API, a public contract documented in `docs/API.md`: add endpoints and fields, don't change existing shapes, and update the doc with the code. The app's own routes stay session-only.
- In e2e, dialogs animate out: wait with `closed(page)` before clicking what's under them. Switching puppeteer to a mobile viewport reloads the page.

## Git and releases

- Conventional Commits (`feat(web): …`, `fix: …`), subject under 50 characters, staged by file name.
- You have autonomy here: push to `main`, merge pull requests and tag releases without asking, once the change is reviewed and its checks pass. A `vX.Y.Z` tag builds the image in Forgejo CI and Flux rolls it out to the homelab cluster.
- Android releases use their own tags: `git tag -a android-vX.Y.Z -F notes.txt && git push origin main android-vX.Y.Z` (the annotated tag's message becomes the release notes; use plain text with no `#` lines). It runs `.forgejo/workflows/android-release.yml`, which signs the APK with the four `ANDROID_*` repo secrets and attaches `gnotes-X.Y.Z.apk` plus its `.sha256` to a Forgejo release; the app's updater needs both. A `vX.Y.Z` tag never starts it, and an `android-v*` tag never starts the image build. `versionName` and `versionCode` come only from the tag (`MAJOR*10000 + MINOR*100 + PATCH`), never edit them in Gradle. Tag only after `android-ci` is green on that commit, and never move or delete a published tag; fix forward with the next patch. Android changes run `android-ci` (unit tests plus a minified `assembleRelease`) on push and PR.
