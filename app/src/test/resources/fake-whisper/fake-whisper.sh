#!/bin/sh
# Stands in for whisper-cli, tinyasr-cli and cohere-cli in engine tests (Linux, macOS). FakeWhisper.cs does the same on Windows.
dir=$(dirname "$0")
mode=$(cat "$dir/mode.txt")
case "$0" in *cohere*) [ -e "$dir/cohere-mode.txt" ] && mode=$(cat "$dir/cohere-mode.txt") ;; esac
while [ $# -gt 1 ]; do
  [ "$1" = "-of" ] && out="$2"
  [ "$1" = "--pcm" ] && pcm="$2"
  shift
done
wait_for_release() {
  n=0
  while [ ! -e "$dir/release" ] && [ $n -lt 300 ]; do sleep 0.1; n=$((n + 1)); done
}
if [ -n "$pcm" ]; then
  # tinyasr-cli and cohere-cli: print the lines the test has prepared; "hold" waits after each one.
  name=tinyasr
  case "$0" in *cohere*) name=cohere ;; esac
  echo "$name $pcm" >> "$dir/runs.txt"
  # The app's own test sentence is understood, unless a test says otherwise.
  lines="$dir/$name-output.txt"
  case "$pcm" in *self-test*) lines="$dir/$name-self-test.txt" ;; esac
  while IFS= read -r line || [ -n "$line" ]; do
    printf '%s\n' "$line"
    [ "$mode" = "hold" ] && wait_for_release
  done < "$lines"
  [ "$mode" = "killed" ] && exit 137
  [ "$mode" = "crashed" ] && exit 139
  echo "ended" > "$dir/$name-ended"
  exit 0
fi
echo "$out" >> "$dir/runs.txt"
echo "whisper_print_progress_callback: progress =  50%" >&2
echo "[00:00:00.000 --> 00:00:01.000]  Hallo Welt"
[ "$mode" = "hold" ] && wait_for_release
[ "$mode" = "killed" ] && exit 137
[ "$mode" = "no-output" ] && exit 0
# whisper-cli ends like this when it understands nothing.
[ "$mode" = "empty" ] && { printf '%s' '{"transcription":[]}' > "$out.json"; : > "$out.txt"; exit 0; }
printf '%s' '{"transcription":[{"offsets":{"from":0,"to":1000},"text":" Hallo Welt","tokens":[{"text":" Hallo","offsets":{"from":0,"to":500},"p":0.9},{"text":" Welt","offsets":{"from":500,"to":1000},"p":0.3}]}]}' > "$out.json"
printf '%s' 'Hallo Welt' > "$out.txt"
# A folder in the place of the temporary state file makes storing the finished result fail.
[ "$mode" = "block-state" ] && mkdir "$(dirname "$out")/state.json.tmp"
exit 0
