# Privacy Model

`tl;dh` is designed for local, temporary processing.

## Core principle

The app is fully usable offline. Sharing and inspecting WhatsApp/Telegram audio does not require internet access.

The app has internet permission for two manual actions only: the in-app update check and the one-time download of a recognition model. Neither runs automatically, also not after an update that brings a new recognition.

## Network behavior

Network access is only used when the user explicitly taps `Prüfen` or `Laden` for an app update, or loads a recognition model (setup, settings, or the offer of "Schnell" or "Genau" on the start screen).

The model download:

- fetches the files of the chosen model from a pinned Hugging Face revision: `fr-de.tzf.gz` and `silero_vad.onnx.gz` (TinyASR), `cohere-transcribe-2.0-nano-Q4_K_M.gguf` (Cohere Transcribe), `ggml-base-q5_1.bin` or `ggml-small-q5_1.bin` (Whisper)
- verifies size and SHA-256 before the model is used, for packed files before and after unpacking
- stores the model in app-private storage (`files/tinyasr-models`, `files/cohere-models`, `files/whisper-models`), outside the job folders
- keeps what has arrived of a large model when it is interrupted or cancelled, so the next try goes on from there; the settings show its size and delete it on request
- asks first if the connection is metered (mobile data, a hotspot) and 100 MB or more are missing. For that the app asks Android whether the connection is metered (permission `ACCESS_NETWORK_STATE`, which Android grants without a question); the answer is not stored
- sends nothing about the user or a voice note; like any download it shows the server the phone's IP address

Audio is never uploaded. Transcription runs entirely on the device.

After the download tl;dh tries the model on a short German sentence that comes with the app. The result (passed or not, and how long one minute of audio takes) is kept in the app's settings and deleted with the model. It contains nothing from a voice note. A voice note of at least 30 seconds updates the time.

The update check:

- queries GitHub Releases for the configured repository, including the checksums and the lowest Android version of a release
- ignores draft/prerelease/yanked releases
- selects a stable SemVer release with exact `tldh-<version>.apk`
- verifies SHA256 before install handoff

There is no analytics, telemetry, account system or cloud audio processing.

## Job data (one voice note)

A shared or opened voice note becomes a job: one folder `noBackupFilesDir/jobs/<uuid>/` in the app's private storage. It holds a working copy of the audio (16 kHz mono PCM, used for transcription and for replaying a word), whisper's temporary files and `state.json` (status, the recognition used, transcript with word times and confidences, the times at which speech was not understood or something may be missing, technical details). If "Genau" has checked the text of "Schnell", `state.json` holds both transcripts and how far the check has come. What you correct is in there, too, next to the recognized words, and while you type a correction, `draft.json` holds it so far. TinyASR and Cohere Transcribe read the working copy directly and write no files.

- The original audio is only read. It is never copied in full to a shared location, never modified and never deleted by tl;dh. This holds for files from a messenger's media folder too; tl;dh has no permission to write there.
- Nothing is sent anywhere. The job is processed on the device only.
- A job ends, and its folder is deleted, when the user closes the result (X, back, or "Session löschen"), cancels or discards it, or shares or opens a new voice note. Closing the app, switching apps, rotating the phone, turning the display off or swiping the app away from the recents list does not end a job.
- An error does not end a job as long as another attempt can work (storage full, recognition stopped, out of memory): tl;dh names the reason and offers "Erneut versuchen", "Andere Erkennung wählen" and "Verwerfen". Only a file that is rejected or cannot be decoded ends the job right away.
- When a voice note is interrupted or waits for the recognition model, leaving the screen with the back gesture deletes nothing. It is deleted only with "Verwerfen".
- Without a recognition model (first use) the voice note is decoded and stored before the model download, so it waits in the job folder and not in the messenger.
- A job older than 24 hours is deleted the next time tl;dh is opened: on start, and also when the user returns to the app while it is still in memory. A transcription that is running at that moment is finished first.
- The job state is written atomically (temporary file, sync, rename), with a format version. A damaged state or one with an unknown version is deleted rather than shown. If the phone cannot read the file at the moment, tl;dh asks whether to try again or discard it, and deletes it when it is a day old.

### After a crash or process kill

On the next start without a new voice note, the job is restored:

- A finished result is shown again, with the transcript and technical details. If its audio copy is missing or damaged, the text is shown and only listening to single words is off.
- A transcription that was interrupted once runs again automatically from the working copy.
- A transcription that was interrupted twice is not restarted automatically, and a finished result that could not be shown twice is not opened automatically; the user chooses between retrying and discarding. Both are counted in `state.json` before the attempt starts.
- "Abbrechen" in a progress notification left over from the earlier process ends the job instead of restarting it.
- A working copy that was not complete is deleted, and the user is asked to share the voice note again.

Audio picked with "Audiodatei öffnen" is read through the system file picker's temporary permission; tl;dh does not request storage permissions and keeps no reference to the file after the job ends.

Folders named `tldh-session-*` from earlier versions are removed on start.

Hard process kills can bypass Android lifecycle callbacks. Therefore the start-up cleanup is mandatory.

### Deletion safeguard

All deletion of voice-note data (working copies, whisper's temporary files, job states, and the session folders of earlier versions) goes through one function. It only deletes paths inside the app's own job folders, refuses `..` in paths and refuses any symbolic link on the way or as the target. Links inside a job folder are removed as links and never followed.

Recognition models (`files/tinyasr-models`, `files/cohere-models`, `files/whisper-models`) and update downloads (`cache/updates`) contain nothing from voice notes and are deleted by their own code, each only its own files.

## Background work and notifications

Transcription and downloads run in an app-wide engine. While something is running, tl;dh starts a foreground service (types `mediaProcessing` on Android 15+, `dataSync` before) with a silent progress notification and a partial wake lock, so the work continues when the app is in the background or the display is off. The display is never kept on. The service stops as soon as nothing runs.

When a summary finishes while tl;dh is not visible, it posts a "Zusammenfassung fertig" notification. Notifications contain only generic text, never words from the voice note. On Android 13+ the notification permission is requested once, when background work first starts; if it is denied, work still continues without visible notifications.

While a voice note is recognized, tl;dh notes every 2 seconds whether the display is on, whether the app is visible, which CPU cores the recognition uses and how fast the core clusters clock. It reads only its own process entries in `/proc` and the public cpufreq values, needs no permission and records nothing about other apps. The numbers are shown under "Technische Details" of the result and are deleted with the session; nothing is sent anywhere.

Before each run tl;dh asks Android how much memory is free, how warm the phone is and whether power saving mode is on, to decide whether the recognition may start and with how many threads. These values need no permission, are not stored and are not sent anywhere. Only your answer "Trotzdem versuchen" to too little memory is kept in the app's settings, per recognition, until you take it back or delete the model.

The check with "Genau" runs on the phone like everything else, on the same working copy. Comparing both texts happens there too. Nothing about it outlives the voice note: closing it, a new voice note and the 24 hours delete both texts together. The settings only remember whether "Automatisch genau prüfen" is on.

Corrections stay on the phone and are deleted together with the voice note, by the same rules. They are not used to learn anything and never written to the system log. What you type goes through your keyboard app, as everywhere on the phone; tl;dh asks it not to remember the words (`IME_FLAG_NO_PERSONALIZED_LEARNING`), but cannot check that it complies.

If battery use is set to "restricted" or notifications are off, the settings and the processing screen say so and link to the system page where it can be changed. tl;dh does not ask for an exemption from battery optimization.

## Recents overview and screenshots

On Android 13 and newer, tl;dh tells Android not to save a picture of the app for the recents overview, so the text of a voice note does not stay there. This covers the saved picture only: if the overview is opened straight from a result, Android shows the open app live, with its text. Android 12 and older save and show a picture as for any other app.

Screenshots stay possible.

## Clipboard

When users tap Copy, Android owns the clipboard content. The app cannot guarantee clipboard lifetime or visibility behavior across all Android versions and OEM skins.
