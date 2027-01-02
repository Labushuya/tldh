<p align="center">
  <img src="docs/brand/banner.png" alt="tl;dh – Long story, short. Voice notes, read instead of heard." width="100%">
</p>

<p align="center">
  <a href="https://github.com/Labushuya/tldh/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Labushuya/tldh/ci.yml?branch=main&label=CI&color=A50B5E" alt="CI"></a>
  <a href="https://github.com/Labushuya/tldh/releases/latest"><img src="https://img.shields.io/github/v/release/Labushuya/tldh?label=Release&color=A50B5E" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-10%2B%20·%20arm64-160815" alt="Android 10+, arm64">
  <img src="https://img.shields.io/badge/Privacy-100%25%20offline-34D399" alt="Privacy: offline">
  <img src="https://img.shields.io/badge/License-MIT-FDF7FB" alt="MIT">
</p>

# tl;dh

**too long; didn't hear.** Share a WhatsApp voice note to tl;dh and read what it says in seconds: a verbatim summary, the questions and dates in it, ready-made replies. Everything runs on your phone. Nothing is uploaded.

> **Status:** `v0.7.6` · redesigned app that keeps working in the background. Rotate the phone, switch apps or turn the display off: the voice note keeps processing and tl;dh tells you when it's done.

## How it works

1. In WhatsApp, long-press a voice note → **Share** → **tl;dh**, or tap **Audiodatei öffnen** in the app.
2. tl;dh transcribes it on the device with [TinyASR](https://github.com/dkaraush/tinyasr), usually within seconds. On phones with 6 GB or more you can add [Cohere Transcribe](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano) through [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp): it then checks the quick text by itself while you read, and shows where the two understood something different. [whisper.cpp](https://github.com/ggml-org/whisper.cpp) is the way out if TinyASR does not work on a phone. You can watch the waveform fill and the first sentences appear, or put the phone away: processing continues in the background and a notification tells you when it's ready.
3. You get the result:
   - **Kurz gesagt** – the most informative sentences, word for word from the transcript.
   - **Stellen prüfen** – uncertain words that can change the meaning (times, numbers, durations and negations first, then conditions and must/can), each with a play button for that exact moment.
   - **Kernpunkte** – questions to you, dates and amounts (uncertain ones are marked), requests.
   - **Antworten** – three replies in your tone (kurz, freundlich, förmlich), one tap to copy. Or copy the whole thing as a note.
   - **Nicht verstanden** – if somebody speaks but no words were recognized, the result says so, with a button to hear exactly that part: in the transcript, under "Stellen prüfen" and, if a lot is missing, above the summary. Where only a word or two may be missing, a small "…?" in the transcript says so.
   - **Transkript** – uncertain words are tinted *and* underlined (dotted = unsure, wavy = very unsure). Tap any word to hear it and put it right: take what the other recognition understood, type it yourself, or confirm it. Summary, dates, replies and copied text follow. What was recognized is never lost, so every correction can be taken back.
4. Close the result and the session is gone: audio, transcript and summary are deleted. If the app is killed in the middle, the voice note is still there on the next start: a finished result comes back, an interrupted transcription runs again (after two interruptions you choose). If something goes wrong, e.g. the storage is full, tl;dh says why and you can try again without sharing it a second time.

Nothing is generated or invented: summaries and replies are built by rules from what was actually said, and from what you corrected.

## Privacy

- Speech recognition and summary run **only on the phone**. No cloud, no account, no analytics, no ads.
- Internet is used for exactly two things, both only when you tap: downloading a recognition model once (34 MB for "Schnell", 335 MB for "Genau", pinned revision, SHA-256 verified) and checking for app updates.
- Audio and transcript live in a private job folder of the app until you close, discard or replace the voice note. Anything older than 24 hours is deleted the next time you open tl;dh. The original audio is never changed or deleted.
- Copied text is marked as sensitive, so Android 13+ hides it from the clipboard preview.
- On Android 13+ no picture of tl;dh is saved for the recents overview. Opened straight from a result, the overview still shows the open app live. Screenshots stay possible.
- Notifications (progress, "Zusammenfassung fertig") never contain anything from the voice note.

Details: [docs/privacy.md](docs/privacy.md).

## Install

Download `tldh-<version>.apk` from the [latest release](https://github.com/Labushuya/tldh/releases/latest) and open it. Later updates come from inside the app (**Einstellungen → Updates → Prüfen**); every APK is checked against its SHA-256 before Android's installer opens. No background polling, no silent installs.

Requirements: Android 10 or newer on a 64-bit ARM phone (arm64-v8a). "Schnell" runs on every such phone and needs about 150 MB of memory while it works. "Genau" needs about 650 MB and the Whisper models about 285 and 490 MB, and tl;dh wants at least 1.5 GB to stay free besides them, which is tight on phones with 4 GB. "Genau" is therefore only offered from 6 GB on. On first use the app downloads the model of "Schnell". On phones that can do it, the start screen then offers "Genau". Whisper is offered only to those who already use it, or if "Schnell" fails:

| Mode | Download | For |
|---|---:|---|
| **Schnell** · TinyASR French/German | 34 MB | every arm64 phone: a 5-minute note takes about 6 to 12 seconds on the phones we measured |
| **Genau** · Cohere Transcribe 2 Nano (Q4_K_M) | 335 MB | phones with 6 GB or more: the fewest mishearings of all; a 5-minute note took 33 to 87 seconds on three phones |
| Ausgewogen · Whisper base (q5_1) | 60 MB | every arm64 phone |
| Gründlich · Whisper small (q5_1) | 190 MB | phones with dotprod/fp16 CPU and ≥ 6 GB RAM; clearly fewer mishearings than Ausgewogen, but the slowest. Called "Genau" in earlier versions |

With both "Schnell" and "Genau" on the phone, every voice note is read by "Schnell" first and then checked by "Genau" (**Einstellungen → Automatisch genau prüfen**).

tl;dh goes by what your phone has left at the moment, so Android and your other apps stay fluent:

- After loading a model it tries it on a short German sentence and tells you how long this phone needs for one minute of audio (**Einstellungen → Dein Handy**).
- Before every voice note it looks at the free memory. If a model would take too much, it says so and the voice note waits. With Whisper you can start anyway.
- Two processor cores always stay free, and the recognition steps behind the app in front. On a warm phone it uses fewer cores; on a hot one it waits and starts by itself once the phone has cooled down.

After an update from a version with Whisper only, everything stays as it was: tl;dh keeps using your model, offers "Schnell" on the start screen and loads it only when you tap. Models you no longer use can be deleted in the settings.

Supported audio: WhatsApp and Telegram voice notes (Ogg/Opus) and files picked from storage (M4A/AAC, MP3, WAV, FLAC, AMR, WebM), up to 50 MB and 15 minutes.

## Design

The app follows one dark, calm visual system: depth from surface steps instead of glow, the magenta accent only for the main action and state, Bricolage Grotesque for headlines, frosted glass only on chrome that floats over content. The full spec lives in [DESIGN.md](DESIGN.md); logo and banner sources are in [docs/brand](docs/brand/README.md).

## Build

```bash
bash scripts/gradle.sh lintDebug testDebugUnitTest assembleDebug
```

`scripts/gradle.sh` uses an installed Gradle or bootstraps one. The build cross-compiles three recognizers for arm64-v8a with NDK `27.2.12479018`:

- `tinyasr-cli` ([native/tinyasr-cli](native/tinyasr-cli), TinyASR at a pinned commit plus a small patch for word confidence), see [scripts/build-tinyasr-android.sh](scripts/build-tinyasr-android.sh). Needs [rustup](https://rustup.rs); the script installs the pinned Rust version with the Android target if it is missing.
- `cohere-cli` ([native/cohere-cli](native/cohere-cli), transcribe.cpp at a pinned commit, reduced to one model family) in two CPU variants, see [scripts/build-cohere-android.sh](scripts/build-cohere-android.sh).
- `whisper-cli` (whisper.cpp `v1.9.5`, pinned commit) in two CPU variants, see [scripts/build-whisper-android.sh](scripts/build-whisper-android.sh).

Signed releases are built by CI on every version bump merged to `main` and need `ANDROID_KEYSTORE_FILE`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`.

Baseline: Kotlin 2.4 · AGP 9.2.1 · Compose BOM 2026.04.01 · compileSdk/targetSdk 36 · minSdk 29 · package `dev.bitsbots.tldh`.

More: [architecture](docs/architecture.md) · [release process](docs/release.md) · [updater rules](docs/updater.md) · [testing](docs/testing.md) · [changelog](CHANGELOG.md).

## Roadmap

| Version | Goal |
|---:|---|
| `0.4.0` | whisper.cpp transcription, word confidence, snippet playback |
| `0.5.0` | Meaning checks, rule-based TL;DR and key points |
| `0.6.0` | Reply suggestions in three tones, note mode |
| `0.7.0` | Redesign: new screens, glass details, file picker, live text, new icon |
| **`0.7.1`** | **Background processing that survives rotation and display off** |
| `0.8.x` | Optional on-device AI pack for capable phones, after an LLM benchmark in the STT bench (never required) |
| later | Tags and categories |
| `0.9.0` | Testing, benchmarking, release candidate |
| `1.0.0` | Public stable release |

The separate [STT bench](stt-bench/README.md) app compares speech-to-text engines on real voice notes.

## License

MIT, see [LICENSE](LICENSE). Third-party components (TinyASR, Silero VAD, transcribe.cpp, Cohere Transcribe, whisper.cpp, Whisper models, Bricolage Grotesque, a test sentence by Thorsten Müller) are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
