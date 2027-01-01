# Testing

## Unit tests

`bash scripts/gradle.sh testDebugUnitTest` runs everything on the JVM; the log lists each test.

- `engine/TldhEngineTest` runs the real engine on Robolectric (test-only dependency) with real files and a child process that stands in for whisper-cli: failures and retries, restart in every job state, crash loops, 24 hours, cancelling in every phase, first use without a model, untouched original.
- `ui/TldhAppTest` opens the real activity: back gesture, setup, failure and result screens of a restored voice note.
- `job/*Test` cover the stored state, recovery decisions and the deletion guard. The symbolic-link tests are skipped on Windows without Developer Mode; in CI they must run and fail otherwise.
- The fake whisper-cli is a shell script, and on Windows a small program built from `FakeWhisper.cs` with the C# compiler that comes with Windows.
- Everything else covers formats, limits, transcript parsing, analysis, text and updates.

## Manual smoke test: HONOR Magic V2

1. Install `tldh-<version>.apk` from GitHub Releases.
2. Share a WhatsApp voice note to `tl;dh`.
3. Confirm app opens from Sharesheet.
4. Confirm metadata/fake summary renders.
5. Tap Copy All.
6. Close app.
7. Reopen app and confirm no previous result is visible.
8. Repeat with folded/unfolded device state.

## Manual test: voice notes survive interruptions

With the debug build (`PKG=dev.bitsbots.tldh.debug`):

`adb shell am crash $PKG` makes the app crash, `adb shell am force-stop $PKG` ends its process.

1. Crash the app while a longer note is transcribed and reopen it: it runs again by itself. Crash it a second time: tl;dh asks.
2. On that question use the back gesture: the app closes. Reopen: the question is still there.
3. With a result on screen: force-stop, reopen: the result is back, and single words can be played.
4. Delete the models in the settings, share a note, wait for the setup, force-stop, reopen: "Sprachnachricht wartet". Download: the note is processed.
5. `adb shell run-as $PKG ls -R no_backup/jobs` shows one folder while a note is open and none after closing it. The original in the messenger still plays.

## Updater smoke tests

1. Install the single release APK.
2. Open `tl;dh`.
3. Tap `Nach stabilem Update suchen`.
4. If no newer stable release exists, app should say it is up to date.
5. If a newer stable release exists, app should show it, download only after user confirmation, verify SHA256, and then open Android's installer UI.

There must be no background update check, no silent notification and no stale progress UI after rotation/fold-unfold.
