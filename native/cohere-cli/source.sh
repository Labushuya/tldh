# Sourced by scripts/build-cohere-android.sh and scripts/test-cohere.sh: what cohere-cli is built from.

TRANSCRIBE_REPO="https://github.com/handy-computer/transcribe.cpp"
TRANSCRIBE_COMMIT="fcdf11ce393741db1bf7a84c9d3b6d74c6684866"
COHERE_CLI="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COHERE_CLI_FILES=(CMakeLists.txt source.sh transcribe.patch src/main.cpp src/pieces.h src/words.h)

# Puts the pinned transcribe.cpp with its patch into $1/transcribe.cpp. ggml is part of that repository.
fetch_transcribe() {
  local src="$1/transcribe.cpp"
  mkdir -p "$1"
  rm -rf "$src"
  git init -q "$src"
  git -C "$src" config core.autocrlf false
  git -C "$src" remote add origin "$TRANSCRIBE_REPO"
  # Only what is compiled. The patterns go through stdin: as arguments, Git Bash on Windows turns them into paths.
  git -C "$src" sparse-checkout set --no-cone --stdin <<'PATTERNS'
/LICENSE
/include/
/src/
/ggml/
!/ggml/src/ggml-*/
/ggml/src/ggml-cpu/
PATTERNS
  git -C "$src" fetch -q --depth 1 --filter=blob:none origin "$TRANSCRIBE_COMMIT"
  git -C "$src" checkout -q FETCH_HEAD
  if [ "$(git -C "$src" rev-parse HEAD)" != "$TRANSCRIBE_COMMIT" ]; then
    echo "transcribe.cpp checkout is not the pinned commit $TRANSCRIBE_COMMIT. Refusing to build." >&2
    exit 1
  fi
  git -C "$src" apply "$COHERE_CLI/transcribe.patch"
}
