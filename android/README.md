# Gnotes for Android (v0.1)

Native Kotlin / Jetpack Compose client. Sign in with your server's address, username and password; the app then mints
an API key ("Gnotes Android", read and write) and talks to `/api/v1` (see `docs/API.md`). Browse notebooks and notes,
open, edit (saved a moment after you stop typing; edits made elsewhere are merged by the server) and create notes
and notebooks, and move notes to the trash.

Not in v0.1: live cursors/websocket sync, offline editing, search, tasks, attachments, sharing, the Scribe/AI tabs.

## Build and check (never on the production server)
```
export BUILD_HOST=user@build-host     # a Docker host with the toolchain image, see ci/
scripts/remote-gradle.sh testDebugUnitTest assembleDebug assembleRelease
```
Emulator: `scripts/ghost-emu.sh install|launch|shot|ui|tap|text|key` drives a headless emulator container named
`gnotes-emu` on the build host. Tests use `docs/fixtures/` (captured from a throwaway local gnotes server with demo data).
