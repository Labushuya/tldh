# Architecture

## Current v0.7.1 shape

```text
ACTION_SEND intent (share)        ACTION_OPEN_DOCUMENT ("Audiodatei öffnen")
  ↓                                 ↓
MainActivity (handles the intent once) → TldhEngine (process-wide; state machine
                                          Idle → Processing → Result | NeedsModel | Interrupted | Error)
  ↓                                        ↘ TldhWorkService (foreground service + wake lock while work runs)
  ↓
JobStore (job folder in noBackupFilesDir/jobs, atomic state.json, restore on start; JobFileGuard is the only delete path for voice-note data)
  ↓
AudioIngestor (format detection, size and duration limits)
  ↓
PcmAudioPreparer (MediaCodec decode → 16 kHz mono PCM16) → WaveformSampler (loudness bars)
  ↓
WhisperCliTranscriber (whisper-cli child process; progress from stderr, live segments from stdout,
                       --output-json-full for words)
  ↓
WhisperJsonParser → WordAssembler (words + token probabilities + timestamps)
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
- From `READY` on, an error leads to `Interrupted` ("Erneut versuchen" / "Verwerfen") and keeps the job; `engine/RunFailures.kt` turns the error into a reason and decides whether a failure before `READY` is the file's fault (`Error`, job deleted) or temporary (`Interrupted`).
- Two counters in `state.json` prevent crash loops: `attempts` is stored before an automatic restart changes the screen or starts the service, `resultOpens` before a finished result is shown; the screen resets it once the result was visible. After two failures the user is asked.
- `TldhEngine.onVisible()` (activity `onStart`) deletes an expired job that is not running and starts the work service again if Android refused or ended it.
- Ending a job renames its folder on the main thread (it must be off the list before anything else happens) and deletes the files on `Dispatchers.IO`.
- Each whisper run uses its own file names, so a child process that outlived the app cannot write into the run that continues the job.

Glass: `Modifier.glassSource` records the scrolling content into a `GraphicsLayer`; `GlassPane` lays the opaque background color, draws that layer again with a `BlurEffect`, clipped to its shape, and adds a tint and a hairline. On Android < 12 the blurred layer is left out.

`whisper-cli` is built from `whisper.cpp` source by `scripts/build-whisper-android.sh` (Gradle task `buildWhisperCli`) and packaged as `lib/arm64-v8a/libwhisper_cli*.so`, so Android extracts it into the native library dir, the one app location it may execute from.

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
whisper.cpp transcription (child process)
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
