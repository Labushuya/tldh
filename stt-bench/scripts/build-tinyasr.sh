#!/usr/bin/env bash
# Builds tinyasr-cli (TinyASR, Apache-2.0) from a pinned revision plus native/tinyasr-cli/word-confidence.patch.
#   build-tinyasr.sh host <output-file>      for this machine (checks, desk benchmark)
#   build-tinyasr.sh android <output-file>   arm64-v8a, needs the Android NDK
set -euo pipefail

TARGET="${1:?host or android}"
OUTPUT="${2:?output file}"
REPO=https://github.com/dkaraush/tinyasr
REVISION=c2e03f26442ab2e4b9e14c3919a85eede2f86d84
NDK_VERSION=27.2.12479018
API=28

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CRATE="$ROOT/native/tinyasr-cli"
SRC="$ROOT/build/tinyasr-src"
STAMP="$REVISION $(sha256sum "$CRATE/word-confidence.patch" | cut -d' ' -f1)"

if [ "$(cat "$SRC/.tldh-stamp" 2>/dev/null || true)" != "$STAMP" ]; then
  rm -rf "$SRC"
  mkdir -p "$SRC"
  git -C "$SRC" init -q
  git -C "$SRC" remote add origin "$REPO"
  # The repository carries 1.3 GB of models; only the library sources are needed.
  git -C "$SRC" sparse-checkout set --no-cone '/*' '!/models' '!/web'
  git -C "$SRC" fetch -q --depth 1 --filter=blob:none origin "$REVISION"
  git -C "$SRC" checkout -q FETCH_HEAD
  git -C "$SRC" apply "$CRATE/word-confidence.patch"
  echo "$STAMP" > "$SRC/.tldh-stamp"
fi

export CARGO_TARGET_DIR="$ROOT/build/tinyasr-target"
case "$TARGET" in
  host)
    cargo build --release --locked --manifest-path "$CRATE/Cargo.toml"
    BUILT="$CARGO_TARGET_DIR/release/tinyasr-cli"
    ;;
  android)
    SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    NDK="${ANDROID_NDK_HOME:-$SDK/ndk/$NDK_VERSION}"
    [ -d "$SDK/ndk/$NDK_VERSION" ] && NDK="$SDK/ndk/$NDK_VERSION"
    case "$(uname -s)" in Darwin) HOST=darwin-x86_64 ;; *) HOST=linux-x86_64 ;; esac
    CLANG="$NDK/toolchains/llvm/prebuilt/$HOST/bin/aarch64-linux-android$API-clang"
    [ -x "$CLANG" ] || { echo "NDK $NDK_VERSION not found ($CLANG)" >&2; exit 1; }
    rustup target add aarch64-linux-android
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CLANG"
    # 16 KB pages: required by newer Android devices.
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
    cargo build --release --locked --target aarch64-linux-android --manifest-path "$CRATE/Cargo.toml"
    BUILT="$CARGO_TARGET_DIR/aarch64-linux-android/release/tinyasr-cli"
    ;;
  *) echo "unknown target $TARGET" >&2; exit 1 ;;
esac
mkdir -p "$(dirname "$OUTPUT")"
cp "$BUILT" "$OUTPUT"
chmod 755 "$OUTPUT"
echo "built $OUTPUT ($(wc -c < "$OUTPUT") bytes)"
