#!/usr/bin/env bash
# Builds native/tinyasr-cli (TinyASR as a command line tool) for Android arm64-v8a and stages it as
# libtinyasr_cli.so, so that Android extracts it into the app's native library dir like whisper-cli.
#
# One build for all phones: TinyASR picks its CPU kernels (NEON, dotprod, i8mm) while running. It has no
# dependencies besides Rust's standard library; --locked and --offline make the build fail if that changes.
# Needs rustup; the Rust version is pinned in native/tinyasr-cli/rust-toolchain.toml.
#
# Usage: build-tinyasr-android.sh <ndk-dir> <out-jnilibs-dir> <work-dir>
set -euo pipefail

NDK_DIR="$1"
OUT_DIR="$2"
WORK_DIR="$3"

TINYASR_REPO="https://github.com/dkaraush/tinyasr"
TINYASR_COMMIT="c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
TARGET="aarch64-linux-android"
ANDROID_API="28"
# Android 15+ devices may use 16 KB memory pages.
PAGE_SIZE="16384"

CRATE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../native/tinyasr-cli" && pwd)"
CRATE_FILES=(Cargo.toml Cargo.lock rust-toolchain.toml src/main.rs word-confidence.patch)
OUTPUT="$OUT_DIR/arm64-v8a/libtinyasr_cli.so"

STAMP_FILE="$WORK_DIR/stamp"
CRATE_HASH="$(cd "$CRATE" && cat "${CRATE_FILES[@]}" | sha256sum | cut -d' ' -f1)"
NDK_REVISION="$(sed -n 's/^Pkg.Revision *= *//p' "$NDK_DIR/source.properties" 2>/dev/null | tr -d '\r' || true)"
STAMP="$TINYASR_COMMIT $CRATE_HASH ndk-$NDK_REVISION android-$ANDROID_API pages-$PAGE_SIZE"

if [ -f "$STAMP_FILE" ] && [ "$(cat "$STAMP_FILE")" = "$STAMP" ] && [ -x "$OUTPUT" ]; then
  echo "tinyasr-cli for Android is up to date (${TINYASR_COMMIT:0:7})."
  exit 0
fi

LINKER="$(ls "$NDK_DIR"/toolchains/llvm/prebuilt/*/bin/clang 2>/dev/null | head -n 1)" || true
if [ -z "$LINKER" ]; then
  echo "Android NDK not found at '$NDK_DIR'. Install the NDK version set in app/build.gradle.kts." >&2
  exit 1
fi
if ! command -v rustup >/dev/null; then
  echo "Rust not found. Install rustup from https://rustup.rs to build TinyASR." >&2
  exit 1
fi

mkdir -p "$WORK_DIR"
SRC="$WORK_DIR/tinyasr"
rm -rf "$SRC" "$WORK_DIR/tinyasr-cli"
git init -q "$SRC"
git -C "$SRC" config core.autocrlf false
git -C "$SRC" remote add origin "$TINYASR_REPO"
# The repository also holds 1.3 GB of models. The patterns go through stdin: as arguments, Git Bash on
# Windows turns "/models" into a Windows path, and everything is downloaded.
git -C "$SRC" sparse-checkout set --no-cone --stdin <<'PATTERNS'
/Cargo.toml
/LICENSE
/src/
PATTERNS
git -C "$SRC" fetch -q --depth 1 --filter=blob:none origin "$TINYASR_COMMIT"
git -C "$SRC" checkout -q FETCH_HEAD
if [ "$(git -C "$SRC" rev-parse HEAD)" != "$TINYASR_COMMIT" ] || [ -e "$SRC/models" ]; then
  echo "TinyASR checkout is not the pinned commit $TINYASR_COMMIT without its models. Refusing to build." >&2
  exit 1
fi
git -C "$SRC" apply "$CRATE/word-confidence.patch"
cp -r "$CRATE" "$WORK_DIR/tinyasr-cli"

cd "$WORK_DIR/tinyasr-cli"
RUST_VERSION="$(sed -n 's/^channel *= *"\(.*\)"/\1/p' rust-toolchain.toml | tr -d '\r')"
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
