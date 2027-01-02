#!/usr/bin/env bash
set -euo pipefail

VERSION="${1:?version required, e.g. 0.2.3}"
VERSION_CODE="${2:?versionCode required}"
APK_PATH="${3:?apk path required}"
CHANNEL="${4:-stable}"

BUILD_FILE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/app/build.gradle.kts"

python3 - "$VERSION" "$VERSION_CODE" "$APK_PATH" "$CHANNEL" "$BUILD_FILE" <<'PY'
import hashlib
import json
import os
import re
import sys
from pathlib import Path

version, version_code_raw, apk_path_raw, channel, build_file = sys.argv[1:6]
apk_path = Path(apk_path_raw)
if not apk_path.is_file():
    raise SystemExit(f"APK not found: {apk_path}")
try:
    version_code = int(version_code_raw)
except ValueError as exc:
    raise SystemExit(f"versionCode must be an integer: {version_code_raw}") from exc

min_sdk = re.search(r"^\s*minSdk = (\d+)\s*$", Path(build_file).read_text(encoding="utf-8"), re.MULTILINE)
if not min_sdk:
    raise SystemExit(f"minSdk not found in {build_file}")

sha256 = hashlib.sha256(apk_path.read_bytes()).hexdigest()
manifest = {
    "version": version,
    "versionCode": version_code,
    "channel": channel,
    "minSdk": int(min_sdk.group(1)),
    "targetSdk": 36,
    "apk": {
        "name": apk_path.name,
        "sha256": sha256,
        "sizeBytes": apk_path.stat().st_size,
    },
    "notes": {
        "summary": f"tl;dh stable release {version}",
        "changelogUrl": "CHANGELOG.md",
    },
    "yanked": False,
}
Path("release-manifest.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
PY
