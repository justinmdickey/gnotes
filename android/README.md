# Gnotes for Android

Native Kotlin / Jetpack Compose client. Sign in with your server's address, username and password; the app then mints
an API key ("Gnotes Android", read and write) and talks to `/api/v1` (see `docs/API.md`). Browse notebooks and notes,
open, edit (saved a moment after you stop typing; edits made elsewhere are merged by the server) and create notes
and notebooks, and move notes to the trash.

Notes and the notebook tree you have opened are kept on the phone (the 200 most recently opened notes) and open and edit with no connection; edits are saved when the server is back and merged by it. Signing out deletes the copy.

Not yet: live cursors/websocket sync, search while offline, tasks, attachments, sharing, the Scribe/AI tabs.

Package `com.erisdor.gnotes`, minSdk 29, targetSdk 37. Debug builds install beside the release as `com.erisdor.gnotes.debug`.

## Install and update
Download `gnotes-X.Y.Z.apk` from the newest `android-v*` release. The app checks that repository's releases itself
(account menu, top right, **Check for updates**, and automatically at most every 6 hours), verifies the `.sha256`
next to the APK, and hands it to Android's installer. A Forgejo with `REQUIRE_SIGNIN_VIEW` refuses anonymous reads even on a public repo (HTTP 403); the dialog then asks
for a read-only token (`read:repository`), stored as Keystore ciphertext and sent only to the release host. Debug builds have the updater switched off.

## Build and check (never on the production server)
```
export BUILD_HOST=user@build-host     # a Docker host; the toolchain image is built from ci/ on first use
export REMOTE_DIR=gnotes-android-build VOLUME=gnotes-android-home
scripts/remote-gradle.sh testDebugUnitTest assembleDebug assembleRelease
```
Release builds are minified (R8); always build `assembleRelease` too. `scripts/check-release-dex.sh` proves classes created by
name survive minifying (CI runs it). Emulator: `scripts/ghost-emu.sh install|launch|shot|ui|tap|text|key` drives a headless
emulator container named `gnotes-emu` on the build host (`EMU_CONTAINER=` to change it). Tests use `docs/fixtures/`, captured from
a throwaway local gnotes server with demo data.

## Release
CI is `.forgejo/workflows/android-ci.yml` (push and PR touching `android/`). A release is an annotated tag whose message is the
release notes:
```
git tag -a android-v0.1.0 -F notes.txt        # plain text, no '#' lines
git push origin main android-v0.1.0
```
`.forgejo/workflows/android-release.yml` builds the signed APK (`gnotes-0.1.0.apk` + `.sha256`) and creates the Forgejo release.
It needs four repo secrets: `ANDROID_KEYSTORE_B64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_PASSWORD`, `ANDROID_KEY_ALIAS`.
The keystore is created once and kept outside the repo; losing it means users must uninstall to update. The version comes
from the tag only (`versionCode = MAJOR*10000 + MINOR*100 + PATCH`); Gradle's default is `0.0.0-dev` / `1`.
