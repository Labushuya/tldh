# Architecture

## Current v0.7.1 shape

```text
ACTION_SEND intent (share)        ACTION_OPEN_DOCUMENT ("Audiodatei öffnen")
  ↓                                 ↓
MainActivity (handles the intent once) → TldhEngine (process-wide; state machine
                                          Idle → Processing → Result | NeedsModel | Interrupted ⇄ ChooseRecognition | Error)
  ↓                                        ↘ TldhWorkService (foreground service + wake lock while work runs)
  ↓
JobStore (job folder in noBackupFilesDir/jobs, atomic state.json, restore on start; JobFileGuard is the only delete path for voice-note data)
  ↓
AudioIngestor (format detection, size and duration limits)
  ↓
PcmAudioPreparer (MediaCodec decode → 16 kHz mono PCM16) → WaveformSampler (loudness bars)
  ↓
SpeechRecognizer (a child process per run, see below)
  ├─ TinyAsrTranscriber ("Schnell": tinyasr-cli, one JSON line per piece of speech, second try for places it left out)
  └─ WhisperCliTranscriber (whisper-cli; WhisperJsonParser → WordAssembler)
  ↓
words with times and probabilities
  ↓
SpeechGaps (speech without words, from the audio, the word times and the recognizer's voice detection)
  ↓
TranscriptAnalyzer (SentenceSplitter, CriticalWordDetector, sentence scoring)
  ↓
RuleBasedSummaryEngine (verbatim TL;DR, questions, dates/numbers, tasks, uncertain critical words)
  ↓
ReplySuggester (intent rules + reply templates in three tones) · NoteFormatter
  ↓
Compose screens: Start · Setup · Processing · Result · Settings · Error
  ↓
Close result → job folder removed (retire, then delete) → Start with confirmation
```

`engine/TldhEngine.kt` owns the pipeline, model downloads and the update download as `StateFlow`s, so configuration changes and leaving the app never interrupt them; `engine/TldhWorkService.kt` keeps the process alive with a progress notification while work runs. UI code lives in `ui/`: `TldhApp.kt` (observes the engine, navigation), `screens/` (one file per screen), `components/` (glass, controls, surfaces, waveform, icons) and `theme/` (tokens from [DESIGN.md](../DESIGN.md)). Pure text formatting for the screens is in `ui/UiText.kt` and unit-tested.

### Job lifecycle

- `PREPARING` → `READY` (working copy complete) → `TRANSCRIBING` → `DONE`, stored in `state.json` before the next step starts.
- The voice note is always decoded first. Without an installed model it stays `READY` and the setup screen (`NeedsModel`) waits for the download.
- From `READY` on, an error leads to `Interrupted` ("Erneut versuchen" / "Andere Erkennung wählen" / "Verwerfen") and keeps the job; `engine/RunFailures.kt` turns the error into a reason and decides whether a failure before `READY` is the file's fault (`Error`, job deleted) or temporary (`Interrupted`).
- "Andere Erkennung wählen" leads to `ChooseRecognition`: the job stays as it is until a recognition is picked and, if necessary, loaded. Then it runs with that one, and its attempts are counted from the beginning. Closing leads back to the question.
- Two counters in `state.json` prevent crash loops: `attempts` is stored before an automatic restart changes the screen or starts the service, `resultOpens` before a finished result is shown; the screen resets it once the result was visible. After two failures the user is asked.
- `TldhEngine.onVisible()` (activity `onStart`) deletes an expired job that is not running and starts the work service again if Android refused or ended it.
- Ending a job renames its folder on the main thread (it must be off the list before anything else happens) and deletes the files on `Dispatchers.IO`.
- `state.json` holds the id of the model a run was started with (`modelId`, missing in older files). A restart continues with that one; if it was deleted, the setup asks (`NeedsModel`) instead of failing.
- A `state.json` that is held by something else for a moment is read (and replaced) again for a quarter of a second. If it stays unreadable, the app asks ("Gerade nicht lesbar") and deletes nothing; only what has been lying there for a day is removed.
- Each whisper run uses its own file names, so a child process that outlived the app cannot write into the run that continues the job. TinyASR writes no files. `JobStore.removeRunFiles` removes what a dead run left before any recognizer starts.

### Recognizers and models

- `SpeechRecognizer` (transcription/SpeechRecognizer.kt) turns the working copy into words with times and probabilities. It keeps no state, gets everything in a `RecognitionRequest` and reports progress through a `RecognitionListener`; `CliProcess` runs the child process, its time limit and its end on cancel. The engine, the job state and the screens only know `RecognitionEngine` and `RecognitionModel`.
- To add a recognizer: an entry in `RecognitionEngine`, an implementation in `Recognizers.locate` and its models in `RecognitionModels`.
- `RecognitionModelStore` downloads a model's files one by one: size and SHA-256 are checked before and after unpacking, a file gets its final name only when it is complete, and the next try loads only what is missing.
- The network has a thread of its own (`RecognitionModelStore.received`), because neither connecting nor reading reacts to a cancelled coroutine. Cancelling leaves that thread behind at once; it holds no file.
- If a recognizer understands nothing or ends with an error, the checksums of its model files are compared again. Damaged files are deleted, and the app offers to load them again. A run that Android ended for lack of memory (code 137) is not a reason to check.
- Files of a model that is not complete count as used storage and can be deleted in the settings.
- Output that is cut off or unreadable is a failed run, never a shortened transcript. A word without a probability counts as unsure.
- `RecognitionResult.speech` is optional: where the recognizer's own voice detection hears speech. `SpeechGaps` uses it if it is there and works without it.
- The thread rule (cores with at least 70 % of the top clock, 2 to 6) is the same for all recognizers.

### Speech without words

A recognizer can leave out what it does not understand. TinyASR's voice detection (Silero VAD) is not the reason: pieces of up to 20 s go to the model whole, and for some of them the model writes nothing at all, depending on where the piece begins. No setting avoids that (segment length 8 to 30 s, pauses, overlap, VAD thresholds, beam width, loudness: each only moved the places). Two things help:

1. **Second try** (`native/tinyasr-cli`): every place between two words with at least 0.9 s of speech is recognized again on its own, greedily. Words are taken over only if there are at least four and they keep their distance to the neighbours. The text of the first run stays as it is.
2. **Detection** (`transcription/SpeechGaps.kt`), the same for every recognizer: between two words, before the first and after the last it looks for at least 1.5 s of speech. Speech is what the recognizer's voice detection hears. Where that hears little, or a recognizer has none (Whisper), it is sound at most 12 dB below the recognized words that is voiced (rules out wind and noise) and changes as quickly as syllables (rules out music). Sound more than 2 s apart is looked at one by one. Nothing is reported where a recognizer gives text without word times.

With the synthetic voice of `.github/smoke` (2:38 min, 386 words):

| | before | after |
|---|---|---|
| Missing words | 143 | 74 |
| Speech without text | 55 s in 6 places | 22 s in 4 places |
| Longest places | 21 s, 17 s, 8 s | 9 s, 7 s |

- All of these places are reported. Without the voice detection, as with Whisper, all but the one in the first three seconds.
- Made-up silence, wind, noise, music, a beat, a ringtone, breathing and coughing are not reported. Several seconds of laughter are: they sound too much like speech.
- The limit of 1.5 s lets pauses, breathing and dragged word ends pass. Single words that are missing stay unnoticed.
- Whisper spreads its word times over a segment, so something left out in the middle of a sentence can stay unnoticed.

`SpeechGaps.isMuch` decides when the result says it first: 10 s or a tenth of the recording. Gaps are stored with the result in `state.json` (`gaps`, missing in older files).

Glass: `Modifier.glassSource` records the scrolling content into a `GraphicsLayer`; `GlassPane` lays the opaque background color, draws that layer again with a `BlurEffect`, clipped to its shape, and adds a tint and a hairline. On Android < 12 the blurred layer is left out.

`whisper-cli` is built from `whisper.cpp` source by `scripts/build-whisper-android.sh` (Gradle task `buildWhisperCli`) and packaged as `lib/arm64-v8a/libwhisper_cli*.so`, so Android extracts it into the native library dir, the one app location it may execute from. `tinyasr-cli` (source in `native/tinyasr-cli`) is built the same way by `scripts/build-tinyasr-android.sh` (Gradle task `buildTinyasrCli`) as `libtinyasr_cli.so`, aligned for 16 KB memory pages; CI checks that with `scripts/check-tinyasr-in-apk.py`.

## Target architecture

```text
Share Intent
  ↓
JobStore + JobFileGuard
  ↓
AudioIngestor
  ↓
AudioDecoder / Normalizer
  ↓
TinyASR or whisper.cpp transcription (child process)
  ↓
Local Summarizer
  ↓
Structured Result UI
  ↓
Session Wipe
```

## Key constraints

- Content-URI first.
- No broad storage permissions.
- No runtime network for audio processing.
- No database in MVP.
- HONOR Magic V2 is the primary hardware target.
