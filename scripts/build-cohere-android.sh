#!/usr/bin/env bash
# Builds native/cohere-cli (Cohere Transcribe 2 through transcribe.cpp) for Android arm64-v8a and stages it as
# lib*.so files, so that Android extracts them into the app's native library dir like whisper-cli.
#
# The app picks a variant from what /proc/cpuinfo lists for every core; the first one runs on every arm64 phone:
#   libcohere_cli.so          baseline armv8-a
#   libcohere_cli_dotprod.so  armv8.2-a + dotprod + fp16, phones since ~2019
#   libcohere_cli_i8mm.so     the same + i8mm, phones since ~2022
#
# Usage: build-cohere-android.sh <ndk-dir> <out-jnilibs-dir> <work-dir>
# NATIVE_JOBS limits the number of compilers running at once.
set -euo pipefail

NDK_DIR="$1"
OUT_DIR="$2"
WORK_DIR="$3"

ANDROID_PLATFORM="android-28"
# Android 15+ devices may use 16 KB memory pages.
PAGE_SIZE="16384"
VARIANTS=(
  "libcohere_cli.so:"
  "libcohere_cli_dotprod.so:armv8.2-a+dotprod+fp16"
  "libcohere_cli_i8mm.so:armv8.2-a+dotprod+fp16+i8mm"
)

# TRANSCRIBE_COMMIT, COHERE_CLI, COHERE_CLI_FILES and fetch_transcribe
. "$(dirname "${BASH_SOURCE[0]}")/../native/cohere-cli/source.sh"

STAMP_FILE="$WORK_DIR/stamp"
SOURCE_HASH="$(cd "$COHERE_CLI" && cat "${COHERE_CLI_FILES[@]}" | sha256sum | cut -d' ' -f1)"
NDK_REVISION="$(sed -n 's/^Pkg.Revision *= *//p' "$NDK_DIR/source.properties" 2>/dev/null | tr -d '\r' || true)"
STAMP="$TRANSCRIBE_COMMIT $SOURCE_HASH ${VARIANTS[*]} ndk-$NDK_REVISION $ANDROID_PLATFORM pages-$PAGE_SIZE stripped"

all_outputs_present() {
  for variant in "${VARIANTS[@]}"; do
    [ -f "$OUT_DIR/arm64-v8a/${variant%%:*}" ] || return 1
  done
}

if [ -f "$STAMP_FILE" ] && [ "$(cat "$STAMP_FILE")" = "$STAMP" ] && all_outputs_present; then
  echo "cohere-cli for Android is up to date (${TRANSCRIBE_COMMIT:0:7})."
  exit 0
fi

STRIP_TOOL="$(ls "$NDK_DIR"/toolchains/llvm/prebuilt/*/bin/llvm-strip* 2>/dev/null | head -n 1)" || true
if [ ! -f "$NDK_DIR/build/cmake/android.toolchain.cmake" ] || [ -z "$STRIP_TOOL" ]; then
  echo "Android NDK not found at '$NDK_DIR'. Install the NDK version set in app/build.gradle.kts." >&2
  exit 1
fi

fetch_transcribe "$WORK_DIR"
JOBS="${NATIVE_JOBS:-$(nproc 2>/dev/null || echo 4)}"
mkdir -p "$OUT_DIR/arm64-v8a"
build="$WORK_DIR/build"
rm -rf "$build"
for variant in "${VARIANTS[@]}"; do
  name="${variant%%:*}"
  # After the first one, only ggml's part for the processor is built anew.
  cmake -S "$COHERE_CLI" -B "$build" \
    -DTRANSCRIBE_DIR="$WORK_DIR/transcribe.cpp" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK_DIR/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM="$ANDROID_PLATFORM" \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=$PAGE_SIZE" \
    -DGGML_CPU_ARM_ARCH="${variant#*:}"
  cmake --build "$build" --target cohere-cli -j "$JOBS"
  install -m 0755 "$build/bin/cohere-cli" "$OUT_DIR/arm64-v8a/$name"
  "$STRIP_TOOL" --strip-all "$OUT_DIR/arm64-v8a/$name"
done

echo "$STAMP" > "$STAMP_FILE"
echo "Built cohere-cli (transcribe.cpp ${TRANSCRIBE_COMMIT:0:7}) for Android arm64-v8a: $(cd "$OUT_DIR/arm64-v8a" && wc -c libcohere_cli*.so | tr '\n' ';')"
