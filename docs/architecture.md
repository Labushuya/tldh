# Architecture

## Current v0.7.1 shape

```text
ACTION_SEND intent (share)        ACTION_OPEN_DOCUMENT ("Audiodatei öffnen")
  ↓                                 ↓
MainActivity (handles the intent once) → TldhEngine (process-wide; state machine
                                          Idle → Processing → Result | NeedsModel | Interrupted ⇄ ChooseRecognition | Error)
  ↓                                        ↘ TldhWorkService (foreground service + wake lock while work runs)
  ↓                                          Result also has a second pass: SecondPass Running → Stopped | Done
  ↓
JobStore (job folder in noBackupFilesDir/jobs, atomic state.json, restore on start; JobFileGuard is the only delete path for voice-note data)
  ↓
AudioIngestor (format detection, size and duration limits)
  ↓
PcmAudioPreparer (MediaCodec decode → 16 kHz mono PCM16) → WaveformSampler (loudness bars)
  ↓
SpeechRecognizer (a child process per run, see below)
  ├─ TinyAsrTranscriber ("Schnell": tinyasr-cli, one JSON line per piece of speech, second try for places it left out)
  ├─ CohereTranscriber ("Genau": cohere-cli, the same output per piece of up to 30 s; phones of the tier "Voll" only)
  └─ WhisperCliTranscriber (whisper-cli; WhisperJsonParser → WordAssembler)
  ↓
words with times and probabilities
  ↓
SpeechGaps (speech without words, from the audio, the word times and the recognizer's voice detection)
  ↓
CorrectedText (what the user corrected, laid over the recognized words)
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
- A finished result can be checked once more with "Genau", see "The second pass". The job stays `DONE` meanwhile.
- `TldhEngine.onVisible()` (activity `onStart`) deletes an expired job that is not running and starts the work service again if Android refused or ended it.
- While somebody corrects a place, `draft.json` in the job folder holds what is typed so far. It goes with the job folder, and as soon as the place is closed.
- Ending a job renames its folder on the main thread (it must be off the list before anything else happens) and deletes the files on `Dispatchers.IO`.
- `state.json` holds the id of the model a run was started with (`modelId`, missing in older files). A restart continues with that one; if it was deleted, the setup asks (`NeedsModel`) instead of failing.
- A `state.json` that is held by something else for a moment is read (and replaced) again for a quarter of a second. If it stays unreadable, the app asks ("Gerade nicht lesbar") and deletes nothing; only what has been lying there for a day is removed.
- Each whisper run uses its own file names, so a child process that outlived the app cannot write into the run that continues the job. TinyASR and Cohere Transcribe write no files. `JobStore.removeRunFiles` removes what a dead run left before any recognizer starts.

### Recognizers and models

- `SpeechRecognizer` (transcription/SpeechRecognizer.kt) turns the working copy into words with times and probabilities. It keeps no state, gets everything in a `RecognitionRequest` and reports progress through a `RecognitionListener`; `CliProcess` runs the child process, its time limit and its end on cancel. The engine, the job state and the screens only know `RecognitionEngine` and `RecognitionModel`.
- To add a recognizer: an entry in `RecognitionEngine`, an implementation in `Recognizers.locate` and its models in `RecognitionModels`.
- `RecognitionModelStore` downloads a model's files one by one: size and SHA-256 are checked before and after unpacking, a file gets its final name only when it is complete, and the next try loads only what is missing. A file that is not packed (Cohere Transcribe, Whisper) goes on in the middle with an HTTP range request; the checksum always covers the whole file. `TldhEngine.downloadModel` asks before it loads 100 MB or more over a metered connection (`ModelUiState.meteredQuestion`).
- The network has a thread of its own (`RecognitionModelStore.received`), because neither connecting nor reading reacts to a cancelled coroutine. Cancelling leaves that thread behind at once; it holds no file.
- If a recognizer understands nothing or ends with an error, the checksums of its model files are compared again. Damaged files are deleted, and the app offers to load them again. A run that Android ended for lack of memory (code 137) is not a reason to check, and a file that cannot be read at the moment is not taken for damaged.
- Files of a model that is not complete count as used storage and can be deleted in the settings.
- Output that is cut off or unreadable is a failed run, never a shortened transcript. A word without a probability counts as unsure.
- `RecognitionResult.speech` is optional: where the recognizer's own voice detection hears speech. `SpeechGaps` uses it if it is there and works without it.
- How many threads a recognizer gets is decided in one place for all of them, see "What the phone can take on".

### What the phone can take on

tl;dh goes by what is free at the moment, not by the data sheet. All limits are in `device/DeviceLimits.kt`, each with its reason; the rules in `device/RunCheck.kt` are pure functions, `device/Phone.kt` reads the values.

- **Tier** from the hardware alone: "Voll" from 6 GB on, 64-bit and not marked as a low-memory device, otherwise "Basis". A recognition can ask for "Voll" (`PhoneNeeds.fullTier`); "Genau" does. On other phones it is not offered, and the settings say why.
- **Before every run** (`TldhEngine.phoneReady`): is there enough memory for this recognition, and is the phone cool enough? Too little memory leads to `Interrupted` and counts as no attempt. With Whisper the user can start anyway, because it was there before this check; the answer is kept for that recognition (`ModelUiState.startsAnyway`), and "Schnell" is offered as the better way. In power saving mode "Genau" starts only if the user says so. A phone that is too hot lets the run wait and starts it by itself once it has cooled down; that is no attempt either. After 15 minutes the app asks instead (`DeviceLimits.HOT_WAIT_MAX_MS`), and a voice note that turns 24 hours old meanwhile is deleted. While it waits, the service holds no wake lock: a phone that sleeps cools faster. It then looks again when it wakes up.
- **Threads**: the fast cores, but at least two cores stay free, TinyASR gets no more than three and "Genau" no more than six. A warm phone gets half of them.
- **Priority**: on Linux each thread has its own nice value, and a new process takes over that of the thread that starts it. `CliProcess.startBehindTheApp` therefore starts recognizers from a thread of their own with nice 5. The value stays below 10, from which on older Android versions move a thread into the background group (often slow cores only). The child stays in the app's CPU group. `ChildPriorityTest` checks that on a device, and the technical details show both.
- **One at a time**: a mutex is held while a recognizer runs, until its process has ended. Recognizers that outlived an earlier app process are ended at the start.
- **Self-test** (`transcription/SelfTest.kt`) after loading a model: a sentence that comes with the app, three times in a row. The main words must be there, and the time gives "Dieses Handy braucht für 1 Minute Audio etwa …". Only after that does the new recognition replace the one in use. If it fails, a waiting voice note asks, also after a restart. Running out of memory, or being ended by Android for it (code 137), is no verdict. With a voice note waiting, the test ends after 8 seconds without a verdict, and a new voice note ends it at once. It never starts by itself: a test that took the app down is noted as failed on the next start and not repeated.

A running recognizer is not paused when the phone gets hot. It would have to be stopped with SIGSTOP, and a stopped process does not notice that the app is gone. Android normally ends it together with the app, but that is not certain on every phone, and it would keep its memory.

### Long recordings with "Genau"

Cohere Transcribe takes at most 35 s at once. transcribe.cpp cuts longer recordings itself, in the quietest tenth of a second of the last 5 s, and recognizes each piece on its own. What it does not handle is a decoder that repeats itself: it runs to its limit of 512 tokens, and the whole recording is reported as `OUTPUT_TRUNCATED`. The program of transcribe.cpp prints what it has in that case, its Python package throws everything away.

`cohere-cli` (`native/cohere-cli`) therefore cuts and recovers itself:

- A piece has at most 30 s and ends in the quietest quarter of a second of its last 12 s (`pieces.h`). Pieces do not overlap, so no word comes twice, and times count from the start of the recording.
- Only the piece at hand is in memory. A recording of 15 minutes needs as much as one of 30 s.
- If the decoder repeats itself, or the words of a piece cannot be timed, the piece is cut in two in a pause and tried again, down to 3 s. What loops even then is left out, and the search for speech without words finds the place.
- A piece of complete silence does not go to the model: it makes up a sentence there. Hiss, noise and tones bring no text.
- Signs such as € have no time of their own in the model. They get the time between their neighbours (`words.h`), and no word of the text is lost.

Measured on a computer with 49 free German recordings (86 minutes, compressed like voice notes): 13.3 % wrong words, against 13.6 % with the cuts of transcribe.cpp. On the 19 of them that were also given to the other recognitions: 12.4 %, TinyASR 16.0 %, Whisper small 21.1 %. The reference texts are not free of errors either, so only the differences count.

### The second pass

With "Schnell" and "Genau" both ready, a voice note runs twice: TinyASR gives the text to read, then Cohere Transcribe runs on the same working copy. `ModelUiState` decides who takes part: `canCheck` (both loaded, neither failed its test), `checksAfterwards` (also switched on, and Whisper is not in use), `first` and `inUse`. Picking "Genau" itself in the settings turns the switch off: whoever does that wants to read only that.

- **State.** `TldhUiState` stays `Result` the whole time, so the processing screen and its animation never come back. How far the check is has a flow of its own, `TldhEngine.secondPass`. The engine keeps both finished results (`Versions`) and puts one of them into `flow`.
- **Nobody's text changes while they read.** When the check ends, `uiVisible` decides: on the screen, the accurate text is only offered (`SecondPass.Done`, `showVersion`); in the background it takes the place of the quick one. The line that says so is part of the top bar and keeps its height. `ReadingPlace` (ui/screens/CheckViews.kt) brings the same moment of the recording back to the same height when the text is switched.
- **One at a time.** The second pass takes the same mutex as every other run and looks at memory, heat and power saving mode again right before it starts. It does not wait for a hot phone: the quick text is there already. Every reason for not running ends in `SecondPass.Stopped`, and "Genauer prüfen" starts it. Power saving mode and heat are then set aside, because the user has read the reason; memory is not.
- **Crash safety.** `state.json` keeps the quick result as before and adds `check`: its status, its attempts (counted before each run) and, when it is done, the second result. A restart shows the quick text at once and goes on with an open check. After two attempts it stops. The check starts only after the result has been on the screen for a moment, so a crash by showing a result and one in the check are not mixed up. A `check` that cannot be read is dropped and costs nothing but the check.
- **"Abbrechen"**, in the line or in the notification, ends the second pass and keeps the result. Closing, a new voice note and the 24 hours end everything, as before.

**What counts as a difference** (`analysis/SpokenForm.kt`, `analysis/TextComparison.kt`). Both texts are first turned into what was spoken: no punctuation, no capitals, ß as ss, number words as digits, one form for times, dates and amounts, no "ähm". A short list of words that are only spoken in another way ("hab" and "habe", "grad" and "gerade") counts as the same, too; negations, numbers, times and everything ambiguous are not on it. Then the words are aligned with an edit distance in which words written together or apart cost nothing, and only words said within three seconds of each other can stand for each other. That keeps the matrix a narrow band: 2,000 words take some milliseconds, and it runs on `Dispatchers.Default`. Neighbouring differences become one `Difference`, which keeps the word range on both sides. What the user does about one is in "Corrections".

**Marks** in the accurate text: clear (wavy, tinted) if "Genau" was less than 70 % sure and "Schnell" understood something else; quiet (dots only) if one of the two holds. Differences about numbers, times, dates, amounts and negations are always clear and are listed first under "Stellen prüfen", before speech that was not understood.

### Speech without words

A recognizer can leave out what it does not understand. TinyASR's voice detection (Silero VAD) is not the reason: pieces of up to 20 s go to the model whole, and for some of them the model writes nothing at all, depending on where the piece begins. No setting avoids that (segment length 8 to 30 s, pauses, overlap, VAD thresholds, beam width, loudness: each only moved the places). Two things help:

1. **Second try** (`native/tinyasr-cli`): every place between two words with at least 0.9 s of speech is recognized again on its own, greedily. Words are taken over only if there are at least four and they keep their distance to the words next to them; at the start and the end of the recording there is none. The text of the first run stays as it is.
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

**In two degrees.** `SpeechGaps.findPossible` applies the same rule with 0.9 s instead of 1.5 s. Places that it finds besides the clear ones are only hinted at with a small mark in the transcript: they are more often a breath or a dragged word. They do not end a sentence, are not listed or copied, and do not count for the hint above the summary. In `state.json` they are `possibleGaps`.

`SpeechGaps.isMuch` decides when the result says it first: 10 s or a tenth of the recording. Gaps are stored with the result in `state.json` (`gaps`, missing in older files).

### Corrections

**A layer, never a change.** The recognized words of both texts stay in `state.json` as they are. What the user says is a list of `Correction`s next to them: the words it stands for, what is said there instead (nothing at all, if it was removed), the time, and whether it only confirms ("Stimmt so"). `CorrectedText` (analysis/CorrectedText.kt) puts recognized words and corrections together in one pass over the words. Its `words` are what the screen shows, what is copied, and what the summary, dates, replies and the note are built from. New words share the time of those they replace, so listening goes on working there. Corrected and confirmed words count as sure, and places without text that were filled in or confirmed are gone from the gaps. So they also disappear from the marks and from "Stellen prüfen", without a rule of their own.

A text is divided into `TextUnit`s: a word, a place without words, or everything that was corrected in one go. A place somebody has opened (`TextPlace`) is a row of units; it grows and shrinks by one of them.

**One correction for both texts.** A correction belongs to the recording, not to the text it was made in. The user has heard what is said there, and that does not depend on which recognition is on the screen. Otherwise a name that was put right would be wrong again after switching, and there would be two states to keep apart. So:

- A correction made in one text shows up in the other one as well. Changing it or "Zurücksetzen" works on both.
- It is stored once, with its words in the text it was made in. Where it is in the other text is found out each time from the alignment (`TextLinks`), so nothing has to be copied when the check ends, and nothing can be lost at that moment.
- What the user said wins over any recognition, also if the other one understood a third thing.

It is taken over without asking only if there is one way to read the alignment:

| In the other text | What happens |
|---|---|
| The same words, or the words the user has typed | taken over |
| Other words, and the words around them match one to one | taken over, the user's words replace them |
| Nothing, and the words before and after it match | taken over, put in there |
| A time or an amount, of which only a part was picked ("5" of "5 Uhr"), with the rest the same | taken over |
| More or fewer words, and it is not clear which belong to it | asked |
| The same word again right next to it ("ja ja" and "ja ja ja") | asked |
| The place had no text here, but the other recognition understood something else there than the user has typed | asked |
| A word was removed, and another one stands there | asked |
| "Stimmt so", and the other recognition understood something else | asked: the user has not seen those words |
| "Hier fehlt nichts", and the other recognition understood something | nothing; the words are marked there as a difference anyway |
| Another correction is there already | asked, unless it says the same |

Asked means: the text stays as it is, and "Deine Korrektur: „…“, übernehmen?" comes first under "Stellen prüfen", with what stands there now. The line at the top says "1 Korrektur offen", and copied text names it. "Übernehmen" fixes the place (`Correction.accurate` or `.quick`), "Nicht übernehmen" keeps it in the text it was made in (`declined`). Both can be taken back.

**Storing.** `TldhEngine.setCorrections` writes `state.json` at once, one state after the other like everything else, and builds the result again on `Dispatchers.Default`; the text on the screen stays until that is done. If it cannot be stored, the pane says so. The comparison of both texts does not change and is kept. A correction that cannot be read is skipped. One whose words are gone, because the check could not be read, is kept with its time, and the user is asked where it belongs. What is being typed is in a small file of its own (`draft.json`), because it changes with every letter; there is one draft per text.

**The check ends while somebody corrects.** `finishCheck` adds the second text to the voice note as it is by then, and builds both again if something was corrected meanwhile. If the user has left in the middle of typing, the quick text stays on the screen although the accurate one is ready.

**The screen stays calm.**

- Picking a place lays out nothing: the highlight is only drawn (`MarkedText.selected`). What is typed is read in the field alone, not in the transcript.
- `ReadingPlace` makes the page move along, in the same frame, when something above the place gets shorter or taller after a correction.
- The pane rests on the keyboard (`adjustResize` and the insets of the keyboard). The page scrolls only as far as the pane would cover the place, and the field shows the words around the place itself.
- With a screen reader the transcript is divided into sentences. Each is one element that can be opened, and in the pane the selection can be made smaller.

**For another source of suggestions** (not built): `OpenPlace.other` is what the pane offers to take over, and `TldhEngine.otherAt` is the only place it comes from. `CorrectedText.correct` takes any words for any place, and `CorrectionQuestion` is a suggestion the user has to answer.

Glass: `Modifier.glassSource` records the scrolling content into a `GraphicsLayer`; `GlassPane` lays the opaque background color, draws that layer again with a `BlurEffect`, clipped to its shape, and adds a tint and a hairline. On Android < 12 the blurred layer is left out.

`whisper-cli` is built from `whisper.cpp` source by `scripts/build-whisper-android.sh` (Gradle task `buildWhisperCli`) and packaged as `lib/arm64-v8a/libwhisper_cli*.so`, so Android extracts it into the native library dir, the one app location it may execute from. `tinyasr-cli` (source in `native/tinyasr-cli`) is built the same way by `scripts/build-tinyasr-android.sh` (Gradle task `buildTinyasrCli`) as `libtinyasr_cli.so`, aligned for 16 KB memory pages. `cohere-cli` (`native/cohere-cli`, Gradle task `buildCohereCli`, `scripts/build-cohere-android.sh`) is transcribe.cpp at a pinned commit, reduced to the one model family and ggml's CPU part: 2 MB per variant; the library's own program with everything in it has 56 MB. There are two variants as with whisper-cli, for any arm64 phone and with dotprod and fp16; `CohereTranscriber.locate` takes the second one only if /proc/cpuinfo lists these features for every core. CI checks both with `scripts/check-recognizers-in-apk.py`.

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
TinyASR, Cohere Transcribe or whisper.cpp transcription (child process)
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
