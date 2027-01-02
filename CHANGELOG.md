# Changelog

All notable changes to this project will be documented in this file.

The format is based on Keep a Changelog, and this project follows Semantic Versioning.

## [Unreleased]

### Added
- Listen and correct: tap any word in the transcript to hear it and put it right. Take over what the other recognition understood with one tap, type it yourself, take a word out, or fill in what was not understood. The selection grows and shrinks word by word. "Stimmt so" confirms a marked place. What you have corrected has a thin line; tapping it shows what was recognized and offers "Zurücksetzen", and right after a change there is "Rückgängig".
- Everything follows your corrections: the summary, dates and amounts, replies, the note and copied text. Corrected and confirmed places are no longer marked and disappear from "Stellen prüfen". The text under your eyes stays where it is.
- A correction counts in the quick and in the accurate text. "Genau" never overwrites one, also if you correct while it is still working. Where it is not clear which words a correction belongs to in the other text, tl;dh asks: "Deine Korrektur: „…“, übernehmen?"
- Corrections are stored at once and survive a crash, and so does what you are typing. They are deleted together with the voice note. Your keyboard is asked not to learn from what you type.
- With TalkBack the transcript can be read and opened sentence by sentence.
- Read at once, checked afterwards: with "Schnell" and "Genau" both on the phone, you read the quick text after a few seconds, and tl;dh checks it with "Genau" by itself. A line at the top shows how far it is. While you read, the text does not change under your eyes: the accurate one is offered, with the number of differences and how many of them matter. If you come back later, it is there at once. You can switch between both and stay in the same place. The setting "Automatisch genau prüfen" turns it off; then "Genauer prüfen" does it for a single voice note. If memory is short, the phone is hot or power saving mode is on, the quick text stays and the line says why.
- In the accurate text you see what "Schnell" understood differently. Spelling does not count (punctuation, capitals, "15 Uhr" or "fünfzehn Uhr", words written together or apart). Words "Genau" was not sure of and "Schnell" heard differently are marked with a wavy line, words where only one of the two holds with quiet dots. Differences about numbers, times, amounts and negations are always marked clearly and come first under "Stellen prüfen". Tapping plays the place and says what "Schnell" understood. Words only "Schnell" heard show up as a small "…?".
- The second pass survives a crash: the quick text is back at once, and the check goes on. After two crashes it waits for "Genauer prüfen". "Abbrechen" ends only the check.
- New installations set up "Schnell" first. On phones with 6 GB or more the start screen then offers "Genau"; nothing loads without a tap. Whisper is no longer part of the normal choice. If you use it, it stays, and if "Schnell" does not work on your phone, "Andere Erkennung wählen" still offers it.
- "Genau" is now [Cohere Transcribe 2 Nano](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano), for phones with at least 6 GB of memory: clearly fewer mishearings than the other recognitions. It is loaded only if you choose it in the settings (335 MB). A voice note of almost 5 minutes took 33 to 87 seconds on three test phones. Long voice notes are recognized piece by piece, each one cut in a pause. In power saving mode it starts only if you say so. On smaller phones the settings say why it is missing.
- Large models go on loading where they stopped, after a lost connection, a cancelled download or a restart. Over mobile data or a hotspot, tl;dh asks before it loads 100 MB or more. A running download can be cancelled in the app, not only in the notification.
- Where only a word or two may be missing, the transcript shows a small "…?"; tapping plays that moment. It does not count as a place to check and is not copied. Below a text from "Schnell" a line says that single words can be missing.
- tl;dh looks at what your phone has left before it starts. If there is too little free memory, the voice note waits and the app says why; with Whisper you can start anyway, and tl;dh remembers that answer (the settings take it back). On a phone with little memory it offers "Schnell" as the better way. On a warm phone it uses fewer processor cores, on a hot one it waits and starts by itself once the phone has cooled down. If that takes longer than a quarter of an hour, it asks.
- After loading a recognition, tl;dh tries it on a short German sentence and tells you how long this phone needs for one minute of audio. Until then the one you had stays in use, also if the app is gone during the test. If the test fails, it says so, you can choose another one, and a waiting voice note does not start with it on its own. A waiting voice note starts after a few seconds at the latest.
- Settings: "Dein Handy" shows what the phone is equipped for, the measured speed, and the reason if something is not possible at the moment.
- "Schnell": a second recognition, [TinyASR](https://github.com/dkaraush/tinyasr). It is the default for new installations, and the setup loads only its model (34 MB). A voice note of almost 5 minutes took 6 to 12 seconds on three test phones. Word times, listening to a word, marks for uncertain words and the technical details work as with Whisper.
- Speech without text is no longer silent. Where somebody speaks but no words were recognized, the transcript shows "0:42–1:03 nicht verstanden · anhören"; tapping plays exactly that part. These places come first under "Stellen prüfen", are named in copied text, and if 10 seconds or a tenth of the recording are missing, the result says so above the summary. This works with every recognition; with Whisper, shorter omissions can stay unnoticed.
- "Schnell" tries places it left out a second time. With the synthetic test voice that recovered half of the missing words; the rest of the text stays as it was.
- If Whisper is already set up, nothing is loaded or deleted by the update and your recognition stays in use. The start screen offers "Schnell" until you load it or tap "Nicht jetzt". In the settings, models you no longer use can be deleted without touching the one in use.
- An open voice note remembers its recognition and continues with it after a restart. If that model was deleted in the meantime, the setup asks instead of showing an error.
- Uncertain dates, times and amounts are marked under "Termine & Zahlen" too, and say "(unsicher erkannt)" in copied notes. Suggested replies leave an uncertain time out instead of confirming it.
- The settings show the full license texts.
- A voice note survives a crash or a process kill. Its working copy and state are kept in the app's private storage until the note is closed, discarded or replaced, and are restored on the next start: a finished result comes back with its details, an interrupted transcription runs again once, and after a second interruption the app asks whether to retry or discard.
- If processing fails for a reason that can go away (storage full, recognition stopped, memory short), tl;dh names the reason and offers "Erneut versuchen", "Andere Erkennung wählen" and "Verwerfen" instead of dropping the voice note. With another recognition, the same voice note goes on right away.
- If a recognition understands nothing or fails, tl;dh checks whether its files are damaged. If so, it says that and offers to load them again, instead of claiming that nobody speaks.
- A recognition that was only loaded in part shows up in the settings with the storage it takes, and can be deleted. Only files it rejects or cannot decode end right away.
- First use without a model: the voice note is taken over before the download, so it survives leaving or losing the app during setup. Closing the setup asks before it discards the note.
- A finished result whose audio copy is missing or damaged is still shown; only listening to single words is off, with a note saying so.
- On Android 13 and newer, Android no longer saves a picture of tl;dh for the recents overview (`setRecentsScreenshotEnabled(false)`). If you open the overview straight from a result, Android still shows the open app live, and older versions show a picture as before. Screenshots stay possible.

### Changed
- Whisper small is now called "Gründlich"; its old name "Genau" stands for Cohere Transcribe. Nothing else changes for those who use it.
- New permission "Netzwerkstatus" (granted by Android without a question), only to find out whether a download would use mobile data.
- Android 10 or newer is required. The update check only offers versions that install on your phone, and says so if a newer one needs a newer Android.
- At least two processor cores stay free, and the recognition steps behind the app you are using. "Schnell" uses at most three cores.
- Sentences, dates and amounts are never joined across a place where speech is missing; "…" shows where a sentence is cut off.
- "Stellen prüfen" lists times, numbers and negations before conditions and must/can, recognizes durations ("halbe Stunde", "anderthalb", "Minuten") and can show all places instead of the first six.
- Model downloads name the reason in plain words if something goes wrong (no connection, too little storage, damaged file) and check the free storage first. Cancelling takes effect at once, also while the connection hangs.
- The start screen shows the chosen mode ("Ausgewogen · bereit") instead of the model name.
- The progress and the remaining time no longer jump back while a voice note is recognized.
- On the question about an interrupted voice note, the back gesture only leaves the app. Only "Verwerfen" deletes.
- A finished result is shown even if storing it fails, and a result that could not be shown twice is not opened automatically again.
- "Abbrechen" in a progress notification from before a crash ends the voice note instead of starting it again, also when the app already asks whether to retry or discard it. A finished result stays.
- If an open voice note cannot be read from the phone's storage at the moment, tl;dh tries again and then asks, instead of silently showing the start screen.
- The note's date is when the voice note came in, also after a restart.
- Voice-note data is deleted in one place only, with a guard that refuses paths outside the app's job folders, `..` and symbolic links. The original audio is never modified or deleted.
- Voice notes older than 24 hours are removed on the next start and when returning to the app, with a short message; a running transcription is finished first. `tldh-session-*` folders from earlier versions are removed on start.
- Whisper's temporary WAV file and its process are cleaned up also when starting the process fails.
- The progress notification has percentage and remaining time in its title ("45 % · noch etwa 2 min"), so both are visible while it is collapsed. Before, they were in the text, which Android cut off or left out. Downloads start with the percentage too ("45 % geladen").
- The privacy note on the start screen is shorter and says the same.

### Fixed
- The search for updates goes on if a file of a single release cannot be loaded. If that is the only newer release, it says so instead of "Du hast die neueste Version".
- Tint and underline of uncertain words sit on their word on every line. From the second line on they were too high, and the underline ran through the word like a strikethrough. A word that wraps is marked on both lines.
- "Technischer Grund" on the error page is one short line, e.g. "Erkennung beendet, Code 137", instead of whisper's progress output or an internal file path. Whisper's own output goes to the log of debug builds only.
- Text behind the short confirmation, the top bars and the bottom button area no longer shows through.
- On the start screen, content no longer scrolls into the clock and icons of the status bar.
- In the result and the settings, text no longer runs behind the buttons of the navigation bar while scrolling.


## [0.7.6] - 2026-11-06

### Added
- Measurements per run under "Technische Details": for "Display an, App offen", "Display an, App im Hintergrund" and "Display aus" tl;dh shows how long whisper ran, how fast (× real time), which cores its threads were on, which cores Android allowed, which CPU group whisper and tl;dh itself are in, and the current/maximum clock per core group. Progress is credited to the time whisper actually worked on each 30-second window, and pauses in which tl;dh itself could not measure are shown as a gap instead of being counted for a state. This shows on the phone why a run with the display off is slower, instead of guessing.
- Threads can be chosen for testing under Einstellungen → Erkennung (Auto or up to two fewer). The technical details say whether the count was automatic or manual.
- Hints only when something is in the way: if battery use is "restricted" (Android stops background work once the app is left) or notifications are off, the settings and the processing screen say so and open the right system page. No new permission, no battery-optimization exemption request.

### Changed
- The processing screen no longer promises a notification when notifications are off, and warns when leaving the app would stop the work.


## [0.7.5] - 2026-11-01

### Changed
- New processing animation, "long story, short" in motion: transcribed audio is squeezed into a dense glowing strip, so the waveform gets shorter as whisper advances. The 30-second window whisper is working on shimmers, a blinking line marks the position. When the transcript is done, the strip contracts into the tl;dh mark (three bars and a dot) before the result fades in. With animations turned off in Android (Bedienungshilfen → Animationen entfernen) the waveform changes without motion.


## [0.7.4] - 2026-10-31

### Changed
- Much faster transcription. whisper-cli ran with its defaults since 0.4.0: a 5-wide beam search, up to 5 candidates per retry on unclear passages and a fixed 4 threads. The STT bench, where Whisper felt fast, decoded greedily. tl;dh now decodes greedily too and uses as many threads as the phone has fast cores (e.g. 5 on a Snapdragon 8 Gen 2, at most 6).
- Technical details of a result show threads and decoding mode.


## [0.7.3] - 2026-10-31

### Fixed
- The app froze ("App reagiert nicht – Warten oder Schließen") when the result of a long voice note appeared. Every uncertain word in the transcript was a separate tappable link; with hundreds of them the text was laid out again and again, which took over 90 seconds for a 5-minute note in a stress test. Uncertain words are now tinted and underlined in one text with a single tap handler, underline positions are computed once per layout, and the collapsed transcript only lays out its first words.

### Added
- Instrumented stress test for the result screen (900 words, many uncertain) and an end-to-end emulator test that transcribes a real 3-minute German voice note while the app goes to the background, the display turns off and the phone rotates.


## [0.7.2] - 2026-10-31

### Fixed
- Android 15: sharing a voice note crashed tl;dh right away (the app opened, then you were back in WhatsApp and tl;dh showed the empty start screen). The background service was started with the Android 15 type "media processing", which the AndroidX helper silently dropped; Android 15 rejects a service without type and ends the app. The type now goes straight to the platform.
- If Android refuses the background service for any other reason, tl;dh no longer crashes; the voice note is processed anyway.

### Added
- Emulator smoke test in CI (Android 14, 15, 16): shares an audio file into the app, checks for crashes, the foreground service, leaving the app and rotation.


## [0.7.1] - 2026-10-31

### Fixed
- Rotating the phone (or any other configuration change) no longer restarts a running voice note from the beginning or loses a result. Processing, model and update downloads now live outside the screen in an app-wide engine; the screen only shows its state.
- Reopening tl;dh from recents no longer processes the last shared voice note again.
- The display no longer has to stay on: v0.7.0 kept the screen awake during processing and downloads; that is removed.

### Changed
- Voice notes keep processing when you leave the app or turn the display off. While work runs, a silent progress notification (with "Abbrechen") keeps tl;dh alive; Android hides it for short jobs. When the summary is ready and you are elsewhere, tl;dh posts "Zusammenfassung fertig"; tapping it opens the result. Notifications never contain content of the voice note.
- Android 13+ asks once for the notification permission, the first time background work starts. Without it, processing still continues; only the notifications are hidden.
- Model and update downloads can be cancelled and continue in the background as well.


## [0.7.0] - 2026-10-31

### Added
- Complete redesign of every screen (start, setup, processing, result, settings, error) following the new [DESIGN.md](DESIGN.md): calmer layout, Bricolage Grotesque for headlines, 48 dp touch targets, sentence-case German copy.
- Subtle macOS-like glass: top bars and bottom docks turn to frosted glass while content scrolls underneath (backdrop blur on Android 12+), glass toast and snippet player, lit hairline rims on surfaces and the main button.
- "Audiodatei öffnen": pick audio from storage. Besides Ogg/Opus voice notes, M4A/AAC, MP3, WAV, FLAC, AMR and WebM are now accepted.
- Processing screen with the real waveform of the voice note, step list, live recognized text and a remaining-time estimate.
- Uncertain words get a second cue besides color: dotted underline (unsure) and wavy underline (very unsure), also in the summary and the check rows, with a legend.
- Snippet player pane with stop button; play buttons show an equalizer while playing.
- Settings screen: model choice with recommendation and download progress, delete models (with confirmation), default reply tone, toggle for word marking, updates, privacy statements, licenses.
- New app icon (three bars ending in a dot) as adaptive vector icon with Android 13 themed-icon layer; dark window background and Android 12 splash.
- New README, banner and brand assets.

### Fixed
- Closing a result or tapping "Session löschen" now deletes the session and returns to the start screen with a confirmation; previously the transcript and summary stayed visible.
- No white flash on app start; system bar icons stay light on the dark UI.

### Changed
- The screen stays on while a voice note is processed or a model/update downloads.


## [0.6.0] - 2026-10-31

### Added
- Reply suggestions: rules detect what the voice note asks for (appointment request, request, yes/no question, open question, cancellation, thanks, plain info) and offer three replies (agree, decline or alternative, defer).
- Three tones: kurz, freundlich, förmlich (Sie); the chosen tone is remembered.
- Appointment replies reuse the time phrase from the transcript verbatim, e.g. "Passt, am Samstag um 17 Uhr bin ich dabei."
- Tap a reply to copy it for pasting into WhatsApp; "Als Notiz kopieren" copies TL;DR, questions, dates & numbers and tasks as a note with date and duration.

### Known limitations
- Replies are templates: they do not quote the requested item ("die Getränke") and cover only the most important intent of a message.


## [0.5.0] - 2026-10-31

### Added
- "Prüfen" card: meaning-critical words (negations, times/dates, numbers/amounts, conditions, modal verbs) that whisper recognized with low confidence, most uncertain first, each with its sentence and a button to replay that moment.
- Rule-based TL;DR: the most informative 1–2 sentences, scored by questions, requests, dates, numbers and repeated keywords; greetings and sign-offs are skipped. Everything is taken verbatim from the transcript.
- Key points in three groups: "Fragen an dich", "Termine & Zahlen" (phrases such as "am Samstag um 17 Uhr", "20 Euro") and "Aufgaben & Bitten".
- "Alles kopieren" now includes TL;DR, checks, key points and transcript.

### Changed
- whisper-cli binaries are stripped in the native build, which shrinks the APK and the installed size.
- `PreviewSummaryEngine` is replaced by `RuleBasedSummaryEngine`; unused tag/category/reply fields are removed from the summary model.

### Known limitations
- Names are not flagged yet: German capitalizes every noun, so a rule cannot tell names apart without a name list.
- Confidence thresholds (0.70 / 0.40) are initial values and still need calibration against real voice notes.


## [0.4.0] - 2026-10-31

### Added
- Local transcription with `whisper.cpp` `v1.9.5`: `whisper-cli` is cross-compiled for arm64-v8a in CI (pinned tag and commit) and bundled in two CPU variants, selected at runtime from `/proc/cpuinfo`.
- On-demand Whisper model download (`base` q5_1 ≈ 60 MB, `small` q5_1 ≈ 190 MB) from a pinned Hugging Face revision with size and SHA-256 verification, plus a device-based recommendation.
- Word-level confidence from whisper's token probabilities with three levels; uncertain words are highlighted in the transcript.
- Tap an uncertain word to replay the moment around it from the session audio.
- Processing progress with cancel; whisper runs as a child process, so cancelling stops it immediately.

### Changed
- The Android on-device recognizer spike is removed.
- The TL;DR card is labeled as a preview of the first sentences until the rule-based summary of v0.5.0.
- Each new share wipes the previous session before processing.
- Copied text is flagged as sensitive so Android 13+ hides it in the clipboard preview.
- Roadmap: meaning-critical word warnings and summary next (0.5.0), replies and note mode (0.6.0); tags and categories postponed.


## [0.3.0] - 2026-07-04

### Added
- Add first local transcription spike using Android on-device file recognition when available on the device.
- Add PCM preparation pipeline for shared audio: decode via Android media stack, convert to 16 kHz mono PCM, then pass a file descriptor to the local recognizer.
- Add transcript-aware result output with copyable transcript and compact technical details.

### Changed
- Reduce result-screen text density by making technical diagnostics secondary.
- Increase TL;DR contrast with a brighter dedicated summary card.
- Keep duration guardrails as the safety gate before local transcription attempts.

### Known limitations
- v0.3.0 is a spike: transcription depends on Android on-device recognition support on the actual device. If unavailable or unreliable, tl;dh falls back to the validated audio-ingest/guardrail output instead of pretending a transcript exists.
- Native `whisper.cpp` integration remains the next hardening step after this device-level local transcription spike.

## [0.2.5] - 2026-07-04

### Added
- Add new `Long story, short.` banner/logo assets to the repository and app resources.
- Add guarded update downloads with a foreground keep-screen-on state and a partial wake lock.
- Add v0.3.0 Whisper spike planning document based on the validated 4:45 min WhatsApp OGG_OPUS Share protocol.

### Changed
- Shift the in-app color direction toward the deep magenta `#a50b5e` brand accent.
- Add more bottom breathing room to the scrollable mobile UI so dense result cards do not sit flush against the display bottom.
- Make update-download interruption messages more specific and actionable.


## [0.2.4] - 2026-07-04

### Fixed
- Prominently surfaces duration guardrail warnings directly below the TL;DR card.
- Includes warnings/guardrails in the copied Share protocol output.
- Adds explicit warning key points when audio duration exceeds the 3-minute warning threshold.

## [0.2.3] - 2026-07-04

### Added
- Add audio duration probing via Android media metadata before the transcription spike.
- Add duration guardrails: 3-minute warning, 10-minute soft limit warning, and 15-minute hard limit rejection.
- Add unit tests for long-audio warnings, hard-duration rejection, and duration formatting.

### Changed
- Include duration and duration-policy diagnostics in the share-result output.
- Improve GitHub updater HTTP 404 messaging for private or non-public release repositories.

## [0.2.2] - 2026-07-04

### Changed
- Collapse release model from split `offline`/`updater` flavors into one single APK: `tldh-<version>.apk`.
- Keep the app fully offline-capable while including a manual in-app update checker in the same APK.
- Update GitHub Actions to build, sign, checksum and publish one APK per SemVer release.
- Update stable release selection to require exact `tldh-<version>.apk` assets and ignore legacy split-flavor APKs.

### Fixed
- Fix Kotlin regex escaping in SHA256 checksum parsing.
- Remove duplicate flavor-specific `ApkInstaller` source-set risk by using one main implementation.
- Move `FileProvider` configuration into the single main app manifest.

## [0.2.1] - 2026-07-04

### Added
- Add manual stable in-app updater MVP.
- Add GitHub release client with SHA256 verification and stable APK selection.

### Changed
- Keep core app fully offline while allowing optional manual update checks when internet is available.

### Fixed
- Reprocess shared audio intents delivered through `onNewIntent` so sharing a WhatsApp voice note into an already-running app updates the UI.
- Build SemVer-named signed APKs through the release workflow instead of relying on CI debug artifacts for install testing.
- Allow release workflows to inject `VERSION_NAME` and `VERSION_CODE` into Gradle builds.

## [0.2.0] - 2026-07-04

### Added
- Harden audio ingest policy and Ogg/Opus detection.
- Add 32 KB header probe and 50 MB MVP file-size policy.
- Add audio ingest policy unit tests.

## [0.1.0] - 2026-07-03

### Added
- Initial `tl;dh` Android project bootstrap.
- Android Share Target for `audio/*`, `application/ogg`, and defensive `application/octet-stream`.
- Kotlin/Compose UI in the pulsating-purpur brand direction.
- Session manager with orphan cleanup on startup.
- Audio metadata inspection and Ogg/Opus header detection.
- Fake summarizer to prove the end-to-end share/result/copy flow.
- Updater-domain model: SemVer, stable release selection, checksum helper, APK install intent helper.
- GitHub Actions for CI, release builds, and stable-manifest verification.
- Professional GitHub repo docs, templates, README, changelog, and brand assets.

### Security
- No analytics, telemetry, account system, database, or persistent audio storage in the MVP.
