#!/usr/bin/env python3
"""Checks that an APK contains TinyASR the way phones need it: libtinyasr_cli.so for arm64-v8a only, as an
AArch64 program whose segments fit 16 KB memory pages. Prints the APK size.

Usage: check-tinyasr-in-apk.py <apk>
"""
import os
import struct
import sys
import zipfile

NAME = "libtinyasr_cli.so"
EXPECTED = f"lib/arm64-v8a/{NAME}"
PAGE_SIZE = 16384
EM_AARCH64 = 183
PT_LOAD = 1


def load_alignments(elf: bytes) -> list[int]:
    if elf[:6] != b"\x7fELF\x02\x01":
        sys.exit(f"{EXPECTED} is not a 64-bit little-endian ELF file")
    machine = struct.unpack_from("<H", elf, 18)[0]
    if machine != EM_AARCH64:
        sys.exit(f"{EXPECTED} is built for machine {machine}, expected {EM_AARCH64} (AArch64)")
    table = struct.unpack_from("<Q", elf, 32)[0]
    entry_size, entries = struct.unpack_from("<HH", elf, 54)
    headers = (struct.unpack_from("<IIQQQQQQ", elf, table + i * entry_size) for i in range(entries))
    return [header[7] for header in headers if header[0] == PT_LOAD]


def main() -> None:
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    apk = sys.argv[1]
    with zipfile.ZipFile(apk) as archive:
        found = [name for name in archive.namelist() if name.endswith("/" + NAME)]
        if found != [EXPECTED]:
            sys.exit(f"Expected only {EXPECTED} in the APK, found: {found or 'nothing'}")
        elf = archive.read(EXPECTED)
        packed = archive.getinfo(EXPECTED).compress_size
    alignments = load_alignments(elf)
    if not alignments or any(alignment % PAGE_SIZE for alignment in alignments):
        sys.exit(f"{EXPECTED} does not fit 16 KB pages, segment alignments: {alignments}")
    print(f"{EXPECTED}: {len(elf)} bytes, {packed} in the APK, segments aligned to {min(alignments)} bytes")
    print(f"APK size: {os.path.getsize(apk)} bytes")


if __name__ == "__main__":
    main()
