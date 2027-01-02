#!/usr/bin/env python3
"""Runs tinyasr-cli with the model of "Schnell" on a German sentence and checks what it prints.

The model comes from the address in RecognitionModels.kt, with the sizes and checksums given there, so this
also shows that the app's download works. It is only loaded if <model-dir> does not hold exactly that model yet.

Usage: check-tinyasr-run.py <program> <model-dir> <sentence, 16 kHz mono mu-law>
"""
import gzip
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
SENTENCE = "Er schrieb Geschichten, wunderbare Geschichten zu ihren Bildern."
MODEL_FILE = re.compile(
    r'fileName = "(?P<name>[^"]+)",\s*url = "\$BASE_URL/(?P<path>[^"]+)",\s*sha256 = "(?P<sha256>\w{64})",\s*'
    r'sizeBytes = (?P<size>[\d_]+)L,\s*packed = PackedFile\("(?P<packed_sha256>\w{64})", (?P<packed_size>[\d_]+)L\)'
)


def expected(data: bytes, sha256: str, size: str) -> bool:
    return len(data) == int(size.replace("_", "")) and hashlib.sha256(data).hexdigest() == sha256


def model_files(folder: Path) -> list[Path]:
    source = MODELS.read_text(encoding="utf-8")
    base = re.search(r'BASE_URL =\s*"([^"]+)"', source).group(1)
    files = []
    for found in MODEL_FILE.finditer(source):
        target = folder / found["name"]
        if not target.is_file() or not expected(target.read_bytes(), found["sha256"], found["size"]):
            url = f"{base}/{found['path']}"
            print(f"Loading {url}")
            with urllib.request.urlopen(url, timeout=60) as response:
                packed = response.read()
            if not expected(packed, found["packed_sha256"], found["packed_size"]):
                sys.exit(f"{url} is not the file the app expects ({len(packed)} bytes)")
            target.write_bytes(gzip.decompress(packed))
            if not expected(target.read_bytes(), found["sha256"], found["size"]):
                sys.exit(f"{target.name} is not the file the app expects")
        files.append(target)
    if [f.name for f in files] != ["fr-de.tzf", "silero_vad.onnx"]:
        sys.exit(f"Unexpected model files in {MODELS.name}: {files}")
    return files


def pcm16(mulaw: bytes) -> bytes:
    samples = []
    for byte in mulaw:
        v = ~byte & 0xFF
        level = (((v & 15) * 8 + 132) << (v >> 4 & 7)) - 132
        samples.append(-level if v & 128 else level)
    return struct.pack(f"<{len(samples)}h", *samples)


def main() -> None:
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    program, folder, sentence = sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3])
    model, vad = model_files(folder)
    audio = pcm16(sentence.read_bytes())
    seconds = len(audio) / 32_000
    with tempfile.TemporaryDirectory() as temporary:
        pcm = Path(temporary) / "sentence.pcm"
        pcm.write_bytes(audio)
        started = time.monotonic()
        run = subprocess.run(
            [program, "--model", str(model), "--vad", str(vad), "--pcm", str(pcm), "--lang", "de", "--threads", "2"],
            capture_output=True, timeout=120, check=False,
        )
        took = time.monotonic() - started
    if run.returncode != 0:
        sys.exit(f"tinyasr-cli ended with {run.returncode}: {run.stderr.decode(errors='replace')}")
    lines = [json.loads(line) for line in run.stdout.decode("utf-8").splitlines()]
    words = [word for line in lines if line["type"] == "words" for word in line["words"]]
    text = " ".join(word["text"] for word in words)
    problems = []
    if text != SENTENCE:
        problems.append(f"understood {text!r} instead of {SENTENCE!r}")
    if lines[:1] != [{"type": "ready"}]:
        problems.append('the first line is not {"type":"ready"}')
    if not lines or lines[-1] != {"type": "done"}:
        problems.append('the last line is not {"type":"done"}')
    if not any(line["type"] == "speech" and line["sections"] for line in lines):
        problems.append("no speech reported")
    times = [time for word in words for time in (word["start"], word["end"])]
    if times != sorted(times) or not times or times[0] < 0 or times[-1] > seconds + 0.1:
        problems.append(f"word times out of order or outside the {seconds:.1f} s: {times}")
    if not all(0 < word["p"] <= 1 for word in words):
        problems.append(f"probabilities: {[word['p'] for word in words]}")
    if problems:
        sys.exit("\n".join(problems))
    print(f"Understood in {took:.1f} s: {text}")


if __name__ == "__main__":
    main()
