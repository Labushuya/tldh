# Testing

## Unit tests

`bash scripts/gradle.sh testDebugUnitTest` runs everything on the JVM; the log lists each test.

- `engine/TldhEngineTest` runs the real engine on Robolectric (test-only dependency) with real files and a child process that stands in for whisper-cli: failures and retries, restart in every job state, crash loops, 24 hours, cancelling in every phase, first use without a model, untouched original.
- `ui/TldhAppTest` opens the real activity: back gesture, setup, failure and result screens of a restored voice note.
- `job/*Test` cover the stored state, recovery decisions and the deletion guard. The symbolic-link tests are skipped on Windows without Developer Mode; in CI they must run and fail otherwise.
- `engine/AccurateRecognitionTest` does the same for "Genau" (Cohere Transcribe): who gets it, power saving mode, memory, mobile data, a long recording in pieces, restart after a crash.
- `engine/SecondPassTest`: first "Schnell", then "Genau" in the real engine: offered while somebody reads, shown at once in the background, short of memory, hot, in power saving mode, cancelled, closed, a new voice note meanwhile, a crash in every phase, the switch, and a text of 15 minutes without holding up the main thread.
- `analysis/TextComparisonTest`: what counts as a difference between two texts and what is only spelling, how words are aligned, and how they are marked. All examples are made up.
- `analysis/CorrectedTextTest`: replacing, removing and adding words, growing and shrinking a selection, "Stimmt so", damaged corrections, hundreds of random corrections with gaps and stretched words, and a text of 15 minutes. `analysis/CorrectionCarryTest`: which corrections are taken over into the other text, and which are asked about, in both directions.
- `engine/CorrectionTest`: corrections in the real engine: stored at once, in the summary, dates, replies and note, while "Genau" works and in the moment it ends, in both texts, undone, reset, after a restart, with a full storage, files from the version before, what is typed across a restart, and a text of 15 minutes without holding up the main thread.
- `ui/CorrectionScreenTest` does the same on the screen with real touches: the pane, the keyboard (made up) that covers neither field nor place, text that does not move in any single frame, turning the phone, the back gesture, large letters and a screen reader.
- `androidTest/.../PlacePaneTest` and `ResultScreenStressTest` need a device or an emulator: opening, typing and taking back with the phone's own keyboard, and how long that takes in a text of 15 minutes.
- `engine/QuickRecognitionTest` does the same for "Schnell" (TinyASR): new and existing installations, the recognition stored with a job, cut-off output, cancelling, files of a dead run.
- `transcription/SpeechGapsTest` and `engine/MissingSpeechTest`: speech without words at the start, in the middle and at the end, silence, wind, music and laughter, storing and restoring. All sounds are made up in `TestSounds`.
- `audio/SnippetPlayerTest` compares what is played with the part of the recording that was asked for.
- `engine/OtherRecognitionTest`: another recognition for a voice note that keeps failing, damaged and half-loaded models, a `state.json` that cannot be read for a while.
- `device/RunCheckTest`: the rules on made-up phones with 3, 4, 6, 8 and 16 GB and with 4, 6 and 8 cores, short of memory, hot, cooling down, in power saving mode.
- `transcription/SelfTestTest` and `engine/PhoneCheckTest`: the self-test passed, wrong, crashed and too slow, also with a voice note waiting; the real engine on a phone that is short of memory or hot; never two recognizers at once.
- `androidTest/.../ChildPriorityTest` runs on a device or emulator (workflow "Emulator share smoke test"): a recognizer's process takes over the lower priority and stays in the app's CPU group.
- `scripts/test-tinyasr.sh <work-dir> <model-dir>` needs only rustup and Python and runs in CI: TinyASR's own tests with the patch, those of `native/tinyasr-cli` (which places get a second try and which of the words found there are kept), and a real run of the program (built for the computer, not for Android) with the model from `RecognitionModels.kt` on `app/src/main/assets/sentence-de.ulaw`. It must understand every word.
- `scripts/test-cohere.sh <work-dir> <model-dir>` needs CMake, a C++ compiler and Python and runs in CI on an Arm computer: the tests of `native/cohere-cli`, and real runs of each variant that phones get, with the model from `RecognitionModels.kt`: the same sentence, and 32 times in a row (more than two minutes, five pieces), where every word must be there once and at the right time.
- `transcription/RecognitionModelStoreTest` downloads from an HTTP server inside the test: wrong checksums before and after unpacking, interruption, going on in the middle of a large file, a server that does not support that, a file that changed later, no space, and which model is used after an update. Cancelling is tested while the server stops sending, does not answer and cannot be reached; nothing helps the hanging transfer along, and it must end within 2 seconds.
- The fake whisper-cli, tinyasr-cli and cohere-cli are one shell script, and on Windows a small program built from `FakeWhisper.cs` with the C# compiler that comes with Windows.
- `scripts/check-recognizers-in-apk.py <apk>` checks the real `libtinyasr_cli.so` and `libcohere_cli*.so` in an APK (arm64-v8a only, 16 KB pages, no symbols, size); CI runs it on the debug APK and, before publishing, on the release APK.
- `transcription/LeftoverProcessesTest`: recognizers that outlived the app are ended, in a made-up `/proc`.
- `updates/GitHubReleaseClientTest` searches for updates on an HTTP server inside the test, with files of a release missing.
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
4. Delete the models in the settings (first the unused ones, then the one in use), share a note, wait for the setup, force-stop, reopen: "Sprachnachricht wartet". Download: the note is processed.
5. `adb shell run-as $PKG ls -R no_backup/jobs` shows one folder while a note is open and none after closing it. The original in the messenger still plays.

## Manual test: "Schnell" (TinyASR)

1. New installation (or app data cleared): share a note. The setup offers only "Schnell" with 34 MB; the note is processed right after the download.
2. Turn on flight mode during the download: the setup says "Keine Verbindung". Turn it off and tap again: it works. Cancel a download in the notification and start it again.
3. Update from a version with Whisper: nothing is loaded, notes are still recognized with Whisper, the start screen offers "Neu: Schnell". Load it, share a note, then delete the unused model in the settings.
4. Listen to single words at the start, in the middle and at the end of a note of several minutes: the word is in the snippet.
5. Share a note with times of day, durations and amounts: unsure ones are marked under "Stellen prüfen", "Termine & Zahlen" and in the transcript.
6. Crash the app (see above) while a long note is recognized with "Schnell", reopen: it continues with TinyASR ("Technische Details").
7. Damage the model, keeping its size: `adb shell run-as $PKG dd if=/dev/zero of=files/tinyasr-models/fr-de.tzf bs=1000000 count=30 conv=notrunc`. Share a note: "Erkennung beschädigt". "Neu laden" processes the note.
8. Damage it again, share a note, tap "Andere Erkennung wählen", then back: the question is still there. Choose "Ausgewogen": the note is processed with Whisper.
9. Delete one file of the model (`run-as $PKG rm files/tinyasr-models/silero_vad.onnx`), restart the app: the settings say "Nicht vollständig geladen" with its size, and "Ungenutzte löschen" removes the rest.

## Manual test: "Genau" (Cohere Transcribe)

On a phone with 6 GB or more:

1. Settings → "Genau", on mobile data: "Ohne WLAN laden?" comes, and "Nicht jetzt" loads nothing. On Wi-Fi it loads at once (335 MB).
2. Tap "Abbrechen" halfway: the download stops at once, and the settings say "Nicht vollständig geladen". Tap "Genau" again: it goes on from there. The same with flight mode instead of "Abbrechen", and with `adb shell am force-stop $PKG`.
3. After loading: "Kurzer Test läuft", then "Aktiv", and "Dein Handy" names the speed.
4. Share notes of 20 s, 5 min and close to 15 min. The progress moves piece by piece. "Technische Details" names transcribe.cpp, the variant (dotprod on phones since about 2019) and the threads. Compare the text at about 0:25, 0:50 and so on with the recording: no word is missing or doubled.
5. Listen to single words at the end of the long note: the word is in the snippet.
6. While the long note runs, scroll in another app and turn the display off: no stutter, and it goes on. `adb shell dumpsys meminfo` shows at most about 650 MB for `libcohere_cli`.
7. Power saving mode on, share a note: "Energiesparmodus ist an". "Trotzdem versuchen" starts it.
8. Crash the app while a long note runs, reopen: it continues with "Genau".

On a phone with 4 GB, the settings say that "Genau" needs 6 GB, and it cannot be chosen.

For this test turn off "Automatisch genau prüfen" and choose "Genau", so that it runs alone.

## Manual test: first "Schnell", then "Genau"

On a phone with 6 GB or more, with both loaded:

1. Settings: "Automatisch genau prüfen" is on, "Schnell" says "Aktiv", "Genau" says "Prüft danach". The start screen says "Schnell + Genau · bereit".
2. Share a note of several minutes and stay in the app. The waveform fills once and turns into the mark once. Then the quick text is there, and the line at the top counts up: "Wird genauer geprüft · … %". Scroll and read meanwhile: nothing moves or changes, no stutter.
3. When it is done, the line offers "Genaue Fassung anzeigen" with the number of differences. Scroll to the middle of the transcript first, then tap: the same place is on the screen, in the accurate text. Tap "Schnelle anzeigen": back to the same place.
4. Tap a word with a wavy line: the place is played, and the pane says what "Schnell" understood and offers to take it over. It stays until you close it. "Stellen prüfen" begins with differences about numbers, times and negations.
5. Share another note and leave the app as soon as it runs. The notification never says "fertig" while the check runs. At the end it says "Genau geprüft und fertig"; opening it shows the accurate text at once.
6. Tap "Abbrechen" in the line, and in another note in the notification: the quick text stays, and "Genauer prüfen" starts the check again.
7. Crash the app during the check (`adb shell am crash $PKG`) and reopen: the quick text is back at once, and the check goes on. Crash it again: it waits for "Genauer prüfen".
8. Power saving mode on: the quick text stays, and the line says why. "Genauer prüfen" starts it all the same.
9. Share a new note while the check runs: only the new one is left.
10. Turn off "Automatisch genau prüfen": a note ends with the quick text, and "Genauer prüfen" is there.
11. New installation: the setup offers only "Schnell". After closing the first result, the start screen offers "Genau" below "So geht's"; "Nicht jetzt" makes it disappear for good.

## Manual test: listening and correcting

With "Schnell" and "Genau" on the phone. Use a note of several minutes with names, times and, if possible, a place that was not understood.

1. Tap any word in the transcript, also one without a mark. It is played, and a pane comes up at the bottom. The text does not jump. Tap the same word again: it stops. "Noch einmal abspielen" plays it again.
2. "+" and "−" on the left and right: the selection in the text grows and shrinks by one word at that side, also across a line break. Listen again: the longer part is played.
3. "Selbst tippen": the keyboard comes up, and both the field and the place are visible above it. Try it with a word in the last line on the screen, with the last word of the transcript, with the phone held sideways and, on a foldable, in both states. Type something, "Übernehmen".
4. The pane says what has changed and offers "Rückgängig". The new words have a thin line below them, and the legend says "unterstrichen von dir". The summary, "Termine & Zahlen" and the replies above follow. The text under your eyes does not move while they do.
5. Tap the corrected place: it says what was recognized. "Zurücksetzen" brings it back. Correct it again, then "Rückgängig" right away.
6. Empty the field: the button says "Entfernen". A small "–" stays in the line; tapping it says what was there.
7. Tap "… nicht verstanden · anhören" and a small "…?": type what is said there. The row is gone, and "Stellen prüfen" counts one less. Tap the new words: exactly that part is played.
8. On a marked word tap "Stimmt so": the mark is gone, and so is the row under "Stellen prüfen". Work through all of them: "Keine Stelle mehr offen".
9. Correct a name in the quick text while "Genau" still works. When it is done, switch: the name is right in the accurate text, too. Correct something there and switch back: it is right in both.
10. In the quick text tap a word that differs: the pane offers what "Genau" understood, and in the accurate text what "Schnell" understood. Take it over.
11. Look for a place where the accurate text has more words than the quick one. Correct it in the quick text and switch: "Deine Korrektur: „…“, übernehmen?" comes first under "Stellen prüfen". Try both answers, and "Rückgängig" after each.
12. Begin to type, then turn the phone, fold it, switch to another app and back, and end the app (`adb shell am force-stop $PKG`), each time without tapping "Übernehmen": place and input are still there. Leave the app in the middle of typing until "Genau" is done: you come back to the same text.
13. The back gesture closes the keyboard, then the field, then the pane, and only then the voice note.
14. Correct something and crash the app at once (`adb shell am crash $PKG`): the correction is there after the restart.
15. "Alles kopieren" and "Als Notiz kopieren": the corrected text, without any of the signs.
16. TalkBack on: swipe through the transcript sentence by sentence, double tap one, make the selection smaller, type, "Übernehmen". Everything in the pane is read out with a name. Then the same with the largest letters Android offers: every button can be reached, if necessary by scrolling in the pane.
17. A note of about 15 minutes, "Ganz anzeigen", 20 corrections and more: scrolling, tapping and typing stay as smooth as at the start.
18. Close the voice note: `adb shell run-as $PKG ls -R no_backup/jobs` shows nothing. The original in the messenger still plays.

## Manual test: speech that was not understood

Use `.github/smoke/e2e-audio.ogg` (a synthetic voice, 2:38 min) with "Schnell".

1. Above "Kurz gesagt" it says "Nicht alles verstanden: Etwa … fehlen."
2. "Stellen prüfen" begins with "Nicht verstanden" and the length of each place. Playing one starts and ends with the speech that is missing.
3. In the transcript, the rows "… nicht verstanden · anhören" stand between the right words. Tapping plays exactly that part, also a long one, and opens the pane; a second tap stops it.
4. "Alles kopieren" and "Als Notiz kopieren" name the places.
5. Crash the app on the result, reopen: the places are still there.
6. Share a normal voice note with pauses and, if possible, one with music or wind: pauses are not reported.
7. Look for a small "…?" in the transcript (several notes, if necessary). Tapping plays that moment. It is not under "Stellen prüfen" and not in copied text. With TalkBack on, swipe to it: "Hier könnte etwas fehlen, bei …", and a double tap plays it.
8. Below a text from "Schnell" it says "Bei „Schnell“ können einzelne Wörter fehlen.", below one from "Genau" it does not.

## Manual test: what the phone can take on

1. New installation: load "Schnell" while a note waits. "Kurzer Test auf deinem Handy" shows for a few seconds, then the note is processed.
2. Settings → "Dein Handy": the tier and the memory fit the phone. "Tempo mit …" names a time; compare it with a note of several minutes ("in 8 s transkribiert"). Tap "Messen".
3. Use "Genau", share a note: with little free memory (many apps open) "Gerade ist wenig Arbeitsspeicher frei" comes instead of a slow phone. "Schnell" still runs ("Andere Erkennung wählen"). With a Whisper model there is also "Trotzdem versuchen", and "Schnell" is offered first. Having tapped it, the next voice note starts without a question; Settings → "Dein Handy" → "Wieder fragen" takes it back.
4. Heat can be simulated: `adb shell cmd thermalservice override-status 3`, share a note: "Dein Handy ist zu warm", also in the notification. Leave it like that for 15 minutes: "Dein Handy ist noch zu warm" with "Trotzdem versuchen". `override-status 2`: it starts by itself, "Technische Details" says "weniger, weil das Handy warm war". `cmd thermalservice reset` at the end.
5. "Technische Details" of a note: the recognizer is in the same CPU group as the app and has "nice 5". While a long note runs, scroll in another app: no stutter.
6. Power saving mode on, share a note: "Schnell" runs as always.

## Updater smoke tests

1. Install the single release APK.
2. Open `tl;dh`.
3. Tap `Nach stabilem Update suchen`.
4. If no newer stable release exists, app should say it is up to date.
5. If a newer stable release exists, app should show it, download only after user confirmation, verify SHA256, and then open Android's installer UI.

There must be no background update check, no silent notification and no stale progress UI after rotation/fold-unfold.
