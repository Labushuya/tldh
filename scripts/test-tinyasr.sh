#!/usr/bin/env bash
# Tests TinyASR on this computer: its own tests with the patch applied, those of native/tinyasr-cli, and a
# real run of the program with the model the app downloads.
#
# Usage: test-tinyasr.sh <work-dir> <model-dir>
set -euo pipefail

mkdir -p "$1" "$2"
WORK_DIR="$(cd "$1" && pwd)"
MODEL_DIR="$(cd "$2" && pwd)"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# RUST_VERSION and fetch_tinyasr
. "$ROOT_DIR/native/tinyasr-cli/source.sh"

fetch_tinyasr "$WORK_DIR"
rustup toolchain install "$RUST_VERSION" --no-self-update --profile minimal
# Passed as a variable: Git Bash on Windows would not translate the path inside the script below.
export CARGO_TARGET_DIR="$WORK_DIR/target"
for crate in tinyasr tinyasr-cli; do
  (cd "$WORK_DIR/$crate" && cargo "+$RUST_VERSION" test --offline)
done
(cd "$WORK_DIR/tinyasr-cli" && cargo "+$RUST_VERSION" build --release --locked --offline)

PROGRAM="$CARGO_TARGET_DIR/release/tinyasr-cli"
[ -f "$PROGRAM.exe" ] && PROGRAM="$PROGRAM.exe"
python3 "$ROOT_DIR/scripts/check-tinyasr-run.py" "$PROGRAM" "$MODEL_DIR" "$ROOT_DIR/app/src/main/assets/sentence-de.ulaw"
