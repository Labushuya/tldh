#!/usr/bin/env python3
"""Runs cohere-cli with the model of "Genau" on a German sentence and on a recording of more than two minutes, and
checks what it prints.

The model comes from the address in RecognitionModels.kt, with the size and checksum given there, so this also shows
that the app's download works. It is only loaded if <model-dir> does not hold exactly that model yet.

Usage: check-cohere-run.py <program> <model-dir> <sentence, 16 kHz mono mu-law> [name of the build]
"""
import hashlib
import json
import re
import struct
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

MODELS = Path(__file__).resolve().parent.parent / "app/src/main/java/dev/bitsbots/tldh/transcription/RecognitionModels.kt"
WORDS = ["er", "schrieb", "geschichten", "wunderbare", "geschichten", "zu", "ihren", "bildern"]
RATE = 16_000
# The sentence over and over, with half a second in between: five pieces or more.
REPEATS = 32
PAUSE_S = 0.5
# Spoken by itself, the sentence has its words at the same places each time; a cut must not move them.
TOLERANCE_S = 0.25


def model_file(folder: Path) -> Path:
    source = MODELS.read_text(encoding="utf-8")
    entry = source[source.index("object CohereNano"):]
    name = re.search(r'fileName = "([^"]+)"', entry).group(1)
    url = "".join(re.search(r'url = "([^"]+)" \+\s*"([^"]+)"', entry).groups())
    sha256 = re.search(r'sha256 = "(\w{64})"', entry).group(1)
    size = int(re.search(r"sizeBytes = ([\d_]+)L", entry).group(1).replace("_", ""))
    target = folder / name
    if not target.is_file():
        print(f"Loading {url}")
        urllib.request.urlretrieve(url, target)
    with target.open("rb") as file:
        digest = hashlib.file_digest(file, "sha256").hexdigest()
    if target.stat().st_size != size or digest != sha256:
        target.unlink()
        sys.exit(f"{name} is not the file the app expects ({url})")
    return target


def pcm16(mulaw: bytes) -> bytes:
    samples = []
    for byte in mulaw:
        v = ~byte & 0xFF
        level = (((v & 15) * 8 + 132) << (v >> 4 & 7)) - 132
        samples.append(-level if v & 128 else level)
    return struct.pack(f"<{len(samples)}h", *samples)


def run(program: str, model: Path, audio: bytes) -> tuple[list[dict], float]:
    with tempfile.TemporaryDirectory() as temporary:
        pcm = Path(temporary) / "audio.pcm"
        pcm.write_bytes(audio)
        started = time.monotonic()
        result = subprocess.run(
            [program, "--model", str(model), "--pcm", str(pcm), "--lang", "de", "--threads", "4"],
            capture_output=True, timeout=300, check=False,
        )
        took = time.monotonic() - started
    if result.returncode != 0:
        sys.exit(f"cohere-cli ended with {result.returncode}: {result.stderr.decode(errors='replace')}")
    lines = [json.loads(line) for line in result.stdout.decode("utf-8").splitlines()]
    seconds = len(audio) / 2 / RATE
    words = [word for line in lines if line["type"] == "words" for word in line["words"]]
    problems = []
    if lines[:1] != [{"type": "ready"}] or lines[-1:] != [{"type": "done"}]:
        problems.append("the output does not go from ready to done")
    positions = [line["position"] for line in lines if line["type"] == "words"]
    if positions != sorted(set(positions)) or abs(positions[-1] - seconds) > 0.02:
        problems.append(f"positions: {positions} for {seconds:.2f} s")
    times = [t for word in words for t in (word["start"], word["end"])]
    if times != sorted(times) or not times or times[0] < 0 or times[-1] > seconds + 0.1:
        problems.append(f"word times out of order or outside the {seconds:.1f} s: {times}")
    if not all(0 < word["p"] <= 1 for word in words):
        problems.append(f"probabilities: {[word['p'] for word in words]}")
    if problems:
        sys.exit("\n".join(problems))
    return lines, took


def plain(words: list[dict]) -> list[str]:
    return [re.sub(r"\W", "", word["text"]).lower() for word in words]


def main() -> None:
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    program, folder, sentence = sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3])
    build = f" ({sys.argv[4]})" if len(sys.argv) == 5 else ""
    model = model_file(folder)
    audio = pcm16(sentence.read_bytes())

    lines, took = run(program, model, audio)
    once = lines[1]["words"]
    if plain(once) != WORDS:
        sys.exit(f"understood {' '.join(word['text'] for word in once)!r}")
    print(f"Sentence{build}: {took:.1f} s with loading, {' '.join(word['text'] for word in once)}")

    part = audio + bytes(int(PAUSE_S * RATE) * 2)
    lines, took = run(program, model, part * REPEATS)
    pieces = [line for line in lines if line["type"] == "words"]
    words = [word for piece in pieces for word in piece["words"]]
    # "schrieb" is never misheard. One more or less, or one in the wrong place, would be a word lost, doubled or
    # moved where the recording is cut.
    found = [word["start"] for word, text in zip(words, plain(words)) if text == "schrieb"]
    expected = [once[1]["start"] + i * len(part) / 2 / RATE for i in range(REPEATS)]
    if len(found) != REPEATS or any(abs(a - b) > TOLERANCE_S for a, b in zip(found, expected)):
        sys.exit(f"The sentence should begin at {expected}, found {found}")
    if len(words) != REPEATS * len(WORDS):
        sys.exit(f"{len(words)} words instead of {REPEATS * len(WORDS)}")
    if len(pieces) < 4:
        sys.exit(f"Only {len(pieces)} pieces")
    seconds = len(part) * REPEATS / 2 / RATE
    print(f"Long recording{build}: {seconds:.0f} s in {len(pieces)} pieces, {took:.1f} s, every word in its place")


if __name__ == "__main__":
    main()
