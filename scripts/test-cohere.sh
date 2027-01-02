#!/usr/bin/env bash
# Tests Cohere Transcribe on this computer (Linux, Arm or x86): what native/cohere-cli does itself, and real runs of
# the program with the model the app downloads. On Arm every variant that phones get is built and run with the same
# compiler settings for the processor.
#
# Usage: test-cohere.sh <work-dir> <model-dir>
set -euo pipefail

mkdir -p "$1" "$2"
WORK_DIR="$(cd "$1" && pwd)"
MODEL_DIR="$(cd "$2" && pwd)"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# fetch_transcribe and COHERE_CLI
. "$ROOT_DIR/native/cohere-cli/source.sh"

fetch_transcribe "$WORK_DIR"
BUILD="$WORK_DIR/build"
build() {
  cmake -S "$COHERE_CLI" -B "$BUILD" -DTRANSCRIBE_DIR="$WORK_DIR/transcribe.cpp" -DCMAKE_BUILD_TYPE=Release "$@" > "$WORK_DIR/cmake.log" ||
    { cat "$WORK_DIR/cmake.log"; exit 1; }
  cmake --build "$BUILD" -j "$(nproc)" > "$WORK_DIR/build.log" 2>&1 || { tail -n 80 "$WORK_DIR/build.log"; exit 1; }
}
check() {
  python3 "$ROOT_DIR/scripts/check-cohere-run.py" "$BUILD/bin/cohere-cli" "$MODEL_DIR" "$ROOT_DIR/app/src/main/assets/sentence-de.ulaw" "$1"
}

if [ "$(uname -m)" = aarch64 ]; then
  # The variants of build-cohere-android.sh; only ggml's part for the processor is built anew for each.
  sed -n 's/^  "libcohere_cli.*\.so:\(.*\)"$/\1/p' "$ROOT_DIR/scripts/build-cohere-android.sh" | while IFS= read -r arch; do
    build -DGGML_CPU_ARM_ARCH="$arch"
    "$BUILD/bin/cohere-cli-tests"
    check "${arch:-armv8-a}"
  done
else
  build -DGGML_AVX=ON -DGGML_AVX2=ON -DGGML_FMA=ON -DGGML_F16C=ON -DGGML_BMI2=ON
  "$BUILD/bin/cohere-cli-tests"
  check "AVX2"
fi
