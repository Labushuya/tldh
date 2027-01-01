#!/usr/bin/env bash
# Builds native/tinyasr-cli (TinyASR as a command line tool) for Android arm64-v8a and stages it as
# libtinyasr_cli.so, so that Android extracts it into the app's native library dir like whisper-cli.
#
# One build for all phones: TinyASR picks its CPU kernels (NEON, dotprod, i8mm) while running. It has no
# dependencies besides Rust's standard library; --locked and --offline make the build fail if that changes.
# Needs rustup; native/tinyasr-cli/source.sh pins TinyASR, rust-toolchain.toml next to it the Rust version.
#
# Usage: build-tinyasr-android.sh <ndk-dir> <out-jnilibs-dir> <work-dir>
set -euo pipefail

NDK_DIR="$1"
OUT_DIR="$2"
WORK_DIR="$3"

TARGET="aarch64-linux-android"
ANDROID_API="28"
# Android 15+ devices may use 16 KB memory pages.
PAGE_SIZE="16384"

# TINYASR_COMMIT, CRATE, CRATE_FILES, RUST_VERSION and fetch_tinyasr
. "$(dirname "${BASH_SOURCE[0]}")/../native/tinyasr-cli/source.sh"
OUTPUT="$OUT_DIR/arm64-v8a/libtinyasr_cli.so"

STAMP_FILE="$WORK_DIR/stamp"
CRATE_HASH="$(cd "$CRATE" && cat "${CRATE_FILES[@]}" | sha256sum | cut -d' ' -f1)"
NDK_REVISION="$(sed -n 's/^Pkg.Revision *= *//p' "$NDK_DIR/source.properties" 2>/dev/null | tr -d '\r' || true)"
STAMP="$TINYASR_COMMIT $CRATE_HASH ndk-$NDK_REVISION android-$ANDROID_API pages-$PAGE_SIZE"

if [ -f "$STAMP_FILE" ] && [ "$(cat "$STAMP_FILE")" = "$STAMP" ] && [ -f "$OUTPUT" ]; then
  echo "tinyasr-cli for Android is up to date (${TINYASR_COMMIT:0:7})."
  exit 0
fi

LINKER="$(ls "$NDK_DIR"/toolchains/llvm/prebuilt/*/bin/clang 2>/dev/null | head -n 1)" || true
if [ -z "$LINKER" ]; then
  echo "Android NDK not found at '$NDK_DIR'. Install the NDK version set in app/build.gradle.kts." >&2
  exit 1
fi

fetch_tinyasr "$WORK_DIR"
cd "$WORK_DIR/tinyasr-cli"
rustup toolchain install "$RUST_VERSION" --no-self-update --profile minimal --target "$TARGET"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$LINKER"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=--target=$TARGET$ANDROID_API -C link-arg=-Wl,-z,max-page-size=$PAGE_SIZE"
# These would replace the flags above.
unset RUSTFLAGS CARGO_ENCODED_RUSTFLAGS
cargo "+$RUST_VERSION" build --release --locked --offline --target "$TARGET" --target-dir "$WORK_DIR/target"

mkdir -p "$(dirname "$OUTPUT")"
install -m 0755 "$WORK_DIR/target/$TARGET/release/tinyasr-cli" "$OUTPUT"
echo "$STAMP" > "$STAMP_FILE"
echo "Built tinyasr-cli ${TINYASR_COMMIT:0:7} for Android arm64-v8a: $(wc -c < "$OUTPUT") bytes"
