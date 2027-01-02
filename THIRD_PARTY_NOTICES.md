# Third-party notices

The full license texts are in [licenses/](licenses) and inside the APK; the app shows them under Einstellungen → Über → Lizenzen.

## TinyASR (bundled in the APK)

- What: the TinyASR library with a small command line program from this repository (`native/tinyasr-cli`), cross-compiled for Android arm64-v8a and packaged as `lib/arm64-v8a/libtinyasr_cli.so`.
- Changed: `native/tinyasr-cli/word-confidence.patch` adds the probability of each word to its output (`src/ffi.rs`, `src/file.rs`, `src/lib.rs`, `src/session.rs`, `src/text.rs`, `src/tinypar.rs`).
- Source: https://github.com/dkaraush/tinyasr, commit `c2e03f26442ab2e4b9e14c3919a85eede2f86d84`, built by `scripts/build-tinyasr-android.sh`.
- License: Apache License 2.0 ([LICENSE at that commit](https://github.com/dkaraush/tinyasr/blob/c2e03f26442ab2e4b9e14c3919a85eede2f86d84/LICENSE); it names no copyright holder and there is no NOTICE file), full text in [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt).
- TinyASR has no dependencies. Besides it, the program contains only Rust's standard library, see below.

## Rust standard library (bundled in the APK, part of libtinyasr_cli.so)

- What: the precompiled standard library of Rust 1.101.0 for `aarch64-linux-android`, with the crates it is built from (addr2line, adler2, cfg-if, compiler_builtins, gimli, hashbrown, libc, memchr, miniz_oxide, object, rustc-demangle).
- Source: https://github.com/rust-lang/rust, tag `1.101.0`.
- License: MIT or Apache License 2.0, used under MIT; the crates are available under MIT as well. Parts of compiler_builtins come from LLVM (Apache License 2.0 with LLVM exception), the character tables from Unicode, Inc. (Unicode License V3). Sources: `COPYRIGHT-library.html` of the release and `library/compiler-builtins/LICENSE.txt`. Copyright notices and full texts in [licenses/rust-standard-library.txt](licenses/rust-standard-library.txt).

## TinyASR model French/German (downloaded at runtime, not bundled)

- What: `fr-de.tzf`, downloaded on demand from https://huggingface.co/TelegramMessenger/TinyASR at revision `0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239` and verified by SHA-256.
- License: Apache License 2.0 according to the model card of that revision ("tinyasr, including the quantized models in `models/` …"). It also names the main training data: [YODAS v3](https://huggingface.co/datasets/espnet/yodas3) (ESPnet, CC BY 3.0).

## Silero VAD (downloaded at runtime, not bundled)

- What: `silero_vad.onnx`, which finds the pauses in the recording for TinyASR, from the same revision of the TinyASR repository and verified by SHA-256.
- Source: https://github.com/snakers4/silero-vad, Copyright (c) 2020-present Silero Team.
- License: MIT, full text in [licenses/silero-vad-MIT.txt](licenses/silero-vad-MIT.txt).

## transcribe.cpp with ggml (bundled in the APK)

- What: the part of transcribe.cpp for Cohere Transcribe 2 and ggml for the CPU, with a small command line program from this repository (`native/cohere-cli`), cross-compiled for Android arm64-v8a and packaged as `lib/arm64-v8a/libcohere_cli.so`, `libcohere_cli_dotprod.so` and `libcohere_cli_i8mm.so`.
- Changed: `native/cohere-cli/transcribe.patch` adds the probability of each token, stops when the output repeats itself and removes the other model families (`src/arch/cohere_v2/model.cpp`, `src/transcribe-arch.cpp`, `src/transcribe.cpp`).
- Source: https://github.com/handy-computer/transcribe.cpp, commit `fcdf11ce393741db1bf7a84c9d3b6d74c6684866`, which contains ggml (from https://github.com/ggml-org/ggml, commit `2ca32666e16586ff4e8008b8c92f2e534b8e4f51` with patches), built by `scripts/build-cohere-android.sh`.
- License: MIT ([LICENSE](https://github.com/handy-computer/transcribe.cpp/blob/fcdf11ce393741db1bf7a84c9d3b6d74c6684866/LICENSE), [ggml/LICENSE](https://github.com/handy-computer/transcribe.cpp/blob/fcdf11ce393741db1bf7a84c9d3b6d74c6684866/ggml/LICENSE)). The copyright notices of both and of the parts they name in the source (Mozilla Foundation, YaRN, torchaudio, Unicode) and the full texts are in [licenses/transcribe.cpp.txt](licenses/transcribe.cpp.txt). SLEEF (Boost Software License 1.0) and LLVM's libc++ (Apache License 2.0 with LLVM exception) ask for no notice in compiled programs. miniz and Silero VAD, which transcribe.cpp also lists, are not contained.

## Cohere Transcribe 2 Nano (downloaded at runtime, not bundled)

- What: `cohere-transcribe-2.0-nano-Q4_K_M.gguf`, the model by Cohere and Cohere Labs, converted and quantized for transcribe.cpp by handy-computer, downloaded on demand from https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf at revision `e964315c3683c5c767418452ccce0819f455ac11` and verified by SHA-256.
- Original: https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano.
- License: Apache License 2.0 according to both model cards (`license: apache-2.0`, "This model is governed by an Apache 2.0 license") and to the file itself (`general.license`), full text in [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt).

## whisper.cpp (bundled in the APK)

- What: `whisper-cli` from whisper.cpp, cross-compiled for Android arm64-v8a and packaged as `lib/arm64-v8a/libwhisper_cli.so` and `lib/arm64-v8a/libwhisper_cli_dotprod.so`.
- Source: https://github.com/ggml-org/whisper.cpp, tag `v1.9.5` (commit `d1be6fde11ac6e0407606b4e42fe72d34add8037`), built by `scripts/build-whisper-android.sh`.
- License: MIT, full text in [licenses/whisper.cpp-MIT.txt](licenses/whisper.cpp-MIT.txt).

## Whisper models (downloaded at runtime, not bundled)

- What: `ggml-base-q5_1.bin` and `ggml-small-q5_1.bin`, OpenAI Whisper weights converted and quantized for whisper.cpp, downloaded on demand from https://huggingface.co/ggerganov/whisper.cpp at revision `5359861c739e955e79d9a303bcbc70fb988958b1` and verified by SHA-256.
- License: MIT (OpenAI Whisper model weights), see https://github.com/openai/whisper/blob/main/LICENSE, full text in [licenses/openai-whisper-MIT.txt](licenses/openai-whisper-MIT.txt).

## German test sentence (bundled in the APK)

- What: `app/src/main/assets/sentence-de.ulaw`, the sentence the app tries a newly loaded recognition on, also used by CI: "Er schrieb Geschichten, wunderbare Geschichten zu ihren Bildern.", spoken by Thorsten Müller. Recording `dd01c488-10f3-a683-00cf-4d215f4d9b19---05fe263b0350c8fcce942935fd952118` of the subset TV-2022.10-Neutral, converted to 16 kHz mu-law.
- Source: https://huggingface.co/datasets/Thorsten-Voice/TV-44kHz-Full at revision `2b61b98fa8f99abd1ce1587b4bf413d6ebc217d5` (https://doi.org/10.57967/hf/3290).
- License: [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/), according to the dataset card of that revision (`license: cc0-1.0`), full text in [licenses/CC0-1.0.txt](licenses/CC0-1.0.txt). CC0 asks for no attribution; it is named here so that its origin can be checked.

## Bricolage Grotesque (bundled in the APK and in docs/brand)

- What: static Medium and Bold instances (optical size 36) as `app/src/main/res/font/bricolage_grotesque_*.ttf`; 96 pt Bold and 48 pt Medium instances in `docs/brand/fonts/` for the README banner. Instanced from the variable font with fontTools.
- Source: https://github.com/google/fonts/tree/main/ofl/bricolagegrotesque (upstream https://github.com/ateliertriay/bricolage), Copyright 2022 The Bricolage Grotesque Project Authors.
- License: SIL Open Font License 1.1, full text in [licenses/BricolageGrotesque-OFL.txt](licenses/BricolageGrotesque-OFL.txt).

