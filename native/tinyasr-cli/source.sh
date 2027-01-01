# Sourced by scripts/build-tinyasr-android.sh and scripts/test-tinyasr.sh: what tinyasr-cli is built from.

TINYASR_REPO="https://github.com/dkaraush/tinyasr"
TINYASR_COMMIT="c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
CRATE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CRATE_FILES=(Cargo.toml Cargo.lock rust-toolchain.toml source.sh src/main.rs word-confidence.patch)
RUST_VERSION="$(sed -n 's/^channel *= *"\(.*\)"/\1/p' "$CRATE/rust-toolchain.toml" | tr -d '\r')"

# Puts the pinned TinyASR with its patch into $1/tinyasr and a copy of this folder next to it.
fetch_tinyasr() {
  local work="$1" src="$1/tinyasr"
  if ! command -v rustup >/dev/null; then
    echo "Rust not found. Install rustup from https://rustup.rs to build TinyASR." >&2
    exit 1
  fi
  mkdir -p "$work"
  rm -rf "$src" "$work/tinyasr-cli"
  git init -q "$src"
  git -C "$src" config core.autocrlf false
  git -C "$src" remote add origin "$TINYASR_REPO"
  # The repository also holds 1.3 GB of models. The patterns go through stdin: as arguments, Git Bash on
  # Windows turns "/models" into a Windows path, and everything is downloaded.
  git -C "$src" sparse-checkout set --no-cone --stdin <<'PATTERNS'
/Cargo.toml
/LICENSE
/src/
PATTERNS
  git -C "$src" fetch -q --depth 1 --filter=blob:none origin "$TINYASR_COMMIT"
  git -C "$src" checkout -q FETCH_HEAD
  if [ "$(git -C "$src" rev-parse HEAD)" != "$TINYASR_COMMIT" ] || [ -e "$src/models" ]; then
    echo "TinyASR checkout is not the pinned commit $TINYASR_COMMIT without its models. Refusing to build." >&2
    exit 1
  fi
  git -C "$src" apply "$CRATE/word-confidence.patch"
  cp -r "$CRATE" "$work/tinyasr-cli"
}
