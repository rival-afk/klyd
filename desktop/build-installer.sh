#!/usr/bin/env bash
# Builds the Windows installer with NSIS. Runs on Debian/Linux; no Wine needed.
#
# Usage:
#   ./build-installer.sh [version]
#
# Environment:
#   SOURCE_EXE   path to klyd.exe (default: dist/klyd.exe)
#   OUTPUT       output installer path (default: dist/klyd-<version>-setup.exe)
set -euo pipefail

cd "$(dirname "$0")"

VERSION="${1:-0.1.0}"
SOURCE_EXE="${SOURCE_EXE:-dist/klyd.exe}"
OUTPUT="${OUTPUT:-dist/klyd-$VERSION-setup.exe}"
LICENSE_FILE="${LICENSE_FILE:-../LICENSE}"

if ! command -v makensis >/dev/null 2>&1; then
    echo "error: NSIS is required (apt install nsis)" >&2
    exit 1
fi

if [[ ! -f "$SOURCE_EXE" ]]; then
    echo "error: $SOURCE_EXE not found; run ./build-windows.sh first" >&2
    exit 1
fi

if [[ ! -f "$LICENSE_FILE" ]]; then
    echo "error: $LICENSE_FILE not found" >&2
    exit 1
fi

mkdir -p dist

SOURCE_EXE_ABS="$(realpath "$SOURCE_EXE")"
OUTPUT_ABS="$(realpath -m "$OUTPUT")"
LICENSE_ABS="$(realpath "$LICENSE_FILE")"

# NSIS 3 needs a UTF-8 BOM for Cyrillic custom pages. Keep the source
# byte-stable so the generated installer is reproducible.
if ! head -c 3 installer/klyd.nsi | od -An -tx1 | grep -q 'ef bb bf'; then
    python3 - <<'PY'
from pathlib import Path
path = Path("installer/klyd.nsi")
data = path.read_bytes()
if not data.startswith(b"\xef\xbb\xbf"):
    path.write_bytes(b"\xef\xbb\xbf" + data)
PY
fi

makensis -V2 \
    -DVERSION="$VERSION" \
    -DSOURCE_EXE="$SOURCE_EXE_ABS" \
    -DOUTPUT="$OUTPUT_ABS" \
    -DLICENSE_FILE="$LICENSE_ABS" \
    installer/klyd.nsi

ls -lh "$OUTPUT"
