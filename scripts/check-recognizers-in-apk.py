#!/usr/bin/env python3
"""Checks that an APK contains TinyASR and Cohere Transcribe the way phones need them: for arm64-v8a only, as
AArch64 programs without symbols whose segments fit 16 KB memory pages. Prints their sizes and that of the APK.

Usage: check-recognizers-in-apk.py <apk>
"""
import os
import struct
import sys
import zipfile

NAMES = ["libtinyasr_cli.so", "libcohere_cli.so", "libcohere_cli_dotprod.so", "libcohere_cli_i8mm.so"]
FOLDER = "lib/arm64-v8a/"
# cohere-cli has about 2 MB. Far more means that other model families or symbols are back in.
MOST_BYTES = 4_000_000
PAGE_SIZE = 16384
EM_AARCH64 = 183
PT_LOAD = 1
SHT_SYMTAB = 2


def check(path: str, elf: bytes) -> int:
    """The alignment of its segments, or the end of this program."""
    if elf[:6] != b"\x7fELF\x02\x01":
        sys.exit(f"{path} is not a 64-bit little-endian ELF file")
    machine = struct.unpack_from("<H", elf, 18)[0]
    if machine != EM_AARCH64:
        sys.exit(f"{path} is built for machine {machine}, expected {EM_AARCH64} (AArch64)")
    segments, sections = struct.unpack_from("<QQ", elf, 32)
    segment_size, segment_count, section_size, section_count = struct.unpack_from("<HHHH", elf, 54)
    headers = [struct.unpack_from("<IIQQQQQQ", elf, segments + i * segment_size) for i in range(segment_count)]
    alignments = [header[7] for header in headers if header[0] == PT_LOAD]
    if not alignments or any(alignment % PAGE_SIZE for alignment in alignments):
        sys.exit(f"{path} does not fit 16 KB pages, segment alignments: {alignments}")
    if any(struct.unpack_from("<I", elf, sections + i * section_size + 4)[0] == SHT_SYMTAB for i in range(section_count)):
        sys.exit(f"{path} still has its symbols")
    if len(elf) > MOST_BYTES:
        sys.exit(f"{path} has {len(elf)} bytes, expected at most {MOST_BYTES}")
    return min(alignments)


def main() -> None:
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    apk = sys.argv[1]
    with zipfile.ZipFile(apk) as archive:
        found = sorted(name for name in archive.namelist() if os.path.basename(name).startswith(("libtinyasr", "libcohere")))
        expected = sorted(FOLDER + name for name in NAMES)
        if found != expected:
            sys.exit(f"Expected {expected} in the APK, found: {found or 'nothing'}")
        for path in expected:
            elf = archive.read(path)
            alignment = check(path, elf)
            packed = archive.getinfo(path).compress_size
            print(f"{path}: {len(elf)} bytes, {packed} in the APK, segments aligned to {alignment} bytes")
    print(f"APK size: {os.path.getsize(apk)} bytes")


if __name__ == "__main__":
    main()
