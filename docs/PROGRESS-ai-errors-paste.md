READY

# AI errors and long-press paste

Branch `fix/ai-errors-paste`. Not pushed, not tagged.

## Verified

- Server unit tests for every mapping (503 offline, network, timeout, 429, 401/403, other, long or empty upstream message): `cargo test -p gnotes-server chat::tests`.
- API test against a stand-in AI service that answers 503, 429, 401, 500 and nothing at all: `ai_failures_say_what_happened`. Full `cargo test -p gnotes-server`: 47 + 82 passed.
- Android: `testDebugUnitTest` and `assembleDebug` pass (incl. `PressTargetTest`); minified `assembleRelease` (unsigned) builds.
- Emulator (own container `gnotes-emu`, demo server and stand-in AI on this machine, fake notes):
  - Tidy up sheet shows each new text, light and dark, and "Try again" re-runs it (`docs/screenshots/android-ai-error-*.png`).
  - Long press past the end of a line: before the fix it selected "butter"; after, the caret goes to the line end and Paste shows (`android-long-press-before.png`, `android-long-press-after.png`). Paste inserts; a long press on a word still selects it.
  - `android/scripts/check-long-press.sh` (types after each press, reads the note back) passes on the fixed build.

## Not verified

- Web and GTK were not run. They already show the server's `message` and have Try Again on Tidy Up / Edit with AI, so they pick up the new texts; no client code changed there.
- No instrumented or Robolectric UI test for the paste fix: Robolectric can't run it (minSdk 29; the text field's magnifier crashes it). The emulator script above is the UI test.
- Not run: the AI Summary sheet's error after a failed *Summarize* on the emulator (same server message, existing "Summarize again" button).

## Decisions

- Error shape: still HTTP 409 with `error: "conflict"` and `message` (now plain words). New fields `reason` (`offline`, `unreachable`, `timeout`, `rate_limit`, `auth`, `error`) and `upstream` (the service's own one-line message). Documented in `docs/API.md`. Scribe's streamed `error` event carries them too.
- Covered on the server: chat completions (Tidy up, Edit with AI, AI prompt, Summary, Scribe, search answers, photo text), transcription, and search-by-meaning queries.
- Android Tidy up sheet has "Close" and "Try again" on failure. Edit/Write already re-run from their form; Summary already had "Summarize again".
- Version bump skipped on purpose: AGENTS.md says `versionName`/`versionCode` come only from the `android-vX.Y.Z` tag and must never be edited in Gradle. Tag `android-v…` to ship.
- Paste fix: `BlockEditor.beginDrag` always selected the nearest word. It now checks whether the press is on text (`PressTarget.onText`); if not, it focuses the block, puts the caret there and asks `SelectionOverlay` for a Paste / Select all menu.
